package com.bernkastel5.haqomu.ai

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.tan

/**
 * Геометрия страницы скана: где строка и какой кусок отдать модели.
 *
 * Зачем это здесь, а не «отправить весь разворот»: модель должна видеть строку крупно,
 * а точку — внутри слова. Поэтому перед запросом страница разбирается по чернилам:
 *  1) наклон страницы оценивается по «остроте» проекции строк;
 *  2) страница выпрямляется сдвигом столбцов по вертикали: v = y + offset(x), где
 *     offset зависит только от x. В системе (x, v) строки горизонтальны, и никакой
 *     интерполяции не нужно — это перестановка пикселей;
 *  3) строки находятся проекцией на v, колонки — разрывами внутри строки;
 *  4) область запроса — колонка строки, по вертикали — до середины промежутка до
 *     соседних строк, а точка внутри области ставится в место тапа.
 *
 * Всё — на арифметике над массивом яркости (0..255), без Android: так проверяется
 * на JVM. Где геометрия не сработала (страница без текста, тап далеко от строки),
 * честно отдаётся прямоугольник вокруг точки.
 */
object ScanGeometry {

    /** Горизонтальный отрезок: колонка текста в строке. */
    data class Span(val left: Int, val right: Int)

    /** Найденная строка: вертикальные границы [top], [bottom] в выпрямленных координатах v. */
    data class Band(val top: Int, val bottom: Int, val blocks: List<Span>) {
        val height: Int get() = bottom - top
    }

    /** Разбор страницы: строки, типичная высота строки и наклон (тангенс угла). */
    data class Page(
        val width: Int,
        val height: Int,
        val bands: List<Band>,
        /** Типичная высота строки (медиана по найденным полосам); 0 — строк нет. */
        val typical: Int,
        /** Наклон, учтённый при выпрямлении: v = y + round((x - width/2) * slope). */
        val slope: Double,
    )

    /**
     * Область запроса: [left], [right) по x и [top], [bottom) по выпрямленной
     * вертикали v. Точка [dotX], [dotY] — тоже в (x, v), её можно ставить в кадр.
     */
    data class Crop(
        val left: Int,
        val top: Int,
        val right: Int,
        val bottom: Int,
        val dotX: Int,
        val dotY: Int,
    ) {
        val width: Int get() = right - left
        val height: Int get() = bottom - top
    }

    private const val MAX_SKEW_DEG = 3.0
    private const val COARSE_STEP = 0.5
    private const val FINE_STEP = 0.1
    /** Острота проекции при наклоне должна превышать остроту без наклона заметно. */
    private const val SKEW_GAIN = 1.02
    /** Меньшие наклоны считаем нулём: оценка на них шумная, а сдвиг — единицы пикселей. */
    private const val SKEW_MIN_DEG = 0.3

    /** Сдвиг столбца при наклоне [slope]: v = y + offset, y = v - offset. */
    fun offsetAt(x: Int, width: Int, slope: Double): Int =
        Math.round((x - width / 2.0) * slope).toInt()

    // ------------------------------------------------------------ наклон

