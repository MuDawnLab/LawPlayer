package com.lovemyshelf.lawplayer

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

enum class Kind {
    INK, HIGHLIGHT, UNDERLINE, STRIKEOUT, SQUIGGLY, FREETEXT, NOTE, STAMP, SQUARE, CIRCLE, LINE, POLYLINE, POLYGON;

    /** 고르기로 색을 바꿀 수 있는 것 */
    val colorEditable: Boolean
        get() = this == INK || this == HIGHLIGHT || this == UNDERLINE || this == STRIKEOUT ||
            this == SQUIGGLY || this == FREETEXT || this == NOTE

    /** 지우개로 지워지는 것(펜·형광펜·도형). 글상자·메모·그림은 고르기 → 지우기로 지워요. */
    val erasable: Boolean
        get() = this == INK || this == HIGHLIGHT || this == UNDERLINE || this == STRIKEOUT ||
            this == SQUIGGLY || this == SQUARE || this == CIRCLE || this == LINE ||
            this == POLYLINE || this == POLYGON

    val isMarkup: Boolean
        get() = this == HIGHLIGHT || this == UNDERLINE || this == STRIKEOUT || this == SQUIGGLY
}

/** 앱 안에 붙인 그림(아직 PDF에 쓰기 전이거나 쓴 뒤에도 다시 쓰는 원본). */
class EncodedImage(
    val pdfBytes: ByteArray,      // PDF에 넣을 바이트(JPEG 그대로 또는 Flate로 줄인 RGB)
    val isJpeg: Boolean,
    val width: Int,
    val height: Int,
    val gray: Boolean,
    val sourceBytes: ByteArray?   // 다시 그릴 때 쓰는 원래 파일(PNG 등). JPEG면 pdfBytes와 같음
)

/**
 * 화면 쪽 주석 모델. 좌표는 모두 그 쪽의 display 좌표(pt, 왼쪽 위 원점).
 */
class Annot(val id: Int, val page: Int, val kind: Kind) {
    var color: Int = Color.BLACK
    var opacity: Float = 1f
    var width: Float = 1f
    var multiply: Boolean = false
    var fill: Int = 0
    var hasFill: Boolean = false
    var paths: Array<FloatArray> = emptyArray()
    var quads: Array<FloatArray> = emptyArray()
    val rect = RectF()
    var text: String = ""
    var fontSize: Float = 10f
    /** 만든 이(PDF의 /T). AI 형광펜은 "AI" */
    var author: String = ""
    /** 이 앱이 그은 밑줄의 선 굵기(display pt). 0이면 다른 앱처럼 띠 높이에 맞춰 그려요 */
    var lineW: Float = 0f

    /**
     * 남이 넣은 글상자의 글 자리(display 좌표). 그 주석이 가지고 있는 모양(/AP /N)에서 읽어요.
     * NaN이면 우리 방식(TextLayout의 여백·줄 높이)으로 그려요.
     */
    var textBaseX: Float = Float.NaN
    var textBaseY: Float = Float.NaN
    /** 줄 간격(display pt). 0이면 우리 줄 높이를 써요 */
    var textStep: Float = 0f

    // ───── 글상자 꾸미기 ─────
    /** 글꼴 이름(TextFonts) */
    var font: String = TextFonts.DEFAULT
    var weight: Int = 400
    /** 테두리 색. 테두리 두께는 width(display pt), 0이면 테두리 없음 */
    var borderColor: Int = Color.BLACK
    /** 테두리를 '없음'으로 해도 기억해 두는 두께(display pt) */
    var borderKeep: Float = 0f
    /** 가로 정렬 0 왼쪽 1 가운데 2 오른쪽 */
    var hAlign: Int = 0
    /** 세로 정렬 0 위 1 가운데 2 아래 */
    var vAlign: Int = 0
    /** 글에 맞춰 너비가 늘어나는 상자(누르기로 만든 상자). false면 너비를 정해 둔 상자(끌어 만든 상자) */
    var autoW: Boolean = true

