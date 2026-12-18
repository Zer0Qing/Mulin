const assert = require("node:assert/strict");
const test = require("node:test");
const vm = require("node:vm");
const {names, scripts} = require("./runtime-scripts.cjs");

function guest(main, {version = "1.2.0", bluetooth, bridge, chat} = {}) {
  const requests = [];
  const config = new Map();
  let workflows = {revision: 0, flows: []};
  const runtime = vm.createContext({
    console: {warn() {}}, setTimeout,
    host: { getConfig: key => config.get(key) ?? null },
    muse: {
      bridge(action, input) {
        const args = JSON.parse(JSON.stringify(input));
        requests.push({action, args});
        if (action === "toolpkg_context") return {language: "en", callId: "fixture"};
        const receipt = bridge?.(action, args);
        if (receipt !== undefined) return receipt;
        if (action === "toolpkg_bluetooth" && bluetooth) return bluetooth(args);
        if (action === "toolpkg_chat") {
          if (chat) return JSON.parse(JSON.stringify(chat(args)));
          if (args.op === "cards") return {totalCount:1,cards:[{id:"card",name:"Fixture"}]};
          return {currentChatId:"current",chats:[{id:"current",title:"Current",characterCardId:"card"}]};
        }
        if (action === "tool_invoke" && args.name === "fixture_rejected") return '{"success":false,"error":"Denied"}';
        if (action === "toolpkg_model") return {text: "fixture model"};
        if (action === "toolpkg_progress") return {ok: true};
        if (action === "toolpkg_files" && args.op === "mkdir") return {path:args.path};
        if (action === "toolpkg_config") {
          for (const [key,value] of Object.entries(args.values)) {
            if (value === null) config.delete(key);
            else config.set(key, JSON.stringify(value));
          }
          return {ok: true};
        }
        if (action.startsWith("toolpkg_settings_")) {
          if (args.method === "readEnvironmentVariable") {
            const value = config.has(args.key) ? JSON.parse(config.get(args.key)) : null;
            return {key:args.key,value,exists:value!=null};
          }
          if (args.method === "writeEnvironmentVariable") {
            if (args.key === "rejected") throw Error("Declined");
            const value = args.value.trim() || null;
            if (value === null) config.delete(args.key);
            else config.set(args.key, JSON.stringify(value));
            return {key:args.key,exists:value!=null,redacted:true,cleared:value==null,success:true,updated:true};
          }
          if (args.method === "testModelConfigConnection") throw Error("Permission revoked");
          if (args.method === "restartMcpWithLogs") {
            const successCount = args.timeoutMs === "12000" ? 1 : 0;
            return {successCount,failedCount:1-successCount,timedOut:successCount === 0,plugins:[],extraLogs:{}};
          }
          return {method:args.method};
        }
        if (action === "toolpkg_workflows") {
          if (args.op === "write") workflows = {revision: workflows.revision + 1, flows: args.flows};
          return JSON.parse(JSON.stringify(workflows));
        }
        throw Error("Unexpected bridge " + action);
      },
    },
  });
  vm.runInContext(`
    const spec={id:"test.fixture",main:"main.js",version:${JSON.stringify(version)},exports:[],tools:[],templates:[]};
    const factories=Object.create(null);
    ${scripts}
    factories["main.js"]=function(module,exports,require){
      ${main}
    };
  `, runtime);
  const invoke = async args => JSON.parse(JSON.stringify(await vm.runInContext(
    "dispatch(" + JSON.stringify(args) + ")", runtime)));
  return {invoke, requests, run: expr => vm.runInContext(expr,runtime)};
}

test("Chat.call preserves explicit routing and normalizes only legacy user turns", async () => {
  const {run, requests} = guest("", {version: "1.0.1"});
  await run('Chat.call({functionType:"translation",turns:[{kind:"USER",content:"official"}],recordTokenUsage:true})');
  await run('Chat.call({turns:[{role:"user",content:"legacy"}]})');
  await assert.rejects(run('Chat.call({turns:[{kind:"USER",content:"missing function"}]})'), /function type required/);
  await assert.rejects(run('Chat.call({turns:[{role:"system",content:"invalid legacy"}]})'), /function type required/);
  await assert.rejects(run('Chat.call({turns:[{role:"user",kind:"SYSTEM",content:"mixed"}]})'), /function type required/);
  await assert.rejects(run('Chat.call({functionType:"",turns:[{role:"user",content:"blank route"}]})'), /function type required/);
  assert.deepEqual(requests, [
    {action:"toolpkg_model",args:{functionType:"TRANSLATION",turns:[{kind:"USER",content:"official"}],recordTokenUsage:true}},
    {action:"toolpkg_model",args:{turns:[{kind:"USER",content:"legacy"}]}},
  ]);
});

