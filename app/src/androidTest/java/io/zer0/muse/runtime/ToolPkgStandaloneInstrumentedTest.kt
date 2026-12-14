package io.zer0.muse.runtime

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.muse.data.plugin.PluginPackageLoader
import io.zer0.muse.tools.script.NodePluginEngine
import io.zer0.muse.tools.script.SkillEngineResult
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(AndroidJUnit4::class)
class ToolPkgStandaloneInstrumentedTest {
    @Test
    fun convertedToolReceivesTypedArgumentsAndCompletesAsynchronously() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        MuseRuntime.ensureData(context).getOrThrow()
        val loaded = PluginPackageLoader.loadFromZip(toolZip(), allowToolPkg = true)
        check(loaded is PluginPackageLoader.Result.Ok)
        val plugin = loaded.package_
        val entry = plugin.manifest.tools.single().functionName
        val engine = NodePluginEngine(context)
        val success = engine.callPluginFunction(
            entryCode = plugin.entryCode,
            functionName = entry,
            argsJson = """[{"scale":" 2.5 ","count":"-4","active":" TRUE ","words":"[1,2]","settings":{"note":"ready"}}]""",
            scopeKey = plugin.manifest.id,
        )
        assertEquals(
            """[-10,true,[1,2],"ready",false]""",
            (success as? SkillEngineResult.Success)?.valueJson,
        )
        val invalid = engine.callPluginFunction(
            entryCode = plugin.entryCode,
            functionName = entry,
            argsJson = """[{"scale":2.5,"count":"9223372036854775808","active":true,"words":[1,2],"settings":{"note":"ready"}}]""",
            scopeKey = plugin.manifest.id,
        )
        assertTrue(invalid is SkillEngineResult.Error && invalid.message.contains("count"))
    }

    private fun toolZip(): ByteArray = ByteArrayOutputStream().also { buffer ->
        val manifest = """
            {"schema_version":1,"toolpkg_id":"org.example.math","version":"3.0.0",
             "api_version":"1.1.0","subpackages":[{"id":"math","entry":"math.js"}]}
        """.trimIndent()
        val script = """
            /* METADATA
            {"tools":[{"name":"calculate","parameters":[
               {"name":"scale","type":"number"},
               {"name":"count","type":"integer"},
               {"name":"active","type":"boolean"},
               {"name":"words","type":"array"},
               {"name":"settings","type":"object"},
               {"name":"label","type":"string","required":false}
            ]}]}
            */
            exports.calculate = async ({scale, count, active, words, settings, label}) => {
                await Promise.resolve();
                complete([scale * count, active, words, settings.note, label !== undefined]);
            };
        """.trimIndent()
        ZipOutputStream(buffer).use { zip ->
            for ((name, content) in mapOf("manifest.json" to manifest, "math.js" to script)) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(content.toByteArray())
                zip.closeEntry()
            }
        }
    }.toByteArray()
}