    // ───── 메모 ─────
    /** 메모 모양(/Name) */
    var noteName: String = "Comment"

    /**
     * 다른 앱이 그려 둔 모양(/AP)을 그대로 옮긴 그림(display 좌표). 있으면 글상자를 이것으로 그려요.
     * 앱에서 글이나 꾸미기를 고치면 버리고 앱이 새로 그려요.
     */
    var apShapes: ApShapes? = null

    val isAi: Boolean get() = author == AI

    // 그리기용 캐시
    var path: Path? = null
    /** 형광펜 path를 만들 때 쓴 모서리 둥근 정도(AppSet.hlRoundNow). 설정이 바뀌면 그릴 때 다시 만들어요. */
    var roundBuilt = -1
    /** INK path를 만들 때 쓴 Catmull-Rom 설정 세대(CalcCfg.inkGen). 바뀌면 그릴 때 다시 만들어요. */
    var inkGenBuilt = -1
    @Volatile var bitmap: Bitmap? = null
    var bitmapRequested = false
    var localImage: EncodedImage? = null

    fun copy(newId: Int = id, newPage: Int = page): Annot {
        val a = Annot(newId, newPage, kind)
        a.color = color; a.opacity = opacity; a.width = width; a.multiply = multiply
        a.fill = fill; a.hasFill = hasFill
        a.paths = Array(paths.size) { paths[it].copyOf() }
        a.quads = Array(quads.size) { quads[it].copyOf() }
        a.rect.set(rect)
        a.text = text; a.fontSize = fontSize
        a.author = author; a.lineW = lineW
        a.textBaseX = textBaseX; a.textBaseY = textBaseY; a.textStep = textStep
        a.font = font; a.weight = weight; a.borderColor = borderColor; a.borderKeep = borderKeep
        a.hAlign = hAlign; a.vAlign = vAlign; a.autoW = autoW; a.noteName = noteName
        a.apShapes = apShapes
        a.bitmap = bitmap
        a.localImage = localImage
        a.rebuild()
        return a
    }

    fun translate(dx: Float, dy: Float) {
        for (p in paths) { var i = 0; while (i + 1 < p.size) { p[i] += dx; p[i + 1] += dy; i += 2 } }
        for (q in quads) { var i = 0; while (i + 1 < q.size) { q[i] += dx; q[i + 1] += dy; i += 2 } }
        rect.offset(dx, dy)
        if (!textBaseX.isNaN()) { textBaseX += dx; textBaseY += dy }
        apShapes = apShapes?.moved(dx, dy)
        rebuild()
    }

    /** 글이나 상자 크기를 고쳤으면 남의 모양에서 읽은 자리는 버려요(우리가 모양을 다시 쓰니까요). */
    fun clearApLayout() {
        textBaseX = Float.NaN
        textBaseY = Float.NaN
        textStep = 0f
        apShapes = null
    }

    /** 점에서 경로와 감싸는 상자를 다시 만들어요. */
    fun rebuild() {
        when (kind) {
            Kind.INK, Kind.LINE, Kind.POLYLINE -> {
                val p = Path()
                for (pts in paths) buildSmoothPath(pts, p, kind == Kind.INK)
                if (kind == Kind.INK) inkGenBuilt = CalcCfg.inkGen
                path = p
                boundsOfPaths(paths, width / 2f + 0.5f, rect)
            }
            Kind.POLYGON -> {
                val p = Path()
                for (pts in paths) {
                    if (pts.size < 4) continue
                    p.moveTo(pts[0], pts[1])
                    var i = 2
                    while (i + 1 < pts.size) { p.lineTo(pts[i], pts[i + 1]); i += 2 }
                    p.close()
                }
                path = p
                boundsOfPaths(paths, width / 2f + 0.5f, rect)
            }
            Kind.HIGHLIGHT -> {
                val p = Path()
                val pct = AppSet.hlRoundNow
                for (q in quads) addRoundQuad(q, p, pct)
                roundBuilt = pct
                path = p
                boundsOfPaths(quads, 0f, rect)
            }
            Kind.UNDERLINE, Kind.STRIKEOUT, Kind.SQUIGGLY -> {
                val p = Path()
                for (q in quads) addLineMarkup(q, kind, p, lineW)
                path = p
                boundsOfPaths(quads, 0f, rect)
            }
            else -> path = null
        }
    }

