package com.lovemyshelf.lawplayer

import android.os.Handler
import android.os.Looper
import com.tom_roush.pdfbox.pdmodel.PDDocument
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import kotlin.math.ln
import kotlin.math.max

/**
 * 채팅 지침. 사용자가 고치는 '답변 지침'(모든 채팅)과 앱이 늘 붙이는 규칙(원문 요청·그림·조문 목록·사건번호 꼴)을 나눠 둬요.
 * 보내는 차례: 앱 규칙 → 모든 채팅 지침 → 프로젝트 지침. 프로젝트 지침이 앞의 것과 부딪히면 프로젝트 지침을 따르라고 적어요.
 */
object ChatGuide {
    private const val HEAD = "## 답변 원칙"
    private const val RULES = "\n1. 판례·조문 원문"

    private fun cut(all: String): String {
        val a = all.indexOf(HEAD); val b = all.indexOf(RULES)
        return if (a >= 0 && b > a) all.substring(a, b).trim() else ""
    }

    /** 처음 지침: 법률 질문 지침의 '답변 원칙' 부분 */
    val DEFAULT: String get() = cut(LawPrompts.AI_LAW)

    /** 앱이 늘 붙이는 규칙(사용자 칸에는 없음) */
    val RULES_TEXT: String get() {
        val all = LawPrompts.AI_LAW
        val b = all.indexOf(RULES)
        return if (b >= 0) all.substring(b + 1).trim() else ""
    }

    /** 지금 지침. 고친 적이 없고 예전 '법률 질문 창' 지침을 고쳐 두었으면 그 '답변 원칙'을 써요. */
    fun user(): String {
        AppSet.chatGuide?.let { return it }
        if (LawPrompts.promptMine("law") != null) cut(LawPrompts.sysP("law")).takeIf { it.isNotBlank() }?.let { return it }
        return DEFAULT
    }

    fun isMine(): Boolean = AppSet.chatGuide != null
    fun save(t: String?) { AppSet.chatGuide = t?.takeIf { it.trim() != DEFAULT.trim() } }

    /** 시스템 프롬프트. kind: chat(보통 채팅) · case(판결문을 보며) · rule(법리 탭 설명에 이어 묻기) */
    fun system(kind: String, proj: JSONObject?): String {
        val role = LawPrompts.AI_ROLE
        val u = LawPrompts.AI_USER
        val sb = StringBuilder()
        sb.append(when (kind) {
            "case" -> "$role ${u}가 판결문을 보며 AI 채팅으로 묻는 질문에 답합니다. 프롬프트에는 지금 보는 판례 자료, 앞 대화, 받은 원문, 지금 질문이 차례로 있습니다."
            "rule" -> "$role ${u}가 법리·조문 탭에서 AI가 쓴 설명을 읽고 이어 묻는 질문에 답합니다. 프롬프트에는 그 법리·조문과 설명, 앞 대화, 받은 원문, 지금 질문이 차례로 있습니다."
            else -> "$role ${u}가 AI 채팅에서 묻는 질문에 답합니다. 질문에는 책 일부를 찍은 이미지, 파일, 인용한 글이 붙어 있을 수 있습니다. 프롬프트에는 앞 대화, 붙인 이미지의 번호, 받은 원문, 지금 질문이 차례로 있습니다."
        })
        if (proj != null) sb.append(" 이 채팅은 프로젝트에 속하며, 프로젝트 파일이 있으면 프롬프트 맨 앞에 있습니다.")
        sb.append("\n\n## 프로그램 규칙 (늘 지킴)\n").append(RULES_TEXT)
        sb.append("\n5. 프롬프트에 '인용한 글'이 있으면 ${u}가 그 글을 가리키며 묻는 것입니다.")
        if (kind == "case") sb.append("\n6. 판결 이유 앞의 문장 번호(p3s1 같은 것)는 ${u} 화면에 보이지 않으므로 답에 쓰지 않습니다.")
        sb.append("\n\n## 답변 지침 (모든 채팅)\n").append(user().trim())
        if (proj != null) {
            val g = proj.optString("guide").trim()
            if (g.isNotEmpty()) sb.append("\n\n## 프로젝트 지침 (프로젝트 「${proj.optString("name")}」)\n")
                .append("아래 지침은 이 프로젝트의 모든 채팅에 적용됩니다. 위 답변 지침과 부딪히면 이 프로젝트 지침을 따릅니다.\n").append(g)
        }
        return sb.toString()
    }
}

/**
 * 고른 AI·모델이 한 번에 받는 양(문맥 창, 토큰). 공식 문서로 확인한 것만 적고, 모르면 0이에요.
 * - 클로드 Opus 5·Fable 5 계열: 100만 토큰. https://platform.claude.com/docs/en/build-with-claude/context-windows
 */
object ChatCaps {
    const val SRC_CLAUDE = "https://platform.claude.com/docs/en/build-with-claude/context-windows"

    fun ctxTokens(prov: String, model: String): Long = when {
        prov == "claude" && (model.isEmpty() || model.startsWith("claude-opus-5") || model.startsWith("claude-fable-5")) -> 1_000_000L
        else -> 0L
    }

    /** 지금 채팅 설정으로 실제로 물을 (AI, 모델) */
    fun chosen(cfg: LawSet.AiCfg): Pair<String, String> {
        val cap = try { AiCaps.resolve(cfg.ai) } catch (_: Throwable) { null }
        val prov = when (cap?.id) { null -> cfg.ai; "codex-gpt" -> "codex"; else -> cap.id }
        val m = cfg.models.optJSONObject(prov)?.optString("model").orEmpty()
        return prov to if (prov == "claude") AiCall.claudeModel(m) else m
    }

    private fun calc(k: String): Double = LawSettingsCalc.value(LawSet.calcSnapshot(), k)
    /** 파일에 쓰는 몫(문맥 창 가운데) */
    val share: Double get() = calc("chat_file_share")
    /** 글자 하나를 토큰 몇 개로 어림하는지 */
    val tokPerChar: Double get() = calc("chat_tok_per_char")
    /** 고를 때 한 조각의 글자 수 */
    val chunkChars: Int get() = calc("chat_chunk_chars").toInt()
    /** 받는 양을 모르는 AI에 한 번에 보내는 파일 글자 수 */
    val unknownChars: Long get() = calc("chat_unknown_chars").toLong()

