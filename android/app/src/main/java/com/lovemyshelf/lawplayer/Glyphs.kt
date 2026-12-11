package com.lovemyshelf.lawplayer

import android.graphics.RectF
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * 한 쪽 글자 층의 글자 네모(display pt). 형광펜·밑줄을 글자에 맞출 때 써요.
 *
 * 책 PDF는 글자 층이 있어서, 그 글자의 네모로 맞추면 한글 한 글자가 'ㅎ|ㅏ'처럼 나뉘지 않아요.
 * 글자는 줄(row: 높이가 겹치는 글자들)로 묶고, 줄 안에서 큰 틈(단 사이)이 있으면 조각(seg)으로 나눠요.
 * 글자는 조각 차례, 조각 안에서는 왼쪽부터예요.
 *
 * 문서 스레드에서 만들고(PdfStore.textLayer를 쓰니까요) 화면 스레드에서 읽기만 해요.
 */
class PageGlyphs private constructor(
    val l: FloatArray, val t: FloatArray, val r: FloatArray, val b: FloatArray,
    /** 글자(한글·한자·영문·숫자)인지. 그림과 어긋났는지 볼 때 이것만 봐요(점·쉼표는 먹이 적어요). */
    val letter: BooleanArray,
    /** 각 글자 문자(AiMarker 세미-글로벌 정렬용) */
    val ch: CharArray,
    /** 조각마다 글자 번호 [시작, 끝) */
    val segA: IntArray, val segB: IntArray,
    /** 조각마다 줄 번호(위에서부터) */
    val segRow: IntArray,
    val segL: FloatArray, val segT: FloatArray, val segR: FloatArray, val segB2: FloatArray,
    /** 줄마다 위·아래(그 줄 글자 전체) */
    val rowT: FloatArray, val rowB: FloatArray
) {
    val count get() = l.size
    val segs get() = segA.size
    val isEmpty get() = l.isEmpty()

    @Volatile private var colCacheGen = -1
    @Volatile private var colCacheW = -1f
    @Volatile private var colCacheSplit = Float.NaN

    @Volatile private var deskewCacheGen = -1
    @Volatile private var deskewCacheDeg = 0f

    /** 2단 칼럼 경계 X(쪽 pt)를 쪽별로 캐시해 반환해요. 1단이면 NaN. */
    fun columnSplitX(pageW: Float = 0f): Float {
        if (isEmpty) return Float.NaN
        val gen = CalcCfg.colGen
        if (colCacheGen == gen && colCacheW == pageW) return colCacheSplit
        val res = ColumnDetector.detectFromGlyphs(this, pageW)
        colCacheW = pageW
        colCacheSplit = res
        colCacheGen = gen
        return res
    }

    /** 스캔 PDF 미세 기울기 각도(도)를 쪽별로 캐시해 반환해요. */
    fun deskewDeg(): Float {
        if (isEmpty) return 0f
        val gen = CalcCfg.deskewGen
        if (deskewCacheGen == gen) return deskewCacheDeg
        val res = DeskewDetector.estimateDeg(this)
        deskewCacheDeg = res
        deskewCacheGen = gen
        return res
    }

    companion object {
        val EMPTY = PageGlyphs(FloatArray(0), FloatArray(0), FloatArray(0), FloatArray(0), BooleanArray(0), CharArray(0),
            IntArray(0), IntArray(0), IntArray(0), FloatArray(0), FloatArray(0), FloatArray(0), FloatArray(0),
            FloatArray(0), FloatArray(0))

        private fun isLetter(c: Char) = c in '가'..'힣' || c in 'ㄱ'..'ㆎ' || c in '一'..'鿿' || c.isLetterOrDigit()

        fun from(layer: PdfStore.TextLayer): PageGlyphs {
            val text = layer.text
            val bx = layer.boxes
            val n0 = min(text.length, bx.size / 4)
            // 1) 쓸 글자만(빈칸·줄바꿈·자리 없는 것 빼고)
            val idx = ArrayList<Int>()
            for (i in 0 until n0) {
                val c = text[i]
                if (c.isWhitespace()) continue
                val x0 = bx[i * 4]; val y0 = bx[i * 4 + 1]; val x1 = bx[i * 4 + 2]; val y1 = bx[i * 4 + 3]
                if (x0.isNaN() || y0.isNaN() || x1.isNaN() || y1.isNaN() || x1 <= x0 || y1 <= y0) continue
                idx.add(i)
            }
            if (idx.isEmpty()) return EMPTY
            // 2) 줄: 가운데 높이 차례로 보면서, 높이가 절반 넘게 겹치는 줄에 넣어요(가까운 줄 몇 개만 봐요).
            // 겹침은 그 줄 첫 글자의 높이(ref)로 재요. 넓혀 가며 재면 큰 괄호 하나가 두 줄을 한 줄로 이어 붙여요.
            // 글자 층의 글자 네모는 글자 크기와 기준선으로 만들어서, 한 줄의 같은 크기 글자는 위아래가 같아요.
            idx.sortBy { (bx[it * 4 + 1] + bx[it * 4 + 3]) / 2f }
            class Row(val refTop: Float, val refBot: Float) { var top = refTop; var bot = refBot; val m = ArrayList<Int>() }
            val rows = ArrayList<Row>()
            for (i in idx) {
                val y0 = bx[i * 4 + 1]; val y1 = bx[i * 4 + 3]; val h = y1 - y0
                var into: Row? = null
                var k = rows.size - 1
                val stop = max(0, rows.size - 8)
                while (k >= stop) {
                    val rw = rows[k]
                    val ov = min(y1, rw.refBot) - max(y0, rw.refTop)
                    if (ov >= 0.5f * min(h, rw.refBot - rw.refTop)) { into = rw; break }
                    k--
                }
                if (into == null) { into = Row(y0, y1); rows.add(into) }
                into.m.add(i)
                into.top = min(into.top, y0); into.bot = max(into.bot, y1)
            }
            rows.sortBy { it.top }
            // 3) 줄 안에서 왼쪽부터, 글자 높이의 1.6배 넘는 틈에서 조각을 나눠요(단 사이)
            val gl = ArrayList<Int>()
            val sA = ArrayList<Int>(); val sB = ArrayList<Int>(); val sRow = ArrayList<Int>()
            val rT = FloatArray(rows.size); val rB = FloatArray(rows.size)
            for ((ri, rw) in rows.withIndex()) {
                rT[ri] = rw.top; rB[ri] = rw.bot
                rw.m.sortBy { bx[it * 4] }
                val hs = rw.m.map { bx[it * 4 + 3] - bx[it * 4 + 1] }.sorted()
                val med = hs[hs.size / 2]
                var start = gl.size
                var maxR = -Float.MAX_VALUE
                for (i in rw.m) {
                    val x0 = bx[i * 4]
                    if (gl.size > start && x0 - maxR > med * 1.6f) {
                        sA.add(start); sB.add(gl.size); sRow.add(ri); start = gl.size
                    }
                    gl.add(i); maxR = max(maxR, bx[i * 4 + 2])
                }
                if (gl.size > start) { sA.add(start); sB.add(gl.size); sRow.add(ri) }
            }
            val n = gl.size
            val l = FloatArray(n); val t = FloatArray(n); val r = FloatArray(n); val b = FloatArray(n)
            val let = BooleanArray(n)
            val ch = CharArray(n)
            for ((k, i) in gl.withIndex()) {
                l[k] = bx[i * 4]; t[k] = bx[i * 4 + 1]; r[k] = bx[i * 4 + 2]; b[k] = bx[i * 4 + 3]
                let[k] = isLetter(text[i])
                ch[k] = text[i]
            }
            val ns = sA.size
            val segL = FloatArray(ns); val segT = FloatArray(ns); val segR = FloatArray(ns); val segBt = FloatArray(ns)
            for (s in 0 until ns) {
                var a = Float.MAX_VALUE; var tt = Float.MAX_VALUE; var rr = -Float.MAX_VALUE; var bb = -Float.MAX_VALUE
                for (k in sA[s] until sB[s]) { a = min(a, l[k]); tt = min(tt, t[k]); rr = max(rr, r[k]); bb = max(bb, b[k]) }
                segL[s] = a; segT[s] = tt; segR[s] = rr; segBt[s] = bb
            }
            return PageGlyphs(l, t, r, b, let, ch, sA.toIntArray(), sB.toIntArray(), sRow.toIntArray(),
                segL, segT, segR, segBt, rT, rB)
        }
    }
}

