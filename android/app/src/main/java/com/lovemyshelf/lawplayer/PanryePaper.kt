package com.lovemyshelf.lawplayer

import android.content.ContentValues
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.text.Html
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextPaint
import android.text.style.StyleSpan
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * 태블릿 안의 종이 묶음: 판례보기.pyw의 paper_* 를 옮긴 것이에요. PC 없이 [종이 묶음] 탭을 열고 고치고, PDF도 태블릿에서 만들어요.
 * - 과목 글(형사법.md 등)은 앱 안(files/panrye/paper)에 둬요. 글 모양(시간 칸 '# 이름', 후보 주석)은 PC와 같아서 [자료 보내기·받기]로 옮길 수 있어요.
 * - 판결 읽기 답으로 만든 종이 묶음 답이 오면 과목 글의 '후보' 끝에 넣어요(paper_add). 종이에는 사용자가 시간 단추를 눌러야 들어가요.
 * - PDF는 시간 칸마다 하나('형사법 - 선택형 시간 전에 볼 것.pdf'), '나누기 전'은 '형사법.pdf'. 다운로드 폴더 아래 PAPER_REL_DIR에 둬요
 * (안드로이드 MediaStore, 저장소 권한을 묻지 않음). 이름을 바꾸거나 지운 시간의 예전 PDF는 지우지 않아요.
 */
object PPaper {
    private val lock = Any()
    private val pool = Executors.newSingleThreadExecutor { r -> Thread(r, "paper").apply { priority = Thread.MIN_PRIORITY } }

    // 사건번호 가운데 부호문자로 과목을 나눠요(pyw PAPER_SUBJECTS와 같아요)
    private val SUBJECTS: List<Pair<String, Set<String>>> = listOf(
        "형사법" to setOf("고합", "고단", "고정", "고약", "고약전", "노", "도", "로", "모", "오", "보", "코", "조", "토",
            "초적", "초보", "초재", "초사", "초기",
            "감고", "감노", "감도", "감로", "감모", "감오", "감토", "감초",
            "전고", "전노", "전도", "전오", "전초", "전로", "전모",
            "보고", "보노", "보도", "보오", "보초", "보로", "보모",
            "치고", "치노", "치도", "치오", "치초", "초치", "치로", "치모",
            "동고", "동노", "동도", "동오", "동초"),
        "민사법" to setOf("가합", "가단", "가소", "나", "다", "라", "마", "그", "바", "머", "자", "차", "차전", "러",
            "카합", "카단", "카공", "카담", "카명", "카불", "카조", "카구", "카확", "카열", "카임", "카정", "카경", "카소", "카기",
            "타경", "타채", "타배", "타인", "타기", "비합", "비단",
            "드합", "드단", "르", "므", "브", "스", "으", "너", "츠", "즈합", "즈단", "즈기", "느합", "느단",
            "후개", "후감", "후기", "호명", "호기", "호협"),
        "공법" to setOf("구합", "구단", "누", "두", "루", "무", "부", "사", "아", "수", "우", "수흐", "주", "추", "쿠"))
    val NAMES: List<String> = SUBJECTS.map { it.first } + "기타"
    val CODES: Set<String> = SUBJECTS.flatMap { it.second }.toSet()

    const val CIRC = "①②③④⑤⑥⑦⑧⑨⑩⑪⑫⑬⑭⑮⑯⑰⑱⑲⑳"
    const val V = 2
    const val DROP_HEAD = "<!-- 후보: 아직 종이(PDF)에 넣지 않은 묶음이에요. 판례보기 [종이 묶음]에서 후보의 시간 단추([선택형]·[사례형]·[기록형] 등)를 누르면 그 시간 종이에 들어가요."
    private const val NOT_MINE = "-"
    private val DROP_RE = Regex("^<!--\\s*(?:후보|뺀 것)[^\\n]*\\n?", RegexOption.MULTILINE)
    private val H1 = Regex("^\\s{0,3}#(?!#)\\s+(.*?)\\s*#*\\s*$")
    private val HN = Regex("^\\s{0,3}#{1,6}\\s+(.*?)\\s*#*\\s*$")
    private val HR = Regex("(?:-\\s*){3,}|(?:\\*\\s*){3,}|(?:_\\s*){3,}")
    private val KEYLINE = Regex("^(?:\\d+\\s*[.)]\\s*)?(주제|쟁점|결론|논거|예외|단서)\\s*[:：]\\s*(.*)$")
    private val KEY_OLD = mapOf("쟁점" to "주제", "단서" to "예외")
    private val HEAD_NO = Regex("\\d{2,4}\\s*[가-힣]+\\s*\\d+")
    private val SUBJ_RE = Regex("^\\s*\\d{2,4}\\s*([가-힣]+)")
    val PLACE: String get() = "다운로드 › " + BuildConfig.PAPER_REL_DIR.trimEnd('/').replace("/", " › ")
    private val REL: String get() = Environment.DIRECTORY_DOWNLOADS + "/" + BuildConfig.PAPER_REL_DIR

    val dir get() = File(Panrye.root, "paper")
    private val stateF get() = File(Panrye.root, "paper-state.json")
    private val pdfF get() = File(Panrye.root, "paper-pdf.json")

    // ───────── 글 모양(pyw paper_parse·paper_dump·paper_split·paper_join) ─────────

    class Case(val head: String, val blocks: MutableList<MutableList<Pair<String, String>>> = ArrayList())
    class Sec(val name: String, val pre: MutableList<String> = ArrayList(), val cases: MutableList<Case> = ArrayList())
    class Doc(val pre: MutableList<String> = ArrayList(), val cases: MutableList<Case> = ArrayList(), val secs: MutableList<Sec> = ArrayList())

