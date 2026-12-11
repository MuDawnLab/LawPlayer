package com.lovemyshelf.lawplayer

import android.content.Context
import android.os.Process
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.Executors

/** 법제처 키가 없어요(PC의 oc.txt가 없을 때와 같은 자리) */
class NoLawKey : Exception("법제처 키가 없어요. ⋮ 설정의 '법제처 키'에 넣어 주세요.")

/** 법제처에 닿지 못했어요 */
class LawDown(e: Throwable) : IOException("법제처에 연결하지 못했어요. 인터넷 연결을 확인해 주세요.", e)

/**
 * 파이썬 판례보기와 같은 뜻의 작은 도구들.
 * 정규식: 안드로이드의 정규식은 ICU라서 \s·\d·\w가 처음부터 유니코드예요(파이썬과 같음).
 * 자바 PC용의 `(?U)`는 ICU에 없는 표시라 안드로이드에서 문법 오류(U_REGEX_RULE_SYNTAX)가 나요. 쓰지 않아요.
 * (Android ICU 정규식 엔진에서는 (?U) 플래그가 지원되지 않아 초기화 예외가 발생합니다.)
 */
object Py {
    val WS = Regex("\\s")
    val WS_RUN = Regex("\\s+")
    val CASE_NUM = Regex("\\d{2,4}[가-힣]{1,3}\\d+")

    fun now(): Long = System.currentTimeMillis() / 1000

    /** str(x or "")와 같아요(없음·null·false·0·빈 값은 "") */
    fun s(v: Any?): String = when (v) {
        null, JSONObject.NULL -> ""
        is String -> v
        is Boolean -> if (v) "True" else ""
        is Number -> if (v.toDouble() == 0.0) "" else v.toString()
        else -> v.toString()
    }

    fun str(o: JSONObject?, k: String): String = s(o?.opt(k))

    /** 법제처 답의 칸이 하나면 dict, 여럿이면 list: 늘 목록으로 */
    fun objs(v: Any?): List<JSONObject> = when (v) {
        is JSONArray -> (0 until v.length()).mapNotNull { v.optJSONObject(it) }
        is JSONObject -> listOf(v)
        else -> emptyList()
    }

    fun strs(v: Any?): List<String> = when (v) {
        is JSONArray -> (0 until v.length()).map { s(v.opt(it)) }
        else -> emptyList()
    }

    fun nul(v: String?): Any = if (v.isNullOrEmpty()) JSONObject.NULL else v

    fun readJson(f: File): JSONObject? = try { if (f.exists()) JSONObject(f.readText(Charsets.UTF_8)) else null } catch (e: Exception) { null }

    /** 다 쓴 뒤 바꿔 넣어요(중간에 꺼져도 옛 파일이 남게) */
    fun write(f: File, text: String) {
        f.parentFile?.mkdirs()
        val tmp = File(f.path + ".tmp")
        tmp.writeText(text, Charsets.UTF_8)
        if (!tmp.renameTo(f)) { f.delete(); if (!tmp.renameTo(f)) throw IOException("파일을 쓰지 못했어요.") }
    }

    fun writeBytes(f: File, data: ByteArray) {
        f.parentFile?.mkdirs()
        val tmp = File(f.path + ".tmp")
        tmp.writeBytes(data)
        if (!tmp.renameTo(f)) { f.delete(); if (!tmp.renameTo(f)) throw IOException("파일을 쓰지 못했어요.") }
    }

    private val ENT = mapOf("amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'", "nbsp" to " ",
        "middot" to "·", "lsquo" to "‘", "rsquo" to "’", "ldquo" to "“", "rdquo" to "”", "hellip" to "…", "ndash" to "–", "mdash" to "—")
    private val ENT_RE = Regex("&(#[0-9]{1,7}|#[xX][0-9a-fA-F]{1,6}|[A-Za-z]{2,8});")

    /** html.unescape(자주 쓰는 이름과 숫자 꼴) */
    fun unescape(t: String): String = ENT_RE.replace(t) { m ->
        val g = m.groupValues[1]
        when {
            g.startsWith("#x") || g.startsWith("#X") -> g.substring(2).toIntOrNull(16)?.let { String(Character.toChars(it)) } ?: m.value
            g.startsWith("#") -> g.substring(1).toIntOrNull()?.let { if (it in 1..0x10FFFF) String(Character.toChars(it)) else m.value } ?: m.value
            else -> ENT[g] ?: m.value
        }
    }

    fun htmlEscape(t: String): String = t.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

    fun msg(e: Throwable): String = e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName
}

/**
 * 뒤에서 도는 묻기(판례보기의 job_start·job_state와 같아요). 끝난 답은 30분 들고 있어요.
 * 도는 동안 AiBusy에 알려 전경 서비스를 켜요(다른 앱으로 가거나 화면이 꺼져도 끝까지 받게).
 */
object Jobs {
    private class J(val r: Any?, val err: String?, val at: Long, val done: Long)
    private val map = HashMap<String, J>()
    private const val KEEP = 1800L
    private val pool = Executors.newCachedThreadPool { r -> Thread(r, "panrye-job") }

    private fun prune() {
        val now = Py.now()
        val it = map.entries.iterator()
        while (it.hasNext()) { val j = it.next().value; if (j.done > 0 && now - j.done > KEEP) it.remove() }
    }

