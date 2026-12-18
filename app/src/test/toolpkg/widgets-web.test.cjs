'use strict';

const assert = require('node:assert/strict');
const test = require('node:test');
const vm = require('node:vm');
const {scripts} = require('./runtime-scripts.cjs');
const fixture = `
  const home = 'https://game.invalid/play';
  const arcade = {
    id: 'game', route: 'game', callback: ctx => {
      const controller = ctx.createWebViewController('board');
      const [booted, boot] = ctx.useState('booted', false);
      const [loads, setLoads] = ctx.useState('loads', 0);
      const [score, setScore] = ctx.useState('score', 0);
      const [htmlPath, setHtmlPath] = ctx.useState('htmlPath', '');
      const start = async () => {
        if (booted) return;
        boot(true);
        setLoads(loads + 1);
        const file = await ToolPkg.readResource('board');
        setHtmlPath(file);
        controller.addJavascriptInterface('ArcadeHost', {
          pageLog: value => ({received: value.text}),
          updateOverlayScore: ({score}) => {
            setScore(previous => previous + score);
            return {applied: score};
          }
        });
      };
      return ctx.UI.Column({onLoad:start}, [
        ctx.UI.Text({text:'Score: ' + score}),
        ctx.UI.Button({text:'Native action',onClick:async () => {
          const reply = await controller.evaluateJavascript('window.board.step()');
          setScore(reply.score);
        }}),
        ctx.UI.Button({text:'Remove',onClick:() => controller.removeJavascriptInterface('ArcadeHost')}),
        ctx.UI.Button({text:'New page',onClick:() => ctx.navigate('game')}),
        ctx.UI.Button({text:'Another origin',onClick:() =>
          controller.loadHtml('<p>Second origin</p>', {baseUrl:'https://other.invalid/'})}),
        booted ? ctx.UI.WebView({
          controller, url:home,
          onShouldOverrideUrlLoading: ({url}) => {
            const pathname = new URL(url).pathname;
            if (pathname === '/legacy') return {action:'rewrite',url:'https://game.invalid/stage?source=legacy'};
            if (pathname === '/locked') return {action:'cancel'};
            if (pathname === '/help') return {action:'external',url:'https://docs.example.com/game'};
            return {action:'allow'};
          },
          onInterceptRequest: ({url,isForMainFrame}) => {
            const parsed = new URL(url);
            if (isForMainFrame) return {action:'respond',response:{mimeType:'text/html',filePath:htmlPath}};
            if (parsed.pathname === '/style.css') return {action:'respond',response:{
              mimeType:'text/css',text:'.tile { background-image: url(/sprite.png?v=2) }'
            }};
            if (parsed.pathname === '/sprite.png') return {action:'respond',response:{
              mimeType:'image/png',base64:'c3ByaXRl'
            }};
            return {action:'block'};
          }
        }) : ctx.UI.Text({text:'Loading'})
      ]);
    }
  };
  routes.set('game', arcade);
  routes.set('widget', {id:'widget',route:'widget',callback:ctx => ctx.UI.Column({onLoad:() => {
    throw Error('Widget projection mounted an interactive screen');
  }}, [ctx.UI.Text({text:'Widget preview'}),ctx.UI.LinearProgressIndicator({progress:0.4})])});
  routes.set('details', {id:'details',route:'details',callback:ctx => ctx.UI.Text({text:'Widget click route'})});
  registering=true;
  ToolPkg.registerDesktopWidget({id:'counter',route:'details',render:'widget',title:'Counter'});
  registering=false;
`;

async function run(args, exercise = 'dispatch(args)') {
  const calls = [];
  const context = vm.createContext({
    input: JSON.stringify(args), setTimeout, clearTimeout, URL, URLSearchParams, console,
    bridge(name, encoded) {
      const value = JSON.parse(encoded);
      calls.push([name, value]);
      if (name === 'toolpkg_context') return JSON.stringify({language:'en'});
      if (name === 'toolpkg_resource') return JSON.stringify({path:'/resources/board.html'});
      if (name === 'toolpkg_files') return JSON.stringify({content:
        '<title>Game</title><link rel="stylesheet" href="/style.css?v=1"><img src="https://elsewhere.invalid/no.png">'
      });
      if (name === 'toolpkg_web_eval') return JSON.stringify({score:7});
      if (name === 'toolpkg_measure_text') return JSON.stringify({width:13.5,height:36});
      throw Error('Unexpected bridge action: ' + name);
    }
  }, {codeGeneration:{strings:false,wasm:false}});
  const prelude = `
    const args = JSON.parse(input);
    const spec={id:'test.widgets',version:'1.2.0',main:null,tools:[],templates:[],wasm:[],exports:[]};
    const factories=Object.create(null);
    const host={getConfig:()=>null,getPluginId:()=>spec.id,randomUUID:()=>args.newPage ?? 'fixture-page'};
    const muse={bridge:(name,value)=>JSON.parse(bridge(name,JSON.stringify(value)))};
  `;
  const value = await vm.runInContext(
    [prelude, scripts, fixture, '(async()=>JSON.stringify(await (' + exercise + ')))()'].join('\n'),
    context, {timeout:1000}
  );
  return {screen:JSON.parse(value), calls};
}

const open = () => run({op:'open',key:'route:game'});
const step = (screen, action, value, newPage) =>
  run({op:'screen',route:screen.route,page:screen.page,state:screen.state,action,value,newPage});