    /**
     * Наклон страницы в градусах: положительный, если строка поднимается вправо
     * (y убывает с x, как при повороте страницы против часовой стрелки), отрицательный —
     * если опускается. Выпрямление: v = y + (x - cx) * tan(угол). 0.0 — наклон не найден.
     *
     * Метод: для нескольких углов колонки изображения сдвигаются по вертикали
     * (сдвиг пропорционален расстоянию от центра) и суммируются в профиль по строкам.
     * Когда строки горизонтальны, края строк на профиле резкие — энергия разности
     * соседних отсчётов максимальна. Работаем на уменьшенной копии (около 400
     * пикселей по ширине), поэтому перебор углов стоит десятки миллисекунд.
     */
    fun estimateSkew(lum: IntArray, width: Int, height: Int): Double {
        if (width < 32 || height < 32 || lum.size < width * height) return 0.0
        val factor = max(1, width / 400)
        val dw = width / factor
        val dh = height / factor
        if (dw < 8 || dh < 8) return 0.0
        val down = DoubleArray(dw * dh)
        for (y in 0 until dh) {
            val y0 = y * factor
            for (x in 0 until dw) {
                val x0 = x * factor
                var sum = 0
                for (yy in 0 until factor) {
                    val row = (y0 + yy) * width
                    for (xx in 0 until factor) sum += lum[row + x0 + xx]
                }
                down[y * dw + x] = sum.toDouble() / (factor * factor)
            }
        }
        val bw = max(4, min(dw, dh) / 24)
        val gridW = (dw + bw - 1) / bw
        val gridH = (dh + bw - 1) / bw
        val grid = DoubleArray(gridW * gridH)
        for (y in 0 until dh) {
            val gy = y / bw
            for (x in 0 until dw) {
                val gi = gy * gridW + x / bw
                val v = down[y * dw + x]
                if (v > grid[gi]) grid[gi] = v
            }
        }
        // Нормировка на фон: делим на медленно меняющуюся освещённость (билинейно).
        val norm = DoubleArray(dw * dh)
        val stepX = max(1, dw / 64)
        val stepY = max(1, dh / 64)
        val samples = ArrayList<Double>((dw / stepX + 1) * (dh / stepY + 1))
        for (y in 0 until dh) {
            val fy = ((y + 0.5) / bw - 0.5).coerceIn(0.0, (gridH - 1).toDouble())
            val iy = fy.toInt().coerceIn(0, max(0, gridH - 2))
            val ty = fy - iy
            for (x in 0 until dw) {
                val fx = ((x + 0.5) / bw - 0.5).coerceIn(0.0, (gridW - 1).toDouble())
                val ix = fx.toInt().coerceIn(0, max(0, gridW - 2))
                val tx = fx - ix
                val g00 = grid[iy * gridW + ix]
                val g10 = if (ix + 1 < gridW) grid[iy * gridW + ix + 1] else g00
                val g01 = if (iy + 1 < gridH) grid[(iy + 1) * gridW + ix] else g00
                val g11 = if (ix + 1 < gridW && iy + 1 < gridH) grid[(iy + 1) * gridW + ix + 1] else g01
                val bg = max(
                    8.0,
                    (g00 * (1 - tx) + g10 * tx) * (1 - ty) + (g01 * (1 - tx) + g11 * tx) * ty,
                )
                val v = min(255.0, max(0.0, down[y * dw + x] * (255.0 / bg)))
                norm[y * dw + x] = v
                if (y % stepY == 0 && x % stepX == 0) samples.add(v)
            }
        }
        if (samples.isEmpty()) return 0.0
        samples.sort()
        val p90 = samples[((samples.size - 1) * 90 + 50) / 100]
        val spread = max(30.0, p90)
        val d = IntArray(dw * dh)
        for (i in d.indices) {
            val dark = ((p90 - norm[i]) / spread).coerceIn(0.0, 1.0)
            d[i] = (dark * factor).roundToInt()
        }
        val zero = edgeEnergy(shear(d, dw, dh, 0.0))
        var bestAngle = 0.0
        var bestScore = zero
        var a = -MAX_SKEW_DEG
        while (a <= MAX_SKEW_DEG + 1e-9) {
            val score = edgeEnergy(shear(d, dw, dh, tan(Math.toRadians(a))))
            if (score > bestScore) {
                bestScore = score
                bestAngle = a
            }
            a += COARSE_STEP
        }
        var fine = bestAngle - COARSE_STEP
        val fineEnd = bestAngle + COARSE_STEP
        while (fine <= fineEnd + 1e-9) {
            val score = edgeEnergy(shear(d, dw, dh, tan(Math.toRadians(fine))))
            if (score > bestScore) {
                bestScore = score
                bestAngle = fine
            }
            fine += FINE_STEP
        }
        if (bestScore.toDouble() < zero.toDouble() * SKEW_GAIN) return 0.0
        return (bestAngle * 100).roundToInt() / 100.0
    }

    /** Профиль по строкам после сдвига колонок при наклоне [slope] (тангенс угла). */
    private fun shear(d: IntArray, dw: Int, dh: Int, slope: Double): IntArray {
        val prof = IntArray(dh)
        val cx = dw / 2.0
        for (x in 0 until dw) {
            val o = Math.round((x - cx) * slope).toInt()
            val from = max(0, -o)
            val to = min(dh, dh - o)
            var y = from
            while (y < to) {
                prof[y + o] += d[y * dw + x]
                y++
            }
        }
        return prof
    }

    private fun edgeEnergy(prof: IntArray): Long {
        var sum = 0L
        for (i in 1 until prof.size) {
            val diff = (prof[i] - prof[i - 1]).toLong()
            sum += diff * diff
        }
        return sum
    }

    // ------------------------------------------------------------ чернила и строки