test("the production script order exposes four separate capability routes in the same guest", async () => {
  assert.deepEqual(names, [
    "environment", "binary", "workflow", "bluetooth", "modules", "terminal",
    "platform", "http", "wasm", "webview", "ui", "registration", "ui-node", "android-data", "native",
  ]);
  for (const version of ["1.0.0", "1.0.1", "1.1.0", "1.2.0"]) {
    const fixture = guest("", {version, bridge(action, args) {
      switch (action) {
        case "toolpkg_memory": throw Error("Memory requires a chat tool entry");
        case "toolpkg_bluetooth": return {ok:true, state:"on"};
        case "toolpkg_terminal": throw Error("TOOLPKG_TERMINAL:permission:Terminal permission required");
        case "toolpkg_data": return {value:"900150983cd24fb0d6963f7d28e17f72"};
        default: throw Error("Unexpected bridge " + action + " " + JSON.stringify(args));
      }
    }});
    await assert.rejects(fixture.run('toolCall("query_memory", {query:"fixture"})'), /chat tool entry/);
    assert.equal((await fixture.run('toolCall("get_bluetooth_state", {})')).state, "on");
    await assert.rejects(fixture.run('Tools.System.terminal.create("fixture")'), {code:"permission"});
    assert.equal(fixture.run('CryptoJS.MD5("abc").toString()'), "900150983cd24fb0d6963f7d28e17f72");
    assert.deepEqual(fixture.requests.map(({action}) => action), [
      "toolpkg_memory", "toolpkg_bluetooth", "toolpkg_terminal", "toolpkg_data",
    ]);
  }
});

test("Bluetooth APIs and tool aliases use a finite scoped bridge across all package versions", async () => {
  const target = "{serviceUuid:'service',characteristicUuid:'characteristic'}";
  const rows = [
    ["requestPermission()", "request_bluetooth_permission", "requestPermission"],
    ["getState()", "get_bluetooth_state", "getState"],
    ["requestEnable()", "request_enable_bluetooth", "requestEnable"],
    ["listBondedDevices()", "list_bluetooth_bonded_devices", "listBondedDevices"],
    ["scan({includeBle:true})", "scan_bluetooth_devices", "scan"],
    ["connect({address:'token'})", "bluetooth_connect", "connect"],
    ["listen()", "bluetooth_listen", "listen"],
    ["accept('handle','200')", "bluetooth_accept", "accept"],
    ["send('handle',{text:'x',op:'scan',sessionId:'foreign'})", "bluetooth_send", "send"],
    ["read('handle')", "bluetooth_read", "read"],
    ["sendAndRead('handle',{dataBase64:'eA=='})", "bluetooth_send_and_read", "sendAndRead"],
    ["close('handle')", "bluetooth_close", "close"],
    ["ble.connect({address:'token'})", "bluetooth_ble_connect", "ble.connect"],
    ["ble.discoverServices('handle',1000)", "bluetooth_ble_discover_services", "ble.discoverServices"],
    ["ble.readCharacteristic('handle'," + target + ")", "bluetooth_ble_read_characteristic", "ble.readCharacteristic"],
    ["ble.writeCharacteristic('handle',{..." + target + ",text:'x'})", "bluetooth_ble_write_characteristic", "ble.writeCharacteristic"],
    ["ble.writeAndReadCharacteristic('handle',{text:'x'})", "bluetooth_ble_write_and_read_characteristic", "ble.writeAndReadCharacteristic"],
    ["ble.subscribe('handle'," + target + ")", "bluetooth_ble_subscribe_characteristic", "ble.subscribe"],
    ["ble.readNotifications('handle','2')", "bluetooth_ble_read_notifications", "ble.readNotifications"],
  ];
  const blocked = new Set(["scan", "listen", "accept"]);
  for (const version of ["1.0.0", "1.0.1", "1.1.0", "1.2.0"]) {
    const fixture = guest("", {
      version,
      bluetooth(args) {
        if (blocked.has(args.op)) return {ok:false, code:"unsupported_operation", message:"Unavailable"};
        return {receipt:args.op};
      },
    });
    for (const [sdk, alias, op] of rows) {
      for (const expression of [
        "Tools.System.bluetooth." + sdk,
        "toolCall('" + alias + "',{session_id:'handle',data_base64:'eA==',characteristic_uuid:'characteristic'})",
      ]) {
        const returned = fixture.run(expression);
        if (blocked.has(op)) {
          await assert.rejects(returned, error => error.code === "unsupported_operation" && error.data.ok === false);
        } else {
          const result = await returned;
          assert.equal(result.receipt, op);
          assert.equal(result.toString(), JSON.stringify({receipt:op}));
        }
        assert.equal(fixture.requests.at(-1).action, "toolpkg_bluetooth");
        assert.equal(fixture.requests.at(-1).args.op, op);
      }
    }
    assert.ok(fixture.requests.filter(row => row.args.op === "send").every(row => row.args.sessionId === "handle"));
    const alias = fixture.requests.filter(row => row.args.op === "ble.readCharacteristic").at(-1).args;
    assert.equal(alias.characteristicUuid, "characteristic");
    assert.equal(alias.dataBase64, "eA==");
  }
});

