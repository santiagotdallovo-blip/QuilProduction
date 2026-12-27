package com.santiovox.quilproduction.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Foto sempre atualizada dos apps instalados, lida pelas threads do WebView (shouldInterceptRequest roda
 * fora da thread principal e não pode esperar o Room). Se o app ainda não está na foto, cai numa leitura
 * direta do banco.
 */
class AppRegistry(all: Flow<List<AppEntity>>, private val load: suspend (String) -> AppEntity?) {
    constructor(repo: AppRepository) : this(repo.observeAll(), repo::get) { repo.onChanged = this::refresh }

    @Volatile
    private var snapshot: Map<String, AppEntity> = emptyMap()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val turn = Mutex() // ler o banco e publicar é um passo só: duas publicações nunca saem na ordem trocada
    private val opened = LinkedHashSet<String>() // só com [turn]

    init {
        scope.launch {
            all.catch { /* mantém a última foto */ }.collect { list ->
                turn.withLock {
                    val fresh = list.associateBy { it.id }.toMutableMap()
                    // a lista pode ter sido lida antes da última mudança de um app aberto: para estes, vale o banco de agora
                    for (id in opened) { val row = runCatching { load(id) }.getOrElse { snapshot[id] ?: fresh[id] }; if (row == null) fresh.remove(id) else fresh[id] = row }
                    snapshot = fresh
                }
            }
        }
    }

    /**
     * Quem observa UM app recebe a mudança por outro caminho do Room, antes ou depois da lista geral. Sem isto, a ponte via a permissão cair,
     * perguntava aqui, recebia o estado velho ("ainda vale") e a página nunca era recarregada: seguia com câmera, sensores ou internet.
     * Ao voltar, este registro é tão novo quanto [seen], e nenhuma lista atrasada o faz andar para trás.
     *
     * Fora da linha principal de propósito: a ponte chama daqui da linha principal, e abrir um app espera esta trava nela. Se a trava ficasse com uma
     * corrotina que precisa da linha principal para soltá-la, a tela congelava.
     */
    suspend fun refresh(seen: AppEntity) = withContext(Dispatchers.Default) {
        turn.withLock {
            opened += seen.id
            val row = runCatching { load(seen.id) }.getOrElse { seen }
            snapshot = if (row == null) snapshot - seen.id else snapshot + (seen.id to row)
        }
    }

    fun get(id: String): AppEntity? = snapshot[id] ?: runBlocking { load(id) }
}
