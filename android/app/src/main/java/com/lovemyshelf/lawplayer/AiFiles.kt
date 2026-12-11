package com.lovemyshelf.lawplayer

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * AI 묻기 칸에 붙이는 파일(그림 말고). 칩 하나가 Att 하나예요.
 * - pdf: PDF 그대로. 보낼 쪽 범위(from–to)를 정할 수 있어요.
 * - text: .txt·.md·.docx·.hwpx·.hwp에서 뽑은 글. 질문 앞에 「파일 이름」과 함께 넣어요.
 * - page: 열린 PDF의 한 쪽. 필기까지 그린 쪽 그림과 그 쪽 글.
 * 내용은 cache에 ai-law-file-<sha1 앞 20자>.<확장자>로 두고, 대화 기록에는 이 이름만 남겨요.
 */
object AiFiles {
    /** 한 파일을 붙일 수 있는 크기(기기 메모리 때문) */
    const val MAX_FILE_MB = 50
    val NAME = Regex("ai-law-file-[0-9a-f]{20}\\.(pdf|txt|png|jpg)")
    private val TEXT_EXT = setOf("txt", "md", "docx", "hwpx", "hwp")
    private val IMG_EXT = setOf("png", "jpg", "jpeg", "gif", "webp", "bmp", "heic", "heif")
    const val CANT = "이 파일은 붙일 수 없어요. 그림, PDF, .txt, .md, .docx, .hwpx 파일을 붙여 주세요."

    /** 칩 하나 */
    class Att(
        val k: String, val name: String, val file: String, val size: Long,
        val pages: Int = 0, var from: Int = 1, var to: Int = 0,
        val text: String = "", val page: Int = 0, val chars: Int = 0
    ) {
        /** 보낼 쪽 수 */
        val count: Int get() = if (k == "pdf") (to - from + 1).coerceAtLeast(0) else if (k == "page") 1 else 0
        val whole: Boolean get() = k != "pdf" || (from <= 1 && to >= pages)
        /** 보낼 PDF 크기 어림(쪽 수에 비례) */
        val sendBytes: Long get() = if (k != "pdf" || pages <= 0) size else if (whole) size else size * count / pages

        fun json(): JSONObject = JSONObject().put("k", k).put("name", name).put("file", file).put("size", size).also {
            if (pages > 0) it.put("pages", pages).put("from", from).put("to", to)
            if (text.isNotEmpty()) it.put("text", text)
            if (page > 0) it.put("page", page)
            if (chars > 0) it.put("chars", chars)
        }

        companion object {
            fun of(o: JSONObject?): Att? {
                o ?: return null
                val k = o.optString("k"); val file = o.optString("file")
                if (k !in setOf("pdf", "text", "page") || !NAME.matches(file)) return null
                val pages = o.optInt("pages", 0).coerceAtLeast(0)
                if (k == "pdf" && pages == 0) return null
                val from = o.optInt("from", 1).coerceIn(1, max(1, pages))
                val to = if (pages == 0) 0 else o.optInt("to", pages).coerceIn(from, pages)
                return Att(k, o.optString("name").ifEmpty { "파일" }, file, o.optLong("size", 0), pages, from, to,
                    o.optString("text").takeIf { NAME.matches(it) } ?: "", o.optInt("page", 0), o.optInt("chars", 0))
            }

            fun list(a: JSONArray?): List<Att> {
                a ?: return emptyList()
                return (0 until a.length()).mapNotNull { of(a.optJSONObject(it)) }
            }
        }
    }

    fun toJson(l: List<Att>): JSONArray = JSONArray().also { a -> l.forEach { a.put(it.json()) } }

    private val cache get() = Panrye.cache
    fun fileOf(name: String): File = File(cache, name)
    private fun sha(b: ByteArray): String = MessageDigest.getInstance("SHA-1").digest(b).joinToString("") { "%02x".format(it) }.take(20)

    internal fun put(data: ByteArray, ext: String): String {
        val name = "ai-law-file-${sha(data)}.$ext"
        val f = File(cache, name)
        if (!f.exists()) { cache.mkdirs(); Py.writeBytes(f, data) }
        return name
    }

