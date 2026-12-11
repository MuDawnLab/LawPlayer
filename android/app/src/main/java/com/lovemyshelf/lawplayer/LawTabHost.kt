package com.lovemyshelf.lawplayer

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.Editable
import android.text.InputType
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.TextWatcher
import android.text.style.BackgroundColorSpan
import android.text.style.UnderlineSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar
import java.util.IdentityHashMap
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/**
 * 위 칸에 쓴 글을 사건번호와 나머지 질문으로 나눠요.
 * 사건 부호는 대법원 재판예규 '사건별 부호문자의 부여에 관한 예규' 별표, 헌법재판소 부호, 허·후·다카이고,
 * 재심은 부호 앞에 '재'가 붙어요. 번호 바로 뒤에 조·항·년 같은 말이 오면 사건번호가 아니에요.
 */
object TopQuery {
    private val CASE_CODES: Set<String> = ("고합 고단 고정 고약 고약전 노 도 로 모 오 보 코 조 토 초적 초보 초재 초사 초기 감고 감노 감도 감로 감모 감오 감토 감초 " +
        "전고 전노 전도 전오 전초 전로 전모 보고 보노 보도 보오 보초 보로 보모 치고 치노 치도 치오 치초 초치 치로 치모 동고 동노 동도 동오 동초 " +
        "가합 가단 가소 나 다 라 마 그 바 머 자 차 차전 러 카합 카단 카공 카담 카명 카불 카조 카구 카확 카열 카임 카정 카경 카소 카기 " +
        "타경 타채 타배 타인 타기 비합 비단 드합 드단 르 므 브 스 으 너 츠 즈합 즈단 즈기 느합 느단 후개 후감 후기 호명 호기 호협 " +
        "구합 구단 누 두 루 무 부 사 아 수 우 수흐 주 추 쿠 헌가 헌나 헌다 헌라 헌마 헌바 헌사 헌아 허 후 다카").split(" ").toSet()
    private val Q_NO = Regex("(?<![\\d.])((?:19|20)\\d{2}|\\d{2})\\s?([가-힣]{1,3})\\s?([1-9]\\d{0,6})(?!\\d)")
    /** 번호 곁에 붙는 말(법원·선고일·전원합의체·병합·판결)과 문장부호는 질문이 아니에요. */
    private val Q_NOISE = Regex("대법원|대판|헌법재판소|헌재|전원\\s*합의체|전합|선고|판결|결정|병합|사건|판례|" +
        "(?:19|20)?\\d{2}\\s*[.,]\\s*\\d{1,2}\\s*[.,]\\s*\\d{1,2}\\s*\\.?|[()\\[\\]{}「」『』【】<>,.·:;'\"“”‘’~\\-–—/]")
    private const val AFTER_BAD = "조항호년월일회번개명원쪽세분점면권장편절관층줄"
    private val WS = Regex("\\s+")

    data class Parsed(val no: String, val rest: String)

    private fun codeOk(c: String) = c in CASE_CODES || (c.length >= 2 && c[0] == '재' && c.substring(1) in CASE_CODES)

    fun parse(raw: String, year: Int = Calendar.getInstance().get(Calendar.YEAR)): Parsed {
        val sb = StringBuilder(raw.length)
        for (ch in raw) sb.append(
            when {
                ch in '！'..'～' -> (ch.code - 0xFEE0).toChar()
                ch == '　' -> ' '
                else -> ch
            }
        )
        val s = WS.replace(sb, " ").trim()
        var no = ""
        var rest = s
        for (m in Q_NO.findAll(s)) {
            val after = s.getOrNull(m.range.last + 1)
            if (!codeOk(m.groupValues[2]) || (after != null && AFTER_BAD.indexOf(after) >= 0)) continue
            if (m.groupValues[1].length == 4 && (m.groupValues[1].toIntOrNull() ?: 0) > year + 1) continue
            if (no.isEmpty()) no = m.groupValues[1] + m.groupValues[2] + m.groupValues[3]
            rest = rest.replaceFirst(m.value, " ")
        }
        return Parsed(no, if (no.isNotEmpty()) WS.replace(Q_NOISE.replace(rest, " "), " ").trim() else s)
    }
}

/** 위 줄의 작은 선 그림 단추(목록·뒤로·앞으로·돋보기). */
private class TopGlyph(ctx: Context, private val kind: String) : View(ctx) {
    private val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    var tint: Int = LawUi.TEXT
        set(v) { field = v; invalidate() }

    override fun onDraw(c: Canvas) {
        val box = min(width, height).toFloat()
        val s = (if (kind == "search") box else box * 0.62f) / 24f
        val ox = (width - 24f * s) / 2f
        val oy = (height - 24f * s) / 2f
        pen.color = tint
        pen.strokeWidth = (if (kind == "search") 1.8f else 2f) * s
        fun x(v: Float) = ox + v * s
        fun y(v: Float) = oy + v * s
        when (kind) {
            "list" -> { c.drawLine(x(4f), y(6f), x(20f), y(6f), pen); c.drawLine(x(4f), y(12f), x(20f), y(12f), pen); c.drawLine(x(4f), y(18f), x(20f), y(18f), pen) }
            "back" -> { c.drawLine(x(15f), y(5f), x(8f), y(12f), pen); c.drawLine(x(8f), y(12f), x(15f), y(19f), pen) }
            "fwd" -> { c.drawLine(x(9f), y(5f), x(16f), y(12f), pen); c.drawLine(x(16f), y(12f), x(9f), y(19f), pen) }
            else -> { c.drawCircle(x(11f), y(11f), 6f * s, pen); c.drawLine(x(20f), y(20f), x(15.5f), y(15.5f), pen) }
        }
    }
}

/**
 * 형광펜 도구 줄 단추 그림(30×25 단추 가운데).
 * chip: 17×14 둥근 네모 색, ul: 3 두께 빨간 밑줄, m: 굵은 글자와 밑줄(판례 키워드는 칠하지 않고 굵게+밑줄로 보여요),
 * undo·redo·er·rect·lasso: 24 칸 기준 선 그림을 17 크기로 줄여 그려요(rect·lasso 테두리는 점선).
 */
private class HlGlyph(ctx: Context, private val kind: String, private val color: Int) : View(ctx) {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val path = Path()
    private val rf = RectF()

    override fun onDraw(c: Canvas) {
        val d = resources.displayMetrics.density
        val cx = width / 2f
        val cy = height / 2f
        when (kind) {
            "chip" -> {
                fill.color = color
                rf.set(cx - 8.5f * d, cy - 7f * d, cx + 8.5f * d, cy + 7f * d)
                c.drawRoundRect(rf, 3f * d, 3f * d, fill)
            }
            "ul" -> {
                fill.color = color
                c.drawRect(cx - 8.5f * d, cy - 1.5f * d, cx + 8.5f * d, cy + 1.5f * d, fill)
            }
            "m" -> {
                txt.typeface = LawFonts.of(700)
                txt.textSize = 12.5f * d
                txt.color = LawUi.TEXT
                c.drawText("가", cx, cy + 3.5f * d, txt)
                fill.color = color
                c.drawRect(cx - 7f * d, cy + 6f * d, cx + 7f * d, cy + 7.5f * d, fill)
            }
            else -> {
                val s = 17f * d / 24f
                val ox = cx - 12f * s
                val oy = cy - 12f * s
                fun x(v: Float) = ox + v * s
                fun y(v: Float) = oy + v * s
                pen.color = color
                pen.strokeWidth = 1.6f * s
                pen.pathEffect = null
                path.reset()
                when (kind) {
                    "undo" -> {
                        path.moveTo(x(4f), y(10f)); path.lineTo(x(13f), y(10f))
                        rf.set(x(8f), y(10f), x(18f), y(20f)); path.arcTo(rf, -90f, 180f, false)
                        path.lineTo(x(8f), y(20f))
                        path.moveTo(x(8f), y(6f)); path.lineTo(x(4f), y(10f)); path.lineTo(x(8f), y(14f))
                    }
                    "redo" -> {
                        path.moveTo(x(20f), y(10f)); path.lineTo(x(11f), y(10f))
                        rf.set(x(6f), y(10f), x(16f), y(20f)); path.arcTo(rf, -90f, -180f, false)
                        path.lineTo(x(16f), y(20f))
                        path.moveTo(x(16f), y(6f)); path.lineTo(x(20f), y(10f)); path.lineTo(x(16f), y(14f))
                    }
                    "er" -> {
                        path.moveTo(x(15f), y(4f)); path.lineTo(x(20f), y(9f)); path.lineTo(x(12f), y(17f))
                        path.lineTo(x(7f), y(17f)); path.lineTo(x(4f), y(14f)); path.close()
                        path.moveTo(x(5f), y(20f)); path.lineTo(x(19f), y(20f))
                    }
                    "rect" -> {
                        pen.pathEffect = DashPathEffect(floatArrayOf(3.5f * s, 2.5f * s), 0f)
                        rf.set(x(4.5f), y(6.5f), x(19.5f), y(17.5f))
                        path.addRoundRect(rf, s, s, Path.Direction.CW)
                    }
                    "lasso" -> {
                        pen.pathEffect = DashPathEffect(floatArrayOf(3.5f * s, 2.5f * s), 0f)
                        rf.set(x(4.5f), y(5.5f), x(19.5f), y(14.5f))
                        path.addOval(rf, Path.Direction.CW)
                        c.drawPath(path, pen)
                        pen.pathEffect = null
                        path.reset()
                        path.moveTo(x(9.4f), y(14.3f)); path.cubicTo(x(8.7f), y(15.7f), x(9f), y(17.2f), x(10.3f), y(18.2f))
                    }
                }
                c.drawPath(path, pen)
            }
        }
    }
}

/**
 * 모든 네이티브 판례·조문·법리·AI 채팅 탭을 감싸는 위 줄과 왼쪽 목록.
 * - 위 줄: [≡] [←] [→] [돋보기 위 칸] [종이 묶음] [형광펜 ▾] [AI: …] [⚙ 설정 및 설명]
 *   AI 채팅 탭은 위 줄 전체를 숨기고(채팅 화면이 제 위 줄을 가짐), 조문·법리·종이 묶음 탭은 종이 묶음 단추도 숨겨 남은 단추를 오른쪽에 둬요.
 * - 위 칸을 누르면 위 줄 전체 폭으로 넓어지고 글 길이만큼 아래로 늘어나요(판결문 위에 겹쳐요). Enter는 보내기, Shift+Enter는 줄바꿈.
 * - 위 칸에 2글자 이상 쓰면 기기에 저장된 판례·지난 채팅을 찾아 아래에 목록으로 보여요.
 * - 왼쪽 목록(판례 화면에서만): 넓은 화면(1000dp 넘음)은 늘 붙어 있고 [≡]로 숨기면 그 상태를 기억해요.
 *   좁은 화면은 숨어 있다가 [≡]로 위 줄과 아래 줄 사이에 겹쳐 떠요.
 * - 판례 화면 아래쪽 가운데에 잠깐 뜨는 검은 알림(toast).
 */
