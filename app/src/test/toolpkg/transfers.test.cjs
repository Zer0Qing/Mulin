const assert = require("node:assert/strict");
const test = require("node:test");
const vm = require("node:vm");

const {scripts} = require("./runtime-scripts.cjs");

function fixture(version, routes = {}) {
  const calls = [];
  const runtime = vm.createContext({console, setTimeout, muse:{bridge(action, args) {
    const input = JSON.parse(JSON.stringify(args));
    calls.push([action, input]);
    if (routes[action]) return routes[action](input);
    return {successful:true, statusCode:200, content:"body", contentBase64:"Ym9keQ==", path:input.path, op:input.op};
  }}});
  vm.runInContext(`const spec={id:"fixture",version:${JSON.stringify(version)},tools:[]};\n${scripts}`, runtime);
  return {calls, run: expression => vm.runInContext(expression,runtime)};
}

for (const version of ["1.0.0", "1.0.1", "1.1.0", "1.2.0"]) {
  test(`${version} retry is an explicit client option that survives builder reuse and interceptors`, async () => {
    const {calls,run} = fixture(version);
    await run(`(async()=>{
      const url="http://fixture.invalid/";
      const builder=OkHttp.newBuilder().addInterceptor(request=>({...request,retryOnConnectionFailure:false}));
      if (builder.retryOnConnectionFailure(true)!==builder) throw Error("builder identity changed");
      const enabled=builder.build();
      const disabled=builder.retryOnConnectionFailure(false).build();
      await enabled.get(url);
      await enabled.newRequest().url(url).method("HEAD").build().execute();
      await disabled.execute({url,retryOnConnectionFailure:true});
      await OkHttp.newClient().execute({url,retryOnConnectionFailure:true});
    })()`);
    assert.deepEqual(calls.map(([action,args])=>[action,args.method,args.retryOnConnectionFailure]), [
      ["toolpkg_http","GET",true], ["toolpkg_http","HEAD",true],
      ["toolpkg_http",undefined,false], ["toolpkg_http",undefined,undefined],
    ]);
    assert.throws(() => run('OkHttp.newBuilder().retryOnConnectionFailure("true")'), /boolean/);
  });

  test(`${version} direct and named private file signatures use the same bridge`, async () => {
    const {calls, run} = fixture(version);
    const cases = [
      ["Tools.Files.list('/temp','android')", "list_files", "{path:'/temp',environment:'android'}"],
      ["Tools.Files.read('/temp/x')", "read_file", "{path:'/temp/x'}"],
      ["Tools.Files.read({path:'/temp/x',environment:'android'})", "read_file_full", "{path:'/temp/x',environment:'android'}"],
      ["Tools.Files.readPart('/temp/x',2,4,'android')", "read_file_part", "{path:'/temp/x',start_line:2,end_line:4,environment:'android'}"],
      ["Tools.Files.readBinary('/temp/x','android')", "read_file_binary", "{path:'/temp/x',environment:'android'}"],
      ["Tools.Files.write('/temp/x','a',true,'android')", "write_file", "{path:'/temp/x',content:'a',append:true,environment:'android'}"],
      ["Tools.Files.writeBinary('/temp/x','AP8=','android')", "write_file_binary", "{path:'/temp/x',content_base64:'AP8=',environment:'android'}"],
      ["Tools.Files.deleteFile('/temp/x',true,'android')", "delete_file", "{path:'/temp/x',recursive:true,environment:'android'}"],
      ["Tools.Files.exists('/temp/x','android')", "file_exists", "{path:'/temp/x',environment:'android'}"],
      ["Tools.Files.info('/temp/x','android')", "file_info", "{path:'/temp/x',environment:'android'}"],
      ["Tools.Files.move('/temp/x','/temp/y','android')", "move_file", "{source:'/temp/x',destination:'/temp/y',environment:'android'}"],
      ["Tools.Files.copy('/temp/x','/temp/y',true,'android','android')", "copy_file", "{source:'/temp/x',destination:'/temp/y',recursive:true,source_environment:'android',dest_environment:'android'}"],
      ["Tools.Files.mkdir('/temp/x',false,'android')", "make_directory", "{path:'/temp/x',create_parents:false,environment:'android'}"],
      ["Tools.Files.find('/temp','*',{max_results:2},'android')", "find_files", "{path:'/temp',pattern:'*',options:{max_results:2},environment:'android'}"],
      ["Tools.Files.grep('/temp','a',{max_results:2})", "grep_code", "{path:'/temp',pattern:'a',max_results:2}"],
      ["Tools.Files.grepContext('/temp','apple pear',{max_results:2})", "grep_context", "{path:'/temp',intent:'apple pear',max_results:2}"],
      ["Tools.Files.apply('/temp/x','delete','a',undefined,'android')", "apply_file", "{path:'/temp/x',type:'delete',old:'a',environment:'android'}"],
      ["Tools.Files.create('/temp/x','a','android')", "create_file", "{path:'/temp/x',new_content:'a',environment:'android'}"],
      ["Tools.Files.edit('/temp/x','a','b','android')", "edit_file", "{path:'/temp/x',old_content:'a',new_content:'b',environment:'android'}"],
      ["Tools.Files.zip('/temp/x','/temp/y','android',false)", "zip_files", "{source:'/temp/x',destination:'/temp/y',include_root_directory:false,environment:'android'}"],
      ["Tools.Files.unzip('/temp/x','/temp/y','android')", "unzip_files", "{source:'/temp/x',destination:'/temp/y',environment:'android'}"],
      ["Tools.Files.open('/temp/x','android')", "open_file", "{path:'/temp/x',environment:'android'}"],
      ["Tools.Files.share('/temp/x','Title','android')", "share_file", "{path:'/temp/x',title:'Title',environment:'android'}"],
      ["Tools.Files.download('http://fixture.invalid/x','/temp/y','android',{a:'b'})", "download_file", "{url:'http://fixture.invalid/x',destination:'/temp/y',environment:'android',headers:{a:'b'}}"],
      ["Tools.Files.download({visit_key:'key',image_number:2,destination:'/temp/y'})", "download_file", "{visit_key:'key',image_number:2,destination:'/temp/y'}"],
    ];
    for (const [expression,name,args] of cases) {
      await run(expression);
      const direct = calls.at(-1);
      await run(`toolCall('tool', '${name}', ${args})`);
      assert.equal(calls.at(-1)[0], direct[0], name);
      const next = calls.at(-1)[1];
      for (const key of Object.keys(direct[1])) {
        if (key !== "options") assert.deepEqual(next[key], direct[1][key], `${name}.${key}`);
      }
    }
    assert.ok(calls.every(([action]) => action !== "tool_invoke"));
    await assert.rejects(run("Tools.Files.open('/temp/x','linux')"), /Android storage/);
  });
}

