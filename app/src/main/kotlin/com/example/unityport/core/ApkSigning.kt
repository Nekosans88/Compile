package com.example.unityport.core

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.android.apksig.ApkSigner
import java.io.File
import java.security.*
import java.security.cert.X509Certificate

object ApkSigning {
    private const val ALIAS = "unityport-signing"

    /** Clave en AndroidKeyStore (no exportable). Android genera el certificado autofirmado. */
    private fun ensureKey(): Pair<PrivateKey, X509Certificate> {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        if (!ks.containsAlias(ALIAS)) {
            KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA, "AndroidKeyStore").apply {
                initialize(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN)
                    .setDigests(KeyProperties.DIGEST_SHA256)
                    .setSignaturePaddings(KeyProperties.SIGNATURE_PADDING_RSA_PKCS1)
                    .setKeySize(2048)
                    .setCertificateSubject(javax.security.auth.x500.X500Principal("CN=UnityPort"))
                    .setCertificateNotAfter(java.util.Date(System.currentTimeMillis() + 25L * 365 * 86400_000))
                    .build())
            }.generateKeyPair()
        }
        return (ks.getKey(ALIAS, null) as PrivateKey) to (ks.getCertificate(ALIAS) as X509Certificate)
    }

    fun sign(input: File, output: File) {
        val (key, cert) = ensureKey()
        val signer = ApkSigner.SignerConfig.Builder("unityport", key, listOf(cert)).build()
        output.delete()
        ApkSigner.Builder(listOf(signer))
            .setInputApk(input).setOutputApk(output)
            .setMinSdkVersion(26)
            .setV1SigningEnabled(true).setV2SigningEnabled(true).setV3SigningEnabled(true)
            .build().sign()
    }
}
