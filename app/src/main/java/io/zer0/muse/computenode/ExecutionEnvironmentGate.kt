package io.zer0.muse.computenode

import io.zer0.muse.data.computenode.ExecutionPlace
import io.zer0.muse.data.computenode.RemoteComputeNodeEntity
import io.zer0.muse.tools.ToolDataPrivacy

/** 运行内执行位置被阻塞的原因。 */
enum class ExecutionRunBlockReason {
    OFFLINE,
    AUTHORIZATION_REQUIRED,
    AUTHORIZATION_CHANGED,
    ENVIRONMENT_CHANGED,
    WORKSPACE_CHANGED,
    MISSING,
    BROWSER_ONLY,
    UNKNOWN,
    INVALID_TARGET,
}

/**
 * 运行内执行位置决策结果。
 *
 * [Ready] 给出本次实际可用的算力目标与可安全展示的环境摘要；[Blocked] 说明为什么不能执行，
 * 调用方不得在阻塞时改用其他设备。
 */
sealed interface ExecutionRunOutcome {
    data class Ready(
        val target: ComputeTarget,
        val place: ExecutionPlace,
        val environment: ExecutionEnvironmentSummary,
        /** 沿用同一运行先前固定的位置。 */
        val reused: Boolean,
        /** 来自用户显式选择。 */
        val explicit: Boolean,
    ) : ExecutionRunOutcome

    data class Blocked(
        val reason: ExecutionRunBlockReason,
        val place: ExecutionPlace?,
        val message: String,
    ) : ExecutionRunOutcome
}

/**
 * 运行内执行位置决策。
 *
 * - 用户显式选择（任务里选定的设备）永远优先，不被自动分配覆盖；允许显式迁移到其他设备。
 * - 自动分配时，第一次实际执行的落点写入该运行的绑定，后续步骤沿用固定位置。
 * - 固定位置离线、授权/环境版本变化、工作区变化或取消配对时返回阻塞原因，不切换其他设备。
 */
internal object ExecutionEnvironmentGate {

    suspend fun resolve(
        router: ComputeTargetRouter,
        requested: String,
        taskCategory: TaskCategory,
        identity: ExecutionRunIdentity,
        explicit: Boolean,
        store: ExecutionRunBindingStore?,
        localEnvironmentVersion: String,
    ): ExecutionRunOutcome {
        val nodes = router.allNodes()
        val snapshots = router.snapshots()
        val catalog = ExecutionLocationMapper.catalog(nodes, snapshots)
        val fixedPlace = fixedRequestedPlace(requested)
        if (fixedPlace != null) {
            val view = ExecutionLocationMapper.resolve(fixedPlace, catalog)
            if (view.readiness != ExecutionReadiness.READY) {
                return blocked(view.readiness.toBlockReason(), fixedPlace, deviceNameFor(fixedPlace, nodes))
            }
        }
        val existing = if (store != null && identity.pinning) store.find(identity.key) else null
        // 重复传入原设备不代表重新授权，只有明确改到另一台设备才允许迁移。
        val migrating = explicit && fixedPlace != null && fixedPlace.stableKey != existing?.place
        if (existing != null && !migrating) {
            return reuse(existing, identity, nodes, snapshots, catalog, localEnvironmentVersion)
        }
        val target = try {
            router.resolve(requested, taskCategory)
        } catch (error: MuseNodeException) {
            return ExecutionRunOutcome.Blocked(
                reason = ExecutionRunBlockReason.INVALID_TARGET,
                place = fixedPlace,
                message = "云端电脑不可用: " + error.message.orEmpty(),
            )
        }
        val place = when (target) {
            ComputeTarget.LocalProot -> ExecutionPlace.Phone
            is ComputeTarget.RemoteNode -> ExecutionPlace.PairedComputer(target.nodeId)
        }
        if (place is ExecutionPlace.PairedComputer) {
            val view = ExecutionLocationMapper.resolve(place, catalog)
            if (view.readiness != ExecutionReadiness.READY) {
                return blocked(view.readiness.toBlockReason(), place, deviceNameFor(place, nodes))
            }
        }
        val binding = ExecutionRunBinding(
            place = place.stableKey,
            taskId = identity.taskId,
            runId = identity.runId,
            deviceName = deviceNameFor(place, nodes),
            environmentVersion = environmentVersion(place, snapshots, localEnvironmentVersion),
            authorization = authorizationFor(target, nodes),
            workspaceDigest = identity.workspaceDigest,
            materialLocation = materialLocation(place),
            explicit = explicit,
            boundAt = System.currentTimeMillis(),
        )
        if (store != null && identity.pinning) {
            val saved = store.bind(identity.key, binding)
            if (saved != binding) {
                return reuse(saved, identity, nodes, snapshots, catalog, localEnvironmentVersion)
            }
        }
        return ExecutionRunOutcome.Ready(
            target = target,
            place = place,
            environment = environmentFor(place, nodes, snapshots),
            reused = false,
            explicit = explicit,
        )
    }

