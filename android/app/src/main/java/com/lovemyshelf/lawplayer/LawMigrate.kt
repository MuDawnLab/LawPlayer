package com.lovemyshelf.lawplayer

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.math.max
import kotlin.math.min

/**
 * 예전 판 이 앱이 쌓아 둔 자료를 판례 화면 저장 모양으로 한 번 옮겨요. 지우지 않고 옮기며, 바꾸기 전 파일은 같은 폴더에 `.bak`으로 한 번 복사해 둡니다.
 *
 * 옮기는 것
 * 1. 설정(prepset.json의 set): 예전 처음 값 그대로인 값(사용자가 고른 적 없는 값)은 판례 화면 처음 값으로
 *    (ai "off"·aiMode "off" → ai "auto", aiLast "auto" → 없음, pane "note" → "src", pw 38 → 30),
 *    예전 이름은 새 이름으로(aiMode → AppSet.tabletAi, openCards → noteOpen, statute → law, col.k → col.w).
 *    v·colV를 2로 적어 판례 화면의 한 번 고침(표시 끄기·색 비우기)이 사용자가 고른 값을 지우지 않게 합니다.
 * 2. 내가 칠한 형광펜(cache/hl-사건번호.json): 이름표 k → w, 화면 덩어리 기준 자리 {z, sec, pi, s, a, b}를
 *    판결문 원문 기준 자리로: 판시사항 등 칸은 {z:"h", sec, a, b, t, k}(a·b는 그 칸 글 전체 기준),
 *    이유는 {z:"r", pi, s, a, b, t, k}(a·b는 그 문장 시작 기준).
 * 3. 어구 고친 것(cache/edits-사건번호.json):
 *    cut {"사건번호|p0s1": {chunks:[{text, role, lite}]}}, role {"사건번호|p0s1|어구 번호": 색}을
 *    cut {"사건번호|문장 글(빈칸 뺌)": {v:2, cut:[글자 자리], join:[글자 자리], role:{글자 자리: 색}}}로.
 *    글자 자리는 법리 상자에 보이는 문장 글(머리 번호와 끝 참조 괄호를 뗀 글) 기준이에요.
 *
 * 판결문이나 판결 읽기 답이 이 기기에 없어 자리를 알 수 없는 것은 예전 모양 그대로 남겨 둡니다.
 * 돌았다는 표시는 설정 안 personalMig 값이에요. 이미 새 모양인 자료는 건드리지 않으므로 다시 돌아도 같은 결과예요.
 */
object LawMigrate {
    const val MARK = "personalMig"
    const val MARK_V = 1

    /** 예전 판 설정의 처음 값 */
    private const val OLD_PANE = "note"
    private const val OLD_PW = 38

    private val OLD_CUT_KEY = Regex("^(.+)\\|(p\\d+s\\d+)$")
    private val OLD_ROLE_KEY = Regex("^(.+)\\|(p\\d+s\\d+)\\|(\\d+)$")
    private val SID = Regex("^p(\\d+)s(\\d+)$")
    private val SENT_END = Regex("(?<=[다음]\\.|\\)\\.)\\s+(?=\\S)")
    private val HEAD = Regex("^\\s*(\\d+\\.|[가-하]\\.|\\d+\\)|[가-하]\\)|\\(\\d+\\)|\\([가-하]\\)|[①-⑳])\\s*")
    private val CITE_END = Regex("\\s*(\\((?:[^()]|\\([^()]*\\))*?참조\\)\\.?)\\s*$")
    private val CITE_TAIL = Regex("\\s*\\((?:[^()]|\\([^()]*\\))*?참조\\)\\.?\\s*$")
    private val WS = Regex("\\s")
    private val BADGE = Regex("[①-⑳]")
    private val ROLES = setOf("c", "r", "p", "d")
    private val H_SECS = setOf("holding", "summary", "refLaws", "refCases", "head")

    /** 글자(문자·숫자)가 하나라도 있는지(판례 화면 HAS_WORD = [\p{L}\p{N}]) */
    private fun hasWord(t: String, a: Int, b: Int): Boolean {
        var i = max(0, a)
        val e = min(t.length, b)
        while (i < e) {
            val ch = t[i]
            if (Character.isLetter(ch)) return true
            when (Character.getType(ch).toByte()) {
                Character.DECIMAL_DIGIT_NUMBER, Character.LETTER_NUMBER, Character.OTHER_NUMBER -> return true
            }
            i++
        }
        return false
    }