    companion object {
        const val AI = "AI"

        /** 왼쪽 위·오른쪽 위·왼쪽 아래·오른쪽 아래(Z 차례) 네 점 */
        fun quadOf(r: RectF): FloatArray = floatArrayOf(r.left, r.top, r.right, r.top, r.left, r.bottom, r.right, r.bottom)

        fun quadRect(q: FloatArray, out: RectF = RectF()): RectF {
            var l = Float.MAX_VALUE; var t = Float.MAX_VALUE; var r = -Float.MAX_VALUE; var b = -Float.MAX_VALUE
            var i = 0
            while (i + 1 < q.size) { l = min(l, q[i]); r = max(r, q[i]); t = min(t, q[i + 1]); b = max(b, q[i + 1]); i += 2 }
            out.set(l, t, r, b)
            return out
        }

        /** 밑줄 선이 놓이는 곳(띠 상자 안 아래쪽). lineW가 0이면 다른 앱처럼 띠 높이에 맞춰요. */
        fun underlineRect(l: Float, t: Float, r: Float, b: Float, lineW: Float, out: RectF) {
            if (lineW > 0f) { out.set(l, b - lineW, r, b); return }
            val th = max(0.5f, (b - t) / 14f)
            out.set(l, b - th * 1.5f, r, b - th * 0.5f)
        }

        fun boundsOfPaths(list: Array<FloatArray>, pad: Float, out: RectF) {
            var l = Float.MAX_VALUE; var t = Float.MAX_VALUE; var r = -Float.MAX_VALUE; var b = -Float.MAX_VALUE
            for (pts in list) {
                var i = 0
                while (i + 1 < pts.size) {
                    l = min(l, pts[i]); r = max(r, pts[i]); t = min(t, pts[i + 1]); b = max(b, pts[i + 1]); i += 2
                }
            }
            if (l > r) { out.setEmpty(); return }
            out.set(l - pad, t - pad, r + pad, b + pad)
        }

        private fun turnDeg(ax: Float, ay: Float, bx: Float, by: Float): Float {
            val la = sqrt(ax * ax + ay * ay)
            val lb = sqrt(bx * bx + by * by)
            if (la < 1e-4f || lb < 1e-4f) return 0f
            val cosT = ((ax * bx + ay * by) / (la * lb)).coerceIn(-1f, 1f)
            return (acos(cosT.toDouble()) * (180.0 / Math.PI)).toFloat()
        }

        /**
         * S펜 곡선 매끄럽게 잇기 — Centripetal Catmull-Rom 스플라인 (cubicTo).
         * cr_alpha == 0이면 기존 2차 곡선(quadTo)으로 폴백하고, 꺾임 각도가 cr_min_deg 미만이거나 120° 초과 급회전이면
         * 모서리 뭉개짐·루프를 막기 위해 안전하게 lineTo로 연결해요.
         */
        fun buildSmoothPath(pts: FloatArray, path: Path, smooth: Boolean) {
            val n = pts.size / 2
            if (n == 0) return
            path.moveTo(pts[0], pts[1])
            if (n == 1) { path.lineTo(pts[0] + 0.01f, pts[1]); return }
            if (n == 2 || !smooth) {
                var i = 1
                while (i < n) { path.lineTo(pts[2 * i], pts[2 * i + 1]); i++ }
                return
            }
            val cfg = CalcCfg.current
            val alpha = cfg.crAlpha.toDouble()
            if (alpha <= 0.0) {
                for (i in 1 until n - 1) {
                    val cx = pts[2 * i]; val cy = pts[2 * i + 1]
                    val mx = (cx + pts[2 * i + 2]) / 2f; val my = (cy + pts[2 * i + 3]) / 2f
                    path.quadTo(cx, cy, mx, my)
                }
                path.lineTo(pts[2 * n - 2], pts[2 * n - 1])
                return
            }
            val minDeg = cfg.crMinDeg
            val last = n - 1
            for (i in 0 until last) {
                val i0 = max(0, i - 1)
                val i3 = min(last, i + 2)
                val p0x = pts[2 * i0]; val p0y = pts[2 * i0 + 1]
                val p1x = pts[2 * i]; val p1y = pts[2 * i + 1]
                val p2x = pts[2 * (i + 1)]; val p2y = pts[2 * (i + 1) + 1]
                val p3x = pts[2 * i3]; val p3y = pts[2 * i3 + 1]
                val dx12 = p2x - p1x; val dy12 = p2y - p1y
                val d12 = sqrt(dx12 * dx12 + dy12 * dy12)
                if (d12 < 1e-4f) {
                    path.lineTo(p2x, p2y)
                    continue
                }
                val dx01 = p1x - p0x; val dy01 = p1y - p0y
                val dx23 = p3x - p2x; val dy23 = p3y - p2y
                val ang1 = if (i > 0) turnDeg(dx01, dy01, dx12, dy12) else 0f
                val ang2 = if (i + 2 < n) turnDeg(dx12, dy12, dx23, dy23) else 0f
                val maxAng = max(ang1, ang2)
                if (maxAng < minDeg || maxAng > 120f) {
                    path.lineTo(p2x, p2y)
                    continue
                }
                val d01 = sqrt(dx01 * dx01 + dy01 * dy01)
                val d23 = sqrt(dx23 * dx23 + dy23 * dy23)
                val t1 = max(1e-4f, d01.toDouble().pow(alpha).toFloat())
                val t2 = max(1e-4f, d12.toDouble().pow(alpha).toFloat())
                val t3 = max(1e-4f, d23.toDouble().pow(alpha).toFloat())
                val m1x: Float; val m1y: Float
                if (i == 0 || d01 < 1e-4f) {
                    m1x = dx12 / t2; m1y = dy12 / t2
                } else {
                    val w0 = t2 / (t1 + t2); val w1 = t1 / (t1 + t2)
                    m1x = w0 * (dx01 / t1) + w1 * (dx12 / t2)
                    m1y = w0 * (dy01 / t1) + w1 * (dy12 / t2)
                }
                val m2x: Float; val m2y: Float
                if (i + 2 >= n || d23 < 1e-4f) {
                    m2x = dx12 / t2; m2y = dy12 / t2
                } else {
                    val w2 = t3 / (t2 + t3); val w3 = t2 / (t2 + t3)
                    m2x = w2 * (dx12 / t2) + w3 * (dx23 / t3)
                    m2y = w2 * (dy12 / t2) + w3 * (dy23 / t3)
                }
                val k = t2 / 3f
                val c1x = p1x + k * m1x; val c1y = p1y + k * m1y
                val c2x = p2x - k * m2x; val c2y = p2y - k * m2y
                if (c1x.isFinite() && c1y.isFinite() && c2x.isFinite() && c2y.isFinite()) {
                    path.cubicTo(c1x, c1y, c2x, c2y, p2x, p2y)
                } else {
                    path.lineTo(p2x, p2y)
                }
            }
        }

        /** 네 점을 둘레 순서로 정렬해 다각형으로(점 순서가 앱마다 달라서). */
        fun orderedQuad(q: FloatArray): FloatArray {
            if (q.size < 8) return q
            var cx = 0f; var cy = 0f
            for (i in 0 until 4) { cx += q[2 * i]; cy += q[2 * i + 1] }
            cx /= 4f; cy /= 4f
            val idx = (0 until 4).sortedBy { atan2((q[2 * it + 1] - cy).toDouble(), (q[2 * it] - cx).toDouble()) }
            val out = FloatArray(8)
            for ((k, i) in idx.withIndex()) { out[2 * k] = q[2 * i]; out[2 * k + 1] = q[2 * i + 1] }
            return out
        }

        fun addQuad(q: FloatArray, p: Path) {
            if (q.size < 8) return
            val o = orderedQuad(q)
            p.moveTo(o[0], o[1]); p.lineTo(o[2], o[3]); p.lineTo(o[4], o[5]); p.lineTo(o[6], o[7]); p.close()
        }

        /**
         * 형광펜 띠 하나: 모서리 둥근 반지름 = 띠 높이 × pct%(띠 폭·높이의 절반을 넘지 않게). 0이면 네모.
         * 기울어진 띠(다른 앱이 돌려 놓은 글)는 예전처럼 네 점 다각형으로 그려요.
         * PDF에 남기는 모양(ApBuilder.markup)도 같은 반지름이에요.
         */
        fun addRoundQuad(q: FloatArray, p: Path, pct: Int) {
            if (q.size < 8) return
            val box = RectF()
            val r = roundRectOf(q, pct, box) ?: return addQuad(q, p)
            if (r <= 0f) p.addRect(box, Path.Direction.CW) else p.addRoundRect(box, r, r, Path.Direction.CW)
        }

        /** 곧은(가로세로로 놓인) 띠면 out에 네모를 넣고 모서리 반지름을 돌려줘요. 기울었으면 null. */
        fun roundRectOf(q: FloatArray, pct: Int, out: RectF): Float? {
            if (q.size < 8) return null
            quadRect(q, out)
            val w = out.width(); val h = out.height()
            if (w <= 0f || h <= 0f) return null
            // 네 점이 모두 네모의 모서리에 있어야 곧은 띠예요(조금의 어긋남은 봐줘요)
            val tol = max(0.05f, min(w, h) * 0.02f)
            for (i in 0 until 4) {
                val x = q[2 * i]; val y = q[2 * i + 1]
                val onX = kotlin.math.abs(x - out.left) <= tol || kotlin.math.abs(x - out.right) <= tol
                val onY = kotlin.math.abs(y - out.top) <= tol || kotlin.math.abs(y - out.bottom) <= tol
                if (!onX || !onY) return null
            }
            return min(h * pct.coerceIn(0, 50) / 100f, min(w, h) / 2f)
        }

        fun addLineMarkup(q: FloatArray, kind: Kind, p: Path, lineW: Float = 0f) {
            if (q.size < 8) return
            var l = Float.MAX_VALUE; var t = Float.MAX_VALUE; var r = -Float.MAX_VALUE; var b = -Float.MAX_VALUE
            for (i in 0 until 4) {
                l = min(l, q[2 * i]); r = max(r, q[2 * i]); t = min(t, q[2 * i + 1]); b = max(b, q[2 * i + 1])
            }
            val h = b - t
            val th = max(0.5f, h / 14f)
            when (kind) {
                Kind.UNDERLINE -> {
                    val u = RectF()
                    underlineRect(l, t, r, b, lineW, u)
                    p.addRect(u, Path.Direction.CW)
                }
                Kind.STRIKEOUT -> p.addRect(l, t + h / 2f - th / 2f, r, t + h / 2f + th / 2f, Path.Direction.CW)
                else -> {
                    // 물결: 얇은 지그재그(채우기용으로 두께를 줌)
                    val step = max(1f, h / 6f)
                    var x = l
                    var up = true
                    p.moveTo(l, b - th)
                    while (x < r) {
                        x = min(r, x + step)
                        p.lineTo(x, if (up) b - th * 2.5f else b - th)
                        up = !up
                    }
                    p.lineTo(r, b)
                    p.lineTo(l, b)
                    p.close()
                }
            }
        }

        fun distToSegment(px: Float, py: Float, ax: Float, ay: Float, bx: Float, by: Float): Float {
            val dx = bx - ax; val dy = by - ay
            val len2 = dx * dx + dy * dy
            var t = if (len2 > 0f) ((px - ax) * dx + (py - ay) * dy) / len2 else 0f
            t = t.coerceIn(0f, 1f)
            val cx = ax + t * dx - px; val cy = ay + t * dy - py
            return sqrt(cx * cx + cy * cy)
        }

        fun distToPolyline(px: Float, py: Float, pts: FloatArray): Float {
            val n = pts.size / 2
            if (n == 0) return Float.MAX_VALUE
            if (n == 1) { val dx = pts[0] - px; val dy = pts[1] - py; return sqrt(dx * dx + dy * dy) }
            var best = Float.MAX_VALUE
            for (i in 0 until n - 1) {
                val d = distToSegment(px, py, pts[2 * i], pts[2 * i + 1], pts[2 * i + 2], pts[2 * i + 3])
                if (d < best) best = d
            }
            return best
        }

        private fun cross2(ax: Float, ay: Float, bx: Float, by: Float, cx: Float, cy: Float): Float =
            (bx - ax) * (cy - ay) - (by - ay) * (cx - ax)

        private fun onSegment(px: Float, py: Float, ax: Float, ay: Float, bx: Float, by: Float): Boolean =
            px >= min(ax, bx) - 1e-4f && px <= max(ax, bx) + 1e-4f &&
                py >= min(ay, by) - 1e-4f && py <= max(ay, by) + 1e-4f

        private fun segmentsIntersect(
            ax: Float, ay: Float, bx: Float, by: Float,
            cx: Float, cy: Float, dx: Float, dy: Float
        ): Boolean {
            if (max(ax, bx) < min(cx, dx) || max(cx, dx) < min(ax, bx) ||
                max(ay, by) < min(cy, dy) || max(cy, dy) < min(ay, by)) return false
            val d1 = cross2(cx, cy, dx, dy, ax, ay)
            val d2 = cross2(cx, cy, dx, dy, bx, by)
            val d3 = cross2(ax, ay, bx, by, cx, cy)
            val d4 = cross2(ax, ay, bx, by, dx, dy)
            if (((d1 > 0f && d2 < 0f) || (d1 < 0f && d2 > 0f)) &&
                ((d3 > 0f && d4 < 0f) || (d3 < 0f && d4 > 0f))) return true
            if (d1 == 0f && onSegment(ax, ay, cx, cy, dx, dy)) return true
            if (d2 == 0f && onSegment(bx, by, cx, cy, dx, dy)) return true
            if (d3 == 0f && onSegment(cx, cy, ax, ay, bx, by)) return true
            if (d4 == 0f && onSegment(dx, dy, ax, ay, bx, by)) return true
            return false
        }

        /** 두 선분 AB와 CD 사이의 최단거리(지우개 선분-선분 판정) */
        fun distSegmentToSegment(
            ax: Float, ay: Float, bx: Float, by: Float,
            cx: Float, cy: Float, dx: Float, dy: Float
        ): Float {
            if (segmentsIntersect(ax, ay, bx, by, cx, cy, dx, dy)) return 0f
            val d1 = distToSegment(ax, ay, cx, cy, dx, dy)
            val d2 = distToSegment(bx, by, cx, cy, dx, dy)
            val d3 = distToSegment(cx, cy, ax, ay, bx, by)
            val d4 = distToSegment(dx, dy, ax, ay, bx, by)
            return min(min(d1, d2), min(d3, d4))
        }

        fun distSegmentToPolyline(ax: Float, ay: Float, bx: Float, by: Float, pts: FloatArray): Float {
            val n = pts.size / 2
            if (n == 0) return Float.MAX_VALUE
            if (n == 1) return distToSegment(pts[0], pts[1], ax, ay, bx, by)
            var best = Float.MAX_VALUE
            for (i in 0 until n - 1) {
                val d = distSegmentToSegment(ax, ay, bx, by, pts[2 * i], pts[2 * i + 1], pts[2 * i + 2], pts[2 * i + 3])
                if (d < best) {
                    best = d
                    if (best == 0f) return 0f
                }
            }
            return best
        }

        /** 선분 AB가 사각형 [l, t, r, b]와 교차하거나 내부에 있는지 판정 */
        fun segmentIntersectsRect(ax: Float, ay: Float, bx: Float, by: Float, l: Float, t: Float, r: Float, b: Float): Boolean {
            if (max(ax, bx) < l || min(ax, bx) > r || max(ay, by) < t || min(ay, by) > b) return false
            if ((ax in l..r && ay in t..b) || (bx in l..r && by in t..b)) return true
            return segmentsIntersect(ax, ay, bx, by, l, t, r, t) ||
                segmentsIntersect(ax, ay, bx, by, r, t, r, b) ||
                segmentsIntersect(ax, ay, bx, by, r, b, l, b) ||
                segmentsIntersect(ax, ay, bx, by, l, b, l, t)
        }
    }
}

