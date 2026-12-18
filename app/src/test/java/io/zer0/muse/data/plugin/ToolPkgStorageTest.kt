package io.zer0.muse.data.plugin

import io.zer0.common.AppJson
import io.zer0.muse.tools.script.SkillBridge
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ToolPkgStorageTest {
    @get:Rule val root = TemporaryFolder()

    @Test fun clearOnlyEmptiesThePackageAndSignerStore() {
        val firstId = "toolpkg-" + "1".repeat(16)
        val secondId = "toolpkg-" + "2".repeat(16)
        val signer = "a".repeat(64)
        val first = ToolPkgStorage.fileFor(root.root, firstId, signer)
        val second = ToolPkgStorage.fileFor(root.root, secondId, signer)
        val otherSigner = ToolPkgStorage.fileFor(root.root, firstId, "b".repeat(64))
        val legacy = File(root.root, "workspace/plugins/$firstId/.muse-kv.json")
        check(requireNotNull(legacy.parentFile).mkdirs())
        legacy.writeText("{\"legacy\":{\"value\":\"preserved\"}}")
        val unrelated = File(root.root, "workspace/plugins/$firstId/toolpkg/config/preserved")
        check(requireNotNull(unrelated.parentFile).mkdirs())
        unrelated.writeText("fixture")
        for (store in listOf(first, second, otherSigner)) {
            call(store, "set", "one", "saved")
            call(store, "set", "two", "saved")
        }
        val reopened = ToolPkgStorage.fileFor(root.root, firstId, signer)
        assertEquals(2, call(reopened, "length").int("length"))
        assertEquals("saved", call(reopened, "get", "one").string("value"))
        repeat(2) { call(reopened, "clear") }
        assertEquals(0, call(first, "length").int("length"))
        assertFalse(call(first, "get", "one").bool("found"))
        assertEquals("saved", call(second, "get", "one").string("value"))
        assertEquals("saved", call(otherSigner, "get", "two").string("value"))
        assertEquals("{\"legacy\":{\"value\":\"preserved\"}}", legacy.readText())
        assertEquals("fixture", unrelated.readText())

        ToolPkgStorage.removePackage(root.root, firstId)
        assertFalse(first.exists())
        assertFalse(otherSigner.exists())
        assertEquals("saved", call(second, "get", "one").string("value"))
        assertThrows(IllegalArgumentException::class.java) { ToolPkgStorage.fileFor(root.root, firstId, "") }
        assertThrows(IllegalArgumentException::class.java) { ToolPkgStorage.fileFor(root.root, "../$firstId", signer) }
    }

    private fun call(store: File, op: String, key: String? = null, value: String? = null): JsonObject {
        val params = buildJsonObject {
            if (key != null) put("key", key)
            if (value != null) put("value", value)
        }
        val result = SkillBridge.toolPkgStorage(store, op, params)
        check(result is SkillBridge.HandleResult.Output) { result.toString() }
        return AppJson.parseToJsonElement(result.json).jsonObject
    }
}
