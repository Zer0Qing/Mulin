package io.zer0.muse.data.plugin

import java.io.File
import java.nio.file.Files

internal object ToolPkgStorage {
    private val packageId = Regex("toolpkg-[a-f0-9]{16}")
    private val fingerprint = Regex("[a-f0-9]{64}")
    private val storedFile = Regex("[a-f0-9]{64}\\.json|\\.[a-f0-9]{64}\\.json\\.-?[0-9]+\\.tmp")

    fun fileFor(filesDir: File, id: String, signer: String): File {
        require(fingerprint.matches(signer)) { "Verified package signer required" }
        return File(directory(filesDir, id), "$signer.json").also {
            check(!Files.isSymbolicLink(it.toPath())) { "Package storage is unavailable" }
        }
    }

    fun removePackage(filesDir: File, id: String) {
        val directory = directory(filesDir, id)
        if (!directory.exists()) return
        val stores = checkNotNull(directory.listFiles()) { "Package storage is unavailable" }
        for (store in stores) {
            check(store.isFile && !Files.isSymbolicLink(store.toPath()) && storedFile.matches(store.name)) {
                "Unexpected package storage entry"
            }
        }
        for (store in stores) Files.delete(store.toPath())
        Files.delete(directory.toPath())
    }

    private fun directory(filesDir: File, id: String): File {
        require(packageId.matches(id)) { "Invalid signed package ID" }
        val root = File(filesDir, "toolpkg-storage")
        return File(root, id).also {
            check(!Files.isSymbolicLink(root.toPath()) && !Files.isSymbolicLink(it.toPath())) {
                "Package storage is unavailable"
            }
        }
    }
}
