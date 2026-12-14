const assert = require("node:assert/strict");
const test = require("node:test");
const vm = require("node:vm");
const {scripts: runtime} = require("./runtime-scripts.cjs");
const usage = {inputTokens:6,outputTokens:2,cachedInputTokens:1};
const evidence = {id:"tool-1",toolName:"echo",arguments:[{name:"text",value:"local"}],
  success:true,result:"local",error:null,executed:true,resultTruncated:false};
const outcome = {reason:"model_finished",error:null,toolSessionScopeId:"fixture-scope",
  finalText:"fixture answer",executedToolCount:1,tools:[evidence]};

function fixture({version="1.2.0", processing, program="", tools=[], cancelled=false} = {}) {
  const calls = [], transfers = new Map(), state = new Map();
  let serial = 0;
  const context = vm.createContext({setTimeout,console,host:{getPluginId:()=>"fixture"},muse:{
    bridge(action,input) {
      const args = JSON.parse(JSON.stringify(input));
      calls.push({action,args});
      switch (action) {
        case "toolpkg_context": return {language:"en",callId:"fixture",chatId:"owner",callerCardId:"assistant",processingExecution:processing};
        case "toolpkg_subtask_config":
          assert.equal(args.functionType,"CHAT");
          return {contextLength:8,summaryTokenThreshold:0.8};
        case "toolpkg_subtask_start": {
          assert.equal(args.chatId,"owner");
          assert.equal(args.workspacePath,undefined);
          const id = String(++serial);
          transfers.set(id, [
            {type:"event",value:{toolName:"echo"}}, {type:"event",value:{toolRecord:evidence}},
            {type:"event",value:{text:args.turns.at(-1).content}},
            {type:"done",value:{...usage,outcome}},
          ]);
          return {id};
        }
        case "toolpkg_transfer_next":
          if (cancelled) throw Error("Fixture source revoked");
          return transfers.get(args.id).shift();
        case "toolpkg_transfer_cancel": transfers.delete(args.id); return {ok:true};
        case "toolpkg_progress": return {ok:true};
        case "toolpkg_files":
          assert.ok(args.path==="/temp" || args.path.startsWith("/temp/"));
          return {path:args.path};
        case "toolpkg_storage":
          if (args.op === "get") return {found:state.has(args.key),value:state.get(args.key)};
          if (args.op === "set") { state.set(args.key,args.value); return {ok:true}; }
          throw Error("Unexpected storage action " + args.op);
        default: throw Error("Unexpected host call " + action);
      }
    },
  }});
  vm.runInContext(`
    const spec={id:"fixture",version:${JSON.stringify(version)},main:"main.js",
      tools:${JSON.stringify(tools)},exports:[],templates:[]};
    const factories=Object.create(null);
    ${runtime}
    const applicationContext=Java.getApplicationContext();
    const internal=Java.com.ai.assistance.operit;
    const Service=internal.api.chat.EnhancedAIService;
    const Registry=internal.plugins.toolpkg.ToolPkgMessageProcessingCancellationRegistry;
    const Controller=internal.core.chat.plugins.MessageProcessingController;
    factories["main.js"]=(module,exports)=>{ ${program} };
  `,context);
  const run = async code => JSON.parse(JSON.stringify(await vm.runInContext(code,context)));
  return {calls,run,invoke:args=>run("dispatch(" + JSON.stringify(args) + ")")};
}

