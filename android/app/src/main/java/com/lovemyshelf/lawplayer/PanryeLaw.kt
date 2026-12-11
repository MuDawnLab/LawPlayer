package com.lovemyshelf.lawplayer

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 법제처 국가법령정보센터 Open API(판례보기.pyw의 law_get·search·precedent·lower·article·law_change를 옮김).
 * 인증키는 태블릿 열쇠 보관함(Keys.LAW)에만 둬요. 받은 것은 PC와 같은 이름으로 cache에 둬요.
 */
object PLaw {
    private const val LAW = "https://www.law.go.kr/DRF/"
    /** 시험에서만 법제처 대신 가짜 서버 주소를 넣어요(null이면 법제처) */
    @Volatile internal var baseForTest: String? = null
    private const val VER_DAYS = 7   // 연혁 목록·못 찾은 원심은 일주일 뒤 새로

    private val cache get() = Panrye.cache

    fun get(path: String, params: List<Pair<String, Any>>): JSONObject {
        val oc = Keys.get(Keys.LAW)
        if (oc.isEmpty()) throw NoLawKey()
        val all = listOf<Pair<String, Any>>("OC" to oc, "type" to "JSON") + params
        val url = (baseForTest ?: LAW) + path + "?" + all.joinToString("&") { URLEncoder.encode(it.first, "UTF-8") + "=" + URLEncoder.encode(it.second.toString(), "UTF-8") }
        val text = try {
            val c = URL(url).openConnection() as HttpURLConnection
            try {
                c.setRequestProperty("User-Agent", "panrye-viewer")
                c.connectTimeout = 20000; c.readTimeout = 20000
                val code = c.responseCode
                if (code !in 200..299) throw LawDown(IOException("HTTP $code"))
                String(c.inputStream.use { readAll(it) }, Charsets.UTF_8)
            } finally { c.disconnect() }
        } catch (e: LawDown) { throw e } catch (e: IOException) { throw LawDown(e) }
        return try { JSONObject(text) } catch (e: Exception) { throw IllegalStateException("법제처 답을 읽지 못했어요. 법제처 키가 맞는지 봐 주세요.") }
    }

    fun search(number: String): JSONArray {
        if (!Keys.has(Keys.LAW)) return JSONArray()
        val key = Py.WS.replace(number, "")
        val detc = key.contains("헌")
        val target = if (detc) "detc" else "prec"
        val data = get("lawSearch.do", listOf("target" to target, "nb" to key, "display" to 20))
        val root = data.optJSONObject(if (detc) "DetcSearch" else "PrecSearch") ?: JSONObject()
        val found = Py.objs(root.opt(if (detc) "Detc" else "prec"))
        var exact = found.filter { Py.WS.replace(Py.str(it, "사건번호"), "") == key }
        if (exact.isEmpty()) exact = found.filter { p -> Py.CASE_NUM.findAll(Py.WS.replace(Py.str(p, "사건번호"), "")).any { it.value == key } }
        val out = JSONArray()
        for (p in exact) {
            if (detc) out.put(JSONObject().put("id", "detc:" + Py.str(p, "헌재결정례일련번호")).put("no", Py.nul(Py.str(p, "사건번호")))
                .put("court", "헌법재판소").put("date", Py.nul(Py.str(p, "종국일자"))).put("name", Py.nul(Py.str(p, "사건명"))).put("kind", "결정"))
            else out.put(JSONObject().put("id", "prec:" + Py.str(p, "판례일련번호")).put("no", Py.nul(Py.str(p, "사건번호")))
                .put("court", Py.nul(Py.str(p, "법원명"))).put("date", Py.nul(Py.str(p, "선고일자"))).put("name", Py.nul(Py.str(p, "사건명")))
                .put("kind", Py.nul(Py.str(p, "판결유형"))))
        }
        return out
    }

    fun findPrec(q0: String): JSONArray {
        val out = JSONArray()
        if (!Keys.has(Keys.LAW)) return out
        val q = Py.WS_RUN.replace(q0, " ").trim()
        if (q.isEmpty()) return out
        val found = Py.objs(get("lawSearch.do", listOf("target" to "prec", "query" to q, "search" to 2, "display" to 20))
            .optJSONObject("PrecSearch")?.opt("prec"))
        for (p in found) {
            if (Py.str(p, "판례일련번호").isEmpty()) continue
            out.put(JSONObject().put("id", "prec:" + Py.str(p, "판례일련번호")).put("no", Py.nul(Py.str(p, "사건번호")))
                .put("court", Py.nul(Py.str(p, "법원명"))).put("date", Py.nul(Py.str(p, "선고일자"))).put("name", Py.nul(Py.str(p, "사건명"))))
        }
        return out
    }

