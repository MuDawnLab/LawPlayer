package com.lovemyshelf.lawplayer

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import com.tom_roush.pdfbox.contentstream.PDFGraphicsStreamEngine
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSStream
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.font.PDFont
import com.tom_roush.pdfbox.pdmodel.font.PDSimpleFont
import com.tom_roush.pdfbox.pdmodel.font.PDTrueTypeFont
import com.tom_roush.pdfbox.pdmodel.font.PDType0Font
import com.tom_roush.pdfbox.pdmodel.font.PDVectorFont
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImage
import com.tom_roush.pdfbox.pdmodel.graphics.state.RenderingMode
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAppearanceStream
import com.tom_roush.pdfbox.util.Vector
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * 다른 앱이 그려 둔 주석 모양(/AP /N)을 화면에 그대로 그리려고 옮긴 그림(display 좌표).
 *
 * 다른 PDF 앱 가운데에는 글상자 글자를 한 글자씩 자리를 정해 모양에 그려 둬요. 앱이 /Contents 글을 기기 글꼴로
 * 다시 그리면 글자 폭이 그 앱 글꼴과 달라 글자 사이가 좁거나 넓어 보여요. 그래서 고치기 전에는 그 모양의
 * 칠하기·긋기와 글자 윤곽을 그대로 옮겨 그려요.
 */
