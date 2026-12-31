package com.bernkastel5.haqomu.ai

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Подготовка кадра для модели: разбор страницы, выбор области под тапом, вырезка
 * и масштаб, в котором кадр уходит в сеть.
 *
 * Тонкая надстройка над [ScanGeometry] без Android: удобна для тестов и для экрана
 * скана (разбор страницы делается один раз, а тап только выбирает область).
 */
object ScanCrop {

    /** Готовая вырезка: область, пиксели яркости выпрямленного кадра и точка в нём. */
    data class Ready(
        val page: ScanGeometry.Page,
        val crop: ScanGeometry.Crop,
        val lum: IntArray,
        val width: Int,
        val height: Int,
    )

    /** Разбор страницы (наклон, строки, колонки). Дороже всего, делается один раз. */
    fun analyze(lum: IntArray, width: Int, height: Int): ScanGeometry.Page =
        ScanGeometry.analyze(lum, width, height)

    /** Тап по выпрямленной странице: область запроса и её пиксели. */
    fun prepare(
        page: ScanGeometry.Page,
        lum: IntArray,
        width: Int,
        height: Int,
        tapX: Int,
        tapY: Int,
    ): Ready {
        val crop = ScanGeometry.cropAt(page, tapX, tapY)
        val cut = ScanGeometry.extract(lum, width, height, page, crop)
        return Ready(page, crop, cut, max(1, crop.width), max(1, crop.height))
    }

    /** Разбор и вырезка одним вызовом (для тестов и простых случаев). */
    fun prepare(
        lum: IntArray,
        width: Int,
        height: Int,
        tapX: Int,
        tapY: Int,
    ): Ready = prepare(analyze(lum, width, height), lum, width, height, tapX, tapY)

    /**
     * Масштаб кадра перед отправкой модели: строка из скана бывает мелкой, а модель
     * читает тем лучше, чем крупнее буквы. Ориентир — высота строки около 96
     * пикселей, увеличение не выше трёх раз, ширина не шире [MAX_MODEL_WIDTH],
     * а площадь кадра не больше миллиона пикселей. Уменьшение — только если исходный
     * кадр шире предела. Меньше 1.0 не бывает: мелкое не размываем.
     */
    fun boundedScale(width: Int, height: Int): Double {
        val w = max(1, width)
        val h = max(1, height)
        var scale = min(TARGET_LINE_HEIGHT / h, MAX_MODEL_WIDTH / w)
        if (scale > MAX_UPSCALE) scale = MAX_UPSCALE
        if (scale < 1.0) scale = 1.0
        // Пределы ширины и площади действуют всегда: широкий кадр уменьшается даже
        // ниже единицы, иначе он не влез бы в запрос.
        val capWidth = HARD_MAX_WIDTH / w
        if (scale > capWidth) scale = capWidth
        val capArea = kotlin.math.sqrt(MAX_MODEL_PIXELS / (w.toDouble() * h))
        if (scale > capArea) scale = capArea
        return scale
    }

    /** Радиус точки на увеличенном кадре: заметная, но не закрывает слово. */
    fun dotRadius(scaledHeight: Int): Int = max(3, (scaledHeight * 0.11).roundToInt())

    /** Точка тапа после масштабирования кадра. */
    fun scaledDot(dot: Int, original: Int, scaled: Int): Int =
        if (original <= 0) 0 else (dot.toDouble() * scaled / original).roundToInt().coerceIn(0, max(0, scaled - 1))

    private const val MAX_MODEL_WIDTH = 2000.0
    private const val TARGET_LINE_HEIGHT = 96.0
    private const val MAX_UPSCALE = 3.0
    private const val HARD_MAX_WIDTH = 2400.0
    private const val MAX_MODEL_PIXELS = 1_000_000.0
}