    fun parse(part: String, secs: Boolean = false): Doc {
        val out = Doc()
        var cur: Case? = null
        var blk: MutableList<Pair<String, String>>? = null
        var sec: Sec? = null
        var lst = out.cases
        for (ln in part.replace("\r\n", "\n").split("\n")) {
            val s1 = if (secs) H1.find(ln) else null
            if (s1 != null) {
                sec = Sec(s1.groupValues[1].trim())
                out.secs.add(sec)
                lst = sec.cases
                cur = null; blk = null
                continue
            }
            val h = HN.find(ln)
            if (h != null) {
                cur = Case(h.groupValues[1].trim())
                lst.add(cur)
                blk = null
                continue
            }
            if (cur == null) { (sec?.pre ?: out.pre).add(ln); continue }
            val t = ln.trim()
            if (t.isEmpty() || HR.matches(t)) { blk = null; continue }
            val m = KEYLINE.find(t)
            if (m != null) {
                val k = KEY_OLD[m.groupValues[1]] ?: m.groupValues[1]
                val v = m.groupValues[2].trim()
                if (blk == null || (k == "주제" && blk.isNotEmpty()) || blk.any { it.first == k }) {
                    blk = ArrayList(); cur.blocks.add(blk)
                }
                if (v.isNotEmpty() && v != "없음") blk.add(Pair(k, v))
                continue
            }
            if (blk == null) { blk = ArrayList(); cur.blocks.add(blk) }
            blk.add(Pair("", t))
        }
        for (c in out.cases + out.secs.flatMap { it.cases }) c.blocks.removeAll { it.isEmpty() }
        return out
    }

    fun blkMd(b: List<Pair<String, String>>): String = b.joinToString("\n") { (k, t) -> if (k.isNotEmpty()) "$k: $t" else t }

    fun dump(doc: Doc): String {
        val out = ArrayList<String>()
        val pre = doc.pre.joinToString("\n").trim('\n').trimEnd()
        if (pre.isNotEmpty()) out.add(pre)
        fun cases(cs: List<Case>) {
            for (c in cs) if (c.blocks.isNotEmpty()) out.add((listOf("## ${c.head}") + c.blocks.map { blkMd(it) }).joinToString("\n\n"))
        }
        cases(doc.cases)
        for (s in doc.secs) {
            out.add("# ${s.name}")
            val sp = s.pre.joinToString("\n").trim('\n').trimEnd()
            if (sp.isNotEmpty()) out.add(sp)
            cases(s.cases)
        }
        return out.joinToString("\n\n")
    }

    /** MD를 (종이에 나오는 글, 후보 글)로 나눠요 */
    fun split(md0: String): Pair<String, String> {
        val md = md0.replace("\r\n", "\n").replace("\r", "\n")
        val m = DROP_RE.find(md) ?: return Pair(md, "")
        val end = m.range.last + 1
        val j = md.indexOf("-->", end)
        val drop = if (j >= 0) md.substring(end, j) else md.substring(end)
        val rest = if (j >= 0) md.substring(j + 3).trim('\n') else ""
        var main = md.substring(0, m.range.first).trimEnd('\n')
        if (rest.isNotBlank()) main = if (main.isNotBlank()) main + "\n\n" + rest else rest
        return Pair(main, drop)
    }

    fun join(main0: String, drop0: String): String {
        val main = main0.trim('\n'); val drop = drop0.trim('\n')
        var t = main
        if (drop.isNotBlank()) t = (if (t.isNotBlank()) t + "\n\n" else "") + DROP_HEAD + "\n\n" + drop + "\n\n-->"
        return if (t.isNotBlank()) t + "\n" else ""
    }

    // ───────── 과목·머리글 ─────────

    fun subject(no: String): String {
        var code = SUBJ_RE.find(no)?.groupValues?.get(1) ?: ""
        if (code.startsWith("헌")) return "공법"
        if (code.length > 1 && code.startsWith("재")) code = code.substring(1)
        for ((n, cs) in SUBJECTS) if (code in cs) return n
        return "기타"
    }

    private fun date(ymd: String): String {
        val d = ymd.replace(Regex("\\D"), "")
        return if (d.length == 8) "${d.substring(0, 4)}. ${d.substring(4, 6).toInt()}. ${d.substring(6).toInt()}." else ymd
    }

    private fun head(data: JSONObject): String = listOf(Py.str(data, "법원명"), date(Py.str(data, "선고일자")), "선고",
        Py.str(data, "사건번호"), Py.str(data, "판결유형")).filter { it.isNotEmpty() }.joinToString(" ")

    fun headNo(head: String): String = Py.WS.replace(HEAD_NO.find(head)?.value ?: head, "")

    fun isNew(ans: JSONObject?): Boolean = ans != null && ans.optString("status") == "ok" && ans.optJSONObject("result")?.optJSONArray("paper") != null

    private fun blockMd(b: JSONObject): String {
        var t = b.optString("text")
        val n = b.optInt("group", 0)
        if (n in 1..CIRC.length) t += "\n· 적용 ${CIRC[n - 1]}"
        return t
    }

    private fun rows(md: String): MutableList<Pair<String, String>> =
        md.split("\n").map { it.trim() }.filter { it.isNotEmpty() }.map { Pair("", it) }.toMutableList()

    // ───────── 파일 ─────────

    fun path(name: String): File {
        if (name !in NAMES) throw IllegalArgumentException("과목 이름이 맞지 않아요.")
        return File(dir, "$name.md")
    }

    fun readMd(name: String): String = try { val f = path(name); if (f.exists()) f.readText(Charsets.UTF_8) else "" } catch (e: IllegalArgumentException) { throw e } catch (e: Exception) { "" }

    private fun writeMd(name: String, text: String) { Py.write(path(name), text) }