test("1.2 private subagent snapshot, stream callbacks and evidence belong to the source tool", async () => {
  const {calls,run} = fixture();
  const result = await run(`(async()=>{
    const context=getToolExecutionContext();
    const service=Service.getInstance(applicationContext);
    const config=await service.callSuspend("getModelConfigForFunction",internal.data.model.FunctionType.CHAT,null,null);
    let forbidden=false;
    try { config.call("getApiKey"); } catch(error) { forbidden=true; }
    const timeline=[];
    const options=new (Java.type("com.ai.assistance.operit.api.chat.EnhancedAIService$SendMessageOptions"))();
    Object.assign(options,{message:"fixture answer",chatId:context.chatId,roleCardId:context.callerCardId,
      subTask:true,maxTokens:config.call("getContextLength")*1024,tokenUsageThreshold:config.call("getSummaryTokenThreshold"),
      subtaskMaxToolCalls:1,enableMemoryAutoUpdate:false,callbacks:{
        onToolInvocation:name=>timeline.push(name),
        onSubtaskToolResult:record=>timeline.push(JSON.parse(record)),
        onSubtaskCompleted:value=>timeline.push(JSON.parse(value)),
      }
    });
    const stream=await service.callSuspend("sendMessage",options);
    const collector={emit:value=>timeline.push(value)};
    await stream.callSuspend("collect",collector);
    let replayRejected=false;
    try { await stream.callSuspend("collect",collector); } catch(error) { replayRejected=true; }
    return {forbidden,replayRejected,timeline,usage:service.getCurrentOutputTokenCount()};
  })()`);
  assert.deepEqual(result,{forbidden:true,replayRejected:true,timeline:["echo",evidence,"fixture answer",outcome],usage:2});
  assert.equal(calls.find(call => call.action==="toolpkg_subtask_start").args.subtaskMaxToolCalls,1);
  assert.equal(calls.find(call => call.action==="toolpkg_subtask_start").args.tokenUsageThreshold,0.8);
});

const deepSearch = `
  const toggles=internal.data.preferences.ApiPreferences;
  exports.toggle=function(event){
      const enabled=toggles.getFeatureToggleBlocking(applicationContext,"deep",false);
      if(event.eventPayload.action==="toggle") {
        toggles.setFeatureToggleBlocking(applicationContext,"deep",!enabled);
        return [];
      }
      return [{id:"deep",title:"Local fixture",isChecked:enabled}];
    };
  exports.process=async function(event){
      const p=event.eventPayload;
      if(p.probeOnly) return {matched:toggles.getFeatureToggleBlocking(applicationContext,"deep",false)};
      let cancelled=0;
      const controller=Java.proxy(Controller,{cancel(){cancelled++;}});
      Registry.register(p.executionId,controller);
      const nodes=[];
      try {
        for (const node of ["plan","node","summary"]) {
          const id="__deepsearch_internal__:1:1:"+node;
          const service=Service.getChatInstance(applicationContext,id);
          const stream=await service.callSuspend("sendMessage",{
            message:node,chatId:id,chatHistory:p.chatHistory,maxTokens:p.maxTokens,
            tokenUsageThreshold:p.tokenUsageThreshold,isSubTask:node!=="summary"
          });
          await stream.callSuspend("collect",{emit:chunk=>nodes.push(chunk)});
          Service.releaseChatInstance(id);
        }
        sendIntermediateResult({chunk:nodes.join("/")});
        return {matched:true,text:nodes.join("/")};
      } catch(error) {
        return {matched:false,cancelled};
      } finally {
        Registry.unregister(p.executionId);
      }
    };
  exports.registerToolPkg=()=>{
    ToolPkg.registerInputMenuTogglePlugin({id:"deep",function:exports.toggle});
    ToolPkg.registerMessageProcessingPlugin({id:"plan",function:exports.process});
  };
`;

test("1.0 deep search probes without effects, then scopes plan, node and summary to the same chat", async () => {
  const initial = fixture({version:"1.0.0",program:deepSearch});
  const p = {messageContent:"Please plan",chatHistory:[],maxTokens:8192,tokenUsageThreshold:0.8};
  assert.equal(await initial.invoke({op:"messageProcessing",probe:true,event:p}),null);
  await initial.invoke({op:"toggle",id:"deep",event:{action:"toggle"}});
  assert.equal((await initial.invoke({op:"toggle",id:"deep",event:{action:"create"}})).toggles[0].checked,true);
  assert.deepEqual(await initial.invoke({op:"messageProcessing",probe:true,event:p}),{id:"plan"});
  assert.equal(initial.calls.filter(call=>call.action==="toolpkg_subtask_start").length,0);

  const run = fixture({version:"1.0.0",processing:"execution",program:deepSearch});
  const result = await run.invoke({op:"messageProcessing",id:"plan",executionId:"execution",event:p});
  assert.deepEqual(result,{matched:true,text:"plan/node/summary"});
  const starts=run.calls.filter(call=>call.action==="toolpkg_subtask_start");
  assert.deepEqual(starts.map(call=>call.args.subTask),[true,true,false]);
  assert.equal(run.calls.filter(call=>call.action==="toolpkg_progress").length,1);
});

