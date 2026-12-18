const assert = require("node:assert/strict");
const test = require("node:test");
const vm = require("node:vm");

const {scripts: sources} = require("./runtime-scripts.cjs");
const json = value=>JSON.parse(JSON.stringify(value));

function guest(version = "1.2.0", main = "exports.registerToolPkg=()=>{};", nativeBridge, calculate = ()=>({result:42})) {
  const requests = [];
  const sandbox = vm.createContext({
    console, setTimeout,
    host: {getPluginId:()=>"fixture.host",getConfig:()=>null},
    muse:{bridge(action, input) {
      const params = json(input);
      requests.push({action,params});
      if (action === "toolpkg_native_ui") {
        if (!nativeBridge) throw Error("Select the plugin test page before requesting UI access");
        return nativeBridge(params);
      }
      if (action === "toolpkg_context") return {language:"en",callId:"fixture"};
      if (action === "toolpkg_calc" && params.expression === "6*7") return calculate();
      if (action === "toolpkg_public_app") return {packageName:"fixture.host",versionName:"3",versionCode:7};
      if (action === "tool_invoke" && params.name === "fixture_progress" && params.bufferProgress) {
        return {output:'{"receipt":"done"}',intermediate:["first","second"]};
      }
      if (action === "tool_invoke" && params.name === "open_app") throw Error("Foreground chat tool approval required");
      if (["toolpkg_memory", "toolpkg_memory_write"].includes(action)) throw Error("Memory requires a chat tool entry");
      throw Error("Unexpected host action: " + action);
    }}
  });
  const run = code=>vm.runInContext(code,sandbox);
  run(`
    const spec={id:"fixture",main:"main.js",version:${JSON.stringify(version)},exports:[],templates:[],tools:[
      {owner:"demo",name:"run",alias:"run_alias",entry:"tool.js",env:[]},
      {owner:"demo",name:"child",alias:"child_alias",entry:"tool.js",env:[]}
    ]};
    const factories=Object.create(null);
    ${sources}
    factories["main.js"]=function(module,exports,require) { ${main} };
    factories["tool.js"]=function(module,exports,require) {
      exports.run=({code})=>code();
      exports.child=({n})=>{
        sendIntermediateResult({n});
        sendIntermediateResult("next");
        complete({total:n+1});
      };
    };
  `);
  return {run, requests};
}

const page = {
  packageName:"fixture.synthetic", activityName:"Example",
  uiElements:{className:"Screen",text:"  Screen title  ",children:[
    {className:"Panel",children:[
      {className:"Button",text:"Open",contentDesc:"Open item",resourceId:"fixture:id/go",bounds:"[10,20][31,41]",isClickable:true},
      {className:"Label",text:"  "}, {className:"Label",text:"row"},
      {className:"Label",text:"ROW",bounds:"[10,10][1,1]"}
    ]}, {className:"Decoration"}
  ]}
};

for (const version of ["1.0.0", "1.0.1", "1.1.0", "1.2.0"]) {
  test(`UINode.toFormattedString uses only the captured page tree at API ${version}`, () => {
    const {run,requests} = guest(version);
    const output = run(`(()=>{
      const source={packageName:"fixture.synthetic",activityName:"Page",uiElements:{className:"Root",children:[
        {className:"Button",text:"line\\nnext",isClickable:true}, {className:"Decoration"}
      ]}};
      const root=UINode.fromPageInfo(source);
      source.packageName="changed";
      source.uiElements.children[0].text="changed";
      root.toTreeString=()=>{ throw Error("method override called"); };
      return [root.toFormattedString(), typeof root.children[0].toFormattedString, typeof new UINode({}).toFormattedString];
    })()`);
    assert.deepEqual(json(output), [
      'fixture.synthetic / Page\nRoot\n  Button text="line\\nnext" clickable=true', "undefined", "undefined"
    ]);
    assert.deepEqual(requests, []);
  });
}

