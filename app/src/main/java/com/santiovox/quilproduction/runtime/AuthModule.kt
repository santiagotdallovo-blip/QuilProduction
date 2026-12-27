package com.santiovox.quilproduction.runtime

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONObject
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** `Quil.auth`: pede a digital/rosto ou o bloqueio de tela do aparelho (o próprio diálogo do Android é o consentimento). */
object AuthModule {
    /** Digital, rosto ou o bloqueio de tela do aparelho. false = o usuário cancelou. */
    suspend fun ask(host: RunnerHost, title: String, subtitle: String): Boolean {
        val activity = host.hostActivity ?: throw BridgeException("unavailable", "Abra o app inteiro no Quil para autenticar")
        return askFrom(activity, title, subtitle) { host.startForResult(it).resultCode == Activity.RESULT_OK }
    }

    /** O mesmo a partir de qualquer tela; [start] abre a confirmação do Android 8 e 9 e diz se deu certo. */
    suspend fun askFrom(activity: Activity, title: String, subtitle: String, start: suspend (android.content.Intent) -> Boolean): Boolean {
        if (!(activity.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager).isDeviceSecure) {
            throw BridgeException("auth_unavailable", "Configure um bloqueio de tela (PIN, senha ou biometria) no aparelho")
        }
        return if (Build.VERSION.SDK_INT < 29) {
            // Android 8 e 9: a tela de bloqueio do próprio aparelho (PIN, padrão, senha e, em muitos, a digital)
            val keyguard = activity.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
            @Suppress("DEPRECATION")
            val intent = keyguard.createConfirmDeviceCredentialIntent(title, subtitle)
                ?: throw BridgeException("auth_unavailable", "O Android não abriu a tela de confirmação")
            start(intent)
        } else withContext(Dispatchers.Main.immediate) {
            suspendCancellableCoroutine { c ->
                val builder = BiometricPrompt.Builder(activity).setTitle(title).setSubtitle(subtitle)
                if (Build.VERSION.SDK_INT >= 30) {
                    builder.setAllowedAuthenticators(
                        BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.DEVICE_CREDENTIAL,
                    )
                } else {
                    @Suppress("DEPRECATION")
                    builder.setDeviceCredentialAllowed(true)
                }
                val cancel = CancellationSignal()
                c.invokeOnCancellation { cancel.cancel() }
                builder.build().authenticate(
                    cancel, activity.mainExecutor,
                    object : BiometricPrompt.AuthenticationCallback() {
                        override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult?) {
                            if (c.isActive) c.resume(true)
                        }

                        override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) {
                            if (!c.isActive) return
                            if (errorCode == BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED || errorCode == BiometricPrompt.BIOMETRIC_ERROR_CANCELED) {
                                c.resume(false)
                            } else {
                                c.resumeWithException(BridgeException("auth_failed", errString?.toString()?.take(160) ?: "Falha na autenticação"))
                            }
                        }
                    },
                )
            }
        }
    }

    fun register(m: MutableMap<String, BridgeMethod>) {
        m["auth.available"] = BridgeMethod { ctx, _ ->
            val c = ctx.services.context
            val secure = (c.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager).isDeviceSecure
            val biometric = when {
                Build.VERSION.SDK_INT >= 30 -> c.getSystemService(BiometricManager::class.java)
                    ?.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG) == BiometricManager.BIOMETRIC_SUCCESS
                Build.VERSION.SDK_INT == 29 -> @Suppress("DEPRECATION")
                (c.getSystemService(BiometricManager::class.java)?.canAuthenticate() == BiometricManager.BIOMETRIC_SUCCESS)
                // Android 8 e 9: só dá para saber da digital
                // (a classe FingerprintManager saiu do SDK 37.2, mas existe nesses aparelhos)
                else -> runCatching { c.getSystemService("fingerprint")?.let { f -> f.javaClass.getMethod("hasEnrolledFingerprints").invoke(f) == true } == true }.getOrDefault(false)
            }
            JSONObject().put("deviceSecure", secure).put("biometric", biometric)
        }

        m["auth.confirm"] = BridgeMethod { ctx, p ->
            val title = p.optString("title", "").take(80).ifBlank { "Confirmar identidade" }
            val subtitle = "«${ctx.app.name}»" + p.optString("subtitle", "").take(120).let { if (it.isBlank()) "" else " · $it" }
            val ok = ask(ctx.services.host, title, subtitle)
            ctx.audit("auth", if (ok) "confirmado" else "cancelado")
            JSONObject().put("success", ok)
        }
    }
}
