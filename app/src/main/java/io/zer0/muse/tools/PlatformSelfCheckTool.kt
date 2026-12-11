package io.zer0.muse.tools

import android.content.Context
import io.zer0.muse.terminal.TermuxChannel

/** 通道授权与运行环境探测共用执行路径的状态来源。 */
object PlatformSelfCheckTool {

    const val NAME = "platform_selfcheck"

    fun toolDef(): ToolRegistry.ToolDef = ToolRegistry.ToolDef(
        name = NAME,
        description = "自检沐聆运行平台：Linux 沙盒运行时（按需安装）状态 + 各工具通道(无障碍/Shell/Root/Termux)" +
            "的连接与授权检测结果。" +
            "当用户询问「自检」「平台能力」「工具能不能用」「运行时状态」或排查工具调不动时调用。",
        parameters = emptyMap(),
        required = emptySet(),
        category = "built-in",
        riskLevel = ToolRiskLevel.SAFE,
    )

    /**
     * 执行自检。
     *
     * @param context 应用上下文
     * @param permissionStatusProvider 运行环境授权状态提供器(来自 ToolRegistry,与执行预检同源)
     */
    suspend fun execute(context: Context, permissionStatusProvider: (() -> ToolPermissionStatus?)?): String {
        val sb = StringBuilder("【平台自检】")

        sb.append("\n")
        RuntimeSelfCheckTool.appendRuntimeSections(context, sb)

        sb.append("\n\n【工具通道】")
        val status = runCatching { permissionStatusProvider?.invoke() }.getOrNull()
        if (status == null) {
            sb.append("\n- 无障碍、设备命令通道：状态未取得")
        } else {
            sb.append("\n- 无障碍：").append(if (status.accessibility) "已连接" else "未连接")
            sb.append("\n- 设备命令（Shizuku、无线调试或 Root）：")
                .append(if (status.shellTier) "检测到通道" else "未检测到通道")
        }
        val termux = TermuxChannel.get(context).availability()
        sb.append("\n- Termux：").append(
            if (termux is TermuxChannel.Availability.Ready) {
                "已安装并授权。命令服务配置和结果回传以实际执行为准。"
            } else {
                TermuxChannel.describe(termux)
            },
        )
        sb.append("\n- 使用 tool_status 查看工具条件。屏幕操作和命令以执行回执为准。")
        return sb.toString()
    }
}

/**
 * v2.x 扩展运行时：平台自检工具注册器(init 块自动注册到 ToolRegistry)。
 *
 * 通道快照使用工具执行前预检的授权来源。
 */
class PlatformSelfCheckToolRegistrar(
    private val toolRegistry: ToolRegistry,
    private val context: Context,
) {
    init {
        registerAll()
    }

    fun registerAll() {
        toolRegistry.register(PlatformSelfCheckTool.toolDef()) { _ ->
            PlatformSelfCheckTool.execute(context) {
                toolRegistry.permissionStatusProvider?.invoke()
            }
        }
    }
}