test("UI snapshots preserve nodes, parent identity, bounds, criteria and formatted output", async () => {
  const {run,requests} = guest();
  const value = await run(`(async()=>{
    const source=${JSON.stringify(page)};
    const root=UINode.fromPageInfo(await Tools.UI.getPageInfo(source));
    source.uiElements.children[0].children[0].text="Changed";
    const open=root.find({text:"open",clickable:true,caseSensitive:false});
    const rows=root.findAllByText("row",{caseSensitive:false});
    return {
      same:open===root.findById("id/go") && open===root.findClickable()[0] && open===root.findByClass("Button"),
      parent:open.parent===root.children[0] && open.closest({className:"Screen"})===root,
      path:open.path,coords:open.centerPoint,rows:rows.length,invalidBounds:rows[1].centerPoint===undefined,
      shallow:root.find({text:"Open"},false)===undefined,
      text:root.allTexts(),withBlank:root.allTexts(true,false),all:root.toTree(),filtered:root.toFormattedString(),
      descendantOnly:root.find({className:"Screen"})===undefined && root.hasText("screen",false),
      described:root.findByContentDesc("Open item")===open, equal:open.equals(new UINode({resourceId:"fixture:id/go"})),
    };
  })()`);
  assert.equal(value.same,true);
  assert.equal(value.parent,true);
  assert.equal(value.path,"  Screen title  /Panel[0]/fixture:id/go");
  assert.deepEqual(json(value.coords),{x:20,y:30});
  assert.equal(value.rows,2);
  assert.equal(value.invalidBounds,true);
  assert.equal(value.shallow,true);
  assert.deepEqual(json(value.text),["Screen title","Open","row","ROW"]);
  assert.deepEqual(json(value.withBlank),["Screen title","Open","","row","ROW"]);
  assert.match(value.all,/Decoration/);
  assert.doesNotMatch(value.filtered,/Decoration/);
  assert.match(value.filtered,/fixture.synthetic \/ Example/);
  assert.ok(value.descendantOnly && value.described && value.equal);
  assert.throws(()=>run("new UINode({children:[undefined]})"),/oversized UI snapshot/);
  assert.throws(()=>run("new UINode({}).find({prototype:'x'})"),/Unknown UI selector/);
  assert.deepEqual(requests,[]);
});

test("screen actions, scrolling, sensitive reads and raw Android commands explicitly reject", async () => {
  const {run,requests} = guest();
  for (const expression of [
    "Tools.UI.captureScreenshot()", "Tools.UI.swipe(0,0,0,100)",
    "toolCall('ui','swipe',{})", "toolCall('run_ui_subagent',{})", "toolCall('execute_shell',{})",
    "new Intent('android.intent.action.VIEW').sendBroadcast()", "new PackageManager().install('x.apk')",
    "new Android().createContentProvider('content://fixture/items').query()", "new AdbExecutor().executeAdb('devices')"
  ]) await assert.rejects(run(expression),/Unavailable host capability/,expression);
  await assert.rejects(run("Tools.UI.scroll('down')"),/Read the current approved/);
  await assert.rejects(run("Tools.UI.clickElement({text:'Open'})"),/Read the current approved/);
  await assert.rejects(run("new UINode({bounds:'[0,0][20,20]'}).clickAndWait()"),/Only a node from the approved/);
  await assert.rejects(run("UINode.findAndWait({text:'Open'})"),/No matching visible/);
  assert.deepEqual(requests,[]);
  await assert.rejects(run("Tools.UI.getPageInfo()"),/Select the plugin test page/);
  assert.deepEqual(requests,[{action:"toolpkg_native_ui",params:{op:"read"}}]);
});

test("NativeInterface returns synchronous JSON and actual package-tool callbacks in all four versions", async () => {
  for (const version of ["1.0.0","1.0.1","1.1.0","1.2.0"]) {
    const {run,requests} = guest(version);
    const receipts = await run(`invoke(0,{code:async()=>{
      const messages=[];
      window.progress=(value,error)=>messages.push([JSON.parse(value),error]);
      const calculate=JSON.parse(NativeInterface.callTool("default","calculate",'{"expression":"6*7"}'));
      const malformed=JSON.parse(NativeInterface.callTool("default","calculate","[]"));
      const foreign=await new Promise(resolve=>{
        window.alien=(value,error)=>resolve([JSON.parse(value),error]);
        NativeInterface.callToolAsync("alien","unknown","child",'{"n":3}');
      });
      const finish=await new Promise(resolve=>{
        window.done=(value,error)=>resolve([JSON.parse(value),error]);
        NativeInterface.callToolAsyncStreaming("done","progress","demo","child",'{"n":5}');
      });
      return {messages,finish,calculate,malformed,foreign,
        config:NativeInterface.getPluginConfigDir(" fixture "),foreignDir:NativeInterface.getPluginConfigDir("other"),
        code:JSON.parse(NativeInterface.javaListLoadedCodePaths()),clazz:NativeInterface.javaClassExists("java.util.Date"),
        handle:JSON.parse(NativeInterface.javaGetCurrentActivity())};
    }})`);
    assert.equal(receipts.calculate.data.result,42);
    assert.equal(receipts.malformed.success,false);
    assert.equal(receipts.foreign[1],true);
    assert.deepEqual(json(receipts.messages),[[{success:true,data:{n:5}},false],[{success:true,data:"next"},false]]);
    assert.deepEqual(json(receipts.finish),[{success:true,data:{total:6}},false]);
    assert.equal(receipts.config,"/config");
    assert.equal(receipts.foreignDir,"");
    assert.deepEqual(json(receipts.code),{success:true,data:[]});
    assert.equal(receipts.clazz,true);
    assert.equal(receipts.handle.success,false);
    assert.deepEqual(requests.map(it=>it.action),["toolpkg_calc"]);
  }
});