    fun ext(name: String): String = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
    fun isImage(name: String, mime: String?): Boolean = (mime ?: "").startsWith("image/") || ext(name) in IMG_EXT
    private fun isPdf(raw: ByteArray) = raw.size > 4 && raw[0] == '%'.code.toByte() && raw[1] == 'P'.code.toByte() && raw[2] == 'D'.code.toByte() && raw[3] == 'F'.code.toByte()

    /** 그림이 아닌 파일 하나를 칩으로. 못 붙이면 IllegalArgumentException(사람이 읽을 한 줄). */
    fun attach(name0: String, raw: ByteArray, mime: String? = null): Att {
        val name = name0.ifBlank { "파일" }
        if (raw.size.toLong() > MAX_FILE_MB * 1024L * 1024L) throw IllegalArgumentException("'$name'은 너무 커요. ${MAX_FILE_MB}MB까지 붙일 수 있어요.")
        val e = ext(name)
        if (e == "pdf" || mime == "application/pdf" || isPdf(raw)) {
            val n = try {
                PDDocument.load(ByteArrayInputStream(raw)).use { d ->
                    if (d.isEncrypted) throw IllegalArgumentException("'$name'은 암호가 걸려 있어 붙일 수 없어요. 암호를 푼 PDF로 붙여 주세요.")
                    d.numberOfPages
                }
            } catch (x: IllegalArgumentException) { throw x } catch (x: Throwable) {
                throw IllegalArgumentException("'$name'을 PDF로 읽지 못했어요. 파일이 손상됐을 수 있어요.")
            }
            if (n <= 0) throw IllegalArgumentException("'$name'에 쪽이 없어요.")
            return Att("pdf", if (e == "pdf") name else "$name.pdf", put(raw, "pdf"), raw.size.toLong(), n, 1, n)
        }
        if (e == "hwp" || (e !in TEXT_EXT && Hwp5.looksLike(raw) && e != "doc")) {
            val t = Hwp5.extract(raw)
            return textAtt(name, t, raw.size.toLong())
        }
        if (e !in TEXT_EXT) throw IllegalArgumentException(CANT)
        val t = MyRef.extractText(name, raw).trim()
        if (t.isEmpty()) throw IllegalArgumentException("'$name'에서 글을 찾지 못했어요.")
        return textAtt(name, t, raw.size.toLong())
    }

    private fun textAtt(name: String, t: String, size: Long): Att =
        Att("text", name, put(t.toByteArray(Charsets.UTF_8), "txt"), size, chars = t.length)

    /** 열린 PDF의 한 쪽: 쪽 그림(JPEG/PNG 바이트)과 그 쪽 글 */
    fun pageAtt(pdfName: String, page1: Int, img: ByteArray, imgExt: String, text: String): Att {
        val t = text.trim()
        val tf = if (t.isNotEmpty()) put(t.toByteArray(Charsets.UTF_8), "txt") else ""
        val base = pdfName.removeSuffix(".pdf").removeSuffix(".PDF")
        return Att("page", "$base · ${page1}쪽", put(img, if (imgExt == "png") "png" else "jpg"), img.size.toLong(), text = tf, page = page1, chars = t.length)
    }

    fun textOf(a: Att): String = when (a.k) {
        "text" -> try { fileOf(a.file).readText(Charsets.UTF_8) } catch (e: Exception) { "" }
        "page" -> if (a.text.isEmpty()) "" else try { fileOf(a.text).readText(Charsets.UTF_8) } catch (e: Exception) { "" }
        else -> ""
    }

    fun exists(a: Att): Boolean = fileOf(a.file).isFile && (a.text.isEmpty() || fileOf(a.text).isFile)

    // ───────── PDF ─────────

