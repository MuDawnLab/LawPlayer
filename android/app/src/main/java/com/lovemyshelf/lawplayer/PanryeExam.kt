package com.lovemyshelf.lawplayer

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * 형사법 기출 후보 찾기와 기록형 책 쟁점 목록(판례보기.pyw exam_*·book_*를 옮김).
 * 파일은 PC에 닿을 때 받아 둔 것(files/panrye/exam, files/panrye/book)을 읽기만 해요.
 */
object PExam {
    private val EXAM_FILE = Regex("제(\\d+)회_형사법_(선택형|사례형|기록형)\\.txt")
    private val SKIP = Regex("^(?:\\d+쪽|형 사 법|이하부터는 여백입니다|\\[원문 (?:표|이미지).*|\\[원문 표 끝\\])$")
    private class Unit(val o: JSONObject, val norm: String, val round: Int)
    private val memo = HashMap<String, Pair<Long, List<Unit>>>()

    fun norm(t: String): String {
        val a = Regex("〔밑줄(?: 끝)?〕").replace(t, "")
        return Regex("[\\s｢｣「」『』‘’“”'\"]").replace(a, "")
    }

    private fun parse(f: File, rnd: Int, kind: String): List<Unit> {
        val text = f.readText(Charsets.UTF_8).replace("\r", "")
        val i = text.indexOf("【기출 원문】")
        var body = if (i >= 0) text.substring(i + "【기출 원문】".length) else text
        val answers = HashMap<Int, String>()
        val j = body.indexOf("【법무부 공식 정답표")
        if (j >= 0) {
            for (m in Regex("^문\\s*(\\d+)\\s+(\\S.*?)\\s*$", RegexOption.MULTILINE).findAll(body.substring(j))) answers[m.groupValues[1].toInt()] = m.groupValues[2]
            body = body.substring(0, j)
        }
        val units = ArrayList<Unit>()
        var q = 0; var stem = ""; var part = ""; var page = ""
        for (line in body.split("\n")) {
            val s = line.trim()
            if (s.isEmpty() || SKIP.containsMatchIn(s)) continue
            val h = Regex("^══\\s*(.*?)\\s*══$").find(s)
            if (h != null) {
                val pm = Regex("파일\\s*(\\d+)쪽(?:\\s*·\\s*(.+))?").find(h.groupValues[1])
                if (kind == "기록형" && pm != null) page = "파일 ${pm.groupValues[1]}쪽" + (if (pm.groupValues[2].isNotEmpty()) " · ${pm.groupValues[2]}" else "")
                continue
            }
            var label: String
            if (kind == "선택형") {
                val m = Regex("^문\\s*(\\d+)\\.\\s*(.*)$").find(s)
                if (m != null) { q = m.groupValues[1].toInt(); stem = m.groupValues[2].trim(); continue }
                if (q == 0) continue
                val mk = Regex("^([①-⑤]|[ㄱ-ㅎ]\\.|[가-하]\\.|[A-E]\\.)\\s*").find(s)
                if (mk == null && stem.isEmpty()) { stem = s; continue }
                label = mk?.groupValues?.get(1)?.trimEnd('.') ?: "본문"
            } else if (kind == "사례형") {
                val m = Regex("^〈\\s*제\\s*(\\d+)\\s*문\\s*〉").find(s)
                if (m != null) { q = m.groupValues[1].toInt(); part = ""; continue }
                if (q == 0) continue
                val p1 = Regex("^\\(\\d+\\)").find(s)
                val p2 = Regex("^(\\d+)\\.\\s").find(s)
                val p3 = Regex("^\\d+\\)\\s").find(s)
                if (p1 != null) part = p1.value
                else if (p2 != null) part = "설문 " + p2.groupValues[1]
                else if (p3 != null && part.startsWith("설문")) part = part.split("의")[0] + "의 " + Regex("^\\d+\\)").find(s)!!.value
                else if (s.startsWith("[참조조문]")) part = "참조조문"
                label = "제${q}문" + (if (part.isNotEmpty()) " $part" else "")
            } else {
                label = page
            }
            val n = norm(s)
            if (n.length < 8) continue
            val o = JSONObject().put("round", rnd).put("type", kind).put("q", q).put("label", label)
                .put("stem", if (kind == "선택형") stem else "").put("text", s)
                .put("answer", if (kind == "선택형") (answers[q] ?: "") else "")
            units.add(Unit(o, n, rnd))
        }
        return units
    }