test("NativeInterface rechecks payload, scope and live host refusal before reporting a result", async () => {
  let approved = true;
  const {run,requests} = guest("1.2.0", undefined, undefined, ()=>{
    if (!approved) throw Error("Missing permission: host.tool.invoke");
    return {result:42};
  });
  const sync = (name, params) => run(`invoke(0,{code:()=>JSON.parse(
    NativeInterface.callTool("",${JSON.stringify(name)},${JSON.stringify(params)})
  )})`);
  const callback = (type, name, params = "{}") => run(`invoke(0,{code:()=>new Promise(resolve=>{
    window.done=(value,failed)=>resolve({receipt:JSON.parse(value),failed});
    NativeInterface.callToolAsync("done",${JSON.stringify(type)},${JSON.stringify(name)},${JSON.stringify(params)});
  })})`);
  const params = '{"expression":"6*7"}';
  assert.equal((await sync("calculate",params)).data.result,42);
  const accepted = await callback("","calculate",params);
  assert.equal(accepted.failed,false);
  assert.equal(accepted.receipt.data.result,42);
  approved = false;
  const revoked = await sync("calculate",params);
  assert.deepEqual(json(revoked),{success:false,message:"Missing permission: host.tool.invoke"});
  const denied = await callback("","calculator",params);
  assert.deepEqual(json(denied),{failed:true,receipt:{success:false,message:"Missing permission: host.tool.invoke"}});
  for (const [type,name] of [["","screen_read"],["ui","get_page_info"],["","read_file"],["other:demo","child"]]) {
    const result = await callback(type,name);
    assert.equal(result.failed,true);
    assert.equal(result.receipt.success,false);
    assert.equal(Object.hasOwn(result.receipt,"data"),false);
  }
  for (const invalid of ['{"expression":"6*7","extra":true}','{"expression":42}', '{"expression":" "}']) {
    assert.deepEqual(json(await sync("calculate",invalid)),{success:false,message:"Invalid calculator expression"});
  }
  assert.equal((await sync("screen_read","{}")).success,false);
  await assert.rejects(run(`invoke(0,{code:()=>NativeInterface.callToolAsync(
    "setTimeout","","calculate",'${params}'
  )})`),/Missing guest callback/);
  assert.deepEqual(requests.map(it=>it.action),Array(4).fill("toolpkg_calc"));

  const failedResult = guest("1.2.0", undefined, undefined, ()=>({}));
  const result = await failedResult.run(`invoke(0,{code:()=>JSON.parse(NativeInterface.callTool(
    "","calculate",'${params}'
  ))})`);
  assert.deepEqual(json(result),{success:false,message:"Calculation failed"});
});

test("package tools keep intermediate callbacks scoped and host receipts deliver buffered order", async () => {
  const {run,requests} = guest();
  const data = await run(`invoke(0,{code:async()=>{
    const events=[];
    const options={onIntermediateResult:value=>events.push(value)};
    const local=await toolCall('fixture:demo:child',{n:4},options);
    const host=await toolCall('fixture_progress',{},options);
    const together=await Promise.allSettled([
      toolCall('demo','child',{n:8},options),toolCall('child_alias',{n:9},options)
    ]);
    return {events,local,host,states:together.map(item=>item.status)};
  }})`);
  assert.deepEqual(json(data),{
    events:[{n:4},"next","first","second",{n:8},"next"],local:{total:5},host:{receipt:"done"},
    states:["fulfilled","rejected"]
  });
  assert.deepEqual(requests,[{action:"tool_invoke",params:{name:"fixture_progress",arguments:{},bufferProgress:true}}]);
});