    /** Нормированная на фон яркость (0..255): гасит градиент освещения и тени. */
    private fun normalized(lum: IntArray, width: Int, height: Int): IntArray {
        val bw = max(8, min(width, height) / 24)
        val gridW = (width + bw - 1) / bw
        val gridH = (height + bw - 1) / bw
        val grid = IntArray(gridW * gridH)
        for (y in 0 until height) {
            val gy = y / bw
            for (x in 0 until width) {
                val gi = gy * gridW + x / bw
                val v = lum[y * width + x]
                if (v > grid[gi]) grid[gi] = v
            }
        }
        val out = IntArray(width * height)
        for (y in 0 until height) {
            val fy = ((y + 0.5) / bw - 0.5).coerceIn(0.0, (gridH - 1).toDouble())
            val iy = fy.toInt().coerceIn(0, max(0, gridH - 2))
            val ty = fy - iy
            for (x in 0 until width) {
                val fx = ((x + 0.5) / bw - 0.5).coerceIn(0.0, (gridW - 1).toDouble())
                val ix = fx.toInt().coerceIn(0, max(0, gridW - 2))
                val tx = fx - ix
                val g00 = grid[iy * gridW + ix]
                val g10 = if (ix + 1 < gridW) grid[iy * gridW + ix + 1] else g00
                val g01 = if (iy + 1 < gridH) grid[(iy + 1) * gridW + ix] else g00
                val g11 = if (ix + 1 < gridW && iy + 1 < gridH) grid[(iy + 1) * gridW + ix + 1] else g01
                val bg = max(
                    8.0,
                    (g00 * (1 - tx) + g10 * tx) * (1 - ty) + (g01 * (1 - tx) + g11 * tx) * ty,
                )
                out[y * width + x] = (lum[y * width + x] * (255.0 / bg)).toInt().coerceIn(0, 255)
            }
        }
        return out
    }

    /** Порог Оцу по гистограмме 0..255. */
    private fun otsu(hist: IntArray, total: Int): Int {
        var sumAll = 0L
        for (i in 0..255) sumAll += i.toLong() * hist[i]
        var sumB = 0.0
        var wB = 0
        var best = -1.0
        var threshold = 127
        for (i in 0..255) {
            wB += hist[i]
            if (wB == 0) continue
            val wF = total - wB
            if (wF == 0) break
            sumB += i.toDouble() * hist[i]
            val mB = sumB / wB
            val mF = (sumAll - sumB) / wF
            val v = wB.toDouble() * wF * (mB - mF) * (mB - mF)
            if (v > best) {
                best = v
                threshold = i
            }
        }
        return threshold
    }

    /**
     * Маска чернил: тёмное на светлом; если тёмного больше половины — инвертируем
     * (светлый текст на тёмном). Порог Оцу ограничен сверху, чтобы шум и градиент
     * фона не попадали в чернила.
     */
    private fun inkMask(lum: IntArray, width: Int, height: Int): BooleanArray {
        var norm = normalized(lum, width, height)
        var hist = IntArray(256)
        for (v in norm) hist[v]++
        var dark = norm.count { it <= 127 }
        if (dark > norm.size / 2) {
            norm = IntArray(norm.size) { 255 - norm[it] }
            hist = IntArray(256)
            for (v in norm) hist[v]++
            dark = norm.count { it <= 127 }
            if (dark > norm.size / 2) return BooleanArray(norm.size) { norm[it] <= 127 }
        }
        var threshold = otsu(hist, norm.size)
        var bg = 255
        var v = 255
        while (v >= 0) {
            if (hist[v] > norm.size / 50) {
                bg = v
                break
            }
            v--
        }
        val cap = max(96, bg - 60)
        if (threshold > cap) threshold = cap
        return BooleanArray(norm.size) { norm[it] <= threshold }
    }

    private fun runsOf(flags: BooleanArray): List<IntArray> {
        val out = ArrayList<IntArray>()
        var i = 0
        val n = flags.size
        while (i < n) {
            if (flags[i]) {
                var j = i
                while (j < n && flags[j]) j++
                out.add(intArrayOf(i, j))
                i = j
            } else {
                var j = i
                while (j < n && !flags[j]) j++
                i = j
            }
        }
        return out
    }

    private fun percentile(sorted: IntArray, p: Double): Int {
        if (sorted.isEmpty()) return 0
        val idx = (p * (sorted.size - 1)).roundToInt().coerceIn(0, sorted.size - 1)
        return sorted[idx]
    }

