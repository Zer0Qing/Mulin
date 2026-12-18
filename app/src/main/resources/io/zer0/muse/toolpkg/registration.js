const registrations = new Map(), order = (a,b)=>(Number(a.order)||0)-(Number(b.order)||0);
const kinds = ["ToolboxUiModule","UiRoute","NavigationEntry","DesktopWidget","AppLifecycleHook","MessageProcessingPlugin",
  "XmlRenderPlugin","InputMenuTogglePlugin","ChatInputHook","ChatViewHook","ChatMessageHook","ChatMessageMenuItem",
  "ChatRuntimeHook","ToolLifecycleHook","PromptInputHook","PromptHistoryHook","PromptEstimateHistoryHook",
  "SystemPromptComposeHook","ToolPromptComposeHook","PromptFinalizeHook","PromptEstimateFinalizeHook","SummaryGenerateHook","AiProvider"];
let registered = false;
function screenRef(value) {
  if(typeof value === "function") return exported(value);
  check(typeof value === "string" && value.trim(),"Invalid screen");
  return [modulePath("",value.trim()),"default"];
}
const fnRef = fn => {
  check(typeof fn==="function","An exported function is required");
  exported(fn);return fn;
};
function registerItem(kind, def) {
  check(registering,"Registration session is not active");
  if (kind==="ChatMessageMenuItem" || kind==="ChatRuntimeHook") atLeast("1.0.1",kind);
  check(object(def) && typeof def.id==="string" && def.id.trim().length>0 && def.id.length<=128,"Missing or invalid "+kind+" ID");
  const id=def.id.trim(), key=kind+":"+id.toLowerCase();
  check(registrations.size<128 && !registrations.has(key), "Too many or duplicate registrations: "+id);
  const item={...def,id,kind,title:localized(def.title ?? def.displayName ?? def.name,id)};
  switch (kind) {
    case "UiRoute":case "ToolboxUiModule": {
      check(!def.runtime || def.runtime==="compose_dsl","Unsupported UI runtime");
      item.screen=screenRef(def.screen);
      item.route=String(def.route || def.routeId || ("toolpkg:"+spec.id+":"+(kind==="UiRoute"?"ui":"toolbox")+":"+id)).trim();
      const key=item.route.toLowerCase();
      check(key && !routes.has(key),"Duplicate or empty UI route");
      routes.set(key,item);
      if (kind==="ToolboxUiModule") surfaces.set("module:"+id,item);
      break;
    }
    case "NavigationEntry":
      check(["toolbox","main_sidebar_plugins"].includes(def.surface),"Unknown navigation surface");
      item.route=def.route || def.routeId;
      if(def.action) item.function=fnRef(def.action.function || def.action);
      check(item.route || item.function,"No route or navigation action");
      surfaces.set("link:"+id,item);
      break;
    case "DesktopWidget":
      item.route=def.route || def.routeId;
      item.render=def.render || def.renderRouteId || item.route;
      item.subtitle=localized(def.subtitle,"");
      surfaces.set("widget:"+id,item);
      break;
    case "AiProvider":
      for(const key of ["listModels","sendMessage","testConnection","cancel","calculateInputTokens"]) {
        if(def[key]) fnRef(def[key].function);
      }
      check(def.listModels && def.sendMessage,"Incomplete AI provider");
      break;
    default:
      item.function=fnRef(def.function);
      if(kind==="AppLifecycleHook") check(typeof def.event==="string" && def.event,"Missing lifecycle event");
      if(kind==="XmlRenderPlugin") check(typeof def.tag==="string" && def.tag.trim(),"Missing XML tag");
      if(kind==="ChatMessageMenuItem") {
        check(def.title && item.title.trim(),"Missing menu label");
        item.senders=Array.from(new Set((def.senders || []).map(x=>String(x).trim().toLowerCase()).filter(Boolean)));
        check(item.senders.every(x=>x==="user" || x==="ai"),"Invalid message sender");
        if(def.dialog) {
          item.dialog={...def.dialog,kind:"Dialog",id,route:"dialog:"+id,screen:screenRef(def.dialog.screen),
            title:localized(def.dialog.title,item.title)};
          check(!routes.has(item.dialog.route.toLowerCase()),"Duplicate route");
          routes.set(item.dialog.route.toLowerCase(),item.dialog);
        }
      }
  }
  registrations.set(key,item);
}
const ToolPkg = {ipc,wasm,background:backgroundRuntime,ui:Object.freeze({floatingWindows}),getConfigDir:getPluginConfigDir,
  resourceInfo: key => emit("toolpkg_resource_info", {key:String(key).trim()}),
  async readResource(key,outputFileName,internal) {
    check(!registering,"No resource export during registration");
    return request("toolpkg_resource",{key:String(key).trim(),outputFileName,internal:internal===true}).path;
  }
};
for(const kind of kinds) {
  const register=definition=>registerItem(kind,definition);
  ToolPkg["register"+kind]=register;
  globalThis["registerToolPkg"+kind]=register;
}
Object.freeze(ToolPkg);
async function register(catalog = false) {
  if(registered || !spec.main) return;
  check(!registering,"Nested registration");
  registering=true;
  try {
    let mod;
    loadingEntry=true;
    try { mod=load(spec.main); } finally { loadingEntry=false; }
    if (spec.exports.length) {
      for (const name of spec.exports) moduleFunction(spec.main,name);
    } else {
      check(typeof mod?.registerToolPkg==="function","Missing registerToolPkg export");
      check((await mod.registerToolPkg())!==false,"Package registration declined");
    }
    for (const item of surfaces.values()) {
      if(item.route) item.route=routeOf(item.route).route;
      if(item.kind==="DesktopWidget"){
        const render=routeOf(item.render);
        check(render.kind==="UiRoute" && routeOf(item.route).kind==="UiRoute","Widget requires owned UI routes");
        item.render=render.route;
      }
    }
    for (const item of routes.values()) moduleFunction(...item.screen);
    registered=true;
  } catch (e) {
    registrations.clear();surfaces.clear();routes.clear();innerIpc.clear();
    throw e;
  } finally { registering=false; }
  if (!catalog && deferredInit.length) {
    for (const init of deferredInit.splice(0)) init();
    // Finish queued setup before the first event observes private storage.
    if (typeof setTimeout==="function") await new Promise(resolve=>setTimeout(resolve,0));
  }
}
const listKind = kind => Array.from(registrations.values()).filter(d=>d.kind===kind)
  .sort((a,b)=>order(a,b) || (a.id < b.id ? -1 : a.id > b.id ? 1 : 0));