test("read-only dispatches skip deferred setup and web callbacks skip mount effects", async () => {
  const fixture = `
    void Tools.Files.mkdir("/config/deferred");
    exports.screen = ctx => {
      const [,setStatus]=ctx.useState("webStatus","");
      return ctx.UI.WebView({
        html:"<p>fixture</p>",
        onStateChanged:value=>setStatus(value.status),
        onLoad:()=>Tools.Files.mkdir("/config/mounted")
      });
    };
    exports.probe = () => true;
    exports.registerToolPkg=()=>{
      ToolPkg.registerUiRoute({id:"route",route:"fixture",screen:exports.screen});
      ToolPkg.registerDesktopWidget({id:"widget",route:"fixture"});
      ToolPkg.registerMessageProcessingPlugin({id:"processor",function:exports.probe});
    };
  `;
  const readOnly = [
    {op:"catalog"}, {op:"widget",id:"widget"},
    {op:"estimatePrompt",event:{preparedHistory:[]}}, {op:"messageProcessing",probe:true}
  ];
  for (const args of readOnly) {
    const {invoke,requests} = guest(fixture);
    await invoke(args);
    assert.ok(requests.every(request=>request.action==="toolpkg_context"), args.op);
  }
  const opened = guest(fixture);
  const page = await opened.invoke({op:"open",key:"route:fixture"});
  assert.deepEqual(opened.requests.filter(request=>request.action==="toolpkg_files").map(request=>request.args.path),
    ["/config/deferred","/config/mounted"]);
  const web = guest(fixture);
  const updated = await web.invoke({op:"screen",route:"fixture",action:page.tree.events.onStateChanged,value:{status:"ready"}});
  assert.equal(updated.state.webStatus,"ready");
  assert.ok(web.requests.every(request=>request.action==="toolpkg_context"));
});

test("estimate hooks form their own ordered mutation chain", async () => {
  const {invoke} = guest(`
    exports.b = e => {
      if(e.eventName==="before_prepare_history") return e.eventPayload.chatHistory.slice(1);
    };
    exports.a = e => {
      if(e.eventName==="before_finalize_prompt") return "estimate";
    };
    exports.normal = e => {
      if(e.eventName==="before_finalize_prompt") return "send";
    };
    exports.registerToolPkg=()=>{
      ToolPkg.registerPromptEstimateHistoryHook({id:"history",function:exports.b});
      ToolPkg.registerPromptEstimateFinalizeHook({id:"result",function:exports.a});
      ToolPkg.registerPromptFinalizeHook({id:"actual",function:exports.normal});
    };
  `);
  const event = {preparedHistory:[
    {role:"system",content:"old",sourceIndex:0},
    {role:"user",content:"question",sourceIndex:1}
  ]};
  const estimate = await invoke({op:"estimatePrompt",event});
  assert.deepEqual(estimate.preparedHistory,[{role:"user",content:"estimate",sourceIndex:1}]);
  const actual = await invoke({op:"prompt",event});
  assert.deepEqual(actual.preparedHistory,[event.preparedHistory[0],{role:"user",content:"send",sourceIndex:1}]);
});

