package com.lovemyshelf.noteplayer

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

    fun drawFreeText(c: Canvas, a: Annot) {
        val fs = a.fontSize
        text.textSize = fs
        // 상자 바탕색(/C)이 있으면 먼저 칠해요. 그 위에 글을 그려서 글이 가려지지 않게요.
        if (a.hasFill) {
            fill.blendMode = null
            fill.color = alphaColor(a.fill, a.opacity)
            c.drawRect(a.rect, fill)
        }
        text.color = alphaColor(a.color, a.opacity)
        // 남이 넣은 글상자는 그 주석이 가진 모양에서 읽은 자리에 그려요(우리 여백을 쓰면 밀려 보여요).
        val own = a.textBaseX.isNaN() || a.textBaseY.isNaN()
        val x = if (own) a.rect.left + TextLayout.pad(fs) else a.textBaseX
        var y = if (own) a.rect.top + TextLayout.pad(fs) + TextLayout.ascent(fs) else a.textBaseY
        val lh = if (!own && a.textStep > 0f) a.textStep else TextLayout.lineHeight(fs)
        val lines = if (own) a.text.split('\n') else TextLayout.wrap(a.text, fs, a.rect.right - x)
        for (ln in lines) {
            if (ln.isNotEmpty()) c.drawText(ln, x, y, text)
            y += lh
        }
    }

    // ───── 메모 아이콘(화면 크기) ─────
    private val noteFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val noteLine = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = Color.rgb(90, 70, 20); strokeJoin = Paint.Join.ROUND; strokeCap = Paint.Cap.ROUND
    }
    private val notePath = Path()

    /** 말풍선 표시. (x, y)는 왼쪽 위, size는 화면 px */
    fun drawNoteIcon(c: Canvas, x: Float, y: Float, size: Float, color: Int, selected: Boolean) {
        notePath.reset()
        val w = size; val h = size * 0.78f
        val r = size * 0.16f
        notePath.addRoundRect(x, y, x + w, y + h, r, r, Path.Direction.CW)
        notePath.moveTo(x + w * 0.22f, y + h - 1f)
        notePath.lineTo(x + w * 0.18f, y + size)
        notePath.lineTo(x + w * 0.48f, y + h - 1f)
        notePath.close()
        noteFill.color = color or 0xFF000000.toInt()
        c.drawPath(notePath, noteFill)
        noteLine.strokeWidth = if (selected) size * 0.1f else size * 0.06f
        noteLine.color = if (selected) Color.rgb(30, 79, 216) else Color.rgb(90, 70, 20)
        c.drawPath(notePath, noteLine)
        noteLine.strokeWidth = size * 0.06f
        noteLine.color = Color.rgb(90, 70, 20)
        for (i in 1..3) {
            val ly = y + h * i / 4.2f
            c.drawLine(x + w * 0.2f, ly, x + w * (if (i == 3) 0.6f else 0.8f), ly, noteLine)
        }
    }
}
