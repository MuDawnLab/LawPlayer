package com.lovemyshelf.lawplayer

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.RectF
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * 쪽 그림 한 부분의 '글자 먹 자리'(어두운 점).
 * 칸(i, j) ↔ 쪽 display pt: x = x0 + i / ppx, y = y0 + j / ppy.
 * 글자 층(PDF 안의 글자)은 믿지 않고, 늘 실제 쪽 그림의 점으로 글자를 찾아요(스캔한 쪽도 같게).
 */
class Raster(val w: Int, val h: Int, val x0: Float, val y0: Float, val ppx: Float, val ppy: Float, val ink: BooleanArray) {
    fun ptX(i: Float) = x0 + i / ppx
    fun ptY(j: Float) = y0 + j / ppy
    fun colOf(x: Float) = (x - x0) * ppx
    fun rowOf(y: Float) = (y - y0) * ppy
}

/** 화면 스레드와 일하는 스레드가 따로 쓰는 그릇(매번 큰 배열을 새로 만들지 않게) */
class RasterBuf {
    var px = IntArray(0)
}

/** 쪽 그림에서 찾은 글줄 하나(쪽 display pt). cl은 글자 덩어리 [왼쪽, 오른쪽, …] */
class TextLine(val top: Float, val bottom: Float, val left: Float, val right: Float, val cl: FloatArray) {
    val height get() = bottom - top
}

object TextFinder {

    // ───────────────────────── 그림 → 먹 자리 ─────────────────────────

    /**
     * bmp는 쪽 전체를 그린 그림(왼쪽 위가 쪽의 0,0). region(쪽 pt) 부분만 읽어요.
     */
    fun raster(bmp: Bitmap, pageW: Float, pageH: Float, region: RectF, buf: RasterBuf): Raster? {
        if (pageW <= 0f || pageH <= 0f) return null
        return rasterAt(bmp, 0f, 0f, bmp.width / pageW, bmp.height / pageH, region, buf)
    }

    /** bmp의 왼쪽 위가 쪽 (bx, by)이고 1pt가 ppx×ppy 점인 그림(확대해서 그린 부분 그림)에서 region만 읽어요. */
    fun rasterAt(bmp: Bitmap, bx: Float, by: Float, ppx: Float, ppy: Float, region: RectF, buf: RasterBuf): Raster? {
        if (bmp.isRecycled || ppx <= 0f || ppy <= 0f) return null
        val c0 = floor((region.left - bx) * ppx).toInt().coerceIn(0, bmp.width)
        val c1 = ceil((region.right - bx) * ppx).toInt().coerceIn(0, bmp.width)
        val r0 = floor((region.top - by) * ppy).toInt().coerceIn(0, bmp.height)
        val r1 = ceil((region.bottom - by) * ppy).toInt().coerceIn(0, bmp.height)
        val w = c1 - c0
        val h = r1 - r0
        if (w < 4 || h < 4) return null
        val n = w * h
        if (buf.px.size < n) buf.px = IntArray(n)
        val px = buf.px
        try {
            bmp.getPixels(px, 0, w, c0, r0, w, h)
        } catch (e: Exception) {
            return null
        }
        val lum = IntArray(n)
        for (i in 0 until n) {
            val c = px[i]
            lum[i] = (Color.red(c) * 299 + Color.green(c) * 587 + Color.blue(c) * 114) / 1000
        }
        // 적분 슬라이딩 윈도우 기반 Sauvola 지역 적응 이진화 (CalcCfg 연동)
        val cfg = CalcCfg.current
        val rad = cfg.sauvolaWin / 2
        val kSauvola = cfg.sauvolaK
        val rSauvola = 128.0
        val colSum = IntArray(w)
        val colSq = IntArray(w)
        val ink = BooleanArray(n)
        val initBot = min(h - 1, rad)
        for (y in 0..initBot) {
            val base = y * w
            for (x in 0 until w) {
                val v = lum[base + x]
                colSum[x] += v
                colSq[x] += v * v
            }
        }
        for (y in 0 until h) {
            val yTop = max(0, y - rad)
            val yBot = min(h - 1, y + rad)
            if (y > 0) {
                val addRow = y + rad
                if (addRow < h) {
                    val base = addRow * w
                    for (x in 0 until w) {
                        val v = lum[base + x]
                        colSum[x] += v
                        colSq[x] += v * v
                    }
                }
                val remRow = y - rad - 1
                if (remRow >= 0) {
                    val base = remRow * w
                    for (x in 0 until w) {
                        val v = lum[base + x]
                        colSum[x] -= v
                        colSq[x] -= v * v
                    }
                }
            }
            val rowH = yBot - yTop + 1
            var winSum = 0L
            var winSq = 0L
            val initRight = min(w - 1, rad)
            for (x in 0..initRight) {
                winSum += colSum[x]
                winSq += colSq[x]
            }
            val base = y * w
            for (x in 0 until w) {
                if (x > 0) {
                    val addCol = x + rad
                    if (addCol < w) { winSum += colSum[addCol]; winSq += colSq[addCol] }
                    val remCol = x - rad - 1
                    if (remCol >= 0) { winSum -= colSum[remCol]; winSq -= colSq[remCol] }
                }
                val xLeft = max(0, x - rad)
                val xRight = min(w - 1, x + rad)
                val cnt = (rowH * (xRight - xLeft + 1)).toDouble()
                val mean = winSum / cnt
                val variance = max(0.0, winSq / cnt - mean * mean)
                val std = sqrt(variance)
                val thr = mean * (1.0 + kSauvola * (std / rSauvola - 1.0))
                ink[base + x] = lum[base + x] < thr
            }
        }
        return Raster(w, h, bx + c0 / ppx, by + r0 / ppy, ppx, ppy, ink)
    }

