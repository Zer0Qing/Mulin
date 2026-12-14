const window = globalThis;
const nativeAliases = Object.freeze({
  calculate:["default", args=>Tools.calc(args.expression)],
  sleep:["system", args=>System.sleep(args.ms)],
  start_app:["system", args=> {
    check(Object.keys(args).every(key=>["package_name","packageName","activity"].includes(key)) &&
      !(own(args,"package_name") && own(args,"packageName")), "Invalid Launcher target fields");
    return approvedLauncher(args.package_name ?? args.packageName,args.activity);
  }],
  execute_intent:["android", args=> {
    check(object(args) && Object.keys(args).every(key=>key === "action" || key === "type") &&
      (args.type === undefined || args.type === "activity"), "Use an approved Android settings activity");
    return new Intent(args.action).start();
  }],
  get_page_info:["ui", ()=>nativeUI.getPageInfo()],
  capture_screenshot:["ui", ()=>nativeUI.captureScreenshot()],
  click_element:["ui", args=>nativeUI.clickElement(args)],
  tap:["ui", ()=>nativeUI.tap()],
  long_press:["ui", ()=>nativeUI.longPress()],
  set_input_text:["ui", ()=>nativeUI.setText()],
  press_key:["ui", ()=>nativeUI.pressKey()],
  swipe:["ui", ()=>nativeUI.swipe()],
  scroll:["ui", args=>nativeUI.scroll(args.direction)],
  combined_operation:["ui", ()=>unavailableUI("combinedOperation")],
  run_ui_subagent:["ui", ()=>nativeUI.runSubAgent()],
  execute_shell:["android", ()=>refuseAndroid("executeShell")],
  send_broadcast:["android", ()=>refuseAndroid("sendBroadcast")],
  install_app:["system", ()=>refuseAndroid("PackageManager.install")],
  uninstall_app:["system", ()=>refuseAndroid("PackageManager.uninstall")],
  stop_app:["system", ()=>refuseAndroid("stopApp")],
  use_package:["default", ()=>fail("Implicit package activation")],
  read_environment_variable:["software_settings", args=>SoftwareSettings.readEnvironmentVariable(args.key ?? args.name)],
  write_environment_variable:["software_settings", args=>SoftwareSettings.writeEnvironmentVariable(args.key ?? args.name,args.value)],
  list_chats:["chat", args=>Chat.listChats(args)],
  find_chat:["chat", args=>Chat.findChat(args)],
  list_character_cards:["chat", ()=>Chat.listCharacterCards()],
  get_chat_messages_range:["chat", args=>Chat.getMessagesRange(args.chat_id ?? args.chatId,args)],
});

function nativeAlias(name, type) {
  if (!own(nativeAliases,name)) return undefined;
  const [category, handler] = nativeAliases[name];
  check(!type || type === "default" || type === category, "Tool type does not match " + name);
  return handler;
}

function nativeCallArgs(type, name, json) {
  check(typeof name === "string" && /^[a-zA-Z_][a-zA-Z0-9_-]{0,63}$/.test(name.trim()), "Invalid tool name");
  check(typeof type === "string" && type.length <= 128, "Invalid tool type");
  const params = nativeObject(json);
  return {type:type.trim(),name:name.trim(),params};
}

function nativeObject(json) {
  check(typeof json === "string" && json.length <= 256 * 1024, "Expected bounded JSON object text");
  const value = JSON.parse(json);
  check(object(value), "Expected a JSON object");
  return value;
}

const nativeFailure = error => JSON.stringify({success:false,message:String(error?.message ?? error).slice(0,384)});
function nativeSuccess(data) {
  check(data !== undefined, "Tool returned no result");
  return JSON.stringify({success:true,data});
}

function nativeCalculate(config) {
  check((!config.type || config.type === "default") && ["calculate","calculator"].includes(config.name),
    "Unavailable native tool: " + config.name);
  const {expression} = config.params;
  check(Object.keys(config.params).length === 1 && typeof expression === "string" &&
    expression.trim() && expression.length <= 512, "Invalid calculator expression");
  const value = request("toolpkg_calc",{expression});
  check(object(value) && Number.isFinite(value.result), "Calculation failed");
  return calculationResult(expression,value);
}

const nativeReservedCallbacks = new Set(Object.getOwnPropertyNames(window));
function nativeCallback(id) {
  check(typeof id === "string" && /^[\w$-]{1,128}$/.test(id) && !nativeReservedCallbacks.has(id),
    "Missing guest callback");
  const callback = Object.getOwnPropertyDescriptor(window,id)?.value;
  check(typeof callback === "function", "Missing guest callback");
  return callback;
}

function nativeDeliver(callback, payload, error) {
  try {
    Promise.resolve(callback.call(window,payload,error)).catch(reason=>{
      console.error("Native callback failed: " + String(reason?.message ?? reason).slice(0,200));
    });
  } catch (reason) {
    console.error("Native callback failed: " + String(reason?.message ?? reason).slice(0,200));
  }
}

