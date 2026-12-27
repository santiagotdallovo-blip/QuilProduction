package com.santiovox.quilproduction.accounts

import android.accounts.Account
import android.accounts.AccountManager
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Task
import com.santiovox.quilproduction.runtime.RunnerHost
import kotlinx.coroutines.suspendCancellableCoroutine
import java.security.MessageDigest
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Contas Google do aparelho "como um app normal": o seletor de contas do Android (sem pedir GET_ACCOUNTS) e a
 * autorização oficial do Google Play services (AuthorizationClient), com escopos mínimos. O Google só entrega o token se
 * o Quil estiver registrado como cliente OAuth Android (nome do pacote + SHA-1 do certificado) num projeto do Google Cloud
 * do responsável pela distribuição; sem isso o Play services devolve DEVELOPER_ERROR e o Quil explica o que falta.
 */
object GoogleAccounts {
    const val PROVIDER = "google"
    val provider = OAuthGateway.Provider(
        id = PROVIDER, name = "Google", issuer = null,
        authorizationEndpoint = "https://accounts.google.com/o/oauth2/v2/auth", tokenEndpoint = "https://oauth2.googleapis.com/token",
        revocationEndpoint = "https://oauth2.googleapis.com/revoke", userinfoEndpoint = "https://openidconnect.googleapis.com/v1/userinfo",
        jwksUri = null, clientId = "play-services", scopes = listOf("https://www.googleapis.com/auth/userinfo.email"),
        apiHosts = listOf(".googleapis.com"),
    )

    /** Escopos conhecidos (escolha mínima por tarefa). drive.file = só arquivos que o app criou ou o usuário abriu nele. */
    val SCOPES = mapOf(
        "drive.file" to "https://www.googleapis.com/auth/drive.file",
        "drive.readonly" to "https://www.googleapis.com/auth/drive.readonly",
        "drive" to "https://www.googleapis.com/auth/drive",
        "gmail.readonly" to "https://www.googleapis.com/auth/gmail.readonly",
        "gmail.send" to "https://www.googleapis.com/auth/gmail.send",
        "calendar.readonly" to "https://www.googleapis.com/auth/calendar.readonly",
        "calendar.events" to "https://www.googleapis.com/auth/calendar.events",
        "tasks" to "https://www.googleapis.com/auth/tasks",
        "contacts.readonly" to "https://www.googleapis.com/auth/contacts.readonly",
        "email" to "https://www.googleapis.com/auth/userinfo.email",
        "profile" to "https://www.googleapis.com/auth/userinfo.profile",
    )

    fun expand(scopes: List<String>) = scopes.map { SCOPES[it] ?: it }.distinct()

    fun playServicesStatus(c: Context): Int = GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(c)

    /** O que o responsável precisa registrar no Google Cloud (cliente OAuth "Android"). */
    fun registrationInfo(c: Context): org.json.JSONObject {
        val certs = signingCertificates(c)
        fun hex(alg: String, b: ByteArray) = MessageDigest.getInstance(alg).digest(b).joinToString(":") { "%02X".format(it) }
        return org.json.JSONObject().put("packageName", c.packageName)
            .put("sha1", org.json.JSONArray(certs.map { hex("SHA-1", it) }))
            .put("sha256", org.json.JSONArray(certs.map { hex("SHA-256", it) }))
            .put("playServices", playServicesStatus(c) == ConnectionResult.SUCCESS)
            .put("steps", org.json.JSONArray(listOf(
                "console.cloud.google.com > APIs e serviços > Credenciais > Criar credencial > ID do cliente OAuth > Android",
                "Nome do pacote e impressão digital SHA-1 exatamente como acima (uma credencial por certificado: depuração e lançamento são diferentes)",
                "Ative as APIs usadas (Google Drive API, Gmail API...) e configure a tela de consentimento OAuth",
                "Escopos sensíveis/restritos (Gmail, Drive completo) exigem verificação do Google para uso público; em teste, adicione os usuários de teste",
            )))
    }

