package com.lovemyshelf.lawplayer

import android.content.Context
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.Calendar
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * 쪽 위의 판례 번호나 조문 하나. rect는 쪽 display pt.
 * 판례 번호: no는 판례보기에 넘길 번호(띄어쓰기 없이). 조문: no는 비고, law는 법 이름(짐작한 것일 수 있음), jo는 6자리(0250 00).
 */
class CaseMark(val no: String, val rect: RectF, val law: String = "", val jo: String = "") {
    val art get() = jo.isNotEmpty()
    /** 복사·탭 이름에 쓰는 글: 판례 번호, 또는 '형법 제250조' */
    val label get() = if (art) ArtNo.label(law, jo) else no
}

/**
 * 글에서 조문 찾기: '제250조', '제13조의2', '형법 제250조', '「형사소송법」 제312조 제4항'.
 * 법 이름이 바로 앞에 있으면 그것을 쓰고, 없으면('같은 법', '동법'이거나 이름 없이 '제3조') 같은 글에서 앞쪽의 가장 가까운 법 이름,
 * 앞에 없으면 뒤쪽의 가장 가까운 법 이름이에요. 그래도 없으면 law를 비워 두고, 부르는 쪽이 책 이름으로 짐작해요.
 */
object ArtNo {
    class Hit(val start: Int, val nameStart: Int, val end: Int, val law: String, val jo: String)

    private val ART = Regex("제[ \\t]?([1-9]\\d{0,3})[ \\t]?조(?:[ \\t]?의[ \\t]?([1-9]\\d?))?")
    /** 조문 바로 앞(띄어쓰기 한 칸까지)의 법 이름 */
    private val NAME = Regex("[「『]?([가-힣][가-힣·ㆍ]{0,40}?(?:법률|법|령|규칙))[」』]?[ \\t]?$")
    /** 법 이름처럼 끝나지만 법 이름이 아닌 말 */
    private val NOT_LAW = setOf("방법", "위법", "불법", "적법", "입법", "사법", "합법", "편법", "명령", "법령", "구법", "신법", "현행법", "특별법", "일반법", "기본법")
    /** 앞에 나온 그 법이라는 말 */
    private val SAME = setOf("동법", "같은법", "본법", "이법", "위법률", "같은법률", "동법률")

    /** 문맥 추론용 주요 법령 이름(긴 이름부터 매칭해 부분 오인식을 막아요) */
    private val KNOWN_LAWS = listOf(
        "특정경제범죄가중처벌등에관한법률", "특정범죄가중처벌등에관한법률",
        "성폭력범죄의처벌등에관한특례법", "채무자회생및파산에관한법률",
        "독점규제및공정거래에관한법률", "노동조합및노동관계조정법",
        "폭력행위등처벌에관한법률", "약관의규제에관한법률",
        "상가건물임대차보호법", "주택임대차보호법",
        "개인정보보호법", "부정경쟁방지법", "정보통신망법", "헌법재판소법",
        "부동산등기법", "형사소송법", "민사소송법", "민사집행법", "행정소송법",
        "행정절차법", "행정기본법", "행정심판법", "가사소송법", "국가배상법",
        "근로기준법", "국세기본법", "지방자치법", "도로교통법", "국가공무원법",
        "공직선거법", "법원조직법", "변호사법", "검찰청법", "저작권법", "국제사법",
        "특허법", "신탁법", "어음법", "수표법", "형법", "민법", "상법", "헌법"
    )
    private val KNOWN_LAW_RE = Regex(KNOWN_LAWS.joinToString("|"))

    /** 글 안에 명시적으로 등장한 주요 법령의 (글자 위치, 법 이름) 목록 */
    fun findLawMentions(text: String): List<Pair<Int, String>> {
        val t = CaseNo.norm(text)
        val out = ArrayList<Pair<Int, String>>()
        for (m in KNOWN_LAW_RE.findAll(t)) {
            val s = m.range.first
            val e = m.range.last + 1
            if (s > 0 && t[s - 1] in '가'..'힣') continue
            if (e < t.length && t[e] in "률령칙학관원서") continue
            out.add(Pair(s, m.value))
        }
        return out
    }

