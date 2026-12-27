package com.santiovox.quilproduction.runtime

import android.Manifest
import android.os.Build
import android.util.Base64
import androidx.core.content.FileProvider
import com.santiovox.quilproduction.permissions.PermState
import com.santiovox.quilproduction.permissions.QuilPermission
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.UUID

/** Parâmetros de um pedido HTTP vindos do JavaScript (fetch e fluxo usam o mesmo formato). */
object HttpRequests {
    fun parse(params: JSONObject): HttpRequestSpec {
        val headers = LinkedHashMap<String, String>()
        params.optJSONObject("headers")?.let { h -> h.keys().forEach { k -> (h.opt(k) as? String)?.let { v -> headers[k] = v } } }
        val body = if (params.has("body") && !params.isNull("body")) {
            val raw = params.optString("body", "")
            if (params.optString("bodyEncoding", "utf8") == "base64") Base64.decode(raw, Base64.DEFAULT) else raw.toByteArray(Charsets.UTF_8)
        } else null
        return HttpRequestSpec(
            url = params.optString("url", ""),
            method = params.optString("method", "GET"),
            headers = headers,
            body = body,
            timeoutMs = params.optLong("timeout", 30_000),
            redirect = params.optString("redirect", "follow").takeIf { it in setOf("follow", "manual", "error") } ?: "follow",
        )
    }
}

/** Métodos expostos em `window.Quil`. Cada um declara a permissão que exige; o dispatcher a confere (e pergunta, se preciso). */
object BridgeMethods {
    const val SDK_VERSION = "4.13.0"
    const val MAX_WRITE_CHARS = 760_000 // ~560 KB de dados por pedaço

    fun build(): Map<String, BridgeMethod> {
        val m = LinkedHashMap<String, BridgeMethod>()
        core(m)
        FsModule.register(m)
        SqlModule.register(m)
        NetModule.register(m)
        ServerModule.register(m)
        SensorsModule.register(m)
        DeviceModule.register(m)
        TermuxModule.register(m)
        GnssModule.register(m)
        TermuxInternal.register(m)
        LinuxDistro.register(m)
        ShellModule.register(m)
        NativeRuntimeModule.register(m)
        DiagnosticsModule.register(m)
        SshModule.register(m)
        LauncherModule.register(m)
        ControlCenterModule.register(m)
        AppWidgetsModule.register(m)
        OverlayModule.register(m)
        TouchModule.register(m)
        DisplayModule.register(m)
        CustomizationModule.register(m)
        LinuxModule.register(m)
        LlmModule.register(m)
        HardwareModule.register(m)
        com.santiovox.quilproduction.accounts.AccountsModule.register(m)
        com.santiovox.quilproduction.accounts.QuilProfiles.register(m)
        MediaSessions.register(m)
        CryptoModule.register(m)
        SecretsModule.register(m)
        ArchiveModule.register(m)
        TransferModule.register(m)
        AuthModule.register(m)
        LocationModule.register(m)
        ContactsModule.register(m)
        CalendarModule.register(m)
        SystemModule.register(m)
        MediaModule.register(m)
        SpeechModule.register(m)
        VoiceModule.register(m)
        SchedulerModule.register(m)
        ShareInbox.register(m)
        PipModule.register(m)
        Forge.register(m)
        Morph.register(m)
        Continuity.register(m)
        com.santiovox.quilproduction.games.Compat.register(m)
        com.santiovox.quilproduction.perf.PerfHub.register(m)
        IpcModule.register(m)
        com.santiovox.quilproduction.nexus.NexusModule.register(m)
        BackupModule.register(m)
        DiscoveryModule.register(m)
        CatalogModule.register(m)
        BluetoothModule.register(m)
        UsbModule.register(m)
        NfcModule.register(m)
        MidiModule.register(m)
        WasmModule.register(m)
        OcrModule.register(m)
        ModelsModule.register(m)
        BuiltinRuntimes.register(m)
        CameraModule.register(m)
        WidgetsModule.register(m)
        ScreenRecordModule.register(m)
        HealthModule.register(m)
        VpnModule.register(m)
        ArModule.register(m)
        return m
    }

