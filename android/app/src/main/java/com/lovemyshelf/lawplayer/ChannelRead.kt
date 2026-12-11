package com.lovemyshelf.lawplayer

import com.tom_roush.pdfbox.io.RandomAccessRead
import java.io.EOFException
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

/**
 * PDF 파일을 통째로 메모리에 올리지 않고 필요한 곳만 읽게 하는 통로.
 * 길이는 열 때 값으로 고정해요(뒤에 붙인 내용은 PdfBox가 읽을 필요가 없어요).
 */
class ChannelRead(private val ch: FileChannel, private val len: Long) : RandomAccessRead {
    private val buf = ByteArray(64 * 1024)
    private var bufStart = 0L
    private var bufLen = 0
    private var pos = 0L
    private var closed = false

    private fun fill(p: Long) {
        bufStart = p
        bufLen = 0
        val bb = ByteBuffer.wrap(buf)
        val limit = minOf(buf.size.toLong(), len - p).toInt()
        if (limit <= 0) return
        bb.limit(limit)
        while (bb.hasRemaining()) {
            val n = ch.read(bb, p + bb.position())
            if (n <= 0) break
        }
        bufLen = bb.position()
    }

    @Throws(IOException::class)
    override fun read(): Int {
        if (pos >= len) return -1
        if (pos < bufStart || pos >= bufStart + bufLen) {
            fill(pos)
            if (bufLen == 0) return -1
        }
        val b = buf[(pos - bufStart).toInt()].toInt() and 0xff
        pos++
        return b
    }

    override fun read(b: ByteArray): Int = read(b, 0, b.size)

    override fun read(b: ByteArray, off: Int, length: Int): Int {
        if (length == 0) return 0
        if (pos >= len) return -1
        var done = 0
        while (done < length && pos < len) {
            if (pos < bufStart || pos >= bufStart + bufLen) {
                fill(pos)
                if (bufLen == 0) break
            }
            val inBuf = (pos - bufStart).toInt()
            val n = minOf(length - done, bufLen - inBuf)
            System.arraycopy(buf, inBuf, b, off + done, n)
            done += n
            pos += n
        }
        return if (done == 0) -1 else done
    }

    override fun getPosition(): Long = pos

    override fun seek(position: Long) {
        if (position < 0) throw IOException("Invalid position $position")
        pos = position
    }

    override fun length(): Long = len

    override fun isClosed(): Boolean = closed

    override fun peek(): Int {
        val r = read()
        if (r != -1) pos--
        return r
    }

    override fun rewind(bytes: Int) {
        pos -= bytes
        if (pos < 0) pos = 0
    }

    override fun readFully(length: Int): ByteArray {
        val out = ByteArray(length)
        var done = 0
        while (done < length) {
            val n = read(out, done, length - done)
            if (n <= 0) throw EOFException("Premature end of file")
            done += n
        }
        return out
    }

    override fun isEOF(): Boolean = pos >= len

    override fun available(): Int = minOf(len - pos, Int.MAX_VALUE.toLong()).toInt().coerceAtLeast(0)

    override fun close() {
        closed = true
    }
}
