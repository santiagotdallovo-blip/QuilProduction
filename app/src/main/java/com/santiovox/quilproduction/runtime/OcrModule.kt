package com.santiovox.quilproduction.runtime

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.googlecode.tesseract.android.TessBaseAPI
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * `Quil.ocr`: Tesseract no próprio aparelho (nada é enviado). A imagem é decodificada pelo Android antes de ir ao
 * Tesseract, então o código nativo dele nunca interpreta o arquivo. Português e inglês vêm no Quil; outros idiomas o
 * app pode trazer como arquivo `.traineddata`.
 */
object OcrModule {
    private val BUNDLED = listOf("por", "eng")
    private const val MAX_SIDE = 4096
    private val LANG = Regex("[a-z]{3}(_[a-z]{3,4})?")

    /** Um reconhecimento por vez: o Tesseract usa muita memória. */
    private val lock = Mutex()

    /** O Tesseract só lê de arquivos: os idiomas do APK são copiados uma vez por versão instalada do Quil. */
    private fun copyBundled(context: Context): File {
        val base = File(context.noBackupFilesDir, "tesseract")
        val dir = File(base, "tessdata").apply { mkdirs() }
        val stamp = File(base, "versao")
        // Os assets são comprimidos no APK (sem tamanho conhecido de antemão): a marca é a instalação do pacote.
        val installed = context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime.toString()
        val current = stamp.isFile && stamp.readText() == installed
        for (lang in BUNDLED) {
            val target = File(dir, "$lang.traineddata")
            if (current && target.isFile) continue
            val temp = File(dir, "$lang.traineddata.parcial")
            context.assets.open("tessdata/$lang.traineddata").use { input -> temp.outputStream().use { input.copyTo(it) } }
            if (!temp.renameTo(target)) throw BridgeException("io_error", "Não foi possível preparar o idioma $lang")
        }
        if (!current) stamp.writeText(installed)
        return base
    }

    fun register(m: MutableMap<String, BridgeMethod>) {
        m["ocr.languages"] = BridgeMethod { _, _ -> JSONObject().put("bundled", JSONArray(BUNDLED)) }

        m["ocr.recognize"] = BridgeMethod { ctx, p ->
            val file = FsModule.resolve(ctx, p)
            val opts = options(p) { FsModule.resolve(ctx, JSONObject().put("scope", "private").put("path", it)) }
            recognize(ctx.services.context, ctx.app.id, file, opts)
        }
    }

    /** Opções de um reconhecimento: idiomas, modo de página, palavras com caixa e, se o app trouxe, o arquivo treinado de um idioma. */
    class Options(val langs: List<String>, val psm: Int, val words: Boolean, val extra: File?)

    /** Lê e confere as opções de [p] (`lang`, `trainedData`, `psm`, `words`); [trained] resolve o caminho do arquivo treinado. */
    suspend fun options(p: JSONObject, trained: suspend (String) -> File): Options {
        val langs = p.optString("lang", "por").split('+').map { it.trim() }.filter { it.isNotEmpty() }
        if (langs.isEmpty() || langs.size > 4 || langs.any { !LANG.matches(it) }) throw BridgeException("bad_args", "lang: ex. \"por\" ou \"por+eng\"")
        // Idioma que não vem no Quil: o app informa o arquivo treinado (um idioma só).
        val extra = p.optString("trainedData", "").takeIf { it.isNotEmpty() }?.let { trained(it) }
        if (extra == null && langs.any { it !in BUNDLED }) throw BridgeException("ocr_language", "Idiomas incluídos: ${BUNDLED.joinToString()}; para outros, informe trainedData")
        if (extra != null && langs.size != 1) throw BridgeException("bad_args", "com trainedData use um único idioma")
        return Options(langs, p.optInt("psm", TessBaseAPI.PageSegMode.PSM_AUTO).coerceIn(0, 13), p.optBoolean("words", false), extra)
    }

    /** Reconhece o texto de [file] (uma imagem do disco local). [ownerId] é o app dono do arquivo treinado, se houver. */
    suspend fun recognize(context: Context, ownerId: String, file: File, o: Options): JSONObject = lock.withLock {
        withContext(Dispatchers.Default) {
            val dataDir = if (o.extra == null) copyBundled(context) else {
                if (!o.extra.isFile) throw BridgeException("not_found", "Arquivo treinado não encontrado")
                val base = File(context.noBackupFilesDir, "tesseract-apps/$ownerId")
                val dir = File(base, "tessdata").apply { mkdirs() }
                o.extra.copyTo(File(dir, "${o.langs[0]}.traineddata"), overwrite = true)
                base
            }
            val bitmap = decode(file)
            val api = TessBaseAPI()
            try {
                if (!api.init(dataDir.absolutePath, o.langs.joinToString("+"))) throw BridgeException("ocr_language", "Não foi possível carregar o idioma")
                api.setPageSegMode(o.psm)
                api.setImage(bitmap)
                val text = api.getUTF8Text().orEmpty()
                val out = JSONObject().put("text", text.trim()).put("confidence", api.meanConfidence())
                    .put("width", bitmap.width).put("height", bitmap.height)
                if (o.words) out.put("words", words(api))
                out
            } finally {
                api.recycle()
                bitmap.recycle()
            }
        }
    }

    private fun words(api: TessBaseAPI): JSONArray {
        val arr = JSONArray()
        val it = api.resultIterator ?: return arr
        try {
            it.begin()
            val level = TessBaseAPI.PageIteratorLevel.RIL_WORD
            do {
                val word = it.getUTF8Text(level) ?: continue
                val r = it.getBoundingRect(level)
                arr.put(
                    JSONObject().put("text", word).put("confidence", it.confidence(level).toInt())
                        .put("x", r.left).put("y", r.top).put("width", r.width()).put("height", r.height()),
                )
            } while (it.next(level) && arr.length() < 5000)
        } finally {
            it.delete()
        }
        return arr
    }

    private fun decode(file: File): Bitmap {
        if (!file.isFile) throw BridgeException("not_found", "Imagem não encontrada")
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw BridgeException("bad_media", "Não é uma imagem que o Android leia")
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > MAX_SIDE) sample *= 2
        val options = BitmapFactory.Options().apply { inSampleSize = sample; inPreferredConfig = Bitmap.Config.ARGB_8888 }
        return try {
            BitmapFactory.decodeFile(file.path, options) ?: throw BridgeException("bad_media", "Imagem corrompida")
        } catch (e: OutOfMemoryError) {
            throw BridgeException("too_large", "Imagem grande demais para a memória")
        }
    }
}