    fun start(key: String, fn: () -> Any): JSONObject {
        synchronized(map) {
            prune()
            val j = map[key]
            if (j != null && j.done == 0L) return JSONObject().put("state", "running").put("job", key)
            map[key] = J(null, null, Py.now(), 0)
        }
        // 앱이 앞에 있는 지금(사용자가 누른 때) 알려야 전경 서비스를 켤 수 있어요
        try { AiBusy.begin(key) } catch (e: Throwable) { }
        try {
            pool.execute {
                try {
                    try { Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND) } catch (e: Throwable) { }
                    var r: Any? = null
                    var err: String? = null
                    try { r = fn() } catch (e: Throwable) { err = Py.msg(e) }
                    synchronized(map) { val at = map[key]?.at ?: Py.now(); map[key] = J(r, err, at, Py.now()) }
                } finally {
                    try { AiBusy.end(key) } catch (e: Throwable) { }
                }
            }
        } catch (e: Throwable) {
            try { AiBusy.end(key) } catch (x: Throwable) { }
            synchronized(map) { map[key] = J(null, Py.msg(e), Py.now(), Py.now()) }
        }
        return JSONObject().put("state", "running").put("job", key)
    }

    fun state(key: String): JSONObject {
        synchronized(map) {
            prune()
            val j = map[key] ?: return JSONObject().put("state", "none")
            if (j.done == 0L) return JSONObject().put("state", "running")
            return if (j.err != null) JSONObject().put("state", "error").put("error", j.err)
            else JSONObject().put("state", "done").put("r", j.r ?: JSONObject())
        }
    }
}

/**
 * 태블릿 로컬 판례 엔진: 네이티브 판례 화면과 내부 API 요청을 처리합니다.
 * 저장 형식은 PC 버전과 호환되어 수동 전송(Xfer)으로 자료를 주고받을 수 있습니다.
 * 저장 경로는 앱 전용 내부 저장소(files/panrye)입니다.
 */
object Panrye {
    lateinit var app: Context
        private set
    lateinit var root: File
        private set
    val cache get() = File(root, "cache")
    val examDir get() = File(root, "exam")
    val bookDir get() = File(root, "book")
    val pmDir get() = File(root, "pagemark")
    val myrefDir get() = File(root, "myref")
    val work get() = File(root, "work")

    fun isReady() = ::root.isInitialized

    fun init(ctx: Context) {
        if (::root.isInitialized) return
        app = ctx.applicationContext
        root = File(app.filesDir, "panrye")
        cache.mkdirs()
        Thread({ try { unpack() } catch (e: Throwable) { } }, "panrye-unpack").apply { priority = Thread.MIN_PRIORITY }.start()
    }

    /** 임시 데이터 폴더 통합 테스트 전용 루트 전환 */
    internal fun setRootForTest(ctx: Context, dir: File) {
        app = ctx.applicationContext
        root = dir
        cache.mkdirs()
        Chats.reload()
    }

    /**
     * 앱에 든 형사법 기출 txt와 기록형 책 쟁점 목록(빌드할 때 넣어요)을 앱 안 자리에 풀어요.
     * 이미 받아 둔 태블릿 사본이 있으면 그대로 써요(덮지 않아요). 앱 새 판에 새 파일이 있으면 그것만 더해요.
     */
    private fun unpack() {
        if (BuildConfig.IS_PUBLIC) return
        val am = app.assets
        for (n in am.list("panrye/exam") ?: emptyArray()) {
            val f = File(examDir, n)
            if (!f.exists()) am.open("panrye/exam/$n").use { Py.writeBytes(f, readAll(it)) }
        }
        for (d in am.list("panrye/book") ?: emptyArray()) {
            for (n in am.list("panrye/book/$d") ?: emptyArray()) {
                val f = File(File(bookDir, d), n)
                if (!f.exists()) am.open("panrye/book/$d/$n").use { Py.writeBytes(f, readAll(it)) }
            }
        }
    }

    private val ASK_ID = Regex("\\d{8}-\\d{6}-\\d{3}")
    val LAW_IMG = Regex("ai-law-img-[0-9a-f]{20}\\.(?:png|jpg|gif|webp)")
    val IMG_MIME = mapOf("png" to "image/png", "jpg" to "image/jpeg", "gif" to "image/gif", "webp" to "image/webp")

    fun job(key: String): Res = Res.of(Jobs.state(key))