    private val PID_RE = Regex("(?:prec|detc):\\d+|net:[0-9a-f]{16}")

    fun pidSplit(pid: String): Pair<String, String> {
        if (!PID_RE.matches(pid)) throw IllegalArgumentException("판례 일련번호 모양이 맞지 않아요.")
        return Pair(pid.substringBefore(':'), pid.substringAfter(':'))
    }

    fun precedent(pid: String): JSONObject {
        val (target, num) = pidSplit(pid)
        val f = File(cache, "$target-$num.json")
        Py.readJson(f)?.let { return it }
        if (target == "net") throw IllegalStateException("인터넷에서 구한 판결문 파일이 이 태블릿에 없어요. 사건번호로 다시 열어 주세요.")
        var data = get("lawService.do", listOf("target" to target, "ID" to num)).optJSONObject(if (target == "detc") "DetcService" else "PrecService")
        if (data == null || data.length() == 0) throw IllegalStateException("법제처에서 이 판례 본문을 받지 못했어요.")
        if (target == "detc") {
            val d = data
            data = JSONObject().put("사건명", d.opt("사건명")).put("사건번호", d.opt("사건번호")).put("법원명", "헌법재판소")
                .put("선고일자", d.opt("종국일자")).put("판결유형", "결정").put("판시사항", d.opt("판시사항"))
                .put("판결요지", d.opt("결정요지")).put("참조조문", d.opt("참조조문")).put("참조판례", d.opt("참조판례"))
                .put("판례내용", d.opt("전문"))
        }
        Py.write(f, data.toString())
        Panrye.changed()
        return data
    }

    // ───────── 원심 ─────────

    private val LOWER_LINE = Regex("【\\s*원\\s*심\\s*판\\s*결\\s*】\\s*([^【]*)")
    private val LOWER_NO = Regex("(\\d{2,4})\\s*([가-힣]{1,4})\\s*(\\d{1,7})")
    val LOWER_DATE = Regex("((?:19|20)\\d{2})\\s*\\.\\s*(\\d{1,2})\\s*\\.\\s*(\\d{1,2})")

    private fun courtNorm(s0: String): String {
        var s = Regex("[\\s·()（）\\[\\]]").replace(s0, "")
        for ((a, b) in listOf("고법" to "고등법원", "지법" to "지방법원", "가법" to "가정법원", "행법" to "행정법원")) s = s.replace(a, b)
        return s.removeSuffix("재판부")
    }

    fun plainHtml(v: String): String {
        val t = Regex("(?i)<br\\s*/?>").replace(v, "\n")
        return Py.unescape(Regex("<[^>]+>").replace(t, ""))
    }

    fun lower(pid: String): JSONObject {
        val (target, num) = pidSplit(pid)
        val f = File(cache, "lower-$target-$num.json")
        var meta = Py.readJson(f)
        if (meta != null && meta.optString("status") in setOf("none", "other") && System.currentTimeMillis() - f.lastModified() >= VER_DAYS * 86400_000L) meta = null
        if (meta == null) {
            if (!Keys.has(Keys.LAW)) return JSONObject().put("status", "none").put("no_oc", true)
            meta = lowerFind(pid)
            Py.write(f, meta.toString())
            Panrye.changed()
        }
        val out = JSONObject(meta.toString())
        if (out.optString("status") == "ok") out.put("data", precedent(out.getJSONObject("hit").getString("id")))
        return out
    }

    private fun lowerFind(pid: String): JSONObject {
        if (pid.startsWith("detc:")) return JSONObject().put("status", "noline")
        val text = plainHtml(Py.str(precedent(pid), "판례내용"))
        val m = LOWER_LINE.find(text) ?: return JSONObject().put("status", "noline")
        val line = Py.WS_RUN.replace(m.groupValues[1], " ").trim()
        val d = LOWER_DATE.find(line)
        val date = if (d != null) d.groupValues[1] + "%02d".format(d.groupValues[2].toInt()) + "%02d".format(d.groupValues[3].toInt()) else ""
        val court = if (d != null) line.substring(0, d.range.first).trim() else line.split(Regex("\\d"), 2)[0].trim()
        val after = if (line.contains("선고")) line.substring(line.indexOf("선고") + 2) else line
        val nos = LinkedHashSet<String>()
        for (x in LOWER_NO.findAll(after)) nos.add(x.groupValues[1] + x.groupValues[2] + x.groupValues[3])
        val meta = JSONObject().put("line", line).put("court", court).put("date", date).put("nos", JSONArray(nos.toList()))
        if (nos.isEmpty()) return meta.put("status", "nonum")
        val want = courtNorm(court)
        val others = JSONArray()
        for (no in nos) {
            val hs = search(no)
            for (i in 0 until hs.length()) {
                val h = hs.getJSONObject(i)
                if (!Py.str(h, "id").startsWith("prec:")) continue
                val hd = Regex("\\D").replace(Py.str(h, "date"), "")
                val got = courtNorm(Py.str(h, "court"))
                val sameDay = date.isNotEmpty() && hd == date
                if (got.isNotEmpty() && want.isNotEmpty() && ((got == want && (date.isEmpty() || hd.isEmpty() || sameDay))
                            || (sameDay && (got.contains(want) || want.contains(got))))) {
                    return meta.put("status", "ok").put("hit", h)
                }
                others.put("${Py.str(h, "court").ifEmpty { "법원 모름" }} ${Py.str(h, "no").ifEmpty { no }}")
            }
        }
        return meta.put("status", if (others.length() > 0) "other" else "none").put("others", others)
    }