    /**
     * 법 이름이 생략된 조문("제250조")의 거리 감쇠 문맥 추론 점수.
     * - line0 위쪽(lineK <= line0)은 w_dir = 1.0, 아래쪽은 law_down_w
     * - 책 이름 기본 법령 bookLaw가 있으면 + law_book_w 가산
     */
    fun inferLaw(line0: Double, mentions: List<Pair<Double, String>>, bookLaw: String = ""): String {
        if (mentions.isEmpty()) return bookLaw
        val cfg = CalcCfg.current
        val scores = LinkedHashMap<String, Double>()
        for ((lineK, law) in mentions) {
            if (law.isEmpty()) continue
            val dy = abs(line0 - lineK)
            val wDir = if (lineK <= line0) 1.0 else cfg.lawDownW
            val contrib = cfg.evalLawCtxContrib(dy, wDir)
            scores[law] = (scores[law] ?: 0.0) + contrib
        }
        if (bookLaw.isNotEmpty()) {
            scores[bookLaw] = (scores[bookLaw] ?: 0.0) + cfg.lawBookW
        }
        var bestLaw = bookLaw
        var bestScore = -Double.MAX_VALUE
        for ((law, sc) in scores) {
            if (sc > bestScore) { bestScore = sc; bestLaw = law }
        }
        return bestLaw
    }

    fun label(law: String, jo: String): String {
        val n = jo.take(4).toIntOrNull() ?: 0
        val sub = jo.drop(4).toIntOrNull() ?: 0
        return (if (law.isNotEmpty()) "$law " else "") + "제${n}조" + (if (sub != 0) "의$sub" else "")
    }

    private fun nameBefore(t: String, s: Int): Pair<String, Int>? {
        var w0 = maxOf(0, s - 46)
        while (w0 > 0 && t[w0 - 1] in '가'..'힣') w0--   // 낱말 가운데서 자르지 않게(…소송법이 '송법'으로 잡히지 않게)
        val m = NAME.find(t.substring(w0, s)) ?: return null
        var name = m.groupValues[1]
        // '같은 법 제3조'처럼 띄어 쓴 말
        val before = t.substring(maxOf(0, w0 + m.range.first - 4), w0 + m.range.first).replace(" ", "").replace("\t", "")
        if (name == "법" || name == "법률") name = if (before.endsWith("같은") || before.endsWith("위") || before.endsWith("이") || before.endsWith("본")) "동법" else name
        if (name in NOT_LAW) return null
        return Pair(name, w0 + m.range.first)
    }

    fun find(text: String, bookLaw: String = ""): List<Hit> {
        val t = CaseNo.norm(text)
        val raw = ArrayList<Hit>()
        for (m in ART.findAll(t)) {
            val s = m.range.first
            val end = m.range.last + 1
            // 글자에 붙은 '제'(경제3조 …)는 빼요. 법 이름에 바로 붙은 것(형법제250조)은 받아요.
            if (s > 0) {
                val c = t[s - 1]
                if (c in '가'..'힣' && c !in "법률령칙") continue
                if (c.isDigit()) continue
            }
            val n = m.groupValues[1].toInt()
            val sub = m.groupValues[2].toIntOrNull() ?: 0
            val jo = String.format(java.util.Locale.US, "%04d%02d", n, sub)
            val nm = nameBefore(t, s)
            val law = when {
                nm == null -> ""
                nm.first in SAME || nm.first == "법" || nm.first == "법률" -> ""
                else -> nm.first
            }
            raw.add(Hit(s, if (law.isNotEmpty() && nm != null) nm.second else s, end, law, jo))
        }
        if (raw.none { it.law.isEmpty() }) return raw
        // 쪽 텍스트 전체의 명시적 법 이름 등장 줄 번호를 모아 거리 감쇠 점수로 추론해요
        val hasNl = t.indexOf('\n') >= 0
        val lineIdx = if (hasNl) {
            IntArray(t.length + 1).also { arr ->
                var ln = 0
                for (i in t.indices) {
                    arr[i] = ln
                    if (t[i] == '\n') ln++
                }
                arr[t.length] = ln
            }
        } else null
        fun lineOf(pos: Int): Double =
            if (lineIdx != null) lineIdx[pos.coerceIn(0, t.length)].toDouble() else pos / 40.0
        val seenPos = HashSet<Int>()
        val mentions = ArrayList<Pair<Double, String>>()
        for (h in raw) {
            if (h.law.isNotEmpty() && seenPos.add(h.nameStart)) {
                mentions.add(Pair(lineOf(h.nameStart), h.law))
            }
        }
        for ((pos, law) in findLawMentions(t)) {
            if (seenPos.add(pos)) mentions.add(Pair(lineOf(pos), law))
        }
        return raw.map { h ->
            if (h.law.isNotEmpty()) h
            else {
                val law = inferLaw(lineOf(h.start), mentions, bookLaw)
                Hit(h.start, h.start, h.end, law, h.jo)
            }
        }
    }

