// Views are returned as a data tree. Callbacks never cross the process boundary.
const routes = new Map(), surfaces = new Map();
const material = new Proxy(Object.create(null), {get:(_,name)=>{
  const token=alpha=>Object.freeze({__colorToken:String(name),alpha,
    copy:options=>token(options?.alpha),toString:()=>String(name),toJSON:()=>String(name)});
  return token(undefined);
}});
const modifierNames = Object.freeze([
  "fillMaxSize", "fillMaxWidth", "fillMaxHeight", "width", "height", "requiredWidth", "requiredHeight",
  "size", "requiredSize", "padding", "offset", "widthIn", "heightIn", "sizeIn", "requiredWidthIn",
  "requiredHeightIn", "requiredSizeIn", "defaultMinSize", "wrapContentWidth", "wrapContentHeight", "wrapContentSize",
  "aspectRatio", "alpha", "rotate", "scale", "zIndex", "background", "border", "clip", "clipToBounds", "shadow",
  "clickable", "imePadding", "statusBarsPadding", "navigationBarsPadding", "systemBarsPadding", "safeDrawingPadding",
  "weight", "align", "matchParentSize"
]);
const modifierCallbacksUnavailable = ["combinedClickable", "tapGestures", "dragGestures", "transformGestures",
  "onSizeChanged", "onGloballyPositioned"];
const modifierLimit = 24;
const modifierObjectKeys = ["all", "horizontal", "vertical", "start", "top", "end", "bottom", "x", "y",
  "min", "max", "minWidth", "maxWidth", "minHeight", "maxHeight", "align", "unbounded", "elevation", "shape", "clip",
  "type", "colors", "__colorToken", "alpha", "cornerRadius", "radius", "topStart", "topEnd", "bottomStart", "bottomEnd",
  "topLeft", "topRight", "bottomLeft", "bottomRight"];
