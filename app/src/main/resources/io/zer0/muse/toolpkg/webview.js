const webEvents=["onPageStarted","onPageFinished","onReceivedError","onReceivedHttpError",
  "onReceivedSslError","onDownloadStart","onConsoleMessage","onUrlChanged","onProgressChanged",
  "onStateChanged","onLifecycleEvent"];
const webNames=/^[A-Za-z_$][A-Za-z0-9_$]{0,63}$/;
const webMountLimit=48000;
function webFrame(state,scope) {
  const mounts=Object.assign(Object.create(null),state["@webMounts"]);
  return {state,scope,mounts,controllers:new Map(),handlers:new Map(),loaders:new Map(),rendered:new Set(),count:0};
}
async function runWebMount(key, initialize, frame) {
  const initial=copy(Object.fromEntries(Object.entries(frame.state).filter(([name])=>name!=="@webMounts")));
  const calls=[];
  let size=JSON.stringify(initial).length;
  const previous=webMountCall;
  frame.mount=key;
  webMountCall=(name,args,send)=>{
    const signature=JSON.stringify([name,args]);
    const remember=(ok,result)=>{
      const entry=[signature,ok,result];
      size+=JSON.stringify(entry).length;
      if(size<=webMountLimit && calls.length<64) calls.push(copy(entry));
      else size=webMountLimit+1;
    };
    try {
      const result=send();
      remember(true,result);
      return result;
    } catch (failure) {
      remember(false,String(failure?.message ?? failure));
      throw failure;
    }
  };
  try {
    await initialize();
    await settle();
  } finally {
    webMountCall=previous;
    frame.mount=undefined;
  }
  if ([...frame.controllers.values()].some(controller=>
      Object.values(controller.memory.bindings).some(binding=>binding.mount===key))) {
    const saved={initial,calls};
    if (size<=webMountLimit && JSON.stringify({...frame.mounts,[key]:saved}).length<=webMountLimit) {
      frame.mounts[key]=saved;
    }
  }
}
async function restoreWebMount(key,frame,handler,specifier) {
  const saved=frame.mounts[key];
  check(saved,"WebView interface mount is unavailable");
  let state=copy(saved.initial);
  const linked=new Proxy(Object.create(null),{
    get:(_,name)=>state[name],
    set:(_,name,value)=>{state[name]=value;return true;},
    getOwnPropertyDescriptor:(_,name)=>Object.getOwnPropertyDescriptor(state,name)
  });
  const restored=webFrame(linked,{passive:true});
  const collect=(raw,path,depth)=>{
    if (typeof raw==="string" || typeof raw==="number") return;
    visitNode(raw,path,depth,restored).items.forEach((item,i)=>collect(item,path+"."+i,depth+1));
  };
  const previous=webMountCall;
  let offset=0;
  try {
    // Recover closures using the saved inputs and bridge replies. Only setter writes after recovery reach the live screen.
    webMountCall=()=>{throw new Error("Host actions are unavailable while recovering a view");};
    collect(await handler(screenContext(linked,specifier,{},restored.scope,restored)),"0",0);
    const initialize=restored.loaders.get(key);
    check(initialize,"WebView interface loader is unavailable");
    webMountCall=(name,args)=>{
      const entry=saved.calls[offset++];
      check(entry?.[0]===JSON.stringify([name,args]),"WebView interface mount changed");
      if(!entry[1])throw new Error(entry[2]);
      return copy(entry[2]);
    };
    await initialize();
    await settle();
    check(offset===saved.calls.length,"WebView interface mount changed");
    state=frame.state;
    restored.forward=frame;
    return restored.controllers;
  } finally {
    webMountCall=previous;
  }
}
function pruneWebMounts(frame) {
  const active=new Set(frame.loaders.keys());
  for(const key of Object.keys(frame.mounts)) if(!active.has(key)) delete frame.mounts[key];
  for(const controller of frame.controllers.values()) {
    for(const [name,binding] of Object.entries(controller.memory.bindings)) {
      if(!active.has(binding.mount) || !frame.mounts[binding.mount])delete controller.memory.bindings[name];
    }
  }
  if (Object.keys(frame.mounts).length) frame.state["@webMounts"]=frame.mounts;
  else delete frame.state["@webMounts"];
}
function makeWebController(key,frame) {
  check(typeof key==="string" && key.length>0 && key.length<=128,"Invalid WebView controller key");
  if(frame.controllers.has(key))return frame.controllers.get(key);
  const stateKey="@web:"+key;
  const initial=frame.state[stateKey] ??= {history:[],index:-1,refresh:0,document:0};
  initial.bindings=Object.assign(Object.create(null),initial.bindings);
  const memory=new Proxy(initial,{
    get:(original,name)=>(frame.forward?.state[stateKey] ?? original)[name],
    set:(original,name,value)=>{(frame.forward?.state[stateKey] ?? original)[name]=value;return true;}
  });
  const interfaces=new Map();
  const select=entry=>{
    memory.history=memory.history.slice(0,memory.index+1).concat(entry).slice(-12);
    let size=memory.history.reduce((sum,item)=>sum+(item.html?.length ?? 0),0);
    while(size>320000 && memory.history.length>1) size-=memory.history.shift().html?.length ?? 0;
    memory.index=memory.history.length-1;
    memory.stopped=false;
    delete memory.externalUrl;
    memory.document=(memory.document ?? 0)+1;
  };
  const controller={
    key,memory,interfaces,
    loadUrl(url){check(typeof url==="string" && url.length<=2048,"Invalid WebView URL");select({url});},
    loadHtml(html,options={}) {
      check(typeof html==="string" && html.length<=160000,"HTML exceeds size limit");
      check(!options.mimeType || options.mimeType==="text/html","Unsupported WebView MIME type");
      select({html,url:options.baseUrl || ""});
    },
    reload(){memory.refresh++;memory.document=(memory.document ?? 0)+1;memory.stopped=false;},
    stopLoading(){memory.stopped=true;},
    clearHistory(){memory.history=memory.history.slice(memory.index,memory.index+1);memory.index=memory.history.length-1;},
    goBack(){if(memory.index>0){memory.index--;memory.document=(memory.document ?? 0)+1;memory.stopped=false;}},
    goForward(){if(memory.index+1<memory.history.length){memory.index++;memory.document=(memory.document ?? 0)+1;memory.stopped=false;}},
    canGoBack:()=>memory.index>0,
    canGoForward:()=>memory.index+1<memory.history.length,
    getState:()=>memory.state ?? null,
    async evaluateJavascript(script) {
      check(typeof script==="string" && script.length<=16000 && !frame.scope?.passive,"Invalid WebView script");
      return await request("toolpkg_web_eval",{key,document:memory.document ?? 0,script});
    },
    addJavascriptInterface(name,value) {
      check(webNames.test(name) && !["constructor","prototype","__proto__"].includes(name) && object(value),"Invalid interface");
      const methods=Object.entries(value);
      check((interfaces.has(name) || interfaces.size<8) && methods.length<=16 && methods.every(([method,fn])=>
        webNames.test(method) && !["constructor","prototype","__proto__"].includes(method) && typeof fn==="function"),"Invalid interface methods");
      interfaces.set(name,methods);
      if(frame.mount)memory.bindings[name]={mount:frame.mount,methods:methods.map(([method])=>method)};
    },
    removeJavascriptInterface(name){
      interfaces.delete(name);
      delete memory.bindings[name];
      frame.forward?.controllers.get(key)?.interfaces.delete(name);
    }
  };
  frame.controllers.set(key,controller);
  return controller;
}
function webUrl(value,base) {
  try {const url=new URL(value,base);return ["https:","http:"].includes(url.protocol) && !url.username && !url.password ? url : null;}
  catch (failure) { return null; }
}
async function webNode(p,action,path,frame) {
  const controller=p.controller ?? makeWebController(path,frame);
  check(frame.controllers.get(controller.key)===controller && !frame.rendered.has(controller.key),"Invalid WebView controller");
  frame.rendered.add(controller.key);
  const {memory,interfaces}=controller;
  if (memory.index<0 && typeof p.url==="string" && p.url) {
    controller.loadUrl(p.url);
    memory.prop=p.url;
  } else if (memory.prop && typeof p.url==="string" && p.url!==memory.prop) {
    controller.loadUrl(p.url);
    memory.prop=p.url;
  }
  const current=memory.history[memory.index] ?? {};
  const url=webUrl(current.url || p.url);
  const document=memory.document ?? 0;
  const out={type:"WebView",controller:controller.key,viewKey:typeof p.key==="string"?p.key:undefined,
    url:url?.href ?? "",refresh:memory.refresh,document,
    externalUrl:memory.externalUrl,
    stopped:memory.stopped===true,javaScriptEnabled:p.javaScriptEnabled!==false,
    fillMaxWidth:p.fillMaxWidth!==false,height:p.height,
    canGoBack:controller.canGoBack(),canGoForward:controller.canGoForward(),events:{}};
  for(const name of webEvents) {
    if(typeof p[name]==="function" || name==="onStateChanged") out.events[name]=action(async value=>{
      if(name==="onStateChanged") memory.state=value;
      await p[name]?.(value);
    },"web-"+name+":"+document);
  }
  out.navigate=action(async value=>{
    delete memory.externalUrl;
    const candidate=webUrl(value?.url,url);
    if(!candidate)return;
    const result=await p.onShouldOverrideUrlLoading?.({...value,url:candidate.href,scheme:candidate.protocol.slice(0,-1)});
    if(result?.action==="cancel")return;
    if(result?.action==="external") {
      const external=webUrl(result.url ?? candidate.href,url);
      if(value?.hasGesture===true && external?.protocol==="https:") memory.externalUrl=external.href;
      return;
    }
    const resolved=result?.action==="rewrite"?webUrl(result.url,url):candidate;
    if(resolved && url && resolved.origin===url.origin)controller.loadUrl(resolved.href);
  },"web-navigation:"+document);
  const intercept=async (location,binary)=>{
    if(typeof p.onInterceptRequest!=="function" || !location || !url)return null;
    const reply=await p.onInterceptRequest({url:location.href,method:"GET",isForMainFrame:!binary,headers:{},scheme:location.protocol.slice(0,-1)});
    if(reply?.action!=="respond" || !object(reply.response))return null;
    const value=reply.response;
    const mime=String(value.mimeType || "text/plain").toLowerCase();
    let content;
    if(value.filePath) {
      const file=request("toolpkg_files",{op:binary?"readBinary":"read",path:value.filePath});
      content=binary?file.contentBase64:file.content;
    } else {
      content=binary?(value.base64 || dataUtils.base64Encode(value.text || "")):
        typeof value.text==="string"?value.text:typeof value.base64==="string"?dataUtils.base64Decode(value.base64):"";
    }
    return typeof content==="string"?{mime,content,status:value.statusCode}:null;
  };
  const html=current.html ?? (current.url===p.url || !p.url && memory.index<=0 ? p.html : undefined);
  if(typeof html==="string") {
    check(html.length<=160000,"HTML exceeds size limit");
    out.html=html;
  } else {
    const page=await intercept(url,false);
    if(page?.mime!=="text/html")return out;
    check(page.content.length<=160000,"HTML exceeds size limit");
    out.html=page.content;
    out.status=page.status;
  }
  out.interfaces=Object.create(null);
  const origin=url?.origin ?? "";
  const bindings=Object.create(null);
  if (Object.keys(memory.bindings).length || interfaces.size) {
    memory.interfaceOrigin ??= origin;
    if (memory.interfaceOrigin===origin) {
      Object.assign(bindings,memory.bindings);
      for(const [name,methods] of interfaces) bindings[name]={...bindings[name],methods:methods.map(([method])=>method)};
    }
  }
  for(const [name,binding] of Object.entries(bindings).slice(0,8)) {
    out.interfaces[name]=Object.fromEntries(binding.methods.map(method=>[method,action(async args=>{
      let fn=interfaces.get(name)?.find(([id])=>id===method)?.[1];
      if(!fn && binding.mount) {
        check(frame.loaders.has(binding.mount),"WebView interface loader is unavailable");
        const restored=await frame.revive(binding.mount);
        fn=restored.get(controller.key)?.interfaces.get(name)?.find(([id])=>id===method)?.[1];
      }
      check(fn,"WebView interface method is unavailable");
      const result=await fn(...(Array.isArray(args)?args:[]));
      const encoded=result===undefined?undefined:JSON.stringify(result);
      return encoded && encoded.length<=4096 ? JSON.parse(encoded) : null;
    },"web-message-"+name+"."+method+":"+document)]));
  }
  out.assets={};
  if(url) {
    const visited=new Set();
    let size=0;
    const visit=async (link,base)=>{
      const item=webUrl(link,base);
      const assetKey=item && item.pathname+item.search;
      if(!link || link.startsWith("#") || !item || item.origin!==url.origin ||
        visited.has(assetKey) || visited.size>=16) return;
      visited.add(assetKey);
      const payload=await intercept(item,true);
      if(!payload || !/^(?:text\/css|image\/(?:png|jpeg|webp|svg\+xml|gif)|(?:text|application)\/javascript)$/.test(payload.mime))return;
      if(size+payload.content.length>900000)return;
      size+=payload.content.length;
      out.assets[assetKey]=payload;
      if(payload.mime==="text/css") {
        const css=dataUtils.base64Decode(payload.content);
        for(const match of css.matchAll(/(?:url\(\s*|@import\s+)["']?([^)"'\s;]+)/gi))await visit(match[1],item);
      } else if(payload.mime.endsWith("/javascript")) {
        // Resolve quoted asset references without executing scripts during rendering.
        const script=dataUtils.base64Decode(payload.content);
        for(const match of script.matchAll(/["']((?:\.{0,2}\/)[^"'\s<>]{1,160}\.(?:css|png|jpg|jpeg|webp|gif|svg|js))["']/gi)) {
          await visit(match[1],url);
        }
      }
    };
    for(const match of out.html.matchAll(/\b(?:src|href)\s*=\s*["']([^"']+)["']/gi))await visit(match[1],url);
    for(const match of out.html.matchAll(/url\(\s*["']?([^)\s"']+)/gi))await visit(match[1],url);
  }
  return out;
}
