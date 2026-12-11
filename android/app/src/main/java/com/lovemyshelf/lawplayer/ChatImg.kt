package com.lovemyshelf.lawplayer

import android.app.Activity
import android.app.Dialog
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.TextWatcher
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.util.Base64
import android.util.LruCache
import android.util.TypedValue
import android.view.DragEvent
import android.view.GestureDetector
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.PopupWindow
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt


/** 질문 칸: 흰 바탕, 누르면 파란 테두리. 이미지를 붙여넣으면 글과 따로 받아요. */
internal class LqEdit(ctx: Context) : EditText(ctx) {
    var onPasteImages: ((List<Uri>, String) -> Unit)? = null
    var clipImages: (() -> Pair<List<Uri>, String>?)? = null

    init {
        LawFonts.apply(this, 400)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(14f))
        setTextColor(LawUi.TEXT)
        setHintTextColor(LawUi.SUBTLE)
        setLineSpacing(0f, 1.25f)
        minLines = 2
        maxLines = 8
        gravity = Gravity.TOP or Gravity.START
        minHeight = LawUi.dp(ctx, 42f)
        setPadding(LawUi.dp(ctx, 8f), LawUi.dp(ctx, 6f), LawUi.dp(ctx, 8f), LawUi.dp(ctx, 6f))
        background = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), LawUi.roundBg(ctx, LawUi.DOC_PAPER, LawUi.ACCENT, 8f))
            addState(intArrayOf(), LawUi.roundBg(ctx, LawUi.DOC_PAPER, LawUi.LINE, 8f))
        }
    }

    override fun onTextContextMenuItem(id: Int): Boolean {
        if (id == android.R.id.paste || id == android.R.id.pasteAsPlainText) {
            val got = clipImages?.invoke()
            if (got != null) { onPasteImages?.invoke(got.first, got.second); return true }
        }
        return super.onTextContextMenuItem(id)
    }
}

/** 법률 질문에 붙이는 이미지: 크기 맞추기, 썸네일, 크게 보기 */
internal object LqImg {
    private val TYPES = setOf("image/png", "image/jpeg", "image/gif", "image/webp")
    const val MAX_B = 7.5 * 1024 * 1024
    const val MAX_PX = 8000
    const val MANY = 20
    const val MANY_PX = 2000
    private val thumbs = LruCache<String, Bitmap>(48)
    private val pool = Executors.newFixedThreadPool(2)
    private val main = Handler(Looper.getMainLooper())

    fun bytesOf(dataUrl: String): ByteArray {
        val c = dataUrl.indexOf(',')
        return Base64.decode(if (c >= 0) dataUrl.substring(c + 1) else dataUrl, Base64.DEFAULT)
    }

    /** 파일 머리로 본 이미지 종류(모르면 "") */
    fun sniff(b: ByteArray): String = when {
        b.size > 3 && b[0] == 0x89.toByte() && b[1] == 'P'.code.toByte() && b[2] == 'N'.code.toByte() -> "image/png"
        b.size > 2 && b[0] == 0xFF.toByte() && b[1] == 0xD8.toByte() -> "image/jpeg"
        b.size > 3 && b[0] == 'G'.code.toByte() && b[1] == 'I'.code.toByte() && b[2] == 'F'.code.toByte() -> "image/gif"
        b.size > 11 && String(b, 0, 4, Charsets.US_ASCII) == "RIFF" && String(b, 8, 4, Charsets.US_ASCII) == "WEBP" -> "image/webp"
        else -> ""
    }

    /** 첨부 이미지는 원본 그대로 두고, Anthropic Vision 한도(파일 7.5MB, 8000px)를 넘거나 PNG·JPG·GIF·WEBP가 아니면 한도 안의 JPG로 바꿔요. (데이터 URL, 가로, 세로) */
    fun prep(raw: ByteArray): Triple<String, Int, Int> {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(raw, 0, raw.size, o)
        val w = o.outWidth; val h = o.outHeight
        if (w <= 0 || h <= 0) throw IllegalArgumentException("이 기기가 열지 못하는 이미지예요")
        val type = sniff(raw)
        if (type in TYPES && raw.size <= MAX_B && max(w, h) <= MAX_PX)
            return Triple("data:$type;base64," + Base64.encodeToString(raw, Base64.NO_WRAP), w, h)
        val b = shrink(raw, MAX_PX)
        val o2 = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(b, 0, b.size, o2)
        return Triple("data:image/jpeg;base64," + Base64.encodeToString(b, Base64.NO_WRAP), o2.outWidth, o2.outHeight)
    }

