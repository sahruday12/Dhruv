package com.sahruday.dhruv.security

import android.content.Context
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_STRONG
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity

/**
 * Gate for destructive actions. BIOMETRIC_STRONG only: no PIN/pattern fallback.
 * Note: Android cannot tell which enrolled finger or person passed, only that an enrolled one did.
 */
object BiometricGate {

    fun status(context: Context): Int = BiometricManager.from(context).canAuthenticate(BIOMETRIC_STRONG)

    fun isReady(context: Context): Boolean = status(context) == BiometricManager.BIOMETRIC_SUCCESS

    fun confirm(
        activity: FragmentActivity,
        title: String,
        onSuccess: () -> Unit,
        onBlocked: (String) -> Unit,
        onCancel: () -> Unit = {},
        subtitle: String = "Confirm with your fingerprint",
    ) {
        when (status(activity)) {
            BiometricManager.BIOMETRIC_SUCCESS -> Unit
            BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED -> {
                onBlocked("Enrol a fingerprint first: deleting needs strong biometrics.")
                return
            }
            else -> {
                onBlocked("Strong biometrics aren't available right now, so deleting is blocked.")
                return
            }
        }

        val prompt = BiometricPrompt(
            activity,
            ContextCompat.getMainExecutor(activity),
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    onSuccess()
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    val cancelled = errorCode == BiometricPrompt.ERROR_USER_CANCELED ||
                        errorCode == BiometricPrompt.ERROR_NEGATIVE_BUTTON ||
                        errorCode == BiometricPrompt.ERROR_CANCELED
                    if (cancelled) onCancel() else onBlocked(errString.toString())
                }
            },
        )
        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle(title)
            .setSubtitle(subtitle)
            .setAllowedAuthenticators(BIOMETRIC_STRONG)
            .setNegativeButtonText("Cancel")
            .setConfirmationRequired(true)
            .build()
        prompt.authenticate(info)
    }
}
