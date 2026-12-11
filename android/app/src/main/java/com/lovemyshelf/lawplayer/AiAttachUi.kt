package com.lovemyshelf.lawplayer

import android.content.Context
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.TextView
import org.json.JSONArray
import java.util.concurrent.Executors
import kotlin.math.max

/**
 * AI 묻기 칸의 붙인 파일 칩과 그 둘레(AI 채팅 입력창들이 함께 써요).
 * 칩: 파일 이름, 아래 작은 글(PDF 쪽 수·크기), [×]. PDF 칩을 누르면 '쪽 범위' 숫자 칸 둘이 떠요.
 */
object AiAttachUi {
    private val IO = Executors.newSingleThreadExecutor { r -> Thread(r, "ai-attach").apply { isDaemon = true } }
    private val main = Handler(Looper.getMainLooper())

    private fun dp(ctx: Context, v: Float) = LawUi.dp(ctx, v)

    /** 붙인 파일 칩. onTap은 PDF 칩에서만(쪽 범위). */
    fun chip(ctx: Context, a: AiFiles.Att, onRemove: (() -> Unit)?, onTap: ((View) -> Unit)?): View {
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = LawUi.roundBg(ctx, LawUi.DOC_PAPER, LawUi.STRONG_LINE, 8f)
            setPadding(dp(ctx, 10f), dp(ctx, 5f), dp(ctx, if (onRemove != null) 2f else 10f), dp(ctx, 5f))
            contentDescription = "붙인 파일 ${a.name}"
        }
        val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        col.addView(TextView(ctx).apply {
            LawFonts.apply(this, 500)
            text = a.name
            setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(12.5f))
            setTextColor(LawUi.TEXT)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.MIDDLE
            maxWidth = dp(ctx, 230f)
        })
        col.addView(TextView(ctx).apply {
            LawFonts.apply(this, 400)
            text = AiFiles.chipNote(a) + if (a.k == "pdf" && onTap != null) " · 눌러서 쪽 범위" else ""
            setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(11f))
            setTextColor(LawUi.SUBTLE)
            maxLines = 1
        })
        box.addView(col)
        if (onRemove != null) box.addView(TextView(ctx).apply {
            text = "×"
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setTextColor(LawUi.SUBTLE)
            tooltipText = "이 파일 빼기"
            contentDescription = "${a.name} 빼기"
            setOnClickListener { onRemove() }
        }, LinearLayout.LayoutParams(dp(ctx, 30f), dp(ctx, 30f)).apply { leftMargin = dp(ctx, 4f) })
        if (onTap != null && a.k == "pdf") {
            box.isClickable = true
            box.tooltipText = "누르면 보낼 쪽 범위를 정해요"
            box.setOnClickListener { onTap(box) }
        }
        return box
    }

    /** 지난 대화의 질문 위 칩(이름과 쪽 수만) */
    fun staticChip(ctx: Context, name: String, note: String): View = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = LawUi.roundBg(ctx, LawUi.DOC_PAPER, LawUi.LINE, 7f)
        setPadding(dp(ctx, 8f), dp(ctx, 3f), dp(ctx, 8f), dp(ctx, 3f))
        addView(TextView(ctx).apply {
            LawFonts.apply(this, 500)
            text = name
            setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(12f))
            setTextColor(LawUi.TEXT)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.MIDDLE
            maxWidth = dp(ctx, 260f)
        })
        if (note.isNotEmpty()) addView(TextView(ctx).apply {
            LawFonts.apply(this, 400)
            text = "  $note"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(11f))
            setTextColor(LawUi.SUBTLE)
            maxLines = 1
        })
    }

    /** 지난 대화 칩에 적을 작은 글 */
    fun staticNote(a: AiFiles.Att): String = when (a.k) {
        "pdf" -> if (a.whole) "${a.pages}쪽" else "${a.from}–${a.to}쪽"
        else -> ""
    }

    /** 한도를 넘었을 때 칩 아래 한 줄 */
    fun limitLine(ctx: Context, msg: String): TextView = TextView(ctx).apply {
        LawFonts.apply(this, 500)
        text = msg
        setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(12f))
        setTextColor(LawUi.DANGER)
        setLineSpacing(0f, 1.3f)
        setPadding(0, dp(ctx, 2f), 0, dp(ctx, 4f))
    }

    /**
     * PDF 칩을 누르면: '쪽 범위' 숫자 칸 둘(처음 쪽–끝 쪽)과 [−][+]. 바꾸면 바로 칩에 반영해요.
     */
    fun rangePopup(anchor: View, a: AiFiles.Att, onSet: () -> Unit): PopupWindow {
        val ctx = anchor.context
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = LawUi.roundBg(ctx, LawUi.DOC_PAPER, LawUi.STRONG_LINE, 10f)
            setPadding(dp(ctx, 12f), dp(ctx, 10f), dp(ctx, 12f), dp(ctx, 10f))
            elevation = dp(ctx, 6f).toFloat()
        }
        box.addView(TextView(ctx).apply {
            LawFonts.apply(this, 600)
            text = "쪽 범위"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(13f))
            setTextColor(LawUi.TEXT)
        })
        box.addView(TextView(ctx).apply {
            LawFonts.apply(this, 400)
            text = "「${a.name}」 1–${a.pages}쪽 가운데 보낼 쪽"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(11.5f))
            setTextColor(LawUi.SUBTLE)
            maxWidth = dp(ctx, 320f)
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(ctx, 6f) })
        fun num(v: Int, desc: String): EditText = EditText(ctx).apply {
            LawFonts.apply(this, 500)
            setText(v.toString())
            inputType = InputType.TYPE_CLASS_NUMBER
            imeOptions = EditorInfo.IME_ACTION_DONE
            setSingleLine(true)
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(14f))
            setTextColor(LawUi.TEXT)
            background = LawUi.roundBg(ctx, LawUi.PANEL, LawUi.LINE, 6f)
            setPadding(dp(ctx, 4f), dp(ctx, 4f), dp(ctx, 4f), dp(ctx, 4f))
            contentDescription = desc
        }
        val fromE = num(a.from, "처음 쪽")
        val toE = num(a.to, "끝 쪽")
        fun apply() {
            val f = fromE.text.toString().toIntOrNull()?.coerceIn(1, a.pages) ?: a.from
            val t = toE.text.toString().toIntOrNull()?.coerceIn(1, a.pages) ?: a.to
            a.from = minOf(f, t); a.to = max(f, t)
            onSet()
        }
        fun step(e: EditText, d: Int) {
            val v = ((e.text.toString().toIntOrNull() ?: 1) + d).coerceIn(1, a.pages)
            e.setText(v.toString()); e.setSelection(e.length()); apply()
        }
        fun pm(e: EditText, d: Int, t: String) = RtUi.btn(ctx, t, false, if (d < 0) "1쪽 줄이기" else "1쪽 늘리기", 14f) { step(e, d) }.apply { minWidth = dp(ctx, 34f) }
        fun small(t: String, w: Int = ViewGroup.LayoutParams.WRAP_CONTENT) = TextView(ctx).apply {
            LawFonts.apply(this, 500); text = t; setTextColor(LawUi.TEXT); setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(13f))
            layoutParams = LinearLayout.LayoutParams(w, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        // 처음 쪽과 끝 쪽을 한 줄씩: 줄 이름 · [−] 숫자 [+] · 쪽. 두 숫자 사이에 줄표를 두지 않아 [−]와 헷갈리지 않아요.
        for ((label, e) in listOf("처음 쪽" to fromE, "끝 쪽" to toE)) {
            val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            row.addView(small(label, dp(ctx, 58f)))
            row.addView(pm(e, -1, "−"))
            row.addView(e, LinearLayout.LayoutParams(dp(ctx, 64f), ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = dp(ctx, 4f); rightMargin = dp(ctx, 4f) })
            row.addView(pm(e, 1, "+"))
            row.addView(small("쪽").apply { setTextColor(LawUi.SUBTLE) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = dp(ctx, 6f) })
            row.tag = if (e === fromE) "rangeFrom" else "rangeTo"
            // 줄 너비로 상자 너비를 정해요. 세로 LinearLayout의 기본 자리(MATCH_PARENT)로 넣으면 WRAP_CONTENT 상자가 이 줄을 너비 셈에서 빼서 오른쪽이 잘려요.
            box.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(ctx, 3f) })
        }
        val btns = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.END }
        val pw = PopupWindow(box, ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, true)
        btns.addView(RtUi.btn(ctx, "전체", false, "모든 쪽 보내기", 13f) {
            fromE.setText("1"); toE.setText(a.pages.toString()); apply()
        })
        btns.addView(RtUi.btn(ctx, "닫기", true, "", 13f) { apply(); pw.dismiss() })
        box.addView(btns, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(ctx, 6f) })
        for (e in listOf(fromE, toE)) {
            e.setOnEditorActionListener { _, _, _ -> apply(); true }
            e.setOnFocusChangeListener { _, has -> if (!has) apply() }
        }
        pw.setBackgroundDrawable(ColorDrawable(0))
        pw.isOutsideTouchable = true
        pw.setOnDismissListener { apply() }
        try { pw.showAsDropDown(anchor, 0, dp(ctx, 4f)) } catch (_: Throwable) { }
        return pw
    }

    /** Uri의 보이는 이름 */
    fun nameOf(ctx: Context, u: Uri): String {
        try {
            ctx.contentResolver.query(u, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0)?.let { if (it.isNotBlank()) return it }
            }
        } catch (_: Throwable) { }
        return u.lastPathSegment?.substringAfterLast('/')?.ifBlank { null } ?: "파일"
    }

    /**
     * 고르기·붙여넣기·끌어놓기로 받은 Uri들을 읽어요: 그림은 data URL(LqImg.prep), 그 밖은 붙인 파일.
     * 결과와 못 붙인 까닭은 화면 스레드에서 돌려줘요.
     */
    fun readUris(ctx: Context, uris: List<Uri>, done: (imgs: List<String>, files: List<AiFiles.Att>, errs: List<String>) -> Unit) {
        if (uris.isEmpty()) return
        val app = ctx.applicationContext
        IO.execute {
            val imgs = ArrayList<String>(); val files = ArrayList<AiFiles.Att>(); val errs = ArrayList<String>()
            for (u in uris) {
                val name = nameOf(app, u)
                val mime = try { app.contentResolver.getType(u) } catch (_: Throwable) { null }
                try {
                    if (AiFiles.isImage(name, mime)) {
                        val raw = app.contentResolver.openInputStream(u)?.use { readAll(it, 64L * 1024 * 1024) } ?: throw IllegalArgumentException("파일을 열지 못했어요.")
                        imgs.add(LqImg.prep(raw).first)
                    } else {
                        val raw = app.contentResolver.openInputStream(u)?.use {
                            try { readAll(it, AiFiles.MAX_FILE_MB * 1024L * 1024L) } catch (e: java.io.IOException) {
                                throw IllegalArgumentException("'$name'은 너무 커요. ${AiFiles.MAX_FILE_MB}MB까지 붙일 수 있어요.")
                            }
                        } ?: throw IllegalArgumentException("'$name'을 열지 못했어요.")
                        files.add(AiFiles.attach(name, raw, mime))
                    }
                } catch (t: Throwable) {
                    errs.add(if (t is IllegalArgumentException) t.message.orEmpty() else "'$name'을 붙이지 못했어요: ${Py.msg(t)}")
                }
            }
            main.post { done(imgs, files, errs) }
        }
    }

    /** 붙여 두고 아직 안 보낸 파일(대화 자리마다) */
    fun load(ctx: Context, store: String): List<AiFiles.Att> = AiFiles.Att.list(LawView.imgsLoad(ctx, "$store.files")).filter { AiFiles.exists(it) }
    fun save(ctx: Context, store: String, list: List<AiFiles.Att>) {
        val arr = AiFiles.toJson(list)
        IO.execute { LawView.imgsSave(ctx, "$store.files", arr) }
    }
    fun drop(ctx: Context, store: String) = LawView.imgsDrop(ctx, "$store.files")
}

