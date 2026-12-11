package com.lovemyshelf.lawplayer

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.View

/** 도구 줄의 작은 단추. 그림은 24칸 격자에 선으로 그려요. */
@SuppressLint("ViewConstructor")
class IconButton(context: Context, val icon: Icon) : View(context) {

    enum class Icon { HAND, PEN, HIGHLIGHTER, UNDERLINE, ERASER, SELECT, TEXT, NOTE, IMAGE, UNDO, REDO, PLUS, MORE, SEARCH }

    var picked = false
        set(v) { field = v; invalidate() }
    /** 펜·형광펜 아래에 보이는 지금 색(0이면 안 보임) */
    var barColor = 0
        set(v) { field = v; invalidate() }
    /** 한 번 더 누르면 설정이 열리는 도구(고른 상태일 때 구석에 작은 삼각형) */
    var hasMenu = false
    /** 고르기 단추: 범위 모양이 네모면 true(점선 네모), 자유형이면 false(점선 올가미) */
    var rangeRect = true
        set(v) { field = v; invalidate() }
    /** 형광펜·밑줄 단추: 그림 뒤에 칠하는 지금 색(0이면 없음) */
    var swatch = 0
        set(v) { field = v; invalidate() }
    /** 오른쪽 위 작은 글자(연한 색일 때 "연") */
    var badge = ""
        set(v) { field = v; invalidate() }

