package io.zer0.muse.runtime

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RuntimeUpdatePolicyTest {
    private val id = RuntimeId.UBUNTU_NODE
    private val installed = RuntimeGeneration("r2", "generation-test", RuntimeInstallOrigin.OFFICIAL)
    private val archive = RuntimeManifest.Archive(
        "fixture.tar.gz",
        1024,
        "a".repeat(64),
        listOf("https://example.com/runtime/archive.tar.gz"),
    )

    @Test
    fun picksHighestInstallableRevisionWithoutMixingManifestSources() = runBlocking {
        val firstR3 = version("r3")
        val differentR3 = firstR3.copy(archive = archive.copy(sha256 = "b".repeat(64)))
        val candidates = listOf(
            candidate("x86_64", version("r2"), firstR3, version("r10")),
            candidate("x86_64", differentR3),
            candidate("arm64-v8a", version("r11")),
        )
        assertEquals("r10", select(installed, candidates)?.manifest?.revision)
        val update = select(installed, candidates, fits = { it.revision != "r10" })
        assertEquals(firstR3.archive, update?.manifest?.archive)
        assertEquals(installed, update?.installed)
    }

    @Test
    fun keepsCustomLocalAndNonNumericVersionsAndDoesNotDropPython() = runBlocking {
        val candidates = listOf(candidate("x86_64", version("r3")))
        assertNull(select(installed.copy(origin = RuntimeInstallOrigin.CUSTOM), candidates))
        assertNull(select(installed.copy(origin = RuntimeInstallOrigin.LOCAL_ARCHIVE), candidates))
        assertNull(select(installed.copy(revision = "custom-r2"), candidates))
        assertNull(select(installed.copy(revision = "r3"), candidates))
        assertNull(select(installed, candidates, hasPython = true))

        val withPython = version("r3").copy(upstream = mapOf("python" to "3.12"))
        assertEquals("r3", select(installed, listOf(candidate("x86_64", withPython)), hasPython = true)?.manifest?.revision)
    }

    @Test
    fun rejectsUnverifiedMissingOrMalformedArchives() = runBlocking {
        val version = version("r3")
        val candidates = listOf(
            candidate(
                "x86_64",
                version.copy(sourceTrust = RuntimeSourceTrust.UNVERIFIED),
                version.copy(archive = archive.copy(urls = emptyList())),
                version.copy(archive = archive.copy(sha256 = "bad")),
                version.copy(archive = archive.copy(sizeBytes = 0)),
                version.copy(archive = archive.copy(urls = listOf("http://127.0.0.1/fixture.tar.gz"))),
            ),
        )
        assertNull(select(installed, candidates))
    }

    private suspend fun select(
        generation: RuntimeGeneration,
        candidates: List<ManifestCandidate>,
        hasPython: Boolean = false,
        fits: (RuntimeManifest) -> Boolean = { true },
    ): RuntimeUpdate? = RuntimeUpdatePolicy.select(generation, hasPython, candidates, id, "x86_64", fits)

    private fun candidate(abi: String, vararg versions: RuntimeVersion) =
        ManifestCandidate(RuntimeManifestDocument(id.manifestKey, abi, versions.toList()), "fixture")

    private fun version(revision: String) = RuntimeVersion(revision, archive = archive, installedBytes = 4096)
}
