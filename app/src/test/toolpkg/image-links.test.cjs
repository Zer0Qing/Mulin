const assert = require("node:assert/strict");
const test = require("node:test");
const vm = require("node:vm");
const {scripts} = require("./runtime-scripts.cjs");

const id = "c0bfe153-255b-470c-b926-03e8ce7091ca";
const link = `<link type="image" id="${id}">`;
const png = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+aB1sAAAAASUVORK5CYII=";

function guest(version) {
  let current;
  const requests = [];
  const sandbox = vm.createContext({muse:{bridge(action, args) {
    assert.equal(action, "toolpkg_image");
    requests.push(JSON.parse(JSON.stringify(args)));
    switch (args.op) {
      case "registerBase64":
        assert.equal(args.mime, "image/png");
        assert.equal(args.data, png);
        current = png;
        return {link};
      case "registerPath":
        if (args.path !== "/config/pixel.png") throw Error("Package image path rejected");
        current = png;
        return {link};
      case "openRegistered":
        if (!current || args.link !== link) throw Error("Unknown or released image link");
        return {id};
      case "size":
      case "export":
      case "release":
        if (!current || args.id !== id) throw Error("Unknown or released image");
        if (args.op === "size") return {width:1, height:1};
        if (args.op === "export") return {data:current};
        current = undefined;
        return {ok:true};
      default: throw Error("Unexpected image request");
    }
  }}});
  const run = source => vm.runInContext(source, sandbox);
  run(`
    const spec={id:"fixture",version:${JSON.stringify(version)},tools:[{entry:"image.js",name:"run",env:[]}]};
    const factories=Object.create(null);
    ${scripts}
    factories["image.js"]=function(module,exports){ exports.run=({action})=>action(); };
  `);
  return {run, requests};
}

test("native image registration returns synchronous links consumed by the Jimp facade", async () => {
  for (const version of ["1.0.0", "1.0.1", "1.1.0", "1.2.0"]) {
    const {run, requests} = guest(version);
    const result = await run(`invoke(0,{action:async()=>{
      const first=NativeInterface.registerImageFromBase64(${JSON.stringify(png)}, "image/png");
      const second=NativeInterface.registerImageFromPath("/config/pixel.png");
      const image=await Jimp.read(second);
      const content=await image.getBase64(Jimp.MIME_PNG);
      const width=await image.getWidth();
      await image.release();
      const released=await Jimp.read(second).then(()=>false,()=>true);
      return {first,second,content,width,released};
    }})`);
    assert.deepEqual(JSON.parse(JSON.stringify(result)), {first:link,second:link,content:png,width:1,released:true});
    assert.deepEqual(requests.map(({op})=>op),
      ["registerBase64", "registerPath", "openRegistered", "export", "size", "release", "openRegistered"]);
    assert.equal(run('NativeInterface.registerImageFromPath("/config/pixel.png")'), "");
    await assert.rejects(run(`Jimp.read(${JSON.stringify(link)})`), /No active image invocation/);
    assert.equal(requests.length, 7);
  }
});

test("native image registration rejects bad inputs and has no bridge access during package registration", async () => {
  const {run, requests} = guest("1.2.0");
  const result = await run(`invoke(0,{action:async()=>{
    const foreign=NativeInterface.registerImageFromPath("/external/pixel.png");
    const long=NativeInterface.registerImageFromBase64("A".repeat(2 * 1024 * 1024),"image/png");
    const type=NativeInterface.registerImageFromBase64(3,"image/png");
    const extra=NativeInterface.registerImageFromPath("/config/pixel.png",true);
    const forged=await Jimp.read(${JSON.stringify(link)}).then(()=>false,()=>true);
    return [foreign,long,type,extra,forged].join("|");
  }})`);
  assert.equal(result, "||||true");
  run("registering=true");
  assert.equal(run(`NativeInterface.registerImageFromBase64(${JSON.stringify(png)}, "image/png")`), "");
  assert.deepEqual(requests.map(({op})=>op), ["registerPath", "openRegistered"]);
});
