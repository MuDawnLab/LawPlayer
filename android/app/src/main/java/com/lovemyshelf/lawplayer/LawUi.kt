package com.lovemyshelf.lawplayer

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextPaint
import android.text.style.ClickableSpan
import android.text.style.ForegroundColorSpan
import android.text.style.ScaleXSpan
import android.text.style.StyleSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.Checkable
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 네이티브 판례 화면이 MainActivity 및 탭 관리자·파일 선택기·설정창과 통신하는 콜백 인터페이스.
 */
interface LawNav {
    fun openCase(no: String, title: String = "", newTab: Boolean = true)
    fun openCaseAndAsk(no: String, question: String) { openCase(no, "", false) }
    fun openArt(law: String, jo: String, label: String = "", date: String = "", newTab: Boolean = true)
    fun openRule(text: String, no: String = "", ctx: String = "", imgKey: String = "", newTab: Boolean = true)
    fun openLone(no: String, text: String, imgKey: String = "", newTab: Boolean = true)
    fun openLawChat(initialQuestion: String = "", convId: String = "", newTab: Boolean = true)
    fun openPaper(subject: String = "")
    fun onLinkTap(no: String, law: String, jo: String, label: String = "", date: String = "")
    fun openSettings(section: String = "overview")
    fun pickImage(fromCamera: Boolean, cb: (List<String>) -> Unit)
    fun pickMyRefFile(btnId: String, cb: (JSONObject) -> Unit)
    fun updateTabTitle(title: String)
    fun showNotice(msg: String)
    fun showNotice(msg: String, kind: String) { showNotice(msg) }
    /** 판례 화면 아래쪽 가운데에 잠깐 뜨는 검은 알림. ms 동안 보이고 사라져요. */
    fun toast(msg: String, ms: Long = 2600L) { showNotice(msg) }
    /** 앱 탭 줄 오른쪽의 노란 알림(앱 전체 상태). */
    fun showAppStatus(msg: String) { showNotice(msg) }
    fun openUrlExternal(url: String)
    fun startChatGptLogin()
    fun logoutChatGpt()
    fun exportXfer()
    fun importXfer()
    fun scanPcQr()
    fun openMarkToolsManager()
    fun openCrashLog()
    fun redoPrep()
    fun onPdfSettingsChanged()
}

/**
 * 왼쪽 판례·질문 목록과 위 줄이 판례 화면에서 읽어 가는 값. 판례 화면이 구현해요.
 * 값이 바뀌면 setSideChangedListener로 받은 함수를 불러 목록을 다시 그리게 해요.
 */
interface LawSideInfo {
    /** 지금 보는 판례: 사건번호와 작은 글(법원 선고일). 판례가 없으면 null. */
    fun sideCurrent(): Pair<String, String>? = null
    /** 참조한 판례: 사건번호와 작은 글(비면 작은 글 없음). */
    fun sideCited(): List<Pair<String, String>> = emptyList()
    /** AI 상태: "" 보통, "busy" 읽는 중, "error" 못 읽음. */
    fun sideAiState(): String = ""
    /** 판례 화면 아래 줄 높이(px, 위 선 포함). 목록과 위에 뜨는 창이 이 위에서 끝나요. */
    fun sideBottomBarPx(): Int = 0
    /** 넓은 화면에서 왼쪽에 붙은 목록의 폭(px, 없으면 0). 아래 줄은 화면 폭 그대로 두고 본문만 이만큼 밀어요. 처리했으면 참. */
    fun setSideInset(px: Int): Boolean = false
    fun setSideChangedListener(l: (() -> Unit)?) {}
}

/**
 * 판례 화면의 글자 키. 판례 화면이 구현하면 앱이 키를 받을 때 이것을 불러요.
 * keyStep: Z(-1)·X(+1) 앞·뒤 법리 문장, keyTogglePane: C 오른쪽 판, keyToggleSet: V("showSrc")·B("showRole"),
 * keyEscape: 고른 문장 풀기와 역할 메뉴 닫기.
 */
interface LawCaseKeys {
    fun keyStep(d: Int)
    fun keyTogglePane()
    fun keyToggleSet(key: String)
    fun keyEscape()
}

/** 판례 화면이 앱 틀에 알려 주는 것: 이 판례에서 '이 법리만 정리'를 시작하고, 지금 판례 id(prec:123 꼴)를 알려요. */
interface LawCaseMore {
    fun startLone(text: String, ctx: String, from: String, imgKey: String)
    fun currentPid(): String = ""
}

/**
 * 실제 탭 닫기 또는 액티비티 종료 시에만 리스너와 백그라운드 폴링을 해제하기 위한 생명주기 계약.
 * 탭 전환 시 발생하는 onDetachedFromWindow에서는 호출하지 않습니다.
 */
interface LawDestroyable {
    fun destroy()
}

/**
 * 안드로이드 기본 Switch 드로어블의 세로 줄 겹침을 없앤 커스텀 Canvas 토글 스위치.
 */
class LawToggleSwitch(
    ctx: Context,
    initialChecked: Boolean = false,
    private var onToggle: ((Boolean) -> Unit)? = null
) : View(ctx), Checkable {
    private var checkedState: Boolean = initialChecked
    private val density = ctx.resources.displayMetrics.density
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val trackRect = RectF()

    init {
        isClickable = true
        isFocusable = true
        setOnClickListener { toggle() }
    }

    override fun isChecked(): Boolean = checkedState

    override fun setChecked(checked: Boolean) {
        if (checkedState == checked) return
        checkedState = checked
        invalidate()
    }

    fun setCheckedAndNotify(checked: Boolean) {
        if (checkedState == checked) return
        checkedState = checked
        invalidate()
        onToggle?.invoke(checkedState)
    }

    override fun toggle() {
        checkedState = !checkedState
        invalidate()
        onToggle?.invoke(checkedState)
    }

    fun setOnCheckedChangeListener(cb: ((Boolean) -> Unit)?) {
        onToggle = cb
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = (44f * density).roundToInt()
        val h = (24f * density).roundToInt()
        setMeasuredDimension(resolveSize(w, widthMeasureSpec), resolveSize(h, heightMeasureSpec))
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val inset = 1f * density
        trackRect.set(inset, inset, w - inset, h - inset)
        val radius = (h - inset * 2f) * 0.5f

        trackPaint.color = if (checkedState) LawUi.ACCENT else Color.parseColor("#CBD5E1")
        canvas.drawRoundRect(trackRect, radius, radius, trackPaint)

        val thumbPad = 3f * density
        val thumbR = (h * 0.5f - thumbPad).coerceAtLeast(3f * density)
        val cx = if (checkedState) w - thumbPad - thumbR else thumbPad + thumbR
        val cy = h * 0.5f

        thumbPaint.color = Color.WHITE
        canvas.drawCircle(cx, cy, thumbR, thumbPaint)
        strokePaint.color = if (checkedState) Color.parseColor("#221B64DA") else Color.parseColor("#331E293B")
        strokePaint.strokeWidth = 0.8f * density
        canvas.drawCircle(cx, cy, thumbR, strokePaint)
    }
}

/**
 * 판례·조문 점선 짧게 톡 눌렀을 때 표시되는 밝은 쿨그레이 미리보기 카드 홀더.
 */
data class MarkPreviewCardHolder(
    val root: LinearLayout,
    val badgeTv: TextView,
    val titleTv: TextView,
    val subTv: TextView,
    val aiTv: TextView,
    val bodyTv: TextView,
    val openBtn: TextView,
    val copyBtn: TextView,
    val closeBtn: TextView
)

/**
 * 실제 가용 폭 기준으로 자식 뷰를 자동 줄바꿈 배치하는 FlowLayout.
 * 긴 한글 법률 키워드나 칩을 세로로 찌그러뜨리지 않고 가로 폭 안에서 자연스럽게 다음 줄로 내립니다.
 */
class LawFlowLayout(
    ctx: Context,
    hGapDp: Float = 6f,
    vGapDp: Float = 6f
) : ViewGroup(ctx) {
    var hGapPx: Int = LawUi.dp(ctx, hGapDp)
    var vGapPx: Int = LawUi.dp(ctx, vGapDp)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val wMode = MeasureSpec.getMode(widthMeasureSpec)
        val wSize = MeasureSpec.getSize(widthMeasureSpec)
        val availW = if (wMode == MeasureSpec.UNSPECIFIED) Int.MAX_VALUE else max(1, wSize - paddingLeft - paddingRight)

        var lineW = 0
        var lineH = 0
        var maxLineW = 0
        var totalH = 0

        val childWSpec = if (availW == Int.MAX_VALUE) {
            MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        } else {
            MeasureSpec.makeMeasureSpec(availW, MeasureSpec.AT_MOST)
        }
        val childHSpec = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)

        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (child.visibility == View.GONE) continue
            val lp = child.layoutParams
            val cwSpec = if (lp != null && lp.width >= 0) {
                MeasureSpec.makeMeasureSpec(min(lp.width, availW), MeasureSpec.EXACTLY)
            } else {
                childWSpec
            }
            val chSpec = if (lp != null && lp.height >= 0) {
                MeasureSpec.makeMeasureSpec(lp.height, MeasureSpec.EXACTLY)
            } else {
                childHSpec
            }
            child.measure(cwSpec, chSpec)
            val cw = min(child.measuredWidth, availW)
            val ch = child.measuredHeight

            if (lineW > 0 && lineW + hGapPx + cw > availW) {
                totalH += lineH + vGapPx
                maxLineW = max(maxLineW, lineW)
                lineW = cw
                lineH = ch
            } else {
                if (lineW > 0) lineW += hGapPx
                lineW += cw
                lineH = max(lineH, ch)
            }
        }
        if (lineW > 0 || lineH > 0) {
            totalH += lineH
            maxLineW = max(maxLineW, lineW)
        }

        val desiredW = maxLineW + paddingLeft + paddingRight
        val desiredH = totalH + paddingTop + paddingBottom
        val finalW = when (wMode) {
            MeasureSpec.EXACTLY -> wSize
            MeasureSpec.AT_MOST -> min(desiredW, wSize)
            else -> desiredW
        }
        val hMode = MeasureSpec.getMode(heightMeasureSpec)
        val hSize = MeasureSpec.getSize(heightMeasureSpec)
        val finalH = when (hMode) {
            MeasureSpec.EXACTLY -> hSize
            MeasureSpec.AT_MOST -> min(desiredH, hSize)
            else -> desiredH
        }
        setMeasuredDimension(finalW, finalH)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val availW = max(1, (r - l) - paddingLeft - paddingRight)
        val rows = ArrayList<Pair<Int, ArrayList<View>>>()
        var curRow = ArrayList<View>()
        var lineW = 0
        var lineH = 0

        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (child.visibility == View.GONE) continue
            val cw = min(child.measuredWidth, availW)
            val ch = child.measuredHeight
            if (lineW > 0 && lineW + hGapPx + cw > availW) {
                rows.add(lineH to curRow)
                curRow = ArrayList()
                curRow.add(child)
                lineW = cw
                lineH = ch
            } else {
                if (lineW > 0) lineW += hGapPx
                curRow.add(child)
                lineW += cw
                lineH = max(lineH, ch)
            }
        }
        if (curRow.isNotEmpty()) rows.add(lineH to curRow)

        var y = paddingTop
        for ((rh, rowViews) in rows) {
            var x = paddingLeft
            for (child in rowViews) {
                val cw = min(child.measuredWidth, availW)
                val ch = child.measuredHeight
                val topOffset = (rh - ch) / 2
                child.layout(x, y + topOffset, x + cw, y + topOffset + ch)
                x += cw + hGapPx
            }
            y += rh + vGapPx
        }
    }
}