    // ───────── 법조문 ─────────

    private fun safeName(name: String) = Regex("[^0-9A-Za-z가-힣·]").replace(name, "_").take(60)

    fun lawVersions(name: String): JSONArray {
        val f = File(cache, "lawver-${safeName(name)}.json")
        if (f.exists() && System.currentTimeMillis() - f.lastModified() < VER_DAYS * 86400_000L) {
            try { return JSONArray(f.readText(Charsets.UTF_8)) } catch (e: Exception) { }
        }
        val out = ArrayList<JSONObject>()
        var page = 1
        while (page <= 10) {
            val data = get("lawSearch.do", listOf("target" to "eflaw", "query" to name, "nw" to "1", "display" to 100, "page" to page)).optJSONObject("LawSearch") ?: JSONObject()
            for (x in Py.objs(data.opt("law"))) {
                if (name == Py.str(x, "법령명한글") || name == Py.str(x, "법령약칭명")) {
                    out.add(JSONObject().put("name", Py.nul(Py.str(x, "법령명한글"))).put("mst", Py.nul(Py.str(x, "법령일련번호")))
                        .put("ef", Py.nul(Py.str(x, "시행일자"))).put("prom", Py.nul(Py.str(x, "공포일자"))).put("kind", Py.nul(Py.str(x, "제개정구분명"))))
                }
            }
            val total = Py.str(data, "totalCnt").toIntOrNull() ?: 0
            if (page * 100 >= total) break
            page++
        }
        val seen = HashSet<String>()
        val uniq = JSONArray()
        for (v in out.sortedBy { Py.str(it, "ef") }) {
            if (seen.add(Py.str(v, "mst") + "|" + Py.str(v, "ef"))) uniq.put(v)
        }
        Py.write(f, uniq.toString())
        Panrye.changed()
        return uniq
    }

    private fun articleText(unit: Any?): String {
        val units = when (unit) { is JSONArray -> Py.objs(unit); is JSONObject -> listOf(unit); else -> emptyList() }
        val lines = ArrayList<String>()
        fun asList(v: Any?) = Py.objs(v)
        for (u in units) {
            if (Py.str(u, "조문여부") == "전문") continue
            if (Py.str(u, "조문내용").isNotEmpty()) lines.add(Py.str(u, "조문내용").trim())
            for (h in asList(u.opt("항"))) {
                if (Py.str(h, "항내용").isNotEmpty()) lines.add(Py.str(h, "항내용").trim())
                for (ho in asList(h.opt("호"))) {
                    if (Py.str(ho, "호내용").isNotEmpty()) lines.add("  " + Py.str(ho, "호내용").trim())
                    for (mk in asList(ho.opt("목"))) if (Py.str(mk, "목내용").isNotEmpty()) lines.add("    " + Py.str(mk, "목내용").trim())
                }
            }
        }
        return lines.joinToString("\n")
    }

    fun articleAt(v: JSONObject, jo: String): JSONObject {
        val f = File(cache, "art-${Py.str(v, "mst")}-${Py.str(v, "ef")}-$jo.json")
        Py.readJson(f)?.let { return it }
        val data = get("lawService.do", listOf("target" to "eflawjosub", "MST" to Py.str(v, "mst"), "efYd" to Py.str(v, "ef"), "JO" to jo)).optJSONObject("법령") ?: JSONObject()
        val unit = data.optJSONObject("조문")?.opt("조문단위")
        val text = if (unit != null) articleText(unit) else ""
        var title = ""
        for (u in when (unit) { is JSONArray -> Py.objs(unit); is JSONObject -> listOf(unit); else -> emptyList() }) if (title.isEmpty()) title = Py.str(u, "조문제목")
        val res = JSONObject().put("ef", v.opt("ef")).put("prom", v.opt("prom")).put("kind", v.opt("kind")).put("title", title).put("text", text)
        if (text.isNotEmpty()) { Py.write(f, res.toString()); Panrye.changed() }
        return res
    }

