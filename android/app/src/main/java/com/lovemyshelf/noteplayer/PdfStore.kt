package com.lovemyshelf.noteplayer

import android.annotation.TargetApi
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Path
import android.graphics.PathIterator
import android.graphics.RectF
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.system.Os
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.cos.COSBoolean
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSFloat
import com.tom_roush.pdfbox.cos.COSInteger
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSNull
import com.tom_roush.pdfbox.cos.COSNumber
import com.tom_roush.pdfbox.cos.COSObject
import com.tom_roush.pdfbox.cos.COSStream
import com.tom_roush.pdfbox.cos.COSString
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.io.ScratchFile
import com.tom_roush.pdfbox.pdfparser.PDFParser
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.common.PDStream
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.text.SimpleDateFormat
import java.util.Collections
import java.util.Date
import java.util.IdentityHashMap
import java.util.Locale
import java.util.TimeZone
import java.util.TreeMap
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** PDF 원본 목차(TOC) 항목 하나 */
data class OutlineItem(val title: String, val page: Int, val depth: Int)

/** 다른 앱이 파일을 바꿔서 이어 붙이면 안 될 때 */
class ChangedOutsideException : IOException("changed outside")

/**
 * 한 PDF 파일을 맡는 곳. 문서 스레드 하나에서만 써요(PdfBox는 여러 스레드에서 같이 쓰면 안 됨).
 *
 * 저장은 PDF의 "덧붙여 저장"(incremental update)으로만 해요:
 * 원래 바이트는 한 글자도 바꾸지 않고, 바뀐 객체와 새 목차(xref)만 파일 끝에 붙여요.
 */