    // ───────────────────────── 줄 찾기 ─────────────────────────

    private class Band(var top: Int, var bottom: Int) {
        val height get() = bottom - top + 1
    }

    private fun rowCounts(r: Raster, ca: Int, cb: Int, ra: Int, rb: Int): IntArray {
        val out = IntArray(r.h)
        val a = ca.coerceIn(0, r.w); val b = cb.coerceIn(0, r.w)
        for (j in ra.coerceAtLeast(0) until rb.coerceAtMost(r.h)) {
            var c = 0
            val base = j * r.w
            for (i in a until b) if (r.ink[base + i]) c++
            out[j] = c
        }
        return out
    }

    private fun colCounts(r: Raster, top: Int, bottom: Int, ca: Int, cb: Int): IntArray {
        val out = IntArray(r.w)
        val a = ca.coerceIn(0, r.w); val b = cb.coerceIn(0, r.w)
        for (j in top.coerceAtLeast(0)..bottom.coerceAtMost(r.h - 1)) {
            val base = j * r.w
            for (i in a until b) if (r.ink[base + i]) out[i]++
        }
        return out
    }

    /** 가로 [ca, cb) 안의 글줄(위·아래 칸). 점 몇 개(티끌)와 가는 가로줄은 버려요. */
    private fun bands(r: Raster, ca: Int, cb: Int, ra: Int = 0, rb: Int = r.h): List<Band> {
        val cnt = rowCounts(r, ca, cb, ra, rb)
        val minC = max(1, (cb - ca) / 500)
        val runs = ArrayList<Band>()
        var j = ra.coerceAtLeast(0)
        val end = rb.coerceAtMost(r.h)
        while (j < end) {
            if (cnt[j] >= minC) {
                val s = j
                while (j < end && cnt[j] >= minC) j++
                runs.add(Band(s, j - 1))
            } else j++
        }
        if (runs.isEmpty()) return runs
        val hs = runs.map { it.height }.filter { it >= 3 }.sorted()
        val med = if (hs.isEmpty()) runs.maxOf { it.height } else hs[hs.size / 2]
        // 줄 안의 작은 틈(위 첨자, 점)은 붙이고, 줄 사이 틈은 그대로 둬요
        val merged = ArrayList<Band>()
        for (b in runs) {
            val last = merged.lastOrNull()
            if (last != null && b.top - last.bottom - 1 <= max(1, (med * 0.25f).roundToInt()) && b.bottom - last.top + 1 <= med * 1.8f) {
                last.bottom = b.bottom
            } else merged.add(Band(b.top, b.bottom))
        }
        val minH = max(2, (med * 0.35f).roundToInt())
        return merged.filter { it.height >= minH }
    }