    private fun today(): String = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date())
    private val NORM = Regex("\\s|<[^>]*>|\\([^)]*\\)")

    fun findVersions(name: String): JSONArray {
        val words = name.split(" ")
        for (i in words.indices) {
            val vers = lawVersions(words.subList(i, words.size).joinToString(" "))
            if (vers.length() > 0) return vers
        }
        return JSONArray()
    }

    private fun pick(vers: List<JSONObject>, d: String): JSONObject? = vers.filter { Py.str(it, "ef") <= d }.maxByOrNull { Py.str(it, "ef") }

    fun article(name0: String, jo: String, date: String): JSONObject {
        val name = Py.WS_RUN.replace(name0, " ").trim()
        if (!Regex("\\d{6}").matches(jo) || name.isEmpty() || name.length > 80) throw IllegalArgumentException("조문 번호 모양이 맞지 않아요.")
        if (!Keys.has(Keys.LAW)) {
            val wf = File(cache, "artweb-${PTab.sha16(name + "|" + jo)}.json")
            Py.readJson(wf)?.let { return it }
            return JSONObject().put("status", "no_oc").put("name", name).put("jo", jo)
        }
        val arr = findVersions(name)
        if (arr.length() == 0) return JSONObject().put("status", "none").put("name", name)
        val vers = Py.objs(arr)
        val t = today()
        val nowV = pick(vers, t) ?: vers.last()
        val dd = Regex("\\D").replace(date, "").take(8).ifEmpty { t }
        val thenV = pick(vers, dd)
        val now = articleAt(nowV, jo)
        val then = if (thenV != null && thenV !== nowV) articleAt(thenV, jo) else if (thenV != null) now else null
        val norm = { s: String -> NORM.replace(s, "") }
        return JSONObject().put("status", "ok").put("name", vers.last().opt("name")).put("jo", jo).put("now", now)
            .put("then", then ?: JSONObject.NULL)
            .put("same", then != null && norm(Py.str(then, "text")) == norm(Py.str(now, "text")))
    }

    fun lawChange(name0: String, jo: String, date0: String): JSONObject {
        val name = Py.WS_RUN.replace(name0, " ").trim()
        val date = Regex("\\D").replace(date0, "").take(8)
        if (!Regex("\\d{6}").matches(jo) || name.isEmpty() || name.length > 80 || date.length != 8) throw IllegalArgumentException("조문 번호나 시험일 모양이 맞지 않아요.")
        if (!Keys.has(Keys.LAW)) return JSONObject().put("status", "none").put("no_oc", true).put("name", name).put("jo", jo)
        val f = File(cache, "lawchg-${safeName(name)}-$jo-$date.json")
        if (f.exists() && System.currentTimeMillis() - f.lastModified() < VER_DAYS * 86400_000L) Py.readJson(f)?.let { return it }
        val arr = findVersions(name)
        if (arr.length() == 0) return JSONObject().put("status", "none").put("name", name).put("jo", jo)
        val vers = Py.objs(arr)
        val base = pick(vers, date)
        val seq = ArrayList<JSONObject?>()
        seq.add(base); seq.addAll(vers.filter { Py.str(it, "ef") > date })
        val norm = { s: String -> NORM.replace(s, "") }
        val memo = HashMap<Int, String>()
        fun txt(i: Int): String = memo.getOrPut(i) { seq[i]?.let { norm(Py.str(articleAt(it, jo), "text")) } ?: "" }
        val found = ArrayList<JSONObject>()
        fun walk(lo: Int, hi: Int) {
            if (hi <= lo || txt(lo) == txt(hi)) return
            if (hi - lo == 1) { seq[hi]?.let { found.add(it) }; return }
            val mid = (lo + hi) / 2
            walk(lo, mid); walk(mid, hi)
        }
        walk(0, seq.size - 1)
        val ch = JSONArray()
        for (v in found.sortedBy { Py.str(it, "ef") }) ch.put(JSONObject().put("ef", v.opt("ef")).put("prom", v.opt("prom")).put("kind", v.opt("kind")))
        val res = JSONObject().put("status", "ok").put("name", vers.last().opt("name")).put("jo", jo).put("date", date)
            .put("base", if (base != null) base.opt("ef") else "").put("changes", ch)
        Py.write(f, res.toString())
        Panrye.changed()
        return res
    }
}