const getItem = (kind,id) => {
  const item=registrations.get(kind+":"+String(id).toLowerCase());
  check(item,"Unknown registration: "+id);return item;
};
const eventFor = (item,event,payload) => ({
  event,eventName:event,eventPayload:payload || {},toolPkgId:spec.id,containerPackageName:spec.id,
  pluginId:item.id,hookId:item.id,functionName:item.function?.name || "",timestampMs:Date.now()
});
async function notify(kind,event,payload) {
  const replies=[];
  for(const item of listKind(kind)) {
    if (item.event && item.event!==event) continue;
    const value=await item.function(eventFor(item,event,payload));
    if(value!=null) replies.push(value);
  }
  return replies;
}
const promptTurn = t => ({...t,kind:t.kind || ({tool:"TOOL_RESULT"})[t.role] || String(t.role).toUpperCase()});
const promptText = value => typeof value === "string" && value.trim() !== "";
const promptHistory = value => Array.isArray(value) && value.length > 0 && value.every(t =>
  object(t) && typeof t.content === "string" && ["USER","ASSISTANT","SYSTEM","TOOL_RESULT","TOOL_CALL","SUMMARY"].includes(promptTurn(t).kind));

async function reducePrompt(kind, stage, state, textField, arrayField) {
  for (const item of listKind(kind)) {
    if (item.event && item.event !== stage) continue;
    let value;
    try {
      value = await item.function(eventFor(item,stage,copy({...state,stage})));
    } catch (error) {
      console.warn("Prompt hook failed",kind,item.id);
      continue;
    }
    if (promptText(value) && textField) value = {[textField]:value};
    if (Array.isArray(value) && arrayField) value = {[arrayField]:value};
    if (!object(value)) continue;
    for (const field of ["rawInput","processedInput","systemPrompt","toolPrompt","summaryPrompt","summaryResult"]) {
      if (promptText(value[field]) && value[field].length <= 65536) state[field] = value[field];
    }
    if (Array.isArray(state.availableTools) && Array.isArray(value.availableTools) &&
        value.availableTools.every(tool => object(tool) && typeof tool.name === "string")) {
      const requested = new Map(value.availableTools.map(tool => [tool.name,tool]));
      state.availableTools = state.availableTools.filter(tool => requested.has(tool.name)).map(tool => {
        const description = requested.get(tool.name).description;
        return promptText(description) && description.length <= 4096 ? {...tool,description} : tool;
      });
    }
    for (const field of ["chatHistory","preparedHistory"]) {
      if (promptHistory(value[field])) state[field] = value[field].map(promptTurn);
    }
    if (object(value.metadata)) state.metadata = {...state.metadata,...value.metadata};
  }
}