    /** 글자 덩어리: 먹이 있는 세로 칸이 이어진 곳. gap 이하의 틈은 이어 붙여요. [시작, 끝, …] (끝 포함) */
    private fun clusters(cnt: IntArray, ca: Int, cb: Int, gap: Int): IntArray {
        val out = ArrayList<Int>()
        var i = ca.coerceAtLeast(0)
        val end = cb.coerceAtMost(cnt.size)
        while (i < end) {
            if (cnt[i] > 0) {
                val s = i
                while (i < end && cnt[i] > 0) i++
                val e = i - 1
                if (out.size >= 2 && s - out[out.size - 1] - 1 <= gap) out[out.size - 1] = e
                else { out.add(s); out.add(e) }
            } else i++
        }
        return out.toIntArray()
    }

    /** 덩어리를 큰 틈(단 사이)에서 나눈 묶음. [시작, 끝, …] */
    private fun segments(cl: IntArray, gap: Float): IntArray {
        val out = ArrayList<Int>()
        var k = 0
        while (k + 1 < cl.size) {
            if (out.size >= 2 && cl[k] - out[out.size - 1] - 1 <= gap) out[out.size - 1] = cl[k + 1]
            else { out.add(cl[k]); out.add(cl[k + 1]) }
            k += 2
        }
        return out.toIntArray()
    }

    private fun inkRows(r: Raster, ca: Int, cb: Int, ra: Int, rb: Int): IntArray? {
        val a = ca.coerceIn(0, r.w); val b = (cb + 1).coerceIn(0, r.w)
        var top = -1; var bottom = -1
        for (j in ra.coerceAtLeast(0)..rb.coerceAtMost(r.h - 1)) {
            val base = j * r.w
            var any = false
            for (i in a until b) if (r.ink[base + i]) { any = true; break }
            if (any) { if (top < 0) top = j; bottom = j }
        }
        return if (top < 0) null else intArrayOf(top, bottom)
    }

    private fun nearestSeg(segs: IntArray, x: Float): Int {
        var best = -1; var bd = Float.MAX_VALUE
        var k = 0
        while (k + 1 < segs.size) {
            val d = if (x < segs[k]) segs[k] - x else if (x > segs[k + 1]) x - segs[k + 1] else 0f
            if (d < bd) { bd = d; best = k }
            k += 2
        }
        return best
    }

    /**
     * 먹 덩어리를 글자 하나 크기로 묶어요. 한글 한 글자가 'ㅎ|ㅏ'처럼 덩어리 둘셋으로 나뉘어도
     * 한 글자로 시작·끝을 맞추려고요. 왼쪽부터 묶되, 묶음 너비가 줄 높이의 1.1배를 넘거나
     * 틈이 줄 높이의 30%를 넘으면(띄어쓰기) 새 묶음을 시작해요. [시작, 끝, …] (끝 포함)
     */
    private fun units(cl: IntArray, bh: Int): IntArray {
        val maxW = bh * 1.1f
        val brk = bh * 0.3f
        val out = ArrayList<Int>()
        var k = 0
        while (k + 1 < cl.size) {
            val s = cl[k]; val e = cl[k + 1]
            k += 2
            if (out.size >= 2) {
                val us = out[out.size - 2]; val ue = out[out.size - 1]
                if (s - ue - 1 < brk && e - us + 1 <= maxW) { out[out.size - 1] = e; continue }
            }
            out.add(s); out.add(e)
        }
        return out.toIntArray()
    }

    /** x가 들어 있는 덩어리의 시작, 틈이면 오른쪽 다음 덩어리의 시작 */
    private fun snapStart(cl: IntArray, x: Float, lo: Int, hi: Int): Int? {
        var k = 0
        while (k + 1 < cl.size) {
            val s = cl[k]; val e = cl[k + 1]
            if (e >= lo && s <= hi) {
                if (x <= e) return max(s, lo)
            }
            k += 2
        }
        return null
    }

    /** x가 들어 있는 덩어리의 끝, 틈이면 왼쪽 앞 덩어리의 끝 */
    private fun snapEnd(cl: IntArray, x: Float, lo: Int, hi: Int): Int? {
        var k = cl.size - 2
        while (k >= 0) {
            val s = cl[k]; val e = cl[k + 1]
            if (e >= lo && s <= hi) {
                if (x >= s) return min(e, hi)
            }
            k -= 2
        }
        return null
    }

    // ───────────────────────── 형광펜·밑줄 맞추기 ─────────────────────────

