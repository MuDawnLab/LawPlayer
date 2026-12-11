package com.lovemyshelf.lawplayer

import android.app.Dialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.Html
import android.text.InputFilter
import android.text.InputType
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.TextWatcher
import android.text.style.BackgroundColorSpan
import android.text.style.StyleSpan
import android.text.style.UnderlineSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 측정할 때 받은 폭과 최대 폭 가운데 작은 값을 자기 폭으로 쓰는 세로 줄 상자.
 * 부모가 주는 실제 남은 폭을 넘지 않으므로 창 크기가 회전·화면 나누기·키보드로 바뀌어도 안쪽 여백 밖으로 넘치지 않습니다.
 */
class LawMaxWidthColumn(ctx: Context, private val maxWidthPx: Int) : LinearLayout(ctx) {
    init { orientation = VERTICAL }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val mode = MeasureSpec.getMode(widthMeasureSpec)
        val size = MeasureSpec.getSize(widthMeasureSpec)
        val w = if (mode == MeasureSpec.UNSPECIFIED) maxWidthPx else min(size, maxWidthPx)
        super.onMeasure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), heightMeasureSpec)
    }
}

/**
 * 고르기 칸을 늘어놓는 줄 상자.
 * 기준 폭(basisDp)과 칸 사이(gapDp)로 한 줄에 들어갈 칸 수를 정하고, 줄마다 남는 폭을 그 줄 칸끼리 고르게 나눠 늘립니다.
 * 한 줄의 칸은 가장 높은 칸에 높이를 맞춥니다. 폭이 기준보다 좁으면 한 줄에 하나씩 놓습니다.
 */
class LawChoiceFlow(ctx: Context, private val basisDp: Float = 180f, private val gapDp: Float = 8f) : ViewGroup(ctx) {
    private fun px(v: Float) = (v * resources.displayMetrics.density).roundToInt()
    private fun kids(): List<View> = (0 until childCount).map { getChildAt(it) }.filter { it.visibility != View.GONE }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val gap = px(gapDp)
        val basis = px(basisDp)
        val avail = if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED) basis * 2 + gap
        else MeasureSpec.getSize(widthMeasureSpec)
        val inner = max(0, avail - paddingLeft - paddingRight)
        val list = kids()
        val perRow = max(1, min(max(1, list.size), (inner + gap) / (basis + gap)))
        var h = paddingTop + paddingBottom
        var i = 0
        while (i < list.size) {
            val n = min(perRow, list.size - i)
            val cw = max(0, (inner - gap * (n - 1)) / n)
            var rh = 0
            for (j in 0 until n) {
                val c = list[i + j]
                c.measure(MeasureSpec.makeMeasureSpec(cw, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
                rh = max(rh, c.measuredHeight)
            }
            for (j in 0 until n) {
                val c = list[i + j]
                if (c.measuredHeight != rh) c.measure(MeasureSpec.makeMeasureSpec(cw, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(rh, MeasureSpec.EXACTLY))
            }
            h += rh + if (i > 0) gap else 0
            i += n
        }
        setMeasuredDimension(avail, resolveSize(h, heightMeasureSpec))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val gap = px(gapDp)
        val basis = px(basisDp)
        val inner = max(0, (r - l) - paddingLeft - paddingRight)
        val list = kids()
        val perRow = max(1, min(max(1, list.size), (inner + gap) / (basis + gap)))
        var y = paddingTop
        var i = 0
        while (i < list.size) {
            val n = min(perRow, list.size - i)
            var x = paddingLeft
            var rh = 0
            for (j in 0 until n) {
                val c = list[i + j]
                c.layout(x, y, x + c.measuredWidth, y + c.measuredHeight)
                x += c.measuredWidth + gap
                rh = max(rh, c.measuredHeight)
            }
            y += rh + gap
            i += n
        }
    }
}

/** 줄의 위나 아래 가장자리에 한 줄을 긋는 그림(끌어 옮길 때 놓일 자리 표시). */
private class EdgeLineDrawable(color: Int, private val thick: Float, private val top: Boolean) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }
    override fun draw(canvas: Canvas) {
        val b = bounds
        if (top) canvas.drawRect(b.left.toFloat(), b.top.toFloat(), b.right.toFloat(), b.top + thick, paint)
        else canvas.drawRect(b.left.toFloat(), b.bottom - thick, b.right.toFloat(), b.bottom.toFloat(), paint)
    }
    override fun setAlpha(alpha: Int) { paint.alpha = alpha }
    override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter }
    @Deprecated("Drawable API")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

/**
 * '설정 및 설명' 창.
 * - 맨 위 머리줄: 제목, '저장했어요' 표시, 닫기.
 * - 넓은 창: 왼쪽 목차(맨 위 검색 칸 + 장 나무 목차, 맨 끝 '계산식') + 오른쪽 본문.
 * - 좁은 창(창 폭 592dp 이하): 검색 칸 아래에 장 이름을 가로 한 줄로 늘어놓고 옆으로 밀어 봅니다.
 * - 레이아웃 판단은 화면 폭이 아니라 실제 창 폭([dialogSizeDp])을 기준으로 합니다.
 * - 검색 칸에 글을 쓰면 모든 장의 설정 카드와 계산식 가운데 맞는 것만 모아 보여 줍니다.
 */
object LawSettingsDialog {

    internal data class TreeSection(
        val id: String,
        val name: String,
        val parentId: String? = null,
        val children: List<TreeSection> = emptyList()
    ) {
        val isGroup: Boolean get() = children.isNotEmpty()
        val isChild: Boolean get() = parentId != null
    }

    internal data class SearchableCard(
        val sectionId: String,
        val sectionPath: String,
        val title: String,
        val keywords: String,
        val build: (LinearLayout, String) -> Unit
    )

    // 창 모양 색
    private val C_CARD = Color.parseColor("#F8F9FB")
    private val C_ON_BG = Color.parseColor("#EFF5FF")
    private val C_ON_TEXT = Color.parseColor("#1B4F9C")
    private val C_NAV_ON_LINE = Color.parseColor("#B8D4FB")
    private val C_JUMP_BG = Color.parseColor("#F3F8FF")
    private val C_JUMP_LINE = Color.parseColor("#C2DAFC")
    private val C_SAVED_TEXT = Color.parseColor("#1B6B46")
    private val C_SAVED_BG = Color.parseColor("#E8F7EF")
    private val C_SAVED_LINE = Color.parseColor("#B5E4CC")
    private val C_DRAG_BG = Color.parseColor("#F5F9FF")
    private val C_COLBTN_ON = Color.parseColor("#EAF2FE")
    private val C_PAL_BG = Color.parseColor("#F7FAFF")
    private val C_FB_LINE = Color.parseColor("#E5E8EB")
    private val C_FB_INFO_BG = Color.parseColor("#F7F9FC")
    private val C_FB_INFO_TEXT = Color.parseColor("#444C56")
    private val C_RES_BG = Color.parseColor("#F2F7FE")
    private val C_RES_LINE = Color.parseColor("#C9DCF7")
    private val C_ERR_BG = Color.parseColor("#FEF4F4")
    private val C_ERR_LINE = Color.parseColor("#F3C5C5")
    private val C_ERR_TEXT = Color.parseColor("#B42318")

    /** 이 창을 닫았다 다시 열 때 이어 쓰는 상태(앱이 켜져 있는 동안만) */
    @Volatile private var lastSec = "help"
    @Volatile private var needSub = "toggle"
    @Volatile private var colOpen = ""
    private val openFolds = java.util.Collections.synchronizedSet(HashSet<String>())

    private fun buildTreeSections(): List<TreeSection> = buildList {
        add(TreeSection("help", "1. 화면 보는 법"))
        add(TreeSection("ai", "2. AI · 실행 방식"))
        add(TreeSection("need", "3. 내게 필요한 버튼", children = listOf(
            TreeSection("need.toggle", "1. 버튼 켜기·끄기", "need"),
            TreeSection("need.order", "2. 순서 · 펼침", "need"),
            TreeSection("need.custom", "3. 내 버튼", "need")
        )))
        add(TreeSection("view", "4. 화면 · 형광펜", children = listOf(
            TreeSection("view.fs", "글자 크기", "view"),
            TreeSection("view.pw", "오른쪽 판 폭", "view"),
            TreeSection("view.party", "당사자 표기", "view"),
            TreeSection("view.must", "판례 키워드 (AI)", "view"),
            TreeSection("view.hl", "형광펜 색 · 표시 자세히 정하기", "view")
        )))
        add(TreeSection("keys", "5. API 키 · 연결"))
        if (!AppEdition.isPublic) add(TreeSection("paper", "6. 종이 묶음 · PDF"))
        add(TreeSection("prompts", "7. 지침 보기 · 고치기", children = listOf(
            TreeSection("prompts.chat", "AI 채팅 지침", "prompts"),
            TreeSection("prompts.list", "버튼별 AI 지침", "prompts")
        )))
        add(TreeSection("xfer", "8. 자료 옮기기 · 백업"))
        add(TreeSection("pdf", "9. PDF · 필기", children = listOf(
            TreeSection("pdf.s1", "1단계. PDF 보기", "pdf"),
            TreeSection("pdf.s2", "2단계. 형광펜 · S펜", "pdf"),
            TreeSection("pdf.s3", "3단계. PDF에서 AI 기능 쓰기", "pdf")
        )))
        add(TreeSection("feedback", "10. 의견 보내기"))
        // 계산식 장은 늘 맨 마지막
        add(TreeSection("calc", "계산식"))
    }

    private val CHILD_IDS = setOf(
        "need.toggle", "need.order", "need.custom",
        "view.fs", "view.pw", "view.party", "view.must", "view.hl",
        "pdf.s1", "pdf.s2", "pdf.s3", "prompts.chat", "prompts.list"
    )

    /** 장 이름(옛 이름 포함)을 (장, 장 안의 자리)로 바꿔요. 빈 값이면 마지막으로 본 장. */
    internal fun resolveSection(raw: String): Pair<String, String> {
        val r = raw.trim()
        val chap = when (r) {
            "", "overview" -> lastSec
            "help", "guide", "aiguide" -> "help"
            "ai", "ai.conn", "ai.run" -> "ai"
            "need", "ai.need", "need.toggle", "need.order", "need.custom" -> "need"
            "view", "view.text", "view.fs", "view.pw", "view.party", "view.must", "view.hl" -> "view"
            "keys" -> "keys"
            "paper", "data.pc" -> "paper"
            "prompts", "ai.prompt", "prompts.list" -> "prompts"
            "chatguide", "prompts.chat" -> "prompts"
            "xfer", "data", "data.backup" -> "xfer"
            "pdf", "view.pdf", "pdf.s1", "pdf.s2", "pdf.s3" -> "pdf"
            "feedback", "about" -> "feedback"
            "calc", "math" -> "calc"
            else -> "help"
        }
        val c2 = if (chap == "paper" && AppEdition.isPublic) "help" else chap
        val child = if (r == "chatguide") "prompts.chat" else if (r in CHILD_IDS && c2 != "help") r else ""
        return c2 to child
    }

    private fun normalizeSectionId(raw: String): String = resolveSection(raw).first

    /** 설정창 창 크기(dp). */
    data class DialogSize(val wDp: Float, val hDp: Float)

    /**
     * 화면(앱 창) 크기에서 설정창 창 크기를 정하는 순수 함수.
     * - 화면 폭 580dp 이상: 사방 24dp 여백, 최대 1060×880dp.
     * - 그보다 좁으면: 화면 폭의 96%, 높이의 92%.
     */
    fun dialogSizeDp(screenWDp: Float, screenHDp: Float): DialogSize =
        if (screenWDp >= 580f) DialogSize(min(screenWDp - 48f, 1060f), min(screenHDp - 48f, 880f))
        else DialogSize(screenWDp * 0.96f, screenHDp * 0.92f)

    private fun currentDialogSize(ctx: Context): DialogSize {
        val dm = ctx.resources.displayMetrics
        return dialogSizeDp(dm.widthPixels / dm.density, dm.heightPixels / dm.density)
    }

    private fun applyWindowSize(ctx: Context, dlg: Dialog, size: DialogSize) {
        dlg.window?.let { w ->
            val lp = WindowManager.LayoutParams()
            lp.copyFrom(w.attributes)
            lp.width = LawUi.dp(ctx, size.wDp)
            lp.height = LawUi.dp(ctx, size.hDp)
            lp.gravity = Gravity.CENTER
            w.attributes = lp
        }
    }

    /** 두 순서 목록 사이의 옮김: fromKey를 toKey 앞(after면 뒤)으로. 옮길 수 없으면 null. */
    internal fun reorderKeys(keys: List<String>, fromKey: String, toKey: String, after: Boolean): List<String>? {
        val list = keys.toMutableList()
        val fi = list.indexOf(fromKey)
        if (fi < 0 || fromKey == toKey) return null
        list.removeAt(fi)
        var ti = list.indexOf(toKey)
        if (ti < 0) return null
        if (after) ti++
        list.add(ti, fromKey)
        return list
    }

    // 떠 있는 설정창(그 위에 뜬 작은 창 포함, 나중에 뜬 것이 뒤)과 그 위에 띄우는 알림 두 가지:
    // 아래 가운데 어두운 알림, 위 탭 줄 자리의 노란 알림
    private val openDlgs = ArrayList<java.lang.ref.WeakReference<Dialog>>()
    private val noteMain = Handler(Looper.getMainLooper())

    private class OverSlot {
        var pop: android.widget.PopupWindow? = null
        var owner: java.lang.ref.WeakReference<Dialog>? = null
        val hide = Runnable { hideSlot(this) }
        /** 창이 닫혀도 남은 시간 동안 다시 띄우려고 기억해 둬요 */
        var msg = ""
        var until = 0L
        var src: java.lang.ref.WeakReference<TextView>? = null
        var onTap: (() -> Unit)? = null
    }

    /** 설정창이 모두 닫혔을 때 아직 남은 어두운 알림을 앱 화면 알림으로 넘겨요(앱이 정해 둬요). */
    var noticeFallback: ((String, Long) -> Unit)? = null
    private val darkSlot = OverSlot()
    private val yellowSlot = OverSlot()

    private fun hideSlot(s: OverSlot) {
        noteMain.removeCallbacks(s.hide)
        try { s.pop?.dismiss() } catch (_: Throwable) {}
        s.pop = null
        s.owner = null
    }

    /** 알림을 띄울 창 목록에 넣어요(닫히면 빼요). */
    internal fun trackNoticeDialog(d: Dialog) {
        openDlgs.removeAll { it.get() == null || it.get() === d }
        openDlgs.add(java.lang.ref.WeakReference(d))
    }

    internal fun untrackNoticeDialog(d: Dialog) {
        openDlgs.removeAll { it.get() == null || it.get() === d }
        val now = android.os.SystemClock.uptimeMillis()
        // 닫힌 창에 붙어 있던 알림은 남은 시간 동안 아래 창(없으면 앱 화면)에서 이어 보여요
        if (darkSlot.owner?.get() === d) {
            val msg = darkSlot.msg
            val left = darkSlot.until - now
            hideSlot(darkSlot)
            if (left > 300L && !overlayNotice(msg, left)) noticeFallback?.invoke(msg, left)
        }
        if (yellowSlot.owner?.get() === d) {
            val src = yellowSlot.src?.get()
            val tap = yellowSlot.onTap
            val left = yellowSlot.until - now
            hideSlot(yellowSlot)
            // 설정창이 다 닫혔으면 앱 탭 줄의 노란 알림이 그대로 보여요
            if (left > 300L && src != null && tap != null) overlayStatus(src, left, tap)
        }
    }

    /** 맨 위에 떠 있는 설정창(작은 창 포함). 막 띄워 아직 화면에 붙지 않은 창도 셈해요. */
    private fun topDialog(): Dialog? =
        openDlgs.asReversed().mapNotNull { it.get() }.firstOrNull { it.isShowing && it.window != null }

    /** 설정창이 떠 있는지(알림을 그 위에 띄워야 하는지) */
    fun hasOpenDialog(): Boolean = topDialog() != null

    /** 창 dlg 위에 알림 칸을 띄워요. 막 띄운 창이 아직 화면에 붙지 않았으면 붙은 뒤에 띄워요. */
    private fun showSlot(s: OverSlot, dlg: Dialog, pop: android.widget.PopupWindow, ms: Long, place: (android.widget.PopupWindow, View) -> Unit) {
        hideSlot(s)
        val decor = dlg.window?.decorView ?: return
        s.pop = pop
        s.owner = java.lang.ref.WeakReference(dlg)
        val go = Runnable {
            if (s.pop !== pop || !dlg.isShowing) return@Runnable
            try { place(pop, decor) } catch (_: Throwable) { s.pop = null; s.owner = null; return@Runnable }
            noteMain.postDelayed(s.hide, if (ms > 0) ms else 2600L)
        }
        if (decor.windowToken != null) go.run() else decor.post(go)
    }

    private fun overPop(content: View, w: Int, h: Int, ctx: Context): android.widget.PopupWindow =
        android.widget.PopupWindow(content, w, h, false).apply {
            isTouchable = true
            isOutsideTouchable = false
            elevation = LawUi.dp(ctx, 12f).toFloat()
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        }

    /**
     * 설정창이 떠 있으면 알림을 설정창 위, 화면 아래 가운데에 ms 동안 띄우고 참을 돌려줘요.
     * 설정창은 앱 화면 위의 따로 뜬 창이라 앱 화면 아래 알림은 그 뒤에 가려지기 때문이에요. 떠 있지 않으면 거짓.
     */
    fun overlayNotice(msg: String, ms: Long): Boolean {
        if (msg.isBlank()) return false
        val dlg = topDialog() ?: return false
        val ctx = dlg.context
        val dm = ctx.resources.displayMetrics
        val tv = TextView(ctx).apply {
            LawFonts.apply(this, 400)
            text = msg
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            background = LawUi.roundBg(ctx, Color.argb(235, 51, 61, 75), 0, 8f)
            setPadding(LawUi.dp(ctx, 14f), LawUi.dp(ctx, 7f), LawUi.dp(ctx, 14f), LawUi.dp(ctx, 7f))
            maxWidth = max(LawUi.dp(ctx, 120f), dm.widthPixels - LawUi.dp(ctx, 24f))
            setOnClickListener { hideSlot(darkSlot) }
        }
        val pop = overPop(tv, ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, ctx)
        showSlot(darkSlot, dlg, pop, ms) { p, d -> p.showAtLocation(d, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL, 0, LawUi.dp(ctx, 20f)) }
        darkSlot.msg = msg
        darkSlot.until = android.os.SystemClock.uptimeMillis() + (if (ms > 0) ms else 2600L)
        return true
    }

