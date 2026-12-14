async function terminalRequest(op, fields = {}) {
  try {
    return await emit("toolpkg_terminal", {op, ...fields});
  } catch (error) {
    const denied = /^TOOLPKG_TERMINAL:([a-z]+):([\s\S]*)$/.exec(String(error?.message || error));
    if (!denied) throw error;
    const rejection = new Error(denied[2]);
    rejection.code = denied[1];
    rejection.data = {reason: denied[1]};
    throw rejection;
  }
}

function terminalTimeout(timeoutMs) {
  if (timeoutMs === undefined) return undefined;
  check(typeof timeoutMs === "number" || (typeof timeoutMs === "string" && /^\d+$/.test(timeoutMs)),
    "Expected a positive terminal timeout in milliseconds");
  const ms = Number(timeoutMs);
  check(Number.isSafeInteger(ms) && ms > 0, "Expected a positive terminal timeout in milliseconds");
  return ms;
}

const terminalStart = (sessionId, command, timeoutMs, interactive) =>
  terminalRequest("start", {sessionId, command, timeoutMs: terminalTimeout(timeoutMs), interactive});
const terminalNext = (sessionId, jobId) => terminalRequest("next", {sessionId, jobId});
const terminalCancel = (sessionId, jobId) => terminalRequest("cancel", {sessionId, jobId});

async function terminalExec(sessionId, command, timeoutMs, onEvent) {
  const {jobId} = await terminalStart(sessionId, command, timeoutMs, false);
  let finished = false;
  try {
    for (;;) {
      const event = await terminalNext(sessionId, jobId);
      if (event.type === "done") {
        finished = true;
        const value = result(event.value, event.value.output);
        if (value.exitCode !== 0 && !value.timedOut) {
          const error = new Error(value.output.trim() || `Command exited with code ${value.exitCode}`);
          error.code = value.exitCode === 130 ? "cancelled" : "exit";
          error.data = value;
          throw error;
        }
        return value;
      }
      check(event.type === "start" || event.type === "chunk", "Unexpected terminal job event");
      await onEvent?.(result(event, event.chunk));
      await yieldToGuest();
    }
  } finally {
    if (!finished) {
      try { await terminalCancel(sessionId, jobId); }
      catch (error) { console.debug?.("Terminal job cleanup deferred to host", error.message); }
    }
  }
}

Object.defineProperty(System, "terminal", {enumerable: true, value: Object.freeze({
  create: sessionName => terminalRequest("create", {sessionName}),
  exec: (sessionId, command, timeoutMs) => terminalExec(sessionId, command, timeoutMs),
  execStreaming: (sessionId, command, options) =>
    terminalExec(sessionId, command, options?.timeoutMs, options?.onIntermediateResult),
  hiddenExec: () => terminalRequest("hiddenExec"),
  input: (sessionId, options) => terminalRequest("input", {sessionId, input: options?.input, control: options?.control}),
  close: sessionId => terminalRequest("close", {sessionId}),
  async screen(sessionId) {
    const value = await terminalRequest("screen", {sessionId});
    return result(value, value.content);
  },
  status: sessionId => terminalRequest("status", {sessionId}),
  start: (sessionId, command, options) => terminalStart(sessionId, command, options?.timeoutMs, true),
  next: terminalNext,
  cancel: terminalCancel,
})});