    fun handle(method: String, pathQ: String, body: ByteArray?): Res {
        val path = pathQ.substringBefore('?')
        fun q(n: String) = queryParam(pathQ, n)
        return try {
            if (method == "GET") when (path) {
                "/ping" -> Res.of(JSONObject().put("ok", true))
                "/api/version" -> Res.of(JSONObject().put("v", ""))   // 태블릿 화면은 판이 바뀌어도 스스로 새로고침하지 않아요
                "/api/ask" -> {
                    val cid = q("conv")
                    if (cid.isNotEmpty() && !ASK_ID.matches(cid)) throw IllegalArgumentException("대화 이름 모양이 맞지 않아요.")
                    Res.of((if (cid.isNotEmpty()) PAi.askLoad(cid) else null) ?: PAi.askLatest())
                }
                "/api/law" -> {
                    val cid = q("conv")
                    if (cid.isNotEmpty() && !ASK_ID.matches(cid)) throw IllegalArgumentException("대화 이름 모양이 맞지 않아요.")
                    if (q("list").isNotEmpty()) Res.of(JSONObject().put("list", PAi.lawList()))
                    else Res.of(if (cid.isNotEmpty()) (PAi.lawLoad(cid) ?: JSONObject().put("status", "none")) else PAi.lawLatest())
                }
                "/api/lawimg" -> {
                    val name = q("name")
                    val f = File(cache, name)
                    if (!LAW_IMG.matches(name) || !f.exists()) Res(404, "text/plain", ByteArray(0))
                    else Res(200, IMG_MIME[name.substringAfterLast('.')] ?: "image/png", f.readBytes())
                }
                "/api/search" -> Res.of(PLaw.search(q("q")))
                "/api/find" -> Res.of(PLaw.findPrec(q("q")))
                "/api/lone" -> Res.of(PAi.loneList(q("id")))
                "/api/prec" -> Res.of(PLaw.precedent(q("id")))
                "/api/lower" -> Res.of(PLaw.lower(q("id")))
                "/api/article" -> Res.of(PLaw.article(q("law"), q("jo"), q("date")))
                "/api/lawchange" -> Res.of(PLaw.lawChange(q("law"), q("jo"), q("date")))
                "/api/hl" -> Res.of(hlLoad(q("no")))
                "/api/edits" -> Res.of(editsLoad(q("no")))
                "/api/recent" -> Res.of(recentLoad())
                "/api/paper" -> Res.of(JSONObject().put("on", paperOn()))
                "/api/prepset" -> Res.of(prepsetLoad())
                "/api/models" -> Res.of(models())
                "/api/usage" -> Res.of(usage())
                // PC 없이 태블릿 안에서(종이 묶음 창, 미리 준비, 키 상태)
                "/api/paperfile" -> {
                    val name = q("name"); val pid = q("id"); val pno = q("no")
                    Res.of(if (name.isNotEmpty()) PPaper.read(name) else if (pid.isNotEmpty() || pno.isNotEmpty()) PPaper.one(pid, pno) else PPaper.files())
                }
                "/api/prep" -> Res.of(PPrep.status())
                "/api/prep/next" -> Res.of(PPrep.next())
                "/api/prep/beat" -> Res.of(PPrep.beatNow())
                "/api/keys" -> Res.of(keysState())
                "/api/myref/list" -> Res.of(MyRef.list(q("btn")))
                "/api/preview" -> Res.of(previewMark(q("no"), q("law"), q("jo")))
                "/api/local_search" -> Res.of(localSearch(q("q")))
                else -> Res(404, "text/plain", ByteArray(0))
            } else {
                val b = try { JSONObject(String(body ?: ByteArray(0), Charsets.UTF_8).ifEmpty { "{}" }) } catch (e: Exception) { JSONObject() }
                when (path) {
                    "/api/ai" -> Res.of(PAi.aiRequest(b))
                    "/api/webcase" -> Res.of(PAi.webRequest(b))
                    "/api/exam" -> {   // type(선택형·사례형·기록형)을 주면 그 종류만
                        val kind = b.optString("type").let { if (it in PExam.KINDS) it else "" }
                        Res.of(JSONObject().put("cands", PExam.find(b.optJSONArray("keywords"), kind)).put("have", PExam.have(kind)))
                    }
                    "/api/ask" -> Res.of(Jobs.start(PAi.convJob("ask", b)) { PAi.ask(b) })
                    "/api/law" -> Res.of(Jobs.start(PAi.convJob("law", b)) { PAi.lawAsk(b) })
                    "/api/hl" -> Res.of(hlSave(b))
                    "/api/edits" -> Res.of(editsSave(b))
                    "/api/recent" -> Res.of(recentSave(b))
                    "/api/paper" -> Res.of(paperSet(b))
                    "/api/prepset" -> Res.of(prepsetSave(b))
                    "/api/pagemark" -> Res.of(PAi.pagemark(b))
                    "/api/tabai" -> Res.of(PTab.request(b))
                    "/api/webarticle" -> Res.of(Jobs.start("artweb:${b.optString("law")}:${b.optString("jo")}") { PTab.webArticle(b) })
                    "/api/paperfile" -> Res.of(PPaper.write(b))
                    "/api/prep" -> Res.of(PPrep.request(b))
                    "/api/prep/done" -> Res.of(PPrep.done(b))
                    "/api/prep/redo" -> Res.of(PPrep.redo())
                    "/api/keys" -> Res.of(keysSet(b))
                    "/api/custom_models" -> Res.of(JSONObject().put("models", AiCall.fetchCompatModels(Py.str(b, "provider"), Py.str(b, "baseUrl"), Py.str(b, "key"))))
                    "/api/myref/add" -> Res.of(MyRef.add(b))
                    "/api/myref/del" -> Res.of(MyRef.del(b))
                    "/api/feedback" -> sendFeedback(b)
                    else -> Res(404, "text/plain", ByteArray(0))
                }
            }
        } catch (e: NoLawKey) {
            Res.err(500, Py.msg(e))
        } catch (e: LawDown) {
            Res.err(502, Py.msg(e))
        } catch (e: Throwable) {
            Res.err(500, Py.msg(e))
        }
    }

    /** 로컬 데이터 변경 알림(자동 업로드는 수행하지 않으며 수동 전송만 지원). */
    fun changed() {}

    /** 판례보기 설정 ▸ API 키 · 연결 칸이 부르는 상태(키 값은 보내지 않고 끝 네 자만) */
    fun keysState(): JSONObject {
        val k = JSONObject()
        for ((p, n) in listOf("claude" to Keys.CLAUDE, "openai" to Keys.OPENAI, "gemini" to Keys.GEMINI, "deepseek" to Keys.DEEPSEEK,
            "grok" to Keys.GROK, "openrouter" to Keys.OPENROUTER, "law" to Keys.LAW)) {
            k.put(p, JSONObject().put("has", Keys.has(n)).put("tail", Keys.last4(n)))
        }
        for (cn in Keys.customNames()) {
            k.put(cn, JSONObject().put("has", Keys.has(cn)).put("tail", Keys.last4(cn)))
        }
        return JSONObject().put("where", "tablet").put("isPublic", BuildConfig.IS_PUBLIC).put("hasOc", Keys.has(Keys.LAW)).put("keys", k)
    }

