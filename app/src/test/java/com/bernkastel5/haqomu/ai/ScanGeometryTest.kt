package com.bernkastel5.haqomu.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * Геометрия скана на синтетических страницах (тёмные полосы на светлом фоне):
 * строки, колонки, наклон и область запроса. Тесты не зависят от Android и
 * проверяют те же правила, по которым экран скана вырезает строку с точкой.
 */
class ScanGeometryTest {

    /** Нарисовать закрашенный прямоугольник в массиве яркости. */
    private fun rect(lum: IntArray, w: Int, h: Int, x0: Int, y0: Int, x1: Int, y1: Int, value: Int = 20) {
        val l = maxOf(0, x0)
        val r = minOf(w, x1)
        val t = maxOf(0, y0)
        val b = minOf(h, y1)
        for (y in t until b) for (x in l until r) lum[y * w + x] = value
    }

    /**
     * Страница из полос: каждая строка — набор блоков (x0..x1), высота [lineH],
     * шаг [pitch]; [slope] наклоняет строки вверх вправо (y = y0 - (x - cx) * slope),
     * что совпадает с положительным углом в [ScanGeometry.estimateSkew].
     */
    private fun page(
        w: Int,
        h: Int,
        lines: Int,
        pitch: Int,
        lineH: Int,
        blocks: List<Pair<Int, Int>>,
        top: Int = 60,
        slope: Double = 0.0,
        value: Int = 20,
    ): IntArray {
        val lum = IntArray(w * h) { 245 }
        for (i in 0 until lines) {
            val y0 = top + i * pitch
            for ((bx0, bx1) in blocks) {
                for (x in bx0 until bx1) {
                    val yy = y0 - Math.round((x - w / 2.0) * slope).toInt()
                    rect(lum, w, h, x, yy, x + 1, yy + lineH, value)
                }
            }
        }
        return lum
    }

    // ------------------------------------------------------------ строки и колонки

    @Test
    fun findsAllLinesAndTypicalHeight() {
        val w = 800
        val h = 700
        val lum = page(w, h, lines = 8, pitch = 60, lineH = 26, blocks = listOf(120 to 680))
        val p = ScanGeometry.analyze(lum, w, h)
        assertEquals(8, p.bands.size)
        assertEquals(26, p.typical)
        assertEquals(0.0, p.slope, 1e-9)
        for (b in p.bands) {
            assertEquals(26, b.height)
            assertEquals(1, b.blocks.size)
            assertEquals(120, b.blocks[0].left)
            assertEquals(680, b.blocks[0].right)
        }
    }

    @Test
    fun findsTwoColumnBlocksInOneLine() {
        val w = 800
        val h = 500
        // между колонками 120 пикселей — больше 2.5 высоты строки (26)
        val lum = page(w, h, lines = 6, pitch = 60, lineH = 26, blocks = listOf(60 to 340, 480 to 760))
        val p = ScanGeometry.analyze(lum, w, h)
        assertEquals(6, p.bands.size)
        for (b in p.bands) {
            assertEquals(2, b.blocks.size)
            assertEquals(60, b.blocks[0].left)
            assertEquals(340, b.blocks[0].right)
            assertEquals(480, b.blocks[1].left)
            assertEquals(760, b.blocks[1].right)
        }
    }

    @Test
    fun ignoresSpecksAndKeepsBodyLines() {
        val w = 800
        val h = 600
        val lum = page(w, h, lines = 5, pitch = 70, lineH = 28, blocks = listOf(100 to 700))
        // одиночная точка-соринка над текстом
        rect(lum, w, h, 400, 10, 403, 13)
        val p = ScanGeometry.analyze(lum, w, h)
        assertEquals(5, p.bands.size)
        assertTrue(p.bands.all { it.height == 28 })
    }

    @Test
    fun blankPageGivesNoBands() {
        val w = 400
        val h = 500
        val p = ScanGeometry.analyze(IntArray(w * h) { 250 }, w, h)
        assertEquals(0, p.bands.size)
        assertEquals(0, p.typical)
    }

    @Test
    fun lightTextOnDarkIsDetected() {
        val w = 800
        val h = 500
        val lum = page(w, h, lines = 5, pitch = 60, lineH = 24, blocks = listOf(100 to 700), value = 240)
        // тёмный фон вместо светлого
        for (i in lum.indices) if (lum[i] == 245) lum[i] = 15
        val p = ScanGeometry.analyze(lum, w, h)
        assertEquals(5, p.bands.size)
    }