/**
 * 우하단 모서리에 밝은 쿨그레이 카드 + 좌측 4dp 색띠로 표시되고 7초 뒤 자동으로 사라지는 알림 호스트.
 */
class NoticeHost(ctx: Context) : FrameLayout(ctx) {
    private val main = Handler(Looper.getMainLooper())
    private val card = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = LawUi.roundBg(ctx, LawUi.PANEL, LawUi.LINE, 10f, 1f)
        elevation = LawUi.dp(ctx, 8f).toFloat()
        visibility = View.GONE
        isClickable = true
        setOnClickListener { dismiss() }
    }
    private val stripe = View(ctx)
    private val msgTv = TextView(ctx).apply {
        LawFonts.apply(this, 500)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(12.5f))
        setTextColor(LawUi.TEXT)
        maxLines = 3
        setPadding(LawUi.dp(ctx, 11f), LawUi.dp(ctx, 9f), LawUi.dp(ctx, 13f), LawUi.dp(ctx, 9f))
    }
    private val hideRun = Runnable { dismiss() }

    init {
        isClickable = false
        isFocusable = false
        val stripeLp = LinearLayout.LayoutParams(LawUi.dp(ctx, 4f), ViewGroup.LayoutParams.MATCH_PARENT)
        stripe.background = GradientDrawable().apply {
            setColor(LawUi.ACCENT)
            val rad = LawUi.dp(ctx, 10f).toFloat()
            cornerRadii = floatArrayOf(rad, rad, 0f, 0f, 0f, 0f, rad, rad)
        }
        card.addView(stripe, stripeLp)
        card.addView(msgTv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val lp = LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.END).apply {
            rightMargin = LawUi.dp(ctx, 14f)
            bottomMargin = LawUi.dp(ctx, 14f)
            leftMargin = LawUi.dp(ctx, 14f)
        }
        addView(card, lp)
    }

    fun show(msg: String, kind: String = "info") {
        if (msg.isBlank()) return
        main.removeCallbacks(hideRun)
        val col = when (kind) {
            "success", "ok" -> LawUi.SUCCESS
            "warn" -> LawUi.AMBER
            "error", "danger" -> LawUi.DANGER
            else -> LawUi.ACCENT
        }
        (stripe.background as? GradientDrawable)?.setColor(col)
        msgTv.text = if (kind in setOf("error", "danger", "warn")) LawUi.friendlyError(raw = msg) else msg
        msgTv.maxWidth = LawUi.dp(context, 380f)
        card.visibility = View.VISIBLE
        main.postDelayed(hideRun, 7000L)
    }

    fun dismiss() {
        main.removeCallbacks(hideRun)
        card.visibility = View.GONE
    }
}

/**
 * 접이식 상자(FoldGroup): ▸/▾ 화살표, 제목, 상태 칩, 접힘 본문 컨테이너를 한 묶음으로 제공합니다.
 */