    // ───────── 한 번 돌기 ─────────

    /**
     * 설정에 표시가 없으면 설정과 자료 파일을 옮기고 표시를 적어요. 옮겼으면 참(설정을 다시 읽어야 함).
     * LawSet.init이 설정을 읽기 전에 불러요.
     */
    fun runOnce(): Boolean {
        if (!Panrye.isReady()) return false
        val f = File(Panrye.root, "prepset.json")
        val root = try { Panrye.prepsetLoad() } catch (_: Throwable) { JSONObject() }
        val s0 = root.optJSONObject("set")
        if (s0 != null && s0.optInt(MARK, 0) >= MARK_V) return false
        if (s0 != null) backupOnce(f)
        val s = if (s0 != null) migrateSet(JSONObject(s0.toString())) else JSONObject()
        try { migrateFiles() } catch (_: Throwable) {}
        s.put(MARK, MARK_V)
        try { Panrye.prepsetSave(JSONObject().put("set", s)) } catch (_: Throwable) {}
        return true
    }

    /** 바꾸기 전 원본을 같은 폴더에 한 번 복사(이미 있으면 그대로) */
    fun backupOnce(f: File) {
        try {
            if (!f.isFile) return
            val b = File(f.parentFile, f.name + ".bak")
            if (!b.exists()) f.copyTo(b)
        } catch (_: Throwable) {}
    }

    // ───────── 1. 설정 ─────────

    /** 예전 판 이 앱이 쓴 설정인지: 예전 판은 늘 aiMode와 openCards를 함께 썼어요. */
    fun isOldSet(s: JSONObject): Boolean = s.has("aiMode") || s.has("openCards")

    /**
     * 설정 하나를 판례 화면 모양으로 옮겨요(넘겨받은 객체를 고쳐 돌려줌).
     * 예전 판 설정이 아니면(판례 화면에서 받은 설정 등) 그대로 돌려줘요.
     */
    fun migrateSet(s: JSONObject): JSONObject {
        if (!isOldSet(s)) return s
        val mode = s.optString("aiMode", "")
        val ai = s.optString("ai", "").trim()
        when (mode) {
            "off" -> if (ai.isEmpty() || ai == "off") {
                // 예전 처음 값(끔) 그대로면 판례 화면 처음 값(자동)으로
                s.put("ai", "auto")
            }
            "chatgpt" -> AppSet.tabletAi = "chatgpt"
            "key" -> AppSet.tabletAi = "key"
        }
        if (s.optString("aiLast", "") == "auto") s.remove("aiLast")
        when (s.optString("pane", "")) {
            OLD_PANE, "" -> s.put("pane", "src")
            "statute" -> s.put("pane", "law")
        }
        if (s.has("pw") && s.optInt("pw", -1) == OLD_PW) s.remove("pw")
        if (!s.has("noteOpen") && s.has("openCards")) s.put("noteOpen", s.opt("openCards"))
        s.optJSONObject("col")?.let { col ->
            if (col.has("k")) {
                if (!col.has("w")) col.put("w", col.opt("k"))
                col.remove("k")
            }
        }
        s.put("v", LawSet.SET_V)
        s.put("colV", LawSet.COL_V)
        s.remove("aiMode")
        s.remove("openCards")
        return s
    }

    // ───────── 2·3. 자료 파일 ─────────

    /** cache 폴더의 형광펜·어구 고친 것 파일을 새 모양으로 옮겨요. 옮긴 파일 수를 돌려줘요. */
    fun migrateFiles(): Int {
        if (!Panrye.isReady()) return 0
        val dir = Panrye.cache
        val files = dir.listFiles() ?: return 0
        val cases = CaseLookup(dir)
        var n = 0
        for (f in files.sortedBy { it.name }) {
            if (!f.isFile) continue
            val name = f.name
            try {
                if (name.startsWith("hl-") && name.endsWith(".json")) {
                    val d = Py.readJson(f) ?: continue
                    val out = migrateHlFile(d, cases) ?: continue
                    backupOnce(f)
                    Py.write(f, out.toString(1))
                    n++
                } else if (name.startsWith("edits-") && name.endsWith(".json")) {
                    val d = Py.readJson(f) ?: continue
                    val out = migrateEditsFile(d, cases) ?: continue
                    backupOnce(f)
                    Py.write(f, out.toString(1))
                    n++
                }
            } catch (_: Throwable) {}
        }
        return n
    }