/**
 * 글자 층으로 형광펜·밑줄 띠를 만들어요(다른 표준 PDF 앱처럼 닿은 글자를 통째로).
 * - 줄 고르기: 그은 선의 점마다 가장 가까운 줄 하나(펜 굵기의 절반만큼 더 멀리까지 봐요).
 * - 글자 고르기: 그 줄에서 펜이 지난 가로 자리에 조금이라도 닿은 글자는 통째로. 여러 줄이면 첫 줄은 닿은 첫 글자부터 줄 끝까지,
 * 끝 줄은 줄 처음부터 닿은 마지막 글자까지, 가운데 줄은 줄 전체.
 * - 펜 끝 둥근 부분이 가로로 닿는 폭은 펜 굵기의 절반까지 세되, 줄 높이의 20%를 넘기지 않아요
 * (굵은 형광펜 끝이 띄어쓰기를 건너 앞 낱말 끝 글자까지 잡지 않게).
 * - 그림과 어긋난 글자 층(스캔 위 글자 층이 틀어진 쪽)은 null을 돌려줘요. 부르는 쪽이 그림 길(TextFinder)을 써요.
 */
object GlyphSnap {

    /** 글자 네모 안에 먹이 이 몫보다 적으면 그 글자는 그림과 어긋난 것으로 봐요 */
    private const val INK_MIN = 0.03f

    /** 그은 선(pts, 쪽 pt)과 펜 굵기 penW(쪽 pt)로 띠를 만들어요. ink가 있으면 글자 층이 그림과 맞는지 봐요. */
    fun snapStroke(g: PageGlyphs, pts: FloatArray, penW: Float, underline: Boolean, lineW: Float, ink: Raster?, pageW: Float = 0f): List<RectF>? {
        if (g.isEmpty) return null
        val n = pts.size / 2
        if (n == 0) return null
        val ns = g.segs
        val half = penW / 2f
        var xLo = Float.MAX_VALUE; var xHi = -Float.MAX_VALUE
        for (i in 0 until n) {
            val x = pts[2 * i]
            xLo = min(xLo, x); xHi = max(xHi, x)
        }
        val splitX = g.columnSplitX(pageW)
        val colSide = ColumnDetector.strokeSide(splitX, pts[0], xLo, xHi)
        // 조각마다 펜이 지난 가로 자리 [최소, 최대]
        val segMin = FloatArray(ns) { Float.MAX_VALUE }
        val segMax = FloatArray(ns) { -Float.MAX_VALUE }
        val segHits = IntArray(ns)
        for (i in 0 until n) {
            val x = pts[2 * i]; val y = pts[2 * i + 1]
            val s = segAt(g, x, y, half, splitX, colSide)
            if (s < 0) continue
            segMin[s] = min(segMin[s], x); segMax[s] = max(segMax[s], x); segHits[s]++
        }
        var r0 = Int.MAX_VALUE; var r1 = -1
        for (s in 0 until ns) if (segHits[s] > 0) { r0 = min(r0, g.segRow[s]); r1 = max(r1, g.segRow[s]) }
        if (r1 < 0) return null
        // 줄마다 쓸 조각과 [첫 글자, 끝 글자]
        val pick = ArrayList<IntArray>()   // [조각, 첫 글자, 끝 글자]
        for (row in r0..r1) {
            // 이 줄에서 펜이 지난 조각(여럿이면 점이 많은 것)
            var best = -1
            for (s in 0 until ns) if (g.segRow[s] == row && segHits[s] > 0 && (best < 0 || segHits[s] > segHits[best])) best = s
            if (r0 == r1) {
                // 한 줄: 펜이 지난 조각마다 닿은 첫 글자부터 마지막 글자까지
                for (s in 0 until ns) {
                    if (g.segRow[s] != row || segHits[s] == 0) continue
                    val e = reach(g, s, half)
                    val a = firstTouch(g, s, segMin[s] - e)
                    val z = lastTouch(g, s, segMax[s] + e)
                    if (a >= 0 && z >= a) pick.add(intArrayOf(s, a, z))
                }
                continue
            }
            if (best < 0) {
                // 펜이 이 줄을 지나지 않았어도(가운데 줄을 빨리 건너뛴 때) 그은 가로 자리와 가장 많이 겹치는 조각
                var bo = 0f
                for (s in 0 until ns) {
                    if (g.segRow[s] != row || !inCol(g, s, splitX, colSide)) continue
                    val o = min(g.segR[s], xHi) - max(g.segL[s], xLo)
                    if (o > bo) { bo = o; best = s }
                }
                if (best < 0) continue
            }
            val e = reach(g, best, half)
            val a = if (row == r0 && segHits[best] > 0) firstTouch(g, best, segMin[best] - e) else g.segA[best]
            val z = if (row == r1 && segHits[best] > 0) lastTouch(g, best, segMax[best] + e) else g.segB[best] - 1
            if (a >= 0 && z >= a) pick.add(intArrayOf(best, a, z))
        }
        if (pick.isEmpty()) return null
        if (ink != null && !aligned(g, pick, ink)) return null
        return bands(g, pick, underline, lineW, ink)
    }