for (const version of ["1.0.0","1.0.1","1.1.0","1.2.0"]) {
  test(`chat management and streaming facade on API ${version}`, async () => {
    let index = 0;
    const receipt = {chatId:"room-fixture",message:"fixture question",aiResponse:"Hello world",sentAt:1,receivedAt:3};
    const snapshot = {id:"room-fixture",title:"QQ fixture",messageCount:2,createdAt:"2000",updatedAt:"2001"};
    const {run, requests} = guest("exports.registerToolPkg=()=>true;", {version, chat: args=>{
      switch (args.op) {
        case "startService": return {isConnected:true,connectionTime:1};
        case "create": return {chatId:snapshot.id,createdAt:1};
        case "rename": return {chatId:snapshot.id,title:args.title,updatedAt:2};
        case "switch": return {chatId:snapshot.id,chatTitle:snapshot.title,switchedAt:3};
        case "delete": return {chatId:snapshot.id,deletedAt:4};
        case "status": return {chatId:snapshot.id,state:"idle",isIdle:true,isProcessing:false};
        case "list": return {currentChatId:"source-fixture",chats:[
          {id:"source-fixture",title:"Source fixture",messageCount:1,createdAt:"1999",updatedAt:"1999"},
          snapshot
        ]};
        case "history":
          if (args.chatId !== snapshot.id) throw Error("Chat is outside the approved scope");
          return {chatId:args.chatId,start:args.start,end:args.end,messages:[]};
        case "send": return args.streaming ? {streamId:"receipt-token"} : receipt;
        case "next":
          assert.equal(args.streamId,"receipt-token");
          return [
            {event:{type:"start",chatId:snapshot.id}},
            {event:{type:"chunk",chunk:"Hello ",chunkIndex:0,receivedChars:6}},
            {event:{type:"chunk",chunk:"world",chunkIndex:1,receivedChars:11}},
            {receipt}
          ][index++];
        default: throw Error("Unexpected chat op " + args.op);
      }
    }});
    assert.equal((await run('Chat.startService({initial_mode:"BALL",keep_if_exists:true,timeout_ms:20000})')).isConnected,true);
    assert.equal((await run('Chat.createNew("fixture group",false,"card")')).chatId,snapshot.id);
    assert.equal((await run('Chat.updateTitle("room-fixture","QQ fixture")')).title,snapshot.title);
    assert.equal((await run('Chat.findChat({query:"room-fixture",match:"exact",index:0})')).chat.id,snapshot.id);
    assert.equal((await run('Chat.listChats({query:"fixture$",match:"regex",sort_by:"messageCount",limit:1})')).chats[0].id,snapshot.id);
    assert.equal((await run('Chat.listAll()')).totalCount,2);
    assert.equal((await run('Chat.agentStatus("room-fixture")')).state,"idle");
    assert.equal((await run('Chat.getMessagesRange("room-fixture",{order:"desc",start:200,end:205})')).start,200);
    await assert.rejects(run('Chat.getMessages("off-scope")'),/outside the approved scope/);
    const received = await run(`(async()=>{
      const events = [];
      const reply = await Chat.sendMessageStreaming("fixture question","room-fixture","card",undefined,{
        waifu:true,persist_turn:true,notify_reply:false,hide_user_message:false,disable_warning:true,timeout_ms:45000,
        onIntermediateResult:event=>events.push(event.type === "start" ? event.type : event.chunk)
      });
      return {events,reply};
    })()`);
    assert.deepEqual(Array.from(received.events),["start","Hello ","world"]);
    assert.equal(received.reply.aiResponse,receipt.aiResponse);
    assert.equal(typeof received.reply.toString,"function");
    assert.equal((await run('Chat.sendMessage("fixture question","room-fixture")')).receivedAt,3);
    assert.equal((await run('Chat.switchTo("room-fixture")')).chatId,snapshot.id);
    assert.equal((await run('Chat.deleteChat("room-fixture")')).deletedAt,4);
    assert.equal(requests.filter(item=>item.args.op==="send").length,2);
    assert.equal(requests.find(item=>item.args.streaming===true).args.disable_warning,true);
    if (version === "1.0.0") await assert.rejects(run('Chat.call({})'),/1.0.1/);
  });
}

