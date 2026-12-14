# ToolPkg 本地导入与宿主接口

在「设置 → 工具与扩展 → 插件」选择本地 `.toolpkg`，先预览来源、包 ID、版本、工具与能力。预览读取归档和声明，包内脚本在启用后的执行入口运行。保存会生成停用草稿。确认来源、核对能力后，在插件条目选择「签名并启用」。本机签名绑定安装内容，原作者身份仍需向分发方核实。

运行需要 Mulin 应用内的 Ubuntu + Node 环境。含工具箱页面的包，先在「能力与权限」授予「交互界面」，再点「打开插件」。窗口另需窗口权限。含消息菜单的包在普通聊天中长按相应消息打开。

## API 版本

`version` 是包版本。`api_version` 声明包依赖的最低 ToolPkg 接口版本。选用最早能满足所有调用的版本，升级时一起检查清单、函数入参和回执。超出宿主支持集合的声明会在预览或加载时拒绝。

| `api_version` | 可使用的入口 |
| --- | --- |
| `1.0.0` 或省略 | 工具、主入口登记、相对 CommonJS 模块、包内资源和基础页面 |
| `1.0.1` | 消息长按菜单、宿主提供的聊天运行事件、`Tools.Chat.call` |
| `1.1.0` | `ToolPkg.ui.floatingWindows` |
| `1.2.0` | 本次调用的 `getToolExecutionContext()`、`getToolSessionId()` 和本次执行的进度回传 |

同一个 API 版本下，接入范围仍取决于方法、参数和执行入口。需要更高版本的成员使用相应声明。旧版窗口、消息菜单和调用上下文会触发各自的版本检查。

`Dialog` 和 `AlertDialog` 的公开类型从 1.0.1 起标注。Mulin 继续将既有 1.0.0 包的这两类基础节点渲染为包页面中的标题、正文和按钮。消息菜单的对话框登记仍须声明 1.0.1 或更高版本，并经过对应的交互授权。

## 归档和升级

- 在 ZIP 根目录放一个 `manifest.json` 或 `manifest.hjson`，使用 `schema_version: 1`。可声明 CommonJS 主入口、带 `METADATA` 的子包工具，或同时声明两者。TypeScript 先编译为 JavaScript。把模块放在包内并使用相对路径导入。
- 原始 ToolPkg ZIP 上限 32 MiB，展开总量 64 MiB，最多 512 条。单个资源上限 32 MiB，清单和 WASM 各限 512 KiB。生成的 JS 入口上限 2 MiB，普通单次文本与 Base64 文件体上限 1 MiB。
- `requires` 支持限定依赖包的最低和最高版本。先由用户安装、签名并启用所需依赖。缺失、越界、循环或签名失效会阻止相关路径。
- 升级时从原始 `.toolpkg` 重新导入，在预览中确认包 ID、版本、依赖和能力，更换安装内容后重新签名、启用并复核授予项。已签转换包携带导入时的适配脚本。应用升级后，使用新接口的旧包也要按同一流程重新导入。
- 更换内容会改变签名身份与调用授权。安装失败或需要回滚时，在插件条目检查当前版本及保留的历史版本，再核对签名与权限。应用可能在待签草稿期间暂停旧包。

## 宿主接口和授权

| 场景 | 路径和边界 |
| --- | --- |
| 工具 | `toolCall` 调包内声明工具或受支持的宿主入口。`complete` 返回结果，`sendIntermediateResult` 回报进度。敏感操作要求来源会话与用户批准。取消后停止发送结果。 |
| 资源和文件 | `ToolPkg.readResource` 将已声明资源导出到包私有目录，需要读取与写入授权。`Tools.Files` 的文本和二进制读写、按行读取及归档操作使用包私有路径。对外公开包避免依赖宿主绝对路径或 Linux 文件环境。 |
| HTTP 与 IPC | `Tools.Net.http` 和受限 OkHttp 请求适配通过网络授权。有界分块路径可在调用内取消。私网另需权限，连接与跳转目标由宿主复查，TLS 验证保持开启。`ToolPkg.ipc` 支持当前执行内的本包消息。由用户从包页面启动的前台服务可在授权有效期内处理同签名包的 IPC，并能从通知停止。 |
| 原生页面与窗口 | 页面通过 `registerToolboxUiModule` 和 `registerUiRoute` 登记，支持有限原生控件、状态与事件。应用内窗口支持打开、拖动、隐藏和关闭。跨应用显示还需 Android 悬浮窗权限及宿主本次授权。失焦、停用或撤权会清理相关窗口。 |
| 本地网页 | 内嵌 WebView 从包内加载本地内容。为本页提供有限的 JSON 事件和命名方法。外部 HTTPS 可由用户选择交给系统浏览器。 |
| 聊天与模型 | 消息菜单、聊天读写及提示词处理都受入口和授权约束。聊天读取限来源可见范围，写入和发送须按宿主界面提示批准。`Tools.Chat.call` 使用宿主辅助模型。传入明确的 `functionType` 和 `kind` 消息，先检查目标与计费风险。供应商配置与 HTTPS 目标经审查后才进入流式调用。 |
| WASM 与模板 | `ToolPkg.wasm.call` 适用已声明的有限数值导出。工作流、工作区模板只导入宿主可识别的声明和私有文件。导入的工作流保持停用，作者应将模板导入与运行要求分别说明。 |

正式的 `Tools.Chat.call` 使用 `functionType` 和 `kind` 封套。宿主以单次请求执行，按供应商实际返回的用量记一条本地记录，`recordTokenUsage: false` 可关闭记录。既有只含 `role: "user"` 和文本的窄兼容封套可省略路由，沿用辅助模型默认选择，省略记账字段时保留原行为。两种封套均需模型授权。返回的工具调用仅作为结果供检查，宿主不会执行这些调用。