    /**
     * 손잡이로 늘이고 줄일 때: 시작점(ax, ay)부터 끝점(bx, by)까지 글 고르기처럼. 점이 글자 위면 그 글자를 통째로,
     * 글자 사이면 시작은 다음 글자, 끝은 앞 글자부터예요.
     */
    fun snapRange(g: PageGlyphs, ax: Float, ay: Float, bx: Float, by: Float, underline: Boolean, lineW: Float, ink: Raster? = null, pageW: Float = 0f): List<RectF>? {
        if (g.isEmpty) return null
        val splitX = g.columnSplitX(pageW)
        val colSide = if (!splitX.isNaN() && (ax < splitX) == (bx < splitX)) (if (ax < splitX) -1 else 1) else 0
        var sa = segAt(g, ax, ay, Float.MAX_VALUE / 4, splitX, colSide)
        var sb = segAt(g, bx, by, Float.MAX_VALUE / 4, splitX, colSide)
        if (sa < 0 || sb < 0) return null
        var x0 = ax; var x1 = bx
        if (g.segRow[sa] > g.segRow[sb] || (g.segRow[sa] == g.segRow[sb] && (sa > sb || (sa == sb && x0 > x1)))) {
            val t = sa; sa = sb; sb = t; val u = x0; x0 = x1; x1 = u
        }
        val r0 = g.segRow[sa]; val r1 = g.segRow[sb]
        val pick = ArrayList<IntArray>()
        if (r0 == r1) {
            if (sa == sb) {
                val a = firstTouch(g, sa, x0); val z = lastTouch(g, sa, x1)
                if (a >= 0 && z >= a) pick.add(intArrayOf(sa, a, z))
            } else {
                // 같은 줄의 다른 조각(단을 건너는 일): 앞 조각은 끝까지, 뒤 조각은 처음부터
                val a = firstTouch(g, sa, x0); if (a >= 0) pick.add(intArrayOf(sa, a, g.segB[sa] - 1))
                val z = lastTouch(g, sb, x1); if (z >= 0) pick.add(intArrayOf(sb, g.segA[sb], z))
            }
        } else {
            val lo = min(g.segL[sa], g.segL[sb]); val hi = max(g.segR[sa], g.segR[sb])
            for (row in r0..r1) {
                val s = when (row) {
                    r0 -> sa
                    r1 -> sb
                    else -> {
                        var best = -1; var bo = 0f
                        for (q in 0 until g.segs) {
                            if (g.segRow[q] != row || !inCol(g, q, splitX, colSide)) continue
                            val o = min(g.segR[q], hi) - max(g.segL[q], lo)
                            if (o > bo) { bo = o; best = q }
                        }
                        best
                    }
                }
                if (s < 0) continue
                val a = if (row == r0) firstTouch(g, s, x0) else g.segA[s]
                val z = if (row == r1) lastTouch(g, s, x1) else g.segB[s] - 1
                if (a >= 0 && z >= a) pick.add(intArrayOf(s, a, z))
            }
        }
        if (pick.isEmpty()) return null
        return bands(g, pick, underline, lineW, ink)
    }

    /** 이 쪽의 글자 층이 그림과 맞는지(손잡이 끌기를 시작할 때 한 번 봐요). 띠 rects 안 글자로 봐요. */
    fun alignedNear(g: PageGlyphs, rects: List<RectF>, ink: Raster): Boolean {
        val pick = ArrayList<IntArray>()
        for (s in 0 until g.segs) {
            var a = -1; var z = -1
            for (k in g.segA[s] until g.segB[s]) {
                val cx = (g.l[k] + g.r[k]) / 2f; val cy = (g.t[k] + g.b[k]) / 2f
                if (rects.any { it.contains(cx, cy) }) { if (a < 0) a = k; z = k }
            }
            if (a >= 0) pick.add(intArrayOf(s, a, z))
        }
        if (pick.isEmpty()) return false
        return aligned(g, pick, ink)
    }

    // ───────────────────────── 안쪽 ─────────────────────────

    /** 조각의 글자 높이(가운데 값에 가까운 것으로 조각 위아래) */
    private fun segH(g: PageGlyphs, s: Int) = max(0.5f, g.segB2[s] - g.segT[s])