    fun keysSet(b: JSONObject): JSONObject {
        val p = Py.str(b, "provider")
        val n = when {
            p == "claude" -> Keys.CLAUDE
            p == "openai" -> Keys.OPENAI
            p == "gemini" -> Keys.GEMINI
            p == "deepseek" -> Keys.DEEPSEEK
            p == "grok" -> Keys.GROK
            p == "openrouter" -> Keys.OPENROUTER
            p == "law" -> Keys.LAW
            AiCall.CUSTOM_ID_RE.matches(p) -> p
            else -> throw IllegalArgumentException("키를 넣을 곳이 맞지 않아요.")
        }
        val k = Py.WS.replace(Py.str(b, "key"), "")
        if (k.length > 400) throw IllegalArgumentException("키가 너무 길어요. 붙여 넣은 글을 확인해 주세요.")
        Keys.put(n, k)
        return keysState()
    }

    // ───────── 형광펜·문장 고침·최근 본 판례(판례보기.pyw hl_*, edits_*, recent_*) ─────────

    private val SAFE_NO = Regex("[^0-9A-Za-z가-힣]")
    private val hlLock = Any()

    private fun noFile(prefix: String, no: String): File {
        val safe = SAFE_NO.replace(no, "")
        if (safe.isEmpty()) throw IllegalArgumentException("사건번호가 없어요.")
        return File(cache, "$prefix-$safe.json")
    }

    fun hlLoad(no: String): JSONObject {
        val d = Py.readJson(noFile("hl", no))
        val lst = d?.optJSONArray("list")
        return JSONObject().put("list", lst ?: JSONArray())
    }

    fun hlSave(b: JSONObject): JSONObject {
        val no = Py.str(b, "no")
        val lst = b.optJSONArray("list") ?: throw IllegalArgumentException("칠한 자리 목록이 없어요.")
        val keep = JSONArray()
        for (i in 0 until lst.length()) lst.optJSONObject(i)?.let { keep.put(it) }
        val f = noFile("hl", no)
        synchronized(hlLock) {
            if (keep.length() > 0) Py.write(f, JSONObject().put("no", no).put("list", keep).toString(1))
            else if (f.exists()) f.delete()
        }
        changed()
        return JSONObject().put("ok", true).put("n", keep.length())
    }

    fun editsLoad(no: String): JSONObject {
        val d = Py.readJson(noFile("edits", no))
        return JSONObject().put("cut", d?.optJSONObject("cut") ?: JSONObject()).put("role", d?.optJSONObject("role") ?: JSONObject())
    }

    fun editsSave(b: JSONObject): JSONObject {
        val no = Py.str(b, "no")
        val cut0 = b.optJSONObject("cut")
        val role0 = b.optJSONObject("role")
        if (cut0 == null || role0 == null) throw IllegalArgumentException("문장을 고친 것이 없어요.")
        val cut = JSONObject(); val role = JSONObject()
        for (k in cut0.keys()) cut0.optJSONObject(k)?.let { cut.put(k, it) }
        for (k in role0.keys()) (role0.opt(k) as? String)?.let { role.put(k, it) }
        val f = noFile("edits", no)
        synchronized(hlLock) {
            if (cut.length() > 0 || role.length() > 0) Py.write(f, JSONObject().put("no", no).put("cut", cut).put("role", role).toString(1))
            else if (f.exists()) f.delete()
        }
        changed()
        return JSONObject().put("ok", true).put("n", cut.length() + role.length())
    }

    private fun recentClean(lst: JSONArray): JSONArray {
        val out = JSONArray(); val seen = HashSet<String>()
        val statKeys = arrayOf("views", "lastAt", "asks", "edits", "revs", "exams")
        for (i in 0 until lst.length()) {
            val x = lst.optJSONObject(i) ?: continue
            val no = Py.WS.replace(Py.str(x, "no"), "")
            if (no.isEmpty() || !seen.add(no)) continue
            val item = JSONObject().put("no", no).put("name", Py.str(x, "name"))
            val date = Py.str(x, "date").trim()
            if (date.isNotEmpty()) item.put("date", date)
            // 기존 로컬 통계 필드 하위 호환 보존
            for (k in statKeys) {
                if (x.has(k) && !x.isNull(k)) {
                    val v = x.optLong(k, -1L)
                    if (v >= 0L) item.put(k, v)
                }
            }
            if (!item.has("exams") && x.has("exam") && !x.isNull("exam")) {
                val ev = x.optLong("exam", -1L)
                if (ev >= 0L) item.put("exams", ev)
            }
            out.put(item)
        }
        return out
    }

    fun recentLoad(): JSONObject {
        val lst = Py.readJson(File(cache, "recent.json"))?.optJSONArray("list") ?: return JSONObject().put("list", JSONArray())
        return JSONObject().put("list", recentClean(lst))
    }

    fun recentSave(b: JSONObject): JSONObject {
        val lst = b.optJSONArray("list") ?: throw IllegalArgumentException("최근 본 판례 목록이 없어요.")
        val out = recentClean(lst)
        synchronized(hlLock) { Py.write(File(cache, "recent.json"), JSONObject().put("list", out).toString(1)) }
        changed()
        return JSONObject().put("ok", true).put("n", out.length())
    }