    /** 사건번호로 이 기기에 저장된 판결문과 판결 읽기 답을 찾아요(필요할 때 한 번만 훑어요). */
    class CaseLookup(private val dir: File) {
        class Case(val prepared: LawPrompts.PreparedCase, val mark: JSONObject?)
        private var index: HashMap<String, File>? = null
        private val memo = HashMap<String, Case?>()

        private fun buildIndex(): HashMap<String, File> {
            val m = HashMap<String, File>()
            for (f in dir.listFiles() ?: emptyArray()) {
                val fn = f.name
                if (!f.isFile || !fn.endsWith(".json") || fn.endsWith("-fail.json")) continue
                if (!(fn.startsWith("prec-") || fn.startsWith("detc-") || fn.startsWith("net-"))) continue
                val d = Py.readJson(f) ?: continue
                val no = WS.replace(Py.str(d, "사건번호"), "")
                if (no.isEmpty()) continue
                m.putIfAbsent(no, f)
                for (x in Py.CASE_NUM.findAll(no)) m.putIfAbsent(x.value, f)
            }
            return m
        }

        fun get(no0: String): Case? {
            val no = WS.replace(no0, "")
            if (no.isEmpty()) return null
            if (memo.containsKey(no)) return memo[no]
            val idx = index ?: buildIndex().also { index = it }
            val f = idx[no]
            val c = if (f == null) null else try {
                val d = Py.readJson(f)
                if (d == null) null else {
                    val base = f.name.removeSuffix(".json")
                    val pid = base.replaceFirst('-', ':')
                    val prepared = LawPrompts.prepareCase(pid, d, no)
                    val ai = Py.readJson(File(dir, "ai-$base.json"))
                    val mark = ai?.optJSONObject("result") ?: ai?.takeIf { it.has("law") }
                    Case(prepared, mark)
                }
            } catch (_: Throwable) { null }
            memo[no] = c
            return c
        }
    }

    // ───────── 2. 형광펜 ─────────

    /** 예전 판 형광펜 기록인지: 예전 판은 모든 기록에 sec·pi·s를 함께 썼어요. */
    fun isOldHl(o: JSONObject): Boolean = o.has("sec") && o.has("pi") && o.has("s")

    /** hl 파일 하나. 바뀐 것이 없으면 null. */
    fun migrateHlFile(d: JSONObject, cases: CaseLookup?): JSONObject? {
        val list = d.optJSONArray("list") ?: return null
        val no = Py.str(d, "no")
        var changed = false
        val out = JSONArray()
        for (i in 0 until list.length()) {
            val o = list.optJSONObject(i)
            if (o == null) { out.put(list.opt(i)); continue }
            var rec = JSONObject(o.toString())
            if (rec.optString("k") == "k") { rec.put("k", "w"); changed = true }
            if (isOldHl(rec)) {
                val c = cases?.get(no)?.prepared
                val conv = if (c != null) convertHl(rec, c) else null
                if (conv != null) { rec = conv; changed = true }
            }
            out.put(rec)
        }
        if (!changed) return null
        return JSONObject(d.toString()).put("list", out)
    }

    /** 판결문 칸 이름 → 그 칸 글 */
    fun secText(c: LawPrompts.PreparedCase, sec: String): String? = when (sec) {
        "holding" -> c.holding
        "summary" -> c.summary
        "refLaws" -> c.refLaws
        "refCases" -> c.refCases
        "head" -> c.head
        "reason" -> c.reason
        else -> null
    }

    /** 판례 화면 sentRanges: 문장마다 [시작, 끝) */
    fun sentRanges(p: String): List<IntArray> {
        val out = ArrayList<IntArray>()
        var s = 0
        for (m in SENT_END.findAll(p)) {
            out.add(intArrayOf(s, m.range.first))
            s = m.range.last + 1
        }
        if (s < p.length) out.add(intArrayOf(s, p.length))
        return out.filter { p.substring(it[0], it[1]).isNotBlank() }
    }