    /** 펜 끝이 가로로 닿는 폭: 펜 굵기의 절반, 줄 높이의 20%까지 */
    private fun reach(g: PageGlyphs, s: Int, half: Float) = min(half, segH(g, s) * 0.2f)

    private fun inCol(g: PageGlyphs, s: Int, splitX: Float, colSide: Int): Boolean {
        if (colSide == 0 || splitX.isNaN()) return true
        val cx = (g.segL[s] + g.segR[s]) * 0.5f
        return if (colSide < 0) cx < splitX else cx >= splitX
    }

    /**
     * 점(x, y)이 속한 조각: 높이가 그 조각 안이면 바로, 아니면 가장 가까운 조각(글자 높이의 0.6배 + 펜 굵기 절반 안).
     * 가로로는 조각 양 끝에서 글자 높이만큼까지 봐요(옆 단의 줄을 잡지 않게).
     */
    private fun segAt(g: PageGlyphs, x: Float, y: Float, half: Float, splitX: Float = Float.NaN, colSide: Int = 0): Int {
        var best = -1; var bd = Float.MAX_VALUE; var bdx = Float.MAX_VALUE
        for (s in 0 until g.segs) {
            if (!inCol(g, s, splitX, colSide)) continue
            val h = segH(g, s)
            val dx = if (x < g.segL[s]) g.segL[s] - x else if (x > g.segR[s]) x - g.segR[s] else 0f
            if (dx > h) continue
            val dy = if (y < g.segT[s]) g.segT[s] - y else if (y > g.segB2[s]) y - g.segB2[s] else 0f
            if (dy > h * 0.6f + half) continue
            if (dy < bd || (dy == bd && dx < bdx)) { bd = dy; bdx = dx; best = s }
        }
        return best
    }

    /** 조각 s에서 오른쪽 끝이 x 이상인 첫 글자(x가 글자 위면 그 글자, 틈이면 다음 글자) */
    private fun firstTouch(g: PageGlyphs, s: Int, x: Float): Int {
        for (k in g.segA[s] until g.segB[s]) if (g.r[k] >= x) return k
        return -1
    }

    /** 조각 s에서 왼쪽 끝이 x 이하인 마지막 글자 */
    private fun lastTouch(g: PageGlyphs, s: Int, x: Float): Int {
        for (k in g.segB[s] - 1 downTo g.segA[s]) if (g.l[k] <= x) return k
        return -1
    }

    /** 전체 쪽 글자 층의 OCR 신뢰도 점수 S_OCR 계산 (AiMarker 등 외부에서도 호출) */
    fun pageOcrScore(g: PageGlyphs, ink: Raster): Float {
        if (g.isEmpty) return 0f
        val cand = ArrayList<Int>()
        for (k in 0 until g.count) if (g.letter[k]) cand.add(k)
        if (cand.isEmpty()) return 0f
        val cfg = CalcCfg.current
        val res = evalOcr(g, cand, ink)
        return if (res[2] <= 0f) 0f else if (res[1] < cfg.ocrMinValid) min(res[0], cfg.ocrMinScore - 0.01f) else res[0]
    }

    /**
     * 표본 글자마다 적정 먹 밀도 d_k, 확장 영역(±0.25 h_k) 대비 먹 집중도 IoU_k, 무게중심 정렬도 a_k 계산.
     * 반환: [S_OCR, validRatio, seenCount]
     */
    private fun evalOcr(g: PageGlyphs, cand: List<Int>, ink: Raster): FloatArray {
        val cfg = CalcCfg.current
        val step = max(1, cand.size / 40)
        var seen = 0
        var ok = 0
        var sumScore = 0.0
        var i = 0
        while (i < cand.size) {
            val k = cand[i]; i += step
            val c0 = floor(ink.colOf(g.l[k])).toInt(); val c1 = ceil(ink.colOf(g.r[k])).toInt()
            val r0 = floor(ink.rowOf(g.t[k])).toInt(); val r1 = ceil(ink.rowOf(g.b[k])).toInt()
            val wk = c1 - c0; val hk = r1 - r0
            if (c0 < 0 || r0 < 0 || c1 > ink.w || r1 > ink.h || wk < 2 || hk < 2) continue
            var cnt = 0
            var sx = 0.0; var sy = 0.0
            for (rr in r0 until r1) {
                val base = rr * ink.w
                for (cc in c0 until c1) {
                    if (ink.ink[base + cc]) {
                        cnt++
                        sx += cc + 0.5
                        sy += rr + 0.5
                    }
                }
            }
            val area = (wk * hk).toFloat()
            val density = cnt / area
            val dk = ((density - 0.06f) / 0.14f).coerceIn(0f, 1f)

            val pad = max(1, ceil(0.25f * hk).toInt())
            val ec0 = max(0, c0 - pad); val ec1 = min(ink.w, c1 + pad)
            val er0 = max(0, r0 - pad); val er1 = min(ink.h, r1 + pad)
            var extCnt = 0
            for (rr in er0 until er1) {
                val base = rr * ink.w
                for (cc in ec0 until ec1) if (ink.ink[base + cc]) extCnt++
            }
            val iouk = cnt / (extCnt + 1e-5f)

            val ak = if (cnt > 0) {
                val ux = sx / cnt; val uy = sy / cnt
                val cx = (c0 + c1) * 0.5; val cy = (r0 + r1) * 0.5
                val dist = hypot(ux - cx, uy - cy)
                val diag = sqrt((wk * wk + hk * hk).toDouble())
                max(0.0, 1.0 - dist / (0.45 * diag)).toFloat()
            } else 0f

            sumScore += cfg.evalOcrScore(dk.toDouble(), iouk.toDouble(), ak.toDouble())
            seen++
            if (cnt >= 2 && cnt >= area * INK_MIN) ok++
        }
        if (seen == 0) return floatArrayOf(1f, 1f, 0f)
        return floatArrayOf((sumScore / seen).toFloat(), ok.toFloat() / seen, seen.toFloat())
    }