test("HTTP builder preserves retry, typed multipart slices, timeouts and event cancellation", async () => {
  const events = [
    {type:"event",value:{type:"response_started"}},
    {type:"event",value:{type:"chunk",chunk:"first"}},
  ];
  const {calls, run} = fixture("1.2.0", {
    toolpkg_http_start: () => ({id:"fixture-transfer"}),
    toolpkg_transfer_next: () => events.shift(),
    toolpkg_transfer_cancel: () => ({ok:true}),
  });
  await run(`OkHttp.newBuilder().retryOnConnectionFailure(true).connectTimeout(250).readTimeout(500).writeTimeout(750)
    .followRedirects(false).build().newRequest().url("http://fixture.invalid/").method("POST")
    .multipartParam("data",new Uint8Array([7,0,255,8]).subarray(1,3),"application/octet-stream").build().execute()`);
  assert.deepEqual(calls.at(-1)[1], {
    retryOnConnectionFailure:true,connectTimeout:250,readTimeout:500,writeTimeout:750,followRedirects:false,
    url:"http://fixture.invalid/",method:"POST",headers:{},bodyType:"multipart",
    multipartParams:[{name:"data",base64:"AP8=",contentType:"application/octet-stream"}],
  });
  await assert.rejects(run(`(async()=>{
    const controller = new AbortController();
    return OkHttp.newClient().execute({url:"http://fixture.invalid/"},{signal:controller.signal,
      onIntermediateResult:event=>{ if(event.type==="chunk") controller.abort(Error("fixture cancelled")); }});
  })()`), /fixture cancelled/);
  assert.equal(calls.at(-1)[0], "toolpkg_transfer_cancel");
});

