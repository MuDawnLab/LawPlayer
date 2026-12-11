package com.lovemyshelf.lawplayer

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.Normalizer
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * 로컬 판례 미리 준비 대기열 관리.
 * 1) 쪽 텍스트에서 판례 번호 후보를 추출합니다.
 * 2) 백그라운드 스레드가 법제처 API로 실제 판례 존재 여부를 확인해 대기열에 등록합니다.
 * 3) 대기 항목이 있으면 순수 Kotlin 백그라운드 워커(PrepWorker)를 활성화해 순차 처리합니다.
 *    AI 호출은 백그라운드 우선순위로 동작해 사용자 요청을 방해하지 않습니다.
 *    대기열이 1분 이상 비면 워커를 중지하고, 3분 이상 응답이 없으면 재시도합니다.
 *    사용량 초과 시 1시간 뒤, 응답 형식 오류 시 즉시 1회 재시도, 기타 오류는 지수 백오프(최대 24시간)합니다.
 */
object PPrep {
    private val lock = Any()
    private val items = LinkedHashMap<String, JSONObject>()
    private var seq = 0
    private var checking = 0
    private var loaded = false
    private val memo = JSONObject()
    private val failNote = ConcurrentHashMap<String, Throwable>()

    private class Cand(val raw: String, val year: String = "", val mid: String = "", val serial: String = "", val date: String = "",
                       val ctx: Boolean = false, val valid: Boolean = false, val exact: String = "", val page: Any? = null, val ord: Int = 0) {
        val key get() = if (exact.isNotEmpty()) "exact|$exact" else "$year|$mid|$serial|$date"
    }
    private class Todo(val req: Int, val kind: String, val cands: ArrayList<Cand>, val hint: HashMap<String, Int>, val paper: Boolean)
    private val todo = ArrayList<Todo>()
    private val checkWake = Object()
    private var checker: Thread? = null

    /** 백그라운드 워커(PrepWorker) 켜기(true)·끄기(false) 콜백 */
    @Volatile var host: ((Boolean) -> Unit)? = null
    @Volatile var hostOn = false
        private set
    @Volatile private var beat = 0L
    @Volatile private var idleAt = 0L
    private var watch: Thread? = null

    private const val BEAT_MAX = 180_000L
    private const val IDLE_OFF = 60_000L
    private const val TRIES = 3

    private val CODES: Set<String> = PPaper.CODES + setOf("헌가", "헌나", "헌다", "헌라", "헌마", "헌바", "헌사", "헌아")
    private val GUESS = listOf("도", "다", "두", "헌마", "헌바", "헌가", "마", "모", "므", "스", "누", "후", "허", "노", "나", "그")
    private const val STOP = "조항호년월일회번개명원쪽세분점면권장편절관층줄목초만억천백배건인시차기"
    private val TOKEN = Regex("(?<![\\d.,])((?:19|20)\\d{2}|[5-9]\\d)[ \\t]?([^\\d\\s.,·:;!?'\"()\\[\\]{}<>~/\\\\|=+*#@&%^$，．。、\\-_–—]{1,3})[ \\t]?([1-9]\\d{0,5})(?![\\d])")
    private val DATE = Regex("((?:19|20)\\d{2}|\\d{2})[ \\t]*[.,．][ \\t]*(\\d{1,2})[ \\t]*[.,．][ \\t]*(\\d{1,2})[ \\t]*[.,．]?")
    private val CTX = Regex("판결|선고|대판|대법|판례|결정|헌재|전합|합의체|참조|判|決|宣")

    private val fileF get() = File(Panrye.root, "prep.json")
    private val numsF get() = File(Panrye.root, "prep-nums.json")

    private fun load() {
        if (loaded) return
        loaded = true
        val d = Py.readJson(fileF)
        val its = d?.optJSONObject("items")
        if (its != null) for (k in its.keys()) its.optJSONObject(k)?.let { items[k] = it }
        seq = d?.optInt("seq", 0) ?: 0
        for (it in items.values) {
            if (it.optString("state") == "working") it.put("state", "waiting")
            else if (it.optString("state") == "error" && !it.has("next")) it.put("state", "waiting").put("tries", 0).put("err", "").put("next", 0)
        }
        Py.readJson(numsF)?.let { m -> for (k in m.keys()) memo.put(k, m.get(k)) }
    }