    /** t 안에서 s를 찾아요: hint 앞 60자부터, 없으면 처음부터. 화면에만 끼워 넣던 번호(①)와 ' /'를 빼고도 찾아봐요. */
    private fun findText(t: String, s: String, hint: Int): IntArray? {
        val tries = listOf(s, s.replace(BADGE, "").replace(" /", " ").replace(Regex("\\s+"), " ").trim())
        for (q in tries.distinct()) {
            if (q.isBlank()) continue
            val r = LawPrompts.findIn(t, q, max(0, hint - 60)) ?: LawPrompts.findIn(t, q, 0) ?: continue
            return intArrayOf(r.first, r.last + 1)
        }
        return null
    }

    /** 예전 형광펜 기록 하나를 새 모양으로. 자리를 못 찾으면 null. */
    fun convertHl(o: JSONObject, c: LawPrompts.PreparedCase): JSONObject? {
        val sec = o.optString("sec", "")
        val z = o.optString("z", "")
        val pi = o.optInt("pi", -1)
        val s = o.optInt("s", 0)
        val a = o.optInt("a", -1)
        val b = o.optInt("b", -1)
        val t = o.optString("t", "")
        val k = o.optString("k", "").let { if (it == "k") "w" else it }
        if (pi < 0 || a < 0 || b <= a) return null
        if (sec == "reason" || z == "r") {
            val par = c.reason.split("\n").getOrNull(pi) ?: return null
            val rs = sentRanges(par)
            val hint = (rs.getOrNull(s)?.get(0) ?: 0) + a
            var r = (if (t.isNotEmpty()) findText(par, t, hint) else null) ?: return null
            r = trimWs(par, r) ?: return null
            var si = rs.indexOfFirst { r[0] >= it[0] && r[0] < it[1] }
            if (si < 0) si = 0
            val st = rs.getOrNull(si) ?: return null
            return JSONObject().put("z", "r").put("pi", pi).put("s", si)
                .put("a", r[0] - st[0]).put("b", r[1] - st[0]).put("t", par.substring(r[0], r[1])).put("k", k)
        }
        if (sec !in H_SECS) return null
        val full = secText(c, sec) ?: return null
        val paras = full.split(Regex("\\n+")).map { it.trim() }.filter { it.isNotEmpty() }
        if (pi >= paras.size) return null
        var cur = 0
        var start = -1
        for (i in 0..pi) {
            val at = full.indexOf(paras[i], cur)
            if (at < 0) return null
            start = at
            cur = at + paras[i].length
        }
        val o0 = start + a
        var r: IntArray? = if (t.isNotEmpty() && o0 + t.length <= full.length && full.substring(o0, o0 + t.length) == t) intArrayOf(o0, o0 + t.length) else null
        if (r == null && t.isNotEmpty()) r = findText(full, t, o0)
        if (r == null) return null
        r = trimWs(full, r) ?: return null
        return JSONObject().put("z", "h").put("sec", sec)
            .put("a", r[0]).put("b", r[1]).put("t", full.substring(r[0], r[1])).put("k", k)
    }

    private fun trimWs(t: String, r: IntArray): IntArray? {
        var lo = r[0]; var hi = r[1]
        while (lo < hi && t[lo].isWhitespace()) lo++
        while (hi > lo && t[hi - 1].isWhitespace()) hi--
        return if (hi > lo) intArrayOf(lo, hi) else null
    }

    // ───────── 3. 어구 고친 것 ─────────

    /** 법리·적용 문장 번호 → 법리 상자·사실적용 상자에 보이는 문장 글(판례 화면 findLawAI와 같은 방식) */
    fun boxSentTexts(reason: String, law: Set<String>, apply: Set<String>): Map<String, String> {
        val out = HashMap<String, String>()
        for ((pi, p) in reason.split("\n").withIndex()) {
            var curLaw: Boolean? = null   // 열린 상자: true 법리, false 사실적용, null 없음
            var last = 0
            for ((si, r) in sentRanges(p).withIndex()) {
                val id = "p${pi}s$si"
                val isLaw = id in law
                val isApp = !isLaw && id in apply
                if (!isLaw && !isApp) { curLaw = null; last = r[1]; continue }
                var pre = p.substring(last, r[0])
                var body = p.substring(r[0], r[1])
                if (curLaw == null) {
                    HEAD.find(body)?.let { hm -> pre += hm.value; body = body.substring(hm.value.length) }
                }
                var cite = ""
                if (isLaw) {
                    CITE_END.find(body)?.let { cm -> cite = cm.groupValues[1]; body = body.substring(0, cm.range.first) }
                }
                if (!(curLaw != null && curLaw == isLaw && pre.isBlank())) curLaw = isLaw
                out[id] = body.trimEnd()
                if (cite.isNotEmpty()) curLaw = null
                last = r[1]
            }
        }
        return out
    }