    /** 책(파일) 이름으로 짐작한 법 이름. 모르면 빈 글. 긴 이름부터 봐요(형사소송법 책이 형법으로 잡히지 않게). */
    private val BOOK = listOf(
        "형사소송법" to listOf("형사소송", "형소"),
        "민사소송법" to listOf("민사소송", "민소"),
        "민사집행법" to listOf("민사집행", "민집"),
        "행정소송법" to listOf("행정소송"),
        "가사소송법" to listOf("가사소송"),
        "헌법" to listOf("헌법"),
        "상법" to listOf("상법", "회사법", "어음수표", "어음·수표"),
        "형법" to listOf("형법", "형총", "형각"),
        "민법" to listOf("민법", "민총", "물권법", "채권총론", "채권각론", "친족상속")
    )

    fun guessBook(name: String): String {
        val n = name.replace(Regex("\\s"), "")
        for ((law, keys) in BOOK) if (keys.any { n.contains(it) }) return law
        return ""
    }
}

/**
 * 글에서 판례 번호 찾기. 판례보기 서버의 판례 미리 준비(prep_find)와 같은 틀을 쓰되,
 * 앱은 법제처에 확인하지 못하니 부호가 맞는 것만 받아요(깨진 번호는 고치거나 짐작하지 않아요).
 */
object CaseNo {
    class Hit(val start: Int, val end: Int, val no: String, val year: String, val serial: String)

    /**
     * 사건 부호: 대법원 재판예규 '사건별 부호문자의 부여에 관한 예규' 별표(판례보기 PAPER_SUBJECTS와 같음),
     * 헌법재판소 부호, 그리고 시험 자료에 자주 나오는 특허(허·후)와 옛 민사 상고 부호(다카).
     * 재심은 부호 앞에 '재'가 붙어요(재다, 재도 …).
     */
    private val CODES: Set<String> = setOf(
        // 형사
        "고합", "고단", "고정", "고약", "고약전", "노", "도", "로", "모", "오", "보", "코", "조", "토",
        "초적", "초보", "초재", "초사", "초기",
        "감고", "감노", "감도", "감로", "감모", "감오", "감토", "감초",
        "전고", "전노", "전도", "전오", "전초", "전로", "전모",
        "보고", "보노", "보도", "보오", "보초", "보로", "보모",
        "치고", "치노", "치도", "치오", "치초", "초치", "치로", "치모",
        "동고", "동노", "동도", "동오", "동초",
        // 민사·가사
        "가합", "가단", "가소", "나", "다", "라", "마", "그", "바", "머", "자", "차", "차전", "러",
        "카합", "카단", "카공", "카담", "카명", "카불", "카조", "카구", "카확", "카열", "카임", "카정", "카경", "카소", "카기",
        "타경", "타채", "타배", "타인", "타기", "비합", "비단",
        "드합", "드단", "르", "므", "브", "스", "으", "너", "츠", "즈합", "즈단", "즈기", "느합", "느단",
        "후개", "후감", "후기", "호명", "호기", "호협",
        // 행정·선거·특수
        "구합", "구단", "누", "두", "루", "무", "부", "사", "아",
        "수", "우", "수흐", "주", "추", "쿠",
        // 헌법재판소
        "헌가", "헌나", "헌다", "헌라", "헌마", "헌바", "헌사", "헌아",
        // 특허, 옛 민사 상고
        "허", "후", "다카"
    )

    private val TOKEN = Regex("(?<![\\d.,])((?:19|20)\\d{2}|[5-9]\\d)([ \\t]?)([가-힣]{1,3})([ \\t]?)([1-9]\\d{0,5})(?!\\d)")
    private val CTX = Regex("판결|선고|대판|대법|판례|결정|헌재|전합|합의체|참조")
    private val DATE = Regex("((?:19|20)\\d{2}|\\d{2})[ \\t]*[.,][ \\t]*(\\d{1,2})[ \\t]*[.,][ \\t]*(\\d{1,2})")
    /** 번호 바로 뒤에 오면 사건번호가 아닌 글자(2020도12번, 1999다3조 …) */
    private const val AFTER_STOP = "조항호년월일회번개명원쪽세분점면권장편절관층줄"