    private fun save() {
        val old = items.values.filter { it.optString("state") in setOf("done", "error") }.sortedBy { it.optLong("end") }
        for (it in old.take(maxOf(0, old.size - 500))) items.remove(it.optString("id"))
        val its = JSONObject()
        for ((k, v) in items) its.put(k, v)
        Py.write(fileF, JSONObject().put("items", its).put("seq", seq).toString())
    }

    private fun now() = Py.now()

    // ───────── 쪽 글에서 후보 찾기(pyw prep_find) ─────────

    private fun find(text: String): List<Cand> {
        val t = Normalizer.normalize(text, Normalizer.Form.NFKC)
        val out = ArrayList<Cand>()
        val seen = HashSet<String>()
        val thisYear = Calendar.getInstance().get(Calendar.YEAR)
        for (m in TOKEN.findAll(t)) {
            val year = m.groupValues[1]; val mid = Py.WS.replace(m.groupValues[2], ""); val serial = m.groupValues[3]
            if (year.length == 4 && year.toInt() !in 1950..thisYear + 1) continue
            if (mid.isEmpty() || STOP.contains(mid[0])) continue
            val valid = mid in CODES || (mid.startsWith("재") && mid.substring(1) in CODES)
            if (!valid && (serial.length < 2 || year.length == 2 && serial.length < 3)) continue
            val y4 = if (year.length == 4) year.toInt() else 1900 + year.toInt()
            val st = m.range.first; val en = m.range.last + 1
            var date = ""
            val a = maxOf(0, st - 40)
            val before = DATE.findAll(t.substring(a, st)).filter { st - (a + it.range.last + 1) <= 25 }.toList()
            val b = minOf(t.length, en + 30)
            val after = DATE.findAll(t.substring(en, b)).filter { it.range.first <= 15 }.toList()
            for (d in before.takeLast(1) + after.take(1)) {
                val g1 = d.groupValues[1]
                val dy = if (g1.length == 4) g1.toInt() else if (g1.toInt() >= 50) 1900 + g1.toInt() else 2000 + g1.toInt()
                val mo = d.groupValues[2].toInt(); val da = d.groupValues[3].toInt()
                if (dy in y4..y4 + 10 && mo in 1..12 && da in 1..31) { date = String.format(Locale.US, "%04d%02d%02d", dy, mo, da); break }
            }
            val near = t.substring(maxOf(0, st - 12), st) + " " + t.substring(en, minOf(t.length, en + 8))
            val ctx = date.isNotEmpty() || CTX.containsMatchIn(near) || (st > 0 && "([【「<".contains(t[st - 1]))
            if (!valid && !ctx) continue
            if (!seen.add("$year|$mid|$serial|$date")) continue
            out.add(Cand(m.value, year, mid, serial, date, ctx, valid))
        }
        return out
    }

    // ───────── 법제처에서 확인(pyw prep_lookup·prep_by_date·prep_resolve) ─────────

    private fun lookup(no: String): JSONObject? {
        val found = PLaw.search(no)
        if (found.length() == 0) return null
        val lst = (0 until found.length()).mapNotNull { found.optJSONObject(it) }
        val pick = lst.firstOrNull { it.optString("court") in setOf("대법원", "헌법재판소") } ?: lst[0]
        return JSONObject().put("no", Py.str(pick, "no").ifEmpty { no }).put("id", pick.optString("id"))
    }

    private fun byDate(year: String, serial: String, date: String): JSONObject? {
        var page = 1
        while (page <= 3) {
            val root = PLaw.get("lawSearch.do", listOf("target" to "prec", "date" to date, "display" to 100, "page" to page)).optJSONObject("PrecSearch") ?: JSONObject()
            val hits = ArrayList<Pair<Boolean, String>>()
            for (p in Py.objs(root.opt("prec"))) {
                val no = Py.WS.replace(Py.str(p, "사건번호"), "")
                val nums = Regex("\\d+").findAll(no).map { it.value }.toList()
                val code = Regex("[가-힣]+").findAll(Regex("^[가-힣]*법원").replace(no, "")).joinToString("") { it.value }
                if (nums.size >= 2 && nums[0] == year && nums.last() == serial && code in CODES) hits.add(Pair(Py.str(p, "법원명") != "대법원", "$year$code$serial"))
            }
            for ((_, no) in hits.sortedWith(compareBy({ it.first }, { it.second }))) lookup(no)?.let { return it }
            if (page * 100 >= (Py.str(root, "totalCnt").toIntOrNull() ?: 0)) break
            page++
        }
        return null
    }

