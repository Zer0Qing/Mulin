const assert = require("node:assert/strict");
const crypto = require("node:crypto");
const fs = require("node:fs");
const path = require("node:path");
const test = require("node:test");
const vm = require("node:vm");
const zlib = require("node:zlib");

const {scripts} = require("./runtime-scripts.cjs");
const guestSource = fs.readFileSync(path.resolve(__dirname,
  "../../main/java/io/zer0/muse/tools/script/ToolPkgNodeGuest.kt"), "utf8").split('"""')[1];

function guest(version = "1.0.0", storageBridge) {
  const requests = [];
  const images = new Map();
  function bridge(action, raw) {
    const args = JSON.parse(raw);
    requests.push({action, args});
    let value;
    if (action === "toolpkg_storage" && storageBridge) value = storageBridge(args);
    if (action === "toolpkg_data") {
      const bytes = Buffer.from(args.data, "base64");
      if (args.op === "md5") value = {value:crypto.createHash("md5").update(args.data).digest("hex")};
      if (args.op === "legacyDecrypt") throw Error("Bad legacy padding");
      if (args.op === "deflate") value = {value:zlib.deflateRawSync(bytes).toString("base64")};
      if (args.op === "inflate") value = {value:zlib.inflateRawSync(bytes, {maxOutputLength:1024 * 1024}).toString("utf8")};
    }
    if (action === "toolpkg_image") {
      if (["create", "read", "crop"].includes(args.op)) {
        const id = String(requests.length);
        images.set(id, args.op === "read" ? {width:1, height:1} : {width:args.width, height:args.height});
        value = {id};
      } else {
        assert.ok(images.has(args.id));
        if (args.op === "size") value = images.get(args.id);
        if (args.op === "composite") value = {ok:images.has(args.source)};
        if (args.op === "release") value = {ok:images.delete(args.id)};
        if (args.op === "export") value = {data:"AA=="};
      }
    }
    if (action === "toolpkg_resource_info") value = {key:args.key, size:3145728};
    if (action === "toolpkg_files" && args.op === "readBinary") value = {contentBase64:"AA=="};
    assert.ok(value, "Unexpected bridge operation " + action);
    return JSON.stringify(value);
  }
  const logs = [];
  const consoleSink = {log:message => logs.push(message)};
  const runtime = Function("vm", "__bridgeRaw", "__consoleSink", "__capDelay", "__SYNC_TIMEOUT_MS__",
    "let __sandbox;\n" + guestSource + "\nreturn __sandbox;")(vm, bridge, consoleSink, ms => ms, 1000);
  vm.runInContext(`
    const spec = {version:${JSON.stringify(version)}, id:"fixture"};
    const factories = Object.create(null);
    ${scripts}
  `, runtime);
  return {run: source => vm.runInContext(source, runtime), requests, logs};
}

test("byte codecs preserve view boundaries, BOM, Unicode and malformed input semantics", () => {
  const {run} = guest();
  assert.equal(run('new TextDecoder().decode(new TextEncoder().encode("一聆 🧪\\0"))'), "一聆 🧪\0");
  assert.equal(run('new TextDecoder().decode(new TextEncoder().encode("\\ud800"))'), "\ufffd");
  assert.equal(run('new TextDecoder().decode(new DataView(Uint8Array.of(0,239,187,191,65,0).buffer,1,4))'), "A");
  assert.equal(run('new TextDecoder("utf8", {ignoreBOM:true}).decode([239,187,191,65])'), "\ufeffA");
  for (const bytes of [[0xff], [0xf0,0x9f,0x41], [0xed,0xa0,0x80], [0xe0,0x80,0x80], [0xf4,0x90,0x80,0x80]]) {
    assert.equal(run(`new TextDecoder().decode(${JSON.stringify(bytes)})`), new TextDecoder().decode(Uint8Array.from(bytes)));
  }
  assert.throws(() => run('new TextDecoder("utf8", {fatal:true}).decode([255])'), /URI malformed/);
  assert.throws(() => run('new TextDecoder().decode(2**31)'), /Expected byte data/);
  assert.throws(() => run('new TextDecoder().decode([], {stream:true})'), /Streaming/);
  assert.equal(run('btoa(atob(" \\nAP8 "))'), "AP8=");
  assert.throws(() => run('atob("abc==")'), /Bad Base64/);
  assert.throws(() => run('btoa("🧪")'), /Non-byte character/);
});