    /**
     * 설정창이 떠 있으면 앱 위 탭 줄의 노란 알림 src와 같은 모양을 같은 자리(설정창 위)에 ms 동안 띄우고 참을 돌려줘요.
     * 누르면 닫고 onTap을 불러요. 설정창이 없거나 src가 아직 그려지지 않았으면 거짓.
     */
    fun overlayStatus(src: TextView, ms: Long, onTap: () -> Unit): Boolean {
        val dlg = topDialog() ?: return false
        if (src.width <= 0 || src.height <= 0 || !src.isAttachedToWindow) return false
        val ctx = dlg.context
        val loc = IntArray(2)
        src.getLocationOnScreen(loc)
        var w = src.width
        // 설정창 머리줄과 같은 높이면 [×]를 덮지 않게 그 왼쪽으로 옮겨요
        dlg.window?.decorView?.findViewWithTag<View>("settings_close")?.takeIf { it.isShown }?.let { x ->
            val xl = IntArray(2)
            x.getLocationOnScreen(xl)
            val gap = LawUi.dp(ctx, 8f)
            val sameRow = loc[1] < xl[1] + x.height && xl[1] < loc[1] + src.height
            if (sameRow && loc[0] < xl[0] + x.width && loc[0] + w > xl[0] - gap) {
                val right = xl[0] - gap
                loc[0] = max(gap, right - w)
                w = min(w, right - loc[0])
            }
        }
        if (w < LawUi.dp(ctx, 60f)) return false
        val tv = TextView(ctx).apply {
            typeface = src.typeface
            text = src.text
            setTextColor(src.currentTextColor)
            setTextSize(TypedValue.COMPLEX_UNIT_PX, src.textSize)
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
            gravity = src.gravity
            setPadding(src.paddingLeft, src.paddingTop, src.paddingRight, src.paddingBottom)
            background = src.background?.constantState?.newDrawable()?.mutate()
            setOnClickListener { hideSlot(yellowSlot); onTap() }
        }
        val pop = overPop(tv, w, src.height, ctx).apply { setIsLaidOutInScreen(true) }
        showSlot(yellowSlot, dlg, pop, ms) { p, d -> p.showAtLocation(d, Gravity.NO_GRAVITY, loc[0], loc[1]) }
        yellowSlot.until = android.os.SystemClock.uptimeMillis() + (if (ms > 0) ms else 2600L)
        yellowSlot.src = java.lang.ref.WeakReference(src)
        yellowSlot.onTap = onTap
        return true
    }