    private fun core(m: MutableMap<String, BridgeMethod>) {
        // ---------------------------------------------------------------- app e permissões
        m["app.info"] = BridgeMethod { ctx, _ ->
            JSONObject()
                .put("id", ctx.app.id)
                .put("manifestId", ctx.app.manifestId)
                .put("name", ctx.app.name)
                .put("version", ctx.app.version)
                .put("origin", VirtualHost.origin(ctx.app.id))
                .put("kind", if (ctx.app.isBundle) "bundle" else "single")
                .put("sdk", SDK_VERSION)
                // V5 item 11: UTC (ISO-8601). createdDeclared só existe se o autor declarou (nunca é inventada); lastUpdateAt é null se nunca atualizou
                .put("dates", JSONObject()
                    .put("createdDeclared", com.santiovox.quilproduction.data.AppDates.iso(ctx.app.declaredCreatedAt) ?: JSONObject.NULL)
                    .put("installedAt", com.santiovox.quilproduction.data.AppDates.iso(ctx.app.installedAt) ?: JSONObject.NULL)
                    .put("lastUpdateAt", if (ctx.app.updatedAt != ctx.app.installedAt) com.santiovox.quilproduction.data.AppDates.iso(ctx.app.updatedAt) ?: JSONObject.NULL else JSONObject.NULL))
                .put("methods", JSONArray(ctx.methodNames))
                // V5 §54: garantia de rede de verdade (kernel no modo offline estrito; senão o WebRTC ainda sai)
                .put("isolation", Isolation.describe(ctx.services.context, ctx.app.id))
        }
        // Quem confirma é a tela inicial do Android. Sem id: o app; com id: uma parte dele (`shortcuts` do manifesto).
        m["app.pinShortcut"] = BridgeMethod { ctx, params ->
            val c = ctx.services.host.hostActivity ?: throw BridgeException("unsupported", "Precisa da tela do app")
            val id = params.optString("id")
            val part = if (id.isEmpty()) null else ctx.app.links.shortcuts.firstOrNull { it.id == id } ?: throw BridgeException("bad_args", "O manifesto não tem o atalho $id em shortcuts")
            val ok = Shortcuts.canPin(c) && if (part == null) Shortcuts.requestPin(c, ctx.services.repo, ctx.app) else Shortcuts.requestPin(c, ctx.services.repo, ctx.app, part)
            JSONObject().put("requested", ok)
        }
        // "Por onde fui aberto" (toque num widget). A ação é entregue uma vez.
        m["app.launchAction"] = BridgeMethod { ctx, _ -> JSONObject().put("action", LaunchActions.take(ctx.app.id) ?: JSONObject.NULL) }
        m["app.launchListen"] = BridgeMethod { ctx, _ ->
            val sid = ctx.streams.newId("launch")
            val streams = ctx.streams
            val registration = LaunchActions.listen(ctx.app.id) { action -> streams.emit(sid, "app.launch", JSONObject().put("action", action)) }
            streams.registerOrClose(sid, registration)
            JSONObject().put("sid", sid)
        }
        m["permissions.list"] = BridgeMethod { ctx, _ ->
            val states = JSONObject()
            QuilPermission.entries.forEach { states.put(it.id, ctx.gate.peek(it).name.lowercase()) }
            JSONObject()
                .put("declared", JSONArray(ctx.app.declaredPermissions.toList()))
                .put("granted", JSONArray(ctx.app.grantedPermissions.toList()))
                .put("denied", JSONArray(ctx.app.deniedPermissions.toList()))
                .put("states", states)
        }
        m["permissions.has"] = BridgeMethod { ctx, params ->
            val p = QuilPermission.fromId(params.optString("name", "")) ?: throw BridgeException("unknown_permission", "Permissão desconhecida")
            val st = ctx.gate.peek(p)
            JSONObject().put("granted", st == PermState.ALLOW).put("state", st.name.lowercase())
        }
        // Pede AGORA (o Quil mostra o diálogo ao usuário se ainda não houver decisão). Não lança erro quando negado.
        m["permissions.request"] = BridgeMethod { ctx, params ->
            val p = QuilPermission.fromId(params.optString("name", "")) ?: throw BridgeException("unknown_permission", "Permissão desconhecida")
            val ok = ctx.gate.check(p)
            JSONObject().put("granted", ok).put("state", ctx.gate.peek(p).name.lowercase())
        }

        // ---------------------------------------------------------------- arquivos escolhidos pelo usuário (storage.files)
        m["files.pick"] = BridgeMethod(QuilPermission.STORAGE_FILES) { ctx, params ->
            val accept = params.optJSONArray("accept")?.let { arr ->
                (0 until minOf(arr.length(), 20)).mapNotNull { arr.optString(it).takeIf { s -> s.matches(FileSession.MIME_RE) } }
            }.orEmpty().ifEmpty { listOf("*/*") }
            val uris = ctx.services.host.pickFiles(accept, params.optBoolean("multiple", false)).take(50)
            val infos = withContext(Dispatchers.IO) { uris.map { ctx.files.openRead(it) } }
            JSONObject().put("files", JSONArray(infos.map { it.toJson() }))
        }
        m["files.saveDialog"] = BridgeMethod(QuilPermission.STORAGE_FILES) { ctx, params ->
            val name = SafeNames.fileName(params.optString("name", ""), "arquivo")
            val mime = params.optString("mime", "").takeIf { it.matches(FileSession.MIME_RE) } ?: "application/octet-stream"
            val uri = ctx.services.host.createDocument(name, mime) ?: throw BridgeException("cancelled", "Cancelado pelo usuário")
            val info = io { ctx.files.openWrite(uri, name) }
            JSONObject().put("handle", info.handle).put("name", info.name).put("doc", info.doc)
        }
        // Documento já escolhido em files.pick/saveDialog: ler de novo e regravar sem perguntar outra vez (enquanto o app está aberto).
        m["files.documentRead"] = BridgeMethod(QuilPermission.STORAGE_FILES) { ctx, params -> io { ctx.files.openDocument(params.optString("doc")) }.toJson() }
        m["files.documentWrite"] = BridgeMethod(QuilPermission.STORAGE_FILES) { ctx, params ->
            val info = io { ctx.files.rewriteDocument(params.optString("doc")) }
            JSONObject().put("handle", info.handle).put("name", info.name)
        }
        // Pasta escolhida pelo usuário: vale enquanto o app está aberto, e só para o que está dentro dela.
        m["files.pickFolder"] = BridgeMethod(QuilPermission.STORAGE_FILES) { ctx, _ ->
            val tree = ctx.services.host.pickFolder() ?: throw BridgeException("cancelled", "Cancelado pelo usuário")
            val (token, name) = io { ctx.files.openFolder(tree) }
            JSONObject().put("folder", token).put("name", name)
        }
        m["files.folderList"] = BridgeMethod(QuilPermission.STORAGE_FILES) { ctx, params ->
            JSONObject().put("entries", JSONArray(io { ctx.files.listFolder(params.optString("folder")) }.map { JSONObject().put("name", it.name).put("kind", if (it.folder) "directory" else "file").put("size", it.size).put("mime", it.mime).put("modified", it.modified) }))
        }
        m["files.folderGet"] = BridgeMethod(QuilPermission.STORAGE_FILES) { ctx, params ->
            val wantFolder = params.optString("kind") == "directory"
            val (token, e) = io { ctx.files.folderEntry(params.optString("folder"), params.optString("name"), wantFolder, params.optBoolean("create")) }
            JSONObject().put(if (wantFolder) "folder" else "doc", token).put("name", e.name)
        }
        m["files.folderRemove"] = BridgeMethod(QuilPermission.STORAGE_FILES) { ctx, params ->
            io { ctx.files.removeEntry(params.optString("folder"), params.optString("name"), params.optBoolean("recursive")) }
            JSONObject()
        }
        m["files.saveDownload"] = BridgeMethod(QuilPermission.STORAGE_FILES) { ctx, params ->
            LegacyStorage.ensure(ctx)
            val info = io { ctx.files.openDownload(params.optString("name", ""), params.optString("mime", "")) }
            JSONObject().put("handle", info.handle).put("name", info.name).put("path", info.path)
        }

        // Operações sobre um handle JÁ obtido: o handle é a capacidade (só existe se uma chamada com permissão o criou).
        m["files.read"] = BridgeMethod { ctx, params ->
            val handle = params.optString("handle", "")
            val offset = params.optLong("offset", 0L).coerceAtLeast(0L)
            val length = params.optInt("length", FileSession.MAX_READ_BYTES)
            val (bytes, eof) = io { ctx.files.read(handle, offset, length) }
            JSONObject().put("data", Base64.encodeToString(bytes, Base64.NO_WRAP)).put("eof", eof)
        }
        m["files.close"] = BridgeMethod { ctx, params ->
            ctx.files.closeRead(params.optString("handle", ""))
            JSONObject()
        }
        m["files.write"] = BridgeMethod { ctx, params ->
            val data = params.optString("data", "")
            if (data.length > MAX_WRITE_CHARS) throw BridgeException("chunk_too_large", "Pedaço grande demais")
            val bytes = Base64.decode(data, Base64.DEFAULT)
            io { ctx.files.write(params.optString("handle", ""), bytes) }
            JSONObject()
        }
        m["files.finish"] = BridgeMethod { ctx, params ->
            val abort = params.optBoolean("abort", false)
            val path = io { ctx.files.finish(params.optString("handle", ""), abort) }
            if (path != null) ctx.services.host.showMessage("Salvo em $path")
            JSONObject().put("path", path)
        }

        // ---------------------------------------------------------------- câmera
        m["camera.takePhoto"] = BridgeMethod(QuilPermission.CAMERA) { ctx, _ ->
            val host = ctx.services.host
            if (!host.requestPermissions(QuilPermission.CAMERA.androidPermissions, true)) {
                host.notifyBlocked("O Android negou a permissão de câmera. Libere em Configurações.", offerSettings = true)
                throw BridgeException("android_permission_denied", "Permissão de câmera negada no Android")
            }
            val context = ctx.services.context
            val file = File(File(context.cacheDir, "photos").apply { mkdirs() }, UUID.randomUUID().toString() + ".jpg")
            val uri = FileProvider.getUriForFile(context, context.packageName + ".fileprovider", file)
            val taken = try {
                host.takePicture(uri)
            } catch (e: Exception) {
                file.delete()
                throw BridgeException("camera_unavailable", "Nenhum aplicativo de câmera disponível")
            }
            if (!taken || file.length() == 0L) {
                file.delete()
                throw BridgeException("cancelled", "Cancelado pelo usuário")
            }
            JSONObject().put("file", io { ctx.files.openReadFile(file, "image/jpeg", tag = QuilPermission.CAMERA) }.toJson())
        }

        // ---------------------------------------------------------------- HTTP nativo (sem CORS)
        // A permissão depende do DESTINO: internet pública -> network.internet; rede local -> network.local.
        m["http.fetch"] = BridgeMethod { ctx, params ->
            val raw = HttpRequests.parse(params)
            val parsed = raw.url.toHttpUrlOrNull() ?: throw BridgeException("bad_url", "URL inválida")
            val route = NetAccess.routeFor(ctx, parsed.host, cleartext = parsed.scheme == "http")
            val spec = SecretsModule.inject(ctx, raw)
            // Cancelável: revogar a permissão no meio derruba a conexão, não só o resultado.
            val r = try {
                cancellableHttp { onCall -> ctx.services.http.fetch(spec, route.policy, onCall) }
            } catch (e: NetException) {
                throw e
            } catch (e: IOException) {
                throw BridgeException("io_error", e.message?.take(160) ?: "Falha de rede")
            }
            JSONObject()
                .put("status", r.status)
                .put("statusText", r.statusText)
                .put("url", r.url)
                .put("redirected", r.redirected)
                .put("headers", JSONObject(r.headers))
                .put("body", Base64.encodeToString(r.body, Base64.NO_WRAP))
        }

        // ---------------------------------------------------------------- segundo plano
        m["background.keepAlive"] = BridgeMethod(QuilPermission.BACKGROUND) { ctx, params ->
            val enable = params.optBoolean("enabled", true)
            val keeper = ctx.services.keeper
            // afterClose ausente mantém o que estava; só muda quando o app informa.
            val afterClose = if (params.has("afterClose")) params.optBoolean("afterClose") else null
            if (enable) {
                if (afterClose == true && !keeper.retains(ctx.app.id)) {
                    // sem notificação visível não há botão Parar: não deixa o app rodar escondido
                    val allowed = Build.VERSION.SDK_INT < 33 ||
                        ctx.services.host.requestPermissions(listOf(Manifest.permission.POST_NOTIFICATIONS), true)
                    if (!allowed || !keeper.notificationVisible()) {
                        ctx.services.host.notifyBlocked("Para rodar fechado, libere as notificações do Quil: é nelas que fica o botão Parar.", offerSettings = true)
                        throw BridgeException("android_permission_denied", "Libere as notificações do Quil: é nelas que fica o botão Parar")
                    }
                    val ok = ctx.services.host.confirm(
                        "Continuar depois de fechado",
                        "«${ctx.app.name}» quer continuar rodando mesmo depois de você fechar: o Linux, os servidores e as conexões " +
                            "dele seguem funcionando e gastando bateria. Fica uma notificação com o botão Parar.",
                        "Permitir",
                    )
                    if (!ok) throw BridgeException("cancelled", "Cancelado pelo usuário")
                    ctx.audit("background", "autorizado a rodar depois de fechado")
                }
                if (!keeper.acquire(ctx.app.id, ctx.app.name)) {
                    throw BridgeException("not_allowed", "O Android só deixa iniciar o segundo plano com o app aberto na tela")
                }
                if (afterClose != null) keeper.setRetaining(ctx.app.id, afterClose)
            } else {
                keeper.release(ctx.app.id)
            }
            JSONObject().put("active", keeper.isActive(ctx.app.id)).put("afterClose", keeper.retains(ctx.app.id))
        }

        // ---------------------------------------------------------------- notificações
        m["notifications.show"] = BridgeMethod(QuilPermission.NOTIFICATIONS) { ctx, params ->
            val host = ctx.services.host
            if (Build.VERSION.SDK_INT >= 33 &&
                !host.requestPermissions(listOf(Manifest.permission.POST_NOTIFICATIONS), true)
            ) {
                host.notifyBlocked("O Android negou notificações para o Quil. Libere em Configurações.", offerSettings = true)
                throw BridgeException("android_permission_denied", "Permissão de notificação negada no Android")
            }
            val tag = params.optString("tag", "").takeIf { it.isNotEmpty() && it.length <= 64 }
            val progress = params.optJSONObject("progress")?.let { p ->
                if (p.optBoolean("indeterminate")) 0 to 0 else p.optInt("value", 0) to p.optInt("max", 100).coerceAtLeast(1)
            }
            val actions = params.optJSONArray("actions")?.let { a ->
                (0 until a.length()).map { i ->
                    val o = a.optJSONObject(i) ?: throw BridgeException("bad_args", "actions[$i] deve ser {id, title}")
                    val id = o.optString("id")
                    if (!Regex("[A-Za-z0-9_.-]{1,40}").matches(id)) throw BridgeException("bad_args", "actions[$i].id: letras, números, _ . - (até 40)")
                    val title = o.optString("title").trim().take(30)
                    if (title.isEmpty()) throw BridgeException("bad_args", "actions[$i].title vazio")
                    val reply = when (val r = o.opt("reply")) {
                        null, false, JSONObject.NULL -> null
                        is JSONObject -> Notifier.Reply(
                            r.optString("label").take(60), r.optJSONArray("choices")?.let { c -> (0 until minOf(c.length(), 5)).map { c.optString(it).take(40) }.filter { it.isNotBlank() } }.orEmpty(), r.optBoolean("text", true),
                        ).also { if (!it.freeText && it.choices.isEmpty()) throw BridgeException("bad_args", "actions[$i].reply: sem texto livre, informe choices") }
                        else -> Notifier.Reply("", emptyList(), true)
                    }
                    val run = o.optString("run").takeIf { it.isNotEmpty() }?.also { if (!Regex("[A-Za-z0-9_.-]{1,64}").matches(it)) throw BridgeException("bad_args", "actions[$i].run: id de um agendamento com script") }
                    Notifier.Action(id, title, o.optBoolean("open", reply == null && run == null) && reply == null, reply, run)
                }
            }.orEmpty()
            if (actions.map { it.id }.toSet().size != actions.size) throw BridgeException("bad_args", "ids de ações repetidos")
            if (actions.any { it.id == Notifier.OPEN }) throw BridgeException("bad_args", "a ação \"${Notifier.OPEN}\" é reservada (toque na notificação com route)")
            val messages = params.optJSONArray("messages")?.let { a ->
                (0 until minOf(a.length(), 10)).map { i ->
                    val o = a.optJSONObject(i) ?: throw BridgeException("bad_args", "messages[$i] deve ser {from, text, at}")
                    Triple(o.optString("from", ""), o.optString("text", ""), o.optLong("at", System.currentTimeMillis()))
                }
            }.orEmpty()
            val image = params.optString("image", "").takeIf { it.isNotEmpty() }?.let {
                val f = FsModule.resolve(ctx, JSONObject().put("scope", params.optString("imageScope", "private")).put("path", it))
                if (!f.isFile) throw BridgeException("not_found", "Imagem não encontrada")
                if (f.length() > 10L * 1024 * 1024) throw BridgeException("too_large", "Imagem maior que 10 MB")
                withContext(Dispatchers.IO) { decodeSmall(f, 1024) } ?: throw BridgeException("bad_image", "Não consegui ler a imagem")
            }
            // ícone do app nesta notificação, símbolo da barra de status (só o contorno conta) e cor: arquivo do app ou base64
            suspend fun picture(key: String, max: Int): android.graphics.Bitmap? {
                val b64 = params.optString(key + "B64", "")
                if (b64.isNotEmpty()) {
                    if (b64.length > 3_000_000) throw BridgeException("too_large", "$key maior que 2 MB")
                    return withContext(Dispatchers.IO) { decodeSmall(try { Base64.decode(b64, Base64.DEFAULT) } catch (_: IllegalArgumentException) { throw BridgeException("bad_args", "$key: base64 inválido") }, max) } ?: throw BridgeException("bad_image", "Não consegui ler $key")
                }
                val path = params.optString(key, "").ifEmpty { return null }
                val f = FsModule.resolve(ctx, JSONObject().put("scope", "private").put("path", path))
                if (!f.isFile) throw BridgeException("not_found", "$key: arquivo não encontrado")
                if (f.length() > 10L * 1024 * 1024) throw BridgeException("too_large", "$key maior que 10 MB")
                return withContext(Dispatchers.IO) { decodeSmall(f, max) } ?: throw BridgeException("bad_image", "Não consegui ler $key")
            }
            val color = params.optString("color", "").takeIf { it.isNotEmpty() }?.let {
                if (!Regex("#[0-9a-fA-F]{6}").matches(it)) throw BridgeException("bad_args", "color: use #rrggbb")
                android.graphics.Color.parseColor(it)
            }
            val route = params.optString("route", "").takeIf { it.isNotEmpty() }?.also {
                if (it.length > 200 || it.any { ch -> ch.isISOControl() }) throw BridgeException("bad_args", "route: até 200 caracteres, sem controle")
            }
            fun parts(a: JSONArray?, size: String, name: String): List<Pair<Int, Int?>> = (0 until minOf(a?.length() ?: 0, 20)).map { i ->
                val o = a!!.optJSONObject(i) ?: JSONObject().put(size, a.opt(i))
                val n = o.optInt(size, -1)
                if (n < 0 || n > 100_000 || (size == "length" && n == 0)) throw BridgeException("bad_args", "live.$name[$i]: {$size, color}")
                n to o.optString("color").takeIf { it.isNotEmpty() }?.let { if (!Regex("#[0-9a-fA-F]{6}").matches(it)) throw BridgeException("bad_args", "live.$name[$i].color: use #rrggbb"); android.graphics.Color.parseColor(it) }
            }
            val live = when (val l = params.opt("live")) {
                null, false, JSONObject.NULL -> null
                else -> {
                    val o = l as? JSONObject ?: JSONObject()
                    if (tag == null) throw BridgeException("bad_args", "live precisa de tag: é por ela que a notificação é atualizada")
                    if (image != null || messages.isNotEmpty()) throw BridgeException("bad_args", "live não combina com image nem messages (regra do Android)")
                    Notifier.Live(o.optString("short").trim().take(20), parts(o.optJSONArray("segments"), "length", "segments"), parts(o.optJSONArray("points"), "position", "points"), picture("tracker", 128))
                }
            }
            val id = ctx.services.notifier.show(
                ctx.app,
                Notifier.Options(
                    title = params.optString("title", ""), body = params.optString("body", ""), tag = tag,
                    category = params.optString("category", "geral").ifBlank { "geral" },
                    progress = progress, actions = actions,
                    group = params.optString("group", "").takeIf { it.isNotBlank() },
                    visibility = params.optString("visibility", "private").ifBlank { "private" },
                    silent = params.optBoolean("silent"),
                    image = image ?: picture("image", 1024).takeIf { params.has("imageB64") }, messages = messages, route = route,
                    icon = picture("icon", 256), badge = picture("badge", 96), color = color, live = live, ongoing = params.optBoolean("ongoing"),
                ),
            )
            JSONObject().put("id", id).apply { if (live != null) put("live", withContext(Dispatchers.IO) { ctx.services.notifier.liveState(ctx.app.id, id) }) }
        }
        m["notifications.takeActions"] = BridgeMethod(QuilPermission.NOTIFICATIONS) { ctx, _ ->
            JSONObject().put("actions", ctx.services.notifier.actions.take(ctx.app.id))
        }
        m["notifications.listen"] = BridgeMethod(QuilPermission.NOTIFICATIONS) { ctx, _ ->
            val sid = ctx.streams.newId("notif")
            val streams = ctx.streams
            val registration = ctx.services.notifier.actions.listen(ctx.app.id) { streams.emit(sid, "notif.action") }
            streams.registerOrClose(sid, registration)
            JSONObject().put("sid", sid)
        }
        m["notifications.channels"] = BridgeMethod(QuilPermission.NOTIFICATIONS) { ctx, _ ->
            JSONObject().put("enabled", ctx.services.notifier.enabled()).put("channels", ctx.services.notifier.channels(ctx.app))
        }
        m["notifications.cancel"] = BridgeMethod(QuilPermission.NOTIFICATIONS) { ctx, params ->
            params.optString("tag", "").takeIf { it.isNotEmpty() }?.let { ctx.services.notifier.cancel(ctx.app.id, it) }
            JSONObject()
        }
        m["notifications.cancelAll"] = BridgeMethod(QuilPermission.NOTIFICATIONS) { ctx, _ ->
            ctx.services.notifier.cancelAll(ctx.app.id)
            JSONObject()
        }
    }