    private fun units(): List<Unit> {
        val out = ArrayList<Unit>()
        val names = Panrye.examDir.list()?.sorted() ?: return out
        synchronized(memo) {
            for (name in names) {
                val m = EXAM_FILE.matchEntire(name) ?: continue
                val f = File(Panrye.examDir, name)
                val mt = f.lastModified()
                var e = memo[name]
                if (e == null || e.first != mt) { e = Pair(mt, parse(f, m.groupValues[1].toInt(), m.groupValues[2])); memo[name] = e }
                out.addAll(e.second)
            }
        }
        return out
    }

    private val TAIL = Regex("(?:으로부터|에게서|으로써|으로서|에서는|에서|에게|으로|부터|까지|라도|이나|이란|이라|하여|하고|하는|하며|한다|" +
            "된다|되는|되지|에는|에도|와의|과의|인지|이고|이며|은|는|이|가|을|를|에|의|와|과|도|로|만|한|할|된|인)$")
    private val STOP = setOf("있는지", "있다", "없다", "있는", "없는", "있고", "없고", "경우", "여부", "그러한", "이러한", "위와", "같은", "대한", "관한",
        "따라", "의하여", "의한", "하여야", "때문", "것은", "것이", "것을", "그리고", "또는", "및", "등", "수", "것", "때", "그", "이", "위")

    private fun core(kw: String): List<String> {
        val out = ArrayList<String>()
        for (w0 in kw.split(Regex("[\\s,·ㆍ()「」｢｣'\"‘’“”]+"))) {
            val cut = TAIL.replace(w0, "")
            val w = if (cut.length >= 2) cut else w0
            if (w.length >= 2 && w !in STOP && w !in out) out.add(w)
        }
        return out
    }

    val KINDS = setOf("선택형", "사례형", "기록형")

    /** 그 종류(빈 글이면 아무 종류) 기출 파일이 있는지(pyw exam_have). 없으면 화면이 '기출 자료 없음'이라 적어요. */
    fun have(kind: String): Boolean = units().any { kind.isEmpty() || it.o.optString("type") == kind }

    /** 판례 키워드가 그대로 있으면 3점, 핵심 낱말이 모두 있으면 2점, 하나만 빠지면(낱말 셋 이상) 1점. 점수 순으로 모두.
     * kind(선택형·사례형·기록형)를 주면 그 종류 기출에서만 찾아요. */
    fun find(keywords: JSONArray?, kind: String = ""): JSONArray {
        val kws = ArrayList<String>()
        for (k0 in Py.strs(keywords)) { val k = k0.trim(); if (k.length >= 2 && k !in kws) kws.add(k) }
        val prep = kws.map { Triple(it, norm(it), core(it)) }
        class Hit(val score: Int, val u: Unit, val hits: List<String>)
        val scored = ArrayList<Hit>()
        for (u in units()) {
            if (kind.isNotEmpty() && u.o.optString("type") != kind) continue
            var score = 0
            val hits = ArrayList<String>()
            for ((k, nk, cr) in prep) {
                if (nk.length >= 4 && u.norm.contains(nk)) score += 3
                else if (cr.size >= 2) {
                    val got = cr.count { u.norm.contains(it) }
                    if (got == cr.size) score += 2
                    else if (cr.size >= 3 && got == cr.size - 1) score += 1
                    else continue
                } else continue
                hits.add(k)
            }
            if (score > 0) scored.add(Hit(score, u, hits))
        }
        val sorted = scored.sortedWith(compareBy<Hit>({ -it.score }, { -it.hits.size }, { -it.u.round }))
        val out = JSONArray()
        for (h in sorted) out.put(JSONObject(h.u.o.toString()).put("score", h.score).put("hits", JSONArray(h.hits)))
        return out
    }

    // ───────── 기록형 책 쟁점 목록 ─────────

    private val LAW_NAMES = mapOf("형소법" to "형사소송법", "형사소송법" to "형사소송법", "형법" to "형법")
    private val LAW_JO = Regex("(형사소송법|형소법|형법)?\\s*제\\s*(\\d+)\\s*조(?:\\s*의\\s*(\\d+))?")
    private val bookMemo = HashMap<String, Pair<Long, JSONObject>>()

    private fun books(): List<JSONObject> {
        val out = ArrayList<JSONObject>()
        val dirs = Panrye.bookDir.listFiles()?.filter { it.isDirectory }?.sortedBy { it.name } ?: return out
        synchronized(bookMemo) {
            for (d in dirs) {
                val f = File(d, "쟁점.json")
                if (!f.exists()) continue
                try {
                    val mt = f.lastModified()
                    var e = bookMemo[f.path]
                    if (e == null || e.first != mt) { e = Pair(mt, JSONObject(f.readText(Charsets.UTF_8))); bookMemo[f.path] = e }
                    out.add(e.second)
                } catch (e: Exception) { }
            }
        }
        return out
    }