    @Suppress("DEPRECATION")
    fun signingCertificates(c: Context): List<ByteArray> {
        val pm = c.packageManager
        return if (Build.VERSION.SDK_INT >= 28) {
            val info = pm.getPackageInfo(c.packageName, PackageManager.GET_SIGNING_CERTIFICATES).signingInfo
            (if (info?.hasMultipleSigners() == true) info.apkContentsSigners else info?.signingCertificateHistory)?.map { it.toByteArray() }.orEmpty()
        } else pm.getPackageInfo(c.packageName, PackageManager.GET_SIGNATURES).signatures?.map { it.toByteArray() }.orEmpty()
    }

    /** Seletor de contas do Android (o app só fica sabendo da conta que o usuário escolher). */
    suspend fun chooseDeviceAccount(host: RunnerHost, types: Array<String> = arrayOf("com.google")): Account? {
        val intent = AccountManager.newChooseAccountIntent(null, null, types, null, null, null, null)
        val r = host.startForResult(intent)
        if (r.resultCode != Activity.RESULT_OK) return null
        val name = r.data?.getStringExtra(AccountManager.KEY_ACCOUNT_NAME) ?: return null
        val type = r.data?.getStringExtra(AccountManager.KEY_ACCOUNT_TYPE) ?: types.first()
        return Account(name, type)
    }

    private suspend fun <T> Task<T>.await(): T = suspendCancellableCoroutine { cont ->
        addOnSuccessListener { cont.resume(it) }
        addOnFailureListener { cont.resumeWithException(it) }
        addOnCanceledListener { cont.cancel() }
    }

    class Token(val access: String, val scopes: List<String>)

    /** Autoriza (com consentimento quando preciso). [host] nulo = só renovação silenciosa (sem tela). */
    suspend fun authorize(c: Context, host: RunnerHost?, account: Account?, scopes: List<String>): Token {
        if (playServicesStatus(c) != ConnectionResult.SUCCESS) throw OAuthException("no_play_services", "este aparelho não tem o Google Play services ativo")
        val req = AuthorizationRequest.builder().setRequestedScopes(expand(scopes).map { Scope(it) }).apply { account?.let { setAccount(it) } }.build()
        val client = Identity.getAuthorizationClient(c)
        val result: AuthorizationResult = try {
            val first = client.authorize(req).await()
            if (first.hasResolution()) {
                if (host == null) throw OAuthException("reauth", "o Google pede confirmação de novo: abra o app e conecte a conta outra vez")
                val pi = first.pendingIntent ?: throw OAuthException("google_error", "o Google não devolveu a tela de consentimento")
                val r = host.startForResult(Intent(c, IntentSenderActivity::class.java).putExtra("pending", pi))
                if (r.resultCode != Activity.RESULT_OK || r.data == null) throw OAuthException("cancelled", "autorização cancelada")
                client.getAuthorizationResultFromIntent(r.data)
            } else first
        } catch (e: ApiException) {
            throw explain(c, e)
        }
        val token = result.accessToken ?: throw OAuthException("google_error", "o Google não entregou token")
        return Token(token, result.grantedScopes.orEmpty())
    }

    fun explain(c: Context, e: ApiException): OAuthException = when (e.statusCode) {
        10 -> OAuthException("not_registered", "o Google recusou o Quil como cliente OAuth (DEVELOPER_ERROR). Registre um cliente OAuth Android " +
            "com o pacote ${c.packageName} e o SHA-1 mostrado em Ajustes > Contas > Google; sem isso nenhum app Android acessa as APIs do Google")
        7 -> OAuthException("network", "sem conexão com o Google")
        16, 12501 -> OAuthException("cancelled", "autorização cancelada")
        4 -> OAuthException("sign_in_required", "adicione uma conta Google ao aparelho (Configurações > Contas)")
        else -> OAuthException("google_error", "Google Play services: código ${e.statusCode} ${e.message ?: ""}".trim())
    }
}