    /** 파일 글을 통째로 보낼 수 있는 글자 수: B = C · s / t (모르는 AI는 정해 둔 글자 수) */
    fun budgetChars(prov: String, model: String): Long {
        val c = ctxTokens(prov, model)
        if (c <= 0) return unknownChars
        return (c * share / max(0.05, tokPerChar)).toLong()
    }
}

/**
 * AI 채팅 저장소: 채팅(chat-<번호>.json)과 프로젝트(proj-<번호>.json)를 앱 자료 폴더(Panrye.cache)에 둬요.
 * 채팅 하나는 말 차례(node)의 나무예요. node 하나는 질문 하나와 그 답이고, parent가 같은 node끼리는 갈래(고친 질문·다시 받은 답)예요.
 * cur는 지금 보는 갈래의 맨 끝 node예요. 답을 받는 일은 화면과 따로 돌아서, 탭을 옮기거나 화면을 새로 만들어도 이어져요.
 */
object Chats {
    private val cache get() = Panrye.cache
    val ID = Regex("\\d{8}-\\d{6}-\\d{3}")
    private val CHAT_FILE = Regex("chat-(\\d{8}-\\d{6}-\\d{3})\\.json")
    private val PROJ_FILE = Regex("proj-(\\d{8}-\\d{6}-\\d{3})\\.json")
    private val OLD_LAW = Regex("ai-law-(\\d{8}-\\d{6}-\\d{3})\\.json")
    private val OLD_ASK = Regex("ai-ask-(\\d{8}-\\d{6}-\\d{3})\\.json")
    private val lock = Any()
    private val main = Handler(Looper.getMainLooper())
    private val pool = Executors.newCachedThreadPool()

    fun chatFile(id: String) = File(cache, "chat-$id.json")
    fun projFile(id: String) = File(cache, "proj-$id.json")

