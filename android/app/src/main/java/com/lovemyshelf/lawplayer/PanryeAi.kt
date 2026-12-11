package com.lovemyshelf.lawplayer

import android.util.Base64
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URL
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * 로컬 판례 AI 엔진: 판결문 정리·질문·법률 질문·웹 판례 검색·PDF 쪽 분석 요청을 처리합니다.
 * 프롬프트는 네이티브 LawPrompts가 생성하며, 판례 원문·대화 이력·참고 자료를 결합해 저장합니다.
 * 저장 파일 형식은 PC 버전과 호환됩니다. AI 형광펜 캐시(pagemark)는 로컬 기기에만 보관합니다.
 */
object PAi {
    private val cache get() = Panrye.cache

    /** 파이썬의 참·거짓(없음·null·false·0·빈 글·빈 목록은 거짓) */
    private fun tru(v: Any?): Boolean = when (v) {
        null, JSONObject.NULL -> false
        is Boolean -> v
        is Number -> v.toDouble() != 0.0
        is String -> v.isNotEmpty()
        is JSONArray -> v.length() > 0
        is JSONObject -> v.length() > 0
        else -> true
    }

    private fun sha1(b: ByteArray): String = MessageDigest.getInstance("SHA-1").digest(b).joinToString("") { "%02x".format(it) }

    private fun readJ(f: File): JSONObject? = Py.readJson(f)

    // ───────── AI 줄 서기(pyw ai_call의 par·사용자 묻기·뒤 묻기 차례) ─────────

    private val cond = Object()
    private val running = HashMap<String, Int>()
    private var userN = 0
    private var userEnd = 0L
    private val bgGate = Any()
    private const val BG_QUIET_MS = 5000L

    private fun effProv(prov: String?): String =
        if (AiCall.isKeyProv(prov)) prov!!   // 제미나이·딥시크·Grok·OpenRouter·직접 추가 AI는 고른 그대로
        else if (AppSet.tabletAi == "chatgpt") "codex" else if (prov == "claude" || prov == "codex") prov else AiCall.autoProvider()

    /** pyw ai_call과 같은 차례로 AiCall.call을 불러요. line="ask"는 par를 보지 않아요. bg는 사용자 묻기가 없을 때 하나씩. */
    fun call(prov: String?, models: JSONObject?, system: String, prompt: String, web: Boolean = false, line: String = "main",
             par: Any? = null, images: List<AiImg> = emptyList(), bg: Boolean = false, docs: List<AiDoc> = emptyList()): Pair<String, JSONObject> {
        if (bg) return AiCall.call(prov, models, system, prompt, web, images, true, docs)
        val n = (Py.s(par).toDoubleOrNull() ?: 0.0).toInt()
        val p = effProv(prov)
        synchronized(cond) { userN++ }
        try {
            if (line != "ask") synchronized(cond) {
                while (n > 0 && (running[p] ?: 0) >= n) cond.wait()
                running[p] = (running[p] ?: 0) + 1
            }
            try {
                return AiCall.call(prov, models, system, prompt, web, images, false, docs)
            } finally {
                if (line != "ask") synchronized(cond) { running[p] = (running[p] ?: 1) - 1; cond.notifyAll() }
            }
        } finally {
            synchronized(cond) { userN--; userEnd = System.currentTimeMillis(); cond.notifyAll() }
        }
    }

    /** 뒤 묻기 차례: 앞의 뒤 묻기가 끝나고, 사용자 묻기가 없고, 마지막 사용자 묻기 뒤 5초가 지나면 */
    private fun <T> bgTurn(fn: () -> T): T {
        synchronized(bgGate) {
            synchronized(cond) {
                while (true) {
                    if (userN > 0) { cond.wait(); continue }
                    val left = BG_QUIET_MS - (System.currentTimeMillis() - userEnd)
                    if (left <= 0) break
                    cond.wait(left)
                }
            }
            return fn()
        }
    }

    // ───────── 판례 AI 답(pyw ai_answer·ai_request) ─────────

    private val AI_KIND = mapOf("mark" to "", "search" to "-search", "note" to "-note", "bg" to "-bg", "facts" to "-facts", "review" to "-review",
        "exam" to "-exam", "answer" to "-answer", "refs" to "-refs", "lower" to "-lower", "paper" to "-paper", "vfacts" to "-vfacts",
        "rtip" to "-rtip", "lone" to "-lone",
        "choice" to "-choice", "essay" to "-essay", "record" to "-record",   // 선택형·사례형·기록형(예전 exam·answer·rtip은 읽기만)
        "pro" to "-pro", "intl" to "-intl", "my" to "-my",   // 전문자료·외국 입법례·내 버튼(답은 글 그대로)
        "compare" to "-compare", "structure" to "-structure", "trap" to "-trap", "flash" to "-flash",
        "critique" to "-critique", "practice" to "-practice", "plain" to "-plain",
        "outline" to "-outline", "predict" to "-predict", "recscan" to "-recscan", "barlink" to "-barlink")   // 심화 분석 버튼 정의
    private val TEXT_STAGES = setOf("pro", "intl", "my",
        "compare", "structure", "trap", "flash", "critique", "practice", "plain",
        "outline", "predict", "recscan", "barlink")
    private val BOOK_STAGES = setOf("rtip", "lone", "record")
    private val SUB = Regex("[0-9a-z]{1,16}")
    private val caseLocks = ConcurrentHashMap<String, Any>()
    private const val PAPER_CIRC = "①②③④⑤⑥⑦⑧⑨⑩⑪⑫⑬⑭⑮⑯⑰⑱⑲⑳"
    private const val PAPER_V = 2

    private fun aiPath(stage: String, pid: String, sub: String): File {
        if (stage == "lone" || stage == "my") {   // my: 내 버튼마다 따로
            if (!SUB.matches(sub)) throw IllegalArgumentException(if (stage == "lone") "법리 열쇠 모양이 맞지 않아요." else "내 버튼 번호 모양이 맞지 않아요.")
            return File(cache, "ai-$stage-${pid.replace(':', '-')}-$sub.json")
        }
        return File(cache, "ai${AI_KIND[stage]}-${pid.replace(':', '-')}.json")
    }

    fun loneList(pid: String): JSONArray {
        PLaw.pidSplit(pid)
        val pre = "ai-lone-${pid.replace(':', '-')}-"
        val re = Regex("-([0-9a-z]{1,16})\\.json$")
        val out = ArrayList<JSONObject>()
        for (f in cache.listFiles() ?: emptyArray()) {
            if (!f.name.startsWith(pre) || !f.name.endsWith(".json")) continue
            val d = readJ(f) ?: continue
            out.add(JSONObject().put("sub", re.find(f.name)?.groupValues?.get(1) ?: "")
                .put("target", Py.s(d.optJSONObject("keep")?.opt("target"))).put("at", d.opt("at") ?: 0))
        }
        out.sortBy { -(Py.s(it.opt("at")).toDoubleOrNull() ?: 0.0) }
        return JSONArray(out)
    }

    /** 화면이 판결 읽기 답으로 만든 종이 묶음(pyw paper_local) */
    private fun paperLocal(res: Any?): JSONObject {
        val out = JSONArray()
        val lst = (res as? JSONObject)?.optJSONArray("paper")
        if (lst != null) for (i in 0 until lst.length()) {
            val g = lst.opt(i) as? JSONObject ?: continue
            val t = Py.WS_RUN.replace(Py.s(g.opt("text")), " ").trim().replace("-->", "-- >")
            if (t.isEmpty()) continue
            val n = Py.s(g.opt("group")).toDoubleOrNull()?.toInt() ?: 0
            out.put(JSONObject().put("text", t).put("group", if (n in 1..PAPER_CIRC.length) n else 0))
        }
        return JSONObject().put("paper", out).put("from", "marks")
    }

