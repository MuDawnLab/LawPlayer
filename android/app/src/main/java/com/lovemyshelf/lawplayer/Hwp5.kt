package com.lovemyshelf.lawplayer

import java.io.ByteArrayOutputStream
import java.util.zip.Inflater

/**
 * 옛 한글 문서(.hwp, HWP 5.0)의 본문 글을 뽑아요.
 * 파일은 OLE 복합 문서(CFB)이고 본문은 BodyText/Section0, Section1, … 흐름에 있어요.
 * 압축한 문서면 구역마다 raw deflate로 묶여 있어요. 구역 안 레코드 가운데 문단 글(HWPTAG_PARA_TEXT)만 읽고
 * 조판 부호(제어 문자)는 건너뛰어요. 레코드 머리와 제어 문자 길이는 한컴이 공개한 'HWP 5.0 문서 파일 구조'를 따라요.
 * 암호를 건 문서와 배포용 문서(본문이 ViewText에 암호화돼 있음)는 읽지 못해요.
 */
object Hwp5 {
    /** 못 읽을 때 보이는 한 줄 */
    const val CANT = "hwp는 hwpx나 PDF로 저장해서 붙여 주세요."

    private const val TAG_PARA_TEXT = 0x10 + 51
    private val SIG = byteArrayOf(0xD0.toByte(), 0xCF.toByte(), 0x11, 0xE0.toByte(), 0xA1.toByte(), 0xB1.toByte(), 0x1A, 0xE1.toByte())
    private val SECTION = Regex("Section(\\d+)")

    fun looksLike(raw: ByteArray): Boolean = raw.size >= 512 && (0 until 8).all { raw[it] == SIG[it] }

    /** 본문 글. 읽지 못하면 IllegalArgumentException(CANT) */
    fun extract(raw: ByteArray): String {
        if (!looksLike(raw)) throw IllegalArgumentException(CANT)
        val cfb = try { Cfb(raw) } catch (e: Throwable) { throw IllegalArgumentException(CANT) }
        val head = cfb.stream("FileHeader") ?: throw IllegalArgumentException(CANT)
        if (head.size < 40 || String(head, 0, 17, Charsets.US_ASCII) != "HWP Document File") throw IllegalArgumentException(CANT)
        val props = le32(head, 36)
        if (props and 2 != 0 || props and 4 != 0) throw IllegalArgumentException(CANT)
        val compressed = props and 1 != 0
        val secs = cfb.children("BodyText")
            .mapNotNull { e -> SECTION.matchEntire(e.name)?.let { it.groupValues[1].toInt() to e } }
            .sortedBy { it.first }
        if (secs.isEmpty()) throw IllegalArgumentException(CANT)
        val sb = StringBuilder()
        for ((_, e) in secs) {
            val data0 = cfb.read(e)
            val data = if (compressed) inflate(data0) else data0
            records(data, sb)
        }
        val out = sb.toString().replace("\r", "").replace(Regex("[ \\t]+\\n"), "\n").replace(Regex("\\n{3,}"), "\n\n").trim()
        if (out.isEmpty()) throw IllegalArgumentException(CANT)
        return out
    }

    private fun inflate(b: ByteArray): ByteArray {
        for (nowrap in listOf(true, false)) {
            val inf = Inflater(nowrap)
            try {
                inf.setInput(b)
                val bo = ByteArrayOutputStream(b.size * 4)
                val buf = ByteArray(65536)
                while (!inf.finished()) {
                    val n = inf.inflate(buf)
                    if (n == 0) {
                        if (inf.needsInput() || inf.needsDictionary()) break
                    }
                    bo.write(buf, 0, n)
                    if (bo.size() > 512 * 1024 * 1024) break
                }
                if (bo.size() > 0) return bo.toByteArray()
            } catch (_: Throwable) {
            } finally {
                inf.end()
            }
        }
        throw IllegalArgumentException(CANT)
    }

    /** 레코드를 차례로 읽어 문단 글만 붙여요 */
    private fun records(d: ByteArray, sb: StringBuilder) {
        var p = 0
        while (p + 4 <= d.size) {
            val h = le32(d, p); p += 4
            val tag = h and 0x3FF
            var size = (h ushr 20) and 0xFFF
            if (size == 0xFFF) {
                if (p + 4 > d.size) break
                size = le32(d, p); p += 4
            }
            if (size < 0 || p + size > d.size) break
            if (tag == TAG_PARA_TEXT) paraText(d, p, size, sb)
            p += size
        }
    }

    /**
     * 문단 글(UTF-16LE). 0–31은 제어 문자: 글자 제어(1 WCHAR)는 줄 바꿈·빈칸만 살리고,
     * 인라인·확장 제어(8 WCHAR)는 탭만 살리고 건너뛰어요.
     */
    private fun paraText(d: ByteArray, off: Int, size: Int, sb: StringBuilder) {
        var i = off
        val end = off + size
        while (i + 1 < end) {
            val c = (d[i].toInt() and 0xFF) or ((d[i + 1].toInt() and 0xFF) shl 8)
            if (c >= 32) { sb.append(c.toChar()); i += 2; continue }
            when (c) {
                10, 13 -> { sb.append('\n'); i += 2 }
                24 -> { sb.append('-'); i += 2 }
                30, 31 -> { sb.append(' '); i += 2 }
                0, 25, 26, 27, 28, 29 -> i += 2
                9 -> { sb.append('\t'); i += 16 }
                else -> i += 16
            }
        }
    }