    private fun resolve(c: Cand, hint: List<String>): JSONObject? {
        val key = c.key
        synchronized(lock) { if (memo.has(key)) return memo.optJSONObject(key) }
        var r: JSONObject? = null
        if (c.exact.isNotEmpty()) r = lookup(c.exact)
        else {
            if (c.valid) r = lookup(c.year + c.mid + c.serial)
            if (r == null && c.date.isNotEmpty()) r = byDate(c.year, c.serial, c.date)
            if (r == null && c.ctx && c.date.isEmpty()) {
                for (code in LinkedHashSet(hint + GUESS)) {
                    if (code == c.mid) continue
                    r = lookup(c.year + code + c.serial)
                    if (r != null) break
                }
            }
        }
        synchronized(lock) {
            memo.put(key, r ?: JSONObject.NULL)
            try { Py.write(numsF, memo.toString()) } catch (e: Exception) { }
        }
        return r
    }

    private fun put(r: JSONObject, kind: String, req: Int, order: Int, page: Any?, paper: Boolean) {
        synchronized(lock) {
            val id = r.optString("id")
            var it = items[id]
            val n = now()
            if (it == null) {
                it = JSONObject().put("id", id).put("no", r.optString("no")).put("kind", kind).put("state", "waiting").put("tries", 0).put("paper", paper)
                items[id] = it
            } else {
                val st = it.optString("state")
                if (st == "working" || (kind == "prep" && (st == "done" || (st == "error" && it.optLong("next") > 0)))) { it.put("asked", n); return }
                if (st == "waiting") {
                    if (kind == "again") { it.put("kind", "again").put("paper", paper); it.remove("first") }
                } else {
                    it.put("state", "waiting").put("kind", kind).put("err", "").put("tries", 0).put("paper", paper).put("next", 0).put("fails", 0)
                    it.remove("first"); it.remove("start")
                }
            }
            it.put("req", req).put("ord", order).put("page", page ?: JSONObject.NULL).put("asked", n)
            save()
        }
        poke()
    }

    private fun checkLoop() {
        while (true) {
            synchronized(checkWake) { try { checkWake.wait(10_000) } catch (e: InterruptedException) { return } }
            while (true) {
                val pick = synchronized(lock) {
                    if (todo.isEmpty()) { checking = 0; null } else {
                        val j = todo.last()
                        val one = j.cands.removeAt(0)
                        if (j.cands.isEmpty()) todo.removeAt(todo.size - 1)
                        checking = todo.sumOf { it.cands.size } + 1
                        Pair(j, one)
                    }
                } ?: break
                val (job, c) = pick
                val r = try { resolve(c, job.hint.entries.sortedByDescending { it.value }.map { it.key }) } catch (e: Throwable) { null }
                    ?: continue
                val code = Regex("[가-힣]+").findAll(r.optString("no")).joinToString("") { it.value }
                job.hint[code] = (job.hint[code] ?: 0) + 1
                put(r, job.kind, job.req, c.ord, c.page, job.paper)
            }
        }
    }

    private fun startThreads() {
        if (checker == null) checker = Thread({ checkLoop() }, "prep-check").apply { isDaemon = true; priority = Thread.MIN_PRIORITY; start() }
        if (watch == null) watch = Thread({ watchLoop() }, "prep-watch").apply { isDaemon = true; priority = Thread.MIN_PRIORITY; start() }
    }

    // ───────── 줄(pyw prep_fail·prep_due·prep_redo·prep_request·prep_status·prep_next·prep_done) ─────────

    private fun clock(ts: Long): String {
        val t = Date(ts * 1000)
        val same = SimpleDateFormat("yyyyMMdd", Locale.US).let { it.format(t) == it.format(Date()) }
        return SimpleDateFormat(if (same) "HH:mm" else "M월 d일 HH:mm", Locale.KOREA).format(t)
    }

    private fun fail(it: JSONObject, e: Throwable?, err: String) {
        val n = now()
        it.put("end", n)
        if (e is AIShape && !it.has("shape")) { it.put("state", "waiting").put("shape", 1).put("err", "").put("next", 0); return }
        it.remove("shape")
        val nxt: Long
        val why: String
        if (e is AILimit) {
            nxt = n + 3600
            why = "${AiCall.LABEL[e.prov] ?: "AI"} 사용량이 다 차서 못 했어요. ${clock(nxt)} 뒤에 다시 해요."
        } else {
            val f = it.optInt("fails", 0) + 1
            it.put("fails", f)
            nxt = n + minOf(3600L * (1L shl minOf(f - 1, 5)), 86400L)
            why = "${err.ifEmpty { "못 했어요." }.trimEnd()} ${clock(nxt)}에 다시 해요."
        }
        it.put("state", "error").put("next", nxt).put("err", why.take(700))
    }