class PdfStore(
    private val ctx: Context,
    val uri: Uri,
    private val ids: AtomicInteger,
    private val onStatus: (String) -> Unit
) {
    class PageEntry(val index: Int, val dict: COSDictionary, val geom: PageGeom, val hasNumber: Boolean) {
        var loaded = false
        val entries = ArrayList<Entry>()
        var annotsArrayRef: ObjNum? = null
        var containerDirty = false
    }

    class Entry(val raw: COSBase, val dict: COSDictionary?) {
        var id = -1
        var kind: Kind? = null
        var popup: Entry? = null
        var local: EncodedImage? = null
    }

    private val prefs = ctx.getSharedPreferences("store", Context.MODE_PRIVATE)
    private var doc: PDDocument? = null
    private var pfd: ParcelFileDescriptor? = null
    private var channel: FileChannel? = null
    /** 객체를 쓸 때 하나씩 푸는 파서(LazyPdf.kt). 다 풀면 큰 PDF가 메모리를 넘겨요. */
    private var lazy: LazyPdfParser? = null
    private var scratch: ScratchFile? = null

    val pages = ArrayList<PageEntry>()
    private val registry = IdentityHashMap<COSBase, ObjNum>()
    private val dirty: MutableSet<COSBase> = Collections.newSetFromMap(IdentityHashMap())
    private val byId = HashMap<Int, Pair<PageEntry, Entry>>()
    private val removed = HashMap<Int, Int>()

    var readOnlyReason: String? = null
        private set
    var displayName: String = "PDF"
        private set

    private var fileLength = 0L
    private var fileMtime = 0L
    private var lastSaveAt = 0L
    private var savedInSession = false
    private var prevXref = -1L
    private var xrefIsStream = false
    private var nextNum = 0L
    private var rootRef: COSBase? = null
    private var infoRef: COSBase? = null
    private var idRef: COSBase? = null
    private val key get() = uri.toString()

    // ───────────────────────── 열기 ─────────────────────────

    fun open(): List<PageInfo> {
        displayName = queryName()
        recoverPendingAppend()

        val p = ctx.contentResolver.openFileDescriptor(uri, "r") ?: throw IOException("파일을 열 수 없어요.")
        pfd = p
        val ch = FileInputStream(p.fileDescriptor).channel
        channel = ch
        val len = ch.size()
        fileLength = len
        fileMtime = try { Os.fstat(p.fileDescriptor).st_mtime } catch (e: Exception) { 0L }

        // 객체를 전부 풀지 않고 열어요(LazyPdfParser). PDF가 커도 쪽나무와 쓸 객체만 읽어요.
        // 스트림의 임시 버퍼는 앱 캐시 폴더에 둬요(기기 바깥 저장소에는 쓰지 않아요).
        val sf = ScratchFile(MemoryUsageSetting.setupTempFileOnly().setTempDir(ctx.cacheDir))
        scratch = sf
        val parser = LazyPdfParser(ChannelRead(ch, len), sf)
        lazy = parser
        parser.parse()
        val d = parser.pdDocument
        doc = d

        val trailer = d.document.trailer
        rootRef = trailer.getItem(N.ROOT)
        infoRef = trailer.getItem(N.INFO)
        idRef = trailer.getItem(N.ID)
        val catalog = trailer.getDictionaryObject(N.ROOT) as? COSDictionary
            ?: throw IOException("PDF의 목차를 찾지 못했어요.")
        walkPages(catalog.getItem(N.PAGES), Inh(null, null, 0), Collections.newSetFromMap(IdentityHashMap()), 0)
        if (pages.isEmpty()) throw IOException("PDF에 쪽이 없어요.")

        var maxKey = 0L
        try { for (k in d.document.xrefTable.keys) maxKey = max(maxKey, k.number) } catch (e: Exception) { }
        nextNum = maxOf(trailer.getLong(N.SIZE, 0L), d.document.highestXRefObjectNumber + 1, maxKey + 1)

        checkWritable(ch, len, d)
        return pages.map { PageInfo(it.index, it.geom.dispW, it.geom.dispH, it.geom.widthUnit) }
    }

    private fun queryName(): String {
        try {
            ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val n = c.getString(0)
                    if (!n.isNullOrBlank()) return n
                }
            }
        } catch (e: Exception) { }
        return uri.lastPathSegment ?: "PDF"
    }

    private fun checkWritable(ch: FileChannel, len: Long, d: PDDocument) {
        if (d.isEncrypted) {
            readOnlyReason = "이 PDF는 잠겨 있어서(암호화) 필기를 저장할 수 없어요. 써도 탭을 닫으면 사라져요."
            return
        }
        val tail = parseTail(ch, len)
        if (tail == null || rootRef !is COSObject) {
            readOnlyReason = "이 PDF는 끝부분 구조가 보통과 달라서 필기를 저장할 수 없어요. 써도 탭을 닫으면 사라져요."
            return
        }
        prevXref = tail.first
        xrefIsStream = tail.second
        val canWrite = ctx.contentResolver.persistedUriPermissions.any { it.uri == uri && it.isWritePermission }
        if (!canWrite) {
            readOnlyReason = "이 파일에는 쓰기 권한이 없어서 필기를 저장할 수 없어요. 써도 탭을 닫으면 사라져요."
        }
    }

    /** 파일 끝의 startxref 값과, 그 자리가 표(xref)인지 스트림인지 */
    private fun parseTail(ch: FileChannel, len: Long): Pair<Long, Boolean>? {
        val n = min(len, 4096L).toInt()
        if (n < 20) return null
        val tail = readAt(ch, len - n, n) ?: return null
        val s = String(tail, Charsets.ISO_8859_1)
        val i = s.lastIndexOf("startxref")
        if (i < 0) return null
        val m = Regex("startxref\\s+(\\d+)").find(s, i) ?: return null
        val off = m.groupValues[1].toLongOrNull() ?: return null
        if (off <= 0 || off >= len) return null
        val head = readAt(ch, off, min(64L, len - off).toInt()) ?: return null
        val hs = String(head, Charsets.ISO_8859_1).trimStart()
        return when {
            hs.startsWith("xref") -> Pair(off, false)
            Regex("^\\d+\\s+\\d+\\s+obj").containsMatchIn(hs) -> Pair(off, true)
            else -> null
        }
    }

    private fun readAt(ch: FileChannel, pos: Long, n: Int): ByteArray? {
        if (n <= 0) return null
        val bb = ByteBuffer.allocate(n)
        var p = pos
        while (bb.hasRemaining()) {
            val r = ch.read(bb, p)
            if (r <= 0) break
            p += r
        }
        return if (bb.position() == n) bb.array() else null
    }

    private class Inh(val media: FloatArray?, val crop: FloatArray?, val rotate: Int)

    /** 참조면 그 객체를 돌려줘요. 아직 안 풀렸으면 그때 파일에서 그 객체만 읽어 와요. */
    private fun deref(b: COSBase?): COSBase? {
        if (b !is COSObject) return b
        val p = lazy
        if (p != null) {
            try { return p.need(b) } catch (e: Exception) { }
        }
        return b.getObject()
    }

    // 사전에서 값을 읽을 때는 아래 도움말을 써요. PDFBox의 getDictionaryObject·getString·getInt은
    // 아직 안 풀린 참조를 null로 보기 때문에(게으른 열기), 이 도움말이 그 객체를 먼저 풀어요.
    private fun dictAt(d: COSDictionary?, name: COSName): COSDictionary? = deref(d?.getItem(name)) as? COSDictionary
    private fun nameAt(d: COSDictionary?, name: COSName): String? = (deref(d?.getItem(name)) as? COSName)?.name
    private fun intAt(d: COSDictionary?, name: COSName, def: Int): Int =
        (deref(d?.getItem(name)) as? COSNumber)?.intValue() ?: def
    private fun textAt(d: COSDictionary?, name: COSName): String? = when (val v = deref(d?.getItem(name))) {
        is COSString -> v.string
        is COSName -> v.name
        else -> null
    }

    private fun rectOf(b: COSBase?): FloatArray? {
        val a = deref(b) as? COSArray ?: return null
        if (a.size() < 4) return null
        val v = FloatArray(4)
        for (i in 0 until 4) v[i] = (deref(a.get(i)) as? COSNumber)?.floatValue() ?: return null
        return floatArrayOf(min(v[0], v[2]), min(v[1], v[3]), max(v[0], v[2]), max(v[1], v[3]))
    }

    private fun walkPages(raw: COSBase?, inh: Inh, seen: MutableSet<COSDictionary>, depth: Int) {
        if (depth > 64) return
        val node = deref(raw) as? COSDictionary ?: return
        if (!seen.add(node)) return
        val media = rectOf(node.getItem(N.MEDIA_BOX)) ?: inh.media
        val crop = rectOf(node.getItem(N.CROP_BOX)) ?: inh.crop
        val rotBase = deref(node.getItem(N.ROTATE))
        val rot = (rotBase as? COSNumber)?.intValue() ?: inh.rotate
        val kids = deref(node.getItem(N.KIDS)) as? COSArray
        val type = nameAt(node, N.TYPE)
        if (kids != null && type != "Page") {
            val next = Inh(media, crop, rot)
            for (i in 0 until kids.size()) walkPages(kids.get(i), next, seen, depth + 1)
            return
        }
        val mb = media ?: floatArrayOf(0f, 0f, 612f, 792f)
        var box = mb
        if (crop != null) {
            val l = max(crop[0], mb[0]); val b = max(crop[1], mb[1]); val r = min(crop[2], mb[2]); val t = min(crop[3], mb[3])
            if (r > l && t > b) box = floatArrayOf(l, b, r, t)
        }
        val r90 = if (rot % 90 == 0) rot else 0
        val geom = PageGeom(box[0], box[1], box[2], box[3], r90)
        val hasNum = raw is COSObject
        if (raw is COSObject) {
            val on = ObjNum(raw.objectNumber, raw.generationNumber)
            on.written = true
            registry[node] = on
        }
        pages.add(PageEntry(pages.size, node, geom, hasNum))
    }

    // ───────────────────────── 주석 읽기 ─────────────────────────

    fun loadAnnots(pageIndex: Int): List<Annot>? {
        val pe = pages.getOrNull(pageIndex) ?: return null
        if (pe.loaded) return null
        pe.loaded = true
        val raw = pe.dict.getItem(N.ANNOTS)
        var arr: COSArray? = null
        if (raw is COSObject) {
            arr = deref(raw) as? COSArray
            if (arr != null) {
                val on = ObjNum(raw.objectNumber, raw.generationNumber)
                on.written = true
                pe.annotsArrayRef = on
            }
        } else if (raw is COSArray) {
            arr = raw
        }
        if (arr != null) {
            for (k in 0 until arr.size()) {
                val item = arr.get(k) ?: continue
                val d = deref(item) as? COSDictionary
                if (item is COSObject && d != null && !registry.containsKey(d)) {
                    val on = ObjNum(item.objectNumber, item.generationNumber)
                    on.written = true
                    registry[d] = on
                }
                pe.entries.add(Entry(item, d))
            }
        }
        // 메모의 팝업 짝
        for (e in pe.entries) {
            val d = e.dict ?: continue
            if (nameAt(d, N.SUBTYPE) != "Text") continue
            val pop = dictAt(d, N.POPUP) ?: continue
            e.popup = pe.entries.firstOrNull { it.dict === pop }
        }
        val out = ArrayList<Annot>()
        for (e in pe.entries) {
            val a = try { buildAnnot(pe, e) } catch (ex: Exception) { null } ?: continue
            e.id = a.id
            e.kind = a.kind
            byId[a.id] = Pair(pe, e)
            out.add(a)
        }
        return out
    }

    private fun kindOf(sub: String?): Kind? = when (sub) {
        "Ink" -> Kind.INK
        "Highlight" -> Kind.HIGHLIGHT
        "Underline" -> Kind.UNDERLINE
        "StrikeOut" -> Kind.STRIKEOUT
        "Squiggly" -> Kind.SQUIGGLY
        "FreeText" -> Kind.FREETEXT
        "Text" -> Kind.NOTE
        "Stamp" -> Kind.STAMP
        "Square" -> Kind.SQUARE
        "Circle" -> Kind.CIRCLE
        "Line" -> Kind.LINE
        "PolyLine" -> Kind.POLYLINE
        "Polygon" -> Kind.POLYGON
        else -> null
    }

    private fun numArray(b: COSBase?): FloatArray? {
        val a = deref(b) as? COSArray ?: return null
        val out = FloatArray(a.size())
        for (i in 0 until a.size()) out[i] = (deref(a.get(i)) as? COSNumber)?.floatValue() ?: 0f
        return out
    }

    private fun colorOf(b: COSBase?): Int? {
        val c = numArray(b) ?: return null
        fun ch(v: Float) = (v.coerceIn(0f, 1f) * 255f + 0.5f).toInt()
        return when (c.size) {
            1 -> Color.rgb(ch(c[0]), ch(c[0]), ch(c[0]))
            3 -> Color.rgb(ch(c[0]), ch(c[1]), ch(c[2]))
            4 -> Color.rgb(ch((1 - c[0]) * (1 - c[3])), ch((1 - c[1]) * (1 - c[3])), ch((1 - c[2]) * (1 - c[3])))
            else -> null
        }
    }

    private fun dispRect(geom: PageGeom, r: FloatArray): RectF {
        val pts = geom.pointsToDisp(floatArrayOf(r[0], r[1], r[2], r[1], r[2], r[3], r[0], r[3]))
        val out = RectF()
        Annot.boundsOfPaths(arrayOf(pts), 0f, out)
        return out
    }

    private fun borderWidth(d: COSDictionary): Float {
        val bs = dictAt(d, N.BS)
        val w = (deref(bs?.getItem(N.W)) as? COSNumber)?.floatValue()
        if (w != null) return w
        val border = numArray(d.getItem(N.BORDER))
        if (border != null && border.size >= 3) return border[2]
        return 1f
    }

    private fun buildAnnot(pe: PageEntry, e: Entry): Annot? {
        val d = e.dict ?: return null
        val kind = kindOf(nameAt(d, N.SUBTYPE)) ?: return null
        val flags = intAt(d, N.F, 0)
        if (flags and (2 or 32) != 0) return null
        if (kind == Kind.NOTE && d.containsKey(N.IRT)) return null
        val g = pe.geom
        val a = Annot(ids.getAndIncrement(), pe.index, kind)
        val r = rectOf(d.getItem(N.RECT)) ?: floatArrayOf(0f, 0f, 0f, 0f)
        val ca = (deref(d.getItem(N.CA)) as? COSNumber)?.floatValue() ?: 1f
        a.opacity = ca.coerceIn(0f, 1f)
        a.color = colorOf(d.getItem(N.C)) ?: Color.BLACK
        a.width = borderWidth(d) / g.userPerDisp
        a.author = textAt(d, N.T) ?: ""
        when (kind) {
            Kind.INK -> {
                val ink = deref(d.getItem(N.INKLIST)) as? COSArray ?: return null
                val list = ArrayList<FloatArray>()
                for (i in 0 until ink.size()) {
                    val pts = numArray(ink.get(i)) ?: continue
                    if (pts.size >= 2) list.add(g.pointsToDisp(pts))
                }
                if (list.isEmpty()) return null
                a.paths = list.toTypedArray()
                a.multiply = ca < 0.999f || isMultiply(d)
            }
            Kind.HIGHLIGHT, Kind.UNDERLINE, Kind.STRIKEOUT, Kind.SQUIGGLY -> {
                val qp = numArray(d.getItem(N.QUADPOINTS))
                val list = ArrayList<FloatArray>()
                if (qp != null) {
                    var i = 0
                    while (i + 8 <= qp.size) { list.add(g.pointsToDisp(qp.copyOfRange(i, i + 8))); i += 8 }
                }
                if (list.isEmpty()) {
                    list.add(g.pointsToDisp(floatArrayOf(r[0], r[3], r[2], r[3], r[0], r[1], r[2], r[1])))
                }
                a.quads = list.toTypedArray()
                a.multiply = kind == Kind.HIGHLIGHT
                if (d.getItem(N.C) == null && kind == Kind.HIGHLIGHT) a.color = Color.YELLOW
                if (kind == Kind.UNDERLINE) a.lineW = ownLineW(d, g)
            }
            Kind.FREETEXT -> {
                a.rect.set(dispRect(g, r))
                var text = textAt(d, N.CONTENTS) ?: ""
                if (text.isEmpty()) {
                    val rc = textAt(d, N.RC) ?: ""
                    text = rc.replace(Regex("<br\\s*/?>", RegexOption.IGNORE_CASE), "\n")
                        .replace(Regex("</p>", RegexOption.IGNORE_CASE), "\n")
                        .replace(Regex("<[^>]*>"), "").trim()
                }
                a.text = text.replace("\r\n", "\n").replace('\r', '\n')
                val ap = apTextOf(d, r)
                val ours = isOurs(d)
                a.color = freeTextColor(d, ap)
                a.fontSize = freeTextSize(d, ap, ours) / g.userPerDisp
                // 남이 넣은 글상자는 그 앱이 그려 둔 자리에 맞춰요.
                if (ap != null && !ours) {
                    val bp = g.pointsToDisp(floatArrayOf(ap.baseX, ap.baseY))
                    a.textBaseX = bp[0]
                    a.textBaseY = bp[1]
                    a.textStep = if (ap.step > 0f) ap.step / g.userPerDisp else 0f
                }
                // /C는 글자색이 아니라 상자 바탕색이에요(실제 다른 표준 PDF 앱 파일로 확인).
                colorOf(d.getItem(N.C))?.let { a.fill = it; a.hasFill = true }
            }
            Kind.NOTE -> {
                a.rect.set(dispRect(g, r))
                a.text = textAt(d, N.CONTENTS) ?: ""
                a.color = colorOf(d.getItem(N.C)) ?: Color.rgb(255, 213, 79)
                a.opacity = 1f
            }
            Kind.STAMP -> {
                a.rect.set(dispRect(g, r))
                a.opacity = 1f
            }
            Kind.SQUARE, Kind.CIRCLE -> {
                a.rect.set(dispRect(g, r))
                val ic = colorOf(d.getItem(N.IC))
                if (ic != null) { a.fill = ic; a.hasFill = true }
            }
            Kind.LINE -> {
                val l = numArray(d.getItem(N.L)) ?: return null
                if (l.size < 4) return null
                a.paths = arrayOf(g.pointsToDisp(l.copyOfRange(0, 4)))
            }
            Kind.POLYLINE, Kind.POLYGON -> {
                val v = numArray(d.getItem(N.VERTICES)) ?: return null
                if (v.size < 4) return null
                a.paths = arrayOf(g.pointsToDisp(v))
                if (kind == Kind.POLYGON) {
                    val ic = colorOf(d.getItem(N.IC))
                    if (ic != null) { a.fill = ic; a.hasFill = true }
                }
            }
        }
        a.rebuild()
        return a
    }

    /** 이 앱이 쓴 주석인지. 우리는 /NM을 "NotePlayer-"로 시작하게 써요. */
    private fun isOurs(d: COSDictionary): Boolean = textAt(d, N.NM)?.startsWith("NotePlayer-") == true

    /** 이 주석이 가진 모양(/AP /N)에서 글자 자리·색·크기를 읽어요. 없으면 null. */
    private fun apTextOf(d: COSDictionary, rect: FloatArray): ApRead.ApText? {
        val ap = dictAt(d, N.AP) ?: return null
        var n = deref(ap.getItem(N.N_))
        if (n is COSDictionary && n !is COSStream) {
            val asName = deref(d.getItem(N.AS)) as? COSName
            n = if (asName != null) deref(n.getItem(asName))
            else n.getValues().map { deref(it) }.firstOrNull { it is COSStream }
        }
        val s = n as? COSStream ?: return null
        return try {
            val bytes = s.createInputStream().use { it.readBytes() }
            if (bytes.size > 4_000_000) null
            else ApRead.text(bytes, numArray(s.getItem(N.BBOX)), numArray(s.getItem(N.MATRIX)), rect)
        } catch (e: Throwable) { null }
    }

    /** /DS의 `color:#xxxxxx` */
    private fun dsColor(d: COSDictionary): Int? {
        val m = Regex("color\\s*:\\s*#([0-9a-fA-F]{6})").find(textAt(d, N.DS) ?: "") ?: return null
        return try { Color.parseColor("#" + m.groupValues[1]) } catch (e: Exception) { null }
    }

    /** /DS의 `font: … Npt` */
    private fun dsSize(d: COSDictionary): Float? {
        val m = Regex("font\\s*:[^;]*?([0-9]+(?:\\.[0-9]+)?)\\s*pt", RegexOption.IGNORE_CASE)
            .find(textAt(d, N.DS) ?: "") ?: return null
        return m.groupValues[1].toFloatOrNull()
    }

    /**
     * 글상자의 글자색을 넓게 찾아요: /DS → 주석이 가진 모양 → /DA → 검정.
     * 다른 표준 PDF 앱은 /DA에 흰색(`1 1 1 rg`)을 넣고 진짜 글자색은 /DS(`color:#000000`)와
     * 모양 스트림(`0 0 0 rg`)에 넣어요. /DA를 먼저 보면 글이 흰색으로 나와요
     * (실제 PDF 글상자 주석 구조 기준).
     */
    private fun freeTextColor(d: COSDictionary, ap: ApRead.ApText?): Int {
        dsColor(d)?.let { return it }
        ap?.color?.let { return it }
        parseDA(textAt(d, N.DA) ?: "").second?.let { return it }
        return Color.BLACK
    }

    /** 글꼴 크기(user pt). 남이 넣은 것은 그 모양에 적힌 크기가 실제로 보이는 크기예요. */
    private fun freeTextSize(d: COSDictionary, ap: ApRead.ApText?, ours: Boolean): Float {
        if (!ours) ap?.size?.takeIf { it > 0f }?.let { return it }
        parseDA(textAt(d, N.DA) ?: "").first?.takeIf { it > 0f }?.let { return it }
        dsSize(d)?.takeIf { it > 0f }?.let { return it }
        ap?.size?.takeIf { it > 0f }?.let { return it }
        return 12f
    }

    private fun parseDA(da: String): Pair<Float?, Int?> {
        val toks = da.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        var size: Float? = null
        var color: Int? = null
        fun f(i: Int) = toks.getOrNull(i)?.toFloatOrNull()?.coerceIn(0f, 1f)
        fun c(v: Float) = (v * 255f + 0.5f).toInt()
        for ((i, t) in toks.withIndex()) {
            when (t) {
                "Tf" -> toks.getOrNull(i - 1)?.toFloatOrNull()?.let { size = it }
                "rg" -> { val r = f(i - 3); val g = f(i - 2); val b = f(i - 1); if (r != null && g != null && b != null) color = Color.rgb(c(r), c(g), c(b)) }
                "g" -> { val v = f(i - 1); if (v != null) color = Color.rgb(c(v), c(v), c(v)) }
                "k" -> {
                    val cc = f(i - 4); val m = f(i - 3); val y = f(i - 2); val k = f(i - 1)
                    if (cc != null && m != null && y != null && k != null)
                        color = Color.rgb(c((1 - cc) * (1 - k)), c((1 - m) * (1 - k)), c((1 - y) * (1 - k)))
                }
            }
        }
        return Pair(size, color)
    }

    /** 형광펜처럼 '곱하기'로 겹치는지(다른 앱이 표시해 둔 방식으로 판단) */
    private fun isMultiply(d: COSDictionary): Boolean {
        if (nameOrFirst(d.getItem(N.BM)) == "Multiply") return true
        val it = nameAt(d, N.IT)
        if (it != null && it.contains("Highlight")) return true
        return try {
            val ap = dictAt(d, N.AP) ?: return false
            val n = deref(ap.getItem(N.N_)) as? COSStream ?: return false
            val res = dictAt(n, N.RESOURCES) ?: return false
            val gs = dictAt(res, N.EXT_G_STATE) ?: return false
            gs.getValues().any { v ->
                val g = deref(v) as? COSDictionary
                g != null && nameOrFirst(g.getItem(N.BM)) == "Multiply"
            }
        } catch (e: Exception) { false }
    }

    private fun nameOrFirst(b: COSBase?): String? {
        val v = deref(b)
        if (v is COSName) return v.name
        if (v is COSArray && v.size() > 0) return (deref(v.get(0)) as? COSName)?.name
        return null
    }

    // ───────────────────────── 그림 꺼내기 ─────────────────────────

    fun decodeStamp(id: Int, maxDim: Int): Bitmap? {
        val (_, e) = byId[id] ?: return null
        e.local?.let { return decodeLocal(it, maxDim) }
        val d = e.dict ?: return null
        val img = findImage(d) ?: return null
        return try {
            decodeImageStream(img, maxDim)
        } catch (ex: Throwable) {
            null
        }
    }

    private fun findImage(annot: COSDictionary): COSStream? {
        val ap = dictAt(annot, N.AP) ?: return null
        var n = deref(ap.getItem(N.N_))
        if (n is COSDictionary && n !is COSStream) {
            val asName = deref(annot.getItem(N.AS)) as? COSName
            n = if (asName != null) deref(n.getItem(asName)) else n.getValues().map { deref(it) }.firstOrNull { it is COSStream }
        }
        val form = n as? COSStream ?: return null
        return findImageIn(form, 0)
    }

    private fun findImageIn(form: COSStream, depth: Int): COSStream? {
        if (depth > 3) return null
        val res = dictAt(form, N.RESOURCES) ?: return null
        val xo = dictAt(res, N.XOBJECT) ?: return null
        var best: COSStream? = null
        var bestArea = 0L
        for (v in xo.getValues()) {
            val s = deref(v) as? COSStream ?: continue
            when (nameAt(s, N.SUBTYPE)) {
                "Image" -> {
                    val area = intAt(s, N.WIDTH, 0).toLong() * intAt(s, N.HEIGHT, 0)
                    if (area > bestArea) { best = s; bestArea = area }
                }
                "Form" -> { val inner = findImageIn(s, depth + 1); if (inner != null && best == null) best = inner }
            }
        }
        return best
    }

    private fun decodeImageStream(img: COSStream, maxDim: Int): Bitmap? {
        val w = intAt(img, N.WIDTH, 0)
        val h = intAt(img, N.HEIGHT, 0)
        val filter = nameOrFirst(img.getItem(N.FILTER))
        val filterCount = (deref(img.getItem(N.FILTER)) as? COSArray)?.size() ?: 1
        val simpleJpeg = filter == "DCTDecode" && filterCount == 1 &&
            img.getItem(N.SMASK) == null && img.getItem(N.MASK) == null &&
            img.getItem(N.DECODE) == null
        if (simpleJpeg) {
            val bytes = img.createRawInputStream().use { it.readBytes() }
            val o = BitmapFactory.Options()
            o.inJustDecodeBounds = true
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
            var sample = 1
            while (max(o.outWidth, o.outHeight) / (sample * 2) >= maxDim) sample *= 2
            val o2 = BitmapFactory.Options()
            o2.inSampleSize = sample
            val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o2)
            if (bmp != null) return scaleDown(bmp, maxDim)
        }
        val x = PDImageXObject(PDStream(img), null)
        var sub = 1
        while (max(w, h) / (sub * 2) >= maxDim) sub *= 2
        val bmp = x.getImage(null, sub) ?: return null
        return scaleDown(bmp, maxDim)
    }

    private fun decodeLocal(img: EncodedImage, maxDim: Int): Bitmap? {
        val src = img.sourceBytes ?: img.pdfBytes
        val o = BitmapFactory.Options()
        o.inJustDecodeBounds = true
        BitmapFactory.decodeByteArray(src, 0, src.size, o)
        var sample = 1
        while (max(o.outWidth, o.outHeight) / (sample * 2) >= maxDim) sample *= 2
        val o2 = BitmapFactory.Options()
        o2.inSampleSize = sample
        val bmp = BitmapFactory.decodeByteArray(src, 0, src.size, o2) ?: return null
        return scaleDown(ImageImport.applyOrientation(bmp, src), maxDim)
    }

    private fun scaleDown(bmp: Bitmap, maxDim: Int): Bitmap {
        val m = max(bmp.width, bmp.height)
        if (m <= maxDim) return bmp
        val k = maxDim.toFloat() / m
        return Bitmap.createScaledBitmap(bmp, max(1, (bmp.width * k).toInt()), max(1, (bmp.height * k).toInt()), true)
    }

    // ───────────────────────── 바꾸기 ─────────────────────────

    fun apply(op: Op) {
        when (op) {
            is OpAdd -> addNew(op.a)
            is OpRemove -> remove(op.id)
            is OpRestore -> restore(op.id)
            is OpColor -> setColor(op.id, op.color)
            is OpPaths -> setPaths(op.id, op.paths)
            is OpMove -> move(op.id, op.dx, op.dy)
            is OpRect -> setRect(op.id, op.rect)
            is OpText -> setText(op.id, op.text, op.rect)
            is OpQuads -> setQuads(op.id, op.quads)
            is OpAuthor -> setAuthor(op.id, op.author)
        }
    }

    /** 화면이 아직 그 쪽 주석을 받기 전에 새 주석이 오면, 먼저 읽어 둬요. 반환값은 화면에 넘길 기존 주석. */
    fun ensureLoaded(page: Int): List<Annot>? = loadAnnots(page)

    private fun nowString(): String {
        val tz = TimeZone.getDefault()
        val now = Date()
        val off = tz.getOffset(now.time) / 60000
        val sign = if (off >= 0) "+" else "-"
        val oh = abs(off) / 60; val om = abs(off) % 60
        val base = SimpleDateFormat("yyyyMMddHHmmss", Locale.US).format(now)
        return String.format(Locale.US, "D:%s%s%02d'%02d'", base, sign, oh, om)
    }

    private fun floatArr(vararg v: Float): COSArray {
        val a = COSArray()
        for (x in v) a.add(COSFloat(roundF(x)))
        return a
    }

    private fun roundF(x: Float): Float = (Math.round(x * 1000.0) / 1000.0).toFloat()

    private fun colorArr(c: Int): COSArray = floatArr(Color.red(c) / 255f, Color.green(c) / 255f, Color.blue(c) / 255f)

    private fun userRect(g: PageGeom, r: RectF): FloatArray {
        val pts = g.pointsToUser(floatArrayOf(r.left, r.top, r.right, r.top, r.right, r.bottom, r.left, r.bottom))
        var l = Float.MAX_VALUE; var b = Float.MAX_VALUE; var rr = -Float.MAX_VALUE; var t = -Float.MAX_VALUE
        var i = 0
        while (i < 8) { l = min(l, pts[i]); rr = max(rr, pts[i]); b = min(b, pts[i + 1]); t = max(t, pts[i + 1]); i += 2 }
        return floatArrayOf(l, b, rr, t)
    }

    private fun register(d: COSBase) {
        if (!registry.containsKey(d)) registry[d] = ObjNum(-1, 0)
    }

    private fun addNew(a: Annot) {
        val pe = pages.getOrNull(a.page) ?: return
        if (!pe.loaded) loadAnnotsSilently(pe)
        val g = pe.geom
        val d = COSDictionary()
        d.setItem(N.TYPE, N.ANNOT)
        d.setInt(N.F, 4)
        if (pe.hasNumber) d.setItem(N.P, pe.dict)
        d.setString(N.NM, "NotePlayer-" + UUID.randomUUID().toString())
        val now = nowString()
        d.setString(N.M, now)
        d.setString(N.CREATION_DATE, now)
        val e = Entry(d, d)
        e.id = a.id
        e.kind = a.kind
        when (a.kind) {
            Kind.INK -> {
                d.setItem(N.SUBTYPE, N.INK)
                writeInk(d, g, a.paths, a.color, a.width * g.userPerDisp, a.opacity, a.multiply)
            }
            Kind.FREETEXT -> {
                d.setItem(N.SUBTYPE, N.FREETEXT)
                writeFreeText(d, g, a.text, a.fontSize, a.color, a.rect)
            }
            Kind.NOTE -> {
                d.setItem(N.SUBTYPE, N.TEXT)
                d.setInt(N.F, 4 or 8 or 16)
                d.setItem(N.RECT, floatArr(*userRect(g, a.rect)))
                d.setString(N.CONTENTS, a.text)
                d.setItem(N.C, colorArr(a.color))
                d.setItem(N.NAME, N.COMMENT)
                d.setBoolean(N.OPEN, false)
                val ur = userRect(g, a.rect)
                val pop = COSDictionary()
                pop.setItem(N.TYPE, N.ANNOT)
                pop.setItem(N.SUBTYPE, N.POPUP)
                pop.setItem(N.PARENT, d)
                pop.setItem(N.RECT, floatArr(ur[2], ur[3] - 120f, ur[2] + 200f, ur[3]))
                pop.setBoolean(N.OPEN, false)
                pop.setInt(N.F, 4 or 8 or 16)
                if (pe.hasNumber) pop.setItem(N.P, pe.dict)
                d.setItem(N.POPUP, pop)
                register(pop)
                e.popup = Entry(pop, pop)
            }
            Kind.STAMP -> {
                val img = a.localImage ?: return
                d.setItem(N.SUBTYPE, N.STAMP)
                writeStamp(d, g, a.rect, img)
                e.local = img
            }
            Kind.HIGHLIGHT, Kind.UNDERLINE -> {
                d.setItem(N.SUBTYPE, if (a.kind == Kind.HIGHLIGHT) N.HIGHLIGHT else N.UNDERLINE)
                writeQuads(d, g, a.quads)
                writeMarkupAp(d, g, a.kind, a.quads, a.color, a.opacity, a.lineW)
            }
            else -> return
        }
        if (a.author.isNotEmpty()) d.setString(N.T, a.author)
        register(d)
        pe.entries.add(e)
        e.popup?.let { pe.entries.add(it) }
        pe.containerDirty = true
        byId[a.id] = Pair(pe, e)
    }

    /** 화면에 보내지 않고 읽기만(이미 화면 쪽은 따로 받음). */
    private fun loadAnnotsSilently(pe: PageEntry) {
        loadAnnots(pe.index)
    }

    private fun writeInk(d: COSDictionary, g: PageGeom, paths: Array<FloatArray>, color: Int, wUser: Float, opacity: Float, multiply: Boolean) {
        val ink = COSArray()
        val userPaths = ArrayList<FloatArray>()
        for (p in paths) {
            val u = g.pointsToUser(p)
            userPaths.add(u)
            ink.add(floatArr(*u))
        }
        d.setItem(N.INKLIST, ink)
        d.setItem(N.C, colorArr(color))
        val bs = COSDictionary()
        bs.setItem(N.W, COSFloat(roundF(wUser)))
        bs.setItem(N.S, N.S)
        d.setItem(N.BS, bs)
        if (opacity < 0.999f) d.setItem(N.CA, COSFloat(roundF(opacity))) else d.removeItem(N.CA)
        if (multiply) d.setItem(N.BM, N.MULTIPLY)
        val rect = inkRect(userPaths, wUser)
        d.setItem(N.RECT, floatArr(*rect))
        d.setItem(N.AP, apDict(ApBuilder.ink(userPaths, color, wUser, opacity, multiply, rect)))
    }

    private fun inkRect(userPaths: List<FloatArray>, w: Float): FloatArray {
        var l = Float.MAX_VALUE; var b = Float.MAX_VALUE; var r = -Float.MAX_VALUE; var t = -Float.MAX_VALUE
        for (p in userPaths) {
            var i = 0
            while (i + 1 < p.size) { l = min(l, p[i]); r = max(r, p[i]); b = min(b, p[i + 1]); t = max(t, p[i + 1]); i += 2 }
        }
        val pad = w / 2f + 1f
        return floatArrayOf(l - pad, b - pad, r + pad, t + pad)
    }

    private fun apDict(n: RawStream?): COSDictionary? {
        if (n == null) return null
        val ap = COSDictionary()
        ap.setItem(N.N_, n)
        return ap
    }

    private fun writeFreeText(d: COSDictionary, g: PageGeom, text: String, fsDisp: Float, color: Int, rectDisp: RectF) {
        val ur = userRect(g, rectDisp)
        d.setItem(N.RECT, floatArr(*ur))
        d.setString(N.CONTENTS, text)
        d.removeItem(N.RC)
        val fsUser = fsDisp * g.userPerDisp
        val r = Color.red(color) / 255f; val gg = Color.green(color) / 255f; val b = Color.blue(color) / 255f
        d.setString(N.DA, "/Helv ${Fmt.n(fsUser)} Tf ${Fmt.n(r)} ${Fmt.n(gg)} ${Fmt.n(b)} rg")
        d.setString(N.DS, String.format(Locale.US, "font: %spt sans-serif; color:#%06X", Fmt.n(fsUser), color and 0xFFFFFF))
        val bs = COSDictionary()
        bs.setItem(N.W, COSInteger.ZERO)
        d.setItem(N.BS, bs)
        // 상자 바탕색(/C)이 있으면 모양에도 함께 칠해요(다른 표준 PDF 앱에서도 같게 보이게)
        val ap = ApBuilder.freeText(g, text, fsDisp, color, rectDisp, ur, colorOf(d.getItem(N.C)))
        if (ap != null) d.setItem(N.AP, apDict(ap)) else d.removeItem(N.AP)
    }

    private fun writeStamp(d: COSDictionary, g: PageGeom, rectDisp: RectF, img: EncodedImage) {
        val ur = userRect(g, rectDisp)
        d.setItem(N.RECT, floatArr(*ur))
        val imgStream = RawStream(img.pdfBytes)
        imgStream.setItem(N.TYPE, N.XOBJECT)
        imgStream.setItem(N.SUBTYPE, N.IMAGE)
        imgStream.setInt(N.WIDTH, img.width)
        imgStream.setInt(N.HEIGHT, img.height)
        imgStream.setItem(N.COLORSPACE, if (img.gray) N.GRAY else N.RGB)
        imgStream.setInt(N.BPC, 8)
        imgStream.setItem(N.FILTER, if (img.isJpeg) N.DCT else N.FLATE)
        // 이미지의 왼쪽 아래(0,0) → 화면의 왼쪽 아래, (1,0) → 오른쪽 아래, (0,1) → 왼쪽 위
        val p = g.pointsToUser(floatArrayOf(rectDisp.left, rectDisp.bottom, rectDisp.right, rectDisp.bottom, rectDisp.left, rectDisp.top))
        val a = p[2] - p[0]; val b = p[3] - p[1]; val c = p[4] - p[0]; val dd = p[5] - p[1]
        val content = "q ${Fmt.n(a)} ${Fmt.n(b)} ${Fmt.n(c)} ${Fmt.n(dd)} ${Fmt.n(p[0])} ${Fmt.n(p[1])} cm /Im0 Do Q\n"
        val form = RawStream(content.toByteArray(Charsets.ISO_8859_1))
        form.setItem(N.TYPE, N.XOBJECT)
        form.setItem(N.SUBTYPE, N.FORM)
        form.setItem(N.BBOX, floatArr(*ur))
        val res = COSDictionary()
        val xo = COSDictionary()
        xo.setItem(N.IM0, imgStream)
        res.setItem(N.XOBJECT, xo)
        form.setItem(N.RESOURCES, res)
        d.setItem(N.AP, apDict(form))
    }

    private fun entryOf(id: Int): Pair<PageEntry, Entry>? = byId[id]

    private fun markChanged(pe: PageEntry, e: Entry) {
        val d = e.dict ?: return
        d.setString(N.M, nowString())
        val on = registry[d]
        if (on == null) {
            pe.containerDirty = true
        } else if (on.num >= 0 || on.written) {
            dirty.add(d)
        }
    }

    private fun remove(id: Int) {
        val (pe, e) = entryOf(id) ?: return
        val idx = pe.entries.indexOf(e)
        if (idx < 0) return
        pe.entries.removeAt(idx)
        e.popup?.let { pe.entries.remove(it) }
        removed[id] = idx
        pe.containerDirty = true
    }

    private fun restore(id: Int) {
        val (pe, e) = entryOf(id) ?: return
        if (pe.entries.contains(e)) return
        val idx = (removed.remove(id) ?: pe.entries.size).coerceIn(0, pe.entries.size)
        pe.entries.add(idx, e)
        e.popup?.let { if (!pe.entries.contains(it)) pe.entries.add(idx + 1, it) }
        pe.containerDirty = true
    }

    private fun inkPathsUser(d: COSDictionary): List<FloatArray> {
        val ink = deref(d.getItem(N.INKLIST)) as? COSArray ?: return emptyList()
        val out = ArrayList<FloatArray>()
        for (i in 0 until ink.size()) numArray(ink.get(i))?.let { if (it.size >= 2) out.add(it) }
        return out
    }

    private fun setColor(id: Int, color: Int) {
        val (pe, e) = entryOf(id) ?: return
        val d = e.dict ?: return
        val g = pe.geom
        when (e.kind) {
            Kind.INK -> {
                d.setItem(N.C, colorArr(color))
                val w = borderWidth(d)
                val ca = (deref(d.getItem(N.CA)) as? COSNumber)?.floatValue() ?: 1f
                val mul = ca < 0.999f || isMultiply(d)
                val paths = inkPathsUser(d)
                if (paths.isNotEmpty()) {
                    val rect = rectOf(d.getItem(N.RECT)) ?: inkRect(paths, w)
                    d.setItem(N.AP, apDict(ApBuilder.ink(paths, color, w, ca, mul, rect)))
                }
            }
            Kind.FREETEXT -> {
                val r = rectOf(d.getItem(N.RECT)) ?: return
                val rd = dispRect(g, r)
                val fsDisp = freeTextSize(d, apTextOf(d, r), isOurs(d)) / g.userPerDisp
                val text = textAt(d, N.CONTENTS) ?: ""
                writeFreeText(d, g, text, fsDisp, color, rd)
            }
            Kind.NOTE -> {
                d.setItem(N.C, colorArr(color))
                d.removeItem(N.AP)
            }
            Kind.HIGHLIGHT, Kind.UNDERLINE -> {
                val q = quadsDisp(d, g)
                if (q.isEmpty()) { d.setItem(N.C, colorArr(color)); d.removeItem(N.AP) }
                else {
                    val ca = (deref(d.getItem(N.CA)) as? COSNumber)?.floatValue() ?: 1f
                    writeMarkupAp(d, g, e.kind!!, q, color, ca, if (e.kind == Kind.UNDERLINE) ownLineW(d, g) else 0f)
                }
            }
            Kind.STRIKEOUT, Kind.SQUIGGLY -> {
                d.setItem(N.C, colorArr(color))
                d.removeItem(N.AP)
            }
            else -> return
        }
        markChanged(pe, e)
    }

    // ───────────────────────── 형광펜·밑줄 ─────────────────────────

    /** 이 앱이 그은 밑줄이면 선 굵기(display pt), 아니면 0 */
    private fun ownLineW(d: COSDictionary, g: PageGeom): Float {
        if (textAt(d, N.NM)?.startsWith("NotePlayer-") != true) return 0f
        val bs = dictAt(d, N.BS) ?: return 0f
        val w = (deref(bs.getItem(N.W)) as? COSNumber)?.floatValue() ?: return 0f
        return w / g.userPerDisp
    }

    /** QuadPoints를 display 좌표 네 점씩으로 */
    private fun quadsDisp(d: COSDictionary, g: PageGeom): Array<FloatArray> {
        val qp = numArray(d.getItem(N.QUADPOINTS)) ?: return emptyArray()
        val list = ArrayList<FloatArray>()
        var i = 0
        while (i + 8 <= qp.size) { list.add(g.pointsToDisp(qp.copyOfRange(i, i + 8))); i += 8 }
        return list.toTypedArray()
    }

    /** 띠마다 왼쪽 위·오른쪽 위·왼쪽 아래·오른쪽 아래(보이는 방향 기준) 차례로 QuadPoints를 써요(Acrobat·다른 표준 PDF 앱이 쓰는 차례). */
    private fun writeQuads(d: COSDictionary, g: PageGeom, quads: Array<FloatArray>) {
        val arr = COSArray()
        val r = RectF()
        for (q in quads) {
            Annot.quadRect(q, r)
            val u = g.pointsToUser(Annot.quadOf(r))
            for (v in u) arr.add(COSFloat(roundF(v)))
        }
        d.setItem(N.QUADPOINTS, arr)
    }

    /** 색·불투명도·모양(AP)·상자(Rect)를 써요. 띠 모양은 화면에 그리는 것과 같아요. */
    private fun writeMarkupAp(d: COSDictionary, g: PageGeom, kind: Kind, quads: Array<FloatArray>, color: Int, opacity: Float, lineW: Float) {
        d.setItem(N.C, colorArr(color))
        d.setItem(N.CA, COSFloat(roundF(opacity.coerceIn(0f, 1f))))
        if (kind == Kind.UNDERLINE && lineW > 0f) {
            val bs = COSDictionary()
            bs.setItem(N.W, COSFloat(roundF(lineW * g.userPerDisp)))
            bs.setItem(N.S, N.S)
            d.setItem(N.BS, bs)
        }
        var l = Float.MAX_VALUE; var b = Float.MAX_VALUE; var rr = -Float.MAX_VALUE; var t = -Float.MAX_VALUE
        for (q in quads) {
            val u = g.pointsToUser(q)
            var i = 0
            while (i + 1 < u.size) { l = min(l, u[i]); rr = max(rr, u[i]); b = min(b, u[i + 1]); t = max(t, u[i + 1]); i += 2 }
        }
        if (l > rr) return
        val rect = floatArrayOf(l, b, rr, t)
        d.setItem(N.RECT, floatArr(*rect))
        d.setItem(N.AP, apDict(ApBuilder.markup(g, kind, quads, color, opacity, lineW, rect)))
    }

    private fun setQuads(id: Int, quads: Array<FloatArray>) {
        val (pe, e) = entryOf(id) ?: return
        val d = e.dict ?: return
        val kind = e.kind ?: return
        if (kind != Kind.HIGHLIGHT && kind != Kind.UNDERLINE) return
        val g = pe.geom
        val color = colorOf(d.getItem(N.C)) ?: Color.YELLOW
        val ca = (deref(d.getItem(N.CA)) as? COSNumber)?.floatValue() ?: 1f
        val lw = if (kind == Kind.UNDERLINE) ownLineW(d, g) else 0f
        writeQuads(d, g, quads)
        writeMarkupAp(d, g, kind, quads, color, ca, lw)
        markChanged(pe, e)
    }

    private fun setAuthor(id: Int, author: String) {
        val (pe, e) = entryOf(id) ?: return
        val d = e.dict ?: return
        if (author.isEmpty()) d.removeItem(N.T) else d.setString(N.T, author)
        markChanged(pe, e)
    }

    // ───────────────────────── 글자 층 읽기(판례 미리 준비, AI 형광펜의 도움말) ─────────────────────────

    /** 쪽 글자 층의 글(없으면 ""). 스캔한 쪽은 보통 비어 있어요. */
    fun pageText(page: Int): String {
        val d = doc ?: return ""
        if (page !in pages.indices) return ""
        needPageDeep(page)
        return try {
            val st = PDFTextStripper()
            st.sortByPosition = true
            st.startPage = page + 1
            st.endPage = page + 1
            st.getText(d) ?: ""
        } catch (e: Throwable) {
            ""
        }
    }

    /** 글자 층의 글 조각과 자리(display pt에 가까운 값). [왼쪽, 위, 오른쪽, 아래] */
    class Word(val l: Float, val t: Float, val r: Float, val b: Float, val text: String)

    /**
     * 글자 층 한 쪽. words는 AI 형광펜 도움말에 쓰는 조각(예전과 같은 값이라 서버에 둔 답을 그대로 찾아요).
     * text와 boxes는 판례 번호 찾기용: 글자마다 [왼쪽, 위, 오른쪽, 아래](display pt, 쪽 회전·잘라 낸 상자까지 맞춤).
     * 낱말 사이·줄 끝에 넣은 빈칸과 줄바꿈은 자리가 NaN이에요.
     */
    class TextLayer(val words: List<Word>, val text: String, val boxes: FloatArray)

    private val layerCache = object : LinkedHashMap<Int, TextLayer>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, TextLayer>?) = size > 4
    }

    fun pageWords(page: Int): List<Word> = textLayer(page).words

    /** 글자 층을 읽기 전에 그 쪽의 /Contents·/Resources만 끝까지 풀어요(쪽 하나만큼만 메모리를 써요). */
    private fun needPageDeep(page: Int) {
        val p = lazy ?: return
        val pe = pages.getOrNull(page) ?: return
        try {
            p.needDeep(pe.dict.getItem(N.CONTENTS))
            p.needDeep(pe.dict.getItem(N.RESOURCES))
        } catch (e: Throwable) { }
    }

    fun textLayer(page: Int): TextLayer {
        layerCache[page]?.let { return it }
        val empty = TextLayer(emptyList(), "", FloatArray(0))
        val d = doc ?: return empty
        if (page !in pages.indices) return empty
        needPageDeep(page)
        val g = pages[page].geom
        val out = ArrayList<Word>()
        val sb = StringBuilder()
        var boxes = FloatArray(1024)
        fun put(c: Char, l: Float, t: Float, r: Float, b: Float) {
            val i = sb.length
            if ((i + 1) * 4 > boxes.size) boxes = boxes.copyOf(boxes.size * 2)
            sb.append(c)
            boxes[i * 4] = l; boxes[i * 4 + 1] = t; boxes[i * 4 + 2] = r; boxes[i * 4 + 3] = b
        }
        val pt = FloatArray(8)
        val res = try {
            val st = object : PDFTextStripper() {
                override fun writeString(text: String?, textPositions: MutableList<TextPosition>?) {
                    val tp = textPositions ?: return
                    if (tp.isEmpty() || text.isNullOrBlank()) return
                    var l = Float.MAX_VALUE; var t = Float.MAX_VALUE; var r = -Float.MAX_VALUE; var b = -Float.MAX_VALUE
                    for (p in tp) {
                        l = min(l, p.xDirAdj); r = max(r, p.xDirAdj + p.widthDirAdj)
                        t = min(t, p.yDirAdj - p.heightDir); b = max(b, p.yDirAdj)
                    }
                    out.add(Word(l, t, r, b, text))
                    // 글자마다 자리: 글자 그리는 행렬(잘라 낸 상자 기준)로 네 귀퉁이를 구해 화면 방향으로 바꿔요
                    for (p in tp) {
                        val u = p.unicode ?: continue
                        if (u.isEmpty()) continue
                        val m = p.textMatrix
                        val ox = m.translateX + g.llx; val oy = m.translateY + g.lly
                        var ax = m.scaleX; var ay = m.shearY
                        var cx = m.shearX; var cy = m.scaleY
                        val la = kotlin.math.hypot(ax, ay); val lc = kotlin.math.hypot(cx, cy)
                        if (la > 0f) { ax /= la; ay /= la } else { ax = 1f; ay = 0f }
                        val fs = if (lc > 0f) lc else max(1f, p.heightDir)
                        if (lc > 0f) { cx /= lc; cy /= lc } else { cx = 0f; cy = 1f }
                        val w = p.widthDirAdj
                        val asc = fs * 0.85f; val desc = fs * 0.15f
                        g.toDisp(ox - cx * desc, oy - cy * desc, pt, 0)
                        g.toDisp(ox + ax * w - cx * desc, oy + ay * w - cy * desc, pt, 2)
                        g.toDisp(ox + cx * asc, oy + cy * asc, pt, 4)
                        g.toDisp(ox + ax * w + cx * asc, oy + ay * w + cy * asc, pt, 6)
                        val bl = min(min(pt[0], pt[2]), min(pt[4], pt[6])); val br = max(max(pt[0], pt[2]), max(pt[4], pt[6]))
                        val bt = min(min(pt[1], pt[3]), min(pt[5], pt[7])); val bb = max(max(pt[1], pt[3]), max(pt[5], pt[7]))
                        for (ch in u) put(ch, bl, bt, br, bb)
                    }
                }

                override fun writeWordSeparator() {
                    super.writeWordSeparator()
                    put(' ', Float.NaN, Float.NaN, Float.NaN, Float.NaN)
                }

                override fun writeLineSeparator() {
                    super.writeLineSeparator()
                    put('\n', Float.NaN, Float.NaN, Float.NaN, Float.NaN)
                }
            }
            st.sortByPosition = true
            st.startPage = page + 1
            st.endPage = page + 1
            st.getText(d)
            TextLayer(out, sb.toString(), boxes.copyOf(sb.length * 4))
        } catch (e: Throwable) {
            TextLayer(out, "", FloatArray(0))
        }
        layerCache[page] = res
        return res
    }

    private fun setPaths(id: Int, paths: Array<FloatArray>) {
        val (pe, e) = entryOf(id) ?: return
        val d = e.dict ?: return
        if (e.kind != Kind.INK) return
        val g = pe.geom
        val color = colorOf(d.getItem(N.C)) ?: Color.BLACK
        val w = borderWidth(d)
        val ca = (deref(d.getItem(N.CA)) as? COSNumber)?.floatValue() ?: 1f
        val mul = ca < 0.999f || isMultiply(d)
        val ink = COSArray()
        val userPaths = ArrayList<FloatArray>()
        for (p in paths) {
            val u = g.pointsToUser(p)
            userPaths.add(u)
            ink.add(floatArr(*u))
        }
        d.setItem(N.INKLIST, ink)
        if (userPaths.isNotEmpty()) {
            val rect = inkRect(userPaths, w)
            d.setItem(N.RECT, floatArr(*rect))
            d.setItem(N.AP, apDict(ApBuilder.ink(userPaths, color, w, ca, mul, rect)))
        }
        markChanged(pe, e)
    }

    private fun shiftArray(d: COSDictionary, name: COSName, du: Float, dv: Float) {
        val v = numArray(d.getItem(name)) ?: return
        var i = 0
        while (i + 1 < v.size) { v[i] += du; v[i + 1] += dv; i += 2 }
        d.setItem(name, floatArr(*v))
    }

    private fun move(id: Int, dx: Float, dy: Float) {
        val (pe, e) = entryOf(id) ?: return
        val d = e.dict ?: return
        val g = pe.geom
        val a = FloatArray(2); val b = FloatArray(2)
        g.toUser(0f, 0f, a); g.toUser(dx, dy, b)
        val du = b[0] - a[0]; val dv = b[1] - a[1]
        shiftArray(d, N.RECT, du, dv)
        val ink = deref(d.getItem(N.INKLIST)) as? COSArray
        if (ink != null) {
            val n = COSArray()
            for (i in 0 until ink.size()) {
                val p = numArray(ink.get(i)) ?: continue
                var k = 0
                while (k + 1 < p.size) { p[k] += du; p[k + 1] += dv; k += 2 }
                n.add(floatArr(*p))
            }
            d.setItem(N.INKLIST, n)
        }
        for (nm in listOf(N.QUADPOINTS, N.L, N.VERTICES, N.CL)) {
            if (d.getItem(nm) != null) shiftArray(d, nm, du, dv)
        }
        markChanged(pe, e)
        e.popup?.dict?.let { pd ->
            shiftArray(pd, N.RECT, du, dv)
            markChanged(pe, e.popup!!)
        }
    }

    private fun setRect(id: Int, rect: RectF) {
        val (pe, e) = entryOf(id) ?: return
        val d = e.dict ?: return
        d.setItem(N.RECT, floatArr(*userRect(pe.geom, rect)))
        markChanged(pe, e)
    }

    private fun setText(id: Int, text: String, rect: RectF?) {
        val (pe, e) = entryOf(id) ?: return
        val d = e.dict ?: return
        val g = pe.geom
        when (e.kind) {
            Kind.NOTE -> d.setString(N.CONTENTS, text)
            Kind.FREETEXT -> {
                val ur = rectOf(d.getItem(N.RECT))
                val r = rect ?: ur?.let { dispRect(g, it) } ?: return
                val ap = if (ur != null) apTextOf(d, ur) else null
                val fs = freeTextSize(d, ap, isOurs(d)) / g.userPerDisp
                writeFreeText(d, g, text, fs, freeTextColor(d, ap), r)
            }
            else -> return
        }
        markChanged(pe, e)
    }

    // ───────────────────────── 저장 ─────────────────────────

    fun hasChanges(): Boolean = dirty.isNotEmpty() || pages.any { it.containerDirty }

    /** 바뀐 것을 파일 끝에 붙여요. 실패하면 false. */
    fun saveNow(): Boolean {
        if (readOnlyReason != null) return false
        if (!hasChanges()) return true
        val origKey = "orig:$key"
        if (!prefs.contains(origKey)) prefs.edit().putLong(origKey, fileLength).commit()
        ensureBackup(prefs.getLong(origKey, fileLength))

        val toWrite: MutableSet<COSBase> = Collections.newSetFromMap(IdentityHashMap())
        toWrite.addAll(dirty)
        val containerPages = ArrayList<PageEntry>()
        for (pe in pages) {
            if (!pe.containerDirty) continue
            val arr = COSArray()
            for (e in pe.entries) arr.add(e.raw)
            val ref = pe.annotsArrayRef
            if (ref != null) {
                registry[arr] = ref
                toWrite.add(arr)
            } else if (pe.hasNumber) {
                pe.dict.setItem(N.ANNOTS, arr)
                toWrite.add(pe.dict)
            } else {
                continue
            }
            containerPages.add(pe)
        }

        val start = fileLength
        val w = IncWriter(start)
        val bytes: ByteArray
        try {
            bytes = w.build(toWrite)
        } catch (e: Exception) {
            onStatus("필기를 저장하지 못했어요(파일 만들기 오류). 앱을 닫지 말고 잠시 뒤 다시 해 보세요.")
            return false
        }
        try {
            appendBytes(bytes, start)
        } catch (e: ChangedOutsideException) {
            onStatus("다른 앱이 이 파일을 바꿔서 이어 쓰지 않았어요. 탭을 닫았다가 다시 열면 바뀐 내용이 보여요.")
            readOnlyReason = "다른 앱이 이 파일을 바꿨어요. 탭을 닫았다가 다시 열어 주세요."
            return false
        } catch (e: SecurityException) {
            readOnlyReason = "이 파일에는 쓰기 권한이 없어서 필기를 저장할 수 없어요."
            onStatus(readOnlyReason!!)
            return false
        } catch (e: Exception) {
            onStatus("필기를 저장하지 못했어요: ${e.message ?: "알 수 없는 오류"}")
            return false
        }
        for (o in w.writtenNow) registry[o]?.written = true
        dirty.clear()
        for (pe in containerPages) pe.containerDirty = false
        prevXref = w.xrefOffset
        fileLength = start + bytes.size
        lastSaveAt = System.currentTimeMillis()
        savedInSession = true
        return true
    }

    private fun appendBytes(data: ByteArray, expectedStart: Long) {
        val pendKey = "pending:$key"
        prefs.edit().putLong(pendKey, expectedStart).commit()
        var done = false
        try {
            val p = ctx.contentResolver.openFileDescriptor(uri, "rw")
            if (p != null) {
                p.use { pp ->
                    FileOutputStream(pp.fileDescriptor).channel.use { ch ->
                        if (ch.size() != expectedStart) throw ChangedOutsideException()
                        val bb = ByteBuffer.wrap(data)
                        var pos = expectedStart
                        while (bb.hasRemaining()) pos += ch.write(bb, pos)
                        ch.force(true)
                    }
                    fileMtime = try { Os.fstat(pp.fileDescriptor).st_mtime } catch (e: Exception) { 0L }
                }
                done = true
            }
        } catch (e: ChangedOutsideException) {
            prefs.edit().remove(pendKey).commit()
            throw e
        } catch (e: IllegalArgumentException) {
            // "rw"를 못 쓰는 곳이면 아래에서 덧붙이기("wa")로
        } catch (e: UnsupportedOperationException) {
        } catch (e: java.io.FileNotFoundException) {
        }
        if (!done) {
            val p = ctx.contentResolver.openFileDescriptor(uri, "wa") ?: throw IOException("파일을 쓸 수 없어요.")
            p.use { pp ->
                FileOutputStream(pp.fileDescriptor).channel.use { ch ->
                    if (ch.size() != expectedStart) {
                        prefs.edit().remove(pendKey).commit()
                        throw ChangedOutsideException()
                    }
                    val bb = ByteBuffer.wrap(data)
                    while (bb.hasRemaining()) ch.write(bb)
                    ch.force(true)
                }
                fileMtime = try { Os.fstat(pp.fileDescriptor).st_mtime } catch (e: Exception) { 0L }
            }
        }
        prefs.edit().remove(pendKey).commit()
    }

    /** 지난번에 붙이다 꺼졌으면(표시가 남아 있으면) 붙이던 부분을 잘라 원래대로 돌려요. */
    private fun recoverPendingAppend() {
        val pendKey = "pending:$key"
        if (!prefs.contains(pendKey)) return
        val start = prefs.getLong(pendKey, -1L)
        try {
            ctx.contentResolver.openFileDescriptor(uri, "rw")?.use { pp ->
                FileOutputStream(pp.fileDescriptor).channel.use { ch ->
                    val size = ch.size()
                    if (start in 1 until size) {
                        val n = min(2048L, size - start).toInt()
                        val tail = ByteArray(n)
                        val inCh = FileInputStream(pp.fileDescriptor).channel
                        val bb = ByteBuffer.wrap(tail)
                        var p = size - n
                        while (bb.hasRemaining()) { val r = inCh.read(bb, p); if (r <= 0) break; p += r }
                        val s = String(tail, Charsets.ISO_8859_1)
                        val m = Regex("startxref\\s+(\\d+)\\s+%%EOF\\s*$").find(s)
                        val ok = m != null && (m.groupValues[1].toLongOrNull() ?: 0L) >= start
                        if (!ok) ch.truncate(start)
                    }
                }
            }
            prefs.edit().remove(pendKey).commit()
        } catch (e: Exception) {
            // 고치지 못하면 표시는 남겨 두고 다음에 다시 해 봐요
        }
    }

    private val backupDirName get() = if (BuildConfig.IS_PUBLIC) "LawPlayer 원본" else "NotePlayer 원본"

    /** 처음 고치기 전 원본을 '다운로드/LawPlayer 원본'(개인용은 'NotePlayer 원본') 폴더에 한 번 남겨요.
     * 같은 책인지는 파일 이름과 처음 크기로 가려요. 예전에는 파일 주소로 세서, 같은 책을 다른 길로 열면
     * 원본이 '(1)', '(2)'로 또 남았어요. 그 폴더에 같은 이름의 원본이 이미 있으면 새로 남기지 않아요. */
    private fun ensureBackup(origLen: Long) {
        val bkKey = "backup:$displayName|$origLen"
        if (prefs.getBoolean(bkKey, false) || prefs.getBoolean("backup:$key", false)) return
        val ch = channel ?: return
        val base = displayName.removeSuffix(".pdf").removeSuffix(".PDF")
        val name = "$base (고치기 전).pdf"
        if (backupExists(name)) {
            prefs.edit().putBoolean(bkKey, true).commit()
            return
        }
        val dirName = backupDirName
        onStatus("처음 저장이라 원본을 '다운로드/$dirName' 폴더에 따로 남기는 중이에요.")
        try {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, "application/pdf")
                put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/$dirName")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val cr = ctx.contentResolver
            val out = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: throw IOException("no uri")
            cr.openOutputStream(out)?.use { os ->
                val buf = ByteBuffer.allocate(1024 * 1024)
                var pos = 0L
                while (pos < origLen) {
                    buf.clear()
                    val want = min(buf.capacity().toLong(), origLen - pos).toInt()
                    buf.limit(want)
                    val r = ch.read(buf, pos)
                    if (r <= 0) break
                    os.write(buf.array(), 0, r)
                    pos += r
                }
                if (pos != origLen) throw IOException("short copy")
            } ?: throw IOException("no stream")
            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            cr.update(out, values, null, null)
            prefs.edit().putBoolean(bkKey, true).commit()
            onStatus("원본을 '다운로드/$dirName' 폴더에 남겼어요.")
        } catch (e: Exception) {
            onStatus("원본을 따로 남기지 못했어요(저장 공간을 확인해 주세요). 필기는 원본 뒤에 덧붙여 저장해요.")
        }
    }

    /** 원본 백업 폴더에 이 이름의 원본이 이미 있는지. 이 앱이 남긴 파일만 보여요(권한 없이 볼 수 있는 것).
     * 못 보면 없는 것으로 보고 남겨요(원본을 못 남기는 것보다 하나 더 남는 쪽이 안전해요). */
    private fun backupExists(name: String): Boolean = try {
        ctx.contentResolver.query(
            MediaStore.Downloads.EXTERNAL_CONTENT_URI,
            arrayOf(MediaStore.MediaColumns.DISPLAY_NAME),
            "${MediaStore.MediaColumns.DISPLAY_NAME}=? AND ${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?",
            arrayOf(name, Environment.DIRECTORY_DOWNLOADS + "/$backupDirName%"),
            null
        )?.use { it.count > 0 } ?: false
    } catch (e: Exception) {
        false
    }

    enum class OutsideChange { NONE, RELOAD, PROTECT }

    /** 다른 앱이 파일을 바꿨는지 확인해요.
     * - 파일 크기가 줄었거나 직전 저장 직후 되돌아간 경우(예: 다른 표준 PDF 앱이 옛 복사본으로 덮어쓴 때)에는 PROTECT를 돌려줘
     * 현재 화면의 필기를 날리지 않게 보호해요. */
    fun outsideState(): OutsideChange {
        return try {
            ctx.contentResolver.openFileDescriptor(uri, "r")?.use { p ->
                val st = Os.fstat(p.fileDescriptor)
                val sizeChanged = st.st_size != fileLength
                val mtimeChanged = fileMtime != 0L && st.st_mtime != fileMtime
                if (!sizeChanged && !mtimeChanged) return@use OutsideChange.NONE
                val recentSave = savedInSession && (System.currentTimeMillis() - lastSaveAt) < 10_000L
                if (!sizeChanged && recentSave) {
                    fileMtime = st.st_mtime
                    return@use OutsideChange.NONE
                }
                if (savedInSession && (st.st_size < fileLength || (recentSave && st.st_size <= fileLength))) {
                    return@use OutsideChange.PROTECT
                }
                OutsideChange.RELOAD
            } ?: OutsideChange.NONE
        } catch (e: Exception) {
            OutsideChange.NONE
        }
    }

    /** 다른 앱이 파일을 바꿨는지 */
    fun changedOutside(): Boolean = outsideState() != OutsideChange.NONE

    /** /Annots 항목이 있는 쪽 번호 목록(주석 없는 쪽은 열지 않아 대용량 PDF에서도 빨라요) */
    fun pagesWithAnnots(): List<Int> {
        val out = ArrayList<Int>()
        for (pe in pages) {
            if (pe.loaded) {
                if (pe.entries.isNotEmpty()) out.add(pe.index)
            } else if (pe.dict.getItem(N.ANNOTS) != null) {
                out.add(pe.index)
            }
        }
        return out
    }

    /** PDF 원본 목차(Outlines/TOC) 안전 추출 (최대 500항목, 깊이 0–3, LazyPdfParser 호환) */
    fun extractOutline(): List<OutlineItem> {
        val d = doc ?: return emptyList()
        val out = ArrayList<OutlineItem>()
        try {
            val catalog = deref(d.document.trailer.getItem(N.ROOT)) as? COSDictionary ?: return emptyList()
            val outlines = dictAt(catalog, COSName.OUTLINES) ?: return emptyList()
            val pageMap = IdentityHashMap<COSDictionary, Int>(pages.size * 2)
            for (pe in pages) pageMap[pe.dict] = pe.index
            val destsDict = dictAt(catalog, COSName.DESTS)

            fun resolveDestPage(rawDest: COSBase?): Int {
                var v = deref(rawDest) ?: return -1
                if (v is COSName && destsDict != null) {
                    v = deref(destsDict.getItem(v)) ?: return -1
                } else if (v is COSString && destsDict != null) {
                    v = deref(destsDict.getItem(COSName.getPDFName(v.string))) ?: return -1
                }
                if (v is COSDictionary) v = deref(v.getItem(COSName.D)) ?: return -1
                if (v is COSArray && v.size() > 0) {
                    val p0 = deref(v.get(0))
                    if (p0 is COSDictionary) return pageMap[p0] ?: -1
                    if (p0 is COSNumber) {
                        val idx = p0.intValue()
                        if (idx in pages.indices) return idx
                    }
                }
                return -1
            }

            val seen = Collections.newSetFromMap(IdentityHashMap<COSDictionary, Boolean>())
            fun walk(first: COSDictionary?, depth: Int) {
                if (first == null || depth > 3 || out.size >= 500) return
                var cur: COSDictionary? = first
                while (cur != null && out.size < 500) {
                    if (!seen.add(cur)) break
                    val title = textAt(cur, COSName.TITLE)?.replace(Regex("\\s+"), " ")?.trim().orEmpty()
                    var dest = cur.getItem(COSName.DEST)
                    if (dest == null) {
                        val act = dictAt(cur, COSName.A)
                        if (act != null && nameAt(act, COSName.S) == "GoTo") dest = act.getItem(COSName.D)
                    }
                    val pageIdx = resolveDestPage(dest)
                    if (title.isNotEmpty() && pageIdx in pages.indices) {
                        out.add(OutlineItem(title, pageIdx, depth))
                    }
                    if (depth < 3 && out.size < 500) {
                        walk(dictAt(cur, COSName.FIRST), depth + 1)
                    }
                    cur = dictAt(cur, COSName.NEXT)
                }
            }
            walk(dictAt(outlines, COSName.FIRST), 0)
        } catch (_: Throwable) {
        }
        return out
    }

    fun close() {
        try { doc?.close() } catch (e: Exception) { }
        // 스트림을 담아 둔 임시 파일(앱 캐시)을 지워요. 안 닫으면 캐시 폴더에 남아요.
        try { scratch?.close() } catch (e: Exception) { }
        try { pfd?.close() } catch (e: Exception) { }
        doc = null
        pfd = null
        channel = null
        lazy = null
        scratch = null
    }

    // ───────────────────────── 덧붙일 바이트 만들기 ─────────────────────────

    private inner class IncWriter(private val start: Long) {
        val out = PdfOut()
        val writtenNow: MutableSet<COSBase> = Collections.newSetFromMap(IdentityHashMap())
        private val queued: MutableSet<COSBase> = Collections.newSetFromMap(IdentityHashMap())
        private val queue = ArrayDeque<COSBase>()
        private val offsets = TreeMap<Long, Pair<Long, Int>>()
        var xrefOffset = 0L

        fun build(objs: Set<COSBase>): ByteArray {
            out.s("\n")
            for (o in objs) enqueue(o)
            while (queue.isNotEmpty()) {
                val o = queue.removeFirst()
                val on = registry[o]!!
                if (on.num < 0) on.num = nextNum++
                offsets[on.num] = Pair(start + out.size, on.gen)
                out.s("${on.num} ${on.gen} obj\n")
                writeTop(o)
                out.s("\nendobj\n")
                writtenNow.add(o)
            }
            xrefOffset = start + out.size
            if (!xrefIsStream) writeXrefTable() else writeXrefStream()
            return out.bytes()
        }

        private fun enqueue(o: COSBase) {
            if (o in queued) return
            queued.add(o)
            if (!registry.containsKey(o)) registry[o] = ObjNum(-1, 0)
            queue.addLast(o)
        }

        private fun ref(o: COSBase) {
            var on = registry[o]
            if (on == null) {
                on = ObjNum(-1, 0)
                registry[o] = on
            }
            if (on.num < 0) on.num = nextNum++
            if (!on.written && o !in queued) enqueue(o)
            out.s("${on.num} ${on.gen} R")
        }

        private fun writeTop(o: COSBase) {
            when (o) {
                is RawStream -> {
                    writeDict(o, skipLength = true, extraLength = o.data.size.toLong())
                    out.s("\nstream\r\n").b(o.data).s("\r\nendstream")
                }
                is COSStream -> {
                    val data = o.createRawInputStream().use { it.readBytes() }
                    writeDict(o, skipLength = true, extraLength = data.size.toLong())
                    out.s("\nstream\r\n").b(data).s("\r\nendstream")
                }
                is COSDictionary -> writeDict(o, false, -1)
                is COSArray -> writeArray(o)
                else -> writeValue(o)
            }
        }

        private fun writeDict(d: COSDictionary, skipLength: Boolean, extraLength: Long) {
            out.s("<<")
            for ((k, v) in d.entrySet()) {
                if (skipLength && k == N.LENGTH) continue
                if (v == null) continue
                out.s(" ")
                writeName(k.name)
                out.s(" ")
                writeValue(v)
            }
            if (extraLength >= 0) out.s(" /Length $extraLength")
            out.s(" >>")
        }

        private fun writeArray(a: COSArray) {
            out.s("[")
            for (i in 0 until a.size()) {
                if (i > 0) out.s(" ")
                writeValue(a.get(i))
            }
            out.s("]")
        }

        private fun writeValue(v: COSBase?) {
            when (v) {
                null, is COSNull -> out.s("null")
                is COSObject -> out.s("${v.objectNumber} ${v.generationNumber} R")
                is COSBoolean -> out.s(if (v.value) "true" else "false")
                is COSInteger -> out.s(v.longValue().toString())
                is COSFloat -> out.s(Fmt.n(v.doubleValue()))
                is COSNumber -> out.s(Fmt.n(v.doubleValue()))
                is COSName -> writeName(v.name)
                is COSString -> {
                    out.s("<")
                    val hex = "0123456789ABCDEF"
                    val sb = StringBuilder(v.bytes.size * 2)
                    for (b in v.bytes) { val x = b.toInt() and 0xff; sb.append(hex[x shr 4]); sb.append(hex[x and 15]) }
                    out.s(sb.toString())
                    out.s(">")
                }
                is RawStream, is COSStream -> ref(v)
                is COSDictionary -> if (registry.containsKey(v)) ref(v) else writeDict(v, false, -1)
                is COSArray -> if (registry.containsKey(v)) ref(v) else writeArray(v)
                else -> out.s("null")
            }
        }

        private fun writeName(name: String) {
            out.s("/")
            val bytes = name.toByteArray(Charsets.UTF_8)
            val sb = StringBuilder()
            for (b in bytes) {
                val c = b.toInt() and 0xff
                if (c in 33..126 && "#()<>[]{}/%".indexOf(c.toChar()) < 0) sb.append(c.toChar())
                else sb.append(String.format(Locale.US, "#%02X", c))
            }
            out.s(sb.toString())
        }

        private fun trailerKeys() {
            rootRef?.let { out.s(" /Root "); writeValue(it) }
            infoRef?.let { if (it !is COSNull) { out.s(" /Info "); writeValue(it) } }
            idRef?.let { raw ->
                if (raw !is COSNull) {
                    val arr = deref(raw) as? COSArray
                    val first = if (arr != null && arr.size() >= 1) deref(arr.get(0)) as? COSString else null
                    if (first != null) {
                        val u = UUID.randomUUID()
                        val mod = ByteArray(16)
                        val hi = u.mostSignificantBits; val lo = u.leastSignificantBits
                        for (i in 0 until 8) {
                            mod[i] = ((hi ushr (56 - i * 8)) and 0xff).toByte()
                            mod[i + 8] = ((lo ushr (56 - i * 8)) and 0xff).toByte()
                        }
                        out.s(" /ID [")
                        writeValue(first)
                        out.s(" ")
                        writeValue(COSString(mod))
                        out.s("]")
                    } else {
                        out.s(" /ID ")
                        writeValue(raw)
                    }
                }
            }
        }

        private fun writeXrefTable() {
            out.s("xref\n")
            val nums = offsets.keys.toList()
            var i = 0
            while (i < nums.size) {
                var j = i
                while (j + 1 < nums.size && nums[j + 1] == nums[j] + 1) j++
                out.s("${nums[i]} ${j - i + 1}\n")
                for (k in i..j) {
                    val (off, gen) = offsets[nums[k]]!!
                    out.s(String.format(Locale.US, "%010d %05d n\r\n", off, gen))
                }
                i = j + 1
            }
            out.s("trailer\n<< /Size $nextNum /Prev $prevXref")
            trailerKeys()
            out.s(" >>\nstartxref\n$xrefOffset\n%%EOF\n")
        }

        private fun writeXrefStream() {
            val xnum = nextNum++
            offsets[xnum] = Pair(xrefOffset, 0)
            val maxOff = offsets.values.maxOf { it.first }
            var w = 1
            while (w < 8 && maxOff >= (1L shl (8 * w))) w++
            w = max(w, 4)
            val nums = offsets.keys.toList()
            val index = StringBuilder()
            val rows = java.io.ByteArrayOutputStream()
            var i = 0
            while (i < nums.size) {
                var j = i
                while (j + 1 < nums.size && nums[j + 1] == nums[j] + 1) j++
                index.append("${nums[i]} ${j - i + 1} ")
                for (k in i..j) {
                    val (off, gen) = offsets[nums[k]]!!
                    rows.write(1)
                    for (b in w - 1 downTo 0) rows.write(((off shr (8 * b)) and 0xff).toInt())
                    rows.write((gen shr 8) and 0xff)
                    rows.write(gen and 0xff)
                }
                i = j + 1
            }
            val data = rows.toByteArray()
            out.s("$xnum 0 obj\n<< /Type /XRef /Size $nextNum /Index [${index.toString().trim()}] /W [1 $w 2] /Prev $prevXref")
            trailerKeys()
            out.s(" /Length ${data.size} >>\nstream\r\n").b(data).s("\r\nendstream\nendobj\nstartxref\n$xrefOffset\n%%EOF\n")
        }
    }
}