    private fun reuse(
        binding: ExecutionRunBinding,
        identity: ExecutionRunIdentity,
        nodes: List<RemoteComputeNodeEntity>,
        snapshots: Map<String, ComputeNodeSnapshot>,
        catalog: List<ExecutionDeviceView>,
        localEnvironmentVersion: String,
    ): ExecutionRunOutcome {
        val place = storedPlace(binding.place)
        val label = binding.deviceName
        if (place == null) {
            return ExecutionRunOutcome.Blocked(
                reason = ExecutionRunBlockReason.INVALID_TARGET,
                place = null,
                message = "执行设备无效",
            )
        }
        if (binding.workspaceDigest != identity.workspaceDigest) {
            return blocked(ExecutionRunBlockReason.WORKSPACE_CHANGED, place, label)
        }
        if (place is ExecutionPlace.PairedComputer) {
            val view = ExecutionLocationMapper.resolve(place, catalog)
            if (view.readiness != ExecutionReadiness.READY) {
                return blocked(view.readiness.toBlockReason(), place, label.ifBlank { deviceNameFor(place, nodes) })
            }
            val node = nodes.firstOrNull { it.nodeId == place.nodeId }
                ?: return blocked(ExecutionRunBlockReason.MISSING, place, label)
            if (binding.authorization.isNotBlank() && node.pairingIdentity() != binding.authorization) {
                return blocked(ExecutionRunBlockReason.AUTHORIZATION_CHANGED, place, label.ifBlank { deviceNameFor(place, nodes) })
            }
            val currentVersion = environmentVersion(place, snapshots, localEnvironmentVersion)
            if (versionChanged(binding.environmentVersion, currentVersion)) {
                return blocked(
                    ExecutionRunBlockReason.ENVIRONMENT_CHANGED,
                    place,
                    label,
                    "固定时 ${binding.environmentVersion}，当前 $currentVersion",
                )
            }
            return ExecutionRunOutcome.Ready(
                target = ComputeTarget.RemoteNode(place.nodeId),
                place = place,
                environment = environmentFor(place, nodes, snapshots),
                reused = true,
                explicit = binding.explicit,
            )
        }
        if (versionChanged(binding.environmentVersion, localEnvironmentVersion)) {
            return blocked(
                ExecutionRunBlockReason.ENVIRONMENT_CHANGED,
                place,
                label,
                "固定时 ${binding.environmentVersion}，当前 $localEnvironmentVersion",
            )
        }
        return ExecutionRunOutcome.Ready(
            target = ComputeTarget.LocalProot,
            place = place,
            environment = environmentFor(place, nodes, snapshots),
            reused = true,
            explicit = binding.explicit,
        )
    }

    private fun fixedRequestedPlace(requested: String): ExecutionPlace? {
        val value = requested.trim()
        if (value.equals(ComputeTargetRouter.TARGET_LOCAL, ignoreCase = true)) return ExecutionPlace.Phone
        if (value.startsWith(ComputeTargetRouter.TARGET_NODE_PREFIX, ignoreCase = true)) {
            val nodeId = value.substring(ComputeTargetRouter.TARGET_NODE_PREFIX.length).trim()
            if (nodeId.isNotEmpty()) return ExecutionPlace.PairedComputer(nodeId)
        }
        return null
    }

    private fun storedPlace(raw: String): ExecutionPlace? {
        val value = raw.trim()
        if (value == ComputeTargetRouter.TARGET_LOCAL) return ExecutionPlace.Phone
        if (value.startsWith(ComputeTargetRouter.TARGET_NODE_PREFIX, ignoreCase = true)) {
            val nodeId = value.substring(ComputeTargetRouter.TARGET_NODE_PREFIX.length).trim()
            if (nodeId.isNotEmpty()) return ExecutionPlace.PairedComputer(nodeId)
        }
        return null
    }

    private fun versionChanged(recorded: String, current: String): Boolean =
        recorded.isNotBlank() && current.isNotBlank() && recorded != current

    private fun environmentVersion(
        place: ExecutionPlace,
        snapshots: Map<String, ComputeNodeSnapshot>,
        localEnvironmentVersion: String,
    ): String = when (place) {
        ExecutionPlace.Phone -> localEnvironmentVersion.trim()
        is ExecutionPlace.PairedComputer -> {
            val health = snapshots[place.nodeId]?.takeIf { it.nodeId == place.nodeId }?.health
            listOf(health?.nodeVersion.orEmpty().trim(), health?.pythonVersion.orEmpty().trim())
                .filter { it.isNotBlank() }
                .joinToString("|")
        }
    }

    private fun authorizationFor(target: ComputeTarget, nodes: List<RemoteComputeNodeEntity>): String = when (target) {
        ComputeTarget.LocalProot -> ""
        is ComputeTarget.RemoteNode ->
            nodes.firstOrNull { it.nodeId == target.nodeId }?.pairingIdentity().orEmpty()
    }

