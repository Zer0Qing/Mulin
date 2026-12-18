const assert = require("node:assert/strict");
const test = require("node:test");
const vm = require("node:vm");
const {scripts} = require("./runtime-scripts.cjs");

function terminalFixture(version, main = "") {
  const requests = [];
  let active;
  const replies = {
    create: {sessionId: "opaque", sessionName: "fixture", isNewSession: true},
    screen: {sessionId: "opaque", rows: 24, cols: 80, content: "/"},
    status: {sessionId: "opaque", sessionAlive: true, mode: "workspace", remainingMs: 600},
    cancel: {success: true},
    close: {sessionId: "opaque", success: true, message: "Session closed"},
  };
  const sandbox = vm.createContext({
    setTimeout,
    host: {getPluginId: () => "fixture"},
    muse: {
      bridge(action, params) {
        if (action === "toolpkg_context") return {language: "en", callId: "fixture"};
        assert.equal(action, "toolpkg_terminal");
        const args = JSON.parse(JSON.stringify(params));
        requests.push(args);
        if (args.op === "start") {
          active = {command: args.command, phase: 0, interactive: args.interactive};
          return {jobId: "work"};
        }
        if (args.op === "next") {
          assert.equal(args.jobId, "work");
          const event = {command: active.command, sessionId: "opaque"};
          const chunks = active.command === "pwd" ? ["/"] :
            active.command === "cat fixture" ? ["first\n", "second\n"] : [];
          const phase = active.phase++;
          if (phase === 0) return {...event, type: "start"};
          if (phase <= chunks.length) return {...event, type: "chunk", chunk: chunks[phase - 1], chunkIndex: phase - 1};
          const exitCode = active.command === "cat missing" ? 1 : active.command === "cat late" ? 124 : 0;
          return {type: "done", value: {...event, output: chunks.join(""), exitCode, sessionAlive: true, timedOut: exitCode === 124}};
        }
        if (args.op === "input") {
          if (!active?.interactive) throw Error("TOOLPKG_TERMINAL:notready:No job is waiting");
          return "Input accepted";
        }
        if (!Object.hasOwn(replies, args.op)) throw Error("TOOLPKG_TERMINAL:unsupported:Use Terminal in Settings");
        return JSON.parse(JSON.stringify(replies[args.op]));
      },
    },
  });
  vm.runInContext(`
    const spec = {id:"test.terminal",main:"main.js",version:${JSON.stringify(version)},exports:[],tools:[],templates:[]};
    const factories = Object.create(null);
    ${scripts}
    factories["main.js"] = (module, exports) => { ${main} };
  `, sandbox);
  return {requests, run: source => vm.runInContext(source, sandbox)};
}

for (const version of ["1.0.0", "1.0.1", "1.1.0", "1.2.0"]) {
  test(`${version} terminal facade forwards the session contract and formatters`, async () => {
    const {requests, run} = terminalFixture(version);
    const output = JSON.parse(await run(`(async () => {
      const terminal = Tools.System.terminal;
      const created = await terminal.create("fixture");
      const id = created.sessionId;
      const events = [];
      const exec = await terminal.exec(id, "pwd", 900);
      const stream = await terminal.execStreaming(id, "pwd", {
        timeoutMs: "900",
        onIntermediateResult: event => events.push([event.type, event.chunk, event.toString()])
      });
      const screen = await terminal.screen(id);
      return JSON.stringify({
        created, exec, stream, events, screen, display: screen.toString(),
        status: await terminal.status(id), closed: await terminal.close(id)
      });
    })()`));
    assert.deepEqual(output.created, {sessionId: "opaque", sessionName: "fixture", isNewSession: true});
    assert.deepEqual(output.exec, output.stream);
    assert.equal(output.exec.exitCode, 0);
    assert.equal(output.exec.sessionAlive, true);
    assert.equal(output.screen.rows, 24);
    assert.equal(output.display, "/");
    assert.deepEqual(output.events.map(event => event.slice(0, 2)), [["start", null], ["chunk", "/"]]);
    assert.equal(output.events[1][2], "/");
    assert.equal(output.status.mode, "workspace");
    assert.equal(output.closed.success, true);
    assert.deepEqual(requests, [
      {op: "create", sessionName: "fixture"},
      {op: "start", sessionId: "opaque", command: "pwd", timeoutMs: 900, interactive: false},
      ...Array.from({length: 3}, () => ({op: "next", sessionId: "opaque", jobId: "work"})),
      {op: "start", sessionId: "opaque", command: "pwd", timeoutMs: 900, interactive: false},
      ...Array.from({length: 3}, () => ({op: "next", sessionId: "opaque", jobId: "work"})),
      {op: "screen", sessionId: "opaque"},
      {op: "status", sessionId: "opaque"},
      {op: "close", sessionId: "opaque"},
    ]);
  });
}