    /**
     * 설정창을 띄워요. initialSection이 비었거나 "overview"면 마지막으로 본 장을 열어요.
     * onBack: 기기 뒤로 가기를 받을 곳. 참을 돌려주면 창을 그대로 두고, 없거나 거짓이면 창을 닫아요.
     */
    fun show(ctx: Context, nav: LawNav, initialSection: String = "", focusFormulaId: String = "", onBack: (() -> Boolean)? = null): Dialog {
        val dlg = Dialog(ctx)
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dlg.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        dlg.setCanceledOnTouchOutside(true)

        val size = currentDialogSize(ctx)

        var cleanupRef: (() -> Unit)? = null
        val content = buildContentView(
            ctx = ctx,
            nav = nav,
            initialSection = initialSection,
            focusFormulaId = focusFormulaId,
            forcedWidthDp = size.wDp.toInt(),
            onDismiss = { dlg.dismiss() },
            onCleanupReady = { cleanupRef = it }
        )
        // 회전·화면 나누기로 앱 창 크기가 바뀌면 설정창 창 크기도 새 화면 기준으로 다시 맞춥니다.
        val holder = object : FrameLayout(ctx) {
            override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
                super.onConfigurationChanged(newConfig)
                post { if (dlg.isShowing) applyWindowSize(ctx, dlg, currentDialogSize(ctx)) }
            }
        }
        holder.addView(content, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        dlg.setOnDismissListener {
            untrackNoticeDialog(dlg)
            cleanupRef?.invoke()
        }
        // Esc: 글 칸에 쓰는 중이 아니면 닫아요. 뒤로 가기: onBack이 받으면 창을 그대로 둬요.
        dlg.setOnKeyListener { _, keyCode, ev ->
            when (keyCode) {
                KeyEvent.KEYCODE_ESCAPE -> {
                    if (dlg.currentFocus !is EditText && ev.action == KeyEvent.ACTION_UP) dlg.dismiss()
                    true
                }
                KeyEvent.KEYCODE_BACK -> {
                    val cb = onBack
                    if (cb == null) false
                    else {
                        if (ev.action == KeyEvent.ACTION_UP && !cb()) dlg.dismiss()
                        true
                    }
                }
                else -> false
            }
        }
        dlg.setContentView(holder)
        applyWindowSize(ctx, dlg, size)
        dlg.window?.let { w ->
            w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            w.setDimAmount(0.36f)
            w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
        dlg.show()
        trackNoticeDialog(dlg)
        return dlg
    }

    /**
     * 설정창 전체 뷰 트리를 독립 조립합니다(다이얼로그·시각 스냅샷·단위 테스트 공용).
     */
    fun buildContentView(
        ctx: Context,
        nav: LawNav,
        initialSection: String = "overview",
        focusFormulaId: String = "",
        initialSearch: String = "",
        forcedWidthDp: Int = 0,
        onDismiss: (() -> Unit)? = null,
        onCleanupReady: ((() -> Unit) -> Unit)? = null
    ): View {
        LawFonts.init(ctx)
        return SettingsHost(ctx, nav, initialSection, focusFormulaId, initialSearch, forcedWidthDp, onDismiss, onCleanupReady).build()
    }

    /**
     * 설정창 한 벌이 함께 쓰는 상태(지금 장, 검색어, 펼친 계산식, 고른 지침·AI)와 화면 틀, 카드를 그리는 공용 도구.
     * AI 장 카드는 LawSettingsAi.kt, 계산식 장은 LawSettingsCalc.kt에 이 클래스의 확장 함수로 나눠 둡니다.
     */
    internal class SettingsHost(
        val ctx: Context,
        val nav: LawNav,
        initialSection: String,
        focusFormulaId: String,
        initialSearch: String,
        forcedWidthDp: Int,
        val onDismiss: (() -> Unit)?,
        onCleanupReady: ((() -> Unit) -> Unit)?
    ) {
        val main = Handler(Looper.getMainLooper())
        val sections = buildTreeSections()
        private val firstPlace = resolveSection(initialSection)
        var curSec = firstPlace.first
        var searchQuery = initialSearch.trim()
        val expandedGroups = HashSet<String>().apply { add(curSec) }
        val openFormulaIds = HashSet<String>().apply { if (focusFormulaId.isNotEmpty()) add(focusFormulaId) }
        val openExprIds = HashSet<String>()
        var selectedPromptId = "mark"
        var selectedModelProv = LawSet.effectiveProvider().ifEmpty { "claude" }
        private var modelsJson = JSONObject()
        private var modelsAsked = false
        /** AI 회사별 모델 목록. 처음 읽을 때 화면 스레드 밖에서 받아 오고, 받으면 AI 장을 다시 그려요. */
        var cachedModelsJson: JSONObject
            get() {
                if (!modelsAsked) {
                    modelsAsked = true
                    // PC를 거치면 기다릴 수 있어 화면 스레드 밖에서 받아요.
                    Thread({
                        val m = try { LawApi.models() } catch (_: Throwable) { JSONObject() }
                        main.post {
                            if (!alive) return@post
                            modelsJson = m
                            if ((curSec == "ai" || curSec == "keys") && searchQuery.isEmpty() && rootFrame.findFocus() !is EditText) renderAll()
                        }
                    }, "settings-models").start()
                }
                return modelsJson
            }
            set(v) { modelsAsked = true; modelsJson = v }
        var alive = true
        /** 다시 그리는 중이면 참(지워지는 칸의 글쇠 잃음으로 값을 다시 넣지 않게) */
        private var rendering = false
        /** 다 그린 뒤 내려갈 자리(장 안 카드)와 반짝일 계산식 */
        private var pendingAnchor = firstPlace.second
        private var pendingFlash = focusFormulaId

        val dm = ctx.resources.displayMetrics
        val effWDp = if (forcedWidthDp > 0) forcedWidthDp.toFloat() else currentDialogSize(ctx).wDp
        val isWide = effWDp > 592f
        val sideWDp = 210f

        init {
            if (firstPlace.second.startsWith("need.")) needSub = firstPlace.second.removePrefix("need.")
            if (firstPlace.second == "view.hl") openFolds.add("view_hl")
            lastSec = curSec
        }

        val rootFrame = FrameLayout(ctx).apply {
            background = LawUi.roundBg(ctx, Color.WHITE, LawUi.LINE, 14f, 1f)
            clipToOutline = true
        }

        /** 머리줄 오른쪽 '저장했어요' 알약 */
        private val savedPill = TextView(ctx).apply {
            LawFonts.apply(this, 500)
            text = "저장했어요"
            tag = "settings_saved"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(12.5f))
            setTextColor(C_SAVED_TEXT)
            background = LawUi.roundBg(ctx, C_SAVED_BG, C_SAVED_LINE, 999f, 1f)
            setPadding(LawUi.dp(ctx, 10f), LawUi.dp(ctx, 2f), LawUi.dp(ctx, 10f), LawUi.dp(ctx, 2f))
            visibility = View.INVISIBLE
        }
        private val hideSaved = Runnable { savedPill.visibility = View.INVISIBLE }

        /** 값을 바꾼 뒤 머리줄의 '저장했어요'를 1.4초 띄워요. */
        fun flashSaved() {
            savedPill.visibility = View.VISIBLE
            savedPill.removeCallbacks(hideSaved)
            savedPill.postDelayed(hideSaved, 1400)
        }

        val sidePanel = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(LawUi.PANEL)
        }
        val searchEd = LawUi.inputBox(ctx, "설정 · 계산식 검색…").apply {
            tag = "settings_search_input"
            setText(searchQuery)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(12.5f))
            setPadding(LawUi.dp(ctx, 10f), LawUi.dp(ctx, 6f), LawUi.dp(ctx, 10f), LawUi.dp(ctx, 6f))
        }
        val navScroll = ScrollView(ctx).apply { tag = "nav_tree" }
        val navCol = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(LawUi.dp(ctx, 8f), LawUi.dp(ctx, 4f), LawUi.dp(ctx, 8f), LawUi.dp(ctx, 12f))
        }
        private val navStripScroll = HorizontalScrollView(ctx).apply {
            tag = "nav_strip"
            isHorizontalScrollBarEnabled = false
            setBackgroundColor(LawUi.PANEL)
        }
        private val navStrip = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(LawUi.dp(ctx, 8f), LawUi.dp(ctx, 6f), LawUi.dp(ctx, 8f), LawUi.dp(ctx, 6f))
        }
        init {
            navScroll.addView(navCol)
            navStripScroll.addView(navStrip)
        }

        // 오른쪽 스크롤 본문
        val detailScroll = ScrollView(ctx).apply {
            setBackgroundColor(Color.WHITE)
            isFillViewport = true
        }
        val detailOuter = FrameLayout(ctx).apply {
            tag = "settings_detail_outer"
            if (isWide) setPadding(LawUi.dp(ctx, 22f), LawUi.dp(ctx, 18f), LawUi.dp(ctx, 22f), LawUi.dp(ctx, 32f))
            else setPadding(LawUi.dp(ctx, 14f), LawUi.dp(ctx, 14f), LawUi.dp(ctx, 14f), LawUi.dp(ctx, 24f))
        }
        // 카드 열 폭은 측정할 때 min(안쪽 여백 사이 실제 폭, 740dp)로 정합니다.
        val detailCol = LawMaxWidthColumn(ctx, LawUi.dp(ctx, 740f)).apply {
            tag = "settings_detail_col"
        }
        init {
            detailOuter.addView(detailCol, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL))
            detailScroll.addView(detailOuter, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }

        init {
            val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
            // 머리줄: 제목 · 저장했어요 · 닫기
            val head = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundColor(Color.WHITE)
                setPadding(LawUi.dp(ctx, 16f), LawUi.dp(ctx, 10f), LawUi.dp(ctx, 10f), LawUi.dp(ctx, 10f))
            }
            head.addView(TextView(ctx).apply {
                LawFonts.apply(this, 700)
                text = "설정 및 설명"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(16f))
                setTextColor(LawUi.TEXT)
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            head.addView(savedPill, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                rightMargin = LawUi.dp(ctx, 10f)
            })
            if (onDismiss != null) {
                head.addView(LawUi.flatBtn(ctx, "×", padH = 9f, padV = 2f) { onDismiss.invoke() }.apply {
                    tag = "settings_close"
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(18f))
                    contentDescription = "닫기"
                    tooltipText = "닫기 (Esc)"
                })
            }
            col.addView(head)
            col.addView(LawUi.divider(ctx))

            if (isWide) {
                sidePanel.addView(searchEd, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    leftMargin = LawUi.dp(ctx, 10f); rightMargin = LawUi.dp(ctx, 10f)
                    topMargin = LawUi.dp(ctx, 10f); bottomMargin = LawUi.dp(ctx, 6f)
                })
                sidePanel.addView(navScroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
                val split = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
                split.addView(sidePanel, LinearLayout.LayoutParams(LawUi.dp(ctx, sideWDp), ViewGroup.LayoutParams.MATCH_PARENT))
                split.addView(View(ctx).apply { setBackgroundColor(LawUi.LINE) }, LinearLayout.LayoutParams(1, ViewGroup.LayoutParams.MATCH_PARENT))
                split.addView(detailScroll, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
                col.addView(split, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
            } else {
                val searchRow = FrameLayout(ctx).apply {
                    setBackgroundColor(LawUi.PANEL)
                    setPadding(LawUi.dp(ctx, 10f), LawUi.dp(ctx, 8f), LawUi.dp(ctx, 10f), LawUi.dp(ctx, 2f))
                }
                searchRow.addView(searchEd, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                col.addView(searchRow)
                col.addView(navStripScroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                col.addView(LawUi.divider(ctx))
                col.addView(detailScroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
            }
            rootFrame.addView(col, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }

        lateinit var renderAll: () -> Unit

        // 의견 보내기 실시간 맞추기 + ChatGPT 로그인·로그아웃 뒤 고쳐 그리기
        var fbSyncRef: (() -> Unit)? = null
        var renderedAiMode = LawSet.aiMode
        val gptRefreshers = ArrayList<() -> Unit>()
        val fbListener: (String) -> Unit = { skip -> if (skip != "settings") fbSyncRef?.invoke() }
        val setListener: () -> Unit = {
            if (alive && !rendering) {
                if (gptRefreshers.isNotEmpty() && renderedAiMode == LawSet.aiMode) {
                    // ChatGPT 상태 영역만 그 자리에서 고쳐 써서 쓰던 글 칸의 내용과 글쇠를 지켜요.
                    for (fn in gptRefreshers) fn()
                } else if ((curSec == "ai" || curSec == "keys" || curSec == "pdf") && searchQuery.isEmpty() && rootFrame.findFocus() !is EditText) {
                    renderAll()
                }
            }
        }
        init {
            LawSet.FeedbackState.addListener(fbListener)
            LawSet.addListener(setListener)
            onCleanupReady?.invoke {
                alive = false
                LawSet.FeedbackState.removeListener(fbListener)
                LawSet.removeListener(setListener)
            }
        }

        val fetchingModelProvs = HashSet<String>()

        /** 장(또는 장 안의 자리)으로 가요. formulaId를 주면 계산식 장에서 그 카드를 펼쳐 그 자리로 내려가 반짝여요. */
        fun goSection(secId: String, formulaId: String = "") {
            searchQuery = ""
            if (searchEd.text.toString().isNotEmpty()) searchEd.setText("")
            val (chap, child) = resolveSection(secId)
            curSec = chap
            lastSec = chap
            expandedGroups.add(chap)
            if (child.startsWith("need.")) needSub = child.removePrefix("need.")
            if (child == "view.hl") openFolds.add("view_hl")
            pendingAnchor = if (child.isNotEmpty() && !child.startsWith("need.")) child else ""
            if (formulaId.isNotEmpty()) {
                openFormulaIds.add(formulaId)
                pendingFlash = formulaId
            }
            if (chap == "paper") loadPaper()
            renderAll()
            afterRenderScroll()
        }

        /** 계산식 장의 그 카드로 가요(바로 가기 카드의 단추). 카드를 펼쳐 그 자리로 내려가 잠깐 파랗게 알려요. */
        private fun jumpToCalc(cardId: String) = jumpToCalcCard(cardId)

        /** 다 그린 뒤: 반짝일 계산식이 있으면 그 카드로, 장 안 자리가 있으면 그 카드로, 없으면 맨 위로. */
        private fun afterRenderScroll() {
            val flash = pendingFlash
            val anchor = pendingAnchor
            pendingFlash = ""
            pendingAnchor = ""
            detailScroll.post {
                if (flash.isNotEmpty()) {
                    val card = detailCol.findViewWithTag<View>("calc_card_$flash")
                    if (card != null) {
                        detailScroll.smoothScrollTo(0, offsetInScroll(card))
                        flashCard(card)
                        return@post
                    }
                }
                if (anchor.isNotEmpty()) {
                    val v = detailCol.findViewWithTag<View>("anchor:$anchor")
                    if (v != null) {
                        detailScroll.scrollTo(0, max(0, offsetInScroll(v) - LawUi.dp(ctx, 8f)))
                        return@post
                    }
                }
                detailScroll.scrollTo(0, 0)
            }
        }

        private fun offsetInScroll(v: View): Int {
            var y = 0
            var cur: View? = v
            while (cur != null && cur !== detailScroll) {
                y += cur.top
                cur = cur.parent as? View
            }
            return max(0, y)
        }

        private fun flashCard(v: View) {
            val ring = GradientDrawable().apply {
                cornerRadius = LawUi.dp(ctx, 11f).toFloat()
                setStroke(LawUi.dp(ctx, 2f), LawUi.ACCENT)
                setColor(Color.TRANSPARENT)
            }
            v.foreground = ring
            v.postDelayed({ v.foreground = null }, 1200)
        }

        // ───────── 공용 모양 ─────────

        private fun hl(text: String, q: String): CharSequence = if (q.isNotEmpty()) LawUi.highlightFound(text, q) else text

        private fun tv(text: CharSequence, sizeSp: Float, color: Int = LawUi.TEXT, weight: Int = 400): TextView = TextView(ctx).apply {
            LawFonts.apply(this, weight)
            this.text = text
            setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(sizeSp))
            setTextColor(color)
            setLineSpacing(0f, 1.18f)
        }

        private fun mw(top: Float = 0f, bottom: Float = 0f) =
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = LawUi.dp(ctx, top); bottomMargin = LawUi.dp(ctx, bottom)
            }

        private fun ww(top: Float = 0f, bottom: Float = 0f, left: Float = 0f) =
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = LawUi.dp(ctx, top); bottomMargin = LawUi.dp(ctx, bottom); leftMargin = LawUi.dp(ctx, left)
            }

        private fun say(msg: String, @Suppress("UNUSED_PARAMETER") kind: String = "info", ms: Long = 2600L) = nav.toast(msg, ms)

        private fun hideKeyboard(v: View) {
            try {
                (ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)?.hideSoftInputFromWindow(v.windowToken, 0)
            } catch (_: Throwable) {}
        }

        /** 장 제목과 첫 글 */
        fun addHeading(parent: LinearLayout, title: String, sub: String = "", q: String = "") {
            parent.addView(tv(hl(title, q), 16f, LawUi.TEXT, 700), mw(bottom = 6f))
            if (sub.isNotEmpty()) {
                parent.addView(tv(hl(sub, q), 13f, LawUi.SUBTLE).apply { setLineSpacing(0f, 1.3f) }, mw(bottom = 16f))
            } else {
                parent.addView(View(ctx), LinearLayout.LayoutParams(1, LawUi.dp(ctx, 6f)))
            }
        }

        /** 카드 하나(옅은 바탕, 테두리, 둥근 모서리). 제목을 주면 맨 위에 굵게 씁니다. modified는 예전 호출과 맞추려고 남겨 둔 인자예요. */
        @Suppress("UNUSED_PARAMETER")
        fun addCard(parent: LinearLayout, title: String = "", q: String = "", modified: Boolean = false, builder: (LinearLayout) -> Unit): LinearLayout {
            val card = smCard(parent)
            if (title.isNotEmpty()) cardT(card, title, q)
            builder(card)
            return card
        }

        private fun smCard(parent: LinearLayout, anchor: String = "", bottom: Float = 12f): LinearLayout {
            val card = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                background = LawUi.roundBg(ctx, C_CARD, LawUi.LINE, 11f, 1f)
                setPadding(LawUi.dp(ctx, 16f), LawUi.dp(ctx, 14f), LawUi.dp(ctx, 16f), LawUi.dp(ctx, 14f))
                if (anchor.isNotEmpty()) tag = "anchor:$anchor"
            }
            parent.addView(card, mw(bottom = bottom))
            return card
        }

        private fun cardT(card: LinearLayout, title: String, q: String = "") =
            card.addView(tv(hl(title, q), 14f, LawUi.TEXT, 600), mw(bottom = 4f))

        private fun cardD(card: LinearLayout, desc: CharSequence, q: String = "", bottom: Float = 10f) =
            card.addView(tv(if (desc is String) hl(desc, q) else desc, 12.5f, LawUi.SUBTLE).apply { setLineSpacing(0f, 1.3f) }, mw(bottom = bottom))

        /** 단계 이름(1단계. …) */
        private fun stepH(card: LinearLayout, text: String, q: String = "") =
            card.addView(tv(hl(text, q), 12f, C_ON_TEXT, 700).apply { letterSpacing = 0.01f }, mw(bottom = 6f))

        /** 카드 안에서 윗줄을 긋고 이어 쓰는 칸 */
        private fun sepBlock(card: LinearLayout): LinearLayout {
            card.addView(View(ctx).apply { setBackgroundColor(LawUi.LINE) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1).apply {
                topMargin = LawUi.dp(ctx, 12f)
            })
            val b = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(0, LawUi.dp(ctx, 12f), 0, 0) }
            card.addView(b, mw())
            return b
        }

        /** 고르기 칸 하나(굵은 이름 + 작은 설명). 고른 것은 파란 테두리와 옅은 파랑 바탕. */
        private fun choice(title: String, desc: String, on: Boolean, tagStr: String, q: String = "", onClick: () -> Unit): LinearLayout =
            LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                tag = tagStr
                isSelected = on
                background = if (on) LawUi.roundBg(ctx, C_ON_BG, LawUi.ACCENT, 9f, 1.6f) else LawUi.roundBg(ctx, Color.WHITE, LawUi.LINE, 9f, 1f)
                setPadding(LawUi.dp(ctx, 12f), LawUi.dp(ctx, 9f), LawUi.dp(ctx, 12f), LawUi.dp(ctx, 9f))
                addView(tv(hl(title, q), 13f, LawUi.TEXT, 700), mw())
                if (desc.isNotEmpty()) addView(tv(hl(desc, q), 12f, LawUi.SUBTLE), mw(top = 2f))
                isClickable = true
                setOnClickListener { onClick() }
            }

        private fun choices(parent: LinearLayout, items: List<Triple<String, String, String>>, cur: String?, tagPrefix: String, q: String = "", bottom: Float = 0f, onPick: (String) -> Unit) {
            val flow = LawChoiceFlow(ctx)
            for ((v, t, d) in items) flow.addView(choice(t, d, cur == v, "$tagPrefix:$v", q) { onPick(v) })
            parent.addView(flow, mw(bottom = bottom))
        }

        /** 숫자 칸: [−] 숫자 [+] 단위. 단추는 칸의 숫자에 한 단계를 더하거나 빼고, 쓴 숫자는 완료·칸 벗어남에서 반올림해 범위 안으로 맞춰요. */
        private fun numBox(tagStr: String, cur: () -> Int, minV: Int, maxV: Int, step: Int, unit: String, onSet: (Int) -> Unit): LinearLayout {
            val box = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = LawUi.roundBg(ctx, Color.WHITE, LawUi.LINE, 8f, 1f)
                setPadding(LawUi.dp(ctx, 6f), LawUi.dp(ctx, 3f), LawUi.dp(ctx, 8f), LawUi.dp(ctx, 3f))
            }
            val ed = EditText(ctx).apply {
                LawFonts.apply(this, 600)
                tag = "num:$tagStr"
                setText(cur().toString())
                setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(13.5f))
                setTextColor(LawUi.TEXT)
                gravity = Gravity.CENTER
                isSingleLine = true
                inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_SIGNED or InputType.TYPE_NUMBER_FLAG_DECIMAL
                imeOptions = EditorInfo.IME_ACTION_DONE
                background = LawUi.roundBg(ctx, Color.WHITE, LawUi.LINE, 6f, 1f)
                setPadding(LawUi.dp(ctx, 4f), LawUi.dp(ctx, 3f), LawUi.dp(ctx, 4f), LawUi.dp(ctx, 3f))
            }
            fun commit(raw: String) {
                val s = raw.trim()
                val d = if (s.isEmpty()) 0.0 else s.toDoubleOrNull()
                var v = if (d == null || d.isNaN() || d.isInfinite()) cur() else Math.round(d).toInt()
                v = v.coerceIn(minV, maxV)
                if (ed.text.toString() != v.toString()) ed.setText(v.toString())
                onSet(v)
                flashSaved()
            }
            fun stepBtn(label: String, delta: Int, t: String) = TextView(ctx).apply {
                LawFonts.apply(this, 700)
                text = label
                tag = t
                gravity = Gravity.CENTER
                setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(14f))
                setTextColor(LawUi.TEXT)
                background = LawUi.roundBg(ctx, LawUi.PANEL, LawUi.LINE, 6f, 1f)
                setOnClickListener {
                    val base = ed.text.toString().trim().let { if (it.isEmpty()) 0.0 else it.toDoubleOrNull() } ?: Double.NaN
                    commit((base + delta).toString())
                }
            }
            ed.setOnEditorActionListener { v, action, ev ->
                val enter = ev != null && ev.keyCode == KeyEvent.KEYCODE_ENTER && ev.action == KeyEvent.ACTION_DOWN
                if (action == EditorInfo.IME_ACTION_DONE || enter) {
                    commit(ed.text.toString())
                    hideKeyboard(v)
                    v.clearFocus()
                    true
                } else false
            }
            ed.setOnFocusChangeListener { _, has ->
                if (!has && !rendering && ed.text.toString() != cur().toString()) commit(ed.text.toString())
            }
            box.addView(stepBtn("−", -step, "num_minus:$tagStr"), LinearLayout.LayoutParams(LawUi.dp(ctx, 28f), LawUi.dp(ctx, 26f)))
            box.addView(ed, LinearLayout.LayoutParams(LawUi.dp(ctx, 68f), ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                leftMargin = LawUi.dp(ctx, 6f); rightMargin = LawUi.dp(ctx, 6f)
            })
            box.addView(stepBtn("+", step, "num_plus:$tagStr"), LinearLayout.LayoutParams(LawUi.dp(ctx, 28f), LawUi.dp(ctx, 26f)))
            if (unit.isNotEmpty()) box.addView(tv(unit, 13f, LawUi.TEXT), ww(left = 6f))
            return box
        }

        /** 접고 펴는 칸. 열림 상태는 앱이 켜져 있는 동안 기억해요. 안쪽 칸을 돌려줘요. */
        private fun fold(parent: LinearLayout, key: String, title: String, q: String = "", anchor: String = "", bottom: Float = 10f, top: Float = 0f): LinearLayout {
            val forced = q.isNotEmpty()
            val box = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                background = LawUi.roundBg(ctx, C_CARD, LawUi.LINE, 11f, 1f)
                tag = if (anchor.isNotEmpty()) "anchor:$anchor" else "fold:$key"
            }
            val arrow = tv("▸", 12f, C_ON_TEXT, 600)
            val head = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                tag = "fold_head:$key"
                setPadding(LawUi.dp(ctx, 15f), LawUi.dp(ctx, 11f), LawUi.dp(ctx, 15f), LawUi.dp(ctx, 11f))
                isClickable = true
            }
            head.addView(arrow, ww())
            head.addView(tv(hl(title, q), 13.5f, LawUi.TEXT, 600), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                leftMargin = LawUi.dp(ctx, 8f)
            })
            val line = View(ctx).apply { setBackgroundColor(LawUi.LINE) }
            val body = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                tag = "fold_body:$key"
                setPadding(LawUi.dp(ctx, 15f), LawUi.dp(ctx, 12f), LawUi.dp(ctx, 15f), LawUi.dp(ctx, 14f))
            }
            fun paint(open: Boolean) {
                arrow.text = if (open) "▾" else "▸"
                line.visibility = if (open) View.VISIBLE else View.GONE
                body.visibility = if (open) View.VISIBLE else View.GONE
            }
            paint(forced || key in openFolds)
            head.setOnClickListener {
                val open = body.visibility != View.VISIBLE
                if (open) openFolds.add(key) else openFolds.remove(key)
                paint(open)
            }
            box.addView(head, mw())
            box.addView(line, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1))
            box.addView(body, mw())
            parent.addView(box, mw(top = top, bottom = bottom))
            return body
        }

        /** 계산식으로 가는 바로 가기 카드 */
        private fun jumpCard(parent: LinearLayout, desc: String, label: String, tagStr: String, q: String = "", onClick: () -> Unit) {
            val box = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                background = LawUi.roundBg(ctx, C_JUMP_BG, C_JUMP_LINE, 11f, 1f)
                setPadding(LawUi.dp(ctx, 15f), LawUi.dp(ctx, 12f), LawUi.dp(ctx, 15f), LawUi.dp(ctx, 12f))
            }
            box.addView(tv(hl(desc, q), 12.5f, LawUi.TEXT), mw(bottom = 8f))
            box.addView(TextView(ctx).apply {
                LawFonts.apply(this, 600)
                text = hl(label, q)
                tag = tagStr
                setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(12.5f))
                setTextColor(C_ON_TEXT)
                background = LawUi.roundBg(ctx, Color.WHITE, C_NAV_ON_LINE, 8f, 1f)
                setPadding(LawUi.dp(ctx, 12f), LawUi.dp(ctx, 6f), LawUi.dp(ctx, 12f), LawUi.dp(ctx, 6f))
                setOnClickListener { onClick() }
            }, ww())
            parent.addView(box, mw(top = 12f))
        }

        /** 예전 스위치 줄(AI 장 카드가 씀) */
        fun addSwitchRow(parent: LinearLayout, label: String, desc: String = "", checked: Boolean, q: String = "", onToggle: (Boolean) -> Unit) {
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, LawUi.dp(ctx, 5f), 0, LawUi.dp(ctx, 5f))
            }
            val txtCol = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
            txtCol.addView(tv(hl(label, q), 13f, LawUi.TEXT, 500))
            if (desc.isNotEmpty()) txtCol.addView(tv(hl(desc, q), 11.5f, LawUi.SUBTLE), mw(top = 2f))
            val sw = LawUi.cleanSwitch(ctx, checked) { isChecked -> onToggle(isChecked) }
            row.addView(txtCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = LawUi.dp(ctx, 8f) })
            row.addView(sw)
            parent.addView(row)
        }

        // ───────── 뒤에서 판례보기 서버에 묻기 ─────────

        private fun api(method: String, path: String, body: JSONObject?, timeoutMs: Int = 30_000): JSONObject {
            val r = Route.call(method, path, body?.toString()?.toByteArray(Charsets.UTF_8), timeoutMs, fromPage = true)
            val j = r.json() ?: JSONObject()
            if (!r.ok) throw IllegalStateException(j.optString("error").ifEmpty { "HTTP ${r.code}" })
            return j
        }

        private fun <T> bg(name: String, work: () -> T, done: (T?, Throwable?) -> Unit) {
            Thread({
                var res: T? = null
                var err: Throwable? = null
                try { res = work() } catch (e: Throwable) { err = e }
                main.post { done(res, err) }
            }, name).start()
        }

        // ───────── 1. 화면 보는 법 ─────────

        private fun cardSearchHelp(parent: LinearLayout, q: String) {
            val c = smCard(parent)
            cardT(c, "위 검색창 쓰는 법", q)
            cardD(c, "사건번호만 치면 그 판례 원문과 AI 정리를 열어요. 사건번호와 질문을 함께 쓰면 그 판례를 연 뒤 오른쪽 질문 탭(판례 옆 채팅)에 바로 물어요. 사건번호 없이 질문을 쓰면 새 AI 채팅 탭에서 답해요. 지난 채팅은 채팅 탭 왼쪽 목록(☰)과 판례 화면 왼쪽 목록(≡)의 '최근 채팅'에서 다시 열 수 있어요.", q, bottom = 0f)
        }

        private fun cardHlLegend(parent: LinearLayout, q: String) {
            val c = smCard(parent)
            cardT(c, "원문 AI 형광펜 색 뜻", q)
            val sb = SpannableStringBuilder()
            fun chip(name: String, code: String) {
                val s = sb.length
                sb.append(" ").append(name).append(" ")
                sb.setSpan(BackgroundColorSpan(LawSet.hlColor(code)), s, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                sb.setSpan(android.text.style.ForegroundColorSpan(LawUi.TEXT), s, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            chip("주황", "c"); sb.append(" 결론(요건과 판단 결과) · ")
            chip("분홍", "r"); sb.append(" 논거(왜 그런 결론인지 이유) · ")
            chip("하늘", "p"); sb.append(" 주제(무엇에 대한 말인지) · ")
            chip("연보라", "d"); sb.append(" 예외(< >로 묶임).\n")
            sb.append("법리 상자와 사실적용 상자(왼쪽 초록 세로띠) 모두 같은 기준으로 칠해요. 판례 키워드는 ")
            val s = sb.length
            sb.append("굵은 글씨와 밑줄")
            sb.setSpan(StyleSpan(Typeface.BOLD), s, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            sb.setSpan(UnderlineSpan(), s, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            sb.append("로 표시해요.")
            cardD(c, sb, q, bottom = 0f)
        }

        private fun foldText(parent: LinearLayout, key: String, title: String, body: String, q: String) {
            val b = fold(parent, key, title, q)
            b.addView(tv(hl(body, q), 12.5f, LawUi.SUBTLE).apply { setLineSpacing(0f, 1.3f) }, mw())
        }

        private fun foldPdfLong(parent: LinearLayout, q: String) =
            foldText(parent, "help_pdf", "PDF 형광펜·펜 길게 누르기", "PDF 화면에서 형광펜·펜 버튼을 길게 누르면 굵기·색·투명도를 바로 설정할 수 있어요.", q)

        private fun foldLongPress(parent: LinearLayout, q: String) =
            foldText(parent, "help_press", "문장 길게 누르기 · 오른쪽 클릭", "법리 문장의 어구 덩어리를 길게 누르거나 오른쪽 클릭하면 색을 바꾸거나 앞 덩어리와 잇고 끊을 수 있어요. 같은 메뉴 맨 위의 [이 법리 AI에게 질문하기]를 누르면 새 AI 채팅 탭이 열리고 질문 칸에 「고른 법리」(사건번호)가 들어가요. 보내지는 않으니 이어서 물을 말을 쓰면 돼요. [이 판례 보며 AI에게 묻기]는 오른쪽 판 질문 칸에 그 문장을 넣어요. [이 법리 새 탭에서 보기], [이 법리만 정리]도 같은 메뉴에 있어요. PDF에서 글을 고르거나 형광펜·밑줄을 길게 눌러도 [이 법리 AI에게 질문하기]가 떠요. 조문 점선을 길게 누르면 [이 조문 새 탭에서 보기]와 [복사]가 떠요.", q)

        private fun foldMyHl(parent: LinearLayout, q: String) =
            foldText(parent, "help_myhl", "내가 직접 칠하는 형광펜", "위 줄 [형광펜 ▾]을 누르면 직접 칠하는 도구 줄이 열려요. 색 6가지(주제·결론·논거·예외·덜 중요한 내용·판례 키워드)와 빨간 밑줄, 지우개, 범위 고르기(사각형·자유형)를 써요. AI 형광펜과 따로 저장해서 AI에게 다시 물어도 내가 칠한 것은 남아요.", q)

        /** 사용하는 AI에게 붙여 넣을 이 앱 사용법 */
        private fun aiManualText(): String = buildString {
            appendLine("# ${if (AppEdition.isPublic) "Law Player" else "LawPlayer-Personal"} 사용법 (AI 참고용)")
            appendLine("- 판결문 원문을 왼쪽에 두고 오른쪽에서 AI 정리·조문·질문을 함께 보는 안드로이드 앱입니다. PDF를 열어 S펜으로 필기할 수도 있습니다.")
            appendLine("- 설정 및 설명 창의 장: " + sections.joinToString(" / ") { it.name })
            appendLine("- 답할 AI와 연결 방식(끄기, ChatGPT 구독 로그인, API 키)은 '2. AI · 실행 방식', 키는 '5. API 키 · 연결'에서 정합니다.")
            appendLine("- 앱에서 쓰는 계산식 ${LawSettingsCalc.formulas().size}종은 '계산식' 장에서 보고 수치를 바꿀 수 있습니다.")
            appendLine("- 소스코드: https://github.com/MuDawnLab/LawPlayer")
        }

        private fun cardAiText(parent: LinearLayout, q: String) {
            val c = smCard(parent, bottom = 0f)
            cardT(c, "AI용 사용법 (1클릭 복사)", q)
            cardD(c, "사용하시는 AI(ChatGPT·Claude 등)에게 이 앱의 기능이나 설정 방법을 물어볼 때 아래 안내 텍스트를 그대로 붙여 넣으면 정확히 안내받을 수 있습니다.", q, bottom = 8f)
            c.addView(LawUi.pillBtn(ctx, "AI용 사용법 복사하기", primary = true) {
                val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                cm?.setPrimaryClip(ClipData.newPlainText("LawPlayer AI Guide", aiManualText()))
                say("AI용 사용법을 클립보드에 복사했습니다.", "ok")
            }, ww())
        }

        private fun renderHelp() {
            addHeading(detailCol, "1. 화면 보는 법", "판결문 원문을 왼쪽에 두고, 오른쪽에서 AI 정리와 조문·질문을 함께 봅니다. 자주 쓰는 기능과 색 뜻을 정리했어요.")
            cardSearchHelp(detailCol, "")
            cardHlLegend(detailCol, "")
            foldPdfLong(detailCol, "")
            foldLongPress(detailCol, "")
            foldMyHl(detailCol, "")
            cardAiText(detailCol, "")
        }

        // ───────── 3. 내게 필요한 버튼 ─────────

        private fun needToggleCard(parent: LinearLayout, q: String) {
            val c = smCard(parent, anchor = "need.toggle")
            val box = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                background = LawUi.roundBg(ctx, LawUi.PANEL, LawUi.LINE, 8f, 1f)
                setPadding(LawUi.dp(ctx, 9f), LawUi.dp(ctx, 6f), LawUi.dp(ctx, 9f), LawUi.dp(ctx, 8f))
            }
            box.addView(tv(hl("내게 필요한 것", q), 13.5f, LawUi.TEXT, 600), mw(top = 4f, bottom = 2f))
            for (g in LawPrompts.NEED_GROUPS) {
                val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
                row.addView(tv(hl(g.name, q), 12.5f, LawUi.TEXT, 700), LinearLayout.LayoutParams(LawUi.dp(ctx, 74f), ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    rightMargin = LawUi.dp(ctx, 6f)
                })
                val flow = LawFlowLayout(ctx, hGapDp = 6f, vGapDp = 6f)
                for (item in g.items) {
                    val on = LawSet.needOn(item.key)
                    flow.addView(TextView(ctx).apply {
                        LawFonts.apply(this, if (on) 600 else 500)
                        text = hl(item.name, q)
                        tag = "need_btn:${item.key}"
                        isSelected = on
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(12.5f))
                        setTextColor(if (on) Color.WHITE else LawUi.TEXT)
                        background = if (on) LawUi.roundBg(ctx, LawUi.ACCENT, LawUi.ACCENT, 6f, 1f) else LawUi.roundBg(ctx, Color.WHITE, LawUi.LINE, 6f, 1f)
                        setPadding(LawUi.dp(ctx, 8f), LawUi.dp(ctx, 3f), LawUi.dp(ctx, 8f), LawUi.dp(ctx, 3f))
                        setOnClickListener {
                            LawSet.setNeed(item.key, !LawSet.needOn(item.key))
                            flashSaved()
                            renderAll()
                        }
                    })
                }
                row.addView(flow, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                box.addView(row, mw(top = 4f, bottom = 4f))
            }
            box.addView(tv(hl("켠 것만 AI 정리 칸과 실행 방식 목록에 나와요. 여럿 골라도 돼요. 배경 검색·사실·적용·검토 같은 공통 칸은 늘 있어요. 실무 묶음(전문자료·외국 입법례)은 AI가 인터넷을 찾아 읽어서 켜면 판례마다 사용량이 더 들어요.", q), 12f, LawUi.SUBTLE), mw(top = 2f))
            c.addView(box, mw())
        }

        private fun needOrderCard(parent: LinearLayout, q: String) {
            val c = smCard(parent, anchor = "need.order")
            cardT(c, "오른쪽 판 AI 정리 칸 표시 순서 · 처음부터 펼침", q)
            @Suppress("DEPRECATION")
            val desc: CharSequence = if (q.isNotEmpty()) "왼쪽 손잡이(≡)를 끌거나 ↑ ↓ 버튼으로 순서를 바꿀 수 있어요. 오른쪽 판 AI 정리 탭에서도 각 칸의 ≡를 끌어 바로 순서를 바꿀 수 있어요. 각 줄의 처음부터 펼침을 켜면 판례를 열 때 그 칸이 펼쳐진 채로 보여요."
            else Html.fromHtml("왼쪽 손잡이(<b>≡</b>)를 끌거나 <b>↑ ↓</b> 버튼으로 순서를 바꿀 수 있어요. 오른쪽 판 AI 정리 탭에서도 각 칸의 <b>≡</b>를 끌어 바로 순서를 바꿀 수 있어요. 각 줄의 <b>처음부터 펼침</b>을 켜면 판례를 열 때 그 칸이 펼쳐진 채로 보여요.", Html.FROM_HTML_MODE_LEGACY)
            cardD(c, desc, q, bottom = 0f)
            val list = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; tag = "ord_list" }
            val ord = LawPrompts.orderedNoteCards()
            val open = LawSet.noteOpen().toSet()
            for ((i, kn) in ord.withIndex()) {
                val (k, n) = kn
                val row = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    tag = "ord_row:$k"
                    background = LawUi.roundBg(ctx, Color.WHITE, LawUi.LINE, 8f, 1f)
                    setPadding(LawUi.dp(ctx, 10f), LawUi.dp(ctx, 6f), LawUi.dp(ctx, 10f), LawUi.dp(ctx, 6f))
                }
                row.addView(tv("≡", 15f, LawUi.SUBTLE).apply {
                    tag = "ord_handle:$k"
                    contentDescription = "끌어서 순서 바꾸기"
                    tooltipText = "끌어서 순서 바꾸기"
                    setPadding(LawUi.dp(ctx, 5f), LawUi.dp(ctx, 2f), LawUi.dp(ctx, 5f), LawUi.dp(ctx, 2f))
                }, ww())
                row.addView(tv(hl(n, q), 13f, LawUi.TEXT, 500).apply {
                    isSingleLine = true
                    ellipsize = TextUtils.TruncateAt.END
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = LawUi.dp(ctx, 8f) })
                if (k != "kw") {
                    row.addView(CheckBox(ctx).apply {
                        LawFonts.apply(this, 400)
                        text = "처음부터 펼침"
                        tag = "ord_open:$k"
                        tooltipText = "판례를 열 때 이 칸을 처음부터 펼쳐 둬요"
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(12f))
                        setTextColor(LawUi.SUBTLE)
                        isChecked = k in open
                        setOnCheckedChangeListener { _, chk ->
                            LawSet.setCardOpenDefault(k, chk)
                            flashSaved()
                        }
                    }, ww().apply { rightMargin = LawUi.dp(ctx, 4f) })
                }
                fun mv(label: String, up: Boolean, enabled: Boolean) = TextView(ctx).apply {
                    LawFonts.apply(this, 700)
                    text = label
                    tag = (if (up) "ord_up:" else "ord_down:") + k
                    tooltipText = if (up) "위로" else "아래로"
                    gravity = Gravity.CENTER
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(13f))
                    setTextColor(LawUi.TEXT)
                    background = LawUi.roundBg(ctx, LawUi.PANEL, LawUi.LINE, 6f, 1f)
                    isEnabled = enabled
                    alpha = if (enabled) 1f else 0.35f
                    setOnClickListener {
                        val keys = LawPrompts.orderedNoteCards().map { it.first }.toMutableList()
                        val idx = keys.indexOf(k)
                        if (idx < 0) return@setOnClickListener
                        val to = if (up) idx - 1 else idx + 1
                        if (to < 0 || to >= keys.size) return@setOnClickListener
                        val tmp = keys[idx]; keys[idx] = keys[to]; keys[to] = tmp
                        LawSet.setOrder(keys)
                        flashSaved()
                        renderAll()
                    }
                }
                row.addView(mv("↑", true, i > 0), LinearLayout.LayoutParams(LawUi.dp(ctx, 28f), LawUi.dp(ctx, 26f)).apply { leftMargin = LawUi.dp(ctx, 4f) })
                row.addView(mv("↓", false, i < ord.size - 1), LinearLayout.LayoutParams(LawUi.dp(ctx, 28f), LawUi.dp(ctx, 26f)).apply { leftMargin = LawUi.dp(ctx, 6f) })
                list.addView(row, mw(bottom = if (i < ord.size - 1) 6f else 0f))
            }
            wireDragReorder(list) { next ->
                LawSet.setOrder(next)
                flashSaved()
                renderAll()
            }
            c.addView(list, mw(top = 8f))
            c.addView(LawUi.pillBtn(ctx, "기본 순서로") {
                LawSet.setOrder(emptyList())
                flashSaved()
                renderAll()
            }.apply { tag = "ord_reset" }, ww(top = 10f))
        }

        /**
         * ≡ 손잡이 끌기: 누른 줄을 흐리게 하고, 손가락이 닿은 줄의 위·아래 절반에 따라 놓일 자리 선을 그어요.
         * 놓으면 그 자리로(몇 칸이든) 옮긴 순서를 onCommit에 넘겨요.
         */
        private fun wireDragReorder(list: LinearLayout, onCommit: (List<String>) -> Unit) {
            fun keyOf(v: View) = (v.tag as? String)?.removePrefix("ord_row:").orEmpty()
            fun rows() = (0 until list.childCount).map { list.getChildAt(it) }
            // 손잡이 안의 y를 목록 기준 y로 바꿔요(끄는 동안 목록은 스크롤하지 않아요).
            fun yInList(v: View, y: Float): Float {
                var out = y
                var cur: View? = v
                while (cur != null && cur !== list) {
                    out += cur.top - cur.scrollY
                    cur = cur.parent as? View
                }
                return out
            }
            for (row in rows()) {
                val k = keyOf(row)
                val handle = row.findViewWithTag<View>("ord_handle:$k") ?: continue
                val baseBg = row.background
                var over: View? = null
                var overAfter = false
                fun clearMarks() { for (r in rows()) r.foreground = null }
                fun endDrag() {
                    clearMarks()
                    row.alpha = 1f
                    row.background = baseBg
                }
                handle.setOnTouchListener { v, ev ->
                    when (ev.actionMasked) {
                        MotionEvent.ACTION_DOWN -> {
                            over = null; overAfter = false
                            row.alpha = 0.55f
                            row.background = LawUi.roundBg(ctx, C_DRAG_BG, LawUi.ACCENT, 8f, 1f)
                            v.parent?.requestDisallowInterceptTouchEvent(true)
                            true
                        }
                        MotionEvent.ACTION_MOVE -> {
                            val y = yInList(v, ev.y)
                            val items = rows()
                            var found: View? = null
                            var after = false
                            for (it in items) {
                                if (it === row) continue
                                if (y >= it.top && y <= it.bottom) { found = it; after = y > it.top + it.height / 2f; break }
                            }
                            if (found == null && items.isNotEmpty()) {
                                val first = items.first(); val last = items.last()
                                if (y < first.top) { found = first; after = false }
                                else if (y > last.bottom) { found = last; after = true }
                            }
                            clearMarks()
                            over = found; overAfter = after
                            if (found != null && found !== row) found.foreground = EdgeLineDrawable(LawUi.ACCENT, LawUi.dp(ctx, 3f).toFloat(), !after)
                            true
                        }
                        MotionEvent.ACTION_UP -> {
                            val target = over
                            val after = overAfter
                            endDrag()
                            v.parent?.requestDisallowInterceptTouchEvent(false)
                            if (target != null && target !== row) {
                                val cur = rows().map { keyOf(it) }.filter { it.isNotEmpty() }
                                reorderKeys(cur, k, keyOf(target), after)?.let(onCommit)
                            }
                            true
                        }
                        MotionEvent.ACTION_CANCEL -> {
                            endDrag()
                            v.parent?.requestDisallowInterceptTouchEvent(false)
                            true
                        }
                        else -> false
                    }
                }
            }
        }

        private fun myBtnCard(parent: LinearLayout, q: String) {
            val c = smCard(parent, anchor = "need.custom")
            cardT(c, "내 버튼", q)
            cardD(c, "내가 쓴 지침으로 AI에게 묻는 버튼이에요. AI 정리 칸과 실행 방식 목록에 나오고, 답은 AI가 쓴 글 그대로 보여요. 처음엔 누를 때만 물어요.", q)
            c.addView(LawUi.pillBtn(ctx, "+ 내 버튼 만들기", primary = true) { openMyBtn(null) }.apply { tag = "my_new" }, ww(bottom = 8f))
            val list = LawSet.myBtns()
            if (list.isEmpty()) {
                c.addView(tv("아직 만든 내 버튼이 없어요.", 12.5f, LawUi.SUBTLE), mw())
                return
            }
            for (b in list) {
                val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
                val name = SpannableStringBuilder(hl(b.name.ifBlank { "내 버튼" }, q))
                if (b.web) {
                    val s = name.length
                    name.append("  웹 검색")
                    name.setSpan(android.text.style.ForegroundColorSpan(LawUi.SUBTLE), s, name.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    name.setSpan(android.text.style.RelativeSizeSpan(0.88f), s, name.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                row.addView(tv(name, 13.5f), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                row.addView(LawUi.smallBtn(ctx, "고치기") { openMyBtn(b.id) }.apply { tag = "my_edit:${b.id}" }, ww(left = 6f))
                c.addView(row, mw(top = 2f, bottom = 2f))
            }
        }

        private fun renderNeed() {
            addHeading(detailCol, "3. 내게 필요한 버튼",
                if (AppEdition.isPublic) "원하는 묶음과 버튼만 켜 두세요. 켠 버튼만 AI 정리 칸과 실행 방식 목록에 나와요."
                else "공부나 실무에 필요한 묶음과 버튼만 켜 두세요. 켠 버튼만 AI 정리 칸과 실행 방식 목록에 나와요.")
            val tabs = LawFlowLayout(ctx, hGapDp = 6f, vGapDp = 6f)
            for ((k, l) in listOf("toggle" to "1. 버튼 켜기·끄기", "order" to "2. 순서 · 펼침", "custom" to "3. 내 버튼")) {
                val on = needSub == k
                tabs.addView(TextView(ctx).apply {
                    LawFonts.apply(this, 600)
                    text = l
                    tag = "need_sub:$k"
                    isSelected = on
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(13f))
                    setTextColor(if (on) C_ON_TEXT else LawUi.SUBTLE)
                    background = if (on) LawUi.roundBg(ctx, C_ON_BG, LawUi.ACCENT, 9f, 1f) else LawUi.roundBg(ctx, C_CARD, LawUi.LINE, 9f, 1f)
                    setPadding(LawUi.dp(ctx, 14f), LawUi.dp(ctx, 8f), LawUi.dp(ctx, 14f), LawUi.dp(ctx, 8f))
                    setOnClickListener { needSub = k; renderAll() }
                })
            }
            detailCol.addView(tabs, mw(bottom = 12f))
            when (needSub) {
                "order" -> needOrderCard(detailCol, "")
                "custom" -> myBtnCard(detailCol, "")
                else -> needToggleCard(detailCol, "")
            }
        }

        // ───────── 내 버튼 만들기·고치기 창 ─────────

        private fun openMyBtn(bid: String?) {
            val old = bid?.let { id -> LawSet.myBtns().firstOrNull { it.id == id } }
            val btnId = old?.id ?: run {
                val chars = "0123456789abcdefghijklmnopqrstuvwxyz"
                (1..8).map { chars[(Math.random() * chars.length).toInt().coerceIn(0, chars.length - 1)] }.joinToString("")
            }
            val dlg = Dialog(ctx)
            dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
            dlg.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            var web = old?.web ?: false
            var refFiles = JSONArray()
            var saved = false
            var closed = false

            val col = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                tag = "mybtn_dialog"
                setPadding(LawUi.dp(ctx, 16f), LawUi.dp(ctx, 14f), LawUi.dp(ctx, 16f), LawUi.dp(ctx, 14f))
            }
            col.addView(tv(if (old != null) "내 버튼 고치기" else "내 버튼 만들기", 14f, LawUi.TEXT, 600), mw())
            fun h4(t: String, top: Float = 10f) = col.addView(tv(t, 13f, LawUi.TEXT, 700), mw(top = top, bottom = 4f))
            h4("이름")
            val nameEd = LawUi.inputBox(ctx, "예: 헌법 쟁점").apply {
                tag = "mybtn_name"
                setText(old?.name ?: "")
                filters = arrayOf(InputFilter.LengthFilter(30))
            }
            col.addView(nameEd, mw())
            h4("AI 지침")
            val guideEd = LawUi.inputBox(ctx, "예: 이 판결과 관련된 헌법재판소 결정을 찾아 요지를 정리해 줘.", singleLine = false).apply {
                tag = "mybtn_guide"
                setText(old?.guide ?: "")
                minLines = 7
                gravity = Gravity.TOP or Gravity.START
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            }
            col.addView(guideEd, mw())

            // 참고 파일 · 웹 검색 펼침 칸
            val optBox = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                background = LawUi.roundBg(ctx, C_CARD, LawUi.LINE, 11f, 1f)
            }
            val optArrow = tv("▸", 12f, C_ON_TEXT, 600)
            val optHead = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                tag = "mybtn_opt_head"
                setPadding(LawUi.dp(ctx, 15f), LawUi.dp(ctx, 11f), LawUi.dp(ctx, 15f), LawUi.dp(ctx, 11f))
            }
            optHead.addView(optArrow, ww())
            optHead.addView(tv("참고 파일 · 웹 검색 추가하기", 13.5f, LawUi.TEXT, 600), ww(left = 8f))
            val optLine = View(ctx).apply { setBackgroundColor(LawUi.LINE) }
            val optBody = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                tag = "mybtn_opt_body"
                setPadding(LawUi.dp(ctx, 15f), LawUi.dp(ctx, 12f), LawUi.dp(ctx, 15f), LawUi.dp(ctx, 14f))
            }
            fun setOpt(open: Boolean) {
                optArrow.text = if (open) "▾" else "▸"
                optLine.visibility = if (open) View.VISIBLE else View.GONE
                optBody.visibility = if (open) View.VISIBLE else View.GONE
            }
            optHead.setOnClickListener { setOpt(optBody.visibility != View.VISIBLE) }
            optBox.addView(optHead, mw())
            optBox.addView(optLine, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1))
            optBox.addView(optBody, mw())
            col.addView(optBox, mw(top = 10f))
            setOpt(web)

            // 웹 검색 [켬] [끔]
            val webRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            webRow.addView(tv("웹 검색", 12f, LawUi.SUBTLE), ww())
            fun segBtn(label: String, t: String) = TextView(ctx).apply {
                LawFonts.apply(this, 500)
                text = label
                tag = t
                setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(12f))
                setPadding(LawUi.dp(ctx, 9f), LawUi.dp(ctx, 3f), LawUi.dp(ctx, 9f), LawUi.dp(ctx, 3f))
            }
            val webY = segBtn("켬", "mybtn_web_on")
            val webN = segBtn("끔", "mybtn_web_off")
            fun paintWeb() {
                for ((b, on) in listOf(webY to web, webN to !web)) {
                    b.isSelected = on
                    b.setTextColor(if (on) Color.WHITE else LawUi.TEXT)
                    b.background = if (on) LawUi.roundBg(ctx, LawUi.ACCENT, LawUi.ACCENT, 6f, 1f) else LawUi.roundBg(ctx, Color.WHITE, LawUi.LINE, 6f, 1f)
                }
            }
            webY.setOnClickListener { web = true; paintWeb() }
            webN.setOnClickListener { web = false; paintWeb() }
            paintWeb()
            webRow.addView(webY, ww(left = 6f))
            webRow.addView(webN, ww(left = 3f))
            optBody.addView(webRow, mw())

            optBody.addView(tv("참고 파일", 13f, LawUi.TEXT, 700), mw(top = 10f, bottom = 4f))
            val refMsg = tv("", 12f, LawUi.SUBTLE).apply { tag = "mybtn_ref_msg" }
            val addRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            val refList = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; tag = "mybtn_ref_list" }
            fun paintRefs() {
                refList.removeAllViews()
                if (refFiles.length() == 0) {
                    refList.addView(tv("첨부한 참고 파일이 없어요.", 12.5f, LawUi.SUBTLE), mw(top = 4f, bottom = 4f))
                    return
                }
                var total = 0L
                for (i in 0 until refFiles.length()) {
                    val f = refFiles.optJSONObject(i) ?: continue
                    val chars = f.optLong("chars", 0L)
                    total += chars
                    val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
                    val nm = SpannableStringBuilder(f.optString("name"))
                    val s = nm.length
                    nm.append(" ").append(String.format(Locale.US, "%,d", chars)).append("자")
                    nm.setSpan(android.text.style.ForegroundColorSpan(LawUi.SUBTLE), s, nm.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    row.addView(tv(nm, 13f), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                    val fid = f.optString("id")
                    row.addView(LawUi.smallBtn(ctx, "빼기") {
                        bg("myref-del", { api("POST", "/api/myref/del", JSONObject().put("btn", btnId).put("id", fid)) }) { r, e ->
                            if (e != null || r == null) { say(e?.let { Py.msg(it) }?.ifBlank { null } ?: "파일을 빼지 못했어요."); return@bg }
                            refFiles = r.optJSONArray("files") ?: JSONArray()
                            paintRefs()
                        }
                    }.apply { tag = "mybtn_ref_del:$fid" }, ww(left = 6f))
                    refList.addView(row, mw(top = 2f, bottom = 2f))
                }
                if (total > 12000) {
                    refList.addView(tv("전체 ${String.format(Locale.US, "%,d", total)}자예요. 12,000자를 넘어 실행할 때 판례와 관련된 문단을 골라 AI에 전달해요.", 12f, LawUi.SUBTLE), mw(top = 4f))
                }
            }
            addRow.addView(LawUi.smallBtn(ctx, "참고 파일 넣기") {
                refMsg.text = "파일을 고르는 중이에요…"
                try {
                    nav.pickMyRefFile(btnId) { res ->
                        refMsg.text = ""
                        res.optJSONArray("files")?.let { refFiles = it; paintRefs() }
                        val errs = res.optJSONArray("errors")
                        val added = res.optInt("added", 0)
                        if (errs != null && errs.length() > 0) say(errs.optString(0), ms = 6000L)
                        else if (added > 0) say("참고 파일 ${added}개를 텍스트로 바꿔 저장했어요.")
                    }
                } catch (_: Throwable) {
                    refMsg.text = ""
                    say("파일 고르는 화면을 열지 못했어요.")
                }
            }.apply { tag = "mybtn_ref_add" }, ww())
            addRow.addView(refMsg, ww(left = 8f))
            optBody.addView(addRow, mw())
            optBody.addView(refList, mw(top = 6f, bottom = 6f))
            optBody.addView(tv(".txt · .md · 글자가 있는 .pdf · .docx · .hwpx를 넣으면 자동으로 텍스트로 바꿔 저장해요. 옛 .hwp 파일은 한글에서 .hwpx나 .pdf로 저장해 넣어 주세요.", 12f, LawUi.SUBTLE), mw())
            optBody.addView(tv("AI는 판결문(판결요지·참조조문·이유)과 이 지침, 참고 파일을 함께 받아요. 웹 검색을 켜면 AI가 인터넷을 찾아 읽어서 사용량이 더 들어요.", 12f, LawUi.SUBTLE), mw(top = 6f))
            paintRefs()
            if (old != null) {
                bg("myref-list", { api("GET", "/api/myref/list?btn=$btnId", null) }) { r, _ ->
                    if (r == null || closed) return@bg
                    refFiles = r.optJSONArray("files") ?: JSONArray()
                    paintRefs()
                    if (refFiles.length() > 0) setOpt(true)
                }
            }

            fun closeCleanup() {
                if (closed) return
                closed = true
                if (old == null && !saved && refFiles.length() > 0) {
                    bg("myref-del-all", { api("POST", "/api/myref/del", JSONObject().put("btn", btnId).put("all", true)) }) { _, _ -> }
                }
            }

            // 아래 단추 줄: [저장] ([버튼 지우기]) … [닫기]
            val bar = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            bar.addView(LawUi.pillBtn(ctx, "저장", primary = true) {
                val name = nameEd.text.toString().trim()
                if (name.isEmpty()) {
                    say("버튼 이름을 써 주세요.")
                    nameEd.requestFocus()
                    return@pillBtn
                }
                saved = true
                closed = true
                LawSet.putMyBtn(LawSet.MyBtn(btnId, name, guideEd.text.toString(), web))
                dlg.dismiss()
                renderAll()
                say(if (old != null) "내 버튼을 고쳤어요. 다음에 물을 때부터 새 지침을 써요." else "'$name' 버튼을 만들었어요. AI 정리 칸에서 누르면 물어요.", ms = 5000L)
            }.apply { tag = "mybtn_save" }, ww())
            if (old != null) {
                bar.addView(LawUi.pillBtn(ctx, "버튼 지우기") {
                    closed = true
                    bg("myref-del-all", { api("POST", "/api/myref/del", JSONObject().put("btn", old.id).put("all", true)) }) { _, _ -> }
                    LawSet.removeMyBtn(old.id)
                    dlg.dismiss()
                    renderAll()
                    say("내 버튼을 지웠어요. 이미 받은 답은 지우지 않고 그대로 둬요.")
                }.apply { tag = "mybtn_delete" }, ww(left = 6f))
            }
            bar.addView(View(ctx), LinearLayout.LayoutParams(0, 1, 1f))
            bar.addView(LawUi.pillBtn(ctx, "닫기") { closeCleanup(); dlg.dismiss() }.apply { tag = "mybtn_close" }, ww())
            col.addView(bar, mw(top = 10f))

            val scroll = ScrollView(ctx).apply {
                background = LawUi.roundBg(ctx, Color.WHITE, LawUi.LINE, 12f, 1f)
                addView(col)
            }
            dlg.setOnCancelListener { closeCleanup() }
            dlg.setOnDismissListener { untrackNoticeDialog(dlg) }
            // 창 밖을 눌러도 쓰던 이름·지침이 사라지지 않게 닫지 않아요
            dlg.setCanceledOnTouchOutside(false)
            dlg.setContentView(scroll)
            val dmx = ctx.resources.displayMetrics
            val wDp = min(760f, dmx.widthPixels / dmx.density - 16f)
            dlg.window?.setLayout(LawUi.dp(ctx, wDp), ViewGroup.LayoutParams.WRAP_CONTENT)
            dlg.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            dlg.window?.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            dlg.window?.setDimAmount(0.25f)
            dlg.show()
            trackNoticeDialog(dlg)
        }

        // ───────── 4. 화면 · 형광펜 ─────────

        private fun screenWDp(): Int = (dm.widthPixels / dm.density).roundToInt()

        private fun cardFs(parent: LinearLayout, q: String) {
            val c = smCard(parent, anchor = "view.fs")
            cardT(c, "글자 크기", q)
            cardD(c, "판결문 본문 글자 크기예요. 12–28px 사이에서 조절할 수 있고 처음 값은 15px예요.", q)
            c.addView(numBox("fs", { LawSet.fs }, 12, 28, 1, "px") { LawSet.fs = it; LawSet.save() }, ww())
        }

        private fun cardPw(parent: LinearLayout, q: String) {
            val c = smCard(parent, anchor = "view.pw")
            cardT(c, "오른쪽 판 폭", q)
            cardD(c, "0–100% 사이에서 조절해요. 가운데 막대를 끌어서 왼쪽·오른쪽 끝까지 완전히 당길 수도 있고, 막대를 두 번 누르면 처음 폭(PC 30%, 태블릿 45%)으로 돌아와요.", q)
            c.addView(numBox("pw", { LawSet.pwOf(screenWDp()) }, 0, 100, 5, "%") { LawSet.setPwOf(screenWDp(), it); LawSet.save() }, ww())
        }

        private fun cardParty(parent: LinearLayout, q: String) {
            val c = smCard(parent, anchor = "view.party")
            cardT(c, "당사자 표기", q)
            cardD(c, "판결문과 AI 정리에 붙는 당사자 기호를 한자로 볼지 한글로 볼지 골라요.", q)
            choices(c, listOf(
                Triple("hanja", "한자 (기본)", "甲, 乙, 丙, 丁, 戊로 표시해요"),
                Triple("hangul", "한글", "갑, 을, 병, 정, 무로 표시해요")
            ), LawSet.partyStyle, "party", q) { LawSet.partyStyle = it; LawSet.save(); flashSaved(); renderAll() }
        }

        private fun cardMust(parent: LinearLayout, q: String) {
            val c = smCard(parent, anchor = "view.must")
            cardT(c, "판례 키워드 (AI)", q)
            cardD(c, "AI가 법리 원문에서 고른 핵심 표현을 표시하는 방식이에요.", q)
            choices(c, listOf(
                Triple("line", "한 줄 밑줄 (기본)", "굵은 글씨와 깔끔한 한 줄 밑줄"),
                Triple("double", "두 줄 밑줄", "굵은 글씨와 두 줄 밑줄"),
                Triple("bold", "굵게만", "밑줄 없이 굵은 글씨로만 표시"),
                Triple("off", "숨기기", "표시 없이 원문만 보여요")
            ), LawSet.mustStyle, "must", q) { LawSet.mustStyle = it; LawSet.save(); flashSaved(); renderAll() }
        }

        private fun cardColors(parent: LinearLayout, q: String) {
            val c = smCard(parent)
            cardT(c, "형광펜 6색 고르기", q)
            cardD(c, "바꿀 색을 누르면 견본과 색 코드(#RRGGBB) 칸이 열려요. 다시 누르면 닫혀요.", q, bottom = 4f)
            val bar = LawFlowLayout(ctx, hGapDp = 4f, vGapDp = 4f)
            for (code in LawSet.HL_CODES) {
                val on = colOpen == code
                val name = LawSet.HL_NAME[code] ?: code
                val b = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    tag = "col_btn:$code"
                    isSelected = on
                    contentDescription = "$name 색 바꾸기"
                    tooltipText = "$name 색 바꾸기"
                    background = if (on) LawUi.roundBg(ctx, C_COLBTN_ON, LawUi.ACCENT, 12f, 1f) else LawUi.roundBg(ctx, Color.WHITE, LawUi.LINE, 12f, 1f)
                    setPadding(LawUi.dp(ctx, 6f), LawUi.dp(ctx, 3f), LawUi.dp(ctx, 9f), LawUi.dp(ctx, 3f))
                    setOnClickListener {
                        colOpen = if (colOpen == code) "" else code
                        renderAll()
                        // 열린 칸이 창 아래로 잘리면 보이게 내려요
                        detailScroll.post {
                            val pal = detailCol.findViewWithTag<View>("col_pal") ?: return@post
                            val bottom = offsetInScroll(pal) + pal.height
                            val visBottom = detailScroll.scrollY + detailScroll.height - LawUi.dp(ctx, 8f)
                            if (bottom > visBottom) detailScroll.scrollBy(0, bottom - visBottom)
                        }
                    }
                }
                b.addView(View(ctx).apply { background = LawUi.roundBg(ctx, LawSet.hlColor(code), LawUi.STRONG_LINE, 7f, 1f) },
                    LinearLayout.LayoutParams(LawUi.dp(ctx, 13f), LawUi.dp(ctx, 13f)).apply { rightMargin = LawUi.dp(ctx, 5f) })
                b.addView(tv(if (on) "$name ▴" else name, 12f, if (on) C_ON_TEXT else LawUi.TEXT, if (on) 600 else 400))
                bar.addView(b)
            }
            c.addView(bar, mw(top = 4f))
            val k = colOpen
            if (k !in LawSet.HL_CODES) return
            val name = LawSet.HL_NAME[k] ?: k
            val cur = LawSet.hlHex(k)
            val pal = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                tag = "col_pal"
                background = LawUi.roundBg(ctx, C_PAL_BG, LawUi.ACCENT, 8f, 1f)
                setPadding(LawUi.dp(ctx, 8f), LawUi.dp(ctx, 4f), LawUi.dp(ctx, 8f), LawUi.dp(ctx, 6f))
            }
            pal.addView(tv("$name 색 바꾸기", 12f, C_ON_TEXT, 600), mw())
            fun setColor(hex: String) {
                LawSet.setHlHex(k, hex.uppercase(Locale.US))
                renderAll()
            }
            val row = LawFlowLayout(ctx, hGapDp = 5f, vGapDp = 5f)
            for (hex in LawSet.HL_SWATCHES) {
                val picked = hex.equals(cur, ignoreCase = true)
                val sz = LawUi.dp(ctx, 18f)
                row.addView(View(ctx).apply {
                    tag = "col_sw:$hex"
                    contentDescription = hex
                    tooltipText = hex
                    background = if (picked) android.graphics.drawable.LayerDrawable(arrayOf(
                        LawUi.roundBg(ctx, Color.TRANSPARENT, LawUi.TEXT, 12f, 2f),
                        LawUi.roundBg(ctx, Color.parseColor(hex), LawUi.STRONG_LINE, 9f, 1f)
                    )).apply { setLayerInset(1, LawUi.dp(ctx, 3f), LawUi.dp(ctx, 3f), LawUi.dp(ctx, 3f), LawUi.dp(ctx, 3f)) }
                    else LawUi.roundBg(ctx, Color.parseColor(hex), LawUi.STRONG_LINE, 9f, 1f)
                    setOnClickListener { setColor(hex) }
                }, ViewGroup.LayoutParams(if (picked) sz + LawUi.dp(ctx, 6f) else sz, if (picked) sz + LawUi.dp(ctx, 6f) else sz))
            }
            row.addView(View(ctx).apply {
                tag = "col_pick"
                contentDescription = "색 고르기"
                tooltipText = "색 고르기"
                background = LawUi.roundBg(ctx, Color.parseColor(cur), LawUi.LINE, 6f, 1f)
                setOnClickListener { openColorPicker(cur) { setColor(it) } }
            }, ViewGroup.LayoutParams(LawUi.dp(ctx, 26f), LawUi.dp(ctx, 24f)))
            val hexEd = EditText(ctx).apply {
                tag = "col_hex"
                typeface = Typeface.MONOSPACE
                setText(cur)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(12f))
                setTextColor(LawUi.TEXT)
                isSingleLine = true
                filters = arrayOf(InputFilter.LengthFilter(7))
                imeOptions = EditorInfo.IME_ACTION_DONE
                contentDescription = "색 코드"
                background = LawUi.roundBg(ctx, LawUi.PANEL, LawUi.LINE, 6f, 1f)
                setPadding(LawUi.dp(ctx, 5f), LawUi.dp(ctx, 3f), LawUi.dp(ctx, 5f), LawUi.dp(ctx, 3f))
            }
            fun applyHex() {
                val v = hexEd.text.toString().trim()
                if (v.equals(LawSet.hlHex(k), ignoreCase = true)) return
                if (Regex("^#?[0-9a-fA-F]{6}$").matches(v)) setColor(if (v.startsWith("#")) v else "#$v")
                else {
                    hexEd.setText(LawSet.hlHex(k))
                    say("색 코드는 #FFD3A6처럼 # 뒤에 여섯 글자로 넣어 주세요.")
                }
            }
            hexEd.setOnEditorActionListener { v, action, ev ->
                val enter = ev != null && ev.keyCode == KeyEvent.KEYCODE_ENTER && ev.action == KeyEvent.ACTION_DOWN
                if (action == EditorInfo.IME_ACTION_DONE || enter) { hideKeyboard(v); applyHex(); true } else false
            }
            hexEd.setOnFocusChangeListener { _, has -> if (!has && !rendering) applyHex() }
            row.addView(hexEd, ViewGroup.LayoutParams(LawUi.dp(ctx, 78f), ViewGroup.LayoutParams.WRAP_CONTENT))
            pal.addView(row, mw(top = 5f, bottom = 5f))
            val def = LawSet.HL_DEF_HEX[k] ?: ""
            pal.addView(LawUi.smallBtn(ctx, "처음 색으로") {
                LawSet.setHlHex(k, null)
                renderAll()
            }.apply {
                tag = "col_reset"
                tooltipText = "${name}만 처음 색($def)으로 돌려요"
            }, ww(top = 4f))
            c.addView(pal, mw(top = 5f))
        }

        /** 색 고르기 창: 색상·채도·밝기를 끌어 고르고 [확인]을 누르면 넘겨요. */
        private fun openColorPicker(initial: String, onPick: (String) -> Unit) {
            val hsv = FloatArray(3)
            Color.colorToHSV(try { Color.parseColor(initial) } catch (_: Throwable) { Color.YELLOW }, hsv)
            val dlg = Dialog(ctx)
            dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
            dlg.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            val col = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                background = LawUi.roundBg(ctx, Color.WHITE, LawUi.LINE, 12f, 1f)
                setPadding(LawUi.dp(ctx, 16f), LawUi.dp(ctx, 14f), LawUi.dp(ctx, 16f), LawUi.dp(ctx, 12f))
            }
            col.addView(tv("색 고르기", 14f, LawUi.TEXT, 600), mw(bottom = 8f))
            val preview = View(ctx)
            val hexTv = tv("", 12.5f, LawUi.TEXT, 600).apply { typeface = Typeface.MONOSPACE }
            fun hexNow() = String.format(Locale.US, "#%06X", 0xFFFFFF and Color.HSVToColor(hsv))
            fun paint() {
                preview.background = LawUi.roundBg(ctx, Color.HSVToColor(hsv), LawUi.STRONG_LINE, 8f, 1f)
                hexTv.text = hexNow()
            }
            val pRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            pRow.addView(preview, LinearLayout.LayoutParams(LawUi.dp(ctx, 56f), LawUi.dp(ctx, 32f)))
            pRow.addView(hexTv, ww(left = 10f))
            col.addView(pRow, mw(bottom = 6f))
            fun slider(label: String, maxV: Int, get: () -> Int, set: (Int) -> Unit) {
                col.addView(tv(label, 12f, LawUi.SUBTLE), mw(top = 6f))
                col.addView(SeekBar(ctx).apply {
                    max = maxV
                    progress = get()
                    setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                        override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) { set(p); paint() }
                        override fun onStartTrackingTouch(s: SeekBar?) {}
                        override fun onStopTrackingTouch(s: SeekBar?) {}
                    })
                }, mw())
            }
            slider("색상", 360, { hsv[0].roundToInt() }) { hsv[0] = it.toFloat() }
            slider("채도", 100, { (hsv[1] * 100).roundToInt() }) { hsv[1] = it / 100f }
            slider("밝기", 100, { (hsv[2] * 100).roundToInt() }) { hsv[2] = it / 100f }
            paint()
            val bar = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.END }
            bar.addView(LawUi.pillBtn(ctx, "취소") { dlg.dismiss() }, ww())
            bar.addView(LawUi.pillBtn(ctx, "확인", primary = true) { dlg.dismiss(); onPick(hexNow()) }, ww(left = 6f))
            col.addView(bar, mw(top = 12f))
            dlg.setContentView(col)
            dlg.window?.setLayout(LawUi.dp(ctx, min(340f, screenWDp() - 24f)), ViewGroup.LayoutParams.WRAP_CONTENT)
            dlg.setOnDismissListener { untrackNoticeDialog(dlg) }
            dlg.show()
            trackNoticeDialog(dlg)
        }

        private fun cardApplyHl(parent: LinearLayout, q: String) {
            val c = smCard(parent)
            cardT(c, "사실적용 AI 자동 형광펜", q)
            cardD(c, "원문의 사실적용 상자(왼쪽 초록 세로띠)에도 AI 형광펜을 함께 칠해요. 끄면 사실적용 상자만 보이고 형광펜은 숨겨요. 켜 두면 판결 읽기 답이 조금 길어져 AI 사용량이 약간 더 들 수 있어요. 하단 [AI 형광펜 B]를 끄면 법리·사실적용 형광펜이 함께 숨어요.", q)
            choices(c, listOf(
                Triple("y", "켜기", "사실적용 상자에도 결론·논거 형광펜을 칠해요"),
                Triple("n", "끄기", "사실적용 상자 테두리만 보여요")
            ), if (LawSet.applyHl) "y" else "n", "applyHl", q) { LawSet.applyHl = it == "y"; LawSet.save(); flashSaved(); renderAll() }
        }

        private fun cardDim(parent: LinearLayout, q: String) {
            val c = smCard(parent)
            cardT(c, "덜 중요한 어구 연하게", q)
            cardD(c, "AI가 고른 덜 중요한 어구를 같은 색 연한 형광펜으로 따로 칠해요. 숫자는 연한 정도(0–80%, 처음 값 50%)예요.", q)
            val flow = LawFlowLayout(ctx, hGapDp = 8f, vGapDp = 8f)
            for ((v, t) in listOf(true to "켜기", false to "끄기")) {
                flow.addView(choice(t, "", LawSet.dim == v, "dim:${if (v) "y" else "n"}", q) {
                    LawSet.dim = v; LawSet.save(); flashSaved(); renderAll()
                }, ViewGroup.LayoutParams(LawUi.dp(ctx, 130f), ViewGroup.LayoutParams.WRAP_CONTENT))
            }
            if (LawSet.dim) flow.addView(numBox("dimk", { LawSet.dimk }, 0, 80, 5, "%") { LawSet.dimk = it; LawSet.save() })
            c.addView(flow, mw())
        }

        private fun cardChunk(parent: LinearLayout, q: String) {
            val c = smCard(parent)
            cardT(c, "AI 형광펜 이어 칠하기", q)
            cardD(c, "AI가 나눈 어구마다 끊어 칠할지, 같은 색끼리 한 줄로 이어 칠할지 골라요.", q)
            choices(c, listOf(
                Triple("y", "어구마다 끊기", "의미 덩어리마다 끝을 살짝 띄워요"),
                Triple("n", "이어서 칠하기", "같은 색 어구를 빈틈없이 이어 칠해요")
            ), if (LawSet.chunk) "y" else "n", "chunk", q) { LawSet.chunk = it == "y"; LawSet.save(); flashSaved(); renderAll() }
        }

        private fun cardSlash(parent: LinearLayout, q: String, bottom: Float = 12f) {
            val c = smCard(parent, bottom = bottom)
            cardT(c, "법리 문장 사이 빗금(/)", q)
            cardD(c, "AI가 나누어 읽으라고 한 법리 문장 사이에 파란 빗금(/)을 넣어요. 줄은 바꾸지 않아요.", q)
            choices(c, listOf(
                Triple("y", "보이기", "문장 사이에 파란 / 표시"),
                Triple("n", "숨기기", "원문 그대로 이어 보여요")
            ), if (LawSet.slash) "y" else "n", "slash", q) { LawSet.slash = it == "y"; LawSet.save(); flashSaved(); renderAll() }
        }

        private fun viewJump(parent: LinearLayout, q: String) {
            if (AppEdition.isPublic) jumpCard(parent, "원문 구절 매칭의 계산 기준을 직접 조절할 수 있어요.", "구절 매칭 계산식 조절하기 →", "jump_view_calc", q) { jumpToCalc("calc-near") }
            else jumpCard(parent, "복습 추천 순서와 원문 구절 매칭의 계산 기준을 직접 조절할 수 있어요.", "복습 추천·구절 매칭 계산식 조절하기 →", "jump_view_calc", q) { jumpToCalc("calc-fsrs") }
        }

        private fun renderView() {
            addHeading(detailCol, "4. 화면 · 형광펜", "글자 크기, 오른쪽 판 폭, AI 형광펜 표시 방식과 색을 내 눈에 맞게 조절해요.")
            cardFs(detailCol, "")
            cardPw(detailCol, "")
            cardParty(detailCol, "")
            cardMust(detailCol, "")
            val body = fold(detailCol, "view_hl", "형광펜 색 · 표시 자세히 정하기", anchor = "view.hl", bottom = 0f)
            cardColors(body, "")
            cardApplyHl(body, "")
            cardDim(body, "")
            cardChunk(body, "")
            cardSlash(body, "", bottom = 0f)
            viewJump(detailCol, "")
        }

        // ───────── 6. 종이 묶음 · PDF ─────────

        /** 종이 묶음에 모으기(판례보기 서버 값). 읽기 전에는 null. */
        private var paperOn: Boolean? = null

        private fun loadPaper() {
            if (AppEdition.isPublic) return
            bg("paper-get", { api("GET", "/api/paper", null, 15_000) }) { r, _ ->
                if (!alive || r == null) return@bg
                paperOn = r.optBoolean("on", true)
                if (curSec == "paper" && searchQuery.isEmpty()) renderAll()
            }
        }

        private fun setPaper(on: Boolean) {
            bg("paper-set", { api("POST", "/api/paper", JSONObject().put("on", on), 15_000) }) { r, e ->
                if (e != null || r == null) { say(e?.let { Py.msg(it) } ?: "종이 묶음 설정을 바꾸지 못했어요."); return@bg }
                paperOn = r.optBoolean("on", on)
                if (alive) renderAll()
                say(if (paperOn == true) "종이 묶음에 모으기를 켰어요." else "종이 묶음에 모으기를 껐어요. 이미 넣은 글은 그대로 있어요.")
            }
        }

        private fun paperCollectCard(parent: LinearLayout, q: String) {
            val c = smCard(parent)
            cardT(c, "종이 묶음에 자동으로 모으기", q)
            cardD(c, "켜 두면 판례를 열 때마다 법리 상자 하나를 묶음 하나로 삼아 후보에 모아요. AI에게 따로 묻지 않아 사용량이 들지 않아요. 종이와 PDF에는 [종이 묶음]에서 시간 단추([선택형]·[사례형]·[기록형] 등)를 누른 묶음만 들어가요.", q)
            val cur = when (paperOn) { true -> "y"; false -> "n"; null -> null }
            choices(c, listOf(
                Triple("y", "켜기", "판례를 열 때마다 후보에 모아요"),
                Triple("n", "끄기", "새로 모으지 않고 기존 묶음만 유지해요")
            ), cur, "paper", q) { setPaper(it == "y") }
        }

        private fun paperWhereCard(parent: LinearLayout, q: String) {
            val c = smCard(parent)
            cardT(c, "저장 위치와 시간별 PDF", q)
            cardD(c, "PC에서는 '1_Study\\PaperPacks'에 과목별 MD 파일이 쌓이고, 바뀔 때마다 구글 드라이브 '종이 묶음' 폴더에 시간별 흑백 A4 PDF(예: '형사법 - 선택형 시간 전에 볼 것.pdf')를 새로 만들어요. 태블릿에서는 '${PPaper.PLACE}' 폴더에 저장해요.", q, bottom = 0f)
        }

        private fun renderPaper() {
            addHeading(detailCol, "6. 종이 묶음 · PDF", "열어 본 판례의 법리 원문을 과목별 후보로 모아 두고, 시험 시간별로 골라 흑백 A4 PDF로 인쇄할 수 있어요.")
            paperCollectCard(detailCol, "")
            paperWhereCard(detailCol, "")
        }

        // ───────── 8. 자료 옮기기 · 백업 ─────────

        private fun xferCard(parent: LinearLayout, q: String) {
            val c = smCard(parent)
            cardT(c, "자료 보내기·받기", q)
            cardD(c, if (AppEdition.isPublic) "이 기기의 판례 정리·형광펜·문장 고침·AI 채팅·프로젝트(지침과 올린 파일 사본)·화면 설정을 zip 파일로 백업하거나 복원해요. API 키와 법제처 키는 옮기지 않아요."
            else "PC와 태블릿은 따로 저장해요. 옮기고 싶을 때만 여기서 주고받아요. 답·형광펜·문장 고침·AI 채팅·프로젝트(지침과 올린 파일 사본)·종이 묶음 글·화면 설정을 옮기고, AI 키와 법제처 키는 옮기지 않아요. 같은 것이 양쪽에 있으면 나중에 바뀐 것이 남고(같은 채팅은 양쪽 질문을 모두 남겨요), 지우는 것은 없어요.", q, bottom = 6f)
            val chatBytes = try { Chats.backupBytes() } catch (_: Throwable) { 0L }
            if (chatBytes >= 20L * 1024 * 1024) c.addView(tv(hl("AI 채팅·프로젝트 파일이 ${"%.0f".format(chatBytes / 1048576.0)}MB예요. 내보내는 파일이 그만큼 커져요.", q), 12.5f, LawUi.SUBTLE).apply { tag = "xfer_size" }, mw(bottom = 6f))
            val bar = LawFlowLayout(ctx, hGapDp = 6f, vGapDp = 6f)
            if (!AppEdition.isPublic) bar.addView(LawUi.pillBtn(ctx, "PC QR 찍기") { nav.scanPcQr() }.apply { tag = "xfer_scan" })
            bar.addView(LawUi.pillBtn(ctx, "파일로 내보내기") { nav.exportXfer() }.apply { tag = "xfer_export" })
            bar.addView(LawUi.pillBtn(ctx, "파일에서 받기") { nav.importXfer() }.apply { tag = "xfer_import" })
            c.addView(bar, mw(top = 2f, bottom = 6f))
            if (!AppEdition.isPublic) c.addView(tv(hl("PC QR 찍기: PC 판례보기의 '설정 및 설명' ▸ 자료 옮기기 · 백업에서 보여 주는 QR을 찍으면 그때만 주고받아요(카메라 앱으로 한 장 찍어요).", q), 12.5f, LawUi.SUBTLE), mw(bottom = 4f))
            val crash = sepBlock(c)
            crash.addView(tv(hl("튕김 기록", q), 14f, LawUi.TEXT, 600), mw(bottom = 4f))
            crash.addView(tv(hl("앱이 예기치 않게 멈추거나 막은 오류가 있을 때 기록을 보고 공유할 수 있어요.", q), 12.5f, LawUi.SUBTLE), mw(bottom = 8f))
            crash.addView(LawUi.pillBtn(ctx, "튕김 기록 보기 · 공유") { nav.openCrashLog() }.apply { tag = "xfer_crash" }, ww())
        }

        private fun renderXfer() {
            addHeading(detailCol, "8. 자료 옮기기 · 백업",
                if (AppEdition.isPublic) "이 기기의 답·형광펜·문장 고침·AI 채팅·프로젝트·화면 설정을 zip 파일로 백업하거나 복원해요. API 키와 법제처 키는 옮기지 않아요."
                else "PC와 태블릿 사이의 답·형광펜·문장 고침·AI 채팅·프로젝트·종이 묶음 글·화면 설정을 주고받거나 zip 파일로 백업해요. API 키와 법제처 키는 옮기지 않아요.")
            xferCard(detailCol, "")
        }

        // ───────── 9. PDF · 필기 ─────────

        private fun pdfSet(change: () -> Unit) {
            change()
            nav.onPdfSettingsChanged()
            flashSaved()
            renderAll()
        }

        private fun sub(parent: LinearLayout, title: String, desc: String, q: String) {
            parent.addView(tv(hl(title, q), 14f, LawUi.TEXT, 600), mw(bottom = 4f))
            parent.addView(tv(hl(desc, q), 12.5f, LawUi.SUBTLE).apply { setLineSpacing(0f, 1.3f) }, mw(bottom = 10f))
        }

        /** 숫자 줄: 이름 + 숫자 칸, 그 아래 안내 글 */
        private fun numRow(parent: LinearLayout, label: String, box: View, hints: List<String>, q: String) {
            val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            row.addView(tv(hl(label, q), 12.5f, LawUi.TEXT, 600), ww().apply { rightMargin = LawUi.dp(ctx, 10f) })
            row.addView(box, ww())
            parent.addView(row, mw(top = 10f))
            for (h in hints) parent.addView(tv(hl(h, q), 12f, LawUi.SUBTLE), mw(top = 4f))
        }

        private fun pdfStep1(parent: LinearLayout, q: String) {
            val c = smCard(parent, anchor = "pdf.s1")
            stepH(c, "1단계. PDF 보기", q)
            sub(c, "쪽 넘기기", "PDF를 옆으로 한 쪽씩 넘길지, 위아래로 이어 볼지 골라요.", q)
            choices(c, listOf(
                Triple("true", "가로 한 쪽씩", "책처럼 한 쪽씩 옆으로 넘겨요"),
                Triple("false", "세로 이어 보기", "위아래로 쭉 내려 읽어요")
            ), AppSet.paged.toString(), "pdf_paged", q) { v -> pdfSet { AppSet.paged = v == "true" } }
            if (AppSet.paged) {
                val b = sepBlock(c)
                sub(b, "쪽 맞춤", "가로 한 쪽씩 볼 때 화면 폭에 맞출지, 한 쪽 전체가 보이게 맞출지 골라요.", q)
                choices(b, listOf(
                    Triple("width", "폭에 맞추기", "글자가 크게 보이고 위아래로 내려 읽어요"),
                    Triple("page", "쪽 전체 보기", "한 쪽이 화면 안에 다 들어와요")
                ), if (AppSet.fitPage) "page" else "width", "pdf_fit", q) { v -> pdfSet { AppSet.fitPage = v == "page" } }
            }
            val bn = sepBlock(c)
            sub(bn, "새 탭(+) 목록", "탭 줄의 [+]를 누르면 새 탭이 열려요. 맨 위 질문 칸에 물으면 그 탭이 AI 채팅이 되고, [PDF 열기]나 최근 PDF를 누르면 그 탭에서 PDF가 열려요. 최근 PDF와 지난 대화를 몇 개까지 보일지 정해요. 더 있으면 [더 보기]가 나와요.", q)
            numRow(bn, "최근 PDF", numBox("newTabPdfN", { AppSet.newTabPdfN }, 1, 50, 1, "개") { AppSet.newTabPdfN = it }, listOf("1–50개, 처음 값 5개"), q)
            numRow(bn, "지난 대화", numBox("newTabConvN", { AppSet.newTabConvN }, 1, 50, 1, "개") { AppSet.newTabConvN = it }, listOf("1–50개, 처음 값 5개"), q)
        }

        private fun pdfStep2(parent: LinearLayout, q: String) {
            val c = smCard(parent, anchor = "pdf.s2")
            stepH(c, "2단계. 형광펜 · S펜", q)
            sub(c, "형광펜 맞추기 방식", "스캔 PDF에서 글자 맞추기 때문에 중간 글자가 끊길 때는 자유롭게 긋는 방식으로 바꿀 수 있어요.", q)
            val sm = AppSet.snapMode.let { if (it == "straight" || it == "free") it else "snap" }
            choices(c, listOf(
                Triple("snap", "글자에 맞추기 (기본)", "닿은 글자에 맞춰 반듯하게 칠해요"),
                Triple("straight", "자유롭게 긋고 일직선으로 펴기", "글자 인식 없이 반듯한 가로 띠로 펴요"),
                Triple("free", "자유롭게 그대로 두기", "손으로 그은 모양 그대로 남겨요")
            ), sm, "pdf_snap", q) { v -> pdfSet { AppSet.snapMode = v } }
            val b = sepBlock(c)
            sub(b, "S펜 옆 버튼 지우개", "S펜 옆 버튼을 누른 채 화면에 대면 바로 지우개로 써요.", q)
            choices(b, listOf(
                Triple("y", "켜기", "옆 버튼을 누른 채 쓰면 지워져요"),
                Triple("n", "끄기", "옆 버튼을 눌러도 도구가 바뀌지 않아요")
            ), if (AppSet.sideErase) "y" else "n", "pdf_erase", q) { v -> pdfSet { AppSet.sideErase = v == "y" } }
            val bx = sepBlock(c)
            sub(bx, "글상자 · 메모 꾸미기", "도구 줄에서 글상자나 메모 단추를 고른 채 한 번 더 누르면 꾸미는 창이 열려요. 글상자는 글꼴·굵기·글자 색·배경·테두리·정렬·불투명도를, 메모는 모양·색·불투명도·크기를 정해요. 이미 붙인 것은 골라서 [꾸미기]를 눌러요.", q)
            sub(bx, "PDF 안 찾기", "도구 줄의 돋보기를 누르면 책 본문과 글상자·메모 글을 함께 찾아요. 띄어쓰기와 대소문자는 상관없어요.", q)
            sub(bx, "평탄화(쪽에 새기기)", "글상자를 고르고 [···]에서 고르면 쪽에 새겨져 다른 PDF 앱의 검색에도 걸려요. 새긴 뒤에는 다시 고치거나 옮길 수 없어요.", q)
            val det = fold(c, "pdf_hl", "자세히 정하기", q, top = 12f, bottom = 0f)
            sub(det, "형광펜 모서리 둥글기", "형광펜 띠 모서리를 얼마나 둥글게 그릴지 정해요(0–50%, 처음 값 35%).", q)
            det.addView(numBox("hlRound", { AppSet.hlRound }, 0, 50, 5, "%") { AppSet.hlRound = it; nav.onPdfSettingsChanged() }, ww())
        }

        private fun pdfStep3(parent: LinearLayout, q: String) {
            val c = smCard(parent, anchor = "pdf.s3")
            stepH(c, "3단계. PDF에서 AI 기능 쓰기", q)
            sub(c, "판례 번호 · 조문 점선 표시", "PDF 안의 판례 번호에 파란 점선, 법조문에 초록 점선을 그려 눌러서 바로 확인할 수 있게 해요.", q)
            choices(c, listOf(
                Triple("y", "보이기", "점선 표시와 눌러서 열기 켜기"),
                Triple("n", "숨기기", "점선 없이 PDF 원문만 보여요")
            ), if (AppSet.caseMarks) "y" else "n", "pdf_marks", q) { v -> pdfSet { AppSet.caseMarks = v == "y" } }
            if (AppSet.caseMarks) {
                val b = sepBlock(c)
                sub(b, "판례·조문 점선 눌렀을 때", "점선을 짧게 눌렀을 때 미리보기 카드를 먼저 띄울지, 바로 새 탭으로 열지 골라요.", q)
                choices(b, listOf(
                    Triple("preview", "미리보기 카드 먼저 (기본)", "화면 이동 없이 조문·판례 요지를 바로 확인해요"),
                    Triple("tab", "바로 새 탭에서 열기", "누르면 곧바로 판례·조문 탭을 열어요")
                ), if (AppSet.markTapMode == "tab") "tab" else "preview", "pdf_tap", q) { v -> pdfSet { AppSet.markTapMode = v } }
            }
            val b2 = sepBlock(c)
            sub(b2, "PDF 법리 물을 때 화면 이미지 함께 보내기", "PDF에서 [이 법리 새 탭에서 보기]·[이 법리만 정리]를 누를 때 선택한 영역의 화면 이미지를 AI에 함께 보내 인쇄 한글을 정확히 읽어요. [이 법리 AI에게 질문하기]도 켜져 있으면 고른 부분 그림을 질문 칸에 함께 붙여요(글을 못 읽는 쪽은 꺼져 있어도 그림을 붙여요).", q)
            choices(b2, listOf(
                Triple("y", "켜기 (기본)", "실제 화면 이미지를 함께 보내 정확히 읽어요"),
                Triple("n", "끄기", "PDF 글자 층만 보내요")
            ), if (AppSet.pdfSendImg) "y" else "n", "pdf_img", q) { v -> pdfSet { AppSet.pdfSendImg = v == "y" } }
            val b3 = sepBlock(c)
            sub(b3, "AI가 PDF 읽기", "AI가 PDF 쪽을 읽어 판례 번호·조문 자리를 찾을지 PDF 종류별로 정해요.", q)
            b3.addView(tv(hl("글자 고를 수 있는 PDF", q), 12.5f, LawUi.TEXT, 600), mw(bottom = 6f))
            choices(b3, listOf(Triple("y", "켜기", ""), Triple("n", "끄기", "")), if (AppSet.aiReadText) "y" else "n", "pdf_read_text", q, bottom = 10f) { v ->
                pdfSet { AppSet.aiReadText = v == "y" }
            }
            b3.addView(tv(hl("글자 고를 수 없는 스캔 PDF", q), 12.5f, LawUi.TEXT, 600), mw(bottom = 6f))
            choices(b3, listOf(Triple("y", "켜기", ""), Triple("n", "끄기", "")), if (AppSet.aiReadScan) "y" else "n", "pdf_read_scan", q) { v ->
                pdfSet { AppSet.aiReadScan = v == "y" }
            }
            if (AppSet.aiReadText || AppSet.aiReadScan) {
                numRow(b3, "몇 쪽 뒤까지", numBox("aiN", { AppSet.aiN }, 0, 50, 1, "쪽") { AppSet.aiN = it; nav.onPdfSettingsChanged() }, listOf(
                    "보는 쪽부터 이만큼 뒤쪽까지 미리 읽거나 칠해요. 쪽마다 AI에게 한 번씩 물어서, 늘리면 구독 사용량이 그만큼 늘어요.",
                    "긋기를 켜면 판례 번호도 함께 읽어요. 그래서 전에 칠한 쪽도 다시 볼 때 한 번 더 물어요(판례 번호 표시를 끄면 묻지 않아요)."
                ), q)
            }
            if (AppSet.aiReadText || AppSet.aiReadScan) {
                val b4 = sepBlock(c)
                sub(b4, "AI 형광펜 긋기", "AI가 읽은 쪽에 자동으로 형광펜을 칠할지 골라요. 꺼 두면 판례·조문 점선만 찾아요.", q)
                choices(b4, listOf(
                    Triple("y", "켜기", "AI가 쪽에 형광펜을 칠해요"),
                    Triple("n", "끄기", "색은 칠하지 않아요")
                ), if (AppSet.aiPaint) "y" else "n", "pdf_paint", q) { v -> pdfSet { AppSet.aiPaint = v == "y" } }
                if (AppSet.aiPaint) {
                    numRow(b4, "덜 중요한 어구 연하게", numBox("liteK", { AppSet.liteK }, 0, 80, 1, "%") { AppSet.liteK = it; nav.onPdfSettingsChanged() }, listOf(
                        "AI가 고른 덜 중요한 어구를 같은 색 연한 띠로 칠해요. 0이면 다른 어구와 같은 색이에요. 내가 그은 형광펜에는 쓰지 않아요."
                    ), q)
                }
            }
            val b5 = sepBlock(c)
            sub(b5, "판례 미리 준비", "보고 있는 쪽 앞뒤에 나오는 판례를 미리 정리해 두어요.", q)
            choices(b5, listOf(
                Triple("y", "켜기", "뒤쪽 판례를 미리 정리해 두어요"),
                Triple("n", "끄기", "열어 본 판례만 정리해요")
            ), if (AppSet.prepOn) "y" else "n", "pdf_prep", q) { v -> pdfSet { AppSet.prepOn = v == "y" } }
            if (AppSet.prepOn) {
                numRow(b5, "몇 쪽 뒤까지", numBox("prepN", { AppSet.prepN }, 0, 50, 1, "쪽") { AppSet.prepN = it; nav.onPdfSettingsChanged() }, listOf(
                    "쪽마다 판례가 여럿이면 구독 사용량이 그만큼 늘어요."
                ), q)
                val redo = LawUi.pillBtn(ctx, "미리 준비한 판례 모두 다시 만들기", primary = true).apply { tag = "pdf_prep_redo" }
                redo.setOnClickListener {
                    bg("prep-redo", { api("POST", "/api/prep/redo", JSONObject(), 15_000) }) { r, e ->
                        if (e != null || r == null) { say("다시 만들기를 맡기지 못했어요: " + (e?.let { Py.msg(it) } ?: ""), ms = 5000L); return@bg }
                        val n = r.optInt("n", 0)
                        say(if (n > 0) "미리 준비한 판례 ${n}건을 지금 AI 설정으로 다시 만들어요. 새 답이 올 때까지 옛 답이 그대로 보여요." else "다시 만들 미리 준비 판례가 없어요.", ms = 6000L)
                    }
                }
                b5.addView(redo, ww(top = 10f))
            }
        }

        private fun pdfJump(parent: LinearLayout, q: String) =
            jumpCard(parent, "S펜 필기 스무딩, 형광펜 맞춤, OCR 신뢰도 기준을 숫자로 세밀하게 조절할 수 있어요.", "필기·형광펜·OCR 계산식 자세히 조절하기 →", "jump_pdf_calc", q) { jumpToCalc("calc-spen") }

        private fun renderPdf() {
            addHeading(detailCol, "9. PDF · 필기", "태블릿 노트앱의 PDF 보기·S펜·형광펜·AI 읽기 설정이에요. 바꾸면 바로 저장돼요.")
            pdfStep1(detailCol, "")
            pdfStep2(detailCol, "")
            pdfStep3(detailCol, "")
            buildTabletAiCard(detailCol, "")
            pdfJump(detailCol, "")
        }

        // ───────── 10. 의견 보내기 ─────────

        private fun feedbackCard(parent: LinearLayout, q: String) {
            val c = smCard(parent)
            val st = LawSet.FeedbackState
            c.addView(tv(hl(LawPrompts.FB_GUIDE_TEXT, q), 12.5f, LawUi.TEXT).apply { setLineSpacing(0f, 1.3f) }, mw(bottom = 8f))
            val infoRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            infoRow.addView(tv(hl("아래 텍스트만 MuDawn에 전달됩니다.", q), 12f, LawUi.SUBTLE), ww())
            infoRow.addView(tv(SpannableStringBuilder("전송 원리").apply { setSpan(UnderlineSpan(), 0, length, 0) }, 12f, LawUi.ACCENT).apply {
                tag = "settings_feedback_info"
                setPadding(LawUi.dp(ctx, 6f), LawUi.dp(ctx, 2f), LawUi.dp(ctx, 2f), LawUi.dp(ctx, 2f))
                setOnClickListener { st.infoOpen = !st.infoOpen; st.notifyAll() }
            }, ww())
            c.addView(infoRow, mw(bottom = 8f))
            val infoBox = tv("입력하신 글과 앱 버전만 보내기 버튼을 누를 때 HTTPS로 전송됩니다. 공부 기록, PDF 파일, API 키 등 다른 정보는 전송되지 않습니다.", 12f, C_FB_INFO_TEXT).apply {
                background = LawUi.roundBg(ctx, C_FB_INFO_BG, C_FB_LINE, 8f, 1f)
                setPadding(LawUi.dp(ctx, 10f), LawUi.dp(ctx, 8f), LawUi.dp(ctx, 10f), LawUi.dp(ctx, 8f))
            }
            c.addView(infoBox, mw(bottom = 8f))
            var syncing = false
            val bodyEd = LawUi.inputBox(ctx, "원하는 기능이나 불편한 점을 적어 주십시오.", singleLine = false).apply {
                tag = "settings_feedback_body"
                minHeight = LawUi.dp(ctx, 110f)
                gravity = Gravity.TOP or Gravity.START
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
                background = LawUi.roundBg(ctx, Color.WHITE, C_FB_LINE, 8f, 1f)
                addTextChangedListener(object : TextWatcher {
                    override fun beforeTextChanged(s: CharSequence?, st0: Int, c0: Int, a: Int) {}
                    override fun onTextChanged(s: CharSequence?, st0: Int, b: Int, c0: Int) {}
                    override fun afterTextChanged(s: Editable?) {
                        if (syncing) return
                        st.body = s?.toString().orEmpty()
                        st.notifyAll("settings")
                    }
                })
            }
            c.addView(bodyEd, mw())
            val emailEd = LawUi.inputBox(ctx, "예: name@example.com").apply {
                tag = "settings_feedback_email"
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
                background = LawUi.roundBg(ctx, Color.WHITE, C_FB_LINE, 8f, 1f)
                addTextChangedListener(object : TextWatcher {
                    override fun beforeTextChanged(s: CharSequence?, st0: Int, c0: Int, a: Int) {}
                    override fun onTextChanged(s: CharSequence?, st0: Int, b: Int, c0: Int) {}
                    override fun afterTextChanged(s: Editable?) {
                        if (syncing) return
                        st.email = s?.toString().orEmpty()
                        st.notifyAll("settings")
                    }
                })
            }
            val emailToggle = tv("", 12.5f, LawUi.SUBTLE).apply {
                tag = "settings_feedback_email_toggle"
                setPadding(0, LawUi.dp(ctx, 4f), 0, LawUi.dp(ctx, 4f))
                setOnClickListener {
                    st.emailOpen = !st.emailOpen
                    st.notifyAll()
                    if (st.emailOpen) emailEd.post { emailEd.requestFocus() }
                }
            }
            c.addView(emailToggle, mw(top = 6f))
            c.addView(emailEd, mw(top = 4f))
            val sendBtn = LawUi.pillBtn(ctx, "보내기", primary = true).apply { tag = "settings_feedback_send" }
            sendBtn.setOnClickListener {
                if (st.sending) return@setOnClickListener
                if (st.body.trim().isEmpty()) {
                    say("원하는 기능이나 불편한 점을 먼저 적어 주십시오.")
                    bodyEd.requestFocus()
                    return@setOnClickListener
                }
                st.submit { ok, _ -> if (ok) say("의견을 보냈습니다.", "ok") }
            }
            c.addView(sendBtn, ww(top = 10f))
            val resTv = tv("", 12.5f, LawUi.TEXT).apply {
                tag = "settings_feedback_res"
                setPadding(LawUi.dp(ctx, 10f), LawUi.dp(ctx, 8f), LawUi.dp(ctx, 10f), LawUi.dp(ctx, 8f))
            }
            c.addView(resTv, mw(top = 8f))
            c.addView(tv(hl("이 글은 만든 사람에게 바로 전달됩니다.", q), 11.5f, LawUi.SUBTLE), mw(top = 8f))

            fun syncNow() {
                syncing = true
                try {
                    if (bodyEd.text.toString() != st.body) bodyEd.setText(st.body)
                    if (emailEd.text.toString() != st.email) emailEd.setText(st.email)
                    emailEd.visibility = if (st.emailOpen) View.VISIBLE else View.GONE
                    emailToggle.text = (if (st.emailOpen) "▾ " else "▸ ") + "답장 받을 이메일 (비워도 됨)"
                    infoBox.visibility = if (st.infoOpen) View.VISIBLE else View.GONE
                    sendBtn.text = if (st.sending) "보내는 중..." else "보내기"
                    sendBtn.isEnabled = !st.sending
                    sendBtn.alpha = if (st.sending) 0.6f else 1f
                    if (st.resText.isEmpty()) {
                        resTv.visibility = View.GONE
                    } else {
                        resTv.visibility = View.VISIBLE
                        resTv.text = st.resText
                        resTv.setTextColor(if (st.resErr) C_ERR_TEXT else LawUi.TEXT)
                        resTv.background = if (st.resErr) LawUi.roundBg(ctx, C_ERR_BG, C_ERR_LINE, 8f, 1f) else LawUi.roundBg(ctx, C_RES_BG, C_RES_LINE, 8f, 1f)
                    }
                } finally { syncing = false }
            }
            fbSyncRef = ::syncNow
            syncNow()
        }

        private fun introCard(parent: LinearLayout, q: String) {
            val c = smCard(parent, bottom = 0f)
            c.addView(tv(hl(LawPrompts.MUDAWN_INTRO_TEXT, q), 13.5f, LawUi.TEXT).apply {
                setLineSpacing(0f, 1.4f)
                setTextIsSelectable(true)
            }, mw())
            val btns = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
            btns.addView(View(ctx).apply { setBackgroundColor(C_FB_LINE) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1))
            val flow = LawFlowLayout(ctx, hGapDp = 8f, vGapDp = 8f).apply { setPadding(0, LawUi.dp(ctx, 12f), 0, 0) }
            flow.addView(LawUi.pillBtn(ctx, "GitHub 소스코드 보기") { nav.openUrlExternal("https://github.com/MuDawnLab/LawPlayer") }.apply { tag = "fb_github" })
            flow.addView(LawUi.pillBtn(ctx, "계산식 보러 가기") { goSection("calc") }.apply { tag = "fb_calc" })
            btns.addView(flow, mw())
            c.addView(btns, mw(top = 14f))
        }

        private fun renderFeedback() {
            addHeading(detailCol, "10. 의견 보내기")
            feedbackCard(detailCol, "")
            detailCol.addView(View(ctx), LinearLayout.LayoutParams(1, LawUi.dp(ctx, 2f)))
            introCard(detailCol, "")
        }

        // ───────── 검색 ─────────

        // 실시간 검색용 카드 목록
        fun buildSearchIndex(): List<SearchableCard> = buildList {
            val h = "1. 화면 보는 법"
            add(SearchableCard("help", h, "위 검색창 쓰는 법", "사건번호 질문 AI 채팅 최근 채팅 왼쪽 목록", ::cardSearchHelp))
            add(SearchableCard("help", h, "원문 AI 형광펜 색 뜻", "주황 결론 분홍 논거 하늘 주제 연보라 예외 사실적용 판례 키워드 밑줄", ::cardHlLegend))
            add(SearchableCard("help", h, "PDF 형광펜·펜 길게 누르기", "PDF 굵기 색 투명도", ::foldPdfLong))
            add(SearchableCard("help", h, "문장 길게 누르기 · 오른쪽 클릭", "어구 덩어리 잇기 끊기 이 법리 AI에게 질문하기 이 판례 보며 AI에게 묻기 새 AI 채팅 탭 이 법리 새 탭 이 법리만 정리 조문 복사", ::foldLongPress))
            add(SearchableCard("help", h, "내가 직접 칠하는 형광펜", "형광펜 도구 줄 덜 중요한 내용 빨간 밑줄 지우개 사각형 자유형", ::foldMyHl))
            add(SearchableCard("help", h, "AI용 사용법 (1클릭 복사)", "AI 사용법 복사 ChatGPT Claude", ::cardAiText))
            val a = "2. AI · 실행 방식"
            add(SearchableCard("ai", a, "1–3단계. AI 연결 방식 · AI 회사 · 키 · 모델", "AI 연결 방식 고르기 ChatGPT 구독 연결 사용할 AI 회사 고르기 자동 선택 상태 API 키 모델 설정 생각 수준 새 AI 추가 OpenAI 호환 클로드 코덱스 제미나이 딥시크 Grok OpenRouter 사용량", this@SettingsHost::buildAiModeCard))
            add(SearchableCard("ai", a, "4단계. AI 자동 실행 방식", "자동 실행 방식 단계 순서 판례를 열 때 미리 준비 사실·적용에서 먼저 보여 줄 것 변형 사실 같은 AI 동시에 모두 다시 만들기", this@SettingsHost::buildStepsCard))
            val n = "3. 내게 필요한 버튼"
            add(SearchableCard("need", "$n › 1. 버튼 켜기·끄기", "내게 필요한 것", "버튼 켜기 끄기 학습 심화 변호사시험 실무 빠른 복습 입문 비교 구별 구조도 함정 선택형 사례형 기록형 종이 묶음 전문자료 외국 입법례", ::needToggleCard))
            add(SearchableCard("need", "$n › 2. 순서 · 펼침", "오른쪽 판 AI 정리 칸 표시 순서 · 처음부터 펼침", "순서 끌기 손잡이 위로 아래로 처음부터 펼침 기본 순서", ::needOrderCard))
            add(SearchableCard("need", "$n › 3. 내 버튼", "내 버튼", "내 버튼 만들기 고치기 지침 참고 파일 웹 검색", ::myBtnCard))
            val v = "4. 화면 · 형광펜"
            add(SearchableCard("view", v, "글자 크기", "판결문 본문 글자 크기 px", ::cardFs))
            add(SearchableCard("view", v, "오른쪽 판 폭", "오른쪽 판 폭 막대 PC 태블릿 %", ::cardPw))
            add(SearchableCard("view", v, "당사자 표기", "당사자 한자 한글 甲 乙 갑 을", ::cardParty))
            add(SearchableCard("view", v, "판례 키워드 (AI)", "판례 키워드 밑줄 두 줄 굵게 숨기기", ::cardMust))
            add(SearchableCard("view", "$v › 형광펜 색 · 표시 자세히 정하기", "형광펜 6색 고르기", "형광펜 색 견본 색 코드 처음 색 주제 결론 논거 예외 덜 중요한 내용 판례 키워드", ::cardColors))
            add(SearchableCard("view", "$v › 형광펜 색 · 표시 자세히 정하기", "사실적용 AI 자동 형광펜", "사실적용 상자 형광펜 초록 세로띠", ::cardApplyHl))
            add(SearchableCard("view", "$v › 형광펜 색 · 표시 자세히 정하기", "덜 중요한 어구 연하게", "덜 중요한 어구 연하게 연한 정도", ::cardDim))
            add(SearchableCard("view", "$v › 형광펜 색 · 표시 자세히 정하기", "AI 형광펜 이어 칠하기", "어구마다 끊기 이어서 칠하기", ::cardChunk))
            add(SearchableCard("view", "$v › 형광펜 색 · 표시 자세히 정하기", "법리 문장 사이 빗금(/)", "빗금 슬래시 법리 문장", { p, q -> cardSlash(p, q) }))
            add(SearchableCard("keys", "5. API 키 · 연결", "법제처 Open API 키 · 저장된 AI API 키 모아 보기 · PC 통해서 묻기", "법제처 Open API 키 OC 저장된 AI API 키 모아 보기 직접 추가하는 AI Claude OpenAI Gemini DeepSeek Grok OpenRouter PC 통해서 묻기 Tailscale", this@SettingsHost::buildKeysCard))
            if (!AppEdition.isPublic) {
                add(SearchableCard("paper", "6. 종이 묶음 · PDF", "종이 묶음에 자동으로 모으기", "종이 묶음 모으기 후보 켜기 끄기", ::paperCollectCard))
                add(SearchableCard("paper", "6. 종이 묶음 · PDF", "저장 위치와 시간별 PDF", "종이 묶음 저장 위치 PDF 다운로드 구글 드라이브", ::paperWhereCard))
            }
            add(SearchableCard("prompts", "7. 지침 보기 · 고치기", "AI 채팅 지침", "AI 채팅 지침 답변 말투 형식 모든 채팅 프로젝트 지침 채팅 이름 저절로", this@SettingsHost::buildChatGuideCard))
            add(SearchableCard("prompts", "7. 지침 보기 · 고치기", "버튼별 AI 지침", "버튼별 AI 지침 프롬프트 JSON 고치기 새 기본 지침", this@SettingsHost::buildPromptEditorCard))
            add(SearchableCard("xfer", "8. 자료 옮기기 · 백업", "자료 보내기·받기", "백업 복원 내보내기 받기 zip QR 튕김 기록", ::xferCard))
            val p = "9. PDF · 필기"
            add(SearchableCard("pdf", p, "1단계. PDF 보기", "쪽 넘기기 가로 한 쪽씩 세로 이어 보기 쪽 맞춤 폭에 맞추기 쪽 전체 새 탭 + 최근 PDF 지난 대화 개수 더 보기", ::pdfStep1))
            add(SearchableCard("pdf", p, "2단계. 형광펜 · S펜", "형광펜 맞추기 글자에 맞추기 자유 S펜 지우개 모서리 둥글기 글상자 메모 꾸미기 글꼴 굵기 배경 테두리 정렬 모양 아이콘 찾기 검색 돋보기 평탄화 새기기", ::pdfStep2))
            add(SearchableCard("pdf", p, "3단계. PDF에서 AI 기능 쓰기", "판례 번호 조문 점선 미리보기 화면 이미지 AI 읽기 스캔 형광펜 긋기 미리 준비 다시 만들기 몇 쪽 이 법리 AI에게 질문하기", ::pdfStep3))
            add(SearchableCard("pdf", p, "태블릿에서 AI 부르는 법", "태블릿 AI 부르는 법 ChatGPT 로그인 요금제 뒤에서 묻기 API 키 제미나이 딥시크 Grok OpenRouter", { pp, qq -> buildTabletAiCard(pp, qq) }))
            add(SearchableCard("feedback", "10. 의견 보내기", "의견 보내기", "의견 보내기 이메일 전송 원리 업데이트 공지", ::feedbackCard))
            add(SearchableCard("feedback", "10. 의견 보내기", "MuDawn 소개", "MuDawn 소개 GitHub 소스코드 계산식", ::introCard))
        }

        /** 실시간 검색 결과: 맞는 설정 카드를 장별로 + 맞는 계산식 카드 */
        fun renderSearchResults(q: String) {
            val tokens = q.lowercase(Locale.ROOT).split(Py.WS_RUN).filter { it.isNotEmpty() }
            fun matches(hay: String): Boolean {
                val low = hay.lowercase(Locale.ROOT)
                return tokens.all { low.contains(it) }
            }

            addHeading(detailCol, "검색 결과: '$q'", "찾은 카드에서 바로 값을 바꿀 수 있고, [해당 장 열기 →]로 그 장 전체를 볼 수 있어요.", q)
            var foundCount = 0

            val cards = buildSearchIndex().filter { matches("${it.sectionPath} ${it.title} ${it.keywords}") }
            var lastId = ""
            for (entry in cards) {
                foundCount++
                if (entry.sectionId != lastId) {
                    lastId = entry.sectionId
                    val secRow = LinearLayout(ctx).apply {
                        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                        setPadding(0, LawUi.dp(ctx, 6f), 0, LawUi.dp(ctx, 6f))
                    }
                    secRow.addView(tv(LawUi.highlightFound(entry.sectionPath, q), 12.5f, LawUi.SUBTLE, 600), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                    secRow.addView(LawUi.smallBtn(ctx, "해당 장 열기 →") { goSection(entry.sectionId) })
                    detailCol.addView(secRow)
                }
                entry.build(detailCol, q)
            }

            val matchedFormulas = LawSettingsCalc.formulas().filter { f ->
                val hay = f.title + " " + f.eq + " " + f.desc + " " +
                    f.params.joinToString(" ") { "${it.key} ${it.label} ${it.eff}" } + " " +
                    f.legend.joinToString(" ") { "${it.first} ${it.second}" } + " " +
                    (f.expr?.vars?.joinToString(" ") ?: "")
                matches(hay)
            }
            if (matchedFormulas.isNotEmpty()) {
                val secRow = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, LawUi.dp(ctx, 8f), 0, LawUi.dp(ctx, 6f))
                }
                secRow.addView(tv(LawUi.highlightFound("계산식 (${matchedFormulas.size}건)", q), 12.5f, LawUi.SUBTLE, 600), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                secRow.addView(LawUi.smallBtn(ctx, "해당 장 열기 →") { goSection("calc", matchedFormulas.first().id) })
                detailCol.addView(secRow)
                for (f in matchedFormulas) {
                    foundCount++
                    buildFormulaCard(detailCol, f, q, forceOpen = true)
                }
            }

            if (foundCount == 0) {
                detailCol.addView(tv("'$q'와 맞는 설정이나 계산식을 찾지 못했어요.", 13.5f, LawUi.SUBTLE), mw(top = 12f))
            }
        }

        // ───────── 왼쪽 목차(넓은 창은 나무 목차, 좁은 창은 가로 한 줄) ─────────

        private fun navItemBg(on: Boolean) =
            if (on) LawUi.roundBg(ctx, Color.WHITE, C_NAV_ON_LINE, 8f, 1f) else LawUi.roundBg(ctx, Color.TRANSPARENT, Color.TRANSPARENT, 8f, 1f)

        fun renderNavTree() {
            if (!isWide) { renderNavStrip(); return }
            navCol.removeAllViews()
            for (sec in sections) {
                val selected = searchQuery.isEmpty() && curSec == sec.id
                val row = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    tag = "nav:${sec.id}"
                    isSelected = selected
                    background = navItemBg(selected)
                    setPadding(LawUi.dp(ctx, 11f), LawUi.dp(ctx, 8f), LawUi.dp(ctx, 6f), LawUi.dp(ctx, 8f))
                    setOnClickListener { goSection(sec.id) }
                }
                row.addView(tv(sec.name, 13f, if (selected) C_ON_TEXT else LawUi.TEXT, if (selected) 600 else 400).apply {
                    tag = "nav_name:${sec.id}"
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                val isOpen = sec.id in expandedGroups
                if (sec.isGroup) {
                    row.addView(tv(if (isOpen) "▾" else "▸", 11.5f, LawUi.SUBTLE, 500).apply {
                        tag = "nav_arrow:${sec.id}"
                        setPadding(LawUi.dp(ctx, 8f), 0, LawUi.dp(ctx, 4f), 0)
                        setOnClickListener {
                            if (sec.id in expandedGroups) expandedGroups.remove(sec.id) else expandedGroups.add(sec.id)
                            renderNavTree()
                        }
                    })
                }
                navCol.addView(row, mw(bottom = 3f))
                if (sec.isGroup && isOpen) {
                    for (child in sec.children) {
                        val on = searchQuery.isEmpty() && curSec == "need" && child.id == "need.$needSub"
                        val cRow = LinearLayout(ctx).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = Gravity.CENTER_VERTICAL
                            tag = "nav:${child.id}"
                            isSelected = on
                            setPadding(LawUi.dp(ctx, 16f), LawUi.dp(ctx, 5f), LawUi.dp(ctx, 6f), LawUi.dp(ctx, 5f))
                            setOnClickListener { goSection(child.id) }
                        }
                        cRow.addView(View(ctx).apply {
                            setBackgroundColor(if (on) LawUi.ACCENT else LawUi.SUBTLE)
                            alpha = if (on) 1f else 0.55f
                        }, LinearLayout.LayoutParams(LawUi.dp(ctx, 2f).coerceAtLeast(2), LawUi.dp(ctx, 13f)).apply { rightMargin = LawUi.dp(ctx, 9f) })
                        cRow.addView(tv(child.name, 12.5f, if (on) C_ON_TEXT else LawUi.SUBTLE, if (on) 600 else 400),
                            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                        navCol.addView(cRow, mw(bottom = 1f))
                    }
                }
            }
        }

        private fun renderNavStrip() {
            navStrip.removeAllViews()
            for (sec in sections) {
                val selected = searchQuery.isEmpty() && curSec == sec.id
                navStrip.addView(tv(sec.name, 12.5f, if (selected) C_ON_TEXT else LawUi.TEXT, if (selected) 600 else 400).apply {
                    tag = "nav:${sec.id}"
                    isSelected = selected
                    isSingleLine = true
                    background = navItemBg(selected)
                    setPadding(LawUi.dp(ctx, 10f), LawUi.dp(ctx, 6f), LawUi.dp(ctx, 10f), LawUi.dp(ctx, 6f))
                    setOnClickListener { goSection(sec.id) }
                }, ww().apply { rightMargin = LawUi.dp(ctx, 4f) })
            }
            // 고른 장이 보이게 옆으로 밀어 둬요
            navStripScroll.post {
                val v = navStrip.findViewWithTag<View>("nav:$curSec") ?: return@post
                if (v.left < navStripScroll.scrollX || v.right > navStripScroll.scrollX + navStripScroll.width) {
                    navStripScroll.scrollTo(max(0, v.left - LawUi.dp(ctx, 8f)), 0)
                }
            }
        }

        /** 장 그리기 함수를 정하고 검색창을 이은 뒤 처음 화면을 그려 그 뿌리 뷰를 돌려줍니다. */
        fun build(): View {
            renderAll = {
                rendering = true
                try {
                    fbSyncRef = null
                    gptRefreshers.clear()
                    renderedAiMode = LawSet.aiMode
                    renderNavTree()
                    detailCol.removeAllViews()
                    if (searchQuery.isNotEmpty()) {
                        renderSearchResults(searchQuery)
                    } else {
                        when (curSec) {
                            "help" -> renderHelp()
                            "ai" -> buildAiPane(detailCol)
                            "need" -> renderNeed()
                            "view" -> renderView()
                            "keys" -> buildKeysPane(detailCol)
                            "paper" -> renderPaper()
                            "prompts" -> buildPromptsPane(detailCol)
                            "xfer" -> renderXfer()
                            "pdf" -> renderPdf()
                            "feedback" -> renderFeedback()
                            "calc" -> renderCalc()
                            else -> renderHelp()
                        }
                    }
                } finally {
                    rendering = false
                }
            }

            searchEd.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
                override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    val nq = s?.toString()?.trim().orEmpty()
                    if (nq != searchQuery) {
                        searchQuery = nq
                        renderAll()
                        detailScroll.post { detailScroll.scrollTo(0, 0) }
                    }
                }
            })

            if (curSec == "paper") loadPaper()
            renderAll()
            afterRenderScroll()
            return rootFrame
        }
    }
}