    /** 전각 숫자·문장부호를 반각으로(글자 수는 그대로라 자리를 그대로 써요) */
    fun norm(s: String): String {
        val b = StringBuilder(s.length)
        for (c in s) b.append(
            when (c) {
                in '！'..'～' -> (c.code - 0xFEE0).toChar()
                '　' -> ' '
                else -> c
            }
        )
        return b.toString()
    }

    fun valid(code: String) = code in CODES || (code.length >= 2 && code[0] == '재' && code.substring(1) in CODES)

    fun find(text: String): List<Hit> {
        val t = norm(text)
        val out = ArrayList<Hit>()
        val thisYear = Calendar.getInstance().get(Calendar.YEAR)
        for (m in TOKEN.findAll(t)) {
            val year = m.groupValues[1]
            val code = m.groupValues[3]
            val serial = m.groupValues[5]
            if (year.length == 4 && year.toInt() !in 1950..thisYear + 1) continue
            if (!valid(code)) continue
            val end = m.range.last + 1
            if (end < t.length && t[end] in AFTER_STOP) continue
            val spaced = m.groupValues[2].isNotEmpty() || m.groupValues[4].isNotEmpty()
            if (spaced && !context(t, m.range.first, end)) continue
            out.add(Hit(m.range.first, end, year + code + serial, year, serial))
        }
        return out
    }

    /** 바로 곁에 '선고·판결·대판…'이나 선고일, 여는 괄호가 있는지(띄어 쓴 번호만 봐요) */
    private fun context(t: String, s: Int, e: Int): Boolean {
        if (s > 0 && t[s - 1] in "([【「<") return true
        val near = t.substring(max(0, s - 12), s) + " " + t.substring(e, min(t.length, e + 8))
        if (CTX.containsMatchIn(near)) return true
        val before = t.substring(max(0, s - 30), s)
        return DATE.findAll(before).any { s - (max(0, s - 30) + it.range.last + 1) <= 25 }
    }
}

/**
 * 탭 하나(문서 하나)의 판례 번호 자리.
 * - 글자 층: 문서 스레드에서 쪽마다 한 번 찾아요(보는 쪽만, 손을 뗐을 때).
 * - AI: AI 형광펜이 쪽을 읽을 때 판례 번호가 든 줄도 같이 받아 와요. 기기에 적어 두고 다시 묻지 않아요.
 * 둘이 다르면 그 번호는 표시하지 않아요(틀린 판례를 열지 않게).
 * 화면에만 그려요. PDF에는 넣지 않아요.
 */
class CaseFinder(ctx: Context, private val session: DocSession, private val onChange: () -> Unit) {

    private val ui = Handler(Looper.getMainLooper())
    private val file: File
    private val ai = HashMap<Int, List<AiCase>>()
    private val text = HashMap<Int, List<CaseMark>>()   // 글자 층(문서 스레드에서 만든 것)
    private val merged = HashMap<Int, List<CaseMark>>()
    private val pending = HashSet<Int>()
    private val saver = Executors.newSingleThreadExecutor { r -> Thread(r, "cases") }
    @Volatile private var closed = false
    @Volatile private var builtLawCtxGen = CalcCfg.lawCtxGen

    private fun checkLawCtxGen() {
        val g = CalcCfg.lawCtxGen
        if (g != builtLawCtxGen) {
            builtLawCtxGen = g
            synchronized(text) { text.clear() }
            merged.clear()
            pending.clear()
        }
    }

    /** AI가 읽은 판례 번호(rough: 글자 자리를 어림으로만 맞춘 것). 조문이면 no는 비고 law·jo가 있어요(law는 빌 수 있음). */
    class AiCase(val no: String, val year: String, val serial: String, val rect: RectF, val rough: Boolean, val law: String = "", val jo: String = "")

    /** 책 이름으로 짐작한 법 이름(법 이름 없는 조문에 써요) */
    private val book: String get() = try { ArtNo.guessBook(session.name) } catch (e: Throwable) { "" }

