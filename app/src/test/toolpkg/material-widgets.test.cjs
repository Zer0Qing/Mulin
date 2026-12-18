'use strict';

const assert = require('node:assert/strict');
const test = require('node:test');
const vm = require('node:vm');
const {scripts} = require('./runtime-scripts.cjs');

const fixture = `
  const choose = {
    id:'choose', route:'choose', callback: ({UI, useState}) => {
      const [expanded, setExpanded] = useState('expanded', false);
      const [choice, choose] = useState('choice', 'Alpha');
      const [tab, activate] = useState('tab', 0);
      const [checked, toggle] = useState('checked', false);
      return UI.Column({}, [
        UI.Button({text:choice,onClick:()=>setExpanded(true)}),
        UI.DropdownMenu({
          expanded,
          onDismissRequest:()=>setExpanded(false),
          onLoad:()=>{throw Error('A menu cannot initialize itself');},
          content:[
            UI.DropdownMenuItem({text:UI.Text({text:'Alpha'}),selected:choice==='Alpha',onClick:()=>choose('Alpha')}),
            UI.DropdownMenuItem({text:UI.Text({text:'Beta'}),selected:choice==='Beta',onClick:(...args)=>{
              check(args.length===0,'Click supplied a value');
              choose('Beta');
              setExpanded(false);
            }}),
            UI.DropdownMenuItem({text:'Disabled',enabled:false,onClick:()=>{throw Error('Disabled callback');}}),
          ],
        }),
        UI.BadgedBox({content:UI.Text({text:'Inbox'}),badge:UI.Badge({content:UI.Text({text:'3'})})}),
        UI.PrimaryTabRow({selectedTabIndex:tab,tabs:[
          UI.Tab({selected:tab===0,onClick:()=>activate(0),content:UI.Text({text:'Overview'})}),
          UI.LeadingIconTab({selected:tab===1,onClick:()=>activate(1),text:UI.Text({text:'Detail'}),icon:UI.Icon({name:'check'})}),
        ]}),
        UI.FilledTonalIconToggleButton({checked,onCheckedChange:toggle,content:UI.Icon({name:'check'})}),
        UI.Badge({content:UI.Button({text:'Decoration',onClick:()=>{throw Error('Decoration callback');}})}),
        UI.MaterialTheme({content:UI.WebView({onLoad:()=>{throw Error('Unexpected embed');}})}),
        UI.MaterialTheme({enabled:false,content:UI.Button({text:'Blocked child',onClick:()=>{throw Error('Disabled ancestor');}})}),
      ]);
    }
  };
  const forms = {
    id:'forms', route:'forms', callback: ({UI, useState}) => {
      const [text,setText]=useState('text','');
      const [open,setOpen]=useState('open',false);
      const [date,setDate]=useState('date',null);
      const [time,setTime]=useState('time',null);
      const [decision,decide]=useState('decision','');
      return UI.Column({},[
        UI.TextField({value:text,label:UI.Text({text:'Name'}),supportingText:UI.Text({text:'Label only'}),
          prefix:UI.Text({text:'Prefix'}),isPassword:true,minLines:2,maxLines:4,onValueChange:setText}),
        UI.TextField({value:'static',readOnly:true,onValueChange:()=>{throw Error('Read-only callback');}}),
        UI.Accordion({expanded:open,onExpandedChange:setOpen,header:UI.Text({text:'Options'}),
          content:UI.Button({text:'Clear',onClick:()=>setText('')})}),
        UI.DatePicker({initialSelectedDateMillis:0,onDateChange:setDate}),
        UI.TimePicker({initialHour:8,initialMinute:15,onTimeChange:setTime}),
        UI.AlertDialog({title:UI.Text({text:'Confirm selection'}),text:UI.Text({text:'Selection details'}),
          onConfirm:()=>{throw Error('Shadowed callback');},
          confirmButton:UI.Button({text:'Keep',onClick:()=>decide('kept')}),
          dismissButton:UI.Button({text:'Discard',onClick:()=>decide('discarded')})}),
        UI.TimePickerDialog({title:UI.Text({text:'Meeting time'}),onDismissRequest:()=>decide('time dismissed'),
          content:UI.Text({text:'09:30'}),confirmButton:UI.Button({text:'Apply',onClick:()=>decide('time confirmed')})}),
        UI.LinearProgressIndicator({progress:0.45,color:MaterialTheme.colorScheme.primary}),
      ]);
    }
  };
  routes.set('choose',choose);
  routes.set('forms',forms);
`;