test("chat callback failure cancels the owning stream without retrying the send", async () => {
  const {run, requests} = guest("", {chat: args=>{
    switch (args.op) {
      case "send": return {streamId:"unique-fixture"};
      case "next": return {event:{type:"start"}};
      case "cancel": return {cancelled:true};
      default: throw Error("Unexpected chat op");
    }
  }});
  await assert.rejects(run(`Chat.sendMessageStreaming("fixture",undefined,undefined,undefined,{
    onIntermediateResult:()=>{throw Error("callback fixture failure");}
  })`),/callback fixture failure/);
  assert.deepEqual(requests.filter(r=>r.action==="toolpkg_chat").map(r=>r.args.op),["send","next","cancel"]);
  assert.equal(requests.at(-1).args.streamId,"unique-fixture");
});

test("chat rejects a missing approval without producing progress or falling back", async () => {
  const {run, requests} = guest("", {chat: ()=>{throw Error("Chat approval is unavailable");}});
  await assert.rejects(run('Chat.sendMessageStreaming("fixture",undefined,undefined,undefined,{onIntermediateResult:()=>{}})'),
    /Chat approval is unavailable/);
  assert.deepEqual(requests.filter(r=>r.action==="toolpkg_chat").map(r=>r.args.op),["send"]);
});

test("input replacement is visible to the next hook and blocking short-circuits dispatch", async () => {
  const {invoke} = guest(`
    exports.first = () => "replacement";
    exports.stop = e => ({action:"block",message:e.eventPayload.text});
    exports.last = () => {throw Error("should not run");};
    exports.registerToolPkg=()=>{
      ToolPkg.registerChatInputHook({id:"z",function:exports.last});
      ToolPkg.registerChatInputHook({id:"b",function:exports.stop});
      ToolPkg.registerChatInputHook({id:"a",function:exports.first});
    };
  `);
  assert.deepEqual(await invoke({op:"event",kind:"ChatInputHook",name:"submit_requested",event:{text:"draft"}}),
    [{action:"block",message:"replacement"}]);
});

test("message processing probes in order and only the selected handler emits chunks", async () => {
  const {invoke,requests} = guest(`
    exports.skip = () => ({matched:false});
    exports.reply = e => {
      const p=e.eventPayload;
      if(p.probeOnly) return !p.executionId && p.messageContent==="fixture";
      sendIntermediateResult({chunk:p.executionId});
      return {text:"final"};
    };
    exports.registerToolPkg=()=>{
      ToolPkg.registerMessageProcessingPlugin({id:"a",function:exports.skip});
      ToolPkg.registerMessageProcessingPlugin({id:"b",function:exports.reply});
    };
  `);
  const event = {messageContent:"fixture"};
  const selected = await invoke({op:"messageProcessing",probe:true,event});
  assert.deepEqual(selected,{id:"b"});
  assert.equal(requests.length,0);
  assert.deepEqual(await invoke({op:"messageProcessing",id:selected.id,executionId:"once",event}),{text:"final"});
  assert.deepEqual(requests[0].args.value,{chunk:"once"});
});

test("provider keeps the official envelope and intermediate values", async () => {
  const {invoke,requests} = guest(`
    exports.models = () => ({models:[]});
    exports.send = e => {
      sendIntermediateResult({chunks:["one"," two"],usage:{output:2}});
      return {text:e.eventName + "/" + e.eventPayload.config.apiProviderType};
    };
    exports.registerToolPkg=()=>ToolPkg.registerAiProvider({
      id:"fixture",listModels:{function:exports.models},sendMessage:{function:exports.send}
    });
  `);
  assert.deepEqual(await invoke({op:"provider",id:"fixture",method:"sendMessage",event:{config:{}}}),
    {text:"toolpkg_ai_provider_send_message/fixture"});
  assert.deepEqual(requests.find(r=>r.action==="toolpkg_progress").args.value,{chunks:["one"," two"],usage:{output:2}});
});