    private fun FileInfo.toJson() = JSONObject().put("handle", handle).put("name", name).put("size", size).put("mime", mime).apply { if (doc != null) put("doc", doc) }

    /** Trabalho de disco/rede fora da thread principal; erros de E/S viram erros legíveis para o app. */
    private suspend fun <T> io(block: () -> T): T = withContext(Dispatchers.IO) {
        try {
            block()
        } catch (e: IOException) {
            if (e is NetException) throw e
            throw BridgeException("io_error", e.message?.take(160) ?: "Erro de arquivo")
        } catch (e: IllegalStateException) {
            throw BridgeException("limit_reached", e.message?.take(160) ?: "Limite atingido")
        }
    }
}

/** Lê uma imagem reduzida para no máximo [max] px no lado maior (notificação grande). */
internal fun decodeSmall(f: java.io.File, max: Int): android.graphics.Bitmap? = decodeSmall(max) { android.graphics.BitmapFactory.decodeFile(f.path, it) }
internal fun decodeSmall(b: ByteArray, max: Int): android.graphics.Bitmap? = decodeSmall(max) { android.graphics.BitmapFactory.decodeByteArray(b, 0, b.size, it) }

private fun decodeSmall(max: Int, decode: (android.graphics.BitmapFactory.Options) -> android.graphics.Bitmap?): android.graphics.Bitmap? {
    val o = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
    decode(o)
    if (o.outWidth <= 0 || o.outHeight <= 0) return null
    var sample = 1
    while (maxOf(o.outWidth, o.outHeight) / sample > max * 2) sample *= 2
    val b = decode(android.graphics.BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
    val scale = max.toFloat() / maxOf(b.width, b.height)
    return if (scale >= 1f) b else android.graphics.Bitmap.createScaledBitmap(b, (b.width * scale).toInt().coerceAtLeast(1), (b.height * scale).toInt().coerceAtLeast(1), true)
}