    /** OCR 신뢰도 점수 S_OCR < 0.52 또는 유효 먹 박스 비율 < 0.65이면 이미지 기반 TextFinder로 자동 폴백 */
    private fun aligned(g: PageGlyphs, pick: List<IntArray>, ink: Raster): Boolean {
        val cand = ArrayList<Int>()
        for (p in pick) for (k in p[1]..p[2]) if (g.letter[k]) cand.add(k)
        if (cand.isEmpty()) return true
        val cfg = CalcCfg.current
        val res = evalOcr(g, cand, ink)
        if (res[2] == 0f) return true
        return res[0] >= cfg.ocrMinScore && res[1] >= cfg.ocrMinValid
    }

    /** 선택한 [조각, 첫 글자, 끝 글자]별 띠 생성: 행별 먹 투영 CDF 잡음 절삭 + 한글 비대칭 여백 보정(0.11 / 0.09). */
    private fun bands(g: PageGlyphs, pick: List<IntArray>, underline: Boolean, lineW: Float, ink: Raster? = null): List<RectF>? {
        val out = ArrayList<RectF>()
        for (p in pick) {
            val s = p[0]; val a = p[1]; val z = p[2]
            var L = Float.MAX_VALUE; var R = -Float.MAX_VALUE; var T = Float.MAX_VALUE; var B = -Float.MAX_VALUE
            for (k in a..z) { L = min(L, g.l[k]); R = max(R, g.r[k]); T = min(T, g.t[k]); B = max(B, g.b[k]) }
            if (R <= L || B <= T) continue
            val h = B - T
            val row = g.segRow[s]
            val prevB = if (row > 0) g.rowB[row - 1] else T - h
            val nextT = if (row + 1 < g.rowT.size) g.rowT[row + 1] else B + h
            if (underline) {
                val lineTop = B + h * 0.03f
                out.add(RectF(L, T, R, lineTop + lineW))
            } else {
                val clampTop = (T + prevB) / 2f
                val clampBot = (B + nextT) / 2f
                val maxTop = max(0f, T - clampTop)
                val maxBot = max(0f, clampBot - B)
                var tFinal = T - min(h * 0.22f, maxTop)
                var bFinal = B + min(h * 0.10f, maxBot)
                if (ink != null) {
                    val c0 = floor(ink.colOf(L)).toInt().coerceIn(0, ink.w)
                    val c1 = ceil(ink.colOf(R)).toInt().coerceIn(0, ink.w)
                    val srTop = floor(ink.rowOf(T - min(h * 0.45f, maxTop))).toInt().coerceIn(0, ink.h)
                    val srBot = ceil(ink.rowOf(B + min(h * 0.35f, maxBot))).toInt().coerceIn(0, ink.h)
                    val nr = srBot - srTop
                    if (c1 - c0 >= 2 && nr > 0) {
                        val rowH = IntArray(nr)
                        var maxRowH = 0
                        for (idx in 0 until nr) {
                            val base = (srTop + idx) * ink.w
                            var cnt = 0
                            for (cc in c0 until c1) if (ink.ink[base + cc]) cnt++
                            rowH[idx] = cnt
                            if (cnt > maxRowH) maxRowH = cnt
                        }
                        if (maxRowH > 0) {
                            val minDensity = max(1, ceil(0.05f * maxRowH).toInt())
                            var totalInk = 0
                            for (idx in 0 until nr) {
                                if (rowH[idx] < minDensity) rowH[idx] = 0
                                totalInk += rowH[idx]
                            }
                            if (totalInk > 0) {
                                val qTopCnt = totalInk * 0.015f
                                val qBotCnt = totalInk * 0.985f
                                var acc = 0
                                var topRow = -1
                                var botRow = -1
                                for (idx in 0 until nr) {
                                    if (rowH[idx] <= 0) continue
                                    acc += rowH[idx]
                                    if (topRow < 0 && acc >= qTopCnt) topRow = srTop + idx
                                    if (acc <= qBotCnt || botRow < 0) botRow = srTop + idx
                                }
                                if (topRow >= 0 && botRow >= topRow) {
                                    val yTop = ink.ptY(topRow.toFloat())
                                    val yBot = ink.ptY((botRow + 1).toFloat())
                                    val hInk = max(h * 0.5f, yBot - yTop)
                                    val cfg = CalcCfg.current
                                    val candT = max(clampTop, yTop - cfg.padTop * hInk)
                                    val candB = min(clampBot, yBot + cfg.padBot * hInk)
                                    if (candB > candT) {
                                        tFinal = candT
                                        bFinal = candB
                                    }
                                }
                            }
                        }
                    }
                }
                val padX = h * 0.05f
                out.add(RectF(L - padX, tFinal, R + padX, bFinal))
            }
        }
        return out.ifEmpty { null }
    }
}

/**
 * 2단 법률 PDF 자동 칼럼 분리 (세로 투영 히스토그램).
 * 중앙 구간 [W*(0.5 - col_band), W*(0.5 + col_band)]를 64개 빈으로 나누어
 * 가장 긴 빈 골(gutter)의 폭 g, 좌/우 균형, 최소 밀도 대비로 S_col을 계산해요.
 */
object ColumnDetector {
    private const val BINS = 64

    /** 획이 일부러 양쪽 단을 가로질러 길게 그어진 경우가 아니면 시작 단(-1: 왼쪽, +1: 오른쪽)을 돌려줘요. */
    fun strokeSide(splitX: Float, startX: Float, xLo: Float, xHi: Float): Int {
        if (splitX.isNaN()) return 0
        val w = xHi - xLo
        if (xLo < splitX - 24f && xHi > splitX + 24f && w > 0f &&
            (splitX - xLo) >= w * 0.25f && (xHi - splitX) >= w * 0.25f) {
            return 0
        }
        return if (startX < splitX) -1 else 1
    }

