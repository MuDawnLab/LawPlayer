package com.lovemyshelf.lawplayer

import android.util.Base64
import android.util.Xml
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.util.Locale
import java.util.zip.ZipInputStream
import kotlin.math.ln
import kotlin.math.max

/**
 * '+ 내 버튼 만들기' 참고 파일 저장 · 자동 텍스트 변환 · AI 프롬프트 발췌.
 * 저장 위치: files/panrye/myref/<btnId>/<fileId>.json
 */
object MyRef {
    private val BTN_ID = Regex("^[0-9a-z]{1,16}$")
    private val FILE_ID = Regex("^[0-9a-zA-Z_-]{1,48}$")
    private val HWPX_SEC = Regex("^contents/section(\\d+)\\.xml$", RegexOption.IGNORE_CASE)
    private val STATUTE_LAW_RE = Regex("(?:([가-힣A-Za-z0-9·]{2,20}(?:법|령|규칙|헌법|조례))\\s*)?(제\\d+조(?:의\\d+)?)")
    private val WORD_RE = Regex("[가-힣A-Za-z0-9]{2,}")
    private val STOP_WORDS = setOf(
        "판결", "판례", "사건", "대법원", "원심", "피고인", "원고", "피고", "선고", "참조", "조문",
        "판시사항", "판결요지", "판결이유", "이유", "오늘", "없음", "경우", "대한", "관한", "있는",
        "없는", "하는", "되는", "하여", "하고", "에서", "으로", "에게", "이다", "한다", "있다",
        "없다", "것이다", "따라", "따른", "위하여", "인하여", "비추어", "아니라", "또는", "그리고"
    )
    private const val MAX_FILE_BYTES = 25 * 1024 * 1024
    private const val MAX_REF_CHARS = 12_000

    private fun btnDir(btnId: String): File {
        if (!BTN_ID.matches(btnId)) throw IllegalArgumentException("버튼 번호 모양이 맞지 않아요.")
        return File(Panrye.myrefDir, btnId)
    }

    private fun readMetaList(btnId: String): JSONArray {
        val d = btnDir(btnId)
        val arr = JSONArray()
        if (!d.isDirectory) return arr
        val items = (d.listFiles() ?: emptyArray())
            .filter { it.isFile && it.name.endsWith(".json") }
            .mapNotNull { f -> Py.readJson(f) }
            .sortedBy { it.optLong("at", 0L) }
        for (o in items) {
            arr.put(
                JSONObject()
                    .put("id", o.optString("id"))
                    .put("name", o.optString("name"))
                    .put("chars", o.optInt("chars", o.optString("text").length))
                    .put("at", o.optLong("at", 0L))
            )
        }
        return arr
    }

    fun list(btnId: String): JSONObject = JSONObject().put("files", readMetaList(btnId))

    fun add(b: JSONObject): JSONObject {
        val btnId = Py.str(b, "btn").trim()
        val name = Py.str(b, "name").trim().ifEmpty { "참고파일.txt" }
        val directText = b.opt("text") as? String
        val text = if (directText != null) {
            cleanText(directText)
        } else {
            val b64 = Py.str(b, "data").trim()
            if (b64.isEmpty()) throw IllegalArgumentException("올릴 파일 내용이 비어 있어요.")
            val raw = try {
                Base64.decode(b64, Base64.DEFAULT)
            } catch (e: Exception) {
                throw IllegalArgumentException("파일을 읽지 못했어요.")
            }
            if (raw.size > MAX_FILE_BYTES) throw IllegalArgumentException("파일이 너무 커요(25MB 이하만 넣을 수 있어요).")
            extractText(name, raw)
        }
        return saveText(btnId, name, text)
    }

    fun addBytes(btnId: String, name: String, raw: ByteArray): JSONObject {
        if (raw.size > MAX_FILE_BYTES) throw IllegalArgumentException("파일이 너무 커요(25MB 이하만 넣을 수 있어요).")
        val text = extractText(name, raw)
        return saveText(btnId, name, text)
    }

    private fun saveText(btnId: String, name: String, text: String): JSONObject {
        val clean = cleanText(text)
        if (clean.replace(Py.WS, "").isEmpty()) {
            throw IllegalArgumentException("파일에서 읽을 수 있는 글자를 찾지 못했어요.")
        }
        val d = btnDir(btnId)
        d.mkdirs()
        val nowMs = System.currentTimeMillis()
        val fid = "r${nowMs}_${(Math.random() * 10000).toInt()}"
        val obj = JSONObject()
            .put("id", fid)
            .put("name", name)
            .put("chars", clean.length)
            .put("at", nowMs / 1000L)
            .put("text", clean)
        Py.write(File(d, "$fid.json"), obj.toString())
        val meta = JSONObject()
            .put("id", fid)
            .put("name", name)
            .put("chars", clean.length)
            .put("at", nowMs / 1000L)
        return JSONObject().put("ok", true).put("file", meta).put("files", readMetaList(btnId))
    }

