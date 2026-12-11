package io.zer0.muse.quicktask

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.PublicKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec

internal object DeviceMaterialPackageSigner : MaterialPackageSigner {
    private const val ALIAS = "muse_material_package_signing_v1"
    private const val KEYSTORE = "AndroidKeyStore"

    private val key: KeyPair by lazy {
        val store = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        val entry = store.getEntry(ALIAS, null)
        if (entry == null) {
            val generator = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, KEYSTORE)
            val parameters = KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN)
                .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                .setDigests(KeyProperties.DIGEST_SHA256)
                .build()
            generator.initialize(parameters)
            generator.generateKeyPair()
        } else {
            check(entry is KeyStore.PrivateKeyEntry)
            KeyPair(entry.certificate.publicKey, entry.privateKey)
        }
    }

    override val publicKey: PublicKey get() = key.public

    override fun sign(payload: ByteArray): ByteArray = signature(key.private, payload)

    private fun signature(privateKey: PrivateKey, payload: ByteArray): ByteArray {
        val signer = Signature.getInstance("SHA256withECDSA")
        signer.initSign(privateKey)
        signer.update(payload)
        return signer.sign()
    }
}