    private fun evalBins(hist: FloatArray, xA: Float, span: Float): FloatArray? {
        var sum = 0f
        for (v in hist) sum += v
        if (sum <= 1e-6f) {
            return floatArrayOf(span, xA + span * 0.5f, 0f, 1f)
        }
        val hBar = sum / hist.size
        val lowThr = 0.15f * hBar
        var bestS = -1; var bestE = -1; var bestLen = 0
        var i = 0
        while (i < hist.size) {
            if (hist[i] <= lowThr) {
                val s = i
                while (i < hist.size && hist[i] <= lowThr) i++
                val len = i - s
                if (len > bestLen) { bestLen = len; bestS = s; bestE = i - 1 }
            } else i++
        }
        if (bestLen <= 0 || bestS < 0) return null
        val gWidth = bestLen.toFloat() / hist.size * span
        val xStar = xA + ((bestS + bestE + 1) * 0.5f) / hist.size * span
        var hMin = Float.MAX_VALUE
        for (b in bestS..bestE) if (hist[b] < hMin) hMin = hist[b]
        return floatArrayOf(gWidth, xStar, hMin, hBar)
    }

    private fun finalizeScore(gWidth: Float, xStar: Float, hMin: Float, hBar: Float, W: Float, nL: Int, nR: Int, thresh: Float): Float {
        if (W <= 1e-3f || nL < 8 || nR < 8) return Float.NaN
        val balance = min(nL.toDouble() / max(1, nR), nR.toDouble() / max(1, nL))
        val contrast = 1.0 - hMin.toDouble() / max(1e-6, hBar.toDouble())
        val sCol = (gWidth.toDouble() / W.toDouble()) * balance * contrast
        return if (sCol >= thresh) xStar else Float.NaN
    }

    fun detectFromGlyphs(g: PageGlyphs, pageW: Float = 0f): Float {
        val n = g.count
        if (n < 16) return Float.NaN
        var minL = Float.MAX_VALUE; var maxR = -Float.MAX_VALUE
        for (k in 0 until n) {
            if (g.l[k] < minL) minL = g.l[k]
            if (g.r[k] > maxR) maxR = g.r[k]
        }
        val W = if (pageW > 1f) pageW else max(maxR + max(0f, minL), maxR - minL)
        if (W <= 1f) return Float.NaN
        val cfg = CalcCfg.current
        val band = cfg.colBand
        val xA = W * (0.5f - band)
        val xB = W * (0.5f + band)
        val span = xB - xA
        if (span <= 1e-3f) return Float.NaN
        val hist = FloatArray(BINS)
        for (k in 0 until n) {
            val l = g.l[k]; val r = g.r[k]
            if (r <= xA || l >= xB) continue
            val b0 = floor((l - xA) / span * BINS).toInt().coerceIn(0, BINS - 1)
            val b1 = floor((r - xA) / span * BINS).toInt().coerceIn(0, BINS - 1)
            for (b in b0..b1) hist[b] += 1f
        }
        val ev = evalBins(hist, xA, span) ?: return Float.NaN
        val xStar = ev[1]
        var nL = 0; var nR = 0
        for (k in 0 until n) {
            val cx = (g.l[k] + g.r[k]) * 0.5f
            if (cx < xStar) nL++ else nR++
        }
        return finalizeScore(ev[0], xStar, ev[2], ev[3], W, nL, nR, cfg.colThresh)
    }

    fun detectFromBoxes(boxes: FloatArray, text: String, pageW: Float = 0f): Float {
        val n0 = min(text.length, boxes.size / 4)
        if (n0 < 16) return Float.NaN
        var minL = Float.MAX_VALUE; var maxR = -Float.MAX_VALUE
        var valid = 0
        for (i in 0 until n0) {
            if (text[i].isWhitespace()) continue
            val l = boxes[i * 4]; val r = boxes[i * 4 + 2]
            if (l.isNaN() || r <= l) continue
            if (l < minL) minL = l
            if (r > maxR) maxR = r
            valid++
        }
        if (valid < 16) return Float.NaN
        val W = if (pageW > 1f) pageW else max(maxR + max(0f, minL), maxR - minL)
        if (W <= 1f) return Float.NaN
        val cfg = CalcCfg.current
        val band = cfg.colBand
        val xA = W * (0.5f - band)
        val xB = W * (0.5f + band)
        val span = xB - xA
        if (span <= 1e-3f) return Float.NaN
        val hist = FloatArray(BINS)
        for (i in 0 until n0) {
            if (text[i].isWhitespace()) continue
            val l = boxes[i * 4]; val r = boxes[i * 4 + 2]
            if (l.isNaN() || r <= l || r <= xA || l >= xB) continue
            val b0 = floor((l - xA) / span * BINS).toInt().coerceIn(0, BINS - 1)
            val b1 = floor((r - xA) / span * BINS).toInt().coerceIn(0, BINS - 1)
            for (b in b0..b1) hist[b] += 1f
        }
        val ev = evalBins(hist, xA, span) ?: return Float.NaN
        val xStar = ev[1]
        var nL = 0; var nR = 0
        for (i in 0 until n0) {
            if (text[i].isWhitespace()) continue
            val l = boxes[i * 4]; val r = boxes[i * 4 + 2]
            if (l.isNaN() || r <= l) continue
            if ((l + r) * 0.5f < xStar) nL++ else nR++
        }
        return finalizeScore(ev[0], xStar, ev[2], ev[3], W, nL, nR, cfg.colThresh)
    }