    class Span(val from: Int, val to: Int, val role: String, val lite: Boolean)

    /** AI 어구를 문장 글에서 찾아요(판례 화면 chunks의 앞부분과 같음). */
    fun aiSpans(t: String, chunks: JSONArray?): List<Span> {
        val spans = ArrayList<Span>()
        if (chunks == null || t.isBlank()) return spans
        var pos = 0
        for (i in 0 until chunks.length()) {
            val c = chunks.optJSONObject(i) ?: continue
            val raw = c.optString("text", "")
            val tx = CITE_TAIL.replace(raw, "")
            val role = c.optString("role", "").let { if (it in ROLES) it else "" }
            if (tx.isBlank()) continue
            val r = LawPrompts.findAny(t, tx, pos) ?: continue
            spans.add(Span(r.first, r.last + 1, role, c.opt("lite") == true))
            pos = r.last + 1
        }
        return spans
    }

    /** 판례 화면 chunks의 덩어리 나누기: AI 어구 경계 + 끊기 − 잇기. 덩어리마다 [시작, 끝) */
    fun segments(t: String, spans: List<Span>, cut: List<Int>, join: List<Int>): List<IntArray> {
        val n = t.length
        if (t.isBlank()) return emptyList()
        val bset = sortedSetOf(0)
        for (sp in spans) { bset.add(sp.from); bset.add(sp.to) }
        for (p in cut) if (p in 1 until n) bset.add(p)
        for (p in join) for (q in bset.toList()) if (q in 1..p && !hasWord(t, q, p)) bset.remove(q)
        val bs = bset.filter { it in 0 until n }.sorted().toMutableList()
        bs.add(n)
        val segs = ArrayList<IntArray>()
        for (k in 0 until bs.size - 1) {
            var s = bs[k]; var e = bs[k + 1]
            while (s < e && t[s].isWhitespace()) s++
            while (e > s && t[e - 1].isWhitespace()) e--
            if (s >= e) continue
            if (!hasWord(t, s, e) && segs.isNotEmpty()) { segs[segs.size - 1][1] = e; continue }
            segs.add(intArrayOf(s, e))
        }
        return segs
    }

    /** 덩어리 첫 글자를 덮는 AI 어구(겹치면 뒤에 시작한 것). 없으면 덩어리와 겹치는 첫 어구. */
    fun spanOf(s: Int, e: Int, spans: List<Span>): Span? {
        var best: Span? = null
        for (sp in spans) if (s >= sp.from && s < sp.to && (best == null || sp.from >= best.from)) best = sp
        return best ?: spans.firstOrNull { it.from < e && s < it.to }
    }

    /**
     * 예전 판 어구 고침 하나(한 문장)를 새 모양 {v:2, cut, join, role}로.
     * t: 상자에 보이는 문장 글, aiChunks: 판결 읽기 답의 그 문장 어구, custom: 예전 판이 저장한 어구 목록(없으면 AI 어구),
     * roleFix: 어구 번호 → 색(예전 판 role). 고칠 것이 없으면 빈 객체를 돌려줘요.
     */
    fun convertSentence(t: String, aiChunks: JSONArray?, custom: JSONArray?, roleFix: Map<Int, String>): JSONObject {
        val n = t.length
        val ai = aiSpans(t, aiChunks)
        // 예전 판이 보던 어구: 저장한 목록이 있으면 그것, 없으면 AI 어구. 문장 글에서 차례로 찾아요.
        class Old(val s: Int, val e: Int, val role: String, val explicit: Boolean)
        val olds = ArrayList<Old>()
        val list = custom ?: aiChunks
        if (list != null) {
            var pos = 0
            for (i in 0 until list.length()) {
                val c = list.optJSONObject(i) ?: continue
                val tx = CITE_TAIL.replace(c.optString("text", ""), "").trim()
                if (tx.isEmpty()) continue
                val r = LawPrompts.findAny(t, tx, pos) ?: continue
                val st = r.first.coerceIn(0, n)
                val en = (r.last + 1).coerceIn(st, n)
                if (en <= st) continue
                val fx = roleFix[i]
                val role = (fx ?: c.optString("role", "")).let { if (it in ROLES) it else "" }
                olds.add(Old(st, en, role, fx != null))
                pos = en
            }
        }
        val ob = sortedSetOf(0, n)
        for (o in olds) { ob.add(o.s); ob.add(o.e) }
        val ab = sortedSetOf(0, n)
        for (sp in ai) { ab.add(sp.from); ab.add(sp.to) }
        fun same(x: Int, y: Int) = !hasWord(t, min(x, y), max(x, y))
        val cut = ob.filter { b -> b in 1 until n && ab.none { same(b, it) } }
        val join = ab.filter { q -> q in 1 until n && ob.none { same(q, it) } }
        val role = JSONObject()
        for (seg in segments(t, ai, cut, join)) {
            val o = olds.firstOrNull { seg[0] >= it.s && seg[0] < it.e }
            val want = o?.role ?: ""
            val sp = spanOf(seg[0], seg[1], ai)
            val aiRole = sp?.role ?: ""
            if ((o != null && o.explicit) || want != aiRole) role.put(seg[0].toString(), want)
        }
        if (cut.isEmpty() && join.isEmpty() && role.length() == 0) return JSONObject()
        return JSONObject().put("v", 2).put("cut", JSONArray(cut)).put("join", JSONArray(join)).put("role", role)
    }