/**
 * 단추와 그 옆 안내 글: 한 줄에 들어가면 단추 오른쪽에, 좁으면 단추 아래에 놓아요.
 */
class BtnNoteRow(ctx: Context, private val btn: View, private val note: TextView) : ViewGroup(ctx) {
    private val gap = LawUi.dp(ctx, 10f)
    private var below = false

    init {
        addView(btn); addView(note)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val unspec = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        btn.measure(unspec, unspec)
        note.measure(unspec, unspec)
        val need = btn.measuredWidth + gap + note.measuredWidth + paddingLeft + paddingRight
        below = MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED && need > w
        val h: Int
        if (below) {
            note.measure(MeasureSpec.makeMeasureSpec(max(1, w - paddingLeft - paddingRight), MeasureSpec.AT_MOST), unspec)
            h = btn.measuredHeight + LawUi.dp(context, 4f) + note.measuredHeight
        } else h = max(btn.measuredHeight, note.measuredHeight)
        setMeasuredDimension(if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED) need else w, h + paddingTop + paddingBottom)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val x = paddingLeft; val y = paddingTop
        btn.layout(x, y, x + btn.measuredWidth, y + btn.measuredHeight)
        if (below) {
            val ny = y + btn.measuredHeight + LawUi.dp(context, 4f)
            note.layout(x, ny, x + note.measuredWidth, ny + note.measuredHeight)
        } else {
            val nx = x + btn.measuredWidth + gap
            val ny = y + (btn.measuredHeight - note.measuredHeight) / 2
            note.layout(nx, ny, nx + note.measuredWidth, ny + note.measuredHeight)
        }
    }

    /** 시험용: 안내 글이 단추 아래로 내려갔는지 */
    internal val isBelow: Boolean get() = below
}