/** 그림 모양 만들기(appearance stream). 모든 좌표는 PDF user 좌표. */
object ApBuilder {
    private fun gs(opacity: Float, multiply: Boolean): COSDictionary {
        val g = COSDictionary()
        g.setItem(N.TYPE, N.EXT_G_STATE)
        g.setItem(N.CA, COSFloat(opacity))
        g.setItem(N.ca, COSFloat(opacity))
        g.setItem(N.BM, if (multiply) N.MULTIPLY else N.NORMAL)
        return g
    }

    private fun form(content: String, bbox: FloatArray, res: COSDictionary?): RawStream {
        val raw = content.toByteArray(Charsets.ISO_8859_1)
        val packed = if (raw.size > 512) Fmt.deflate(raw) else null
        val s = RawStream(packed ?: raw)
        s.setItem(N.TYPE, N.XOBJECT)
        s.setItem(N.SUBTYPE, N.FORM)
        s.setInt(N.FORM_TYPE, 1)
        val bb = COSArray()
        for (v in bbox) bb.add(COSFloat(v))
        s.setItem(N.BBOX, bb)
        val mat = COSArray()
        for (v in floatArrayOf(1f, 0f, 0f, 1f, 0f, 0f)) mat.add(COSFloat(v))
        s.setItem(N.MATRIX, mat)
        if (res != null) s.setItem(N.RESOURCES, res)
        if (packed != null) s.setItem(N.FILTER, N.FLATE)
        return s
    }

