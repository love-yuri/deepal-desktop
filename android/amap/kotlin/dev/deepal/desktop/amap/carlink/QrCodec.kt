package dev.deepal.desktop.amap.carlink

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter

/** 二维码位图：引擎可能直接下发图片，也可能只给内容文本，后者用高德自带的 zxing 画出来。 */
internal object QrCodec {
    private const val kSize = 384 // 编码位图边长（像素）
    private const val kMaxImage = 2048 // 直接下发图片的最大边长
    private const val kMaxText = 4096 // 文本二维码的最大字节数

    /**
     * 解析引擎下发的数据：图片字节直接解码显示；否则按 UTF-8 文本重新生成二维码。
     * 与 CarUI 的 qrBitmap 一致，避免把 PNG 字节当成文本再编码一层。
     */
    fun resolve(data: ByteArray): Bitmap? {
        decode(data)?.let { return it }
        if (data.size > kMaxText) {
            return null
        }
        val content = String(data, Charsets.UTF_8).trim()
        if (content.isEmpty() || content.contains('\uFFFD')) {
            return null
        }
        return encode(content)
    }

    /** 引擎下发的是图片时直接解码；不是有效图片时返回空。 */
    fun decode(image: ByteArray): Bitmap? {
        if (image.isEmpty()) {
            return null
        }
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(image, 0, image.size, options)
        if (options.outWidth <= 0 || options.outHeight <= 0 ||
            options.outWidth > kMaxImage || options.outHeight > kMaxImage) {
            return null
        }
        // 面板只有 240 dp。大图直接按二次幂采样，保留至少与本地生成的二维码相同的分辨率。
        options.inJustDecodeBounds = false
        options.inSampleSize = 1
        val side = minOf(options.outWidth, options.outHeight)
        while (side / (options.inSampleSize * 2) >= kSize) options.inSampleSize *= 2
        return BitmapFactory.decodeByteArray(image, 0, image.size, options)
    }

    /** 生成二维码位图；内容无效时返回空。 */
    fun encode(content: String): Bitmap? {
        if (content.isEmpty()) {
            return null
        }
        return runCatching {
            val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, kSize, kSize, mapOf(EncodeHintType.MARGIN to 1))
            val pixels = IntArray(matrix.width * matrix.height)
            for (y in 0 until matrix.height) {
                val row = y * matrix.width
                for (x in 0 until matrix.width) {
                    pixels[row + x] = if (matrix.get(x, y)) Color.BLACK else Color.WHITE
                }
            }
            Bitmap.createBitmap(pixels, matrix.width, matrix.height, Bitmap.Config.RGB_565)
        }.getOrNull()
    }
}
