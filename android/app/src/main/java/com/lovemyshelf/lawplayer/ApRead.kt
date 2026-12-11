package com.lovemyshelf.lawplayer

import android.graphics.Color
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * 남이 넣은 주석의 모양 스트림(/AP /N)을 읽어, 글자색·글꼴 크기·첫 줄 기준선·줄 간격을 구해요.
 *
 * 왜 필요한가: 다른 표준 PDF 앱은 글상자의 `/DA`에 **흰색**(`1 1 1 RG 1 1 1 rg`)을 넣고,
 * 진짜 글자색은 `/DS`(`color:#000000`)와 이 모양 스트림(`0 0 0 rg`)에 넣어요.
 * 글이 놓이는 자리도 `/Rect`의 위쪽이 아니라 이 스트림이 정해요(상자 안쪽 여백 10/비율만큼 들어가요).
 * 실제 PDF 파일의 글상자(FreeText) 주석 외관 스트림을 기준으로 파싱 규칙을 구성했습니다.
 *
 * 글 내용은 읽지 않아요. 글자를 그리는 연산자가 **나온 자리**만 보고, 글자 문자열은 버려요.
 */
object ApRead {

    class ApText(
        /** 글자색. 스트림에서 못 찾으면 null */
        val color: Int?,
        /** 글꼴 크기(user pt) */
        val size: Float,
        /** 첫 줄 기준선의 왼쪽 끝(user 좌표) */
        val baseX: Float,
        val baseY: Float,
        /** 줄 간격(user pt). 0이면 줄이 하나거나 알 수 없어요 */
        val step: Float,
    )

    private fun ident() = floatArrayOf(1f, 0f, 0f, 1f, 0f, 0f)

    /** m1을 먼저, m2를 나중에 (PDF의 행 벡터 방식) */
    private fun mul(m1: FloatArray, m2: FloatArray) = floatArrayOf(
        m1[0] * m2[0] + m1[1] * m2[2],
        m1[0] * m2[1] + m1[1] * m2[3],
        m1[2] * m2[0] + m1[3] * m2[2],
        m1[2] * m2[1] + m1[3] * m2[3],
        m1[4] * m2[0] + m1[5] * m2[2] + m2[4],
        m1[4] * m2[1] + m1[5] * m2[3] + m2[5],
    )

    private fun pt(m: FloatArray, x: Float, y: Float) =
        floatArrayOf(m[0] * x + m[2] * y + m[4], m[1] * x + m[3] * y + m[5])

    private fun vec(m: FloatArray, x: Float, y: Float) =
        floatArrayOf(m[0] * x + m[2] * y, m[1] * x + m[3] * y)

    private fun shift(tx: Float, ty: Float) = floatArrayOf(1f, 0f, 0f, 1f, tx, ty)

    private fun ch(v: Float) = (v.coerceIn(0f, 1f) * 255f + 0.5f).toInt()

    /**
     * 스트림을 토막으로 끊어요. 글자 문자열(`(…)`, `<…>`)은 내용을 버리고 `(`라는 표시 하나로 둬요.
     */
    private fun tokens(bytes: ByteArray): List<String> {
        val s = String(bytes, Charsets.ISO_8859_1)
        val out = ArrayList<String>(minOf(4096, s.length / 3 + 8))
        val tok = StringBuilder()
        var i = 0
        fun flush() { if (tok.isNotEmpty()) { out.add(tok.toString()); tok.setLength(0) } }
        while (i < s.length) {
            val c = s[i]
            when {
                c == '%' -> { flush(); while (i < s.length && s[i] != '\n' && s[i] != '\r') i++ }
                c == '(' -> {
                    flush()
                    var depth = 1
                    i++
                    while (i < s.length && depth > 0) {
                        val x = s[i]
                        when {
                            x == '\\' -> i++
                            x == '(' -> depth++
                            x == ')' -> depth--
                        }
                        i++
                    }
                    out.add("(")
                }
                c == '<' && i + 1 < s.length && s[i + 1] != '<' -> {
                    flush()
                    while (i < s.length && s[i] != '>') i++
                    i++
                    out.add("(")
                }
                c == '<' || c == '>' -> { flush(); out.add(s.substring(i, min(i + 2, s.length))); i += 2 }
                c == '[' || c == ']' || c == '{' || c == '}' -> { flush(); out.add(c.toString()); i++ }
                c == ' ' || c == '\n' || c == '\r' || c == '\t' || c == '\u000c' || c == '\u0000' -> { flush(); i++ }
                else -> { tok.append(c); i++ }
            }
        }
        flush()
        return out
    }