    private fun rgb(c: Int) = "${Fmt.n(Color.red(c) / 255f)} ${Fmt.n(Color.green(c) / 255f)} ${Fmt.n(Color.blue(c) / 255f)}"

    /** 펜 선: 화면과 같은 부드럽게 하기(2차 곡선 → 3차 곡선으로 바꿔 씀) */
    fun ink(paths: List<FloatArray>, color: Int, w: Float, opacity: Float, multiply: Boolean, rect: FloatArray): RawStream {
        val sb = StringBuilder()
        sb.append("/GS0 gs\n").append(rgb(color)).append(" RG\n").append(Fmt.n(w)).append(" w\n1 J\n1 j\n")
        for (p in paths) appendSmooth(sb, p)
        sb.append("S\n")
        val res = COSDictionary()
        val ext = COSDictionary()
        ext.setItem(N.GS0, gs(opacity, multiply))
        res.setItem(N.EXT_G_STATE, ext)
        return form(sb.toString(), rect, res)
    }

    /**
     * 형광펜(곱하기로 겹쳐 글자는 검게 남음)·밑줄(띠 아래쪽 선). quads는 display 좌표, 쪽이 돌아가 있어도 보이는 모양 그대로.
     */
    fun markup(g: PageGeom, kind: Kind, quads: Array<FloatArray>, color: Int, opacity: Float, lineW: Float, rect: FloatArray): RawStream {
        val sb = StringBuilder()
        sb.append("q\n/GS0 gs\n").append(rgb(color)).append(" rg\n")
        val u = FloatArray(2)
        val r = RectF()
        val ur = RectF()
        val pct = AppSet.hlRoundNow
        for (q in quads) {
            // 형광펜: 화면과 같은 둥근 모서리(QuadPoints는 네모 그대로 두고 그림 모양만 둥글게)
            if (kind == Kind.HIGHLIGHT) {
                val rad = Annot.roundRectOf(q, pct, r)
                if (rad != null && rad > 0f) { appendRoundRect(sb, g, r, rad, u); continue }
            }
            val pts: FloatArray = if (kind == Kind.UNDERLINE) {
                Annot.quadRect(q, r)
                Annot.underlineRect(r.left, r.top, r.right, r.bottom, lineW, ur)
                floatArrayOf(ur.left, ur.top, ur.right, ur.top, ur.right, ur.bottom, ur.left, ur.bottom)
            } else Annot.orderedQuad(q)
            for (k in 0 until 4) {
                g.toUser(pts[2 * k], pts[2 * k + 1], u)
                sb.append(Fmt.n(u[0])).append(' ').append(Fmt.n(u[1])).append(if (k == 0) " m\n" else " l\n")
            }
            sb.append("h\n")
        }
        sb.append("f\nQ\n")
        val res = COSDictionary()
        val ext = COSDictionary()
        ext.setItem(N.GS0, gs(opacity, kind == Kind.HIGHLIGHT))
        res.setItem(N.EXT_G_STATE, ext)
        return form(sb.toString(), rect, res)
    }