    /** edits 파일 하나. 바뀐 것이 없으면 null. */
    fun migrateEditsFile(d: JSONObject, cases: CaseLookup?): JSONObject? {
        val cut0 = d.optJSONObject("cut") ?: JSONObject()
        val role0 = d.optJSONObject("role") ?: JSONObject()
        // 예전 모양 열쇠를 문장마다 모아요
        val bySent = LinkedHashMap<Pair<String, String>, Pair<JSONArray?, HashMap<Int, String>>>()
        for (k in cut0.keys()) {
            val m = OLD_CUT_KEY.matchEntire(k) ?: continue
            val ch = cut0.optJSONObject(k)?.optJSONArray("chunks") ?: continue
            val key = m.groupValues[1] to m.groupValues[2]
            bySent[key] = Pair(ch, bySent[key]?.second ?: HashMap())
        }
        for (k in role0.keys()) {
            val m = OLD_ROLE_KEY.matchEntire(k) ?: continue
            val key = m.groupValues[1] to m.groupValues[2]
            val idx = m.groupValues[3].toIntOrNull() ?: continue
            val cur: Pair<JSONArray?, HashMap<Int, String>> = bySent[key] ?: Pair(null, HashMap())
            cur.second[idx] = role0.optString(k, "")
            bySent[key] = cur
        }
        if (bySent.isEmpty()) return null
        val cut = JSONObject(cut0.toString())
        val role = JSONObject(role0.toString())
        var changed = false
        val texts = HashMap<String, Map<String, String>>()
        val marks = HashMap<String, Pair<Map<String, JSONObject>, Map<String, JSONObject>>>()
        for ((key, v) in bySent) {
            val (no, sid) = key
            val case = cases?.get(no) ?: continue
            val mk = case.mark ?: continue
            val law = Py.strs(mk.optJSONArray("law")).toSet()
            val apply = Py.strs(mk.optJSONArray("apply")).toSet()
            val tx = texts.getOrPut(no) { boxSentTexts(case.prepared.reason, law, apply) }
            val t = tx[sid] ?: continue
            val (lm, am) = marks.getOrPut(no) { Pair(byId(mk.optJSONArray("marks")), byId(mk.optJSONArray("applyMarks"))) }
            val aiChunks = (if (sid in law) lm[sid] else am[sid])?.optJSONArray("chunks")
            val e = convertSentence(t, aiChunks, v.first, v.second)
            val newKey = no + "|" + WS.replace(t, "")
            if (e.length() > 0 && !cut.has(newKey)) cut.put(newKey, e)
            cut.remove("$no|$sid")
            for (i in v.second.keys) role.remove("$no|$sid|$i")
            changed = true
        }
        if (!changed) return null
        return JSONObject(d.toString()).put("cut", cut).put("role", role)
    }

    private fun byId(arr: JSONArray?): Map<String, JSONObject> {
        val m = HashMap<String, JSONObject>()
        if (arr != null) for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optString("id", "")
            if (id.isNotEmpty()) m[id] = o
        }
        return m
    }
}