    // ───────── 종이 묶음 켜기·끄기: PC에서만 하는 일이라 태블릿에는 값만 두고 PC에 닿으면 보내요 ─────────

    private val paperF get() = File(root, "paper.json")

    fun paperOn(): Boolean = Py.readJson(paperF)?.optBoolean("on", true) ?: true

    fun paperSet(b: JSONObject): JSONObject {
        val on = b.opt("on")
        if (on is Boolean) {
            Py.write(paperF, JSONObject().put("on", on).put("send", true).toString())
            changed()
        }
        return JSONObject().put("on", paperOn())
    }

    /** PC에 아직 안 보낸 켜기·끄기(Sync가 보내요) */
    fun paperPending(): Boolean? { val d = Py.readJson(paperF) ?: return null; return if (d.optBoolean("send", false)) d.optBoolean("on", true) else null }

    fun paperFromPc(on: Boolean, sent: Boolean) { Py.write(paperF, JSONObject().put("on", on).put("send", !sent && paperPending() != null).toString()) }

    // ───────── 화면의 AI 설정(판례보기.pyw prep_set_*) ─────────

    private val setF get() = File(root, "prepset.json")

    fun prepsetSave(b: JSONObject): JSONObject {
        val s = b.optJSONObject("set") ?: throw IllegalArgumentException("설정 모양이 맞지 않아요.")
        if (s.toString().length > 2_000_000) throw IllegalArgumentException("설정 모양이 맞지 않아요.")   // 사용자 지침·내 버튼 데이터 수용을 위한 상한
        s.optJSONObject("calc")?.let { AppSet.calcJson = it.toString() }
        Py.write(setF, JSONObject().put("at", Py.now()).put("set", s).toString())
        return JSONObject().put("ok", true)
    }

    fun prepsetLoad(): JSONObject = Py.readJson(setF) ?: JSONObject()

    // ───────── 모델 목록과 사용량 줄 ─────────

    private val CLAUDE_MODELS_PERSONAL = listOf("" to "앱 기본", "claude-opus-5-5" to "Opus 5.5", "claude-fable-5-2" to "Fable 5.2")
    private val CLAUDE_MODELS_PUBLIC = listOf(
        "" to "앱 기본",
        "claude-opus-5-5" to "Opus 5.5",
        "claude-sonnet-5-5" to "Sonnet 5.5",
        "claude-haiku-5-5" to "Haiku 5.5",
        "claude-fable-5-2" to "Fable 5.2"
    )
    /** Claude 모델 고르기 목록. 공개용은 Opus·Sonnet·Haiku 5.5와 Fable 5.2, 개인용은 Opus 5.5와 Fable 5.2를 보여 줍니다. */
    val CLAUDE_MODELS: List<Pair<String, String>> get() = if (AppEdition.isPublic) CLAUDE_MODELS_PUBLIC else CLAUDE_MODELS_PERSONAL
    val EFFORTS = listOf("", "low", "medium", "high", "xhigh", "max")
    const val CLAUDE_DEFAULT = "claude-opus-5-5"   // '앱 기본'을 골랐을 때 쓰는 Claude 모델

    /** PC가 준 모델 목록(맞추기 때 받아 둠) */
    val pcModelsF get() = File(root, "pcmodels.json")

    /** 코덱스 모델 목록: ChatGPT로 로그인했으면 그 계정의 목록, 아니면 PC가 준 목록 */
    fun codexModels(): JSONObject {
        val gpt = ChatGpt.modelList()
        val pc = if (::root.isInitialized) Py.readJson(pcModelsF)?.optJSONObject("codex") else null
        val out = JSONObject().put("models", gpt ?: pc?.optJSONArray("models") ?: JSONArray())
            .put("default", pc?.optString("default", "") ?: "").put("defaultEffort", pc?.optString("defaultEffort", "") ?: "")
        val ms = out.getJSONArray("models")
        val d = out.optString("default")
        if (ms.length() > 0 && (d.isEmpty() || (0 until ms.length()).none { ms.optJSONObject(it)?.optString("id") == d })) {
            out.put("default", ms.optJSONObject(0)?.optString("id") ?: "")
        }
        return out
    }

    fun models(): JSONObject {
        val cl = JSONArray()
        for ((id, name) in CLAUDE_MODELS) cl.put(JSONObject().put("id", id).put("name", if (id.isEmpty()) "$name (Opus 5.5)" else name))
        fun keyProv(ms: List<Pair<String, String>>, effs: List<String>, def: String, key: String): JSONObject {
            val a = JSONArray()
            for ((id, name) in ms) a.put(JSONObject().put("id", id).put("name", name))
            return JSONObject().put("models", a).put("efforts", JSONArray(effs)).put("default", def).put("key", Keys.has(key))
        }
        return JSONObject()
            .put("claude", JSONObject().put("models", cl).put("efforts", JSONArray(EFFORTS)).put("default", CLAUDE_DEFAULT))
            .put("codex", codexModels())
            .put("gemini", keyProv(AiCall.GEMINI_MODELS, AiCall.GEMINI_EFF, AiCall.GEMINI_DEF, Keys.GEMINI))
            .put("deepseek", keyProv(AiCall.DEEPSEEK_MODELS, AiCall.DEEPSEEK_EFF, AiCall.DEEPSEEK_DEF, Keys.DEEPSEEK))
            .put("grok", keyProv(AiCall.GROK_MODELS, emptyList(), AiCall.GROK_DEF, Keys.GROK))
            .put("openrouter", keyProv(AiCall.OPENROUTER_MODELS, emptyList(), AiCall.OPENROUTER_DEF, Keys.OPENROUTER))
    }