async function invoke(args, version = '1.2.0', expression = 'dispatch(args)', body = fixture) {
  const seen = [];
  const context = vm.createContext({
    input: JSON.stringify(args), version,
    bridge(name) {
      seen.push(name);
      if (name === 'toolpkg_context') return '{"language":"en"}';
      throw Error('Unexpected bridge operation ' + name);
    },
  }, {codeGeneration:{strings:false,wasm:false}});
  const prelude = `
    const args=JSON.parse(input);
    const spec={id:'test.material.widgets',version,main:null,tools:[],templates:[],wasm:[],exports:[]};
    const factories=Object.create(null);
    const host={getConfig:()=>null,getPluginId:()=>spec.id,randomUUID:()=>'widget-page'};
    const muse={bridge:name=>JSON.parse(bridge(name))};
  `;
  const result = await vm.runInContext([prelude,scripts,body,`(async()=>JSON.stringify(await (${expression})))()`].join('\n'),
    context, {timeout:1000});
  assert.ok(seen.every(name => name === 'toolpkg_context'));
  return JSON.parse(result);
}

const open = (route, version) => invoke({op:'screen',route}, version);
const step = (screen, action, value) =>
  invoke({op:'screen',route:screen.route,page:screen.page,state:screen.state,action,value});

test('a bounded menu opens, selects and dismisses with callbacks from the current tree', async () => {
  let screen = await open('choose');
  assert.equal(screen.tree.children[1].children, undefined);
  assert.equal(screen.tree.children[1].onDismiss, undefined);
  screen = await step(screen, screen.tree.children[0].onClick, null);
  const menu = screen.tree.children[1];
  assert.equal(menu.expanded, true);
  assert.equal(menu.privateUiOnly, true);
  assert.equal(menu.children[0].selected, true);
  assert.equal(menu.children[1].slots.text[0].text, 'Beta');
  assert.equal(menu.children[2].onClick, undefined);
  await assert.rejects(step(screen, '0.1.2:widget-DropdownMenuItem-click', null), /no longer available/);
  await assert.rejects(step(screen, menu.children[1].onClick, 'forged'), /Invalid widget event value/);
  screen = await step(screen, menu.children[1].onClick, null);
  assert.equal(screen.tree.children[0].text, 'Beta');
  assert.equal(screen.tree.children[1].expanded, false);
  await assert.rejects(step(screen, menu.children[1].onClick, null), /no longer available/);
  screen = await step(screen, screen.tree.children[0].onClick, null);
  screen = await step(screen, screen.tree.children[1].onDismiss, null);
  assert.equal(screen.state.expanded, false);
  assert.equal(screen.state.choice, 'Beta');
});

test('badge slots preserve content and tab and toggle events update only their own state', async () => {
  let screen = await open('choose', '1.0.0');
  const [, , badged, tabs, toggle, decoration, embed, disabled] = screen.tree.children;
  assert.equal(badged.children[0].text, 'Inbox');
  assert.equal(badged.slots.badge[0].children[0].text, '3');
  assert.equal(decoration.children[0].unavailable, true);
  assert.equal(embed.children[0].unavailable, true);
  assert.equal(disabled.children[0].onClick, undefined);
  assert.match(tabs.slots.tabs[1].onClick, /:widget-LeadingIconTab-click$/);
  screen = await step(screen, tabs.slots.tabs[1].onClick, null);
  assert.equal(screen.tree.children[3].selectedTabIndex, 1);
  assert.equal(screen.tree.children[3].slots.tabs[1].selected, true);
  await assert.rejects(step(screen, toggle.onChange, 'true'), /Invalid widget event value/);
  screen = await step(screen, toggle.onChange, true);
  assert.equal(screen.tree.children[4].checked, true);
  assert.equal(screen.state.tab, 1);
});

