package io.zer0.muse.data.plugin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * 插件能力总线（P0-1）的契约测试。
 *
 * 核心要守住的不是"映射对不对"，而是三条语义：
 *  1. 默认拒绝 —— 没声明/没授权就是调不到；
 *  2. 撤销立即生效 —— 不缓存在"注册工具列表"那一刻；
 *  3. 升级扩权不自动放行 —— 否则账本就白做了。
 */
class PluginCapabilityGatewayTest {

    private fun newFile(): File = Files.createTempDirectory("plugin-perms").resolve("permissions.json").toFile()

    private fun gateway(file: File = newFile()) = PluginCapabilityGateway(file) { 1_000L }

    @Test
    fun ordinaryHookClaimsOnceOnlyAfterCheckingTheVerifiedDeclaration() {
        val ledger = gateway()
        val capability = PluginCapabilityGateway.HOOK_SYSTEM_PROMPT
        val declared = listOf(capability)
        ledger.grant("hook", capability, true, declared, PluginPermissionTier.ONCE)
        assertTrue(ledger.hasHookAuthorization("hook", capability))
        assertNull(ledger.claimHookAuthorization("hook", emptyList(), capability))
        val claim = checkNotNull(ledger.claimHookAuthorization("hook", declared, capability))
        assertNull(ledger.claimHookAuthorization("hook", declared, capability))
        assertTrue(claim())

        ledger.grant("unrelated", capability, true, declared)
        assertTrue(claim())
        ledger.grant("hook", capability, false, declared)
        ledger.grant("hook", capability, true, declared, PluginPermissionTier.ONCE)
        assertFalse(claim())
        assertTrue(checkNotNull(ledger.claimHookAuthorization("hook", declared, capability))())
    }

    @Test
    fun ordinaryHookClaimDoesNotSurviveRevocationOrReapproval() {
        val ledger = gateway()
        val capability = PluginCapabilityGateway.HOOK_TOOL_CALL_BEFORE
        val declared = listOf(capability, "resource.read")
        ledger.grant("hook", capability, true, declared)
        val claim = checkNotNull(ledger.claimHookAuthorization("hook", declared, capability))
        ledger.grant("hook", "resource.read", true, declared)
        assertTrue(claim())
        ledger.approveDeclaration("hook", listOf("resource.read"))
        ledger.approveDeclaration("hook", declared)
        assertFalse(claim())

        val replacement = checkNotNull(ledger.claimHookAuthorization("hook", declared, capability))
        ledger.revokeAll("hook")
        assertFalse(replacement())
    }

    @Test
    fun concurrentOrdinaryHooksCanOnlyClaimOneTemporaryGrant() {
        val ledger = gateway()
        val capability = PluginCapabilityGateway.EVENT_ON_MESSAGE
        val declared = listOf(capability)
        ledger.grant("hook", capability, true, declared, PluginPermissionTier.ONCE)
        val start = CountDownLatch(1)
        val threads = Executors.newFixedThreadPool(2)
        try {
            val claims = List(2) {
                threads.submit<Boolean> {
                    check(start.await(5, TimeUnit.SECONDS))
                    ledger.claimHookAuthorization("hook", declared, capability) != null
                }
            }
            start.countDown()
            assertEquals(1, claims.count { it.get(5, TimeUnit.SECONDS) })
        } finally {
            threads.shutdownNow()
        }
    }

    @Test
    fun estimateCanReadSessionGrantsWithoutSeedingOrConsumingOnce() {
        val file = newFile()
        val ledger = gateway(file)
        val names = listOf(ToolPkgFeatures.PROMPT, ToolPkgFeatures.SESSION)
        assertTrue(ledger.estimateCapabilities("estimate", names).isEmpty())
        assertFalse(file.exists())
        names.forEach { ledger.grant("estimate", it, false, names) }
        ledger.grant("estimate", ToolPkgFeatures.PROMPT, true, names, PluginPermissionTier.ONCE)
        ledger.grant("estimate", ToolPkgFeatures.SESSION, true, names, PluginPermissionTier.SESSION)
        repeat(2) {
            assertEquals(setOf(ToolPkgFeatures.SESSION), ledger.estimateCapabilities("estimate", names))
        }
        assertTrue(ledger.claimToolPkg("estimate", names, setOf(ToolPkgFeatures.PROMPT)))
        assertFalse(ledger.claimToolPkg("estimate", names, setOf(ToolPkgFeatures.PROMPT)))
    }