function synchronizeSystemPrompt(state, previous) {
  if (state.systemPrompt === previous || !promptText(state.systemPrompt)) return;
  const index = state.preparedHistory.findIndex(t => t.kind === "SYSTEM");
  state.preparedHistory = index < 0 ? [{kind:"SYSTEM",content:state.systemPrompt}, ...state.preparedHistory] :
    state.preparedHistory.map((turn,i) => i === index ? {...turn,content:state.systemPrompt} : turn);
}

function updatePromptInput(history, source, content) {
  if (!source) return history;
  const index = history.findLastIndex(turn => turn.kind === "USER" &&
    (source.sourceIndex === undefined ? turn.content === source.content : turn.sourceIndex === source.sourceIndex));
  return history.map((turn,i) => i === index ? {...turn,content} : turn);
}

async function transformPrompt(evt, estimate = false, stages = {}) {
  const original = evt.preparedHistory.map(promptTurn);
  const source = original.findLast(t=>t.kind==="USER");
  const input = source?.content || "";
  const baseSystem = evt.systemPrompt ?? original.find(t => t.kind === "SYSTEM")?.content;
  const state = {...evt,rawInput:evt.rawInput ?? input,processedInput:input,systemPrompt:baseSystem,
    chatHistory:original,preparedHistory:original};
  const ordinary = stages.prompt !== false;
  if (ordinary && !estimate) {
    for (const stage of ["before_process","after_process"]) {
      await reducePrompt("PromptInputHook",stage,state,"processedInput");
    }
    if (state.processedInput !== input) {
      state.chatHistory = updatePromptInput(state.chatHistory,source,state.processedInput);
    }
  }
  const history = estimate ? "PromptEstimateHistoryHook" : "PromptHistoryHook";
  if (ordinary) await reducePrompt(history,"before_prepare_history",state,null,"chatHistory");
  if (state.preparedHistory === original) state.preparedHistory = state.chatHistory;
  if (ordinary) await reducePrompt(history,"after_prepare_history",state,null,"preparedHistory");
  if (state.processedInput !== input) state.preparedHistory = updatePromptInput(state.preparedHistory,source,state.processedInput);
  if (stages.system === true) {
    for (const stage of ["before_compose_system_prompt","compose_system_prompt_sections","after_compose_system_prompt"]) {
      await reducePrompt("SystemPromptComposeHook",stage,state,"systemPrompt");
    }
  }
  synchronizeSystemPrompt(state,baseSystem);
  const composedSystem = state.systemPrompt;
  const composedSuffix = baseSystem && composedSystem?.startsWith(baseSystem.trimEnd()+"\n\n") ?
    composedSystem.slice(baseSystem.trimEnd().length) : undefined;
  const tools = state.availableTools;
  if (ordinary && stages.tools !== false) {
    await reducePrompt("ToolPromptComposeHook","before_compose_tool_prompt",state,"toolPrompt");
    const candidates = state.availableTools;
    const descriptions = Array.isArray(evt.toolPromptItems) && Array.isArray(candidates) ?
      candidates.filter(tool => evt.toolPromptItems.some(item => item.name === tool.name)) : candidates;
    state.availableTools = descriptions;
    await reducePrompt("ToolPromptComposeHook","filter_tool_prompt_items",state,"toolPrompt");
    state.toolPromptItems = state.availableTools;
    state.availableTools = candidates;
    await reducePrompt("ToolPromptComposeHook","filter_tool_call_tools",state,"toolPrompt");
    await reducePrompt("ToolPromptComposeHook","after_compose_tool_prompt",state,"toolPrompt");
    if (Array.isArray(state.toolPromptItems) && Array.isArray(candidates)) {
      const original = new Map(candidates.map(tool => [tool.name,tool.description]));
      const updated = new Map(state.availableTools.map(tool => [tool.name,tool.description]));
      state.toolPromptItems = state.toolPromptItems.map(tool => {
        const description = updated.get(tool.name);
        return description !== undefined && description !== original.get(tool.name) ? {...tool,description} : tool;
      });
    }
  }
  const finalize = estimate ? "PromptEstimateFinalizeHook" : "PromptFinalizeHook";
  for (const stage of ordinary ? ["before_finalize_prompt","before_send_to_model"] : []) {
    const previousInput = state.processedInput;
    const previousSystem = state.systemPrompt;
    await reducePrompt(finalize,stage,state,"processedInput","preparedHistory");
    if (previousInput !== state.processedInput) {
      state.preparedHistory = updatePromptInput(state.preparedHistory,source,state.processedInput);
    }
    synchronizeSystemPrompt(state,previousSystem);
  }
  if (composedSuffix && state.preparedHistory.find(t => t.kind === "SYSTEM")?.content === composedSystem + composedSuffix) {
    // The compose and finalize surfaces can independently append the same block.
    const index = state.preparedHistory.findIndex(t => t.kind === "SYSTEM");
    state.preparedHistory[index] = {...state.preparedHistory[index],content:composedSystem};
  }
  const roles = {USER:"user",ASSISTANT:"assistant",SYSTEM:"system",SUMMARY:"system",TOOL_RESULT:"tool",TOOL_CALL:"assistant"};
  return {
    preparedHistory:state.preparedHistory.map(t=>({role:roles[t.kind],content:t.content,sourceIndex:t.sourceIndex})),
    systemPrompt:state.systemPrompt !== baseSystem ? state.systemPrompt : undefined,
    toolPrompt:state.toolPrompt !== evt.toolPrompt ? state.toolPrompt : undefined,
    toolPromptItems:state.toolPromptItems,
    availableTools:state.availableTools !== tools ? state.availableTools : undefined,
  };
}
async function dispatch(args) {
  const webEvent = args.op === "screen" && typeof args.action === "string" && args.action.split(":")[1]?.startsWith("web-");
  await register(args.op === "catalog" || args.op === "providerCatalog" || args.op === "widget" || webEvent ||
    args.op === "estimatePrompt" || (args.op === "prompt" && args.stages != null) ||
    (args.op === "messageProcessing" && args.probe === true));
  const evt=args.event || {};
  switch(args.op) {
    case "background": {
      check(context().background, "Background service context required");
      await notify("AppLifecycleHook", "application_on_create", {});
      return serveBackgroundIpc();
    }
    case "providerCatalog":
      return {providers:listKind("AiProvider").map(v=>({id:v.id,title:v.title}))};
    case "catalog": {
      const pages=Array.from(surfaces.entries()).map(([key,v])=>({key,title:v.title,order:v.order,kind:v.kind}));
      for(const [key,v] of routes) if (v.kind==="UiRoute" && !Array.from(surfaces.values()).some(s=>s.route===v.route))
        pages.push({key:"route:"+key,title:v.title,kind:v.kind});
      for(const name of spec.exports) pages.push({key:"function:"+name,title:name,kind:"Function"});
      for(const item of spec.templates) pages.push({key:"template:"+item.id,title:item.title,kind:"Template"});
      const menus=listKind("ChatMessageMenuItem").map(v=>({id:v.id,title:v.title,senders:v.senders,order:v.order}));
      const providers=listKind("AiProvider").map(v=>({id:v.id,title:v.title}));
      const renderers=listKind("XmlRenderPlugin").map(v=>({id:v.id,tag:v.tag,title:v.tag}));
      const widgets=listKind("DesktopWidget").map(v=>({id:v.id,title:v.title,subtitle:v.subtitle,order:v.order,clickable:!!v.route}));
      return {pages:pages.sort(order),widgets,menus,renderers,providers,registered:Array.from(registrations.keys())};
    }
    case "open": {
      const entry=surfaces.get(args.key);
      if(args.key.startsWith("function:") || args.key.startsWith("template:")) return renderScreen(args.key,args.state);
      if(!entry) {
        check(args.key.startsWith("route:"),"Unknown navigation entry");
        return renderScreen(args.key.substring(6),args.state);
      }
      if(entry.function){
        const reply=await entry.function(eventFor(entry,"navigation_entry_action",{entryId:entry.id,surface:entry.surface}));
        if(reply?.route) return renderScreen(reply.route,reply.state);
        if(!entry.route)return {closed:true,result:reply};
      }
      return renderScreen(entry.route,args.state);
    }
    case "widget": {
      const widget=getItem("DesktopWidget",args.id);
      return {...await renderScreen(widget.render,{},null,null,undefined,{passive:true}),clickable:!!widget.route};
    }
    case "screen": {
      const scope = webEvent ? {...args.web,passive:true} : args.web;
      return renderScreen(args.route,args.state,args.action,args.value,args.params,scope,args.page);
    }
    case "menu": {
      const item=getItem("ChatMessageMenuItem",args.id);
      check(!item.senders.length || item.senders.includes(evt.message.sender),"Sender not allowed");
      const response=await item.function(eventFor(item,"chat_message_menu_item_click",{...evt,action:"click",menuItemId:item.id}));
      if(response?.dialog && item.dialog) return renderScreen(item.dialog,response.dialog.state ?? {},null,null,response.dialog.moduleSpec);
      return {closed:true,result:response};
    }
    case "system": {
      const state={...evt,systemPrompt:"",useEnglish:!getLang().startsWith("zh")};
      for (const phase of ["before_compose_system_prompt","compose_system_prompt_sections","after_compose_system_prompt"]) {
        await reducePrompt("SystemPromptComposeHook",phase,state,"systemPrompt");
      }
      return state.systemPrompt;
    }
    case "prompt":return transformPrompt(evt,false,args.stages);
    case "estimatePrompt":return transformPrompt(evt,true,args.stages);
    case "messageProcessing": {
      const event = "message_processing";
      if (!args.probe) {
        const item = getItem("MessageProcessingPlugin",args.id);
        return await item.function(eventFor(item,event,{...evt,probeOnly:false,executionId:args.executionId}));
      }
      for (const item of listKind("MessageProcessingPlugin")) {
        try {
          const value = await item.function(eventFor(item,event,{...evt,probeOnly:true}));
          if (value === true || promptText(value) || (object(value) && value.matched !== false)) return {id:item.id};
        } catch (error) {
          console.warn("Message hook probe failed",item.id);
        }
      }
      return null;
    }
    case "intercept": {
      const parameters=Object.fromEntries(Object.entries(evt.args || {}).map(([name,value])=>[name,plain(value)]));
      const payload={toolName:evt.tool,parameters,params:evt.args};
      for (const item of listKind("ToolLifecycleHook")) {
        const response=await item.function(eventFor(item,"tool_call_intercept",payload));
        if (response?.action==="block" || response?.allow===false || response?.type==="block") {
          const reason=response.reason ?? response.message;
          check(promptText(reason),"Tool intercept requires a reason");
          return {action:"block",reason:reason.trim()};
        }
      }
      return {action:"allow"};
    }
    case "event": {
      if(evt.event==="onStartup")return notify("AppLifecycleHook","application_on_create",{});
      if(evt.event==="onMessage")return notify("ChatMessageHook","message_persisted",{message:{sender:"user",content:evt.text},...evt});
      if(evt.event==="onToolCall")return notify("ToolLifecycleHook","tool_call_requested",{toolName:evt.tool});
      if (args.kind==="ChatInputHook" && args.name==="submit_requested") {
        const payload={...evt};
        for (const item of listKind(args.kind)) {
          try {
            const result=await item.function(eventFor(item,args.name,copy(payload)));
            if (["block","consume"].includes(result?.action)) return [result];
            const replacement=typeof result==="string" ? result :
              (!result?.action || result.action==="replace") ? result?.text : undefined;
            if (promptText(replacement)) {
              check(replacement.length<=65536,"Replacement is too long");
              Object.assign(payload,{text:replacement,input:replacement,content:replacement,
                messageContent:replacement,selectionStart:replacement.length,selectionEnd:replacement.length});
            }
          } catch (error) {
            console.warn("Chat input hook failed",item.id);
          }
        }
        return [{action:"replace",text:payload.text}];
      }
      if (args.kind==="SummaryGenerateHook") {
        const field=args.name==="after_generate_summary" ? "summaryResult" : "summaryPrompt";
        const summary={...evt,functionType:"SUMMARY",useEnglish:!getLang().startsWith("zh")};
        await reducePrompt(args.kind,args.name,summary,field);
        return [{[field]:summary[field]}];
      }
      return notify(args.kind,args.name,evt);
    }
    case "provider": {
      const provider=getItem("AiProvider",args.id);
      check(["listModels","sendMessage","testConnection","cancel","calculateInputTokens"].includes(args.method),"Unknown provider method");
      const fn=provider[args.method]?.function;
      if (!fn && args.formal) return {unsupported:true};
      check(fn,"Provider method unavailable");
      const method=({listModels:"list_models",sendMessage:"send_message",testConnection:"test_connection",cancel:"cancel",calculateInputTokens:"calculate_input_tokens"})[args.method];
      const config={customHeaders:{},customParameters:[],...evt.config,apiProviderType:provider.id,apiProviderTypeId:provider.id,locale:getLang()};
      return await fn(eventFor(provider,"toolpkg_ai_provider_"+method,{
        ...evt,config,providerId:provider.id,providerDisplayName:provider.title,providerDescription:provider.description
      }));
    }
    case "toggle": {
      const values=[];
      for (const item of listKind("InputMenuTogglePlugin")) {
        if(args.id && args.id!==item.id) continue;
        let reply;
        // An explicit switch in the input menu writes its own declared package configuration.
        localToggleEnvironment=evt.action==="toggle" && args.id===item.id;
        try {
          reply=await item.function(eventFor(item,"input_menu_toggle",{...evt,useEnglish:!getLang().startsWith("zh")}));
        } finally {
          localToggleEnvironment=false;
        }
        if(reply?.ok===false) throw Error("Plugin rejected the toggle");
        const toggles=Array.isArray(reply) ? reply : reply?.toggles;
        if(Array.isArray(toggles)) for(const toggle of toggles) {
          values.push({id:toggle.id,hook:item.id,title:localized(toggle.title),description:localized(toggle.description),checked:!!toggle.isChecked});
        }
      }
      return {toggles:values};
    }
    case "xml": {
      const item=getItem("XmlRenderPlugin",args.id);
      check(evt.tagName===item.tag && typeof evt.xmlContent==="string","Expected XML for "+item.tag);
      const value=await item.function(eventFor(item,"xml_render",evt));
      check(value && value.handled!==false,"No matching renderer");
      if(value.composeDsl) {
        const ref=screenRef(value.composeDsl.screen);
        const route="xml:"+encodeURIComponent(ref[0])+":"+encodeURIComponent(ref[1]);
        return renderScreen(route,value.composeDsl.state ?? {},null,null,value.composeDsl.moduleSpec);
      }
      const text=typeof value==="string"?value:value.text ?? value.content;
      check(text,"No rendered content");
      return {title:item.tag,route:"xml",tree:{type:"Text",text},state:{}};
    }
    case "ipc":return ipc.call(args.channel,args.payload);
    default:throw new Error("Unknown ToolPkg operation");
  }
}
