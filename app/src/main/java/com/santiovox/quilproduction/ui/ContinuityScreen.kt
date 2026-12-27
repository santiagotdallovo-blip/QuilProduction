package com.santiovox.quilproduction.ui

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.view.WindowManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import com.google.zxing.BarcodeFormat
import com.santiovox.quilproduction.CameraActivity
import com.santiovox.quilproduction.container
import com.santiovox.quilproduction.importer.StagedImport
import com.santiovox.quilproduction.runtime.Barcodes
import com.santiovox.quilproduction.runtime.Continuity
import com.santiovox.quilproduction.runtime.Continuity.Relation
import com.santiovox.quilproduction.runtime.Pairing
import java.io.File
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun StepPage(title: String, onBack: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    Page(title, onBack) { pad ->
        Column(Modifier.fillMaxSize().screenPadding(pad).verticalScroll(rememberScrollState()).padding(16.dp, 4.dp, 16.dp, 32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Column(Modifier.widthIn(max = 560.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) { content() }
        }
    }
}

internal fun qr(text: String): Bitmap {
    val rows = Barcodes.encode(text, BarcodeFormat.QR_CODE, 3)
    return Bitmap.createBitmap(rows[0].length, rows.size, Bitmap.Config.ARGB_8888).also { b -> rows.forEachIndexed { y, r -> r.forEachIndexed { x, ch -> b.setPixel(x, y, if (ch == '1') Color.BLACK else Color.WHITE) } } }
}

/** Continuar este app em outro aparelho: pela rede, com um código, ou por arquivo. */
@Composable
fun ContinueScreen(appId: String, onBack: () -> Unit) {
    val c = LocalContext.current
    val scope = rememberCoroutineScope()
    val app by remember(appId) { c.container.repository.observe(appId) }.collectAsState(null)
    var sender by remember { mutableStateOf<Pairing.Sender?>(null) }
    var status by remember { mutableStateOf("") }
    var working by remember { mutableStateOf(false) }
    var packed by remember { mutableStateOf<Continuity.Packed?>(null) }
    var part by remember { mutableStateOf<Float?>(null) }
    val window = (c as? Activity)?.window
    DisposableEffect(sender != null) {
        if (sender != null) window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose { window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }
    DisposableEffect(Unit) { onDispose { sender?.close(); packed?.file?.delete() } }

    fun prepare(then: suspend (Continuity.Packed) -> Unit) {
        val a = app ?: return
        working = true; status = "Juntando os arquivos…"
        scope.launch {
            try {
                // um app guardado em segundo plano pode estar gravando: ele fecha antes da cópia
                Continuity.quiesce(c, a.id)
                packed?.file?.delete()
                packed = Continuity.pack(c, a).also { status = ""; then(it) }
            } catch (e: Exception) { status = e.message ?: "Não foi possível montar o pacote" } finally { working = false }
        }
    }
    val save = rememberLauncherForActivityResult(com.santiovox.quilproduction.runtime.SystemPicker.Save("application/octet-stream")) { uri ->
        val p = packed
        if (uri != null && p != null) scope.launch {
            status = runCatching { withContext(Dispatchers.IO) { c.contentResolver.openOutputStream(uri, "wt")!!.use { o -> p.file.inputStream().use { it.copyTo(o) } } } }
                .fold({ "Arquivo salvo. No outro aparelho, use o botão Importar do Quil." }, { "Não foi possível salvar: ${it.message}" })
        }
    }

    StepPage("Continuar em outro aparelho", onBack) {
        val a = app ?: return@StepPage GoneApp(appId, PaddingValues())
        val s = sender
        if (s == null) {
            Group {
                Line("O que vai", icon = QIcons.CircleCheck, note = "Os arquivos de «${a.name}», os bancos, o que o navegador guarda para ele e as sessões de quem usa.")
                Line("O que não vai", icon = QIcons.Lock, note = "Permissões, senhas e chaves. O outro aparelho pergunta cada permissão de novo.")
            }
            Text("O app fecha aqui durante a cópia.", Modifier.padding(horizontal = 4.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Button(enabled = !working, modifier = Modifier.fillMaxWidth(), onClick = {
                val address = Pairing.localAddress(c)
                if (address == null) status = "Conecte este aparelho ao Wi-Fi ou ligue o ponto de acesso."
                else prepare { p -> sender = Pairing.Sender(address, p.file) { ev -> scope.launch { when { ev == "sending" -> status = "Enviando…"; ev.startsWith("progress:") -> part = ev.removePrefix("progress:").toFloat(); ev.startsWith("interrupted:") -> { part = null; status = "A transferência caiu. O código ainda vale, e o outro aparelho continua de onde parou." }; ev == "done" -> { sender = null; status = "Pronto. «${a.name}» chegou ao outro aparelho." }; else -> { sender = null; status = "Não foi enviado: " + ev.removePrefix("failed:") } } } } }
            }) { Text("Mostrar código") }
            OutlinedButton(enabled = !working, modifier = Modifier.fillMaxWidth(), onClick = { prepare { save.launch(a.name.filter { it.isLetterOrDigit() || it in " -_" }.trim().ifEmpty { "app" } + "." + Continuity.EXTENSION) } }) { Text("Salvar em um arquivo") }
        } else {
            Text("No outro aparelho, abra o Quil, toque em ⋮ e em Receber de outro aparelho.", style = MaterialTheme.typography.bodyLarge)
            val image = remember(s) { qr(s.code).asImageBitmap() }
            Image(image, contentDescription = "Código para receber «${a.name}»", filterQuality = FilterQuality.None, modifier = Modifier.widthIn(max = 280.dp).fillMaxWidth().aspectRatio(1f).align(Alignment.CenterHorizontally))
            // quatro grupos por linha: numa linha só, a última letra ficava sozinha embaixo
            SelectionContainer { Text(s.code.split('-').chunked(4).joinToString("\n") { it.joinToString("-") }, style = MaterialTheme.typography.titleMedium, fontFamily = FontFamily.Monospace) }
            Text("Os dois na mesma rede. O código serve uma vez e espera 10 minutos por alguém.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            OutlinedButton(onClick = { s.close(); sender = null; status = ""; part = null }, modifier = Modifier.fillMaxWidth()) { Text("Cancelar") }
        }
        packed?.let { PackNotice(it) }
        part?.takeIf { sender != null }?.let { v -> LinearProgressIndicator(progress = { v }, modifier = Modifier.fillMaxWidth()) }
        if (working) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (status.isNotEmpty()) Text(status, style = MaterialTheme.typography.bodyLarge)
    }
}

/** O que o pacote NÃO leva, ou leva desatualizado: dito antes de alguém confiar nele. */
@Composable
private fun PackNotice(p: Continuity.Packed) {
    p.warning?.let { Text("Atenção: na última vez, o app não conseguiu guardar a sessão ($it). O que estava aberto na tela dele pode não ir.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error) }
    if (p.left.isNotEmpty()) Text("${p.left.size} ${if (p.left.size == 1) "item não pôde" else "itens não puderam"} ser copiado${if (p.left.size == 1) "" else "s"}: " + p.left.take(3).joinToString("; ") { (where, why) -> "$where ($why)" } + if (p.left.size > 3) "…" else ".", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
}

/** Receber: o código do outro aparelho, digitado ou lido pela câmera. O que chega passa pela tela de importação, como qualquer arquivo. */
@Composable
fun ReceiveScreen(onBack: () -> Unit, onFile: (File, String) -> Unit, onUris: (List<android.net.Uri>) -> Unit) {
    val c = LocalContext.current
    val scope = rememberCoroutineScope()
    var code by rememberSaveable { mutableStateOf("") }
    var status by remember { mutableStateOf("") }
    var working by remember { mutableStateOf(false) }
    var part by remember { mutableStateOf<Pair<Long, Long>?>(null) }
    val stop = remember { java.util.concurrent.atomic.AtomicBoolean() }
    DisposableEffect(Unit) { onDispose { stop.set(true) } }

    fun receive(text: String) {
        code = text; working = true; status = "Recebendo…"; stop.set(false)
        scope.launch {
            val out = File(File(c.cacheDir, "continuidade").apply { mkdirs() }, "recebido-${System.nanoTime()}.${Continuity.EXTENSION}")
            runCatching { withContext(Dispatchers.IO) { Pairing.receive(text, out, stop::get, { scope.launch { status = if (it == "retry") "A conexão caiu. Tentando continuar de onde parou…" else "Recebendo…" } }) { got, all -> if (got == all || got - (part?.first ?: 0) > all / 200) part = got to all } } }
                .onSuccess { status = ""; onFile(out, "recebido.${Continuity.EXTENSION}") }.onFailure { status = if (stop.get()) "" else it.message ?: "Não foi possível receber" }
            working = false; part = null
        }
    }
    val scan = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r -> r.data?.getStringExtra(CameraActivity.EXTRA_TEXT)?.takeIf { r.resultCode == Activity.RESULT_OK }?.let { receive(it) } }
    fun openCamera() = scan.launch(Intent(c, CameraActivity::class.java).putExtra(CameraActivity.EXTRA_MODE, "scan").putExtra(CameraActivity.EXTRA_FORMATS, "[\"qr\"]").putExtra(CameraActivity.EXTRA_TITLE, "Aponte para o código do outro aparelho"))
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> if (ok) openCamera() else status = "Sem a câmera, digite o código." }

    val browser = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val got = ActivityResultContracts.OpenMultipleDocuments().parseResult(r.resultCode, r.data)
        if (got.isNotEmpty()) onUris(got)
    }

    StepPage("Receber de outro aparelho", onBack) {
        GroupTitle("De um celular ou computador sem o Quil")
        Text("Este aparelho mostra um endereço. Abra-o no navegador do outro e envie um app, qualquer arquivo ou o código que a IA escreveu.", style = MaterialTheme.typography.bodyLarge)
        Button(enabled = !working, onClick = { browser.launch(Intent(c, com.santiovox.quilproduction.ReceiveFilesActivity::class.java).putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)) }, modifier = Modifier.fillMaxWidth()) { Text("Receber pelo navegador") }
        GroupTitle("De outro aparelho com o Quil")
        Text("Traz o app com os dados. No aparelho de origem, abra os detalhes do app e toque em Continuar em outro aparelho.", style = MaterialTheme.typography.bodyLarge)
        if (c.packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_CAMERA_ANY)) Button(enabled = !working, onClick = { ask.launch(Manifest.permission.CAMERA) }, modifier = Modifier.fillMaxWidth()) { Text("Ler o código com a câmera") }
        OutlinedTextField(code, { code = it }, label = { Text("Código") }, enabled = !working, isError = code.filter { it.isLetterOrDigit() }.length >= 32 && Pairing.decode(code) == null, keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters, autoCorrectEnabled = false), modifier = Modifier.fillMaxWidth())
        OutlinedButton(enabled = !working && Pairing.decode(code) != null, onClick = { receive(code) }, modifier = Modifier.fillMaxWidth()) { Text("Receber") }
        val p = part
        if (p != null) {
            LinearProgressIndicator(progress = { (p.first.toDouble() / p.second).toFloat() }, modifier = Modifier.fillMaxWidth())
            Text("${p.first / 1_048_576} de ${p.second / 1_048_576} MB", style = MaterialTheme.typography.bodyMedium)
        } else if (working) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (working) OutlinedButton(onClick = { stop.set(true) }, modifier = Modifier.fillMaxWidth()) { Text("Cancelar") }
        if (status.isNotEmpty()) Text(status, style = MaterialTheme.typography.bodyLarge)
    }
}

/** Na revisão da importação: de onde veio, o que falta aqui e como fica em relação ao que já existe. */
@Composable
fun IncomingNotice(staged: StagedImport) {
    val i = staged.incoming ?: return
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("Vem de ${i.fromName}, ${DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT, PT).format(Date(i.at))}" + if (i.hasSession) ", com a sessão." else ".", style = MaterialTheme.typography.titleSmall)
        when (i.relation) {
            Relation.NEW -> Unit
            Relation.SAME -> Text("É igual ao que já está aqui.")
            Relation.FORWARD -> Text("É a continuação do que está aqui. A versão de agora fica guardada em Versões, nos detalhes do app.")
            Relation.BEHIND -> Text("O que está aqui é mais novo. Guardar como cópia não mexe nele.")
            Relation.CONFLICT -> Text("Este app mudou nos dois aparelhos. Guardar como cópia mantém as duas versões; atualizar troca a daqui, que continua em Versões.")
        }
        if (i.people.isNotEmpty()) Text("Traz o trabalho de ${i.people.joinToString(", ")}. Cada pessoa continua o seu quando entrar no app.")
        if (i.left.isNotEmpty()) Text("${i.left.size} ${if (i.left.size == 1) "item do navegador de lá não veio" else "itens do navegador de lá não vieram"}: " + i.left.take(3).joinToString("; ") { (where, why) -> "$where ($why)" } + ".", color = MaterialTheme.colorScheme.error)
        if (i.missing.isNotEmpty()) Text("Este aparelho não tem: ${i.missing.joinToString(", ") { Continuity.NAMES[it] ?: it }}. O app abre, e as partes que usam isso não funcionam.")
        if (i.weaker) Text("Este aparelho é mais simples que o de origem. O app recebe os limites daqui para se ajustar.")
        Text("Nenhuma permissão veio junto.", color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
