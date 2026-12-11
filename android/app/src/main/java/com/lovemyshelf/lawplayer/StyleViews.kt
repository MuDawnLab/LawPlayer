package com.lovemyshelf.lawplayer

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import kotlin.math.max
import kotlin.math.min

/** 글상자 꾸미기 미리보기: 흰 쪽 위에 견본 글상자를 그려요(정렬이 보이게 상자는 칸을 가득 채워요) */
class BoxPreview(ctx: Context) : View(ctx) {
    var style: BoxStyle = BoxStyle()
        set(v) { field = v; invalidate() }
    var sample = "가나다 Abc 123\n미리보기"
    private val a = Annot(-1, 0, Kind.FREETEXT)
    private val page = Paint().apply { color = Color.WHITE }
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = Color.rgb(220, 222, 230) }

    override fun onDraw(c: Canvas) {
        val d = resources.displayMetrics.density
        val w = width.toFloat(); val h = height.toFloat()
        c.drawRect(0f, 0f, w, h, page)
        edge.strokeWidth = max(1f, d)
        c.drawRect(0.5f, 0.5f, w - 0.5f, h - 0.5f, edge)
        val m = 10f * d
        val k = 1.5f * d
        style.applyTo(a, 1f)
        a.text = sample
        a.autoW = false
        a.clearApLayout()
        val wPt = (w - 2 * m) / k
        val hPt = (h - 2 * m) / k
        a.rect.set(0f, 0f, wPt, 0f)
        a.rect.set(TextLayout.fit(a, wPt, hPt))
        c.save()
        c.clipRect(1f, 1f, w - 1f, h - 1f)
        c.translate(m, m)
        c.scale(k, k)
        AnnotPainter.drawFreeText(c, a)
        c.restore()
    }
}

/** 저장한 꾸미기 단추: 바탕색 네모 안에 글자 색 '가'(테두리가 있으면 그 색 테두리) */
class StyleChip(ctx: Context) : View(ctx) {
    var style: BoxStyle = BoxStyle()
        set(v) { field = v; invalidate() }
    var picked = false
        set(v) { field = v; invalidate() }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val pick = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val r = RectF()

    override fun onDraw(c: Canvas) {
        val d = resources.displayMetrics.density
        val s = min(width, height) * 0.62f
        val cx = width / 2f; val cy = height / 2f
        if (picked) {
            r.set(cx - s * 0.78f, cy - s * 0.78f, cx + s * 0.78f, cy + s * 0.78f)
            c.drawRoundRect(r, 8f * d, 8f * d, pick)
        }
        r.set(cx - s / 2f, cy - s / 2f, cx + s / 2f, cy + s / 2f)
        fill.color = style.fill ?: Color.WHITE
        c.drawRoundRect(r, 3f * d, 3f * d, fill)
        if (style.border != null) { line.color = style.border!!; line.strokeWidth = 1.6f * d }
        else { line.color = Color.rgb(196, 199, 208); line.strokeWidth = max(1f, 0.8f * d) }
        c.drawRoundRect(r, 3f * d, 3f * d, line)
        text.color = style.color
        text.typeface = TextFonts.typeface(style.font, style.weight)
        text.textSize = s * 0.66f
        val fm = text.fontMetrics
        c.drawText("가", cx, cy - (fm.ascent + fm.descent) / 2f, text)
    }
}

/** 메모 모양 단추(또는 미리보기): 칸 가운데에 그 모양을 그려요 */
class NoteShapeView(ctx: Context) : View(ctx) {
    var shape = NoteShape.COMMENT
        set(v) { field = v; invalidate() }
    var color = Color.rgb(255, 213, 79)
        set(v) { field = v; invalidate() }
    var opacity = 1f
        set(v) { field = v; invalidate() }
    /** 그릴 크기(dp). 0이면 칸에 맞춰요 */
    var iconDp = 0f
        set(v) { field = v; invalidate() }
    var picked = false
        set(v) { field = v; invalidate() }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = SelRing.BLUE }
    private val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(26, 30, 79, 216) }
    private val r = RectF()

    override fun onDraw(c: Canvas) {
        val d = resources.displayMetrics.density
        val box = min(width, height).toFloat()
        val size = if (iconDp > 0f) min(iconDp * d, box - 8f * d) else box * 0.6f
        val x = (width - size) / 2f; val y = (height - size) / 2f
        if (picked) {
            r.set(2f * d, 2f * d, width - 2f * d, height - 2f * d)
            c.drawRoundRect(r, 8f * d, 8f * d, bg)
            ring.strokeWidth = 2f * d
            c.drawRoundRect(r, 8f * d, 8f * d, ring)
        }
        NoteIcon.draw(c, x, y, size, color, shape, opacity)
    }
}