    init {
        val dir = File(ctx.filesDir, "cases")
        file = File(dir, sha1(session.uri.toString()) + ".json")
        try {
            if (file.exists()) {
                val o = JSONObject(file.readText())
                val pages = o.optJSONObject("pages")
                if (pages != null) for (k in pages.keys()) {
                    val p = k.toIntOrNull() ?: continue
                    val arr = pages.optJSONArray(k) ?: continue
                    val list = ArrayList<AiCase>()
                    for (i in 0 until arr.length()) {
                        val a = arr.optJSONArray(i) ?: continue
                        list.add(AiCase(a.optString(0), a.optString(1), a.optString(2),
                            RectF(a.optDouble(3).toFloat(), a.optDouble(4).toFloat(), a.optDouble(5).toFloat(), a.optDouble(6).toFloat()),
                            a.optBoolean(7), a.optString(8, ""), a.optString(9, "")))
                    }
                    ai[p] = list
                }
            }
        } catch (e: Throwable) { }
    }

    /** AI가 이 쪽의 판례 번호를 읽었는지(새 방식 서버의 답) */
    fun aiRead(p: Int) = ai.containsKey(p)

    /** 화면 스레드: 쪽 p의 판례 번호(아직 모르면 null, 그때는 찾기를 맡겨요) */
    fun marks(p: Int): List<CaseMark>? {
        checkLawCtxGen()
        merged[p]?.let { return it }
        return null
    }

    /** 화면 스레드: 손을 뗐을 때 보이는 쪽만 찾아요 */
    fun want(p: Int) {
        checkLawCtxGen()
        if (closed || p !in session.pages.indices || merged.containsKey(p) || !pending.add(p)) return
        val snap = ai[p]
        session.onDoc({ st -> compute(st, p, snap) }) { r ->
            pending.remove(p)
            if (r == null) return@onDoc
            if (ai[p] !== snap) { want(p); return@onDoc }   // 그사이 AI 답이 왔으면 다시
            merged[p] = r
            onChange()
        }
    }

    /** 화면 스레드: AI가 읽은 판례 번호(빈 목록이면 '읽었는데 없음') */
    fun setAi(p: Int, list: List<AiCase>) {
        if (closed) return
        ai[p] = list
        merged.remove(p)
        pending.remove(p)
        save()
        onChange()
    }

    fun close() {
        closed = true
        saver.shutdown()
    }

    private fun save() {
        val o = JSONObject()
        val pages = JSONObject()
        for ((p, list) in ai) {
            val arr = JSONArray()
            for (c in list) arr.put(JSONArray().put(c.no).put(c.year).put(c.serial)
                .put(c.rect.left.toDouble()).put(c.rect.top.toDouble()).put(c.rect.right.toDouble()).put(c.rect.bottom.toDouble())
                .put(c.rough).put(c.law).put(c.jo))
            pages.put(p.toString(), arr)
        }
        o.put("v", 1).put("pages", pages)
        val s = o.toString()
        try {
            saver.execute {
                try {
                    file.parentFile?.mkdirs()
                    val tmp = File(file.path + ".tmp")
                    tmp.writeText(s)
                    tmp.renameTo(file)
                } catch (e: Throwable) { }
            }
        } catch (e: Throwable) { }
    }

    // ───────────────────────── 문서 스레드 ─────────────────────────

    private fun compute(st: PdfStore, p: Int, aiList: List<AiCase>?): List<CaseMark> {
        val layer = st.textLayer(p)
        val tx = text[p] ?: fromText(layer).also { synchronized(text) { text[p] = it } }
        return merge(layer, tx, aiList ?: emptyList())
    }

    /** 글자 i..j의 자리(한 줄에 있지 않으면 null) */
    private fun spanRect(b: FloatArray, start: Int, end: Int): RectF? {
        var l = Float.MAX_VALUE; var t = Float.MAX_VALUE; var r = -Float.MAX_VALUE; var bt = -Float.MAX_VALUE
        for (i in start until end) {
            val x0 = b[i * 4]
            if (x0.isNaN()) continue
            l = min(l, x0); t = min(t, b[i * 4 + 1]); r = max(r, b[i * 4 + 2]); bt = max(bt, b[i * 4 + 3])
        }
        if (r <= l || bt <= t) return null
        // 한 줄에 있지 않으면(줄 끝에서 나뉜 번호) 자리가 넓어져요: 그런 것은 빼요
        if (bt - t > (r - l) && end - start > 4) return null
        return RectF(l, t, r, bt)
    }