    /**
     * 펜 선을 글자에 맞춘 띠들(쪽 pt). 줄마다 하나.
     * pts: 펜 점(쪽 pt) [x, y, …]. underline이면 띠 아래에 lineW 굵기의 선 자리까지 넣은 상자.
     * penW: 펜 굵기(쪽 pt). 줄을 고를 때 펜 굵기의 절반만큼 더 멀리까지 보고, 가로로는 펜 끝이 닿는 만큼(줄 높이의 20%까지) 넓혀요.
     * 줄을 못 찾으면 null(부르는 쪽이 펜 높이에 곧은 띠를 그려요).
     * PDF에 글자 층이 있으면 이것보다 GlyphSnap(글자 네모)을 먼저 써요. 이것은 글자 층이 없거나 그림과 어긋난 쪽에 써요.
     */
    fun snapStroke(r: Raster, pts: FloatArray, underline: Boolean, lineW: Float, penW: Float = 0f, pageW: Float = 0f): List<RectF>? {
        val n = pts.size / 2
        if (n == 0) return null
        var xLo = Float.MAX_VALUE; var xHi = -Float.MAX_VALUE
        for (i in 0 until n) { xLo = min(xLo, pts[2 * i]); xHi = max(xHi, pts[2 * i]) }
        val splitX = ColumnDetector.detectFromRaster(r, pageW)
        val colSide = ColumnDetector.strokeSide(splitX, pts[0], xLo, xHi)
        val colLo = if (colSide > 0 && !splitX.isNaN()) r.colOf(splitX).toInt().coerceIn(0, r.w) else 0
        val colHi = if (colSide < 0 && !splitX.isNaN()) ceil(r.colOf(splitX)).toInt().coerceIn(0, r.w) else r.w
        val ca = (r.colOf(xLo) - r.w * 0.02f).toInt().coerceIn(colLo, colHi)
        val cb = ceil(r.colOf(xHi) + r.w * 0.02f).toInt().coerceIn(colLo, colHi)
        val bs = bands(r, ca, max(cb, ca + 1))
        if (bs.isEmpty()) return null
        // 점마다 가까운 줄(줄 높이의 0.6배 + 펜 굵기의 절반 안)
        var first = -1; var last = -1; var fx = 0f; var lx = 0f
        val bandOf = IntArray(n) { -1 }
        val halfRows = penW / 2f * r.ppy
        for (i in 0 until n) {
            val yr = r.rowOf(pts[2 * i + 1])
            var best = -1; var bd = Float.MAX_VALUE
            for ((k, b) in bs.withIndex()) {
                val d = if (yr < b.top) b.top - yr else if (yr > b.bottom) yr - b.bottom else 0f
                if (d <= b.height * 0.6f + halfRows && d < bd) { bd = d; best = k }
            }
            bandOf[i] = best
            if (best >= 0) {
                if (first < 0) { first = best; fx = pts[2 * i] }
                last = best; lx = pts[2 * i]
            }
        }
        if (first < 0) return null
        var ax = fx; var bx = lx
        if (first == last) {
            ax = Float.MAX_VALUE; bx = -Float.MAX_VALUE
            for (i in 0 until n) if (bandOf[i] == first) { ax = min(ax, pts[2 * i]); bx = max(bx, pts[2 * i]) }
        } else {
            // 여러 줄: 첫 줄은 그 줄에서 펜이 지난 가장 왼쪽, 끝 줄은 가장 오른쪽부터 닿은 글자예요
            val top = min(first, last); val bot = max(first, last)
            var tx = Float.MAX_VALUE; var bxx = -Float.MAX_VALUE
            for (i in 0 until n) {
                if (bandOf[i] == top) tx = min(tx, pts[2 * i])
                if (bandOf[i] == bot) bxx = max(bxx, pts[2 * i])
            }
            if (first <= last) { ax = tx; bx = bxx } else { ax = bxx; bx = tx }
        }
        return snapBands(r, bs, first, last, ax, bx, ca, cb, underline, lineW, penW, colLo, colHi)
    }