class ApShapes(val items: List<Item>, val glyphOrigins: FloatArray) {
    /** stroke가 0이면 칠하기, 아니면 그 굵기(display pt)로 긋기 */
    class Item(val path: Path, val color: Int, val stroke: Float)

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeJoin = Paint.Join.ROUND; strokeCap = Paint.Cap.BUTT }

    fun draw(c: Canvas, opacity: Float) {
        for (it in items) {
            val a = (Color.alpha(it.color) * opacity.coerceIn(0f, 1f)).toInt()
            paint.color = Color.argb(a, Color.red(it.color), Color.green(it.color), Color.blue(it.color))
            if (it.stroke > 0f) { paint.style = Paint.Style.STROKE; paint.strokeWidth = it.stroke }
            else paint.style = Paint.Style.FILL
            c.drawPath(it.path, paint)
        }
    }

    fun moved(dx: Float, dy: Float): ApShapes {
        val list = items.map { val p = Path(it.path); p.offset(dx, dy); Item(p, it.color, it.stroke) }
        val o = glyphOrigins.copyOf()
        var i = 0
        while (i + 1 < o.size) { o[i] += dx; o[i + 1] += dy; i += 2 }
        return ApShapes(list, o)
    }

    companion object {
        /**
         * 모양 스트림을 읽어 옮겨요. 그림·음영처럼 옮길 수 없는 것이 있거나 글자 윤곽을 못 얻으면 null
         * (그때는 앱이 글을 직접 그려요).
         * @param rect 주석 /Rect(user 좌표 [왼쪽 아래 x, y, 오른쪽 위 x, y])
         */
        fun read(pageDict: COSDictionary, ap: COSStream, rect: FloatArray, g: PageGeom): ApShapes? {
            return try {
                val form = PDAppearanceStream(ap)
                val bb = form.bBox ?: return null
                val r = Reader(PDPage(pageDict))
                r.run(form)
                if (r.failed || r.out.isEmpty()) return null
                // 모양 좌표(/Matrix까지 반영) → /Rect → display
                val fm = form.matrix
                val xs = FloatArray(4); val ys = FloatArray(4)
                val corners = arrayOf(floatArrayOf(bb.lowerLeftX, bb.lowerLeftY), floatArrayOf(bb.upperRightX, bb.lowerLeftY),
                    floatArrayOf(bb.lowerLeftX, bb.upperRightY), floatArrayOf(bb.upperRightX, bb.upperRightY))
                for (k in 0 until 4) {
                    val p = fm.transformPoint(corners[k][0], corners[k][1])
                    xs[k] = p.x; ys[k] = p.y
                }
                val minX = xs.min(); val maxX = xs.max(); val minY = ys.min(); val maxY = ys.max()
                if (maxX - minX < 1e-4f || maxY - minY < 1e-4f) return null
                val rx0 = min(rect[0], rect[2]); val ry0 = min(rect[1], rect[3])
                val sx = abs(rect[2] - rect[0]) / (maxX - minX)
                val sy = abs(rect[3] - rect[1]) / (maxY - minY)
                fun toDisp(x: Float, y: Float): FloatArray {
                    val ux = rx0 + (x - minX) * sx
                    val uy = ry0 + (y - minY) * sy
                    val o = FloatArray(2)
                    g.toDisp(ux, uy, o)
                    return o
                }
                // 세 점으로 한 번에 옮기는 행렬
                val src = floatArrayOf(minX, minY, maxX, minY, minX, maxY)
                val d0 = toDisp(minX, minY); val d1 = toDisp(maxX, minY); val d2 = toDisp(minX, maxY)
                val dst = floatArrayOf(d0[0], d0[1], d1[0], d1[1], d2[0], d2[1])
                val m = Matrix()
                if (!m.setPolyToPoly(src, 0, dst, 0, 3)) return null
                val vals = FloatArray(9); m.getValues(vals)
                val lin = sqrt(abs(vals[0] * vals[4] - vals[1] * vals[3]))
                val items = r.out.map { raw ->
                    raw.path.transform(m)
                    Item(raw.path, raw.color, if (raw.stroke > 0f) max(0.05f, raw.stroke * lin) else 0f)
                }
                val o = FloatArray(r.origins.size)
                var i = 0
                while (i + 1 < o.size) {
                    val d = toDisp(r.origins[i], r.origins[i + 1]); o[i] = d[0]; o[i + 1] = d[1]; i += 2
                }
                ApShapes(items, o)
            } catch (_: Throwable) {
                null
            }
        }
    }

    private class Raw(val path: Path, val color: Int, val stroke: Float)

    /** PdfBox가 모양 스트림을 해석하며 부르는 그리기 명령을 모아요(좌표는 모양 공간). */
    private class Reader(page: PDPage) : PDFGraphicsStreamEngine(page) {
        val out = ArrayList<Raw>()
        val origins = ArrayList<Float>()
        var failed = false
        private val page0 = page
        private var cur = Path()
        private var cx = 0f
        private var cy = 0f
        private var inGlyph = false

        fun run(form: PDAppearanceStream) = processChildStream(form, page0)

        private fun color(fill: Boolean): Int {
            val gs = graphicsState
            val c = try { (if (fill) gs.nonStrokingColor else gs.strokingColor).toRGB() } catch (_: Throwable) { 0 }
            val a = if (fill) gs.nonStrokeAlphaConstant else gs.alphaConstant
            return Color.argb((a.coerceIn(0.0, 1.0) * 255).toInt(), Color.red(c), Color.green(c), Color.blue(c))
        }

        private fun lineW(): Float {
            val ctm = graphicsState.currentTransformationMatrix
            val s = sqrt(abs(ctm.scaleX * ctm.scaleY - ctm.shearX * ctm.shearY))
            return max(0.01f, graphicsState.lineWidth * (if (s > 0f) s else 1f))
        }

        override fun appendRectangle(p0: PointF, p1: PointF, p2: PointF, p3: PointF) {
            cur.moveTo(p0.x, p0.y); cur.lineTo(p1.x, p1.y); cur.lineTo(p2.x, p2.y); cur.lineTo(p3.x, p3.y); cur.close()
            cx = p0.x; cy = p0.y
        }

        override fun drawImage(pdImage: PDImage) { failed = true }
        override fun clip(windingRule: Path.FillType) { }
        override fun moveTo(x: Float, y: Float) { cur.moveTo(x, y); cx = x; cy = y }
        override fun lineTo(x: Float, y: Float) { cur.lineTo(x, y); cx = x; cy = y }
        override fun curveTo(x1: Float, y1: Float, x2: Float, y2: Float, x3: Float, y3: Float) {
            cur.cubicTo(x1, y1, x2, y2, x3, y3); cx = x3; cy = y3
        }
        override fun getCurrentPoint(): PointF = PointF(cx, cy)
        override fun closePath() { cur.close() }
        override fun endPath() { cur = Path() }
        override fun strokePath() {
            out.add(Raw(cur, color(false), lineW())); cur = Path()
        }
        override fun fillPath(windingRule: Path.FillType) {
            cur.fillType = windingRule
            out.add(Raw(cur, color(true), 0f)); cur = Path()
        }
        override fun fillAndStrokePath(windingRule: Path.FillType) {
            cur.fillType = windingRule
            out.add(Raw(Path(cur), color(true), 0f))
            out.add(Raw(cur, color(false), lineW())); cur = Path()
        }
        override fun shadingFill(shadingName: COSName) { failed = true }

        private fun origin(m: com.tom_roush.pdfbox.util.Matrix) {
            origins.add(m.translateX); origins.add(m.translateY)
        }

        @Deprecated("PdfBox 2.0 호환")
        override fun showGlyph(textRenderingMatrix: com.tom_roush.pdfbox.util.Matrix, font: PDFont, code: Int, unicode: String?, displacement: Vector) {
            // 4인자 판이 이 판을 다시 부르므로 글자 하나에 자리를 한 번만 적어요
            if (!inGlyph) origin(textRenderingMatrix)
            super.showGlyph(textRenderingMatrix, font, code, unicode, displacement)
        }

        override fun showGlyph(textRenderingMatrix: com.tom_roush.pdfbox.util.Matrix, font: PDFont, code: Int, displacement: Vector) {
            origin(textRenderingMatrix)
            inGlyph = true
            try { super.showGlyph(textRenderingMatrix, font, code, displacement) } finally { inGlyph = false }
        }

        /** Type3 말고 보통 글꼴: 글자 윤곽을 얻어 칠해요 */
        override fun showFontGlyph(textRenderingMatrix: com.tom_roush.pdfbox.util.Matrix, font: PDFont, code: Int, displacement: Vector) {
            val mode = graphicsState.textState.renderingMode
            if (mode == RenderingMode.NEITHER || mode == RenderingMode.NEITHER_CLIP) return
            val raw: Path? = try {
                when (font) {
                    is PDVectorFont -> font.getPath(code)
                    is PDSimpleFont -> font.getPath(font.getEncoding().getName(code))
                    else -> null
                }
            } catch (_: Throwable) { null }
            if (raw == null) { failed = true; return }
            // 트루타입 윤곽은 글꼴 단위(unitsPerEm)라서 1000 단위로 맞춘 뒤 글꼴 행렬을 곱해요
            val upm: Float = try {
                when (font) {
                    is PDTrueTypeFont -> font.trueTypeFont.unitsPerEm.toFloat()
                    is PDType0Font -> {
                        val d = font.descendantFont
                        if (d is com.tom_roush.pdfbox.pdmodel.font.PDCIDFontType2) d.trueTypeFont.unitsPerEm.toFloat() else 1000f
                    }
                    else -> 1000f
                }
            } catch (_: Throwable) { 1000f }
            val fm = font.fontMatrix
            val m = Matrix()
            val k = 1000f / upm
            // 글자 공간 → 모양 공간: textRenderingMatrix × fontMatrix × (1000/upm)
            val full = com.tom_roush.pdfbox.util.Matrix(fm.scaleX * k, fm.shearY * k, fm.shearX * k, fm.scaleY * k, fm.translateX, fm.translateY)
            val t = full.multiply(textRenderingMatrix)
            m.setValues(floatArrayOf(t.scaleX, t.shearX, t.translateX, t.shearY, t.scaleY, t.translateY, 0f, 0f, 1f))
            val p = Path(raw)
            p.transform(m)
            val fill = mode == RenderingMode.FILL || mode == RenderingMode.FILL_STROKE || mode == RenderingMode.FILL_CLIP || mode == RenderingMode.FILL_STROKE_CLIP
            if (fill) out.add(Raw(p, color(true), 0f))
            else out.add(Raw(p, color(false), lineW()))
        }
    }
}
