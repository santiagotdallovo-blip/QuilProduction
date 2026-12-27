@file:OptIn(ExperimentalLayoutApi::class)

package com.santiovox.quilproduction.ui

import android.app.Activity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.santiovox.quilproduction.accounts.LoginAnswer
import com.santiovox.quilproduction.accounts.LoginRequest
import com.santiovox.quilproduction.accounts.NewProfile
import com.santiovox.quilproduction.accounts.QuilProfiles
import com.santiovox.quilproduction.container
import com.santiovox.quilproduction.runtime.AuthModule
import com.santiovox.quilproduction.runtime.BridgeException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val FACES = listOf("🙂", "😎", "🦊", "🐼", "🌻", "🚀", "🎮", "🎧", "⚽", "👑", "🐱", "🌙")

private fun lockLabel(lock: String) = when (lock) { "device" -> "Digital ou bloqueio do aparelho"; "pin" -> "PIN só deste perfil"; else -> "Sem bloqueio" }

/** O que o usuário preenche ao criar ou editar um perfil. */
private class ProfileDraft(name: String = "", emoji: String = FACES[0], lock: String = "none") {
    var name by mutableStateOf(name)
    var emoji by mutableStateOf(emoji)
    var lock by mutableStateOf(lock)
    var pin by mutableStateOf("")
}

@Composable
private fun PinField(value: String, label: String, onChange: (String) -> Unit) {
    OutlinedTextField(
        value, { onChange(it.filter(Char::isDigit).take(12)) }, Modifier.fillMaxWidth(), label = { Text(label) }, singleLine = true,
        visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
    )
}

@Composable
private fun ProfileForm(d: ProfileDraft, deviceLock: Boolean, pinHint: String) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        OutlinedTextField(d.name, { d.name = it.take(40) }, Modifier.fillMaxWidth(), label = { Text("Nome") }, singleLine = true)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            FACES.forEach { f ->
                Box(
                    Modifier.size(48.dp).clip(CircleShape).background(if (f == d.emoji) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant)
                        .selectable(selected = f == d.emoji, role = Role.RadioButton, onClick = { d.emoji = f }),
                    contentAlignment = Alignment.Center,
                ) { Text(f, style = MaterialTheme.typography.titleLarge) }
            }
        }
        Text("Quem pode entrar com este perfil", style = MaterialTheme.typography.titleSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            QuilProfiles.LOCKS.filter { it != "device" || deviceLock }.forEach { l -> FilterChip(selected = l == d.lock, onClick = { d.lock = l }, label = { Text(lockLabel(l)) }) }
        }
        if (d.lock == "pin") PinField(d.pin, pinHint) { d.pin = it }
    }
}