    private fun sha1(b: ByteArray): String = MessageDigest.getInstance("SHA-1").digest(b).joinToString("") { "%02x".format(it) }

    private fun state(): JSONObject {
        val d = Py.readJson(stateF) ?: JSONObject()
        if (d.optJSONObject("done") == null) d.put("done", JSONObject())
        if (d.optJSONObject("fail") == null) d.put("fail", JSONObject())
        return d
    }

    private fun saveState(d: JSONObject) = Py.write(stateF, d.toString(1))

    // ───────── 후보 넣기(pyw paper_insert·paper_swap·paper_add) ─────────

    private fun insert(name: String, head: String, mds: List<String>) {
        if (mds.isEmpty()) return
        val (main, drop0) = split(readMd(name))
        val entry = "## $head\n\n" + mds.joinToString("\n\n")
        val drop = (if (drop0.isNotBlank()) drop0.trim('\n') + "\n\n" else "") + entry
        writeMd(name, join(main, drop))
    }

    private fun swap(name: String, head: String, no: String, old: List<String>, new: List<String>, fromOld: Boolean): List<String> {
        val key = Py.WS.replace(no, "")
        val (main, drop) = split(readMd(name))
        val doc = parse(drop)
        var mine = doc.cases.filter { headNo(it.head) == key }.toMutableList()
        var changed = false
        val made = ArrayList<String>()
        if (fromOld) {
            val olds = mine.flatMap { c -> c.blocks.filter { b -> b.any { it.first.isNotEmpty() } }.map { Pair(c, it) } }
            if (olds.isEmpty()) return List(new.size) { NOT_MINE }
            for ((c, b) in olds) c.blocks.remove(b)
            mine[0].blocks.addAll(new.map { rows(it) })
            made.addAll(new); changed = true
        } else {
            fun find(md: String): Pair<Case, Int>? {
                for (c in mine) for ((bi, b) in c.blocks.withIndex()) if (blkMd(b) == md) return Pair(c, bi)
                return null
            }
            for (i in 0 until maxOf(old.size, new.size)) {
                val o = old.getOrNull(i)
                val nw = new.getOrNull(i)
                if (o == NOT_MINE) { if (nw != null) made.add(NOT_MINE); continue }
                if (o != null && o == nw) { made.add(o); continue }
                val at = if (o != null) find(o) else null
                if (o == null) {   // 법리 상자가 늘었어요: 새 자리는 후보 끝에
                    if (mine.isEmpty()) { val c = Case(head); doc.cases.add(c); mine = mutableListOf(c) }
                    mine.last().blocks.add(rows(nw!!))
                    made.add(nw); changed = true
                } else if (at != null) {
                    val (c, bi) = at
                    if (nw == null) c.blocks.removeAt(bi) else { c.blocks[bi] = rows(nw); made.add(nw) }
                    changed = true
                } else if (nw != null) {
                    made.add(o)   // 사용자 것(종이에 넣음·고침·지움): 그대로 두고 이 자리는 앞으로도 건드리지 않아요
                }
            }
        }
        if (changed) {
            doc.cases.removeAll { it.blocks.isEmpty() }
            writeMd(name, join(main, dump(doc)))
        }
        return made
    }

    private val making = HashSet<String>()

    /** 종이 묶음 답을 과목 글 '후보'에 넣고 과목 이름을 돌려줘요. 꺼 있거나 이미 넣었으면 "" */
    fun add(pid: String, ans: JSONObject): String {
        if (!isNew(ans)) return ""
        val list = ans.optJSONObject("result")?.optJSONArray("paper") ?: JSONArray()
        val src = sha1((0 until list.length()).joinToString("\u0001") { val o = list.optJSONObject(it); "${o?.optString("text")}\u0000${o?.optInt("group", 0)}" }.toByteArray(Charsets.UTF_8))
        synchronized(lock) {
            val d = state()
            val prev = d.getJSONObject("done").optJSONObject(pid)
            if (!Panrye.paperOn() || pid in making) return ""
            if (prev != null && prev.optInt("v") == V && prev.optString("src") == src) return ""
            making.add(pid)
        }
        var no = ""
        try {
            val data = PLaw.precedent(pid)
            no = Py.str(data, "사건번호")
            val mds = ArrayList<String>()
            for (i in 0 until list.length()) { val b = list.optJSONObject(i) ?: continue; if (b.optString("text").isNotEmpty()) mds.add(blockMd(b)) }
            val name = subject(no)
            synchronized(lock) {
                val d = state()
                if (!Panrye.paperOn()) return ""
                val prev = d.getJSONObject("done").optJSONObject(pid)
                val made: List<String>
                if (prev == null) {
                    if (mds.isEmpty()) { fail(pid, "none", null, no); return "" }
                    insert(name, head(data), mds)
                    made = mds
                } else {
                    made = swap(name, head(data), no, Py.strs(prev.optJSONArray("made")), mds, prev.optInt("v") != V)
                }
                d.getJSONObject("done").put(pid, JSONObject().put("no", no).put("file", "$name.md").put("at", Py.now()).put("cands", mds.size)
                    .put("v", V).put("ans", ans.opt("at") ?: JSONObject.NULL).put("src", src).put("made", JSONArray(made)))
                d.getJSONObject("fail").remove(pid)
                saveState(d)
            }
            pdfSoon()
            return name
        } catch (e: Exception) {
            fail(pid, "cands", e, no)
            throw e
        } finally {
            synchronized(lock) { making.remove(pid) }
        }
    }

    /** 답을 돌려주는 것을 늦추지 않게 뒤에서 넣어요 */
    fun soon(pid: String, ans: JSONObject) {
        if (!isNew(ans)) return
        try { pool.execute { try { add(pid, ans) } catch (e: Throwable) { } } } catch (e: Throwable) { }
    }