    /**
     * 쪽마다 글(0부터 센 쪽 번호 from0..to0). PDF 보기의 글자 층(PdfStore.textLayer)과 같은 규칙으로 뽑아요:
     * 글자 차례는 자리 순서, 낱말 사이 빈칸, 줄 끝 줄 바꿈. 그래서 찾기 색인의 쪽 글과 같아요.
     */
    fun pageTexts(d: PDDocument, from0: Int, to0: Int): List<String> {
        val out = ArrayList<String>()
        for (p in from0..to0) {
            val sb = StringBuilder()
            try {
                val st = object : PDFTextStripper() {
                    override fun writeString(text: String?, textPositions: MutableList<TextPosition>?) {
                        val tp = textPositions ?: return
                        if (tp.isEmpty() || text.isNullOrBlank()) return
                        for (q in tp) { val u = q.unicode ?: continue; sb.append(u) }
                    }
                    override fun writeWordSeparator() { super.writeWordSeparator(); sb.append(' ') }
                    override fun writeLineSeparator() { super.writeLineSeparator(); sb.append('\n') }
                }
                st.sortByPosition = true
                st.startPage = p + 1
                st.endPage = p + 1
                st.getText(d)
            } catch (e: Throwable) { }
            out.add(sb.toString())
        }
        return out
    }

    /** 고른 쪽 범위만 남긴 PDF(1부터 센 from–to). 전체면 원래 바이트 그대로. */
    fun rangeBytes(a: Att): ByteArray {
        val raw = fileOf(a.file).readBytes()
        if (a.whole) return raw
        PDDocument.load(ByteArrayInputStream(raw)).use { d ->
            val n = d.numberOfPages
            val keepFrom = (a.from - 1).coerceIn(0, n - 1); val keepTo = (a.to - 1).coerceIn(keepFrom, n - 1)
            for (i in n - 1 downTo 0) if (i < keepFrom || i > keepTo) d.removePage(i)
            val bo = ByteArrayOutputStream()
            d.save(bo)
            return bo.toByteArray()
        }
    }

    /** 쪽 그림 그리기: 시험에서는 다른 것으로 바꿔 끼워요 */
    @Volatile var renderPage: (File, Int) -> ByteArray? = { f, p -> androidRender(f, p) }