/** 새 탭 목록의 때: '방금', 'n분 전', 'n시간 전', '어제', 'MM-dd' */
object AgoText {
    fun of(ms: Long, now: Long = System.currentTimeMillis()): String {
        if (ms <= 0L) return ""
        val d = now - ms
        if (d < 60_000L) return "방금"
        if (d < 3_600_000L) return "${d / 60_000L}분 전"
        val c0 = java.util.Calendar.getInstance().apply { timeInMillis = now }
        val c1 = java.util.Calendar.getInstance().apply { timeInMillis = ms }
        val sameDay = c0.get(java.util.Calendar.YEAR) == c1.get(java.util.Calendar.YEAR) && c0.get(java.util.Calendar.DAY_OF_YEAR) == c1.get(java.util.Calendar.DAY_OF_YEAR)
        if (sameDay) return "${d / 3_600_000L}시간 전"
        c0.add(java.util.Calendar.DAY_OF_YEAR, -1)
        val yday = c0.get(java.util.Calendar.YEAR) == c1.get(java.util.Calendar.YEAR) && c0.get(java.util.Calendar.DAY_OF_YEAR) == c1.get(java.util.Calendar.DAY_OF_YEAR)
        if (yday) return "어제"
        return String.format(java.util.Locale.US, "%02d-%02d", c1.get(java.util.Calendar.MONTH) + 1, c1.get(java.util.Calendar.DAY_OF_MONTH))
    }
}