    private fun fail(pid: String, what: String, e: Throwable?, no0: String) {
        val no = no0.ifEmpty { try { Py.str(PLaw.precedent(pid), "사건번호") } catch (x: Throwable) { "" } }
        val why = if (what == "none") "판결 읽기 답에 법리 문장도 판결요지도 없어 종이 묶음을 만들지 못했어요. [이 판례 다시 묻기]로 판결 읽기를 다시 하면 다시 만들어요."
            else "후보 넣기에서 못 넣었어요(${(e?.let { Py.msg(it) } ?: "").take(150)}). 판례보기에서 이 판례를 다시 열면 다시 넣어요."
        synchronized(lock) {
            val d = state()
            if (!Panrye.paperOn() || d.getJSONObject("done").has(pid)) return
            d.getJSONObject("fail").put(pid, JSONObject().put("no", no.ifEmpty { pid }).put("subj", subject(no)).put("what", what)
                .put("at", Py.now()).put("next", 0).put("why", why))
            saveState(d)
        }
    }

    // ───────── [종이 묶음] 창(pyw paper_files·paper_read·paper_one·paper_write) ─────────

    private fun bytesOf(name: String): Triple<ByteArray?, String, Long> {
        val f = path(name)
        if (!f.exists()) return Triple(null, "", 0)
        val b = f.readBytes()
        return Triple(b, sha1(b), f.lastModified() / 1000)
    }

    fun files(): JSONObject {
        val out = JSONArray()
        for (n in NAMES) {
            val f = path(n)
            out.put(JSONObject().put("name", n).put("exists", f.exists()).put("size", if (f.exists()) f.length() else 0).put("at", if (f.exists()) f.lastModified() / 1000 else 0))
        }
        val fails = state().getJSONObject("fail")
        val lst = fails.keys().asSequence().mapNotNull { fails.optJSONObject(it) }.sortedByDescending { it.optLong("at") }.toList()
        val fail = JSONArray()
        for (f in lst) fail.put(JSONObject().put("subj", f.optString("subj", "기타")).put("no", f.optString("no")).put("why", f.optString("why")).put("next", 0))
        pdfCheck()
        return JSONObject().put("files", out).put("pdf", pdfStatus()).put("fail", fail)
    }

    fun read(name: String): JSONObject {
        val (b, h, at) = bytesOf(name)
        pdfCheck()
        return JSONObject().put("name", name).put("exists", b != null).put("text", b?.toString(Charsets.UTF_8) ?: "")
            .put("hash", h).put("at", at).put("pdf", pdfStatus().opt(name) ?: JSONObject.NULL)
    }

    private fun count(part: String, no: String, secs: Boolean): Int {
        if (no.isEmpty()) return 0
        val doc = parse(part, secs)
        return (doc.cases + doc.secs.flatMap { it.cases }).filter { headNo(it.head) == no }.flatMap { c -> c.blocks.map { blkMd(it) } }.toSet().size
    }

    fun one(pid0: String, no0: String): JSONObject {
        val pid = pid0.trim()
        var no = Py.WS.replace(no0, "")
        val d = state()
        val done = d.getJSONObject("done"); val fails = d.getJSONObject("fail")
        if (no.isEmpty() && pid.isNotEmpty()) (done.optJSONObject(pid) ?: fails.optJSONObject(pid))?.let { no = Py.WS.replace(it.optString("no"), "") }
        if (no.isEmpty() && pid.isNotEmpty()) no = try {
            val (t, n) = PLaw.pidSplit(pid); Py.WS.replace(Py.str(Py.readJson(File(Panrye.cache, "$t-$n.json")), "사건번호"), "")
        } catch (e: Exception) { "" }
        val name = subject(no)
        val (main, drop) = split(readMd(name))
        val kept = count(main, no, true); val cands = count(drop, no, false)
        val made = done.has(pid) || (no.isNotEmpty() && done.keys().asSequence().any { Py.WS.replace(done.optJSONObject(it)?.optString("no") ?: "", "") == no })
        val out = JSONObject().put("name", name).put("no", no).put("state", "none").put("kept", kept).put("cands", cands).put("done", made)
        when {
            kept > 0 -> out.put("state", "in")
            cands > 0 -> out.put("state", "cand")
            !Panrye.paperOn() -> out.put("state", "off")
            else -> {
                var f = if (pid.isNotEmpty()) fails.optJSONObject(pid) else null
                if (f == null && no.isNotEmpty()) f = fails.keys().asSequence().mapNotNull { fails.optJSONObject(it) }.firstOrNull { Py.WS.replace(it.optString("no"), "") == no }
                if (f != null) out.put("state", "fail").put("why", f.optString("why"))
            }
        }
        return out
    }

    fun write(b: JSONObject): JSONObject {
        val name = Py.str(b, "name")
        val text = b.opt("text") as? String ?: throw IllegalArgumentException("저장할 글이 없어요.")
        val f = path(name)
        val new = text.replace("\r\n", "\n").toByteArray(Charsets.UTF_8)
        synchronized(lock) {
            val (cur, h, at) = bytesOf(name)
            if (b.opt("force") != true && h != Py.str(b, "base")) {
                return JSONObject().put("conflict", true).put("name", name).put("exists", cur != null)
                    .put("text", cur?.toString(Charsets.UTF_8) ?: "").put("hash", h).put("at", at)
            }
            Py.writeBytes(f, new)
        }
        pdfSoon()
        return JSONObject().put("ok", true).put("name", name).put("hash", sha1(new)).put("at", f.lastModified() / 1000)
    }

