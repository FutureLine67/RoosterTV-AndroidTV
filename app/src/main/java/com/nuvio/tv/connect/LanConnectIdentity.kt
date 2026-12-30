package com.nuvio.tv.connect

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import javax.net.ssl.SSLContext

internal data class LanConnectIdentity(
    val tls: SSLContext,
    val publicKeyPin: String,
    val publicKey: ECPublicKey
) {
    companion object {
        private const val KEYSTORE = "AndroidKeyStore"
        private const val ALIAS = "roostertv-connect-lan-v2"

        @Synchronized
        fun load(): LanConnectIdentity {
            val store = KeyStore.getInstance(KEYSTORE).apply { load(null) }
            if (!store.containsAlias(ALIAS)) {
                KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, KEYSTORE).apply {
                    initialize(
                        KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN)
                            .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                            // Conscrypt supplies the already hashed TLS transcript to the KeyStore.
                            .setDigests(KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_NONE)
                            .build()
                    )
                    generateKeyPair()
                }
            }
            val entry = store.getEntry(ALIAS, null) as KeyStore.PrivateKeyEntry
            val publicKey = entry.certificate.publicKey as ECPublicKey
            val digest = MessageDigest.getInstance("SHA-256").digest(publicKey.encoded)
            val pin = Base64.encodeToString(digest, Base64.NO_WRAP or Base64.NO_PADDING or Base64.URL_SAFE)
            // Android Keystore keys are non-exportable. Use the provider's key
            // directly through a key manager instead of copying the entry.
            val manager = object : javax.net.ssl.X509ExtendedKeyManager() {
                override fun getServerAliases(keyType: String?, issuers: Array<out java.security.Principal>?) =
                    if (keyType == "EC") arrayOf(ALIAS) else null

                override fun chooseServerAlias(keyType: String?, issuers: Array<out java.security.Principal>?, socket: java.net.Socket?) =
                    getServerAliases(keyType, issuers)?.first()

                override fun getCertificateChain(alias: String?) =
                    if (alias == ALIAS) entry.certificateChain.map { it as java.security.cert.X509Certificate }.toTypedArray() else null

                override fun getPrivateKey(alias: String?) = if (alias == ALIAS) entry.privateKey else null

                override fun getClientAliases(keyType: String?, issuers: Array<out java.security.Principal>?) = null

                override fun chooseClientAlias(keyType: Array<out String>?, issuers: Array<out java.security.Principal>?, socket: java.net.Socket?) = null
            }
            val tls = SSLContext.getInstance("TLSv1.3").apply { init(arrayOf(manager), null, null) }
            return LanConnectIdentity(tls, pin, publicKey)
        }
    }
}