    fun detectFromRaster(r: Raster, pageW: Float = 0f): Float {
        if (r.w < 32 || r.h < 8 || r.ppx <= 0f) return Float.NaN
        val rwPt = r.w / r.ppx
        val W = if (pageW > 1f) pageW else rwPt
        if (W <= 1f || rwPt < W * 0.7f) return Float.NaN
        val cfg = CalcCfg.current
        val band = cfg.colBand
        val xA = W * (0.5f - band)
        val xB = W * (0.5f + band)
        val span = xB - xA
        if (span <= 1e-3f) return Float.NaN
        val cA = floor(r.colOf(xA)).toInt().coerceIn(0, r.w)
        val cB = ceil(r.colOf(xB)).toInt().coerceIn(cA, r.w)
        if (cB - cA < 8) return Float.NaN
        val hist = FloatArray(BINS)
        val colCounts = IntArray(r.w)
        for (j in 0 until r.h) {
            val base = j * r.w
            for (i in 0 until r.w) if (r.ink[base + i]) colCounts[i]++
        }
        for (i in cA until cB) {
            val xPt = r.ptX(i + 0.5f)
            val b = floor((xPt - xA) / span * BINS).toInt().coerceIn(0, BINS - 1)
            hist[b] += colCounts[i].toFloat()
        }
        val ev = evalBins(hist, xA, span) ?: return Float.NaN
        val xStar = ev[1]
        val splitCol = r.colOf(xStar).toInt().coerceIn(0, r.w)
        var nL = 0; var nR = 0
        for (i in 0 until splitCol) nL += colCounts[i]
        for (i in splitCol until r.w) nR += colCounts[i]
        return finalizeScore(ev[0], xStar, ev[2], ev[3], W, nL, nR, cfg.colThresh)
    }
}

/**
 * 스캔 PDF 미세 기울기(Deskew) 추정기.
 * 글자 중심점들을 -deskew_max_deg.. +deskew_max_deg(0.25° 간격) 회전 투영한 히스토그램의 분산 Var(H_θ)를 최대화하는 각도를 찾아요.
 */
object DeskewDetector {
    private const val BINS = 120

    fun estimateDeg(g: PageGlyphs): Float {
        val cfg = CalcCfg.current
        val maxDeg = cfg.deskewMaxDeg
        if (maxDeg <= 0.05f || g.count < 12) return 0f
        val step = max(1, g.count / 400)
        val xs = FloatArray((g.count + step - 1) / step)
        val ys = FloatArray(xs.size)
        var cnt = 0
        var i = 0
        while (i < g.count && cnt < xs.size) {
            xs[cnt] = (g.l[i] + g.r[i]) * 0.5f
            ys[cnt] = (g.t[i] + g.b[i]) * 0.5f
            cnt++
            i += step
        }
        if (cnt < 12) return 0f
        val hist = IntArray(BINS)
        val proj = FloatArray(cnt)

        fun evalVar(deg: Float): Double {
            val rad = Math.toRadians(deg.toDouble())
            val s = kotlin.math.sin(rad).toFloat()
            val c = kotlin.math.cos(rad).toFloat()
            var yMin = Float.MAX_VALUE
            var yMax = -Float.MAX_VALUE
            for (k in 0 until cnt) {
                val py = -xs[k] * s + ys[k] * c
                proj[k] = py
                if (py < yMin) yMin = py
                if (py > yMax) yMax = py
            }
            val span = yMax - yMin
            if (span <= 1e-3f) return 0.0
            hist.fill(0)
            for (k in 0 until cnt) {
                val b = ((proj[k] - yMin) / span * (BINS - 1)).toInt().coerceIn(0, BINS - 1)
                hist[b]++
            }
            val mean = cnt.toDouble() / BINS
            var v = 0.0
            for (b in 0 until BINS) {
                val d = hist[b] - mean
                v += d * d
            }
            return v / BINS
        }

        val zeroVar = evalVar(0f)
        var bestDeg = 0f
        var bestVar = zeroVar
        val steps = floor(maxDeg / 0.25f).toInt()
        for (k in -steps..steps) {
            if (k == 0) continue
            val deg = k * 0.25f
            val v = evalVar(deg)
            if (v > bestVar) {
                bestVar = v
                bestDeg = deg
            }
        }
        // 분산 개선이 3% 미만이면 직선 디지털 PDF로 보고 0° 유지
        return if (bestVar > zeroVar * 1.03) bestDeg else 0f
    }
}

/**
 * 홀수·짝수 PDF 여백 자동 계산기.
 * 홀수 쪽·짝수 쪽 각각 최대 5쪽 표본에서 글자 박스(없으면 저해상도 먹 투영)의 분위수 경계(crop_q)와
 * 안전 여백(crop_pad), 목표 왼쪽 첨부 여백(crop_extra_left)을 적용해 최적 여백을 산출해요.
 */
object CropDetector {
    private fun quantile(sorted: FloatArray, q: Float): Float {
        if (sorted.isEmpty()) return 0f
        val idx = ((sorted.size - 1) * q.coerceIn(0f, 1f)).toInt().coerceIn(0, sorted.size - 1)
        return sorted[idx]
    }

    private fun median(list: List<Float>): Float {
        if (list.isEmpty()) return 0f
        val s = list.sorted()
        return s[s.size / 2]
    }

    /** 한 쪽의 본문 경계 [minX%, maxX%, minY%, maxY%] (0..100). 못 구하면 null. */
    private fun boundsFromLayer(layer: PdfStore.TextLayer?, w: Float, h: Float, q: Float): FloatArray? {
        if (layer == null || w <= 1f || h <= 1f) return null
        val t = layer.text
        val bx = layer.boxes
        val n0 = min(t.length, bx.size / 4)
        val ls = ArrayList<Float>(); val rs = ArrayList<Float>()
        val ts = ArrayList<Float>(); val bs = ArrayList<Float>()
        for (i in 0 until n0) {
            if (t[i].isWhitespace()) continue
            val l = bx[i * 4]; val top = bx[i * 4 + 1]; val r = bx[i * 4 + 2]; val bt = bx[i * 4 + 3]
            if (l.isNaN() || top.isNaN() || r <= l || bt <= top) continue
            ls.add((l / w * 100f).coerceIn(0f, 100f))
            rs.add((r / w * 100f).coerceIn(0f, 100f))
            ts.add((top / h * 100f).coerceIn(0f, 100f))
            bs.add((bt / h * 100f).coerceIn(0f, 100f))
        }
        if (ls.size < 10) return null
        val la = ls.toFloatArray().also { it.sort() }
        val ra = rs.toFloatArray().also { it.sort() }
        val ta = ts.toFloatArray().also { it.sort() }
        val ba = bs.toFloatArray().also { it.sort() }
        return floatArrayOf(quantile(la, q), quantile(ra, 1f - q), quantile(ta, q), quantile(ba, 1f - q))
    }