    /**
     * 시작점(ax, ay)부터 끝점(bx, by)까지 글 고르기처럼 띠를 만들어요(손잡이로 늘이고 줄일 때).
     */
    fun snapRange(r: Raster, ax: Float, ay: Float, bx: Float, by: Float, underline: Boolean, lineW: Float, pageW: Float = 0f): List<RectF>? {
        val splitX = ColumnDetector.detectFromRaster(r, pageW)
        val colSide = if (!splitX.isNaN() && (ax < splitX) == (bx < splitX)) (if (ax < splitX) -1 else 1) else 0
        val colLo = if (colSide > 0 && !splitX.isNaN()) r.colOf(splitX).toInt().coerceIn(0, r.w) else 0
        val colHi = if (colSide < 0 && !splitX.isNaN()) ceil(r.colOf(splitX)).toInt().coerceIn(0, r.w) else r.w
        val m = r.w * 0.05f
        val bca = (r.colOf(min(ax, bx)) - m).toInt().coerceIn(colLo, colHi)
        val bcb = ceil(r.colOf(max(ax, bx)) + m).toInt().coerceIn(colLo, colHi)
        // 위아래도 두 점 근처만 봐요(손잡이를 끌 때마다 빨리)
        val mg = 40f * r.ppy
        val ra = (r.rowOf(min(ay, by)) - mg).toInt().coerceIn(0, r.h)
        val rb = ceil(r.rowOf(max(ay, by)) + mg).toInt().coerceIn(0, r.h)
        val bs = bands(r, bca, max(bcb, bca + 1), ra, max(rb, ra + 1))
        if (bs.isEmpty()) return null
        fun at(y: Float): Int {
            val yr = r.rowOf(y)
            var best = -1; var bd = Float.MAX_VALUE
            for ((k, b) in bs.withIndex()) {
                val d = if (yr < b.top) b.top - yr else if (yr > b.bottom) yr - b.bottom else 0f
                if (d < bd) { bd = d; best = k }
            }
            return best
        }
        var ia = at(ay); var ib = at(by)
        var sx = ax; var ex = bx
        if (ia > ib || (ia == ib && sx > ex)) { val t = ia; ia = ib; ib = t; val u = sx; sx = ex; ex = u }
        val ca = r.colOf(min(sx, ex)).toInt().coerceIn(colLo, colHi)
        val cb = ceil(r.colOf(max(sx, ex))).toInt().coerceIn(colLo, colHi)
        return snapBands(r, bs, ia, ib, sx, ex, ca, cb, underline, lineW, 0f, colLo, colHi)
    }

    private fun snapBands(r: Raster, bs: List<Band>, ia: Int, ib: Int, ax: Float, bx: Float, ca: Int, cb: Int,
                          underline: Boolean, lineW: Float, penW: Float = 0f, colLo: Int = 0, colHi: Int = r.w): List<RectF>? {
        var i0 = ia; var i1 = ib
        var sx = r.colOf(ax); var ex = r.colOf(bx)
        if (i0 > i1) { val t = i0; i0 = i1; i1 = t; val u = sx; sx = ex; ex = u }
        if (i0 == i1 && sx > ex) { val u = sx; sx = ex; ex = u }
        val cMin = colLo.coerceIn(0, r.w)
        val cMax = colHi.coerceIn(cMin, r.w)
        val out = ArrayList<RectF>()
        for (k in i0..i1) {
            val band = bs[k]
            val bh = band.height
            val cnt = colCounts(r, band.top, band.bottom, cMin, cMax)
            val cl = clusters(cnt, cMin, cMax, max(1, (bh * 0.12f).roundToInt()))
            if (cl.isEmpty()) continue
            val segs = segments(cl, bh * 1.6f)
            val un = units(cl, bh)
            // 펜 끝이 가로로 닿는 만큼(펜 굵기의 절반, 줄 높이의 20%까지) 시작은 왼쪽, 끝은 오른쪽으로 넓혀 봐요
            val reach = min(penW / 2f * r.ppx, bh * 0.2f)
            val lo: Int; val hi: Int
            if (i0 == i1) {
                lo = cMin; hi = max(cMin, cMax - 1)
            } else {
                val si = when (k) {
                    i0 -> nearestSeg(segs, sx)
                    i1 -> nearestSeg(segs, ex)
                    else -> {
                        var best = -1; var bo = -1
                        var q = 0
                        while (q + 1 < segs.size) {
                            val o = min(segs[q + 1], cb) - max(segs[q], ca)
                            if (o > bo) { bo = o; best = q }
                            q += 2
                        }
                        best
                    }
                }
                if (si < 0) continue
                lo = segs[si]; hi = segs[si + 1]
            }
            val L = if (k == i0) snapStart(un, sx - reach, lo, hi) else snapStart(un, lo.toFloat(), lo, hi)
            val R = if (k == i1) snapEnd(un, ex + reach, lo, hi) else snapEnd(un, hi.toFloat(), lo, hi)
            if (L == null || R == null || R < L) continue
            // 줄 위아래: 이 줄(덩어리 묶음) 전체의 먹 높이. 받침·아래로 내려오는 글자까지 덮어요.
            var lineLo: Int = L; var lineHi: Int = R
            var q = 0
            while (q + 1 < segs.size) {
                if (segs[q + 1] >= L && segs[q] <= R) { lineLo = min(lineLo, segs[q]); lineHi = max(lineHi, segs[q + 1]) }
                q += 2
            }
            val prevBottom = if (k > 0) bs[k - 1].bottom else band.top - bh
            val nextTop = if (k + 1 < bs.size) bs[k + 1].top else band.bottom + bh
            val upRoom = max(0, (band.top - prevBottom - 1) / 2)
            val downRoom = max(0, (nextTop - band.bottom - 1) / 2)
            val rows = inkRows(r, lineLo, lineHi, band.top - upRoom, band.bottom + downRoom) ?: intArrayOf(band.top, band.bottom)
            val top = rows[0]; val bottom = rows[1]
            val lh = bottom - top + 1
            if (underline) {
                val gap = max(1f, lh * 0.08f)
                val lineTop = r.ptY(bottom + 1 + gap)
                out.add(RectF(r.ptX(L.toFloat()), r.ptY(top.toFloat()), r.ptX(R + 1f), lineTop + lineW))
            } else {
                val padY = max(1f, lh * 0.1f)
                val padTop = min(padY, max(0f, (top - prevBottom - 1) / 2f))
                val padBot = min(padY, max(0f, (nextTop - bottom - 1) / 2f))
                val padX = max(1f, lh * 0.05f)
                out.add(RectF(r.ptX(L - padX), r.ptY(top - padTop), r.ptX(R + 1 + padX), r.ptY(bottom + 1 + padBot)))
            }
        }
        return out.ifEmpty { null }
    }

