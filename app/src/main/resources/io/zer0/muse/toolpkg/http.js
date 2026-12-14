class RequestBuilder {
  constructor(client) { this.client=client; this.request={method:"GET",headers:{}}; }
  url(url) { this.request.url=String(url);return this; }
  method(method) { this.request.method=String(method).toUpperCase();return this; }
  header(k,v) { this.request.headers[String(k)]=String(v);return this; }
  headers(values) { this.request.headers={...values};return this; }
  body(body,bodyType="text") { Object.assign(this.request,{body,bodyType});return this; }
  jsonBody(value) { return this.body(value,"json"); }
  formParam(k,v) { (this.request.formParams??={})[k]=String(v);this.request.bodyType="form";return this; }
  multipartParam(name,value,contentType) {
    const view = binaryView(value);
    (this.request.multipartParams??=[]).push(view === null ? {name,value,contentType} : {name,base64:encodeBytes(view),contentType});
    this.request.bodyType="multipart";return this;
  }
  build() {
    const req=copy(this.request);
    req.execute=opts=>(this.client || new OkHttpClient()).execute(req,opts);
    return req;
  }
}
class OkHttpClientBuilder {
  constructor() {this.defaults={};this.interceptors=[];}
  connectTimeout(ms) { this.defaults.connectTimeout=ms;return this; }
  readTimeout(ms) { this.defaults.readTimeout=ms;return this; }
  writeTimeout(ms) { this.defaults.writeTimeout=ms;return this; }
  followRedirects(value) { this.defaults.followRedirects=!!value;return this; }
  retryOnConnectionFailure(value) {
    check(typeof value === "boolean", "Expected a boolean retry option");
    this.defaults.retryOnConnectionFailure = value;
    return this;
  }
  addInterceptor(func) { check(typeof func==="function","Invalid interceptor");this.interceptors.push(func);return this; }
  build() { return new OkHttpClient({...this.defaults},this.interceptors.slice()); }
}
class OkHttpClient {
  #retryOnConnectionFailure;
  static newBuilder() {return new OkHttpClientBuilder();}
  constructor(defaults={},interceptors=[]) {
    this.defaults = defaults;
    this.interceptors = interceptors;
    this.#retryOnConnectionFailure = defaults.retryOnConnectionFailure;
  }
  newRequest() {return new RequestBuilder(this);}
  async execute(req,options = {}) {
    let next={...this.defaults,...req};
    for (const fn of this.interceptors) next=(await fn(next)) || next;
    if(next.bodyType==="json") {
      next.contentType="application/json";
      next.body=plain(next.body);
    }
    if(next.bodyType==="form") {
      next.contentType="application/x-www-form-urlencoded";
      next.body=new URLSearchParams(next.formParams || next.body).toString();
    }
    if(next.bodyType==="multipart") {
      const parts = next.multipartParams ?? next.body;
      check(Array.isArray(parts),"Multipart body requires a list of parts");
      next.multipartParams=parts.map(part=>{
        const view=binaryView(part.value);
        return view === null ? part : {...part,value:undefined,base64:encodeBytes(view)};
      });
      delete next.body;
    }
    const report=options.onIntermediateResult;
    const raw=await http({...next,retryOnConnectionFailure:this.#retryOnConnectionFailure},
      typeof report === "function" ? report : undefined, options.signal);
    return {...raw,raw,json:()=>JSON.parse(raw.content),text:()=>raw.content,
      bodyAsBase64:()=>raw.contentBase64 || dataUtils.base64Encode(raw.content),
      isSuccessful:()=>raw.statusCode>=200 && raw.statusCode<300};
  }
  streamExecute(req,fn) {return this.execute(req,{onIntermediateResult:fn});}
  get(url,headers) {return this.execute({method:"GET",url,headers});}
  post(url,body,headers) {return this.execute({method:"POST",url,headers,body,bodyType:object(body)?"json":"text"});}
  put(url,body,headers) {return this.execute({method:"PUT",url,headers,body,bodyType:object(body)?"json":"text"});}
  delete(url,headers) {return this.execute({method:"DELETE",url,headers});}
}
const OkHttp=Object.freeze({newClient:()=>new OkHttpClient(),newBuilder:OkHttpClient.newBuilder});

class WebSocket {
  static CONNECTING = 0;
  static OPEN = 1;
  static CLOSING = 2;
  static CLOSED = 3;
  #id;
  #state = WebSocket.CONNECTING;
  #close;
  #listeners = new Map();
  constructor(url, protocols) {
    check(protocols == null || Array.isArray(protocols) && protocols.length === 0, "WebSocket subprotocols are unsupported");
    this.url = String(url);
    this.#read();
  }
  get readyState() { return this.#state; }
  get binaryType() { return "arraybuffer"; }
  addEventListener(type, fn) {
    check(typeof fn === "function", "Expected WebSocket listener");
    if (!this.#listeners.has(type)) this.#listeners.set(type,new Set());
    this.#listeners.get(type).add(fn);
  }
  removeEventListener(type, fn) { this.#listeners.get(type)?.delete(fn); }
  #dispatch(type, fields = {}) {
    const event = {type,target:this,...fields};
    for (const fn of [this["on"+type], ...(this.#listeners.get(type) ?? [])]) {
      if (typeof fn === "function") {
        try { fn.call(this,event); }
        catch (error) { console.error("WebSocket listener failed", String(error?.message ?? error)); }
      }
    }
  }
  async #read() {
    try {
      this.#id = (await emit("toolpkg_socket_open",{url:this.url})).id;
      if (this.#close) this.#sendClose();
      for (;;) {
        const event = await emit("toolpkg_socket_next",{id:this.#id});
        switch (event.type) {
          case "open":
            if (this.#state === WebSocket.CONNECTING) {
              this.#state = WebSocket.OPEN;
              this.#dispatch("open");
            }
            break;
          case "message":
            if (this.#state === WebSocket.OPEN) {
              this.#dispatch("message",{data:event.base64 === undefined ? event.text : decodeBytes(event.base64).buffer});
            }
            break;
          case "close":
            this.#state = WebSocket.CLOSED;
            this.#dispatch("close",{code:event.code,reason:event.reason,wasClean:true});
            return;
          case "closed": throw Error("WebSocket disconnected");
        }
        await yieldToGuest();
      }
    } catch (error) {
      this.#state = WebSocket.CLOSED;
      this.#dispatch("error",{message:String(error?.message ?? error)});
      this.#dispatch("close",{code:1006,reason:"",wasClean:false});
    } finally {
      if (this.#id) {
        try { request("toolpkg_socket_dispose",{id:this.#id}); }
        catch (error) { console.debug?.("ToolPkg socket cleanup deferred to host", error.message); }
      }
    }
  }
  send(data) {
    check(this.#state === WebSocket.OPEN,"WebSocket is not open");
    const payload = ArrayBuffer.isView(data) ? new Uint8Array(data.buffer,data.byteOffset,data.byteLength) :
      data instanceof ArrayBuffer ? new Uint8Array(data) : null;
    check(payload === null ? typeof data === "string" && data.length <= 65536 : payload.byteLength <= 65536,
      "Invalid or oversized WebSocket message");
    const frame = payload === null ? {text:data} : {base64:encodeBytes(payload)};
    check(request("toolpkg_socket_send",{id:this.#id,...frame}).ok,"WebSocket rejected the frame");
  }
  #sendClose() {
    check(request("toolpkg_socket_close",{id:this.#id,...this.#close}).ok,"WebSocket close was rejected");
  }
  close(code = 1000, reason = "") {
    if (this.#state >= WebSocket.CLOSING) return;
    check(code === 1000 || Number.isInteger(code) && code >= 3000 && code <= 4999,"Invalid WebSocket close code");
    reason = String(reason);
    check(utf8(reason).length <= 123,"WebSocket close reason is too long");
    this.#close = {code,reason};
    this.#state = WebSocket.CLOSING;
    if (this.#id) this.#sendClose();
  }
}