class FoldGroup(
    ctx: Context,
    title: String,
    statusChip: String = "",
    initialOpen: Boolean = false,
    private val onToggle: ((Boolean) -> Unit)? = null
) : LinearLayout(ctx) {
    var isOpen: Boolean = initialOpen
        private set

    val headerRow = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(LawUi.dp(ctx, 12f), LawUi.dp(ctx, 9f), LawUi.dp(ctx, 12f), LawUi.dp(ctx, 9f))
    }
    private val arrowTv = TextView(ctx).apply {
        LawFonts.apply(this, 600)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(12.5f))
        setTextColor(LawUi.SUBTLE)
    }
    private val titleTv = TextView(ctx).apply {
        LawFonts.apply(this, 600)
        text = title
        setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(13.5f))
        setTextColor(LawUi.TEXT)
    }
    val chipTv = TextView(ctx).apply {
        LawFonts.apply(this, 500)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(11.5f))
        setTextColor(LawUi.SUBTLE)
        background = LawUi.roundBg(ctx, LawUi.RAISED, LawUi.LINE, 6f)
        setPadding(LawUi.dp(ctx, 7f), LawUi.dp(ctx, 2f), LawUi.dp(ctx, 7f), LawUi.dp(ctx, 2f))
        visibility = if (statusChip.isNotEmpty()) View.VISIBLE else View.GONE
        text = statusChip
    }
    val bodyDivider = LawUi.divider(ctx)
    val body = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(LawUi.dp(ctx, 12f), LawUi.dp(ctx, 10f), LawUi.dp(ctx, 12f), LawUi.dp(ctx, 12f))
    }

    init {
        orientation = VERTICAL
        background = LawUi.roundBg(ctx, LawUi.PANEL, LawUi.LINE, 10f)
        headerRow.addView(arrowTv, LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            rightMargin = LawUi.dp(ctx, 6f)
        })
        headerRow.addView(titleTv, LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        headerRow.addView(chipTv)
        headerRow.setOnClickListener { setOpen(!isOpen) }
        addView(headerRow, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        addView(bodyDivider)
        addView(body, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        syncOpen(false)
    }

    fun setOpen(open: Boolean, notify: Boolean = true) {
        if (isOpen == open) return
        isOpen = open
        syncOpen(notify)
    }

    fun setChipText(t: String) {
        chipTv.text = t
        chipTv.visibility = if (t.isNotEmpty()) View.VISIBLE else View.GONE
    }

    private fun syncOpen(notify: Boolean) {
        arrowTv.text = if (isOpen) "▾" else "▸"
        val vis = if (isOpen) View.VISIBLE else View.GONE
        bodyDivider.visibility = vis
        body.visibility = vis
        if (notify) onToggle?.invoke(isOpen)
    }
}

/**
 * Kotlin 로컬 판례 엔진 직접 호출 래퍼.
 * 태블릿 기본 모드(배포용 전체 및 개인용 기본값)에서는 Panrye·PLaw·PAi·PTab·PPaper·PExam을 메모리에서 직접 호출하며,
 * 개인용에서 PC 경유 모드(AppSet.aiWhere == "pc")가 켜진 경우에만 Route를 통해 PC 서버와 통신합니다.
 */
object LawApi {
    /** PC로 보낼지: 'PC 통해서'일 때, 또는 태블릿 판례 기능이 고장으로 꺼졌을 때. */
    private fun usePc(): Boolean = !AppEdition.isPublic && (Guard.isOff(Guard.PANRYE) || AppSet.aiWhere == "pc")

    /** 묻기가 PC를 거치는지(붙인 파일을 글과 그림으로 바꿔 보내는 길) */
    fun viaPc(): Boolean = usePc()

    private fun enc(s: String): String = try { URLEncoder.encode(s, "UTF-8") } catch (_: Throwable) { s }

    private fun pcGet(pathQ: String, timeoutMs: Int = 60_000): Res =
        Route.call("GET", pathQ, null, timeoutMs, fromPage = true)

    private fun pcPost(pathQ: String, body: JSONObject, timeoutMs: Int = 120_000): Res =
        Route.call("POST", pathQ, body.toString().toByteArray(Charsets.UTF_8), timeoutMs, fromPage = true)

    fun search(q: String): JSONArray {
        if (!usePc()) return PLaw.search(q)
        val r = pcGet("/api/search?q=${enc(q)}")
        if (!r.ok) throw IllegalStateException(r.json()?.optString("error").orEmpty().ifEmpty { "검색 실패" })
        return try { JSONArray(r.text()) } catch (_: Throwable) { JSONArray() }
    }

    fun findPrec(q: String): JSONArray {
        if (!usePc()) return PLaw.findPrec(q)
        val r = pcGet("/api/find?q=${enc(q)}")
        if (!r.ok) return JSONArray()
        return try { JSONArray(r.text()) } catch (_: Throwable) { JSONArray() }
    }

    fun precedent(pid: String): JSONObject {
        if (!usePc()) return PLaw.precedent(pid)
        val r = pcGet("/api/prec?id=${enc(pid)}")
        if (!r.ok) throw IllegalStateException(r.json()?.optString("error").orEmpty().ifEmpty { "판례 조회 실패" })
        return r.json() ?: JSONObject()
    }

    fun lower(pid: String): JSONObject {
        if (!usePc()) return PLaw.lower(pid)
        val r = pcGet("/api/lower?id=${enc(pid)}")
        return r.json() ?: JSONObject().put("status", "none")
    }

    fun article(law: String, jo: String, date: String = ""): JSONObject {
        if (!usePc()) return PLaw.article(law, jo, date)
        val r = pcGet("/api/article?law=${enc(law)}&jo=${enc(jo)}&date=${enc(date)}")
        if (!r.ok) throw IllegalStateException(r.json()?.optString("error").orEmpty().ifEmpty { "조문 조회 실패" })
        return r.json() ?: JSONObject()
    }

    fun lawChange(law: String, jo: String, date: String = ""): JSONObject {
        if (!usePc()) return PLaw.lawChange(law, jo, date)
        val r = pcGet("/api/lawchange?law=${enc(law)}&jo=${enc(jo)}&date=${enc(date)}")
        return r.json() ?: JSONObject().put("status", "none")
    }

    fun webArticle(b: JSONObject): JSONObject {
        if (!usePc()) return Jobs.start("artweb:${b.optString("law")}:${b.optString("jo")}") { PTab.webArticle(b) }
        val r = pcPost("/api/webarticle", b)
        return r.json() ?: JSONObject().put("status", "error").put("error", "웹 조문 조회 실패")
    }

    fun aiRequest(b: JSONObject): JSONObject {
        if (!usePc()) return PAi.aiRequest(b)
        val r = pcPost("/api/ai", b)
        return r.json() ?: JSONObject().put("status", "error").put("error", "AI 요청 실패")
    }

    fun webCase(b: JSONObject): JSONObject {
        if (!usePc()) return PAi.webRequest(b)
        val r = pcPost("/api/webcase", b)
        return r.json() ?: JSONObject().put("status", "error").put("error", "웹 판례 검색 실패")
    }

    fun tabAi(b: JSONObject): JSONObject {
        if (!usePc()) return PTab.request(b)
        val r = pcPost("/api/tabai", b)
        return r.json() ?: JSONObject().put("status", "error").put("error", "탭 AI 요청 실패")
    }

    /**
     * 뒤에서 도는 묻기의 상태. 'PC 통해서'로 보낸 묻기는 'PC 통해서'를 꺼도 Route가 맡아요:
     * PC에서 사라졌으면 PC에 다시 보내고, PC에 닿지 않으면 태블릿에서 같은 요청을 다시 해요.
     */
    fun jobState(key: String): JSONObject {
        if (!usePc() && !Route.hasJob(key)) return Jobs.state(key)
        val r = pcGet("/api/job?key=${enc(key)}", 30_000)
        return r.json() ?: JSONObject().put("state", "none")
    }

    fun exam(keywords: JSONArray, type: String): JSONObject {
        if (AppEdition.isPublic) return JSONObject().put("cands", JSONArray()).put("have", false)
        if (!usePc()) {
            val k = if (type in PExam.KINDS) type else ""
            return JSONObject().put("cands", PExam.find(keywords, k)).put("have", PExam.have(k))
        }
        val r = pcPost("/api/exam", JSONObject().put("keywords", keywords).put("type", type))
        return r.json() ?: JSONObject().put("cands", JSONArray()).put("have", false)
    }

    fun askLoad(convId: String = ""): JSONObject {
        if (!usePc()) return (if (convId.isNotEmpty()) PAi.askLoad(convId) else null) ?: PAi.askLatest()
        val r = pcGet(if (convId.isNotEmpty()) "/api/ask?conv=${enc(convId)}" else "/api/ask")
        return r.json() ?: JSONObject().put("status", "none")
    }

    /**
     * PC는 붙인 파일을 받지 않아요: 태블릿에서 글과 그림으로 바꿔 질문 글과 그림 목록에 넣어요.
     * 그림은 PC가 받는 data URL로, 파일 목록은 빼요.
     */
    private fun filesForPc(b: JSONObject): JSONObject {
        val atts = AiFiles.Att.list(b.optJSONArray("files"))
        if (atts.isEmpty()) return b
        val (q, imgs) = AiFiles.forPc(atts, Py.str(b, "question"))
        val out = JSONObject(b.toString())
        out.remove("files")
        out.put("question", q)
        val arr = out.optJSONArray("images") ?: JSONArray().also { out.put("images", it) }
        for (im in imgs) arr.put("data:${im.mime};base64," + android.util.Base64.encodeToString(im.data, android.util.Base64.NO_WRAP))
        return out
    }

    fun askSend(b: JSONObject): JSONObject {
        if (!usePc()) return Jobs.start(PAi.convJob("ask", b)) { PAi.ask(b) }
        val r = pcPost("/api/ask", filesForPc(b))
        return r.json() ?: JSONObject().put("state", "error").put("error", "질문 전송 실패")
    }

    fun lawList(): JSONArray {
        if (!usePc()) return PAi.lawList()
        val r = pcGet("/api/law?list=1")
        return r.json()?.optJSONArray("list") ?: JSONArray()
    }

    fun lawLoad(convId: String = ""): JSONObject {
        if (!usePc()) {
            return if (convId.isNotEmpty()) (PAi.lawLoad(convId) ?: JSONObject().put("status", "none"))
            else PAi.lawLatest()
        }
        val r = pcGet(if (convId.isNotEmpty()) "/api/law?conv=${enc(convId)}" else "/api/law")
        return r.json() ?: JSONObject().put("status", "none")
    }

    fun lawSend(b: JSONObject): JSONObject {
        if (!usePc()) return Jobs.start(PAi.convJob("law", b)) { PAi.lawAsk(b) }
        val r = pcPost("/api/law", filesForPc(b))
        return r.json() ?: JSONObject().put("state", "error").put("error", "법률 질문 전송 실패")
    }

    fun loneList(pid: String): JSONArray {
        if (!usePc()) return PAi.loneList(pid)
        val r = pcGet("/api/lone?id=${enc(pid)}")
        return try { JSONArray(r.text()) } catch (_: Throwable) { JSONArray() }
    }

    fun hlLoad(no: String): JSONObject = try {
        if (!usePc()) Panrye.hlLoad(no) else pcGet("/api/hl?no=${enc(no)}").json() ?: JSONObject().put("list", JSONArray())
    } catch (_: Throwable) { JSONObject().put("list", JSONArray()) }

    /** 내가 칠한 것을 저장해요. 못 하면 까닭을 담아 던져요(부른 쪽이 알림을 띄워요). */
    fun hlSave(no: String, list: JSONArray) {
        val body = JSONObject().put("no", no).put("list", list)
        if (!usePc()) { Panrye.hlSave(body); return }
        val r = pcPost("/api/hl", body)
        if (!r.ok) throw IllegalStateException(r.json()?.optString("error").orEmpty().ifEmpty { "PC에 저장하지 못했어요" })
    }

    fun editsLoad(no: String): JSONObject = try {
        if (!usePc()) Panrye.editsLoad(no) else pcGet("/api/edits?no=${enc(no)}").json()
            ?: JSONObject().put("cut", JSONObject()).put("role", JSONObject())
    } catch (_: Throwable) { JSONObject().put("cut", JSONObject()).put("role", JSONObject()) }

    /** 문장을 고친 것을 저장해요. 못 하면 까닭을 담아 던져요(부른 쪽이 알림을 띄워요). */
    fun editsSave(no: String, cut: JSONObject, role: JSONObject) {
        val body = JSONObject().put("no", no).put("cut", cut).put("role", role)
        if (!usePc()) { Panrye.editsSave(body); return }
        val r = pcPost("/api/edits", body)
        if (!r.ok) throw IllegalStateException(r.json()?.optString("error").orEmpty().ifEmpty { "PC에 저장하지 못했어요" })
    }

    /**
     * 최근 본 판례를 기기에도 한 벌 남겨 두는 파일. 'PC 통해서 묻기'일 때 PC에 닿지 않아도 목록을 보여 주고,
     * PC 쪽 목록이 비어 있으면 이 사본을 한 번 올려요. 앱이 시작할 때 정해요(정하지 않으면 사본 없이 동작).
     */
    @Volatile var recentCopyFile: java.io.File? = null
    private val recentLock = Any()

    private fun recentCopyRead(): JSONArray? = try {
        recentCopyFile?.takeIf { it.isFile }?.let { JSONObject(it.readText()).optJSONArray("list") }
    } catch (_: Throwable) { null }

    private fun recentCopyWrite(list: JSONArray) {
        val f = recentCopyFile ?: return
        try {
            f.parentFile?.mkdirs()
            val tmp = java.io.File(f.parentFile, f.name + ".tmp")
            tmp.writeText(JSONObject().put("list", list).toString())
            if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
        } catch (_: Throwable) {}
    }

    fun recentLoad(): JSONArray {
        val copy = recentCopyRead()
        if (!usePc()) {
            val o = try { Panrye.recentLoad() } catch (_: Throwable) { null }
            return o?.optJSONArray("list") ?: copy ?: JSONArray()
        }
        val remote = try { pcGet("/api/recent").json()?.optJSONArray("list") } catch (_: Throwable) { null }
            ?: return copy ?: JSONArray()
        if (remote.length() == 0) {
            if (copy != null && copy.length() > 0) {
                try { pcPost("/api/recent", JSONObject().put("list", copy)) } catch (_: Throwable) {}
                return copy
            }
            return remote
        }
        return remote
    }

    fun recentSave(list: JSONArray) {
        recentCopyWrite(list)
        try {
            val body = JSONObject().put("list", list)
            if (!usePc()) Panrye.recentSave(body) else pcPost("/api/recent", body)
        } catch (_: Throwable) {}
    }

    /**
     * 판례를 열 때: 맨 앞으로 옮기고 본 횟수·마지막 본 때·복습 횟수(마지막으로 본 뒤 12시간이 지났으면 1 더)를 고쳐요.
     * 개수 한도는 없어요.
     */
    fun recentAdd(no: String, name: String, date: String = "") {
        val cleanNo = Py.WS.replace(no, "")
        if (cleanNo.isEmpty()) return
        synchronized(recentLock) {
            val arr = recentLoad()
            val now = Py.now()
            var prev: JSONObject? = null
            val rest = ArrayList<JSONObject>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                if (Py.WS.replace(o.optString("no"), "") == cleanNo) { if (prev == null) prev = o } else rest.add(o)
            }
            val prevLast = prev?.optLong("lastAt", 0L) ?: 0L
            val item = JSONObject()
                .put("no", cleanNo)
                .put("name", name.ifBlank { prev?.optString("name").orEmpty() })
                .put("views", (if (prev != null) max(1L, prev.optLong("views", 1L).takeIf { it > 0L } ?: 1L) else 0L) + 1L)
                .put("lastAt", now)
                .put("asks", prev?.optLong("asks", 0L) ?: 0L)
                .put("edits", prev?.optLong("edits", 0L) ?: 0L)
                .put("revs", (prev?.optLong("revs", 0L) ?: 0L) + (if (prevLast > 0L && now - prevLast >= 43200L) 1L else 0L))
            if (!AppEdition.isPublic && prev != null && prev.optLong("exams", 0L) > 0L) item.put("exams", prev.optLong("exams", 0L))
            val d = date.trim().ifEmpty { prev?.optString("date").orEmpty() }
            if (d.isNotEmpty()) item.put("date", d)
            val out = JSONArray().put(item)
            for (o in rest) out.put(o)
            recentSave(out)
        }
    }

    /**
     * 질문·수정·기출 수를 더해요. 목록에 이미 있는 판례만 고치고 자리는 옮기지 않아요.
     * isMax면 더하지 않고 큰 값을 남겨요(기출 수).
     */
    fun recentStat(no: String, field: String, delta: Long = 1L, isMax: Boolean = false) {
        val cleanNo = Py.WS.replace(no, "")
        if (cleanNo.isEmpty() || field.isEmpty()) return
        if (AppEdition.isPublic && field == "exams") return
        synchronized(recentLock) {
            val arr = recentLoad()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                if (Py.WS.replace(o.optString("no"), "") != cleanNo) continue
                val prev = o.optLong(field, 0L)
                val next = if (isMax) max(prev, delta) else prev + delta
                if (next == prev) return
                o.put(field, next)
                recentSave(arr)
                return
            }
        }
    }

    /** 예전 호출 모양을 그대로 받아요: "views"는 recentAdd, 다른 칸은 recentStat, examCount는 기출 수(큰 값). */
    fun bumpRecent(no: String, name: String, field: String = "views", examCount: Int? = null, date: String = "") {
        if (field == "views") recentAdd(no, name, date)
        else if (field.isNotEmpty()) recentStat(no, field, 1L, false)
        if (examCount != null) recentStat(no, "exams", examCount.toLong(), true)
    }

    fun localSearch(q: String): JSONObject = try {
        Panrye.localSearch(q)
    } catch (_: Throwable) { JSONObject().put("cases", JSONArray()).put("lqs", JSONArray()) }

    fun paperFiles(): JSONObject = if (AppEdition.isPublic) JSONObject() else try {
        if (!usePc()) PPaper.files() else pcGet("/api/paperfile").json() ?: JSONObject()
    } catch (_: Throwable) { JSONObject() }

    fun paperOne(pid: String, no: String = ""): JSONObject = if (AppEdition.isPublic) JSONObject() else try {
        if (!usePc()) PPaper.one(pid, no) else pcGet("/api/paperfile?one=1&id=${enc(pid)}&no=${enc(no)}").json() ?: JSONObject()
    } catch (_: Throwable) { JSONObject() }

    fun paperRead(name: String): JSONObject = if (AppEdition.isPublic) JSONObject() else try {
        if (!usePc()) PPaper.read(name) else pcGet("/api/paperfile?name=${enc(name)}").json() ?: JSONObject()
    } catch (_: Throwable) { JSONObject() }

    fun paperWrite(name: String, text: String, baseHash: String, force: Boolean = false): JSONObject {
        if (AppEdition.isPublic) return JSONObject().put("ok", false)
        val b = JSONObject().put("name", name).put("text", text).put("base", baseHash).put("force", force)
        return if (!usePc()) PPaper.write(b) else pcPost("/api/paperfile", b).json() ?: JSONObject()
    }

    /**
     * 모델 목록. 'PC 통해서'면 AI 묻기처럼 PC에 닿을 때까지 기다려 PC 것을 받아요(태블릿 목록으로 넘어가지 않아요).
     * 화면 스레드에서 부르면 기다리지 않고 태블릿 목록을 줘요(화면이 멈추지 않게).
     */
    fun models(): JSONObject {
        if (!usePc() || onMain()) return try { Panrye.models() } catch (_: Throwable) { JSONObject() }
        return pcGet("/api/models").json() ?: JSONObject()
    }

    /** 사용량. models()와 같은 길로 받아요. */
    fun usage(): JSONObject {
        if (!usePc() || onMain()) return try { Panrye.usage() } catch (_: Throwable) { JSONObject() }
        return pcGet("/api/usage").json() ?: JSONObject()
    }

    private fun onMain(): Boolean = Looper.myLooper() == Looper.getMainLooper()

    /** 'PC 통해서'면 키 상태·저장·지우기를 PC 판례보기에서 해요(그때는 뒤 스레드에서 불러요). */
    fun keysViaPc(): Boolean = usePc()

    fun keysState(): JSONObject {
        if (!usePc() || onMain()) return Panrye.keysState()
        val r = pcGet("/api/keys")
        val j = r.json()
        if (!r.ok || j == null) throw java.io.IOException(j?.optString("error").orEmpty().ifEmpty { "PC에서 키 상태를 받지 못했어요." })
        return j
    }

    fun keysSet(provider: String, key: String): JSONObject {
        val b = JSONObject().put("provider", provider).put("key", key)
        if (!usePc() || onMain()) return Panrye.keysSet(b)
        val r = pcPost("/api/keys", b, 30_000)
        val j = r.json()
        if (!r.ok || j == null) throw java.io.IOException(j?.optString("error").orEmpty().ifEmpty { "PC에 키를 저장하지 못했어요." })
        return j
    }

    fun fetchCustomModels(provider: String, baseUrl: String, key: String): JSONArray =
        AiCall.fetchCompatModels(provider, baseUrl, key)

    fun fetchProviderModels(provider: String, baseUrl: String = "", key: String = ""): List<Pair<String, String>> {
        val arr = AiCall.fetchProviderModels(provider, baseUrl, key)
        val out = ArrayList<Pair<String, String>>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i)
            if (o != null) {
                val id = o.optString("id").trim()
                val name = o.optString("name", id).trim().ifEmpty { id }
                if (id.isNotEmpty()) out.add(id to name)
            } else {
                val s = arr.optString(i).trim()
                if (s.isNotEmpty()) out.add(s to s)
            }
        }
        return out
    }

    fun myRefList(btnId: String): JSONArray = try {
        MyRef.list(btnId).optJSONArray("files") ?: JSONArray()
    } catch (_: Throwable) { JSONArray() }

    fun myRefDel(btnId: String, fileId: String): JSONArray = try {
        MyRef.del(JSONObject().put("btn", btnId).put("id", fileId)).optJSONArray("files") ?: JSONArray()
    } catch (_: Throwable) { JSONArray() }

    /** 비동기 실행 후 완료 시까지 폴링하는 헬퍼(Job 기반 요청에 사용) */
    fun pollJob(
        jobKey: String,
        isAlive: () -> Boolean,
        onDone: (JSONObject) -> Unit,
        onError: (String) -> Unit
    ) {
        val h = Handler(Looper.getMainLooper())
        Thread({
            var delay = 350L
            while (isAlive()) {
                val st = try { jobState(jobKey) } catch (e: Throwable) {
                    JSONObject().put("state", "error").put("error", Py.msg(e))
                }
                when (st.optString("state")) {
                    "done" -> {
                        val res = st.optJSONObject("r") ?: JSONObject()
                        h.post { if (isAlive()) onDone(res) }
                        return@Thread
                    }
                    "error" -> {
                        val err = LawUi.friendlyError(raw = st.optString("error", "요청을 처리하지 못했습니다."))
                        h.post { if (isAlive()) onError(err) }
                        return@Thread
                    }
                    "none" -> {
                        h.post { if (isAlive()) onError("묻던 것이 멈췄어요. 판례보기를 다시 켠 것 같아요. [다시 묻기]를 눌러 주세요.") }
                        return@Thread
                    }
                    else -> {
                        try { Thread.sleep(delay) } catch (_: InterruptedException) { return@Thread }
                        if (delay < 1000L) delay += 150L
                    }
                }
            }
        }, "law-poll").start()
    }
}