    /** Найти наклон, строки, колонки и типичную высоту строки. */
    fun analyze(lum: IntArray, width: Int, height: Int): Page {
        val empty = Page(width, height, emptyList(), 0, 0.0)
        if (width < 8 || height < 8 || lum.size < width * height) return empty
        val angle = estimateSkew(lum, width, height)
        val slope = if (abs(angle) >= SKEW_MIN_DEG) tan(Math.toRadians(angle)) else 0.0
        val ink = inkMask(lum, width, height)
        var inkCount = 0
        for (b in ink) if (b) inkCount++
        if (inkCount < max(50, width * height / 2000)) return Page(width, height, emptyList(), 0, slope)
        val offsets = IntArray(width) { offsetAt(it, width, slope) }
        val prof = IntArray(height)
        for (x in 0 until width) {
            val o = offsets[x]
            val from = max(0, -o)
            val to = min(height, height - o)
            var y = from
            while (y < to) {
                if (ink[y * width + x]) prof[y + o]++
                y++
            }
        }
        var peak = 0
        for (c in prof) if (c > peak) peak = c
        if (peak < 2) return Page(width, height, emptyList(), 0, slope)
        val rowThr = max(1, peak * 2 / 100)
        val active = BooleanArray(height) { prof[it] > rowThr }
        val rawRuns = runsOf(active)
        val merged = ArrayList<IntArray>()
        for (r in rawRuns) {
            if (merged.isNotEmpty() && r[0] - merged[merged.size - 1][1] <= 1) {
                merged[merged.size - 1][1] = r[1]
            } else {
                merged.add(intArrayOf(r[0], r[1]))
            }
        }
        val segs = ArrayList<IntArray>()
        for (s in merged) {
            if (s[1] - s[0] < 2) continue
            var count = 0
            for (v in s[0] until s[1]) count += prof[v]
            if (count >= 8) segs.add(s)
        }
        if (segs.isEmpty()) return Page(width, height, emptyList(), 0, slope)
        val heights = IntArray(segs.size) { segs[it][1] - segs[it][0] }
        heights.sort()
        val p75 = percentile(heights, 0.75)
        val frag = max(2, (0.45 * p75).roundToInt())
        var body = segs.filter { it[1] - it[0] >= frag }
        if (body.isEmpty()) body = segs
        val maxBand = (3.5 * p75).roundToInt()
        val within = body.filter { it[1] - it[0] <= maxBand }
        if (within.isNotEmpty()) body = within
        val bodyHeights = IntArray(body.size) { body[it][1] - body[it][0] }
        bodyHeights.sort()
        val typical = percentile(bodyHeights, 0.5)
        val bands = ArrayList<Band>(body.size)
        for (s in body) {
            val top = s[0]
            val bottom = s[1]
            val bandHeight = bottom - top
            val colHasInk = BooleanArray(width)
            for (x in 0 until width) {
                val o = offsets[x]
                val from = max(0, top - o)
                val to = min(height, bottom - o)
                var y = from
                while (y < to) {
                    if (ink[y * width + x]) {
                        colHasInk[x] = true
                        break
                    }
                    y++
                }
            }
            val colRuns = runsOf(colHasInk)
            val blocks = ArrayList<Span>()
            if (colRuns.isNotEmpty()) {
                var start = colRuns[0][0]
                for (k in 0 until colRuns.size - 1) {
                    val gap = colRuns[k + 1][0] - colRuns[k][1]
                    if (gap > 2.5 * bandHeight) {
                        blocks.add(Span(start, colRuns[k][1]))
                        start = colRuns[k + 1][0]
                    }
                }
                blocks.add(Span(start, colRuns[colRuns.size - 1][1]))
            }
            bands.add(Band(top, bottom, blocks))
        }
        return Page(width, height, bands, typical, slope)
    }

    // ------------------------------------------------------------ область запроса

    /** Прямоугольник вокруг точки, когда строки не найдены: 80% ширины, 8% высоты. */
    fun fallback(page: Page, x: Int, y: Int): Crop {
        val w = page.width
        val h = page.height
        val bw = (w * 0.8).roundToInt().coerceAtLeast(1).coerceAtMost(w)
        val bh = max(120, (h * 0.08).roundToInt()).coerceAtMost(h)
        val tx = x.coerceIn(0, max(0, w - 1))
        val ty = y.coerceIn(0, max(0, h - 1))
        val left = (tx - bw / 2).coerceIn(0, max(0, w - bw))
        val top = (ty - bh / 2).coerceIn(0, max(0, h - bh))
        val right = min(w, left + bw)
        val bottom = min(h, top + bh)
        return Crop(
            left = left,
            top = top,
            right = right,
            bottom = bottom,
            dotX = tx.coerceIn(left, max(left, right - 1)),
            dotY = ty.coerceIn(top, max(top, bottom - 1)),
        )
    }