test("Native registration resolves signed Main exports and retains lifecycle gates", async () => {
  const main = `
    exports.hook=event=>({id:event.hookId,phase:event.eventName,tool:event.eventPayload.toolName,ok:event.eventPayload.success});
    exports.registerToolPkg=()=>NativeInterface.registerToolPkgToolLifecycleHook('{"id":"progress","function":"hook"}');
  `;
  const {run,requests} = guest("1.0.0", main);
  await run("register(true)");
  const data = await run('notify("ToolLifecycleHook","tool_execution_result",{toolName:"calculate",success:true})');
  assert.deepEqual(json(data),[{id:"progress",phase:"tool_execution_result",tool:"calculate",ok:true}]);
  assert.throws(()=>run("NativeInterface.registerToolPkgToolLifecycleHook('{}')"),/Registration session/);
  assert.deepEqual(requests,[]);
  const register = method=>`exports.hook=()=>{}; exports.registerToolPkg=()=>NativeInterface.${method}('{"id":"hook","function":"hook"}');`;
  await assert.rejects(guest("1.0.0",register("registerToolPkgChatRuntimeHook")).run("register(true)"),/requires ToolPkg API 1.0.1/);
  await guest("1.0.1",register("registerToolPkgChatRuntimeHook")).run("register(true)");
  await assert.rejects(guest("1.2.0",main.replace('"function":"hook"','"function":"../hook"')).run("register(true)"),/named Main module export/);
});

test("NativeInterface registers only owned definitions and keeps diagnostics out of the host bridge", async () => {
  const main = `
    exports.handle=()=>{};
    exports.registerToolPkg=()=>{
      NativeInterface.registerToolPkgToolboxUiModule('{"id":"toolbox","screen":"screen.js"}');
      NativeInterface.registerToolPkgAppLifecycleHook('{"id":"lifecycle","function":"handle","event":"app_start"}');
      NativeInterface.registerToolPkgMessageProcessingPlugin('{"id":"processing","function":"handle"}');
      NativeInterface.registerToolPkgXmlRenderPlugin('{"id":"render","function":"handle","tag":"fixture"}');
      NativeInterface.registerToolPkgInputMenuTogglePlugin('{"id":"toggle","function":"handle"}');
      NativeInterface.registerToolPkgChatInputHook('{"id":"input","function":"handle"}');
      NativeInterface.registerToolPkgChatMessageHook('{"id":"message","function":"handle"}');
      NativeInterface.registerToolPkgChatMessageMenuItem('{"id":"menu","function":"handle","title":"Fixture"}');
      NativeInterface.registerToolPkgChatRuntimeHook('{"id":"runtime","function":"handle"}');
    };
  `;
  const {run,requests} = guest("1.0.1",main);
  run('factories["screen.js"]=(module,exports)=>{exports.default=()=>{};}');
  await run("register(true)");
  assert.deepEqual(json(run("Array.from(registrations.values(), item=>item.id)")),
    ["toolbox","lifecycle","processing","render","toggle","input","message","menu","runtime"]);
  assert.deepEqual(json(run('getItem("ToolboxUiModule","toolbox").screen')),["screen.js","default"]);
  assert.equal(run('getItem("ChatMessageMenuItem","menu").function===moduleFunction("main.js","handle")'),true);

  const logs = run(`
    const nativeLogs=[];
    globalThis.console=Object.fromEntries(["info","error","log"].map(level=>[level,(...args)=>nativeLogs.push([level,...args])]));
    NativeInterface.logInfo("ready");
    NativeInterface.logError("fixture error");
    NativeInterface.logDebug("fixture detail","data");
    NativeInterface.reportError("Fixture","fixture report",-1,"stack");
    nativeLogs;
  `);
  assert.deepEqual(json(logs),[["info","ready"],["error","fixture error"],["log","fixture detail","data"],
    ["error","Fixture fixture report -1 stack"]]);
  assert.throws(()=>run("NativeInterface.reportError('Fixture','bad',1.5,'stack')"),/Expected error type/);
  assert.throws(()=>run("NativeInterface.registerToolPkgChatMessageHook('{}')"),/Registration session/);
  assert.deepEqual(requests,[]);
});

