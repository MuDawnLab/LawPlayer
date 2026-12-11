package com.lovemyshelf.lawplayer

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * 메모 아이콘 모양. 한 변이 1인 칸에 그린 뒤 크기만큼 늘려 써요.
 * [bg]는 메모 색으로 칠하는 바탕, [line]은 진한 선, [ink]는 진하게 칠하는 기호(물음표·문단 기호).
 * 화면과 PDF 모양(/AP)이 같은 모양을 써요.
 */
object NoteIcon {
    class Shape(val bg: Path, val line: Path, val ink: Path, val lineW: Float)

    val LINE_COLOR: Int = Color.rgb(90, 70, 20)

    private val cache = HashMap<NoteShape, Shape>()

    private fun rr(p: Path, l: Float, t: Float, r: Float, b: Float, rad: Float) =
        p.addRoundRect(RectF(l, t, r, b), rad, rad, Path.Direction.CW)

    private fun glyph(ch: String, cx: Float, base: Float, size: Float): Path {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.DEFAULT_BOLD; textSize = size; textAlign = Paint.Align.CENTER }
        val p = Path()
        paint.getTextPath(ch, 0, ch.length, cx, base, p)
        return p
    }

    @Synchronized
    fun shape(s: NoteShape): Shape = cache.getOrPut(s) { build(s) }

    private fun build(s: NoteShape): Shape {
        val bg = Path(); val line = Path(); var ink = Path()
        var lw = 0.07f
        when (s) {
            NoteShape.COMMENT -> {
                val h = 0.78f
                rr(bg, 0f, 0f, 1f, h, 0.16f)
                bg.moveTo(0.22f, h - 0.01f); bg.lineTo(0.18f, 1f); bg.lineTo(0.48f, h - 0.01f); bg.close()
                line.addPath(bg)
                for (i in 1..3) { val y = h * i / 4.2f; line.moveTo(0.2f, y); line.lineTo(if (i == 3) 0.6f else 0.8f, y) }
                lw = 0.06f
            }
            NoteShape.HELP -> {
                bg.addCircle(0.5f, 0.5f, 0.48f, Path.Direction.CW)
                line.addCircle(0.5f, 0.5f, 0.48f, Path.Direction.CW)
                ink = glyph("?", 0.5f, 0.76f, 0.72f)
            }
            NoteShape.CARET, NoteShape.INSERT -> {
                rr(bg, 0.02f, 0.02f, 0.98f, 0.98f, 0.16f)
                line.addPath(bg)
                line.moveTo(0.22f, 0.74f); line.lineTo(0.5f, 0.26f); line.lineTo(0.78f, 0.74f)
                if (s == NoteShape.INSERT) { line.moveTo(0.18f, 0.84f); line.lineTo(0.82f, 0.84f) }
                lw = 0.09f
            }
            NoteShape.STAR -> {
                for (i in 0 until 10) {
                    val ang = -PI / 2 + i * PI / 5
                    val r = if (i % 2 == 0) 0.5f else 0.21f
                    val x = 0.5f + (r * cos(ang)).toFloat(); val y = 0.54f + (r * sin(ang)).toFloat()
                    if (i == 0) bg.moveTo(x, y) else bg.lineTo(x, y)
                }
                bg.close()
                line.addPath(bg)
                lw = 0.06f
            }
            NoteShape.BULB -> {
                bg.addCircle(0.5f, 0.4f, 0.34f, Path.Direction.CW)
                rr(bg, 0.32f, 0.62f, 0.68f, 0.86f, 0.06f)
                line.addPath(bg)
                line.moveTo(0.34f, 0.74f); line.lineTo(0.66f, 0.74f)
                line.moveTo(0.42f, 0.95f); line.lineTo(0.58f, 0.95f)
                line.moveTo(0.42f, 0.5f); line.lineTo(0.5f, 0.32f); line.lineTo(0.58f, 0.5f)
                lw = 0.06f
            }
            NoteShape.NEW_PARAGRAPH, NoteShape.PARAGRAPH -> {
                if (s == NoteShape.PARAGRAPH) bg.addCircle(0.5f, 0.5f, 0.48f, Path.Direction.CW)
                else rr(bg, 0.02f, 0.02f, 0.98f, 0.98f, 0.16f)
                line.addPath(bg)
                ink = glyph("¶", 0.5f, 0.78f, 0.74f)
            }
            NoteShape.CROSS -> {
                rr(bg, 0.02f, 0.02f, 0.98f, 0.98f, 0.16f)
                line.addPath(bg)
                line.moveTo(0.27f, 0.27f); line.lineTo(0.73f, 0.73f)
                line.moveTo(0.73f, 0.27f); line.lineTo(0.27f, 0.73f)
                lw = 0.1f
            }
            NoteShape.CHECK -> {
                rr(bg, 0.02f, 0.02f, 0.98f, 0.98f, 0.16f)
                line.addPath(bg)
                line.moveTo(0.22f, 0.52f); line.lineTo(0.42f, 0.72f); line.lineTo(0.8f, 0.28f)
                lw = 0.1f
            }
            NoteShape.PIN -> {
                bg.moveTo(0.5f, 0.98f)
                bg.cubicTo(0.3f, 0.7f, 0.14f, 0.55f, 0.14f, 0.38f)
                bg.cubicTo(0.14f, 0.15f, 0.31f, 0.02f, 0.5f, 0.02f)
                bg.cubicTo(0.69f, 0.02f, 0.86f, 0.15f, 0.86f, 0.38f)
                bg.cubicTo(0.86f, 0.55f, 0.7f, 0.7f, 0.5f, 0.98f)
                bg.close()
                line.addPath(bg)
                line.addCircle(0.5f, 0.37f, 0.13f, Path.Direction.CW)
                lw = 0.06f
            }
            NoteShape.THUMB -> {
                // 엄지를 세운 주먹: 손바닥 네모 + 위로 선 엄지 + 소매
                rr(bg, 0.36f, 0.42f, 0.9f, 0.92f, 0.1f)
                bg.moveTo(0.4f, 0.46f); bg.lineTo(0.5f, 0.12f)
                bg.cubicTo(0.56f, 0.04f, 0.68f, 0.08f, 0.66f, 0.2f)
                bg.lineTo(0.62f, 0.44f); bg.close()
                rr(bg, 0.1f, 0.44f, 0.3f, 0.92f, 0.04f)
                line.addPath(bg)
                for (i in 0..2) { val y = 0.56f + i * 0.12f; line.moveTo(0.62f, y); line.lineTo(0.88f, y) }
                lw = 0.06f
            }
            NoteShape.NOTE -> {
                bg.moveTo(0.14f, 0.02f); bg.lineTo(0.66f, 0.02f); bg.lineTo(0.86f, 0.22f); bg.lineTo(0.86f, 0.98f)
                bg.lineTo(0.14f, 0.98f); bg.close()
                line.addPath(bg)
                line.moveTo(0.66f, 0.02f); line.lineTo(0.66f, 0.22f); line.lineTo(0.86f, 0.22f)
                for (i in 0..2) { val y = 0.44f + i * 0.16f; line.moveTo(0.26f, y); line.lineTo(0.74f, y) }
                lw = 0.06f
            }
            NoteShape.KEY -> {
                bg.addCircle(0.3f, 0.36f, 0.24f, Path.Direction.CW)
                bg.moveTo(0.44f, 0.52f); bg.lineTo(0.9f, 0.9f); bg.lineTo(0.84f, 0.98f); bg.lineTo(0.38f, 0.6f); bg.close()
                line.addPath(bg)
                line.addCircle(0.27f, 0.33f, 0.08f, Path.Direction.CW)
                line.moveTo(0.72f, 0.75f); line.lineTo(0.64f, 0.85f)
                line.moveTo(0.82f, 0.83f); line.lineTo(0.74f, 0.93f)
                lw = 0.06f
            }
        }
        return Shape(bg, line, ink, lw)
    }

    private val fillP = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val lineP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeJoin = Paint.Join.ROUND; strokeCap = Paint.Cap.ROUND
    }
    private val m = android.graphics.Matrix()
    private val tmp = Path()

    /** (x, y) 왼쪽 위에 한 변 size로 그려요 */
    fun draw(c: Canvas, x: Float, y: Float, size: Float, color: Int, shape: NoteShape, opacity: Float = 1f) {
        val sh = shape(shape)
        m.setScale(size, size); m.postTranslate(x, y)
        val a = (255 * opacity.coerceIn(0f, 1f)).toInt()
        fillP.color = Color.argb(a, Color.red(color), Color.green(color), Color.blue(color))
        sh.bg.transform(m, tmp); c.drawPath(tmp, fillP)
        lineP.color = Color.argb(a, Color.red(LINE_COLOR), Color.green(LINE_COLOR), Color.blue(LINE_COLOR))
        lineP.strokeWidth = sh.lineW * size
        sh.line.transform(m, tmp); c.drawPath(tmp, lineP)
        if (!sh.ink.isEmpty) {
            fillP.color = lineP.color
            sh.ink.transform(m, tmp); c.drawPath(tmp, fillP)
        }
    }
}