    /**
     * @param bbox 모양의 /BBox, @param matrix 모양의 /Matrix(없으면 null), @param rect 주석의 /Rect
     * (둘 다 user 좌표, rect는 [왼쪽 아래 x, y, 오른쪽 위 x, y])
     */
    fun text(bytes: ByteArray, bbox: FloatArray?, matrix: FloatArray?, rect: FloatArray): ApText? {
        if (bbox == null || bbox.size < 4 || rect.size < 4) return null
        val tk = tokens(bytes)
        if (tk.isEmpty()) return null

        var ctm = ident()
        val saved = ArrayList<FloatArray>()
        val savedFill = ArrayList<Int?>()
        var tm = ident()
        var tlm = ident()
        var fs = 0f
        var leading = 0f
        var fill: Int? = null

        var firstPt: FloatArray? = null
        var firstSize = 0f
        var firstColor: Int? = null
        var step = 0f
        var lastY = Float.NaN

        val num = ArrayList<Float>(8)
        fun n(back: Int): Float? = num.getOrNull(num.size - back)

        fun show() {
            val p = pt(ctm, tm[4], tm[5])
            if (firstPt == null) {
                val v1 = vec(tm, 0f, fs)
                val v2 = vec(ctm, v1[0], v1[1])
                firstPt = p
                firstSize = hypot(v2[0], v2[1])
                firstColor = fill
            }
            if (!lastY.isNaN() && step <= 0f) {
                val dy = abs(p[1] - lastY)
                if (dy > 0.01f) step = dy
            }
            lastY = p[1]
        }

        fun nextLine() {
            tlm = mul(shift(0f, -leading), tlm)
            tm = tlm.copyOf()
        }

        for (t in tk) {
            val f = t.toFloatOrNull()
            if (f != null) {
                num.add(f)
                if (num.size > 8) num.removeAt(0)
                continue
            }
            when (t) {
                "q" -> { saved.add(ctm.copyOf()); savedFill.add(fill) }
                "Q" -> if (saved.isNotEmpty()) {
                    ctm = saved.removeAt(saved.size - 1)
                    fill = savedFill.removeAt(savedFill.size - 1)
                }
                "cm" -> if (num.size >= 6) ctm = mul(
                    floatArrayOf(n(6)!!, n(5)!!, n(4)!!, n(3)!!, n(2)!!, n(1)!!), ctm)
                "BT" -> { tm = ident(); tlm = ident() }
                "Tf" -> n(1)?.let { fs = it }
                "Tm" -> if (num.size >= 6) {
                    tm = floatArrayOf(n(6)!!, n(5)!!, n(4)!!, n(3)!!, n(2)!!, n(1)!!)
                    tlm = tm.copyOf()
                }
                "Td" -> if (num.size >= 2) { tlm = mul(shift(n(2)!!, n(1)!!), tlm); tm = tlm.copyOf() }
                "TD" -> if (num.size >= 2) {
                    leading = -n(1)!!
                    tlm = mul(shift(n(2)!!, n(1)!!), tlm); tm = tlm.copyOf()
                }
                "TL" -> n(1)?.let { leading = it }
                "T*" -> nextLine()
                "rg" -> if (num.size >= 3) fill = Color.rgb(ch(n(3)!!), ch(n(2)!!), ch(n(1)!!))
                "g" -> n(1)?.let { fill = Color.rgb(ch(it), ch(it), ch(it)) }
                "k" -> if (num.size >= 4) {
                    val c = n(4)!!; val m = n(3)!!; val y = n(2)!!; val k = n(1)!!
                    fill = Color.rgb(ch((1 - c) * (1 - k)), ch((1 - m) * (1 - k)), ch((1 - y) * (1 - k)))
                }
                "sc", "scn" -> when (num.size) {
                    1 -> fill = Color.rgb(ch(n(1)!!), ch(n(1)!!), ch(n(1)!!))
                    3 -> fill = Color.rgb(ch(n(3)!!), ch(n(2)!!), ch(n(1)!!))
                    4 -> {
                        val c = n(4)!!; val m = n(3)!!; val y = n(2)!!; val k = n(1)!!
                        fill = Color.rgb(ch((1 - c) * (1 - k)), ch((1 - m) * (1 - k)), ch((1 - y) * (1 - k)))
                    }
                }
                "Tj", "TJ" -> show()
                "'" -> { nextLine(); show() }
                "\"" -> { nextLine(); show() }
            }
            num.clear()
        }

        val p = firstPt ?: return null

        // /BBox 네 꼭지를 /Matrix로 옮겨 감싸는 상자를 구하고, 그것을 /Rect에 맞춰 늘려요(PDF가 정한 방식).
        val m = if (matrix != null && matrix.size >= 6) matrix else ident()
        val bx = floatArrayOf(bbox[0], bbox[2], bbox[0], bbox[2])
        val by = floatArrayOf(bbox[1], bbox[1], bbox[3], bbox[3])
        var minX = Float.MAX_VALUE; var minY = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE; var maxY = -Float.MAX_VALUE
        for (i in 0 until 4) {
            val q = pt(m, bx[i], by[i])
            minX = min(minX, q[0]); maxX = max(maxX, q[0])
            minY = min(minY, q[1]); maxY = max(maxY, q[1])
        }
        val bw = maxX - minX
        val bh = maxY - minY
        if (bw <= 1e-4f || bh <= 1e-4f) return null
        val rx0 = min(rect[0], rect[2]); val ry0 = min(rect[1], rect[3])
        val sx = (abs(rect[2] - rect[0])) / bw
        val sy = (abs(rect[3] - rect[1])) / bh
        if (sx <= 0f || sy <= 0f) return null

        val q = pt(m, p[0], p[1])
        val ux = rx0 + (q[0] - minX) * sx
        val uy = ry0 + (q[1] - minY) * sy
        val size = firstSize * sy
        if (size <= 0.01f || size > 2000f) return null
        return ApText(firstColor, size, ux, uy, step * sy)
    }
}