/**
 * Light Palette A 쿨그레이 색상 토큰, Pretendard 타이포그래피, 공용 위젯, 마크다운/법률 링크 렌더러.
 */
/** 조문 링크 글. 누르면 onTap, 길게 누르면 LawUi.attachLawLinkMenu가 법 이름·조문 번호로 메뉴를 띄워요. */
class ArtLinkSpan(val law: String, val jo: String, private val color: Int, private val onTap: () -> Unit) : ClickableSpan() {
    override fun onClick(widget: View) { onTap() }
    override fun updateDrawState(ds: TextPaint) {
        ds.color = color
        ds.isUnderlineText = true
    }
}

object LawUi {
    // Light Palette A 쿨그레이 토큰
    val PAPER = Color.parseColor("#ECEEF1")
    val PANEL = Color.parseColor("#F4F5F7")
    val RAISED = Color.parseColor("#E6E8EC")
    val TILE_BAND = Color.parseColor("#DADDE2")
    val LINE = Color.parseColor("#D3D7DD")
    val STRONG_LINE = Color.parseColor("#C5CAD1")
    val SCROLL_THUMB = Color.parseColor("#C2C7CE")
    val TEXT = Color.parseColor("#333D4B")
    val SUBTLE = Color.parseColor("#6B7684")
    val ACCENT = Color.parseColor("#3182F6")
    val ACCENT_TINT = Color.parseColor("#EAF2FE")
    val ON_ACCENT = Color.parseColor("#FFFFFF")
    val FOUND = Color.parseColor("#1B64DA")
    val SUCCESS = Color.parseColor("#0F9D76")
    val AMBER = Color.parseColor("#B7791F")
    val DANGER = Color.parseColor("#E5484D")
    val DOC_PAPER = Color.parseColor("#FFFFFF")
    val DOC_TEXT = Color.parseColor("#1F2937")

