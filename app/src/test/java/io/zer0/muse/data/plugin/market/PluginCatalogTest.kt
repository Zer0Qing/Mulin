package io.zer0.muse.data.plugin.market

import io.zer0.common.AppJson
import io.zer0.muse.data.plugin.PluginSecurityGate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64

class PluginCatalogTest {

    @Test
    fun verifyAcceptsSignedFreshCatalog() {
        val fixture = signedCatalog()
        val result = PluginCatalogVerifier.verify(
            signed = fixture.signed,
            trustedKeys = mapOf("root-1" to fixture.publicKey),
            nowEpochMs = 1_000L,
        )

        assertTrue(result.valid)
    }

    @Test
    fun verifiesLegacySignatureWithExplicitEmptyDisplayName() {
        val json = """{"catalogId":"official","schemaVersion":1,"sequence":1,"generatedAtEpochMs":0,"expiresAtEpochMs":10000,"entries":[{"id":"safe-plugin","version":"1.0.0","name":"","description":"","publisherId":"publisher.test","publisherKeyFingerprint":"${"a".repeat(64)}","artifactUrl":"https://example.com/safe.muse-plugin","artifactBytes":1024,"artifactSha256":"${"b".repeat(64)}","manifestSha256":"${"c".repeat(64)}","capabilities":["resource.read"],"permissions":[]}]}"""
        val payload = AppJson.decodeFromString(PluginCatalog.serializer(), json)
        val fixture = signedCatalog(entries = payload.entries, bytesToSign = json.encodeToByteArray())
        assertTrue(PluginCatalogVerifier.verify(fixture.signed, mapOf("root-1" to fixture.publicKey), 1_000L).valid)
        val changed = fixture.signed.copy(payload = payload.copy(entries = listOf(baseEntry())))
        assertFalse(PluginCatalogVerifier.verify(changed, mapOf("root-1" to fixture.publicKey), 1_000L).valid)
    }

    @Test
    fun verifyRejectsUnknownKeyExpiredAndRollback() {
        val fixture = signedCatalog(expiresAt = 900L, sequence = 5L)
        assertFalse(
            PluginCatalogVerifier.verify(
                fixture.signed,
                trustedKeys = emptyMap(),
                nowEpochMs = 1L,
            ).valid,
        )
        assertFalse(
            PluginCatalogVerifier.verify(
                fixture.signed,
                trustedKeys = mapOf("root-1" to fixture.publicKey),
                nowEpochMs = 1_000L,
            ).valid,
        )

        val fresh = signedCatalog(sequence = 5L)
        assertFalse(
            PluginCatalogVerifier.verify(
                fresh.signed,
                trustedKeys = mapOf("root-1" to fresh.publicKey),
                nowEpochMs = 1_000L,
                lastAcceptedSequence = 6L,
            ).valid,
        )
    }

    @Test
    fun oneEntryMissingDisplayNameDoesNotBreakWholeCatalogDecode() {
        val json = """
            {"id":"ok","version":"1.0.0","publisherId":"publisher.test",
             "publisherKeyFingerprint":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
             "artifactUrl":"https://example.com/a.muse-plugin","artifactBytes":10,
             "artifactSha256":"bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb","manifestSha256":"cccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccc"}
        """.trimIndent()
        val entry = AppJson.decodeFromString(PluginCatalogEntry.serializer(), json)

        assertEquals("ok", entry.id)
        assertEquals("", entry.name)
        assertTrue(PluginCatalogVerifier.entryValid(entry))
    }

    @Test
    fun missingSecurityFieldsDecodeButAreIsolatedAsIssues() {
        val entry = AppJson.decodeFromString(PluginCatalogEntry.serializer(), """{"id":"broken"}""")
        val issue = PluginCatalogVerifier.entryIssue(entry)

        assertEquals("broken", entry.id)
        assertTrue(issue != null && issue.contains("版本"))
    }

    @Test
    fun signedCatalogKeepsOtherPluginsWhenOneEntryCannotBeInstalled() {
        val valid = baseEntry()
        val badUrl = baseEntry().copy(id = "bad-url", artifactUrl = "http://example.com/plugin.zip")
        val badVersion = baseEntry().copy(id = "bad-version", version = "../../x")
        val fixture = signedCatalog(entries = listOf(badUrl, valid, badVersion))

        val result = PluginCatalogVerifier.verify(
            fixture.signed,
            trustedKeys = mapOf("root-1" to fixture.publicKey),
            nowEpochMs = 1_000L,
        )

        assertTrue(result.valid)
        assertEquals(listOf(valid), fixture.signed.payload.installableEntries)
        assertEquals(listOf("bad-url", "bad-version"), fixture.signed.payload.entryIssues.map { it.id })
        assertTrue(fixture.signed.payload.entryIssues[0].reason.contains("https"))
        assertTrue(fixture.signed.payload.entryIssues[1].reason.contains("版本"))
        val tampered = fixture.signed.copy(payload = fixture.signed.payload.copy(entries = listOf(valid)))
        assertFalse(PluginCatalogVerifier.verify(tampered, mapOf("root-1" to fixture.publicKey), 1_000L).valid)
    }

    private data class Fixture(
        val signed: SignedPluginCatalog,
        val publicKey: String,
    )

    private fun signedCatalog(
        sequence: Long = 1L,
        expiresAt: Long = 10_000L,
        entries: List<PluginCatalogEntry> = listOf(baseEntry()),
        bytesToSign: ByteArray? = null,
    ): Fixture {
        val generator = KeyPairGenerator.getInstance("EC")
        generator.initialize(ECGenParameterSpec("secp256r1"))
        val pair = generator.generateKeyPair()
        val publicKey = Base64.getEncoder().encodeToString(pair.public.encoded)
        val payload = PluginCatalog(
            catalogId = "official",
            sequence = sequence,
            generatedAtEpochMs = 0L,
            expiresAtEpochMs = expiresAt,
            entries = entries,
        )
        val signature = Signature.getInstance(PluginSecurityGate.SIGNATURE_ALGORITHM).apply {
            initSign(pair.private)
            update(bytesToSign ?: PluginCatalogVerifier.canonicalPayload(payload))
        }.sign()
        return Fixture(
            signed = SignedPluginCatalog(
                payload = payload,
                keyId = "root-1",
                signatureBase64 = Base64.getEncoder().encodeToString(signature),
            ),
            publicKey = publicKey,
        )
    }

    private fun baseEntry() = PluginCatalogEntry(
        id = "safe-plugin",
        version = "1.0.0",
        name = "Safe Plugin",
        publisherId = "publisher.test",
        publisherKeyFingerprint = "a".repeat(64),
        artifactUrl = "https://example.com/safe.muse-plugin",
        artifactBytes = 1024L,
        artifactSha256 = "b".repeat(64),
        manifestSha256 = "c".repeat(64),
        capabilities = listOf("resource.read"),
    )
}
