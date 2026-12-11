package com.lovemyshelf.lawplayer

import android.content.Context
import android.graphics.RectF
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/**
 * 찾기용 글. 빈칸·줄바꿈을 빼고 소문자로 바꾼 글(norm)과, 그 글자가 원래 글(raw)의 몇 번째였는지(map).
 * 띄어쓰기와 대소문자를 가리지 않고 찾으려고 써요('손해 배상'으로 '손해배상'도 찾아요).
 */
class NormText(val raw: String) {
    val norm: String
    val map: IntArray

    init {
        val sb = StringBuilder(raw.length)
        val m = IntArray(raw.length)
        var n = 0
        for (i in raw.indices) {
            val c = raw[i]
            if (Character.isWhitespace(c) || c == ' ') continue
            sb.append(Character.toLowerCase(c))
            m[n++] = i
        }
        norm = sb.toString()
        map = m.copyOf(n)
    }

    /** q(이미 바꾼 찾을 글)가 나오는 norm 안 자리들 */
    fun findAll(q: String, limit: Int = Int.MAX_VALUE): List<Int> {
        if (q.isEmpty()) return emptyList()
        val out = ArrayList<Int>()
        var i = norm.indexOf(q)
        while (i >= 0 && out.size < limit) {
            out.add(i)
            i = norm.indexOf(q, i + q.length)
        }
        return out
    }

    /** norm의 [s, s+len) 이 원래 글의 어디부터 어디까지인지(끝은 그 다음 자리) */
    fun rawRange(s: Int, len: Int): IntRange = map[s]..map[s + len - 1]

    companion object {
        fun query(q: String): String {
            val sb = StringBuilder(q.length)
            for (c in q) if (!Character.isWhitespace(c) && c != ' ') sb.append(Character.toLowerCase(c))
            return sb.toString()
        }
    }
}

/** 찾은 것 하나. kind: 0 본문, 1 글상자, 2 메모. nth는 본문에서 그 쪽의 몇 번째로 나온 것인지 */
class SearchHit(
    val page: Int,
    val kind: Int,
    val snippet: String,
    val hlStart: Int,
    val hlEnd: Int,
    val annotId: Int,
    val rect: RectF?,
    val nth: Int,
) {
    val tag: String get() = when (kind) { 1 -> "글상자"; 2 -> "메모"; else -> "본문" }
}

/** 쪽에 붙은 글상자·메모 글(찾기용) */
class AnnotText(val kind: Kind, val id: Int, val text: String, val rect: RectF)

object SearchRun {
    private const val AROUND = 22

    /** 찾은 곳 앞뒤 글을 한 줄로(빈칸은 하나로 줄여요). 돌려주는 것: (글, 강조 시작, 강조 끝) */
    fun snippet(raw: String, s: Int, e: Int): Triple<String, Int, Int> {
        val a = (s - AROUND).coerceAtLeast(0)
        val b = (e + AROUND).coerceAtMost(raw.length)
        val sb = StringBuilder()
        var hs = -1; var he = -1
        var lastSpace = false
        if (a > 0) sb.append('…')
        for (i in a until b) {
            if (i == s) hs = sb.length
            val c = raw[i]
            if (Character.isWhitespace(c)) {
                if (!lastSpace && sb.isNotEmpty()) sb.append(' ')
                lastSpace = true
            } else {
                sb.append(c); lastSpace = false
            }
            if (i == e - 1) he = sb.length
        }
        if (b < raw.length) sb.append('…')
        if (hs < 0) hs = 0
        if (he < hs) he = hs
        return Triple(sb.toString(), hs, he)
    }

    /**
     * 찾기. body는 쪽마다 본문 글(아직 못 읽은 쪽은 null), annots는 쪽마다 글상자·메모 글.
     * 한 쪽 안에서는 본문, 글상자(위에서 아래), 메모(위에서 아래) 차례예요.
     */
    fun run(query: String, body: Array<NormText?>, annots: Array<List<AnnotText>?>, max: Int = 2000): List<SearchHit> {
        val q = NormText.query(query)
        if (q.isEmpty()) return emptyList()
        val out = ArrayList<SearchHit>()
        for (p in body.indices) {
            val nt = body[p]
            if (nt != null) {
                for ((k, st) in nt.findAll(q, max - out.size).withIndex()) {
                    val rr = nt.rawRange(st, q.length)
                    val (sn, hs, he) = snippet(nt.raw, rr.first, rr.last + 1)
                    out.add(SearchHit(p, 0, sn, hs, he, -1, null, k))
                }
            }
            val list = annots.getOrNull(p)
            if (list != null) {
                for (kind in arrayOf(Kind.FREETEXT, Kind.NOTE)) {
                    for (a in list.filter { it.kind == kind }.sortedBy { it.rect.top }) {
                        val at = NormText(a.text)
                        val f = at.findAll(q, 1).firstOrNull() ?: continue
                        val rr = at.rawRange(f, q.length)
                        val (sn, hs, he) = snippet(at.raw, rr.first, rr.last + 1)
                        out.add(SearchHit(p, if (kind == Kind.FREETEXT) 1 else 2, sn, hs, he, a.id, RectF(a.rect), 0))
                    }
                }
            }
            if (out.size >= max) break
        }
        return out
    }
}

/**
 * 문서 하나의 본문 글 모음. 문서 스레드가 쪽마다 읽어 채우고, 앱 캐시 폴더에 파일로 남겨 다음에 열 때 다시 읽지 않아요.
 * annots는 아직 화면 모델에 안 올라온 쪽의 글상자·메모 글(PDF에서 바로 읽은 것)이에요.
 */
class SearchIndex(val pageCount: Int, private val file: File?) {
    val body = arrayOfNulls<NormText>(pageCount)
    val peeked = arrayOfNulls<List<AnnotText>>(pageCount)
    @Volatile var done = 0
    @Volatile var finished = false

    fun bodyCount(): Int = body.count { it != null }

    fun loadCache() {
        val f = file ?: return
        if (!f.isFile) return
        try {
            val o = JSONObject(f.readText(Charsets.UTF_8))
            if (o.optInt("n") != pageCount) return
            val arr = o.optJSONArray("p") ?: return
            for (i in 0 until minOf(arr.length(), pageCount)) {
                if (arr.isNull(i)) continue
                body[i] = NormText(arr.optString(i, ""))
            }
        } catch (_: Exception) { }
    }

    fun saveCache() {
        val f = file ?: return
        try {
            val arr = JSONArray()
            for (nt in body) arr.put(nt?.raw ?: JSONObject.NULL)
            val o = JSONObject().put("n", pageCount).put("p", arr)
            f.parentFile?.mkdirs()
            val tmp = File(f.path + ".tmp")
            tmp.writeText(o.toString(), Charsets.UTF_8)
            if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
        } catch (_: Exception) { }
    }

    companion object {
        fun cacheFile(ctx: Context, uri: Uri): File {
            val md = MessageDigest.getInstance("SHA-1").digest(uri.toString().toByteArray(Charsets.UTF_8))
            val name = md.joinToString("") { String.format("%02x", it) }
            return File(File(ctx.cacheDir, "search"), "$name.json")
        }
    }
}