test("Android data is chainable, public metadata scoped, and activity delegation narrowed", async () => {
  const {run,requests} = guest();
  const metadata = await run(`(async()=>{
    const android=new Android();
    const intent=android.createIntent("android.intent.action.VIEW").setComponent("fixture.target",".Demo")
      .setData("https://fixture.invalid/page").setType("text/plain").addCategory("category").addCategory("category")
      .putExtra("payload",["example",3,true]).addFlag(0x10000000);
    const categories=intent.getCategories();
    categories.push("other");
    return {categories:intent.getCategories(),extras:intent.extras,flags:intent.flags,
      info:await android.packageManager.getInfo("fixture.host"),packages:await android.packageManager.getList()};
  })()`);
  assert.deepEqual(json(metadata),{categories:["category"],extras:{payload:["example",3,true]},flags:["268435456"],
    info:{packageName:"fixture.host",versionName:"3",versionCode:7,permissions:[],activities:[],services:[]},
    packages:["fixture.host"]});
  await assert.rejects(run('new PackageManager().isInstalled("fixture.other")'),/limited to the host/);
  await assert.rejects(run('toolCall("start_app",{package_name:"fixture.target"})'),/Foreground chat tool approval required/);
  assert.throws(()=>run('new Intent().putExtra("object",{nested:true})'),/must be scalar data/);
  run(`
    const nav=[];
    System.startApp = async (pkg,activity)=>{ nav.push({pkg,activity});return {success:true,packageName:pkg}; };
    System.intent = async options=>{ nav.push(options); return {action:options.action,type:'activity',result:'submitted'}; };
  `);
  await assert.rejects(run('new Intent("android.intent.action.VIEW").setData("https://fixture.invalid").start()'),/outside the approved/);
  const app = await run('new Intent(androidMainAction).setComponent("fixture.target",".Demo").addCategory(androidLauncherCategory).start()');
  const setting = await run('toolCall("android","execute_intent",{action:"android.settings.SETTINGS"})');
  assert.equal(app.result,"submitted");
  assert.equal(app.package_name,"fixture.target");
  assert.equal(setting.type,"activity");
  assert.deepEqual(json(run("nav")),[{pkg:"fixture.target",activity:".Demo"},{action:"android.settings.SETTINGS",type:"activity"}]);
  const launches = requests.filter(it=>it.action==="tool_invoke");
  assert.deepEqual(launches.map(it=>it.params),[{name:"open_app",arguments:{packageName:"fixture.target"}}]);
  assert.ok(requests.filter(it=>it.action!=="tool_invoke").every(it=>it.action==="toolpkg_public_app"));
});

test("memory aliases require the separately scoped memory bridge", async () => {
  const {run,requests} = guest();
  for (const name of ["query_memory","link_memories","query_memory_links"]) {
    await assert.rejects(run(`toolCall("${name}",{query:"item"})`),/Memory requires a chat tool entry/);
  }
  assert.deepEqual(requests.map(it=>[it.action,it.params.method]),[
    ["toolpkg_memory","query"],["toolpkg_memory_write","link"],["toolpkg_memory","queryLinks"]
  ]);
});

test("approved page nodes carry their observation privately and consume it on click or scroll", async () => {
  let version = 0;
  let index = 0;
  let decline = false;
  const {run,requests} = guest("1.2.0",undefined, params=>{
    if (params.op === "read") {
      version++;
      return {packageName:"fixture.host",activityName:"ToolPkgTestPanel",version:"v"+version,
        uiElements:{className:"List",children:[{className:"Button",resourceId:"control-"+index,
          text:"Control "+index,handle:"h"+version,isClickable:true}]}};
    }
    assert.equal(params.version,"v"+version);
    if (decline) throw Error("UI operation was not approved");
    if (params.op === "click") assert.equal(params.node,"h"+version);
    if (params.op === "down") index++;
    return {actionType:params.op === "click"?"click":"scroll",observationValid:false};
  });
  await run("globalThis.first=awaitablePage(); function awaitablePage(){return Tools.UI.getPageInfo();}");
  await run("globalThis.saved=first.then(page=>UINode.fromPageInfo(page).children[0]); saved");
  await assert.rejects(run("saved.then(node=>new UINode(node.rawNode).click())"),/Only a node from the approved/);
  const click = await run('toolCall("ui","click_element",{resourceId:"control-0"})');
  assert.equal(click.observationValid,false);
  await assert.rejects(run("saved.then(node=>node.click())"),/Read the current approved/);
  await run('toolCall("get_page_info")');
  const scroll = await run('toolCall("ui","scroll",{direction:"down"})');
  assert.equal(scroll.actionType,"scroll");
  assert.equal(await run("UINode.getCurrentPage().then(root=>root.children[0].text)"),"Control 1");
  decline = true;
  await assert.rejects(run("Tools.UI.clickElement({text:'Control 1'})"),/not approved/);
  await assert.rejects(run("Tools.UI.scroll('up')"),/Read the current approved/);
  assert.deepEqual(requests.map(it=>it.params),[
    {op:"read"},{op:"click",version:"v1",node:"h1"},{op:"read"},{op:"down",version:"v2"},
    {op:"read"},{op:"click",version:"v3",node:"h3"}
  ]);
});
