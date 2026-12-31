package com.bernkastel5.haqomu.ai

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.Base64
import java.io.ByteArrayOutputStream
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Картинки для запроса к ИИ: яркость страницы, кадр со строкой и красной точкой,
 * PNG в base64.
 *
 * Почему PNG, а не JPEG: текст на кадре мелкий и контрастный, JPEG размывает края
 * букв и красную точку; PNG без потерь и для серого текста весит немного. Радиус
 * точки и масштаб кадра — из [ScanCrop], чтобы экран и тесты считали одинаково.
 */
object AiImaging {

    const val MIME = "image/png"

    /** Яркость 0..255 по странице (серый): из неё геометрия ищет строки. */
    fun luminance(bitmap: Bitmap): IntArray {
        val w = bitmap.width
        val h = bitmap.height
        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
        val out = IntArray(w * h)
        for (i in pixels.indices) {
            val p = pixels[i]
            val r = (p shr 16) and 0xFF
            val g = (p shr 8) and 0xFF
            val b = p and 0xFF
            out[i] = (299 * r + 587 * g + 114 * b) / 1000
        }
        return out
    }

    /**
     * Кадр для модели: вырезка [crop] из страницы, увеличенная до удобного размера
     * ([ScanCrop.boundedScale]) и с красной точкой в месте тапа ([crop] задаёт точку
     * в координатах выпрямленной страницы). Возвращает готовый Bitmap.
     */
    fun modelImage(
        lum: IntArray,
        width: Int,
        height: Int,
        page: ScanGeometry.Page,
        crop: ScanGeometry.Crop,
    ): Bitmap {
        val cut = ScanGeometry.extract(lum, width, height, page, crop)
        val cw = max(1, crop.width)
        val ch = max(1, crop.height)
        val pixels = IntArray(cw * ch)
        for (i in pixels.indices) {
            val v = cut.getOrElse(i) { 255 }.coerceIn(0, 255)
            pixels[i] = (0xFF shl 24) or (v shl 16) or (v shl 8) or v
        }
        val source = Bitmap.createBitmap(pixels, cw, ch, Bitmap.Config.ARGB_8888)
        val scale = ScanCrop.boundedScale(cw, ch)
        val sw = max(1, (cw * scale).roundToInt())
        val sh = max(1, (ch * scale).roundToInt())
        val scaled = if (sw == cw && sh == ch) {
            source
        } else {
            Bitmap.createScaledBitmap(source, sw, sh, true)
        }
        // Битмап из пикселей неизменяемый, а рисовать по нему точку нельзя: переносим
        // масштабированный кадр на изменяемый и дальше рисуем на нём.
        val target = Bitmap.createBitmap(sw, sh, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(target)
        canvas.drawBitmap(scaled, 0f, 0f, null)
        val dotX = ScanCrop.scaledDot(crop.dotX - crop.left, cw, sw).toFloat()
        val dotY = ScanCrop.scaledDot(crop.dotY - crop.top, ch, sh).toFloat()
        val radius = ScanCrop.dotRadius(sh).toFloat()
        // Белый ободок: на тёмных буквах красная точка иначе сливается с чернилами.
        val ring = Paint().apply {
            color = Color.WHITE
            isAntiAlias = true
            style = Paint.Style.FILL
        }
        val dot = Paint().apply {
            color = Color.RED
            isAntiAlias = true
            style = Paint.Style.FILL
        }
        canvas.drawCircle(dotX, dotY, radius * 1.3f, ring)
        canvas.drawCircle(dotX, dotY, radius, dot)
        if (scaled !== source && scaled !== target) scaled.recycle()
        source.recycle()
        return target
    }

    /** PNG в base64 без переводов строк. */
    fun encodePng(bitmap: Bitmap): String {
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }

    /** Кадр для модели сразу в base64 PNG. */
    fun modelPngBase64(
        lum: IntArray,
        width: Int,
        height: Int,
        page: ScanGeometry.Page,
        crop: ScanGeometry.Crop,
    ): String = encodePng(modelImage(lum, width, height, page, crop))
}