    /**
     * 모서리가 둥근 네모(display 좌표 rect, 반지름 rad)를 PDF 그리기 명령으로. 네 귀퉁이는 4분의 1 원을 3차 곡선으로 그려요.
     * 점을 하나씩 사용자 좌표로 바꿔서(쪽 돌림 포함) 다른 앱에서도 화면과 같은 모양이에요.
     */
    private fun appendRoundRect(sb: StringBuilder, g: PageGeom, rect: RectF, rad: Float, u: FloatArray) {
        val k = 0.5523f * rad
        val l = rect.left; val t = rect.top; val r = rect.right; val b = rect.bottom
        fun pt(x: Float, y: Float) { g.toUser(x, y, u); sb.append(Fmt.n(u[0])).append(' ').append(Fmt.n(u[1])) }
        fun move(x: Float, y: Float) { pt(x, y); sb.append(" m\n") }
        fun line(x: Float, y: Float) { pt(x, y); sb.append(" l\n") }
        fun curve(x1: Float, y1: Float, x2: Float, y2: Float, x3: Float, y3: Float) {
            pt(x1, y1); sb.append(' '); pt(x2, y2); sb.append(' '); pt(x3, y3); sb.append(" c\n")
        }
        move(l + rad, t)
        line(r - rad, t)
        curve(r - rad + k, t, r, t + rad - k, r, t + rad)
        line(r, b - rad)
        curve(r, b - rad + k, r - rad + k, b, r - rad, b)
        line(l + rad, b)
        curve(l + rad - k, b, l, b - rad + k, l, b - rad)
        line(l, t + rad)
        curve(l, t + rad - k, l + rad - k, t, l + rad, t)
        sb.append("h\n")
    }

