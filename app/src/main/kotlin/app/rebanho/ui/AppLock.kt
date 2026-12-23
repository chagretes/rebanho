package app.rebanho.ui

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.rebanho.L10n
import app.rebanho.R

/**
 * Asks for the fingerprint, face or the phone's PIN before the app shows anything, when the
 * person turned it on. Only the system's own prompt: nothing to store, nothing to get wrong.
 */
object AppLock {
    /** How long the app may stay in the background before it asks again. */
    const val GRACE_MS = 60_000L

    /** Whether the phone has a lock (PIN, pattern, password) to fall back on: without one there's nothing to ask. */
    fun available(context: Context) = context.getSystemService(KeyguardManager::class.java)?.isDeviceSecure == true

    /** Shows the system prompt; [onResult] true when the person proved it's them. */
    fun prompt(activity: Activity, onResult: (Boolean) -> Unit) {
        val title = L10n.str(R.string.more_lock_title)
        if (Build.VERSION.SDK_INT >= 29) {
            val b = BiometricPrompt.Builder(activity).setTitle(title).setSubtitle(L10n.str(R.string.more_lock_subtitle))
            if (Build.VERSION.SDK_INT >= 30) {
                b.setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_WEAK or BiometricManager.Authenticators.DEVICE_CREDENTIAL)
            } else {
                @Suppress("DEPRECATION") b.setDeviceCredentialAllowed(true)
            }
            b.build().authenticate(CancellationSignal(), activity.mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult?) = onResult(true)
                override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) = onResult(false)
            })
        } else {
            // Android 9: the lock screen's own check, which takes a fingerprint where the phone has one.
            @Suppress("DEPRECATION")
            val intent = activity.getSystemService(KeyguardManager::class.java)?.createConfirmDeviceCredentialIntent(title, L10n.str(R.string.more_lock_subtitle))
            if (intent == null) onResult(true) else {
                pending = onResult
                @Suppress("DEPRECATION") activity.startActivityForResult(intent, REQUEST)
            }
        }
    }

    const val REQUEST = 4711
    private var pending: ((Boolean) -> Unit)? = null

    /** From the activity's onActivityResult, for the Android 9 path. */
    fun onActivityResult(requestCode: Int, resultCode: Int) {
        if (requestCode != REQUEST) return
        pending?.invoke(resultCode == Activity.RESULT_OK)
        pending = null
    }
}

/** What shows instead of the app while it's locked. */
@Composable
fun LockScreen(onUnlock: () -> Unit) {
    LaunchedEffect(Unit) { onUnlock() }
    Column(
        Modifier.fillMaxSize().background(Palette.bg).padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(Icons.Default.Lock, null, tint = Palette.accent, modifier = Modifier.size(48.dp))
        Spacer(Modifier.height(16.dp))
        Text(stringResource(R.string.more_lock_locked), fontSize = 18.sp, color = Palette.text)
        Spacer(Modifier.height(20.dp))
        Button(onClick = onUnlock) { Text(stringResource(R.string.more_lock_unlock)) }
    }
}