    /** 글자 층에서 찾은 판례 번호와 조문(글자마다 자리를 모아 번호 자리로) */
    private fun fromText(layer: PdfStore.TextLayer): List<CaseMark> {
        if (layer.text.isEmpty()) return emptyList()
        val out = ArrayList<CaseMark>()
        val b = layer.boxes
        for (h in CaseNo.find(layer.text)) {
            val r = spanRect(b, h.start, h.end) ?: continue
            out.add(CaseMark(h.no, r))
        }
        // 조문: 법 이름이 앞에 붙어 있으면 이름까지 긋고, 생략된 조문은 거리 감쇠 문맥 추론 점수로 법령 결정
        val bk = book
        for (h in ArtNo.find(layer.text, bk)) {
            val law = h.law.ifEmpty { bk }
            if (law.isEmpty()) continue
            val r = spanRect(b, h.nameStart, h.end) ?: spanRect(b, h.start, h.end) ?: continue
            if (out.any { !it.art && RectF.intersects(it.rect, r) }) continue
            out.add(CaseMark("", r, law, h.jo))
        }
        return out
    }

    private fun overlaps(a: RectF, b: RectF): Boolean {
        val h = min(a.height(), b.height())
        val ov = min(a.bottom, b.bottom) - max(a.top, b.top)
        return ov >= h * 0.3f && a.left < b.right && b.left < a.right
    }

    /**
     * 글자 층과 AI를 맞춰 봐요.
     * - 같은 자리 같은 번호: 글자 층 자리로(더 정확)
     * - 같은 자리 다른 번호: 둘 다 빼요
     * - 글자 층만: 그대로
     * - AI만: 그 자리 글자 층 글에 같은 연도·끝 번호가 있으면 그 글자 자리로, 글자 층 글이 있는데 숫자가 다르면 빼요,
     * 글자 층이 없는 곳(스캔)은 AI 자리로(어림으로만 맞춘 것은 빼요)
     */
    private fun merge(layer: PdfStore.TextLayer, tx: List<CaseMark>, aiList: List<AiCase>): List<CaseMark> {
        if (aiList.isEmpty()) return tx
        val dropT = BooleanArray(tx.size)
        val out = ArrayList<CaseMark>()
        val bk = book
        for (a in aiList) {
            if (a.jo.isNotEmpty()) {
                // 조문: 글자 층이 없는 곳(스캔한 쪽)만 AI가 읽은 자리로. 글자 층이 있는 곳은 글자 층에서 찾은 것을 써요.
                if (a.rough || textNear(layer, a.rect) != null) continue
                val law = a.law.ifEmpty { bk }
                if (law.isNotEmpty()) out.add(CaseMark("", RectF(a.rect), law, a.jo))
                continue
            }
            var same = -1; var conflict = false
            for ((i, t) in tx.withIndex()) {
                if (t.art || !overlaps(a.rect, t.rect)) continue
                if (t.no == a.no) same = i else { conflict = true; dropT[i] = true }
            }
            if (same >= 0 && !conflict) continue          // 글자 층 것을 그대로 써요
            if (same >= 0) { dropT[same] = true; continue }
            if (conflict) continue
            val near = textNear(layer, a.rect)
            if (near == null) {
                if (!a.rough) out.add(CaseMark(a.no, RectF(a.rect)))
                continue
            }
            val r = digitsRect(near, a.year, a.serial)
            if (r != null) out.add(CaseMark(a.no, r))
        }
        for ((i, t) in tx.withIndex()) if (!dropT[i]) out.add(t)
        return out
    }

    private class Near(val text: String, val boxes: List<RectF>)

    /** AI 번호 자리 곁의 글자 층 글(띄어쓰기 뺌). 글자 층에 그곳 글이 없으면 null */
    private fun textNear(layer: PdfStore.TextLayer, r: RectF): Near? {
        val b = layer.boxes
        if (b.isEmpty()) return null
        val h = r.height()
        val sb = StringBuilder(); val boxes = ArrayList<RectF>()
        val n = layer.text.length
        for (i in 0 until n) {
            val l = b[i * 4]
            if (l.isNaN()) continue
            val cx = (l + b[i * 4 + 2]) / 2f; val cy = (b[i * 4 + 1] + b[i * 4 + 3]) / 2f
            if (cx < r.left - h || cx > r.right + h || cy < r.top - h * 0.3f || cy > r.bottom + h * 0.3f) continue
            val c = layer.text[i]
            if (c.isWhitespace()) continue
            sb.append(CaseNo.norm(c.toString()))
            boxes.add(RectF(l, b[i * 4 + 1], b[i * 4 + 2], b[i * 4 + 3]))
        }
        return if (sb.isEmpty()) null else Near(sb.toString(), boxes)
    }