    @Test
    fun concurrentEstimatesCannotConsumeOrDuplicateAnExclusiveClaim() {
        val ledger = gateway()
        val id = "toolpkg-concurrent"
        val names = listOf(ToolPkgFeatures.PROMPT, ToolPkgFeatures.SESSION)
        ledger.seedFromDeclaration(id, names)
        ledger.grant(id, ToolPkgFeatures.PROMPT, true, names, PluginPermissionTier.ONCE)
        ledger.grant(id, ToolPkgFeatures.SESSION, true, names, PluginPermissionTier.SESSION)
        val start = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(4)
        try {
            val claims = List(4) {
                pool.submit<Boolean> {
                    check(start.await(5, TimeUnit.SECONDS))
                    assertEquals(setOf(ToolPkgFeatures.SESSION), ledger.estimateCapabilities(id, names))
                    assertFalse(ledger.claimToolPkg(id, names, setOf(ToolPkgFeatures.PROMPT, "network")))
                    ledger.claimToolPkg(id, names, names.toSet())
                }
            }
            start.countDown()
            assertEquals(1, claims.count { it.get(5, TimeUnit.SECONDS) })
            assertEquals(setOf(ToolPkgFeatures.SESSION), ledger.estimateCapabilities(id, names))
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun memoryGrantPersistsPackageIdentityAndDistinguishesSameClockDecisions() {
        val file = newFile()
        val gateway = gateway(file)
        val pluginId = "toolpkg-fixture"
        val capability = ToolPkgMemoryPolicy.READ
        val identity = "a".repeat(64)
        val declared = listOf(capability)
        gateway.approveDeclaration(pluginId, declared)
        assertFalse(gateway.isApproved(pluginId, capability))

        gateway.grantToolPkgMemory(pluginId, capability, true, declared, identity)
        val first = requireNotNull(gateway(file).permissionView(pluginId).grants[capability])
        assertTrue(ToolPkgMemoryPolicy.isExplicit(first, identity))
        assertFalse(ToolPkgMemoryPolicy.isExplicit(first, "b".repeat(64)))
        val originalGeneration = gateway.permissions.value
        gateway.grantToolPkgMemory(pluginId, capability, false, declared, identity)
        gateway.grantToolPkgMemory(pluginId, capability, true, declared, identity)
        val restored = requireNotNull(gateway(file).permissionView(pluginId).grants[capability])

        assertEquals(first.decidedAt, restored.decidedAt)
        assertTrue(first.decisionId.isNotEmpty() && first.decisionId != restored.decisionId)
        assertEquals(originalGeneration + 2, gateway.permissions.value)
        assertTrue(ToolPkgMemoryPolicy.isExplicit(restored, identity))
    }

    @Test
    fun pythonDecisionsAreIndependentOfOrdinaryApprovals() {
        val file = newFile()
        val gw = gateway(file)
        val python = PluginCapabilityGateway.RUNTIME_PYTHON
        gw.approveDeclaration("p", listOf(python, "network"))
        assertFalse(gw.isApproved("p", python))
        assertFalse(python in gw.addedCapabilities("p", listOf(python)))
        for (allow in listOf(true, false)) {
            gw.grant("p", python, allow, listOf("network"))
            gw.approveDeclaration("p", listOf("notify"))
            assertEquals(allow, gateway(file).isApproved("p", python))
            gw.approveDeclaration("p", listOf("notify", python))
            assertEquals(allow, gateway(file).permissionView("p").grants[python]?.allowed)
        }
    }

    @Test
    fun legacyAliasAndCanonicalDenialDoNotCompete() {
        val file = newFile()
        val names = listOf("storage.read", "resource.read")
        val record = PluginPermissionRecord(
            declaredCapabilities = names,
            grants = mapOf(
                "storage.read" to PluginCapabilityGrant(true),
                "resource.read" to PluginCapabilityGrant(false),
                "runtime.python" to PluginCapabilityGrant(true, PluginCapabilityGrant.DECIDED_BY_INSTALL_AUTO),
            ),
        )
        PluginPermissionStore.toFile(file, PluginPermissionStore(plugins = mapOf("p" to record)))
        val gw = gateway(file)
        assertFalse("fs_read" in gw.allowedActions("p", names))
        assertFalse(gw.isApproved("p", "runtime.python"))
        gw.grant("p", "storage.read", true, names)
        assertTrue("fs_read" in gateway(file).allowedActions("p", names))
        gw.grant("p", "resource.read", false, names)
        assertFalse("fs_read" in gateway(file).allowedActions("p", names))
        assertEquals(setOf("resource.read"), gw.permissionView("p").grants.keys)
    }

    @Test
    fun failedRevokeDoesNotPublishOrClearSession() {
        val file = newFile()
        val gw = gateway(file)
        val names = listOf("network")
        gw.seedFromDeclaration("p", names)
        val original = file.readBytes()
        assertTrue(file.delete() && file.mkdir())
        val blocker = File(file, "block").apply { writeText("block") }
        assertTrue(runCatching { gw.grant("p", "network", false, names) }.isFailure)
        assertTrue(gw.isApproved("p", "network"))
        assertTrue(blocker.delete() && file.delete())
        file.writeBytes(original)
        assertTrue(gateway(file).isApproved("p", "network"))
        gw.grant("p", "network", false, names)
        assertFalse(gateway(file).isApproved("p", "network"))
    }

    @Test
    fun corruptedLedgerCannotReseedOrBeOverwritten() {
        val file = newFile().apply { writeText("{bad") }
        val gw = gateway(file)
        assertFalse("http_get" in gw.allowedActions("p", listOf("network")))
        assertTrue(runCatching { gw.approveDeclaration("p", listOf("network")) }.isFailure)
        assertEquals("{bad", file.readText())
    }

    @Test
    fun `first sight grants exactly what the manifest declares`() {
        val gw = gateway()
        val declared = listOf("network", "resource.read")

        val actions = gw.allowedActions("p1", declared)

        assertTrue("声明 network 应给出 http_get", actions.contains("http_get"))
        assertTrue("声明 resource.read 应给出 fs_read", actions.contains("fs_read"))
        assertFalse("未声明 resource.write 不能有 fs_write，实际: $actions", actions.contains("fs_write"))
        assertTrue("echo 属通路自检，始终可用", actions.contains("echo"))
    }

    @Test
    fun `undeclared capability is denied with an actionable reason`() {
        val gw = gateway()
        val declared = listOf("network")

        val decision = gw.check("p1", declared, "fs_write") as PluginCapabilityGateway.Decision.Deny

        assertEquals("应指回缺失的能力名", "resource.write", decision.capability)
        assertTrue("应说明是清单没声明，实际: ${decision.reason}", decision.reason.contains("未声明"))
    }

    @Test
    fun `revoking a capability takes effect on the very next call`() {
        val gw = gateway()
        val declared = listOf("network")
        assertTrue(gw.check("p1", declared, "http_get") == PluginCapabilityGateway.Decision.Allow)

        gw.grant("p1", capability = "network", allowed = false, declared = declared)

        assertTrue(
            "撤销后下次调用必须被拒",
            gw.check("p1", declared, "http_get") is PluginCapabilityGateway.Decision.Deny,
        )
    }

    @Test
    fun `once tier allows exactly one call`() {
        val file = newFile()
        val gw = gateway(file)
        val declared = listOf("network")
        gw.grant("p1", capability = "network", allowed = false, declared = declared)

        gw.grant("p1", capability = "network", allowed = true, declared = declared, tier = PluginPermissionTier.ONCE)

        assertTrue(gw.check("p1", declared, "http_get") == PluginCapabilityGateway.Decision.Allow)
        assertTrue(
            "ONCE 应该只放行一次",
            gw.check("p1", declared, "http_get") is PluginCapabilityGateway.Decision.Deny,
        )
    }

    @Test
    fun `session tier survives calls within the process but not across restarts`() {
        val file = newFile()
        val gw = gateway(file)
        val declared = listOf("network")
        gw.grant("p1", capability = "network", allowed = false, declared = declared)
        gw.grant("p1", capability = "network", allowed = true, declared = declared, tier = PluginPermissionTier.SESSION)

        assertTrue(gw.check("p1", declared, "http_get") == PluginCapabilityGateway.Decision.Allow)
        assertTrue(gw.check("p1", declared, "http_get") == PluginCapabilityGateway.Decision.Allow)

        // 新实例 = 进程重启：会话档不得复活
        val restarted = gateway(file)
        assertTrue(
            "SESSION 档不应落盘",
            restarted.check("p1", declared, "http_get") is PluginCapabilityGateway.Decision.Deny,
        )
    }

    @Test
    fun `added capability after upgrade is not auto granted and asks for review`() {
        val gw = gateway()
        gw.approveDeclaration("p1", listOf("network"))

        val upgraded = listOf("network", "resource.write")

        assertTrue("新增能力应触发重审", gw.addedCapabilities("p1", upgraded).isNotEmpty())
        assertEquals(setOf("resource.write"), gw.addedCapabilities("p1", upgraded))
        assertTrue(
            "新增能力在批准前不可用",
            gw.check("p1", upgraded, "fs_write") is PluginCapabilityGateway.Decision.Deny,
        )

        gw.approveDeclaration("p1", upgraded)
        assertTrue("批准后不再需要重审", gw.addedCapabilities("p1", upgraded).isEmpty())
        assertTrue(gw.check("p1", upgraded, "fs_write") == PluginCapabilityGateway.Decision.Allow)
    }

    @Test
    fun `shrinking the declaration never asks for review`() {
        val gw = gateway()
        gw.approveDeclaration("p1", listOf("network", "resource.read"))

        assertTrue(gw.addedCapabilities("p1", listOf("network")).isEmpty())
        assertTrue("缩权后多余能力不该还能用", gw.allowedActions("p1", listOf("network")).intersect(setOf("fs_read")).isEmpty())
    }

    @Test
    fun `always grants survive a process restart`() {
        val file = newFile()
        gateway(file).approveDeclaration("p1", listOf("network"))

        val restarted = gateway(file)

        assertTrue(restarted.check("p1", listOf("network"), "http_post") == PluginCapabilityGateway.Decision.Allow)
    }

    @Test
    fun `revoking everything clears the plugin record`() {
        val file = newFile()
        val gw = gateway(file)
        gw.approveDeclaration("p1", listOf("network"))

        gw.revokeAll("p1")

        assertTrue("账本记录应被清空", gw.permissionView("p1").declaredCapabilities.isEmpty())
        // 重装（同一 id 再次出现）会按新声明重新播种 —— 与"安装即授权"语义一致，
        // 撤销历史不复活，因此这里期望重新可用。
        assertTrue(gw.check("p1", listOf("network"), "http_get") == PluginCapabilityGateway.Decision.Allow)
    }

    @Test
    fun `declaration hash ignores order and duplicates`() {
        val a = PluginCapabilityGateway.declarationHash(listOf("network", "resource.read", "network"))
        val b = PluginCapabilityGateway.declarationHash(listOf("resource.read", "network"))

        assertEquals(a, b)
    }

    @Test
    fun `unknown bridge action is denied rather than silently allowed`() {
        val gw = gateway()

        val decision = gw.check("p1", listOf("network"), "rm_rf_root")

        assertTrue("未登记的动作必须 fail-closed", decision is PluginCapabilityGateway.Decision.Deny)
    }

    @Test
    fun `audit log records denials for the permission page`() {
        val gw = gateway()

        gw.check("p1", listOf("network"), "fs_write")

        val audit = gw.recentAudit()
        assertTrue("应有拒绝记录", audit.any { !it.allowed && it.capability == "resource.write" })
    }

    @Test
    fun `ledger-only path stays locked until something is seeded`() {
        // Hook 与启动激活拿不到"已重验的 manifest"，只查账：没播种过就必须只剩 echo。
        val gw = gateway()

        assertEquals(setOf("echo"), gw.approvedActions("never-seen"))
        assertFalse(gw.isApproved("never-seen", "network"))
    }

    @Test
    fun `seeding from a verified manifest unlocks the ledger path`() {
        val gw = gateway()
        gw.seedFromDeclaration("p1", listOf("network"))

        assertTrue(gw.isApproved("p1", "network"))
        assertTrue(gw.approvedActions("p1").contains("http_post"))
    }

    @Test
    fun `seeding an existing record never grants the new capability`() {
        val gw = gateway()
        gw.seedFromDeclaration("p1", listOf("network"))

        val upgraded = listOf("network", "resource.write")
        gw.seedFromDeclaration("p1", upgraded)

        assertTrue("播种不得自动放行新增能力", gw.addedCapabilities("p1", upgraded) == setOf("resource.write"))
        assertFalse(gw.isApproved("p1", "resource.write"))
    }

    @Test
    fun `storage write alias grants the same file actions as resource write`() {
        // 仓库里两套拼写并存（内置清单与 sign.py 用 resource.*，文档与 author_plugin 用 storage.*）；
        // 只认一套会让真实存在的包被新闸门静默挡死。
        val gw = gateway()

        assertTrue(gw.allowedActions("p1", listOf("storage.write")).contains("fs_delete"))
        assertTrue(gw.allowedActions("p2", listOf("storage.read")).contains("fs_list"))
        assertEquals(
            gw.allowedActions("pA", listOf("resource.write")),
            gw.allowedActions("pB", listOf("storage.write")),
        )
    }

    @Test
    fun `non capability declaration grants no bridge action at all`() {
        val gw = gateway()

        val actions = gw.allowedActions("p1", listOf("ui", "ui.skin"))

        assertEquals("UI 类能力不该带来任何文件/网络动作", setOf("echo"), actions)
    }

    @Test
    fun `python runtime is off by default`() {
        val gw = gateway()
        gw.seedFromDeclaration("p1", listOf("network"))

        assertFalse(gw.isApproved("p1", PluginCapabilityGateway.RUNTIME_PYTHON))
    }

    @Test
    fun `a manifest declaring runtime python never self grants it`() {
        // 这是本档存在的理由：如果清单能自我声明，Python 后门就只是换了个写法。
        val gw = gateway()
        gw.seedFromDeclaration("p1", listOf("network", PluginCapabilityGateway.RUNTIME_PYTHON))

        assertFalse(
            "清单声明不得等于授权",
            gw.isApproved("p1", PluginCapabilityGateway.RUNTIME_PYTHON),
        )
        assertFalse(gw.grantedCapabilities("p1", listOf("network", "runtime.python")).contains("runtime.python"))
    }

    @Test
    fun `only an explicit user grant turns python on`() {
        val gw = gateway()
        gw.seedFromDeclaration("p1", listOf("network"))

        gw.grant("p1", PluginCapabilityGateway.RUNTIME_PYTHON, allowed = true, declared = listOf("network"))

        assertTrue(gw.isApproved("p1", PluginCapabilityGateway.RUNTIME_PYTHON))
        val view = gw.permissionView("p1")
        assertEquals(
            PluginCapabilityGrant.DECIDED_BY_USER,
            view.grants[PluginCapabilityGateway.RUNTIME_PYTHON]?.decidedBy,
        )
        assertFalse("Python 不该混进可声明能力集合", view.declaredCapabilities.contains("runtime.python"))
    }

    @Test
    fun `python cannot be allowed merely for the session`() {
        // 会话档是给普通能力用的"临时放行"；Python 等于整台应用的数据目录，不允许临时。
        val gw = gateway()
        gw.seedFromDeclaration("p1", listOf("network"))

        gw.grant(
            pluginId = "p1",
            capability = PluginCapabilityGateway.RUNTIME_PYTHON,
            allowed = true,
            declared = listOf("network"),
            tier = PluginPermissionTier.SESSION,
        )

        assertFalse(gw.isApproved("p1", PluginCapabilityGateway.RUNTIME_PYTHON))
    }

    @Test
    fun `storage capability grants exactly the kv actions`() {
        val gw = gateway()

        val actions = gw.allowedActions("p1", listOf("storage"))

        assertEquals(setOf("storage_get", "storage_set", "storage_delete", "storage_list", "toolpkg_storage"), actions - setOf("echo"))
        assertFalse("storage 不该顺带给出 fs_write", actions.contains("fs_write"))
    }

    @org.junit.Test
    fun updateKeepsExistingDecisionsAndDropsStaleGrantsForReintroducedCapabilities() {
        val file = java.nio.file.Files.createTempDirectory("plugin-update-grants").resolve("permissions.json").toFile()
        val gateway = PluginCapabilityGateway(file)
        val id = "update-fixture"
        val before = listOf("storage", "resource.read")
        val incoming = before + "network"
        gateway.grant(id, "network", true, incoming)
        gateway.grant(id, "storage", true, before)
        gateway.grant(id, "resource.read", false, before)
        gateway.prepareUpdatePermissions(id, before, incoming)
        org.junit.Assert.assertEquals(setOf("storage"), gateway.grantedCapabilities(id, incoming))
        org.junit.Assert.assertEquals(listOf("network"), gateway.addedCapabilities(id, incoming).sorted())
        val restored = PluginCapabilityGateway(file)
        org.junit.Assert.assertEquals(setOf("storage"), restored.grantedCapabilities(id, incoming))
    }
}
