// Module names always refer to files inside the signed container.
const loaded = new Map();
function modulePath(from, id) {
  check(typeof id === "string" && id && !id.includes("\\") && !id.startsWith("/"), "Invalid module path");
  const parts = from ? from.split("/").slice(0, -1) : [];
  for (const segment of id.split("/")) {
    if (segment === "." || !segment) continue;
    if (segment === "..") {
      check(parts.length > 0,"Module leaves package");
      parts.pop();
    } else parts.push(segment);
  }
  const key = parts.join("/");
  for (const candidate of [key, key + ".js", key + ".cjs", key + ".json", key + "/index.js", key + "/index.cjs", key + "/index.json"]) {
    if (own(factories,candidate)) return candidate;
  }
  throw new Error("Missing module: " + key);
}
function load(key) {
  if (loaded.has(key)) return loaded.get(key).exports;
  const mod = {exports:Object.create(null), filename:key, id:key};
  loaded.set(key,mod);
  try {
    const require = id => {
      check(typeof id === "string" && (id.startsWith("./") || id.startsWith("../")),"Only relative package modules are available");
      return load(modulePath(key,id));
    };
    factories[key].call(mod.exports,mod,mod.exports,require,key,key.split("/").slice(0,-1).join("/"));
    return mod.exports;
  } catch (e) { loaded.delete(key); throw e; }
}
function moduleFunction(path, name) {
  const value = load(path);
  const fn = name === "default" && typeof value === "function" ? value : own(value,name) && value[name];
  check(typeof fn === "function", "Missing tool export: " + name);
  return fn;
}
function exported(fn) {
  for (const [path,mod] of loaded) {
    if (mod.exports === fn) return [path,"default"];
    if (mod.exports) for (const name of Object.keys(mod.exports)) {
      if (mod.exports[name] === fn) return [path,name];
    }
  }
  throw new Error("A registered handler must be exported by a package module");
}
async function invoke(index, raw, intermediate) {
  const parent = execution;
  const decl = spec.tools[index];
  check(decl && object(raw || {}), "Invalid tool invocation");
  check(!decl.unavailable, "Unavailable ToolPkg host API: " + decl.unavailable);
  const args = spec.typed ? toolpkg_arguments(raw,decl.parameters) : raw;
  for (const name of decl.env) check(getEnv(name)?.trim(), "Missing package setting: " + name);
  await register();
  check(!parent?.parent, "Nested tool invocation limit reached");
  check(execution === parent && !parent?.closed, "Another package tool is active");
  const current = {completed:false,closed:false,parent,intermediate,nativePending:new Set()};
  execution = current;
  try {
    const fn = moduleFunction(decl.entry,decl.name);
    const returned = await fn(args);
    while (current.nativePending.size) await Promise.all([...current.nativePending]);
    return current.completed ? current.value : returned;
  } finally {
    current.closed = true;
    execution = parent;
  }
}