    private fun due(): Boolean {
        val n = now()
        synchronized(lock) {
            load()
            val d = items.values.filter { it.optString("state") == "error" && it.optLong("next") in 1..n }
            for (it in d) it.put("state", "waiting").put("tries", 0).put("next", 0)
            if (d.isNotEmpty()) save()
            return d.isNotEmpty()
        }
    }

    fun redo(): JSONObject {
        val n = now()
        var c = 0
        synchronized(lock) {
            load()
            seq++
            for (it in items.values) {
                if (it.optString("state") !in setOf("done", "error")) continue
                it.put("state", "waiting").put("kind", "again").put("paper", false).put("err", "").put("tries", 0).put("next", 0).put("fails", 0)
                    .put("req", seq).put("asked", n)
                for (k in listOf("first", "start", "shape")) it.remove(k)
                c++
            }
            save()
        }
        startThreads(); poke()
        return JSONObject().put("n", c)
    }

    fun request(b: JSONObject): JSONObject {
        val kind = if (b.opt("again") == true) "again" else "prep"
        val paper = b.opt("paper") != false
        val pages = ArrayList<Pair<Any?, String>>()
        b.optJSONArray("pages")?.let { a ->
            for (i in 0 until a.length()) {
                val p = a.opt(i)
                if (p is JSONObject) pages.add(Pair(p.opt("page"), Py.str(p, "text"))) else pages.add(Pair(null, Py.s(p)))
            }
        }
        (b.opt("text") as? String)?.let { pages.add(Pair(null, it)) }
        val cands = ArrayList<Cand>()
        for ((pg, text) in pages) for (c in find(text)) cands.add(Cand(c.raw, c.year, c.mid, c.serial, c.date, c.ctx, c.valid, "", pg, cands.size))
        b.optJSONArray("nos")?.let { a ->
            for (i in 0 until a.length()) {
                val no = Py.WS.replace(Py.s(a.opt(i)), "")
                if (Py.CASE_NUM.matches(no)) cands.add(Cand(no, exact = no, ord = cands.size))
            }
        }
        val out = JSONArray()
        val req: Int
        synchronized(lock) {
            load()
            seq++
            req = seq
            for (c in cands) {
                val v = JSONObject().put("text", c.raw).put("page", c.page ?: JSONObject.NULL).put("no", JSONObject.NULL).put("state", "checking")
                if (memo.has(c.key)) {
                    val r = memo.optJSONObject(c.key)
                    if (r != null) v.put("no", r.optString("no")).put("state", items[r.optString("id")]?.optString("state")?.ifEmpty { null } ?: "waiting")
                    else v.put("state", "none")
                }
                out.put(v)
            }
            if (cands.isNotEmpty()) todo.add(Todo(req, kind, ArrayList(cands), HashMap(), paper))
            checking = todo.sumOf { it.cands.size }
        }
        startThreads()
        synchronized(checkWake) { checkWake.notifyAll() }
        return JSONObject().put("req", req).put("cands", out)
    }

    private fun view(it: JSONObject): JSONObject {
        val o = JSONObject()
        for (k in listOf("no", "id", "kind", "paper", "state", "page", "asked", "start", "end", "err", "next")) o.put(k, it.opt(k) ?: JSONObject.NULL)
        return o
    }

    private fun order(it: JSONObject): Triple<Int, Int, Int> = Triple(if (it.optString("kind") == "again") 0 else 1, -it.optInt("req", 0), it.optInt("ord", 0))
    private val ORDER = compareBy<JSONObject>({ order(it).first }, { order(it).second }, { order(it).third })

    fun status(): JSONObject {
        synchronized(lock) {
            load()
            val rank = mapOf("working" to 0, "waiting" to 1)
            val active = items.values.filter { it.optString("state") in rank }.sortedWith(compareBy<JSONObject>({ rank[it.optString("state")] }).then(ORDER))
            val rest = items.values.filter { it.optString("state") !in rank }.sortedByDescending { it.optLong("end") }
            val all = active + rest
            val nowIt = all.firstOrNull { it.optString("state") == "working" }?.let { view(it) }
            val cnt = JSONObject()
            for (s in listOf("working", "waiting", "done", "error")) cnt.put(s, all.count { it.optString("state") == s })
            val arr = JSONArray()
            for (it in all.take(300)) arr.put(view(it))
            return JSONObject().put("now", nowIt ?: JSONObject.NULL).put("items", arr).put("checking", checking).put("browser", hostOn)
                .put("count", cnt).put("redo", cnt.optInt("done") + cnt.optInt("error"))
        }
    }