    private var lastId = ""
    fun newId(): String = synchronized(lock) {
        var t = System.currentTimeMillis()
        var id: String
        while (true) {
            id = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date(t)) + "-" + "%03d".format(t % 1000)
            if (id != lastId && !chatFile(id).exists() && !projFile(id).exists()) break
            t++
        }
        lastId = id
        id
    }

    private fun now(): Double = System.currentTimeMillis() / 1000.0

    // ───────── 바뀜 알림(메인 스레드) ─────────

    /** 채팅·프로젝트 목록이 바뀌면 부르는 함수(채팅 번호, 목록 전체면 "") */
    val listeners = CopyOnWriteArrayList<(String) -> Unit>()
    /** 답을 받는 일이 시작·끝나면(AI 상태 단추) */
    val busyListeners = CopyOnWriteArrayList<() -> Unit>()

    private fun changed(id: String) { main.post { for (l in listeners) try { l(id) } catch (_: Throwable) { } } }
    private fun busyChanged() { main.post { for (l in busyListeners) try { l() } catch (_: Throwable) { } } }

    // ───────── 목록 ─────────

    class Sum(val id: String, val title: String, val at: Double, val pinned: Boolean, val project: String,
              val kind: String, val created: Double, val no: String, val key: String)

    private var sums: HashMap<String, Sum>? = null

    private fun sumOf(c: JSONObject): Sum {
        val x = c.optJSONObject("ctx")
        return Sum(c.optString("id"), title(c), c.optDouble("at", 0.0), c.optBoolean("pinned"), c.optString("project"),
            c.optString("kind", "chat"), c.optDouble("created", 0.0), x?.optString("no").orEmpty(), x?.optString("key").orEmpty())
    }

    /** 채팅 제목: 정한 제목, 없으면 첫 질문 앞부분 */
    fun title(c: JSONObject): String {
        c.optString("title").trim().takeIf { it.isNotEmpty() }?.let { return it }
        val first = nodes(c).firstOrNull() ?: return "새 채팅"
        return startTitle(first.optString("q").ifBlank { first.optJSONObject("quote")?.optString("text").orEmpty() })
    }

    /** 제목이 오기 전에 쓰는 첫 질문 앞부분(24자) */
    fun startTitle(q: String): String {
        val t = q.replace(Regex("[「」]"), "").replace(Regex("\\s+"), " ").trim()
        return if (t.isEmpty()) "새 채팅" else if (t.length > 24) t.take(24) + "…" else t
    }

    /** 자료 폴더를 아직 정하지 않았으면(앱이 뜨기 전, 화면만 그리는 곳) 채팅·프로젝트가 없는 것으로 봐요 */
    private fun ready(): Boolean = try { Panrye.root; true } catch (_: UninitializedPropertyAccessException) { false }

    private fun ensure(): HashMap<String, Sum> = synchronized(lock) {
        sums?.let { return it }
        if (!ready()) return HashMap()
        migrate()
        val m = HashMap<String, Sum>()
        for (f in cache.listFiles() ?: emptyArray()) {
            val id = CHAT_FILE.matchEntire(f.name)?.groupValues?.get(1) ?: continue
            val c = Py.readJson(f) ?: continue
            if (nodes(c).isEmpty()) continue
            m[id] = sumOf(c)
        }
        sums = m
        m
    }

    /** 모든 채팅(최근 순) */
    fun list(): List<Sum> = ensure().values.sortedByDescending { it.at }

    /** 다른 기기 자료를 받은 뒤 등: 목록을 다시 읽어요 */
    fun reload() { synchronized(lock) { sums = null; projs = null }; changed("") }

    /** 채팅 하나. 예전 대화 파일을 아직 옮기지 않았으면 먼저 옮겨요(앱을 켜자마자 예전 탭을 되살릴 때). */
    fun load(id: String): JSONObject? {
        if (!ID.matches(id) || !ready()) return null
        ensure()
        return Py.readJson(chatFile(id))
    }

    private fun write(c: JSONObject) {
        val id = c.getString("id")
        Py.write(chatFile(id), c.toString())
        if (nodes(c).isNotEmpty()) ensure()[id] = sumOf(c) else ensure().remove(id)
    }

    /** 저장한 채팅을 고쳐요(디스크에서 다시 읽어 고친 뒤 저장) */
    fun edit(id: String, fn: (JSONObject) -> Unit): JSONObject? {
        val c = synchronized(lock) {
            val c = load(id) ?: return null
            fn(c)
            write(c)
            c
        }
        Panrye.changed(); changed(id)
        return c
    }

    /** 새 채팅(아직 저장하지 않음). 첫 질문을 보낼 때 저장해요. */
    fun fresh(kind: String = "chat", project: String = "", ctx: JSONObject? = null): JSONObject {
        val c = JSONObject().put("id", newId()).put("v", 2).put("kind", kind).put("title", "").put("auto", true)
            .put("created", now()).put("at", now()).put("pinned", false).put("project", project).put("nodes", JSONArray()).put("cur", "")
        if (ctx != null) c.put("ctx", ctx)
        return c
    }

    fun rename(id: String, t: String) { edit(id) { it.put("title", t.trim()).put("auto", t.isBlank()) } }
    fun pin(id: String, on: Boolean) { edit(id) { it.put("pinned", on) } }
    fun setProject(id: String, pid: String) { edit(id) { it.put("project", pid) } }

    fun delete(id: String) {
        stop(id)
        synchronized(lock) { chatFile(id).delete(); ensure().remove(id) }
        Panrye.changed(); changed("")
    }

    /** 찾기: 제목과 글에 q가 든 채팅(최근 순) */
    fun search(q: String): List<Sum> {
        val t = q.trim().lowercase(Locale.ROOT)
        if (t.isEmpty()) return list()
        return list().filter { s ->
            if (s.title.lowercase(Locale.ROOT).contains(t)) return@filter true
            val c = load(s.id) ?: return@filter false
            nodes(c).any { it.optString("q").lowercase(Locale.ROOT).contains(t) || it.optString("a").lowercase(Locale.ROOT).contains(t) }
        }
    }

    /** 그 판례(사건번호)나 법리(열쇠)에 붙은 가장 최근 채팅 */
    fun latestFor(kind: String, no: String, key: String): Sum? =
        list().firstOrNull { it.kind == kind && (if (kind == "rule") it.key == key else it.no == no) }

    // ───────── 말 차례 나무 ─────────

    fun nodes(c: JSONObject): List<JSONObject> {
        val a = c.optJSONArray("nodes") ?: return emptyList()
        return (0 until a.length()).mapNotNull { a.optJSONObject(it) }
    }

    fun node(c: JSONObject, nid: String): JSONObject? = nodes(c).firstOrNull { it.optString("id") == nid }
    fun children(c: JSONObject, pid: String): List<JSONObject> = nodes(c).filter { it.optString("p") == pid }

    /** 지금 갈래: 처음부터 cur까지 */
    fun path(c: JSONObject): List<JSONObject> = pathTo(c, c.optString("cur"))

    fun pathTo(c: JSONObject, nid: String): List<JSONObject> {
        val by = nodes(c).associateBy { it.optString("id") }
        val out = ArrayList<JSONObject>()
        var n = by[nid]
        var guard = 0
        while (n != null && guard++ < 10000) { out.add(n); n = by[n.optString("p")] }
        out.reverse()
        return out
    }

    /** nid에서 가장 최근 갈래를 따라 맨 끝 node */
    fun leaf(c: JSONObject, nid: String): String {
        var n = nid
        var guard = 0
        while (guard++ < 10000) {
            val ch = children(c, n)
            if (ch.isEmpty()) return n
            n = ch.last().optString("id")
        }
        return n
    }

    /** 갈래 고르기(‹ 1 / 2 ›) */
    fun select(id: String, nid: String) { edit(id) { c -> c.put("cur", leaf(c, nid)) } }

    private fun newNid(c: JSONObject): String {
        var m = 0
        for (n in nodes(c)) n.optString("id").removePrefix("n").toIntOrNull()?.let { if (it > m) m = it }
        return "n${m + 1}"
    }

    // ───────── 묻기 ─────────

    /**
     * 보낼 것. regen이 있으면 그 node의 질문을 그대로 다시 묻고(다시 답하기), editOf가 있으면 그 node의 갈래로 고친 질문을 물어요.
     * material은 판결문·법리 설명 같은, 이 채팅 화면이 함께 주는 자료예요(저장하지 않아요).
     */
    class Ask(
        val q: String,
        val quote: JSONObject? = null,
        val imgs: List<String> = emptyList(),
        val files: List<AiFiles.Att> = emptyList(),
        val regen: String = "",
        val editOf: String = "",
        val material: String = "",
        val cfg: LawSet.AiCfg,
        val web: Boolean = false
    )

    /** 답을 받는 중인 일 하나 */
    class Run(val chatId: String, val nodeId: String) {
        /** 화면에 보일 답(앱이 읽는 줄을 뺀 것) */
        @Volatile var shown = ""
        /** write: 쓰는 중, fetch: 판례·조문 원문을 받는 중 */
        @Volatile var phase = "write"
        /** 글자가 하나씩 오는 AI인지(클로드·코덱스) */
        @Volatile var streaming = false
        @Volatile var notePosted = false
        val stream = AiStream { raw -> shown = shownText(raw); poke(this) }
    }

    private val runs = ConcurrentHashMap<String, Run>()
    /** 답이 조금씩 올 때마다(채팅 번호) */
    val runListeners = CopyOnWriteArrayList<(String) -> Unit>()

    fun running(chatId: String): Run? = runs[chatId]
    fun busy(): Boolean = runs.isNotEmpty()
    fun stop(chatId: String) { runs[chatId]?.stream?.cancel() }

    private fun poke(r: Run) {
        if (r.notePosted) return
        r.notePosted = true
        main.postDelayed({
            r.notePosted = false
            for (l in runListeners) try { l(r.chatId) } catch (_: Throwable) { }
        }, 60)
    }

    private val REQ_HEAD = Regex("^[ \\t`]*\\[원문 요청\\]")
    private val LIST_HEAD = Regex("(?m)^[ \\t]*\\[조문 목록\\]")

    /** 받는 중인 글에서 앱이 읽는 줄(원문 요청·그림에서 읽은 글·조문 목록)을 빼요 */
    fun shownText(raw: String): String {
        var t = raw.trimStart()
        if (REQ_HEAD.containsMatchIn(t.take(40))) return ""
        LIST_HEAD.find(t)?.let { t = t.substring(0, it.range.first) }
        if (t.startsWith("[그림에서 읽은 글]")) {
            val k = t.indexOf("\n[답]")
            t = if (k >= 0) t.substring(k + 4) else ""
        }
        t = t.removePrefix("[답]")
        return t.trim()
    }

    /**
     * 질문을 채팅에 넣고 답을 받기 시작해요. 채팅이 아직 저장되지 않았으면(새 채팅) 이때 저장해요. 새 node 번호를 돌려줘요.
     * 실패는 node에 state "err"와 까닭으로 남아 화면이 빨간 줄로 보여요.
     */
    fun send(c0: JSONObject, a: Ask): String {
        val id = c0.getString("id")
        if (runs.containsKey(id)) throw IllegalStateException("이 채팅은 아직 답을 받는 중이에요. 끝나거나 멈춘 뒤에 보내 주세요.")
        val imgNames = if (a.imgs.isEmpty()) emptyList() else PAi.saveImages(JSONArray(a.imgs))
        val nid: String
        synchronized(lock) {
            val c = load(id) ?: JSONObject(c0.toString())
            val nodes = c.optJSONArray("nodes") ?: JSONArray().also { c.put("nodes", it) }
            nid = newNid(c)
            val n = JSONObject().put("id", nid).put("state", "wait").put("at", now())
            val base = node(c, a.regen.ifEmpty { a.editOf })
            when {
                a.regen.isNotEmpty() && base != null -> {
                    n.put("p", base.optString("p"))
                    for (k in listOf("q", "quote", "imgs", "files")) base.opt(k)?.let { n.put(k, it) }
                }
                a.editOf.isNotEmpty() && base != null -> {
                    n.put("p", base.optString("p")).put("q", a.q)
                    for (k in listOf("quote", "imgs", "files")) base.opt(k)?.let { n.put(k, it) }
                }
                else -> {
                    n.put("p", c.optString("cur")).put("q", a.q)
                    if (a.quote != null) n.put("quote", a.quote)
                    if (imgNames.isNotEmpty()) n.put("imgs", JSONArray(imgNames))
                    if (a.files.isNotEmpty()) n.put("files", AiFiles.toJson(a.files))
                }
            }
            nodes.put(n)
            c.put("cur", nid).put("at", now())
            if (c.optString("title").isBlank()) c.put("auto", true)
            write(c)
        }
        Panrye.changed(); changed(id)
        start(id, nid, a)
        return nid
    }

    /** 못 받은 답을 같은 자리에서 다시 받아요 */
    fun retry(id: String, nid: String, cfg: LawSet.AiCfg, web: Boolean, material: String = "") {
        if (runs.containsKey(id)) return
        edit(id) { c -> node(c, nid)?.put("state", "wait")?.put("err", "")?.put("at", now()) }
        start(id, nid, Ask("", cfg = cfg, web = web, material = material))
    }

    private fun start(id: String, nid: String, a: Ask) {
        val r = Run(id, nid)
        runs[id] = r
        busyChanged()
        try { AiBusy.begin("law:chat:$id") } catch (_: Throwable) { }
        pool.execute {
            try {
                AiStream.with(r.stream) { answer(r, a) }
            } catch (e: Throwable) {
                val stopped = e is AiStopped || r.stream.cancelled
                edit(id) { c ->
                    val n = node(c, nid) ?: return@edit
                    if (stopped) {
                        val part = r.shown.trim()
                        n.put("state", "stopped").put("a", part)
                    } else n.put("state", "err").put("err", LawUi.friendlyError(e))
                }
            } finally {
                runs.remove(id)
                try { AiBusy.end("law:chat:$id") } catch (_: Throwable) { }
                busyChanged()
                changed(id)
                main.post { for (l in runListeners) try { l(id) } catch (_: Throwable) { } }
            }
        }
    }

    /** 앞 질문을 프롬프트에 적는 꼴 */
    private fun pastText(i: Int, t: JSONObject, lab: List<String>): String {
        val sb = StringBuilder("[질문 ${i + 1}]")
        if (lab.isNotEmpty()) sb.append(" (${lab.joinToString(", ")} 붙였음)")
        sb.append("\n")
        t.optJSONObject("quote")?.let { qt ->
            sb.append("(인용한 글").append(qt.optString("no").let { if (it.isNotEmpty()) ", $it" else "" }).append(": 「")
                .append(qt.optString("text").trim()).append("」)\n")
        }
        sb.append(t.optString("q").ifBlank { "(글 없이 그림·파일만)" })
        if (t.optString("read").isNotEmpty()) sb.append("\n\n[그림에서 읽은 글 ${i + 1}]\n").append(t.optString("read"))
        sb.append("\n\n[답 ${i + 1}]\n").append(t.optString("a"))
        if (t.optString("state") == "stopped") sb.append("\n(사용자가 답을 도중에 멈춤)")
        return sb.toString()
    }

    private fun answer(r: Run, a: Ask) {
        val c = load(r.chatId) ?: throw IllegalStateException("채팅 파일을 찾지 못했어요.")
        val me = node(c, r.nodeId) ?: throw IllegalStateException("보낸 질문을 찾지 못했어요.")
        val before = pathTo(c, me.optString("p")).filter { it.optString("state") in setOf("ok", "stopped") }
        val kind = c.optString("kind", "chat")
        val proj = c.optString("project").takeIf { it.isNotEmpty() }?.let { proj(it) }
        val q = me.optString("q").trim()
        // 앞 대화
        val past = ArrayList<String>()
        var n = 0; var fn = 1
        for ((i, t) in before.withIndex()) {
            val k = t.optJSONArray("imgs")?.length() ?: 0
            val fk = AiFiles.Att.list(t.optJSONArray("files")).count { AiFiles.exists(it) }
            val lab = (1..k).map { "그림 ${n + it}" } + (0 until fk).map { "파일 ${fn + it}" }
            n += k; fn += fk
            past.add(pastText(i, t, lab))
        }
        val imgs = ArrayList<AiImg>()
        val nowLab = ArrayList<String>()
        val myImgs = me.optJSONArray("imgs")
        if (myImgs != null) for (i in 0 until myImgs.length()) { n++; nowLab.add("그림 $n"); imgs.add(PAi.imgOf("그림 $n", myImgs.optString(i))) }
        val prior = before.flatMap { AiFiles.Att.list(it.optJSONArray("files")).filter { f -> AiFiles.exists(f) } }
        val newFiles = AiFiles.Att.list(me.optJSONArray("files"))
        val ready = AiFiles.ready(prior + newFiles)
        imgs.addAll(ready.images)
        val nowFiles = newFiles.indices.map { "파일 ${prior.size + 1 + it}" }
        val quote = me.optJSONObject("quote")
        // 프로젝트 파일
        val cfg = a.cfg
        val (prov, model) = ChatCaps.chosen(cfg)
        var refs = ""
        val docs = ArrayList<AiDoc>(ready.docs)
        if (proj != null) {
            val pk = pack(proj, q + "\n" + quote?.optString("text").orEmpty(), prov, model)
            r.stream.head = pk.head
            imgs.addAll(0, pk.images)
            docs.addAll(0, pk.docs)
            refs = pk.refs
        }
        val system = ChatGuide.system(kind, proj)
        val gotCases = LinkedHashMap<String, Pair<Boolean, String>>()
        val gotLaws = LinkedHashMap<String, Pair<Boolean, String>>()
        val mats = ArrayList<String>()
        var sec = 0L; var info = JSONObject(); var text: String; var stuck = false; var note = ""
        r.streaming = prov == "claude" || prov == "codex"
        while (true) {
            val last = stuck
            val sb = StringBuilder()
            if (kind == "case") sb.append("지금 보는 판례 자료 (${c.optJSONObject("ctx")?.optString("no").orEmpty().ifEmpty { "없음" }})\n")
                .append(a.material.ifBlank { "(이 화면에서는 판결문을 함께 보내지 않음)" }).append("\n\n")
            if (kind == "rule") sb.append("법리·조문 탭의 글과 AI 설명\n").append(a.material.ifBlank { c.optJSONObject("ctx")?.optString("text").orEmpty() }).append("\n\n")
            sb.append(if (past.isNotEmpty()) "앞 대화 (오래된 것부터 모두):\n" + past.joinToString("\n\n") + "\n\n" else "앞 대화: (없음, 이번이 첫 질문)\n\n")
            sb.append(if (nowLab.isNotEmpty()) "붙인 그림: ${nowLab.joinToString(", ")} (지금 질문의 그림. 이 프롬프트 앞에 붙인 차례대로. 앞 질문의 그림은 다시 붙이지 않음)\n\n"
                      else "붙인 그림: 없음 (앞 질문의 그림은 다시 붙이지 않음)\n\n")
            sb.append(PAi.filesPrompt(ready, prior.size))
            sb.append("받은 원문 (법제처 국가법령정보센터에서 받은 것):\n").append(if (mats.isNotEmpty()) mats.joinToString("\n\n") else "(아직 없음)").append("\n\n")
            if (quote != null) {
                sb.append("인용한 글").append(quote.optString("no").let { if (it.isNotEmpty()) " ($it)" else "" }).append(":\n「")
                    .append(quote.optString("text").trim()).append("」\n\n")
            }
            sb.append("지금 질문").append(if (nowLab.isNotEmpty() || nowFiles.isNotEmpty()) " (${(nowLab + nowFiles).joinToString(", ")} 붙임)" else "")
                .append(":\n").append(q.ifEmpty { if (quote != null) "(인용한 글에 대해 설명해 주세요)" else "(글 없이 그림·파일만)" })
            if (last) sb.append("\n\n원문 요청은 더 할 수 없음. 받은 원문으로 답함.")
            r.phase = "write"
            r.stream.reset()
            val res = PAi.call(cfg.ai.ifEmpty { "auto" }, cfg.models, system, sb.toString(), web = a.web, line = "ask", images = imgs, docs = docs)
            text = res.first; info = res.second
            info.optString("switchNote", "").takeIf { it.isNotEmpty() }?.let { note = it }
            info.remove("switchNote")
            sec += info.optLong("sec", 0)
            val req = PAi.lawRequest(text) ?: break
            if (last) throw IllegalStateException("AI가 원문을 받은 뒤에도 답 대신 원문을 다시 요청했어요. 다시 보내 주세요.")
            r.phase = "fetch"; r.shown = ""; poke(r)
            var got = 0
            for (no in req.first) if (no !in gotCases) {
                val g = PAi.lawCase(no); gotCases[no] = g
                mats.add(if (g.first) g.second else "### 판례 $no: 못 찾음 (${g.second}). 이 번호는 답에 쓰지 않음.")
                got++
            }
            for (k in req.second) {
                val lab = PAi.lawLabel(k)
                if (lab !in gotLaws) {
                    val g = PAi.lawArticle(k); gotLaws[lab] = g
                    mats.add(if (g.first) g.second else "### 조문 $lab: 못 찾음 (${g.second}). 이 조문은 답에 쓰지 않음.")
                    got++
                }
            }
            stuck = got == 0
        }
        val (read, ans, laws) = PAi.lawSplit(text)
        if (ans.isEmpty() && read.isEmpty()) throw IllegalStateException("AI 답이 비었어요. 다시 보내 주세요.")
        val gotJ = JSONObject()
            .put("cases", JSONArray(gotCases.map { JSONObject().put("no", it.key).put("ok", it.value.first) }))
            .put("laws", JSONArray(gotLaws.map { JSONObject().put("label", it.key).put("ok", it.value.first) }))
        val firstAnswer = before.isEmpty()
        edit(r.chatId) { cc ->
            val nn = node(cc, r.nodeId) ?: return@edit
            nn.put("state", "ok").put("err", "").put("a", ans).put("read", read).put("laws", laws).put("got", gotJ)
                .put("at", now()).put("web", a.web).put("sec", sec)
            for (k in info.keys()) if (k != "sec") nn.put(k, info.get(k))
            if (refs.isNotEmpty()) nn.put("refs", refs) else nn.remove("refs")
            if (note.isNotEmpty()) nn.put("note", note)
            if (r.stream.cacheRead > 0) nn.put("cacheRead", r.stream.cacheRead)
            cc.put("at", now())
        }
        if (firstAnswer && AppSet.chatAutoTitle) autoTitle(r.chatId, q.ifBlank { quote?.optString("text").orEmpty() }, ans, cfg)
    }

    /** 첫 답을 받은 뒤 AI에게 짧은 제목을 받아요(사용자가 이름을 바꿨으면 그대로) */
    private fun autoTitle(id: String, q: String, a: String, cfg: LawSet.AiCfg) {
        val c = load(id) ?: return
        if (!c.optBoolean("auto", true) || c.optString("title").isNotBlank()) return
        pool.execute {
            try {
                val m = JSONObject(cfg.models.toString())
                m.optJSONObject("claude")?.put("effort", "low")
                m.optJSONObject("codex")?.put("effort", "low")
                val (t, _) = PAi.call(cfg.ai.ifEmpty { "auto" }, m,
                    "대화의 제목을 짓습니다. 한국어 명사구 하나만 답합니다. 15자 안팎, 따옴표·마침표·설명 없이.",
                    "질문:\n${q.take(600)}\n\n답의 앞부분:\n${a.take(600)}", line = "ask")
                val title = t.lines().map { it.trim() }.firstOrNull { it.isNotEmpty() }.orEmpty()
                    .replace(Regex("^[#*\\-\\s\"'「『]+|[\"'」』.。\\s]+$"), "").take(40)
                if (title.isNotEmpty()) edit(id) { cc -> if (cc.optBoolean("auto", true) && cc.optString("title").isBlank()) cc.put("title", title) }
            } catch (_: Throwable) { }
        }
    }

    // ───────── 예전 대화 옮기기 ─────────

    /** 예전 '법률 질문'(ai-law-*)과 판례 질문(ai-ask-*) 대화를 채팅으로 옮겨요. 예전 파일은 그대로 둬요. */
    private fun migrate() {
        val files = cache.listFiles() ?: return
        for (f in files) {
            val law = OLD_LAW.matchEntire(f.name)
            val ask = if (law == null) OLD_ASK.matchEntire(f.name) else null
            val cid = (law ?: ask)?.groupValues?.get(1) ?: continue
            val nf = chatFile(cid)
            if (nf.exists()) continue
            val old = Py.readJson(f) ?: continue
            val turns = old.optJSONArray("turns") ?: continue
            if (turns.length() == 0) continue
            val c = JSONObject().put("id", cid).put("v", 2).put("kind", if (law != null) "chat" else "case").put("title", "").put("auto", false)
                .put("created", old.optDouble("created", 0.0)).put("at", old.optDouble("at", 0.0)).put("pinned", false).put("project", "")
                .put("from", f.name).put("from_at", old.optDouble("at", 0.0))
            val nodes = JSONArray()
            var p = ""
            var no = ""
            for (i in 0 until turns.length()) {
                val t = turns.optJSONObject(i) ?: continue
                val n = JSONObject(t.toString())
                n.put("id", "n${i + 1}").put("p", p).put("state", "ok")
                n.remove("case")?.let { cs -> (cs as? JSONObject)?.optString("no")?.takeIf { it.isNotEmpty() }?.let { no = it } }
                nodes.put(n)
                p = "n${i + 1}"
            }
            c.put("nodes", nodes).put("cur", p)
            if (ask != null) c.put("ctx", JSONObject().put("no", no))
            Py.write(nf, c.toString())
        }
    }

    // ───────── 프로젝트 ─────────

    private var projs: HashMap<String, JSONObject>? = null

    private fun projMap(): HashMap<String, JSONObject> = synchronized(lock) {
        projs?.let { return it }
        if (!ready()) return HashMap()
        val m = HashMap<String, JSONObject>()
        for (f in cache.listFiles() ?: emptyArray()) {
            val id = PROJ_FILE.matchEntire(f.name)?.groupValues?.get(1) ?: continue
            Py.readJson(f)?.let { m[id] = it }
        }
        projs = m
        m
    }

    /** 프로젝트 목록(최근 순). archived가 참이면 보관함 것만 */
    fun projects(archived: Boolean = false): List<JSONObject> =
        projMap().values.filter { it.optBoolean("archived") == archived }.sortedByDescending { it.optDouble("at", 0.0) }.map { JSONObject(it.toString()) }

    fun proj(id: String): JSONObject? = projMap()[id]?.let { JSONObject(it.toString()) }

    fun editProj(id: String, fn: (JSONObject) -> Unit): JSONObject? {
        val p = synchronized(lock) {
            val p = Py.readJson(projFile(id)) ?: return null
            fn(p)
            p.put("at", now())
            Py.write(projFile(id), p.toString())
            projMap()[id] = p
            JSONObject(p.toString())
        }
        Panrye.changed(); changed("")
        return p
    }

    fun newProject(name: String, desc: String): JSONObject {
        val id = newId()
        val p = JSONObject().put("id", id).put("v", 1).put("name", name.trim()).put("desc", desc.trim()).put("guide", "")
            .put("created", now()).put("at", now()).put("pinned", false).put("archived", false).put("files", JSONArray())
        synchronized(lock) { Py.write(projFile(id), p.toString()); projMap()[id] = p }
        Panrye.changed(); changed("")
        return JSONObject(p.toString())
    }

    /** 프로젝트의 채팅(최근 순) */
    fun chatsOf(pid: String): List<Sum> = list().filter { it.project == pid }

    /** 프로젝트 지우기: 지침과 올린 파일 사본을 지우고, 채팅은 withChats가 아니면 일반 채팅으로 옮겨요 */
    fun deleteProject(pid: String, withChats: Boolean) {
        val p = proj(pid) ?: return
        for (s in chatsOf(pid)) if (withChats) delete(s.id) else setProject(s.id, "")
        val mine = files(p).flatMap { listOf(it.optString("file"), it.optString("txt")) }.filter { it.isNotEmpty() }.toSet()
        synchronized(lock) {
            projFile(pid).delete(); projMap().remove(pid)
            val others = projMap().values.flatMap { o -> files(o).flatMap { listOf(it.optString("file"), it.optString("txt")) } }.toSet()
            for (name in mine) if (name !in others && !usedByChat(name)) AiFiles.fileOf(name).delete()
        }
        Panrye.changed(); changed("")
    }

    private fun usedByChat(name: String): Boolean {
        for (f in cache.listFiles() ?: emptyArray()) {
            if (!CHAT_FILE.matches(f.name) && !OLD_LAW.matches(f.name) && !OLD_ASK.matches(f.name)) continue
            if (try { f.readText(Charsets.UTF_8).contains(name) } catch (_: Throwable) { false }) return true
        }
        return false
    }

    fun files(p: JSONObject): List<JSONObject> {
        val a = p.optJSONArray("files") ?: return emptyList()
        return (0 until a.length()).mapNotNull { a.optJSONObject(it) }
    }

    /** 프로젝트 파일의 글 글자 수 합 */
    fun fileChars(p: JSONObject): Long = files(p).sumOf { it.optLong("chars", 0) }

    /**
     * 프로젝트에 파일을 넣어요. 먼저 '읽는 중' 줄을 넣고, 뒤에서 글을 한 번 뽑아 둔 뒤 줄을 채워요.
     * kind: pdf·text(AiFiles.Att가 이미 앱 자료 폴더에 있음) 또는 img(그림 바이트).
     */
    fun addFile(pid: String, name: String, att: AiFiles.Att?, img: ByteArray? = null, imgMime: String = "") {
        val fid = "f" + System.nanoTime().toString(36)
        editProj(pid) { p ->
            val a = p.optJSONArray("files") ?: JSONArray().also { p.put("files", it) }
            a.put(JSONObject().put("fid", fid).put("name", name).put("state", "reading").put("at", now()))
        }
        pool.execute {
            val row = JSONObject().put("fid", fid).put("name", name).put("at", now())
            try {
                when {
                    img != null -> {
                        val ext = if (imgMime == "image/png") "png" else "jpg"
                        val file = AiFiles.put(img, ext)
                        row.put("k", "img").put("file", file).put("size", img.size.toLong()).put("mime", if (ext == "png") "image/png" else "image/jpeg").put("chars", 0)
                    }
                    att != null && att.k == "pdf" -> {
                        val f = AiFiles.fileOf(att.file)
                        val texts = PDDocument.load(f).use { d -> AiFiles.pageTexts(d, 0, d.numberOfPages - 1) }
                        val sb = StringBuilder()
                        for ((i, t) in texts.withIndex()) sb.append("[p. ${i + 1}]\n").append(t.trim()).append("\n\n")
                        val real = texts.sumOf { t -> t.count { !it.isWhitespace() } }
                        val noText = real < max(1, texts.size) * 20
                        row.put("k", "pdf").put("file", att.file).put("size", att.size).put("pages", att.pages).put("att", att.json())
                        if (noText) row.put("noText", true).put("chars", 0)
                        else row.put("txt", AiFiles.put(sb.toString().toByteArray(Charsets.UTF_8), "txt")).put("chars", real.toLong())
                    }
                    att != null -> {
                        val t = AiFiles.textOf(att)
                        row.put("k", "text").put("file", att.file).put("txt", att.file).put("size", att.size).put("chars", t.length.toLong())
                    }
                    else -> throw IllegalArgumentException("넣을 파일이 없어요.")
                }
                row.put("state", "ok")
            } catch (e: Throwable) {
                row.put("state", "err").put("err", LawUi.friendlyError(e))
            }
            editProj(pid) { p ->
                val a = p.optJSONArray("files") ?: return@editProj
                for (i in 0 until a.length()) if (a.optJSONObject(i)?.optString("fid") == fid) { a.put(i, row); break }
            }
        }
    }

    fun removeFile(pid: String, fid: String) {
        editProj(pid) { p ->
            val a = p.optJSONArray("files") ?: return@editProj
            val keep = JSONArray()
            for (i in 0 until a.length()) a.optJSONObject(i)?.let { if (it.optString("fid") != fid) keep.put(it) }
            p.put("files", keep)
        }
    }

    fun renameFile(pid: String, fid: String, name: String) {
        editProj(pid) { p -> files(p).firstOrNull { it.optString("fid") == fid }?.put("name", name.trim()) }
    }

    /** 파일 글을 조각으로: PDF는 쪽([p. n]) 단위로 모으고, 글 파일은 빈 줄 단위로 모아요 */
    class Chunk(val file: Int, val idx: Int, val text: String, val p0: Int, val p1: Int)

    private fun chunks(fi: Int, row: JSONObject, size: Int): List<Chunk> {
        val txt = row.optString("txt")
        if (txt.isEmpty()) return emptyList()
        val all = try { AiFiles.fileOf(txt).readText(Charsets.UTF_8) } catch (_: Throwable) { return emptyList() }
        val out = ArrayList<Chunk>()
        val pdf = row.optString("k") == "pdf"
        val units: List<Pair<Int, String>> = if (pdf) {
            Regex("\\[p\\. (\\d+)\\]\\n").let { re ->
                val ms = re.findAll(all).toList()
                ms.mapIndexed { i, m -> m.groupValues[1].toInt() to all.substring(m.range.last + 1, if (i + 1 < ms.size) ms[i + 1].range.first else all.length).trim() }
            }
        } else all.split(Regex("\\n\\s*\\n")).map { 0 to it.trim() }
        val sb = StringBuilder(); var p0 = 0; var p1 = 0
        fun flush() {
            if (sb.isNotBlank()) out.add(Chunk(fi, out.size, sb.toString().trim(), p0, p1))
            sb.setLength(0); p0 = 0; p1 = 0
        }
        for ((pg, t) in units) {
            if (t.isEmpty()) continue
            if (sb.isNotEmpty() && sb.length + t.length > size) flush()
            if (p0 == 0) p0 = pg
            p1 = pg
            if (pdf) sb.append("[${pg}쪽]\n")
            if (t.length > size * 2) {
                // 아주 긴 덩어리는 잘라요
                var k = 0
                while (k < t.length) { sb.append(t, k, minOf(t.length, k + size)); k += size; flush(); if (k < t.length) { p0 = pg; p1 = pg } }
            } else sb.append(t).append("\n\n")
        }
        flush()
        return out
    }

    private fun bigrams(s: String): Set<String> {
        val t = s.filter { it.isLetterOrDigit() }.lowercase(Locale.ROOT)
        val out = HashSet<String>()
        for (i in 0 until t.length - 1) out.add(t.substring(i, i + 2))
        return out
    }

    private fun count(hay: String, w: String): Int {
        var n = 0; var i = hay.indexOf(w)
        while (i >= 0) { n++; i = hay.indexOf(w, i + 1) }
        return n
    }

    /** 프로젝트 파일을 보낼 모양: head(글), 그림, 그대로 보내는 PDF, '참고한 파일' 줄 */
    class Pack(val head: String, val images: List<AiImg>, val docs: List<AiDoc>, val refs: String, val picked: Boolean)

    /**
     * 파일 글 합 L이 보낼 수 있는 글자 수 B(= C · s / t) 안이면 모두 보내고, 넘으면 질문과 관련된 조각만 골라 B까지 보내요.
     * 조각 점수 = Σ_w tf(w) · ln(1 + N / df(w)) (w: 질문의 두 글자 묶음, N: 조각 수, df: w가 든 조각 수).
     */
    fun pack(p: JSONObject, query: String, prov: String, model: String): Pack {
        val rows = files(p).filter { it.optString("state") == "ok" }
        val images = ArrayList<AiImg>(); val docs = ArrayList<AiDoc>()
        val cap = try { AiCaps.cap(prov, model = model) } catch (_: Throwable) { null }
        for (r in rows) {
            val name = r.optString("name")
            if (r.optString("k") == "img") {
                val f = AiFiles.fileOf(r.optString("file"))
                if (f.isFile) images.add(AiImg("프로젝트 파일 「$name」 그림", r.optString("mime", "image/jpeg"), f.readBytes()))
            } else if (r.optString("k") == "pdf" && r.optBoolean("noText") && cap?.pdf == true) {
                val att = AiFiles.Att.of(r.optJSONObject("att")) ?: continue
                if (!AiFiles.exists(att)) continue
                val lab = "프로젝트 파일 「$name」 (글자가 없는 PDF, ${att.pages}쪽)"
                docs.add(AiDoc(lab, att.name, AiFiles.rangeBytes(att), att.count) { AiFiles.alt(att, lab) })
            }
        }
        val texts = rows.filter { it.optString("txt").isNotEmpty() }
        if (texts.isEmpty()) return Pack("", images, docs, "", false)
        val total = texts.sumOf { it.optLong("chars", 0) }
        val budget = ChatCaps.budgetChars(prov, model)
        val sb = StringBuilder("프로젝트 파일 (이 프로젝트의 모든 질문에 함께 보내는 자료):\n\n")
        if (total <= budget) {
            for (r in texts) {
                val t = try { AiFiles.fileOf(r.optString("txt")).readText(Charsets.UTF_8) } catch (_: Throwable) { "" }
                sb.append("### 프로젝트 파일 「${r.optString("name")}」").append(if (r.optString("k") == "pdf") " (PDF ${r.optInt("pages")}쪽, [p. n]은 쪽 번호)" else "").append("\n")
                    .append(t.trim()).append("\n\n")
            }
            return Pack(sb.toString().trim(), images, docs, "", false)
        }
        val all = texts.flatMapIndexed { i, r -> chunks(i, r, max(300, ChatCaps.chunkChars)) }
        val qs = bigrams(query)
        val df = HashMap<String, Int>()
        val low = all.map { it.text.lowercase(Locale.ROOT).filter { ch -> ch.isLetterOrDigit() } }
        for (w in qs) df[w] = low.count { it.contains(w) }
        val nAll = all.size.toDouble()
        val score = all.indices.map { i ->
            var s = 0.0
            for (w in qs) { val d = df[w] ?: 0; if (d == 0) continue; s += count(low[i], w) * ln(1 + nAll / d) }
            s
        }
        val order = all.indices.sortedWith(compareByDescending<Int> { score[it] }.thenBy { it })
        val pick = ArrayList<Int>(); var used = 0L
        for (i in order) {
            val len = all[i].text.length
            if (used + len > budget) continue
            pick.add(i); used += len
        }
        pick.sortWith(compareBy({ all[it].file }, { all[it].idx }))
        val refs = ArrayList<String>()
        sb.append("파일이 많아서 지금 질문과 관련된 부분만 골라 보냅니다.\n\n")
        for ((fi, r) in texts.withIndex()) {
            val mine = pick.filter { all[it].file == fi }
            if (mine.isEmpty()) continue
            val name = r.optString("name")
            val pages = if (r.optString("k") == "pdf") pageRanges(mine.flatMap { (all[it].p0..all[it].p1).toList() }) else ""
            sb.append("### 프로젝트 파일 「$name」 가운데 고른 부분").append(if (pages.isNotEmpty()) " ($pages)" else "").append("\n")
            for (i in mine) sb.append(all[i].text).append("\n…\n")
            sb.append("\n")
            refs.add(if (pages.isNotEmpty()) "$name $pages" else name)
        }
        return Pack(sb.toString().trim(), images, docs, if (refs.isEmpty()) "" else "참고한 파일: " + refs.joinToString(", "), true)
    }

    /** 91, 92, 93, 97 → "91–93쪽, 97쪽" */
    fun pageRanges(ps: List<Int>): String {
        val s = ps.filter { it > 0 }.toSortedSet().toList()
        if (s.isEmpty()) return ""
        val out = ArrayList<String>()
        var a = s[0]; var b = s[0]
        for (x in s.drop(1)) { if (x == b + 1) b = x else { out.add(if (a == b) "${a}쪽" else "$a–${b}쪽"); a = x; b = x } }
        out.add(if (a == b) "${a}쪽" else "$a–${b}쪽")
        return out.joinToString(", ")
    }

    /** 백업에 드는 채팅·프로젝트 파일 크기(바이트) */
    fun backupBytes(): Long {
        var n = 0L
        for (f in cache.listFiles() ?: emptyArray()) if (CHAT_FILE.matches(f.name) || PROJ_FILE.matches(f.name) || AiFiles.NAME.matches(f.name)) n += f.length()
        return n
    }
}