    fun del(b: JSONObject): JSONObject {
        val btnId = Py.str(b, "btn").trim()
        val d = btnDir(btnId)
        val all = b.optBoolean("all", false)
        val fid = Py.str(b, "id").trim()
        if (all || fid.isEmpty()) {
            if (d.exists()) d.deleteRecursively()
            return JSONObject().put("ok", true).put("files", JSONArray())
        }
        if (!FILE_ID.matches(fid)) throw IllegalArgumentException("파일 번호 모양이 맞지 않아요.")
        val f = File(d, "$fid.json")
        if (f.exists()) f.delete()
        if (d.isDirectory && (d.listFiles()?.isEmpty() == true)) d.delete()
        return JSONObject().put("ok", true).put("files", readMetaList(btnId))
    }

    fun extractText(name: String, raw: ByteArray): String {
        val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return when (ext) {
            "txt", "md" -> decodePlain(raw)
            "pdf" -> extractPdf(raw)
            "docx" -> extractDocx(raw)
            "hwpx" -> extractHwpx(raw)
            "hwp" -> throw IllegalArgumentException("옛 .hwp 파일은 한글에서 .hwpx나 .pdf로 저장해 넣어 주세요.")
            else -> throw IllegalArgumentException("지원하지 않는 파일 형식이에요. .txt · .md · .pdf · .docx · .hwpx 파일을 넣어 주세요.")
        }
    }

    private fun decodePlain(raw: ByteArray): String {
        // UTF-8 BOM 제거 후 엄격 UTF-8 디코딩, 실패 시 MS949(EUC-KR 확장)로 폴백
        val start = if (raw.size >= 3 && raw[0] == 0xEF.toByte() && raw[1] == 0xBB.toByte() && raw[2] == 0xBF.toByte()) 3 else 0
        return try {
            val dec = Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
            dec.decode(ByteBuffer.wrap(raw, start, raw.size - start)).toString()
        } catch (e: CharacterCodingException) {
            try {
                String(raw, Charset.forName("MS949"))
            } catch (e2: Exception) {
                String(raw, Charset.forName("EUC-KR"))
            }
        }
    }

    private fun extractPdf(raw: ByteArray): String {
        val text = try {
            PDDocument.load(ByteArrayInputStream(raw)).use { doc ->
                val st = PDFTextStripper()
                st.sortByPosition = true
                st.getText(doc) ?: ""
            }
        } catch (e: Throwable) {
            throw IllegalArgumentException("PDF에서 글자를 읽지 못했어요(${Py.msg(e)}).")
        }
        val cleaned = cleanText(text)
        if (cleaned.replace(Py.WS, "").length < 20) {
            throw IllegalArgumentException("글자 층이 없는 스캔 PDF는 변환할 수 없어요. 글자가 선택되는 PDF나 .txt · .md · .docx · .hwpx 파일을 넣어 주세요.")
        }
        return cleaned
    }

    private fun extractDocx(raw: ByteArray): String {
        var docXml: ByteArray? = null
        try {
            ZipInputStream(ByteArrayInputStream(raw)).use { z ->
                while (true) {
                    val e = z.nextEntry ?: break
                    if (e.name.equals("word/document.xml", ignoreCase = true)) {
                        docXml = readAll(z, MAX_FILE_BYTES.toLong())
                        break
                    }
                }
            }
        } catch (e: Exception) {
            throw IllegalArgumentException(".docx 파일을 풀지 못했어요. 파일이 손상됐거나 암호가 걸려 있을 수 있어요.")
        }
        val xml = docXml ?: throw IllegalArgumentException(".docx 파일에서 본문(word/document.xml)을 찾지 못했어요.")
        return parseXmlParagraphs(xml)
    }

    private fun extractHwpx(raw: ByteArray): String {
        val sections = mutableListOf<Pair<Int, ByteArray>>()
        try {
            ZipInputStream(ByteArrayInputStream(raw)).use { z ->
                while (true) {
                    val e = z.nextEntry ?: break
                    val m = HWPX_SEC.matchEntire(e.name)
                    if (m != null) {
                        val idx = m.groupValues[1].toIntOrNull() ?: 0
                        sections.add(idx to readAll(z, MAX_FILE_BYTES.toLong()))
                    }
                }
            }
        } catch (e: Exception) {
            throw IllegalArgumentException(".hwpx 파일을 풀지 못했어요. 암호가 걸려 있거나 손상된 파일일 수 있어요.")
        }
        if (sections.isEmpty()) {
            throw IllegalArgumentException(".hwpx 파일에서 본문(Contents/section*.xml)을 찾지 못했어요.")
        }
        sections.sortBy { it.first }
        val sb = StringBuilder()
        for ((_, bytes) in sections) {
            val t = parseXmlParagraphs(bytes)
            if (t.isNotEmpty()) {
                if (sb.isNotEmpty()) sb.append("\n\n")
                sb.append(t)
            }
        }
        return cleanText(sb.toString())
    }

