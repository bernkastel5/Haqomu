package com.bernkastel5.haqomu.ai

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.Closeable
import java.io.File

/**
 * Документ для скана: PDF (через системный `PdfRenderer`) или картинка (JPEG, PNG и
 * прочее, что умеет декодировать Android).
 *
 * Почему так: PDF рендерится системным `PdfRenderer` (API 21+, без библиотек), а
 * картинка просто декодируется — скан часто приходит как фото или PNG. Файл
 * копируется во внутренний кэш: провайдеры отдают поток, который нельзя перечитать,
 * а нам нужны случайный доступ к страницам PDF и повторный рендер.
 *
 * Ничего никуда не отправляется: документ остаётся в кэше приложения и удаляется
 * при закрытии экрана.
 */
class ScanDocument private constructor(
    /** Имя файла для подписи. */
    val name: String,
    private val pdf: PdfRenderer?,
    private val pfd: ParcelFileDescriptor?,
    private val image: Bitmap?,
    /** Сколько страниц: у картинки — одна. */
    val pageCount: Int,
) : Closeable {

    private var current: PdfRenderer.Page? = null

    /** Копия во внутреннем кэше, которую ScanDocument создал сам: удаляется при close. */
    private var owned: File? = null

    /**
     * Страница [index] как Bitmap, не шире [maxWidth] (PNG-скан с телефона бывает
     * 3000 пикселей: для геометрии и вырезки этого не нужно, а память дорога).
     * Для картинки возвращается она сама, уменьшенная при необходимости.
     */
    fun renderPage(index: Int, maxWidth: Int = 1600): Bitmap? {
        val img = image
        if (img != null) return scaleToWidth(img, maxWidth)
        val renderer = pdf ?: return null
        if (index !in 0 until pageCount) return null
        synchronized(this) {
            current?.close()
            current = null
            val page = try {
                renderer.openPage(index)
            } catch (_: Exception) {
                return null
            }
            try {
                val source = page.width.coerceAtLeast(1)
                val sourceHeight = page.height.coerceAtLeast(1)
                val scale = if (source > maxWidth) maxWidth.toDouble() / source else 1.0
                val w = (source * scale).toInt().coerceAtLeast(1)
                val h = (sourceHeight * scale).toInt().coerceAtLeast(1)
                val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                bitmap.eraseColor(Color.WHITE)
                page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                current = page
                return bitmap
            } catch (_: Exception) {
                try {
                    page.close()
                } catch (_: Exception) {
                }
                current = null
                return null
            }
        }
    }

    private fun scaleToWidth(bitmap: Bitmap, maxWidth: Int): Bitmap {
        if (bitmap.width <= maxWidth) return bitmap
        val scale = maxWidth.toDouble() / bitmap.width
        val h = (bitmap.height * scale).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(bitmap, maxWidth, h, true)
    }

    override fun close() {
        synchronized(this) {
            try {
                current?.close()
            } catch (_: Exception) {
            }
            current = null
            try {
                pdf?.close()
            } catch (_: Exception) {
            }
            try {
                pfd?.close()
            } catch (_: Exception) {
            }
            // Битмап картинки не освобождаем вручную: экран может ещё рисовать его
            // в этом кадре, а сборщик мусора сделает это сам, когда ссылок не останется.
            owned?.delete()
            owned = null
        }
    }

    companion object {

        private val PDF_MAGIC = byteArrayOf(0x25, 0x50, 0x44, 0x46, 0x2D) // %PDF-

        private fun hasPdfMagic(file: File): Boolean {
            return try {
                val head = ByteArray(PDF_MAGIC.size)
                val read = file.inputStream().use { it.read(head) }
                read == PDF_MAGIC.size && head.contentEquals(PDF_MAGIC)
            } catch (_: Exception) {
                false
            }
        }

        /** Расширения, которые скан открывает. */
        val EXTENSIONS = listOf("pdf", "jpg", "jpeg", "png", "webp", "bmp", "heic", "heif")

        /** MIME-типы для системного выбора файла. */
        val MIME_TYPES = arrayOf("application/pdf", "image/*")

        /**
         * Открыть документ из `content://` или файла: копия во внутренний кэш
         * (`cacheDir/scan`), затем PDF через `PdfRenderer` или картинка через
         * декодер. null — формат не поддержан или файл не открылся.
         */
        fun open(context: Context, uri: Uri): ScanDocument? {
            val display = displayName(context, uri)
            val cacheFile = copyToCache(context, uri, display) ?: return null
            val document = openFile(cacheFile, display.ifBlank { cacheFile.name })
            if (document == null) {
                cacheFile.delete()
                return null
            }
            document.owned = cacheFile
            return document
        }

        /**
         * Открыть файл: PDF определяется по расширению или по началу `%PDF`, всё
         * остальное пробуется декодером картинок (провайдеры часто отдают файл без
         * расширения). null — формат не поддержан или файл не открылся.
         */
        fun openFile(file: File, name: String = file.name): ScanDocument? {
            if (!file.isFile || file.length() == 0L) return null
            val ext = file.extension.lowercase()
            return try {
                if (ext == "pdf" || hasPdfMagic(file)) {
                    val pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
                    val renderer = try {
                        PdfRenderer(pfd)
                    } catch (e: Exception) {
                        pfd.close()
                        null
                    }
                    if (renderer == null) {
                        null
                    } else if (renderer.pageCount <= 0) {
                        renderer.close()
                        pfd.close()
                        null
                    } else {
                        ScanDocument(name, renderer, pfd, null, renderer.pageCount)
                    }
                } else {
                    val bitmap = android.graphics.BitmapFactory.decodeFile(file.absolutePath)
                    if (bitmap == null) null else ScanDocument(name, null, null, bitmap, 1)
                }
            } catch (_: Exception) {
                null
            }
        }

        private fun displayName(context: Context, uri: Uri): String {
            try {
                context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                    ?.use { cursor ->
                        if (cursor.moveToFirst()) {
                            val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                            if (index >= 0) {
                                val value = cursor.getString(index)
                                if (!value.isNullOrBlank()) return value
                            }
                        }
                    }
            } catch (_: Exception) {
            }
            return uri.lastPathSegment?.substringAfterLast('/').orEmpty()
        }

        private fun copyToCache(context: Context, uri: Uri, display: String): File? {
            val dir = File(context.cacheDir, "scan")
            dir.mkdirs()
            val safeName = display.substringAfterLast('/').ifBlank { "scan" }
            val out = File(dir, "${System.currentTimeMillis()}_$safeName")
            val copied = try {
                val input = context.contentResolver.openInputStream(uri)
                if (input == null) {
                    false
                } else {
                    input.use { src -> out.outputStream().use { dst -> src.copyTo(dst, 256 * 1024) } }
                    true
                }
            } catch (_: Exception) {
                false
            }
            if (copied && out.isFile && out.length() > 0) return out
            // Провайдер не отдал поток напрямую — пробуем через дескриптор.
            try {
                val pfd = context.contentResolver.openFileDescriptor(uri, "r")
                if (pfd != null) {
                    ParcelFileDescriptor.AutoCloseInputStream(pfd).use { src ->
                        out.outputStream().use { dst -> src.copyTo(dst, 256 * 1024) }
                    }
                }
            } catch (_: Exception) {
            }
            if (out.isFile && out.length() > 0) return out
            out.delete()
            return null
        }
    }
}