    // ------------------------------------------------------------ наклон

    @Test
    fun estimatesPositiveSkew() {
        val w = 800
        val h = 700
        val deg = 1.5
        val lum = page(w, h, lines = 8, pitch = 64, lineH = 24, blocks = listOf(60 to 740), slope = Math.tan(Math.toRadians(deg)))
        val angle = ScanGeometry.estimateSkew(lum, w, h)
        assertTrue("оценка $angle", abs(angle - deg) <= 0.35)
    }

    @Test
    fun estimatesNegativeSkew() {
        val w = 800
        val h = 700
        val deg = -2.0
        val lum = page(w, h, lines = 8, pitch = 64, lineH = 24, blocks = listOf(60 to 740), slope = Math.tan(Math.toRadians(deg)))
        val angle = ScanGeometry.estimateSkew(lum, w, h)
        assertTrue("оценка $angle", abs(angle - deg) <= 0.35)
    }

    @Test
    fun straightPageEstimatesZero() {
        val w = 800
        val h = 600
        val lum = page(w, h, lines = 8, pitch = 60, lineH = 24, blocks = listOf(80 to 720))
        assertEquals(0.0, ScanGeometry.estimateSkew(lum, w, h), 1e-9)
    }

    @Test
    fun skewedPageStillYieldsLinesAndCrop() {
        val w = 800
        val h = 700
        val deg = 1.8
        val slope = Math.tan(Math.toRadians(deg))
        val lum = page(w, h, lines = 8, pitch = 64, lineH = 24, blocks = listOf(80 to 720), slope = slope)
        val p = ScanGeometry.analyze(lum, w, h)
        assertEquals(8, p.bands.size)
        assertTrue(abs(p.slope - slope) < 0.01)
        // точка на середине третьей строки
        val band = p.bands[2]
        val yLine = 60 + 2 * 64 + 12 - Math.round((100 - w / 2.0) * slope).toInt()
        val c = ScanGeometry.cropAt(p, 100, yLine)
        assertTrue(c.top <= band.top || c.top <= band.top + 2)
        assertTrue(c.bottom >= band.bottom - 2)
        assertTrue(c.dotX in c.left until c.right)
        assertTrue(c.dotY in c.top until c.bottom)
    }

    // ------------------------------------------------------------ область запроса

    @Test
    fun cropCoversLineAndColumnOnly() {
        val w = 800
        val h = 800
        val lum = page(w, h, lines = 8, pitch = 80, lineH = 26, blocks = listOf(60 to 340, 480 to 760), top = 60)
        val p = ScanGeometry.analyze(lum, w, h)
        assertEquals(8, p.bands.size)
        val third = p.bands[3]
        val yMid = (third.top + third.bottom) / 2
        // тап в правой колонке (x = 600)
        val c = ScanGeometry.cropAt(p, 600, yMid)
        // по вертикали строка целиком и соседние строки не задеты
        assertTrue(c.top <= third.top)
        assertTrue(c.bottom >= third.bottom)
        assertTrue(c.top > p.bands[2].bottom)
        assertTrue(c.bottom < p.bands[4].top)
        // по горизонтали только правая колонка с полями
        assertTrue(c.left < 480 && c.left > 340)
        assertTrue(c.right > 760 || c.right == w)
        assertEquals(600, c.dotX)
        assertEquals(yMid, c.dotY)
    }

    @Test
    fun cropOnSecondLineStaysBetweenNeighbors() {
        val w = 800
        val h = 800
        val lum = page(w, h, lines = 8, pitch = 80, lineH = 26, blocks = listOf(60 to 760), top = 60)
        val p = ScanGeometry.analyze(lum, w, h)
        val line = p.bands[1]
        val c = ScanGeometry.cropAt(p, 400, (line.top + line.bottom) / 2)
        assertEquals(line.top, p.bands[1].top)
        assertTrue(c.top > 60 + 0 * 80 + 13) // ниже середины первой строки
        assertTrue(c.bottom < 60 + 2 * 80 + 13) // выше середины третьей строки
    }