    fun next(): JSONObject {
        val it: JSONObject
        synchronized(lock) {
            load()
            beat = System.currentTimeMillis()
            val wait = items.values.filter { x -> x.optString("state") == "waiting" }.sortedWith(ORDER)
            if (wait.isEmpty()) return JSONObject().put("id", JSONObject.NULL)
            it = wait[0]
            val n = now()
            it.put("first", it.optLong("first").takeIf { v -> v > 0 } ?: it.optLong("start").takeIf { v -> v > 0 } ?: n)
            it.put("state", "working").put("start", n).put("end", 0).put("err", "")
            failNote.remove(it.optString("id"))
            save()
        }
        val set = Panrye.prepsetLoad().optJSONObject("set")
        return JSONObject().put("id", it.optString("id")).put("no", it.optString("no")).put("kind", it.optString("kind").ifEmpty { "prep" })
            .put("paper", it.opt("paper") != false).put("since", it.optLong("first")).put("set", set ?: JSONObject.NULL)
    }

    fun done(b: JSONObject): JSONObject {
        synchronized(lock) {
            load()
            beat = System.currentTimeMillis()
            val it = items[Py.str(b, "id")]
            if (it != null && it.optString("state") == "working") {
                val e = failNote.remove(it.optString("id"))
                if (b.opt("ok") == true) { it.put("state", "done").put("end", now()).put("err", "").put("next", 0).put("fails", 0); it.remove("shape") }
                else fail(it, e, Py.str(b, "err").take(500))
                save()
            }
        }
        poke()
        return JSONObject().put("ok", true)
    }

    fun beatNow(): JSONObject { beat = System.currentTimeMillis(); return JSONObject().put("ok", true) }

    /** 미리 준비(뒤 묻기) 중에 난 AI 오류: 다시 할 때를 정하는 데 써요(PanryeAi가 알려요) */
    fun noteFail(pid: String, e: Throwable) { failNote[pid] = e }

    // ───────── 백그라운드 워커 제어 ─────────

    private fun poke() { synchronized(checkWake) { checkWake.notifyAll() } }

    private fun setHost(on: Boolean) {
        val h = host ?: return
        if (hostOn == on) return
        hostOn = on
        if (on) beat = System.currentTimeMillis()
        try { h(on) } catch (e: Throwable) { hostOn = false }
    }

    private fun watchLoop() {
        while (true) {
            try { Thread.sleep(5000) } catch (e: InterruptedException) { return }
            try {
                due()
                if (AppSet.aiWhere == "pc" || Guard.isOff(Guard.PANRYE)) { setHost(false); continue }
                val (waiting, working) = synchronized(lock) {
                    Pair(items.values.any { it.optString("state") == "waiting" }, items.values.filter { it.optString("state") == "working" })
                }
                val t = System.currentTimeMillis()
                if ((waiting || working.isNotEmpty()) && !hostOn) { idleAt = 0; setHost(true); continue }
                if (hostOn && t - beat > BEAT_MAX) {
                    // 워커가 3분 동안 응답이 없으면 대기 상태로 되돌리고(3회 누적 시 오류 처리) 재시작합니다.
                    synchronized(lock) {
                        for (it in working) {
                            val n = it.optInt("tries", 0) + 1
                            it.put("tries", n)
                            if (n >= TRIES) fail(it, null, "미리 준비 화면이 멈췄어요.") else it.put("state", "waiting")
                        }
                        save()
                    }
                    setHost(false); setHost(true)
                    continue
                }
                if (hostOn && !waiting && working.isEmpty()) {
                    if (idleAt == 0L) idleAt = t
                    else if (t - idleAt > IDLE_OFF) { setHost(false); idleAt = 0 }
                } else idleAt = 0
            } catch (e: Throwable) { }
        }
    }

    /** 앱 화면이 켜질 때 붙이고 꺼질 때 떼요(null). 이미 켜 둔 상태였으면 새 화면에서 다시 켜요. */
    fun attach(h: ((Boolean) -> Unit)?) {
        host = h
        if (h == null) { hostOn = false; return }
        if (hostOn) try { h(true) } catch (e: Throwable) { hostOn = false }
    }

    /** 앱이 켜질 때: 남은 줄이 있으면 이어서 해요 */
    fun resume() {
        synchronized(lock) { load() }
        startThreads()
    }
}
