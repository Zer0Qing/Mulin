'use strict';

const assert = require('node:assert/strict');
const test = require('node:test');
const vm = require('node:vm');
const {scripts} = require('./runtime-scripts.cjs');

async function run(exercise, input = {}) {
  const context = vm.createContext({
    input: JSON.stringify(input),
    URL,
    URLSearchParams,
    bridge(name) {
      assert.equal(name, 'toolpkg_context');
      return {language: 'en'};
    }
  }, {codeGeneration: {strings: false, wasm: false}});
  const prelude = `
    const args = JSON.parse(input);
    const spec = {id:'fixture.layout',version:'1.2.0',main:null,tools:[],templates:[],exports:[]};
    const factories = Object.create(null);
    const host = {getConfig:()=>null,getPluginId:()=>spec.id,randomUUID:()=>'fixture-layout'};
    const muse = {bridge:(name)=>bridge(name)};
  `;
  const fixture = `
    routes.set('layout', {id:'layout',route:'layout',callback:ctx=>{
      const [selected, select] = ctx.useState('selected','initial');
      return ctx.UI.Column({modifier:ctx.Modifier.width(120).padding(4).width(96)}, [
        ...args.cases.map(([name, values])=>ctx.UI.Spacer({modifier:ctx.Modifier[name](...values)})),
        ctx.UI.Text({text:selected,onClick:()=>select('property'),
          modifier:ctx.Modifier.clickable(()=>select('modifier')).padding(16).clickable(()=>select('inner'))})
      ]);
    }});
  `;
  const source = [prelude, scripts, fixture, '(async()=>JSON.stringify(await (' + exercise + ')))()'].join('\n');
  return JSON.parse(await vm.runInContext(source, context, {timeout: 1000}));
}

const gradient = {type:'verticalGradient',colors:['#123456',{__colorToken:'primary',alpha:0.4}]};
const round = {type:'rounded',topLeft:9,bottomRight:4};
const cut = {type:'cut',radius:4};
const cases = [
  ['fillMaxSize', [0.3]], ['fillMaxWidth', []], ['fillMaxHeight', [0.5]],
  ['width', [50]], ['height', [30]], ['requiredWidth', [70]], ['requiredHeight', [20]],
  ['size', [31]], ['size', [33, 35]], ['requiredSize', [41]], ['requiredSize', [43, 45]],
  ['padding', [6]], ['padding', [7, 8]], ['padding', [1, 2, 3, 4]],
  ['padding', [{all:5,horizontal:7,bottom:3}]], ['offset', [-9, 3]], ['offset', [{y:-2}]],
  ['widthIn', [null, 50]], ['widthIn', [{minWidth:4,max:10}]],
  ['heightIn', [2, 31]], ['heightIn', [{min:11,maxHeight:30}]],
  ['sizeIn', [1, 2, 91, 92]], ['sizeIn', [{min:1,max:81,maxWidth:71}]],
  ['requiredWidthIn', [3, 80]], ['requiredWidthIn', [{minWidth:9,max:91}]],
  ['requiredHeightIn', [3, 30]], ['requiredHeightIn', [{min:9,maxHeight:31}]],
  ['requiredSizeIn', [1, 2, 61, 62]], ['requiredSizeIn', [{min:5,maxHeight:90}]],
  ['defaultMinSize', [7, 8]], ['defaultMinSize', [{all:5,minWidth:6}]],
  ['wrapContentWidth', []], ['wrapContentWidth', ['left', true]], ['wrapContentWidth', [{align:'end'}]],
  ['wrapContentHeight', []], ['wrapContentHeight', ['top', false]], ['wrapContentHeight', [{align:'bottom',unbounded:true}]],
  ['wrapContentSize', []], ['wrapContentSize', ['startBottom', false]], ['wrapContentSize', [{align:'topEnd'}]],
  ['aspectRatio', [1.25]], ['alpha', [0.3]], ['rotate', [18]], ['scale', [1.1]], ['zIndex', [2]],
  ['background', ['#AABBCC', round]], ['background', [gradient, cut]],
  ['border', [1, '#AABBCC', round]], ['border', [3, gradient, cut]],
  ['clip', [{type:'pill'}]], ['clipToBounds', []],
  ['shadow', [9, round, false]], ['shadow', [{elevation:3,shape:cut}]],
  ['imePadding', []], ['statusBarsPadding', []], ['navigationBarsPadding', []],
  ['systemBarsPadding', []], ['safeDrawingPadding', []],
  ['weight', [2, false]], ['align', ['endTop']], ['matchParentSize', []]
];