    private fun deviceNameFor(place: ExecutionPlace, nodes: List<RemoteComputeNodeEntity>): String = when (place) {
        ExecutionPlace.Phone -> "此手机"
        is ExecutionPlace.PairedComputer -> {
            val node = nodes.firstOrNull { it.nodeId == place.nodeId }
            val name = node?.name?.trim().orEmpty()
            when {
                name.isBlank() -> "已配对电脑"
                name == node?.host || name == node?.nodeId -> "已配对电脑"
                else -> ToolDataPrivacy.redactText(name).take(60)
            }
        }
    }

    private fun materialLocation(place: ExecutionPlace): String = when (place) {
        ExecutionPlace.Phone -> "手机应用工作区"
        is ExecutionPlace.PairedComputer -> "电脑工作区 ~/muse-workspace"
    }

    private fun environmentFor(
        place: ExecutionPlace,
        nodes: List<RemoteComputeNodeEntity>,
        snapshots: Map<String, ComputeNodeSnapshot>,
    ): ExecutionEnvironmentSummary = when (place) {
        ExecutionPlace.Phone -> ExecutionEnvironmentSummary(
            place = ComputeTargetRouter.TARGET_LOCAL,
            materialLocation = materialLocation(place),
        )
        is ExecutionPlace.PairedComputer -> {
            val health = snapshots[place.nodeId]?.takeIf { it.nodeId == place.nodeId }?.health
            ExecutionEnvironmentSummary(
                place = ComputeTargetRouter.nodeTarget(place.nodeId),
                deviceName = deviceNameFor(place, nodes),
                nodeVersion = health?.nodeVersion.orEmpty(),
                pythonVersion = health?.pythonVersion.orEmpty(),
                packs = health?.packs.orEmpty(),
                materialLocation = materialLocation(place),
            )
        }
    }

    private fun blocked(
        reason: ExecutionRunBlockReason,
        place: ExecutionPlace,
        label: String,
        detail: String = "",
    ): ExecutionRunOutcome.Blocked = ExecutionRunOutcome.Blocked(
        reason = reason,
        place = place,
        message = blockMessage(reason, place, label, detail),
    )

    private fun blockMessage(
        reason: ExecutionRunBlockReason,
        place: ExecutionPlace,
        label: String,
        detail: String,
    ): String {
        val name = when (place) {
            ExecutionPlace.Phone -> label.ifBlank { "此手机" }
            is ExecutionPlace.PairedComputer -> label.ifBlank { "已配对电脑" }
        }
        return when (reason) {
            ExecutionRunBlockReason.OFFLINE ->
                "本次运行已固定在「$name」，这台电脑当前离线。不会切换到手机或其他电脑；可以等待它恢复，或由用户显式改选执行位置后重新准备材料。"
            ExecutionRunBlockReason.AUTHORIZATION_REQUIRED ->
                "本次运行已固定在「$name」，但这台电脑尚未授权或授权已失效。不会自动换机；请重新授权，或由用户显式改选执行位置。"
            ExecutionRunBlockReason.AUTHORIZATION_CHANGED ->
                "本次运行已固定在「$name」，但这台电脑的配对或授权信息已变更。不会自动换机；请重新授权，或由用户显式改选执行位置。"
            ExecutionRunBlockReason.ENVIRONMENT_CHANGED ->
                "本次运行已固定在「$name」，但运行环境版本已变化（$detail）。不会自动换机；请用户确认后显式改选执行位置。"
            ExecutionRunBlockReason.WORKSPACE_CHANGED ->
                "本次运行固定的工作区或材料位置已变化。不会自动换机；请用户显式改选执行位置并重新准备材料。"
            ExecutionRunBlockReason.MISSING ->
                "本次运行已固定在「$name」，但这台电脑已取消配对。不会自动换机；请由用户显式改选执行位置。"
            ExecutionRunBlockReason.BROWSER_ONLY ->
                "本次运行已固定在「$name」，但这台电脑现在只用于浏览器，不能执行工具。不会自动换机；请由用户显式改选执行位置。"
            ExecutionRunBlockReason.UNKNOWN ->
                "本次运行已固定在「$name」，但暂时无法确认这台电脑的状态。不会自动换机；请等待它恢复。"
            ExecutionRunBlockReason.INVALID_TARGET -> detail.ifBlank { "执行设备无效" }
        }
    }

    private fun ExecutionReadiness.toBlockReason(): ExecutionRunBlockReason = when (this) {
        ExecutionReadiness.READY -> ExecutionRunBlockReason.UNKNOWN
        ExecutionReadiness.OFFLINE -> ExecutionRunBlockReason.OFFLINE
        ExecutionReadiness.AUTHORIZATION_REQUIRED -> ExecutionRunBlockReason.AUTHORIZATION_REQUIRED
        ExecutionReadiness.UNKNOWN -> ExecutionRunBlockReason.UNKNOWN
        ExecutionReadiness.BROWSER_ONLY -> ExecutionRunBlockReason.BROWSER_ONLY
        ExecutionReadiness.MISSING -> ExecutionRunBlockReason.MISSING
    }
}