function nativeAsync(id, intermediateId, type, name, json) {
  const callback = nativeCallback(id);
  const parent = execution;
  const pending = parent?.nativePending;
  if (registering || !pending || parent.closed || pending.size >= 8) {
    nativeDeliver(callback,nativeFailure("No active native tool slot"),true);
    return;
  }
  const work = Promise.resolve().then(async ()=>{
    check(execution === parent && !parent.closed, "Native tool invocation is no longer active");
    const config = nativeCallArgs(type,name,json);
    check(!config.type.includes(":"), "Use a local subpackage name or the default tool type");
    const target = resolvePackageTool(config.name,config.type);
    if (intermediateId !== undefined) {
      check(intermediateId !== id, "Final and intermediate callbacks must differ");
      const intermediate = nativeCallback(intermediateId);
      config.onIntermediateResult = value=>{
        if (!parent.closed) nativeDeliver(intermediate,nativeSuccess(value),false);
      };
    }
    // invoke applies the host's live subpackage guard. Other names never reach generic tool dispatch.
    const data = target >= 0 ? await invoke(target,config.params,config.onIntermediateResult) : nativeCalculate(config);
    if (object(data) && (data.success === false || data.ok === false || typeof data.error === "string")) {
      throw new Error(String(data.error ?? data.message ?? "Tool failed"));
    }
    return nativeSuccess(data);
  }).then(
    payload=>{ if (!parent.closed) nativeDeliver(callback,payload,false); },
    error=>{ if (!parent.closed) nativeDeliver(callback,nativeFailure(error),true); }
  ).finally(()=>pending.delete(work));
  pending.add(work);
}

function nativeRegistration(kind, json) {
  check(registering, "Registration session is not active");
  if (kind === "ChatRuntimeHook" || kind === "ChatMessageMenuItem") atLeast("1.0.1",kind);
  const definition = nativeObject(json);
  if (kind !== "ToolboxUiModule") {
    const name = definition.function;
    check(typeof name === "string" && /^[a-zA-Z_$][\w$]{0,127}$/.test(name),
      "Expected a named Main module export");
    definition.function = moduleFunction(spec.main,name);
  }
  registerItem(kind,definition);
}

const nativeRegistrationKinds = [
  "ToolboxUiModule","AppLifecycleHook","MessageProcessingPlugin","XmlRenderPlugin","InputMenuTogglePlugin",
  "ChatInputHook","ChatMessageHook","ChatMessageMenuItem","ChatRuntimeHook","ToolLifecycleHook"
];

const NativeInterface = Object.freeze({
  __proto__: null,
  callTool(type, name, json) {
    try {
      check(arguments.length === 3, "Expected three native tool arguments");
      check(!registering && execution && !execution.closed, "No active native tool invocation");
      const config = nativeCallArgs(type,name,json);
      check(resolvePackageTool(config.name,config.type) < 0, "Use callToolAsync for a package tool");
      return nativeSuccess(nativeCalculate(config));
    } catch (error) { return nativeFailure(error); }
  },
  callToolAsync(id, type, name, json) {
    check(arguments.length === 4, "Expected four native tool arguments");
    nativeAsync(id,undefined,type,name,json);
  },
  callToolAsyncStreaming(id, intermediateId, type, name, json) {
    check(arguments.length === 5 && typeof intermediateId === "string", "Expected a streaming callback ID");
    nativeAsync(id,intermediateId,type,name,json);
  },
  logInfo(message) {
    check(arguments.length === 1 && typeof message === "string", "Expected a log message");
    console.info(message.slice(0,1024));
  },
  logError(message) {
    check(arguments.length === 1 && typeof message === "string", "Expected a log message");
    console.error(message.slice(0,1024));
  },
  logDebug(message, data) {
    check(arguments.length === 2 && typeof message === "string" && typeof data === "string", "Expected log message and data");
    console.log(message.slice(0,512),data.slice(0,512));
  },
  reportError(type, message, line, stack) {
    check(arguments.length === 4 && typeof type === "string" && typeof message === "string" &&
      Number.isInteger(line) && line >= -2147483648 && line <= 2147483647 && typeof stack === "string",
      "Expected error type, message, line and stack");
    console.error([type,message,String(line),stack].map(value=>value.slice(0,256)).join(" "));
  },
  getPluginConfigDir(id) {
    check(arguments.length === 1, "Expected one package ID");
    const key = typeof id === "string" ? id.trim() : "";
    if (!key || (key !== spec.id && key !== host.getPluginId())) return "";
    return getPluginConfigDir(key);
  },
  registerImageFromBase64(base64, mimeType) {
    if (arguments.length !== 2 || typeof mimeType !== "string" || mimeType.length > 32) return "";
    try {
      return registeredImageOperation("registerBase64", {data:limitedBase64(base64), mime:mimeType}).link;
    } catch (_) { return ""; }
  },
  registerImageFromPath(path) {
    if (arguments.length !== 1 || typeof path !== "string" || !path.trim() || path.length > 512) return "";
    try {
      return registeredImageOperation("registerPath", {path}).link;
    } catch (_) { return ""; }
  },
  javaClassExists:name=>Java.classExists(name),
  javaListLoadedCodePaths:()=>nativeSuccess([]),
  ...Object.fromEntries([
    "javaLoadDex","javaLoadJar","javaGetApplicationContext","javaGetCurrentActivity","javaNewInstance",
    "javaCallStatic","javaCallInstance","javaHasInstanceMethod","javaGetStaticField","javaSetStaticField",
    "javaGetInstanceField","javaSetInstanceField"
  ].map(name=>[name,()=>nativeFailure("Unavailable native Java operation: " + name)])),
  ...Object.fromEntries(nativeRegistrationKinds.map(kind=>["registerToolPkg"+kind,(...args)=>{
    check(args.length === 1, "Expected one registration object");
    nativeRegistration(kind,args[0]);
  }]))
});