    /** [자료 받기]: 받은 과목 글이 더 새것이면 넣어요. 바뀌기 전 글은 paper-before-import에 남겨요. 돌려주는 값: 1 바뀜, 0 같음, -1 이 태블릿 것이 더 새것 */
    fun importMd(name: String, data: ByteArray, m: Long): Int {
        if (name !in NAMES) return 0
        val new = String(data, Charsets.UTF_8).replace("\r\n", "\n").toByteArray(Charsets.UTF_8)
        synchronized(lock) {
            val f = path(name)
            val old = if (f.exists()) f.readBytes() else null
            if (old != null && old.contentEquals(new)) return 0
            if (old != null && m <= f.lastModified()) return -1
            if (old != null) {
                val keep = File(Panrye.root, "paper-before-import")
                Py.writeBytes(File(keep, "$name ${SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())}.md"), old)
            }
            Py.writeBytes(f, new)
        }
        pdfSoon()
        return 1
    }

    // ───────── PDF(pyw paper_pages·paper_watch). 안드로이드 PdfDocument로 A4 흑백 ─────────

    private const val STYLE = "22판 태블릿 A4"
    private val pdfInfo = HashMap<String, JSONObject>()   // 과목 → {state, err}
    @Volatile private var pdfAt = 0L

    internal fun setPdfInfoForTest(name: String, info: JSONObject?) {
        synchronized(pdfInfo) {
            if (info == null) pdfInfo.remove(name) else pdfInfo[name] = info
        }
    }

    fun pdfSoon() {
        val at = System.currentTimeMillis()
        pdfAt = at
        try {
            pool.execute {
                try { Thread.sleep(1500) } catch (e: InterruptedException) { return@execute }
                if (pdfAt == at) pdfAll()
            }
        } catch (e: Throwable) { }
    }

    /** 창을 열 때 한 번 봐요(PDF가 없거나 글이 바뀌었으면 만들어요) */
    private fun pdfCheck() {
        val saved = Py.readJson(pdfF) ?: JSONObject()
        for (n in NAMES) {
            val f = path(n)
            if (!f.exists()) continue
            val s = saved.optJSONObject(n)
            if (s == null || s.optString("hash") != mainHash(n) || s.optString("style") != STYLE) { pdfSoon(); return }
        }
    }

    private fun mainHash(name: String): String = sha1(split(readMd(name)).first.toByteArray(Charsets.UTF_8))

    fun pdfStatus(): JSONObject {
        val saved = Py.readJson(pdfF) ?: JSONObject()
        val out = JSONObject()
        for (n in NAMES) {
            val s = saved.optJSONObject(n) ?: JSONObject()
            val files = JSONArray()
            val fs = s.optJSONArray("files")
            if (fs != null && fs.length() > 0) for (i in 0 until fs.length()) files.put(fs.optString(i) + ".pdf") else files.put("$n.pdf")
            val o = JSONObject().put("file", "$PLACE › $n.pdf").put("files", files).put("at", s.optLong("at", 0)).put("place", PLACE)
            synchronized(pdfInfo) { pdfInfo[n]?.let { i -> for (k in i.keys()) o.put(k, i.get(k)) } }
            out.put(n, o)
        }
        return out
    }

    private fun pdfAll() {
        val saved = Py.readJson(pdfF) ?: JSONObject()
        for (n in NAMES) {
            val f = path(n)
            if (!f.exists()) continue
            try {
                val md = readMd(n)
                val h = sha1(split(md).first.toByteArray(Charsets.UTF_8))
                val s = saved.optJSONObject(n)
                if (s != null && s.optString("hash") == h && s.optString("style") == STYLE) continue
                synchronized(pdfInfo) { pdfInfo[n] = JSONObject().put("state", "building") }
                val made = JSONArray()
                for ((base, page) in pages(n, md)) { savePdf(base, render(page)); made.put(base) }
                saved.put(n, JSONObject().put("hash", h).put("style", STYLE).put("at", Py.now()).put("files", made))
                Py.write(pdfF, saved.toString())
                synchronized(pdfInfo) { pdfInfo[n] = JSONObject().put("state", "ok") }
            } catch (e: Throwable) {
                synchronized(pdfInfo) { pdfInfo[n] = JSONObject().put("state", "error").put("err", Py.msg(e)) }
            }
        }
    }

    /** 종이 한 장(파일 하나)에 들어갈 것 */
    private class Page(val title: String, val pre: List<String>, val cases: List<Case>, val empty: String)

    private fun safe(t: String): String {
        val s = Regex("\\s+").replace(Regex("[\\\\/:*?\"<>|\\x00-\\x1f]").replace(t, " "), " ").trim().trim('.')
        return s.take(60).ifEmpty { "시간" }
    }

    private fun pages(name: String, md: String): List<Pair<String, Page>> {
        val doc = parse(split(md).first, true)
        val empty = if (doc.secs.isNotEmpty()) "나누기 전 묶음이 없어요. 시간별 종이('$name - 선택형 시간 전에 볼 것.pdf' 등)를 보세요."
            else "아직 고른 묶음이 없어요. 판례보기 [종이 묶음]에서 후보의 시간 단추를 누르면 그 시간 종이에 들어가요."
        val out = ArrayList<Pair<String, Page>>()
        out.add(Pair(name, Page(name, doc.pre, doc.cases, empty)))
        val seen = hashSetOf(name)
        for (s in doc.secs) {
            val base = "$name - ${safe(s.name)}"
            if (!seen.add(base)) continue
            out.add(Pair(base, Page("$name · ${s.name}", s.pre, s.cases, "아직 이 시간에 넣은 묶음이 없어요. 판례보기 [종이 묶음]에서 시간 단추를 누르면 여기에 들어가요.")))
        }
        return out
    }