class LawTabHost(ctx: Context, private val nav: LawNav) : FrameLayout(ctx), LawDestroyable {

    private class CaseHistory {
        val back = ArrayDeque<String>()
        val fwd = ArrayDeque<String>()
        var current = ""
    }

    private val main = Handler(Looper.getMainLooper())
    private var activeChild: View? = null
    private var suppressSearchDrop = false
    private val histories = IdentityHashMap<View, CaseHistory>()
    private var navigatingHistory = false
    private var hlBarOpen = false
    /** "case" 판례 화면, "law" AI 채팅 탭, "tab" 조문·법리·종이 묶음 탭 */
    private var pageMode = "case"

    private val uiPrefs = ctx.getSharedPreferences("ui", Context.MODE_PRIVATE)

    /** 판례 화면이 판례를 다 열었을 때 앱에 알려요(탭 주소·마지막으로 본 판례). */
    var onCaseShown: ((View, String) -> Unit)? = null

    // 위 줄과 본문
    private val mainCol = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(LawUi.PAPER)
    }
    val topBar = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setBackgroundColor(LawUi.PANEL)
        setPadding(LawUi.dp(ctx, 5f), LawUi.dp(ctx, 3f), LawUi.dp(ctx, 5f), LawUi.dp(ctx, 3f))
        minimumHeight = LawUi.dp(ctx, 36f)
    }
    private lateinit var listBtn: View
    private lateinit var backBtn: View
    private lateinit var fwdBtn: View
    /** 위 칸이 접혀 있을 때 차지하는 자리. 실제 위 칸은 이 자리 위에 겹쳐 그려요. */
    private val addrSpacer = View(ctx)
    /** 조문 탭처럼 위 칸이 없을 때 남은 단추를 오른쪽으로 미는 빈자리 */
    private val rightPush = View(ctx).apply { visibility = View.GONE }
    private var paperBtn: TextView? = null
    private lateinit var hlToggleBtn: TextView
    private lateinit var aiStatusBtn: TextView
    private lateinit var setBtn: TextView

    // 위 칸(돋보기 + 글 칸 + [보내기])
    private val addrBox = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    private val addrIcon = TopGlyph(ctx, "search").apply { tint = LawUi.SUBTLE }
    val searchEd: EditText = EditText(ctx).apply {
        LawFonts.apply(this, 400)
        hint = "판례번호 또는 질문 입력"
        contentDescription = "판례번호 또는 질문 입력"
        tooltipText = "사건번호만 넣으면 판결문을 열어요. 사건번호와 함께 물으면 그 판례를 열고 질문 탭에 묻고, 그 밖의 글은 새 AI 채팅으로 바로 물어요. Enter는 보내기, Shift+Enter는 줄바꿈이에요."
        setHintTextColor(LawUi.SUBTLE)
        setTextColor(LawUi.TEXT)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        background = null
        setPadding(0, 0, 0, 0)
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        imeOptions = EditorInfo.IME_ACTION_SEND or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        isSingleLine = false
        maxLines = 1
        setHorizontallyScrolling(true)
        gravity = Gravity.CENTER_VERTICAL or Gravity.START
        setText("2023도16951")
    }
    private lateinit var qGoBtn: TextView
    private var qOpen = false
    private var qLastText = ""
    private var qLastAt = 0L

    // 형광펜 줄: [단추들(좁으면 옆으로 밀어 봄)] [안내 글(남는 폭, 넘치면 …)]
    private val hlBarBox = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setBackgroundColor(LawUi.PAPER)
        setPadding(LawUi.dp(ctx, 5f), LawUi.dp(ctx, 2f), LawUi.dp(ctx, 5f), LawUi.dp(ctx, 2f))
        visibility = View.GONE
    }
    val hlBarScroll = HorizontalScrollView(ctx).apply { isHorizontalScrollBarEnabled = false }
    private val hlBarRow = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    private val hlHintTv = TextView(ctx).apply {
        LawFonts.apply(this, 400)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(12f))
        setTextColor(LawUi.SUBTLE)
        isSingleLine = true
        ellipsize = TextUtils.TruncateAt.END
        setPadding(LawUi.dp(ctx, 6f), 0, 0, 0)
    }
    private val hlBarDivider = LawUi.divider(ctx).apply { visibility = View.GONE }
    private var undoBtn: View? = null
    private var redoBtn: View? = null
    /** 탭(판례 화면)마다 도구 줄을 열어 두었는지. 다른 화면으로 가면 숨기만 하고 돌아오면 다시 보여요. */
    private val hlOpenOf = java.util.WeakHashMap<View, Boolean>()

    private val bodySlot = FrameLayout(ctx).apply { setBackgroundColor(LawUi.DOC_PAPER) }

    // 저장 자료 찾기 목록
    val searchDropScroll = ScrollView(ctx).apply {
        background = LawUi.roundBg(ctx, Color.WHITE, Color.parseColor("#D4D9E6"), 12f, 1f)
        elevation = LawUi.dp(ctx, 10f).toFloat()
        visibility = View.GONE
        isVerticalScrollBarEnabled = true
    }
    private val searchDropBox = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(0, LawUi.dp(ctx, 8f), 0, LawUi.dp(ctx, 8f))
    }
    private var searchSeq = 0
    private var searchRunnable: Runnable? = null
    private val hideDropRunnable = Runnable { hideSearchDropdown() }

    // 왼쪽 판례·질문 목록
    private val sidePanel = ScrollView(ctx).apply {
        isFillViewport = true
        background = SideBg(LawUi.PANEL, LawUi.LINE, LawUi.dp(ctx, 1f))
        elevation = 0f
        visibility = View.GONE
    }
    private val sideCol = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(LawUi.dp(ctx, 8f), LawUi.dp(ctx, 10f), LawUi.dp(ctx, 8f), LawUi.dp(ctx, 10f))
    }
    private val sideList = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
    private var sideHidden = uiPrefs.getBoolean("sideHidden", false)
    private var sideNarrowOpen = false
    private var recentSort = "recent"   // "recent" | "review", 저장하지 않아요
    private var recentAll = false
    private var sideSeq = 0
    private var sideInfo: LawSideInfo? = null

    // 의견 보내기(목록 끝)
    private val fbBox = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(LawUi.dp(ctx, 4f), LawUi.dp(ctx, 10f), LawUi.dp(ctx, 4f), LawUi.dp(ctx, 4f))
    }
    private lateinit var fbBodyEd: EditText
    private lateinit var fbEmailEd: EditText
    private lateinit var fbEmailWrap: LinearLayout
    private lateinit var fbEmailToggle: TextView
    private lateinit var fbInfoToggle: TextView
    private lateinit var fbInfoTxt: TextView
    private lateinit var fbSendBtn: TextView
    private lateinit var fbResTv: TextView
    private var fbSyncing = false
    private var fbWasSending = false

    // 판례 화면 아래쪽 가운데 알림
    private val toastTv = TextView(ctx).apply {
        LawFonts.apply(this, 400)
        setTextColor(Color.WHITE)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        background = LawUi.roundBg(ctx, Color.argb(235, 51, 61, 75), 0, 8f)
        setPadding(LawUi.dp(ctx, 14f), LawUi.dp(ctx, 7f), LawUi.dp(ctx, 14f), LawUi.dp(ctx, 7f))
        elevation = LawUi.dp(ctx, 12f).toFloat()
        visibility = View.GONE
    }
    private val hideToast = Runnable { toastTv.visibility = View.GONE }

    // 'PC 기다리는 중' 줄(위 줄 위에 겹쳐요)
    private val pcWaitBar = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setBackgroundColor(Color.rgb(232, 240, 254))
        setPadding(LawUi.dp(ctx, 12f), LawUi.dp(ctx, 4f), LawUi.dp(ctx, 4f), LawUi.dp(ctx, 4f))
        minimumHeight = LawUi.dp(ctx, 40f)
        visibility = View.GONE
        isClickable = true
        elevation = LawUi.dp(ctx, 14f).toFloat()
    }

    private val fbListener: (String) -> Unit = { skip ->
        if (skip != "side") main.post { syncFeedbackFromState() }
    }
    private val setListener: () -> Unit = {
        main.post {
            refreshAiStatusBtn()
            refreshPaperBtn()
            if (hlBarOpen) rebuildHlBar()
        }
    }
    private val sideChanged: () -> Unit = { main.post { refreshAiStatusBtn(); if (sidePanel.visibility == View.VISIBLE) renderSide() } }
    /** AI 채팅이 묻기 시작하거나 끝나면 위 줄 AI 단추를 다시 써요 */
    private val chatBusyListener: () -> Unit = { main.post { refreshAiStatusBtn() } }
    /** 사용량을 새로 받으면 '자동'이 고를 AI가 바뀔 수 있어 위 줄 AI 단추를 다시 써요(이미 메인 스레드에서 불려요). */
    private val usageListener: () -> Unit = { refreshAiStatusBtn() }
    /** 계산식 값이 바뀌면 '복습 추천 순' 목록을 다시 정렬해요. */
    private val calcListener: () -> Unit = {
        main.post { if (!AppEdition.isPublic && recentSort == "review" && sidePanel.visibility == View.VISIBLE) renderSide() }
    }

    /** 목록 오른쪽 테두리 */
    private class SideBg(private val fill: Int, private val line: Int, private val w: Int) : android.graphics.drawable.Drawable() {
        private val p = Paint()
        override fun draw(c: Canvas) {
            val b = bounds
            p.color = fill; c.drawRect(b.left.toFloat(), b.top.toFloat(), b.right.toFloat(), b.bottom.toFloat(), p)
            p.color = line; c.drawRect((b.right - w).toFloat(), b.top.toFloat(), b.right.toFloat(), b.bottom.toFloat(), p)
        }
        override fun setAlpha(alpha: Int) {}
        override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) {}
        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = android.graphics.PixelFormat.OPAQUE
    }

    /** 위 줄과 아래 줄 사이 오른쪽에 겹쳐 뜨는 창의 틀. 왼쪽 선과 그림자만 있어요. */
    private val caseWinBox = FrameLayout(ctx).apply {
        visibility = View.GONE
        setBackgroundColor(LawUi.PANEL)
        elevation = LawUi.dp(ctx, 6f).toFloat()
        isClickable = true
        addView(View(ctx).apply { setBackgroundColor(LawUi.LINE) }, LayoutParams(LawUi.dp(ctx, 1f), LayoutParams.MATCH_PARENT, Gravity.START))
    }

    init {
        LawFonts.init(ctx)
        isFocusableInTouchMode = true
        buildPcWaitBar()
        buildTopBar()
        hlBarScroll.addView(hlBarRow)
        hlBarBox.addView(hlBarScroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        hlBarBox.addView(hlHintTv, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        mainCol.addView(topBar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        mainCol.addView(LawUi.divider(ctx), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, LawUi.dp(ctx, 1f)))
        mainCol.addView(hlBarBox, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        mainCol.addView(hlBarDivider)
        mainCol.addView(bodySlot, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        addView(mainCol, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        addView(caseWinBox, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))

        buildSide()
        addView(sidePanel, LayoutParams(LawUi.dp(ctx, 220f), LayoutParams.MATCH_PARENT))

        addView(addrBox, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))

        searchDropScroll.addView(searchDropBox)
        addView(searchDropScroll, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))

        addView(toastTv, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL))
        addView(pcWaitBar, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.TOP))

        LawSet.FeedbackState.addListener(fbListener)
        LawSet.addListener(setListener)
        AiUsage.listen(usageListener)
        CalcCfg.addChangeListener(calcListener)
        Chats.busyListeners.add(chatBusyListener)
        refreshAiStatusBtn()
        refreshPaperBtn()
        applyPageMode()
    }

    override fun destroy() {
        searchRunnable?.let { main.removeCallbacks(it) }
        main.removeCallbacks(hideDropRunnable)
        main.removeCallbacks(hideToast)
        sideInfo?.setSideChangedListener(null)
        LawSet.FeedbackState.removeListener(fbListener)
        LawSet.removeListener(setListener)
        AiUsage.unlisten(usageListener)
        CalcCfg.removeChangeListener(calcListener)
        Chats.busyListeners.remove(chatBusyListener)
    }

    private fun activeCaseView(): LawCaseView? = activeChild as? LawCaseView

    // ───────── 판례 화면 위 창(종이 묶음 창 "pp". 예전 법률 질문 창 "lq"는 AI 채팅 탭으로 옮김) ─────────

    private var caseWin: View? = null

    /** 지금 띄운 창의 종류("lq" / "pp", 없으면 "") */
    var caseWindowKind: String = ""
        private set

    /** 이 판례 화면에 띄울 창을 바꿔요(null이면 창 없음). 창을 없애는 것은 부르는 쪽이 해요. */
    fun setCaseWindow(kind: String, v: View?) {
        if (caseWin !== v) {
            caseWin?.let { caseWinBox.removeView(it) }
            if (v != null) {
                (v.parent as? ViewGroup)?.removeView(v)
                caseWinBox.addView(v, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT).apply { leftMargin = LawUi.dp(context, 1f) })
            }
            caseWin = v
        }
        caseWindowKind = if (v == null) "" else kind
        updateCaseWindow()
        refreshAiStatusBtn()
    }

    fun getCaseWindowForTest(): View = caseWinBox

    private fun updateCaseWindow() {
        caseWinBox.visibility = if (caseWin != null && pageMode == "case") View.VISIBLE else View.GONE
        requestLayout()
    }

    private fun isWide(): Boolean = width > 0 && width / resources.displayMetrics.density > 1000f

    fun setContentView(v: View) {
        if (activeChild === v) return
        bodySlot.removeAllViews()
        (v.parent as? ViewGroup)?.removeView(v)
        sideInfo?.setSideChangedListener(null)
        activeChild = v
        bodySlot.addView(v, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        if (v is LawCaseView) {
            v.onCaseLoadedHook = { no ->
                main.post {
                    recordCaseHistory(v, no)
                    onCaseShown?.invoke(v, no)
                    if (activeChild === v && !searchEd.hasFocus()) setSearchText(Py.WS.replace(no, ""))
                    if (activeChild === v && sidePanel.visibility == View.VISIBLE) renderSide()
                }
            }
            v.onCaseLoadStartHook = { no -> if (activeChild === v && !searchEd.hasFocus()) setSearchText(no) }
            v.onUndoRedoHook = { canU, canR ->
                main.post {
                    if (activeChild === v) {
                        undoBtn?.let { hlBtnEnabled(it, canU) }
                        redoBtn?.let { hlBtnEnabled(it, canR) }
                    }
                }
            }
            v.onToolChangedHook = { if (hlBarOpen) rebuildHlBar() }
        }
        sideInfo = v as? LawSideInfo
        sideInfo?.setSideChangedListener(sideChanged)
        pageMode = when (v) {
            is LawCaseView, is LawLoneView -> "case"
            is ChatView -> "law"
            else -> "tab"
        }
        hlBarOpen = v is LawCaseView && hlOpenOf[v] == true
        applyPageMode()
        // 위 칸에는 이 화면에서 보고 있는 사건번호를 넣어 둬요
        if (!searchEd.hasFocus()) {
            val cur = histories[v]?.current.orEmpty().ifEmpty { sideInfo?.sideCurrent()?.first.orEmpty() }
            if (cur.isNotEmpty()) setSearchText(cur)
        }
        showHlBar()
        hideSearchDropdown()
        if (sidePanel.visibility == View.VISIBLE) renderSide()
    }

    fun getActiveContentView(): View? = activeChild

    fun setSearchText(q: String) {
        suppressSearchDrop = true
        try {
            searchEd.setText(q)
            hideSearchDropdown()
        } finally {
            suppressSearchDrop = false
        }
    }

    /** AI 채팅 탭은 위 줄 전체를, 조문·법리·종이 묶음 탭은 종이 묶음까지 숨기고 남은 단추를 오른쪽에 둬요. */
    private fun applyPageMode() {
        val isCase = pageMode == "case"
        listBtn.visibility = if (isCase) View.VISIBLE else View.GONE
        backBtn.visibility = if (isCase) View.VISIBLE else View.GONE
        fwdBtn.visibility = if (isCase) View.VISIBLE else View.GONE
        addrSpacer.visibility = if (isCase) View.VISIBLE else View.GONE
        rightPush.visibility = if (isCase) View.GONE else View.VISIBLE
        hlToggleBtn.visibility = if (activeChild is LawCaseView) View.VISIBLE else View.GONE
        // AI 채팅 탭은 자기 위 줄(☰·제목·새 채팅)을 써요
        topBar.visibility = if (activeChild is ChatView) View.GONE else View.VISIBLE
        if (!isCase) {
            if (searchEd.hasFocus()) blurAddress()
            addrBox.visibility = View.GONE
            hideSearchDropdown()
        } else {
            addrBox.visibility = View.VISIBLE
        }
        refreshPaperBtn()
        updateSideVisibility()
        updateCaseWindow()
        requestLayout()
    }

    private fun refreshPaperBtn() {
        val b = paperBtn ?: return
        b.visibility = if (pageMode != "tab" && !AppEdition.isPublic && LawSet.needOn("paper")) View.VISIBLE else View.GONE
    }

    private fun recordCaseHistory(view: LawCaseView, no: String) {
        val clean = Py.WS.replace(no, "")
        if (clean.isEmpty()) return
        val h = histories.getOrPut(view) { CaseHistory() }
        if (navigatingHistory) {
            h.current = clean
            return
        }
        if (h.current.isNotEmpty() && h.current != clean) {
            h.back.addLast(h.current)
            h.fwd.clear()
        }
        h.current = clean
    }

    /** 받은 자료로 바뀐 것이 있을 때 이 판례 화면이 보던 판례를 다시 불러요(기록은 늘지 않아요). 다시 부르면 참. */
    fun reloadCase(v: View): Boolean {
        val cv = v as? LawCaseView ?: return false
        val no = histories[cv]?.current.orEmpty()
        if (no.isEmpty()) return false
        navigatingHistory = true
        try { cv.loadCaseByNo(no) } finally { navigatingHistory = false }
        return true
    }

    /** 이 화면 기록에서 지금 자리(판례를 아직 안 열었으면 -1). */
    fun historyIndex(v: View): Int {
        val h = histories[v] ?: return -1
        return if (h.current.isEmpty()) -1 else h.back.size
    }

    fun canNavigateBack(): Boolean {
        val v = activeCaseView() ?: return false
        return histories[v]?.back?.isNotEmpty() == true
    }

    fun navigateBack(): Boolean {
        val v = activeCaseView() ?: return false
        val h = histories[v] ?: return false
        if (h.back.isEmpty()) return false
        val prev = h.back.removeLast()
        if (h.current.isNotEmpty()) h.fwd.addLast(h.current)
        navigatingHistory = true
        try {
            h.current = prev
            v.loadCaseByNo(prev)
        } finally {
            navigatingHistory = false
        }
        return true
    }

    fun navigateForward(): Boolean {
        val v = activeCaseView() ?: return false
        val h = histories[v] ?: return false
        if (h.fwd.isEmpty()) return false
        val next = h.fwd.removeLast()
        if (h.current.isNotEmpty()) h.back.addLast(h.current)
        navigatingHistory = true
        try {
            h.current = next
            v.loadCaseByNo(next)
        } finally {
            navigatingHistory = false
        }
        return true
    }

    fun isHlBarOpen(): Boolean = hlBarOpen

    /** 도구 줄을 열고 닫아요. 닫으면 켜 둔 색·지우개·범위 도구를 끄고 잡은 띠를 풀어요. */
    fun setHlBarOpen(open: Boolean) {
        val cv = activeCaseView()
        val was = hlBarOpen
        hlBarOpen = open && cv != null
        if (cv != null) hlOpenOf[cv] = hlBarOpen
        if (was && !hlBarOpen) cv?.getDocView()?.toolsOff()
        showHlBar()
    }

    private fun showHlBar() {
        if (!::hlToggleBtn.isInitialized) return
        hlBarBox.visibility = if (hlBarOpen) View.VISIBLE else View.GONE
        hlBarDivider.visibility = if (hlBarOpen) View.VISIBLE else View.GONE
        hlToggleBtn.text = if (hlBarOpen) "형광펜 ▴" else "형광펜 ▾"
        hlToggleBtn.background = if (hlBarOpen) {
            LawUi.roundBg(context, LawUi.ACCENT_TINT, LawUi.ACCENT, 6f, 1.2f)
        } else {
            LawUi.roundBg(context, LawUi.RAISED, LawUi.LINE, 6f, 1f)
        }
        hlToggleBtn.setTextColor(if (hlBarOpen) LawUi.ACCENT else LawUi.TEXT)
        if (hlBarOpen) rebuildHlBar() else {
            hlBarRow.removeAllViews()
            undoBtn = null
            redoBtn = null
        }
    }

    fun toggleHlBar() = setHlBarOpen(!hlBarOpen)

    fun updatePcWaitBar() {
        val show = !AppEdition.isPublic && !Guard.isOff(Guard.PC) && Pc.waitingNow && AppSet.aiWhere == "pc"
        pcWaitBar.visibility = if (show) View.VISIBLE else View.GONE
    }

    // ───────────────────────── 왼쪽 목록 열고 닫기 ─────────────────────────

    /** 지금 왼쪽 목록이 보이는지(넓은 화면에 붙은 목록 포함). */
    fun isDrawerOpen(): Boolean = sidePanel.visibility == View.VISIBLE

    /** 좁은 화면에서 겹쳐 뜬 목록만 닫아요. */
    fun closeDrawer() {
        if (!sideNarrowOpen) return
        sideNarrowOpen = false
        updateSideVisibility()
    }

    fun openDrawer() {
        if (isWide()) {
            if (sideHidden) { sideHidden = false; uiPrefs.edit().also { it.putBoolean("sideHidden", false) }.apply() }
        } else {
            sideNarrowOpen = true
        }
        updateSideVisibility()
    }

    /** [≡]: 넓은 화면은 붙은 목록을 숨기거나 다시 보이고(기억), 좁은 화면은 겹친 목록을 열고 닫아요. */
    fun toggleSide() {
        if (isWide()) {
            sideHidden = !sideHidden
            uiPrefs.edit().also { it.putBoolean("sideHidden", sideHidden) }.apply()
        } else {
            sideNarrowOpen = !sideNarrowOpen
        }
        updateSideVisibility()
    }

    private fun sideShouldShow(): Boolean =
        pageMode == "case" && (if (width <= 0) !sideHidden && !isNarrowGuess() else if (isWide()) !sideHidden else sideNarrowOpen)

    /** 아직 크기를 모를 때는 화면 폭으로 짐작해요. */
    private fun isNarrowGuess(): Boolean {
        val dm = resources.displayMetrics
        return dm.widthPixels / dm.density <= 1000f
    }

    private fun updateSideVisibility() {
        val show = sideShouldShow()
        val was = sidePanel.visibility == View.VISIBLE
        sidePanel.visibility = if (show) View.VISIBLE else View.GONE
        if (show && !was) renderSide()
        requestLayout()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        post {
            val show = sideShouldShow()
            if ((sidePanel.visibility == View.VISIBLE) != show) updateSideVisibility()
            fitTop()
        }
    }

    // ───────────────────────── 자리 잡기 ─────────────────────────

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val docked = sidePanel.visibility == View.VISIBLE && w / resources.displayMetrics.density > 1000f
        val lp = bodySlot.layoutParams as LinearLayout.LayoutParams
        val sidePx = if (docked) LawUi.dp(context, 220f) else 0
        // 판례 화면은 아래 줄을 화면 폭 그대로 두고 본문만 스스로 밀어요. 그 밖의 화면은 통째로 밀어요.
        val want = if (sideInfo?.setSideInset(sidePx) == true) 0 else sidePx
        if (lp.leftMargin != want) lp.leftMargin = want
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    private fun offsetInHost(v: View): IntArray {
        var x = 0
        var y = 0
        var cur: View? = v
        while (cur != null && cur !== this) {
            x += cur.left
            y += cur.top
            cur = cur.parent as? View
        }
        return intArrayOf(x, y)
    }

    private fun placeChild(v: View, l: Int, t: Int, w: Int, hSpec: Int) {
        v.measure(MeasureSpec.makeMeasureSpec(max(0, w), MeasureSpec.EXACTLY), hSpec)
        v.layout(l, t, l + v.measuredWidth, t + v.measuredHeight)
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        val w = right - left
        val h = bottom - top
        val dp = resources.displayMetrics.density

        // 위 칸: 접혀 있으면 위 줄 안 빈자리에, 펼치면 위 줄 전체 폭으로 글 길이만큼 아래로
        if (addrBox.visibility != View.GONE) {
            val tb = offsetInHost(topBar)
            if (qOpen) {
                val l = (5 * dp).toInt()
                val t = tb[1] + (3 * dp).toInt()
                val room = max((40 * dp).toInt(), h - t - (14 * dp).toInt())
                placeChild(addrBox, l, t, w - 2 * l, MeasureSpec.makeMeasureSpec(room, MeasureSpec.AT_MOST))
            } else {
                val sp = offsetInHost(addrSpacer)
                placeChild(addrBox, sp[0], sp[1], addrSpacer.width, MeasureSpec.makeMeasureSpec(addrSpacer.height, MeasureSpec.EXACTLY))
            }
        }

        // 저장 자료 찾기 목록: 위 줄 아래 가운데
        if (searchDropScroll.visibility != View.GONE) {
            val tb = offsetInHost(topBar)
            val dw = min((680 * dp).toInt(), w - (24 * dp).toInt())
            val t = tb[1] + topBar.height + (9 * dp).toInt()
            val maxH = min((440 * dp).toInt(), (h * 0.62f).toInt())
            placeChild(searchDropScroll, (w - dw) / 2, t, dw, MeasureSpec.makeMeasureSpec(max(0, min(maxH, h - t)), MeasureSpec.AT_MOST))
        }

        // 판례 화면 위 창: 위 줄과 아래 줄 사이 오른쪽. 폭은 화면의 반(440–760dp), 820dp 이하면 화면 전체
        if (caseWinBox.visibility != View.GONE) {
            val bs = offsetInHost(bodySlot)
            val ww = if (w / dp <= 820f) w else min((760 * dp).toInt(), max((440 * dp).toInt(), w / 2))
            val wh = max(0, h - bs[1] - (sideInfo?.sideBottomBarPx() ?: 0))
            caseWinBox.elevation = if (ww >= w) 0f else 6 * dp
            placeChild(caseWinBox, w - ww, bs[1], ww, MeasureSpec.makeMeasureSpec(wh, MeasureSpec.EXACTLY))
        }

        // 왼쪽 목록: 위 줄과 아래 줄 사이에만 있어요. 넓으면 본문 왼쪽에 붙고, 좁으면 본문 위에 그림자 없이 겹쳐요
        if (sidePanel.visibility != View.GONE) {
            val bs = offsetInHost(bodySlot)
            val sh = max(0, h - bs[1] - (sideInfo?.sideBottomBarPx() ?: 0))
            placeChild(sidePanel, 0, bs[1], (220 * dp).toInt(), MeasureSpec.makeMeasureSpec(sh, MeasureSpec.EXACTLY))
        }
    }

    /** 위 줄이 화면보다 넓으면 AI 단추 글을 먼저 '…'로 줄이고, 그래도 넘치면 다른 글 단추도 줄여요. 단추는 빼지 않아요. */
    private fun fitTop() {
        if (qOpen || topBar.width <= 0) return
        val dp = resources.displayMetrics.density
        val texts = listOfNotNull(paperBtn?.takeIf { it.visibility == View.VISIBLE }, hlToggleBtn.takeIf { it.visibility == View.VISIBLE }, setBtn)
        for (t in texts + aiStatusBtn) t.maxWidth = Int.MAX_VALUE
        var fixed = topBar.paddingLeft + topBar.paddingRight
        for (i in 0 until topBar.childCount) {
            val c = topBar.getChildAt(i)
            if (c.visibility == View.GONE || c === addrSpacer || c === rightPush) continue
            val lp = c.layoutParams as LinearLayout.LayoutParams
            c.measure(MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            fixed += c.measuredWidth + lp.leftMargin + lp.rightMargin
        }
        val addrMin = if (addrSpacer.visibility == View.VISIBLE) (60 * dp).toInt() + (8 * dp).toInt() else 0
        var over = fixed + addrMin - topBar.width
        if (over <= 0) { topBar.requestLayout(); return }
        val aiMin = (aiStatusBtn.textSize * 3.4f).toInt() + aiStatusBtn.paddingLeft + aiStatusBtn.paddingRight
        val aiCut = min(over, max(0, aiStatusBtn.measuredWidth - aiMin))
        if (aiCut > 0) { aiStatusBtn.maxWidth = aiStatusBtn.measuredWidth - aiCut; over -= aiCut }
        if (over > 0 && texts.isNotEmpty()) {
            val each = (over + texts.size - 1) / texts.size
            for (t in texts) t.maxWidth = max((t.textSize * 2f).toInt(), t.measuredWidth - each)
        }
        topBar.requestLayout()
    }

    // ───────────────────────── 알림 ─────────────────────────

    /** 판례 화면 아래쪽 가운데에 ms 동안 뜨는 알림(아래 줄 위 20dp). */
    fun toast(msg: String, ms: Long = 2600L) {
        if (msg.isBlank()) return
        val lp = toastTv.layoutParams as LayoutParams
        lp.bottomMargin = (sideInfo?.sideBottomBarPx() ?: 0) + LawUi.dp(context, 20f)
        toastTv.layoutParams = lp
        toastTv.maxWidth = max(LawUi.dp(context, 120f), (if (width > 0) width else resources.displayMetrics.widthPixels) - LawUi.dp(context, 24f))
        toastTv.text = msg
        toastTv.visibility = View.VISIBLE
        main.removeCallbacks(hideToast)
        main.postDelayed(hideToast, if (ms > 0) ms else 2600L)
    }

    internal fun getToastForTest(): TextView = toastTv

    // ───────────────────────── 테스트 ─────────────────────────

    /** 테스트·스냅샷용 동기 목록 바인딩 */
    internal fun bindDrawerForTest(recent: JSONArray) {
        sideNarrowOpen = true
        sideHidden = false
        sidePanel.visibility = View.VISIBLE
        syncFeedbackFromState()
        renderSideWith(recent, JSONArray())
    }

    internal fun showSearchDropdownForTest(q: String, res: JSONObject, remotePrecs: JSONArray? = null) {
        suppressSearchDrop = true
        try { searchEd.setText(q) } finally { suppressSearchDrop = false }
        renderSearchDropdown(q, res)
    }

    internal fun getDrawerPanelForTest(): View = sidePanel
    internal fun getSearchDropdownForTest(): View = searchDropScroll
    internal fun getSideListForTest(): LinearLayout = sideList
    internal fun isAddressOpenForTest(): Boolean = qOpen

    /** 뒤로 가기: 이 판례 화면에서 앞서 본 판례로 가요. */
    fun handleBack(): Boolean = navigateBack()

    // ───────────────────────── 위 줄 ─────────────────────────

    private fun buildPcWaitBar() {
        val ctx = context
        pcWaitBar.addView(TextView(ctx).apply {
            LawFonts.apply(this, 400)
            text = "PC 기다리는 중이에요. PC의 판례보기에 닿으면 이어서 해요."
            setTextColor(LawUi.TEXT)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        pcWaitBar.addView(LawUi.smallBtn(ctx, "태블릿에서 바로") {
            AppSet.aiWhere = "tablet"
            updatePcWaitBar()
            nav.showAppStatus("'PC 통해서 묻기'를 껐어요. 이제 태블릿에서 바로 물어요. ⋮ 설정 ▸ 자세히에서 다시 켤 수 있어요.")
        })
    }

    private fun iconBtn(kind: String, tip: String, onClick: () -> Unit): View {
        val ctx = context
        return FrameLayout(ctx).apply {
            background = LawUi.roundBg(ctx, Color.TRANSPARENT, 0, 6f)
            contentDescription = tip
            tooltipText = tip
            isClickable = true
            setPadding(LawUi.dp(ctx, 5f), LawUi.dp(ctx, 3f), LawUi.dp(ctx, 5f), LawUi.dp(ctx, 3f))
            addView(TopGlyph(ctx, kind), LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
            setOnClickListener { onClick() }
        }
    }

    private fun textBtn(label: String, tip: String, onClick: () -> Unit): TextView =
        LawUi.smallBtn(context, label, onClick = onClick).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(13f))
            tooltipText = tip
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            background = LawUi.roundBg(context, LawUi.RAISED, LawUi.LINE, 6f, 1f)
        }

    private fun buildTopBar() {
        val ctx = context
        val gap = LawUi.dp(ctx, 3f)
        fun lp(w: Int = ViewGroup.LayoutParams.WRAP_CONTENT, h: Int = ViewGroup.LayoutParams.WRAP_CONTENT) =
            LinearLayout.LayoutParams(w, h).apply { rightMargin = gap }

        listBtn = iconBtn("list", "판례·질문 목록 열고 닫기") { toggleSide() }
        backBtn = iconBtn("back", "뒤로") { navigateBack() }
        fwdBtn = iconBtn("fwd", "앞으로") { navigateForward() }
        val iw = LawUi.dp(ctx, 32f)
        val ih = LawUi.dp(ctx, 30f)
        topBar.addView(listBtn, lp(iw, ih))
        topBar.addView(backBtn, lp(iw, ih))
        topBar.addView(fwdBtn, lp(iw, ih))

        // 위 칸 자리(실제 칸은 이 위에 겹쳐요)
        topBar.addView(addrSpacer, LinearLayout.LayoutParams(0, LawUi.dp(ctx, 30f), 1f).apply {
            leftMargin = LawUi.dp(ctx, 4f); rightMargin = LawUi.dp(ctx, 4f) + gap
        })
        topBar.addView(rightPush, LinearLayout.LayoutParams(0, 1, 1f))
        buildAddress()

        if (!AppEdition.isPublic) {
            paperBtn = textBtn("종이 묶음", "종이 묶음: 과목 종이 묶음을 새 탭에서 보고 바로 고쳐요. 이미 열려 있으면 그 탭으로 가요") {
                hideSearchDropdown()
                nav.openPaper("")
            }
            topBar.addView(paperBtn, lp())
        }

        hlToggleBtn = textBtn("형광펜 ▾", "형광펜: 판결문에 내가 직접 칠하는 도구 줄을 열고 닫아요") { toggleHlBar() }
        topBar.addView(hlToggleBtn, lp())

        aiStatusBtn = textBtn("AI", "AI 고르기와 실행 방식 (설정 및 설명 열기)") {
            hideSearchDropdown()
            nav.openSettings("ai")
        }
        topBar.addView(aiStatusBtn, lp())

        setBtn = TextView(ctx).apply {
            LawFonts.apply(this, 600)
            text = "⚙ 설정 및 설명"
            tooltipText = "설정 및 설명"
            contentDescription = "설정 및 설명"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(13f))
            setTextColor(Color.parseColor("#1B4F9C"))
            background = LawUi.roundBg(ctx, Color.WHITE, LawUi.ACCENT, 6f, 1f)
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(LawUi.dp(ctx, 9f), LawUi.dp(ctx, 4f), LawUi.dp(ctx, 9f), LawUi.dp(ctx, 4f))
            setOnClickListener {
                hideSearchDropdown()
                nav.openSettings("help")
            }
        }
        topBar.addView(setBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    fun refreshAiStatusBtn() {
        // AI 채팅이 답을 받는 동안도 '읽는 중'이에요
        val lqBusy = Chats.busy()
        val st = if (lqBusy) "busy" else sideInfo?.sideAiState().orEmpty()
        val txt = LawSettingsAi.topLabel(st == "busy", st == "error")
        if (aiStatusBtn.text.toString() != txt) {
            aiStatusBtn.text = txt
            aiStatusBtn.tooltipText = "$txt (누르면 설정 및 설명의 AI · 실행 방식 열기)"
            post { fitTop() }
        }
        val busy = st == "busy"
        aiStatusBtn.setTextColor(if (busy) LawUi.ACCENT else LawUi.TEXT)
        aiStatusBtn.background = if (busy) LawUi.roundBg(context, LawUi.ACCENT_TINT, LawUi.ACCENT, 6f, 1f)
        else LawUi.roundBg(context, LawUi.RAISED, LawUi.LINE, 6f, 1f)
    }

    // ───────────────────────── 위 칸 ─────────────────────────

    private fun buildAddress() {
        val ctx = context
        addrBox.addView(addrIcon, LinearLayout.LayoutParams(LawUi.dp(ctx, 16f), LawUi.dp(ctx, 16f)).apply { rightMargin = LawUi.dp(ctx, 6f) })
        addrBox.addView(searchEd, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        qGoBtn = TextView(ctx).apply {
            LawFonts.apply(this, 500)
            text = "보내기"
            tooltipText = "보내기 (Enter). 줄을 바꾸려면 Shift+Enter"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(12f))
            setTextColor(LawUi.TEXT)
            background = LawUi.roundBg(ctx, Color.WHITE, LawUi.STRONG_LINE, 6f, 1f)
            setPadding(LawUi.dp(ctx, 10f), LawUi.dp(ctx, 3f), LawUi.dp(ctx, 10f), LawUi.dp(ctx, 3f))
            visibility = View.GONE
            // 누를 때 칸의 커서를 뺏지 않아요(뺏으면 칸이 먼저 줄어들어 단추가 손가락 밑에서 사라져요)
            isFocusable = false
            setOnClickListener {
                hideSearchDropdown()
                qSend()
            }
        }
        addrBox.addView(qGoBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            gravity = Gravity.BOTTOM
            leftMargin = LawUi.dp(ctx, 4f)
        })
        styleAddress()

        searchEd.setOnFocusChangeListener { _, has ->
            if (has) {
                main.removeCallbacks(hideDropRunnable)
                setAddressOpen(true)
                scheduleLocalSearch()
            } else {
                setAddressOpen(false)
                main.postDelayed(hideDropRunnable, 180L)
            }
        }
        searchEd.setOnEditorActionListener { _, actionId, ev ->
            if (actionId == EditorInfo.IME_ACTION_SEND || actionId == EditorInfo.IME_ACTION_DONE || actionId == EditorInfo.IME_ACTION_GO ||
                (actionId == EditorInfo.IME_NULL && ev != null && ev.action == KeyEvent.ACTION_DOWN && !ev.isShiftPressed)) {
                qSend()
                true
            } else false
        }
        searchEd.setOnKeyListener { _, keyCode, ev ->
            if (ev.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener keyCode == KeyEvent.KEYCODE_ENTER || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER || keyCode == KeyEvent.KEYCODE_ESCAPE
            when (keyCode) {
                KeyEvent.KEYCODE_ESCAPE -> { blurAddress(); true }
                KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                    if (ev.isShiftPressed) {
                        val s = max(0, searchEd.selectionStart)
                        val e = max(0, searchEd.selectionEnd)
                        searchEd.text.replace(min(s, e), max(s, e), "\n")
                    } else {
                        qSend()
                    }
                    true
                }
                else -> false
            }
        }
        searchEd.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if (qOpen) addrBox.requestLayout()
                if (!suppressSearchDrop) scheduleLocalSearch()
            }
        })
    }

    private fun styleAddress() {
        val ctx = context
        if (qOpen) {
            addrBox.background = LawUi.roundBg(ctx, Color.WHITE, LawUi.ACCENT, 6f, 1f)
            addrBox.elevation = LawUi.dp(ctx, 8f).toFloat()
            addrBox.gravity = Gravity.TOP
            addrBox.setPadding(LawUi.dp(ctx, 8f), LawUi.dp(ctx, 4f), LawUi.dp(ctx, 6f), LawUi.dp(ctx, 4f))
            addrBox.minimumHeight = LawUi.dp(ctx, 30f)
            (addrIcon.layoutParams as? LinearLayout.LayoutParams)?.topMargin = LawUi.dp(ctx, 2f)
        } else {
            addrBox.background = LawUi.roundBg(ctx, LawUi.PANEL, LawUi.LINE, 6f, 1f)
            addrBox.elevation = 0f
            addrBox.gravity = Gravity.CENTER_VERTICAL
            addrBox.setPadding(LawUi.dp(ctx, 8f), 0, LawUi.dp(ctx, 8f), 0)
            addrBox.minimumHeight = 0
            (addrIcon.layoutParams as? LinearLayout.LayoutParams)?.topMargin = 0
        }
    }

    /** 칸을 누르면 위 줄 전체로 넓히고, 칸 밖을 누르거나 보내면 원래 크기로. 친 글은 그대로 남아요. */
    private fun setAddressOpen(on: Boolean) {
        if (qOpen == on) return
        qOpen = on
        if (on) {
            searchEd.setHorizontallyScrolling(false)
            searchEd.maxLines = Int.MAX_VALUE
            qGoBtn.visibility = View.VISIBLE
        } else {
            searchEd.maxLines = 1
            searchEd.setHorizontallyScrolling(true)
            searchEd.scrollTo(0, 0)
            qGoBtn.visibility = View.GONE
        }
        styleAddress()
        requestLayout()
        if (!on) post { fitTop() }
    }

    internal fun focusAddressForTest() { searchEd.requestFocus(); setAddressOpen(true) }

    fun blurAddress() {
        if (!searchEd.hasFocus() && !qOpen) return
        hideKeyboard()
        requestFocus()
        if (searchEd.hasFocus()) searchEd.clearFocus()
        setAddressOpen(false)
    }

    /** 칸 밖을 누르면 위 칸이 접혀요(누른 곳의 동작은 그대로 이어져요). */
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN && (qOpen || searchEd.hasFocus())) {
            val x = ev.x.toInt()
            val y = ev.y.toInt()
            fun inside(v: View) = v.visibility == View.VISIBLE && x >= v.left && x < v.right && y >= v.top && y < v.bottom
            if (!inside(addrBox) && !inside(searchDropScroll)) blurAddress()
        }
        return super.dispatchTouchEvent(ev)
    }

    private fun hideKeyboard() {
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(searchEd.windowToken, 0)
    }

    /** 같은 글이 곧바로 두 번 오면(0.8초 안) 한 번만 보내요. 줄바꿈은 질문 글에 그대로 둬요. */
    private fun qSend() {
        val raw = searchEd.text.toString().trim()
        val t = Py.WS_RUN.replace(raw, " ")
        if (t.isEmpty()) return
        val now = SystemClock.uptimeMillis()
        if (t == qLastText && now - qLastAt < 800L) return
        qLastText = t
        qLastAt = now
        blurAddress()
        qGo(raw)
    }

    /** 이 화면에서 판례를 열어요(판례 화면이 아니면 판례 탭으로). */
    private fun goCase(no: String) {
        (nav as? LawNavMore)?.closeLawWindow()
        val v = activeCaseView()
        if (v != null) v.loadCaseByNo(no) else nav.openCase(no, "", false)
    }

    /**
     * 사건번호만 → 그 판결문. 사건번호 + 글 → 그 판례를 열고 쓴 글 전체를 그 판례 옆 채팅에 물어요.
     * 그 밖의 글 → 새 AI 채팅 탭에서 바로 물어요.
     */
    private fun qGo(t: String) {
        val p = TopQuery.parse(t)
        if (p.no.isNotEmpty() && p.rest.isEmpty()) { goCase(p.no); return }
        if (p.no.isNotEmpty()) { nav.openCaseAndAsk(p.no, t); return }
        nav.openLawChat(t, "", true)
        val cur = activeCaseView()?.let { histories[it]?.current }.orEmpty()
        setSearchText(cur)
    }

    /** 지난 채팅 하나: AI 채팅 탭에서 열어요. */
    private fun openPastQuestion(id: String) {
        val more = nav as? LawNavMore
        if (more != null) more.openChatTab("#chat?id=$id") else nav.openLawChat("", id, true)
    }

    internal fun searchTextForTest(): String = searchEd.text.toString()

    internal fun submitForTest(text: String) {
        suppressSearchDrop = true
        try { searchEd.setText(text) } finally { suppressSearchDrop = false }
        qSend()
    }

    private fun hlBtnEnabled(v: View, on: Boolean) {
        v.isEnabled = on
        v.alpha = if (on) 1f else 0.35f
    }

    /** 도구 줄: [되돌리기][다시 하기] | 내가 칠하기 색 6개·빨간 밑줄·지우개 | 범위로 고르기 사각형·자유형 | 안내 글 */
    private fun rebuildHlBar() {
        val ctx = context
        hlBarRow.removeAllViews()
        val cv = activeCaseView() ?: return
        val doc = cv.getDocView()
        val curTool = doc.getActiveTool()
        val curScope = doc.getScopeMode()
        val gap = LawUi.dp(ctx, 4f)

        fun add(v: View, w: Int, h: Int, sideMargin: Int = 0) {
            hlBarRow.addView(v, LinearLayout.LayoutParams(w, h).apply { leftMargin = sideMargin; rightMargin = gap + sideMargin })
        }
        fun btn(kind: String, color: Int, tip: String, on: Boolean, onClick: () -> Unit): View =
            HlGlyph(ctx, kind, color).apply {
                tooltipText = tip
                contentDescription = tip.substringBefore(":").substringBefore(" (")
                isClickable = true
                isFocusable = true
                background = if (on) LawUi.roundBg(ctx, LawUi.ACCENT_TINT, LawUi.ACCENT, 6f, 1.2f) else null
                setOnClickListener { onClick(); if (hlBarOpen) rebuildHlBar() }
            }.also { add(it, LawUi.dp(ctx, 30f), LawUi.dp(ctx, 25f)) }
        fun sep() = add(View(ctx).apply { setBackgroundColor(LawUi.LINE) }, 1, LawUi.dp(ctx, 16f), LawUi.dp(ctx, 2f))
        fun label(t: String) = add(TextView(ctx).apply {
            LawFonts.apply(this, 400)
            text = t
            setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(12f))
            setTextColor(LawUi.SUBTLE)
            setPadding(LawUi.dp(ctx, 3f), 0, LawUi.dp(ctx, 3f), 0)
        }, ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)

        undoBtn = btn("undo", LawUi.TEXT, "되돌리기 (Ctrl+Z)", false) { doc.undoHl() }.also { hlBtnEnabled(it, doc.canUndoHl()) }
        redoBtn = btn("redo", LawUi.TEXT, "다시 하기 (Ctrl+Shift+Z)", false) { doc.redoHl() }.also { hlBtnEnabled(it, doc.canRedoHl()) }
        sep()
        label("내가 칠하기")
        for (k in LawDocView.HL_PICK) {
            val name = if (k == "ul") "빨간 밑줄" else LawSet.HL_NAME[k] ?: k
            val kind = when (k) { "ul" -> "ul"; "m" -> "m"; else -> "chip" }
            val color = when (k) { "ul" -> HL_UL_COL; "m" -> HL_KEY_COL; else -> LawSet.hlColor(k) }
            btn(kind, color, "$name: 켜고 판결문 글을 끌면 칠해져요", curTool == k) { doc.setActiveTool(if (curTool == k) "" else k) }
        }
        btn("er", LawUi.TEXT, "지우개: 내가 칠한 곳을 쓸어서 지워요 (AI 형광펜은 지워지지 않아요)", curTool == "er") {
            doc.setActiveTool(if (curTool == "er") "" else "er")
        }
        sep()
        label("범위로 고르기")
        btn("rect", LawUi.TEXT, "사각형으로 고르기: 네모를 그려 그 안의 표시를 한꺼번에 잡아요", curScope == "rect") {
            doc.setScopeMode(if (curScope == "rect") "" else "rect")
        }
        btn("lasso", LawUi.TEXT, "자유형으로 고르기: 올가미를 그려 둘러싼 표시를 한꺼번에 잡아요", curScope == "lasso") {
            doc.setScopeMode(if (curScope == "lasso") "" else "lasso")
        }
        hlHintTv.text = doc.hlHint()
    }

    /** 시험용: 도구 줄 단추 풍선말 차례(나눔선은 "|", 이름표는 글 그대로), 안내 글 */
    internal fun hlBarForTest(): Pair<List<String>, String> {
        val out = ArrayList<String>()
        for (i in 0 until hlBarRow.childCount) {
            val v = hlBarRow.getChildAt(i)
            out.add(when {
                v is TextView -> v.text.toString()
                v.tooltipText != null -> v.tooltipText.toString() + (if (!v.isEnabled) " [흐림]" else "") + (if (v.background != null) " [켜짐]" else "")
                else -> "|"
            })
        }
        return out to (if (hlBarBox.visibility == View.VISIBLE) hlHintTv.text.toString() else "")
    }

    internal fun hlBarButtonForTest(tip: String): View? {
        for (i in 0 until hlBarRow.childCount) {
            val v = hlBarRow.getChildAt(i)
            if (v.tooltipText?.toString() == tip) return v
        }
        return null
    }

    // ───────────────────────── 저장 자료 찾기(위 칸 아래 목록) ─────────────────────────

    /** 2글자 미만이거나 사건번호만 쓴 글이면 목록을 숨기고, 아니면 0.25초 뒤 기기에 저장된 판례·지난 질문을 찾아요. */
    private fun scheduleLocalSearch() {
        searchRunnable?.let { main.removeCallbacks(it) }
        val raw = searchEd.text.toString().trim()
        val p = TopQuery.parse(raw)
        if (raw.isEmpty() || raw.length < 2 || (p.no.isNotEmpty() && p.rest.isEmpty()) || !searchEd.hasFocus()) {
            searchSeq++
            hideSearchDropdown()
            return
        }
        val seq = ++searchSeq
        val r = Runnable {
            Thread({
                val res = LawApi.localSearch(raw)
                main.post {
                    if (seq != searchSeq || !searchEd.hasFocus()) return@post
                    renderSearchDropdown(raw, res)
                }
            }, "local-search").start()
        }
        searchRunnable = r
        main.postDelayed(r, 250L)
    }

    private fun hideSearchDropdown() {
        if (searchDropScroll.visibility != View.GONE) {
            searchDropScroll.visibility = View.GONE
        }
    }

    private fun markTokens(text: String, tokens: List<String>): CharSequence {
        if (tokens.isEmpty() || text.isEmpty()) return text
        val sb = SpannableStringBuilder(text)
        val low = text.lowercase(Locale.ROOT)
        for (tk in tokens) {
            if (tk.isEmpty()) continue
            var idx = 0
            while (idx < low.length) {
                val p = low.indexOf(tk, idx)
                if (p < 0) break
                val en = (p + tk.length).coerceAtMost(sb.length)
                sb.setSpan(BackgroundColorSpan(Color.parseColor("#FFF1A8")), p, en, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                idx = en
            }
        }
        return sb
    }

    private fun renderSearchDropdown(q: String, res: JSONObject) {
        val ctx = context
        searchDropBox.removeAllViews()
        val tokens = q.lowercase(Locale.ROOT).split(Py.WS_RUN).filter { it.isNotEmpty() }
        val cases = res.optJSONArray("cases") ?: JSONArray()
        val lqs = res.optJSONArray("lqs") ?: JSONArray()
        val padH = LawUi.dp(ctx, 14f)

        fun secHeader(left: String, right: String) {
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(padH, LawUi.dp(ctx, 6f), padH, LawUi.dp(ctx, 4f))
            }
            row.addView(TextView(ctx).apply {
                LawFonts.apply(this, 700)
                text = left
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                setTextColor(LawUi.SUBTLE)
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            if (right.isNotEmpty()) row.addView(TextView(ctx).apply {
                LawFonts.apply(this, 700)
                text = right
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                setTextColor(LawUi.SUBTLE)
            })
            searchDropBox.addView(row)
        }

        fun item(onClick: () -> Unit): LinearLayout {
            val box = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(padH, LawUi.dp(ctx, 8f), padH, LawUi.dp(ctx, 8f))
                isClickable = true
                setOnClickListener { onClick() }
            }
            searchDropBox.addView(box)
            searchDropBox.addView(View(ctx).apply { setBackgroundColor(Color.parseColor("#F2F4F8")) },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1))
            return box
        }

        fun snippet(box: LinearLayout, s: String) {
            if (s.isEmpty()) return
            box.addView(TextView(ctx).apply {
                LawFonts.apply(this, 400)
                text = markTokens(s, tokens)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setTextColor(LawUi.SUBTLE)
                setLineSpacing(0f, 1.18f)
                setPadding(0, LawUi.dp(ctx, 2f), 0, 0)
            })
        }

        if (cases.length() > 0) {
            secHeader("내 저장 판례 (${cases.length()}건)", "오프라인 즉시 검색")
            for (i in 0 until cases.length()) {
                val c = cases.optJSONObject(i) ?: continue
                val no = c.optString("no")
                val box = item {
                    hideSearchDropdown()
                    blurAddress()
                    goCase(Py.WS.replace(no, ""))
                }
                val t = SpannableStringBuilder()
                t.append(markTokens(no, tokens))
                val name = c.optString("name")
                if (name.isNotEmpty()) t.append("  ").append(markTokens(name, tokens))
                val tRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
                tRow.addView(TextView(ctx).apply {
                    LawFonts.apply(this, 600)
                    text = t
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                    setTextColor(LawUi.TEXT)
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { width = ViewGroup.LayoutParams.WRAP_CONTENT; weight = 0f })
                if (c.optString("source") == "ai") {
                    tRow.addView(TextView(ctx).apply {
                        LawFonts.apply(this, 600)
                        text = "AI 정리"
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
                        setTextColor(Color.parseColor("#1E4FD8"))
                        background = LawUi.roundBg(ctx, Color.parseColor("#EEF3FF"), 0, 6f)
                        setPadding(LawUi.dp(ctx, 6f), LawUi.dp(ctx, 1f), LawUi.dp(ctx, 6f), LawUi.dp(ctx, 1f))
                    }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = LawUi.dp(ctx, 6f) })
                }
                val date = c.optString("date")
                if (date.isNotEmpty()) {
                    tRow.addView(TextView(ctx).apply {
                        LawFonts.apply(this, 400)
                        text = date
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                        setTextColor(LawUi.SUBTLE)
                    }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = LawUi.dp(ctx, 6f) })
                }
                box.addView(tRow)
                snippet(box, c.optString("snippet"))
            }
        }
        if (lqs.length() > 0) {
            secHeader("지난 채팅 (${lqs.length()}건)", "")
            for (i in 0 until lqs.length()) {
                val l = lqs.optJSONObject(i) ?: continue
                val id = l.optString("id")
                val box = item {
                    hideSearchDropdown()
                    blurAddress()
                    openPastQuestion(id)
                }
                box.addView(TextView(ctx).apply {
                    LawFonts.apply(this, 600)
                    text = markTokens(l.optString("title"), tokens)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                    setTextColor(LawUi.TEXT)
                })
                snippet(box, l.optString("snippet"))
            }
        }
        if (cases.length() == 0 && lqs.length() == 0) {
            searchDropBox.addView(TextView(ctx).apply {
                LawFonts.apply(this, 400)
                text = "기기에 저장된 판례나 지난 채팅에서 일치하는 내용이 없어요."
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                setTextColor(LawUi.SUBTLE)
                setPadding(padH, LawUi.dp(ctx, 12f), padH, LawUi.dp(ctx, 12f))
            })
        }
        searchDropBox.addView(View(ctx).apply { setBackgroundColor(Color.parseColor("#ECEFF5")) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1))
        val foot = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(padH, LawUi.dp(ctx, 8f), padH, LawUi.dp(ctx, 4f))
        }
        foot.addView(TextView(ctx).apply {
            LawFonts.apply(this, 400)
            text = "저장 자료 검색은 오프라인·비용 0원이에요"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setTextColor(LawUi.SUBTLE)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = LawUi.dp(ctx, 8f) })
        foot.addView(TextView(ctx).apply {
            LawFonts.apply(this, 600)
            text = "새 AI 채팅으로 묻기"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setTextColor(Color.WHITE)
            background = LawUi.roundBg(ctx, Color.parseColor("#1E4FD8"), 0, 8f)
            setPadding(LawUi.dp(ctx, 14f), LawUi.dp(ctx, 7f), LawUi.dp(ctx, 14f), LawUi.dp(ctx, 7f))
            setOnClickListener {
                hideSearchDropdown()
                blurAddress()
                qGo(q)
            }
        })
        searchDropBox.addView(foot)
        searchDropScroll.visibility = View.VISIBLE
        searchDropScroll.scrollTo(0, 0)
        requestLayout()
    }

    // ───────────────────────── 왼쪽 판례·질문 목록 ─────────────────────────

    private fun buildSide() {
        val ctx = context
        sideCol.addView(sideList, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        // 의견 보내기는 목록 끝(목록이 짧으면 맨 아래)에 둬요
        sideCol.addView(View(ctx), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        buildFeedbackCard()
        sideCol.addView(fbBox, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = LawUi.dp(ctx, 12f)
        })
        sidePanel.addView(sideCol, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    private fun renderSide() {
        val seq = ++sideSeq
        Thread({
            val recent = try { LawApi.recentLoad() } catch (_: Throwable) { JSONArray() }
            val lqs = try { JSONArray().also { a -> for (c in Chats.list().take(15)) a.put(JSONObject().put("id", c.id).put("title", c.title).put("at", c.at.toLong())) } } catch (_: Throwable) { JSONArray() }
            main.post { if (seq == sideSeq) renderSideWith(recent, lqs) }
        }, "side-list").start()
    }

    private fun lqDate(at: Long): String {
        if (at <= 0L) return ""
        val c = Calendar.getInstance().apply { timeInMillis = at * 1000L }
        return String.format(Locale.ROOT, "%d. %d. %d. %02d:%02d", c.get(Calendar.YEAR), c.get(Calendar.MONTH) + 1,
            c.get(Calendar.DAY_OF_MONTH), c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE))
    }

    private fun sideHead(text: String, first: Boolean) {
        val ctx = context
        sideList.addView(TextView(ctx).apply {
            LawFonts.apply(this, 600)
            this.text = text
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(LawUi.SUBTLE)
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            setMargins(LawUi.dp(ctx, 6f), LawUi.dp(ctx, if (first) 6f else 14f), LawUi.dp(ctx, 6f), LawUi.dp(ctx, 6f))
        })
    }

    private fun sideItem(title: String, small: String, cur: Boolean = false, tip: String = "", onClick: (() -> Unit)?) {
        val ctx = context
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(LawUi.dp(ctx, 8f), LawUi.dp(ctx, 7f), LawUi.dp(ctx, 8f), LawUi.dp(ctx, 7f))
            background = if (cur) LawUi.roundBg(ctx, Color.WHITE, LawUi.STRONG_LINE, 6f, 1f) else LawUi.roundBg(ctx, Color.TRANSPARENT, 0, 6f)
            if (tip.isNotEmpty()) tooltipText = tip
            if (onClick != null) { isClickable = true; setOnClickListener { onClick() } }
        }
        box.addView(TextView(ctx).apply {
            LawFonts.apply(this, 500)
            text = title
            setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(13f))
            setTextColor(LawUi.TEXT)
            setLineSpacing(0f, 1.2f)
        })
        if (small.isNotEmpty()) box.addView(TextView(ctx).apply {
            LawFonts.apply(this, 400)
            text = small
            setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(11.5f))
            setTextColor(LawUi.SUBTLE)
            setLineSpacing(0f, 1.2f)
        })
        sideList.addView(box, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    private fun openFromSide(no: String) {
        goCase(Py.WS.replace(no, ""))
    }

    private fun renderSideWith(recent: JSONArray, lqs: JSONArray) {
        val ctx = context
        sideList.removeAllViews()
        var first = true
        val info = sideInfo
        val cur = info?.sideCurrent()
        if (cur != null && cur.first.isNotEmpty()) {
            sideHead("지금 보는 판례", true); first = false
            sideItem(cur.first, cur.second, cur = true, onClick = null)
            val cited = info.sideCited()
            if (cited.isNotEmpty()) {
                sideHead("참조한 판례 ${cited.size}건", false)
                for ((no, sub) in cited) sideItem(no, sub, tip = "이 판례 열기") { openFromSide(no) }
            }
        }
        if (recent.length() > 0) {
            val review = !AppEdition.isPublic && recentSort == "review"
            if (AppEdition.isPublic) recentSort = "recent"
            val nowSec = Py.now()
            val rows = ArrayList<JSONObject>()
            for (i in 0 until recent.length()) recent.optJSONObject(i)?.takeIf { it.optString("no").isNotEmpty() }?.let { rows.add(it) }
            val ordered: List<Pair<JSONObject, LawSet.FsrsScore?>> = if (review) {
                rows.map { it to LawSet.fsrsMetrics(it, nowSec) }.sortedByDescending { it.second!!.priority }
            } else rows.map { it to null }
            val many = ordered.size > 20
            val shown = if (many && !recentAll) ordered.take(20) else ordered
            sideHead("최근 본 판례", first); first = false
            if (!AppEdition.isPublic) {
                val sortRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
                fun sortBtn(label: String, key: String) = TextView(ctx).apply {
                    val on = recentSort == key
                    LawFonts.apply(this, if (on) 600 else 400)
                    text = label
                    gravity = Gravity.CENTER
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    setTextColor(if (on) Color.WHITE else LawUi.SUBTLE)
                    background = if (on) LawUi.roundBg(ctx, LawUi.ACCENT, LawUi.ACCENT, 7f, 1f) else LawUi.roundBg(ctx, Color.WHITE, LawUi.LINE, 7f, 1f)
                    setPadding(LawUi.dp(ctx, 6f), LawUi.dp(ctx, 5f), LawUi.dp(ctx, 6f), LawUi.dp(ctx, 5f))
                    setOnClickListener { recentSort = key; renderSideWith(recent, lqs) }
                }
                sortRow.addView(sortBtn("최근 순", "recent"), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = LawUi.dp(ctx, 4f) })
                sortRow.addView(sortBtn("복습 추천 순", "review"), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                sideList.addView(sortRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    setMargins(LawUi.dp(ctx, 4f), LawUi.dp(ctx, 4f), LawUi.dp(ctx, 4f), LawUi.dp(ctx, 8f))
                })
            }
            for ((o, m) in shown) {
                var sub = o.optString("name")
                if (m != null) {
                    val tags = ArrayList<String>()
                    tags.add(if (m.dtDays < 1.0) "오늘" else "${m.dtDays.toInt()}일 지남")
                    tags.add("기억률 ${Math.round(m.retention * 100)}%")
                    val a = o.optLong("asks", 0L)
                    val e = o.optLong("edits", 0L)
                    val g = o.optLong("exams", 0L)
                    if (a > 0) tags.add("질문 $a")
                    if (e > 0) tags.add("수정 $e")
                    if (!AppEdition.isPublic && g > 0) tags.add("기출 $g")
                    sub = (if (sub.isNotEmpty()) "$sub · " else "") + tags.joinToString(" · ")
                }
                val no = o.optString("no")
                sideItem(no, sub) { openFromSide(no) }
            }
            if (many) sideItem(if (recentAll) "접기" else "더 보기 (${ordered.size - 20}개 더)", "") {
                recentAll = !recentAll
                renderSideWith(recent, lqs)
            }
        }
        if (lqs.length() > 0) {
            sideHead("최근 채팅", first); first = false
            for (i in 0 until min(15, lqs.length())) {
                val c = lqs.optJSONObject(i) ?: continue
                val q = c.optString("first").ifEmpty { c.optString("title") }.ifEmpty { c.optString("q") }.trim().ifEmpty { "채팅" }
                val title = if (q.length > 28) q.take(28) + "…" else q
                val at = c.optLong("at", 0L)
                val n = c.optInt("n", 0)
                val small = lqDate(at) + if (n > 0) " · ${n}회" else ""
                val id = c.optString("id")
                sideItem(title, small) {
                    openPastQuestion(id)
                    if (!isWide()) closeDrawer()
                }
            }
        }
    }

    // ───────────────────────── 의견 보내기 ─────────────────────────

    private fun buildFeedbackCard() {
        val ctx = context
        fbBox.background = TopLine(Color.parseColor("#E5E8EB"), LawUi.dp(ctx, 1f))
        fbBox.addView(TextView(ctx).apply {
            LawFonts.apply(this, 700)
            text = "의견 보내기"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setTextColor(LawUi.TEXT)
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = LawUi.dp(ctx, 6f) })

        fbBox.addView(TextView(ctx).apply {
            LawFonts.apply(this, 400)
            text = LawPrompts.FB_GUIDE_TEXT
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setTextColor(Color.parseColor("#3B424D"))
            setLineSpacing(0f, 1.3f)
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = LawUi.dp(ctx, 6f) })

        val infoRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        infoRow.addView(TextView(ctx).apply {
            LawFonts.apply(this, 400)
            text = "아래 텍스트만 MuDawn에 전달됩니다."
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setTextColor(LawUi.SUBTLE)
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = LawUi.dp(ctx, 4f) })
        fbInfoToggle = TextView(ctx).apply {
            LawFonts.apply(this, 400)
            text = SpannableStringBuilder("전송 원리").apply { setSpan(UnderlineSpan(), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setTextColor(LawUi.ACCENT)
            setOnClickListener {
                LawSet.FeedbackState.infoOpen = !LawSet.FeedbackState.infoOpen
                LawSet.FeedbackState.notifyAll()
            }
        }
        infoRow.addView(fbInfoToggle)
        fbBox.addView(infoRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = LawUi.dp(ctx, 6f) })

        fbInfoTxt = TextView(ctx).apply {
            LawFonts.apply(this, 400)
            text = "입력하신 글과 앱 버전만 보내기 버튼을 누를 때 HTTPS로 전송됩니다. 공부 기록, PDF 파일, API 키 등 다른 정보는 전송되지 않습니다."
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setTextColor(Color.parseColor("#444C56"))
            setLineSpacing(0f, 1.3f)
            background = LawUi.roundBg(ctx, Color.parseColor("#F7F9FC"), Color.parseColor("#E5E8EB"), 8f, 1f)
            setPadding(LawUi.dp(ctx, 8f), LawUi.dp(ctx, 6f), LawUi.dp(ctx, 8f), LawUi.dp(ctx, 6f))
            visibility = View.GONE
        }
        fbBox.addView(fbInfoTxt, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = LawUi.dp(ctx, 6f) })

        fbBodyEd = EditText(ctx).apply {
            LawFonts.apply(this, 400)
            tag = "drawer_feedback_body"
            hint = "원하는 기능이나 불편한 점을 적어 주십시오."
            setHintTextColor(LawUi.SUBTLE)
            setTextColor(LawUi.TEXT)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setLineSpacing(0f, 1.25f)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            isSingleLine = false
            minHeight = LawUi.dp(ctx, 76f)
            gravity = Gravity.TOP or Gravity.START
            background = LawUi.roundBg(ctx, Color.WHITE, Color.parseColor("#E5E8EB"), 8f, 1f)
            setPadding(LawUi.dp(ctx, 8f), LawUi.dp(ctx, 7f), LawUi.dp(ctx, 8f), LawUi.dp(ctx, 7f))
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    if (fbSyncing) return
                    LawSet.FeedbackState.body = s?.toString().orEmpty()
                    LawSet.FeedbackState.notifyAll("side")
                }
            })
        }
        fbBox.addView(fbBodyEd, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        fbEmailToggle = TextView(ctx).apply {
            LawFonts.apply(this, 400)
            text = "▸ 답장 받을 이메일 (비워도 됨)"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setTextColor(LawUi.SUBTLE)
            setPadding(0, LawUi.dp(ctx, 4f), 0, LawUi.dp(ctx, 4f))
            setOnClickListener {
                LawSet.FeedbackState.emailOpen = !LawSet.FeedbackState.emailOpen
                LawSet.FeedbackState.notifyAll()
                if (LawSet.FeedbackState.emailOpen) main.post { fbEmailEd.requestFocus() }
            }
        }
        fbBox.addView(fbEmailToggle, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = LawUi.dp(ctx, 4f) })

        fbEmailWrap = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
        fbEmailEd = EditText(ctx).apply {
            LawFonts.apply(this, 400)
            hint = "예: name@example.com"
            setHintTextColor(LawUi.SUBTLE)
            setTextColor(LawUi.TEXT)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
            isSingleLine = true
            background = LawUi.roundBg(ctx, Color.WHITE, Color.parseColor("#E5E8EB"), 8f, 1f)
            setPadding(LawUi.dp(ctx, 8f), LawUi.dp(ctx, 6f), LawUi.dp(ctx, 8f), LawUi.dp(ctx, 6f))
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    if (fbSyncing) return
                    LawSet.FeedbackState.email = s?.toString().orEmpty()
                    LawSet.FeedbackState.notifyAll("side")
                }
            })
        }
        fbEmailWrap.addView(fbEmailEd)
        fbBox.addView(fbEmailWrap, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = LawUi.dp(ctx, 4f) })

        fbSendBtn = LawUi.pillBtn(ctx, "보내기", primary = true, padH = 10f, padV = 6f) { submitFeedback() }.apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
        }
        fbBox.addView(fbSendBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = LawUi.dp(ctx, 8f)
        })

        fbResTv = TextView(ctx).apply {
            LawFonts.apply(this, 400)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setLineSpacing(0f, 1.25f)
            setPadding(LawUi.dp(ctx, 8f), LawUi.dp(ctx, 6f), LawUi.dp(ctx, 8f), LawUi.dp(ctx, 6f))
            visibility = View.GONE
        }
        fbBox.addView(fbResTv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = LawUi.dp(ctx, 8f) })

        fbBox.addView(TextView(ctx).apply {
            LawFonts.apply(this, 400)
            text = "이 글은 만든 사람에게 바로 전달됩니다."
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setTextColor(LawUi.SUBTLE)
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = LawUi.dp(ctx, 6f) })
        syncFeedbackFromState()
    }

    private fun submitFeedback() {
        val st = LawSet.FeedbackState
        if (st.sending) return
        if (st.body.isBlank()) {
            toast("원하는 기능이나 불편한 점을 먼저 적어 주십시오.")
            fbBodyEd.requestFocus()
            return
        }
        st.submit()
    }

    private fun syncFeedbackFromState() {
        val st = LawSet.FeedbackState
        fbSyncing = true
        try {
            if (fbBodyEd.text.toString() != st.body) fbBodyEd.setText(st.body)
            if (fbEmailEd.text.toString() != st.email) fbEmailEd.setText(st.email)
            fbEmailWrap.visibility = if (st.emailOpen) View.VISIBLE else View.GONE
            fbEmailToggle.text = (if (st.emailOpen) "▾ " else "▸ ") + "답장 받을 이메일 (비워도 됨)"
            fbInfoTxt.visibility = if (st.infoOpen) View.VISIBLE else View.GONE
            fbSendBtn.text = if (st.sending) "보내는 중..." else "보내기"
            fbSendBtn.isEnabled = !st.sending
            fbResTv.text = st.resText
            fbResTv.visibility = if (st.resText.isNotEmpty()) View.VISIBLE else View.GONE
            if (st.resErr) {
                fbResTv.setTextColor(Color.parseColor("#B42318"))
                fbResTv.background = LawUi.roundBg(context, Color.parseColor("#FEF4F4"), Color.parseColor("#F3C5C5"), 8f, 1f)
            } else {
                fbResTv.setTextColor(LawUi.TEXT)
                fbResTv.background = LawUi.roundBg(context, Color.parseColor("#F2F7FE"), Color.parseColor("#C9DCF7"), 8f, 1f)
            }
            // 보낸 뒤 잘 갔으면 아래쪽 알림으로도 알려요
            if (fbWasSending && !st.sending && !st.resErr && st.resText.isNotEmpty() && isShown) toast(st.resText)
            fbWasSending = st.sending
        } finally {
            fbSyncing = false
        }
    }

    /** 의견 보내기 칸 위쪽 가는 선 */
    private class TopLine(private val line: Int, private val w: Int) : android.graphics.drawable.Drawable() {
        private val p = Paint().apply { color = line }
        override fun draw(c: Canvas) {
            val b = bounds
            c.drawRect(b.left.toFloat(), b.top.toFloat(), b.right.toFloat(), (b.top + w).toFloat(), p)
        }
        override fun setAlpha(alpha: Int) {}
        override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) {}
        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = android.graphics.PixelFormat.TRANSLUCENT
    }
}

/** 빨간 밑줄 단추 색(판결문에 그어지는 빨간 밑줄과 같은 색) */
private val HL_UL_COL = Color.parseColor("#E0322B")
/** 판례 키워드 단추 밑줄 색(판결문의 판례 키워드 밑줄과 같은 색) */
private val HL_KEY_COL = Color.parseColor("#7A2E0E")