    private fun appendSmooth(sb: StringBuilder, p: FloatArray) {
        val n = p.size / 2
        if (n == 0) return
        sb.append(Fmt.n(p[0])).append(' ').append(Fmt.n(p[1])).append(" m\n")
        if (n == 1) {
            sb.append(Fmt.n(p[0] + 0.01f)).append(' ').append(Fmt.n(p[1])).append(" l\n")
            return
        }
        if (n == 2) {
            sb.append(Fmt.n(p[2])).append(' ').append(Fmt.n(p[3])).append(" l\n")
            return
        }
        var cx = p[0]; var cy = p[1]
        for (i in 1 until n - 1) {
            val qx = p[2 * i]; val qy = p[2 * i + 1]
            val ex = (qx + p[2 * i + 2]) / 2f; val ey = (qy + p[2 * i + 3]) / 2f
            val c1x = cx + 2f / 3f * (qx - cx); val c1y = cy + 2f / 3f * (qy - cy)
            val c2x = ex + 2f / 3f * (qx - ex); val c2y = ey + 2f / 3f * (qy - ey)
            sb.append(Fmt.n(c1x)).append(' ').append(Fmt.n(c1y)).append(' ')
                .append(Fmt.n(c2x)).append(' ').append(Fmt.n(c2y)).append(' ')
                .append(Fmt.n(ex)).append(' ').append(Fmt.n(ey)).append(" c\n")
            cx = ex; cy = ey
        }
        sb.append(Fmt.n(p[2 * n - 2])).append(' ').append(Fmt.n(p[2 * n - 1])).append(" l\n")
    }

