package com.lovemyshelf.lawplayer

import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import kotlin.math.max

/** 주석을 쪽 좌표(display pt)로 그려요. 쪽 그림 위에 바로 그려서 형광펜의 '곱하기'가 맞게 보여요. */
object AnnotPainter {
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bmpPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val placeholder = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = Color.rgb(150, 150, 150); strokeWidth = 1f
    }
    private val tmpRect = RectF()

    private fun alphaColor(c: Int, opacity: Float): Int {
        val a = (Color.alpha(c) * opacity.coerceIn(0f, 1f)).toInt()
        return Color.argb(a, Color.red(c), Color.green(c), Color.blue(c))
    }

    fun draw(c: Canvas, a: Annot, needBitmap: (Annot) -> Unit) {
        when (a.kind) {
            Kind.INK, Kind.LINE, Kind.POLYLINE -> {
                if (a.kind == Kind.INK && a.inkGenBuilt != CalcCfg.inkGen) a.rebuild()
                val p = a.path ?: return
                stroke.color = alphaColor(a.color, a.opacity)
                stroke.strokeWidth = max(0.05f, a.width)
                stroke.blendMode = if (a.multiply) BlendMode.MULTIPLY else null
                c.drawPath(p, stroke)
                stroke.blendMode = null
            }
            Kind.POLYGON -> {
                val p = a.path ?: return
                if (a.hasFill) {
                    fill.color = alphaColor(a.fill, a.opacity)
                    c.drawPath(p, fill)
                }
                stroke.color = alphaColor(a.color, a.opacity)
                stroke.strokeWidth = max(0.05f, a.width)
                c.drawPath(p, stroke)
            }
            Kind.HIGHLIGHT, Kind.UNDERLINE, Kind.STRIKEOUT, Kind.SQUIGGLY -> {
                // 형광펜 모서리 설정을 바꾸면 이미 그어 둔 띠도 새 모양으로(그 띠를 처음 그릴 때 한 번 다시 만들어요)
                if (a.kind == Kind.HIGHLIGHT && a.roundBuilt != AppSet.hlRoundNow) a.rebuild()
                val p = a.path ?: return
                fill.color = alphaColor(a.color, a.opacity)
                fill.blendMode = if (a.multiply) BlendMode.MULTIPLY else null
                c.drawPath(p, fill)
                fill.blendMode = null
            }
            Kind.SQUARE, Kind.CIRCLE -> {
                val hw = a.width / 2f
                tmpRect.set(a.rect.left + hw, a.rect.top + hw, a.rect.right - hw, a.rect.bottom - hw)
                if (a.hasFill) {
                    fill.color = alphaColor(a.fill, a.opacity)
                    if (a.kind == Kind.SQUARE) c.drawRect(tmpRect, fill) else c.drawOval(tmpRect, fill)
                }
                if (a.width > 0f) {
                    stroke.color = alphaColor(a.color, a.opacity)
                    stroke.strokeWidth = a.width
                    if (a.kind == Kind.SQUARE) c.drawRect(tmpRect, stroke) else c.drawOval(tmpRect, stroke)
                }
            }
            Kind.FREETEXT -> drawFreeText(c, a)
            Kind.STAMP -> {
                val b = a.bitmap
                if (b != null) {
                    c.drawBitmap(b, null, a.rect, bmpPaint)
                } else {
                    needBitmap(a)
                    placeholder.strokeWidth = max(0.5f, a.rect.width() / 200f)
                    c.drawRect(a.rect, placeholder)
                }
            }
            Kind.NOTE -> { /* 메모 표시는 화면 크기로 따로 그려요 */ }
        }
    }

    private val border = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeJoin = Paint.Join.MITER }

    fun drawFreeText(c: Canvas, a: Annot) {
        // 다른 앱이 그려 둔 모양이 있으면 그대로(글자 자리·띄어쓰기·바탕이 그 앱과 같게)
        a.apShapes?.let { it.draw(c, a.opacity); return }
        val fs = a.fontSize
        // 상자 바탕색(/C)이 있으면 먼저 칠해요. 그 위에 글을 그려서 글이 가려지지 않게요.
        if (a.hasFill) {
            fill.blendMode = null
            fill.color = alphaColor(a.fill, a.opacity)
            c.drawRect(a.rect, fill)
        }
        if (a.width > 0f) {
            val hw = a.width / 2f
            border.strokeWidth = a.width
            border.color = alphaColor(a.borderColor, a.opacity)
            tmpRect.set(a.rect.left + hw, a.rect.top + hw, a.rect.right - hw, a.rect.bottom - hw)
            c.drawRect(tmpRect, border)
        }
        text.color = alphaColor(a.color, a.opacity)
        text.textSize = fs
        // 남이 넣은 글상자인데 모양을 옮기지 못했으면 그 모양에서 읽은 자리에 그려요(예전 방식)
        if (!a.textBaseX.isNaN() && !a.textBaseY.isNaN()) {
            text.typeface = android.graphics.Typeface.DEFAULT
            val x = a.textBaseX
            var y = a.textBaseY
            val lh = if (a.textStep > 0f) a.textStep else TextLayout.lineHeight(fs)
            for (ln in TextLayout.wrap(a.text, fs, a.rect.right - x)) {
                if (ln.isNotEmpty()) c.drawText(ln, x, y, text)
                y += lh
            }
            return
        }
        text.typeface = TextFonts.typeface(a.font, a.weight)
        for (pl in TextLayout.place(a)) if (pl.text.isNotEmpty()) c.drawText(pl.text, pl.x, pl.y, text)
    }

    // ───── 메모 아이콘(화면 크기) ─────
    /** 메모 표시. (x, y)는 왼쪽 위, size는 화면 px. 모양은 메모의 /Name을 따라요 */
    fun drawNoteIcon(c: Canvas, x: Float, y: Float, size: Float, a: Annot) =
        NoteIcon.draw(c, x, y, size, a.color, NoteShape.of(a.noteName), a.opacity)
}
