package com.lovemyshelf.lawplayer

import android.graphics.RectF
import org.json.JSONArray
import kotlin.math.max
import kotlin.math.min

/** '이 법리만 정리'에 쓰는 띠 자리 하나(쪽 display pt). under: 밑줄(글자 바로 아래에 그은 띠) */
class LoneMark(val r: RectF, val under: Boolean)

/**
 * '이 법리만 정리': 고른 형광펜·밑줄 띠 안의 글자와, 그 쪽에서 띠에 가장 가까운 판례 번호를 찾아요.
 * 글자 층이 있는 쪽은 글자 층에서, 없는 쪽(스캔한 책)은 AI 형광펜이 그 쪽을 칠할 때 읽은 글(AiMarker.readMarks)에서 찾아요.
 */
object LoneText {
    class Found(val text: String, val cases: List<CaseMark>)

    /** 글자(가로 가운데 cx, 위 top, 아래 bot)가 띠 안인지. 형광펜은 세로로 40% 넘게 겹칠 때, 밑줄은 글자 아래쪽에 그었을 때. */
    fun inMark(m: LoneMark, cx: Float, top: Float, bot: Float): Boolean {
        val r = m.r
        val h = max(0.5f, bot - top)
        if (cx < r.left || cx > r.right) return false
        if (m.under) { val y = r.centerY(); return y >= top + h * 0.3f && y <= bot + h * 0.8f }
        return min(bot, r.bottom) - max(top, r.top) >= h * 0.4f
    }

    /** 글자 층에서 띠 안 글자. 띠 밖 글자나 낱말 사이·줄 끝은 빈칸 하나로. */
    fun fromLayer(layer: PdfStore.TextLayer, marks: List<LoneMark>): String {
        val t = layer.text
        val b = layer.boxes
        if (t.isEmpty() || marks.isEmpty()) return ""
        val sb = StringBuilder()
        var gap = false
        for (i in t.indices) {
            if (i * 4 + 3 >= b.size) break
            val l = b[i * 4]
            if (l.isNaN() || t[i].isWhitespace()) { gap = true; continue }
            val cx = (l + b[i * 4 + 2]) / 2f
            if (marks.any { inMark(it, cx, b[i * 4 + 1], b[i * 4 + 3]) }) {
                if (gap && sb.isNotEmpty()) sb.append(' ')
                sb.append(CaseNo.norm(t[i].toString()))
                gap = false
            } else if (sb.isNotEmpty()) gap = true
        }
        return sb.toString().trim()
    }

    /** AI 형광펜이 읽은 줄 글(서버 /api/pagemark 답의 lines)에서 띠 안 글자 */
    fun fromLines(lines: List<TextLine>, arr: JSONArray, marks: List<LoneMark>): String {
        val sb = StringBuilder()
        var gap = false
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val ln = lines.getOrNull(o.optInt("n", -1) - 1) ?: continue
            val ch = o.optJSONArray("chunks") ?: continue
            val tb = StringBuilder()
            for (j in 0 until ch.length()) tb.append(ch.optJSONObject(j)?.optString("text") ?: "")
            val text = tb.toString()
            val spans = TextFinder.charSpans(ln, text) ?: continue
            for (k in text.indices) {
                if (k >= spans.size) break
                if (text[k].isWhitespace()) { gap = true; continue }
                val cx = (spans[k][0] + spans[k][1]) / 2f
                if (marks.any { inMark(it, cx, ln.top, ln.bottom) }) {
                    if (gap && sb.isNotEmpty()) sb.append(' ')
                    sb.append(text[k])
                    gap = false
                } else if (sb.isNotEmpty()) gap = true
            }
            gap = true   // 줄이 바뀌면 빈칸 하나
        }
        return sb.toString().trim()
    }

    /** 글자 층의 판례 번호와 그 자리(CaseFinder와 같은 틀: 한 줄에 있는 것만) */
    fun layerCases(layer: PdfStore.TextLayer): List<CaseMark> {
        if (layer.text.isEmpty()) return emptyList()
        val out = ArrayList<CaseMark>()
        val b = layer.boxes
        for (h in CaseNo.find(layer.text)) {
            var l = Float.MAX_VALUE; var t = Float.MAX_VALUE; var r = -Float.MAX_VALUE; var bt = -Float.MAX_VALUE
            for (i in h.start until h.end) {
                if (i * 4 + 3 >= b.size) break
                val x0 = b[i * 4]
                if (x0.isNaN()) continue
                l = min(l, x0); t = min(t, b[i * 4 + 1]); r = max(r, b[i * 4 + 2]); bt = max(bt, b[i * 4 + 3])
            }
            if (r <= l || bt <= t) continue
            if (bt - t > (r - l) && h.end - h.start > 4) continue
            out.add(CaseMark(h.no, RectF(l, t, r, bt)))
        }
        return out
    }

    /**
     * 넘길 판례 번호: 고른 글 안에 번호가 있으면 그 첫 번호, 없으면 이 쪽 번호 가운데 띠에 가장 가까운 것.
     * 책은 법리 바로 뒤나 앞에 (대판 …)으로 적으니 위아래 거리를 주로 봐요. 없으면 "".
     */
    fun pickCase(text: String, cands: List<CaseMark>, marks: List<LoneMark>): String {
        CaseNo.find(text).firstOrNull()?.let { return it.no }
        if (cands.isEmpty() || marks.isEmpty()) return ""
        val u = RectF(marks[0].r)
        for (m in marks) u.union(m.r)
        var best = ""
        var bd = Float.MAX_VALUE
        for (c in cands) {
            if (c.art) continue   // 조문 표시는 판례 번호가 아니에요
            val dy = when {
                c.rect.bottom < u.top -> u.top - c.rect.bottom
                c.rect.top > u.bottom -> c.rect.top - u.bottom
                else -> 0f
            }
            val dx = when {
                c.rect.right < u.left -> u.left - c.rect.right
                c.rect.left > u.right -> c.rect.left - u.right
                else -> 0f
            }
            val d = dy + dx * 0.2f
            if (d < bd) { bd = d; best = c.no }
        }
        return best
    }
}