    // ───────────────────────── 쪽 전체의 글줄(AI 형광펜) ─────────────────────────

    /**
     * 쪽 전체 그림에서 글줄을 읽는 차례대로 찾아요. 단이 둘 이상이면 왼쪽 단부터.
     */
    fun pageLines(r: Raster): List<TextLine> {
        // 1) 단 나누기: 세로로 먹이 거의 없는 넓은 틈
        val colInk = IntArray(r.w)
        for (j in 0 until r.h) {
            val base = j * r.w
            for (i in 0 until r.w) if (r.ink[base + i]) colInk[i]++
        }
        val nonEmpty = colInk.filter { it > 0 }.sorted()
        val cols = ArrayList<IntArray>()
        if (nonEmpty.isEmpty()) return emptyList()
        val p75 = nonEmpty[(nonEmpty.size * 3) / 4]
        val low = max(1, (p75 * 0.08f).toInt())
        var left = 0
        while (left < r.w && colInk[left] < low) left++
        var right = r.w - 1
        while (right > left && colInk[right] < low) right--
        if (left >= right) return emptyList()
        val minGutter = max(4, (r.w * 0.015f).toInt())
        var start = left
        var i = left
        while (i <= right) {
            if (colInk[i] < low) {
                val s = i
                while (i <= right && colInk[i] < low) i++
                if (i - s >= minGutter) {
                    // 양쪽 모두 글이 넉넉해야 단 사이
                    val lw = s - start
                    if (lw > r.w * 0.12f && right - i > r.w * 0.12f) {
                        cols.add(intArrayOf(start, s - 1)); start = i
                    }
                }
            } else i++
        }
        cols.add(intArrayOf(start, right))
        // 2) 단마다 줄
        val out = ArrayList<TextLine>()
        for (c in cols) {
            val bs = bands(r, c[0], c[1] + 1)
            for ((k, band) in bs.withIndex()) {
                val bh = band.height
                val cnt = colCounts(r, band.top, band.bottom, c[0], c[1] + 1)
                val cl = clusters(cnt, c[0], c[1] + 1, max(1, (bh * 0.12f).roundToInt()))
                if (cl.isEmpty()) continue
                val segs = segments(cl, bh * 1.6f)
                val prevBottom = if (k > 0) bs[k - 1].bottom else band.top - bh
                val nextTop = if (k + 1 < bs.size) bs[k + 1].top else band.bottom + bh
                val upRoom = max(0, (band.top - prevBottom - 1) / 2)
                val downRoom = max(0, (nextTop - band.bottom - 1) / 2)
                var q = 0
                while (q + 1 < segs.size) {
                    val s0 = segs[q]; val s1 = segs[q + 1]
                    q += 2
                    val rows = inkRows(r, s0, s1, band.top - upRoom, band.bottom + downRoom) ?: continue
                    val lc = ArrayList<Float>()
                    var m = 0
                    while (m + 1 < cl.size) {
                        if (cl[m] >= s0 && cl[m + 1] <= s1) { lc.add(r.ptX(cl[m].toFloat())); lc.add(r.ptX(cl[m + 1] + 1f)) }
                        m += 2
                    }
                    out.add(TextLine(r.ptY(rows[0].toFloat()), r.ptY(rows[1] + 1f), r.ptX(s0.toFloat()), r.ptX(s1 + 1f), lc.toFloatArray()))
                }
            }
        }
        return out
    }

