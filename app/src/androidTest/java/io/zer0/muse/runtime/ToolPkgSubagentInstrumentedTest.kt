package io.zer0.muse.runtime

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.zer0.ai.core.ChatStreamEvent
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.muse.data.plugin.ToolPkgEvents
import io.zer0.muse.data.plugin.ToolPkgFeatures
import io.zer0.muse.data.plugin.ToolPkgHost
import io.zer0.muse.data.plugin.ToolPkgSubagentLease
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(AndroidJUnit4::class)
class ToolPkgSubagentInstrumentedTest {
    @Test fun signedHookCannotReadModelSettingsWithoutAnOwningGeneration() = runBlocking(Dispatchers.IO) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("toolPkgFixtures") == "yes")
        val app = ApplicationProvider.getApplicationContext<Context>()
        MuseRuntime.ensureData(app).getOrThrow()
        val host = requireNotNull(ToolPkgHost.current())
        val manager = host.manager
        val id = "test.subagent." + UUID.randomUUID()
        val file = File.createTempFile("signed-subtask-", ".toolpkg", app.cacheDir)
        try {
            ZipOutputStream(file.outputStream()).use { archive ->
                val parts = mapOf(
                    "manifest.json" to """{"toolpkg_id":"$id","version":"1.0.0","api_version":"1.0.0","main":"main.js"}""",
                    "main.js" to """
                    exports.process = async ({eventPayload:p}) => {
                        if (p.probeOnly) return p.messageContent === "subtask scope fixture";
                        const service=Java.com.ai.assistance.operit.api.chat.EnhancedAIService.getInstance(Java.getApplicationContext());
                        try {
                          await service.callSuspend("getModelConfigForFunction","CHAT",null,null);
                          return {matched:true,text:"UNEXPECTED"};
                        } catch(e) {
                          return {matched:true,text:String(e.message).includes("live source chat") ? "source-denied" : "unexpected error"};
                        }
                    };
                    exports.registerToolPkg = () => ToolPkg.registerMessageProcessingPlugin({id:"noOrigin",function:exports.process});
                    """.trimIndent(),
                )
                for ((name, text) in parts) {
                    archive.putNextEntry(ZipEntry(name))
                    archive.write(text.encodeToByteArray())
                    archive.closeEntry()
                }
            }
            val review = manager.reviewFromFile(file, allowToolPkg = true).getOrThrow()
            val draft = manager.installDraftFromFile(file, review.preview, allowToolPkg = true).getOrThrow()
            try {
                assertEquals(null, manager.loadVerifiedPlugin(draft.id))
                val plugin = manager.signAndEnableDraft(draft.id).getOrThrow()
                assertTrue(plugin.installationConfirmed)
                for (capability in listOf(ToolPkgFeatures.INPUT, ToolPkgFeatures.SESSION, "host.model.call")) {
                    host.ledger.grant(plugin.id, capability, true, plugin.capabilities)
                }
                val history = listOf(UIMessage(role = MessageRole.USER, content = "subtask scope fixture"))
                val result = requireNotNull(ToolPkgEvents.messageProcessing(history, "fixture-chat", null, 512)).toList()
                assertEquals(listOf("source-denied"), result.filterIsInstance<ChatStreamEvent.ContentDelta>().map { it.delta })
                assertEquals(ChatStreamEvent.Done("stop"), result.last())
            } finally {
                manager.uninstall(draft.id).getOrThrow()
            }
        } finally {
            file.delete()
        }
    }

    @Test fun revokingAChildCancelsTheUnderlyingOperationBeforePublishingAResult() = runBlocking(Dispatchers.IO) {
        val current = AtomicBoolean(true)
        val started = CompletableDeferred<Unit>()
        val stopped = CompletableDeferred<Unit>()
        val lease = ToolPkgSubagentLease(3000, isCurrent = current::get)
        val child = launch {
            lease.supervise {
                try {
                    started.complete(Unit)
                    awaitCancellation()
                } finally {
                    stopped.complete(Unit)
                }
            }
        }
        withTimeout(2000) {
            started.await()
            current.set(false)
            stopped.await()
            child.join()
            assertTrue(child.isCancelled)
        }
    }
}
