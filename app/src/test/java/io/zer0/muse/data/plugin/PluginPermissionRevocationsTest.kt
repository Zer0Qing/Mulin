package io.zer0.muse.data.plugin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** H56：单站点撤权与过期敏感授权不随旧记录恢复。 */
class PluginPermissionRevocationsTest {

    private val now = System.currentTimeMillis()

    private fun record(grants: Map<String, PluginCapabilityGrant>) = PluginPermissionRecord(
        declaredCapabilities = grants.keys.toList(),
        declarationHash = "h",
        grants = grants,
    )

    @Test
    fun `expired sensitive grant is cleared when restoring a saved ledger`() {
        val expired = PluginCapabilityGrant(allowed = true, expiresAt = now - 1L)
        val active = PluginCapabilityGrant(allowed = true, expiresAt = now + 60_000L)
        val saved = PluginPermissionStore(
            plugins = mapOf(
                "p1" to record(mapOf("network.http" to expired, "storage.read" to active)),
            ),
        )
        val file = File(
            File(System.getProperty("java.io.tmpdir"), "plugin-perm-test-${System.nanoTime()}").apply { mkdirs() },
            "plugin_permissions.json",
        )
        PluginPermissionStore.toFile(file, saved)

        val loaded = PluginPermissionStore.fromFile(file)

        val grants = loaded.plugins.getValue("p1").grants
        assertFalse("过期的网络授权不能恢复", grants.getValue("network.http").allowed)
        assertTrue(PluginPermissionRevocations.isGrantActive(grants.getValue("storage.read"), now))
    }

    @Test
    fun `revoking one site keeps other sites and capabilities`() {
        val store = PluginPermissionStore(
            plugins = mapOf(
                "p1" to record(
                    mapOf(
                        "network.http" to PluginCapabilityGrant(allowed = true, packageIdentity = "a.example.com"),
                        "storage.read" to PluginCapabilityGrant(allowed = true, packageIdentity = "b.example.com"),
                    ),
                ),
            ),
        )

        val updated = PluginPermissionRevocations.revokeSite(store, "p1", "A.Example.com", now)

        val grants = updated.plugins.getValue("p1").grants
        assertFalse(grants.getValue("network.http").allowed)
        assertEquals(now, grants.getValue("network.http").revokedAt)
        assertTrue("其它站点的授权保留", grants.getValue("storage.read").allowed)
        assertEquals(setOf("a.example.com"), PluginPermissionRevocations.revokedSites(updated))
    }

    @Test
    fun `unknown plugin or blank site leaves ledger untouched`() {
        val store = PluginPermissionStore(plugins = mapOf("p1" to record(emptyMap())))
        assertEquals(store, PluginPermissionRevocations.revokeSite(store, "missing", "a.example.com", now))
        assertEquals(store, PluginPermissionRevocations.revokeSite(store, "p1", "   ", now))
    }
}
