package io.zer0.muse.data.plugin

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.io.File
import java.nio.file.Files
import java.util.Base64
import kotlin.coroutines.coroutineContext

internal object ToolPkgFileTransfers {
    fun pathsForUpload(args: JsonObject): List<String> = uploadFiles(args).map { requireNotNull(it.string("file_path")) }

    fun uploadTarget(args: JsonObject): String = requireNotNull(args.string("url")).toHttpUrl().let {
        require(it.username.isEmpty() && it.password.isEmpty()) { "Credentials in URLs are unsupported" }
        it.newBuilder().query(null).fragment(null).build().toString()
    }

    fun multipart(args: JsonObject, files: ToolPkgFiles, checkActive: () -> Unit): JsonObject {
        require(!args.bool("ignore_ssl") && !args.bool("ignoreSsl")) { "TLS verification is mandatory" }
        val upload = uploadFiles(args)
        val method = (args.string("method") ?: "POST").uppercase()
        require(method == "POST" || method == "PUT") { "Upload requires POST or PUT" }
        val fields = (args["form_data"] as? JsonObject).orEmpty()
        require(fields.size + upload.size <= 32) { "Too many multipart fields" }
        var remaining = ToolPkgFiles.LIMIT
        val parts = buildJsonArray {
            fields.forEach { (name, value) ->
                require(value is JsonPrimitive && value.isString) { "Invalid multipart field" }
                remaining -= value.content.encodeToByteArray().size
                require(remaining >= 0) { "Upload is too large" }
                add(
                    buildJsonObject {
                        put("name", name)
                        put("value", value)
                    },
                )
            }
            upload.forEach { item ->
                checkActive()
                val path = requireNotNull(item.string("file_path"))
                val bytes = files.readTransfer(path)
                remaining -= bytes.size
                require(remaining >= 0) { "Upload is too large" }
                add(
                    buildJsonObject {
                        put("name", requireNotNull(item.string("field_name")))
                        put("filename", item.string("file_name") ?: path.trim().substringAfterLast('/'))
                        put("contentType", item.string("content_type") ?: "application/octet-stream")
                        put("base64", Base64.getEncoder().encodeToString(bytes))
                    },
                )
            }
        }
        return buildJsonObject {
            put("url", requireNotNull(args.string("url")))
            put("method", method)
            (args["headers"] as? JsonObject)?.let { put("headers", it) }
            put("multipartParams", parts)
        }
    }

    suspend fun download(
        cache: File,
        http: ToolPkgHttp,
        request: JsonObject,
        destination: String,
        commit: suspend (File) -> Unit,
    ): JsonObject = withContext(Dispatchers.IO) {
        require(request.string("environment") in setOf(null, "android")) { "Only the package's Android storage is available" }
        val stage = File.createTempFile("toolpkg-download-", ".part", cache)
        try {
            val receipt = http.download(request, stage, ToolPkgFiles.MAX_TRANSFER_BYTES)
            coroutineContext.ensureActive()
            commit(stage)
            JsonObject(receipt + mapOf("path" to JsonPrimitive(destination), "successful" to JsonPrimitive(true)))
        } finally {
            Files.deleteIfExists(stage.toPath())
        }
    }

    private fun uploadFiles(args: JsonObject): List<JsonObject> =
        requireNotNull(args["files"] as? JsonArray) { "Upload requires files" }.also { require(it.size in 1..16) }
            .map { requireNotNull(it as? JsonObject) { "Invalid multipart file" } }
}
