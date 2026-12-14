const assert = require("node:assert/strict");
const test = require("node:test");
const vm = require("node:vm");
const {scripts} = require("./runtime-scripts.cjs");

function guest(version) {
  const requests = [];
  const records = {
    query: {memories: [{title: "A", content: "fixture", source: "ai_created", tags: ["tag"], createdAt: "2026-10-01 12:00"}],
      snapshotId: "page", snapshotCreated: true, excludedBySnapshotCount: 0},
    link: {sourceTitle: "A", targetTitle: "B", linkType: "related", weight: 0.7, description: "fixture"},
    queryLinks: {totalCount: 1, links: [{linkId: 92, sourceTitle: "A", targetTitle: "B", linkType: "related", weight: 0.7, description: "fixture"}]},
    updateLink: {sourceTitle: "A", targetTitle: "B", linkType: "follows", weight: 0.5, description: "fixture"},
  };
  const runtime = vm.createContext({
    console, setTimeout,
    muse: {bridge(action, raw) {
      const args = JSON.parse(JSON.stringify(raw));
      if (action === "toolpkg_context") return {callId: "fixture", language: "en"};
      assert.ok(["toolpkg_memory", "toolpkg_memory_write"].includes(action));
      requests.push({action, args});
      if (args.callerCardId === "another") throw Error("Memory caller must be the current assistant");
      return typeof records[args.method] === "object" ? JSON.parse(JSON.stringify(records[args.method])) : "receipt:" + args.method;
    }},
  });
  vm.runInContext(`
    const spec = {id:"fixture.memory",version:${JSON.stringify(version)},exports:[],tools:[],templates:[]};
    const factories = Object.create(null);
    ${scripts}
  `, runtime);
  return {requests, call: expression => vm.runInContext(expression, runtime)};
}

const fixtures = [
  ["query", "'*','work',3,'2026-10-01','2026-10-31','page',0.2,'card'",
    {query:"*",folderPath:"work",limit:3,startTime:"2026-10-01",endTime:"2026-10-31",snapshotId:"page",threshold:0.2,callerCardId:"card"}, false, true],
  ["getByTitle", "'A',1,'1-3','fixture',2,'card'",
    {title:"A",chunkIndex:1,chunkRange:"1-3",query:"fixture",limit:2,callerCardId:"card"}, false, false],
  ["create", "'A','fixture','text/plain','ai_created','work','tag','card'",
    {title:"A",content:"fixture",contentType:"text/plain",source:"ai_created",folderPath:"work",tags:"tag",callerCardId:"card"}, true, false],
  ["update", "'A',{newTitle:'B',importance:0.8,folderPath:''},'card'",
    {oldTitle:"A",newTitle:"B",importance:0.8,folderPath:"",callerCardId:"card"}, true, false],
  ["deleteMemory", "'A','card'", {title:"A",callerCardId:"card"}, true, false],
  ["move", "'',['A','B'],'work','card'", {targetFolderPath:"",titles:["A","B"],sourceFolderPath:"work",callerCardId:"card"}, true, false],
  ["link", "'A','B','related',0.7,'fixture','card'",
    {sourceTitle:"A",targetTitle:"B",linkType:"related",weight:0.7,description:"fixture",callerCardId:"card"}, true, true],
  ["queryLinks", "92,'A','B','related',12,'card'",
    {linkId:92,sourceTitle:"A",targetTitle:"B",linkType:"related",limit:12,callerCardId:"card"}, false, true],
  ["updateLink", "92,'A','B','related','follows',0.5,'fixture','card'",
    {linkId:92,sourceTitle:"A",targetTitle:"B",linkType:"related",newLinkType:"follows",weight:0.5,description:"fixture",callerCardId:"card"}, true, true],
  ["deleteLink", "92,'A','B','follows','card'",
    {linkId:92,sourceTitle:"A",targetTitle:"B",linkType:"follows",callerCardId:"card"}, true, false],
];

for (const version of ["1.0.0", "1.0.1", "1.1.0", "1.2.0"]) {
  test(`Tools.Memory overloads and host receipts for ${version}`, async () => {
    const {call, requests} = guest(version);
    for (const [method, positional, options, write, structured] of fixtures) {
      for (const args of [positional, JSON.stringify({...options, method:"cannot override"})]) {
        const returned = await call(`Tools.Memory.${method}(${args})`);
        assert.deepEqual(requests.at(-1), {
          action: write ? "toolpkg_memory_write" : "toolpkg_memory",
          args: {...options, method}
        });
        if (structured) assert.equal(returned.toString(), JSON.stringify(returned));
        else assert.equal(returned, "receipt:" + method);
      }
    }
    assert.equal(requests.length, 20);
  });
}

test("caller rejection stays an error and positional update validates its caller", async () => {
  const {call, requests} = guest("1.2.0");
  await assert.rejects(call("Tools.Memory.getByTitle({title:'A',callerCardId:'another'})"), /current assistant/);
  await assert.rejects(call("Tools.Memory.update('A',{content:'fixture'},'another')"), /current assistant/);
  assert.equal((await call("Tools.Memory.queryLinks()")).totalCount, 1);
  assert.deepEqual(requests.at(-1).args, {method:"queryLinks"});
});

test("named memory tools map snake case into the same scoped routes", async () => {
  const {call, requests} = guest("1.0.0");
  await call("toolCall('query_memory',{query:'fixture',limit:2,snapshot_id:'page',caller_card_id:'card'})");
  await call("toolCall('link_memories',{source_title:'A',target_title:'B',caller_card_id:'card'})");
  await call("toolCall('query_memory_links',{link_id:92,caller_card_id:'card'})");
  assert.deepEqual(requests, [
    {action:"toolpkg_memory",args:{method:"query",query:"fixture",limit:2,snapshotId:"page",callerCardId:"card"}},
    {action:"toolpkg_memory_write",args:{method:"link",sourceTitle:"A",targetTitle:"B",callerCardId:"card"}},
    {action:"toolpkg_memory",args:{method:"queryLinks",linkId:92,callerCardId:"card"}},
  ]);
});
