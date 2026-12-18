package io.zer0.muse.backup

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import io.zer0.common.AppJson
import io.zer0.common.Hashing
import kotlinx.serialization.Serializable
import java.security.AlgorithmParameters
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.PublicKey
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.interfaces.RSAPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.MGF1ParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.OAEPParameterSpec
import javax.crypto.spec.PSource

@Serializable
internal data class DeviceBackupPublicIdentity(val signingKey: String, val recipientKey: String) {
    val fingerprint: String get() = Hashing.sha256Hex("muse-backup-device-v1\n$signingKey\n$recipientKey")

    fun verify(message: ByteArray, signature: ByteArray): Boolean = Signature.getInstance(BACKUP_SIGNATURE_ALGORITHM).run {
        initVerify(signingPublicKey())
        update(message)
        verify(signature)
    }

    fun wrap(message: ByteArray): String = encodeBackupBase64(backupKeyCipher(Cipher.ENCRYPT_MODE, recipientPublicKey()).doFinal(message))

    fun validate() {
        signingPublicKey()
        recipientPublicKey()
    }

    private fun signingPublicKey(): ECPublicKey {
        val key = decodePublicKey("EC", signingKey) as? ECPublicKey ?: error("Invalid backup signing public key")
        require(
            key.params.curve == BACKUP_SIGNING_CURVE.curve && key.params.generator == BACKUP_SIGNING_CURVE.generator &&
                key.params.order == BACKUP_SIGNING_CURVE.order && key.params.cofactor == BACKUP_SIGNING_CURVE.cofactor,
        )
        return key
    }

    private fun recipientPublicKey(): RSAPublicKey {
        val key = decodePublicKey("RSA", recipientKey) as? RSAPublicKey ?: error("Invalid backup recipient public key")
        require(key.modulus.bitLength() == BACKUP_RSA_BITS && key.publicExponent.toInt() == 65537 && key.publicExponent.bitLength() == 17)
        return key
    }

    companion object {
        fun decodeRequest(bytes: ByteArray): DeviceBackupPublicIdentity {
            require(bytes.size in 1..2048)
            return AppJson.decodeFromString<DeviceBackupPublicIdentity>(bytes.decodeToString(throwOnInvalidSequence = true))
                .also(DeviceBackupPublicIdentity::validate)
        }
    }
}

internal class DeviceBackupIdentity(
    val public: DeviceBackupPublicIdentity,
    private val signingKey: PrivateKey,
    private val recipientKey: PrivateKey,
) {
    fun sign(message: ByteArray): ByteArray = Signature.getInstance(BACKUP_SIGNATURE_ALGORITHM).run {
        initSign(signingKey)
        update(message)
        sign()
    }

    fun unwrap(value: String): ByteArray = backupKeyCipher(Cipher.DECRYPT_MODE, recipientKey)
        .doFinal(decodeBackupBase64(value, BACKUP_RSA_BITS / Byte.SIZE_BITS))

    internal fun exportRecoveryKeys(): BackupRecoveryKeys = BackupRecoveryKeys(
        public,
        encodeBackupBase64(requireNotNull(signingKey.encoded)),
        encodeBackupBase64(requireNotNull(recipientKey.encoded)),
    )

    companion object {
        fun fromKeys(signing: KeyPair, recipient: KeyPair): DeviceBackupIdentity = DeviceBackupIdentity(
            DeviceBackupPublicIdentity(encodeBackupBase64(signing.public.encoded), encodeBackupBase64(recipient.public.encoded)),
            signing.private,
            recipient.private,
        )

        fun generateRecovery(): DeviceBackupIdentity = fromKeys(
            KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec(BACKUP_CURVE_NAME)) }.generateKeyPair(),
            KeyPairGenerator.getInstance("RSA").apply { initialize(BACKUP_RSA_BITS) }.generateKeyPair(),
        )
    }
}