const modifierChains = new WeakMap();
function modifierValue(chain) {
  return {__modifierOps:modifierChains.get(chain).map(({name,args})=>({name,args:[...args]}))};
}
const modifierMethods = {
  get __modifierOps() { return modifierValue(this).__modifierOps; },
  toJSON() { return modifierValue(this); }
};
for (const name of modifierNames) modifierMethods[name]=function(...args) {
  const ops=modifierChains.get(this);
  check(ops && ops.length<modifierLimit && args.length<=4,"Modifier exceeds argument or chain limits");
  return modifier([...ops,{name,args}]);
};
for (const name of modifierCallbacksUnavailable) modifierMethods[name]=()=>{
  throw new Error("Unavailable modifier: "+name);
};
Object.freeze(modifierMethods);
function modifier(ops = []) {
  const chain=Object.create(modifierMethods);
  modifierChains.set(chain,ops);
  return Object.freeze(chain);
}
function modifierArg(value, depth=0) {
  if (value==null) return null;
  if (typeof value==="number" && Number.isFinite(value)) return value;
  if ((typeof value==="string" && value.length<=64) || typeof value==="boolean") return value;
  check(depth<4 && typeof value==="object","Invalid modifier argument");
  if(Array.isArray(value)) {
    check(value.length>=2 && value.length<=16,"Invalid gradient stops");
    return Array.from(value,item=>modifierArg(item,depth+1));
  }
  const result=Object.create(null);
  for(const key of modifierObjectKeys) {
    const field=own(value,key)?value[key]:undefined;
    if(field!==undefined) result[key]=modifierArg(field,depth+1);
  }
  return result;
}
function projectModifiers(value, action) {
  if(value==null) return undefined;
  const ops=value.__modifierOps;
  check(Array.isArray(ops) && ops.length<=modifierLimit,"Invalid modifier chain");
  return Array.from(ops, (op,index)=>{
    const name=op?.name;
    check(object(op) && modifierNames.includes(name),"Invalid or unavailable modifier");
    const args=op.args ?? [];
    check(Array.isArray(args) && args.length<=4,"Invalid modifier arguments");
    if(name==="clickable") {
      const fn=typeof args[0]==="function" ? args[0] : args[0]?.onClick;
      check(args.length===1 && typeof fn==="function","Invalid clickable callback");
      return {name,args:[action(fn,"modifier-click-"+index)]};
    }
    return {name,args:Array.from(args,item=>modifierArg(item))};
  });
}
const Modifier = modifier();
const MaterialTheme = {colorScheme:material,typography:material,shapes:material};
const Icons = new Proxy(material,{get:(_,name)=>["Default","Filled","Outlined","Rounded"].includes(name)?material:String(name)});
function node(type, props, children) {
  if (typeof props==="string" || typeof props==="number") props={text:String(props)};
  if (Array.isArray(props)) {children=props; props={};}
  props=props || {};
  const nested=children ?? props.children ?? props.content ?? [];
  return {type,props,children:typeof nested==="function" ? nested() : nested};
}
const UI = new Proxy(Object.create(null), {get:(_,name)=>
  name==="then"?undefined:(props,children)=>node(String(name),props,children)
});
const inflight = new Set();
function tracked(job) {
  const promise=Promise.resolve(job);
  inflight.add(promise);
  promise.then(()=>inflight.delete(promise),()=>inflight.delete(promise));
  return promise;
}
async function settle() {
  for(let i=0;i<8 && inflight.size;i++) await Promise.allSettled([...inflight]);
}
const routeOf = key => {
  if (key.startsWith("xml:")) {
    const [path,name]=key.slice(4).split(":").map(decodeURIComponent);
    check(own(factories,path) && name,"Unknown XML view");
    return {id:name,title:name,route:key,screen:[path,name]};
  }
  if (key.startsWith("function:") && spec.exports.includes(key.slice(9))) {
    const name=key.slice(9);
    return {id:name,title:name,route:key,callback:ctx=>{
      const [data,setData]=ctx.useState("params","{}"),[out,setOut]=ctx.useState("output","");
      return UI.Column({},[
        UI.TextField({value:data,label:"JSON",onValueChange:setData}),
        UI.Button({text:name,onClick:async()=>setOut(plain(await moduleFunction(spec.main,name)(JSON.parse(data))))}),
        UI.Text({text:out})
      ]);
    }};
  }
  const template=spec.templates.find(item=>key==="template:"+item.id);
  if(template) return {id:template.id,title:template.title,route:key,callback:ctx=>{
    const [path,setPath]=ctx.useState("path","");
    return UI.Column({},[UI.Button({text:template.key,onClick:async()=>setPath(await ToolPkg.readResource(template.key))}),UI.Text({text:path})]);
  }};
  const route=routes.get(String(key).trim().toLowerCase());
  if(route)return route;
  const matching=[...routes.values()].filter(item=>item.kind==="UiRoute" && item.id.toLowerCase()===key.trim().toLowerCase());
  check(matching.length===1,"Unknown UI route: "+String(key));
  return matching[0];
};
function visitNode(raw,path,depth,frame,restore=true) {
  check(depth<=20 && ++frame.count<=1024,"Screen exceeds view limits");
  if (Array.isArray(raw)) raw=node("Column",{},raw);
  check(object(raw) && typeof raw.type==="string","Invalid screen node");
  const p=raw.props || raw;
  if (restore) {
    if (p.visible===false || widgetSlots[raw.type] || unavailableWidgets.has(raw.type)) return {p,type:raw.type,items:[]};
    if (typeof p.onLoad==="function") frame.loaders.set(path+":"+raw.type+":"+String(p.key ?? ""),p.onLoad);
  }
  const items=[raw.children ?? p.children ?? p.content ?? []].flat(3).filter(v=>v!=null && v!==false);
  if (!widgetSlots[raw.type]?.includes("text") && object(p.text) && p.text.type) items.unshift(p.text);
  return {p,type:raw.type,items};
}
const widgetSlots = Object.assign(Object.create(null), {
  DropdownMenu:[], DropdownMenuItem:["text","leadingIcon","trailingIcon"],
  Badge:[], BadgedBox:["badge"], MaterialTheme:[], ListItem:["headlineContent","overlineContent","supportingContent","leadingContent","trailingContent"],
  TextField:["label","placeholder","supportingText","leadingIcon","trailingIcon","prefix","suffix"],
  OutlinedTextField:["label","placeholder","supportingText","leadingIcon","trailingIcon","prefix","suffix"],
  BasicTextField:["label","placeholder","supportingText","leadingIcon","trailingIcon","prefix","suffix"],
  AlertDialog:["title","text","icon","confirmButton","dismissButton"], Dialog:[],
  TimePickerDialog:["title","confirmButton","dismissButton","modeToggleButton"], DatePicker:[], TimePicker:[],
  AssistChip:["label","leadingIcon","trailingIcon"], ElevatedAssistChip:["label","leadingIcon","trailingIcon"],
  FilterChip:["label","leadingIcon","trailingIcon"], ElevatedFilterChip:["label","leadingIcon","trailingIcon"],
  SuggestionChip:["label","icon"], ElevatedSuggestionChip:["label","icon"], InputChip:["label","avatar","leadingIcon","trailingIcon"],
  FilledIconButton:[], FilledTonalIconButton:[], OutlinedIconButton:[],
  IconToggleButton:[], FilledIconToggleButton:[], FilledTonalIconToggleButton:[], OutlinedIconToggleButton:[],
  FloatingActionButton:[], SmallFloatingActionButton:[], LargeFloatingActionButton:[], ExtendedFloatingActionButton:[],
  Tab:[], LeadingIconTab:["text","icon"], PrimaryTabRow:["tabs","divider"], SecondaryTabRow:["tabs","divider"],
  PrimaryScrollableTabRow:["tabs","divider"], SecondaryScrollableTabRow:["tabs","divider"],
  NavigationDrawerItem:["label","icon","badge"], NavigationRailItem:["label","icon"], WideNavigationRailItem:["label","icon"],
  NavigationBar:[], NavigationBarItem:["label","icon"], ShortNavigationBar:[], ShortNavigationBarItem:["label","icon"],
  NavigationRail:["header"], WideNavigationRail:["header"], PermanentDrawerSheet:[], DismissibleDrawerSheet:[],
  ProvideTextStyle:[], BoxWithConstraints:[], BasicText:[], DisableSelection:[], SelectionContainer:[],
  Scaffold:["topBar","bottomBar","floatingActionButton","snackbarHost"], Snackbar:["action","dismissAction"],
  AdaptiveSidePanel:["side"], Accordion:["header"], VerticalDivider:[], RadioButton:[],
});
const unavailableWidgets = new Set(["AiChat","AndroidView","Image","Canvas","SnackbarHost","PullToRefreshBox","VerticalDragHandle",
  "ModalDrawerSheet","ModalNavigationDrawer","DismissibleNavigationDrawer","PermanentNavigationDrawer","ModalWideNavigationRail"]);
