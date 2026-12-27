@file:OptIn(ExperimentalMaterial3Api::class)

package com.santiovox.quilproduction.ui

import android.graphics.BitmapFactory
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import com.santiovox.quilproduction.container
import com.santiovox.quilproduction.runtime.Shortcuts
import kotlinx.coroutines.launch
import com.santiovox.quilproduction.data.AppEntity
import com.santiovox.quilproduction.importer.ImportState
import com.santiovox.quilproduction.importer.ImportViewModel
import com.santiovox.quilproduction.importer.ModeChoice
import com.santiovox.quilproduction.importer.StagedImport
import com.santiovox.quilproduction.permissions.QuilPermission

@Composable
fun ImportScreen(vm: ImportViewModel, onClose: () -> Unit, onOpen: (String) -> Unit, onPick: () -> Unit) {
    val state by vm.state.collectAsStateWithLifecycle()
    BackHandler(enabled = state !is ImportState.Installing) { vm.reset(); onClose() }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(if (state is ImportState.Done) "Pronto" else "Importar app") },
                navigationIcon = {
                    IconButton(onClick = { vm.reset(); onClose() }, enabled = state !is ImportState.Installing) {
                        Icon(QIcons.ArrowLeft, contentDescription = "Voltar")
                    }
                },
            )
        },
    ) { padding ->
        val modifier = Modifier.padding(padding).fillMaxSize().arrival()
        when (val s = state) {
            // o Android encerrou o Quil com a importação à espera, ou alguém chegou aqui sem arquivo
            ImportState.Idle -> Column(modifier, Arrangement.Center, Alignment.CenterHorizontally) {
                Blank(QIcons.Upload, "Nenhum arquivo aberto", "Escolha um HTML, um ZIP, um projeto ou um programa. O Quil reconhece o tipo e mostra o que ele pede antes de instalar.") { androidx.compose.material3.Button(onPick) { Text("Escolher arquivo") } }
            }
            ImportState.Staging, ImportState.Installing -> Column(modifier, Arrangement.Center, Alignment.CenterHorizontally) {
                CircularProgressIndicator(Modifier.size(88.dp), strokeWidth = 6.dp)
                Spacer(Modifier.height(20.dp))
                Text(if (s == ImportState.Staging) "Lendo o arquivo…" else "Instalando…", style = MaterialTheme.typography.titleMedium)
            }
            is ImportState.Error -> Column(modifier.verticalScroll(rememberScrollState()), Arrangement.Center, Alignment.CenterHorizontally) {
                Blank(QIcons.TriangleAlert, "Não deu para importar", s.message) { Button(onClick = { vm.reset(); onClose() }, modifier = Modifier.firstFocus()) { Text("Voltar") } }
            }
            is ImportState.AskPassword -> PasswordAsk(s.name, s.wrong, modifier, onCancel = { vm.reset(); onClose() }) { vm.password(it) }
            is ImportState.PickLanguage -> LanguagePick(s.choice, modifier) { vm.pickLanguage(it) }
            is ImportState.Done -> {
                val context = LocalContext.current
                val scope = rememberCoroutineScope()
                val done by produceState<AppEntity?>(null, s.appId) { value = context.container.repository.get(s.appId) }
                Column(modifier.verticalScroll(rememberScrollState()).padding(24.dp), Arrangement.Center, Alignment.CenterHorizontally) {
                    Ring(1f, size = 128.dp, thickness = 6.dp) { done?.let { AppIcon(it, size = 72.dp) } }
                    Spacer(Modifier.height(20.dp))
                    Text(s.name, style = MaterialTheme.typography.headlineSmall, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                    Spacer(Modifier.height(4.dp))
                    Text(if (s.updated) "App atualizado" else "App instalado", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (s.unguarded) { Spacer(Modifier.height(16.dp)); Notice("A versão anterior não pôde ser guardada, em geral por falta de espaço. Não há como voltar para ela.", bad = true) }
                    Spacer(Modifier.height(24.dp))
                    Button(onClick = { onOpen(s.appId); vm.reset(); onClose() }, modifier = Modifier.firstFocus()) { Text("Abrir agora") }
                    if (Shortcuts.canPin(context)) {
                        Spacer(Modifier.height(8.dp))
                        OutlinedButton(onClick = {
                            scope.launch {
                                val repo = context.container.repository
                                repo.get(s.appId)?.let { pinWithFeedback(context, repo, it) }
                            }
                        }) { Text("Fixar na tela inicial") }
                    }
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(onClick = { vm.reset(); onClose() }) { Text("Concluir") }
                }
            }
            is ImportState.Review -> Review(s, vm, modifier, onClose, onOpen)
        }
    }
}

@Composable
private fun Review(s: ImportState.Review, vm: ImportViewModel, modifier: Modifier, onClose: () -> Unit, onOpen: (String) -> Unit) {
    val staged = s.staged
    val req = staged.request
    val existing = staged.existing

    Column(modifier) {
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Header(staged)
            IncomingNotice(staged)

            if (!req.hasManifest) {
                Notice("Este arquivo não tem manifesto quil+json. Ele começa sem NENHUMA permissão: o Quil pergunta antes de liberar " +
                    "internet, câmera, arquivos ou outro recurso. Exceção conhecida, no WebView: o WebRTC e a conexão antecipada não passam pela permissão de internet.")
            }
            staged.blockers.forEach { Notice("Não dá para instalar: $it") }
            if (staged.signerChanged && s.mode == ModeChoice.UPDATE) {
                Notice(
                    "ATENÇÃO: o app instalado foi assinado por outra chave" +
                        (if (req.signer.isEmpty()) " e este arquivo NÃO tem assinatura." else ".") +
                        " Pode ser outra pessoa se passando pelo autor. Atualize só se tiver certeza da origem.",
                )
            }
            staged.warnings.forEach { Notice(it, mild = true) }

            val sensitive = setOf("storage.files", "camera", "microphone", "location")
            if ("network.internet" in s.grants && s.grants.any { it in sensitive }) {
                Notice(
                    "Combinação sensível: com Internet liberada, este app pode ENVIAR para fora tudo o que ele acessar " +
                        "(arquivos que você escolher, fotos, áudio, localização). Deixe ligado só o que você usa e confia.",
                    mild = true,
                )
            }

            if (existing != null) UpdateChoice(staged, existing, s.mode) { vm.setMode(it) }

            if (staged.identical && existing != null) {
                Notice("Este mesmo arquivo já está instalado (conteúdo idêntico).", mild = true)
            }

            if (req.declaredPermissions.isNotEmpty() || staged.unknownPermissions.isNotEmpty()) {
                GroupTitle("O que este app pode precisar")
                Text(
                    "Nada é liberado automaticamente. Quando o app usar algo, o Quil pergunta na hora (permitir sempre, só desta vez ou negar). Ligue aqui só o que você já quer liberar.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                req.declaredPermissions.mapNotNull { QuilPermission.fromId(it) }.forEach { perm ->
                    PermissionRow(
                        perm = perm,
                        checked = perm.id in s.grants,
                        isNew = existing != null && s.mode == ModeChoice.UPDATE && perm.id !in existing.declaredPermissions,
                        onToggle = { vm.toggle(perm.id) },
                    )
                }
                if (staged.unknownPermissions.isNotEmpty()) {
                    Text(
                        "Pedidos que o Quil não conhece (serão ignorados): ${staged.unknownPermissions.joinToString(", ")}",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(
                    "Você pode mudar isso depois, a qualquer momento, nos detalhes do app (Permitir, Perguntar ou Negar). O Android ainda pergunta de novo na primeira vez que o app usar câmera, microfone, localização ou sensores do corpo.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Text(
                "Arquivo: ${formatSize(req.sizeBytes)} · SHA-256 ${req.sha256.take(12)}…",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (req.hasManifest && req.declaredPermissions.isEmpty()) Text("Este app não pede nenhuma permissão.", style = MaterialTheme.typography.bodyMedium)
            Text(
                (if (req.developer.isNotEmpty()) "Autor declarado: ${req.developer}\n" else "") +
                    (if (req.signer.isEmpty()) "Sem assinatura de pacote." else "Assinatura válida · chave ${req.signer.take(23)}…"),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Row(Modifier.fillMaxWidth().padding(20.dp, 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(onClick = { vm.reset(); onClose() }, modifier = Modifier.weight(1f)) { Text("Cancelar") }
            if (staged.identical && existing != null) {
                Button(onClick = { onOpen(existing.id); vm.reset(); onClose() }, modifier = Modifier.weight(1f)) { Text("Abrir o instalado") }
            } else {
                Button(onClick = { vm.install() }, enabled = staged.blockers.isEmpty(), modifier = Modifier.weight(1f)) {
                    Text(if (s.mode == ModeChoice.UPDATE) "Atualizar" else "Instalar")
                }
            }
        }
    }
}

@Composable
private fun Header(staged: StagedImport) {
    val req = staged.request
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        // AppIcon espera uma AppEntity; monta uma de pré-visualização só para desenhar a letra/ícone.
        val preview = AppEntity(
            id = "preview", manifestId = req.manifestId, name = req.name, version = req.version, description = req.description,
            hasManifest = req.hasManifest, hasIcon = false, declaredPermissions = emptySet(), grantedPermissions = emptySet(),
            sha256 = req.sha256, sizeBytes = req.sizeBytes, utf8 = req.utf8, installedAt = 0, updatedAt = 0, lastOpenedAt = null,
        )
        val png = req.iconPng
        if (png != null) PreviewIcon(png) else AppIcon(preview, size = 64.dp)
        Column {
            Text(req.name, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            Text(
                if (req.version == "-") "sem versão" else "versão ${req.version}",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (req.hasManifest) Text("id: ${req.manifestId}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    if (req.description.isNotBlank()) Text(req.description, style = MaterialTheme.typography.bodyMedium)
}

/** Ícone vindo do manifesto, ainda em quarentena (por isso não passa pelo AppIcon, que lê do disco). */
@Composable
private fun PreviewIcon(png: ByteArray) {
    val bmp = remember(png) { BitmapFactory.decodeByteArray(png, 0, png.size)?.asImageBitmap() }
    if (bmp != null) {
        Image(bmp, contentDescription = null, modifier = Modifier.size(64.dp).clip(RoundedCornerShape(16.dp)))
    }
}

@Composable
private fun UpdateChoice(staged: StagedImport, existing: AppEntity, mode: ModeChoice, onMode: (ModeChoice) -> Unit) {
    Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            val inc = staged.incoming
            Text(if (inc != null) "Este projeto já está neste aparelho" else "Já existe um app com este id", style = MaterialTheme.typography.titleSmall)
            if (inc != null) {
                ModeOption("Atualizar o daqui", "Troca o app, os dados e a sessão. O que está aqui agora vai para Versões.", mode == ModeChoice.UPDATE) { onMode(ModeChoice.UPDATE) }
                ModeOption("Guardar como cópia", "Os dois ficam, cada um com os seus dados.", mode == ModeChoice.COPY) { onMode(ModeChoice.COPY) }
                return@Column
            }
            Text(
                "Instalado: ${existing.name} (${if (existing.version == "-") "sem versão" else "v${existing.version}"})  →  Novo: ${staged.request.name} (${if (staged.request.version == "-") "sem versão" else "v${staged.request.version}"})",
                style = MaterialTheme.typography.bodySmall,
            )
            ModeOption("Atualizar o app existente", "O novo código passa a ter acesso aos dados do app atual (localStorage, IndexedDB…). Atualize só se você confia neste arquivo.", mode == ModeChoice.UPDATE) { onMode(ModeChoice.UPDATE) }
            ModeOption("Instalar como app separado", "Dados e permissões novos e isolados. O app atual não é tocado.", mode == ModeChoice.COPY) { onMode(ModeChoice.COPY) }
        }
    }
}

@Composable
private fun ModeOption(title: String, subtitle: String, selected: Boolean, onSelect: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().selectable(selected = selected, role = Role.RadioButton, onClick = onSelect).padding(vertical = 4.dp),
        verticalAlignment = Alignment.Top,
    ) {
        RadioButton(selected = selected, onClick = null, modifier = Modifier.padding(top = 2.dp, end = 10.dp))
        Column {
            Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
internal fun PermissionRow(perm: QuilPermission, checked: Boolean, isNew: Boolean = false, onToggle: () -> Unit) {
    Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainer) {
        Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            PermissionBadge(perm)
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Text(perm.title, style = MaterialTheme.typography.titleMedium)
                if (isNew) Text("Não pedia na versão anterior", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                Text(perm.description, Modifier.padding(vertical = 4.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                RiskTag(perm.risk)
                Text(
                    if (checked) "Permitida desde já" else "O Quil perguntará quando o app usar",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (checked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondary,
                )
            }
            Switch(checked = checked, onCheckedChange = { onToggle() })
        }
    }
}

@Composable
private fun Notice(text: String, mild: Boolean = false) = Notice(text, Modifier, if (mild) QIcons.Info else QIcons.TriangleAlert, bad = !mild)

internal fun formatSize(bytes: Long): String = when {
    bytes >= 1L shl 20 -> "%.1f MB".format(bytes / (1024.0 * 1024.0))
    bytes >= 1L shl 10 -> "%.0f KB".format(bytes / 1024.0)
    else -> "$bytes B"
}

/** Senha de um .zip, .7z importado: vale só para esta importação. */
@Composable
private fun PasswordAsk(name: String, wrong: Boolean, modifier: Modifier, onCancel: () -> Unit, onPassword: (String) -> Unit) {
    var text by remember { mutableStateOf("") }; var show by remember { mutableStateOf(false) }
    Column(modifier.padding(24.dp).verticalScroll(rememberScrollState()), Arrangement.Center) {
        Text("Este arquivo tem senha", style = MaterialTheme.typography.titleLarge)
        Spacer(Modifier.height(4.dp))
        Text(name, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(16.dp))
        androidx.compose.material3.OutlinedTextField(
            text, { text = it }, Modifier.fillMaxWidth(), label = { Text("Senha") }, singleLine = true, isError = wrong,
            supportingText = { Text(if (wrong) "A senha não abriu o arquivo. Confira maiúsculas e tente de novo." else "O Quil usa a senha só agora e não a guarda.") },
            visualTransformation = if (show) androidx.compose.ui.text.input.VisualTransformation.None else androidx.compose.ui.text.input.PasswordVisualTransformation(),
            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Password, imeAction = androidx.compose.ui.text.input.ImeAction.Done),
            keyboardActions = androidx.compose.foundation.text.KeyboardActions(onDone = { if (text.isNotEmpty()) onPassword(text) }),
            trailingIcon = { androidx.compose.material3.TextButton({ show = !show }) { Text(if (show) "Ocultar" else "Mostrar") } },
        )
        Spacer(Modifier.height(16.dp))
        androidx.compose.foundation.layout.Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button({ onPassword(text) }, enabled = text.isNotEmpty()) { Text("Abrir") }
            OutlinedButton(onCancel) { Text("Cancelar") }
        }
    }
}
