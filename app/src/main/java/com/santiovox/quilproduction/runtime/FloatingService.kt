package com.santiovox.quilproduction.runtime

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import kotlinx.coroutines.launch
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import com.santiovox.quilproduction.R
import com.santiovox.quilproduction.RunnerActivity
import com.santiovox.quilproduction.container
import com.santiovox.quilproduction.data.AppEntity
import com.santiovox.quilproduction.permissions.QuilPermission

/**
 * Janela flutuante com um app (permissão `overlay` + "Exibir sobre outros apps" do Android).
 *
 * Regras de segurança:
 *  - Só o USUÁRIO abre (botão nos detalhes do app). O app não consegue abrir janela sobre outros apps.
 *  - A barra de título é nativa, fica ACIMA do conteúdo e mostra sempre o nome do app: a página não
 *    consegue se disfarçar de diálogo do sistema.
 *  - Sem seletor de arquivos, câmera nem pedidos de permissão do Android aqui (precisam de uma Activity):
 *    essas chamadas falham com "unavailable_floating". O botão de abrir leva ao app inteiro.
 *  - Uma janela por vez.
 */
class FloatingService : Service() {

    private lateinit var wm: WindowManager
    private var root: LinearLayout? = null
    private var session: PageSession? = null
    private var params: WindowManager.LayoutParams? = null
    private var sizeIndex = 1

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        wm = getSystemService(WindowManager::class.java)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForegroundNotification(intent?.getStringExtra(EXTRA_APP_ID))
        if (intent?.action == ACTION_STOP) {
            closeWindow()
            stopSelf()
            return START_NOT_STICKY
        }
        val appId = intent?.getStringExtra(EXTRA_APP_ID)?.takeIf { VirtualHost.isValidId(it) }
        val app = appId?.let { container.registry.get(it) }
        when {
            app == null -> fail("App não encontrado.")
            !app.can(QuilPermission.OVERLAY) -> fail("«${app.name}» não tem a permissão Tela flutuante.")
            !Settings.canDrawOverlays(this) -> fail("Libere \"Exibir sobre outros apps\" para o Quil nas Configurações do Android.")
            else -> {
                closeWindow()
                val open = { runCatching { openWindow(app) }.onFailure { fail("Não foi possível abrir a janela flutuante.") }; Unit }
                if (!Continuity.unsettled(this, app.id)) open()
                else container.appScope.launch(kotlinx.coroutines.Dispatchers.Main) {
                    runCatching { Continuity.settle(this@FloatingService, app.id) }.onSuccess { open() }.onFailure { fail(it.message ?: "Os dados do app ainda não puderam ser colocados no lugar.") }
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun fail(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
        closeWindow()
        stopSelf()
    }

    // Falso positivo do lint (verificado): ele acusa esta chamada quando QUALQUER outro <service> do manifesto
    // não declara foregroundServiceType (ex.: o shell isolado e o MIDI de teste, que nunca viram primeiro plano).
    // Este serviço declara specialUse no manifesto.
    @android.annotation.SuppressLint("ForegroundServiceType")
    private fun startForegroundNotification(appId: String?) {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Janela flutuante", NotificationManager.IMPORTANCE_LOW))
        }
        val stop = PendingIntent.getService(
            this, 1, Intent(this, FloatingService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val name = appId?.let { container.registry.get(it)?.name } ?: "app"
        val n = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_quil)
            .setContentTitle("Janela flutuante: $name")
            .setContentText("Toque em Fechar para encerrar")
            .addAction(0, "Fechar", stop)
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 34) startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else startForeground(NOTIFICATION_ID, n)
    }

    // ------------------------------------------------------------------ janela

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun openWindow(app: AppEntity) {
        val themed = android.view.ContextThemeWrapper(this, R.style.Theme_App)
        val host = FloatingHost(this, app) { closeWindow(); stopSelf() }
        val services = BridgeServices(applicationContext, host, container.http, container.notifier, container.keeper, container.repository, container.audit, container.debug, container.diagnostics)
        val web = WebEngines.create(themed, app, container.registry, container.repository, host, services)
        session = web

        val bg = GradientDrawable().apply {
            setColor(0xFF0C0E13.toInt())
            cornerRadius = dp(14).toFloat()
            setStroke(dp(1), 0xFF8B7CFF.toInt())
        }
        val header = LinearLayout(themed).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(0xFF1A1E29.toInt())
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), 0, dp(4), 0)
        }
        val title = TextView(themed).apply {
            text = "${app.name} · Quil"
            setTextColor(Color.WHITE)
            textSize = 13f
            gravity = Gravity.CENTER_VERTICAL
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        // quem não consegue arrastar (TalkBack, acionador, teclado) move pelas ações do título
        title.isFocusable = true
        for ((label, dx, dy) in listOf(Triple("Mover para a esquerda", -80, 0), Triple("Mover para a direita", 80, 0), Triple("Mover para cima", 0, -80), Triple("Mover para baixo", 0, 80))) {
            androidx.core.view.ViewCompat.addAccessibilityAction(title, label) { _, _ -> params?.let { moveTo(it.x + dp(dx), it.y + dp(dy)) }; true }
        }
        header.addView(title, LinearLayout.LayoutParams(0, dp(40), 1f))
        fun button(icon: Int, desc: String, onClick: () -> Unit) = android.widget.ImageView(themed).apply {
            setImageResource(icon)
            contentDescription = desc
            scaleType = android.widget.ImageView.ScaleType.CENTER
            isFocusable = true
            setOnClickListener { onClick() }
        }.also { header.addView(it, LinearLayout.LayoutParams(dp(44), dp(40))) }
        button(R.drawable.ic_q_tamanho, "Mudar o tamanho") { cycleSize() }
        button(R.drawable.ic_q_abrir, "Abrir o app inteiro no Quil") {
            startActivity(RunnerActivity.intent(this, app.id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            closeWindow(); stopSelf()
        }
        button(R.drawable.ic_q_fechar, "Fechar") { closeWindow(); stopSelf() }

        val content = FrameLayout(themed).apply {
            // WebView dentro de um FrameLayout: ver a nota em WebViewFactory (vh = 0 sem isto).
            addView(web.view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
        val frameRoot = LinearLayout(themed).apply {
            orientation = LinearLayout.VERTICAL
            background = bg
            clipToOutline = true
            addView(header, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(40)))
            addView(content, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        }

        // arrastar pela barra
        var downX = 0f; var downY = 0f; var startX = 0; var startY = 0
        header.setOnTouchListener { _, e ->
            val p = params ?: return@setOnTouchListener false
            when (e.action) {
                MotionEvent.ACTION_DOWN -> { downX = e.rawX; downY = e.rawY; startX = p.x; startY = p.y }
                MotionEvent.ACTION_MOVE -> {
                    moveTo(startX + (e.rawX - downX).toInt(), startY + (e.rawY - downY).toInt())
                }
            }
            true
        }
        // teclado: só quando o toque é dentro da janela
        web.view.setOnTouchListener { _, e ->
            if (e.action == MotionEvent.ACTION_DOWN) setFocusable(true)
            false
        }
        frameRoot.setOnTouchListener { _, e ->
            if (e.action == MotionEvent.ACTION_OUTSIDE) setFocusable(false)
            false
        }

        val (w, h) = sizePx(sizeIndex)
        val lp = WindowManager.LayoutParams(
            w, h, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dp(24); y = dp(120)
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        }
        params = lp
        root = frameRoot
        wm.addView(frameRoot, lp); com.santiovox.quilproduction.window.Uncovered.track(frameRoot)
    }

    private fun sizePx(i: Int): Pair<Int, Int> {
        val dm = resources.displayMetrics
        val maxW = dm.widthPixels - dp(16)
        val maxH = dm.heightPixels - dp(120)
        return when (i) {
            0 -> minOf(dp(240), maxW) to minOf(dp(340), maxH)
            1 -> minOf(dp(320), maxW) to minOf(dp(480), maxH)
            else -> maxW to minOf(dp(620), maxH)
        }
    }

    /** Girar o aparelho, abrir a dobra ou dividir a tela: refaz o tamanho e traz a janela de volta para dentro. */
    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        val p = params ?: return
        val (w, h) = sizePx(sizeIndex)
        p.width = w; p.height = h
        moveTo(p.x, p.y)
    }

    private fun moveTo(x: Int, y: Int) {
        val p = params ?: return
        // A barra nunca sai da tela (senão a janela ficaria impossível de alcançar e fechar).
        val dm = resources.displayMetrics
        p.x = x.coerceIn(-p.width + dp(96), maxOf(-p.width + dp(96), dm.widthPixels - dp(96)))
        p.y = y.coerceIn(0, maxOf(0, dm.heightPixels - dp(40)))
        root?.let { runCatching { wm.updateViewLayout(it, p) } }
    }

    private fun cycleSize() {
        sizeIndex = (sizeIndex + 1) % 3
        val p = params ?: return
        val (w, h) = sizePx(sizeIndex)
        p.width = w; p.height = h
        root?.let { wm.updateViewLayout(it, p) }
    }

    private fun setFocusable(on: Boolean) {
        val p = params ?: return
        val flag = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        val newFlags = if (on) p.flags and flag.inv() else p.flags or flag
        if (newFlags == p.flags) return
        p.flags = newFlags
        root?.let { runCatching { wm.updateViewLayout(it, p) } }
    }

    private fun closeWindow() {
        root?.let { com.santiovox.quilproduction.window.Uncovered.untrack(it); runCatching { wm.removeView(it) } }
        root = null
        session?.destroy()
        session = null
    }

    override fun onDestroy() {
        closeWindow()
        super.onDestroy()
    }

    companion object {
        const val ACTION_STOP = "com.santiovox.quilproduction.STOP_FLOATING"
        const val EXTRA_APP_ID = "appId"
        private const val CHANNEL = "quil_floating"
        private const val NOTIFICATION_ID = 7002

        fun intent(context: Context, appId: String): Intent =
            Intent(context, FloatingService::class.java).putExtra(EXTRA_APP_ID, appId)

        /** Abre a janela flutuante se tudo estiver liberado; senão leva o usuário a liberar. */
        fun start(context: Context, app: AppEntity) {
            if (!app.can(QuilPermission.OVERLAY)) {
                Toast.makeText(context, "Este app não tem a permissão Tela flutuante.", Toast.LENGTH_LONG).show()
                return
            }
            if (!Settings.canDrawOverlays(context)) {
                Toast.makeText(context, "Libere \"Exibir sobre outros apps\" para o Quil e toque de novo.", Toast.LENGTH_LONG).show()
                context.startActivity(
                    Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, "package:${context.packageName}".toUri())
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
                return
            }
            ContextCompat.startForegroundService(context, intent(context, app.id))
        }
    }
}
