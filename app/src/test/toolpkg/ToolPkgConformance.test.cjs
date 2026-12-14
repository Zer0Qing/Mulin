'use strict';

const assert = require('node:assert/strict');
const test = require('node:test');
const vm = require('node:vm');

const {names: order, source: readSource} = require('./runtime-scripts.cjs');
const source = name => readSource(name, process.env['TOOLPKG_CONFORMANCE_' + name.toUpperCase() + '_ROOT']);

function guest(version, exercise, responses = {}) {
  const calls = [];
  const context = vm.createContext({
    setTimeout, clearTimeout, URL, URLSearchParams,
    bridge(name, payload) {
      const args = JSON.parse(payload);
      calls.push({name, args});
      const responder = responses[name];
      if (name === 'toolpkg_context') return JSON.stringify({language:'en', callId:'case-1', toolSessionId:'case-session'});
      if (!responder) throw Error('Unexpected fixture bridge action: ' + name);
      return JSON.stringify(responder(args));
    },
  }, {codeGeneration: {strings: false, wasm: false}});
  const prelude = `
    const spec = { id:'test.conformance', version:${JSON.stringify(version)},
      tools:[], main:null, templates:[], wasm:[] };
    const factories = Object.create(null);
    const host = {getConfig:()=>null,getPluginId:()=>spec.id};
    const muse = {bridge:(name,args)=>JSON.parse(bridge(name,JSON.stringify(args)))};
  `;
  const program = [prelude, ...order.map(source), '(async () => {' + exercise + '})()'].join('\n');
  return {result: vm.runInContext(program, context, {timeout: 1000}), calls};
}

test('1.0.0 permits scoped settings but denies later registration and floating methods', async () => {
  const {result,calls} = guest('1.0.0', `
    const failures=[];
    registering=true;
    try { registerToolPkgChatRuntimeHook({id:'runtime'}); } catch(error) { failures.push(error.message); }
    try { ToolPkg.registerChatMessageMenuItem({id:'menu'}); } catch(error) { failures.push(error.message); }
    registering=false;
    for (const method of ['capabilities','requestPermission','open','update','show','hide','close','list']) {
      try { await ToolPkg.ui.floatingWindows[method](); } catch(error) { failures.push(error.message); }
    }
    return JSON.stringify({failures, config:ToolPkg.getConfigDir()});
  `);
  const value = JSON.parse(await result);
  assert.equal(value.config, '/config');
  assert.equal(value.failures.length, 10);
  value.failures.slice(0, 2).forEach(error => assert.match(error, /1\.0\.1/));
  value.failures.slice(2).forEach(error => assert.match(error, /1\.1\.0/));
  assert.deepEqual(calls, []);
});

test('1.0.1 gates in menu registration and Chat.call, with no window or 1.2 context', async () => {
  const {result,calls} = guest('1.0.1', `
    const failures=[];
    try { getToolExecutionContext(); } catch(error) { failures.push(error.message); }
    try { await ToolPkg.ui.floatingWindows.list(); } catch(error) { failures.push(error.message); }
    registering=true;
    const handler=()=>null;
    loaded.set('fixture.js', {exports:{handler}});
    registerToolPkgChatMessageMenuItem({id:'fixture.menu',title:'Fixture',function:handler});
    registering=false;
    const model=await Tools.Chat.call({turns:[{role:'user',content:'Fixture'}]});
    return JSON.stringify({failures, text:model.text, menu:listKind('ChatMessageMenuItem')[0].id});
  `, {toolpkg_model: () => ({text: 'fixture result'})});
  const value = JSON.parse(await result);
  assert.equal(value.menu, 'fixture.menu');
  assert.equal(value.text, 'fixture result');
  assert.match(value.failures[0], /1\.2\.0/);
  assert.match(value.failures[1], /1\.1\.0/);
  assert.deepEqual(calls.map(call => call.name), ['toolpkg_model']);
});

for (const version of ['1.1.0', '1.2.0']) {
  test(version + ' lists floating window state using one scoped synthetic bridge call', async () => {
    const {result,calls} = guest(version, `
      const rows=await ToolPkg.ui.floatingWindows.list();
      return JSON.stringify(rows);
    `, {toolpkg_window: () => [{id: 'fixture'}]});
    assert.deepEqual(JSON.parse(await result), [{id: 'fixture'}]);
    assert.deepEqual(calls, [{name: 'toolpkg_window', args: {action: 'list'}}]);
  });
}

test('1.2.0 exposes host-owned call identity and scoped progress', async () => {
  const {result,calls} = guest('1.2.0', `
    const execution=getToolExecutionContext();
    execution.emitIntermediate({text:'fixture progress'});
    return JSON.stringify([execution.callId,getToolSessionId(),Object.isFrozen(execution)]);
  `, {toolpkg_progress: () => ({ok: true})});
  assert.deepEqual(JSON.parse(await result), ['case-1', 'case-session', true]);
  assert.deepEqual(calls.map(entry => entry.name), ['toolpkg_context', 'toolpkg_progress']);
  assert.deepEqual(JSON.parse(calls[1].args.text), {text: 'fixture progress'});
});

