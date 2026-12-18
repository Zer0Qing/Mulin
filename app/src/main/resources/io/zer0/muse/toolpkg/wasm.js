// Back the numeric ABI with the VM's built-in WebAssembly. No native imports are linked.
const wasmInstances = new Map();
function wasmSignature(bytes, target) {
  let p = 8;
  const byte = () => { check(p < bytes.length, "Truncated WASM section"); return bytes[p++]; };
  const index = () => {
    let n=0;
    for (let i=0;i<5;i++) {
      const b=byte(); n+=(b & 127)*Math.pow(128,i); if (!(b & 128)) return n;
    }
    throw new Error("Invalid WASM index");
  };
  const names = {127:"i32",126:"i64",125:"f32",124:"f64"};
  const vector = () => {
    const length=index(); check(length<=128,"Unsupported WASM signature");
    return Array.from({length},()=>names[byte()]);
  };
  const types=[], functions=[];
  let signature;
  while (p<bytes.length) {
    const kind=byte(), size=index(), end=p+size;
    check(end<=bytes.length, "Invalid WASM section");
    check(kind!==8,"WASM start functions are unavailable");
    if (kind===1 || kind===2 || kind===3 || kind===4 || kind===5 || kind===7) {
      const count=index(); check(count<=65536,"Too many WASM definitions");
      if (kind===2) check(count===0, "WASM imports unsupported");
      for (let i=0;i<count;i++) {
        if (kind===1) {
          check(byte()===96,"Unsupported WASM type"); types.push({args:vector(),out:vector()});
        } else if (kind===3) functions.push(index());
        else if (kind===4) {
          check(byte()===112,"Unsupported WASM table");
          const flags=index(); check(flags<=1 && index()<=4096,"WASM table limit");
          if (flags===1) check(index()<=4096,"WASM table limit");
        }
        else if (kind===5) {
          const flags=index(); check(flags<=1 && index()<=256,"WASM memory limit");
          if (flags===1) check(index()<=1024,"WASM memory limit");
        } else if (kind===7) {
          const len=index(), key=utf8Text(bytes.slice(p,p+len)); p+=len;
          const tag=byte(), fn=index();
          if (key===target && tag===0) signature=types[functions[fn]];
        }
      }
    }
    check(p<=end,"Malformed WASM section");p=end;
  }
  check(signature,"Missing WASM function: "+target);
  return signature;
}
function wasmValue(arg) {
  check(object(arg) && own(arg,"type") && own(arg,"value"),"Expected typed WASM argument");
  const t=String(arg.type).trim().toLowerCase(), v=arg.value;
  if (t==="i64") {
    check(typeof v==="bigint" || Number.isSafeInteger(v) ||
      (typeof v==="string" && /^[+-]?\d{1,19}$/.test(v)),"Expected signed i64");
    const b=BigInt(v);check(BigInt.asIntN(64,b)===b,"i64 out of range");return b;
  }
  check(Number.isFinite(v),"Expected a finite WASM number");
  if (t==="i32") check((v|0)===v,"i32 out of range");
  else if (t==="f32") check(Number.isFinite(Math.fround(v)),"f32 out of range");
  else check(t==="f64","Unknown WASM type");
  return v;
}
const wasm = {
  async call(moduleId,exportName,args=[]) {
    check(!registering,"WASM cannot execute while registering");
    const key=String(moduleId).trim().toLowerCase(), name=String(exportName).trim();
    const decl=spec.wasm[key];
    check(key && name && own(spec.wasm,key) && Array.isArray(args),"Unknown module or missing WASM function");
    check(!decl.exports.length || decl.exports.some(e=>e.toLowerCase()===name.toLowerCase()),"WASM export not declared");
    if (!wasmInstances.has(key)) {
      const encoded=decl.bytes ?? (await emit("toolpkg_wasm",{key})).contentBase64;
      const bytes=decodeBytes(encoded);
      const signatures=new Map();
      signatures.set(name,wasmSignature(bytes,name));
      const mod=new WebAssembly.Module(bytes);
      check(!WebAssembly.Module.imports(mod).length,"WASM imports unsupported");
      wasmInstances.set(key,{bytes,signatures,instance:new WebAssembly.Instance(mod,{})});
    }
    const {bytes,signatures,instance}=wasmInstances.get(key);
    if (!signatures.has(name)) signatures.set(name,wasmSignature(bytes,name));
    const sig=signatures.get(name);
    check(sig && sig.out.every(Boolean) && sig.args.length===args.length && sig.args.every((type,i)=>type && type===String(args[i]?.type).trim().toLowerCase()), "WASM type mismatch");
    const val=instance.exports[name](...args.map(wasmValue));
    const number=x => typeof x==="bigint"?String(x):x;
    return Array.isArray(val) ? val.map((x,i)=>({type:sig.out[i],value:number(x)})) : number(val);
  }
};
