package com.santiovox.quilproduction.runtime

import org.json.JSONArray
import org.json.JSONObject

/** Um roteiro de toques: lista de passos conferida ANTES de aparecer para o usuário. Puro (testado na JVM). */
class TouchScript(val name: String, val apps: List<String>, val steps: List<Step>, val repeat: Int, val pauseMs: Long) {
    /** Onde tocar: por texto ou id de um elemento (resiste a telas diferentes), ou por posição em fração da tela (0 a 1). */
    class Target(val text: String, val id: String, val x: Float, val y: Float, val exact: Boolean) {
        val byPosition get() = text.isEmpty() && id.isEmpty()
        override fun toString() = if (byPosition) "%.0f%%, %.0f%%".format(x * 100, y * 100) else if (text.isNotEmpty()) "«$text»" else id
    }

    sealed class Step {
        class Tap(val at: Target, val holdMs: Long, val times: Int, val everyMs: Long, val timeoutMs: Long) : Step()
        class Swipe(val points: List<Pair<Float, Float>>, val ms: Long) : Step()
        class Pinch(val x: Float, val y: Float, val from: Float, val to: Float, val ms: Long) : Step()
        class Type(val text: String, val into: Target?, val timeoutMs: Long) : Step()
        class Key(val action: String) : Step()
        class Wait(val ms: Long) : Step()
        class WaitFor(val at: Target, val gone: Boolean, val timeoutMs: Long) : Step()
        class If(val at: Target, val then: List<Step>, val otherwise: List<Step>) : Step()
    }

    /** Resumo em português para o painel e a confirmação. */
    fun describe(): List<String> = steps.map { describe(it) }