    /** MD 한 줄의 글꼴 표시(pyw md_inline과 같아요): **굵게**, {밑줄}, ==칠함==, ~~지움~~, [[링크]], [글](주소) */
    private fun inline(s0: String): Spanned {
        var s = Py.htmlEscape(s0)
        s = Regex("\\*\\*(.+?)\\*\\*").replace(s, "<b>$1</b>")
        s = Regex("\\{([^{}]+)\\}").replace(s, "<u>$1</u>")
        s = Regex("==(.+?)==").replace(s, "<span style=\"background-color:#DDDDDD\">$1</span>")
        s = Regex("~~(.+?)~~").replace(s, "<s>$1</s>")
        s = Regex("\\[\\[(?:[^\\]|]*\\|)?([^\\]]+)\\]\\]").replace(s, "$1")
        s = Regex("\\[([^\\]]+)\\]\\((?:https?://|www\\.)[^)]*\\)").replace(s, "$1")
        s = s.replace("**", "")
        val sp = Html.fromHtml(s, Html.FROM_HTML_MODE_LEGACY)
        var e = sp.length
        while (e > 0 && sp[e - 1] == '\n') e--
        return SpannableStringBuilder(sp, 0, e)
    }

    // A4(포인트): 595×842, 여백 13mm(약 37pt)·아래 14mm(약 40pt)
    private const val PW = 595; private const val PH = 842
    private const val ML = 37f; private const val MT = 37f; private const val MB = 40f
    private val CW get() = (PW - 2 * ML).toInt()