const widgetClicks = new Set(["Text","BasicText","Markdown","Label","Row","Column","Box","Card","ElevatedCard","OutlinedCard","Surface",
  "Button","ElevatedButton","FilledTonalButton","OutlinedButton","TextButton","IconButton","FilledIconButton","FilledTonalIconButton",
  "OutlinedIconButton","RadioButton","DropdownMenuItem","AssistChip","ElevatedAssistChip","FilterChip","ElevatedFilterChip",
  "SuggestionChip","ElevatedSuggestionChip","InputChip","FloatingActionButton","SmallFloatingActionButton","LargeFloatingActionButton",
  "ExtendedFloatingActionButton","Tab","LeadingIconTab","NavigationDrawerItem","NavigationRailItem","WideNavigationRailItem",
  "NavigationBarItem","ShortNavigationBarItem"]);
const widgetChecks = new Set(["Switch","Checkbox","RadioButton","IconToggleButton","FilledIconToggleButton","FilledTonalIconToggleButton",
  "OutlinedIconToggleButton","Accordion","AdaptiveSidePanel"]);
const widgetFields = new Set(["TextField","OutlinedTextField","BasicTextField"]);
const widgetDialogs = new Set(["Dialog","AlertDialog","TimePickerDialog"]);
const legacyWidgetTypes = new Set(["TextField","OutlinedTextField","BasicTextField","Dialog","AlertDialog","AssistChip",
  "FilterChip","SuggestionChip","InputChip","FilledIconButton","FloatingActionButton","ExtendedFloatingActionButton",
  "RadioButton","SelectionContainer"]);