    // ───────────────────────── 글자 차례 → 가로 자리(AI 형광펜) ─────────────────────────

    private fun weight(ch: Char): Float = when {
        ch in '가'..'힣' || ch in '㄰'..'㆏' || ch in '一'..'鿿' -> 1f
        ch.isLetterOrDigit() -> 0.55f
        ch == '(' || ch == ')' || ch == '.' || ch == ',' || ch == '·' || ch == '\'' || ch == '"' -> 0.35f
        else -> 0.5f
    }

    /**
     * 줄 글(text)의 글자마다 가로 자리 [왼쪽, 오른쪽](쪽 pt)를 어림해요.
     * 띄어쓰기 수만큼 그림의 큰 틈을 골라 낱말 자리를 맞추고, 낱말 안은 글자 너비로 나눠요.
     * okOut이 있으면 [0]에 틈 맞추기에 성공했는지 적어요(실패하면 줄 길이로 어림한 자리).
     */
    fun charSpans(line: TextLine, text: String, okOut: BooleanArray? = null): Array<FloatArray>? {
        val cl = line.cl
        if (cl.size < 2 || text.isBlank()) return null
        // 낱말(띄어쓰기로 나눔)
        val words = ArrayList<IntArray>()   // [시작, 끝(뺌)]
        var i = 0
        while (i < text.length) {
            if (text[i].isWhitespace()) { i++; continue }
            val s = i
            while (i < text.length && !text[i].isWhitespace()) i++
            words.add(intArrayOf(s, i))
        }
        if (words.isEmpty()) return null
        val k = words.size
        val nCl = cl.size / 2
        // 덩어리 사이 틈
        val gaps = ArrayList<FloatArray>()   // [틈 왼쪽, 틈 오른쪽, 뒤 덩어리 번호]
        for (m in 1 until nCl) gaps.add(floatArrayOf(cl[2 * m - 1], cl[2 * m], m.toFloat()))
        val width = line.right - line.left
        val h = max(0.5f, line.height)
        val wWeights = FloatArray(k) { w -> var s = 0f; for (c in words[w][0] until words[w][1]) s += weight(text[c]); s }
        val spaceW = 0.35f
        val total = wWeights.sum() + spaceW * (k - 1)
        val expected = FloatArray(max(0, k - 1))
        var acc = 0f
        for (w in 0 until k - 1) { acc += wWeights[w] + spaceW / 2f; expected[w] = line.left + acc / total * width; acc += spaceW / 2f }
        // 낱말 경계마다 틈 매칭 DP + 어절 경계 스킵 전이(penalty_skip = 1.5)로 띄어쓰기 수 불일치 허용
        val numB = max(0, k - 1)
        val bounds = IntArray(numB) { -1 }
        if (numB > 0 && gaps.isNotEmpty()) {
            val g = gaps.size
            val penaltySkip = CalcCfg.current.aiSkipPen
            val dp = Array(numB + 1) { FloatArray(g + 1) { -1e9f } }
            val move = Array(numB + 1) { ByteArray(g + 1) } // 1: skip gap, 2: skip boundary, 3: match
            fun score(b: Int, j: Int): Float {
                val gw = (gaps[j][1] - gaps[j][0]) / h
                val pos = (gaps[j][0] + gaps[j][1]) / 2f
                return gw * 2f - abs(pos - expected[b]) / width * 6f
            }
            for (j in 0..g) dp[0][j] = 0f
            for (b in 1..numB) { dp[b][0] = -b * penaltySkip; move[b][0] = 2 }
            for (b in 1..numB) {
                for (j in 1..g) {
                    var best = dp[b][j - 1]
                    var mv: Byte = 1
                    val skipB = dp[b - 1][j] - penaltySkip
                    if (skipB > best) { best = skipB; mv = 2 }
                    val mat = dp[b - 1][j - 1] + score(b - 1, j - 1)
                    if (mat > best) { best = mat; mv = 3 }
                    dp[b][j] = best
                    move[b][j] = mv
                }
            }
            var b = numB; var j = g
            while (b > 0) {
                when (move[b][j].toInt()) {
                    3 -> { bounds[b - 1] = j - 1; b--; j-- }
                    2 -> { bounds[b - 1] = -1; b-- }
                    else -> { if (j > 0) j-- else { bounds[b - 1] = -1; b-- } }
                }
            }
        }
        val spans = Array(text.length) { FloatArray(2) }
        // 낱말마다 [왼쪽, 오른쪽] (스킵된 경계 구간은 양쪽 매칭 틈 사이에서 글자 가중치 비율로 분할)
        val wl = FloatArray(k); val wr = FloatArray(k)
        val ok = k == 1 || bounds.any { it >= 0 }
        if (okOut != null && okOut.isNotEmpty()) okOut[0] = ok
        if (ok) {
            var w0 = 0
            while (w0 < k) {
                var w1 = w0
                while (w1 < k - 1 && bounds[w1] < 0) w1++
                val segL = if (w0 == 0) cl[0] else gaps[bounds[w0 - 1]][1]
                val segR = if (w1 == k - 1) cl[cl.size - 1] else gaps[bounds[w1]][0]
                if (w0 == w1) {
                    wl[w0] = segL; wr[w0] = segR
                } else {
                    var segW = 0f
                    for (w in w0..w1) {
                        segW += wWeights[w]
                        if (w < w1) segW += spaceW
                    }
                    segW = max(0.0001f, segW)
                    var a2 = 0f
                    for (w in w0..w1) {
                        wl[w] = segL + a2 / segW * (segR - segL)
                        a2 += wWeights[w]
                        wr[w] = segL + a2 / segW * (segR - segL)
                        a2 += spaceW
                    }
                }
                w0 = w1 + 1
            }
        } else {
            var a2 = 0f
            for (w in 0 until k) {
                wl[w] = line.left + a2 / total * width
                a2 += wWeights[w]
                wr[w] = line.left + a2 / total * width
                a2 += spaceW
            }
        }
        for (w in 0 until k) {
            val s = words[w][0]; val e = words[w][1]
            val ww = max(0.0001f, wWeights[w])
            var a3 = 0f
            for (c in s until e) {
                val x0 = wl[w] + a3 / ww * (wr[w] - wl[w])
                a3 += weight(text[c])
                val x1 = wl[w] + a3 / ww * (wr[w] - wl[w])
                spans[c][0] = x0; spans[c][1] = x1
            }
        }
        // 띄어쓰기 자리는 앞뒤 글자 사이
        for (c in text.indices) {
            if (!text[c].isWhitespace()) continue
            var p = c - 1
            while (p >= 0 && text[p].isWhitespace()) p--
            var q = c + 1
            while (q < text.length && text[q].isWhitespace()) q++
            val l = if (p >= 0) spans[p][1] else line.left
            val r = if (q < text.length) spans[q][0] else line.right
            spans[c][0] = l; spans[c][1] = max(l, r)
        }
        return spans
    }

    /** 가장 가까운 덩어리 왼쪽 끝 */
    fun snapLeft(line: TextLine, x: Float): Float {
        var best = x; var bd = Float.MAX_VALUE
        var m = 0
        while (m + 1 < line.cl.size) {
            val d = abs(line.cl[m] - x)
            if (d < bd) { bd = d; best = line.cl[m] }
            m += 2
        }
        return best
    }

    /** 가장 가까운 덩어리 오른쪽 끝 */
    fun snapRight(line: TextLine, x: Float): Float {
        var best = x; var bd = Float.MAX_VALUE
        var m = 1
        while (m < line.cl.size) {
            val d = abs(line.cl[m] - x)
            if (d < bd) { bd = d; best = line.cl[m] }
            m += 2
        }
        return best
    }
}
