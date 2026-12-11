package com.lovemyshelf.lawplayer

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import kotlin.math.max
import kotlin.math.sqrt

/** 갤러리에서 고른 그림을 PDF에 넣을 모양으로 바꿔요. */
object ImageImport {

    fun load(ctx: Context, uri: Uri): EncodedImage? {
        val bytes = ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return null
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
        if (o.outWidth <= 0 || o.outHeight <= 0) return null
        val mime = o.outMimeType ?: ""
        val orient = orientation(bytes)
        if (mime == "image/jpeg" && orient == ExifInterface.ORIENTATION_NORMAL || mime == "image/jpeg" && orient == ExifInterface.ORIENTATION_UNDEFINED) {
            val comps = jpegComponents(bytes)
            if (comps == 1 || comps == 3) {
                // JPEG는 다시 줄이지 않고 그대로 넣어요(화질 그대로, 크기도 작음)
                return EncodedImage(bytes, true, o.outWidth, o.outHeight, comps == 1, bytes)
            }
        }
        // 그 밖(PNG 등)은 그림을 풀어서 손실 없이 넣어요
        var sample = 1
        while (o.outWidth.toLong() * o.outHeight / (sample.toLong() * sample) > 24_000_000L) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        var bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: return null
        bmp = applyOrientation(bmp, bytes)
        val w = bmp.width
        val h = bmp.height
        if (mime == "image/jpeg") {
            val flat = flatten(bmp)
            val out = ByteArrayOutputStream()
            flat.compress(Bitmap.CompressFormat.JPEG, 92, out)
            val jb = out.toByteArray()
            return EncodedImage(jb, true, w, h, false, jb)
        }
        val px = IntArray(w * h)
        bmp.getPixels(px, 0, w, 0, 0, w, h)
        val rgb = ByteArray(w * h * 3)
        var j = 0
        for (c in px) {
            val a = Color.alpha(c)
            if (a == 255) {
                rgb[j] = Color.red(c).toByte(); rgb[j + 1] = Color.green(c).toByte(); rgb[j + 2] = Color.blue(c).toByte()
            } else {
                // 투명한 곳은 흰 바탕으로
                val inv = 255 - a
                rgb[j] = ((Color.red(c) * a + 255 * inv) / 255).toByte()
                rgb[j + 1] = ((Color.green(c) * a + 255 * inv) / 255).toByte()
                rgb[j + 2] = ((Color.blue(c) * a + 255 * inv) / 255).toByte()
            }
            j += 3
        }
        return EncodedImage(Fmt.deflate(rgb), false, w, h, false, bytes)
    }

    private fun flatten(bmp: Bitmap): Bitmap {
        if (!bmp.hasAlpha()) return bmp
        val out = Bitmap.createBitmap(bmp.width, bmp.height, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        c.drawColor(Color.WHITE)
        c.drawBitmap(bmp, 0f, 0f, null)
        return out
    }

    fun orientation(bytes: ByteArray): Int = try {
        ExifInterface(ByteArrayInputStream(bytes)).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
    } catch (e: Exception) {
        ExifInterface.ORIENTATION_NORMAL
    }

    fun applyOrientation(bmp: Bitmap, bytes: ByteArray): Bitmap {
        val m = Matrix()
        when (orientation(bytes)) {
            ExifInterface.ORIENTATION_ROTATE_90 -> m.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> m.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> m.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> m.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> m.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> { m.postRotate(90f); m.postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_TRANSVERSE -> { m.postRotate(270f); m.postScale(-1f, 1f) }
            else -> return bmp
        }
        return Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
    }

    /** 화면에 그릴 작은 그림 */
    fun decodeSampled(img: EncodedImage, maxDim: Int): Bitmap? {
        val src = img.sourceBytes ?: img.pdfBytes
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(src, 0, src.size, o)
        var sample = 1
        while (max(o.outWidth, o.outHeight) / (sample * 2) >= maxDim) sample *= 2
        val bmp = BitmapFactory.decodeByteArray(src, 0, src.size, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: return null
        val r = applyOrientation(bmp, src)
        val m = max(r.width, r.height)
        if (m <= maxDim) return r
        val k = maxDim.toFloat() / m
        return Bitmap.createScaledBitmap(r, max(1, (r.width * k).toInt()), max(1, (r.height * k).toInt()), true)
    }

    /** JPEG의 색 채널 수(1=흑백, 3=컬러, 4=CMYK) */
    private fun jpegComponents(b: ByteArray): Int {
        var i = 2
        while (i + 9 < b.size) {
            if (b[i].toInt() and 0xff != 0xFF) { i++; continue }
            val marker = b[i + 1].toInt() and 0xff
            if (marker == 0xD8 || marker == 0x01 || marker in 0xD0..0xD7) { i += 2; continue }
            val len = ((b[i + 2].toInt() and 0xff) shl 8) or (b[i + 3].toInt() and 0xff)
            val isSof = marker in 0xC0..0xCF && marker != 0xC4 && marker != 0xC8 && marker != 0xCC
            if (isSof) return b[i + 9].toInt() and 0xff
            if (marker == 0xDA) return -1
            i += 2 + len
        }
        return -1
    }

    @Suppress("unused")
    private fun dist(x: Float, y: Float) = sqrt(x * x + y * y)
}