    companion object {
        const val MAX_STEPS = 500
        const val MAX_REPEAT = 100_000
        val KEYS = listOf("back", "home", "recents", "notifications", "quicksettings")
        private val PACKAGE = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+$")

        fun describe(s: Step): String = when (s) {
            is Step.Tap -> (if (s.holdMs > 0) "segurar " else "tocar em ") + s.at + if (s.times > 1) " (${s.times} vezes)" else ""
            is Step.Swipe -> "arrastar"
            is Step.Pinch -> if (s.to > s.from) "abrir os dedos (ampliar)" else "fechar os dedos (reduzir)"
            is Step.Type -> "escrever «${s.text.take(30)}${if (s.text.length > 30) "…" else ""}»"
            is Step.Key -> mapOf("back" to "Voltar", "home" to "Início", "recents" to "Recentes", "notifications" to "abrir as notificações", "quicksettings" to "abrir as configurações rápidas")[s.action]!!
            is Step.Wait -> "esperar ${s.ms} ms"
            is Step.WaitFor -> if (s.gone) "esperar ${s.at} sumir" else "esperar ${s.at} aparecer"
            is Step.If -> "se houver ${s.at}: ${s.then.size} passo(s)" + if (s.otherwise.isEmpty()) "" else "; senão ${s.otherwise.size}"
        }

        fun parse(o: JSONObject): TouchScript {
            val apps = (o.optJSONArray("apps") ?: JSONArray()).let { a -> (0 until a.length()).map { a.optString(it) } }
            if (apps.size > 10 || apps.any { !PACKAGE.matches(it) }) throw bad("apps: até 10 nomes de pacote, como \"com.exemplo.app\"")
            apps.firstOrNull { blocked(it) }?.let { throw BridgeException("not_allowed", "O Quil não toca em $it (senhas, dinheiro, instalação ou configurações)") }
            var count = 0
            fun steps(a: JSONArray?, depth: Int): List<Step> {
                if (a == null) return emptyList()
                if (depth > 4) throw bad("steps: condições dentro de condições demais")
                count += a.length()
                if (count > MAX_STEPS) throw BridgeException("limit_reached", "Roteiro longo demais (máx. $MAX_STEPS passos)")
                return (0 until a.length()).map { i -> step(a.optJSONObject(i) ?: throw bad("steps[$i]: cada passo é um objeto"), i) { b -> steps(b, depth + 1) } }
            }
            val list = steps(o.optJSONArray("steps"), 0)
            if (list.isEmpty()) throw bad("steps: diga ao menos um passo, como {tap: {text: \"Enviar\"}}")
            return TouchScript(o.optString("name").take(60).ifEmpty { "Roteiro" }, apps, list, o.optInt("repeat", 1).coerceIn(1, MAX_REPEAT), o.optLong("pause", 150).coerceIn(0, 60_000))
        }

        private fun bad(m: String) = BridgeException("bad_args", m)

        private fun step(o: JSONObject, i: Int, nested: (JSONArray?) -> List<Step>): Step {
            val timeout = o.optLong("timeout", 10_000).coerceIn(0, 600_000)
            return when {
                o.has("tap") -> Step.Tap(target(o.opt("tap"), i), 0, o.optInt("times", 1).coerceIn(1, 10_000), o.optLong("every", 100).coerceIn(20, 60_000), timeout)
                o.has("hold") -> Step.Tap(target(o.opt("hold"), i), o.optLong("ms", 800).coerceIn(300, 60_000), 1, 100, timeout)
                o.has("swipe") -> {
                    val a = o.optJSONArray("swipe") ?: throw bad("steps[$i].swipe: lista de pontos [[x,y],[x,y]] de 0 a 1")
                    if (a.length() !in 2..50) throw bad("steps[$i].swipe: de 2 a 50 pontos")
                    Step.Swipe((0 until a.length()).map { n -> a.optJSONArray(n)?.let { fraction(it.optDouble(0), i) to fraction(it.optDouble(1), i) } ?: throw bad("steps[$i].swipe: cada ponto é [x, y]") }, o.optLong("ms", 300).coerceIn(20, 60_000))
                }
                o.has("pinch") -> o.optJSONObject("pinch").let { p -> if (p == null) throw bad("steps[$i].pinch: {x, y, from, to}")
                    Step.Pinch(fraction(p.optDouble("x", 0.5), i), fraction(p.optDouble("y", 0.5), i), fraction(p.optDouble("from", 0.1), i), fraction(p.optDouble("to", 0.4), i), o.optLong("ms", 400).coerceIn(50, 10_000)) }
                o.has("type") -> Step.Type(o.optString("type").take(5000), o.opt("into")?.takeIf { it != JSONObject.NULL }?.let { target(it, i) }, timeout)
                o.has("key") -> Step.Key(o.optString("key").takeIf { it in KEYS } ?: throw bad("steps[$i].key: ${KEYS.joinToString()}"))
                o.has("wait") -> Step.Wait(o.optLong("wait").coerceIn(0, 3_600_000))
                o.has("waitFor") -> Step.WaitFor(named(o.opt("waitFor"), i), false, timeout)
                o.has("waitGone") -> Step.WaitFor(named(o.opt("waitGone"), i), true, timeout)
                o.has("if") -> Step.If(named(o.opt("if"), i), nested(o.optJSONArray("then")), nested(o.optJSONArray("else")))
                else -> throw bad("steps[$i]: passo desconhecido (use tap, hold, swipe, pinch, type, key, wait, waitFor, waitGone ou if)")
            }
        }

        private fun fraction(v: Double, i: Int): Float = if (v.isNaN() || v < 0 || v > 1) throw bad("steps[$i]: posições vão de 0 a 1 (fração da tela)") else v.toFloat()

        private fun named(v: Any?, i: Int): Target = target(v, i).also { if (it.byPosition) throw bad("steps[$i]: aqui use text ou id") }

        private fun target(v: Any?, i: Int): Target = when (v) {
            is String -> if (v.isBlank()) throw bad("steps[$i]: texto vazio") else Target(v.take(200), "", 0f, 0f, false)
            is JSONArray -> Target("", "", fraction(v.optDouble(0), i), fraction(v.optDouble(1), i), false)
            is JSONObject -> {
                val t = v.optString("text").take(200); val id = v.optString("id").take(200)
                if (t.isNotBlank() || id.isNotBlank()) Target(t, id, 0f, 0f, v.optBoolean("exact", false)) else Target("", "", fraction(v.optDouble("x"), i), fraction(v.optDouble("y"), i), false)
            }
            else -> throw bad("steps[$i]: diga onde ({text}, {id} ou {x, y})")
        }

        /**
         * Onde o Quil nunca toca: telas em que um toque dá dinheiro, senha, permissão ou instalação. É uma lista de nomes conhecidos e de palavras
         * no pacote; não cobre todo banco que existe, por isso o usuário também vê o app no painel antes de iniciar.
         */
        fun blocked(pkg: String): Boolean {
            val p = pkg.lowercase()
            return BLOCKED.any { p == it || p.startsWith("$it.") } || WORDS.containsMatchIn(p)
        }

        private val BLOCKED = listOf(
            "com.android.settings", "com.samsung.android.settings", "com.miui.securitycenter", "com.coloros.safecenter", "com.android.permissioncontroller", "com.google.android.permissioncontroller", "com.android.packageinstaller",
            "com.google.android.packageinstaller", "com.android.vending", "com.android.credentialmanager", "com.google.android.apps.authenticator2", "com.azure.authenticator", "com.authy.authy", "com.google.android.apps.walletnfcrel",
            "com.samsung.android.spay", "com.google.android.gms", "com.android.keychain", "com.android.managedprovisioning", "com.nu.production", "com.itau", "com.bradesco", "com.santander", "br.com.bb", "br.com.gabba", "br.com.intermedium", "com.c6bank.app",
            "com.picpay", "com.mercadopago.wallet", "br.com.uol.ps.myaccount", "com.paypal", "com.binance", "com.coinbase", "io.metamask", "com.x8bit.bitwarden", "com.lastpass.lpandroid", "com.onepassword.android", "com.agilebits.onepassword", "com.dashlane", "keepass2android",
        )
        private val WORDS = Regex("(^|\\.)(banco|bank|banking|bancario|wallet|carteira|authenticator|passwordmanager|crypto)([a-z0-9]*)(\\.|$)|bank$|banco$|bank\\.")
    }
}