    @Test
    fun cropInEmptyRightMarginStillDotsInside() {
        val w = 800
        val h = 600
        val lum = page(w, h, lines = 5, pitch = 80, lineH = 26, blocks = listOf(100 to 500), top = 60)
        val p = ScanGeometry.analyze(lum, w, h)
        val line = p.bands[1]
        // тап далеко справа от колонки, но на высоте строки
        val c = ScanGeometry.cropAt(p, 740, line.top + 10)
        assertTrue(c.dotX in c.left until c.right)
        assertTrue(c.dotY in c.top until c.bottom)
        assertEquals(740, c.dotX)
    }

    @Test
    fun cropInBigBlankMarginFallsBackAroundTap() {
        val w = 800
        val h = 900
        val lum = page(w, h, lines = 3, pitch = 70, lineH = 24, blocks = listOf(100 to 500), top = 40)
        val p = ScanGeometry.analyze(lum, w, h)
        // точка на 500 пикселей ниже последней строки
        val c = ScanGeometry.cropAt(p, 300, 700)
        assertEquals(700, c.dotY)
        assertEquals(300, c.dotX)
        assertTrue(c.height >= 120)
        assertTrue(c.width >= w * 0.7)
    }

    @Test
    fun fallbackOnPageWithoutBands() {
        val p = ScanGeometry.Page(640, 480, emptyList(), 0, 0.0)
        val c = ScanGeometry.cropAt(p, 320, 240)
        assertEquals(320, c.dotX)
        assertEquals(240, c.dotY)
        assertTrue(c.left <= 320 && c.right >= 320)
        assertTrue(c.top <= 240 && c.bottom >= 240)
        // точка у самого края остаётся внутри кадра
        val corner = ScanGeometry.cropAt(p, 0, 0)
        assertEquals(0, corner.left)
        assertEquals(0, corner.top)
        assertEquals(0, corner.dotX)
        assertEquals(0, corner.dotY)
    }

    @Test
    fun cropClampsOutOfRangeTap() {
        val w = 800
        val h = 600
        val lum = page(w, h, lines = 4, pitch = 80, lineH = 26, blocks = listOf(60 to 700), top = 60)
        val p = ScanGeometry.analyze(lum, w, h)
        val c = ScanGeometry.cropAt(p, -50, 5000)
        assertTrue(c.dotX in c.left until c.right)
        assertTrue(c.dotY in c.top until c.bottom)
    }

    // ------------------------------------------------------------ вырезка

    @Test
    fun extractCopiesPixelsAndPadsOutside() {
        val w = 100
        val h = 60
        val lum = IntArray(w * h) { 245 }
        for (y in 20 until 40) for (x in 10 until 90) lum[y * w + x] = 10
        val p = ScanGeometry.Page(w, h, emptyList(), 0, 0.0)
        val crop = ScanGeometry.Crop(left = 0, top = 15, right = 100, bottom = 45, dotX = 50, dotY = 30)
        val cut = ScanGeometry.extract(lum, w, h, p, crop)
        assertEquals(100 * 30, cut.size)
        assertEquals(10, cut[10 * 100 + 50])
        assertEquals(245, cut[2 * 100 + 50])
        // область, выходящая за страницу, остаётся белой
        val outside = ScanGeometry.Crop(left = -10, top = -5, right = 50, bottom = 45, dotX = 5, dotY = 5)
        val cut2 = ScanGeometry.extract(lum, w, h, p, outside)
        assertEquals(60 * 50, cut2.size)
        assertEquals(255, cut2[0])
        assertEquals(255, cut2[35 * 60 + 5]) // точке (−5, 30) на странице места нет
        assertEquals(10, cut2[(25 - (-5)) * 60 + (15 - (-10))]) // (15, 25) — чернила
    }