function parseText(value) {
  if (typeof value !== "string") return value;
  try { return JSON.parse(value); } catch (_) { return value; }
}
const callHostTool = async (name, args = {}, onIntermediateResult) => {
  check(typeof name === "string" && name && object(args), "Tool name and an object are required");
  if (name === "calculator") return emit("toolpkg_calc",args);
  const buffered = typeof onIntermediateResult === "function";
  const response = await emit("tool_invoke", {name,arguments:args,bufferProgress:buffered || undefined});
  if (buffered) {
    check(object(response) && Array.isArray(response.intermediate) && typeof response.output === "string",
      "Invalid host tool progress receipt");
    for (const event of response.intermediate) await onIntermediateResult(event);
  }
  const value = parseText(buffered ? response.output : response);
  if (typeof value === "string" && /^Error:/i.test(value)) throw new Error(value.slice(0, 384));
  if (object(value) && (value.success === false || value.ok === false || typeof value.error === "string")) {
    const reason = value.error ?? value.message ?? "Host tool failed: " + name;
    throw new Error(String(reason).slice(0, 384));
  }
  return value;
};
function resolvePackageTool(name, type) {
  return toolIndex(type && type !== "default" ? type + ":" + name : name);
}
async function toolCall(first, second, third, fourth) {
  const config = object(first) ? first : typeof second === "string"
    ? {type:first,name:second,params:third,...fourth} : {name:first,params:second,...third};
  const name = String(config.name ?? "").trim(), args = config.params ?? {};
  const type = String(config.type ?? "").trim();
  check(name && object(args) && (config.onIntermediateResult === undefined ||
    typeof config.onIntermediateResult === "function"),"Invalid ToolConfig");
  const match = resolvePackageTool(name,type);
  if (match >= 0) return invoke(match,args,config.onIntermediateResult);
  const alias = nativeAlias(name,type.toLowerCase());
  if (alias) return alias(args);
  if (own(builtins,name)) {
    if (own(fileAliases,name)) {
      check(!type || ["default","tool","file","files"].includes(type.toLowerCase()), "Tool type does not match " + name);
    }
    return builtins[name](args);
  }
  check(!["query_memory","link_memories","query_memory_links"].includes(name), "The scoped memory bridge is unavailable");
  check(!type || type === "default","Unknown qualified tool: " + type + ":" + name);
  return callHostTool(name,args,config.onIntermediateResult);
}
function toolIndex(reference) {
  const parts = reference.split(":");
  if (parts.length === 1) {
    const exact = spec.tools.findIndex(t => t.alias === reference);
    if (exact >= 0) return exact;
    const matches = spec.tools.filter(t => t.name === reference);
    check(matches.length <= 1,"Use the subpackage-qualified tool name");
    return spec.tools.indexOf(matches[0]);
  }
  if (parts.length === 3 && parts[0] !== spec.id) return -1;
  if (parts.length > 3) return -1;
  const [owner,name] = parts.slice(-2);
  if (owner === spec.id) return spec.tools.findIndex(t => t.alias === name);
  const owns = t => t.owner.toLowerCase() === owner.toLowerCase();
  const exact = spec.tools.findIndex(t => owns(t) && t.name === name);
  return exact >= 0 ? exact : spec.tools.findIndex(t => owns(t) && t.alias === name);
}
const file = async (op, params, environment) => {
  check(environment === undefined || environment === "android","Only the package's Android storage is available");
  return emit("toolpkg_files", {op,...params,environment});
};
const operation = (op,path,r) => result({env:"android",path,operation:op,successful:true,details:"",...r},path);
const Files = {
  async list(path = ".",environment) {
    const listing = await file("list",{path},environment);
    if (Array.isArray(listing.entries)) listing.entries = listing.entries.map(entry=>result(entry,entry.name));
    return result(listing);
  },
  async read(arg) {
    const options = typeof arg === "string" ? {path:arg} : arg;
    check(object(options) && typeof options.path === "string", "A file path is required");
    check(!options.direct_image,"Direct image access is unavailable in package storage");
    const r=await file("read", {path:options.path},options.environment);
    return result(r,r.content);
  },
  async readPart(path,startLine=1,endLine=startLine+99,environment) {
    check(Number.isInteger(startLine) && Number.isInteger(endLine) && startLine >= 1 && endLine >= startLine,
      "Invalid file line range");
    const value = await file("read",{path,startLine,endLine},environment);
    return result(value,value.content);
  },
  async readBinary(path,environment) { return result(await file("readBinary",{path},environment)); },
  async write(path,content,append=false,environment) { return operation("write",path,await file("write",{path,content:plain(content),append},environment)); },
  async writeBinary(path,base64Content,environment) { return operation("writeBinary",path,await file("writeBinary",{path,content:base64Content},environment)); },
  async exists(path,environment) {
    return file("info",{path},environment);
  },
  async info(path,environment) { return result(await file("info",{path},environment)); },
  async apply(path,type,old,newContent,environment) {
    const value=operation(type,path,await file("apply",{path,type,old,content:newContent},environment));
    return result({...value,operation:value,aiDiffInstructions:""},path);
  },
  create:(path,content,environment)=>Files.apply(path,"create",undefined,content,environment),
  edit:(path,old,content,environment)=>Files.apply(path,"replace",old,content,environment),
  async mkdir(path,parents=true,environment) { return operation("mkdir",path,await file("mkdir",{path,parents},environment)); },
  async deleteFile(path,recursive=false,environment) { return operation("delete",path,await file("delete",{path,recursive},environment)); },
  async copy(source,destination,recursive=false,sourceEnvironment,destEnvironment) {
    check(destEnvironment === undefined || destEnvironment === "android","Only the package's Android storage is available");
    return operation("copy",destination,await file("copy",{path:source,destination,recursive},sourceEnvironment));
  },
  async move(source,destination,environment) { return operation("move",destination,await file("move",{path:source,destination},environment)); },
  async find(path,pattern,options,environment) { return result(await file("find",{path,pattern,options},environment)); },
  async grep(path,pattern,options) { return result(await file("grep",{path,pattern,options},options?.environment)); },
  async grepContext(path,intent,options) { return result(await file("grepContext",{path,pattern:intent,options},options?.environment)); },
  async open(path,environment) { return handoff(false,path,undefined,environment); },
  async share(path,title,environment) { return handoff(true,path,title,environment); },
  async zip(source,destination,environment,includeRoot=true) { return operation("zip",destination,await file("zip",{path:source,destination,includeRoot},environment)); },
  async unzip(source,destination,environment) { return operation("unzip",destination,await file("unzip",{path:source,destination},environment)); },
  async download(url,destination,environment,headers) {
    const opts = typeof url === "object" ? url : {url,destination,environment,headers};
    check(opts.environment === undefined || opts.environment === "android","Only the package's Android storage is available");
    const { signal, ...args } = opts;
    const response = signal ? await consumeTransfer("toolpkg_download_start",args,undefined,signal) : await emit("toolpkg_download",args);
    return operation("download",opts.destination,response);
  }
};
async function handoff(share,path,title,environment) {
  check(environment === undefined || environment === "android","Only the package's Android storage is available");
  return result(await emit("toolpkg_open_file",{path,share,title,environment}),path);
}
async function http(options, onEvent, signal) {
  const view = binaryView(options.body);
  const args = {...options,body:options.body == null ? undefined : view === null ? plain(options.body) : encodeBytes(view),
    base64Body:view === null ? options.base64Body : true};
  const r = onEvent || signal ? await consumeTransfer("toolpkg_http_start",args,onEvent,signal) :
    await emit("toolpkg_http",args);
  return result(r,r.content);
}
function binaryView(value) {
  if (value instanceof ArrayBuffer) return new Uint8Array(value);
  return ArrayBuffer.isView(value) ? new Uint8Array(value.buffer,value.byteOffset,value.byteLength) : null;
}
async function visit(urlOrOptions,options) {
  const data = await emit("toolpkg_visit",object(urlOrOptions) ? urlOrOptions : {...options,url:urlOrOptions});
  if (Array.isArray(data.links)) data.links = data.links.map(link=>result(link,link.text || link.url));
  return result(data,data.content);
}
async function uploadFile(options) {
  failArgs(options.ignore_ssl || options.ignoreSsl,"TLS override");
  const { signal, ...args } = options;
  const response = signal ? await consumeTransfer("toolpkg_upload_start",args,undefined,signal) : await emit("toolpkg_upload",args);
  return result(response,response.content);
}
const browser = (op, options = {}) => emit("toolpkg_browser",{...options,op}).then(data=>JSON.stringify(data));
const unavailableBrowser = () => { throw Error("This browser operation is unavailable for packages"); };
const Net = {
  async httpGet(url,ignore_ssl) { failArgs(ignore_ssl,"TLS override");return http({url,method:"GET"}); },
  async httpPost(url,body,ignore_ssl) { failArgs(ignore_ssl,"TLS override"); return http({url,body:plain(body),method:"POST",contentType:typeof body === "string" ? "text/plain" : "application/json"}); },
  async http(options) {
    failArgs(options.ignore_ssl || options.ignoreSsl, "TLS override");
    const {signal, ...request} = options;
    return http(request,undefined,signal);
  },
  visit, uploadFile,
  startBrowser:options=>browser("start",options),
  stopBrowser:options=>browser("stop",typeof options === "string" ? {session_id:options} : options),
  browserNavigate:(url,options)=>browser("navigate",object(url) ? url : {...options,url}),
  browserNavigateBack:options=>browser("back",options),
  browserNavigateForward:options=>browser("forward",options),
  browserClose:options=>browser("close",options),
  browserCloseAll:options=>browser("closeAll",options),
  browserClick:options=>browser("click",object(options) ? options : {selector:options}),
  browserSnapshot:options=>browser("snapshot",options),
  browserType:options=>browser("type",options),
  browserFillForm:options=>browser("fillForm",options),
  browserSelectOption:options=>browser("selectOption",options),
  browserTabs:options=>browser("tabs",options),
  browserHover:options=>browser("hover",options),
  browserPressKey:options=>browser("pressKey",typeof options === "string" ? {key:options} : options),
  browserResize:options=>browser("resize",options),
  browserTakeScreenshot:options=>browser("takeScreenshot",options),
  browserWaitFor:options=>browser("waitFor",options),
  browserConsoleMessages:options=>browser("consoleMessages",options),
  browserGetHtml:unavailableBrowser, browserExtract:unavailableBrowser, browserScrollBottom:unavailableBrowser,
  browserDrag:unavailableBrowser, browserEvaluate:unavailableBrowser,
  browserFileUpload:unavailableBrowser, browserHandleDialog:unavailableBrowser,
  browserNetworkRequests:unavailableBrowser, browserRunCode:unavailableBrowser,
  browserUserscriptList:unavailableBrowser, browserUserscriptInstall:unavailableBrowser,
  browserUserscriptStart:unavailableBrowser, browserUserscriptStop:unavailableBrowser, browserUserscriptUninstall:unavailableBrowser,
  cookies:Object.freeze({get:unavailableBrowser,set:unavailableBrowser,clear:unavailableBrowser})
};
async function fetch(input, init = {}) {
  const options = typeof input === "string" ? {url:input} : {url:String(input.url || input)};
  const headers = init.headers || {};
  const response = await Net.http({...options,method:init.method || "GET",body:init.body,headers,signal:init.signal});
  const hs = Object.entries(response.headers);
  return { ok:response.statusCode >= 200 && response.statusCode < 300, status:response.statusCode,
    statusText:response.statusMessage, url:response.url, headers:{
      get:k => hs.find(p=>p[0].toLowerCase()===String(k).toLowerCase())?.[1] ?? null,
      has:k => hs.some(p=>p[0].toLowerCase()===String(k).toLowerCase()),
      entries:()=>hs[Symbol.iterator](), forEach:f=>hs.forEach(([k,v])=>f(v,k)) },
    text:async()=>response.content, json:async()=>JSON.parse(response.content) };
}
const musicRequest = async (op, args) => result(await emit("toolpkg_music",{op,...args}));
const music = Object.freeze({
  play:options=>musicRequest("play",{options}),
  playQueue:options=>musicRequest("playQueue",{options}),
  pause:()=>musicRequest("pause"),
  resume:()=>musicRequest("resume"),
  stop:()=>musicRequest("stop"),
  close:()=>musicRequest("close"),
  seek:positionMs=>musicRequest("seek",{positionMs}),
  setVolume:volume=>musicRequest("setVolume",{volume}),
  status:()=>musicRequest("status")
});
const Tasker = Object.freeze({
  async triggerEvent(options) {
    check(object(options),"Expected Tasker event options");
    const receipt=await emit("toolpkg_tasker",options);
    check(typeof receipt==="string" && receipt,"Tasker acknowledgement unavailable");
    return receipt;
  }
});
const FFmpeg = Object.freeze({
  async execute() { fail("FFmpeg command execution. Use FFmpeg.convert for package files"); },
  async info() { return result(await emit("toolpkg_ffmpeg",{op:"info"})); },
  async convert(inputPath,outputPath,options) {
    return result(await emit("toolpkg_ffmpeg",{op:"convert",inputPath,outputPath,options}));
  }
});
const settingsPages = Object.freeze({
  "android.settings.SETTINGS":"settings",
  "android.settings.WIFI_SETTINGS":"wifi",
  "android.settings.BLUETOOTH_SETTINGS":"bluetooth",
  "android.settings.DISPLAY_SETTINGS":"display",
  "android.settings.SOUND_SETTINGS":"sound",
  "android.settings.LOCATION_SOURCE_SETTINGS":"location",
  "android.settings.APPLICATION_DETAILS_SETTINGS":"app_settings",
  "android.settings.BATTERY_SAVER_SETTINGS":"battery",
  "android.settings.INTERNAL_STORAGE_SETTINGS":"storage",
  "android.settings.SECURITY_SETTINGS":"security",
  "android.settings.DATE_SETTINGS":"date_time"
});
async function openAndroidSettings(category="settings") {
  const opened=await callHostTool("open_system_setting",{category});
  check(object(opened) && opened.type==="activity" && typeof opened.action==="string","Settings launch was not confirmed");
  return result(opened);
}
const System = {
  bluetooth: systemBluetooth,
  async getDeviceInfo() {
    const d=await emit("device_info");
    return result({...d,manufacturer:d.brand,androidVersion:d.android,sdkVersion:d.sdk});
  },
  async toast(message) { return emit("notify",{body:String(message)}); },
  async sendNotification(message,title) { return emit("toolpkg_notify",{body:String(message),title}); },
  async getClipboard() { return (await emit("clipboard_read")).text; },
  async setClipboard(text) { return emit("clipboard_write",{text:String(text)}); },
  async sleep(ms) {
    const requestedMs=Number(ms);
    check(Number.isFinite(requestedMs) && requestedMs>=0 && requestedMs<=120000,"Invalid sleep duration");
    const start=Date.now();
    await new Promise(resolve=>setTimeout(resolve,requestedMs));
    return result({requestedMs,sleptMs:Date.now()-start});
  },
  async startApp(packageName,activity) {
    const opened=await callHostTool("open_app",{packageName,activity});
    check(object(opened) && opened.success===true && opened.packageName===packageName,"App launch was not confirmed");
    return result(opened);
  },
  listApps:includeSystem => callHostTool("list_installed_apps",{include_system:includeSystem}),
  getLocation:(highAccuracy,timeout,includeAddress)=>callHostTool("get_location",{high_accuracy:highAccuracy,timeout,include_address:includeAddress}),
  getNotifications:(limit,includeOngoing)=>callHostTool("get_recent_notifications",{limit,include_ongoing:includeOngoing}),
  getAppUsageTime:options=>callHostTool("screen_time",options),
  async getSetting(setting,namespace) { return result(await emit("toolpkg_android_setting",{setting,namespace})); },
  async setSetting() { fail("Android setting writes. Open System.openSettings for manual changes"); },
  openSettings:openAndroidSettings,
  async intent(options) {
    check(object(options) && Object.keys(options).every(key=>key==="action" || key==="type") &&
      (options.type==null || options.type==="activity") && own(settingsPages,options.action),
      "Use an allowlisted Android settings activity");
    return openAndroidSettings(settingsPages[options.action]);
  },
  async sendBroadcast() { fail("Arbitrary broadcasts"); },
  music,
  setThemeMode:mode=>emit("app_set_theme_mode",{mode})
};
const chatRequest = (op, fields={}) => emit("toolpkg_chat",{...fields,op});
const chatIdText = value => value == null ? undefined : String(value);
const chatOptions = (value, keys) => {
  check(object(value),"Invalid chat options");
  return Object.fromEntries(keys.filter(key=>own(value,key)).map(key=>[key,value[key]]));
};
const chatSendKeys = ["runtime","persist_turn","notify_reply","hide_user_message","disable_warning","timeout_ms"];
function chatQuery(query, match="contains") {
  check(query == null || typeof query === "string" && query.length <= 256,"Invalid chat query");
  check(["contains","exact","regex"].includes(match),"Unknown chat search match");
  if (!query?.trim()) return ()=>true;
  if (match === "exact") return title=>title === query;
  if (match === "contains") return title=>title.includes(query);
  let pattern;
  try { pattern = new RegExp(query); } catch (error) {
    if (error instanceof SyntaxError) return ()=>false;
    throw error;
  }
  return title=>pattern.test(title);
}
function sortedChats(chats, key="updatedAt", order="desc") {
  order = String(order).toLowerCase();
  check(["updatedAt","createdAt","messageCount"].includes(key) && ["asc","desc"].includes(order),"Invalid chat sort");
  return [...chats].sort((a,b)=>{
    const comparison = a[key] === b[key] ? 0 : a[key] < b[key] ? -1 : 1;
    return order === "asc" ? comparison : -comparison;
  });
}
async function sendChat(message, chatId, roleCardId, senderName, options, callback) {
  const streaming = typeof callback === "function";
  const response = await chatRequest("send",{
    ...options, message:chatIdText(message), chatId:chatIdText(chatId),
    roleCardId:chatIdText(roleCardId), senderName:chatIdText(senderName), streaming
  });
  if (!streaming) return result(response,response.aiResponse);
  const {streamId} = response;
  for (;;) {
    const frame = await chatRequest("next",{streamId});
    if (frame.receipt) return result(frame.receipt,frame.receipt.aiResponse);
    try {
      check(object(frame.event),"Invalid chat stream frame");
      await callback(result(frame.event,frame.event.chunk));
    } catch (error) {
      await chatRequest("cancel",{streamId}).catch(()=>{});
      throw error;
    }
  }
}
const Chat = {
  async listAll() { return Chat.listChats(); },
  async listChats(params={}) {
    const {query,match,limit=50,sort_by,sort_order} = chatOptions(params,["query","match","limit","sort_by","sort_order"]);
    check(Number.isInteger(limit),"Invalid chat list limit");
    const matches = chatQuery(query,match);
    const {currentChatId,chats} = await chatRequest("list");
    const found = sortedChats(chats.filter(chat=>matches(chat.title)),sort_by,sort_order);
    return result({currentChatId,totalCount:found.length,chats:found.slice(0,Math.max(1,Math.min(200,limit)))});
  },
  async findChat(params) {
    const {query,match,index=0} = chatOptions(params,["query","match","index"]);
    check(typeof query === "string" && query.trim(),"Chat query required");
    check(Number.isInteger(index) && index>=0,"Invalid chat result index");
    const matches = chatQuery(query,match);
    const {chats} = await chatRequest("list");
    const byId = chats.find(chat=>chat.id === query);
    const found = byId ? [byId] : sortedChats(chats.filter(chat=>matches(chat.title)));
    check(found.length,"Chat not found by query");
    check(index < found.length,"Chat result index is out of range");
    return result({matchedCount:found.length,chat:found[index]});
  },
  async listCharacterCards() {
    return result(await chatRequest("cards"));
  },
  async getMessages(chatId, options={}) {
    return result(await chatRequest("history",{...chatOptions(options,["order","limit"]),chatId:chatIdText(chatId)}));
  },
  async getMessagesRange(chatId, options) {
    const {order,start,end} = chatOptions(options,["order","start","end"]);
    check(Number.isSafeInteger(start) && Number.isSafeInteger(end) && start >= 0 && end >= start,"Invalid chat history range");
    return result(await chatRequest("history",{chatId:chatIdText(chatId),order,start,end}));
  },
  async agentStatus(chatId) {
    return result(await chatRequest("status",{chatId:chatIdText(chatId)}));
  },
  async startService(options={}) {
    return result(await chatRequest("startService",chatOptions(options,[
      "initial_mode","auto_enter_voice_chat","wake_launched","timeout_ms","keep_if_exists"
    ])));
  },
  async createNew(group,setAsCurrentChat,characterCardId) {
    return result(await chatRequest("create",{
      group:chatIdText(group),setAsCurrentChat,characterCardId:chatIdText(characterCardId)
    }));
  },
  async switchTo(chatId) {
    return result(await chatRequest("switch",{chatId:chatIdText(chatId)}));
  },
  async updateTitle(chatId,title) {
    return result(await chatRequest("rename",{chatId:chatIdText(chatId),title:chatIdText(title)}));
  },
  async deleteChat(chatId) {
    return result(await chatRequest("delete",{chatId:chatIdText(chatId)}));
  },
  sendMessage(message,chatId,roleCardId,senderName,options={}) {
    return sendChat(message,chatId,roleCardId,senderName,chatOptions(options,chatSendKeys));
  },
  sendMessageStreaming(message,chatId,roleCardId,senderName,options={}) {
    return sendChat(message,chatId,roleCardId,senderName,chatOptions(options,[...chatSendKeys,"waifu"]),options.onIntermediateResult);
  },
  async call(options) {
    atLeast("1.0.1","Tools.Chat.call");
    const {turns,functionType,enableThinking,recordTokenUsage} = chatOptions(options,[
      "turns","functionType","enableThinking","recordTokenUsage"
    ]);
    check(Array.isArray(turns) && turns.length,"Chat.call turns required");
    const legacyUserTurns = functionType === undefined && turns.every(turn =>
      object(turn) && Object.keys(turn).length === 2 && own(turn,"role") && own(turn,"content") &&
      turn.role === "user" && typeof turn.content === "string"
    );
    check(legacyUserTurns || typeof functionType === "string" && functionType.trim(),"Chat.call function type required");
    check(enableThinking === undefined || typeof enableThinking === "boolean","Invalid thinking option");
    check(recordTokenUsage === undefined || typeof recordTokenUsage === "boolean","Invalid token usage option");
    const modelTurns = legacyUserTurns ? turns.map(({content}) => ({kind:"USER",content})) : turns;
    const type = legacyUserTurns ? undefined : functionType.trim().toUpperCase();
    const answer = await emit("toolpkg_model",{turns:modelTurns,functionType:type,enableThinking,recordTokenUsage});
    return result(answer,answer.text);
  },
  async insertMessage(text,role="assistant") { return emit("app_insert_message",{text,role}); }
};
function memoryMethod(method, fields, {write = false, structured = false} = {}) {
  return async (...values) => {
    const options = object(values[0]) ? values[0] : Object.fromEntries(fields.map((key,index) => [key,values[index]]));
    const answer = await emit(write ? "toolpkg_memory_write" : "toolpkg_memory",{...options,method});
    return structured ? result(answer) : answer;
  };
}
const memoryLinkFields = ["linkId","sourceTitle","targetTitle","linkType"];
const Memory = Object.freeze({
  query:memoryMethod("query",["query","folderPath","limit","startTime","endTime","snapshotId","threshold","callerCardId"],{structured:true}),
  getByTitle:memoryMethod("getByTitle",["title","chunkIndex","chunkRange","query","limit","callerCardId"]),
  create:memoryMethod("create",["title","content","contentType","source","folderPath","tags","callerCardId"],{write:true}),
  async update(oldTitle, updates, callerCardId) {
    check(object(oldTitle) || updates == null || object(updates),"Expected memory updates");
    return emit("toolpkg_memory_write",{
      ...(object(oldTitle) ? oldTitle : {...updates,oldTitle,callerCardId}),method:"update"
    });
  },
  deleteMemory:memoryMethod("deleteMemory",["title","callerCardId"],{write:true}),
  move:memoryMethod("move",["targetFolderPath","titles","sourceFolderPath","callerCardId"],{write:true}),
  link:memoryMethod("link",["sourceTitle","targetTitle","linkType","weight","description","callerCardId"],{write:true,structured:true}),
  queryLinks:memoryMethod("queryLinks",[...memoryLinkFields,"limit","callerCardId"],{structured:true}),
  updateLink:memoryMethod("updateLink",[...memoryLinkFields,"newLinkType","weight","description","callerCardId"],{write:true,structured:true}),
  deleteLink:memoryMethod("deleteLink",[...memoryLinkFields,"callerCardId"],{write:true})
});
const settingsCall = async (kind, method, args = {}) =>
  result(await emit("toolpkg_settings_" + kind, { ...args, method }));