    private fun aiAnswer(b: JSONObject): JSONObject {
        val pid = Py.str(b, "id")
        PLaw.pidSplit(pid)
        val stage = Py.str(b, "kind").takeIf { it in AI_KIND } ?: "mark"
        val sub = Py.str(b, "sub")
        val f = aiPath(stage, pid, sub)
        val prep = tru(b.opt("prep"))
        val bg = prep || tru(b.opt("bg"))
        if (stage == "paper" && tru(b.opt("run")) && b.opt("local") is JSONObject) {
            // 종이 묶음은 AI에게 묻지 않아요. PC에 올라가면 PC가 종이 묶음 후보에 넣어요(sync_put → paper_soon).
            val data = JSONObject().put("status", "ok").put("provider", "").put("model", "").put("sec", 0).put("at", Py.now())
                .put("v", PAPER_V).put("kind", "paper").put("result", paperLocal(b.opt("local")))
            Py.write(f, data.toString())
            if (!prep && !BuildConfig.IS_PUBLIC) PPaper.soon(pid, data)   // 종이 묶음 후보에 넣어요(태블릿 안에서)
            return data
        }
        if (f.exists() && !tru(b.opt("force"))) readJ(f)?.let { if (stage == "paper" && !prep && !BuildConfig.IS_PUBLIC) PPaper.soon(pid, it); return it }
        if (!tru(b.opt("run"))) return JSONObject().put("status", "none")
        val lock = caseLocks.getOrPut(pid + stage + sub) { Any() }
        val work = {
            synchronized(lock) {
                if (f.exists() && !tru(b.opt("force"))) readJ(f)?.let { if (stage == "paper" && !prep && !BuildConfig.IS_PUBLIC) PPaper.soon(pid, it); return@synchronized it }
                var prompt = Py.str(b, "prompt")
                val imgUrl = Py.str(b, "image").trim()
                val singleImg = if (imgUrl.isNotEmpty()) decodeDataUrlImg("선택한 PDF 화면", imgUrl) else null
                val extraImgs = if (singleImg != null) listOf(singleImg) else emptyList()
                if (singleImg != null) {
                    prompt += "\n\n첨부한 이미지는 사용자가 책 PDF에서 선택한 영역의 실제 화면입니다. 위 텍스트는 OCR 오류로 깨져 있을 수 있으므로, 반드시 이미지에 인쇄된 정확한 한글을 직접 읽고 정리하세요."
                }
                var book: JSONObject? = null
                if (stage in BOOK_STAGES) {
                    book = PExam.bookMatch(b.opt("book"))
                    prompt = prompt + "\n\n" + book.getString("text")
                }
                if (stage == "my" && sub.isNotEmpty()) {
                    val refBlock = MyRef.buildPromptRef(sub, prompt)
                    if (refBlock.isNotEmpty()) prompt = "$prompt\n\n$refBlock"
                }
                // 웹 검색: 배경 검색(bg)·예전 검색(search), 원심 묻기(켠 때), 전문자료·외국 입법례, 비교·구별 판례(기본 켬), 웹 검색을 켠 내 버튼
                val web = stage in setOf("search", "bg", "pro", "intl") || (stage == "compare" && b.opt("web") != false) || ((stage == "lower" || stage == "my") && b.opt("web") == true)
                val models = b.optJSONObject("models")
                val system = Py.str(b, "system")
                val ask = { p: String -> call(p, models, system, prompt, web, par = b.opt("par"), images = extraImgs, bg = bg) }
                val (info, result) = try {
                    if (stage in TEXT_STAGES) {   // 글 답: JSON을 찾지 않고 받은 글 그대로
                        val (text, inf) = ask(Py.str(b, "provider").ifEmpty { "auto" })
                        Pair(inf, JSONObject().put("text", text.trim()) as Any)
                    } else {
                        val (_, inf, res) = AiCall.json(ask, Py.str(b, "provider").ifEmpty { "auto" }, stage == "mark")
                        Pair(inf, res)
                    }
                } catch (e: Throwable) {
                    if (bg) PPrep.noteFail(pid, e)   // 미리 준비가 다시 할 때를 정하는 데 써요
                    throw e
                }
                val note = info.optString("switchNote", ""); info.remove("switchNote")
                val data = JSONObject().put("status", "ok")
                for (k in info.keys()) data.put(k, info.get(k))
                data.put("at", Py.now()).put("v", if (b.has("v")) b.get("v") else 1).put("kind", stage).put("result", result)
                b.optJSONObject("keep")?.let { data.put("keep", it) }
                if (book != null) {
                    val keep = data.optJSONObject("keep")?.let { JSONObject(it.toString()) } ?: JSONObject()
                    keep.put("book", book.get("keep")).put("bookHave", book.get("have"))
                    data.put("keep", keep)
                }
                Py.write(f, data.toString())
                if (stage == "paper" && !prep && !BuildConfig.IS_PUBLIC) PPaper.soon(pid, data)
                if (note.isNotEmpty()) JSONObject(data.toString()).put("switchNote", note) else data
            }
        }
        return if (bg) bgTurn(work) else work()
    }

    fun aiRequest(b: JSONObject): JSONObject {
        val pid = Py.str(b, "id")
        PLaw.pidSplit(pid)
        val stage = Py.str(b, "kind").takeIf { it in AI_KIND } ?: "mark"
        val sub = Py.str(b, "sub")
        val f = aiPath(stage, pid, sub)
        if ((f.exists() && !tru(b.opt("force"))) || !tru(b.opt("run")) || (stage == "paper" && b.opt("local") is JSONObject)) return aiAnswer(b)
        val who = if (tru(b.opt("prep"))) "p" else if (tru(b.opt("bg"))) "b" else "u"
        val key = "ai:$pid:$stage${if (sub.isNotEmpty()) ":$sub" else ""}:$who${if (tru(b.opt("force"))) 1 else 0}"
        return Jobs.start(key) { aiAnswer(b) }
    }

    // ───────── 질문 칸(pyw ask) ─────────

    private val ASK_ID = Regex("\\d{8}-\\d{6}-\\d{3}")
    private val convLocks = ConcurrentHashMap<String, Any>()
    private var jobNew = 0

    private fun askFile(cid: String) = File(cache, "ai-ask-$cid.json")
    fun askLoad(cid: String): JSONObject? = readJ(askFile(cid))

    fun askLatest(): JSONObject {
        var best: JSONObject? = null
        for (f in cache.listFiles() ?: emptyArray()) {
            if (!f.name.startsWith("ai-ask-")) continue
            val m = ASK_ID.find(f.name) ?: continue
            val conv = askLoad(m.value) ?: continue
            if ((conv.optJSONArray("turns")?.length() ?: 0) > 0 && (best == null || conv.optDouble("at", 0.0) > best.optDouble("at", 0.0))) best = conv
        }
        return best ?: JSONObject().put("status", "none")
    }

    @Synchronized fun convJob(kind: String, b: JSONObject): String {
        val cid = Py.str(b, "conv")
        if (cid.isNotEmpty()) return "$kind:$cid"
        jobNew++
        return "$kind:new:$jobNew"
    }

