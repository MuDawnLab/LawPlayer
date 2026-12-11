package com.lovemyshelf.lawplayer

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF

/**
 * 고른 것 둘레 표시. 고른 것의 색은 그대로 두고, 바깥에 흰 여백과 파란 실선을 둘러요.
 * 흰 여백이 있어서 어떤 색의 띠 위에서도 파란 선이 구별돼요. PDF 화면과 판결문 화면이 같이 써요.
 */
object SelRing {
    val BLUE: Int = Color.rgb(30, 79, 216)
    /** 흰 여백 두께(dp) */
    const val GAP = 2f
    /** 파란 실선 두께(dp) */
    const val LINE = 2f

    private val white = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = Color.WHITE; strokeJoin = Paint.Join.ROUND
    }
    private val blue = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = BLUE; strokeJoin = Paint.Join.ROUND
    }
    private val r = RectF()

    /** 화면 좌표 네모(l, t, r, b) 바깥에 둘러요. dp는 화면 밀도 */
    fun rect(c: Canvas, l: Float, t: Float, rr: Float, b: Float, dp: Float) {
        val g = GAP * dp; val w = LINE * dp
        white.strokeWidth = g
        r.set(l - g / 2f, t - g / 2f, rr + g / 2f, b + g / 2f)
        c.drawRoundRect(r, g, g, white)
        blue.strokeWidth = w
        r.set(l - g - w / 2f, t - g - w / 2f, rr + g + w / 2f, b + g + w / 2f)
        c.drawRoundRect(r, g + w, g + w, blue)
    }
}
