package io.zer0.muse.data.plugin

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class MikaCapabilityPackageTest {

    @Test
    fun capabilityPackageIsRecognizedButRejectedUntilShellRuntimeExists() {
        val bytes = ByteArrayOutputStream().also { buffer ->
            ZipOutputStream(buffer).use { zip ->
                val manifest = """
                    {
                      "schema": 1,
                      "id": "org.example.muse.offlineecho",
                      "kind": "capability",
                      "name": "离线参数回显",
                      "version": "1.0.0",
                      "permissions": ["run-scripts"],
                      "tools": [{"name": "echo_text", "script": "scripts/echo.sh", "timeoutSec": 5}]
                    }
                """.trimIndent()
                zip.putNextEntry(ZipEntry("manifest.json"))
                zip.write(manifest.toByteArray())
                zip.closeEntry()
                zip.putNextEntry(ZipEntry("scripts/echo.sh"))
                zip.write("#!/bin/sh\necho hello\n".toByteArray())
                zip.closeEntry()
            }
        }.toByteArray()

        val result = PluginPackageLoader.loadFromZip(bytes, allowToolPkg = true)

        assertTrue(result is PluginPackageLoader.Result.Err)
        val reason = (result as PluginPackageLoader.Result.Err).reason
        assertTrue(reason.contains("Mika"))
        assertTrue(reason.contains("技能导入"))
    }
}