/**
 * 글상자 글자 배치. 화면과 PDF에 쓸 때 똑같이 써요(크기는 display pt).
 * 글꼴·굵기를 주지 않으면 시스템 기본 글꼴(다른 앱 글상자를 예전 방식으로 그릴 때)로 재요.
 */
object TextLayout {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.DEFAULT }

    fun pad(fs: Float) = fs * 0.2f

    /** 상자 가장자리에서 글까지: 여백 + 테두리 두께 */
    fun inset(fs: Float, borderW: Float) = pad(fs) + max(0f, borderW)

    private fun setup(fs: Float, font: String?, weight: Int): Paint {
        paint.typeface = if (font == null) Typeface.DEFAULT else TextFonts.typeface(font, weight)
        paint.textSize = fs
        return paint
    }

    @Synchronized
    fun lineHeight(fs: Float, font: String? = null, weight: Int = 400): Float {
        val fm = setup(fs, font, weight).fontMetrics
        return fm.descent - fm.ascent
    }

    @Synchronized
    fun ascent(fs: Float, font: String? = null, weight: Int = 400): Float = -setup(fs, font, weight).fontMetrics.ascent

    /** 줄을 나누지 않은 글 상자의 너비·높이(pt) */
    @Synchronized
    fun measure(text: String, fs: Float, font: String? = null, weight: Int = 400): Pair<Float, Float> {
        val p = setup(fs, font, weight)
        val lines = text.split('\n')
        var w = 0f
        for (ln in lines) w = max(w, p.measureText(ln))
        val fm = p.fontMetrics
        val lh = fm.descent - fm.ascent
        return Pair(w + 2 * pad(fs), lines.size * lh + 2 * pad(fs))
    }

    fun newPaint(fs: Float, font: String? = null, weight: Int = 400): Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = if (font == null) Typeface.DEFAULT else TextFonts.typeface(font, weight); textSize = fs
    }

    /**
     * 상자 너비에 맞춰 줄을 나눠요. 띄어쓰기에서 끊고, 한 낱말이 한 줄보다 길면 글자에서 끊어요
     * (한국어는 띄어쓰기가 드물어서 글자에서 끊는 쪽이 자주 쓰여요).
     */
    @Synchronized
    fun wrap(s: String, fs: Float, width: Float, font: String? = null, weight: Int = 400): List<String> {
        val paras = s.split('\n')
        if (width <= 0f) return paras
        val p = setup(fs, font, weight)
        val out = ArrayList<String>(paras.size + 4)
        for (para in paras) {
            if (para.isEmpty()) { out.add(""); continue }
            var line = StringBuilder()
            var i = 0
            while (i < para.length) {
                var j = i
                while (j < para.length && para[j] == ' ') j++
                while (j < para.length && para[j] != ' ') j++
                if (j == i) j = i + 1
                val piece = para.substring(i, j)
                if (line.isNotEmpty() && p.measureText(line.toString() + piece) > width) {
                    out.add(line.toString())
                    line = StringBuilder(piece.trimStart())
                } else line.append(piece)
                while (line.length > 1 && p.measureText(line.toString()) > width) {
                    var cut = line.length - 1
                    while (cut > 1 && p.measureText(line.substring(0, cut)) > width) cut--
                    out.add(line.substring(0, cut))
                    line = StringBuilder(line.substring(cut))
                }
                i = j
            }
            out.add(line.toString())
        }
        return out
    }

    /** 줄을 나눈 결과 */
    class Laid(val lines: List<String>, val widths: FloatArray, val lh: Float, val asc: Float) {
        val textW: Float get() = widths.maxOrNull() ?: 0f
        val textH: Float get() = lines.size * lh
    }

    /** wrapW가 0 이하이면 줄바꿈 글자에서만 나눠요 */
    @Synchronized
    fun lay(text: String, fs: Float, font: String?, weight: Int, wrapW: Float): Laid {
        val lines = wrap(text, fs, wrapW, font, weight)
        val p = setup(fs, font, weight)
        val w = FloatArray(lines.size) { p.measureText(lines[it]) }
        val fm = p.fontMetrics
        return Laid(lines, w, fm.descent - fm.ascent, -fm.ascent)
    }

    /** 반올림으로 너비가 아주 조금 줄어도 같은 자리에서 나뉘게 둔 여유(pt) */
    private const val WRAP_TOL = 0.5f

    /**
     * 글상자 크기를 정해요(왼쪽 위는 그대로).
     * 글에 맞추는 상자는 글 길이만큼 넓어지다가 maxRight(쪽 오른쪽 끝)에 닿으면 줄을 나눠요.
     * 너비를 정해 둔 상자는 그 너비에서 줄을 나누고, 높이는 minH보다 작아지지 않아요(넘치면 아래로 늘어남).
     */
    fun fit(a: Annot, maxRight: Float, minH: Float = 0f, out: RectF = RectF()): RectF {
        val fs = a.fontSize
        val ins = inset(fs, a.width)
        val l = a.rect.left; val t = a.rect.top
        if (a.autoW) {
            val natural = lay(a.text, fs, a.font, a.weight, 0f)
            val avail = maxRight - l - 2 * ins
            val laid = if (natural.textW > avail && avail > fs) lay(a.text, fs, a.font, a.weight, avail) else natural
            val w = max(laid.textW, fs) + 2 * ins
            out.set(l, t, l + w, t + max(laid.textH + 2 * ins, minH))
        } else {
            val w = max(a.rect.width(), fs + 2 * ins)
            val laid = lay(a.text, fs, a.font, a.weight, w - 2 * ins + WRAP_TOL)
            out.set(l, t, l + w, t + max(laid.textH + 2 * ins, minH))
        }
        return out
    }

    /** 한 줄과 그 자리(왼쪽 x, 기준선 y) */
    class Placed(val text: String, val x: Float, val y: Float)

    /** 상자 안에 줄을 놓아요: 가로·세로 정렬을 따라요 */
    fun place(a: Annot): List<Placed> {
        val fs = a.fontSize
        val ins = inset(fs, a.width)
        val r = a.rect
        val laid = lay(a.text, fs, a.font, a.weight, r.width() - 2 * ins + WRAP_TOL)
        val top = when (a.vAlign) {
            1 -> r.top + (r.height() - laid.textH) / 2f
            2 -> r.bottom - ins - laid.textH
            else -> r.top + ins
        }
        val out = ArrayList<Placed>(laid.lines.size)
        for ((i, ln) in laid.lines.withIndex()) {
            val lw = laid.widths[i]
            val x = when (a.hAlign) {
                1 -> r.left + (r.width() - lw) / 2f
                2 -> r.right - ins - lw
                else -> r.left + ins
            }
            out.add(Placed(ln, x, top + laid.asc + i * laid.lh))
        }
        return out
    }
}