const widgetChildren = new Set(["Text","Markdown","Label","Icon","Column","Row","Box","Spacer","Divider","HorizontalDivider",
  "LazyColumn","LazyRow","LinearProgressIndicator","CircularProgressIndicator","Card","OutlinedCard","ElevatedCard","Surface",
  "Button","TextButton","ElevatedButton","OutlinedButton","FilledTonalButton","IconButton","Checkbox","Switch","RadioButton","Slider"]);
const widgetDay = value => Number.isSafeInteger(value) && value >= -2208988800000 && value <= 4102358400000 && value % 86400000 === 0;
const widgetTime = value => object(value) && Object.keys(value).length===2 && own(value,"hour") && own(value,"minute") &&
  Number.isInteger(value.hour) && value.hour>=0 && value.hour<24 && Number.isInteger(value.minute) && value.minute>=0 && value.minute<60;
function widgetEvent(type,name) {
  if (name==="click" && widgetClicks.has(type) || name==="confirm" && widgetDialogs.has(type) ||
    name==="dismiss" && (widgetDialogs.has(type) || type==="DropdownMenu")) return value=>value==null;
  if (name!=="change") return undefined;
  if (widgetChecks.has(type)) return value=>typeof value==="boolean";
  if (widgetFields.has(type)) return value=>typeof value==="string" && value.length<=16384;
  if (type==="Slider") return Number.isFinite;
  if (type==="DatePicker") return widgetDay;
  if (type==="TimePicker") return widgetTime;
}
const decorationSlots = new Set(["label","placeholder","supportingText","leadingIcon","trailingIcon","prefix","suffix","title","text",
  "icon","badge","avatar","headlineContent","overlineContent","supportingContent","leadingContent","trailingContent","divider","header"]);
const tabRows = new Set(["PrimaryTabRow","PrimaryScrollableTabRow","SecondaryTabRow","SecondaryScrollableTabRow"]);
const tabTypes = new Set(["Tab","LeadingIconTab"]);
const navItems = {NavigationBar:"NavigationBarItem",ShortNavigationBar:"ShortNavigationBarItem",
  NavigationRail:"NavigationRailItem",WideNavigationRail:"WideNavigationRailItem"};