    /** 글자 층 글에서 연도부터 끝 번호까지 자리(숫자가 맞을 때만) */
    private fun digitsRect(near: Near, year: String, serial: String): RectF? {
        val t = near.text
        var ys = t.indexOf(year)
        while (ys >= 0) {
            val ye = ys + year.length
            val prevOk = ys == 0 || !t[ys - 1].isDigit()
            val ss = t.indexOf(serial, ye)
            if (prevOk && ss >= 0 && ss - ye in 0..4) {
                val se = ss + serial.length
                if (se == t.length || !t[se].isDigit()) {
                    val out = RectF(near.boxes[ys])
                    for (i in ys + 1 until se) out.union(near.boxes[i])
                    return out
                }
            }
            ys = t.indexOf(year, ys + 1)
        }
        return null
    }

    companion object {
        fun sha1(s: String): String {
            val d = MessageDigest.getInstance("SHA-1").digest(s.toByteArray(Charsets.UTF_8))
            return d.joinToString("") { "%02x".format(it) }
        }

        /**
         * AI가 돌려준 줄 글에서 판례 번호를 찾아 그 줄 그림의 글자 자리에 맞춰요(일하는 스레드).
         * 글자 '?'(AI가 또렷하지 않다고 한 글자)가 섞인 번호는 틀에 맞지 않아 빠져요.
         */
        fun fromAi(lines: List<TextLine>, arr: JSONArray, bookLaw: String = ""): List<AiCase> {
            val out = ArrayList<AiCase>()
            // 조문: 줄 목록 전체에서 명시적 법령을 모아 거리 감쇠 점수로 생략 법령 추론
            val arts = ArrayList<Pair<Int, AiCase>>()
            val mentions = ArrayList<Pair<Double, String>>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val ln = lines.getOrNull(o.optInt("n", -1) - 1) ?: continue
                val ch = o.optJSONArray("chunks") ?: continue
                val sb = StringBuilder()
                for (j in 0 until ch.length()) sb.append(ch.optJSONObject(j)?.optString("text") ?: "")
                val text = sb.toString()
                for ((_, mLaw) in ArtNo.findLawMentions(text)) {
                    mentions.add(Pair(i.toDouble(), mLaw))
                }
                val hits = CaseNo.find(text)
                val ahits = ArtNo.find(text)
                if (hits.isEmpty() && ahits.isEmpty()) continue
                val ok = BooleanArray(1)
                val spans = TextFinder.charSpans(ln, text, ok) ?: continue
                fun rectOf(s: Int, e: Int): Pair<RectF, Boolean> {
                    val l = TextFinder.snapLeft(ln, spans[s][0])
                    val r = TextFinder.snapRight(ln, spans[e - 1][1])
                    val rough = !ok[0] || r <= l
                    return Pair(if (r > l) RectF(l, ln.top, r, ln.bottom) else RectF(spans[s][0], ln.top, spans[e - 1][1], ln.bottom), rough)
                }
                for (h in hits) {
                    val (rect, rough) = rectOf(h.start, h.end)
                    out.add(AiCase(h.no, h.year, h.serial, rect, rough))
                }
                for (h in ahits) {
                    if (h.end > spans.size) continue
                    val (rect, rough) = rectOf(h.nameStart, h.end)
                    if (h.law.isNotEmpty()) mentions.add(Pair(i.toDouble(), h.law))
                    arts.add(Pair(i, AiCase("", "", "", rect, rough, h.law, h.jo)))
                }
            }
            for ((i, a) in arts) {
                val law = a.law.ifEmpty { ArtNo.inferLaw(i.toDouble(), mentions, bookLaw) }
                out.add(if (law == a.law) a else AiCase("", "", "", a.rect, a.rough, law, a.jo))
            }
            return out
        }
    }
}
