const assert = require("node:assert/strict");
const test = require("node:test");
const vm = require("node:vm");

const {scripts} = require("./runtime-scripts.cjs");

function guest(version, bridge) {
  const requests = [];
  const realm = vm.createContext({
    muse: {bridge(action, input) {
      const args = JSON.parse(JSON.stringify(input));
      requests.push({action, args});
      return bridge(action, args);
    }},
  });
  vm.runInContext(`
    const spec={id:"fixture.device",main:"main.js",version:${JSON.stringify(version)},tools:[],exports:[]};
    const factories=Object.create(null);
    ${scripts}
  `, realm);
  return {run: code => vm.runInContext(code, realm), requests};
}

for (const version of ["1.0.0", "1.0.1", "1.1.0", "1.2.0"]) {
  test(`device module shapes and result decoder at API ${version}`, async () => {
    const {run,requests} = guest(version, (action,args) => {
      if (action === "toolpkg_tasker") return "Tasker acknowledged";
      if (action === "toolpkg_music") return {state: args.op === "pause" ? "paused" : "playing", positionMs: 250};
      if (action === "toolpkg_ffmpeg") return {engine: "android", returnCode: 0, videoStreams: [], audioStreams: []};
      if (action === "toolpkg_android_setting") return {namespace:"system", setting:args.setting, value:"120"};
      throw Error("Unexpected action " + action);
    });
    assert.equal(await run('Tools.Tasker.triggerEvent({task_type:"fixture",args_json:JSON.stringify({x:1})})'), "Tasker acknowledged");
    await run('Tools.System.music.play({source:"/temp/a.wav",sourceType:"path"})');
    const play = await run('Tools.System.music.playQueue({items:[{source:"/temp/a.wav",sourceType:"path"}],startIndex:"0"})');
    assert.equal(play.state, "playing");
    assert.equal(JSON.parse(play.toString()).positionMs, 250);
    assert.equal((await run("Tools.System.music.pause()")).state, "paused");
    await run("Tools.System.music.resume()");
    await run("Tools.System.music.seek(1000)");
    await run("Tools.System.music.setVolume(0.5)");
    await run("Tools.System.music.status()");
    await run("Tools.System.music.stop()");
    await run("Tools.System.music.close()");
    assert.equal((await run("Tools.FFmpeg.info()")).engine, "android");
    assert.equal((await run('Tools.FFmpeg.convert("a.wav","b.wav",{audio_codec:"pcm"})')).returnCode, 0);
    assert.equal((await run('Tools.System.getSetting("screen_brightness")')).value, "120");
    assert.deepEqual(requests.map(r => r.args.op).filter(Boolean),
      ["play","playQueue","pause","resume","seek","setVolume","status","stop","close","info","convert"]);
    assert.deepEqual(requests.find(r => r.args.op === "convert").args,
      {op:"convert",inputPath:"a.wav",outputPath:"b.wav",options:{audio_codec:"pcm"}});
  });
}

test("settings and app jumps use the existing host approval route and require a structured launch receipt", async () => {
  const {run,requests} = guest("1.2.0", (action,args) => {
    assert.equal(action,"tool_invoke");
    return JSON.stringify(args.name === "open_app"
      ? {packageName:args.arguments.packageName,success:true,operationType:"start"}
      : {type:"activity",action:"android.settings.DISPLAY_SETTINGS"});
  });
  assert.equal((await run('Tools.System.startApp("com.fixture",".Launcher")')).operationType, "start");
  assert.equal((await run('Tools.System.intent({action:"android.settings.DISPLAY_SETTINGS"})')).type, "activity");
  await run('Tools.System.openSettings("display")');
  assert.deepEqual(requests.map(r=>r.args), [
    {name:"open_app",arguments:{packageName:"com.fixture",activity:".Launcher"}},
    {name:"open_system_setting",arguments:{category:"display"}},
    {name:"open_system_setting",arguments:{category:"display"}},
  ]);
  const denied = guest("1.2.0", () => '{"success":false,"error":"Denied"}');
  await assert.rejects(denied.run('Tools.System.startApp("com.fixture")'), /Denied/);
  const ambiguous = guest("1.2.0", () => "request queued");
  await assert.rejects(ambiguous.run('Tools.System.startApp("com.fixture")'), /launch was not confirmed/);
});

test("unsafe requests fail and a missing Tasker receipt propagates", async () => {
  const {run,requests} = guest("1.2.0", () => { throw Error("No reply from Tasker"); });
  await assert.rejects(run('Tools.FFmpeg.execute("-version")'), /FFmpeg command execution/);
  await assert.rejects(run('Tools.System.sendBroadcast({action:"fixture"})'), /Arbitrary broadcasts/);
  await assert.rejects(run('Tools.System.intent({action:"android.settings.SETTINGS",type:"service"})'), /allowlisted/);
  await assert.rejects(run('Tools.System.intent({action:"android.settings.SETTINGS",extras:{a:"b"}})'), /allowlisted/);
  await assert.rejects(run('Tools.System.setSetting("screen_brightness","42")'), /Android setting writes/);
  assert.equal(requests.length, 0);
  await assert.rejects(run('Tools.Tasker.triggerEvent({task_type:"fixture"})'), /No reply from Tasker/);
  assert.deepEqual(requests, [{action:"toolpkg_tasker",args:{task_type:"fixture"}}]);
});