let localToggleEnvironment = false;
const SoftwareSettings = Object.freeze({
  async readEnvironmentVariable(key) {
    check(typeof key==="string" && key.trim(),"Environment key required");
    const receipt = await emit("toolpkg_settings_read", {method:"readEnvironmentVariable",key:key.trim()});
    return result(receipt, receipt.value);
  },
  async writeEnvironmentVariable(key,value="") {
    check(typeof key==="string" && key.trim(),"Environment key required");
    key = key.trim();
    const requestedValue = String(value ?? "");
    const stored = requestedValue.trim() || null;
    if (localToggleEnvironment) {
      const success = setEnv(key, stored);
      return result({key, name:key, exists:stored!=null, redacted:true,
        cleared:stored==null, success, updated:success});
    }
    const receipt = await emit("toolpkg_settings_write", {
      method:"writeEnvironmentVariable", key, value:requestedValue
    });
    if (receipt.success !== false) envOverrides.set(key, stored ?? undefined);
    const {value: _value, requestedValue: _requestedValue, ...status} = receipt;
    return result(status);
  },
  listSandboxPackages: () => settingsCall("read", "listSandboxPackages"),
  setSandboxPackageEnabled: (packageName, enabled) =>
    settingsCall("write", "setSandboxPackageEnabled", {packageName, enabled: Boolean(enabled)}),
  async executeSandboxScriptDirect() {
    throw new Error("Direct script execution is unavailable. Export a declared tool in the signed package.");
  },
  async restartMcpWithLogs(timeoutMs) {
    const receipt = await settingsCall("test", "restartMcpWithLogs", {timeoutMs});
    if (receipt.successCount !== 1) throw Object.assign(new Error("MCP connection did not restart"), {result:receipt});
    return receipt;
  },
  getSpeechServicesConfig: () => settingsCall("read", "getSpeechServicesConfig"),
  setSpeechServicesConfig: options => settingsCall("write", "setSpeechServicesConfig", {options}),
  testTtsPlayback: (text, options) => settingsCall("test", "testTtsPlayback", {text, options}),
  listModelConfigs: () => settingsCall("read", "listModelConfigs"),
  createModelConfig: options => settingsCall("write", "createModelConfig", {options}),
  updateModelConfig: (configId, options) => settingsCall("write", "updateModelConfig", {configId, options}),
  deleteModelConfig: configId => settingsCall("write", "deleteModelConfig", {configId}),
  listFunctionModelConfigs: () => settingsCall("read", "listFunctionModelConfigs"),
  getFunctionModelConfig: functionType => settingsCall("read", "getFunctionModelConfig", {functionType}),
  setFunctionModelConfig: (functionType, configId, modelIndex) =>
    settingsCall("write", "setFunctionModelConfig", {functionType, configId, modelIndex}),
  testModelConfigConnection: (configId, modelIndex) =>
    settingsCall("test", "testModelConfigConnection", {configId, modelIndex}),
  listCharacterCards: () => settingsCall("read", "listCharacterCards"),
  getCharacterCard: characterCardId => settingsCall("read", "getCharacterCard", {characterCardId}),
  createCharacterCard: options => settingsCall("write", "createCharacterCard", {options}),
  updateCharacterCard: (characterCardId, options) =>
    settingsCall("write", "updateCharacterCard", {characterCardId, options}),
  deleteCharacterCard: characterCardId => settingsCall("write", "deleteCharacterCard", {characterCardId}),
  setActiveCharacterCard: characterCardId => settingsCall("write", "setActiveCharacterCard", {characterCardId}),
  clearActiveCharacterCard: () => settingsCall("write", "clearActiveCharacterCard"),
  importCharacterCardFromTavernJson: tavernJson =>
    settingsCall("write", "importCharacterCardFromTavernJson", {tavernJson}),
  exportCharacterCardToTavernJson: characterCardId =>
    settingsCall("read", "exportCharacterCardToTavernJson", {characterCardId}),
  async setThemeMode() { fail("use Appearance Settings"); },
  async setSetting() { fail("use the native settings page"); },
  navigateTo:target=>emit("app_navigate",{target})
});
function calculationResult(expression, value) {
  const number = Number(value?.result ?? value);
  check(Number.isFinite(number),"Calculation failed");
  return result({expression,result:number,formattedResult:String(number),variables:{}},String(number));
}
const Tools = Object.freeze({
  System, Chat, Net, Files, Memory, SoftwareSettings, Workflow, Tasker, FFmpeg,
  get UI() { return nativeUI; },
  calc:async expression=>calculationResult(expression,await callHostTool("calculator",{expression}))
});
const fileAliases = Object.freeze({
  read_file:o=>Files.read(o), read_file_full:o=>Files.read(o), list_files:o=>Files.list(o.path,o.environment),
  write_file:o=>Files.write(o.path,o.content,o.append,o.environment),
  read_file_binary:o=>Files.readBinary(o.path,o.environment),
  write_file_binary:o=>Files.writeBinary(o.path,o.content_base64??o.base64_content??o.contentBase64??o.base64Content,o.environment),
  zip_files:o=>Files.zip(o.source,o.destination,o.environment,o.include_root_directory??o.includeRootDirectory),
  unzip_files:o=>Files.unzip(o.source,o.destination,o.environment),
  find_files:o=>Files.find(o.path,o.pattern,o.options??o,o.environment),
  grep_code:o=>Files.grep(o.path,o.pattern,{...o,...o.options}), grep_context:o=>Files.grepContext(o.path,o.intent,{...o,...o.options}),
  apply_file:o=>Files.apply(o.path,o.type,o.old??o.old_content??o.oldContent,o.new_content??o.newContent,o.environment),
  create_file:o=>Files.create(o.path,o.new_content??o.newContent??o.content,o.environment),
  edit_file:o=>Files.edit(o.path,o.old_content??o.oldContent??o.old,o.new_content??o.newContent,o.environment),
  file_exists:o=>Files.exists(o.path,o.environment),
  file_info:o=>Files.info(o.path,o.environment), delete_file:o=>Files.deleteFile(o.path,o.recursive,o.environment),
  read_file_part:o=>Files.readPart(o.path,o.start_line??o.startLine,o.end_line??o.endLine,o.environment),
  make_directory:o=>Files.mkdir(o.path,o.create_parents??o.createParents,o.environment),
  create_directory:o=>Files.mkdir(o.path,o.create_parents??o.createParents,o.environment),
  move_file:o=>Files.move(o.source,o.destination,o.environment),
  copy_file:o=>Files.copy(o.source,o.destination,o.recursive,o.source_environment??o.sourceEnvironment??o.environment,
    o.dest_environment??o.destEnvironment),
});
const builtins = Object.freeze({
  trigger_tasker_event:options=>Tasker.triggerEvent(options),
  ffmpeg_execute:()=>FFmpeg.execute(), ffmpeg_info:()=>FFmpeg.info(),
  ffmpeg_convert:({input_path,output_path,...options})=>FFmpeg.convert(input_path,output_path,options),
  ...bluetoothToolAliases,
  ...fileAliases,
  open_file:o=>Files.open(o.path,o.environment), share_file:o=>Files.share(o.path,o.title,o.environment),
  download_file:o=>Files.download(o),
  get_device_info:()=>System.getDeviceInfo(), device_info:()=>System.getDeviceInfo(),
  send_notification:o=>System.sendNotification(o.message,o.title), toast:o=>System.toast(o.message),
  http_request:o=>Net.http(o), http_get:o=>Net.httpGet(o.url,o.ignore_ssl), http_post:o=>Net.httpPost(o.url,o.body,o.ignore_ssl),
  visit_web:visit, multipart_request:uploadFile, manage_cookies:unavailableBrowser,
  start_browser:Net.startBrowser, stop_browser:Net.stopBrowser, browser_navigate:Net.browserNavigate,
  browser_navigate_back:Net.browserNavigateBack, browser_navigate_forward:Net.browserNavigateForward,
  browser_close:Net.browserClose, browser_close_all:Net.browserCloseAll,
  browser_click:Net.browserClick, browser_snapshot:Net.browserSnapshot, browser_type:Net.browserType,
  browser_fill_form:Net.browserFillForm, browser_select_option:Net.browserSelectOption, browser_tabs:Net.browserTabs,
  browser_console_messages:Net.browserConsoleMessages, browser_drag:unavailableBrowser, browser_evaluate:unavailableBrowser,
  browser_file_upload:unavailableBrowser, browser_handle_dialog:unavailableBrowser, browser_hover:Net.browserHover,
  browser_network_requests:unavailableBrowser, browser_press_key:Net.browserPressKey, browser_resize:Net.browserResize,
  browser_run_code:unavailableBrowser, browser_take_screenshot:Net.browserTakeScreenshot, browser_wait_for:Net.browserWaitFor,
  browser_userscript_list:unavailableBrowser, browser_userscript_install:unavailableBrowser,
  browser_userscript_start:unavailableBrowser, browser_userscript_stop:unavailableBrowser, browser_userscript_uninstall:unavailableBrowser,
  browser_get_html:unavailableBrowser, browser_extract:unavailableBrowser, browser_scroll_bottom:unavailableBrowser,
  get_chat_messages:o=>Chat.getMessages(o.chat_id,o), calculator:o=>Tools.calc(o.expression),
  query_memory:o=>Memory.query(o.query,o.folder_path,o.limit,o.start_time,o.end_time,o.snapshot_id,o.threshold,o.caller_card_id),
  link_memories:o=>Memory.link(o.source_title,o.target_title,o.link_type,o.weight,o.description,o.caller_card_id),
  query_memory_links:o=>Memory.queryLinks(o.link_id,o.source_title,o.target_title,o.link_type,o.limit,o.caller_card_id)
});