for (const version of ["1.0.0", "1.0.1", "1.1.0", "1.2.0"]) {
  test(`baseline data contract is available at API ${version}`, () => {
    const {run, requests} = guest(version);
    assert.equal(run('globalThis.CryptoJS.MD5("你好").toString()'), "7eca689f0d3389d9dea66ae112e5cfd7");
    assert.equal(run('pako.inflate(pako.deflate("数据 🧪"), {to:"string"})'), "数据 🧪");
    assert.throws(() => run('pako.inflate("")'), /to: "string"/);
    assert.throws(() => run('pako.deflate(new Uint8Array(1024 * 1024 + 1))'), /limit/);
    assert.throws(() => run('CryptoJS.AES.decrypt("AA==", "key", {iv:"unsupported"})'), /legacy AES/);
    assert.throws(() => run('CryptoJS.AES.decrypt("AA==", CryptoJS.enc.Hex.parse("0011223344556677"), {mode:CryptoJS.mode.ECB,padding:CryptoJS.pad.Pkcs7})'), /Bad legacy padding/);
    assert.equal(requests.at(-1).args.key, "0011223344556677");
    assert.equal(run('typeof require + ":" + typeof process + ":" + typeof Buffer'), "undefined:undefined:undefined");
    assert.equal(run('typeof NativeInterface.callTool + ":" + typeof NativeInterface.exec'), "function:undefined");
  });

  test(`Storage.clear and the monotonic guest clock are available at API ${version}`, async () => {
    const data = new Map([["first","saved"],["second","separate key"]]);
    let granted = false;
    const {run,requests} = guest(version, args => {
      if (!granted) throw Error("Storage permission revoked");
      if (args.op === "get") return {found:data.has(args.key),value:data.get(args.key)};
      assert.deepEqual(args, {op:"clear"});
      data.clear();
      return {ok:true};
    });
    run('sessionStorage.setItem("first", "temporary")');
    assert.equal(run('sessionStorage.clear()'), undefined);
    assert.equal(run('sessionStorage.length'), 0);
    assert.equal(run('sessionStorage.key(0)'), null);
    assert.deepEqual(requests, []);
    assert.throws(() => run('globalThis.localStorage.clear()'), /revoked/);
    assert.equal(data.size, 2);
    granted = true;
    run('sessionStorage.setItem("first", "kept")');
    assert.equal(run('globalThis.localStorage.clear()'), undefined);
    assert.deepEqual(requests.map(call => call.args), [{op:"clear"},{op:"clear"}]);
    assert.equal(run('localStorage.getItem("first")'), null);
    assert.equal(run('sessionStorage.getItem("first")'), "kept");
    assert.equal(guest(version).run('sessionStorage.getItem("first")'), null);

    const beforeClock = requests.length;
    const readings = await run(`(async()=>{
      const first = performance.now();
      Date.now = () => { throw Error("wall clock used"); };
      const second = performance.now();
      await new Promise(resolve => setTimeout(resolve, 5));
      return [first, second, performance.now()];
    })()`);
    assert.ok(readings.every(value => typeof value === "number" && Number.isFinite(value)));
    assert.ok(readings[0] >= 0 && readings[1] >= readings[0] && readings[2] > readings[1]);
    assert.equal(requests.length, beforeClock);
  });
}

test("image facade and read-only resource inspection use distinct bounded routes", async () => {
  const {run, requests} = guest();
  const image = await run(`(async () => {
    const file = await Tools.Files.readBinary("/config/pixel.png");
    const icon = await Jimp.read(file.contentBase64);
    const canvas = await Jimp.create(3,2);
    if ((await canvas.composite(icon,1,0)) !== canvas) throw Error("composite identity");
    const crop = await canvas.crop(0,0,2,1);
    await icon.release();
    await icon.release();
    try { await icon.getWidth(); } catch (error) { if (!String(error).includes("released")) throw error; }
    return [await crop.getWidth(), await crop.getHeight(), await crop.getBase64(Jimp.MIME_PNG)].join(":");
  })()`);
  assert.equal(image, "2:1:AA==");
  assert.equal((await run('ToolPkg.resourceInfo(" large ")')).size, 3145728);
  assert.equal(requests[0].action, "toolpkg_files");
  assert.equal(requests.at(-1).action, "toolpkg_resource_info");
  assert.equal(requests.at(-1).args.key, "large");
  assert.equal(requests.filter(req => req.args.op === "release").length, 1);
  assert.throws(() => run('registering=true; pako.deflate("denied")'), /during registration/);
  await assert.rejects(run('ToolPkg.resourceInfo("large")'), /during registration/);
});

test("guest only runs callbacks and scopes session storage to the invocation", async () => {
  const {run, logs} = guest();
  assert.equal(await run('new Promise(resolve => queueMicrotask(() => resolve("ran")))'), "ran");
  assert.equal(await run('new Promise(resolve => setTimeout(resolve, 0, "timer argument"))'), "timer argument");
  assert.throws(() => run('setTimeout("do not evaluate", 0)'), /needs a function/);
  assert.throws(() => run('queueMicrotask(null)'), /needs a function/);
  assert.equal(run('const before = performance.now(); performance.now() >= before'), true);
  run('console.debug("fixture")');
  assert.deepEqual(logs, ["fixture"]);
  assert.equal(run('sessionStorage.setItem("key",42); sessionStorage.key(0)+sessionStorage.getItem("key")'), "key42");
  assert.equal(guest().run('sessionStorage.getItem("key")'), null);
  assert.equal(run('sessionStorage.clear(); sessionStorage.length'), 0);
});