    private fun lawJos(text: String): Set<Pair<String, String>> =
        LAW_JO.findAll(text).map { m -> Pair(LAW_NAMES[m.groupValues[1]] ?: "", m.groupValues[2] + (if (m.groupValues[3].isNotEmpty()) "의${m.groupValues[3]}" else "")) }.toSet()

    /** 화면이 보낸 단서({"nos", "text"})로 책 쟁점을 골라요. {"text": AI에게 넘길 글, "keep": 화면에 보일 것, "have": 책 목록이 있는지} */
    fun bookMatch(hint0: Any?): JSONObject {
        val hint = hint0 as? JSONObject ?: JSONObject()
        val nos = HashSet<String>()
        for (n in Py.strs(hint.optJSONArray("nos"))) if (n.isNotEmpty()) nos.add(Py.WS.replace(n, ""))
        val text = Py.str(hint, "text")
        val flat = Py.WS.replace(text, "")
        for (m in Py.CASE_NUM.findAll(flat)) nos.add(m.value)
        val jos = lawJos(text)
        val bs = books()
        class Sc(val sc: Int, val book: String, val it: JSONObject)
        val scored = ArrayList<Sc>()
        for (b in bs) {
            val issues = b.optJSONArray("issues") ?: continue
            for (i in 0 until issues.length()) {
                val it = issues.optJSONObject(i) ?: continue
                var sc = 10 * Py.strs(it.optJSONArray("cases")).toSet().count { it in nos }
                for ((name, jo) in lawJos(Py.strs(it.optJSONArray("laws")).joinToString(" "))) {
                    if (jos.any { (n, j) -> j == jo && (n.isEmpty() || name.isEmpty() || n == name) }) sc += 4
                }
                sc += 2 * Py.strs(it.optJSONArray("words")).count { w -> val ww = Py.WS.replace(w, ""); ww.length >= 2 && flat.contains(ww) }
                if (sc >= 4) scored.add(Sc(sc, Py.str(b, "book"), it))
            }
        }
        val pick = scored.sortedBy { -it.sc }
        if (bs.isEmpty()) return JSONObject().put("text", "기록형 책 쟁점 목록: (아직 만든 책 목록이 없음. 일반 팁만 쓰고 \"inBook\": false)").put("keep", JSONArray()).put("have", false)
        if (pick.isEmpty()) return JSONObject().put("text", "기록형 책 쟁점 목록: (이 법리에 맞는 쟁점을 책 목록에서 찾지 못함. 일반 팁만 쓰고 \"inBook\": false)").put("keep", JSONArray()).put("have", true)
        val lines = ArrayList<String>()
        val keep = JSONArray()
        for (p in pick) {
            val it = p.it
            val pg = it.optJSONArray("pages")
            val p0 = pg?.opt(0)?.let { Py.s(it).ifEmpty { "0" } } ?: "0"
            val p1 = pg?.opt(1)?.let { Py.s(it).ifEmpty { "0" } } ?: "0"
            val cases = Py.strs(it.optJSONArray("cases")).joinToString(", ").ifEmpty { "없음" }
            val laws = Py.strs(it.optJSONArray("laws")).joinToString(", ").ifEmpty { "없음" }
            lines.add("[${Py.s(it.opt("id")).ifEmpty { "None" }}] ${Py.s(it.opt("name")).ifEmpty { "None" }} (책 '${p.book}' PDF $p0~${p1}쪽, ${Py.str(it, "where")})\n" +
                    "  답안 자리: ${Py.str(it, "slot")} / 판례: $cases / 조문: $laws\n" +
                    "  기록에서 드러나는 모양: ${Py.str(it, "shape")}\n  답안: ${Py.str(it, "answer")}\n  자주 놓치는 것: ${Py.str(it, "miss")}")
            keep.put(JSONObject().put("id", it.opt("id") ?: JSONObject.NULL).put("name", it.opt("name") ?: JSONObject.NULL).put("book", p.book)
                .put("pages", it.opt("pages") ?: JSONObject.NULL).put("slot", it.opt("slot") ?: JSONObject.NULL))
        }
        return JSONObject().put("text", "기록형 책 쟁점 목록 (프로그램이 판례번호·조문·낱말로 책 목록에서 고른 것. 이 법리와 맞지 않는 것은 쓰지 않음):\n" + lines.joinToString("\n"))
            .put("keep", keep).put("have", true)
    }
}