test("interactive input is forwarded only to the selected session and hidden commands stay in the guest", async () => {
  const {requests, run} = terminalFixture("1.0.0");
  const predicate = error => error.code === "unsupported" && error.data.reason === "unsupported";
  await assert.rejects(run('Tools.System.terminal.input("opaque", {input: "synthetic", control: "enter"})'),
    error => error.code === "notready");
  await assert.rejects(run('Tools.System.terminal.hiddenExec("synthetic", {executorKey: "fixture"})'), predicate);
  await assert.rejects(run('Tools.System.terminal.exec("opaque", "pwd", "0")'), /positive terminal timeout/);
  await run('Tools.System.terminal.start("opaque", "collect fixture")');
  assert.equal(await run('Tools.System.terminal.input("opaque", {input:"sample"})'), "Input accepted");
  assert.deepEqual(requests, [
    {op: "input", sessionId: "opaque", input: "synthetic", control: "enter"},
    {op: "hiddenExec"},
    {op: "start", sessionId: "opaque", command: "collect fixture", interactive: true},
    {op: "input", sessionId: "opaque", input: "sample"},
  ]);
});

test("chunk callbacks precede later pulls, timeout resolves, and nonzero exits preserve their result", async () => {
  const {requests, run} = terminalFixture("1.2.0");
  const counts = [];
  const command = run('onIntermediateResult => Tools.System.terminal.execStreaming("opaque", "cat fixture", {onIntermediateResult})');
  const output = await command(event => counts.push([event.type, requests.length]));
  assert.equal(output.output, "first\nsecond\n");
  assert.deepEqual(counts, [["start", 2], ["chunk", 3], ["chunk", 4]]);
  const timeout = await run('Tools.System.terminal.exec("opaque", "cat late", 1)');
  assert.equal(timeout.timedOut, true);
  assert.equal(timeout.sessionAlive, true);
  await assert.rejects(run('Tools.System.terminal.exec("opaque", "cat missing")'),
    error => error.code === "exit" && error.data.exitCode === 1 && error.data.command === "cat missing");
  await assert.rejects(command(() => { throw Error("abort fixture"); }), /abort fixture/);
  assert.deepEqual(requests.at(-1), {op: "cancel", sessionId: "opaque", jobId: "work"});
});

test("a native click node renders the session receipt through the guest screen path", async () => {
  const {requests, run} = terminalFixture("1.0.0", `
    exports.screen = ctx => {
      const [value, setValue] = ctx.useState("receipt", "Ready");
      return ctx.UI.Column({}, [
        ctx.UI.Button({text:"Open diagnostic",onClick:async()=>{
          const opened = await Tools.System.terminal.create("fixture");
          setValue(opened.sessionName);
        }}),
        ctx.UI.Text({text:value})
      ]);
    };
    exports.registerToolPkg = () => ToolPkg.registerUiRoute({id:"demo",route:"demo",screen:exports.screen});
  `);
  const dispatch = async args => JSON.parse(JSON.stringify(await run(`dispatch(${JSON.stringify(args)})`)));
  const original = await dispatch({op:"open", key:"route:demo"});
  assert.equal(original.tree.children[1].text, "Ready");
  assert.deepEqual(requests, []);
  const action = original.tree.children[0].onClick;
  assert.match(action, /:click$/);
  const refreshed = await dispatch({op:"screen",route:original.route,state:original.state,action});
  assert.equal(refreshed.tree.children[1].text, "fixture");
  assert.deepEqual(requests, [{op: "create", sessionName: "fixture"}]);
});
