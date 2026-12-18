'use strict';

const assert = require('node:assert/strict');
const test = require('node:test');
const vm = require('node:vm');
const {scripts: runtime} = require('./runtime-scripts.cjs');

async function dispatch(source, args) {
  const fixture = vm.createContext({
    args, source, console: { warn: () => {} },
    Error, setTimeout, clearTimeout, URL, URLSearchParams,
  }, { codeGeneration: { strings: false, wasm: false } });
  const wire = await vm.runInContext(`
    const spec = {id:'fixture.prompt',version:'1.2.0',tools:[],main:'main.js',exports:[],templates:[],wasm:[]};
    const factories = {'main.js':${source}};
    const stages = [];
    const muse = {bridge(name) { throw Error('Unexpected bridge call ' + name); }};
    ${runtime}
    (async () => JSON.stringify({result: await dispatch(args), stages}))();
  `, fixture, { timeout: 1000 });
  return JSON.parse(wire);
}

const event = {
  chatId: 'fixture-chat', useEnglish: true, functionType: 'CHAT',
  preparedHistory: [
    {role:'system',kind:'SYSTEM',content:'base',sourceIndex:0},
    {role:'user',kind:'USER',content:'keyword',sourceIndex:1},
  ],
  availableTools: [{name:'read',description:'read old'},{name:'write',description:'write old'}],
};

test('system, description and callable tool stages are distinct and finalize replaces the source user turn', async () => {
  const {result, stages} = await dispatch(String.raw`(module, exports) => {
    exports.system=e=>{
      stages.push(e.eventName);
      return e.eventPayload.systemPrompt+'\n\nplanning instruction';
    };
    exports.tools=e=>{
      stages.push(e.eventName);
      if(e.eventName==='filter_tool_prompt_items') {
        return {availableTools:[{name:'read',description:'read edited'}]};
      }
      if(e.eventName==='filter_tool_call_tools') {
        if(e.eventPayload.availableTools.length !== 2) throw Error('description filtering changed the callable list');
        return {availableTools:[{name:'read'},{name:'unknown',description:'do not add'}]};
      }
      if(e.eventName==='after_compose_tool_prompt') return 'explicit tool text';
    };
    exports.finalize=e=>{
      stages.push(e.eventName);
      const history=e.eventPayload.preparedHistory;
      if(e.eventName==='before_finalize_prompt') {
        if(e.eventPayload.rawInput !== 'keyword') throw Error('wrong source input');
        return {processedInput:'keyword + worldbook',preparedHistory:history.concat({kind:'USER',content:'at depth'})};
      }
      return history.map(t=>t.kind==='SYSTEM' ? {...t,content:t.content+'\n\nplanning instruction'} : t);
    };
    exports.registerToolPkg=()=>{
      ToolPkg.registerSystemPromptComposeHook({id:'system',event:'after_compose_system_prompt',function:exports.system});
      ToolPkg.registerToolPromptComposeHook({id:'tools',function:exports.tools});
      ToolPkg.registerPromptFinalizeHook({id:'final',function:exports.finalize});
    };
  }`, {op:'prompt', stages:{prompt:true,system:true}, event});
  assert.deepEqual(stages, [
    'after_compose_system_prompt', 'before_compose_tool_prompt', 'filter_tool_prompt_items',
    'filter_tool_call_tools', 'after_compose_tool_prompt', 'before_finalize_prompt', 'before_send_to_model',
  ]);
  assert.deepEqual(result.preparedHistory.map(t => t.content), ['base\n\nplanning instruction', 'keyword + worldbook', 'at depth']);
  assert.deepEqual(result.availableTools.map(t => t.name), ['read']);
  assert.deepEqual(result.toolPromptItems, [{name:'read',description:'read edited'}]);
  assert.equal(result.toolPrompt, 'explicit tool text');
});

test('estimation uses only estimate history and finalize hooks while applying the shared tool filtering', async () => {
  const {result, stages} = await dispatch(`(module, exports) => {
    exports.regular=()=>stages.push('regular');
    exports.estimate=e=>{stages.push(e.eventName);return 'estimate input';};
    exports.tools=e=>{stages.push(e.eventName);return {availableTools:[]};};
    exports.registerToolPkg=()=>{
      ToolPkg.registerPromptFinalizeHook({id:'final',function:exports.regular});
      ToolPkg.registerPromptEstimateFinalizeHook({id:'estimate',event:'before_send_to_model',function:exports.estimate});
      ToolPkg.registerToolPromptComposeHook({id:'filter',event:'filter_tool_call_tools',function:exports.tools});
    };
  }`, {op:'estimatePrompt', stages:{prompt:true,system:false}, event});
  assert.deepEqual(stages, ['filter_tool_call_tools','before_send_to_model']);
  assert.deepEqual(result.availableTools, []);
  assert.equal(result.preparedHistory[1].content,'estimate input');
});

test('failed hooks are local and an empty history never gets a fabricated user turn', async () => {
  const source = `(module, exports) => {
    exports.failed=()=>{throw Error('fixture exception');};
    exports.empty=()=> 'generated input';
    exports.valid=()=> 'surviving tool text';
    exports.registerToolPkg=()=>{
      ToolPkg.registerToolPromptComposeHook({id:'a',event:'after_compose_tool_prompt',function:exports.failed});
      ToolPkg.registerToolPromptComposeHook({id:'b',event:'after_compose_tool_prompt',function:exports.valid});
      ToolPkg.registerPromptFinalizeHook({id:'final',function:exports.empty});
    };
  }`;
  const empty = {...event,preparedHistory:[]};
  const {result} = await dispatch(source, {op:'prompt', stages:{prompt:true,system:false}, event:empty});
  assert.deepEqual(result.preparedHistory, []);
  assert.equal(result.toolPrompt, 'surviving tool text');
  const denied = await dispatch(source, {op:'prompt', stages:{prompt:false,system:true}, event:empty});
  assert.deepEqual(denied.result, {preparedHistory:[]});
});