    // 기존 참조 호환 별칭
    val BG_PAGE = DOC_PAPER
    val BG_SUB = PANEL
    val BG_CARD = PANEL
    val BG_CHIP = RAISED
    val BG_CHIP_ON = ACCENT_TINT
    val BG_WARN = Color.parseColor("#FDF6E7")
    val BG_ERR = Color.parseColor("#FDF0F0")
    val BORDER = LINE
    val BORDER_STRONG = STRONG_LINE
    val ACCENT_SOFT = ACCENT_TINT
    val STATUTE_GREEN = SUCCESS
    val TEXT_SUB = SUBTLE
    val TEXT_WARN = AMBER
    val TEXT_ERR = DANGER

    // 당사자 컬러 칩 5색 (.pc0–4)
    val PARTY_BG = intArrayOf(
        Color.parseColor("#E6F1FC"),
        Color.parseColor("#E3F6F0"),
        Color.parseColor("#EEECFA"),
        Color.parseColor("#FCECE7"),
        Color.parseColor("#FCEBF1")
    )
    val PARTY_FG = intArrayOf(
        Color.parseColor("#185FA5"),
        Color.parseColor("#0F6E56"),
        Color.parseColor("#534AB7"),
        Color.parseColor("#993C1D"),
        Color.parseColor("#993556")
    )

    // 참조판례 3색 밑줄
    val SRC_COLORS = intArrayOf(
        Color.parseColor("#3182F6"),
        Color.parseColor("#0F9D76"),
        Color.parseColor("#9B59D0")
    )

    fun dp(ctx: Context, v: Float): Int = (v * ctx.resources.displayMetrics.density).roundToInt()

    fun sp(base: Float): Float = LawSet.uiSp(base)

    fun roundBg(ctx: Context, fill: Int, stroke: Int = 0, radiusDp: Float = 8f, strokeDp: Float = 1f): GradientDrawable =
        GradientDrawable().apply {
            setColor(fill)
            cornerRadius = dp(ctx, radiusDp).toFloat()
            if (stroke != 0) setStroke(dp(ctx, strokeDp).coerceAtLeast(1), stroke)
        }

    fun blendWithWhite(color: Int, whitePct: Int): Int {
        val t = (whitePct.coerceIn(0, 100)) / 100f
        val r = (Color.red(color) * (1f - t) + 255f * t).roundToInt().coerceIn(0, 255)
        val g = (Color.green(color) * (1f - t) + 255f * t).roundToInt().coerceIn(0, 255)
        val b = (Color.blue(color) * (1f - t) + 255f * t).roundToInt().coerceIn(0, 255)
        return Color.rgb(r, g, b)
    }