test("workflow resolves reference dependencies and skips disconnected actions", async () => {
  const {run, requests} = guest("exports.registerToolPkg=()=>true;");
  const output = await run(`(async()=>{
    const flow=await Workflow.create("fixture","",[
      {id:"manual",type:"trigger",triggerType:"manual"},
      {id:"test",type:"condition",operator:"EQ",left:{nodeId:"source"},right:"abc"},
      {id:"source",type:"extract",mode:"CONCAT",source:"a",others:["bc"]},
      {id:"unreachable",type:"execute",actionType:"must_not_run"}
    ],[{sourceNodeId:"manual",targetNodeId:"test"}]);
    return Workflow.trigger(flow.id);
  })()`);
  assert.equal(output,"true");
  assert.equal(requests.some(r=>r.action==="tool_invoke"),false);
  assert.equal(requests.find(r=>r.args.op==="record").args.success,true);
});

test("environment writes trim values and clear private keys", async () => {
  const {run, requests} = guest("exports.registerToolPkg=()=>true;");
  const written = await run('SoftwareSettings.writeEnvironmentVariable(" mode "," enabled ")');
  assert.equal(written.exists,true);
  assert.equal(written.redacted,true);
  assert.equal("value" in written,false);
  assert.equal("requestedValue" in written,false);
  assert.equal(run('getEnv("mode")'),"enabled");
  assert.equal((await run('SoftwareSettings.readEnvironmentVariable("mode")')).value,"enabled");
  const cleared = await run('SoftwareSettings.writeEnvironmentVariable("mode")');
  assert.equal(cleared.cleared,true);
  assert.equal((await run('SoftwareSettings.readEnvironmentVariable("mode")')).exists,false);
  assert.deepEqual(requests.map(r=>[r.action,r.args.key,r.args.value]),[
    ["toolpkg_settings_write","mode"," enabled "],["toolpkg_settings_read","mode",undefined],
    ["toolpkg_settings_write","mode",""],
    ["toolpkg_settings_read","mode",undefined],
  ]);
  await assert.rejects(run('SoftwareSettings.writeEnvironmentVariable("rejected","fixture")'), /Declined/);
  assert.equal(run('getEnv("rejected")'), undefined);
  const toggle = guest(`
    exports.toggle=async ({eventPayload})=>{
      if(eventPayload.action==="toggle") await Tools.SoftwareSettings.writeEnvironmentVariable("mode","enabled");
      return {toggles:[{id:"switch",title:"Fixture",isChecked:getEnv("mode")==="enabled"}]};
    };
    exports.registerToolPkg=()=>ToolPkg.registerInputMenuTogglePlugin({id:"legacy",function:exports.toggle});
  `, {version:"1.0.0"});
  assert.equal((await toggle.invoke({op:"toggle",event:{action:"create"}})).toggles[0].checked,false);
  assert.equal((await toggle.invoke({op:"toggle",id:"legacy",event:{action:"toggle"}})).toggles[0].checked,true);
  assert.equal(toggle.requests.filter(r=>r.action==="toolpkg_config").length,1);
  assert.equal(toggle.requests.some(r=>r.action==="toolpkg_settings_write"),false);
  await assert.rejects(toggle.run('SoftwareSettings.writeEnvironmentVariable("rejected","outside toggle")'), /Declined/);
  const oldHost = guest("exports.registerToolPkg=()=>true;", {bridge: (action, args) =>
    action === "toolpkg_settings_write"
      ? {key:args.key,value:args.value.trim(),requestedValue:args.value,success:true}
      : undefined
  });
  const oldReceipt = await oldHost.run('SoftwareSettings.writeEnvironmentVariable("mode"," enabled ")');
  assert.equal("value" in oldReceipt,false);
  assert.equal(oldHost.run('getEnv("mode")'),"enabled");
});

