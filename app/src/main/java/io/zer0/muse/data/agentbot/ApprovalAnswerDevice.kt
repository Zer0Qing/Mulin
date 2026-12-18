package io.zer0.muse.data.agentbot

import android.os.Build

/**
 * 谁在哪台设备上答复了一条审批。
 *
 * 审批记录里的 `decisionActor` 只说明"用户决定了"，并不能证明是哪台设备；
 * 远端批准、本机点卡都写同一个 actor。这里只登记调用方明确给出的设备标识：
 * 远端调用方必须传入自己的设备名，本机界面传入本机型号；没有登记时查询返回 null，
 * 展示层据此显示"未知"，不得回退成本机。
 */
internal object ApprovalAnswerDevice {
    private const val MAX_ENTRIES = 256
    private const val MAX_LABEL_LENGTH = 64

    private val devices = object : LinkedHashMap<String, String>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean = size > MAX_ENTRIES
    }

    /** 登记一条明确的答复设备；空标识不登记，保持未知。 */
    fun record(approvalId: String, device: String) {
        val label = device.trim().take(MAX_LABEL_LENGTH)
        if (approvalId.isBlank() || label.isEmpty()) return
        synchronized(devices) { devices[approvalId] = label }
    }

    fun labelFor(approvalId: String): String? =
        if (approvalId.isBlank()) null else synchronized(devices) { devices[approvalId] }

    /**
     * 撤销一条已登记的设备：答复后又被复核驳回（作用域/权限/目标已变）时，
     * 最终终态已不是用户答复，不能继续把本机标成回答设备。
     */
    fun forget(approvalId: String) {
        if (approvalId.isBlank()) return
        synchronized(devices) { devices.remove(approvalId) }
    }

    fun clear() = synchronized(devices) { devices.clear() }

    /** 本机设备的真实名称；系统未提供型号时退为 Android，不编造具体机型。 */
    fun localLabel(): String = listOf(
        Build.MANUFACTURER.orEmpty(),
        Build.MODEL.orEmpty(),
    )
        .map { it.trim() }
        .filter { it.isNotEmpty() && !it.equals("unknown", ignoreCase = true) }
        .joinToString(" ")
        .ifBlank { "Android" }
}