    /** 태블릿에서 물을 때의 사용량 칸: 숫자 대신 어느 길로 묻는지(판례보기 화면의 usageText가 보여요) */
    fun usage(): JSONObject {
        val t = JSONObject()
        if (AppSet.tabletAi == "chatgpt") {
            val inn = ChatGpt.planReady()
            t.put("claude", "태블릿에서는 ChatGPT로 물어요. 클로드는 PC를 거치거나 API 키가 있어야 해요(이때는 코덱스로 물어요).")
            t.put("codex", if (inn) "ChatGPT 요금제로 물어요" else "'설정 및 설명'의 API 키 · 연결에서 ChatGPT로 로그인하면 써요")
            t.put("plan", inn)
        } else {
            t.put("claude", if (Keys.has(Keys.CLAUDE)) "클로드 API 키로 물어요(쓴 만큼 요금이 나가요)" else "클로드 API 키가 없어요(API 키 · 연결)")
            t.put("codex", if (Keys.has(Keys.OPENAI)) "OpenAI API 키로 물어요(쓴 만큼 요금이 나가요)" else "OpenAI API 키가 없어요(API 키 · 연결)")
            t.put("plan", false)
        }
        t.put("gemini", if (Keys.has(Keys.GEMINI)) "제미나이 API 키로 물어요(쓴 만큼 요금이 나가요)" else "제미나이 API 키가 없어요(API 키 · 연결)")
        t.put("deepseek", if (Keys.has(Keys.DEEPSEEK)) "딥시크 API 키로 물어요(쓴 만큼 요금이 나가요)" else "딥시크 API 키가 없어요(API 키 · 연결)")
        return JSONObject().put("claude", JSONObject()).put("codex", JSONObject()).put("auto", AiCall.autoProvider()).put("tablet", t)
    }

    // ───────── 의견 보내기 (LawPlayer 전용 Google Forms 뒤쪽 POST) ─────────

    private const val FB_ACTION = "https://docs.google.com/forms/d/e/1FAIpQLSeSustqqHBicrjMaeN9SEWvc2VboDito5SrbRouaotQvbEfaQ/formResponse"
    private const val FB_ENTRY_BODY = "entry.724670301"
    private const val FB_ENTRY_EMAIL = "entry.436077425"

    /** 보내는 글: 의견 본문(앱 판 표시를 붙임)과, 적었을 때만 이메일. 이 둘 말고는 보내지 않아요. */
    fun feedbackPayload(rawBody: String, email: String): String {
        val edition = if (BuildConfig.IS_PUBLIC) "배포용" else "개인용"
        val fullBody = "[Law Player ${BuildConfig.VERSION_NAME} ($edition)]\n$rawBody"
        val pairs = ArrayList<Pair<String, String>>(2)
        pairs.add(FB_ENTRY_BODY to fullBody)
        if (email.isNotEmpty()) pairs.add(FB_ENTRY_EMAIL to email)
        return pairs.joinToString("&") { (k, v) ->
            URLEncoder.encode(k, "UTF-8") + "=" + URLEncoder.encode(v, "UTF-8")
        }
    }

    fun sendFeedbackDirect(rawBody0: String, email0: String): Pair<Boolean, String> {
        val rawBody = rawBody0.trim()
        if (rawBody.isEmpty()) return Pair(false, "내용이 비어 있습니다.")
        val payload = feedbackPayload(rawBody, email0.trim()).toByteArray(Charsets.UTF_8)
        return try {
            val c = URL(FB_ACTION).openConnection() as HttpURLConnection
            try {
                c.requestMethod = "POST"
                c.doOutput = true
                c.connectTimeout = 12_000
                c.readTimeout = 12_000
                c.useCaches = false
                c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
                c.setFixedLengthStreamingMode(payload.size)
                c.outputStream.use { it.write(payload) }
                val code = c.responseCode
                try { (if (code in 200..299) c.inputStream else c.errorStream)?.close() } catch (_: Throwable) {}
                if (code in 200..299) Pair(true, "")
                else Pair(false, LawUi.friendlyHttpError("의견 전송", code))
            } finally {
                c.disconnect()
            }
        } catch (e: Throwable) {
            Pair(false, Py.msg(e))
        }
    }

    private fun sendFeedback(b: JSONObject): Res {
        val rawBody = Py.str(b, "body").trim()
        if (rawBody.isEmpty()) {
            return Res.of(JSONObject().put("ok", false).put("err", "내용이 비어 있습니다."), 400)
        }
        val (ok, err) = sendFeedbackDirect(rawBody, Py.str(b, "email"))
        return if (ok) Res.of(JSONObject().put("ok", true))
        else Res.of(JSONObject().put("ok", false).put("err", err))
    }

    // ───────── PDF 점선 톡 미리보기 카드(/api/preview) · 오프라인 통합 검색(/api/local_search) ─────────

    private fun extractSnippet(text: String, tokens: List<String>, maxLen: Int = 130): String {
        val clean = Py.WS_RUN.replace(text, " ").trim()
        if (clean.isEmpty()) return ""
        val low = clean.lowercase(java.util.Locale.ROOT)
        var firstIdx = -1
        for (tk in tokens) {
            val idx = low.indexOf(tk)
            if (idx >= 0 && (firstIdx < 0 || idx < firstIdx)) firstIdx = idx
        }
        if (firstIdx < 0) return clean.take(maxLen) + if (clean.length > maxLen) "…" else ""
        val st = kotlin.math.max(0, firstIdx - 32)
        val en = kotlin.math.min(clean.length, st + maxLen)
        val pre = if (st > 0) "…" else ""
        val suf = if (en < clean.length) "…" else ""
        return pre + clean.substring(st, en).trim() + suf
    }