    /** 긴 변 maxPx 이하, 7.5MB 이하의 JPG 데이터 URL */
    fun shrinkData(raw: ByteArray, maxPx: Int): String {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(raw, 0, raw.size, o)
        if (o.outWidth > 0 && max(o.outWidth, o.outHeight) <= maxPx) {
            val t = sniff(raw)
            if (t in TYPES) return "data:$t;base64," + Base64.encodeToString(raw, Base64.NO_WRAP)
        }
        return "data:image/jpeg;base64," + Base64.encodeToString(shrink(raw, maxPx), Base64.NO_WRAP)
    }

    /** 긴 변 maxPx 이하, 파일 7.5MB 이하의 JPG(흰 바탕) */
    private fun shrink(raw: ByteArray, maxPx: Int): ByteArray {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(raw, 0, raw.size, o)
        val w = o.outWidth; val h = o.outHeight
        if (w <= 0 || h <= 0) throw IllegalArgumentException("이미지를 바꾸지 못했어요")
        var sample = 1
        while (max(w, h) / (sample * 2) >= maxPx) sample *= 2
        val src = BitmapFactory.decodeByteArray(raw, 0, raw.size, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: throw IllegalArgumentException("이미지를 바꾸지 못했어요")
        var s = min(1.0, maxPx.toDouble() / max(w, h))
        var out: ByteArray? = null
        for (k in 0 until 8) {
            val tw = max(1, (w * s).roundToInt()); val th = max(1, (h * s).roundToInt())
            val bmp = Bitmap.createBitmap(tw, th, Bitmap.Config.ARGB_8888)
            val c = Canvas(bmp)
            c.drawColor(Color.WHITE)
            c.drawBitmap(src, null, android.graphics.Rect(0, 0, tw, th), Paint(Paint.FILTER_BITMAP_FLAG))
            val bo = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.JPEG, 90, bo)
            bmp.recycle()
            out = bo.toByteArray()
            if (out.size <= MAX_B) break
            s *= 0.8
        }
        src.recycle()
        return out ?: throw IllegalArgumentException("이미지를 바꾸지 못했어요")
    }

    private fun decodeH(raw: ByteArray, hPx: Int): Bitmap? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(raw, 0, raw.size, o)
        if (o.outHeight <= 0) return null
        var sample = 1
        while (o.outHeight / (sample * 2) >= hPx) sample *= 2
        return BitmapFactory.decodeByteArray(raw, 0, raw.size, BitmapFactory.Options().apply { inSampleSize = sample })
    }

    /** 대화에 저장된 이미지 파일(이 기기의 cache, PC를 거치면 PC에서 받음) */
    fun fileBytes(name: String): ByteArray? {
        if (!Regex("^[\\w.-]+$").matches(name)) return null
        val f = try { File(Panrye.cache, name) } catch (_: Throwable) { null }
        if (f != null && f.exists()) return try { f.readBytes() } catch (_: Throwable) { null }
        return try {
            val r = Route.call("GET", "/api/lawimg?name=" + Uri.encode(name), null, 30_000, fromPage = true)
            if (r.ok && r.body.isNotEmpty()) r.body else null
        } catch (_: Throwable) { null }
    }

    fun thumb(dataUrl: String, hPx: Int, cb: (Bitmap?) -> Unit) {
        val k = "d" + dataUrl.length + ":" + dataUrl.hashCode() + ":" + hPx
        thumbs.get(k)?.let { cb(it); return }
        pool.execute {
            val b = try { decodeH(bytesOf(dataUrl), hPx) } catch (_: Throwable) { null }
            if (b != null) thumbs.put(k, b)
            main.post { cb(b) }
        }
    }

    fun thumbFile(name: String, hPx: Int, cb: (Bitmap?) -> Unit) {
        val k = "f$name:$hPx"
        thumbs.get(k)?.let { cb(it); return }
        pool.execute {
            val b = try { fileBytes(name)?.let { decodeH(it, hPx) } } catch (_: Throwable) { null }
            if (b != null) thumbs.put(k, b)
            main.post { cb(b) }
        }
    }

    /** 원본을 화면 가득 크게 봐요(누르면 닫힘) */
    fun showBig(ctx: Context, name: String?, data: String?) {
        val dlg = Dialog(ctx, android.R.style.Theme_DeviceDefault_Light_NoActionBar_Fullscreen)
        val iv = ImageView(ctx).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setBackgroundColor(LawUi.PANEL)
            contentDescription = "이미지 원본"
            setOnClickListener { dlg.dismiss() }
        }
        dlg.setContentView(iv)
        dlg.show()
        val hPx = ctx.resources.displayMetrics.heightPixels
        pool.execute {
            val raw = try { if (data != null) bytesOf(data) else if (name != null) fileBytes(name) else null } catch (_: Throwable) { null }
            val b = raw?.let { try { decodeH(it, hPx) } catch (_: Throwable) { null } }
            main.post { if (b != null) iv.setImageBitmap(b) }
        }
    }
}
