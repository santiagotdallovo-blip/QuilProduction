package com.santiovox.quilproduction.runtime

import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.activity.result.contract.ActivityResultContracts
import com.santiovox.quilproduction.ReceiveFilesActivity
import com.santiovox.quilproduction.ui.isTelevision

/**
 * Abrir e salvar arquivos com a tela do Android ou, onde ela não existe, com a do Quil ([ReceiveFilesActivity]).
 *
 * A Android TV não tem seletor de arquivos, câmera nem navegador. No lugar traz telas de mentira ("frameworkpackagestubs") que mostram um aviso e
 * voltam como se a pessoa tivesse cancelado: sem conferir, o botão Importar não fazia nada e o app recebia "cancelado" sem ninguém cancelar.
 */
object SystemPicker {
    fun isStub(packageName: String, activity: String): Boolean = packageName.endsWith(".frameworkpackagestubs") || ".Stubs\$" in activity

    private fun handler(c: Context, i: Intent): ActivityInfo? = runCatching { c.packageManager.resolveActivity(i, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo }.getOrNull()

    /** O pedido cairia numa tela de mentira. */
    fun isFake(c: Context, i: Intent): Boolean = handler(c, i)?.let { isStub(it.packageName, it.name) } == true

    /** Há uma tela de verdade para o pedido? Sem resposta do Android, só a TV conta como "não": no celular vale pedir e tratar o erro. */
    fun answers(c: Context, i: Intent): Boolean = handler(c, i)?.let { !isStub(it.packageName, it.name) } ?: !isTelevision(c)

    /** [system] como veio; sem ele, um gerenciador de arquivos instalado; sem ele, o recebimento pela rede. */
    fun open(c: Context, system: Intent, multiple: Boolean): Intent {
        if (answers(c, system)) return withDevice(system)
        val get = Intent(Intent.ACTION_GET_CONTENT).addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_ALLOW_MULTIPLE, multiple)
        // procurado por um tipo que não é foto nem vídeo: com "*/*" o seletor de fotos também responderia, e ele não abre um .html
        val manager = runCatching { c.packageManager.queryIntentActivities(Intent(get).setType("application/octet-stream"), PackageManager.MATCH_DEFAULT_ONLY) }.getOrNull().orEmpty()
            .map { it.activityInfo }.firstOrNull { it.exported && it.packageName != c.packageName && !isStub(it.packageName, it.name) }
        if (manager != null) return get.setType("*/*").setClassName(manager.packageName, manager.name)
        return Intent(c, ReceiveFilesActivity::class.java).putExtra(Intent.EXTRA_ALLOW_MULTIPLE, multiple)
    }

    /** Sem a tela "salvar como", o arquivo vai para Downloads/Quil. */
    fun save(c: Context, system: Intent): Intent = if (answers(c, system)) system else
        Intent(c, ReceiveFilesActivity::class.java).setAction(ReceiveFilesActivity.ACTION_SAVE).setType(system.type).putExtra(Intent.EXTRA_TITLE, system.getStringExtra(Intent.EXTRA_TITLE))

    /**
     * Até o Android 9 a tela de arquivos esconde a memória do aparelho atrás de um item de menu: quem ia escolher uma pasta caía em "Recentes", vazio e sem saída.
     * O Android 10 mostra a memória sempre e volta à última pasta usada; nele o pedido vai como estava.
     */
    private fun withDevice(i: Intent): Intent = if (Build.VERSION.SDK_INT >= 29) i else i.putExtra("android.provider.extra.SHOW_ADVANCED", true).putExtra("android.content.extra.SHOW_ADVANCED", true)

    fun canPickFolder(c: Context): Boolean = answers(c, Intent(Intent.ACTION_OPEN_DOCUMENT_TREE))
    fun canTakePicture(c: Context): Boolean = answers(c, Intent(MediaStore.ACTION_IMAGE_CAPTURE))

    /** Um link da web cairia numa TV sem navegador. */
    fun hasBrowser(c: Context, uri: Uri): Boolean = !isFake(c, Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE))

    class OpenOne : ActivityResultContracts.OpenDocument() {
        override fun createIntent(context: Context, input: Array<String>): Intent = open(context, super.createIntent(context, input), false)
    }

    class OpenMany : ActivityResultContracts.OpenMultipleDocuments() {
        override fun createIntent(context: Context, input: Array<String>): Intent = open(context, super.createIntent(context, input), true)
    }

    class OpenFolder : ActivityResultContracts.OpenDocumentTree() {
        override fun createIntent(context: Context, input: Uri?): Intent {
            val start = input ?: if (Build.VERSION.SDK_INT < 29) DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:") else null
            return withDevice(super.createIntent(context, start))
        }
    }

    class Save(mime: String) : ActivityResultContracts.CreateDocument(mime) {
        override fun createIntent(context: Context, input: String): Intent = save(context, super.createIntent(context, input))
    }
}