test("network overloads and named browser calls route only to package-owned actions", async () => {
  const {calls, run} = fixture("1.2.0", {toolpkg_visit: () => ({content:"fixture",links:[{text:"link",url:"http://fixture.invalid/"}]}),
    toolpkg_browser: args => ({op:args.op, tabs:[]})});
  await run("Tools.Net.httpGet('http://fixture.invalid/')");
  assert.equal(calls.at(-1)[1].method,"GET");
  await run("Tools.Net.httpPost('http://fixture.invalid/',{key:42})");
  assert.equal(calls.at(-1)[1].body,'{"key":42}');
  await run("toolCall({name:'http_request',params:{url:'http://fixture.invalid/',follow_redirects:false,responseType:'blob'}})");
  assert.equal(calls.at(-1)[1].follow_redirects,false);
  assert.equal(await run("Tools.Net.visit('http://fixture.invalid/').then(result=>result.links[0].toString())"),"link");
  await run("toolCall('visit_web',{visit_key:'k',link_number:2})");
  assert.equal(calls.at(-1)[1].link_number,2);
  await run("toolCall('multipart_request',{url:'http://fixture.invalid/',files:[{field_name:'x',file_path:'/temp/a'}]})");
  assert.equal(calls.at(-1)[0],"toolpkg_upload");
  for (const [name,op] of Object.entries({start_browser:"start",stop_browser:"stop",browser_navigate:"navigate",
    browser_navigate_back:"back",browser_navigate_forward:"forward",browser_close:"close",browser_close_all:"closeAll",
    browser_tabs:"tabs",browser_snapshot:"snapshot",browser_type:"type",browser_click:"click",browser_fill_form:"fillForm",
    browser_select_option:"selectOption"})) {
    const receipt = await run(`toolCall('${name}',{session_id:'fixture',op:'cannot override'})`);
    assert.equal(calls.at(-1)[0],"toolpkg_browser");
    assert.equal(JSON.parse(receipt).op,op);
  }
  for (const name of ["manage_cookies","browser_evaluate","browser_run_code","browser_file_upload","browser_userscript_install"]) {
    const count = calls.length;
    await assert.rejects(run(`toolCall('${name}',{})`),/unavailable/);
    assert.equal(calls.length,count);
  }
});

test("browser options stay scoped to the offline host through both official entry points", async () => {
  const {calls, run} = fixture("1.2.0", {toolpkg_browser: args => ({op:args.op})});
  for (const [method, name, op, args] of [
    ["browserWaitFor","browser_wait_for","waitFor",{textGone:"Loading"}],
    ["browserHover","browser_hover","hover",{ref:"fixture",element:"Help"}],
    ["browserPressKey","browser_press_key","pressKey",{key:"PageDown"}],
    ["browserResize","browser_resize","resize",{width:240,height:320}],
    ["browserTakeScreenshot","browser_take_screenshot","takeScreenshot",{type:"png",ref:"fixture",element:"Help"}],
    ["browserConsoleMessages","browser_console_messages","consoleMessages",{level:"error"}],
  ]) {
    for (const expression of [
      `Tools.Net.${method}(${JSON.stringify(args)})`,
      `toolCall('${name}',${JSON.stringify({...args,op:"evaluate"})})`,
    ]) {
      assert.deepEqual(JSON.parse(await run(expression)), {op});
      assert.deepEqual(calls.at(-1), ["toolpkg_browser",{...args,op}]);
    }
  }
  await run("Tools.Net.browserPressKey('ArrowDown')");
  assert.deepEqual(calls.at(-1), ["toolpkg_browser",{key:"ArrowDown",op:"pressKey"}]);
  const count = calls.length;
  for (const name of ["browser_network_requests","browser_evaluate","browser_run_code","browser_file_upload",
    "browser_handle_dialog","browser_drag","browser_userscript_install"]) {
    await assert.rejects(run(`toolCall('${name}',{})`), /unavailable/);
  }
  assert.equal(calls.length, count);
});