    private fun paint(size: Float, bold: Boolean = false, gray: Boolean = false) = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = size
        color = if (gray) Color.rgb(0x44, 0x44, 0x44) else Color.rgb(0x11, 0x11, 0x11)
        typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
    }

    private fun lay(t: CharSequence, p: TextPaint, w: Int, mult: Float = 1.5f): StaticLayout =
        StaticLayout.Builder.obtain(t, 0, t.length, p, w).setAlignment(Layout.Alignment.ALIGN_NORMAL).setLineSpacing(0f, mult).setIncludePad(false).build()

    private fun render(pg: Page): ByteArray {
        val doc = PdfDocument()
        var page: PdfDocument.Page? = null
        var c: Canvas? = null
        var y = 0f
        var n = 0
        fun newPage() {
            page?.let { doc.finishPage(it) }
            n++
            page = doc.startPage(PdfDocument.PageInfo.Builder(PW, PH, n).create())
            c = page!!.canvas
            y = MT
        }
        fun room() = PH - MB - y
        fun draw(l: StaticLayout, x: Float = ML) { c!!.save(); c!!.translate(x, y); l.draw(c!!); c!!.restore(); y += l.height }
        fun line(w: Float, col: Int) { val p = Paint().apply { color = col; strokeWidth = w }; c!!.drawLine(ML, y, PW - ML, y, p) }
        /** 높이가 h인 것을 넣을 자리가 없으면 새 쪽(한 쪽보다 크면 그대로 이어서) */
        fun fit(h: Float) { if (h > room() && y > MT + 1) newPage() }
        newPage()
        draw(lay(pg.title, paint(13f, true), CW, 1.2f)); y += 14f
        val pre = pg.pre.map { it.trim() }.filter { it.isNotEmpty() && !Regex("\\s*(?:-\\s*){3,}\\s*").matches(it) }
        for (t in pre) { val l = lay(inline(t), paint(10.5f), CW, 1.45f); fit(l.height.toFloat()); draw(l); y += 4f }
        var any = pre.isNotEmpty()
        for (cs in pg.cases) {
            if (cs.blocks.isEmpty()) continue
            any = true
            // 머리글: 사건번호 크게, 법원·날짜·판결 종류는 옆에 작게
            val m = Regex("^(.*?)\\s+(\\d{4}\\.\\s*\\d{1,2}\\.\\s*\\d{1,2}\\.)\\s+선고\\s+(\\S+)\\s*(.*)$").find(cs.head)
            val hsb = SpannableStringBuilder()
            if (m != null) {
                hsb.append(m.groupValues[3]); hsb.setSpan(StyleSpan(Typeface.BOLD), 0, hsb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                val meta = listOf(m.groupValues[1], m.groupValues[2], m.groupValues[4]).filter { it.isNotEmpty() }.joinToString(" ")
                val st = hsb.length
                hsb.append("   ").append(meta)
                hsb.setSpan(android.text.style.RelativeSizeSpan(0.65f), st, hsb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                hsb.setSpan(android.text.style.ForegroundColorSpan(Color.rgb(0x44, 0x44, 0x44)), st, hsb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            } else hsb.append(inline(cs.head))
            val hl = lay(hsb, paint(13f), CW, 1.2f)
            val blocks = cs.blocks.map { b -> blockLayouts(b) }
            fit(hl.height + 8f + (blocks.firstOrNull()?.sumOf { it.height.toDouble() }?.toFloat() ?: 0f))
            draw(hl); y += 3f; line(1.4f, Color.rgb(0x11, 0x11, 0x11)); y += 7f
            for ((bi, ls) in blocks.withIndex()) {
                val h = ls.sumOf { it.height.toDouble() }.toFloat() + 2f * (ls.size - 1)
                fit(h + 12f)
                for ((li, l) in ls.withIndex()) {
                    if (l.height > room() && y > MT + 1) newPage()
                    draw(l); if (li < ls.size - 1) y += 2f
                }
                y += 6f
                if (bi < blocks.size - 1) { line(0.5f, Color.rgb(0xBB, 0xBB, 0xBB)); y += 6f }
            }
            y += 12f
        }
        if (!any) draw(lay(pg.empty, paint(10.5f), CW, 1.45f))
        page?.let { doc.finishPage(it) }
        val bo = java.io.ByteArrayOutputStream()
        doc.writeTo(bo)
        doc.close()
        return bo.toByteArray()
    }

    /** 묶음 하나의 줄들: 새 모양은 한 문단(법리 원문)과 '· 적용 ①' 작은 줄, 예전 모양은 줄마다 '이름표 글' */
    private fun blockLayouts(b: List<Pair<String, String>>): List<StaticLayout> {
        val flow = b.none { it.first.isNotEmpty() }
        return b.map { (k, t) ->
            if (flow) {
                if (Regex("^·\\s*적용").containsMatchIn(t)) lay(inline(t), paint(8.5f, gray = true), CW, 1.3f)
                else lay(inline(t), paint(10.5f), CW, 1.5f)
            } else {
                val sb = SpannableStringBuilder()
                if (k.isNotEmpty()) { sb.append("[$k] "); sb.setSpan(StyleSpan(Typeface.BOLD), 0, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }
                sb.append(inline(t))
                lay(sb, paint(10.5f), CW, 1.5f)
            }
        }
    }

    /** 다운로드 폴더 아래 PAPER_REL_DIR에 (base).pdf로 둬요. 이 앱이 만든 같은 이름 파일이 있으면 그 파일을 새 글로 바꿔요. */
    private fun savePdf(base: String, data: ByteArray) {
        val cr = Panrye.app.contentResolver
        val col = MediaStore.Downloads.EXTERNAL_CONTENT_URI
        val fname = "$base.pdf"
        var uri: Uri? = null
        cr.query(col, arrayOf(MediaStore.MediaColumns._ID), "${MediaStore.MediaColumns.RELATIVE_PATH}=? AND ${MediaStore.MediaColumns.DISPLAY_NAME}=?",
            arrayOf(REL, fname), null)?.use { cu -> if (cu.moveToFirst()) uri = android.content.ContentUris.withAppendedId(col, cu.getLong(0)) }
        val u = uri ?: cr.insert(col, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, fname)
            put(MediaStore.MediaColumns.MIME_TYPE, "application/pdf")
            put(MediaStore.MediaColumns.RELATIVE_PATH, REL)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }) ?: throw IllegalStateException("다운로드 폴더에 PDF를 만들지 못했어요.")
        (cr.openOutputStream(u, "wt") ?: throw IllegalStateException("PDF 파일을 열지 못했어요.")).use { it.write(data) }
        if (uri == null) cr.update(u, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
    }
}

/**
 * 종이 묶음 창·탭·오른쪽 판에서 하는 고침(판례보기 ppDo와 같은 규칙). 고침은 자리 번호가 아니라 '어느 판례의 어느 묶음(글)'으로 적어 두고,
 * 저장할 때 그때의 글에 해요. 그래서 그사이 다른 곳에서 글이 바뀌어도 같은 고침을 다시 할 수 있어요.
 */
object PPaperEdit {
    /** 시간 칸이 하나도 없을 때 처음 보여 주는 세 칸 */
    val SECS = listOf("선택형 시간 전에 볼 것", "사례형 시간 전에 볼 것", "기록형 시간 전에 볼 것")

    /** 과목 글 하나: 종이 쪽(나누기 전 + 시간 칸)과 후보 쪽 */
    class Book(val main: PPaper.Doc, val drop: PPaper.Doc)

    /**
     * 고침 하나. t: edit(줄 고치기) put(시간 종이에 넣기) unput(시간 종이에서 빼기) drop(모든 칸에서 빼서 후보로) back(후보 → 나누기 전)
     * dropcase(그 칸에서 판례 빼기) secname(시간 이름 바꾸기) secadd(시간 더하기) secdel(빈 시간 지우기) set(되돌리기) force(겹쳐도 이 글로)
     */
    data class Op(
        val t: String, val no: String = "", val blk: String = "", val li: Int = 0, val old: String = "", val v: String = "",
        val sec: String? = null, val name: String = "", val text: String = ""
    )

    fun nl(t: String): String = t.replace("\r\n", "\n").replace("\r", "\n")

    fun parse(md: String): Book { val (a, b) = PPaper.split(nl(md)); return Book(PPaper.parse(a, true), PPaper.parse(b, false)) }

    fun dump(d: Book): String = PPaper.join(PPaper.dump(d.main), PPaper.dump(d.drop))

    fun no(head: String): String = PPaper.headNo(head)

    fun md(b: List<Pair<String, String>>): String = PPaper.blkMd(b)

    /** 시간 칸 이름: # 줄바꿈 없이, 40자까지 */
    fun secName(n: String): String = n.replace(Regex("[#\\r\\n]+"), " ").replace(Regex("\\s+"), " ").trim().take(40)

    /** 시간 단추 글: '… 시간 전에 볼 것'을 떼고 8자까지 */
    fun secBtn(n: String): String {
        val t = n.replace(Regex("\\s*시간\\s*전에\\s*볼\\s*것\\s*$"), "").trim().ifEmpty { n }
        return if (t.length > 8) t.substring(0, 8) + "…" else t
    }

    private val GROUP = Regex("·\\s*적용\\s*([\\u2460-\\u2473])")

    /** 묶음 끝 '· 적용 ②'의 번호(없으면 0) */
    fun group(b: List<Pair<String, String>>): Int {
        val m = GROUP.find(b.joinToString(" ") { it.second }) ?: return 0
        return PPaper.CIRC.indexOf(m.groupValues[1]) + 1
    }

    fun ensureSecs(d: Book): Book {
        if (d.main.secs.isEmpty()) for (n in SECS) d.main.secs.add(PPaper.Sec(n))
        return d
    }

    /** 종이 쪽 칸들: '나누기 전'(main)과 시간 칸들. 칸은 (pre, cases)만 쓰므로 Sec 꼴로 맞춰요. */
    class Cont(val cases: MutableList<PPaper.Case>)

    fun conts(d: Book): List<Cont> = listOf(Cont(d.main.cases)) + d.main.secs.map { Cont(it.cases) }

    fun secOf(d: Book, name: String?): PPaper.Sec? = d.main.secs.firstOrNull { it.name == name }

    fun locate(cs: List<PPaper.Case>, no: String, blk: String): Pair<Int, Int>? {
        for ((ci, c) in cs.withIndex()) {
            if (no(c.head) != no) continue
            val bi = c.blocks.indexOfFirst { md(it) == blk }
            if (bi >= 0) return Pair(ci, bi)
        }
        return null
    }

    private fun inMain(d: Book, no: String, blk: String): Boolean = conts(d).any { locate(it.cases, no, blk) != null }

    private fun addTo(cs: MutableList<PPaper.Case>, head: String, b: List<Pair<String, String>>) {
        var t = cs.firstOrNull { no(it.head) == no(head) }
        if (t == null) { t = PPaper.Case(head); cs.add(t) }
        if (t.blocks.none { md(it) == md(b) }) t.blocks.add(b.toMutableList())
    }

    private fun take(cs: MutableList<PPaper.Case>, no: String, blk: String): Pair<String, MutableList<Pair<String, String>>>? {
        val at = locate(cs, no, blk) ?: return null
        val c = cs[at.first]
        val b = c.blocks.removeAt(at.second)
        if (c.blocks.isEmpty()) cs.removeAt(at.first)
        return Pair(c.head, b)
    }

    private fun move(from: MutableList<PPaper.Case>, to: MutableList<PPaper.Case>, ci: Int, bi: Int): Boolean {
        val c = from.getOrNull(ci) ?: return false
        if (bi !in c.blocks.indices) return false
        val bl = c.blocks.removeAt(bi)
        var t = to.firstOrNull { no(it.head) == no(c.head) }
        if (t == null) { t = PPaper.Case(c.head); to.add(t) }
        t.blocks.add(bl)
        if (c.blocks.isEmpty()) from.removeAt(ci)
        return true
    }

    /** 고침 하나를 글에 해요. 고칠 자리를 못 찾으면 false. */
    fun apply(d: Book, op: Op): Boolean {
        when (op.t) {
            "edit" -> {
                var hit = false
                for (ct in conts(d)) {
                    for (ci in ct.cases.indices.reversed()) {
                        val c = ct.cases[ci]
                        if (no(c.head) != op.no) continue
                        for (bi in c.blocks.indices.reversed()) {
                            val b = c.blocks[bi]
                            if (md(b) != op.blk) continue
                            val x = b.getOrNull(op.li) ?: continue
                            if (x.second != op.old) continue
                            hit = true
                            if (op.v.isNotEmpty()) b[op.li] = Pair(x.first, op.v)
                            else { b.removeAt(op.li); if (b.isEmpty()) c.blocks.removeAt(bi) }
                        }
                        if (c.blocks.isEmpty()) ct.cases.removeAt(ci)
                    }
                }
                return hit
            }
            "put" -> {
                ensureSecs(d)
                val x = secOf(d, op.sec) ?: return false
                if (locate(x.cases, op.no, op.blk) != null) return true
                var src: Pair<String, List<Pair<String, String>>>? = take(d.drop.cases, op.no, op.blk) ?: take(d.main.cases, op.no, op.blk)
                if (src == null) for (y in d.main.secs) {
                    val at = locate(y.cases, op.no, op.blk)
                    if (at != null) { src = Pair(y.cases[at.first].head, y.cases[at.first].blocks[at.second]); break }
                }
                if (src == null) return false
                addTo(x.cases, src.first, src.second)
                return true
            }
            "unput" -> {
                val x = secOf(d, op.sec) ?: return false
                val got = take(x.cases, op.no, op.blk) ?: return false
                if (!inMain(d, op.no, op.blk)) addTo(d.drop.cases, got.first, got.second)
                return true
            }
            "drop" -> {
                var got: Pair<String, MutableList<Pair<String, String>>>? = null
                for (ct in conts(d)) while (true) { val g = take(ct.cases, op.no, op.blk) ?: break; got = g }
                if (got == null) return false
                addTo(d.drop.cases, got.first, got.second)
                return true
            }
            "back" -> {
                val at = locate(d.drop.cases, op.no, op.blk) ?: return false
                return move(d.drop.cases, d.main.cases, at.first, at.second)
            }
            "dropcase" -> {
                val cs = if (op.sec != null) secOf(d, op.sec)?.cases ?: return false else d.main.cases
                val ci = cs.indexOfFirst { no(it.head) == op.no }
                if (ci < 0) return false
                val c = cs.removeAt(ci)
                for (b in c.blocks) if (!inMain(d, op.no, md(b))) addTo(d.drop.cases, c.head, b)
                return true
            }
            "secname" -> {
                ensureSecs(d)
                val i = d.main.secs.indexOfFirst { it.name == op.old }
                val nm = secName(op.name)
                if (i < 0 || nm.isEmpty() || secOf(d, nm) != null) return false
                val x = d.main.secs[i]
                d.main.secs[i] = PPaper.Sec(nm, x.pre, x.cases)
                return true
            }
            "secadd" -> {
                ensureSecs(d)
                val nm = secName(op.name)
                if (nm.isEmpty() || secOf(d, nm) != null) return false
                d.main.secs.add(PPaper.Sec(nm))
                return true
            }
            "secdel" -> {
                ensureSecs(d)
                val i = d.main.secs.indexOfFirst { it.name == op.name }
                if (i < 0) return false
                if (d.main.secs[i].cases.any { it.blocks.isNotEmpty() }) return false
                d.main.secs.removeAt(i)
                return true
            }
        }
        return false
    }
}