用户点按包登记的输入菜单开关时，旧版环境写入方法可保存本包声明的配置，沿用包级配置写入授权。读取开关状态和其他软件设置仍各自使用对应入口及授权。

注册接口会在目录发现和实际执行时重入。把写文件、联网和引发外部动作的逻辑放进明确的工具或用户事件中。根据实际返回值处理拒绝与取消。仅凭清单声明、目录出现或回调进入，无法判断后续业务结果。受限 Java facade 只暴露有限数据和方法。JAR、DEX、任意原生库和 Android 对象加载不受支持，外部终端进程、泛设备控制和全库读取也超出接口范围。

### 受控 `NativeInterface` 调用

在包内工具中使用 `NativeInterface.callTool("", "calculate", '{"expression":"6*7"}')`。运行时检查当前签名包的工具调用授权。把返回值作为 JSON 解析，只有 `success: true` 时才读取 `data.result`，上例返回 `42`。权限收回后，回执的 `success` 为 `false`。

导入器接受直接点号方法调用。方法名、工具类型、工具名和回调 ID 使用字面写法。JSON 参数可以是单引号或双引号包裹的字符串，也可以用 `JSON.stringify` 封装由字面量组成的对象。同步入口仅支持 `calculate` 和 `calculator`，工具类型为 `""` 或 `"default"`，参数只有 `expression` 字段。

`callToolAsync` 和 `callToolAsyncStreaming` 可调用获授权的计算器或本包已声明且启用的工具。回调应注册为本次执行中的 `window` 自有函数，接收 `(payload, failed)`。`payload` 是 JSON 字符串，`failed` 表示失败。流式入口需提供不同的完成和进度回调 ID，进度来自目标工具实际产生的事件。屏幕读取、系统控制和其他包的工具不能通过此入口调用。

`logInfo`、`logError`、`logDebug` 和 `reportError` 接受字面量诊断参数。`getPluginConfigDir` 仅接受本包 ID，返回包内虚拟路径 `/config`。登记函数只在主入口登记期间生效，处理函数由主入口按名称导出。`registerToolPkgChatMessageMenuItem` 和 `registerToolPkgChatRuntimeHook` 需要声明 `1.0.1` 或更高版本，并使用对应的宿主授权。原生图像池、Java 反射和平台句柄不属于此入口。

### 图片和私有数据

在本包已签名的工具调用中，用 `NativeInterface.registerImageFromBase64(data, mimeType)` 注册 PNG、JPEG 或 WebP，或用 `NativeInterface.registerImageFromPath(path)` 读取已授予 `resource.read` 权限的本包私有文件。两种写法接受字符串字面量或局部变量。返回空字符串表示注册失败。检查返回值后，可在同一次调用中把它传给 `Jimp.read`。图片受大小、像素和总用量限制，释放、撤权或本次调用结束后原引用失效。请勿将引用当作永久文件路径保存。

`localStorage` 依包签名分别存储，`clear()` 仅清除当前分区。旧版缺少签名归属的存储不会自动并入新分区。`sessionStorage` 只在当前执行环境内有效。旧包装载的是导入时生成的脚本，需要重新导入、签名并启用才能使用新的转换逻辑。

## 窗口示例

将以下两个文件压缩到 ZIP 根目录并把扩展名改成 `.toolpkg`。导入、签名并启用后，授予交互界面和窗口权限。在「打开插件」中打开计数器并点「加一」，数值应从 0 变为 1。本例只使用应用内窗口和页面状态。

**manifest.json**

```json
{
  "schema_version": 1,
  "toolpkg_id": "demo.window_counter",
  "version": "1.0.0",
  "api_version": "1.1.0",
  "display_name": "窗口计数器",
  "main": "main.js"
}
```

**main.js**

```js
const route = "toolpkg:demo.window_counter:ui:counter"

function counter(ctx) {
  const [count, setCount] = ctx.useState("count", 0)
  return ctx.UI.Column({}, [
    ctx.UI.Text({ text: String(count) }),
    ctx.UI.Button({ text: "加一", onClick: () => setCount(count + 1) })
  ])
}

function home(ctx) {
  return ctx.UI.Button({
    text: "打开计数器",
    onClick: () => ToolPkg.ui.floatingWindows.open({
      id: "counter",
      route,
      options: { width: 280, height: 220, draggable: true }
    })
  })
}

exports.counter = counter
exports.home = home
exports.registerToolPkg = () => {
  ToolPkg.registerUiRoute({ id: "counter", route, screen: counter, title: "窗口计数器" })
  ToolPkg.registerToolboxUiModule({ id: "home", screen: home, title: "计数器" })
}
```

## 常见问题

| 遇到的情况 | 检查项 |
| --- | --- |
| 预览通过，插件打不开 | 检查运行环境、签名和启用状态。确认主入口位于归档内，依赖已启用，再核对 API 版本。 |
| 有入口，调用仍拒绝 | 在「能力与权限」查看被拒绝的调用。确认签名版本、来源会话及当前页面仍有效。若出现原生审批，按提示决定是否允许。 |
| 应用更新后仍提示方法不可用 | 从原始归档重新导入并签名，检查所装版本与所需能力。核对方法的基本版本和受支持的参数。 |
| 窗口只在应用内出现 | 应用内窗口需要包级窗口权限。使用系统窗口还需 Android 悬浮窗开关和宿主确认。 |
| 请求或流中途停止 | 先查看是否发生用户取消、超时、撤权、离开来源页面或包换版。需要重试时从当前有效来源发起新调用。 |