    private fun aiOneLineFor(baseKey: String): String {
        val cands = listOf("ai-answer-$baseKey.json", "ai-read-$baseKey.json")
        for (fn in cands) {
            val d = Py.readJson(File(cache, fn)) ?: continue
            val raw = Py.str(d, "one").ifEmpty { Py.str(d, "summary") }.ifEmpty { Py.str(d, "text") }.ifEmpty { Py.str(d, "answer") }
            val plain = Py.WS_RUN.replace(PLaw.plainHtml(raw), " ").trim()
            if (plain.isNotEmpty()) return plain.take(140) + if (plain.length > 140) "…" else ""
        }
        return ""
    }

    fun previewMark(no: String, law: String, jo: String): JSONObject {
        if (jo.isNotBlank() && law.isNotBlank()) {
            return try {
                val res = PLaw.article(law, jo, "")
                val st = res.optString("status", "")
                val now = res.optJSONObject("now")
                val rawText = Py.str(now, "text").ifEmpty { Py.str(res, "text") }
                if (rawText.isNotEmpty()) {
                    val clean = PLaw.plainHtml(rawText).trim()
                    val trunc = clean.length > 600
                    val lawName = Py.str(res, "name").ifEmpty { law }
                    JSONObject()
                        .put("status", "ok")
                        .put("kind", "art")
                        .put("title", ArtNo.label(lawName, jo) + Py.str(now, "title").let { if (it.isNotEmpty()) " ($it)" else "" })
                        .put("body", if (trunc) clean.take(600) + "…" else clean)
                        .put("truncated", trunc)
                } else if (st == "no_oc") {
                    JSONObject().put("status", "no_oc").put("kind", "art")
                        .put("title", ArtNo.label(law, jo))
                        .put("msg", "저장된 조문이 없습니다. [새 탭에서 열기]를 누르면 AI 웹 검색으로 조회합니다.")
                } else {
                    JSONObject().put("status", "none").put("kind", "art")
                        .put("title", ArtNo.label(law, jo))
                        .put("msg", "조문을 찾지 못했습니다. [새 탭에서 열기]에서 확인해 주세요.")
                }
            } catch (e: Throwable) {
                JSONObject().put("status", "error").put("kind", "art")
                    .put("title", ArtNo.label(law, jo))
                    .put("msg", Py.msg(e))
            }
        }
        val key = Py.WS.replace(no, "")
        if (key.isEmpty()) return JSONObject().put("status", "none").put("msg", "조회할 번호가 없습니다.")
        // 1) 로컬 캐시 검색 (오프라인 즉시)
        val files = cache.listFiles() ?: emptyArray()
        var foundData: JSONObject? = null
        var foundBase = ""
        for (f in files) {
            val fn = f.name
            if (!fn.endsWith(".json")) continue
            if (!(fn.startsWith("prec-") || fn.startsWith("detc-") || fn.startsWith("net-"))) continue
            val d = Py.readJson(f) ?: continue
            val cno = Py.WS.replace(Py.str(d, "사건번호"), "")
            if (cno == key || (cno.isNotEmpty() && Py.CASE_NUM.findAll(cno).any { it.value == key })) {
                foundData = d
                foundBase = fn.removeSuffix(".json")
                break
            }
        }
        // 2) 로컬에 없고 법제처 키가 있으면 온라인 조회
        if (foundData == null) {
            if (!Keys.has(Keys.LAW)) {
                return JSONObject().put("status", "no_oc").put("kind", "case")
                    .put("title", key)
                    .put("msg", "저장된 판례가 없습니다. [새 탭에서 열기]를 누르면 AI 웹 검색으로 조회합니다.")
            }
            try {
                val hits = PLaw.search(key)
                if (hits.length() > 0) {
                    val pid = hits.getJSONObject(0).optString("id", "")
                    if (pid.isNotEmpty()) {
                        foundData = PLaw.precedent(pid)
                        foundBase = pid.replace(':', '-')
                    }
                }
            } catch (e: Throwable) {
                return JSONObject().put("status", "error").put("kind", "case")
                    .put("title", key).put("msg", Py.msg(e))
            }
        }
        val d = foundData ?: return JSONObject().put("status", "none").put("kind", "case")
            .put("title", key)
            .put("msg", "저장된 판례가 없습니다. [새 탭에서 열기]를 누르면 AI 웹 검색으로 조회합니다.")
        val name = Py.str(d, "사건명")
        val date = Py.str(d, "선고일자")
        val court = Py.str(d, "법원명")
        val rawBody = Py.str(d, "판결요지").ifEmpty { Py.str(d, "판시사항") }.ifEmpty { Py.str(d, "판례내용") }
        val clean = PLaw.plainHtml(rawBody).trim()
        val trunc = clean.length > 400
        val aiOne = if (foundBase.isNotEmpty()) aiOneLineFor(foundBase) else ""
        return JSONObject()
            .put("status", "ok")
            .put("kind", "case")
            .put("title", Py.str(d, "사건번호").ifEmpty { key })
            .put("name", name)
            .put("date", date)
            .put("court", court)
            .put("aiSummary", aiOne)
            .put("body", if (trunc) clean.take(400) + "…" else clean)
            .put("truncated", trunc)
    }