    private fun le32(b: ByteArray, o: Int): Int =
        (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8) or ((b[o + 2].toInt() and 0xFF) shl 16) or ((b[o + 3].toInt() and 0xFF) shl 24)

    private fun le16(b: ByteArray, o: Int): Int = (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8)

    /** OLE 복합 문서(CFB) 읽기: FAT·미니 FAT·디렉터리 */
    private class Cfb(private val b: ByteArray) {
        class Entry(val name: String, val type: Int, val left: Int, val right: Int, val child: Int, val start: Int, val size: Long)

        private val secSize = 1 shl le16(b, 30)
        private val miniSize = 1 shl le16(b, 32)
        private val cutoff = le32(b, 56).toLong() and 0xFFFFFFFFL
        private val fat: IntArray
        private val miniFat: IntArray
        private val dirs: List<Entry>
        private val miniStream: ByteArray

        init {
            if (secSize !in setOf(512, 4096)) throw IllegalArgumentException("sector")
            // FAT 자리: 머리의 109개, 넘치면 DIFAT 사슬
            val fatSecs = ArrayList<Int>()
            for (k in 0 until 109) { val s = le32(b, 76 + k * 4); if (s >= 0) fatSecs.add(s) }
            var dif = le32(b, 68)
            var guard = 0
            while (dif >= 0 && guard++ < 10000) {
                val o = off(dif)
                val per = secSize / 4 - 1
                for (k in 0 until per) { val s = le32(b, o + k * 4); if (s >= 0) fatSecs.add(s) }
                dif = le32(b, o + per * 4)
            }
            val per = secSize / 4
            fat = IntArray(fatSecs.size * per)
            for ((i, s) in fatSecs.withIndex()) {
                val o = off(s)
                if (o + secSize > b.size) continue
                for (k in 0 until per) fat[i * per + k] = le32(b, o + k * 4)
            }
            val dirBytes = chain(le32(b, 48))
            val list = ArrayList<Entry>()
            var o = 0
            while (o + 128 <= dirBytes.size) {
                val nl = le16(dirBytes, o + 64)
                val name = if (nl >= 2) String(dirBytes, o, minOf(64, nl - 2), Charsets.UTF_16LE) else ""
                val size = (le32(dirBytes, o + 120).toLong() and 0xFFFFFFFFL) or (if (secSize == 4096) (le32(dirBytes, o + 124).toLong() shl 32) else 0L)
                list.add(Entry(name, dirBytes[o + 66].toInt(), le32(dirBytes, o + 68), le32(dirBytes, o + 72), le32(dirBytes, o + 76),
                    le32(dirBytes, o + 116), size))
                o += 128
            }
            dirs = list
            val root = list.firstOrNull() ?: throw IllegalArgumentException("dir")
            miniStream = if (root.size > 0) chain(root.start).let { it.copyOf(minOf(it.size.toLong(), root.size).toInt()) } else ByteArray(0)
            val mf = chain(le32(b, 60))
            miniFat = IntArray(mf.size / 4) { le32(mf, it * 4) }
        }

        private fun off(sec: Int): Int = (sec + 1) * secSize

        private fun chain(start: Int): ByteArray {
            val bo = ByteArrayOutputStream()
            var s = start
            var guard = 0
            while (s >= 0 && guard++ < 2_000_000) {
                val o = off(s)
                if (o + secSize > b.size) { if (o < b.size) bo.write(b, o, b.size - o); break }
                bo.write(b, o, secSize)
                if (s >= fat.size) break
                s = fat[s]
            }
            return bo.toByteArray()
        }

        fun read(e: Entry): ByteArray {
            val size = e.size
            if (size < cutoff) {
                val bo = ByteArrayOutputStream()
                var s = e.start
                var guard = 0
                while (s >= 0 && bo.size() < size && guard++ < 10_000_000) {
                    val o = s * miniSize
                    if (o + miniSize > miniStream.size) break
                    bo.write(miniStream, o, miniSize)
                    if (s >= miniFat.size) break
                    s = miniFat[s]
                }
                val r = bo.toByteArray()
                return if (r.size > size) r.copyOf(size.toInt()) else r
            }
            val r = chain(e.start)
            return if (r.size > size) r.copyOf(size.toInt()) else r
        }

        /** 맨 위(루트)의 이 이름 흐름 */
        fun stream(name: String): ByteArray? {
            val root = dirs.firstOrNull() ?: return null
            val e = tree(root.child).firstOrNull { it.name == name && it.type == 2 } ?: return null
            return read(e)
        }

        /** 맨 위의 이 이름 저장소 안 흐름들 */
        fun children(storage: String): List<Entry> {
            val root = dirs.firstOrNull() ?: return emptyList()
            val st = tree(root.child).firstOrNull { it.name == storage && it.type == 1 } ?: return emptyList()
            return tree(st.child).filter { it.type == 2 }
        }

        /** 한 저장소 아래 형제들(빨강·검정 나무를 왼쪽·오른쪽으로 다 훑어요) */
        private fun tree(start: Int): List<Entry> {
            val out = ArrayList<Entry>()
            val stack = ArrayDeque<Int>()
            val seen = HashSet<Int>()
            if (start >= 0) stack.add(start)
            while (stack.isNotEmpty()) {
                val i = stack.removeLast()
                if (i < 0 || i >= dirs.size || !seen.add(i)) continue
                val e = dirs[i]
                out.add(e)
                if (e.left >= 0) stack.add(e.left)
                if (e.right >= 0) stack.add(e.right)
            }
            return out
        }
    }
}
