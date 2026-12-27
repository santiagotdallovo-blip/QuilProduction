package com.santiovox.quilproduction.runtime

import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.LuminanceSource
import com.google.zxing.MultiFormatReader
import com.google.zxing.NotFoundException
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import org.json.JSONArray

/** Leitura de QR e códigos de barras com ZXing (só Java). */
object Barcodes {
    private val NAMES = mapOf(
        "qr" to BarcodeFormat.QR_CODE, "ean13" to BarcodeFormat.EAN_13, "ean8" to BarcodeFormat.EAN_8, "upca" to BarcodeFormat.UPC_A,
        "upce" to BarcodeFormat.UPC_E, "code128" to BarcodeFormat.CODE_128, "code39" to BarcodeFormat.CODE_39, "code93" to BarcodeFormat.CODE_93,
        "itf" to BarcodeFormat.ITF, "codabar" to BarcodeFormat.CODABAR, "datamatrix" to BarcodeFormat.DATA_MATRIX,
        "pdf417" to BarcodeFormat.PDF_417, "aztec" to BarcodeFormat.AZTEC,
    )

    fun formats(a: JSONArray?): List<BarcodeFormat> {
        if (a == null || a.length() == 0) return NAMES.values.toList()
        return (0 until a.length()).map { NAMES[a.optString(it).lowercase()] ?: throw BridgeException("bad_args", "formats: ${NAMES.keys.joinToString()}") }
    }

    /** Código para mostrar ou imprimir: linhas de '1' e '0', já com a margem que o leitor precisa. */
    fun encode(text: String, format: BarcodeFormat, margin: Int): List<String> {
        val hints = mapOf(com.google.zxing.EncodeHintType.CHARACTER_SET to "UTF-8", com.google.zxing.EncodeHintType.MARGIN to margin, com.google.zxing.EncodeHintType.ERROR_CORRECTION to com.google.zxing.qrcode.decoder.ErrorCorrectionLevel.M)
            .filterKeys { it != com.google.zxing.EncodeHintType.ERROR_CORRECTION || format == BarcodeFormat.QR_CODE }
        val m = com.google.zxing.MultiFormatWriter().encode(text, format, 0, 0, hints)
        return (0 until m.height).map { y -> buildString(m.width) { for (x in 0 until m.width) append(if (m.get(x, y)) '1' else '0') } }
    }

    fun name(f: BarcodeFormat): String = NAMES.entries.firstOrNull { it.value == f }?.key ?: f.name.lowercase()

    private fun reader(formats: List<BarcodeFormat>) = MultiFormatReader().apply {
        setHints(mapOf(DecodeHintType.POSSIBLE_FORMATS to formats, DecodeHintType.TRY_HARDER to true, DecodeHintType.CHARACTER_SET to "UTF-8"))
    }

    private fun decode(source: LuminanceSource, formats: List<BarcodeFormat>): Pair<String, BarcodeFormat>? = try {
        reader(formats).decodeWithState(BinaryBitmap(HybridBinarizer(source))).let { it.text to it.barcodeFormat }
    } catch (_: NotFoundException) {
        null
    }

    /** Imagem ARGB. Tenta também com as cores invertidas (QR claro em fundo escuro). */
    fun decodeArgb(pixels: IntArray, width: Int, height: Int, formats: List<BarcodeFormat>): Pair<String, BarcodeFormat>? {
        val source = RGBLuminanceSource(width, height, pixels)
        return decode(source, formats) ?: decode(source.invert(), formats)
    }

    /** Quadro da câmera: plano Y já compactado (largura x altura). */
    fun decodeLuma(luma: ByteArray, width: Int, height: Int, formats: List<BarcodeFormat>): Pair<String, BarcodeFormat>? =
        decode(PlanarYUVLuminanceSource(luma, width, height, 0, 0, width, height, false), formats)

    /**
     * Quadro do CameraX como chega: o plano Y pode ter bytes sobrando no fim de cada linha ([rowStride] > [width]) e vir
     * deitado ([rotation] 90 ou 270), caso em que se tenta também a imagem em pé.
     */
    fun decodeFrame(buffer: java.nio.ByteBuffer, rowStride: Int, width: Int, height: Int, rotation: Int, formats: List<BarcodeFormat>): Pair<String, BarcodeFormat>? {
        val luma = ByteArray(width * height)
        for (row in 0 until height) {
            buffer.position(row * rowStride)
            buffer.get(luma, row * width, width)
        }
        decodeLuma(luma, width, height, formats)?.let { return it }
        if (rotation != 90 && rotation != 270) return null
        return decodeLuma(rotate90(luma, width, height), height, width, formats)
    }

    /** Gira 90° no sentido horário (os códigos de barras de uma dimensão precisam da imagem em pé). */
    fun rotate90(luma: ByteArray, width: Int, height: Int): ByteArray {
        val out = ByteArray(luma.size)
        for (y in 0 until height) for (x in 0 until width) out[x * height + (height - 1 - y)] = luma[y * width + x]
        return out
    }
}