    private fun androidRender(f: File, p: Int): ByteArray? = try {
        ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
            PdfRenderer(fd).use { r ->
                if (p !in 0 until r.pageCount) return null
                r.openPage(p).use { page ->
                    val s0 = 150f / 72f
                    var bw = page.width * s0; var bh = page.height * s0
                    val long = max(bw, bh)
                    if (long > 2000f) { bw *= 2000f / long; bh *= 2000f / long }
                    val px = bw * bh
                    if (px > 4_000_000f) { val k = sqrt(4_000_000f / px); bw *= k; bh *= k }
                    val bmp = Bitmap.createBitmap(max(1, bw.roundToInt()), max(1, bh.roundToInt()), Bitmap.Config.ARGB_8888)
                    bmp.eraseColor(Color.WHITE)
                    val m = Matrix(); m.setScale(bmp.width / page.width.toFloat(), bmp.height / page.height.toFloat())
                    PageDraw.render(page, bmp, m)
                    val bo = ByteArrayOutputStream()
                    bmp.compress(Bitmap.CompressFormat.JPEG, 85, bo)
                    bmp.recycle()
                    bo.toByteArray()
                }
            }
        }
    } catch (e: Throwable) { null }

    /** 글이 이보다 짧은 쪽은 스캔 쪽으로 보고 쪽 그림을 붙여요 */
    private const val SCAN_CHARS = 20

    /** PDF를 그대로 받지 않는 AI에 보낼 것: 쪽마다 글, 글 없는 쪽은 쪽 그림 */
    fun alt(a: Att, label: String): AiDocAlt {
        val f = fileOf(a.file)
        val texts = try {
            PDDocument.load(f).use { d -> pageTexts(d, (a.from - 1).coerceAtLeast(0), (a.to - 1).coerceAtMost(d.numberOfPages - 1)) }
        } catch (e: Throwable) { emptyList() }
        val sb = StringBuilder("$label: 「${a.name}」 ${a.from}–${a.to}쪽 (쪽마다 뽑은 글)\n")
        val imgs = ArrayList<AiImg>()
        var imgBytes = 0L
        val cap = AiCaps.ALT_IMG_MAX_MB * 1024L * 1024L
        for ((i, t) in texts.withIndex()) {
            val pg = a.from + i
            val clean = t.trim()
            if (clean.replace(Py.WS, "").length >= SCAN_CHARS) { sb.append("[${pg}쪽]\n").append(clean).append("\n\n"); continue }
            val img = if (imgBytes < cap) renderPage(f, pg - 1) else null
            if (img != null && imgBytes + img.size <= cap) {
                imgBytes += img.size
                val lab = "「${a.name}」 ${pg}쪽 그림"
                imgs.add(AiImg(lab, "image/jpeg", img))
                sb.append("[${pg}쪽] (글자가 없는 쪽이라 쪽 그림으로 붙임: $lab)\n")
                if (clean.isNotEmpty()) sb.append(clean).append('\n')
                sb.append('\n')
            } else {
                sb.append("[${pg}쪽] (글자가 없는 쪽. 그림 한도를 넘어 붙이지 않음)\n\n")
            }
        }
        return AiDocAlt(sb.toString(), imgs)
    }

    // ───────── 보내기 ─────────

    /** 보낼 준비를 마친 파일들: PDF는 AiDoc, 쪽은 그림, 글은 질문 앞에 넣을 글 */
    class Ready(val docs: List<AiDoc>, val images: List<AiImg>, val text: String, val labels: List<String>)

    /**
     * 붙인 파일을 보낼 모양으로. startNo는 '파일 n'의 첫 번호.
     * 글은 「파일 이름」과 함께 한 덩어리로, 쪽 그림과 PDF에는 이름표를 붙여요.
     */
    fun ready(atts: List<Att>, startNo: Int = 1): Ready {
        val docs = ArrayList<AiDoc>(); val imgs = ArrayList<AiImg>(); val sb = StringBuilder(); val labels = ArrayList<String>()
        var n = startNo
        for (a in atts) {
            if (!exists(a)) throw IllegalArgumentException("붙인 파일 '${a.name}'을 찾지 못했어요. 다시 붙여 주세요.")
            val lab = "파일 $n"
            n++
            when (a.k) {
                "pdf" -> {
                    val data = rangeBytes(a)
                    val l = "$lab: PDF 「${a.name}」" + (if (a.whole) " (${a.pages}쪽)" else " (${a.pages}쪽 가운데 ${a.from}–${a.to}쪽)")
                    docs.add(AiDoc(l, a.name, data, a.count) { alt(a, lab) })
                    labels.add(l)
                }
                "page" -> {
                    val l = "$lab: 「${a.name}」 쪽 그림(필기 포함)"
                    imgs.add(AiImg(l, if (a.file.endsWith(".png")) "image/png" else "image/jpeg", fileOf(a.file).readBytes()))
                    val t = textOf(a)
                    sb.append("$lab: 「${a.name}」 쪽 글\n").append(t.ifEmpty { "(이 쪽에는 글자가 없어요. 쪽 그림을 보세요.)" }).append("\n\n")
                    labels.add(l)
                }
                else -> {
                    sb.append("$lab: 「${a.name}」\n").append(textOf(a).trim()).append("\n\n")
                    labels.add("$lab: 「${a.name}」 (글)")
                }
            }
        }
        return Ready(docs, imgs, sb.toString(), labels)
    }

    /**
     * 보내기 전에 한도를 넘는지 봐요. 넘으면 칩 아래 한 줄, 아니면 null.
     * prior는 앞 질문에 붙인 파일(이어 물을 때마다 다시 보냄).
     */
    fun overLimit(now: List<Att>, prior: List<Att>, cap: AiCaps.Cap): String? {
        val all = prior + now
        val pdfs = all.filter { it.k == "pdf" }
        if (pdfs.isEmpty()) return null
        val ai = AiCaps.label(cap)
        val withPrior = prior.any { it.k == "pdf" }
        val tail = if (withPrior) " 앞에서 붙인 PDF까지 함께 보내요." else ""
        if (cap.pdf) {
            if (cap.filePages > 0) pdfs.firstOrNull { it.count > cap.filePages }?.let {
                return "${ai}${Josa.of(ai, "은", "는")} PDF 하나를 ${cap.filePages}쪽까지 받아요. 칩을 눌러 쪽 범위를 정해 주세요."
            }
            if (cap.reqPages > 0 && pdfs.sumOf { it.count } > cap.reqPages)
                return "${ai}${Josa.of(ai, "은", "는")} 한 번에 PDF를 ${cap.reqPages}쪽까지 받아요. 칩을 눌러 쪽 범위를 정해 주세요.$tail"
            if (cap.maxDocs > 0 && pdfs.size > cap.maxDocs)
                return "${ai}${Josa.of(ai, "은", "는")} 한 번에 PDF를 ${cap.maxDocs}개까지 받아요. 칩의 ×로 줄여 주세요.$tail"
            val mb = 1024L * 1024L
            if (cap.fileMb > 0) pdfs.firstOrNull { it.sendBytes > cap.fileMb * mb }?.let {
                return "${ai}${Josa.of(ai, "은", "는")} PDF 하나를 ${cap.fileMb}MB까지 받아요. 칩을 눌러 쪽 범위를 정해 주세요."
            }
            if (cap.reqMb > 0 && pdfs.sumOf { it.sendBytes } > cap.reqMb * mb)
                return "${ai}${Josa.of(ai, "은", "는")} 한 번에 PDF를 모두 합쳐 ${cap.reqMb}MB까지 받아요. 칩을 눌러 쪽 범위를 정해 주세요.$tail"
        }
        if (pdfs.sumOf { it.sendBytes } > AiCaps.SEND_MAX_MB * 1024L * 1024L)
            return "한 번에 보내는 PDF는 모두 합쳐 ${AiCaps.SEND_MAX_MB}MB까지예요. 칩을 눌러 쪽 범위를 정해 주세요.$tail"
        return null
    }

    /** 칩 아래 작은 글: 'n쪽 · x.x MB', 글 파일은 '글 n자 · x.x MB' */
    fun chipNote(a: Att): String {
        val mb = String.format(Locale.US, "%.1f MB", a.size / 1048576.0).let { if (a.size in 1 until 104858) "0.1 MB" else it }
        return when (a.k) {
            "pdf" -> (if (a.whole) "${a.pages}쪽" else "${a.from}–${a.to}쪽 / ${a.pages}쪽") + " · $mb"
            "page" -> "쪽 그림과 글"
            else -> (if (a.chars > 0) "글 ${a.chars}자 · " else "") + mb
        }
    }

    // ───────── PC를 거쳐 묻기 ─────────

    const val PC_OPEN = "〔붙인 파일: "
    const val PC_CLOSE = "〔/붙인 파일〕"
    private val PC_BLOCK = Regex("〔붙인 파일: ([^〕\\n]*)〕\\n[\\s\\S]*?〔/붙인 파일〕\\n*")

    /**
     * PC는 파일을 받지 않아서, 태블릿에서 글과 그림으로 바꿔 질문 글에 넣어요.
     * 넣은 덩어리는 〔붙인 파일: 이름 · n쪽〕 … 〔/붙인 파일〕로 감싸 화면에서는 칩으로 보여요.
     */
    fun forPc(atts: List<Att>, question: String): Pair<String, List<AiImg>> {
        if (atts.isEmpty()) return question to emptyList()
        val sb = StringBuilder()
        val imgs = ArrayList<AiImg>()
        for ((i, a) in atts.withIndex()) {
            val title = a.name + when (a.k) { "pdf" -> " · ${a.count}쪽"; else -> "" }
            sb.append(PC_OPEN).append(title.replace("〕", ")")).append("〕\n")
            when (a.k) {
                "pdf" -> { val al = alt(a, "파일 ${i + 1}"); sb.append(al.text.trim()).append('\n'); imgs.addAll(al.images) }
                "page" -> {
                    imgs.add(AiImg("「${a.name}」 쪽 그림", if (a.file.endsWith(".png")) "image/png" else "image/jpeg", fileOf(a.file).readBytes()))
                    sb.append(textOf(a).ifEmpty { "(이 쪽에는 글자가 없어요. 쪽 그림을 보세요.)" }).append('\n')
                }
                else -> sb.append(textOf(a).trim()).append('\n')
            }
            sb.append(PC_CLOSE).append("\n\n")
        }
        return (sb.toString() + question) to imgs
    }

    /** 질문 글에서 PC용 파일 덩어리를 떼어 내요: (칩 이름들, 남은 질문) */
    fun splitPc(q: String): Pair<List<String>, String> {
        if (!q.contains(PC_OPEN)) return emptyList<String>() to q
        val names = PC_BLOCK.findAll(q).map { it.groupValues[1] }.toList()
        return names to PC_BLOCK.replace(q, "").trim()
    }
}