test('all 61 non-callback rendering declarations preserve their ordered arguments', async () => {
  assert.equal(cases.length, 61);
  const screen = await run('dispatch({op:"open",key:"route:layout"})', {cases});
  assert.deepEqual(screen.tree.modifierOps, [
    {name:'width',args:[120]}, {name:'padding',args:[4]}, {name:'width',args:[96]}
  ]);
  assert.equal(screen.tree.width, undefined);
  assert.deepEqual(screen.tree.children.slice(0, -1).map(child=>child.modifierOps), cases.map(([name,args])=>[{name,args}]));
});

test('toJSON produces a reusable DTO and preserves a theme token alpha in transport', async () => {
  const result = await run(`(async()=>{
    const base = Modifier.width(90);
    const dto = base.padding(1,2,3,4).toJSON();
    const child = UI.Text({modifier:Modifier.background(MaterialTheme.colorScheme.primary.copy({alpha:0.35}))});
    const project = value=>renderNode(UI.Text({modifier:value}), '0', 0, webFrame({}, {}));
    return {base:base.toJSON(),dto,reused:await project(dto),token:await renderNode(child,'0',0,webFrame({},{}))};
  })()`);
  assert.deepEqual(result.base, {__modifierOps:[{name:'width',args:[90]}]});
  assert.deepEqual(result.dto, {__modifierOps:[{name:'width',args:[90]}, {name:'padding',args:[1,2,3,4]}]});
  assert.deepEqual(result.reused.modifierOps, result.dto.__modifierOps);
  assert.deepEqual(result.token.modifierOps, [{name:'background',args:[{__colorToken:'primary',alpha:0.35}]}]);
});

test('ordered clickable operations dispatch only their registered route callbacks', async () => {
  const initial = await run('dispatch({op:"open",key:"route:layout"})', {cases:[]});
  const child = initial.tree.children[0];
  assert.equal(child.onClick, '0.0:click');
  assert.deepEqual(child.modifierOps, [
    {name:'clickable',args:['0.0:modifier-click-0']}, {name:'padding',args:[16]},
    {name:'clickable',args:['0.0:modifier-click-2']}
  ]);
  for (const [action, selected] of [[child.onClick,'property'],[child.modifierOps[0].args[0],'modifier'],
    [child.modifierOps[2].args[0],'inner']]) {
    const next = await run('dispatch(args)', {cases:[],op:'screen',route:initial.route,page:initial.page,state:initial.state,action});
    assert.equal(next.tree.children[0].text, selected);
  }
  await assert.rejects(run('dispatch(args)', {cases:[],op:'screen',route:initial.route,state:initial.state,
    action:'0.0:modifier-click-1'}), /Screen action is no longer available/);
});

test('the WebView projection retains modifiers without broadening the web bridge', async () => {
  const result = await run(`renderNode(UI.WebView({html:'<p>fixture</p>',modifier:Modifier.width(93).clipToBounds()}),
    '0',0,webFrame({},{}))`);
  assert.equal(result.html, '<p>fixture</p>');
  assert.deepEqual(result.modifierOps, [{name:'width',args:[93]}, {name:'clipToBounds',args:[]}]);
  assert.equal(result.onClick, undefined);
});

test('unknown, unsupported and non-finite ops are rejected at the guest boundary', async () => {
  assert.equal(await run('typeof Modifier.launchAnything'), 'undefined');
  for (const name of ['combinedClickable','tapGestures','dragGestures','transformGestures','onSizeChanged','onGloballyPositioned']) {
    await assert.rejects(run(`Modifier[${JSON.stringify(name)}](()=>{})`), /Unavailable modifier/);
  }
  const project = `value=>renderNode(UI.Text({modifier:value}),'0',0,webFrame({},{}))`;
  await assert.rejects(run(`(${project})({__modifierOps:[{name:'arbitraryHostAction',args:[]}]})`), /Invalid or unavailable/);
  await assert.rejects(run(`(${project})(Modifier.width(Infinity))`), /Invalid modifier argument/);
  await assert.rejects(run(`(${project})(Modifier.clickable('0:click'))`), /Invalid clickable callback/);
  await assert.rejects(run(`Array.from({length:25}).reduce(value=>value.padding(1),Modifier)`), /chain limits/);
});