test("SoftwareSettings keeps positional arguments and separates grants across API versions", async () => {
  for (const version of ["1.0.0","1.0.1","1.1.0","1.2.0"]) {
    const {run,requests} = guest("exports.registerToolPkg=()=>true;", {version});
    const created = await run('Tools.SoftwareSettings.createCharacterCard({name:"Local",attached_tag_ids:["demo"]})');
    assert.equal(created.method,"createCharacterCard");
    assert.equal(JSON.parse(created.toString()).method,"createCharacterCard");
    await run('Tools.SoftwareSettings.updateCharacterCard("card",{description:"Sample"})');
    await run('Tools.SoftwareSettings.exportCharacterCardToTavernJson("card")');
    await run('Tools.SoftwareSettings.setFunctionModelConfig("CHAT","config","3")');
    await run('Tools.SoftwareSettings.getSpeechServicesConfig()');
    await run('Tools.SoftwareSettings.listSandboxPackages()');
    await run('Tools.SoftwareSettings.setSandboxPackageEnabled("fixture","false")');
    await assert.rejects(run('Tools.SoftwareSettings.testModelConfigConnection("config",1)'), /Permission revoked/);
    await assert.rejects(run('Tools.SoftwareSettings.executeSandboxScriptDirect({source_code:"throw 1"})'), /declared tool/);
    assert.equal((await run('Tools.SoftwareSettings.restartMcpWithLogs("12000")')).successCount, 1);
    await assert.rejects(run('Tools.SoftwareSettings.restartMcpWithLogs(15)'),
      error=>error.result?.timedOut === true && error.result.successCount === 0);
    assert.deepEqual(requests, [
      {action:"toolpkg_settings_write",args:{method:"createCharacterCard",options:{name:"Local",attached_tag_ids:["demo"]}}},
      {action:"toolpkg_settings_write",args:{method:"updateCharacterCard",characterCardId:"card",options:{description:"Sample"}}},
      {action:"toolpkg_settings_read",args:{method:"exportCharacterCardToTavernJson",characterCardId:"card"}},
      {action:"toolpkg_settings_write",args:{method:"setFunctionModelConfig",functionType:"CHAT",configId:"config",modelIndex:"3"}},
      {action:"toolpkg_settings_read",args:{method:"getSpeechServicesConfig"}},
      {action:"toolpkg_settings_read",args:{method:"listSandboxPackages"}},
      {action:"toolpkg_settings_write",args:{method:"setSandboxPackageEnabled",packageName:"fixture",enabled:true}},
      {action:"toolpkg_settings_test",args:{method:"testModelConfigConnection",configId:"config",modelIndex:1}},
      {action:"toolpkg_settings_test",args:{method:"restartMcpWithLogs",timeoutMs:"12000"}},
      {action:"toolpkg_settings_test",args:{method:"restartMcpWithLogs",timeoutMs:15}},
    ]);
  }
});

test("chat metadata reads never send a target ID and rejected tools reject the promise", async () => {
  const {run,requests} = guest("exports.registerToolPkg=()=>true;");
  assert.equal((await run('Chat.findChat({query:"current",match:"exact"})')).chat.characterCardId,"card");
  await assert.rejects(run('Chat.findChat({query:"another",match:"exact"})'),/Chat not found by query/);
  assert.equal((await run('Chat.listCharacterCards()')).cards[0].id,"card");
  assert.deepEqual(requests.map(r=>r.args),[{op:"list"},{op:"list"},{op:"cards"}]);
  await assert.rejects(run('toolCall("fixture_rejected")'), /Denied/);
});

test("tool intercept stops after the first blocking result", async () => {
  const {invoke} = guest(`
    exports.first = e => ({action:"block",reason:e.eventPayload.parameters.key});
    exports.later = () => {throw Error("This hook should not run");};
    exports.registerToolPkg=()=>{
      ToolPkg.registerToolLifecycleHook({id:"later",function:exports.later});
      ToolPkg.registerToolLifecycleHook({id:"first",function:exports.first});
    };
  `);
  assert.deepEqual(await invoke({op:"intercept",event:{tool:"fixture",args:{key:123}}}),
    {action:"block",reason:"123"});
});

test("formal provider catalog and protocol gaps are consistent across the supported API versions", async () => {
  for (const version of ["1.0.0", "1.0.1", "1.1.0", "1.2.0"]) {
    const {invoke} = guest(`
      exports.list = () => ({models:[{id:"synthetic",name:"Fixture"}]});
      exports.send = e => ({text:e.eventPayload.chatId});
      exports.registerToolPkg = () => ToolPkg.registerAiProvider({
        id:"route",listModels:{function:exports.list},sendMessage:{function:exports.send}
      });
    `, {version});
    assert.deepEqual(await invoke({op:"providerCatalog"}), {providers:[{id:"route",title:"route"}]});
    assert.deepEqual(await invoke({op:"provider",id:"ROUTE",method:"testConnection",formal:true}), {unsupported:true});
    assert.deepEqual(await invoke({op:"provider",id:"route",method:"sendMessage",formal:true,event:{chatId:"execution"}}),
      {text:"execution"});
  }
});
