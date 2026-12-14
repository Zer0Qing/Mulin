package io.zer0.muse.data.agentbot

import android.content.ContentResolver
import android.net.Uri
import android.os.CancellationSignal
import android.os.OperationCanceledException
import io.zer0.common.Logger
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.util.concurrent.atomic.AtomicReference

/** The URI is resolved from the current native picker selection and is never used as a delivery identifier. */
internal class BotLiveDeliveryPickedFile(
    private val resolver: ContentResolver,
    private val uri: Uri,
) : BotLiveDeliveryTransfer {
    private val signal = CancellationSignal()
    private val active = AtomicReference<InputStream?>()

    override fun open(): BotLiveDeliveryBody {
        if (uri.scheme != ContentResolver.SCHEME_CONTENT) {
            rejectBotLiveDelivery(BotLiveDeliveryFailure.SOURCE_REJECTED)
        }
        val descriptor = try {
            resolver.openAssetFileDescriptor(uri, "r", signal)
        } catch (_: OperationCanceledException) {
            throw InterruptedIOException()
        } ?: rejectBotLiveDelivery(BotLiveDeliveryFailure.SOURCE_UNAVAILABLE)
        val length = descriptor.length.takeIf { it >= 0L }
        val stream = try {
            descriptor.createInputStream()
        } catch (failure: IOException) {
            descriptor.close()
            throw failure
        }
        active.set(stream)
        if (signal.isCanceled) {
            closeStream()
            throw InterruptedIOException()
        }
        return BotLiveDeliveryBody(stream, length)
    }

    override fun cancel() {
        try {
            signal.cancel()
        } finally {
            closeStream()
        }
    }

    private fun closeStream() {
        try {
            active.getAndSet(null)?.close()
        } catch (_: IOException) {
            Logger.w("BotLiveDelivery", "Could not close the selected file stream during cancellation")
        }
    }
}