    fun pillBtn(
        ctx: Context,
        label: String,
        active: Boolean = false,
        primary: Boolean = false,
        padH: Float = 11f,
        padV: Float = 5.5f,
        onClick: (() -> Unit)? = null
    ): TextView = TextView(ctx).apply {
        LawFonts.apply(this, if (active || primary) 600 else 500)
        text = label
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(12.5f))
        gravity = Gravity.CENTER
        setPadding(dp(ctx, padH), dp(ctx, padV), dp(ctx, padH), dp(ctx, padV))
        when {
            primary -> {
                setTextColor(ON_ACCENT)
                background = roundBg(ctx, ACCENT, 0, 8f)
            }
            active -> {
                setTextColor(ACCENT)
                background = roundBg(ctx, ACCENT_TINT, ACCENT, 8f, 1.3f)
            }
            else -> {
                setTextColor(TEXT)
                background = roundBg(ctx, PANEL, LINE, 8f)
            }
        }
        if (onClick != null) setOnClickListener { onClick() }
    }

    fun smallBtn(ctx: Context, label: String, active: Boolean = false, onClick: () -> Unit): TextView =
        pillBtn(ctx, label, active = active, primary = false, padH = 9f, padV = 4f, onClick = onClick).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(11.5f))
        }

    fun cleanSwitch(ctx: Context, checked: Boolean, onToggle: (Boolean) -> Unit): LawToggleSwitch =
        LawToggleSwitch(ctx, checked, onToggle)

    /** 버튼 끝 화살표(▴/▾) 앞 공백을 넓혀 글자와 화살표가 붙어 보이지 않게 합니다. */
    fun spacedArrowLabel(text: String, arrow: String): CharSequence {
        val sb = SpannableStringBuilder(text).append(' ').append(arrow)
        sb.setSpan(ScaleXSpan(1.9f), text.length, text.length + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        return sb
    }

    /** Pretendard 짧은 한글 소제목에서 단어 간 띄어쓰기가 또렷하게 보이도록 공백 폭을 보정합니다. */
    fun spacedKoreanHeading(text: String): CharSequence {
        if (!text.contains(' ')) return text
        val sb = SpannableStringBuilder(text)
        for (i in 0 until sb.length) {
            if (sb[i] == ' ') sb.setSpan(ScaleXSpan(1.45f), i, i + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        return sb
    }

    /** 판례·조문 점선 미리보기 카드(다이얼로그 및 스냅샷 공용, Palette A + Pretendard). */
    fun buildMarkPreviewCard(
        ctx: Context,
        isArt: Boolean,
        headLabel: String,
        metaText: String = "",
        aiSummary: String = "",
        bodyText: String = "불러오는 중입니다…",
        bodyMaxHeightDp: Float = 240f,
        onOpen: () -> Unit = {},
        onCopy: () -> Unit = {},
        onClose: () -> Unit = {}
    ): MarkPreviewCardHolder {
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = roundBg(ctx, PANEL, STRONG_LINE, 12f, 1f)
            setPadding(dp(ctx, 16f), dp(ctx, 14f), dp(ctx, 16f), dp(ctx, 14f))
        }
        val topRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val badgeTv = TextView(ctx).apply {
            LawFonts.apply(this, 600)
            text = if (isArt) "조문" else "판례"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(11f))
            setTextColor(if (isArt) SUCCESS else ACCENT)
            background = roundBg(ctx, if (isArt) Color.parseColor("#E6F5EF") else ACCENT_TINT, 0, 6f)
            setPadding(dp(ctx, 7f), dp(ctx, 2.5f), dp(ctx, 7f), dp(ctx, 2.5f))
        }
        val titleTv = TextView(ctx).apply {
            LawFonts.apply(this, 700)
            text = headLabel
            setTextColor(TEXT)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(15.5f))
        }
        topRow.addView(badgeTv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            rightMargin = dp(ctx, 8f)
        })
        topRow.addView(titleTv, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        card.addView(topRow)

        val subTv = TextView(ctx).apply {
            LawFonts.apply(this, 400)
            text = metaText
            setTextColor(SUBTLE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(12f))
            visibility = if (metaText.isNotEmpty()) View.VISIBLE else View.GONE
            setPadding(0, dp(ctx, 4f), 0, 0)
        }
        card.addView(subTv)

        val aiTv = TextView(ctx).apply {
            LawFonts.apply(this, 500)
            text = if (aiSummary.isNotEmpty()) "AI 1줄 요약: $aiSummary" else ""
            setTextColor(ACCENT)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(12.5f))
            setLineSpacing(dp(ctx, 2f).toFloat(), 1.15f)
            visibility = if (aiSummary.isNotEmpty()) View.VISIBLE else View.GONE
            setPadding(dp(ctx, 10f), dp(ctx, 7f), dp(ctx, 10f), dp(ctx, 7f))
            background = roundBg(ctx, ACCENT_TINT, 0, 8f)
        }
        card.addView(aiTv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(ctx, 8f)
        })

        val bodyTv = TextView(ctx).apply {
            LawFonts.apply(this, 400)
            text = bodyText
            setTextColor(DOC_TEXT)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(13.2f))
            setLineSpacing(dp(ctx, 2.5f).toFloat(), 1.25f)
        }
        val bodyWrap = ScrollView(ctx).apply {
            background = roundBg(ctx, DOC_PAPER, LINE, 8f)
            setPadding(dp(ctx, 11f), dp(ctx, 9f), dp(ctx, 11f), dp(ctx, 9f))
            addView(bodyTv, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        card.addView(bodyWrap, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            if (bodyMaxHeightDp > 0f) dp(ctx, bodyMaxHeightDp) else ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(ctx, 9f) })

        val footRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL or Gravity.END
            setPadding(0, dp(ctx, 10f), 0, 0)
        }
        val closeBtn = smallBtn(ctx, "닫기") { onClose() }
        val copyBtn = smallBtn(ctx, "복사") { onCopy() }
        val openBtn = pillBtn(ctx, "새 탭에서 열기", primary = true, padH = 11f, padV = 5f) { onOpen() }
        footRow.addView(closeBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = dp(ctx, 6f) })
        footRow.addView(copyBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = dp(ctx, 6f) })
        footRow.addView(openBtn)
        card.addView(footRow)

        return MarkPreviewCardHolder(card, badgeTv, titleTv, subTv, aiTv, bodyTv, openBtn, copyBtn, closeBtn)
    }

    fun flatBtn(ctx: Context, label: String, active: Boolean = false, padH: Float = 8f, padV: Float = 4.5f, onClick: () -> Unit): TextView =
        TextView(ctx).apply {
            LawFonts.apply(this, if (active) 600 else 500)
            text = label
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(12.5f))
            gravity = Gravity.CENTER
            setPadding(dp(ctx, padH), dp(ctx, padV), dp(ctx, padH), dp(ctx, padV))
            if (active) {
                setTextColor(ON_ACCENT)
                background = roundBg(ctx, ACCENT, 0, 6f)
            } else {
                setTextColor(TEXT)
                background = roundBg(ctx, Color.TRANSPARENT, 0, 6f)
            }
            setOnClickListener { onClick() }
        }

    /**
     * 설정창 타일 선택 카드 (10dp 둥글기, 제목 SemiBold 13.5sp + 설명 Regular 12sp Subtle).
     * 선택 시 ACCENT_TINT 바탕과 1.5dp ACCENT 테두리를 표시합니다.
     */
    fun tileChoiceCard(
        ctx: Context,
        title: CharSequence,
        detail: CharSequence = "",
        selected: Boolean = false,
        onClick: () -> Unit
    ): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        background = if (selected) roundBg(ctx, ACCENT_TINT, ACCENT, 10f, 1.5f) else roundBg(ctx, PAPER, LINE, 10f, 1f)
        setPadding(dp(ctx, 13f), dp(ctx, 10f), dp(ctx, 13f), dp(ctx, 10f))
        addView(TextView(ctx).apply {
            LawFonts.apply(this, 600)
            text = title
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(13.5f))
            setTextColor(if (selected) ACCENT else TEXT)
        })
        if (detail.isNotEmpty()) {
            addView(TextView(ctx).apply {
                LawFonts.apply(this, 400)
                text = detail
                setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(12f))
                setTextColor(SUBTLE)
                setPadding(0, dp(ctx, 3f), 0, 0)
            })
        }
        setOnClickListener { onClick() }
    }

    fun divider(ctx: Context): View = View(ctx).apply {
        setBackgroundColor(LINE)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1)
    }

    fun banner(ctx: Context, msg: String, isError: Boolean = false): TextView = TextView(ctx).apply {
        LawFonts.apply(this, 400)
        text = if (isError) friendlyError(raw = msg) else msg
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(12.5f))
        setTextColor(if (isError) DANGER else AMBER)
        background = roundBg(ctx, if (isError) BG_ERR else BG_WARN, if (isError) Color.parseColor("#F1C4C6") else Color.parseColor("#E6D2A8"), 8f)
        setPadding(dp(ctx, 11f), dp(ctx, 8f), dp(ctx, 11f), dp(ctx, 8f))
    }

    fun inputBox(ctx: Context, hintText: String = "", singleLine: Boolean = true): EditText = EditText(ctx).apply {
        LawFonts.apply(this, 400)
        hint = hintText
        setHintTextColor(SUBTLE)
        setTextColor(TEXT)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(13f))
        background = roundBg(ctx, DOC_PAPER, STRONG_LINE, 8f)
        setPadding(dp(ctx, 10f), dp(ctx, 7f), dp(ctx, 10f), dp(ctx, 7f))
        isSingleLine = singleLine
    }

    /**
     * 숫자 조절 행: [−] [숫자 칸 min 54dp] [단위] [+] [원래대로 토글].
     * 타이핑 중 매 글자 저장하지 않고 버튼 클릭·엔터·포커스 해제 시에만 보정 및 저장합니다.
     */
    fun numStepper(
        ctx: Context,
        value: Double,
        minVal: Double,
        maxVal: Double,
        step: Double,
        decimals: Int = 0,
        oddOnly: Boolean = false,
        suffix: String = "",
        defaultVal: Double? = null,
        onModifiedChanged: ((Boolean) -> Unit)? = null,
        onChange: (Double) -> Unit
    ): LinearLayout {
        var cur = value.coerceIn(minVal, maxVal)
        val eps = if (decimals <= 0) 0.49 else Math.pow(10.0, -(decimals + 1).toDouble())
        fun fmt(v: Double): String = if (decimals <= 0) Math.round(v).toString() else String.format(Locale.US, "%.${decimals}f", v)
        fun norm(v: Double): Double {
            var r = v.coerceIn(minVal, maxVal)
            if (oddOnly) {
                var iv = Math.round(r).toInt().coerceIn(minVal.toInt(), maxVal.toInt())
                if (iv % 2 == 0) iv = if (iv < maxVal.toInt()) iv + 1 else iv - 1
                r = iv.toDouble()
            }
            return r
        }
        fun isDiff(v: Double): Boolean = defaultVal != null && abs(v - defaultVal) > eps

        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val edit = EditText(ctx).apply {
            LawFonts.apply(this, 500)
            setText(fmt(cur))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(13f))
            setTextColor(TEXT)
            gravity = Gravity.CENTER
            inputType = if (decimals > 0) (InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL) else InputType.TYPE_CLASS_NUMBER
            imeOptions = EditorInfo.IME_ACTION_DONE
            background = roundBg(ctx, PAPER, STRONG_LINE, 8f)
            setPadding(dp(ctx, 6f), dp(ctx, 4f), dp(ctx, 6f), dp(ctx, 4f))
            minWidth = dp(ctx, 54f)
            setSingleLine(true)
        }
        var resetBtn: TextView? = null
        var beforeReset: Double? = null

        fun syncResetBtn() {
            val diff = isDiff(cur)
            onModifiedChanged?.invoke(diff)
            resetBtn?.let { btn ->
                when {
                    diff -> {
                        btn.visibility = View.VISIBLE
                        btn.text = "원래대로"
                    }
                    beforeReset != null && isDiff(beforeReset!!) -> {
                        btn.visibility = View.VISIBLE
                        btn.text = "되돌리기"
                    }
                    else -> {
                        btn.visibility = View.GONE
                    }
                }
            }
        }

        fun commitVal(nv: Double) {
            val c = norm(nv)
            cur = c
            edit.setText(fmt(c))
            edit.setSelection(edit.text.length)
            if (isDiff(c)) beforeReset = null
            syncResetBtn()
            onChange(c)
        }

        val minus = smallBtn(ctx, "−") { commitVal(cur - step) }.apply {
            minWidth = dp(ctx, 30f)
        }
        val plus = smallBtn(ctx, "+") { commitVal(cur + step) }.apply {
            minWidth = dp(ctx, 30f)
        }

        fun commitFromEdit() {
            val parsed = edit.text.toString().trim().toDoubleOrNull()
            if (parsed != null) commitVal(parsed) else edit.setText(fmt(cur))
        }

        edit.setOnEditorActionListener { _, actionId, ev ->
            if (actionId == EditorInfo.IME_ACTION_DONE || actionId == EditorInfo.IME_ACTION_GO ||
                (ev != null && ev.keyCode == KeyEvent.KEYCODE_ENTER && ev.action == KeyEvent.ACTION_DOWN)) {
                commitFromEdit()
                true
            } else false
        }
        edit.setOnFocusChangeListener { _, hasFocus ->
            if (!hasFocus) commitFromEdit()
        }

        row.addView(minus)
        row.addView(edit, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            leftMargin = dp(ctx, 4f); rightMargin = dp(ctx, 4f)
        })
        if (suffix.isNotEmpty()) {
            row.addView(TextView(ctx).apply {
                LawFonts.apply(this, 400)
                text = suffix
                setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(12f))
                setTextColor(SUBTLE)
                setPadding(0, 0, dp(ctx, 4f), 0)
            })
        }
        row.addView(plus)
        if (defaultVal != null) {
            val rb = smallBtn(ctx, "원래대로") {
                if (isDiff(cur)) {
                    beforeReset = cur
                    commitVal(defaultVal)
                } else if (beforeReset != null) {
                    val prev = beforeReset!!
                    beforeReset = null
                    commitVal(prev)
                }
            }
            resetBtn = rb
            row.addView(rb, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                leftMargin = dp(ctx, 5f)
            })
            syncResetBtn()
        }
        return row
    }

    /**
     * 기본값과 다를 때 제목 옆에 Amber(#B7791F) 점을 표시하는 숫자 설정 행.
     */
    fun numSettingRow(
        ctx: Context,
        title: CharSequence,
        desc: CharSequence = "",
        value: Double,
        defaultVal: Double,
        minVal: Double,
        maxVal: Double,
        step: Double,
        decimals: Int = 0,
        oddOnly: Boolean = false,
        suffix: String = "",
        onChange: (Double) -> Unit
    ): LinearLayout {
        val wrap = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(ctx, 5f), 0, dp(ctx, 5f))
        }
        val top = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val dot = View(ctx).apply {
            background = roundBg(ctx, AMBER, 0, 4f)
            visibility = if (abs(value - defaultVal) > (if (decimals <= 0) 0.49 else 0.0001)) View.VISIBLE else View.GONE
        }
        val dotSz = dp(ctx, 7f)
        titleRow.addView(TextView(ctx).apply {
            LawFonts.apply(this, 500)
            text = title
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(13f))
            setTextColor(TEXT)
        })
        titleRow.addView(dot, LinearLayout.LayoutParams(dotSz, dotSz).apply { leftMargin = dp(ctx, 6f) })

        val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        col.addView(titleRow)
        if (desc.isNotEmpty()) {
            col.addView(TextView(ctx).apply {
                LawFonts.apply(this, 400)
                text = desc
                setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(11.5f))
                setTextColor(SUBTLE)
                setPadding(0, dp(ctx, 2f), 0, 0)
            })
        }
        val stepper = numStepper(
            ctx = ctx,
            value = value,
            minVal = minVal,
            maxVal = maxVal,
            step = step,
            decimals = decimals,
            oddOnly = oddOnly,
            suffix = suffix,
            defaultVal = defaultVal,
            onModifiedChanged = { mod -> dot.visibility = if (mod) View.VISIBLE else View.GONE },
            onChange = onChange
        )
        top.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(ctx, 8f) })
        top.addView(stepper)
        wrap.addView(top)
        return wrap
    }

    /** 검색어 일치 구간을 FOUND(#1B64DA) 파란 굵은 글씨로 강조한 Spannable 반환 */
    fun highlightFound(text: String, query: String): CharSequence {
        val q = query.trim()
        if (q.isEmpty()) return text
        val tokens = q.lowercase(Locale.ROOT).split(Py.WS_RUN).filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return text
        val sb = SpannableStringBuilder(text)
        val low = text.lowercase(Locale.ROOT)
        for (tk in tokens) {
            var idx = 0
            while (idx < low.length) {
                val p = low.indexOf(tk, idx)
                if (p < 0) break
                val en = (p + tk.length).coerceAtMost(sb.length)
                sb.setSpan(ForegroundColorSpan(FOUND), p, en, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                sb.setSpan(StyleSpan(Typeface.BOLD), p, en, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                idx = en
            }
        }
        return sb
    }

    /**
     * 선택 가능한 TextView에서 ClickableSpan 클릭과 텍스트 선택이 충돌하지 않도록
     * 짧은 탭일 때만 링크를 실행하는 안전 터치 리스너를 연결합니다.
     */
    fun attachSafeLinkTap(tv: TextView) = safeLinkTouch(tv, onDown = null)

    /**
     * 글 칸 안 (x, y) 자리 글자에 걸린 누르는 자리(ClickableSpan). 여럿이면 가장 짧은 구간.
     * 손가락 아래 글자로만 찾아요: 줄 끝 뒤 빈자리, 단추 사이 빈칸 너머의 이웃 단추는 잡지 않아요.
     */
    internal fun linkAt(tv: TextView, x: Float, y: Float): ClickableSpan? {
        val sp = tv.text as? Spanned ?: return null
        val lay = tv.layout ?: return null
        val lx = x - tv.totalPaddingLeft + tv.scrollX
        val ly = (y - tv.totalPaddingTop + tv.scrollY).toInt()
        if (ly < 0 || ly > lay.height) return null
        val line = lay.getLineForVertical(ly)
        if (lx < lay.getLineLeft(line) || lx > lay.getLineRight(line)) return null
        val ls = lay.getLineStart(line)
        val le = lay.getLineEnd(line)
        if (le <= ls) return null
        var ch = lay.getOffsetForHorizontal(line, lx)
        if (ch > ls && lay.getPrimaryHorizontal(ch) > lx) ch--
        ch = ch.coerceIn(ls, le - 1)
        return sp.getSpans(ch, ch + 1, ClickableSpan::class.java)
            .filter { sp.getSpanStart(it) <= ch && ch < sp.getSpanEnd(it) }
            .minByOrNull { sp.getSpanEnd(it) - sp.getSpanStart(it) }
    }

    /** skipUp이 참이면 손을 뗄 때 링크를 누르지 않아요(길게 눌러 메뉴를 띄운 뒤). */
    private fun safeLinkTouch(tv: TextView, skipUp: (() -> Boolean)? = null, onDown: ((TextView, MotionEvent) -> Boolean)?) {
        val slop = ViewConfiguration.get(tv.context).scaledTouchSlop
        var downX = 0f
        var downY = 0f
        var moved = false
        tv.setOnTouchListener { v, ev ->
            val widget = v as TextView
            if (ev.actionMasked == MotionEvent.ACTION_DOWN && onDown != null && onDown(widget, ev)) {
                moved = true
                return@setOnTouchListener true
            }
            // 글 칸에 글을 그냥 넣으면(고르기·움직임 처리 없음) TextView가 Spannable이 아닌 Spanned로 들고 있어요.
            // 누를 자리는 Spanned로도 찾을 수 있으니 그 경우도 받아요.
            if (widget.text !is Spanned) return@setOnTouchListener false
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = ev.x
                    downY = ev.y
                    moved = false
                    // 눌리지 않는 글 칸(누르기·길게 누르기 처리 없음)은 누르기 시작을 받아 두어야 손을 뗄 때도 받아요(누를 자리 위에서만).
                    !widget.isClickable && !widget.isLongClickable && !widget.isContextClickable && linkAt(widget, ev.x, ev.y) != null
                }
                MotionEvent.ACTION_MOVE -> {
                    if (abs(ev.x - downX) > slop || abs(ev.y - downY) > slop) moved = true
                    false
                }
                MotionEvent.ACTION_UP -> {
                    if (moved || widget.hasSelection() || skipUp?.invoke() == true) return@setOnTouchListener false
                    val link = linkAt(widget, ev.x, ev.y) ?: return@setOnTouchListener false
                    // 글 칸이 손가락 떼기를 받지 못하니, 눌린 모양과 길게 누르기 기다림을 여기서 풀어요.
                    widget.cancelLongPress()
                    widget.isPressed = false
                    link.onClick(widget)
                    true
                }
                else -> false
            }
        }
    }

    /**
     * 조문 글을 길게 누르거나 마우스 오른쪽으로 누르면 [이 조문 새 탭에서 보기] [복사] 메뉴를 띄워요.
     * 짧게 누르기는 attachSafeLinkTap과 같아요(이 함수가 그 동작도 함께 붙여요).
     * 새 탭은 dateHint(판결 선고일, 탭 안에서는 빈 글) 기준으로 열고, 열 수 없는 조문이면 onFail을 불러요.
     * 조문은 ArtLinkSpan이 있으면 그것으로, 없으면 누른 자리의 글에서 '법 이름 제N조'를 찾아요.
     * fixed(법 이름, 6자리 조문 번호, 복사할 글)를 주면 누른 자리와 상관없이 그 조문으로 해요(딱지 하나짜리 글).
     */
    fun attachLawLinkMenu(tv: TextView, nav: LawNav, dateHint: String, onFail: (law: String, jo: String) -> Unit = { _, _ -> },
                          fixed: Triple<String, String, String>? = null) {
        var lastX = 0f
        var lastY = 0f
        var menuShown = false
        safeLinkTouch(tv, skipUp = { menuShown }) { widget, ev ->
            lastX = ev.x
            lastY = ev.y
            menuShown = false
            if (ev.isButtonPressed(MotionEvent.BUTTON_SECONDARY)) {
                val hit = fixed ?: artRefAt(widget, ev.x, ev.y) ?: return@safeLinkTouch false
                showArtMenu(widget, ev.x, ev.y, hit, nav, dateHint, onFail)
                true
            } else false
        }
        tv.setOnLongClickListener { v ->
            val widget = v as TextView
            if (widget.hasSelection()) return@setOnLongClickListener false
            val hit = fixed ?: artRefAt(widget, lastX, lastY) ?: return@setOnLongClickListener false
            showArtMenu(widget, lastX, lastY, hit, nav, dateHint, onFail)
            menuShown = true
            true
        }
    }

    /** 누른 자리(뷰 안 x, y)의 조문: (법 이름, 6자리 조문 번호, 보이는 글) */
    internal fun artRefAt(tv: TextView, x: Float, y: Float): Triple<String, String, String>? {
        val layout = tv.layout ?: return null
        val cs = tv.text ?: return null
        val lx = x - tv.totalPaddingLeft + tv.scrollX
        val ly = (y - tv.totalPaddingTop + tv.scrollY).toInt()
        if (ly < 0 || ly > layout.height) return null
        val line = layout.getLineForVertical(ly)
        if (lx < layout.getLineLeft(line) || lx > layout.getLineRight(line)) return null
        val off = layout.getOffsetForHorizontal(line, lx)
        if (cs is Spanned) {
            for (sp in cs.getSpans(off, off, ArtLinkSpan::class.java)) {
                val st = cs.getSpanStart(sp)
                val en = cs.getSpanEnd(sp)
                if (off < st || off > en) continue
                return Triple(sp.law, sp.jo, cs.subSequence(st, en).toString())
            }
        }
        val full = cs.toString()
        for (h in ArtNo.find(full)) {
            if (h.law.isEmpty()) continue
            val st = h.nameStart.coerceIn(0, full.length)
            val en = h.end.coerceIn(st, full.length)
            if (off in st until en) return Triple(h.law, h.jo, full.substring(st, en))
        }
        return null
    }

    private fun showArtMenu(anchor: TextView, x: Float, y: Float, hit: Triple<String, String, String>, nav: LawNav,
                            dateHint: String, onFail: (String, String) -> Unit) {
        val ctx = anchor.context
        val dp = ctx.resources.displayMetrics.density
        val line = Color.rgb(0xD3, 0xD7, 0xDD)
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            val p = (6 * dp).toInt()
            setPadding(p, p, p, p)
            minimumWidth = (200 * dp).toInt()
            background = GradientDrawable().apply {
                setColor(Color.WHITE); cornerRadius = 10 * dp; setStroke(max(1, dp.toInt()), line)
            }
        }
        val pw = android.widget.PopupWindow(box, ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, true)
        /** 메뉴 단추 바탕: 평소 없음, 마우스를 올리면 옅은 회색에 테두리, 누르는 동안 한 단계 진한 회색 */
        fun itemBg(): android.graphics.drawable.Drawable {
            fun bg(fill: Int, stroke: Int) = GradientDrawable().apply {
                setColor(fill); cornerRadius = 6 * dp; setStroke(max(1, dp.toInt()), stroke)
            }
            return android.graphics.drawable.StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_pressed), bg(Color.rgb(0xE6, 0xE8, 0xEC), line))
                addState(intArrayOf(android.R.attr.state_hovered), bg(Color.rgb(0xF4, 0xF5, 0xF7), line))
                addState(intArrayOf(), bg(Color.TRANSPARENT, Color.TRANSPARENT))
            }
        }
        fun item(label: String, act: () -> Unit) {
            box.addView(TextView(ctx).apply {
                LawFonts.apply(this, 400)
                text = label
                setTextColor(Color.rgb(51, 61, 75))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                setPadding((9 * dp).toInt(), (5 * dp).toInt(), (9 * dp).toInt(), (5 * dp).toInt())
                background = itemBg()
                isClickable = true
                setOnClickListener { pw.dismiss(); act() }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        val (law, jo, label) = hit
        item("이 조문 새 탭에서 보기") {
            if (law.isBlank() || !Regex("[0-9]{6}").matches(jo)) onFail(law, jo)
            else nav.openArt(law, jo, ArtNo.label(law, jo), dateHint, true)
        }
        item("복사") { copyWithNotice(ctx, label, nav) }
        pw.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
        pw.isOutsideTouchable = true
        pw.elevation = 8 * dp
        box.measure(View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        val loc = IntArray(2)
        anchor.getLocationInWindow(loc)
        val root = anchor.rootView
        val rw = root.width.takeIf { it > 0 } ?: ctx.resources.displayMetrics.widthPixels
        val rh = root.height.takeIf { it > 0 } ?: ctx.resources.displayMetrics.heightPixels
        // 누른 자리에 메뉴 왼쪽 위를 두고, 화면 끝에서 8dp 안으로 당겨요
        val m = (8 * dp).toInt()
        val px = (loc[0] + x.toInt()).coerceIn(m, max(m, rw - box.measuredWidth - m))
        val py = (loc[1] + y.toInt()).coerceIn(m, max(m, rh - box.measuredHeight - m))
        try { pw.showAtLocation(anchor, Gravity.NO_GRAVITY, px, py) } catch (_: Throwable) {}
    }

    /** 글을 복사하고 아래 알림으로 알려요. */
    fun copyWithNotice(ctx: Context, text: String, nav: LawNav) {
        if (text.isEmpty()) return
        try {
            val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
            cm.setPrimaryClip(android.content.ClipData.newPlainText("조문", text))
            nav.toast("복사했어요.", 2500L)
        } catch (_: Throwable) {
            nav.toast("복사하지 못했어요. 글을 끌어 골라 복사해 주세요.", 5000L)
        }
    }

    /**
     * 텍스트 안의 판례번호(파란 링크)·법조문(초록 링크)·굵게(**...**)를 클릭 가능한 Spannable로 변환합니다.
     */
    fun linkifyLegal(rawText: String, nav: LawNav?, dateHint: String = ""): SpannableStringBuilder {
        val text = LawSet.formatPartyText(rawText)
        val sb = SpannableStringBuilder()
        val boldRanges = ArrayList<IntRange>()
        var i = 0
        while (i < text.length) {
            if (i + 1 < text.length && text[i] == '*' && text[i + 1] == '*') {
                val end = text.indexOf("**", i + 2)
                if (end > i + 2) {
                    val st = sb.length
                    sb.append(text.substring(i + 2, end))
                    boldRanges.add(st until sb.length)
                    i = end + 2
                    continue
                }
            }
            sb.append(text[i])
            i++
        }
        for (r in boldRanges) {
            if (r.first < r.last + 1 && r.last + 1 <= sb.length) {
                sb.setSpan(StyleSpan(Typeface.BOLD), r.first, r.last + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
        if (nav == null) return sb
        val full = sb.toString()
        val used = BooleanArray(full.length)

        for (h in CaseNo.find(full)) {
            if (h.start < 0 || h.end > full.length || h.start >= h.end) continue
            var overlap = false
            for (k in h.start until h.end) if (used[k]) { overlap = true; break }
            if (overlap) continue
            for (k in h.start until h.end) used[k] = true
            val no = h.no
            sb.setSpan(object : ClickableSpan() {
                override fun onClick(widget: View) { nav.onLinkTap(no, "", "", no, dateHint) }
                override fun updateDrawState(ds: TextPaint) {
                    ds.color = ACCENT
                    ds.isUnderlineText = true
                }
            }, h.start, h.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }

        for (h in ArtNo.find(full)) {
            if (h.law.isEmpty()) continue
            val st = h.nameStart.coerceIn(0, full.length)
            val en = h.end.coerceIn(st, full.length)
            if (en <= st) continue
            var overlap = false
            for (k in st until en) if (used[k]) { overlap = true; break }
            if (overlap) continue
            for (k in st until en) used[k] = true
            val law = h.law
            val jo = h.jo
            val lab = ArtNo.label(law, jo)
            sb.setSpan(ArtLinkSpan(law, jo, SUCCESS) { nav.onLinkTap("", law, jo, lab, dateHint) }, st, en, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        return sb
    }

    /**
     * 마크다운 본문을 네이티브 LinearLayout(제목·소제목·문단·클릭 가능한 판례/조문 링크)으로 렌더링합니다.
     * 기본값 clear=false로 비파괴 추가하여 기존 자식 뷰(사실·적용·헤더 등)를 지우지 않습니다.
     */
    fun populateMarkdown(
        container: LinearLayout,
        md: String,
        nav: LawNav?,
        dateHint: String = "",
        bodySp: Float = 13.5f,
        clear: Boolean = false
    ) {
        val ctx = container.context
        if (clear) container.removeAllViews()
        val lines = md.replace("\r\n", "\n").split("\n")
        val paraBuf = StringBuilder()

        fun flushPara() {
            val txt = paraBuf.toString().trim()
            paraBuf.setLength(0)
            if (txt.isEmpty()) return
            container.addView(TextView(ctx).apply {
                LawFonts.apply(this, 400)
                text = linkifyLegal(txt, nav, dateHint)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(bodySp))
                setTextColor(TEXT)
                setLineSpacing(dp(ctx, 3f).toFloat(), 1.18f)
                setTextIsSelectable(true)
                if (nav != null) attachSafeLinkTap(this)
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = dp(ctx, 6f)
                }
            })
        }

        for (raw in lines) {
            val ln = raw.trimEnd()
            val tr = ln.trim()
            when {
                tr.isEmpty() -> flushPara()
                tr.startsWith("### ") -> {
                    flushPara()
                    container.addView(TextView(ctx).apply {
                        LawFonts.apply(this, 600)
                        text = LawSet.formatPartyText(tr.removePrefix("### ").trim())
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(bodySp + 0.5f))
                        setTextColor(TEXT)
                        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                            topMargin = dp(ctx, 6f); bottomMargin = dp(ctx, 3f)
                        }
                    })
                }
                tr.startsWith("## ") || tr.startsWith("# ") -> {
                    flushPara()
                    val clean = tr.replace(Regex("^#{1,2}\\s+"), "")
                    container.addView(TextView(ctx).apply {
                        LawFonts.apply(this, 700)
                        text = LawSet.formatPartyText(clean)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(bodySp + 1.5f))
                        setTextColor(ACCENT)
                        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                            topMargin = dp(ctx, 9f); bottomMargin = dp(ctx, 4f)
                        }
                    })
                }
                else -> {
                    if (paraBuf.isNotEmpty()) paraBuf.append('\n')
                    paraBuf.append(ln)
                }
            }
        }
        flushPara()
    }

    /** 법제처 YYYYMMDD 문자열을 읽기 쉬운 한국어 날짜로 변환합니다. */
    fun formatYmd(d0: String): String {
        val d = Regex("\\D").replace(d0, "")
        return if (d.length == 8) "${d.substring(0, 4)}. ${d.substring(4, 6).toInt()}. ${d.substring(6, 8).toInt()}." else d0
    }

    /** 오류 글: 받은 글 그대로(없으면 예외 글, 그것도 없으면 예외 이름). */
    fun friendlyError(e: Throwable? = null, raw: String = ""): String {
        val r = raw.trim()
        if (r.isNotEmpty()) return r
        val m = e?.message?.trim().orEmpty()
        if (m.isNotEmpty()) return m
        return e?.javaClass?.simpleName ?: ""
    }

    /** HTTP 상태 코드를 쉬운 한국어 문장으로 변환합니다. */
    fun friendlyHttpError(who: String, code: Int): String = when {
        code == 401 -> "${who} 인증에 실패했습니다. API 키나 로그인 상태를 확인해 주세요."
        code == 402 -> "${who} 계정 잔액이 부족합니다. 충전한 뒤 다시 시도해 주세요."
        code == 403 -> "${who} 접근 권한이 없습니다. 계정 또는 키 권한을 확인해 주세요."
        code == 404 -> "${who} 주소나 선택한 모델을 찾지 못했습니다. 설정을 확인해 주세요."
        code == 408 -> "${who} 응답 시간이 초과되었습니다. 잠시 뒤 다시 시도해 주세요."
        code == 429 -> "${who} 요청 한도를 넘었습니다. 잠시 뒤 다시 시도해 주세요."
        code >= 500 -> "${who} 서버가 잠시 혼잡하거나 응답하지 않습니다. 잠시 뒤 다시 시도해 주세요."
        else -> "${who} 요청을 처리하지 못했습니다. 설정을 확인한 뒤 다시 시도해 주세요."
    }

    /** 응답 중단 사유 코드를 쉬운 한국어 안내로 바꿉니다. */
    fun friendlyFinishReason(raw: String): String = when (raw.lowercase(Locale.ROOT)) {
        "max_tokens", "max_output_tokens", "length" -> "답변 길이 제한 도달"
        "safety", "content_filter", "recitation", "blocklist", "prohibited_content" -> "안전 정책 제한"
        "stop", "end_turn" -> ""
        else -> "응답 중단"
    }

    /** AI 자동 재시도 또는 공급자 전환 안내(switchNote)가 응답에 있으면 정보 알림으로 표시합니다. */
    fun notifySwitchNote(nav: LawNav, res: JSONObject?) {
        val note = res?.optString("switchNote", "")?.trim().orEmpty()
        if (note.isNotEmpty()) nav.toast(note, 6000L)
    }
}