    @Test
    fun extractStraightensSkewedLine() {
        val w = 800
        val h = 500
        val deg = 1.5
        val slope = Math.tan(Math.toRadians(deg))
        val lum = page(w, h, lines = 6, pitch = 64, lineH = 24, blocks = listOf(60 to 740), top = 50, slope = slope)
        val p = ScanGeometry.analyze(lum, w, h)
        val band = p.bands[2]
        // точка в середине третьей строки по её наклону
        val x = 400
        val y = 50 + 2 * 64 + 12 - Math.round((x - w / 2.0) * slope).toInt()
        val crop = ScanGeometry.cropAt(p, x, y)
        val cut = ScanGeometry.extract(lum, w, h, p, crop)
        val cw = crop.width
        val ch = crop.height
        // в выпрямленной вырезке строка горизонтальна: в строке на высоте точки тянется полоса чернил
        val rowIndex = (crop.dotY - crop.top)
        var dark = 0
        for (cx in 0 until cw) if (cut[rowIndex * cw + cx] < 100) dark++
        assertTrue("строка в вырезке должна быть сплошной: $dark из $cw", dark > cw / 2)
        // поля кадра над строкой и под ней остаются светлыми: соседние строки не попали
        var topInk = 0
        for (cx in 0 until cw) if (cut[2 * cw + cx] < 100) topInk++
        var bottomInk = 0
        for (cx in 0 until cw) if (cut[(ch - 3) * cw + cx] < 100) bottomInk++
        assertTrue("над строкой чисто: $topInk", topInk * 10 < cw)
        assertTrue("под строкой чисто: $bottomInk", bottomInk * 10 < cw)
        assertTrue(ch >= 24)
    }

    @Test
    fun offsetAtIsZeroAtCenterAndGrowsWithX() {
        assertEquals(0, ScanGeometry.offsetAt(400, 800, 0.05))
        assertEquals(-20, ScanGeometry.offsetAt(0, 800, 0.05))
        assertEquals(20, ScanGeometry.offsetAt(800, 800, 0.05))
        assertEquals(0, ScanGeometry.offsetAt(10, 800, 0.0))
    }

    // ------------------------------------------------------------ масштаб кадра

    @Test
    fun modelScaleRaisesSmallLinesAndKeepsBigOnes() {
        // мелкая строка 300x24: увеличиваем до ~3x (высота ~72)
        val small = ScanCrop.boundedScale(300, 24)
        assertTrue(small > 1.5 && small <= 3.0)
        // очень широкая строка: ширина ограничена
        val wide = ScanCrop.boundedScale(4000, 60)
        assertTrue(4000 * wide <= 2400.5)
        assertTrue(4000 * wide > 2000)
        // кадр уже предела — не увеличиваем сверх разумного
        val big = ScanCrop.boundedScale(2000, 200)
        assertEquals(1.0, big, 1e-9)
        // площадь не больше миллиона пикселей
        val area = ScanCrop.boundedScale(1800, 1200)
        assertTrue(1800 * area * 1200 * area <= 1_000_001)
        assertTrue(area < 1.0)
    }

    @Test
    fun dotMappingAndRadius() {
        assertEquals(50, ScanCrop.scaledDot(25, 100, 200))
        assertEquals(0, ScanCrop.scaledDot(0, 100, 200))
        assertEquals(198, ScanCrop.scaledDot(99, 100, 200))
        assertEquals(0, ScanCrop.scaledDot(5, 0, 10))
        assertTrue(ScanCrop.dotRadius(30) >= 3)
        assertEquals(11, ScanCrop.dotRadius(100))
        assertTrue(ScanCrop.dotRadius(1000) <= 110)
    }

    @Test
    fun prepareReturnsFrameWithPointInside() {
        val w = 800
        val h = 600
        val lum = page(w, h, lines = 5, pitch = 80, lineH = 26, blocks = listOf(60 to 740), top = 60)
        val ready = ScanCrop.prepare(lum, w, h, 300, 60 + 2 * 80 + 13)
        assertEquals(ready.crop.width, ready.width)
        assertEquals(ready.crop.height, ready.height)
        assertEquals(ready.crop.width * ready.crop.height, ready.lum.size)
        assertTrue(ready.crop.dotX in ready.crop.left until ready.crop.right)
        assertTrue(ready.crop.dotY in ready.crop.top until ready.crop.bottom)
        val x = ready.crop.dotX - ready.crop.left
        val y = ready.crop.dotY - ready.crop.top
        assertTrue(ready.lum[y * ready.width + x] < 100) // точка попала в строку
    }

    @Test
    fun prepareWithPrecomputedPageGivesSameCrop() {
        val w = 800
        val h = 600
        val lum = page(w, h, lines = 5, pitch = 80, lineH = 26, blocks = listOf(60 to 740), top = 60)
        val p = ScanCrop.analyze(lum, w, h)
        val direct = ScanCrop.prepare(lum, w, h, 200, 150)
        val reused = ScanCrop.prepare(p, lum, w, h, 200, 150)
        assertEquals(direct.crop, reused.crop)
        assertNotNull(reused.page.bands.firstOrNull())
    }
}
