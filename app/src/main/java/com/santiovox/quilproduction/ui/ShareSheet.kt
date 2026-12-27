package com.santiovox.quilproduction.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.content.IntentCompat
import com.santiovox.quilproduction.RunnerActivity
import com.santiovox.quilproduction.container
import com.santiovox.quilproduction.data.AppEntity
import com.santiovox.quilproduction.runtime.ShareInbox
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** O que outro app do Android mandou pelo menu Compartilhar. */
class Incoming(val title: String, val text: String, val uris: List<Uri>, val mimes: List<String>) {
    companion object {
        fun from(c: Context, i: Intent): Incoming {
            val uris = if (i.action == Intent.ACTION_SEND_MULTIPLE) IntentCompat.getParcelableArrayListExtra(i, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
                else listOfNotNull(IntentCompat.getParcelableExtra(i, Intent.EXTRA_STREAM, Uri::class.java) ?: i.clipData?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.uri)
            val text = i.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString().orEmpty()
            return Incoming(i.getStringExtra(Intent.EXTRA_SUBJECT) ?: i.getStringExtra(Intent.EXTRA_TITLE).orEmpty(), text, uris, uris.map { runCatching { c.contentResolver.getType(it) }.getOrNull() ?: i.type ?: "*/*" })
        }
    }
}

/** Apps que aceitam tudo o que veio. */
fun receivers(apps: List<AppEntity>, inc: Incoming): List<AppEntity> = apps.filter { it.integration.isNotEmpty() && it.links.accepts(inc.mimes, inc.text.isNotBlank()) }

/** Entrega e abre o app. Um site PWA que recebe por endereço (GET) abre a página dele com os parâmetros preenchidos. */
suspend fun deliverShare(c: Context, app: AppEntity, inc: Incoming) {
    val share = app.links.share
    if (share != null && share.url.isNotEmpty() && inc.uris.isEmpty()) {
        val b = Uri.parse("https://x" + share.url).buildUpon()
        share.params["title"]?.let { b.appendQueryParameter(it, inc.title) }
        // quem manda um endereço costuma mandá-lo como texto: vai para o campo de endereço quando o site tem um
        val link = inc.text.trim().takeIf { it.matches(Regex("https?://\\S+")) && "url" in share.params }
        if (link != null) b.appendQueryParameter(share.params.getValue("url"), link)
        share.params["text"]?.let { if (link == null) b.appendQueryParameter(it, inc.text) }
        val u = b.build()
        c.startActivity(RunnerActivity.intent(c, app.id).putExtra(RunnerActivity.EXTRA_LAUNCH_URL, (u.encodedPath ?: "/") + (u.encodedQuery?.let { "?$it" } ?: "")))
        return
    }
    val error = withContext(Dispatchers.IO) { runCatching { ShareInbox.receive(c, app, inc.title, inc.text, inc.uris) }.exceptionOrNull() }
    if (error != null) { Toast.makeText(c, "Não foi possível enviar: ${error.message}", Toast.LENGTH_LONG).show(); return }
    c.container.audit.log(app.id, "share", "recebido do menu Compartilhar: ${inc.uris.size} arquivo(s)")
    c.startActivity(RunnerActivity.intent(c, app.id).putExtra(RunnerActivity.EXTRA_LAUNCH_ACTION, "share"))
}

/** "Enviar para qual app?" — só aparece quando algum app do Quil aceita o que veio; importar como app novo continua sempre disponível. */
@Composable
fun ShareSheet(apps: List<AppEntity>, inc: Incoming, onPick: (AppEntity) -> Unit, onImport: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Enviar para") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(if (inc.uris.isEmpty()) inc.text.take(120) else if (inc.uris.size == 1) "1 arquivo" else "${inc.uris.size} arquivos", style = MaterialTheme.typography.bodyMedium, maxLines = 3)
                LazyColumn(Modifier.heightIn(max = 320.dp)) {
                    items(apps, key = { it.id }) { a ->
                        Row(Modifier.fillMaxWidth().clickable { onPick(a) }.padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            AppIcon(a, size = 40.dp)
                            Text(a.name, style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onImport) { Text("Importar no Quil") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } },
    )
}
