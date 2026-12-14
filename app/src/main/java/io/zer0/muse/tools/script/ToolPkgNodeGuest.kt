package io.zer0.muse.tools.script

internal object ToolPkgNodeGuest {
    // Native functions are captured by guest wrappers before evaluating any package module.
    val setup = """
        __sandbox = Object.create(null);
        const __timers = new Map();
        let __timerId = 0;
        const __monotonicNow = performance.now.bind(performance);
        const __timeOrigin = __monotonicNow();
        const __native = (op, first, second, third) => {
          try {
            let result = null;
            switch (op) {
              case 'bridge': result = __bridgeRaw(first, second); break;
              case 'config': result = __config && Object.hasOwn(__config, first) ? JSON.stringify(__config[first]) : null; break;
              case 'id': result = __PLUGIN_ID__; break;
              case 'uuid': result = require('crypto').randomUUID(); break;
              case 'now': result = __monotonicNow() - __timeOrigin; break;
              case 'url': {
                const url = new URL(first, second);
                result = {href:url.href, origin:url.origin, protocol:url.protocol, host:url.host,
                  hostname:url.hostname, port:url.port, pathname:url.pathname, search:url.search, hash:url.hash,
                  username:url.username, password:url.password};
                break;
              }
              case 'form': result = new URLSearchParams(JSON.parse(first)).toString(); break;
              case 'log': __consoleSink[first](second); break;
              case 'timer': {
                if (__timers.size >= 32) throw Error('Too many active timers');
                const id = ++__timerId;
                const fire = () => {
                  if (!third) __timers.delete(id);
                  first();
                };
                const delay = Math.max(third ? 10 : 0, __capDelay(second));
                __timers.set(id, third ? setInterval(fire, delay) : setTimeout(fire, delay));
                result = id;
                break;
              }
              case 'clear': {
                const timer = __timers.get(first);
                if (timer) clearTimeout(timer);
                __timers.delete(first);
                break;
              }
              default: throw Error('Unknown runtime operation');
            }
            return JSON.stringify({result});
          } catch (error) {
            return JSON.stringify({error:String(error.message).slice(0,384)});
          }
        };
        Object.setPrototypeOf(__native, null);
        __sandbox.__native = __native;
        vm.createContext(__sandbox, {codeGeneration:{strings:false, wasm:true}});
        vm.runInContext(`
          ((native) => {
            'use strict';
            delete globalThis.__native;
            const parse = JSON.parse, stringify = JSON.stringify, asString = String;
            const invoke = (op, a, b, c) => {
              const envelope = parse(native(op, a, b, c));
              if (envelope.error) throw Error(envelope.error);
              return envelope.result;
            };
            const timer = (fn, ms, repeat, args) => {
              if (typeof fn !== 'function') throw TypeError('Timer needs a function');
              return invoke('timer', () => fn(...args), Number(ms) || 0, repeat);
            };
            const clear = id => invoke('clear', Number(id));
            Object.assign(globalThis, {
              console: Object.freeze(Object.fromEntries(['log','warn','error','info','debug'].map(k => [k, (...args) => {
                const text = args.map(a => { try {return typeof a === 'string' ? a : stringify(a);} catch {return '[object]';} });
                invoke('log', k === 'debug' ? 'log' : k, text.join(' ').slice(0, 2048));
              }]))),
              performance: Object.freeze({now: () => invoke('now')}),
              queueMicrotask: fn => {
                if (typeof fn !== 'function') throw TypeError('Microtask needs a function');
                Promise.resolve().then(fn);
              },
              host: Object.freeze({getConfig:key=>invoke('config', asString(key)), getPluginId:()=>invoke('id'),
                randomUUID:()=>invoke('uuid')}),
              muse: Object.freeze({bridge:(action, params)=>parse(invoke('bridge', asString(action), stringify(params || {})))}),
              setTimeout:(fn, ms, ...args)=>timer(fn, ms, false, args),
              setInterval:(fn, ms, ...args)=>timer(fn, ms, true, args),
              clearTimeout:clear, clearInterval:clear,
              URL:class URL {
                constructor(input, base) {
                  Object.assign(this, invoke('url', asString(input), base === undefined ? undefined : asString(base)));
                }
                toString(){return this.href;}
              },
              URLSearchParams:class URLSearchParams {
                constructor(input){this.encoded = invoke('form', stringify(input ?? ''));}
                toString(){return this.encoded;}
              }
            });
          })(__native);
        `, __sandbox, {timeout: __SYNC_TIMEOUT_MS__});
    """.trimIndent()
}