    internal fun newCid(): String {
        val t = System.currentTimeMillis()
        return SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date(t)) + "-" + "%03d".format(t % 1000)
    }

    private val LAW_MIME = mapOf("image/png" to "png", "image/jpeg" to "jpg", "image/gif" to "gif", "image/webp" to "webp")
    private val DATA_URL = Regex("data:([\\w/+.-]+);base64,(.+)", RegexOption.DOT_MATCHES_ALL)

    /** data:image/...;base64,... 문자열 1장을 AiImg로 변환(실패 시 null) */
    fun decodeDataUrlImg(label: String, dataUrl: String): AiImg? {
        val m = DATA_URL.matchEntire(dataUrl) ?: return null
        val mime = m.groupValues[1]
        if (mime !in LAW_MIME) return null
        val data = try { Base64.decode(m.groupValues[2], Base64.DEFAULT) } catch (_: Exception) { return null }
        return if (data.isNotEmpty()) AiImg(label, mime, data) else null
    }

    /** 화면이 보낸 이미지(data:image/...;base64,...)를 cache에 두고 파일 이름 목록을 돌려줘요(pyw law_save_images) */
    internal fun saveImages(items: Any?): List<String> {
        val names = ArrayList<String>()
        val a = items as? JSONArray ?: return names
        for (i in 0 until a.length()) {
            val m = DATA_URL.matchEntire(Py.s(a.opt(i)))
            if (m == null || m.groupValues[1] !in LAW_MIME) throw IllegalArgumentException("이미지는 PNG, JPG, GIF, WEBP로 받아요. 이 모양으로 바꾸지 못한 이미지가 있어요.")
            val data = try { Base64.decode(m.groupValues[2], Base64.DEFAULT) } catch (e: Exception) { throw IllegalArgumentException("이미지를 읽지 못했어요.") }
            val name = "ai-law-img-${sha1(data).take(20)}.${LAW_MIME[m.groupValues[1]]}"
            val f = File(cache, name)
            if (!f.exists()) { Py.writeBytes(f, data); Panrye.changed() }
            names.add(name)
        }
        return names
    }

    internal fun imgOf(label: String, name: String): AiImg =
        AiImg(label, Panrye.IMG_MIME[name.substringAfterLast('.')] ?: "image/png", File(cache, name).readBytes())

    private fun truthyQ(b: JSONObject) = Py.str(b, "question").trim()

    /** 화면이 보낸 붙인 파일 목록(cache에 이미 있는 것만) */
    private fun filesOf(x: Any?): List<AiFiles.Att> {
        val a = x as? JSONArray ?: return emptyList()
        val out = ArrayList<AiFiles.Att>()
        for (i in 0 until a.length()) {
            val f = AiFiles.Att.of(a.optJSONObject(i)) ?: throw IllegalArgumentException("붙인 파일 모양이 맞지 않아요. 다시 붙여 주세요.")
            if (!AiFiles.exists(f)) throw IllegalArgumentException("붙인 파일 '${f.name}'을 찾지 못했어요. 다시 붙여 주세요.")
            out.add(f)
        }
        return out
    }

    /** 앞 질문들에 붙인 파일(이어 물을 때마다 다시 보내요). 지워진 것은 빼요. */
    private fun priorFiles(turns: JSONArray): List<AiFiles.Att> {
        val out = ArrayList<AiFiles.Att>()
        for (i in 0 until turns.length()) out.addAll(AiFiles.Att.list(turns.optJSONObject(i)?.optJSONArray("files")).filter { AiFiles.exists(it) })
        return out
    }

    /** 앞 질문 줄에 적을 '파일 n 붙였음' */
    private fun fileLabs(t: JSONObject, start: Int): List<String> {
        val k = AiFiles.Att.list(t.optJSONArray("files")).count { AiFiles.exists(it) }
        return (0 until k).map { "파일 ${start + it}" }
    }

    /** 프롬프트에 넣는 붙인 파일 안내와 글 */
    internal fun filesPrompt(r: AiFiles.Ready, priorN: Int): String {
        if (r.labels.isEmpty()) return ""
        val sb = StringBuilder("붙인 파일: ")
        sb.append(r.labels.joinToString(", "))
        sb.append(if (priorN > 0) " (파일 1–${priorN}${Josa.of(priorN.toString(), "은", "는")} 앞 질문에 붙인 것을 다시 붙임." else " (")
        sb.append("PDF와 쪽 그림은 이 프롬프트 앞에 붙였고, 글 파일과 쪽 글은 아래에 있음)\n\n")
        if (r.text.isNotBlank()) sb.append("붙인 파일의 글:\n").append(r.text.trim()).append("\n\n")
        return sb.toString()
    }

    fun ask(b: JSONObject): JSONObject {
        val q = truthyQ(b)
        val newImgs = saveImages(b.opt("images"))
        val newFiles = filesOf(b.opt("files"))
        if (q.isEmpty() && newImgs.isEmpty() && newFiles.isEmpty()) throw IllegalArgumentException("질문을 쓰거나 그림·파일을 붙여 주세요.")
        var cid = Py.str(b, "conv")
        if (cid.isNotEmpty() && !ASK_ID.matches(cid)) throw IllegalArgumentException("대화 이름 모양이 맞지 않아요.")
        val c0 = b.optJSONObject("case") ?: JSONObject()
        val case = JSONObject().put("no", Py.str(c0, "no")).put("id", Py.str(c0, "id"))
        if (cid.isEmpty()) cid = newCid()
        synchronized(convLocks.getOrPut("ask:$cid") { Any() }) {
            val conv = askLoad(cid) ?: JSONObject().put("id", cid).put("created", Py.now()).put("turns", JSONArray())
            val turns = conv.optJSONArray("turns") ?: JSONArray().also { conv.put("turns", it) }
            val imgs = ArrayList<AiImg>(); val past = ArrayList<String>(); var n = 0; var fn = 1
            for (i in 0 until turns.length()) {
                val t = turns.optJSONObject(i) ?: JSONObject()
                val k = t.optJSONArray("imgs")?.length() ?: 0
                val lab = (1..k).map { "그림 ${n + it}" } + fileLabs(t, fn).also { fn += it.size }
                n += k
                past.add("[질문 ${i + 1}] (${Py.str(t.optJSONObject("case"), "no").ifEmpty { "판례 없이" }} 보며 물음" +
                        (if (lab.isNotEmpty()) ", ${lab.joinToString(", ")} 붙였음" else "") + ")\n${Py.str(t, "q").ifEmpty { "(글 없이 그림·파일만)" }}" +
                        "\n\n[답 ${i + 1}]\n${t.optString("a", "")}")
            }
            val nowLab = ArrayList<String>()
            for (name in newImgs) { n++; nowLab.add("그림 $n"); imgs.add(imgOf("그림 $n", name)) }
            val prior = priorFiles(turns)
            val ready = AiFiles.ready(prior + newFiles)
            imgs.addAll(ready.images)
            val nowFiles = (0 until newFiles.size).map { "파일 ${prior.size + 1 + it}" }
            val no = case.getString("no")
            val prompt = "지금 보는 판례 자료 (${no.ifEmpty { "없음" }})\n${Py.str(b, "material").ifEmpty { "(없음)" }}\n\n" +
                    "앞 대화 (오래된 것부터 모두):\n" + (if (past.isNotEmpty()) past.joinToString("\n\n") else "(없음, 이번이 첫 질문)") + "\n\n" +
                    (if (nowLab.isNotEmpty()) "붙인 그림: ${nowLab.joinToString(", ")} (지금 질문의 그림. 이 프롬프트 앞에 붙인 차례대로. 앞 질문의 그림은 다시 붙이지 않음)\n\n" else "") +
                    filesPrompt(ready, prior.size) +
                    "지금 질문 (${no.ifEmpty { "판례 없이" }} 보며 물음" + (if (nowLab.isNotEmpty() || nowFiles.isNotEmpty()) ", ${(nowLab + nowFiles).joinToString(", ")} 붙임" else "") +
                    "):\n${q.ifEmpty { "(글 없이 그림·파일만)" }}"
            val web = b.opt("web") == true
            val (text, info) = call(Py.str(b, "provider").ifEmpty { "auto" }, b.optJSONObject("models"), Py.str(b, "system"), prompt,
                web = web, line = "ask", images = imgs, docs = ready.docs)
            val note = info.optString("switchNote", ""); info.remove("switchNote")
            val now = Py.now()
            val turn = JSONObject().put("q", q).put("a", text.trim()).put("case", case).put("at", now).put("web", web)
            if (newImgs.isNotEmpty()) turn.put("imgs", JSONArray(newImgs))
            if (newFiles.isNotEmpty()) turn.put("files", AiFiles.toJson(newFiles))
            for (k in info.keys()) turn.put(k, info.get(k))
            turns.put(turn)
            conv.put("v", 1).put("at", now)
            Py.write(askFile(cid), conv.toString())
            Panrye.changed()
            return if (note.isNotEmpty()) JSONObject(conv.toString()).put("switchNote", note) else conv
        }
    }

    // ───────── 법률 질문 창(pyw law_ask) ─────────

    private val LAW_ID = Regex("ai-law-(\\d{8}-\\d{6}-\\d{3})\\.json")
    private fun lawFile(cid: String) = File(cache, "ai-law-$cid.json")
    fun lawLoad(cid: String): JSONObject? = readJ(lawFile(cid))

    fun lawList(): JSONArray {
        val out = ArrayList<JSONObject>()
        for (f in cache.listFiles() ?: emptyArray()) {
            val m = LAW_ID.matchEntire(f.name) ?: continue
            val conv = lawLoad(m.groupValues[1]) ?: continue
            val turns = conv.optJSONArray("turns") ?: continue
            if (turns.length() == 0) continue
            var imgs = 0; var files = 0
            for (i in 0 until turns.length()) {
                imgs += turns.optJSONObject(i)?.optJSONArray("imgs")?.length() ?: 0
                files += turns.optJSONObject(i)?.optJSONArray("files")?.length() ?: 0
            }
            out.add(JSONObject().put("id", Py.str(conv, "id").ifEmpty { m.groupValues[1] }).put("created", conv.opt("created") ?: 0)
                .put("at", conv.opt("at") ?: 0).put("n", turns.length())
                .put("q", AiFiles.splitPc(Py.str(turns.optJSONObject(0), "q")).second.trim().take(80)).put("imgs", imgs).put("files", files))
        }
        out.sortByDescending { Py.s(it.opt("at")).toDoubleOrNull() ?: 0.0 }
        return JSONArray(out)
    }

    fun lawLatest(): JSONObject {
        val l = lawList()
        for (i in 0 until l.length()) lawLoad(l.getJSONObject(i).getString("id"))?.let { return it }
        return JSONObject().put("status", "none")
    }

    /** 법제처 판결문 칸의 <br/>·태그를 글로 */
    private fun plain(t: Any?): String {
        var s = Regex("<br\\s*/?>", RegexOption.IGNORE_CASE).replace(Py.s(t), "\n")
        s = Py.unescape(Regex("<[^>]+>").replace(s, ""))
        return Regex("[ \\t]+\\n").replace(s, "\n").trim()
    }

    internal data class LawK(val name: String, val jo: Int, val ui: Int)

    internal fun lawKey(x: Any?): LawK? {
        val o = x as? JSONObject ?: return null
        var name = Regex("[「」｢｣]").replace(Py.s(o.opt("name")), "").trim()
        name = Regex("^구\\s+").replace(Py.WS_RUN.replace(name, " "), "")
        val jo = Py.s(o.opt("jo")).trim().toDoubleOrNull()?.takeIf { it == Math.floor(it) }?.toInt() ?: return null
        val ui = (if (tru(o.opt("ui"))) Py.s(o.opt("ui")).trim().toDoubleOrNull()?.takeIf { it == Math.floor(it) }?.toInt() else 0) ?: return null
        if (name.isEmpty() || jo !in 1..9999 || ui !in 0..99) return null
        return LawK(name, jo, ui)
    }

    internal fun lawLabel(k: LawK) = "${k.name} 제${k.jo}조" + (if (k.ui != 0) "의${k.ui}" else "")

    internal fun lawCase(no: String): Pair<Boolean, String> {
        val pick: JSONObject; val d: JSONObject
        try {
            val found = PLaw.search(no)
            if (found.length() == 0) return Pair(false, "법제처 판례 자료에 없음")
            pick = (0 until found.length()).map { found.getJSONObject(it) }.firstOrNull { Py.str(it, "court") in setOf("대법원", "헌법재판소") } ?: found.getJSONObject(0)
            d = PLaw.precedent(pick.getString("id"))
        } catch (e: Exception) { return Pair(false, "법제처에서 받지 못함") }
        val body = plain(d.opt("판례내용"))
        fun part(k: String) = plain(d.opt(k)).ifEmpty { "(없음)" }
        return Pair(true, "### 판례 ${Py.str(pick, "no").ifEmpty { no }} (${Py.str(pick, "court")} ${Py.str(pick, "date")} 선고 ${Py.str(pick, "kind")})\n" +
                "사건명: ${plain(d.opt("사건명"))}\n\n판시사항:\n${part("판시사항")}\n\n판결요지:\n${part("판결요지")}\n\n" +
                "참조조문:\n${part("참조조문")}\n\n참조판례:\n${part("참조판례")}\n\n전문:\n${body.ifEmpty { "(없음)" }}")
    }

    internal fun lawArticle(k: LawK): Pair<Boolean, String> {
        val r = try { PLaw.article(k.name, "%04d%02d".format(k.jo, k.ui), SimpleDateFormat("yyyyMMdd", Locale.US).format(Date())) }
                catch (e: Exception) { return Pair(false, "법제처에서 받지 못함") }
        val now = r.optJSONObject("now") ?: JSONObject()
        if (Py.str(r, "status") != "ok" || Py.str(now, "text").isBlank()) return Pair(false, "법제처 법령 자료에 없음")
        val ef = Py.str(now, "ef")
        val whenS = if (Regex("\\d{8}").matches(ef)) "${ef.substring(0, 4)}. ${ef.substring(4, 6).toInt()}. ${ef.substring(6).toInt()}." else ef
        val title = Py.str(now, "title").let { if (it.isNotEmpty()) "($it)" else "" }
        return Pair(true, "### 조문 ${Py.str(r, "name").ifEmpty { k.name }} 제${k.jo}조${if (k.ui != 0) "의${k.ui}" else ""}$title (지금 시행 중인 판, 시행일 $whenS)\n${Py.str(now, "text")}")
    }

    private val REQ_HEAD = Regex("(?m)^[ \\t`]*\\[원문 요청\\]")
    private val OBJ = Regex("\\{.*\\}", RegexOption.DOT_MATCHES_ALL)
    private val ARR = Regex("\\[.*\\]", RegexOption.DOT_MATCHES_ALL)

    internal fun lawRequest(text: String): Pair<List<String>, List<LawK>>? {
        val t = text.trim()
        val m = REQ_HEAD.find(t) ?: return null
        val rest = t.substring(m.range.last + 1)
        val obj = OBJ.find(rest)?.let { try { JSONObject(it.value) } catch (e: Exception) { null } } ?: JSONObject()
        val raw: List<String> = obj.optJSONArray("cases")?.let { Py.strs(it) } ?: Py.CASE_NUM.findAll(rest).map { it.value }.toList()
        val cases = ArrayList<String>(); val laws = ArrayList<LawK>()
        for (c0 in raw) { val c = Py.WS.replace(c0, ""); if (Py.CASE_NUM.matches(c) && c !in cases) cases.add(c) }
        obj.optJSONArray("laws")?.let { a -> for (i in 0 until a.length()) { val k = lawKey(a.opt(i)); if (k != null && k !in laws) laws.add(k) } }
        return Pair(cases, laws)
    }

    private val LIST_HEAD = Regex("(?m)^[ \\t]*\\[조문 목록\\]")
    private val READ_RE = Regex("^\\[그림에서 읽은 글\\][ \\t]*\\n(.*?)\\n[ \\t]*\\[답\\][ \\t]*(?:\\n|$)", RegexOption.DOT_MATCHES_ALL)

    internal fun lawSplit(text: String): Triple<String, String, JSONArray> {
        var t = text.trim()
        val laws = JSONArray()
        val m = LIST_HEAD.find(t)
        if (m != null) {
            val got = ARR.find(t.substring(m.range.last + 1))?.let { try { JSONArray(it.value) } catch (e: Exception) { null } } ?: JSONArray()
            t = t.substring(0, m.range.first).trimEnd()
            for (i in 0 until got.length()) {
                val x = got.opt(i)
                val k = lawKey(x)
                val s = (x as? JSONObject)?.let { Py.s(it.opt("text")).trim() } ?: ""
                if (k != null && s.isNotEmpty()) laws.put(JSONObject().put("text", s).put("name", k.name).put("jo", k.jo).put("ui", k.ui))
            }
        }
        var read = ""
        val r = READ_RE.find(t)
        if (r != null) { read = r.groupValues[1].trim(); t = t.substring(r.range.last + 1) }
        else t = Regex("^\\[답\\][ \\t]*\\n").replace(t, "")
        return Triple(read, t.trim(), laws)
    }

    fun lawAsk(b: JSONObject): JSONObject {
        val q = truthyQ(b)
        val newImgs = saveImages(b.opt("images"))
        val newFiles = filesOf(b.opt("files"))
        if (q.isEmpty() && newImgs.isEmpty() && newFiles.isEmpty()) throw IllegalArgumentException("질문을 쓰거나 그림·파일을 붙여 주세요.")
        var cid = Py.str(b, "conv")
        if (cid.isNotEmpty() && !ASK_ID.matches(cid)) throw IllegalArgumentException("대화 이름 모양이 맞지 않아요.")
        if (cid.isEmpty()) cid = newCid()
        val web = b.opt("web") == true
        synchronized(convLocks.getOrPut("law:$cid") { Any() }) {
            val conv = lawLoad(cid) ?: JSONObject().put("id", cid).put("created", Py.now()).put("turns", JSONArray())
            val turns = conv.optJSONArray("turns") ?: JSONArray().also { conv.put("turns", it) }
            val imgs = ArrayList<AiImg>(); val past = ArrayList<String>(); var n = 0; var fn = 1
            for (i in 0 until turns.length()) {
                val t = turns.optJSONObject(i) ?: JSONObject()
                val k = t.optJSONArray("imgs")?.length() ?: 0
                val lab = (1..k).map { "그림 ${n + it}" } + fileLabs(t, fn).also { fn += it.size }
                n += k
                past.add("[질문 ${i + 1}]" + (if (lab.isNotEmpty()) " (${lab.joinToString(", ")} 붙였음)" else "") + "\n${Py.str(t, "q").ifEmpty { "(글 없이 그림·파일만)" }}" +
                        (if (Py.str(t, "read").isNotEmpty()) "\n\n[그림에서 읽은 글 ${i + 1}]\n${t.optString("read")}" else "") + "\n\n[답 ${i + 1}]\n${t.optString("a", "")}")
            }
            val nowLab = ArrayList<String>()
            for (name in newImgs) { n++; nowLab.add("그림 $n"); imgs.add(imgOf("그림 $n", name)) }
            val prior = priorFiles(turns)
            val ready = AiFiles.ready(prior + newFiles)
            imgs.addAll(ready.images)
            val nowFiles = (0 until newFiles.size).map { "파일 ${prior.size + 1 + it}" }
            val gotCases = LinkedHashMap<String, Pair<Boolean, String>>()
            val gotLaws = LinkedHashMap<String, Pair<Boolean, String>>()
            val mats = ArrayList<String>()
            var sec = 0L; var info = JSONObject(); var text: String; var stuck = false; var note = ""
            while (true) {
                val last = stuck
                var prompt = if (past.isNotEmpty()) "앞 대화 (오래된 것부터 모두):\n" + past.joinToString("\n\n") + "\n\n" else "앞 대화: (없음, 이번이 첫 질문)\n\n"
                prompt += if (nowLab.isNotEmpty()) "붙인 그림: ${nowLab.joinToString(", ")} (지금 질문의 그림. 이 프롬프트 앞에 붙인 차례대로. 앞 질문의 그림은 다시 붙이지 않음)\n\n"
                          else "붙인 그림: 없음 (앞 질문의 그림은 다시 붙이지 않음)\n\n"
                prompt += filesPrompt(ready, prior.size)
                prompt += "받은 원문 (법제처 국가법령정보센터에서 받은 것):\n" + (if (mats.isNotEmpty()) mats.joinToString("\n\n") else "(아직 없음)") + "\n\n"
                prompt += "지금 질문" + (if (nowLab.isNotEmpty() || nowFiles.isNotEmpty()) " (${(nowLab + nowFiles).joinToString(", ")} 붙임)" else "") + ":\n${q.ifEmpty { "(글 없이 그림·파일만)" }}"
                if (last) prompt += "\n\n원문 요청은 더 할 수 없음. 받은 원문으로 답함."
                val r = call(Py.str(b, "provider").ifEmpty { "auto" }, b.optJSONObject("models"), Py.str(b, "system"), prompt,
                    web = web, line = "ask", images = imgs, docs = ready.docs)
                text = r.first; info = r.second
                info.optString("switchNote", "").takeIf { it.isNotEmpty() }?.let { note = it }
                info.remove("switchNote")
                sec += info.optLong("sec", 0)
                val req = lawRequest(text) ?: break
                if (last) throw IllegalStateException("AI가 원문을 받은 뒤에도 답 대신 원문을 다시 요청했어요. 다시 물어 주세요.")
                var new = 0
                for (no in req.first) if (no !in gotCases) {
                    val g = lawCase(no); gotCases[no] = g
                    mats.add(if (g.first) g.second else "### 판례 $no: 못 찾음 (${g.second}). 이 번호는 답에 쓰지 않음.")
                    new++
                }
                for (k in req.second) {
                    val lab = lawLabel(k)
                    if (lab !in gotLaws) {
                        val g = lawArticle(k); gotLaws[lab] = g
                        mats.add(if (g.first) g.second else "### 조문 $lab: 못 찾음 (${g.second}). 이 조문은 답에 쓰지 않음.")
                        new++
                    }
                }
                stuck = new == 0
            }
            val (read, answer, laws) = lawSplit(text)
            if (answer.isEmpty() && read.isEmpty()) throw IllegalStateException("AI 답이 비었어요. 다시 물어 주세요.")
            val now = Py.now()
            val got = JSONObject()
                .put("cases", JSONArray(gotCases.map { JSONObject().put("no", it.key).put("ok", it.value.first) }))
                .put("laws", JSONArray(gotLaws.map { JSONObject().put("label", it.key).put("ok", it.value.first) }))
            val turn = JSONObject().put("q", q).put("imgs", JSONArray(newImgs)).put("read", read).put("a", answer).put("laws", laws)
                .put("got", got).put("at", now).put("web", web)
            if (newFiles.isNotEmpty()) turn.put("files", AiFiles.toJson(newFiles))
            for (k in info.keys()) turn.put(k, info.get(k))
            turn.put("sec", sec)
            turns.put(turn)
            conv.put("v", 1).put("at", now)
            Py.write(lawFile(cid), conv.toString())
            Panrye.changed()
            return if (note.isNotEmpty()) JSONObject(conv.toString()).put("switchNote", note) else conv
        }
    }

    // ───────── 법제처에 없는 판례(pyw web_*) ─────────

    private val WEB_LABELS = setOf("사건", "피고인", "상고인", "피상고인", "변호인", "국선변호인", "검사", "원심판결", "제1심판결", "환송판결", "환송전판결",
        "원심결정", "제1심결정", "판결선고", "선고", "선고일", "선고일자", "종국일", "결정일", "결정선고", "변론종결",
        "원고", "피고", "항고인", "재항고인", "피항고인", "피재항고인", "신청인", "피신청인", "청구인", "피청구인", "재심청구인",
        "참가인", "보조참가인", "원고보조참가인", "피고보조참가인", "독립당사자참가인", "승계참가인", "원고승계참가인",
        "소송대리인", "대리인", "법정대리인", "특별대리인", "청구인대리인", "피해자", "배상신청인", "사건본인", "이해관계인",
        "채권자", "채무자", "제3채무자", "상대방", "제청법원", "제청신청인", "당해사건", "재심대상판결")
    private val WEB_ROLES = setOf("상고인", "피상고인", "항고인", "재항고인", "피항고인", "피재항고인", "참가인", "신청인", "피신청인")
    private val WEB_META = setOf("사건", "판결선고", "선고", "선고일", "선고일자", "종국일", "결정일", "결정선고")
    private val WEB_PAGE = Regex("^\\s*-\\s*\\d{1,3}\\s*-\\s*$")
    private val WEB_HEAD = Regex("^\\s*(?:\\d{1,2}\\.|[가-하]\\.|\\(\\d{1,2}\\)|\\([가-하]\\)|\\d{1,2}\\)|[가-하]\\))\\s")
    private val WEB_TITLES = listOf("대법관", "대법원장", "재판관", "판사")
    private val WEB_SIGN = Regex("^\\s*(?:(?:재판장|주심)\\s*)?(?:대법관|대법원장|재판관|판사)(?:\\s+[가-힣]{2,5}(?:\\((?:재판장|주심)\\))?)+\\s*$")
    private val WEB_COURT = Regex("대법원|헌법재판소|[가-힣]{2,12}(?:고등|지방|가정|행정|특허|회생)법원(?:[가-힣]{1,6}지원)?")
    private const val WEB_MAX = 500L * 1024 * 1024
    private const val WEB_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Safari/537.36"
    private val webLocks = ConcurrentHashMap<String, Any>()

    private fun webNo(b: JSONObject): String {
        val no = Py.WS.replace(Py.str(b, "no"), "")
        if (!Regex("\\d{2,4}[가-힣]{1,3}\\d+").matches(no)) throw IllegalArgumentException("사건번호 모양이 맞지 않아요.")
        return no
    }

    private fun webKey(no: String) = sha1(no.toByteArray(Charsets.UTF_8)).take(16)
    private fun webPath(no: String) = File(cache, "net-${webKey(no)}.json")
    private fun webFailPath(no: String) = File(cache, "net-${webKey(no)}-fail.json")

    private fun webMeta(no: String, d: JSONObject): JSONObject = JSONObject().put("status", "ok").put("id", "net:" + webKey(no))
        .put("no", Py.str(d, "사건번호").ifEmpty { no }).put("court", Py.str(d, "법원명")).put("date", Py.str(d, "선고일자"))
        .put("name", Py.str(d, "사건명")).put("kind", Py.str(d, "판결유형")).put("src", d.optJSONObject("src") ?: JSONObject())

    private fun squash(s: Any?): String = Py.WS_RUN.replace(Py.s(s), "")

    private fun webYmd(s0: Any?): String {
        val s = Py.s(s0).trim()
        if (Regex("\\d{8}").matches(s)) return s
        val m = PLaw.LOWER_DATE.find(s) ?: return s
        return m.groupValues[1] + "%02d".format(m.groupValues[2].toInt()) + "%02d".format(m.groupValues[3].toInt())
    }

    private fun webHtml(s: Any?): String = Py.htmlEscape(Py.s(s).replace("\r", "").trim()).replace("\n", "<br/>")

    private fun webLinks(vararg lists: Any?): JSONArray {
        val out = JSONArray(); val seen = HashSet<String>()
        for (lst in lists) {
            val a = lst as? JSONArray ?: continue
            for (i in 0 until a.length()) {
                val x = a.opt(i)
                val u = (if (x is JSONObject) Py.s(x.opt("url")) else Py.s(x)).trim()
                if (!Regex("^https?://", RegexOption.IGNORE_CASE).containsMatchIn(u) || u.substringBefore('#') in seen) continue
                seen.add(u.substringBefore('#'))
                out.put(JSONObject().put("url", u).put("title", if (x is JSONObject) Py.s(x.opt("title")).trim() else ""))
            }
        }
        return out
    }

    /** 인터넷의 주소인지(이 기기·집 안·Tailscale 주소는 받지 않아요). 파이썬 ipaddress의 is_global과 같은 뜻 */
    private fun isGlobal(a: InetAddress): Boolean {
        if (a.isAnyLocalAddress || a.isLoopbackAddress || a.isLinkLocalAddress || a.isSiteLocalAddress || a.isMulticastAddress) return false
        val b = a.address.map { it.toInt() and 0xff }
        if (a is Inet4Address) {
            val (x, y, z) = Triple(b[0], b[1], b[2])
            if (x == 0 || x == 10 || x == 127 || x >= 240) return false
            if (x == 100 && y in 64..127) return false
            if (x == 169 && y == 254) return false
            if (x == 172 && y in 16..31) return false
            if (x == 192 && y == 168) return false
            if (x == 192 && y == 0 && (z == 0 || z == 2)) return false
            if (x == 198 && (y == 18 || y == 19)) return false
            if (x == 198 && y == 51 && z == 100) return false
            if (x == 203 && y == 0 && z == 113) return false
            return true
        }
        if (a is Inet6Address) {
            if ((b[0] and 0xfe) == 0xfc) return false
            if (b[0] == 0x20 && b[1] == 0x01 && b[2] == 0x0d && b[3] == 0xb8) return false
            if (b.take(10).all { it == 0 } && b[10] == 0xff && b[11] == 0xff) return isGlobal(InetAddress.getByAddress(a.address.copyOfRange(12, 16)))
            return true
        }
        return false
    }

    private fun hostOk(url: String): Boolean = try {
        val u = URL(url)
        (u.protocol == "http" || u.protocol == "https") && u.host.isNotEmpty() && InetAddress.getAllByName(u.host).let { it.isNotEmpty() && it.all(::isGlobal) }
    } catch (e: Exception) { false }

    private const val QSAFE = ":/?&=%+,;@!$'()*~_.-"
    private fun quote(s: String): String {
        val sb = StringBuilder()
        for (ch in s) {
            if ((ch in 'a'..'z') || (ch in 'A'..'Z') || (ch in '0'..'9') || ch in QSAFE) sb.append(ch)
            else for (by in ch.toString().toByteArray(Charsets.UTF_8)) sb.append("%%%02X".format(by.toInt() and 0xff))
        }
        return sb.toString()
    }

    /** 주소의 파일을 받아요 → (내용, Content-Type). 넘겨주기(redirect)마다 집 안 주소가 아닌지 봐요. */
    private fun webFetch(url0: String): Pair<ByteArray, String> {
        var url = quote(url0.substringBefore('#'))
        for (hop in 0..10) {
            if (!hostOk(url)) throw IllegalArgumentException(if (hop == 0) "받을 수 없는 주소예요." else "집 안 주소로 넘어가는 곳은 받지 않아요.")
            val c = URL(url).openConnection() as HttpURLConnection
            try {
                c.instanceFollowRedirects = false
                c.connectTimeout = 40000; c.readTimeout = 40000
                c.setRequestProperty("User-Agent", WEB_UA)
                c.setRequestProperty("Accept", "application/pdf,text/html;q=0.9,*/*;q=0.8")
                val code = c.responseCode
                if (code in 300..399 && code != 304) {
                    val loc = c.getHeaderField("Location") ?: throw IOException("넘겨줄 주소가 없어요.")
                    url = quote(URL(URL(url), loc).toString())
                    continue
                }
                if (code !in 200..299) throw IOException("HTTP $code")
                val data = c.inputStream.use { readAll(it, WEB_MAX + 1) }
                if (data.size > WEB_MAX) throw IllegalArgumentException("파일이 너무 커요.")
                return Pair(data, c.contentType ?: "")
            } finally { c.disconnect() }
        }
        throw IOException("넘겨주기가 너무 많아요.")
    }

    /** PDF → 줄 목록. pyw는 pypdf를 쓰고 여기서는 pdfbox(PDFTextStripper)를 써요. 줄이 꺾인 자리의 빈칸은 다를 수 있어요. */
    private fun webPdfLines(data: ByteArray): List<String> {
        PDDocument.load(data).use { doc ->
            val st = PDFTextStripper()
            st.sortByPosition = true
            st.lineSeparator = "\n"
            val lines = st.getText(doc).replace("\r", "").replace("\u000c", "\n").split("\n")
            if (lines.sumOf { it.trim().length } < 200) throw IOException("PDF에서 글을 뽑지 못했어요.")
            return lines
        }
    }

    private fun decodeStrict(data: ByteArray, cs: String): String? = try {
        Charset.forName(cs).newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(data)).toString()
    } catch (e: Exception) { null }

    private fun webHtmlLines(data: ByteArray, ctype: String): List<String> {
        val head = String(data, 0, minOf(4096, data.size), Charsets.ISO_8859_1)
        val enc = Regex("charset=([\\w-]+)", RegexOption.IGNORE_CASE).find(ctype)?.groupValues?.get(1)
            ?: Regex("<meta[^>]+charset=[\"']?([\\w-]+)", RegexOption.IGNORE_CASE).find(head)?.groupValues?.get(1)
        var text: String? = null
        for (e in listOf(enc, "utf-8", "cp949")) { if (e.isNullOrEmpty()) continue; text = decodeStrict(data, e); if (text != null) break }
        var t = text ?: String(data, Charsets.UTF_8)
        t = Regex("(?is)<(script|style|noscript|head|svg|nav|footer)\\b.*?</\\1\\s*>").replace(t, "\n")
        t = Regex("(?i)<br\\s*/?>").replace(t, "\n")
        t = Regex("(?i)</?(?:p|div|li|tr|td|th|h[1-6]|section|article|table|ul|ol|dl|dd|dt|pre|blockquote)\\b[^>]*>").replace(t, "\n")
        t = Py.unescape(Regex("<[^>]+>").replace(t, "")).replace(" ", " ")
        return t.split("\n").map { Regex("[ \\t]+").replace(it, " ").trim() }.filter { it.isNotEmpty() }
    }

    private fun pySplit(s: String): List<String> = s.split(Regex("\\s+")).filter { it.isNotEmpty() }

    private fun webLabel(line: String): Pair<String, String>? {
        val tok = pySplit(line.replace("【", " ").replace("】", " "))
        if (tok.isEmpty()) return null
        var n = 0
        while (n < tok.size && n < 8 && Regex("[가-힣0-9]").matches(tok[n])) n++
        for (k in n downTo 2) { val j = tok.take(k).joinToString(""); if (j in WEB_LABELS) return Pair(j, tok.drop(k).joinToString(" ")) }
        val name = tok[0].trimEnd(',', ':', '：')
        if (name !in WEB_LABELS) return null
        val parts = arrayListOf(name)
        var i = 1
        while (i < tok.size && tok[i - 1].endsWith(",") && tok[i].trimEnd(',') in WEB_ROLES) { parts.add(tok[i].trimEnd(',')); i++ }
        return Pair(parts.joinToString(", "), tok.drop(i).joinToString(" "))
    }

    private val PARA_END = Regex("(?:[다음]\\.|\\.|:)\\s*$")

    private fun webParas(lines: List<String>, flow: Boolean): List<String> {
        val out = ArrayList<String>(); var brk = true
        for (l in lines) {
            if (l.isBlank()) { brk = true; continue }
            val new = !flow || brk || out.isEmpty() || (l.isNotEmpty() && l[0].isWhitespace()) ||
                    (WEB_HEAD.containsMatchIn(l) && PARA_END.containsMatchIn(out.last()))
            if (new) out.add(l.trimStart()) else out[out.size - 1] = out.last() + l
            brk = false
        }
        return out.map { Regex("[ \\t]+").replace(it, " ").trim() }.filter { it.isNotEmpty() }
    }

    private fun webSign(lines: List<String>): String {
        var title = ""; val names = ArrayList<String>()
        for (l in lines) {
            if (l.isBlank() || WEB_PAGE.containsMatchIn(l)) continue
            if (!l.contains("___")) {
                if (names.isEmpty() && WEB_SIGN.containsMatchIn(l)) return Py.WS_RUN.replace(l, " ").trim()
                break
            }
            val t = Regex("주\\s+심").replace(Regex("재\\s*판\\s*장").replace(Regex("_+").replace(l, " "), "재판장"), "주심")
            val tok = pySplit(t)
            val role = tok.firstOrNull { it == "재판장" || it == "주심" } ?: ""
            if (title.isEmpty()) title = tok.firstOrNull { it in WEB_TITLES } ?: ""
            for (x in tok) if (Regex("[가-힣]{2,5}").matches(x) && x != "재판장" && x != "주심" && x !in WEB_TITLES) names.add(x + (if (role.isNotEmpty()) "($role)" else ""))
        }
        return if (names.isNotEmpty()) ("$title " + names.joinToString(" ")).trim() else ""
    }

    private fun webParse(lines0: List<String>, flow: Boolean, no: String): JSONObject? {
        val L = lines0.map { it.replace("\r", "") }.filter { !WEB_PAGE.containsMatchIn(it) }
        fun key(l: String) = Regex("[\\s【】\\[\\]:：]").replace(l, "")
        val ju = L.indexOfFirst { key(it) == "주문" }
        var iy = -1
        for (i in (ju + 1) until L.size) if (key(L[i]) == "이유") { iy = i; break }
        if (iy < 0) return null
        val end = if (ju >= 0) ju else iy
        val sq = squash(no)
        var hs = maxOf(0, end - 15)
        run { var i = end - 1; while (i > maxOf(-1, end - 40)) { if (squash(L[i]).contains(sq)) { hs = i; return@run }; i-- } }
        var court = ""; var kind = ""; var date = ""; var title = ""
        val fields = ArrayList<Array<String>>()
        fun courtKind(l: String) {
            val s = squash(l)
            val c = WEB_COURT.find(s)
            if (c != null && (s.length <= 20 || s.contains(sq)) && court.isEmpty()) court = c.value
            if ((s == "판결" || s == "결정" || s == "명령" || (s.contains(sq) && Regex("(판결|결정)$").containsMatchIn(s))) && kind.isEmpty()) kind = s.takeLast(2)
            if (s.contains(sq) && date.isEmpty()) date = if (PLaw.LOWER_DATE.containsMatchIn(s)) webYmd(s) else ""
        }
        for (l in L.subList(maxOf(0, hs - 8), maxOf(maxOf(0, hs - 8), hs))) courtKind(l)
        for (l in L.subList(hs, maxOf(hs, end))) {
            if (l.isBlank()) continue
            val lab = webLabel(l)
            if (lab != null) fields.add(arrayOf(lab.first, lab.second.trim()))
            else if (fields.isNotEmpty()) fields.last()[1] = (fields.last()[1] + " " + l.trim()).trim()
            else courtKind(l)
        }
        for ((k, v) in fields.map { Pair(it[0], it[1]) }) {
            if (k == "사건" && title.isEmpty())
                title = Py.WS_RUN.replace(Regex("\\d{2,4}\\s*[가-힣]{1,3}\\s*\\d+|\\(병합\\)|[,·]").replace(v, " "), " ").trim()
            else if (k in WEB_META && k != "사건" && PLaw.LOWER_DATE.containsMatchIn(v)) date = webYmd(v)
        }
        val rs = L.subList(iy + 1, L.size)
        val cut = rs.indexOfFirst { it.contains("___") || WEB_SIGN.containsMatchIn(it) }.let { if (it < 0) rs.size else it }
        val reason = webParas(rs.subList(0, cut), flow)
        if (reason.sumOf { it.length } < 100) return null
        val sign = webSign(rs.subList(cut, rs.size))
        val body = ArrayList<String>()
        for (f in fields) if (f[0] !in WEB_META) body.add("【${f[0]}】 ${f[1]}".trim())
        val jumun = if (ju >= 0) webParas(L.subList(ju + 1, iy), flow) else emptyList()
        if (jumun.isNotEmpty()) { body.add("【주 문】"); body.addAll(jumun) }
        body.add("【이 유】"); body.addAll(reason); if (sign.isNotEmpty()) body.add(sign)
        return JSONObject().put("사건명", title).put("법원명", court).put("선고일자", date).put("판결유형", kind).put("판례내용", body.joinToString("\n"))
    }

    private fun webDocFrom(url: String, no: String): JSONObject? {
        val (data, ctype) = webFetch(url)
        val isPdf = data.size >= 5 && String(data, 0, 5, Charsets.ISO_8859_1) == "%PDF-" || ctype.lowercase().contains("pdf")
        val lines = if (isPdf) webPdfLines(data) else webHtmlLines(data, ctype)
        if (!squash(lines.joinToString("")).contains(squash(no))) return null
        return webParse(lines, isPdf, no)
    }

    private fun webFail(no: String, why: String): JSONObject {
        val d = JSONObject().put("status", "fail").put("why", why).put("at", Py.now())
        Py.write(webFailPath(no), d.toString())
        Panrye.changed()
        return d
    }

    private fun webCase(b: JSONObject): JSONObject {
        val no = webNo(b)
        val path = webPath(no); val fpath = webFailPath(no); val force = tru(b.opt("force"))
        if (!force || !tru(b.opt("run"))) {
            if (path.exists()) readJ(path)?.let { return webMeta(no, it) }
            if (fpath.exists() && !force) readJ(fpath)?.let { return it }
        }
        if (!tru(b.opt("run"))) return JSONObject().put("status", "none")
        synchronized(webLocks.getOrPut(no) { Any() }) {
            if (!force && path.exists()) readJ(path)?.let { return webMeta(no, it) }
            val models = b.optJSONObject("models"); val par = b.opt("par")
            fun asker(system: String, prompt: String): (String) -> Pair<String, JSONObject> = { p -> call(p, models, system, prompt, web = true, par = par) }
            val r1 = AiCall.json(asker(Py.str(b, "system"), Py.str(b, "prompt")), Py.str(b, "provider").ifEmpty { "auto" }, true)
            var info = r1.second
            var note = info.optString("switchNote", ""); info.remove("switchNote")
            val found = r1.third as? JSONObject ?: JSONObject()
            val orig = webLinks(found.opt("original")); val more = webLinks(found.opt("sources"))
            var doc: JSONObject? = null; var got: JSONObject? = null
            val all = webLinks(orig, more)
            for (i in 0 until all.length()) {
                val it = all.getJSONObject(i)
                doc = try { webDocFrom(it.getString("url"), no) } catch (e: Exception) { null }
                if (doc != null) { got = it; break }
            }
            if (doc != null) {
                doc.put("src", JSONObject().put("kind", "원문").put("urls", JSONArray().put(got!!.getString("url"))).put("titles", JSONArray().put(got.getString("title"))))
            } else {
                if (found.opt("found") == false && orig.length() == 0 && more.length() == 0) return webFail(no, "인터넷에서도 이 사건번호의 판결을 찾지 못했어요.")
                val c = Calendar.getInstance()
                val seenL = ArrayList<String>()
                for (i in 0 until all.length()) { val x = all.getJSONObject(i); seenL.add("- ${x.optString("title").ifEmpty { "자료" }}: ${x.optString("url")}") }
                val seen = seenL.joinToString("\n").ifEmpty { "(없음)" }
                val prompt = "찾을 사건번호: $no\n오늘: ${c.get(Calendar.YEAR)}. ${c.get(Calendar.MONTH) + 1}. ${c.get(Calendar.DAY_OF_MONTH)}.\n\n" +
                        "앞에서 찾은 자료 (판결문 원문 파일은 받지 못했어요):\n$seen"
                val r2 = AiCall.json(asker(Py.str(b, "write"), prompt), info.optString("provider").ifEmpty { Py.str(b, "provider").ifEmpty { "auto" } }, true)
                info = r2.second
                if (note.isEmpty()) note = info.optString("switchNote", "")
                info.remove("switchNote")
                val w = r2.third as? JSONObject ?: JSONObject()
                var text = Py.s(w.opt("body")).trim()
                if (w.opt("found") == false || text.isEmpty())
                    return webFail(no, if (orig.length() == 0 && more.length() == 0) "인터넷에서도 이 판결을 다룬 자료를 찾지 못했어요." else "인터넷에서 자료는 찾았지만 판결문으로 채우지 못했어요.")
                if (!Regex("【\\s*이\\s*유\\s*】").containsMatchIn(text)) text = "【이 유】\n$text"
                doc = JSONObject().put("사건명", Py.s(w.opt("title")).trim()).put("법원명", Py.s(w.opt("court")).trim())
                    .put("선고일자", webYmd(w.opt("date"))).put("판결유형", Py.s(w.opt("kind")).trim())
                    .put("판시사항", Py.s(w.opt("holding"))).put("판결요지", Py.s(w.opt("summary")))
                    .put("참조조문", Py.s(w.opt("laws"))).put("참조판례", Py.s(w.opt("cases"))).put("판례내용", text)
                val src = webLinks(w.opt("sources"), orig, more)
                val urls = JSONArray(); val titles = JSONArray()
                for (i in 0 until src.length()) { urls.put(src.getJSONObject(i).getString("url")); titles.put(src.getJSONObject(i).getString("title")) }
                doc.put("src", JSONObject().put("kind", "검색").put("urls", urls).put("titles", titles))
            }
            for ((k, v) in listOf("사건명" to found.opt("title"), "법원명" to found.opt("court"), "판결유형" to found.opt("kind")))
                if (Py.str(doc, k).isBlank()) doc.put(k, Py.s(v).trim())
            if (Py.str(doc, "선고일자").isEmpty()) doc.put("선고일자", webYmd(found.opt("date")))
            if (Py.str(doc, "법원명").isEmpty() && no.contains("헌")) doc.put("법원명", "헌법재판소")
            if (Py.str(doc, "판결유형").isEmpty()) doc.put("판결유형", if (no.contains("헌")) "결정" else "판결")
            for (k in listOf("판시사항", "판결요지", "참조조문", "참조판례", "판례내용")) doc.put(k, webHtml(doc.opt(k)))
            doc.put("사건번호", no).put("at", Py.now()).put("provider", info.opt("provider") ?: JSONObject.NULL).put("model", info.opt("model") ?: JSONObject.NULL)
            Py.write(path, doc.toString())
            fpath.delete()
            Panrye.changed()
            val out = webMeta(no, doc)
            return if (note.isNotEmpty()) out.put("switchNote", note) else out
        }
    }

    fun webRequest(b: JSONObject): JSONObject {
        val no = webNo(b)
        if (!tru(b.opt("run")) || (!tru(b.opt("force")) && (webPath(no).exists() || webFailPath(no).exists()))) return webCase(b)
        return Jobs.start("web:$no:${if (tru(b.opt("force"))) 1 else 0}") { webCase(b) }
    }

    // ───────── 노트앱 AI 형광펜(pyw pagemark). 답은 이 기기의 files/panrye/pagemark에만 둬요. ─────────

    private const val PAGEMARK_V = 2
    private val pmLocks = ConcurrentHashMap<String, Any>()

    private val PAGEMARK_SYS = (if (BuildConfig.IS_PUBLIC)
        "당신은 법률 실무자와 일반인의 판례와 법 이해를 돕습니다. 법률 서적(판례집·교재·문서) 한 쪽을 찍은 이미지를 보고, 핵심 형광펜처럼 칠할 곳만 정해 아래 모양의 JSON 하나만 답합니다. JSON 밖에는 아무것도 쓰지 않습니다."
    else
        "당신은 한국 변호사시험 수험생의 판례 공부를 돕습니다. 수험서(판례집·교재) 한 쪽을 찍은 이미지를 보고, 수험서 형광펜처럼 칠할 곳만 정해 아래 모양의 JSON 하나만 답합니다. JSON 밖에는 아무것도 쓰지 않습니다.") + """

이미지 왼쪽에는 줄마다 빨간 숫자가 붙어 있습니다. 그 숫자가 줄 번호입니다. 이미지가 여러 장이면 번호는 이어집니다.
줄마다 '글자 층'이 함께 올 수 있습니다. PDF 안에 든 글자인데 틀린 곳(특히 한글)과 빠진 곳이 많습니다. 늘 이미지의 글자를 먼저 읽고, 글자 층은 이미지에서 알아보기 어려운 곳의 도움으로만 씁니다.

{"lines": [{"n": 줄 번호, "chunks": [{"text": 어구, "role": "c", "r", "p", "d", "" 중 하나, "lite": true 또는 false}]}]}
- "lines": 칠할 곳이 있는 줄과, 판례 번호(사건번호, 예: 2022도10272, 92도917, 2019헌마123)나 조문(예: 형법 제250조, 제13조의2)이 든 줄을 씁니다. 판례 번호나 조문이 든 줄은 제목 줄(예: "대법원 2024. 11. 28. 선고 2022도10272 판결")이라도 늘 쓰고, 칠할 곳이 없으면 그 줄의 글자를 모두 role ""인 어구로 씁니다. 제목, 쪽 번호, 머리말·꼬리말, 목차, 표의 칸 이름처럼 칠할 곳도 판례 번호도 조문도 없는 줄은 쓰지 않습니다.
- "chunks": 그 줄의 글자를 왼쪽부터 빠짐없이 차례로 나눈 어구 덩어리입니다. 모든 "text"를 이어 붙이면 이미지에 보이는 그 줄의 글자가 띄어쓰기와 문장부호까지 그대로 나와야 합니다. 화면은 이 차례로 글자 자리를 세어 칠합니다.
- 판결문을 옮긴 문장(판례 문장)과 해설 문장을 모두 칠합니다. 한 문장이 여러 줄에 걸치면 문장 전체를 보고 정한 뒤, 줄마다 그 줄에 있는 부분만 나눠 씁니다.
  - 단, 저자의 부연 해설 문장은 판례 원문보다 절제해서 칠합니다. 해설에서 핵심 결론·기준 1~2어구만 주황(c)으로 칠하고, 설명적 배경이나 단순 예시는 칠하지 않음("")으로 비워 페이지 전체가 주황으로 뒤덮이지 않게 합니다.
- 색의 목적 (가장 중요): 주황(결론, c)만 이어 읽어도 핵심 판단과 요건이 하나의 완결된 문장으로 읽혀야 합니다. 분홍(논거, r)은 왜 그런 결론인지의 이유·근거입니다. 칠하지 않는 부분("")은 주황만 읽을 때 빠져도 뜻이 통하는 말만 고릅니다.
- **부정어·한정어 보호(필수)**: 결론의 방향을 뒤집거나 적용 범위를 좁히는 부정어('~할 수 없다', '~아니다', '~해당하지 않는다')와 한정어('~에 한하여', '오직', '반드시', '원칙적으로', '특별한 사정이 없는 한')는 절대 누락하거나 칠하지 않음("")으로 비우지 않습니다. 반드시 해당 결론(c) 또는 단서(d)에 포함합니다.
- 어구는 '-고, -며, -서, -면, -므로'나 쉼표처럼 말이 이어지는 끝에서 끊어, 한 덩어리에 한 가지 뜻만 담습니다.
  - 결론(c): 법리나 설명이 내리는 판단과 기준입니다.
  - 논거(r): '~므로', '~이상', '~는바', '~때문이다'처럼 이유를 대는 부분만입니다.
  - 주제(p): 그 문장이 무엇에 대한 말인지입니다(예: '~죄는', '~이란', '~경우에는', '~때에는', '~인지 여부는'). 이런 조건(요건) 부분은 논거가 아닙니다.
  - 단서(d): 예외입니다. '특별한 사정이 없는 한', '~지 않는 한', '~아닌 한'까지입니다.
  - 칠하지 않음(""): 칠하지 않아도 되는 덜 중요한 말입니다.
    - 문장 첫 잇는 말: '따라서', '앞서 본 바와 같이' 등
    - 결론 문장이 '(주어) … ~의 ~에 해당한다(속한다·포함된다)' 꼴일 때만, 주어부터 '~의'까지. 그 밖의 결론 문장 앞부분은 비우지 않습니다.
    - 사건번호, 참조 판례 괄호, 쪽 번호, 줄 앞의 번호·기호
  - "lite": 칠하는 어구 가운데 덜 중요한 어구 덩어리를 같은 색으로 연하게 칠할 때 true입니다. '~, ~, ~ 등을 (종합적으로) 고려할 때'처럼 판단 재료를 늘어놓은 고려 요소나 부수적 수식구, 그리고 교재에 정리된 **학설 대립·소수설·반대 입장(판례의 최종 결론이 아닌 견해)**은 반드시 `lite: true`로 칠해 판례 결론(`lite: false`)과 시각적으로 뚜렷이 구분합니다. 낱말 하나('그', '이러한' 등)는 절대 연하게 하지 않습니다. 그 밖에는 false입니다.
  - 형광펜 예: "[p]담당 공무원들 모두의 공모 또는 양해 아래 부정한 행위가 이루어졌다면 [r]이로 말미암아 오인 등을 일으킨 상대방이 있다고 할 수 없으므로, [""]그러한 행위는 위계에 의한 공무집행방해죄에서의 [c]위계에 해당한다고 볼 수 없다" (문장 첫 '따라서'는 "")
- 판례 번호와 조문은 이미지에 있는 것만 씁니다. 지어내지 않습니다. 판례 번호의 글자(연도, 부호 글자 '도'·'다' 등, 번호)가 이미지에서 분명히 읽히지 않으면 그 글자 자리에 ?를 씁니다. 짐작해서 채우지 않습니다."""

    private fun pmModels(st: JSONObject): JSONObject {
        fun one(m: String, e: String) = JSONObject().put("model", Py.str(st, m)).put("effort", Py.str(st, e))
        return JSONObject().put("claude", one("cm", "ce")).put("codex", one("xm", "xe"))
    }

    /** 파이썬 json.dumps(ensure_ascii=False)의 글 모양 */
    private fun pyStr(s: String): String {
        val sb = StringBuilder("\"")
        for (ch in s) when {
            ch == '"' -> sb.append("\\\""); ch == '\\' -> sb.append("\\\\")
            ch == '\n' -> sb.append("\\n"); ch == '\r' -> sb.append("\\r"); ch == '\t' -> sb.append("\\t")
            ch == '\b' -> sb.append("\\b"); ch == '\u000c' -> sb.append("\\f")
            ch < ' ' -> sb.append("\\u%04x".format(ch.code))
            else -> sb.append(ch)
        }
        return sb.append('"').toString()
    }

    private data class Row(val n: Int, val img: Int, val hint: String)

    /** 캐시 키 생성: 포맷 버전, 쪽 이미지, 줄 목록 기반 */
    private fun pmKey(v: Int, datas: List<ByteArray>, rows: List<Row>): String {
        val h = MessageDigest.getInstance("SHA-1")
        h.update("v$v".toByteArray(Charsets.UTF_8))
        for (d in datas) h.update(MessageDigest.getInstance("SHA-1").digest(d))
        h.update(rows.joinToString(", ", "[", "]") { "{\"hint\": ${pyStr(it.hint)}, \"img\": ${it.img}, \"n\": ${it.n}}" }.toByteArray(Charsets.UTF_8))
        return h.digest().joinToString("") { "%02x".format(it) }.take(32)
    }

    private fun intOf(v: Any?): Int? = when (v) {
        is Int -> v; is Long -> v.toInt()
        is Number -> v.toDouble().let { if (it == Math.floor(it)) it.toInt() else it.toInt() }
        is String -> v.trim().toIntOrNull()
        else -> null
    }

    fun pagemark(b: JSONObject): JSONObject {
        val imgs = b.optJSONArray("images")
        val lines = b.optJSONArray("lines")
        if (imgs == null || imgs.length() == 0) throw IllegalArgumentException("쪽 그림이 없어요.")
        if (lines == null || lines.length() == 0) throw IllegalArgumentException("줄 목록 모양이 맞지 않아요.")
        val datas = ArrayList<ByteArray>()
        for (i in 0 until imgs.length()) {
            val data = try { Base64.decode(Py.s(imgs.opt(i)), Base64.DEFAULT) } catch (e: Exception) { throw IllegalArgumentException("쪽 그림을 읽지 못했어요.") }
            if (data.size < 2 || data[0] != 0xff.toByte() || data[1] != 0xd8.toByte() || data.size > 8_000_000) throw IllegalArgumentException("쪽 그림은 JPEG로 받아요.")
            datas.add(data)
        }
        val rows = ArrayList<Row>()
        for (i in 0 until lines.length()) {
            val ln = lines.opt(i) as? JSONObject ?: throw IllegalArgumentException("줄 목록 모양이 맞지 않아요.")
            val n = intOf(ln.opt("n")) ?: throw IllegalArgumentException("줄 번호 모양이 맞지 않아요.")
            val img = intOf(ln.opt("img")) ?: throw IllegalArgumentException("줄 번호 모양이 맞지 않아요.")
            if (img !in 1..datas.size) throw IllegalArgumentException("줄 번호 모양이 맞지 않아요.")
            rows.add(Row(n, img, Py.WS_RUN.replace(Py.s(ln.opt("hint")), " ")))
        }
        if (tru(b.opt("cache_only"))) {
            val v = if (tru(b.opt("v"))) intOf(b.opt("v")) ?: throw IllegalArgumentException("판 번호 모양이 맞지 않아요.") else PAGEMARK_V
            if (v !in 1..PAGEMARK_V) throw IllegalArgumentException("판 번호 모양이 맞지 않아요.")
            val old = readJ(File(Panrye.pmDir, pmKey(v, datas, rows) + ".json")) ?: return JSONObject().put("miss", true).put("v", v)
            if (!old.has("v")) old.put("v", v)
            return old
        }
        val key = pmKey(PAGEMARK_V, datas, rows)
        val f = File(Panrye.pmDir, "$key.json")
        if (!tru(b.opt("force"))) readJ(f)?.let { return it }
        return Jobs.start("pagemark:$key:${if (tru(b.opt("force"))) 1 else 0}") { pagemarkRun(key, f, b, datas, rows) }
    }

    private fun pagemarkRun(key: String, f: File, b: JSONObject, datas: List<ByteArray>, rows: List<Row>): JSONObject {
        synchronized(pmLocks.getOrPut(key) { Any() }) {
            if (!tru(b.opt("force"))) readJ(f)?.let { return it }
            val st = Panrye.prepsetLoad().optJSONObject("set") ?: JSONObject()
            val prov = Py.str(st, "ai").ifEmpty { "auto" }
            val files = datas.mapIndexed { i, d -> AiImg("그림 ${i + 1}", "image/jpeg", d) }
            val nums = rows.joinToString(", ") { it.n.toString() }
            val prompt = "${if (BuildConfig.IS_PUBLIC) "법률 문서 PDF" else "수험서 PDF"} ${intOf(b.opt("page")) ?: 0}쪽의 그림 ${files.size}장입니다. 줄 번호: $nums\n" +
                    "줄마다 그림 번호와 글자 층(도움말, 틀릴 수 있음):\n" +
                    rows.joinToString("\n") { "${it.n} (그림 ${it.img}): ${it.hint.ifEmpty { "(없음)" }}" }
            val (text, info) = bgTurn { call(prov, pmModels(st), PAGEMARK_SYS, prompt, images = files, bg = true) }
            val note = info.optString("switchNote", ""); info.remove("switchNote")
            val data = OBJ.find(text)?.let { try { JSONObject(it.value) } catch (e: Exception) { null } }
            val dl = data?.optJSONArray("lines") ?: throw IllegalStateException("AI 답을 읽지 못했어요.")
            val known = rows.map { it.n }.toSet()
            val out = JSONArray()
            for (i in 0 until dl.length()) {
                val ln = dl.opt(i) as? JSONObject ?: continue
                val chs = ln.optJSONArray("chunks") ?: continue
                val n = intOf(ln.opt("n")) ?: continue
                if (n !in known) continue
                val ch = JSONArray()
                for (j in 0 until chs.length()) {
                    val c = chs.opt(j) as? JSONObject ?: continue
                    val role = Py.s(c.opt("role")).takeIf { it in setOf("c", "r", "p", "d") } ?: ""
                    ch.put(JSONObject().put("text", Py.s(c.opt("text"))).put("role", role).put("lite", c.opt("lite") == true))
                }
                if (ch.length() > 0) out.put(JSONObject().put("n", n).put("chunks", ch))
            }
            val res = JSONObject().put("lines", out).put("ai", info).put("at", Py.now()).put("v", PAGEMARK_V)
            Py.write(f, res.toString())
            return if (note.isNotEmpty()) JSONObject(res.toString()).put("switchNote", note) else res
        }
    }
}