@Serializable
internal class BackupRecoveryKeys(
    val public: DeviceBackupPublicIdentity,
    private val signingPrivateKey: String,
    private val recipientPrivateKey: String,
) {
    fun identity(): DeviceBackupIdentity {
        public.validate()
        val identity = DeviceBackupIdentity(public, privateKey("EC", signingPrivateKey), privateKey("RSA", recipientPrivateKey))
        val marker = "muse-backup-recovery-key-check-v1".encodeToByteArray()
        require(public.verify(marker, identity.sign(marker)))
        require(identity.unwrap(public.wrap(marker)).contentEquals(marker))
        return identity
    }

    private fun privateKey(algorithm: String, encoded: String): PrivateKey =
        KeyFactory.getInstance(algorithm).generatePrivate(PKCS8EncodedKeySpec(decodeBackupBase64(encoded, 2048)))
}

internal object AndroidDeviceBackupIdentity {
    private const val STORE = "AndroidKeyStore"
    private const val SIGNING_ALIAS = "muse_backup_signing_v1"
    private const val RECIPIENT_ALIAS = "muse_backup_recipient_v1"

    @Synchronized
    fun open(): DeviceBackupIdentity {
        val store = KeyStore.getInstance(STORE).apply { load(null) }
        val signing = readOrCreate(
            store,
            KeyProperties.KEY_ALGORITHM_EC,
            KeyGenParameterSpec.Builder(SIGNING_ALIAS, KeyProperties.PURPOSE_SIGN)
                .setAlgorithmParameterSpec(ECGenParameterSpec(BACKUP_CURVE_NAME))
                .setDigests(KeyProperties.DIGEST_SHA256)
                .build(),
        )
        val recipient = readOrCreate(
            store,
            KeyProperties.KEY_ALGORITHM_RSA,
            KeyGenParameterSpec.Builder(RECIPIENT_ALIAS, KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(BACKUP_RSA_BITS)
                .setDigests(KeyProperties.DIGEST_SHA256)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_RSA_OAEP)
                .build(),
        )
        return DeviceBackupIdentity.fromKeys(signing, recipient)
    }

    private fun readOrCreate(store: KeyStore, algorithm: String, spec: KeyGenParameterSpec): KeyPair {
        val existing = store.getEntry(spec.keystoreAlias, null)
        if (existing != null) {
            check(existing is KeyStore.PrivateKeyEntry)
            return KeyPair(existing.certificate.publicKey, existing.privateKey)
        }
        return KeyPairGenerator.getInstance(algorithm, STORE).apply { initialize(spec) }.generateKeyPair()
    }
}

internal const val BACKUP_RSA_BITS = 2048
private const val BACKUP_CURVE_NAME = "secp256r1"
private const val BACKUP_SIGNATURE_ALGORITHM = "SHA256withECDSA"
private val BACKUP_SIGNING_CURVE by lazy {
    AlgorithmParameters.getInstance("EC").apply { init(ECGenParameterSpec(BACKUP_CURVE_NAME)) }
        .getParameterSpec(ECParameterSpec::class.java)
}

private fun decodePublicKey(algorithm: String, value: String): PublicKey = KeyFactory.getInstance(algorithm)
    .generatePublic(X509EncodedKeySpec(decodeBackupBase64(value, 512)))
    .also { require(encodeBackupBase64(it.encoded) == value) }

private fun backupKeyCipher(mode: Int, key: java.security.Key): Cipher = Cipher.getInstance("RSA/ECB/OAEPPadding").apply {
    // Explicit digests match the keystore on devices that cannot configure MGF1 separately.
    init(mode, key, OAEPParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA1, PSource.PSpecified.DEFAULT))
}

internal fun encodeBackupBase64(bytes: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

internal fun decodeBackupBase64(value: String, limit: Int): ByteArray {
    require(value.length <= (limit * 4 + 2) / 3)
    return Base64.getUrlDecoder().decode(value).also { require(it.size <= limit && encodeBackupBase64(it) == value) }
}