    fun localSearch(qRaw: String): JSONObject {
        val tokens = qRaw.trim().lowercase(java.util.Locale.ROOT).split(Py.WS_RUN).filter { it.isNotEmpty() }.distinct()
        if (tokens.isEmpty()) return JSONObject().put("cases", JSONArray()).put("lqs", JSONArray())
        // 예전 대화 파일(ai-law-*, ai-ask-*)을 채팅 파일로 옮긴 뒤에 찾아요
        try { Chats.list() } catch (_: Throwable) { }
        val files = cache.listFiles() ?: emptyArray()
        // AI 정리 텍스트를 baseKey별로 미리 맵핑
        val aiMap = HashMap<String, String>()
        for (f in files) {
            val fn = f.name
            if (!fn.endsWith(".json") || !fn.startsWith("ai-")) continue
            if (fn.startsWith("ai-law-") || fn.startsWith("ai-ask-")) continue
            val m = Regex("^ai-[a-z0-9]+-((?:prec|detc|net)-[0-9a-f]+)").find(fn) ?: continue
            val bk = m.groupValues[1]
            val d = Py.readJson(f) ?: continue
            val txt = PLaw.plainHtml(
                Py.str(d, "text").ifEmpty { Py.str(d, "answer") }.ifEmpty { Py.str(d, "summary") }.ifEmpty { d.toString() }
            ).take(4000)
            if (txt.isNotEmpty()) aiMap[bk] = (aiMap[bk]?.let { "$it\n" } ?: "") + txt
        }

        fun countHits(hay: String, tk: String): Int {
            var idx = 0; var cnt = 0
            while (cnt < 5) {
                val p = hay.indexOf(tk, idx)
                if (p < 0) break
                cnt++; idx = p + tk.length
            }
            return cnt
        }

        data class ScoredCase(val score: Int, val obj: JSONObject)
        data class ScoredLq(val score: Int, val obj: JSONObject)

        val caseHits = ArrayList<ScoredCase>()
        val lqHits = ArrayList<ScoredLq>()

        for (f in files) {
            val fn = f.name
            if (!fn.endsWith(".json")) continue
            if (fn.startsWith("prec-") || fn.startsWith("detc-") || fn.startsWith("net-")) {
                val d = Py.readJson(f) ?: continue
                val no = Py.str(d, "사건번호")
                if (no.isEmpty()) continue
                val name = Py.str(d, "사건명")
                val date = Py.str(d, "선고일자")
                val bk = fn.removeSuffix(".json")
                val body = PLaw.plainHtml(Py.str(d, "판결요지") + "\n" + Py.str(d, "판시사항"))
                val aiTxt = aiMap[bk] ?: ""
                val noLow = no.lowercase(java.util.Locale.ROOT)
                val nameLow = name.lowercase(java.util.Locale.ROOT)
                val bodyLow = body.lowercase(java.util.Locale.ROOT)
                val aiLow = aiTxt.lowercase(java.util.Locale.ROOT)
                var score = 0
                var allOk = true
                for (tk in tokens) {
                    var s = 0
                    if (noLow.contains(tk)) s += 10
                    if (nameLow.contains(tk)) s += 6
                    s += countHits(bodyLow, tk)
                    s += countHits(aiLow, tk) * 2
                    if (s == 0) { allOk = false; break }
                    score += s
                }
                if (!allOk) continue
                val srcText = if (aiTxt.isNotEmpty() && tokens.any { aiLow.contains(it) }) aiTxt else body.ifEmpty { name }
                val source = if (aiTxt.isNotEmpty() && tokens.any { aiLow.contains(it) }) "ai" else "case"
                caseHits.add(ScoredCase(score, JSONObject()
                    .put("no", no)
                    .put("name", name)
                    .put("date", date)
                    .put("snippet", extractSnippet(srcText, tokens))
                    .put("source", source)))
            } else if (fn.startsWith("chat-")) {
                // AI 채팅(예전 법률 질문·판례 질문을 옮긴 것 포함)
                val cid = fn.removePrefix("chat-").removeSuffix(".json")
                if (!Chats.ID.matches(cid)) continue
                val d = Py.readJson(f) ?: continue
                val nodes = Chats.nodes(d)
                if (nodes.isEmpty()) continue
                val title = Chats.title(d)
                val at = d.optDouble("at", f.lastModified() / 1000.0).toLong()
                val sb = StringBuilder()
                for (t in nodes) {
                    val q = Py.str(t, "q"); val a = Py.str(t, "a")
                    if (q.isNotEmpty()) sb.append(q).append('\n')
                    if (a.isNotEmpty()) sb.append(a).append('\n')
                }
                val body = PLaw.plainHtml(sb.toString())
                val titleLow = title.lowercase(java.util.Locale.ROOT)
                val bodyLow = body.lowercase(java.util.Locale.ROOT)
                var score = 0
                var allOk = true
                for (tk in tokens) {
                    var s = 0
                    if (titleLow.contains(tk)) s += 8
                    s += countHits(bodyLow, tk)
                    if (s == 0) { allOk = false; break }
                    score += s
                }
                if (!allOk) continue
                lqHits.add(ScoredLq(score, JSONObject()
                    .put("id", cid)
                    .put("title", title)
                    .put("snippet", extractSnippet(body.ifEmpty { title }, tokens))
                    .put("at", at)))
            }
        }
        caseHits.sortByDescending { it.score }
        lqHits.sortByDescending { it.score }
        val casesArr = JSONArray()
        for (c in caseHits.take(15)) casesArr.put(c.obj)
        val lqsArr = JSONArray()
        for (l in lqHits.take(15)) lqsArr.put(l.obj)
        return JSONObject().put("cases", casesArr).put("lqs", lqsArr)
    }
}
