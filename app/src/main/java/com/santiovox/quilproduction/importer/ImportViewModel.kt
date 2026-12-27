package com.santiovox.quilproduction.importer

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.santiovox.quilproduction.container
import com.santiovox.quilproduction.runtime.Continuity
import com.santiovox.quilproduction.runtime.Continuity.Relation
import com.santiovox.quilproduction.data.InstallMode
import com.santiovox.quilproduction.permissions.QuilPermission
import com.santiovox.quilproduction.runtime.Shortcuts
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

enum class ModeChoice { NEW, UPDATE, COPY }

sealed interface ImportState {
    data object Idle : ImportState
    data object Staging : ImportState
    data class Error(val message: String) : ImportState
    data class PickLanguage(val choice: LanguageChoice, val retry: suspend (String?) -> StagedImport) : ImportState
    /** O arquivo tem senha: a importação é refeita com a que for digitada, que não fica guardada. */
    data class AskPassword(val name: String, val wrong: Boolean, val retry: suspend (String?) -> StagedImport) : ImportState
    data class Review(val staged: StagedImport, val grants: Set<String>, val mode: ModeChoice) : ImportState
    data object Installing : ImportState
    data class Done(val appId: String, val name: String, val updated: Boolean, /** atualizou, mas a versão de antes não pôde ser guardada */ val unguarded: Boolean = false) : ImportState
}

class ImportViewModel(app: Application) : AndroidViewModel(app) {
    private val container = app.container
    private val _state = MutableStateFlow<ImportState>(ImportState.Idle)
    val state: StateFlow<ImportState> = _state.asStateFlow()
    private var job: Job? = null

    fun stageUri(uri: Uri) = launchStage { container.stager.stageUri(uri, it) }
    fun stageUris(uris: List<Uri>) = launchStage { container.stager.stageUris(uris, it) }
    fun stageFile(file: java.io.File, name: String) = launchStage { p -> var again = false; try { container.stager.stageOwnFile(file, name, p) } catch (e: PasswordNeeded) { again = true; throw e } finally { if (!again) file.delete() } }
    fun stageText(text: String) = launchStage { container.stager.stageText(text) }

    /** A escolha fica guardada (muda em Ferramentas dos apps → Linguagens e motores) e o arquivo é importado com ela. */
    fun pickLanguage(o: com.santiovox.quilproduction.runtime.Forge.Offer<com.santiovox.quilproduction.manifest.AppIntegration.Language>) {
        val s = _state.value as? ImportState.PickLanguage ?: return
        com.santiovox.quilproduction.runtime.Forge.associate(getApplication(), s.choice.extension, o)
        launchStage(null, s.retry)
    }

    fun password(p: String) { val s = _state.value as? ImportState.AskPassword ?: return; launchStage(p, s.retry) }

    private fun launchStage(password: String? = null, block: suspend (String?) -> StagedImport) {
        job?.cancel()
        discardCurrent()
        _state.value = ImportState.Staging
        job = viewModelScope.launch {
            _state.value = try {
                val staged = block(password)
                val mode = when {
                    staged.existing == null -> ModeChoice.NEW
                    // os dois aparelhos mudaram, ou o que chegou é mais antigo: o padrão é não trocar nada do que já está aqui
                    staged.incoming != null && staged.incoming.relation !in setOf(Relation.FORWARD, Relation.SAME) -> ModeChoice.COPY
                    else -> ModeChoice.UPDATE
                }
                ImportState.Review(staged, defaultGrants(staged, mode), mode)
            } catch (e: CancellationException) {
                throw e
            } catch (e: LanguageChoice) {
                ImportState.PickLanguage(e, block)
            } catch (e: PasswordNeeded) {
                ImportState.AskPassword(e.name, e.wrong, block)
            } catch (e: ImportException) {
                ImportState.Error(e.message ?: "Falha ao importar.")
            } catch (e: Exception) {
                ImportState.Error("Falha inesperada: ${e.message}")
            }
        }
    }