/** Entrada de um app (`Quil.login`): escolher um perfil do Quil ou criar um, sem sair do app. */
@Composable
fun LoginDialog(req: LoginRequest) {
    var creating by remember(req) { mutableStateOf(req.profiles.isEmpty()) }
    var selected by remember(req) { mutableStateOf(req.selected ?: req.profiles.firstOrNull()?.id) }
    var pin by remember(req) { mutableStateOf("") }
    var keep by rememberSaveable { mutableStateOf(true) }
    val draft = remember(req.profiles.isEmpty()) { ProfileDraft() } // continua preenchido se a criação voltar com erro
    val profile = req.profiles.firstOrNull { it.id == selected }
    val ready = if (creating) draft.name.isNotBlank() && (draft.lock != "pin" || draft.pin.length >= 4) else profile != null && (profile.lock != "pin" || pin.length >= 4)
    val sure = rememberDeliberate(req)
    AlertDialog(
        onDismissRequest = { req.answer.complete(null) },
        title = { Text(if (req.onlyUnlock) "Confirme que é você" else "Entrar em «${req.appName}»") },
        text = {
            Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (!req.onlyUnlock) Text("O app recebe só o nome, a figura e um código que vale apenas nele. O perfil fica neste aparelho.", style = MaterialTheme.typography.bodyMedium)
                req.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
                if (creating) ProfileForm(draft, req.deviceLock, "PIN de 4 a 12 números")
                else {
                    req.profiles.forEach { p ->
                        Row(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).selectable(selected = p.id == selected, role = Role.RadioButton, onClick = { selected = p.id; pin = "" }).padding(8.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Text(p.emoji, style = MaterialTheme.typography.headlineSmall)
                            Column(Modifier.weight(1f)) {
                                Text(p.name, style = MaterialTheme.typography.titleMedium)
                                if (p.lock != "none") Text(lockLabel(p.lock), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            if (!req.onlyUnlock) RadioButton(selected = p.id == selected, onClick = null)
                        }
                    }
                    if (profile?.lock == "pin") PinField(pin, "PIN de ${profile.name}") { pin = it }
                }
                if (!req.onlyUnlock) {
                    if (req.profiles.isNotEmpty()) TextButton(onClick = { creating = !creating }) { Text(if (creating) "Usar um perfil que já existe" else "Criar outro perfil") }
                    Row(Modifier.fillMaxWidth().toggleable(value = keep, role = Role.Checkbox, onValueChange = { keep = it }).padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = keep, onCheckedChange = null)
                        Text("Manter conectado neste app", Modifier.padding(start = 8.dp), style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = ready, modifier = Modifier.deliberate(sure), onClick = {
                sure { req.answer.complete(if (creating) LoginAnswer(null, NewProfile(draft.name, draft.emoji, draft.lock, draft.pin), "", keep) else LoginAnswer(selected, null, pin, keep)) }
            }) { Text(if (req.onlyUnlock) "Confirmar" else "Entrar") }
        },
        dismissButton = { TextButton(onClick = { req.answer.complete(null) }) { Text("Cancelar") } },
    )
}

/** Ajustes → Perfis do Quil: quem usa este aparelho e em que apps está conectado. */
@Composable
fun ProfilesSection() {
    val c = LocalContext.current
    val scope = rememberCoroutineScope()
    var version by remember { mutableIntStateOf(0) }
    val profiles = remember(version, QuilProfiles.generation) { QuilProfiles.list(c) }
    val secure = remember(version) { QuilProfiles.deviceSecure(c) }
    var editing by remember { mutableStateOf<QuilProfiles.Profile?>(null) }
    var creating by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf<QuilProfiles.Profile?>(null) }
    var error by remember { mutableStateOf<String?>(null) }

    // Android 8 e 9: a confirmação do aparelho é uma tela à parte
    var waiting by remember { mutableStateOf<CompletableDeferred<Boolean>?>(null) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { waiting?.complete(it.resultCode == Activity.RESULT_OK) }
    suspend fun device(title: String): Boolean = AuthModule.askFrom(c as Activity, title, "Quil Production") { i -> CompletableDeferred<Boolean>().also { waiting = it; launcher.launch(i) }.await() }

    GroupTitle("Perfis do Quil")
    Group {
        profiles.forEach { p ->
            val apps = remember(version, QuilProfiles.generation, p.id) { QuilProfiles.appsOf(c, p.id).map { it to (c.container.registry.get(it)?.name ?: it) } }
            Row(Modifier.padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Text(p.emoji, style = MaterialTheme.typography.headlineSmall)
                Column(Modifier.weight(1f)) {
                    Text(p.name, style = MaterialTheme.typography.bodyLarge)
                    Text(lockLabel(p.lock) + if (apps.isEmpty()) "" else " · conectado em ${apps.joinToString { it.second }}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                val actions = listOfNotNull(RowAction("Editar", QIcons.Pencil) { error = null; editing = p }, if (apps.isNotEmpty()) RowAction("Sair dos apps", QIcons.LogOut) { apps.forEach { QuilProfiles.signOut(c, it.first) }; version++ } else null, RowAction("Apagar", QIcons.Trash2) { removing = p })
                RowMenu(p.name, *actions.toTypedArray())
            }
        }
        Line("Criar perfil", icon = QIcons.Plus, note = if (profiles.isEmpty()) "Para entrar nos apps sem criar conta em lugar nenhum. Cada app vê um código diferente para o mesmo perfil." else null, onClick = { error = null; creating = true })
    }

    if (creating || editing != null) {
        val old = editing
        val draft = remember(old, creating) { if (old == null) ProfileDraft() else ProfileDraft(old.name, old.emoji, old.lock) }
        var currentPin by remember(old) { mutableStateOf("") }
        val close = { creating = false; editing = null }
        AlertDialog(
            onDismissRequest = close,
            title = { Text(if (old == null) "Novo perfil" else "Editar perfil") },
            text = {
                Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
                    if (old?.lock == "pin") PinField(currentPin, "PIN atual de ${old.name}") { currentPin = it }
                    ProfileForm(draft, secure, if (old?.lock == "pin") "Novo PIN (vazio mantém o atual)" else "PIN de 4 a 12 números")
                }
            },
            confirmButton = {
                TextButton(enabled = draft.name.isNotBlank(), onClick = {
                    scope.launch {
                        error = try {
                            if (old?.lock == "pin" && !withContext(Dispatchers.Default) { QuilProfiles.checkPin(c, old.id, currentPin) }) throw BridgeException("auth_failed", "PIN atual incorreto")
                            if ((old?.lock == "device" || draft.lock == "device") && !device("Confirme para mudar o perfil")) throw BridgeException("cancelled", "A confirmação do aparelho foi cancelada")
                            val same = old != null && old.lock == draft.lock && (draft.lock != "pin" || draft.pin.isEmpty())
                            withContext(Dispatchers.Default) {
                                if (old == null) QuilProfiles.create(c, NewProfile(draft.name, draft.emoji, draft.lock, draft.pin))
                                else QuilProfiles.update(c, old.id, draft.name, draft.emoji, if (same) null else draft.lock, draft.pin)
                            }
                            close(); version++; null
                        } catch (e: BridgeException) { e.message }
                    }
                }) { Text("Salvar") }
            },
            dismissButton = { TextButton(onClick = close) { Text("Cancelar") } },
        )
    }
    removing?.let { p ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text("Apagar o perfil ${p.name}?") },
            text = { Text("Ele sai de todos os apps e o código que cada app conhecia não volta, nem criando outro com o mesmo nome. Os dados que os apps guardaram continuam neles.") },
            confirmButton = { TextButton(onClick = { QuilProfiles.remove(c, p.id); removing = null; version++ }) { Text("Apagar") } },
            dismissButton = { TextButton(onClick = { removing = null }) { Text("Cancelar") } },
        )
    }
}