test('JAR and native loaders never reach a synthetic bridge', async () => {
  const {result,calls} = guest('1.2.0', `
    return JSON.stringify(['loadJar','loadDex','getCurrentActivity'].map(key=>typeof Java[key]));
  `);
  assert.deepEqual(JSON.parse(await result), ['undefined', 'undefined', 'undefined']);
  assert.deepEqual(calls, []);
});

test('private file aliases forward canonical arguments and return structured data', async () => {
  const {result,calls} = guest('1.2.0', `
    const path='/temp/example/notes.txt';
    const mkdir=await toolCall('tool','make_directory',{path:'/temp/example',createParents:false});
    const created=await toolCall({type:'default',name:'create_file',params:{path,newContent:'first\\nlast'}});
    const edited=await toolCall('edit_file',{path,oldContent:'first',new_content:'replaced'});
    const read=await toolCall('read_file_full',{path,start_line:2,end_line:2});
    const part=await toolCall('read_file_part',{path,startLine:2,endLine:2});
    const denied=[];
    for (const action of [
      ()=>toolCall('other.package','read_file_full',{path}),
      ()=>toolCall('read_file_full',{path,environment:'linux'}),
      ()=>toolCall('read_file_full',{path,direct_image:true}),
      ()=>toolCall('read_file_part',{path,startLine:2,endLine:1}),
    ]) {
      try { await action(); } catch (error) { denied.push(error.message); }
    }
    return JSON.stringify({mkdir,created:created.operation,edited:edited.operation,
      diff:edited.aiDiffInstructions,read:read.toString(),part:part.toString(),denied});
  `, {
    toolpkg_files: args => {
      const base = {env: 'android', path: args.path, successful: true};
      if (args.op !== 'read') return base;
      return args.startLine === undefined ? {...base, content: 'replaced\nlast', size: 13}
        : {...base, content: 'last', startLine: 2, endLine: 2, totalLines: 2, partIndex: 2, totalParts: 2};
    },
  });
  const value = JSON.parse(await result);
  assert.equal(value.mkdir.operation, 'mkdir');
  assert.equal(value.mkdir.successful, true);
  assert.equal(value.created.operation, 'create');
  assert.equal(value.edited.operation, 'replace');
  assert.equal(value.edited.env, 'android');
  assert.equal(value.diff, '');
  assert.equal(value.read, 'replaced\nlast');
  assert.equal(value.part, 'last');
  assert.equal(value.denied.length, 4);
  assert.deepEqual(calls, [
    {name: 'toolpkg_files', args: {op: 'mkdir', path: '/temp/example', parents: false}},
    {name: 'toolpkg_files', args: {op: 'apply', path: '/temp/example/notes.txt', type: 'create', content: 'first\nlast'}},
    {name: 'toolpkg_files', args: {op: 'apply', path: '/temp/example/notes.txt', type: 'replace', old: 'first', content: 'replaced'}},
    {name: 'toolpkg_files', args: {op: 'read', path: '/temp/example/notes.txt'}},
    {name: 'toolpkg_files', args: {op: 'read', path: '/temp/example/notes.txt', startLine: 2, endLine: 2}},
  ]);
});

// The opt-in compatibility probes are intentionally strict and can fail on an incomplete host.
const gaps = process.env.TOOLPKG_CONFORMANCE_PROBES !== '1';

test('probe: Compose.measureText consumes the official request object', {skip: gaps}, async () => {
  const {result} = guest('1.2.0', `
    const ctx=screenContext({}, {id:'fixture',params:{}}, {}, {});
    return JSON.stringify(ctx.measureText({text:'X',fontSize:10}));
  `);
  const measurement = JSON.parse(await result);
  assert.ok(measurement.width < 30, 'one glyph was measured as the request object string');
});

test('probe: a page interface installed by onLoad survives the next render', {skip: gaps}, async () => {
  const {result} = guest('1.2.0', `
    const page={route:'fixture',id:'fixture',screen:[],callback:ctx=>{
      const controller=ctx.createWebViewController('fixture');
      return ctx.UI.Column({onLoad:()=>{
        controller.addJavascriptInterface('FixtureBridge',{record:()=>null});
      }},ctx.UI.WebView({controller,html:'<p>fixture</p>'}));
    }};
    return JSON.stringify((await renderScreen(page)).tree.children[0].interfaces);
  `, {toolpkg_context: () => ({language: 'en'})});
  assert.equal(typeof JSON.parse(await result).FixtureBridge?.record, 'string');
});

test('probe: tool prompt edits leave the actual prompt pipeline', {skip: gaps}, async () => {
  const {result} = guest('1.2.0', `
    const handler=()=>({toolPrompt:'edited fixture tools'});
    loaded.set('fixture.js',{exports:{handler}});
    registering=true;
    ToolPkg.registerToolPromptComposeHook({
      id:'fixture.tool-prompt',function:handler,event:'after_compose_tool_prompt',
    });
    registering=false;
    return JSON.stringify(await transformPrompt({
      toolPrompt:'original fixture tools',preparedHistory:[{kind:'USER',content:'Fixture'}],
    }));
  `);
  assert.equal(JSON.parse(await result).toolPrompt, 'edited fixture tools');
});
