package com.lovemyshelf.noteplayer

import android.os.Process
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 레거시 자동 동기화 모듈(비활성): 데이터 전송은 [자료 보내기·받기](Xfer) 수동 실행으로 대체되었습니다.
 * 'PC 통해서 묻기'에서 받은 PC 화면을 남겨 두는 savePage·storedPage만 WebBridge가 써요. 나머지는 예전 판으로 되돌릴 때를 위해 코드만 남겨 둬요.
 *
 * (레거시) PC-태블릿 백그라운드 동기화 구현체.
 * 1. 태블릿에서 새로 생기거나 바뀐 답·판결문·형광펜·문장 고침·그림을 PC에 올려요(/api/sync/put).
 * PC는 같은 판례 같은 일이면 나중 것(답 안의 at)을 남기고, 질문 대화는 양쪽 질문을 모두 남겨요. 지우지 않아요.
 * 2. PC에서 바뀐 cache와 기출·기록형 쟁점 목록을 받아요(/api/sync/list, /api/sync/pull). 이 목록들은 GitHub에 올리지 않아요(앱 안에만).
 * 3. 그 밖에: PC 판례보기 화면(index.html)의 새 판, 모델 목록, 종이 묶음 켜기·끄기, 화면 AI 설정, 법제처 키(태블릿 칸이 비었을 때만 받기).
 * 태블릿의 키·토큰은 PC로 보내지 않아요. AI 형광펜 답(pagemark)과 사용량 기록은 맞추지 않아요.
 */
object Sync {
    private val running = AtomicBoolean(false)
    @Volatile private var again = false
    @Volatile private var soonAt = 0L
    @Volatile var lastOk = 0L
        private set

    private val NAME = Regex("(?:ai(?:-[a-z]+)?-(?:prec|detc|net)-[0-9a-f]+(?:-[0-9a-z]{1,16})?|ai-(?:ask|law)-\\d{8}-\\d{6}-\\d{3}" +
            "|(?:hl|edits)-[0-9A-Za-z가-힣]+|recent|(?:prec|detc)-\\d+|net-[0-9a-f]{16}(?:-fail)?" +
            "|lower-(?:prec|detc|net)-[0-9a-f]+|(?:art|lawver|lawchg)-[0-9A-Za-z가-힣·_\\-]+)\\.json" +
            "|ai-law-img-[0-9a-f]{20}\\.(?:png|jpg|gif|webp)")
    private val EXAM = Regex("제(\\d+)회_형사법_(선택형|사례형|기록형)\\.txt")
    private val BOOK = Regex("[^/\\\\.][^/\\\\]*/쟁점\\.json")
    private const val BATCH = 3L * 1024 * 1024   // 한 번에 주고받는 묶음 크기(전송을 나누는 단위일 뿐, 맞추는 양은 정하지 않아요)

    private val idxF get() = File(Panrye.root, "sync.json")
    private val pageF get() = File(Panrye.root, "page.html")
    private val pageVerF get() = File(Panrye.root, "page-ver.txt")

    /** 곧 맞춰요(여러 번 써도 3초 뒤 한 번). PC에 닿지 않으면 아무것도 안 해요(닿으면 Pc가 불러요). */
    fun kickSoon() {
        if (!Pc.up || Guard.isOff(Guard.SYNC)) return
        val at = System.currentTimeMillis() + 3000
        soonAt = at
        Thread({
            try { Thread.sleep(3000) } catch (e: InterruptedException) { return@Thread }
            if (soonAt == at) kick(false)
        }, "sync-soon").apply { priority = Thread.MIN_PRIORITY }.start()
    }

