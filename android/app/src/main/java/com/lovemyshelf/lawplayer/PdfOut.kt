package com.lovemyshelf.lawplayer

import com.tom_roush.pdfbox.cos.COSDictionary
import java.io.ByteArrayOutputStream
import java.util.zip.Deflater
import kotlin.math.abs

/** 새로 만든 스트림. 이미 정해진 바이트(필요하면 압축한 것)를 그대로 써요. */
class RawStream(val data: ByteArray) : COSDictionary()

/** PDF 객체 번호. num이 -1이면 아직 번호를 받지 않은 새 객체. */
class ObjNum(var num: Long, val gen: Int) {
    var written = false
}

/** PDF 바이트 쓰기 도우미(ASCII만). */
class PdfOut {
    val buf = ByteArrayOutputStream(64 * 1024)
    val size: Int get() = buf.size()

    fun s(str: String): PdfOut {
        for (ch in str) buf.write(ch.code and 0xff)
        return this
    }

    fun b(arr: ByteArray): PdfOut {
        buf.write(arr, 0, arr.size)
        return this
    }

    fun bytes(): ByteArray = buf.toByteArray()
}

object Fmt {
    /** 소수 셋째 자리까지, 지수 표기 없이. */
    fun n(v: Float): String = n(v.toDouble())

    fun n(v: Double): String {
        if (!v.isFinite()) return "0"
        val neg = v < 0
        val x = Math.round(abs(v) * 1000.0)
        if (x == 0L) return "0"
        val ip = x / 1000
        val fp = (x % 1000).toInt()
        val sb = StringBuilder(16)
        if (neg) sb.append('-')
        sb.append(ip)
        if (fp != 0) {
            sb.append('.')
            val d1 = fp / 100; val d2 = (fp / 10) % 10; val d3 = fp % 10
            sb.append(d1)
            if (d2 != 0 || d3 != 0) sb.append(d2)
            if (d3 != 0) sb.append(d3)
        }
        return sb.toString()
    }

    fun deflate(data: ByteArray): ByteArray {
        val d = Deflater(Deflater.DEFAULT_COMPRESSION)
        d.setInput(data)
        d.finish()
        val out = ByteArrayOutputStream(data.size / 2 + 64)
        val tmp = ByteArray(64 * 1024)
        while (!d.finished()) {
            val n = d.deflate(tmp)
            out.write(tmp, 0, n)
        }
        d.end()
        return out.toByteArray()
    }
}