    private fun parseXmlParagraphs(xmlBytes: ByteArray): String {
        val p = Xml.newPullParser()
        p.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
        p.setInput(ByteArrayInputStream(xmlBytes), "UTF-8")
        val sb = StringBuilder()
        var inText = false
        var ev = p.eventType
        while (ev != XmlPullParser.END_DOCUMENT) {
            when (ev) {
                XmlPullParser.START_TAG -> {
                    when (p.name) {
                        "t" -> inText = true
                        "tab" -> sb.append('\t')
                        "br", "cr", "lineBreak" -> sb.append('\n')
                    }
                }
                XmlPullParser.TEXT -> {
                    if (inText) sb.append(p.text ?: "")
                }
                XmlPullParser.END_TAG -> {
                    when (p.name) {
                        "t" -> inText = false
                        "p" -> sb.append('\n')
                    }
                }
            }
            ev = p.next()
        }
        return cleanText(sb.toString())
    }

    private fun cleanText(s: String): String =
        s.replace("\r\n", "\n").replace('\r', '\n').replace(Regex("\n{3,}"), "\n\n").trim()

    /**
     * AI 호출 시 내 버튼의 참고 자료 블록을 만들어요.
     * - 합계 12,000자 이내면 통째로 전달.
     * - 12,000자를 넘으면 현재 판례 사건번호·조문·주요 키워드와 겹치는 문단을 점수순으로 발췌(최대 ~12,000자).
     */
    fun buildPromptRef(btnId: String, prompt: String): String {
        if (!BTN_ID.matches(btnId)) return ""
        val d = btnDir(btnId)
        if (!d.isDirectory) return ""
        val docs = (d.listFiles() ?: emptyArray())
            .filter { it.isFile && it.name.endsWith(".json") }
            .mapNotNull { Py.readJson(it) }
            .sortedBy { it.optLong("at", 0L) }
            .mapNotNull { o ->
                val name = o.optString("name").ifEmpty { "참고자료" }
                val text = o.optString("text").trim()
                if (text.isEmpty()) null else name to text
            }
        if (docs.isEmpty()) return ""
        val total = docs.sumOf { it.second.length }
        if (total <= MAX_REF_CHARS) {
            val sb = StringBuilder("[참고 자료]\n")
            for ((name, text) in docs) {
                sb.append("### ").append(name).append('\n').append(text).append("\n\n")
            }
            return sb.toString().trim()
        }
        // 12,000자 초과 시 BM25(k1=1.2, b=0.75) + 사건번호(+8.0) + 법명·조문(+4.0/0.35) + MMR(lambda=0.75, 3-gram Jaccard)
        val head = prompt.take(2500)
        val cases = Py.CASE_NUM.findAll(prompt).map { it.value }.toSet()
        val statutes = LinkedHashSet<Pair<String, String>>()
        for (m in STATUTE_LAW_RE.findAll(head)) {
            val law = m.groupValues[1].trim()
            val jo = m.groupValues[2].trim()
            if (jo.isNotEmpty()) statutes.add(law to jo)
        }
        val qTerms = LinkedHashSet<String>()
        for (m in WORD_RE.findAll(head)) {
            val w = m.value
            if (w.length >= 2 && w !in STOP_WORDS && !w.all { it.isDigit() }) {
                qTerms.add(w)
                if (qTerms.size >= 60) break
            }
        }
        class Para(
            val docIdx: Int, val paraIdx: Int, val docName: String, val text: String,
            val tf: HashMap<String, Int>, val dl: Int, var score: Double = 0.0
        )
        val paras = ArrayList<Para>()
        docs.forEachIndexed { di, (name, text) ->
            val rawParts = text.split(Regex("\n\\s*\n")).map { it.trim() }.filter { it.isNotEmpty() }
            val chunks = ArrayList<String>()
            for (rp in rawParts) {
                if (rp.length <= 1200) {
                    chunks.add(rp)
                } else {
                    var pos = 0
                    while (pos < rp.length) {
                        val end = minOf(rp.length, pos + 900)
                        val c = rp.substring(pos, end).trim()
                        if (c.isNotEmpty()) chunks.add(c)
                        pos = end
                    }
                }
            }
            chunks.forEachIndexed { pi, ch ->
                val tf = HashMap<String, Int>()
                var dl = 0
                for (m in WORD_RE.findAll(ch)) {
                    val w = m.value
                    if (w.length >= 2 && !w.all { it.isDigit() }) {
                        tf[w] = (tf[w] ?: 0) + 1
                        dl++
                    }
                }
                paras.add(Para(di, pi, name, ch, tf, max(1, dl)))
            }
        }
        if (paras.isEmpty()) return ""
        val nDocs = paras.size
        val avgdl = max(1.0, paras.sumOf { it.dl }.toDouble() / nDocs)
        val cfg = CalcCfg.current
        val k1 = cfg.bm25K1
        val bBm25 = cfg.bm25B
        val idf = HashMap<String, Double>()
        for (t in qTerms) {
            var df = 0
            for (p in paras) if (p.tf.containsKey(t)) df++
            idf[t] = ln(1.0 + (nDocs - df + 0.5) / (df + 0.5))
        }
        for (p in paras) {
            var bm25 = 0.0
            val normLen = 1.0 - bBm25 + bBm25 * (p.dl / avgdl)
            for (t in qTerms) {
                val f = p.tf[t] ?: continue
                val idfT = idf[t] ?: 0.0
                bm25 += idfT * (f * (k1 + 1.0)) / (f + k1 * normLen)
            }
            var caseHits = 0.0
            for (c in cases) if (p.text.contains(c)) caseHits += 1.0
            var statHits = 0.0
            for ((law, jo) in statutes) {
                if (p.text.contains(jo)) {
                    val wStat = if (law.isNotEmpty() && p.text.contains(law)) 1.0 else 0.35
                    statHits += wStat
                }
            }
            p.score = cfg.evalMyRefScore(bm25, caseHits, statHits)
        }
        val topCands = paras.sortedWith(compareByDescending<Para> { it.score }.thenBy { it.docIdx }.thenBy { it.paraIdx }).take(120)
        val maxSc = topCands.maxOf { it.score }
        val minSc = topCands.minOf { it.score }
        val spanSc = maxSc - minSc
        fun char3(s: String): HashSet<String> {
            val clean = Py.WS.replace(s, "").take(600)
            val set = HashSet<String>()
            if (clean.length < 3) { if (clean.isNotEmpty()) set.add(clean); return set }
            for (i in 0..clean.length - 3) set.add(clean.substring(i, i + 3))
            return set
        }
        fun jaccard(a: HashSet<String>, b: HashSet<String>): Double {
            if (a.isEmpty() || b.isEmpty()) return 0.0
            val small = if (a.size <= b.size) a else b
            val large = if (a.size <= b.size) b else a
            var inter = 0
            for (g in small) if (large.contains(g)) inter++
            val union = a.size + b.size - inter
            return if (union > 0) inter.toDouble() / union else 0.0
        }
        val grams = Array(topCands.size) { char3(topCands[it].text) }
        val normScore = DoubleArray(topCands.size) { i ->
            if (spanSc > 1e-9) (topCands[i].score - minSc) / spanSc else 1.0
        }
        val chosen = BooleanArray(topCands.size)
        val pickedIdx = ArrayList<Int>()
        val picked = ArrayList<Para>()
        var used = 0
        val lambdaMmr = cfg.mmrLambda
        while (used < MAX_REF_CHARS - 200) {
            var bestIdx = -1
            var bestVal = Double.NEGATIVE_INFINITY
            for (i in topCands.indices) {
                if (chosen[i]) continue
                val addLen = topCands[i].text.length + 24
                if (used > 0 && used + addLen > MAX_REF_CHARS) continue
                var maxSim = 0.0
                for (j in pickedIdx) {
                    val sim = jaccard(grams[i], grams[j])
                    if (sim > maxSim) maxSim = sim
                }
                val mmr = lambdaMmr * normScore[i] - (1.0 - lambdaMmr) * maxSim
                if (mmr > bestVal) { bestVal = mmr; bestIdx = i }
            }
            if (bestIdx < 0) break
            chosen[bestIdx] = true
            pickedIdx.add(bestIdx)
            picked.add(topCands[bestIdx])
            used += topCands[bestIdx].text.length + 24
        }
        picked.sortWith(compareBy<Para> { it.docIdx }.thenBy { it.paraIdx })
        val sb = StringBuilder("[참고 자료 (관련 부분 발췌)]\n")
        var lastDoc = -1
        for (p in picked) {
            if (p.docIdx != lastDoc) {
                if (lastDoc >= 0) sb.append('\n')
                sb.append("### ").append(p.docName).append('\n')
                lastDoc = p.docIdx
            }
            sb.append(p.text).append("\n\n")
        }
        return sb.toString().trim()
    }
}