test('edit, disclosure and picker events reject wrong payloads and round-trip typed values', async () => {
  let screen = await open('forms');
  const [input, readOnly, accordion, date, time, , , progress] = screen.tree.children;
  assert.equal(input.slots.label[0].text, 'Name');
  assert.equal(input.privateUiOnly, undefined);
  assert.equal(input.slots.supportingText[0].text, 'Label only');
  assert.equal(input.isPassword, true);
  assert.equal(readOnly.onChange, undefined);
  assert.equal(accordion.children, undefined);
  assert.equal(progress.progress, 0.45);
  assert.equal(progress.color, 'primary');
  await assert.rejects(step(screen, input.onChange, 'x'.repeat(16385)), /Invalid widget event value/);
  await assert.rejects(step(screen, date.onChange, 1), /Invalid widget event value/);
  await assert.rejects(step(screen, time.onChange, {hour:24,minute:0}), /Invalid widget event value/);
  await assert.rejects(step(screen, time.onChange, {hour:8,minute:30,source:'forged'}), /Invalid widget event value/);
  screen = await step(screen, input.onChange, 'Alice');
  screen = await step(screen, accordion.onChange, true);
  screen = await step(screen, date.onChange, 0);
  screen = await step(screen, time.onChange, {hour:17,minute:25});
  assert.equal(screen.tree.children[0].value, 'Alice');
  assert.equal(screen.tree.children[2].children[0].text, 'Clear');
  assert.equal(screen.state.date, 0);
  assert.deepEqual(screen.state.time, {hour:17,minute:25});
});

test('declared versions gate confirmation and custom buttons replace shadowed handlers', async () => {
  await assert.rejects(open('forms', '1.0.0'), /Compose.UI.AlertDialog requires ToolPkg API 1.0.1/);
  let screen = await open('forms', '1.0.1');
  const [, , , , , alert, time] = screen.tree.children;
  assert.equal(alert.slots.title[0].text, 'Confirm selection');
  assert.equal(alert.onConfirm, undefined);
  screen = await step(screen, alert.slots.confirmButton[0].onClick, null);
  assert.equal(screen.state.decision, 'kept');
  screen = await step(screen, alert.slots.dismissButton[0].onClick, null);
  assert.equal(screen.state.decision, 'discarded');
  screen = await step(screen, time.onDismiss, null);
  assert.equal(screen.state.decision, 'time dismissed');
});

test('hidden and passive widget trees do not publish dispatchable callback tokens', async () => {
  const screen = await invoke({}, '1.2.0', 'renderScreen("choose",{expanded:true},null,null,null,{passive:true})');
  const menu = screen.tree.children[1];
  assert.equal(menu.children[1].onClick, undefined);
  assert.equal(menu.onDismiss, undefined);
  const body = `routes.set('hidden',{id:'hidden',route:'hidden',callback:({UI})=>UI.MaterialTheme({content:[
    UI.BadgedBox({visible:false,content:UI.Button({text:'hidden',onClick:()=>{throw Error('Hidden callback');}})}),
    UI.Tab({selected:true,content:UI.Text({text:'visible'})}),
    UI.PrimaryTabRow({selectedTabIndex:4,tabs:[UI.Tab({selected:true,onClick:()=>{throw Error('Invalid group');}})]}),
  ]})});`;
  const hidden = await invoke({op:'screen',route:'hidden'}, '1.2.0', 'dispatch(args)', body);
  assert.equal(hidden.tree.children[0].children, undefined);
  assert.equal(hidden.tree.children[2].unavailable, true);
  await assert.rejects(invoke({op:'screen',route:'hidden',action:'0.2.s0.0:widget-Tab-click'}, '1.2.0', 'dispatch(args)', body),
    /no longer available/);
});

test('content budgets include primitive children and nested decoration slots', async () => {
  const body = `routes.set('limit',{id:'limit',route:'limit',callback:({UI})=>{
    if (args.kind==='text') return UI.Badge({content:'a'.repeat(16385)});
    if (args.kind==='count') return UI.MaterialTheme({content:Array(1024).fill('x')});
    let node=UI.Text({text:'deep'});
    for(let i=0;i<21;i++) node=UI.MaterialTheme({content:node});
    return node;
  }});`;
  const limited = kind => invoke({op:'screen',route:'limit',kind}, '1.2.0', 'dispatch(args)', body);
  await assert.rejects(limited('text'), /Screen exceeds text limits/);
  await assert.rejects(limited('count'), /Screen exceeds view limits/);
  await assert.rejects(limited('depth'), /Screen exceeds view limits/);
});
