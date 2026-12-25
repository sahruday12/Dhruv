package com.sahruday.dhruv.security

import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.security.keystore.UserNotAuthenticatedException
import android.util.Base64
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec

/**
 * The phone's identity for the Dhruv server: an EC P-256 key generated inside the Android Keystore
 * (never leaves secure hardware) with setUserAuthenticationRequired(true). It can only sign within
 * [AUTH_WINDOW_S] seconds after the owner authenticated (fingerprint prompt or unlocking the phone),
 * and it is destroyed by a reinstall and invalidated when a new fingerprint is enrolled.
 */
object DeviceKey {
    private const val ALIAS = "dhruv_device_key_v1"
    const val AUTH_WINDOW_S = 30 * 60

    sealed interface SignResult {
        data class Ok(val signature: ByteArray) : SignResult
        /** The owner hasn't authenticated recently: show the fingerprint prompt, then retry. */
        data object NeedsAuth : SignResult
        /** Key missing or invalidated (reinstall, new fingerprint): set up the owner again. */
        data object NeedsSetup : SignResult
    }

    private fun keyStore(): KeyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    fun exists(): Boolean = runCatching { keyStore().containsAlias(ALIAS) }.getOrDefault(false)

    /** Call right after a successful BiometricPrompt (so the new key is immediately usable). */
    fun create() {
        runCatching { keyStore().deleteEntry(ALIAS) }
        val spec = KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN)
            .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
            .setDigests(KeyProperties.DIGEST_SHA256)
            .setUserAuthenticationRequired(true)
            .setInvalidatedByBiometricEnrollment(true)
            .apply {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    setUserAuthenticationParameters(
                        AUTH_WINDOW_S,
                        KeyProperties.AUTH_BIOMETRIC_STRONG or KeyProperties.AUTH_DEVICE_CREDENTIAL,
                    )
                } else {
                    @Suppress("DEPRECATION")
                    setUserAuthenticationValidityDurationSeconds(AUTH_WINDOW_S)
                }
            }
            .build()
        KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore").apply {
            initialize(spec)
            generateKeyPair()
        }
    }

    fun delete() {
        runCatching { keyStore().deleteEntry(ALIAS) }
    }

    /** Base64 X.509 SubjectPublicKeyInfo, as the server's /devices/register expects. */
    fun publicKeyBase64(): String? = runCatching {
        Base64.encodeToString(keyStore().getCertificate(ALIAS).publicKey.encoded, Base64.NO_WRAP)
    }.getOrNull()

    fun sign(data: ByteArray): SignResult {
        val key = runCatching { keyStore().getKey(ALIAS, null) as? PrivateKey }.getOrNull() ?: return SignResult.NeedsSetup
        return try {
            val sig = Signature.getInstance("SHA256withECDSA")
            sig.initSign(key)
            sig.update(data)
            SignResult.Ok(sig.sign())
        } catch (e: KeyPermanentlyInvalidatedException) {
            SignResult.NeedsSetup
        } catch (e: UserNotAuthenticatedException) {
            SignResult.NeedsAuth
        }
    }
}