test("deep search cancellation releases the transfer and drops later nodes and result progress", async () => {
  const run = fixture({version:"1.0.0",processing:"owned",program:deepSearch,cancelled:true});
  const args={op:"messageProcessing",id:"plan",executionId:"owned",event:{chatHistory:[]}};
  assert.deepEqual(await run.invoke(args),{matched:false,cancelled:1});
  assert.equal(run.calls.filter(call=>call.action==="toolpkg_subtask_start").length,1);
  assert.equal(run.calls.filter(call=>call.action==="toolpkg_transfer_cancel").length,1);
  assert.equal(run.calls.filter(call=>call.action==="toolpkg_progress").length,0);
});

test("workspace, foreign chat, foreign processor and unsupported Java types fail before dispatch", async () => {
  const {calls,run} = fixture({processing:"owned"});
  const errors = await run(`(async()=>{
    const service=Service.getInstance(applicationContext);
    const controller=Java.proxy(Controller,{cancel(){}});
    const attempts=[
      ()=>Registry.register("foreign",controller),
      ()=>Registry.register("owned",{cancel(){}}),
      ()=>Service.getChatInstance(applicationContext,"foreign"),
      ()=>service.callSuspend("sendMessage",{message:"task",workspacePath:"/native",subTask:true}),
      ()=>service.callSuspend("sendMessage",{message:"task",chatId:"foreign",subTask:true}),
      ()=>service.callSuspend("getModelConfigForFunction","CHAT","explicit",0),
      ()=>Java.type("java.lang.ClassLoader"),
    ];
    let errors=0;
    for(const attempt of attempts) try { await attempt(); } catch(error) { errors++; }
    return errors;
  })()`);
  assert.equal(errors,7);
  assert.equal(calls.filter(call=>call.action!=="toolpkg_context").length,0);
});

test("subagent tool writes a private evidence archive and returns its index through the ordinary entry", async () => {
  const {calls,run} = fixture({
    tools:[{entry:"main.js",name:"subagent_run",env:[]}],
    program:`
      exports.registerToolPkg=()=>true;
      exports.subagent_run=async ({task})=>{
        const execution=getToolExecutionContext();
        execution.emitIntermediate({stage:"accepted"});
        const service=Service.getInstance(applicationContext);
        let outcome;
        const stream=await service.callSuspend("sendMessage",{message:task,subTask:true,
          callbacks:{onSubtaskCompleted:value=>{outcome=JSON.parse(value);}}});
        await stream.callSuspend("collect",{emit(){}});
        const path=OPERIT_CLEAN_ON_EXIT_DIR+"/synthetic_evidence.json";
        await Tools.Files.mkdir(OPERIT_CLEAN_ON_EXIT_DIR,true,"android");
        await Tools.Files.write(path,JSON.stringify(outcome),false,"android");
        return {summary:outcome.finalText,evidencePath:path,tools:outcome.executedToolCount};
      };
    `,
  });
  const receipt = await run('invoke(0,{task:"fixture answer"})');
  assert.deepEqual(receipt,{summary:"fixture answer",evidencePath:"/temp/synthetic_evidence.json",tools:1});
  const operations = calls.filter(call=>call.action==="toolpkg_files").map(call=>call.args);
  assert.deepEqual(operations.map(value=>value.op),["mkdir","write"]);
  assert.deepEqual(JSON.parse(operations[1].content),outcome);
  assert.equal(calls.filter(call=>call.action==="toolpkg_progress").length,1);
});