const flattenWidgetSlot = value => [value].flat(3).filter(item=>item!=null && item!==false);
const renderedWidgetSlot = value => typeof value==="string" || flattenWidgetSlot(value).some(item=>object(item) && typeof item.type==="string");
function widgetText(value,frame) {
  frame.textBytes=(frame.textBytes ?? 0)+value.length;
  check(value.length<=16384 && frame.textBytes<=262144,"Screen exceeds text limits");
  return value;
}
async function renderNode(raw,path,depth,frame,inWidget=false,interactive=true,decoration=false,parentType) {
  if (typeof raw==="string" || typeof raw==="number") {
    check(depth<=20 && ++frame.count<=1024,"Screen exceeds view limits");
    return {type:"Text",text:widgetText(String(raw),frame)};
  }
  const {p,type,items}=visitNode(raw,path,depth,frame,false);
  check(type.length<=96,"Invalid screen node type");
  if ((type==="Dialog" || type==="AlertDialog") &&
      [p.title,p.text,p.icon,p.confirmButton,p.dismissButton].some(v=>typeof v!=="string" && renderedWidgetSlot(v))) {
    atLeast("1.0.1","Compose.UI."+type);
  }
  const slots=widgetSlots[type];
  const scoped=inWidget || slots!==undefined;
  if (p.visible===false) return {type,visible:false};
  if (unavailableWidgets.has(type) || type==="NavigationBarItem" && parentType!=="NavigationBar" ||
      inWidget && !slots && !widgetChildren.has(type) ||
      decoration && !["Text","BasicText","Icon","Divider","HorizontalDivider","Badge","Markdown","LazyColumn","Column","Row","Spacer","Box"].includes(type)) return {type,unavailable:true};
  if (tabRows.has(type)) {
    const tabs=renderedWidgetSlot(p.tabs)?flattenWidgetSlot(p.tabs):items;
    if (!Number.isInteger(p.selectedTabIndex) || p.selectedTabIndex<0 || p.selectedTabIndex>=tabs.length ||
        tabs.some(tab=>!tabTypes.has(tab?.type) || (tab.props ?? tab).visible===false)) return {type,unavailable:true};
  }
  const active=interactive && p.enabled!==false;
  if (!scoped && typeof p.onLoad==="function") frame.loaders.set(path+":"+type+":"+String(p.key ?? ""),p.onLoad);
  const action=(fn,name) => {
    if(typeof fn!=="function") return undefined;
    const validate=scoped?widgetEvent(type,/^modifier-click-[0-9]+$/.test(name)?"click":name):undefined;
    if (scoped && (!active || frame.scope?.passive || !validate)) return undefined;
    const token=path+":"+(scoped?"widget-"+type+"-":"")+name;
    frame.handlers.set(token,validate ? value=>{
      check(validate(value),"Invalid widget event value");
      return name==="change"?fn(value):fn();
    } : fn);
    return token;
  };
  const modifierOps=projectModifiers(p.modifier,action);
  if(type==="WebView") {
    const web=await webNode(p,action,path,frame);
    if(modifierOps?.length) web.modifierOps=modifierOps;
    return web;
  }
  const out={type};
  if (slots && !legacyWidgetTypes.has(type)) out.privateUiOnly=true;
  const layout=["fillMaxSize","fillMaxWidth","fillMaxHeight","width","height","size","weight","zIndex","spacing",
    "horizontalAlignment","verticalAlignment","horizontalArrangement","verticalArrangement","contentAlignment","color","containerColor"];
  for (const field of ["title","label","placeholder","description","subtitle","supportingText","text","icon","name","tint","value",
    "checked","selected","enabled","style","progress","confirmText","dismissText","singleLine","min","max","password",
    "visible","selectedIndex","selectedTabIndex","expanded","open","contentDescription","maxLines","minLines","key",
    "readOnly","isError","isPassword","contentColor","strokeWidth","thickness","softWrap","overflow","actionOnNewLine",
    "initialSelectedDateMillis","initialHour","initialMinute","is24Hour","alwaysShowLabel","railExpanded","edgePadding",
    "drawerTonalElevation","tonalElevation","propagateMinConstraints",...layout]) {
    const val=p[field];
    if (typeof val==="string") out[field]=widgetText(val,frame);
    else if (typeof val==="number" && Number.isFinite(val) || typeof val==="boolean") out[field]=val;
    else if (object(val) && !val.type && ["title","label","description","text"].includes(field)) out[field]=widgetText(localized(val),frame);
    else if (val?.toJSON && ["color","containerColor","contentColor","tint","style"].includes(field)) out[field]=widgetText(String(val),frame);
  }
  if(modifierOps?.length) out.modifierOps=modifierOps;
  if (p.padding!=null) out.padding=p.padding;
  out.onClick=action(p.onClick ?? p.onTap ?? p.onSelect,"click");
  out.onChange=action(widgetFields.has(type) && p.readOnly===true ? undefined :
    type==="DatePicker" ? p.onDateChange : type==="TimePicker" ? p.onTimeChange :
    type==="Accordion" ? p.onExpandedChange : type==="AdaptiveSidePanel" ? p.onOpenChanged :
    p.onCheckedChange ?? p.onValueChange ?? p.onChange,"change");
  out.onConfirm=action(scoped && renderedWidgetSlot(p.confirmButton)?undefined:p.onConfirm,"confirm");
  out.onDismiss=action(scoped && (renderedWidgetSlot(p.dismissButton) || type==="DropdownMenu" && p.expanded!==true)
    ?undefined:p.onDismiss ?? p.onDismissRequest,"dismiss");
  if (widgetDialogs.has(type)) {
    out.closeOnConfirm=p.closeOnConfirm!==false;
    out.closeOnDismiss=type!=="TimePickerDialog" && (p.onDismiss ? p.closeOnDismiss!==false : p.closeOnDismissRequest!==false);
  }
  if (slots?.length) {
    out.slots={};
    for (const [i,name] of slots.entries()) {
      const val=p[name];
      if (val==null || typeof val==="string" || object(val) && !val.type) continue;
      const children=flattenWidgetSlot(val);
      const decorative=decorationSlots.has(name) && !(name==="header" && ["NavigationRail","WideNavigationRail"].includes(type));
      if (name==="side" && p.open!==true) continue;
      out.slots[name]=[];
      for (const [j,item] of children.entries()) {
        out.slots[name].push(await renderNode(item,path+".s"+i+"."+j,depth+1,frame,true,active&&!decorative,decorative));
      }
    }
  }
  if(items.length && !(tabRows.has(type) && renderedWidgetSlot(p.tabs)) &&
    (type!=="DropdownMenu" && type!=="Accordion" || p.expanded===true)) {
    out.children=[];
    const passiveContent=["Badge","ListItem","TextField","OutlinedTextField","BasicTextField","DatePicker","TimePicker","Snackbar"].includes(type) ||
      widgetChecks.has(type) && type!=="Accordion" && type!=="AdaptiveSidePanel" ||
      widgetClicks.has(type) && !["Row","Column","Box","Card","ElevatedCard","OutlinedCard","Surface"].includes(type);
    for(const [i,item] of items.entries()) {
      const allowed=own(navItems,type) ? item?.type===navItems[type] : item?.type!=="NavigationBarItem";
      if (!allowed) {
        check(depth<20 && ++frame.count<=1024,"Screen exceeds view limits");
        out.children.push({type:typeof item?.type==="string"?widgetText(item.type,frame):"Text",unavailable:true});
        continue;
      }
      out.children.push(await renderNode(item,path+"."+i,depth+1,frame,scoped,active&&(!scoped||!passiveContent),
        decoration||scoped&&passiveContent,type));
    }
  }
  return out;
}
function measureScreenText(input, options={}) {
  const value=object(input)?input:{...options,text:input};
  const bound=(number, fallback, maximum)=>
    typeof number==="number" && Number.isFinite(number)?Math.min(maximum,Math.max(0,number)):fallback;
  const maxWidth=bound(value.maxWidth,8192,8192), maxHeight=bound(value.maxHeight,8192,8192);
  const measurement={
    text:String(value.text ?? "").slice(0,16000),
    fontSize:bound(value.fontSize,14,512) || 14,
    minWidth:bound(value.minWidth,0,maxWidth), minHeight:bound(value.minHeight,0,maxHeight),
    maxWidth, maxHeight, maxLines:Math.max(1,Math.floor(bound(value.maxLines,1024,1024))),
    overflow:value.overflow==="ellipsis"?"ellipsis":"clip"
  };
  try {
    const native=request("toolpkg_measure_text",measurement);
    if(Number.isFinite(native?.width) && Number.isFinite(native?.height))return native;
  } catch (failure) {
    // Standalone guests can estimate without an Android text renderer.
  }
  const {text,fontSize,minWidth,minHeight,maxLines}=measurement;
  const lineWidth=Math.max(1,Math.floor(maxWidth/fontSize));
  let width=0, lines=0;
  for (const line of text.split(/\r?\n/)) {
    const glyphs=Array.from(line).length;
    width=Math.max(width,Math.min(glyphs,lineWidth)*fontSize);
    lines+=Math.max(1,Math.ceil(glyphs/lineWidth));
    if(lines>=maxLines)break;
  }
  return {width:Math.max(minWidth,Math.min(maxWidth,width)),
    height:Math.max(minHeight,Math.min(maxHeight,Math.min(maxLines,lines)*fontSize*1.5))};
}
function screenContext(state, specifier, event, scope, frame) {
  const set=(key,v)=> {
    check(typeof key==="string" && key.length>0 && key.length<=128 && !["constructor","prototype","__proto__"].includes(key),"Invalid state key");
    state[key]=typeof v==="function"?v(state[key]):v;
  };
  const memo=state["@memo"] ??= Object.create(null);
  const memoKey=key=>{
    check(typeof key==="string" && key.length>0 && key.length<=128 && !["constructor","prototype","__proto__"].includes(key),"Invalid memo key");
    return key;
  };
  return {
    UI,Modifier,MaterialTheme,Icons,params:specifier.params || {},moduleSpec:specifier, state,
    useState(key,v) {
      if (!own(state,key)) set(key,v);
      return [state[key],value=>set(key,value)];
    },
    useMemo(key,fn) {
      if(typeof key==="function")return key();
      memoKey(key);
      if(!own(memo,key))memo[key]=fn();
      return memo[key];
    },
    useRef(key,init) {
      memoKey(key);
      if(!own(memo,key))memo[key]=init;
      return {get current(){return memo[key];},set current(value){memo[key]=value;}};
    },
    useMutable(key,init) {
      memoKey(key);
      if(!own(memo,key))memo[key]=init;
      return [memo[key],value=>{memo[key]=value;}];
    },
    getState:key=>state[key],getEnv,setEnv,getLang,language:getLang(),locale:getLang(),
    setEnvs:values=>setEnvs(values), toolCall,
    openFilePicker:opts=>emit("toolpkg_pick",opts || {}),
    createWebViewController:key=>makeWebController(key,frame),
    measureText:measureScreenText,
    getCurrentPackageName:()=>spec.id,getCurrentToolPkgId:()=>spec.id,
    getModuleSpec:()=>specifier,getCurrentUiModuleId:()=>specifier.id,
    getAvailableRoutes:()=>Array.from(routes.values(),r=>r.route),
    listRoutes:()=>Array.from(routes.values(),r=>({routeId:r.route,runtime:"compose_dsl",title:r.title,toolPkgUiModuleId:r.id})),
    formatTemplate:(template,values={})=>String(template).replace(/\{([^}]+)\}/g,(match,key)=>own(values,key)?String(values[key]):match),
    isPackageImported:id=>id===spec.id || spec.tools.some(t=>t.owner===id),
    resolveToolName:({packageName,toolName})=>spec.tools.find(t=>(!packageName || t.owner===packageName || packageName===spec.id) && t.name===toolName)?.alias ?? toolName,
    callTool:toolCall, showToast:message=>System.toast(message),
    navigate:(key,params)=>{event.next={route:routeOf(key).route,state:{},params};},
    close:()=>{event.closed=true;}, dismiss:()=>{event.closed=true;},
    reportError:message=>{throw new Error(String(message));}
  };
}
let screenSequence=0;
async function renderScreen(route,state={},action=null,value,params,scope={},pageInstance) {
  const page=typeof route==="string"?routeOf(route):route;
  const entry=page.screen;
  const handler=page.callback || moduleFunction(entry[0],entry[1]);
  const local=Object.assign(Object.create(null),copy(state || {})),event={};
  const pageKey=pageInstance ?? host.randomUUID?.() ?? String(++screenSequence);
  const specifier={id:page.id,route:page.route,params:params ?? page.params ?? {}};
  const frame=webFrame(local,scope);
  const control=screenContext(local,specifier,event,scope,frame);
  frame.revive=mount=>restoreWebMount(mount,frame,handler,specifier);
  const render=async()=>{
    frame.handlers.clear();
    frame.loaders.clear();
    frame.count=0;
    frame.textBytes=0;
    frame.rendered.clear();
    return renderNode(await handler(control),"0",0,frame);
  };
  let tree=await render();
  let receipt;
  if(action) {
    const fn=frame.handlers.get(action);
    if(!fn && action.split(":")[1]?.startsWith("web-")) {
      return {route:page.route,page:pageKey,title:page.title,state:local,params:control.params,tree};
    }
    check(fn,"Screen action is no longer available");
    receipt=await fn(value);
    await settle();
    if (event.next) return renderScreen(event.next.route,{},null,null,event.next.params,scope);
    if (event.closed) return {closed:true};
    tree=await render();
  }
  if (!scope?.passive) {
    const loadedPaths=new Set(Array.isArray(local["@loads"])?local["@loads"]:[]);
    for(let pass=0;pass<4;pass++) {
      const fresh=[...frame.loaders].filter(([key])=>!loadedPaths.has(key));
      if(!fresh.length)break;
      for(const [key,initialize] of fresh) {
        loadedPaths.add(key);
        await runWebMount(key,initialize,frame);
      }
      await settle();
      tree=await render();
    }
    local["@loads"]=[...frame.loaders.keys()].filter(key=>loadedPaths.has(key));
  }
  pruneWebMounts(frame);
  return {route:page.route,page:pageKey,title:page.title,state:local,params:control.params,tree,
    receipt:action?.includes(":web-message-")?receipt:undefined};
}
async function windowAction(action, params) {
  atLeast("1.1.0","ToolPkg.ui.floatingWindows."+action);
  check(!registering,"No window actions during registration");
  const call=opts=>request("toolpkg_window",{action,...opts});
  if(action==="open"){
    check(object(params) && typeof params.route==="string" && (params.state===undefined || object(params.state)),"Invalid open options");
    const page=routeOf(params.route);
    check(page.kind==="UiRoute","Expected registered UiRoute");
    return call({id:params.id,options:params.options ?? {},screen:await renderScreen(page,params.state)});
  }
  if(action==="update"){
    const old=request("toolpkg_window",{action:"snapshot",id:params.id});
    check(object(params.options) && (params.state===undefined || object(params.state)),"Invalid update options");
    const updates=Object.fromEntries(Object.entries(params.state ?? {}).filter(([key])=>!key.startsWith("@")));
    const screen=await renderScreen(old.route,{...old.state,...updates},null,null,old.params,undefined,old.page);
    return call({id:params.id,revision:old.revision,options:params.options,screen});
  }
  const response=call(params);
  return action==="close"?undefined:response;
}
const floatingWindows = Object.freeze({
  capabilities:()=>tracked(windowAction("capabilities",{})),
  requestPermission:()=>tracked(windowAction("requestPermission",{})),
  open:opts=>tracked(windowAction("open",opts)),
  update:(id,options,state)=>tracked(windowAction("update",{id,options,state})),
  show:id=>tracked(windowAction("show",{id})),hide:id=>tracked(windowAction("hide",{id})),
  close:id=>tracked(windowAction("close",{id})),list:()=>tracked(windowAction("list",{}))
});