    /**
     * Область запроса для точки [x], [y] (координаты исходной страницы): колонка
     * строки, в которой лежит точка, по вертикали — между серединой соседней строки
     * сверху и соседней снизу. Возвращает прямоугольник и точку в выпрямленных
     * координатах (x, v).
     */
    fun cropAt(page: Page, x: Int, y: Int): Crop {
        val w = page.width
        val h = page.height
        if (w < 1 || h < 1) return Crop(0, 0, max(1, w), max(1, h), 0, 0)
        val tx = x.coerceIn(0, w - 1)
        val ty = y.coerceIn(0, h - 1)
        val slope = page.slope
        val tv = (ty + offsetAt(tx, w, slope)).coerceIn(0, h - 1)
        val bands = page.bands
        if (bands.isEmpty()) {
            val c = fallback(page, tx, tv)
            return Crop(c.left, c.top, c.right, min(c.bottom, h), c.dotX, tv.coerceIn(c.top, max(c.top, c.bottom - 1)))
        }
        var idx = 0
        var bestDist = Int.MAX_VALUE
        for (i in bands.indices) {
            val b = bands[i]
            val d = when {
                b.top <= tv && tv <= b.bottom -> 0
                else -> min(abs(tv - b.top), abs(tv - b.bottom))
            }
            if (d < bestDist) {
                bestDist = d
                idx = i
            }
        }
        val band = bands[idx]
        val tolerance = max(band.height, page.typical)
        if (bestDist > tolerance) {
            val c = fallback(page, tx, tv)
            return Crop(c.left, c.top, c.right, min(c.bottom, h), c.dotX, tv.coerceIn(c.top, max(c.top, c.bottom - 1)))
        }
        val hb = band.height
        val bandMid = (band.top + band.bottom) / 2
        val topU: Int
        if (idx > 0) {
            val prev = bands[idx - 1]
            topU = ((prev.top + prev.bottom) / 2 + bandMid) / 2
        } else {
            topU = band.top - (0.35 * hb).roundToInt()
        }
        val bottomU: Int
        if (idx < bands.size - 1) {
            val next = bands[idx + 1]
            bottomU = (bandMid + (next.top + next.bottom) / 2) / 2
        } else {
            bottomU = band.bottom + (0.35 * hb).roundToInt()
        }
        val margin = max(2, hb / 8)
        val cropTop = max(0, min(topU, band.top - margin))
        val cropBottom = min(h, max(bottomU, band.bottom + margin))
        val blocks = band.blocks
        if (blocks.isEmpty()) {
            val c = fallback(page, tx, tv)
            return Crop(c.left, c.top, c.right, min(c.bottom, h), c.dotX, tv.coerceIn(c.top, max(c.top, c.bottom - 1)))
        }
        var block = blocks[0]
        var blockDist = Int.MAX_VALUE
        for (b in blocks) {
            val d = when {
                b.left <= tx && tx <= b.right -> 0
                else -> min(abs(tx - b.left), abs(tx - b.right))
            }
            if (d < blockDist) {
                blockDist = d
                block = b
            }
        }
        if (blockDist > 2 * hb) {
            val c = fallback(page, tx, tv)
            return Crop(c.left, c.top, c.right, min(c.bottom, h), c.dotX, tv.coerceIn(c.top, max(c.top, c.bottom - 1)))
        }
        val padX = max(6, (0.5 * hb).roundToInt())
        val left = max(0, block.left - padX)
        val right = min(w, block.right + padX)
        val dotX = tx.coerceIn(left, max(left, right - 1))
        val dotY = tv.coerceIn(cropTop, max(cropTop, cropBottom - 1))
        return Crop(left, cropTop, right, cropBottom, dotX, dotY)
    }

    /**
     * Вырезать область [crop] из страницы в выпрямленный массив яркости (0..255),
     * размер [Crop.width] на [Crop.height]. Пиксели вне страницы — белые.
     */
    fun extract(lum: IntArray, width: Int, height: Int, page: Page, crop: Crop): IntArray {
        val cw = max(1, crop.width)
        val ch = max(1, crop.height)
        val out = IntArray(cw * ch) { 255 }
        if (lum.size < width * height) return out
        val slope = page.slope
        for (x in 0 until cw) {
            val sx = crop.left + x
            if (sx < 0 || sx >= width) continue
            val o = offsetAt(sx, width, slope)
            for (v in 0 until ch) {
                val sy = crop.top + v - o
                if (sy < 0 || sy >= height) continue
                out[v * cw + x] = lum[sy * width + sx].coerceIn(0, 255)
            }
        }
        return out
    }
}