    private val dp = resources.displayMetrics.density
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND; color = Color.rgb(40, 40, 46)
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(219, 229, 252) }
    private val dash = DashPathEffect(floatArrayOf(2.2f, 1.8f), 0f)
    private val path = Path()
    private val r = RectF()
    private val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; color = Color.rgb(40, 40, 46) }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = Color.rgb(30, 79, 216) }

    init {
        isClickable = true
        isFocusable = true
    }

    override fun setEnabled(enabled: Boolean) {
        super.setEnabled(enabled)
        alpha = if (enabled) 1f else 0.3f
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        if (picked) {
            r.set(2 * dp, 3 * dp, w - 2 * dp, h - 3 * dp)
            c.drawRoundRect(r, 6 * dp, 6 * dp, bg)
        }
        if (swatch != 0) {
            val sz = minOf(w, h) * 0.74f
            r.set((w - sz) / 2f, (h - sz) / 2f, (w + sz) / 2f, (h + sz) / 2f)
            fill.color = swatch or 0xFF000000.toInt()
            c.drawRoundRect(r, 7 * dp, 7 * dp, fill)
            if (picked) {
                ring.strokeWidth = 2 * dp
                c.drawRoundRect(r, 7 * dp, 7 * dp, ring)
            }
        }
        val size = minOf(w, h) * 0.62f
        val k = size / 24f
        c.save()
        c.translate((w - size) / 2f, (h - size) / 2f - (if (barColor != 0) 2 * dp else 0f))
        c.scale(k, k)
        line.strokeWidth = 1.8f
        line.pathEffect = null
        path.reset()
        when (icon) {
            Icon.HAND -> {
                // 편 손: 둘레(검지 → 중지 → 약지 → 새끼 → 손바닥 아래 → 엄지)와 손가락 사이 줄
                line.strokeWidth = 1.6f
                path.moveTo(7f, 13.5f); path.lineTo(7f, 6.5f)
                path.arcTo(RectF(7f, 5f, 10f, 8f), 180f, 180f)
                path.lineTo(10f, 4.5f)
                path.arcTo(RectF(10f, 3f, 13f, 6f), 180f, 180f)
                path.lineTo(13f, 5.5f)
                path.arcTo(RectF(13f, 4f, 16f, 7f), 180f, 180f)
                path.lineTo(16f, 8.5f)
                path.arcTo(RectF(16f, 7f, 19f, 10f), 180f, 180f)
                path.lineTo(19f, 14.5f)
                path.cubicTo(19f, 18.5f, 16.5f, 21f, 13f, 21f)
                path.lineTo(11.5f, 21f)
                path.cubicTo(9.6f, 21f, 8.4f, 20.3f, 7.3f, 19.1f)
                path.lineTo(3.8f, 15.6f)
                path.arcTo(RectF(3.35f, 13.05f, 6.35f, 16.05f), 135f, 180f)
                path.lineTo(7f, 14.6f)
                path.close()
                c.drawPath(path, line)
                c.drawLine(10f, 6.5f, 10f, 11.5f, line)
                c.drawLine(13f, 5.5f, 13f, 11f, line)
                c.drawLine(16f, 8.5f, 16f, 11.5f, line)
            }
            Icon.PEN -> {
                path.moveTo(4f, 20f); path.lineTo(5f, 15.5f); path.lineTo(16f, 4.5f); path.lineTo(19.5f, 8f)
                path.lineTo(8.5f, 19f); path.close()
                c.drawPath(path, line)
                c.drawLine(13.5f, 7f, 17f, 10.5f, line)
            }
            Icon.HIGHLIGHTER -> {
                path.moveTo(6f, 15f); path.lineTo(14.5f, 6.5f); path.lineTo(19f, 11f); path.lineTo(10.5f, 19.5f); path.close()
                c.drawPath(path, line)
                path.reset()
                path.moveTo(6f, 15f); path.lineTo(4f, 20f); path.lineTo(9f, 20f); path.lineTo(10.5f, 19.5f)
                c.drawPath(path, line)
            }
            Icon.UNDERLINE -> {
                txt.textSize = 15f
                txt.typeface = android.graphics.Typeface.DEFAULT_BOLD
                c.drawText("가", 12f, 16f, txt)
                line.strokeWidth = 2.2f
                c.drawLine(4.5f, 20.5f, 19.5f, 20.5f, line)
            }
            Icon.ERASER -> {
                path.moveTo(9f, 20f); path.lineTo(4.5f, 15.5f); path.lineTo(14.5f, 5.5f); path.lineTo(20f, 11f)
                path.lineTo(11f, 20f); path.close()
                c.drawPath(path, line)
                c.drawLine(9f, 11f, 14.5f, 16.5f, line)
                c.drawLine(9f, 20f, 20f, 20f, line)
            }
            Icon.SELECT -> {
                line.pathEffect = dash
                if (rangeRect) {
                    c.drawRoundRect(RectF(3.5f, 5f, 20.5f, 19f), 1.5f, 1.5f, line)
                    line.pathEffect = null
                } else {
                    c.drawOval(RectF(3f, 4f, 21f, 16f), line)
                    line.pathEffect = null
                    path.moveTo(9f, 15.5f); path.cubicTo(7f, 17f, 7.5f, 19.5f, 10f, 20.5f)
                    c.drawPath(path, line)
                }
            }
            Icon.TEXT -> {
                line.strokeWidth = 2.2f
                c.drawLine(5f, 5f, 19f, 5f, line)
                c.drawLine(12f, 5f, 12f, 20f, line)
                c.drawLine(9f, 20f, 15f, 20f, line)
            }
            Icon.NOTE -> {
                path.addRoundRect(RectF(3.5f, 4f, 20.5f, 16.5f), 3f, 3f, Path.Direction.CW)
                path.moveTo(7.5f, 16.5f); path.lineTo(6.5f, 21f); path.lineTo(12f, 16.5f)
                c.drawPath(path, line)
                c.drawLine(7f, 8.5f, 17f, 8.5f, line)
                c.drawLine(7f, 12f, 14f, 12f, line)
            }
            Icon.IMAGE -> {
                c.drawRoundRect(RectF(3f, 5f, 21f, 19f), 2f, 2f, line)
                path.moveTo(3.5f, 17f); path.lineTo(9f, 11f); path.lineTo(13f, 15f); path.lineTo(15.5f, 12.5f); path.lineTo(20.5f, 17.5f)
                c.drawPath(path, line)
                fill.color = line.color
                c.drawCircle(15.5f, 8.8f, 1.6f, fill)
            }
            Icon.UNDO, Icon.REDO -> {
                if (icon == Icon.REDO) { c.translate(24f, 0f); c.scale(-1f, 1f) }
                path.moveTo(9f, 5f); path.lineTo(4.5f, 9.5f); path.lineTo(9f, 14f)
                c.drawPath(path, line)
                path.reset()
                path.moveTo(5f, 9.5f); path.lineTo(14f, 9.5f); path.cubicTo(18f, 9.5f, 20f, 12f, 20f, 14.5f)
                path.cubicTo(20f, 17.5f, 18f, 19.5f, 14f, 19.5f); path.lineTo(10f, 19.5f)
                c.drawPath(path, line)
            }
            Icon.PLUS -> {
                line.strokeWidth = 2.2f
                c.drawLine(12f, 5f, 12f, 19f, line)
                c.drawLine(5f, 12f, 19f, 12f, line)
            }
            Icon.MORE -> {
                fill.color = line.color
                c.drawCircle(12f, 6f, 1.7f, fill); c.drawCircle(12f, 12f, 1.7f, fill); c.drawCircle(12f, 18f, 1.7f, fill)
            }
            Icon.SEARCH -> {
                line.strokeWidth = 2f
                c.drawCircle(10.5f, 10.5f, 5.5f, line)
                line.strokeWidth = 2.4f
                c.drawLine(14.6f, 14.6f, 19.5f, 19.5f, line)
            }
        }
        c.restore()
        if (picked && hasMenu) {
            fill.color = Color.rgb(90, 90, 100)
            path.reset()
            path.moveTo(w - 4 * dp, h - 10 * dp); path.lineTo(w - 4 * dp, h - 5 * dp); path.lineTo(w - 9 * dp, h - 5 * dp); path.close()
            c.drawPath(path, fill)
        }
        if (badge.isNotEmpty()) {
            val bx = w - 9 * dp; val by = 9 * dp
            fill.color = Color.rgb(90, 90, 100)
            c.drawCircle(bx, by, 7 * dp, fill)
            txt.textSize = 9 * dp
            txt.typeface = android.graphics.Typeface.DEFAULT_BOLD
            txt.color = Color.WHITE
            c.drawText(badge, bx, by + 3.2f * dp, txt)
            txt.color = Color.rgb(40, 40, 46)
        }
        if (barColor != 0) {
            fill.color = barColor or 0xFF000000.toInt()
            val bw = size * 0.8f
            r.set((w - bw) / 2f, h - 9 * dp, (w + bw) / 2f, h - 6 * dp)
            c.drawRoundRect(r, 1.5f * dp, 1.5f * dp, fill)
        }
    }
}
