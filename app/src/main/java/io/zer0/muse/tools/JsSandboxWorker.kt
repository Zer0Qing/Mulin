package io.zer0.muse.tools

/**
 * 普通脚本在独立线程运行，页面仍能接收停止信号并为其他作用域建页。
 * 依赖页面对象的旧脚本保留原来的上下文；执行失败后不能换环境重跑，有重复副作用风险。
 */
internal object JsSandboxWorker {
    private val pageApi = Regex(
        """\b(window|document|globalThis|localStorage|sessionStorage|history|location|navigator|screen|parent|top|frames|alert|confirm|prompt|DOMParser|HTMLElement|Image|Audio|FileReader|requestAnimationFrame|Worker|__museHttp|__museAsync)\b""",
    )

    fun requiresPage(code: String): Boolean = pageApi.containsMatchIn(code)

    // 页面独占原生桥。每个线程只有自己的消息通道，不能指定结果或请求的归属。
    const val PRELUDE = """
        var window = self;
        (function() {
            // 独立线程不能借由额外的加载入口绕过网络桥。
            Object.defineProperty(self, 'Worker', {value:undefined});
            Object.defineProperty(WorkerGlobalScope.prototype, 'importScripts', {value:undefined});
            var next = 0, pending = new Map();
            self.__museHttp = {
                httpRequest: function(raw) {
                    return new Promise(function(resolve) {
                        var id = ++next;
                        pending.set(id, resolve);
                        postMessage({kind:'http', id:id, raw:raw});
                    });
                }
            };
            self.onmessage = function(event) {
                var reply = event.data, resolve = pending.get(reply.id);
                pending.delete(reply.id);
                if (resolve) resolve(reply.raw);
            };
            self.__museAsync = {
                deliverAsyncResult: function(token, raw) {
                    postMessage({kind:'result', raw:raw});
                }
            };
            ['log', 'info', 'warn', 'debug', 'error'].forEach(function(level) {
                console[level] = function() {
                    // 在消息排队前限流，否则刷屏会先撑满渲染进程的消息队列。
                    if (logLimits.lines <= 0 || logLimits.chars <= 0) return;
                    var text = Array.prototype.map.call(arguments, String).join(' ')
                        .slice(0, Math.min(logLimits.line, logLimits.chars));
                    logLimits.lines--;
                    logLimits.chars -= text.length;
                    postMessage({kind:'log', level:level, text:text});
                };
            });
        })();
    """

    const val DISPATCH = """
        (function(source, budget, sentinel) {
            var token = window.__museExecToken;
            var url = URL.createObjectURL(new Blob([source], {type:'text/javascript'}));
            var worker;
            try {
                worker = new Worker(url);
            } catch (error) {
                URL.revokeObjectURL(url);
                throw error;
            }
            // Android WebView may not dereference a new worker's blob until after this task.
            function stop() {
                URL.revokeObjectURL(url);
                worker.onmessage = worker.onerror = null;
                clearTimeout(timer);
                window.removeEventListener('pagehide', stop);
                worker.terminate();
            }
            var timer = setTimeout(stop, budget);
            window.addEventListener('pagehide', stop);
            function finish(raw) {
                stop();
                __museAsync.deliverAsyncResult(token, raw);
            }
            worker.onerror = function(event) {
                finish(JSON.stringify({ok:false, error:event.message || 'JavaScript error'}));
            };
            worker.onmessage = function(event) {
                var msg = event.data;
                if (!msg || typeof msg !== 'object') return;
                if (msg.kind === 'result' && typeof msg.raw === 'string') {
                    finish(msg.raw);
                } else if (msg.kind === 'log' && typeof msg.text === 'string' &&
                    ['log', 'info', 'warn', 'debug', 'error'].indexOf(msg.level) >= 0) {
                    console[msg.level](msg.text);
                } else if (msg.kind === 'http' && typeof msg.raw === 'string') {
                    var request = JSON.parse(msg.raw);
                    if (request.token !== token) request.token = null;
                    var raw = __museHttp.httpRequest(JSON.stringify(request));
                    worker.postMessage({id:msg.id, raw:raw});
                }
            };
            return sentinel;
        })
    """
}
