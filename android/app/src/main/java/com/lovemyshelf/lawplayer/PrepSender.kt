package com.lovemyshelf.lawplayer

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors

/**
 * 판례 미리 준비: PDF를 열 때와 쪽을 넘길 때마다, 지금 쪽부터 몇 쪽 뒤까지의 글을 판례보기 서버(/api/prep)에 보내요.
 * 서버가 글에서 판례 번호를 찾아 AI 표시·정리를 미리 해 둬요. 보낸 쪽은 다시 보내지 않아요.
 * PC가 꺼져 있으면 아무 말 없이 넘어가고, 다음에 쪽을 넘길 때 다시 해 봐요. 필기는 막지 않아요(다른 스레드).
 */
class PrepSender(ctx: Context, private val session: DocSession) {
    private val prefs = ctx.getSharedPreferences("prep", Context.MODE_PRIVATE)
    private val key = session.uri.toString()
    private val ui = Handler(Looper.getMainLooper())
    private val sent = HashSet<Int>()
    private val busy = HashSet<Int>()
    /** 글자 층이 빈 쪽(스캔한 쪽). AI 형광펜이 읽은 글이 오면 그것을 보내요. */
    private val noText = HashSet<Int>()
    private var waitUntil = 0L
    @Volatile private var closed = false

    companion object {
        private val pool = Executors.newSingleThreadExecutor { r -> Thread(r, "prep").apply { priority = Thread.MIN_PRIORITY } }
    }

    init {
        prefs.getString(key, null)?.split(',')?.forEach { it.toIntOrNull()?.let { p -> sent.add(p) } }
    }

    private fun save() {
        prefs.edit().putString(key, sent.sorted().joinToString(",")).apply()
    }

    /** 화면 스레드에서 불러요. */
    fun onPage(cur: Int) {
        if (closed || !AppSet.prepOn) return
        if (SystemClock.uptimeMillis() < waitUntil) return
        val n = session.pages.size
        val last = min(n - 1, cur + AppSet.prepN)
        val want = (cur..last).filter { it !in sent && it !in busy && it !in noText }
        if (want.isEmpty()) return
        busy.addAll(want)
        session.onDoc({ st -> want.map { p -> Pair(p, st.pageText(p)) } }) { list ->
            if (closed) return@onDoc
            if (list == null) { busy.removeAll(want.toSet()); return@onDoc }
            val withText = list.filter { it.second.isNotBlank() }
            for ((p, t) in list) if (t.isBlank()) { noText.add(p); busy.remove(p) }
            if (withText.isEmpty()) return@onDoc
            send(withText)
        }
    }

    /** AI 형광펜이 읽은 글(글자 층이 빈 쪽만). */
    fun offerText(p: Int, text: String, cur: Int) {
        if (closed || !AppSet.prepOn || text.isBlank()) return
        if (p !in noText || p in sent || p in busy) return
        if (p < cur || p > cur + AppSet.prepN) return
        busy.add(p)
        send(listOf(Pair(p, text)))
    }

    private fun send(list: List<Pair<Int, String>>) {
        pool.execute {
            val ok = try {
                val arr = JSONArray()
                for ((p, t) in list) arr.put(JSONObject().put("page", p + 1).put("text", t))
                Net.postJson("/api/prep", JSONObject().put("pages", arr), 30000)
                true
            } catch (e: Throwable) {
                false
            }
            ui.post {
                for ((p, _) in list) busy.remove(p)
                if (ok) { for ((p, _) in list) sent.add(p); save() }
                else waitUntil = SystemClock.uptimeMillis() + 30000
            }
        }
    }

    fun close() { closed = true }

    private fun min(a: Int, b: Int) = if (a < b) a else b
}