    /**
     * 글상자: 글자 모양을 선으로 바꿔 그려 넣어요(한글 글꼴을 PDF에 넣지 않아도 다른 앱에서 보이게).
     * 안드로이드 14보다 오래된 기기에서는 모양 없이 글만 저장해요(다른 앱이 스스로 그림).
     */
    fun freeText(g: PageGeom, text: String, fsDisp: Float, color: Int, rectDisp: RectF, userRect: FloatArray,
                 fill: Int? = null): RawStream? {
        if (Build.VERSION.SDK_INT < 34) return null
        return freeText34(g, text, fsDisp, color, rectDisp, userRect, fill)
    }

    @TargetApi(34)
    private fun freeText34(g: PageGeom, text: String, fsDisp: Float, color: Int, rectDisp: RectF,
                           userRect: FloatArray, fill: Int?): RawStream {
        val paint = TextLayout.newPaint(fsDisp)
        val pad = TextLayout.pad(fsDisp)
        val asc = TextLayout.ascent(fsDisp)
        val lh = TextLayout.lineHeight(fsDisp)
        val sb = StringBuilder()
        if (fill != null) {
            sb.append(rgb(fill)).append(" rg\n")
            sb.append(Fmt.n(userRect[0])).append(' ').append(Fmt.n(userRect[1])).append(' ')
                .append(Fmt.n(userRect[2] - userRect[0])).append(' ').append(Fmt.n(userRect[3] - userRect[1]))
                .append(" re f\n")
        }
        sb.append(rgb(color)).append(" rg\n")
        val lines = text.split('\n')
        val pts = FloatArray(8)
        val u = FloatArray(2)
        fun pt(x: Float, y: Float) { g.toUser(x, y, u); sb.append(Fmt.n(u[0])).append(' ').append(Fmt.n(u[1])) }
        var any = false
        for ((i, ln) in lines.withIndex()) {
            if (ln.isEmpty()) continue
            val path = Path()
            paint.getTextPath(ln, 0, ln.length, rectDisp.left + pad, rectDisp.top + pad + asc + i * lh, path)
            val it = path.pathIterator
            while (it.hasNext()) {
                when (it.next(pts, 0)) {
                    PathIterator.VERB_MOVE -> { pt(pts[0], pts[1]); sb.append(" m\n"); any = true }
                    PathIterator.VERB_LINE -> { pt(pts[2], pts[3]); sb.append(" l\n") }
                    PathIterator.VERB_QUAD, PathIterator.VERB_CONIC -> {
                        val sx = pts[0]; val sy = pts[1]; val qx = pts[2]; val qy = pts[3]; val ex = pts[4]; val ey = pts[5]
                        pt(sx + 2f / 3f * (qx - sx), sy + 2f / 3f * (qy - sy)); sb.append(' ')
                        pt(ex + 2f / 3f * (qx - ex), ey + 2f / 3f * (qy - ey)); sb.append(' ')
                        pt(ex, ey); sb.append(" c\n")
                    }
                    PathIterator.VERB_CUBIC -> {
                        pt(pts[2], pts[3]); sb.append(' '); pt(pts[4], pts[5]); sb.append(' '); pt(pts[6], pts[7]); sb.append(" c\n")
                    }
                    PathIterator.VERB_CLOSE -> sb.append("h\n")
                    PathIterator.VERB_DONE -> break
                }
            }
        }
        if (any) sb.append("f\n")
        return form(sb.toString(), userRect, null)
    }
}