const board = screen => screen.tree.children.at(-1);

test('text measurement sends width, height, overflow, font and original text to the native renderer', async () => {
  const {screen, calls} = await run({}, `measureScreenText({
    text:'A 🦖\\nB',fontSize:23,maxWidth:40,maxHeight:72,minWidth:4,minHeight:2,maxLines:2,overflow:'ellipsis'
  })`);
  assert.deepEqual(screen, {width:13.5,height:36});
  assert.deepEqual(calls, [['toolpkg_measure_text', {
    text:'A 🦖\nB',fontSize:23,minWidth:4,minHeight:2,maxWidth:40,maxHeight:72,maxLines:2,overflow:'ellipsis'
  }]]);
});

test('arcade mounts once, restores closure in fresh guests and returns named-method receipts', async () => {
  const initial = await open();
  const first = initial.screen;
  assert.equal(first.state.loads, 1);
  assert.equal(initial.calls.filter(([name]) => name === 'toolpkg_resource').length, 1);
  assert.deepEqual(Object.keys(board(first).assets), ['/style.css?v=1', '/sprite.png?v=2']);
  const clicked = await step(first, first.tree.children[1].onClick);
  assert.equal(clicked.screen.tree.children[0].text, 'Score: 7');
  assert.deepEqual(clicked.calls.find(([name]) => name === 'toolpkg_web_eval')?.[1], {
    key:'board',document:1,script:'window.board.step()'
  });
  const token = board(first).interfaces.ArcadeHost.updateOverlayScore;
  const message = await step(clicked.screen, token, [{score:4}]);
  assert.equal(message.screen.tree.children[0].text, 'Score: 11');
  assert.equal(message.screen.state.loads, 1);
  assert.deepEqual(message.screen.receipt, {applied:4});
  assert.equal(message.calls.some(([name]) => name === 'toolpkg_resource'), false);
  const log = await step(message.screen, board(message.screen).interfaces.ArcadeHost.pageLog, [{text:'ping'}]);
  assert.deepEqual(log.screen.receipt, {received:'ping'});
  const removed = await step(log.screen, log.screen.tree.children[2].onClick);
  assert.deepEqual(board(removed.screen).interfaces, {});
});

test('a same-origin redirect renews the document token and a different origin gets no named methods', async () => {
  const {screen:first} = await open();
  const before = board(first);
  const {screen:locked} = await step(first, before.navigate, {url:'/locked',hasGesture:true});
  assert.equal(board(locked).url, before.url);
  const {screen:external} = await step(locked, before.navigate, {url:'/help',hasGesture:true});
  assert.equal(board(external).externalUrl, 'https://docs.example.com/game');
  assert.equal(board(external).url, before.url);
  const {screen:rewritten} = await step(external, before.navigate, {url:'/legacy',hasGesture:true});
  assert.equal(board(rewritten).url, 'https://game.invalid/stage?source=legacy');
  assert.equal(board(rewritten).externalUrl, undefined);
  const stale = await step(rewritten, before.interfaces.ArcadeHost.updateOverlayScore, [{score:100}]);
  assert.equal(stale.screen.state.score, 0);
  assert.notEqual(board(stale.screen).interfaces.ArcadeHost.updateOverlayScore, before.interfaces.ArcadeHost.updateOverlayScore);
  const remote = await step(rewritten, rewritten.tree.children[4].onClick);
  assert.equal(board(remote.screen).url, 'https://other.invalid/');
  assert.deepEqual(board(remote.screen).interfaces, {});
  const fresh = await step(rewritten, rewritten.tree.children[3].onClick, null, 'new-instance');
  assert.equal(fresh.screen.page, 'new-instance');
  assert.equal(fresh.screen.state.loads, 1);
  assert.equal(fresh.calls.filter(([name]) => name === 'toolpkg_resource').length, 1);
});

test('a remote sidebar URL yields a browser representation without HTML or a guest interface', async () => {
  const {screen, calls} = await run({}, `renderScreen({
    id:'sites',route:'sites',callback:ctx=>{
      const controller=ctx.createWebViewController('sites');
      controller.addJavascriptInterface('LocalOnly',{read:()=>42});
      return ctx.UI.WebView({controller,url:'https://docs.example.com/'});
    }
  })`);
  assert.equal(screen.tree.url, 'https://docs.example.com/');
  assert.equal(screen.tree.html, undefined);
  assert.equal(screen.tree.interfaces, undefined);
  assert.deepEqual(calls.map(([name]) => name), ['toolpkg_context']);
});

test('widget projection is passive and a launcher click opens a distinct route', async () => {
  const {screen: widget, calls} = await run({op:'widget',id:'counter'});
  assert.deepEqual(widget.tree.children.map(node => [node.type, node.text ?? node.progress]), [
    ['Text','Widget preview'], ['LinearProgressIndicator',0.4]
  ]);
  assert.equal(widget.clickable, true);
  assert.deepEqual(calls.map(([name]) => name), ['toolpkg_context']);
  const {screen: click} = await run({op:'open',key:'widget:counter'});
  assert.equal(click.tree.text, 'Widget click route');
  const catalog = await run({op:'catalog'});
  assert.deepEqual(catalog.screen.widgets.map(({id, clickable}) => [id, clickable]), [['counter',true]]);
});