    /** 글자 층이 없는 스캔 PDF용 저해상도 먹 밀도 투영 경계 */
    private fun boundsFromRenderer(ctx: android.content.Context, uri: android.net.Uri, p: Int, q: Float): FloatArray? {
        return try {
            ctx.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                android.graphics.pdf.PdfRenderer(pfd).use { ren ->
                    if (p !in 0 until ren.pageCount) return null
                    ren.openPage(p).use { pg ->
                        val bw = 240
                        val bh = max(60, (bw.toFloat() * pg.height / max(1, pg.width)).toInt()).coerceAtMost(480)
                        val bmp = android.graphics.Bitmap.createBitmap(bw, bh, android.graphics.Bitmap.Config.ARGB_8888)
                        bmp.eraseColor(android.graphics.Color.WHITE)
                        val m = android.graphics.Matrix()
                        m.setScale(bw.toFloat() / max(1, pg.width), bh.toFloat() / max(1, pg.height))
                        PageDraw.render(pg, bmp, m)
                        val px = IntArray(bw * bh)
                        bmp.getPixels(px, 0, bw, 0, 0, bw, bh)
                        bmp.recycle()
                        val colCnt = IntArray(bw)
                        val rowCnt = IntArray(bh)
                        var total = 0
                        for (y in 0 until bh) {
                            val base = y * bw
                            for (x in 0 until bw) {
                                val c = px[base + x]
                                val lum = (((c shr 16) and 0xFF) * 3 + ((c shr 8) and 0xFF) * 6 + (c and 0xFF)) / 10
                                if (lum < 215) {
                                    colCnt[x]++
                                    rowCnt[y]++
                                    total++
                                }
                            }
                        }
                        if (total < 30) return null
                        val loThr = total * q
                        val hiThr = total * (1f - q)
                        var acc = 0; var minX = 0; var maxX = bw - 1
                        for (x in 0 until bw) {
                            acc += colCnt[x]
                            if (acc >= loThr) { minX = x; break }
                        }
                        acc = 0
                        for (x in bw - 1 downTo 0) {
                            acc += colCnt[x]
                            if (acc >= total - hiThr) { maxX = x; break }
                        }
                        acc = 0; var minY = 0; var maxY = bh - 1
                        for (y in 0 until bh) {
                            acc += rowCnt[y]
                            if (acc >= loThr) { minY = y; break }
                        }
                        acc = 0
                        for (y in bh - 1 downTo 0) {
                            acc += rowCnt[y]
                            if (acc >= total - hiThr) { maxY = y; break }
                        }
                        floatArrayOf(
                            minX * 100f / bw,
                            (maxX + 1) * 100f / bw,
                            minY * 100f / bh,
                            (maxY + 1) * 100f / bh
                        )
                    }
                }
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun pickSamples(total: Int, parity: Int): List<Int> {
        val all = ArrayList<Int>()
        val start = if (total > 4) 1 else 0
        for (i in start until total) if (i % 2 == parity) all.add(i)
        if (all.size <= 5) return all
        val out = ArrayList<Int>(5)
        for (k in 0 until 5) {
            val idx = (k * (all.size - 1)) / 4
            out.add(all[idx])
        }
        return out.distinct()
    }

    fun estimate(ctx: android.content.Context, session: DocSession, done: (DocCrop) -> Unit) {
        val pages = session.pages
        if (pages.isEmpty()) { done(DocCrop()); return }
        val cfg = CalcCfg.current
        val q = cfg.cropQ
        val pad = cfg.cropPad
        val extraL = cfg.cropExtraLeft
        val oddPages = pickSamples(pages.size, 0)
        val evenPages = pickSamples(pages.size, 1)
        val ui = android.os.Handler(android.os.Looper.getMainLooper())
        Thread({
            fun computeGroup(idxs: List<Int>): CropMargins? {
                val ls = ArrayList<Float>(); val rs = ArrayList<Float>()
                val ts = ArrayList<Float>(); val bs = ArrayList<Float>()
                for (p in idxs) {
                    val pi = pages.getOrNull(p) ?: continue
                    val layer = session.docSync({ st -> st.textLayer(p) }, 3000L)
                    val b = boundsFromLayer(layer, pi.w, pi.h, q)
                        ?: boundsFromRenderer(ctx, session.uri, p, q)
                        ?: continue
                    ls.add(b[0]); rs.add(b[1]); ts.add(b[2]); bs.add(b[3])
                }
                if (ls.isEmpty()) return null
                val lCut = (median(ls) - pad).coerceIn(0f, 45f)
                val rCut = (100f - median(rs) - pad).coerceIn(0f, 45f)
                val tCut = (median(ts) - pad).coerceIn(0f, 45f)
                val bCut = (100f - median(bs) - pad).coerceIn(0f, 45f)
                val lFinal = (lCut - extraL).coerceIn(-40f, 45f)
                return CropMargins(
                    top = kotlin.math.round(tCut * 10f) / 10f,
                    bottom = kotlin.math.round(bCut * 10f) / 10f,
                    left = kotlin.math.round(lFinal * 10f) / 10f,
                    right = kotlin.math.round(rCut * 10f) / 10f
                ).clamped()
            }
            val oddM = computeGroup(oddPages) ?: CropMargins(left = -extraL).clamped()
            val evenM = computeGroup(evenPages) ?: oddM
            val res = DocCrop(mode = "auto", sameOddEven = false, odd = oddM, even = evenM)
            ui.post { done(res) }
        }, "crop-detect").start()
    }
}
