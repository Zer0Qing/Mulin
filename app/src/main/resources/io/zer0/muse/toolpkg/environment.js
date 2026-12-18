// All functions are created in the guest realm. A context belongs to one invocation.
const own = (x, k) => x != null && Object.hasOwn(x, k);
const object = x => x !== null && typeof x === "object" && !Array.isArray(x);
const check = (ok, reason) => { if (!ok) throw new Error(reason); };
const plain = v => typeof v === "string" ? v : JSON.stringify(v);
const copy = value => value === undefined ? undefined : JSON.parse(JSON.stringify(value));
const atLeast = (v, symbol) => {
  const order = ["1.0.0", "1.0.1", "1.1.0", "1.2.0"];
  check(order.indexOf(spec.version) >= order.indexOf(v), symbol + " requires ToolPkg API " + v);
};
const base64Digits = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
const maxGuestBytes = 1024 * 1024;
const maxGuestBase64 = Math.ceil(maxGuestBytes / 3) * 4;
function decodeBytes(b64) {
  const raw = String(b64);
  check(raw.length <= maxGuestBase64, "Base64 input exceeds its limit");
  const value = raw.replace(/[\t\n\f\r ]/g, "");
  check(/^[a-zA-Z0-9+/]*={0,2}$/.test(value) && (!value.includes("=") || value.length % 4 === 0), "Bad Base64");
  const encoded = value.replace(/=+$/, "");
  check(encoded.length % 4 !== 1, "Bad Base64");
  const length = Math.floor(encoded.length * 6 / 8);
  check(length <= maxGuestBytes, "Binary input exceeds its limit");
  const bytes = new Uint8Array(length);
  let acc = 0, bits = 0, offset = 0;
  for (const c of encoded) {
    acc = (acc << 6) | base64Digits.indexOf(c);
    bits += 6;
    if (bits >= 8) { bits -= 8; bytes[offset++] = (acc >>> bits) & 255; }
  }
  return bytes;
}
function encodeBytes(bytes) {
  check(bytes.length <= maxGuestBytes, "Binary input exceeds its limit");
  let v = "", acc = 0, bits = 0;
  for (const b of bytes) {
    acc = (acc << 8) | b; bits += 8;
    while (bits >= 6) { bits -= 6; v += base64Digits[(acc >>> bits) & 63]; }
  }
  if (bits) v += base64Digits[(acc << (6 - bits)) & 63];
  return v.padEnd(Math.ceil(v.length / 4) * 4, "=");
}
function byteString(bytes) {
  let result = "";
  for (let i = 0; i < bytes.length; i += 8192) result += String.fromCharCode(...bytes.subarray(i, i + 8192));
  return result;
}
const atob = b => byteString(decodeBytes(b));
const btoa = input => {
  const text = String(input);
  check(text.length <= maxGuestBytes, "Binary input exceeds its limit");
  return encodeBytes(Uint8Array.from(text, c => {
    check(c.codePointAt(0) <= 255, "Non-byte character");
    return c.charCodeAt(0);
  }));
};
function utf8(input) {
  const text = String(input);
  check(text.length <= maxGuestBytes, "Text input exceeds its limit");
  const bytes = unescape(encodeURIComponent(text.toWellFormed()));
  check(bytes.length <= maxGuestBytes, "Text input exceeds its limit");
  return Uint8Array.from(bytes, c => c.charCodeAt(0));
}
const utf8Text = bytes => decodeURIComponent(escape(byteString(bytes)));
function utf8WithReplacement(bytes) {
  let text = "";
  for (let i = 0; i < bytes.length;) {
    const first = bytes[i++];
    if (first < 0x80) {
      text += String.fromCharCode(first);
      continue;
    }
    const length = first < 0xc2 || first > 0xf4 ? 0 : first < 0xe0 ? 2 : first < 0xf0 ? 3 : 4;
    let point = first & (0xff >>> (length + 1));
    let seen = 1;
    for (; seen < length && i < bytes.length; seen++, i++) {
      const next = bytes[i];
      const min = seen === 1 && first === 0xe0 ? 0xa0 : seen === 1 && first === 0xf0 ? 0x90 : 0x80;
      const max = seen === 1 && first === 0xed ? 0x9f : seen === 1 && first === 0xf4 ? 0x8f : 0xbf;
      if (next < min || next > max) break;
      point = (point << 6) | (next & 0x3f);
    }
    text += seen === length ? String.fromCodePoint(point) : "\uFFFD";
  }
  return text;
}
class TextEncoder {
  get encoding() { return "utf-8"; }
  encode(text = "") { return utf8(text); }
}
class TextDecoder {
  #fatal;
  #ignoreBOM;
  constructor(label = "utf-8", options = {}) {
    check(["utf-8", "utf8", "unicode-1-1-utf-8"].includes(String(label).trim().toLowerCase()), "Only UTF-8 is available");
    this.#fatal = Boolean(options.fatal);
    this.#ignoreBOM = Boolean(options.ignoreBOM);
  }
  get encoding() { return "utf-8"; }
  get fatal() { return this.#fatal; }
  get ignoreBOM() { return this.#ignoreBOM; }
  decode(data = [], options = {}) {
    check(!options.stream, "Streaming text decoding is unavailable");
    const isView = ArrayBuffer.isView(data);
    check(isView || data instanceof ArrayBuffer || Array.isArray(data), "Expected byte data");
    check((data.byteLength ?? data.length) <= maxGuestBytes, "Binary input exceeds its limit");
    const view = isView ? new Uint8Array(data.buffer, data.byteOffset, data.byteLength) : new Uint8Array(data);
    check(view.byteLength <= maxGuestBytes, "Binary input exceeds its limit");
    const text = this.#fatal ? utf8Text(view) : utf8WithReplacement(view);
    return !this.#ignoreBOM && text.startsWith("\uFEFF") ? text.slice(1) : text;
  }
}
const dataUtils = Object.freeze({
  parseJson: JSON.parse, stringifyJson: JSON.stringify,
  base64Encode: s => encodeBytes(utf8(s)), base64Decode: b => utf8Text(decodeBytes(b)),
  formatDate: (value=Date.now(), pattern = "yyyy-MM-dd HH:mm:ss") => {
    const d = new Date(value);
    const parts = {yyyy:d.getFullYear(), MM:d.getMonth()+1, dd:d.getDate(), HH:d.getHours(), mm:d.getMinutes(), ss:d.getSeconds()};
    return pattern.replace(/yyyy|MM|dd|HH|mm|ss/g, k => String(parts[k]).padStart(2, "0"));
  }
});
const _ = Object.freeze({
  isString: x => typeof x === "string", isNumber: x => typeof x === "number",
  isBoolean: x => typeof x === "boolean", isObject: object, isArray: Array.isArray,
  isEmpty: x => x == null || Object.keys(x).length === 0,
  forEach: (x, fn) => Array.isArray(x) ? x.forEach(fn) : Object.keys(x || {}).forEach(k => fn(x[k], k, x)),
  map: (x, fn) => Array.isArray(x) ? x.map(fn) : Object.keys(x || {}).map(k => fn(x[k], k, x))
});
let registering = false, contextSnapshot, execution;
let webMountCall;
const request = (name, args = {}) => {
  check(!registering || name === "toolpkg_context", "Host actions are unavailable during registration");
  try {
    const send=()=>muse.bridge(name,args);
    return webMountCall ? webMountCall(name,args,send) : send();
  }
  catch (error) { throw new Error(String(error?.message || error)); }
};
const context = () => contextSnapshot || (contextSnapshot = Object.freeze(request("toolpkg_context")));
const getLang = () => context().language;
const getChatId = () => context().chatId;
const getCallerName = () => context().callerName;
const getCallerCardId = () => context().callerCardId;
const getState = () => context().state;
const getToolSessionId = () => { atLeast("1.2.0", "getToolSessionId"); return context().toolSessionId; };
function sendIntermediateResult(value) {
  if (execution?.intermediate) return execution.intermediate(copy(value));
  request("toolpkg_progress", {text:plain(value),value});
}
function getToolExecutionContext() {
  atLeast("1.2.0", "getToolExecutionContext");
  const {callId, language, chatId, callerCardId} = context();
  return Object.freeze({callId, language, chatId, callerCardId, java:Java, emitIntermediate:sendIntermediateResult});
}
const envOverrides = new Map();
const getEnv = key => {
  if(envOverrides.has(key)) return envOverrides.get(key);
  const value = host.getConfig(String(key));
  if (value == null) return undefined;
  const parsed = JSON.parse(value);
  return parsed == null ? undefined : typeof parsed === "string" ? parsed : JSON.stringify(parsed);
};
function setEnvs(values) {
  check(object(values),"Expected settings map");
  const update=Object.fromEntries(Object.entries(values).map(([key,v])=>[key,v==null?null:String(v)]));
  const res=request("toolpkg_config",{values:update});
  for (const [key,v] of Object.entries(update)) envOverrides.set(key,v??undefined);
  return res.ok;
}
const setEnv = (key,value) => setEnvs({[key]:value});
const getPluginConfigDir = id => {
  check(!id || id === spec.id || id === host.getPluginId(), "This directory belongs to a different plugin");
  return "/config";
};
const privateStorage = (op, fields) => request("toolpkg_storage", {op,...fields});
const localStorage = Object.freeze({
  getItem(key) { const r = privateStorage("get", {key:String(key)}); return r.found ? String(r.value) : null; },
  setItem(key, value) { privateStorage("set", {key:String(key),value:String(value)}); },
  removeItem(key) { privateStorage("remove", {key:String(key)}); },
  keys() { return privateStorage("keys").keys.map(it=>it.key); },
  key(index) { return Number.isInteger(index) && index >= 0 && index <= 2147483647 ? privateStorage("key", {index}).key : null; },
  get length() { return privateStorage("length").length; },
  clear() { privateStorage("clear"); }
});
Object.defineProperty(globalThis, "localStorage", {value:localStorage, configurable:true, writable:true});
function complete(value) {
  check(execution && !execution.closed, "No active tool invocation");
  if (!execution.completed) { execution.value = value; execution.completed = true; }
}
const localized = (v, fallback = "") => {
  if (typeof v === "string") return v;
  if (!object(v)) return fallback;
  const tag = getLang() || "en";
  return String(v[tag] ?? v[tag.split("-")[0]] ?? v.default ?? v.en ?? v.zh ?? Object.values(v)[0] ?? fallback);
};
const result = (fields, asText) => Object.defineProperty(fields,"toString",{value:() => String(asText ?? JSON.stringify(fields))});
const fail = what => { throw new Error("Unavailable host capability: " + what); };
const failArgs = (value, name) => { if (value != null && value !== false && value !== "") fail(name); };
const deferredInit=[];
let loadingEntry=false;
const emit = (action, data) => {
  if ((loadingEntry || registering) && action==="toolpkg_files" && data?.op==="mkdir") {
    return new Promise((resolve,reject)=>deferredInit.push(()=>{
      try{resolve(request(action, data));}catch(e){reject(e);}
    }));
  }
  return Promise.resolve().then(() => request(action, data));
};
const yieldToGuest = () => new Promise(resolve => setTimeout(resolve, 0));
function aborted(signal) {
  if (signal?.aborted) throw signal.reason ?? new Error("Operation cancelled");
}
async function consumeTransfer(start, args, onEvent, signal, onHandle) {
  aborted(signal);
  const {id} = await emit(start, args);
  let done = false;
  try {
    onHandle?.(id);
    for (;;) {
      aborted(signal);
      const next = await emit("toolpkg_transfer_next", {id});
      aborted(signal);
      if (next.type === "done") {
        done = true;
        return next.value;
      }
      if (next.type === "event") await onEvent?.(next.value);
      await yieldToGuest();
    }
  } finally {
    if (!done) {
      try { request("toolpkg_transfer_cancel", {id}); }
      catch (error) { console.debug?.("ToolPkg transfer cleanup deferred to host", error.message); }
    }
  }
}
class AbortSignal {
  #aborted = false;
  #reason;
  get aborted() { return this.#aborted; }
  get reason() { return this.#reason; }
  throwIfAborted() { aborted(this); }
  static controller() {
    const signal = new AbortSignal();
    return {signal, abort(reason) {
      if (!signal.#aborted) {
        signal.#aborted = true;
        signal.#reason = reason ?? new Error("Operation cancelled");
      }
    }};
  }
}
class AbortController {
  #control = AbortSignal.controller();
  get signal() { return this.#control.signal; }
  abort(reason) { this.#control.abort(reason); }
}
const OPERIT_DOWNLOAD_DIR = "/downloads";
const OPERIT_CLEAN_ON_EXIT_DIR = "/temp";
const innerIpc = new Map();
const mainContextKey = "toolpkg_main:" + spec.id;
async function localIpc(key, payload, caller, runtime, currentKey) {
  const fn = innerIpc.get(key);
  check(fn, "Unknown IPC channel " + key);
  return copy(await fn(copy(payload), {channel:key, callerContextKey:caller,
    currentRuntime:runtime, currentContextKey:currentKey, packageTarget:spec.id}));
}
async function serveBackgroundIpc() {
  for (;;) {
    const call = await emit("toolpkg_ipc_next");
    if (!call.pending) {
      let reply;
      try {
        const value = await localIpc(call.channel, call.payload, call.callerContextKey, "main", mainContextKey);
        reply = {id:call.id, value};
      } catch (error) {
        reply = {id:call.id, error:String(error?.message ?? error)};
      }
      await emit("toolpkg_ipc_reply", reply);
    }
    await yieldToGuest();
  }
}
const backgroundRuntime = Object.freeze({
  start:() => emit("toolpkg_background", {op:"start"}),
  stop:() => emit("toolpkg_background", {op:"stop"}),
  status:() => emit("toolpkg_background", {op:"status"})
});
const ipc = {
  on(channel, fn) {
    const key = String(channel).trim();
    check(key && key.length <= 128 && typeof fn === "function","Invalid IPC channel or handler");
    innerIpc.set(key,fn);
    return () => { if (innerIpc.get(key) === fn) innerIpc.delete(key); };
  },
  off(channel, fn) {
    const key = String(channel).trim();
    return Boolean(key && (fn === undefined || fn === innerIpc.get(key)) && innerIpc.delete(key));
  },
  async call(channel, payload, options = {}) {
    const key = String(channel).trim(), target = options.targetRuntime ?? "main";
    check(key && key.length <= 128 && ["main","ui","sandbox","provider"].includes(target),"Invalid IPC target");
    if (registering) {
      check(target === "main" && (!options.targetContextKey || options.targetContextKey === mainContextKey),
        "IPC target is not active");
      return localIpc(key, payload, mainContextKey, "main", mainContextKey);
    }
    const {runtime = "main", runtimeKey = mainContextKey, background = false} = context();
    if (target !== "main") {
      check(target === runtime && options.targetContextKey === runtimeKey, "IPC target is not active");
      return localIpc(key, payload, runtimeKey, runtime, runtimeKey);
    }
    check(!options.targetContextKey || options.targetContextKey === mainContextKey, "IPC target is not active");
    if (!background && runtime !== "main" && (await emit("toolpkg_ipc_available")).available) {
      return emit("toolpkg_ipc_call", {channel:key,payload:copy(payload),targetContextKey:options.targetContextKey});
    }
    return localIpc(key, payload, runtimeKey, "main", mainContextKey);
  }
};
