package dev.lifecache.app

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.hardware.biometrics.BiometricManager.Authenticators.BIOMETRIC_STRONG
import android.hardware.biometrics.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal

/**
 * App lock built on Android's own authentication: fingerprint, face or the device PIN, pattern or password.
 * LifeCache never sees or stores a secret; Android only reports success or failure.
 */
object AppLock {
    const val CONFIRM = 4207

    /** A lock is possible only when the phone itself has a screen lock to check against. */
    fun available(c: Context) = c.getSystemService(KeyguardManager::class.java)?.isDeviceSecure == true

    /** Shows the system prompt. On Android 8 and 9 without biometric support, the device credential screen is used. */
    fun ask(a: Activity, onOk: () -> Unit, onFail: (String) -> Unit) {
        val title = "Unlock LifeCache"
        val sub = "Your evidence stays on this phone"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val b = BiometricPrompt.Builder(a).setTitle(title).setSubtitle(sub)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) b.setAllowedAuthenticators(BIOMETRIC_STRONG or DEVICE_CREDENTIAL)
            else @Suppress("DEPRECATION") b.setDeviceCredentialAllowed(true)
            b.build().authenticate(CancellationSignal(), a.mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(r: BiometricPrompt.AuthenticationResult?) = onOk()
                override fun onAuthenticationError(code: Int, msg: CharSequence?) = onFail(msg?.toString() ?: "Not unlocked")
            })
        } else {
            @Suppress("DEPRECATION")
            val i: Intent? = a.getSystemService(KeyguardManager::class.java)?.createConfirmDeviceCredentialIntent(title, sub)
            if (i == null) onOk() else { pending = onOk; @Suppress("DEPRECATION") a.startActivityForResult(i, CONFIRM) }
        }
    }

    private var pending: (() -> Unit)? = null
    fun result(code: Int, ok: Boolean) { if (code == CONFIRM) { if (ok) pending?.invoke(); pending = null } }
}