    /** 맞추기를 시작해요(이미 도는 중이면 끝난 뒤 한 번 더). */
    fun kick(force: Boolean) {
        if (!Panrye.isReady() || Guard.isOff(Guard.SYNC)) return
        if (!running.compareAndSet(false, true)) { again = true; return }
        Thread({
            try { Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND) } catch (e: Throwable) { }
            try {
                do {
                    again = false
                    try { runOnce(); lastOk = System.currentTimeMillis() }
                    catch (e: Exception) { }   // PC가 끊김 등: 다음에 닿을 때 다시
                    catch (e: Throwable) {     // 그 밖의 오류: 앱을 끄지 않고 맞추기만 이번 실행 동안 꺼요
                        Guard.fail(Guard.SYNC, e); break
                    }
                } while (again && Pc.up)
            } finally { running.set(false) }
        }, "sync").start()
    }

    private fun pc(method: String, path: String, body: JSONObject?): JSONObject {
        val r = Pc.call(method, path, body?.toString()?.toByteArray(Charsets.UTF_8), 60000)
        if (!r.ok) throw IOException("PC가 답하지 못했어요(${r.code}).")
        return r.json() ?: throw IOException("PC 답을 읽지 못했어요.")
    }

    private fun dirOf(kind: String): File = when (kind) { "cache" -> Panrye.cache; "exam" -> Panrye.examDir; else -> Panrye.bookDir }

    private fun okName(kind: String, n: String): Boolean {
        if (n.contains("..") || n.contains("\\") || n.startsWith("/")) return false
        return when (kind) {
            "cache" -> n != "usage.json" && n != "paper.json" && NAME.matches(n)
            "exam" -> EXAM.matches(n)
            "book" -> BOOK.matches(n)
            else -> false
        }
    }

    private fun runOnce() {
        if (!Pc.up) return
        val idx = Py.readJson(idxF) ?: JSONObject()
        for (k in listOf("cache", "exam", "book")) if (idx.optJSONObject(k) == null) idx.put(k, JSONObject())
        try {
            push(idx.getJSONObject("cache"))
            val list = pc("GET", "/api/sync/list", null)
            for (k in listOf("cache", "exam", "book")) pull(k, list.optJSONArray(k) ?: JSONArray(), idx.getJSONObject(k))
        } finally {
            Py.write(idxF, idx.toString())
        }
        extras()
    }

    /** 태블릿에서 바뀐 cache 파일을 올려요. 바뀌었는지는 지난번 맞춘 때의 수정 시각·크기로 봐요. */
    private fun push(ix: JSONObject) {
        val files = Panrye.cache.listFiles() ?: return
        val todo = ArrayList<File>()
        for (f in files) {
            if (!f.isFile || !okName("cache", f.name)) continue
            val e = ix.optJSONObject(f.name)
            if (e == null || e.optLong("l") != f.lastModified() || e.optLong("s") != f.length()) todo.add(f)
        }
        var i = 0
        while (i < todo.size) {
            val batch = JSONArray(); val sent = ArrayList<Triple<File, Long, Long>>()
            var size = 0L
            while (i < todo.size && (sent.isEmpty() || size + todo[i].length() <= BATCH)) {
                val f = todo[i++]
                val lm = f.lastModified(); val ls = f.length()
                val data = try { f.readBytes() } catch (e: IOException) { continue }
                batch.put(JSONObject().put("n", f.name).put("m", lm).put("d", Base64.encodeToString(data, Base64.NO_WRAP)))
                sent.add(Triple(f, lm, ls)); size += data.size
            }
            if (batch.length() == 0) continue
            val res = pc("POST", "/api/sync/put", JSONObject().put("files", batch)).optJSONArray("res") ?: JSONArray()
            val byName = HashMap<String, JSONObject>()
            for (j in 0 until res.length()) res.optJSONObject(j)?.let { byName[it.optString("n")] = it }
            for ((f, lm, ls) in sent) {
                val r = byName[f.name] ?: continue
                // took: PC가 태블릿 것을 그대로 둠. 아니면 PC 것이나 합친 것을 다음 받기에서 받아요(p = -1).
                val p = if (r.optBoolean("took", false)) r.optLong("m") else -1L
                ix.put(f.name, JSONObject().put("p", p).put("l", lm).put("s", ls))
            }
        }
    }

    /** PC 목록에서 지난번과 수정 시각이 다른 것을 받아요. 태블릿에서 아직 올리지 않은 것은 덮지 않아요. */
    private fun pull(kind: String, list: JSONArray, ix: JSONObject) {
        val dir = dirOf(kind)
        val todo = ArrayList<JSONObject>()
        for (i in 0 until list.length()) {
            val it = list.optJSONObject(i) ?: continue
            val n = it.optString("n")
            if (!okName(kind, n)) continue
            val e = ix.optJSONObject(n)
            val f = File(dir, n)
            if (e != null && e.optLong("p") == it.optLong("m") && f.exists()) continue
            if (e != null && f.exists() && (e.optLong("l") != f.lastModified() || e.optLong("s") != f.length())) continue   // 태블릿에서 막 바뀜: 다음에 올린 뒤
            todo.add(it)
        }
        var i = 0
        while (i < todo.size) {
            val names = JSONArray(); var size = 0L
            while (i < todo.size && (names.length() == 0 || size + todo[i].optLong("s") <= BATCH)) { names.put(todo[i].optString("n")); size += todo[i].optLong("s"); i++ }
            val got = pc("POST", "/api/sync/pull", JSONObject().put("k", kind).put("n", names)).optJSONArray("files") ?: JSONArray()
            for (j in 0 until got.length()) {
                val g = got.optJSONObject(j) ?: continue
                val n = g.optString("n")
                if (!okName(kind, n)) continue
                val data = try { Base64.decode(g.optString("d"), Base64.DEFAULT) } catch (e: Exception) { continue }
                val f = File(dir, n)
                Py.writeBytes(f, data)
                ix.put(n, JSONObject().put("p", g.optLong("m")).put("l", f.lastModified()).put("s", f.length()))
            }
        }
    }

    /** 화면 새 판, 모델 목록, 종이 묶음 켜기·끄기, 화면 AI 설정, 법제처 키 */
    private fun extras() {
        try {   // PC 판례보기 화면: 판이 바뀌었을 때만 받아요
            val v = pc("GET", "/api/version", null).optString("v")
            if (v.isNotEmpty() && v != (try { pageVerF.readText() } catch (e: Exception) { "" })) {
                val r = Pc.call("GET", "/", null, 30000)
                if (r.ok && r.body.size > 1000) { savePage(r.body); Py.write(pageVerF, v) }
            }
        } catch (e: Exception) { }
        try { Py.write(Panrye.pcModelsF, pc("GET", "/api/models", null).toString()) } catch (e: Exception) { }
        try {
            val pend = Panrye.paperPending()
            if (pend != null) Panrye.paperFromPc(pc("POST", "/api/paper", JSONObject().put("on", pend)).optBoolean("on", pend), true)
            else Panrye.paperFromPc(pc("GET", "/api/paper", null).optBoolean("on", true), false)
        } catch (e: Exception) { }
        try {
            val mine = Panrye.prepsetLoad()
            val theirs = pc("GET", "/api/prepset", null)
            val ma = mine.optDouble("at", 0.0); val ta = theirs.optDouble("at", 0.0)
            if (theirs.optJSONObject("set") != null && ta > ma) Py.write(File(Panrye.root, "prepset.json"), theirs.toString())
            else if (mine.optJSONObject("set") != null && ma > ta) pc("POST", "/api/prepset", JSONObject().put("set", mine.getJSONObject("set")))
        } catch (e: Exception) { }
        if (!Keys.has(Keys.LAW)) try {
            val oc = pc("GET", "/api/sync/key", null).optString("oc").trim()
            if (oc.isNotEmpty()) Keys.put(Keys.LAW, oc)
        } catch (e: Exception) { }
    }

    /** PC에서 받은 화면을 둬요(PC가 꺼져 있을 때 이것으로 열어요) */
    fun savePage(b: ByteArray) { try { Py.writeBytes(pageF, b) } catch (e: Throwable) { } }

    fun storedPage(): ByteArray? = try { if (pageF.exists()) pageF.readBytes() else null } catch (e: Throwable) { null }
}
