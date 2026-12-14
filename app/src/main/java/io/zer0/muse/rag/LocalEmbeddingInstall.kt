package io.zer0.muse.rag

import io.zer0.common.Hashing
import io.zer0.common.Logger
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.InputStream
import java.util.UUID

internal data class LocalEmbeddingInstall(val path: String, val digest: String)

internal suspend fun installLocalEmbedding(
    directory: File,
    files: List<Pair<String, () -> InputStream>>,
    verify: suspend (File) -> Unit = { file ->
        val provider = OnnxEmbeddingProvider(file.absolutePath)
        try {
            val vector = try {
                provider.embed("ping")
            } catch (error: LinkageError) {
                throw IllegalStateException("Local inference unavailable", error)
            }
            check(vector.isNotEmpty() && vector.all { it.isFinite() } && vector.any { it != 0f })
        } finally {
            provider.close()
        }
    },
): LocalEmbeddingInstall {
    require(files.size == 2)
    val model = files.single { it.first.endsWith(".onnx", ignoreCase = true) }
    val stem = model.first.dropLast(".onnx".length)
    val vocab = files.single {
        it.first.equals("vocab.txt", true) || it.first.equals("$stem.vocab.txt", true)
    }
    val staging = File(directory, ".${UUID.randomUUID()}.part")
    check(staging.mkdirs())
    try {
        suspend fun copy(name: String, open: () -> InputStream): File {
            val target = File(staging, name)
            open().use { input ->
                target.outputStream().use { output ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        output.write(buffer, 0, count)
                    }
                }
            }
            check(target.length() > 0)
            return target
        }
        val modelFile = copy("embedding.onnx", model.second)
        val vocabFile = copy("vocab.txt", vocab.second)
        verify(modelFile)
        val digest = Hashing.sha256Hex(Hashing.sha256Hex(modelFile) + Hashing.sha256Hex(vocabFile))
        val published = File(directory, digest)
        currentCoroutineContext().ensureActive()
        if (!staging.renameTo(published)) {
            check(Hashing.sha256Hex(File(published, modelFile.name)) == Hashing.sha256Hex(modelFile))
            check(Hashing.sha256Hex(File(published, vocabFile.name)) == Hashing.sha256Hex(vocabFile))
        }
        return LocalEmbeddingInstall(File(published, modelFile.name).absolutePath, digest)
    } finally {
        if (staging.exists() && !staging.deleteRecursively()) {
            Logger.w("LocalEmbedding", "Could not release incomplete model files")
        }
    }
}