    /**
     * V2: o padrão é NÃO conceder nada na importação: cada permissão vira "perguntar ao usar" e o Quil mostra o
     * diálogo quando o app a utilizar. O usuário pode adiantar e liberar algumas aqui. Numa atualização, o que já
     * estava permitido (e ainda é declarado) continua permitido.
     */
    private fun defaultGrants(staged: StagedImport, mode: ModeChoice): Set<String> {
        val existing = staged.existing
        if (mode != ModeChoice.UPDATE || existing == null) return emptySet()
        return QuilPermission.grantable(staged.request.declaredPermissions).intersect(existing.grantedPermissions)
    }

    fun toggle(permissionId: String) {
        val s = _state.value as? ImportState.Review ?: return
        if (QuilPermission.fromId(permissionId) == null || permissionId !in s.staged.request.declaredPermissions) return
        val g = if (permissionId in s.grants) s.grants - permissionId else s.grants + permissionId
        _state.value = s.copy(grants = g)
    }

    fun setMode(mode: ModeChoice) {
        val s = _state.value as? ImportState.Review ?: return
        if (mode == s.mode) return
        _state.value = s.copy(mode = mode, grants = defaultGrants(s.staged, mode))
    }

    fun install() {
        val s = _state.value as? ImportState.Review ?: return
        if (s.staged.blockers.isNotEmpty()) return // requisitos do manifesto não atendidos neste aparelho
        _state.value = ImportState.Installing
        viewModelScope.launch {
            _state.value = try {
                val inc = s.staged.incoming
                if (inc?.local != null && s.mode == ModeChoice.UPDATE) {
                    if (!Continuity.replaceable(getApplication(), inc.local, inc)) throw ImportException("O que está aqui não cabe em Versões e se perderia. Escolha guardar como cópia.")
                    Continuity.quiesce(getApplication(), inc.local.id)
                }
                val req = s.staged.request.let { if (inc?.local != null && s.mode != ModeChoice.UPDATE) Continuity.renamed(it, inc) else it }
                val installMode = when (s.mode) {
                    ModeChoice.UPDATE -> InstallMode.Update(s.staged.existing!!.id)
                    else -> InstallMode.New
                }
                val before = s.staged.existing?.let { e -> container.repository.versions.list(e.id).mapTo(HashSet()) { it.id } }.orEmpty()
                val entity = container.repository.install(req, installMode, s.grants)
                // V5 §54: app novo sem nenhuma permissão de rede nasce em modo offline estrito (processo selado pelo kernel). Antes dos dados:
                // cada processo tem a própria pasta do navegador, e os que chegam precisam entrar na certa.
                if (installMode is InstallMode.New && com.santiovox.quilproduction.runtime.Isolation.defaultForNewApp(entity)) {
                    com.santiovox.quilproduction.runtime.Isolation.setStrict(getApplication(), entity.id, true)
                }
                if (inc != null) try {
                    Continuity.apply(getApplication(), entity, inc)
                } catch (e: Exception) {
                    // os dados não entraram (sem espaço, por exemplo): nada fica pela metade
                    val repo = container.repository
                    if (installMode is InstallMode.New) { com.santiovox.quilproduction.runtime.AppCleanup.onRemove(getApplication(), entity.id); repo.remove(entity.id) }
                    else repo.versions.list(entity.id).firstOrNull { it.id !in before }?.let { repo.versions.restore(entity.id, it.id, true) } // nunca uma cópia mais antiga
                    throw e
                }
                req.stagedFile.delete()
                // Atualização: nome e ícone dos atalhos já fixados acompanham o app.
                if (s.mode == ModeChoice.UPDATE) Shortcuts.refresh(getApplication(), container.repository, entity)
                ImportState.Done(entity.id, entity.name, updated = s.mode == ModeChoice.UPDATE, unguarded = s.mode == ModeChoice.UPDATE && container.repository.versions.list(entity.id).none { it.id !in before })
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ImportState.Error("Não foi possível instalar: ${e.message}")
            }
        }
    }

    /** Fecha o fluxo (cancelar, concluir ou descartar erro) e apaga o arquivo em quarentena. */
    fun reset() {
        job?.cancel()
        discardCurrent()
        _state.value = ImportState.Idle
    }

    private fun discardCurrent() {
        (_state.value as? ImportState.Review)?.let { container.stager.discard(it.staged) }
    }

    override fun onCleared() {
        discardCurrent()
        super.onCleared()
    }
}
