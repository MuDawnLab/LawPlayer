package com.lovemyshelf.noteplayer

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** 내용만큼 넓어지되 cap을 넘지 않는 가로 스크롤(좁은 화면에서도 탭 자리가 남게) */
private class CapScroll(ctx: Context) : HorizontalScrollView(ctx) {
    var cap = 0
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        var ws = widthMeasureSpec
        if (cap > 0) {
            val size = MeasureSpec.getSize(ws)
            if (MeasureSpec.getMode(ws) == MeasureSpec.UNSPECIFIED || size > cap) ws = MeasureSpec.makeMeasureSpec(cap, MeasureSpec.AT_MOST)
        }
        super.onMeasure(ws, heightMeasureSpec)
    }
}

/** 첫 줄(탭 줄): 탭이 많으면 탭만 옆으로 밀어 보고, 탭 추가 +와 알림, ⋮는 늘 보이게 */
private class TabLine(ctx: Context) : LinearLayout(ctx) {
    var scroll: CapScroll? = null
    /** avail(줄 안 폭)을 받아 탭 말고 이 줄에 늘 둘 것의 폭 */
    var reserve: (Int) -> Int = { 0 }
    var onWidth: (Int) -> Unit = {}
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val avail = MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight
        if (avail > 0) {
            onWidth(avail)
            scroll?.let { it.cap = max(1, avail - reserve(avail)) }
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }
}

class MainActivity : Activity(), DocSession.Listener, PdfDocView.Host {

    companion object {
        private const val REQ_OPEN = 11
        private const val REQ_IMAGE = 12
        private const val REQ_WEBFILE = 13
        /** 자료 보내기·받기: PC QR 찍기, 파일로 내보내기, 파일에서 받기 */
        private const val REQ_XFER_SHOT = 14
        private const val REQ_XFER_OUT = 15
        private const val REQ_XFER_IN = 16
        private const val REQ_MYREF = 17
        private val BAR_BG = Color.rgb(246, 246, 248)
        private val TEXT_DARK = Color.rgb(34, 34, 40)
        private val TEXT_GRAY = Color.rgb(110, 110, 120)
        private val ACCENT = Color.rgb(30, 79, 216)
        /** 펜 도구를 모아 두는 옅은 둥근 띠 */
        private val PILL_BG = Color.rgb(234, 235, 241)
    }

    private inner class Tab(val uri: Uri, var name: String, var pos: FloatArray) {
        var session: DocSession? = null
        var view: PdfDocView? = null
        lateinit var chip: LinearLayout
        lateinit var label: TextView
    }

    private val dp by lazy { resources.displayMetrics.density }
    private fun px(v: Float) = (v * dp).roundToInt()

    private lateinit var root: LinearLayout
    /** 위쪽 두 줄: 첫 줄 탭, 둘째 줄 쪽 번호·펜 도구('판례' 탭에서는 숨김) */
    private lateinit var tabLine: TabLine
    private lateinit var toolLine: LinearLayout
    private lateinit var tabsScroll: CapScroll
    private lateinit var tabsRow: LinearLayout
    private lateinit var plusBtn: IconButton
    private lateinit var tabGap: View
    private lateinit var moreBtn: IconButton
    /** 파일 탭 이름의 최대 폭(한 줄에 다 들어가면 자르지 않게 줄 폭에 맞춰요) */
    private var labelMax = 0
    private lateinit var selBar: LinearLayout
    private lateinit var splitBtn: TextView
    private lateinit var statusView: TextView
    private lateinit var pageBtn: TextView
    private lateinit var drawerBtn: TextView
    private lateinit var bmBtn: TextView
    private lateinit var cropBtn: TextView
    private lateinit var undoBtn: IconButton
    private lateinit var redoBtn: IconButton
    private lateinit var splitContainer: LinearLayout
    private lateinit var content: FrameLayout
    private lateinit var splitHandle: View
    private lateinit var webHost: FrameLayout
    private var pdfDrawer: View? = null
    private var cropPanel: View? = null
    private lateinit var emptyView: LinearLayout
    private val toolButtons = HashMap<ToolType, IconButton>()
    private lateinit var toolScroll: CapScroll
    private lateinit var bandBar: LinearLayout
    /** 형광펜 뗀 직후 왼쪽 끝 세로 6색 바 / 범위 선택 왼쪽 끝 세로 6색·지우기 바 */
    private lateinit var sideBar: LinearLayout
    private var sideMode = ""   // "", "hl", "sel"
    private var sideAnnot: Annot? = null
    private val sideTmp = android.graphics.RectF()

    // 형광펜·밑줄 단추
    private lateinit var marks: MutableList<MarkTool>
    private var markId = ""
    private lateinit var markRow: LinearLayout
    private val markButtons = HashMap<String, IconButton>()

    // 손가락으로 누른 띠
    private var band: Annot? = null

    // 판례보기 탭 목록: [0]은 기본 탭(homeWeb), 나머지는 판례 번호·법리·법률 질문으로 연 추가 탭
    private val webTabs = ArrayList<WebTab>()
    private lateinit var homeWeb: WebTab
    /** 보고 있는 판례보기 탭(PDF를 보고 있으면 null) */
    private var webCur: WebTab? = null
    private val webOn: Boolean get() = webCur != null
    private val probeTick = object : Runnable {
        override fun run() { if (!Guard.isOff(Guard.PC) && AppSet.aiWhere == "pc") Pc.probeSoon(); root.postDelayed(this, 30_000) }
    }
    private val pcListener: () -> Unit = { runOnUiThread { updateWaitBar() } }
    private val gptListener: (String) -> Unit = { msg -> runOnUiThread { if (msg.isNotEmpty()) showStatus(msg); gptWelcome() } }
    private var limitShownAt = 0L
    /** 노트앱이 뒤에 있을 때 실패한 AI 묻기의 글(앞에 오면 노란 줄에 보여요) */
    private var failWaiting: String? = null
    private var webFileCb: ValueCallback<Array<Uri>>? = null
    private var webShot: Uri? = null   // '사진 찍기'로 갔을 때 카메라 앱이 쓸 자리(앱 캐시)
    private var xferShot: Uri? = null   // [PC QR 찍기]로 갔을 때 카메라 앱이 쓸 자리(앱 캐시)
    @Volatile private var xferBusy = false
    /** 태블릿 미리 준비: 화면 없는 판례보기(?prep=1). PPrep이 켜고 꺼요. */
    private var prepWeb: WebView? = null
    private var prepBridge: WebBridge? = null

    private val tabs = ArrayList<Tab>()
    private var active = -1
    override var tool = ToolType.PEN
        private set
    private lateinit var styles: HashMap<ToolType, ToolStyle>
    private var imeBottom = 0

    // 열린 글상자
    private class TextEdit(val view: PdfDocView, val page: Int, val existing: Annot?, val x: Float, val y: Float,
                           val fontSize: Float, val color: Int, val edit: EditText)
    private var textEdit: TextEdit? = null

    // 열린 메모
    private class NoteOpen(val view: PdfDocView, val annot: Annot, val isNew: Boolean, val card: View, val edit: EditText)
    private var noteOpen: NoteOpen? = null

    private var viewer: View? = null
    private var popup: PopupWindow? = null
    private var backCb: Any? = null
    private val hideStatus = Runnable { statusView.visibility = View.GONE }

    /** 보고 있는 PDF 탭(분할 보기 중이거나 PDF 단일 보기일 때) */
    private val activeTab: Tab? get() = if (webOn && !AppSet.splitMode) null else tabs.getOrNull(active)
    private val activeView: PdfDocView? get() = activeTab?.view

    // ───────────────────────── 시작 ─────────────────────────

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        PDFBoxResourceLoader.init(applicationContext)
        AppSet.init(this)
        // 확장 기능 초기화는 개별 예외 격리(Guard)로 감싸 실패 시 해당 기능만 비활성화합니다.
        Guard.run(Guard.KEYS) { Keys.init(this) }
        Guard.run(Guard.PANRYE) { Panrye.init(this) }
        Guard.run(Guard.PC) { Pc.listeners.add(pcListener) }
        Guard.run(Guard.GPT) { ChatGpt.listeners.add(gptListener) }
        Guard.run(Guard.AI) { AiCall.onLimit = { m -> runOnUiThread { showGptLimit(m) } } }
        // 두 번 해 봐도 끊긴 AI 묻기는 노란 줄에 실제 오류 글로(뒤에 있었으면 앞에 올 때 보여요)
        Guard.run(Guard.AI) { AiCall.onFail = { m -> runOnUiThread { if (AppFront.on && !isFinishing) showStatus(m) else failWaiting = m } } }
        // 처음 AI를 물을 때 알림 권한을 한 번만 물어요(거절해도 묻기는 그대로 해요)
        Guard.run(Guard.AI) { AiBusy.askPerm = { runOnUiThread { askNotifOnce() } } }
        styles = ToolPrefs.load(this)
        marks = MarkPrefs.load(this)
        val ui = getSharedPreferences("ui", MODE_PRIVATE)
        val savedTool = ui.getString("tool", ToolType.PEN.name) ?: ToolType.PEN.name
        markId = ui.getString("mark", "") ?: ""
        tool = if (savedTool.startsWith("HL_")) {
            // 레거시 주황·분홍 형광펜 버튼 마이그레이션
            markId = marks.firstOrNull { !it.underline }?.id ?: ""
            ToolType.MARK
        } else try { ToolType.valueOf(savedTool) } catch (e: Exception) { ToolType.PEN }
        if (tool == ToolType.IMAGE) tool = ToolType.PEN
        if (marks.none { it.id == markId }) markId = marks.firstOrNull()?.id ?: ""
        if (tool == ToolType.MARK && marks.isEmpty()) tool = ToolType.PEN
        buildUi()
        setupInsets()
        Guard.attach { m -> runOnUiThread { if (!isFinishing) showStatus(m) } }
        // 태블릿 미리 준비: 할 판례가 있으면 PPrep이 화면 없는 판례보기를 켜요. 남은 줄은 이어서 해요.
        Guard.run(Guard.PANRYE) { PPrep.attach { on -> runOnUiThread { setPrepWeb(on) } }; PPrep.resume() }
        restoreSession()
        updateToolButtons()
        updateBars()
    }

    private fun setupInsets() {
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)
            root.setOnApplyWindowInsetsListener { v, ins ->
                val sys = ins.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                val ime = ins.getInsets(WindowInsets.Type.ime())
                imeBottom = max(0, ime.bottom - sys.bottom)
                v.setPadding(sys.left, sys.top, sys.right, max(sys.bottom, ime.bottom))
                v.post { keepEditorsVisible() }
                WindowInsets.CONSUMED
            }
        } else {
            @Suppress("DEPRECATION")
            root.systemUiVisibility = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
            root.setOnApplyWindowInsetsListener { v, ins ->
                @Suppress("DEPRECATION")
                v.setPadding(ins.systemWindowInsetLeft, ins.systemWindowInsetTop, ins.systemWindowInsetRight, ins.systemWindowInsetBottom)
                v.post { keepEditorsVisible() }
                @Suppress("DEPRECATION")
                ins.consumeSystemWindowInsets()
            }
        }
    }

    private fun buildUi() {
        root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(BAR_BG) }

        // 첫 줄: 탭('판례', 파일 탭들, 탭 추가 +)과 알림. '판례' 탭에서도 늘 보여요.
        tabLine = TabLine(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(BAR_BG)
        }
        tabsRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        tabsScroll = CapScroll(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(tabsRow, ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
        tabLine.addView(tabsScroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT))

        selBar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; visibility = View.GONE }
        tabLine.addView(selBar, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        makeWebChip()

        // 탭 추가 +: 마지막 탭 바로 뒤(탭이 줄보다 많으면 줄 오른쪽 끝)
        plusBtn = IconButton(this, IconButton.Icon.PLUS).apply {
            contentDescription = "PDF 열기"; tooltipText = "PDF 열기"
            setOnClickListener { pickPdf() }
        }
        tabLine.addView(plusBtn, LinearLayout.LayoutParams(px(40f), ViewGroup.LayoutParams.MATCH_PARENT))
        tabGap = View(this)
        tabLine.addView(tabGap, LinearLayout.LayoutParams(0, 1, 1f))

        // 앱 내 좌우 분할 보기 토글 버튼 (왼쪽 PDF + 오른쪽 AI·판례·조문)
        splitBtn = TextView(this).apply {
            text = "나란히"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            gravity = Gravity.CENTER
            setPadding(px(10f), 0, px(10f), 0)
            contentDescription = "나란히 보기"
            tooltipText = "왼쪽 PDF와 오른쪽 AI·판례·조문을 나란히 봅니다"
            setOnClickListener { toggleSplitMode() }
        }
        val spLp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, px(30f))
        spLp.leftMargin = px(4f); spLp.rightMargin = px(4f)
        tabLine.addView(splitBtn, spLp)

        statusView = TextView(this).apply {
            setTextColor(TEXT_DARK)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setPadding(px(8f), 0, px(8f), 0)
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            background = GradientDrawable().apply { setColor(Color.rgb(255, 243, 205)); cornerRadius = 6 * dp }
            setOnClickListener { visibility = View.GONE }
        }
        val stLp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, px(34f))
        stLp.leftMargin = px(4f); stLp.rightMargin = px(4f)
        tabLine.addView(statusView, stLp)
        tabLine.scroll = tabsScroll
        tabLine.reserve = { avail ->
            var r = if (plusBtn.visibility == View.GONE) 0 else px(40f)
            r += px(64f) // 나란히 버튼
            if (moreBtn.parent === tabLine) r += px(40f)
            if (statusView.visibility == View.VISIBLE) {
                statusView.measure(View.MeasureSpec.makeMeasureSpec(avail, View.MeasureSpec.AT_MOST),
                    View.MeasureSpec.makeMeasureSpec(px(34f), View.MeasureSpec.EXACTLY))
                r += statusView.measuredWidth + px(8f)
            }
            r
        }
        tabLine.onWidth = { avail -> fitLabels(avail) }
        root.addView(tabLine, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(38f)))

        // 둘째 줄: 쪽 번호, 펜 도구(옅은 둥근 띠 안), AI ▾ … 오른쪽 끝에 되돌리기·다시 하기·⋮
        toolLine = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(BAR_BG)
        }
        // 쪽 번호·펜 도구·AI: 좁은 화면이면 옆으로 밀어서 봐요
        val toolsBox = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        toolScroll = CapScroll(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(toolsBox, ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
        toolLine.addView(toolScroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT))
        toolLine.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        toolLine.addOnLayoutChangeListener { _, l, _, r, _, _, _, _, _ ->
            val c = max(px(120f), (r - l) - px(124f))
            if (c != toolScroll.cap) { toolScroll.cap = c; toolScroll.post { toolScroll.requestLayout() } }
        }

        pageBtn = TextView(this).apply {
            setTextColor(TEXT_DARK)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            gravity = Gravity.CENTER
            setPadding(px(10f), 0, px(8f), 0)
            contentDescription = "쪽 이동"; tooltipText = "쪽 이동"
            setOnClickListener { askPage() }
        }
        toolsBox.addView(pageBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT))

        // 왼쪽 서랍([목차]) · 책갈피([☆/★]) · 여백 자르기([여백])
        drawerBtn = TextView(this).apply {
            text = "목차"
            setTextColor(TEXT_DARK)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            gravity = Gravity.CENTER
            setPadding(px(8f), 0, px(8f), 0)
            contentDescription = "목차·형광펜·메모·책갈피 서랍"
            tooltipText = "목차 · 형광펜 · 메모 · 책갈피"
            setOnClickListener { togglePdfDrawer() }
        }
        toolsBox.addView(drawerBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT))

        bmBtn = TextView(this).apply {
            text = "☆"
            setTextColor(TEXT_GRAY)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            gravity = Gravity.CENTER
            setPadding(px(6f), 0, px(6f), 0)
            contentDescription = "현재 쪽 책갈피"
            tooltipText = "현재 쪽 책갈피 추가/해제"
            setOnClickListener { toggleCurrentBookmark() }
        }
        toolsBox.addView(bmBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT))

        cropBtn = TextView(this).apply {
            text = "여백"
            setTextColor(TEXT_DARK)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            gravity = Gravity.CENTER
            setPadding(px(8f), 0, px(8f), 0)
            contentDescription = "홀·짝 여백 자르기 및 왼쪽 여백 확장"
            tooltipText = "홀·짝 여백 자르기 · 왼쪽 첨부 여백 늘리기"
            setOnClickListener { toggleCropPanel() }
        }
        toolsBox.addView(cropBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT))

        val pill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(6f), 0, px(6f), 0)
            background = InsetDrawable(GradientDrawable().apply { setColor(PILL_BG); cornerRadius = 18 * dp }, 0, px(2f), 0, px(2f))
        }
        toolsBox.addView(pill, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT).apply { leftMargin = px(2f) })

        val iconOf = mapOf(
            ToolType.HAND to IconButton.Icon.HAND,
            ToolType.PEN to IconButton.Icon.PEN,
            ToolType.ERASER to IconButton.Icon.ERASER,
            ToolType.SELECT to IconButton.Icon.SELECT,
            ToolType.TEXT to IconButton.Icon.TEXT,
            ToolType.NOTE to IconButton.Icon.NOTE,
            ToolType.IMAGE to IconButton.Icon.IMAGE
        )
        for (t in ToolType.values()) {
            if (t == ToolType.MARK) {
                // 형광펜·밑줄 단추들(늘리고 뺄 수 있어요)
                markRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
                pill.addView(markRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT))
                continue
            }
            val b = IconButton(this, iconOf[t]!!).apply {
                contentDescription = t.label
                tooltipText = if (t == ToolType.HAND) "손 모양: S펜으로 넘기고 누르기만 해요" else t.label
                hasMenu = hasSettings(t)
                setOnClickListener { onToolClick(t, this) }
            }
            toolButtons[t] = b
            pill.addView(b, LinearLayout.LayoutParams(px(40f), ViewGroup.LayoutParams.MATCH_PARENT))
        }
        rebuildMarks()
        val aiBtn = TextView(this).apply {
            text = "AI ▾"
            setTextColor(TEXT_DARK)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            gravity = Gravity.CENTER
            setPadding(px(8f), 0, px(8f), 0)
            contentDescription = "AI"
            tooltipText = "AI: PDF 읽기와 AI 형광펜"
        }
        aiBtn.setOnClickListener { openAiMenu(aiBtn) }
        toolsBox.addView(aiBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT).apply { leftMargin = px(4f) })
        undoBtn = IconButton(this, IconButton.Icon.UNDO).apply {
            contentDescription = "되돌리기"; tooltipText = "되돌리기"
            setOnClickListener { doUndo(true) }
        }
        redoBtn = IconButton(this, IconButton.Icon.REDO).apply {
            contentDescription = "다시 하기"; tooltipText = "다시 하기"
            setOnClickListener { doUndo(false) }
        }
        toolLine.addView(undoBtn, LinearLayout.LayoutParams(px(40f), ViewGroup.LayoutParams.MATCH_PARENT))
        toolLine.addView(redoBtn, LinearLayout.LayoutParams(px(40f), ViewGroup.LayoutParams.MATCH_PARENT))
        // 설정 및 설명: 둘째 줄 오른쪽 끝. AI(판례보기) 탭에서는 화면 안의 [⚙ 설정 및 설명] 버튼 하나로 통일하고 숨겨요.
        moreBtn = IconButton(this, IconButton.Icon.MORE).apply {
            contentDescription = "설정 및 설명"; tooltipText = "설정 및 설명"
        }
        moreBtn.setOnClickListener { openUnifiedSettings("pdf") }
        toolLine.addView(moreBtn, LinearLayout.LayoutParams(px(40f), ViewGroup.LayoutParams.MATCH_PARENT))

        root.addView(toolLine, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(40f)))
        root.addView(View(this).apply { setBackgroundColor(Color.rgb(222, 222, 228)) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, max(1, px(0.7f))))

        content = FrameLayout(this).apply { setBackgroundColor(Color.rgb(232, 232, 235)) }
        emptyView = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.WHITE)
            addView(TextView(this@MainActivity).apply {
                text = "필기할 PDF를 열어 주세요."
                setTextColor(TEXT_DARK); setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
                gravity = Gravity.CENTER
            })
            addView(TextView(this@MainActivity).apply {
                text = "PDF 열기"
                setTextColor(Color.WHITE); setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                setPadding(px(28f), px(12f), px(28f), px(12f))
                background = GradientDrawable().apply { setColor(ACCENT); cornerRadius = 10 * dp }
                setOnClickListener { pickPdf() }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = px(18f) })
            addView(TextView(this@MainActivity).apply {
                text = "손가락으로는 넘기고 키우고, S펜으로 써요. 손 모양을 고르면 S펜도 손가락처럼 넘겨요.\n" +
                    "펜·지우개·글상자·메모는 한 번 더 누르면, 형광펜·밑줄은 길게 누르면 설정이 열려요."
                setTextColor(TEXT_GRAY); setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                gravity = Gravity.CENTER
                setPadding(px(24f), 0, px(24f), 0)
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = px(22f) })
        }
        content.addView(emptyView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        // 손가락으로 누른 띠 바로 위에 뜨는 작은 줄(네 갈래, 지우기)
        bandBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(4f), 0, px(2f), 0)
            background = GradientDrawable().apply { setColor(Color.WHITE); cornerRadius = 10 * dp; setStroke(max(1, px(1f)), Color.rgb(205, 210, 225)) }
            elevation = 6 * dp
            visibility = View.GONE
            isClickable = true
        }
        content.addView(bandBar, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, px(42f)))
        // 왼쪽 끝 세로 6색(+지우기) 바
        sideBar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(px(5f), px(6f), px(5f), px(6f))
            background = GradientDrawable().apply { setColor(Color.WHITE); cornerRadius = 12 * dp; setStroke(max(1, px(1f)), Color.rgb(205, 210, 225)) }
            elevation = 6 * dp
            visibility = View.GONE
            isClickable = true
        }
        content.addView(sideBar, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        content.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> keepEditorsVisible() }

        // 좌우 분할 컨테이너 (왼쪽 content[PDF] + 가운데 드래그 막대 8dp + 오른쪽 webHost[AI·판례·조문])
        splitContainer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(Color.rgb(222, 222, 228))
        }
        splitHandle = View(this).apply {
            setBackgroundColor(Color.rgb(214, 218, 228))
            visibility = View.GONE
            contentDescription = "분할 폭 조절 막대"
            var lastTapMs = 0L
            setOnTouchListener { _, ev ->
                when (ev.actionMasked) {
                    android.view.MotionEvent.ACTION_DOWN -> {
                        val now = android.os.SystemClock.uptimeMillis()
                        if (now - lastTapMs < 320L) {
                            AppSet.splitRatio = 0.50f
                            applySplitLayout()
                            lastTapMs = 0L
                        } else {
                            lastTapMs = now
                        }
                        true
                    }
                    android.view.MotionEvent.ACTION_MOVE -> {
                        val total = splitContainer.width
                        if (total > px(160f)) {
                            val loc = IntArray(2)
                            splitContainer.getLocationOnScreen(loc)
                            val relX = ev.rawX - loc[0]
                            AppSet.splitRatio = (relX / total).coerceIn(0.20f, 0.80f)
                            applySplitLayout()
                        }
                        true
                    }
                    else -> true
                }
            }
        }
        webHost = FrameLayout(this).apply {
            setBackgroundColor(Color.WHITE)
            visibility = View.GONE
        }
        splitContainer.addView(content, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        splitContainer.addView(splitHandle, LinearLayout.LayoutParams(px(8f), ViewGroup.LayoutParams.MATCH_PARENT))
        splitContainer.addView(webHost, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        root.addView(splitContainer, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
    }

    private fun hasSettings(t: ToolType) = t == ToolType.PEN || t == ToolType.ERASER || t == ToolType.TEXT || t == ToolType.NOTE || t == ToolType.SELECT

    // ───────────────────────── 탭 ─────────────────────────

    private fun makeChip(t: Tab) {
        val chip = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(10f), 0, px(2f), 0)
        }
        val label = TextView(this).apply {
            text = t.name
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.MIDDLE
            if (labelMax > 0) maxWidth = labelMax
        }
        val close = TextView(this).apply {
            text = "×"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            setTextColor(TEXT_GRAY)
            gravity = Gravity.CENTER
            contentDescription = "탭 닫기"
            setOnClickListener { closeTab(tabs.indexOf(t)) }
        }
        chip.addView(label, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        chip.addView(close, LinearLayout.LayoutParams(px(30f), ViewGroup.LayoutParams.MATCH_PARENT))
        chip.setOnClickListener { activate(tabs.indexOf(t)) }
        t.chip = chip
        t.label = label
        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, px(34f))
        lp.leftMargin = px(3f)
        tabsRow.addView(chip, lp)
    }

    /** 파일 탭 이름은 첫 줄에 다 들어가면 자르지 않고, 줄보다 길 때만 가운데를 줄여요 */
    private fun fitLabels(avail: Int) {
        val m = max(px(120f), avail - px(160f))
        if (m == labelMax) return
        labelMax = m
        for (t in tabs) t.label.maxWidth = m
    }

    /** AI·판례보기 단독 탭에서는 중복 ⋮ 버튼을 숨기고, PDF 탭(또는 나란히 보기)에서는 둘째 줄 끝에 보여요 */
    private fun placeMore() {
        moreBtn.visibility = if (webOn && !AppSet.splitMode) View.GONE else View.VISIBLE
        if (moreBtn.parent === toolLine) return
        (moreBtn.parent as? ViewGroup)?.removeView(moreBtn)
        toolLine.addView(moreBtn, LinearLayout.LayoutParams(px(40f), ViewGroup.LayoutParams.MATCH_PARENT))
    }

    private fun makeWebChip() {
        val chip = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(12f), 0, px(12f), 0)
            contentDescription = "AI"
        }
        val label = TextView(this).apply {
            text = "AI"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            isSingleLine = true
        }
        chip.addView(label, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val wt = WebTab(true, "home", "AI", "")
        wt.chip = chip
        wt.label = label
        homeWeb = wt
        webTabs.add(wt)
        chip.setOnClickListener { wt.retPdf = null; wt.retWeb = null; showWebTab(wt) }
        tabsRow.addView(chip, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, px(34f)).apply { leftMargin = px(3f) })
    }

    private fun chipBg(on: Boolean) = GradientDrawable().apply {
        cornerRadius = 7 * dp
        setColor(if (on) Color.WHITE else Color.TRANSPARENT)
        if (on) setStroke(max(1, px(1f)), Color.rgb(205, 210, 225))
    }

    private fun styleChips() {
        val split = AppSet.splitMode
        for (w in webTabs) {
            val on = w === webCur
            w.chip.background = chipBg(on)
            w.label.setTextColor(if (on) TEXT_DARK else TEXT_GRAY)
            w.label.typeface = if (on) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        }
        for ((i, t) in tabs.withIndex()) {
            val on = (split || !webOn) && i == active
            t.chip.background = chipBg(on)
            t.label.setTextColor(if (on) TEXT_DARK else TEXT_GRAY)
            t.label.typeface = if (on) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        }
    }

    private fun openTab(uri: Uri, pos: FloatArray? = null, activateIt: Boolean = true): Tab {
        tabs.firstOrNull { it.uri == uri }?.let { if (activateIt) activate(tabs.indexOf(it)); return it }
        val name = displayNameOf(uri)
        val t = Tab(uri, name, pos ?: floatArrayOf(0f, 0f, 1f, 0f, if (AppSet.paged) 1f else 0f, if (AppSet.paged && AppSet.fitPage) 2f else 1f))
        tabs.add(t)
        makeChip(t)
        if (activateIt) activate(tabs.size - 1) else styleChips()
        return t
    }

    private fun displayNameOf(uri: Uri): String {
        try {
            contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0)?.let { if (it.isNotBlank()) return it }
            }
        } catch (e: Exception) { }
        return uri.lastPathSegment?.substringAfterLast('/') ?: "PDF"
    }

    private fun activate(i: Int) {
        if (i !in tabs.indices) return
        commitEditors()
        closePopup()
        closePdfDrawer()
        closeCropPanel()
        if (webOn && !AppSet.splitMode) hideWebTab()
        val prev = tabs.getOrNull(active)
        if (prev != null && active != i) {
            prev.view?.let { v ->
                v.clearSelection()
                v.setBand(null)
                prev.pos = v.position()
                v.visibility = View.GONE
                v.release()
            }
        }
        active = i
        val t = tabs[i]
        val s = t.session
        if (s == null) {
            val ns = DocSession(this, t.uri, this)
            t.session = ns
            ns.open()
        } else {
            t.view?.let { it.visibility = View.VISIBLE; it.invalidate() }
            s.readOnlyReason?.let { showStatus(it) }
        }
        styleChips()
        t.chip.post { tabsScroll.smoothScrollTo(max(0, t.chip.left - px(40f)), 0) }
        updateBars()
        saveSession()
    }

    // ───────────────────────── 판례보기 다중 탭 ─────────────────────────

    /**
     * 판례보기 화면 하나(WebView 하나). 처음 볼 때 만들어요.
     * kind: home(늘 있는 '판례' 탭) · case(판례 번호로 연 탭) · lone(이 법리만 정리) · law(법률 질문)
     * hash: 되살릴 주소 뒤쪽("#사건번호", "#law?conv=…" 등. 판례보기 주소는 늘 지금 설정의 주소예요)
     */
    private inner class WebTab(val main: Boolean, var kind: String, var name: String, var hash: String) {
        var box: FrameLayout? = null
        var web: WebView? = null
        var err: View? = null
        var wait: View? = null
        var bridge: WebBridge? = null
        var failed = false
        var ready = false
        /** 이 탭의 '이 법리만 정리'(앱을 다시 켜면 이것으로 다시 열어요. 판례보기에 저장된 정리를 보여 줘요) */
        var lone: LoneReq? = null
        /** 다 불러오면 할 '이 법리만 정리' */
        var pendingLone: LoneReq? = null
        /** 다 불러오면 열 '설정 및 설명' 목차 */
        var pendingSetTab: String? = null
        /** 뒤로 가기로 돌아갈 곳(이 탭을 연 PDF 탭이나 판례보기 탭)과, 그때의 방문 기록 자리 */
        var retPdf: Tab? = null
        var retWeb: WebTab? = null
        var jumpIdx = -1
        /** 지금 보는 사건번호(case·lone) */
        var caseNo = ""
        /** 위 줄 [법률 질문]으로 연 탭(다시 누르면 이 탭으로 와요) */
        var lawMain = false
        var paused = false
        lateinit var chip: LinearLayout
        lateinit var label: TextView
    }

    /** 이 법리만 정리: 판례 번호, 고른 글, 그 글이 있던 문장, 어디서 고른 글인지, 선택 화면 이미지 키 */
    private class LoneReq(val no: String, val text: String, val ctx: String, val from: String, val imgKey: String = "")

    private fun webUrl(wt: WebTab) = AppSet.base() + wt.hash

    private fun showWebTab(wt: WebTab) {
        commitEditors()
        closePopup()
        hideSideBar()
        if (webCur === wt && wt.box != null) {
            updateBars()
            return
        }
        val prev = webCur
        val cur = if (prev == null && !AppSet.splitMode) tabs.getOrNull(active) else null
        cur?.view?.let { v ->
            v.clearSelection()
            v.setBand(null)
            cur.pos = v.position()
            v.visibility = View.GONE
            v.release()
        }
        webCur = wt
        ensureWeb(wt)
        if (wt.box == null) {
            // 판례 탭 화면을 만들지 못했어요: 앱을 끄지 않고 보던 곳으로 돌아가요
            webCur = prev
            if (prev == null) cur?.view?.let { it.visibility = View.VISIBLE; it.invalidate() }
            styleChips()
            updateBars()
            updateBack()
            saveSession()
            return
        }
        if (prev != null) pauseWeb(prev)
        resumeWeb(wt)
        wt.box?.bringToFront()
        styleChips()
        wt.chip.post { tabsScroll.smoothScrollTo(max(0, wt.chip.left - px(40f)), 0) }
        updateBars()
        updateBack()
        saveSession()
    }

    private fun hideWebTab() {
        val wt = webCur ?: return
        webCur = null
        pauseWeb(wt)
        wt.box?.visibility = View.GONE
        updateBack()
    }

    /** 안 보는 판례보기 탭은 멈춰 둬요(화면 그리기·움직임. 하던 AI 묻기는 이어져요). 다시 보면 움직여요. */
    private fun pauseWeb(wt: WebTab) {
        if (wt.paused) return
        wt.paused = true
        try { wt.web?.onPause() } catch (e: Throwable) { }
    }

    private fun resumeWeb(wt: WebTab) {
        if (!wt.paused) return
        wt.paused = false
        try { wt.web?.onResume() } catch (e: Throwable) { }
        // 기다리던 AI 묻기를 곧바로 다시 보게 해요(숨어 있는 동안 화면의 타이머가 늦게 돌 수 있어요). 끝난 답이면 바로 그려요.
        try { wt.web?.evaluateJavascript("window.__npWake&&window.__npWake()", null) } catch (e: Throwable) { }
    }

    /** 새 판례보기 탭(탭 줄 끝에 붙어요. 새 줄은 만들지 않아요) */
    private fun newWebTab(kind: String, name: String, hash: String): WebTab {
        val wt = WebTab(false, kind, name, hash)
        webTabs.add(wt)
        makeWebTabChip(wt)
        return wt
    }

    private fun makeWebTabChip(wt: WebTab) {
        val chip = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(10f), 0, px(2f), 0)
        }
        val label = TextView(this).apply {
            text = wt.name
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            maxWidth = px(200f)
        }
        val close = TextView(this).apply {
            text = "×"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            setTextColor(TEXT_GRAY)
            gravity = Gravity.CENTER
            contentDescription = "탭 닫기"
            setOnClickListener { closeWebTab(wt) }
        }
        chip.addView(label, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        chip.addView(close, LinearLayout.LayoutParams(px(30f), ViewGroup.LayoutParams.MATCH_PARENT))
        chip.setOnClickListener { wt.retPdf = null; wt.retWeb = null; showWebTab(wt) }
        wt.chip = chip
        wt.label = label
        tabsRow.addView(chip, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, px(34f)).apply { leftMargin = px(3f) })
    }

    private fun setWebName(wt: WebTab, n: String) {
        if (wt.main || n.isBlank() || n == wt.name) return
        wt.name = n
        wt.label.text = n
    }

    private fun closeWebTab(wt: WebTab) {
        if (wt.main || wt !in webTabs) return
        commitEditors()
        closePopup()
        val wasCur = webCur === wt
        webTabs.remove(wt)
        tabsRow.removeView(wt.chip)
        wt.box?.let { webHost.removeView(it) }
        try { wt.web?.stopLoading(); wt.web?.destroy() } catch (e: Throwable) { }
        try { wt.bridge?.close() } catch (e: Throwable) { }
        wt.web = null; wt.box = null; wt.bridge = null; wt.err = null; wt.wait = null
        for (o in webTabs) if (o.retWeb === wt) o.retWeb = null
        if (wasCur) {
            webCur = null
            val p = wt.retPdf?.takeIf { it in tabs }
            val w = wt.retWeb?.takeIf { it in webTabs }
            when {
                p != null -> activate(tabs.indexOf(p))
                w != null -> showWebTab(w)
                active in tabs.indices -> activate(active)
                else -> showWebTab(homeWeb)
            }
        }
        styleChips()
        updateBars()
        updateBack()
        saveSession()
    }

    /** 판례 번호로 연 탭 가운데 지금 그 판례를 보고 있는 것 */
    private fun caseTabFor(no: String): WebTab? = webTabs.firstOrNull { !it.main && it.kind == "case" && it.caseNo == no }

    private fun ensureWeb(wt: WebTab) {
        if (wt.box != null) return
        var made: FrameLayout? = null
        try {
            made = FrameLayout(this).apply { setBackgroundColor(Color.WHITE) }
            buildWeb(wt, made)
        } catch (e: Throwable) {
            // WebView를 만들지 못하면(시스템 WebView를 고치는 중 등) 앱을 끄지 않고 알려요
            Crash.caught(Guard.WEB, e)
            try { wt.web?.destroy() } catch (x: Throwable) { }
            try { wt.bridge?.close() } catch (x: Throwable) { }
            made?.let { try { webHost.removeView(it) } catch (x: Throwable) { } }
            wt.web = null; wt.bridge = null; wt.box = null; wt.err = null; wt.wait = null
            showStatus("판례 탭 화면을 만들지 못했어요. 태블릿의 'Android System WebView'를 업데이트한 뒤 다시 눌러 주세요.")
        }
    }

    private fun buildWeb(wt: WebTab, box: FrameLayout) {
        val w = WebView(this)
        w.settings.javaScriptEnabled = true
        w.settings.domStorageEnabled = true
        w.settings.allowFileAccess = false
        w.settings.allowContentAccess = true
        val br = WebBridge(
            this, w,
            onOpenTab = { hash, title -> openFromPage(wt, hash, title) },
            onXfer = { kind -> xferStart(kind) },
            onGetAppSet = { appSetJson() },
            onSetAppSet = { k, v -> applyAppSet(k, v) },
            onAppAction = { act -> runAppAction(act) },
            onPickMyRef = { btnId -> pickMyRefFiles(btnId, wt) }
        )
        wt.bridge = br
        w.addJavascriptInterface(br, "NP")
        w.webViewClient = object : WebViewClient() {
            // 판례보기 화면(/)과 그림(/api/lawimg)은 앱이 내줘요(PC가 꺼져 있어도 열리게). fetch는 화면 안의 작은 스크립트가 NP로 넘겨요.
            override fun shouldInterceptRequest(view: WebView, req: WebResourceRequest): WebResourceResponse? = br.intercept(req)

            override fun shouldOverrideUrlLoading(view: WebView, req: WebResourceRequest): Boolean {
                val u = req.url
                val scheme = u.scheme?.lowercase(Locale.US) ?: ""
                if (scheme == "blob" || scheme == "data" || scheme == "about" || scheme == "javascript") return false
                val home = Uri.parse(AppSet.base())
                if ((scheme == "http" || scheme == "https") && u.host.equals(home.host, true)) return false
                // 판례보기 밖의 주소는 태블릿 브라우저로 열어요
                try { startActivity(Intent(Intent.ACTION_VIEW, u).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (e: Exception) { }
                return true
            }

            override fun onPageStarted(view: WebView, url: String?, favicon: android.graphics.Bitmap?) {
                wt.failed = false
                wt.ready = false
            }

            override fun onPageFinished(view: WebView, url: String?) {
                if (!wt.failed) wt.err?.visibility = View.GONE
                wt.ready = !wt.failed
                val pl = wt.pendingLone
                if (pl != null && wt.ready) { wt.pendingLone = null; goLone(view, pl) }
                val ps = wt.pendingSetTab
                if (ps != null && wt.ready) {
                    wt.pendingSetTab = null
                    view.evaluateJavascript("window.__openSettingsTab&&window.__openSettingsTab(${JSONObject.quote(ps)})", null)
                }
            }

            override fun onReceivedError(view: WebView, req: WebResourceRequest, err: WebResourceError) {
                if (req.isForMainFrame) { wt.failed = true; wt.ready = false; wt.err?.visibility = View.VISIBLE }
            }

            override fun onReceivedHttpError(view: WebView, req: WebResourceRequest, res: WebResourceResponse) {
                if (req.isForMainFrame && res.statusCode >= 500) { wt.failed = true; wt.ready = false; wt.err?.visibility = View.VISIBLE }
            }

            override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
                trackUrl(wt, url)
                updateBack()
            }
        }
        w.webChromeClient = object : WebChromeClient() {
            // 판례보기의 [그림]: 파일·사진 고르기, 그리고 바로 사진 찍기
            override fun onShowFileChooser(view: WebView, cb: ValueCallback<Array<Uri>>, params: FileChooserParams): Boolean {
                webFileCb?.onReceiveValue(null)
                webFileCb = cb
                webShot = null
                val i = try { params.createIntent() } catch (e: Exception) {
                    Intent(Intent.ACTION_GET_CONTENT).apply { type = "*/*"; addCategory(Intent.CATEGORY_OPENABLE) }
                }
                if (params.mode == FileChooserParams.MODE_OPEN_MULTIPLE) i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                // 그림을 받는 칸이면 '사진 찍기'도 함께 보여 줘요(책을 찍어 바로 물을 수 있게).
                // 새 권한은 받지 않아요. 사진은 앱 캐시에만 두고, 갤러리에는 남기지 않아요.
                val acc = params.acceptTypes?.filter { it.isNotBlank() } ?: emptyList()
                val wantsImage = acc.isEmpty() || acc.any { it.startsWith("image/") || it == "*/*" }
                val cam = if (wantsImage) shotIntent() else null
                val go = if (cam == null) i else Intent.createChooser(i, "그림 고르기").apply {
                    putExtra(Intent.EXTRA_INITIAL_INTENTS, arrayOf(cam))
                }
                return try {
                    startActivityForResult(go, REQ_WEBFILE)
                    true
                } catch (e: Exception) {
                    webFileCb = null
                    webShot = null
                    cb.onReceiveValue(null)
                    showStatus("파일 고르는 화면을 열지 못했어요.")
                    true
                }
            }

            // 법률 질문 탭의 이름은 화면이 정한 이름(첫 질문 앞부분)이에요
            override fun onReceivedTitle(view: WebView, title: String?) {
                val t = title?.trim() ?: return
                if (wt.kind == "law" && t.isNotEmpty() && !t.contains("://")) setWebName(wt, t)
            }
        }
        box.addView(w, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        val err = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.rgb(255, 243, 205))
            setPadding(px(12f), 0, px(4f), 0)
            visibility = View.GONE
            isClickable = true
        }
        err.addView(TextView(this).apply {
            text = "판례보기를 열지 못했어요. [다시]를 눌러 주세요."
            setTextColor(TEXT_DARK); setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            // 화면을 나눠 볼 때처럼 좁으면 두 줄로(뒤가 잘리지 않게)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        err.addView(smallButton("다시") { wt.failed = false; err.visibility = View.GONE; w.loadUrl(webUrl(wt)) })
        err.minimumHeight = px(40f)
        err.setPadding(px(12f), px(4f), px(4f), px(4f))
        box.addView(err, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP))
        // 'PC 통해서'에서 PC에 닿지 못할 때: 실패로 끝내지 않고 기다려요. 그동안 위에 한 줄로 알려요.
        val wait = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.rgb(232, 240, 254))
            setPadding(px(12f), px(4f), px(4f), px(4f))
            minimumHeight = px(40f)
            visibility = View.GONE
            isClickable = true
        }
        wait.addView(TextView(this).apply {
            text = "PC 기다리는 중이에요. PC의 판례보기에 닿으면 이어서 해요."
            setTextColor(TEXT_DARK); setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        wait.addView(smallButton("태블릿에서 바로") {
            AppSet.aiWhere = "tablet"
            updateWaitBar()
            showStatus("'PC 통해서 묻기'를 껐어요. 이제 태블릿에서 바로 물어요. ⋮ 설정 ▸ 자세히에서 다시 켤 수 있어요.")
        })
        box.addView(wait, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP))
        wt.wait = wait
        webHost.addView(box, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        wt.box = box
        wt.web = w
        wt.err = err
        wt.paused = false
        w.loadUrl(webUrl(wt))
        updateWaitBar()
    }

    /** 화면 주소가 바뀌면(판례를 옮기거나 법률 질문이 대화 번호를 받으면) 탭 이름과 되살릴 자리를 맞춰요 */
    private fun trackUrl(wt: WebTab, url: String?) {
        val u = url ?: return
        if (!u.startsWith("http")) return
        val i = u.indexOf('#')
        val frag = if (i >= 0) u.substring(i) else ""
        if (frag == wt.hash) return
        wt.hash = frag
        if (!wt.main) when {
            frag.startsWith("#law") -> wt.kind = "law"
            frag.startsWith("#lone") -> {}
            frag.startsWith("#art") -> wt.kind = "art"
            frag.startsWith("#rule") -> wt.kind = "rule"
            frag.startsWith("#paper") -> wt.kind = "paper"
            frag.length > 1 -> {
                val no = Uri.decode(frag.substring(1)).replace(Regex("\\s"), "")
                // 이 법리만 정리 탭은 그 판례에 있는 동안 이름을 그대로 둬요
                if (!(wt.kind == "lone" && no == wt.caseNo)) { wt.kind = "case"; wt.lone = null; setWebName(wt, no) }
                wt.caseNo = no
            }
        }
        saveSession()
    }

    /**
     * 판례보기 화면이 새 탭을 열 때(NP.openTab): 답 속 판례 번호·이 법리만 정리·법률 질문. 보던 탭은 그대로예요.
     * 위 줄 [법률 질문](#law)은 이미 연 법률 질문 탭이 있으면 그 탭으로 가요. 뒤로 가기는 연 탭으로 돌아가요.
     */
    private fun openFromPage(src: WebTab, hash: String, title: String) {
        if (src !in webTabs) return
        val wt: WebTab = when {
            hash == "#law" -> webTabs.firstOrNull { !it.main && it.lawMain }
                ?: newWebTab("law", title.ifBlank { "법률 질문" }, hash).also { it.lawMain = true }
            hash.startsWith("#law") -> newWebTab("law", title.ifBlank { "새 질문" }, hash)
            // 조문 탭·법리 탭은 같은 주소면 연 탭으로, 종이 묶음 탭은 하나만
            hash.startsWith("#art") -> webTabs.firstOrNull { !it.main && it.kind == "art" && it.hash == hash }
                ?: newWebTab("art", title.ifBlank { "조문" }, hash)
            hash.startsWith("#rule") -> webTabs.firstOrNull { !it.main && it.kind == "rule" && it.hash == hash }
                ?: newWebTab("rule", title.ifBlank { "법리" }, hash)
            hash.startsWith("#paper") -> webTabs.firstOrNull { !it.main && it.kind == "paper" }
                ?: newWebTab("paper", title.ifBlank { "종이 묶음" }, "#paper")
            hash.startsWith("#lone") -> newWebTab("lone", title.ifBlank { "이 법리만" }, hash).also {
                val q = try { Uri.parse("np://x/?" + hash.substringAfter('?', "")) } catch (e: Exception) { null }
                fun qp(k: String) = (try { q?.getQueryParameter(k) } catch (e: Exception) { null }) ?: ""
                it.caseNo = qp("no").replace(Regex("\\s"), "")
                it.lone = LoneReq(it.caseNo, qp("t"), qp("c"), qp("f").ifEmpty { "책 PDF" })
            }
            else -> {
                val no = Uri.decode(hash.substring(1)).replace(Regex("\\s"), "")
                if (no.isEmpty()) return
                caseTabFor(no) ?: newWebTab("case", title.ifBlank { no }, "#" + Uri.encode(no)).also { it.caseNo = no }
            }
        }
        if (wt === src) return
        wt.retWeb = src
        wt.retPdf = null
        wt.jumpIdx = wt.web?.copyBackForwardList()?.currentIndex ?: -1
        if (wt.failed) { wt.failed = false; wt.err?.visibility = View.GONE; wt.web?.loadUrl(webUrl(wt)) }
        showWebTab(wt)
    }

    // ───────────────────────── PDF의 판례 번호 ─────────────────────────

    /** 판례 번호를 손가락으로 눌렀을 때(미리보기 카드 또는 바로 새 탭) */
    override fun openCase(v: PdfDocView, no: String) {
        if (AppSet.markTapMode == "preview") showMarkPreviewDialog(v, no, "", "")
        else openCaseDirect(v, no)
    }

    /** 판례 번호를 새 판례 탭(분할 보기 중이면 오른쪽 판)에서 바로 열어요. */
    private fun openCaseDirect(v: PdfDocView, no: String) {
        val back = tabs.getOrNull(active)?.takeIf { it.view === v && (AppSet.splitMode || !webOn) } ?: return
        val n = no.replace(Regex("\\s"), "")
        if (n.isEmpty()) return
        val wt = caseTabFor(n) ?: newWebTab("case", n, "#" + Uri.encode(n)).also { it.caseNo = n }
        wt.retPdf = back
        wt.retWeb = null
        wt.jumpIdx = wt.web?.copyBackForwardList()?.currentIndex ?: -1
        if (wt.failed) { wt.failed = false; wt.err?.visibility = View.GONE; wt.web?.loadUrl(webUrl(wt)) }
        showWebTab(wt)
        updateBack()
    }

    // ───────────────────────── 이 법리만 정리 ─────────────────────────

    /**
     * 고른 형광펜·밑줄 띠의 글과 그 쪽의 판례 번호를 판례 탭에 넘겨, 판례보기가 그 판례를 열고 그 법리만 정리해요.
     * 글은 글자 층에서, 글자 층이 없는 쪽(스캔한 책)은 AI가 그 쪽을 읽을 때(읽기·긋기) 받은 글(PC에 남은 답)에서 찾아요.
     * 판례 번호는 고른 글 안에 있으면 그것, 없으면 이 쪽 번호 가운데 띠에 가장 가까운 것이에요.
     */
    private fun loneFrom(list: List<Annot>, rule: Boolean = false) {
        val v = activeView ?: return
        val picked = list.filter { it.kind == Kind.HIGHLIGHT || it.kind == Kind.UNDERLINE }
        if (picked.isEmpty()) return
        val p = picked[0].page   // 여러 쪽을 골랐으면 첫 쪽만
        val marks = ArrayList<LoneMark>()
        val bounds = android.graphics.RectF()
        for (a in picked) if (a.page == p) for (q in a.quads) {
            val r = Annot.quadRect(q, android.graphics.RectF())
            marks.add(LoneMark(r, a.kind == Kind.UNDERLINE))
            if (bounds.isEmpty) bounds.set(r) else bounds.union(r)
        }
        if (marks.isEmpty()) return
        val imgKey = if (AppSet.pdfSendImg && !bounds.isEmpty) v.cropSelectionImage(p, bounds)?.let { WebBridge.putImg(it) } ?: "" else ""
        val ses = v.session
        val shown = ses.cases?.marks(p)?.filter { !it.art } ?: emptyList()   // 화면에 표시한 판례 번호(AI가 읽은 것 포함. 조문은 빼요)
        showStatus("고른 곳의 글을 읽는 중이에요.")
        ses.onDoc({ st -> val layer = st.textLayer(p); LoneText.Found(LoneText.fromLayer(layer, marks), LoneText.layerCases(layer)) }) { f ->
            val cands = (f?.cases ?: emptyList()) + shown
            val text = f?.text ?: ""
            val ai = ses.aiMarker
            if (text.isNotBlank() || ai == null) { sendLone(v, LoneText.pickCase(text, cands, marks), text, rule, imgKey); return@onDoc }
            ai.readMarks(p, marks) { t -> sendLone(v, LoneText.pickCase(t, cands, marks), t, rule, imgKey) }
        }
    }

    private fun sendLone(v: PdfDocView, no: String, text: String, rule: Boolean = false, imgKey: String = "") {
        if (rule) {
            if (text.isBlank() && imgKey.isEmpty()) {
                showStatus(if (AppSet.aiReadScan || AppSet.aiPaint) "고른 곳의 글을 읽지 못했어요. 스캔한 쪽은 AI가 그 쪽을 읽은 뒤에 다시 눌러 주세요."
                    else "고른 곳의 글을 읽지 못했어요. 스캔한 쪽은 AI ▾의 '글자 고를 수 없는 PDF'를 켜야 읽어요.")
                return
            }
            openRule(v, no, text.ifBlank { "(화면 이미지)" }, imgKey)
            return
        }
        if (no.isEmpty() && text.isBlank() && imgKey.isEmpty()) {
            showStatus(if (AppSet.aiReadScan || AppSet.aiPaint) "고른 곳의 글을 읽지 못했고 이 쪽에서 사건번호도 찾지 못했어요. 스캔한 쪽은 AI가 그 쪽을 읽은 뒤에 다시 눌러 주세요."
                else "고른 곳의 글을 읽지 못했고 이 쪽에서 사건번호도 찾지 못했어요. 스캔한 쪽은 AI ▾의 '글자 고를 수 없는 PDF'를 켜야 읽어요.")
            return
        }
        openLone(v, no, text.ifBlank { "(화면 이미지)" }, imgKey)
    }

    /** 새 탭('사건번호 · 이 법리만')을 열고 판례보기의 appLone(번호, 글)을 불러요. 뒤로 가기를 누르면 보던 PDF 쪽으로 돌아와요(판례 번호 누르기와 같아요). */
    private fun openLone(v: PdfDocView, no: String, text: String, imgKey: String = "") {
        val back = tabs.getOrNull(active)?.takeIf { it.view === v && (AppSet.splitMode || !webOn) } ?: return
        val n = no.replace(Regex("\\s"), "")
        val wt = newWebTab("lone", if (n.isNotEmpty()) "$n · 이 법리만" else "이 법리만", if (n.isNotEmpty()) "#" + Uri.encode(n) else "")
        wt.caseNo = n
        wt.lone = LoneReq(n, text, "", "책 PDF", imgKey)
        wt.pendingLone = wt.lone   // 화면을 다 불러오면 해요
        wt.retPdf = back
        wt.jumpIdx = -1
        showWebTab(wt)
        updateBack()
    }

    /** 법리 탭(#rule): 고른 글의 법리 설명·대표 판례·사실관계와 적용. AI 답을 그대로 보여요. 뒤로 가기를 누르면 보던 PDF 쪽으로 돌아와요. */
    private fun openRule(v: PdfDocView, no: String, text: String, imgKey: String = "") {
        val back = tabs.getOrNull(active)?.takeIf { it.view === v && (AppSet.splitMode || !webOn) } ?: return
        val t = text.replace(Regex("\\s+"), " ").trim().take(3000)
        val n = no.replace(Regex("\\s"), "")
        val hash = "#rule?t=" + Uri.encode(t) + (if (n.isNotEmpty()) "&no=" + Uri.encode(n) else "") + "&f=" + Uri.encode(back.name) + (if (imgKey.isNotEmpty()) "&img=" + Uri.encode(imgKey) else "")
        val wt = webTabs.firstOrNull { !it.main && it.kind == "rule" && it.hash == hash }
            ?: newWebTab("rule", "법리 · " + (if (t.length > 14) t.take(14) + "…" else t), hash)
        wt.retPdf = back
        wt.retWeb = null
        wt.jumpIdx = wt.web?.copyBackForwardList()?.currentIndex ?: -1
        if (wt.failed) { wt.failed = false; wt.err?.visibility = View.GONE; wt.web?.loadUrl(webUrl(wt)) }
        showWebTab(wt)
        updateBack()
    }

    /** 판례보기 화면의 appLone(번호, 글). PC의 판례보기가 예전 것이라 그 함수가 없으면 판례만 열어요. */
    private fun goLone(w: WebView, l: LoneReq) {
        val no = l.no
        // 뒤 인자(문장, 어디서, "first", imgKey)는 판례보기가 써요: 이 탭의 방문 기록에 칸을 더 만들지 않아요.
        // 같은 글·문장이면 판례보기가 저장해 둔 정리를 먼저 찾아 보여 줘요(다시 묻지 않아요).
        w.evaluateJavascript("(function(){try{if(typeof appLone==='function'){appLone(" + JSONObject.quote(no) + "," + JSONObject.quote(l.text) + "," + JSONObject.quote(l.ctx) + "," + JSONObject.quote(l.from) + ",\"first\"," + JSONObject.quote(l.imgKey) + ");return 1}}catch(e){}return 0})()") { r ->
            if (r != "1" && no.isNotEmpty()) w.evaluateJavascript("(function(){try{if(typeof go==='function'){go(" + JSONObject.quote(no) + ",\"first\");return 1}}catch(e){}return 0})()", null)
        }
    }

    private fun copyText(text: String, what: String) {
        try {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
            cm.setPrimaryClip(android.content.ClipData.newPlainText(what, text))
            showStatus("복사했어요")
        } catch (e: Exception) {
            showStatus("복사하지 못했어요.")
        }
    }

    /** 누른 자리 곁에 뜨는 작은 메뉴. sx·sy는 v 안의 자리 */
    private fun showMenuAt(v: View, sx: Float, sy: Float, items: List<Pair<String, () -> Unit>>) {
        closePopup()
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(14f), px(4f), px(14f), px(4f))
            background = GradientDrawable().apply { setColor(Color.WHITE); cornerRadius = 12 * dp; setStroke(max(1, px(1f)), Color.rgb(220, 220, 228)) }
        }
        val pw = PopupWindow(box, ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, true)
        for ((label, act) in items) box.addView(menuItem(label) { pw.dismiss(); act() }.apply { minWidth = px(160f) })
        pw.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        pw.isOutsideTouchable = true
        pw.elevation = 8 * dp
        pw.setOnDismissListener { if (popup === pw) popup = null }
        box.measure(View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        val loc = IntArray(2)
        v.getLocationInWindow(loc)
        val rw = root.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
        val rh = root.height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
        val x = (loc[0] + sx.toInt() - box.measuredWidth / 2).coerceIn(px(8f), max(px(8f), rw - box.measuredWidth - px(8f)))
        var y = loc[1] + sy.toInt() + px(12f)
        if (y + box.measuredHeight > rh - px(8f)) y = loc[1] + sy.toInt() - box.measuredHeight - px(12f)
        popup = pw
        pw.showAtLocation(v, Gravity.NO_GRAVITY, x, max(px(8f), y))
    }

    /** 판례 번호·조문을 길게 누르면: [새 탭에서 보기][복사] */
    override fun markMenu(v: PdfDocView, m: CaseMark, sx: Float, sy: Float) {
        if (v !== activeView || (webOn && !AppSet.splitMode)) return
        if (m.art) showMenuAt(v, sx, sy, listOf(
            "이 조문 새 탭에서 보기" to { openArtDirect(v, m.law, m.jo) },
            "복사" to { copyText(m.label, "조문") }))
        else showMenuAt(v, sx, sy, listOf(
            "새 탭에서 보기" to { openCaseDirect(v, m.no) },
            "복사" to { copyText(m.no, "판례 번호") }))
    }

    /** 조문을 손가락으로 눌렀을 때(미리보기 카드 또는 바로 새 탭) */
    override fun openArt(v: PdfDocView, law: String, jo: String) {
        if (AppSet.markTapMode == "preview") showMarkPreviewDialog(v, "", law, jo)
        else openArtDirect(v, law, jo)
    }

    /** 조문을 조문 탭(#art, 분할 보기 중이면 오른쪽 판)에서 바로 열어요. */
    private fun openArtDirect(v: PdfDocView, law: String, jo: String) {
        val back = tabs.getOrNull(active)?.takeIf { it.view === v && (AppSet.splitMode || !webOn) } ?: return
        if (law.isBlank() || !Regex("\\d{6}").matches(jo)) return
        val hash = "#art?law=" + Uri.encode(law) + "&jo=" + jo
        val wt = webTabs.firstOrNull { !it.main && it.kind == "art" && it.hash == hash } ?: newWebTab("art", ArtNo.label(law, jo), hash)
        wt.retPdf = back
        wt.retWeb = null
        wt.jumpIdx = wt.web?.copyBackForwardList()?.currentIndex ?: -1
        if (wt.failed) { wt.failed = false; wt.err?.visibility = View.GONE; wt.web?.loadUrl(webUrl(wt)) }
        showWebTab(wt)
        updateBack()
    }

    /** 형광펜·밑줄 띠를 길게 누르면: [이 법리 새 탭에서 보기][이 법리만 정리] */
    override fun bandMenu(v: PdfDocView, a: Annot, sx: Float, sy: Float) {
        if (v !== activeView || (webOn && !AppSet.splitMode)) return
        showMenuAt(v, sx, sy, listOf(
            "이 법리 새 탭에서 보기" to { loneFrom(listOf(a), true) },
            "이 법리만 정리" to { loneFrom(listOf(a)) }))
    }

    /** PDF 일반 글자 꾹 누르기 — 글자 층 우선, 없으면 스캔 PDF의 AI 읽은 줄 사용 */
    override fun textLongPress(v: PdfDocView, page: Int, px: Float, py: Float, sx: Float, sy: Float) {
        if (v !== activeView || (webOn && !AppSet.splitMode)) return
        v.session.onDoc({ st -> st.textLayer(page) }) { layer ->
            if (v !== activeView || (webOn && !AppSet.splitMode)) return@onDoc
            if (layer != null && layer.text.isNotEmpty()) {
                selectSentenceFromLayer(v, page, layer, px, py)
                return@onDoc
            }
            val ai = v.session.aiMarker
            if (ai == null) {
                showStatus("스캔한 쪽은 AI가 읽은 뒤에 길게 눌러 고를 수 있어요.")
                return@onDoc
            }
            ai.readLayer(page) { aiLayer, hasCache ->
                if (v !== activeView || (webOn && !AppSet.splitMode)) return@readLayer
                if (aiLayer != null && aiLayer.text.isNotEmpty()) {
                    selectSentenceFromLayer(v, page, aiLayer, px, py)
                } else if (!hasCache) {
                    showStatus("스캔한 쪽은 AI가 읽은 뒤에 길게 눌러 고를 수 있어요.")
                }
            }
        }
    }

    /** 누른 자리의 그 한 줄(2단 문서면 터치한 단 안으로 제한)을 깔끔하게 먼저 잡고, 양 끝 손잡이로 위아래 줄을 조절해요. */
    private fun selectSentenceFromLayer(v: PdfDocView, page: Int, layer: PdfStore.TextLayer, px: Float, py: Float) {
        val t = layer.text
        val b = layer.boxes
        val pageW = v.session.pages.getOrNull(page)?.w ?: 0f
        val splitX = ColumnDetector.detectFromBoxes(b, t, pageW)
        val hasCol = !splitX.isNaN()
        val touchLeft = px < splitX
        fun inTouchedCol(l: Float, r: Float): Boolean {
            if (!hasCol) return true
            val cx = (l + r) * 0.5f
            return if (touchLeft) cx < splitX else cx >= splitX
        }
        val tol = 10f
        var hit = -1
        var bd = Float.MAX_VALUE
        for (i in t.indices) {
            if (i * 4 + 3 >= b.size) break
            val l = b[i * 4]; val top = b[i * 4 + 1]; val r = b[i * 4 + 2]; val bt = b[i * 4 + 3]
            if (l.isNaN() || r <= l || bt <= top || t[i].isWhitespace()) continue
            if (!inTouchedCol(l, r)) continue
            if (px < l - tol || px > r + tol || py < top - tol || py > bt + tol) continue
            val dx = when { px < l -> l - px; px > r -> px - r; else -> 0f }
            val dy = when { py < top -> top - py; py > bt -> py - bt; else -> 0f }
            val d = dx + dy
            if (d < bd) { bd = d; hit = i }
        }
        if (hit < 0) return   // 글자가 없는 빈 여백에서는 반응하지 않아요

        val refTop = b[hit * 4 + 1]
        val refBot = b[hit * 4 + 3]
        val refH = max(4f, refBot - refTop)
        val refCy = (refTop + refBot) * 0.5f

        fun sameLine(i: Int): Boolean {
            if (i * 4 + 3 >= b.size) return false
            val l = b[i * 4]; val top = b[i * 4 + 1]; val r = b[i * 4 + 2]; val bt = b[i * 4 + 3]
            if (l.isNaN() || r <= l || bt <= top) return false
            if (!inTouchedCol(l, r)) return false
            val h = bt - top
            val w = r - l
            if (h > refH * 2.5f || w > refH * 4.5f) return false   // 멀리 튄 OCR 박스 제외
            val ov = min(bt, refBot) - max(top, refTop)
            val cy = (top + bt) * 0.5f
            return ov >= 0.35f * min(h, refH) || kotlin.math.abs(cy - refCy) <= refH * 0.55f
        }
        fun colGap(iLeft: Int, iRight: Int): Boolean {
            val l1 = b[iLeft * 4]; val r1 = b[iLeft * 4 + 2]
            val l2 = b[iRight * 4]; val r2 = b[iRight * 4 + 2]
            if (l1.isNaN() || l2.isNaN()) return false
            val gap = max(l2 - r1, l1 - r2)
            return gap > refH * 2.2f
        }

        var s = hit
        var lastValid = hit
        while (s > 0) {
            val prev = s - 1
            if (t[prev] == '\n') break
            if (!t[prev].isWhitespace() && prev * 4 + 3 < b.size && !b[prev * 4].isNaN()) {
                if (!sameLine(prev) || colGap(prev, lastValid)) break
                lastValid = prev
            }
            s = prev
        }
        while (s < hit && (t[s].isWhitespace() || (s * 4 < b.size && b[s * 4].isNaN()))) s++

        var e = hit
        lastValid = hit
        while (e + 1 < t.length) {
            val next = e + 1
            if (t[next] == '\n') break
            if (!t[next].isWhitespace() && next * 4 + 3 < b.size && !b[next * 4].isNaN()) {
                if (!sameLine(next) || colGap(lastValid, next)) break
                lastValid = next
            }
            e = next
        }
        while (e > s && (t[e].isWhitespace() || (e * 4 < b.size && b[e * 4].isNaN()))) e--
        v.setTextSel(PdfDocView.TextSel(page, t, b, s, e))
    }

    override fun textSelMenu(v: PdfDocView, page: Int, text: String, marks: List<LoneMark>, sx: Float, sy: Float) {
        if (v !== activeView || (webOn && !AppSet.splitMode)) return
        val pickNo: () -> String = {
            val cands = (v.session.cases?.marks(page)?.filter { !it.art } ?: emptyList())
            LoneText.pickCase(text, cands, marks)
        }
        val captureImg: () -> String = {
            val bounds = v.textSelPageBounds()
            if (AppSet.pdfSendImg && bounds != null) v.cropSelectionImage(page, bounds)?.let { WebBridge.putImg(it) } ?: "" else ""
        }
        showMenuAt(v, sx, sy, listOf(
            "이 법리 새 탭에서 보기" to { val ik = captureImg(); v.clearTextSel(); openRule(v, pickNo(), text, ik) },
            "이 법리만 정리" to { val ik = captureImg(); v.clearTextSel(); openLone(v, pickNo(), text, ik) },
            "복사" to { copyText(text, "고른 글"); v.clearTextSel() }
        ))
    }

    override fun textSelClear(v: PdfDocView) {
        closePopup()
    }

    /** 통합 '설정 및 설명' 큰 창 열기(WebView 초기화 실패 시 기존 네이티브 설정 폴백) */
    private fun openUnifiedSettings(tab: String) {
        val back = tabs.getOrNull(active)?.takeIf { !webOn }
        val wt = homeWeb
        if (wt.failed) { openAppSettings(moreBtn); return }
        wt.retPdf = back
        wt.retWeb = null
        showWebTab(wt)
        val w = wt.web
        if (w == null || wt.failed) { openAppSettings(moreBtn); return }
        if (wt.ready) {
            w.evaluateJavascript("window.__openSettingsTab&&window.__openSettingsTab(${JSONObject.quote(tab)})", null)
        } else {
            wt.pendingSetTab = tab
        }
        updateBack()
    }

    private fun appSetJson(): String = JSONObject().apply {
        put("paged", AppSet.paged)
        put("fitWidth", !AppSet.fitPage)
        put("spenEraser", AppSet.sideErase)
        put("hlRadius", AppSet.hlRound)
        put("caseMarks", AppSet.caseMarks)
        put("aiReadText", AppSet.aiReadText)
        put("aiReadScan", AppSet.aiReadScan)
        put("aiDrawHl", AppSet.aiPaint)
        put("tabletAi", AppSet.tabletAi)
        put("aiWhere", AppSet.aiWhere)
        put("pdfSendImg", AppSet.pdfSendImg)
        put("snapMode", AppSet.snapMode)
        put("markTapMode", AppSet.markTapMode)
        put("prepOn", AppSet.prepOn)
        put("calc", AppSet.calcJson)
        put("gptLoggedIn", try { ChatGpt.signedIn() } catch (e: Throwable) { false })
        put("gptEmail", try { ChatGpt.email() } catch (e: Throwable) { "" })
    }.toString()

    private fun applyAppSet(key: String, value: String) {
        val b = value == "true" || value == "1"
        when (key) {
            "paged" -> setPagedAll(b)
            "fitWidth" -> setFitAll(!b)
            "spenEraser" -> AppSet.sideErase = b
            "hlRadius" -> {
                AppSet.hlRound = value.toIntOrNull()?.coerceIn(0, 50) ?: AppSet.hlRound
                for (t in tabs) t.view?.invalidate()
            }
            "caseMarks" -> {
                AppSet.caseMarks = b
                for (t in tabs) t.view?.invalidate()
            }
            "aiReadText" -> {
                AppSet.aiReadText = b
                for (t in tabs) t.session?.aiMarker?.settingsChanged()
            }
            "aiReadScan" -> {
                AppSet.aiReadScan = b
                for (t in tabs) t.session?.aiMarker?.settingsChanged()
            }
            "aiDrawHl" -> {
                AppSet.aiPaint = b
                for (t in tabs) t.session?.aiMarker?.settingsChanged()
            }
            "tabletAi" -> AppSet.tabletAi = if (value == "key") "key" else "chatgpt"
            "aiWhere" -> AppSet.aiWhere = if (value == "pc") "pc" else "tablet"
            "pdfSendImg" -> AppSet.pdfSendImg = b
            "snapMode" -> AppSet.snapMode = value
            "markTapMode" -> AppSet.markTapMode = if (value == "tab") "tab" else "preview"
            "prepOn" -> AppSet.prepOn = b
            "calc" -> {
                AppSet.calcJson = value
                for (t in tabs) t.view?.invalidate()
            }
        }
    }

    private fun runAppAction(act: String) {
        when (act) {
            "chatgpt" -> {
                val signed = try { ChatGpt.signedIn() } catch (e: Throwable) { false }
                if (signed) {
                    try {
                        ChatGpt.signOut()
                        showStatus("ChatGPT 로그아웃했어요.")
                        for (w in webTabs) w.web?.evaluateJavascript("if(typeof renderAI==='function')renderAI()", null)
                    } catch (e: Throwable) { Crash.caught(Guard.GPT, e) }
                } else {
                    try { ChatGpt.start(this, false, false) } catch (e: Throwable) { Crash.caught(Guard.GPT, e) }
                }
            }
            "crash" -> {
                val recs = try { Crash.records() } catch (e: Throwable) { emptyList() }
                if (recs.isEmpty()) showStatus("앱이 갑자기 꺼진 기록이 없어요.")
                else showCrash(recs[0])
            }
        }
    }

    /** 이 판례보기 탭을 연 뒤 그 안에서 더 가지 않았으면(뒤로 가기로 연 곳(PDF 탭이나 판례보기 탭)으로 돌아갈 때) */
    private fun webBackReady(): Boolean {
        val wt = webCur ?: return false
        if (wt.retPdf?.takeIf { it in tabs } == null && wt.retWeb?.takeIf { it in webTabs } == null) return false
        val idx = wt.web?.copyBackForwardList()?.currentIndex ?: return true
        return idx <= wt.jumpIdx + 1
    }

    private fun closeTab(i: Int) {
        if (i !in tabs.indices) return
        commitEditors()
        closePopup()
        val t = tabs[i]
        t.view?.let { content.removeView(it) }
        t.session?.close()
        tabsRow.removeView(t.chip)
        tabs.removeAt(i)
        if (tabs.isEmpty()) {
            active = -1
        } else if (i == active) {
            active = -1
            activate(min(i, tabs.size - 1))
        } else if (i < active) {
            active--
        }
        styleChips()
        updateBars()
        saveSession()
    }

    private fun tabOf(s: DocSession): Tab? = tabs.firstOrNull { it.session === s }

    // ───────────────────────── DocSession.Listener ─────────────────────────

    override fun onOpened(s: DocSession) {
        val t = tabOf(s) ?: return
        val v = PdfDocView(this, s, this)
        v.hideAi = AppSet.aiHidden
        v.setDocCrop(CropPrefs.load(this, s.uri))
        t.view = v
        content.addView(v, 0, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        v.applyPosition(t.pos)
        v.onPagesReady()
        t.name = s.name
        t.label.text = s.name
        val isActive = (AppSet.splitMode || !webOn) && tabs.indexOf(t) == active
        v.visibility = if (isActive) View.VISIBLE else View.GONE
        if (isActive) {
            s.readOnlyReason?.let { showStatus(it) }
            updateBars()
        }
        saveSession()
    }

    override fun onOpenFailed(s: DocSession, msg: String) {
        val t = tabOf(s) ?: return
        showStatus("‘${t.name}’: $msg")
        closeTab(tabs.indexOf(t))
    }

    override fun onPageChanged(s: DocSession, page: Int) {
        if (activeTab?.session === s) {
            pageBtn.text = "${page + 1} / ${s.pages.size}"
            updateBookmarkIcon()
        }
    }

    override fun onStatus(s: DocSession, msg: String) {
        val t = tabOf(s)
        if (t != null && tabs.indexOf(t) != active && tabs.size > 1) showStatus("‘${t.name}’: $msg") else showStatus(msg)
    }

    override fun onRenderUpdate(s: DocSession) {
        tabOf(s)?.view?.invalidate()
    }

    override fun onUndoChanged(s: DocSession) {
        if (activeTab?.session === s) updateUndo()
    }

    // ───────────────────────── 위 줄 ─────────────────────────

    private fun updateBars() {
        val split = AppSet.splitMode
        val t = activeTab
        emptyView.visibility = if (tabs.isEmpty() && (split || !webOn)) View.VISIBLE else View.GONE
        toolLine.visibility = if (webOn && !split) View.GONE else View.VISIBLE
        // 연 PDF가 없으면 펜 도구·되돌리기는 쓸 데가 없어 숨기고 ⋮만 둬요
        val noPdf = if (tabs.isEmpty()) View.GONE else View.VISIBLE
        toolScroll.visibility = noPdf
        undoBtn.visibility = noPdf
        redoBtn.visibility = noPdf
        placeMore()
        for (w in webTabs) w.box?.visibility = if (w === webCur) View.VISIBLE else View.GONE
        for ((i, tb) in tabs.withIndex()) {
            tb.view?.visibility = if ((split || !webOn) && i == active) View.VISIBLE else View.GONE
        }
        applySplitLayout()
        val s = t?.session
        val v = t?.view
        if (s != null && s.opened && v != null) {
            pageBtn.text = "${v.currentPage() + 1} / ${s.pages.size}"
            pageBtn.visibility = View.VISIBLE
            drawerBtn.visibility = View.VISIBLE
            bmBtn.visibility = View.VISIBLE
            cropBtn.visibility = View.VISIBLE
            updateBookmarkIcon()
            val cropOn = v.docCrop.mode != "off"
            cropBtn.setTextColor(if (cropOn) ACCENT else TEXT_DARK)
            cropBtn.typeface = if (cropOn) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        } else {
            pageBtn.text = ""
            pageBtn.visibility = if (t == null) View.GONE else View.VISIBLE
            drawerBtn.visibility = View.GONE
            bmBtn.visibility = View.GONE
            cropBtn.visibility = View.GONE
        }
        updateUndo()
        updateSelBar()
    }

    private fun updateUndo() {
        val s = activeTab?.session
        undoBtn.isEnabled = s?.canUndo() == true
        redoBtn.isEnabled = s?.canRedo() == true
    }

    private fun updateToolButtons() {
        for ((t, b) in toolButtons) {
            b.picked = t == tool
            b.barColor = when (t) {
                ToolType.PEN, ToolType.TEXT -> styles[t]!!.color
                else -> 0
            }
            if (t == ToolType.SELECT) b.rangeRect = AppSet.rangeRect
        }
        for (m in marks) {
            val b = markButtons[m.id] ?: continue
            b.picked = tool == ToolType.MARK && m.id == markId
            b.swatch = m.color
            b.badge = ""
        }
    }

    // ───────────────────────── 형광펜·밑줄 단추 ─────────────────────────

    override fun mark(): MarkTool? = marks.firstOrNull { it.id == markId } ?: marks.firstOrNull()

    private fun rebuildMarks() {
        markRow.removeAllViews()
        markButtons.clear()
        for (m in marks) {
            val label = if (m.underline) m.name else "${m.name} 형광펜"
            val b = IconButton(this, if (m.underline) IconButton.Icon.UNDERLINE else IconButton.Icon.HIGHLIGHTER).apply {
                contentDescription = label; tooltipText = "$label (길게: 설정)"
            }
            b.setOnClickListener { onMarkClick(m) }
            b.setOnLongClickListener { openMarkSettings(m, b); true }
            markButtons[m.id] = b
            markRow.addView(b, LinearLayout.LayoutParams(px(38f), ViewGroup.LayoutParams.MATCH_PARENT))
        }
        updateToolButtons()
    }

    /** 누르면 바로 그 단추로 (단추 하나에 색 하나예요) */
    private fun onMarkClick(m: MarkTool) {
        if (tool != ToolType.MARK || markId != m.id) {
            markId = m.id
            setTool(ToolType.MARK)
        }
        if (!m.underline && !AppSet.hlLongTipShown) {
            AppSet.hlLongTipShown = true
            showStatus("형광펜 버튼을 길게 누르면 굵기·색·투명도를 바로 설정할 수 있어요.")
        }
    }

    private fun addMark(underline: Boolean) {
        val m = if (underline) MarkTool.newUnderline() else MarkTool.newHighlighter()
        marks.add(m)
        MarkPrefs.save(this, marks)
        markId = m.id
        rebuildMarks()
        setTool(ToolType.MARK)
    }

    private fun removeMark(m: MarkTool) {
        marks.remove(m)
        MarkPrefs.save(this, marks)
        if (markId == m.id) markId = marks.firstOrNull()?.id ?: ""
        rebuildMarks()
        if (tool == ToolType.MARK && marks.isEmpty()) setTool(ToolType.PEN) else setTool(tool)
    }

    /** 고른 표시의 이름(테두리 줄에 보여 줘요) */
    private fun catColor(cat: String): Int = marks.firstOrNull { !it.underline && it.cat == cat }?.color ?: Cats.defaultColor(cat)

    private fun openMarkSettings(m: MarkTool, anchor: View) {
        closePopup()
        commitEditors()
        val box = popupBox()
        box.addView(TextView(this).apply {
            text = if (m.underline) m.name else "${m.name} 형광펜"
            setTextColor(TEXT_DARK); setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f); typeface = Typeface.DEFAULT_BOLD
        })
        box.addView(colorPicker({ m.color }, { m.color = it; updateToolButtons() }, Marks6.list.map { it.third }.toIntArray()))
        if (m.underline) {
            box.addView(numberRow("선 굵기", "pt", ToolRanges.ulWidth, { m.width }, { m.width = it }))
        } else {
            box.addView(numberRow("굵기", "pt", ToolRanges.hlWidth, { m.width }, { m.width = it }))
            box.addView(hint("글자를 못 찾았거나 자유롭게 그을 때 쓰는 굵기예요."))
        }
        box.addView(numberRow("불투명도", "%", ToolRanges.opacity, { m.opacity * 100f }, { m.opacity = it / 100f }))
        box.addView(snapModePicker())
        if (!m.underline) box.addView(hint("형광펜은 곱하기로 겹쳐요. 이미 칠한 곳에 다른 색을 그으면 아래 색도 함께 보여요(판례 키워드처럼 덧붙여 그을 때 쓰는 방식이에요)."))
        val mgmt = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, px(6f), 0, 0) }
        row.addView(smallButton("형광펜 더하기") { closePopup(); addMark(false) }.apply { setPadding(0, 0, px(14f), 0) })
        row.addView(smallButton("밑줄 더하기") { closePopup(); addMark(true) }.apply { setPadding(0, 0, px(14f), 0) })
        mgmt.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(44f)))
        // 글자를 크게 쓰는 기기에서도 잘리지 않게 빼기는 다음 줄 오른쪽에
        val row2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL or Gravity.END }
        row2.addView(smallButton("이 단추 빼기") { closePopup(); removeMark(m) }.apply { setTextColor(Color.rgb(200, 50, 40)) })
        mgmt.addView(row2, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(40f)))
        val mgmtRow = TextView(this).apply {
            text = "단추 관리 ▾"
            setTextColor(ACCENT); setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            gravity = Gravity.CENTER_VERTICAL
            minHeight = px(38f)
            setPadding(0, px(10f), 0, px(2f))
        }
        mgmtRow.setOnClickListener {
            val open = mgmt.visibility != View.VISIBLE
            mgmt.visibility = if (open) View.VISIBLE else View.GONE
            mgmtRow.text = if (open) "단추 관리 ▴" else "단추 관리 ▾"
            refitPopup(box, anchor)
        }
        box.addView(mgmtRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        box.addView(mgmt, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        showPopup(box, anchor) {
            MarkPrefs.save(this, marks)
            updateToolButtons()
            activeView?.invalidate()
        }
    }

    private fun showStatus(msg: String) {
        statusView.text = msg
        statusView.visibility = View.VISIBLE
        statusView.maxWidth = (root.width * 0.42f).toInt().coerceAtLeast(px(200f))
        statusView.removeCallbacks(hideStatus)
        statusView.postDelayed(hideStatus, if (msg.length > 40) 9000L else 5000L)
    }

    private fun doUndo(undo: Boolean) {
        commitEditors()
        val t = activeTab ?: return
        val s = t.session ?: return
        t.view?.clearSelection()
        if (undo) s.undo() else s.redo()
        t.view?.invalidate()
        updateSelBar()
    }

    private fun onToolClick(t: ToolType, b: IconButton) {
        if (t == ToolType.IMAGE) {
            commitEditors()
            if (activeTab?.view == null) { showStatus("먼저 PDF를 열어 주세요."); return }
            pickImage()
            return
        }
        if (t == tool && t == ToolType.SELECT) {
            openSelectSettings(b)
            return
        }
        if (t == tool && hasSettings(t)) {
            openSettings(t, b)
            return
        }
        setTool(t)
    }

    private fun setTool(t: ToolType) {
        commitEditors()
        hideSideBar()
        tool = t
        updateToolButtons()
        activeView?.onToolChanged()
        updateSelBar()
        getSharedPreferences("ui", MODE_PRIVATE).edit().putString("tool", t.name).putString("mark", markId).apply()
    }

    // ───────────────────────── 고르기 줄 ─────────────────────────

    private fun updateSelBar() {
        val v = activeView
        val sel = v?.selection ?: emptyList<Annot>()
        if (sel.isEmpty()) {
            selBar.visibility = View.GONE
            if (sideMode == "sel") hideSideBar()
            updateBandBar()
            return
        }
        hideSideBar()
        selBar.removeAllViews()
        tabsScroll.visibility = View.GONE
        tabGap.visibility = View.GONE
        selBar.visibility = View.VISIBLE
        selBar.addView(TextView(this).apply {
            text = "${sel.size}개 고름"
            setTextColor(TEXT_DARK); setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setPadding(px(10f), 0, px(8f), 0)
        })
        if (sel.any { it.kind.colorEditable }) {
            // 형광펜·밑줄 단추 색 먼저, 그다음 기본 색. 좁은 화면에서는 색만 옆으로 밀어 보고 [지우기][끝]은 늘 보여요.
            val mc = LinkedHashSet<Int>()
            for (m in marks) mc.add(m.color)
            for (c in Palette.colors) mc.add(c)
            val sw = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            for (c in mc) {
                sw.addView(swatch(c, false) { activeView?.recolorSelection(c) },
                    LinearLayout.LayoutParams(px(30f), px(30f)).apply { leftMargin = px(3f) })
            }
            sw.addView(smallButton("#") { askHex(sel.firstOrNull { it.kind.colorEditable }?.color ?: Color.BLACK) { c -> activeView?.recolorSelection(c) } })
            val hs = HorizontalScrollView(this).apply {
                isHorizontalScrollBarEnabled = false
                addView(sw, ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT))
            }
            selBar.addView(hs, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        } else {
            selBar.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        }
        // 형광펜·밑줄을 골랐으면 그 글의 법리만 판례 탭에서 정리해요
        if (sel.any { it.kind == Kind.HIGHLIGHT || it.kind == Kind.UNDERLINE }) {
            selBar.addView(smallButton("법리 새 탭") { activeView?.selection?.toList()?.let { loneFrom(it, true) } })
            selBar.addView(smallButton("이 법리만 정리") { activeView?.selection?.toList()?.let { loneFrom(it) } })
        }
        selBar.addView(smallButton("지우기") { activeView?.deleteSelection() })
        selBar.addView(smallButton("끝") { activeView?.clearSelection() })
        showSideBarForSel()
        updateBack()
    }

    override fun onSelectionChanged(v: PdfDocView) {
        if (v === activeView) updateSelBar()
    }

    override fun onHlDrawn(v: PdfDocView, a: Annot) {
        if (v !== activeView || webOn) return
        showSideBarForHl(a)
    }

    override fun onStrokeStart(v: PdfDocView) {
        if (sideMode == "hl") hideSideBar()
    }

    private fun hideSideBar() {
        sideMode = ""
        sideAnnot = null
        sideBar.visibility = View.GONE
    }

    /** 형광펜 6색 목록(내가 쓰는 형광펜 버튼 기준, 최대 6개) */
    private fun mySixHighlighters(): List<MarkTool> {
        val hls = marks.filter { !it.underline }.take(6)
        return if (hls.isNotEmpty()) hls else MarkPrefs.defaults().filter { !it.underline }.take(6)
    }

    /** 형광펜을 그어 뗀 직후 왼쪽 끝 세로 6색 바 */
    private fun showSideBarForHl(a: Annot) {
        sideMode = "hl"
        sideAnnot = a
        sideBar.removeAllViews()
        val list = mySixHighlighters()
        for ((idx, m) in list.withIndex()) {
            val activeMark = (tool == ToolType.MARK && markId == m.id)
            sideBar.addView(swatch(m.color, activeMark) {
                markId = m.id
                tool = ToolType.MARK
                updateToolButtons()
                getSharedPreferences("ui", MODE_PRIVATE).edit().putString("tool", ToolType.MARK.name).putString("mark", markId).apply()
                hideSideBar()
            }, LinearLayout.LayoutParams(px(28f), px(28f)).apply { if (idx > 0) topMargin = px(5f) })
        }
        sideBar.visibility = View.VISIBLE
        sideBar.bringToFront()
        sideBar.requestLayout()
        placeSideBar()
        sideBar.post { placeSideBar() }
    }

    /** 범위 선택 시 왼쪽 끝 세로 6색 + 지우기 바 */
    private fun showSideBarForSel() {
        val v = activeView ?: return
        if (v.selection.isEmpty()) { if (sideMode == "sel") hideSideBar(); return }
        sideMode = "sel"
        sideAnnot = null
        sideBar.removeAllViews()
        val list = mySixHighlighters()
        for ((idx, m) in list.withIndex()) {
            sideBar.addView(swatch(m.color, false) {
                activeView?.recolorSelection(m.color)
            }, LinearLayout.LayoutParams(px(28f), px(28f)).apply { if (idx > 0) topMargin = px(5f) })
        }
        sideBar.addView(View(this).apply { setBackgroundColor(Color.rgb(225, 228, 236)) },
            LinearLayout.LayoutParams(px(24f), max(1, px(1f))).apply { topMargin = px(6f); bottomMargin = px(4f) })
        sideBar.addView(TextView(this).apply {
            text = "삭제"
            setTextColor(Color.rgb(200, 50, 40))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(px(2f), px(4f), px(2f), px(4f))
            setOnClickListener { activeView?.deleteSelection() }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        sideBar.visibility = View.VISIBLE
        sideBar.bringToFront()
        sideBar.requestLayout()
        placeSideBar()
        sideBar.post { placeSideBar() }
    }

    /** 형광펜 맞추기 방식 3가지 선택 UI(길게 누르기 설정 창 · 기본 설정 공용) */
    private fun snapModePicker(): View {
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, px(8f), 0, px(4f))
        }
        wrap.addView(TextView(this).apply {
            text = "형광펜 맞추기 방식"
            setTextColor(TEXT_DARK)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, 0, 0, px(5f))
        })
        val opts = listOf(
            "snap" to "글자에 맞추기",
            "straight" to "자유롭게 긋고 일직선으로 펴기",
            "free" to "자유롭게 그대로 두기"
        )
        val views = mutableListOf<Pair<String, TextView>>()
        fun style() {
            val cur = AppSet.snapMode
            for ((k, tv) in views) {
                val on = cur == k
                tv.setTextColor(if (on) Color.WHITE else TEXT_DARK)
                tv.background = GradientDrawable().apply {
                    cornerRadius = 8 * dp
                    setColor(if (on) ACCENT else Color.WHITE)
                    setStroke(max(1, px(1f)), if (on) ACCENT else Color.rgb(200, 200, 210))
                }
            }
        }
        for ((k, label) in opts) {
            val tv = TextView(this).apply {
                text = label
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                setPadding(px(12f), px(8f), px(12f), px(8f))
                setOnClickListener {
                    AppSet.snapMode = k
                    style()
                }
            }
            views.add(k to tv)
            wrap.addView(tv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = px(5f)
            })
        }
        style()
        return wrap
    }

    /** 세로 6색·삭제 바를 PDF 뷰의 맨 왼쪽 끝 여백에 딱 붙여 배치 */
    private fun placeSideBar() {
        val v = activeView
        if (sideMode.isEmpty() || v == null || sideBar.visibility == View.GONE || webOn) return
        val ok = when (sideMode) {
            "hl" -> sideAnnot?.let { v.annotScreenBounds(it, sideTmp) } ?: false
            "sel" -> v.selectionScreenBounds(sideTmp)
            else -> false
        }
        if (!ok) { sideBar.alpha = 0f; return }
        sideBar.alpha = 1f
        sideBar.measure(View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        val h = sideBar.measuredHeight.toFloat()
        val m = px(5f).toFloat()
        val x = m
        val y = ((sideTmp.top + sideTmp.bottom) * 0.5f - h * 0.5f).coerceIn(m, max(m, content.height - h - m))
        sideBar.translationX = x
        sideBar.translationY = y
    }

    private val bandTmp = android.graphics.RectF()

    /** 띠 바로 위(위에 자리가 없으면 바로 아래)에 둬요. 띠가 화면 밖이면 숨겨요. */
    private fun placeBandBar() {
        val v = activeView
        if (band == null || v == null || bandBar.visibility == View.GONE) return
        if (!v.bandScreenBounds(bandTmp)) { bandBar.alpha = 0f; return }
        bandBar.alpha = 1f
        if (bandBar.measuredWidth == 0 || bandBar.isLayoutRequested) {
            bandBar.measure(View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED), View.MeasureSpec.makeMeasureSpec(px(42f), View.MeasureSpec.EXACTLY))
        }
        val w = bandBar.measuredWidth.toFloat()
        val h = px(42f).toFloat()
        val m = px(6f).toFloat()
        var y = bandTmp.top - h - m
        if (y < m) y = bandTmp.bottom + m
        bandBar.translationX = bandTmp.left.coerceIn(m, max(m, content.width - w - m))
        bandBar.translationY = y.coerceIn(m, max(m, content.height - h - m))
    }

    override fun onBandTap(v: PdfDocView, a: Annot?) {
        if (v !== activeView) return
        band = a
        updateSelBar()
    }

    /** 손가락으로 누른 띠: AI 표시의 네 가지 뜻으로 색 바꾸기, 지우기 */
    private fun updateBandBar() {
        tabsScroll.visibility = View.VISIBLE
        tabGap.visibility = View.VISIBLE
        val v = activeView
        val a = band
        if (v == null || a == null || v.bandSel !== a) {
            band = null
            bandBar.visibility = View.GONE
            updateBack()
            return
        }
        bandBar.removeAllViews()
        bandBar.visibility = View.VISIBLE
        bandBar.bringToFront()
        bandBar.addView(TextView(this).apply {
            text = when {
                a.isAi -> "AI 형광펜"
                a.kind == Kind.UNDERLINE -> "밑줄"
                a.kind == Kind.HIGHLIGHT -> "형광펜"
                else -> "표시"
            }
            setTextColor(TEXT_DARK); setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setPadding(px(10f), 0, px(6f), 0)
        })
        // 지금 연한 색이면 바꾼 뒤에도 연하게
        val k = AppSet.liteK
        val wasLite = Cats.list.any { (cat, _, _) -> (Lite.of(catColor(cat), k) and 0xFFFFFF) == (a.color and 0xFFFFFF) && k > 0 } &&
            Cats.list.none { (cat, _, _) -> (catColor(cat) and 0xFFFFFF) == (a.color and 0xFFFFFF) }
        for ((cat, name, _) in Cats.list) {
            val c = if (wasLite) Lite.of(catColor(cat), k) else catColor(cat)
            bandBar.addView(TextView(this).apply {
                text = name
                setTextColor(TEXT_DARK); setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                gravity = Gravity.CENTER
                setPadding(px(10f), 0, px(10f), 0)
                background = GradientDrawable().apply {
                    setColor(c); cornerRadius = 6 * dp
                    if ((a.color and 0xFFFFFF) == (c and 0xFFFFFF)) setStroke(px(2f), ACCENT)
                }
                setOnClickListener { activeView?.recolorBand(c); updateBandBar() }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, px(30f)).apply { leftMargin = px(4f) })
        }
        if (a.kind == Kind.HIGHLIGHT || a.kind == Kind.UNDERLINE) {   // 이 띠의 글로 그 판례의 그 법리만 정리
            bandBar.addView(smallButton("이 법리만 정리") { band?.let { loneFrom(listOf(it)) } })
        }
        bandBar.addView(smallButton("지우기") { activeView?.deleteBand() }.apply { setTextColor(Color.rgb(200, 50, 40)) })
        bandBar.requestLayout()
        placeBandBar()
        bandBar.post { placeBandBar() }
        updateBack()
    }

    private fun smallButton(text: String, onClick: () -> Unit): TextView = TextView(this).apply {
        this.text = text
        setTextColor(ACCENT)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        gravity = Gravity.CENTER
        setPadding(px(10f), 0, px(10f), 0)
        minWidth = px(40f)
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT)
    }

    private fun swatch(c: Int, on: Boolean, onClick: () -> Unit): View = View(this).apply {
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(c)
            setStroke(if (on) px(3f) else max(1, px(1f)), if (on) ACCENT else Color.rgb(190, 190, 198))
        }
        setOnClickListener { onClick() }
    }

    // ───────────────────────── 도구 설정 ─────────────────────────

    private fun fmt(v: Float, d: Int): String =
        if (d == 0) v.roundToInt().toString()
        else String.format(Locale.US, "%.${d}f", v).trimEnd('0').trimEnd('.')

    private fun openSettings(t: ToolType, anchor: View) {
        closePopup()
        commitEditors()
        val st = styles[t]!!
        val box = popupBox()
        box.addView(TextView(this).apply {
            text = t.label
            setTextColor(TEXT_DARK); setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f); typeface = Typeface.DEFAULT_BOLD
        })
        val hasColor = t == ToolType.PEN || t == ToolType.TEXT || t == ToolType.NOTE
        if (hasColor) box.addView(colorPicker({ st.color }, { st.color = it; updateToolButtons() }))
        when (t) {
            ToolType.PEN -> {
                box.addView(numberRow("굵기", "pt", ToolRanges.penWidth, { st.width }, { st.width = it }))
                box.addView(numberRow("불투명도", "%", ToolRanges.opacity, { st.opacity * 100f }, { st.opacity = it / 100f }))
            }
            ToolType.ERASER -> {
                box.addView(numberRow("크기", "dp", ToolRanges.eraser, { st.width }, { st.width = it }))
                box.addView(hint("펜·형광펜 선에 닿으면 그 선이 지워져요. 글상자·메모·그림은 '고르기'로 고른 뒤 '지우기'를 눌러요."))
                if (AppSet.sideErase) box.addView(hint("다른 도구를 쓰다가도 S펜 옆 버튼을 누른 채 쓰면 이 크기로 지워요."))
            }
            ToolType.TEXT -> {
                box.addView(numberRow("글자 크기", "pt", ToolRanges.font, { st.size }, { st.size = it }))
                box.addView(hint("S펜으로 쓸 곳을 누르면 글상자가 생겨요. 다른 곳을 누르면 저장돼요."))
            }
            ToolType.NOTE -> box.addView(hint("S펜으로 누른 곳에 메모가 붙어요. 메모 표시를 손가락으로 누르면 열려요."))
            else -> {}
        }
        // 다른 설정 창과 같게: 화면이 낮으면(화면 나눠 보기 등) 창 안에서 위아래로 밀어 봐요
        showPopup(box, anchor) {
            ToolPrefs.save(this, styles)
            updateToolButtons()
            activeView?.invalidate()
        }
    }

    /** 고르기 설정: 범위 모양(네모/자유형) */
    private fun openSelectSettings(anchor: View) {
        closePopup()
        commitEditors()
        val box = popupBox()
        box.addView(TextView(this).apply {
            text = "고르기"
            setTextColor(TEXT_DARK); setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f); typeface = Typeface.DEFAULT_BOLD
        })
        box.addView(switchRow("네모로 범위 그리기", { AppSet.rangeRect }) { on ->
            AppSet.rangeRect = on
            updateToolButtons()
        })
        box.addView(hint("켜면 끌어서 네모를, 끄면 올가미를 그려요. 그 안에 절반 넘게 든 형광펜·밑줄·펜 글씨·글상자·메모·그림이 한꺼번에 잡혀요."))
        box.addView(hint("S펜과 손가락 모두 돼요. 이 도구를 쓰는 동안 손가락 하나로 끌면 범위가 그려지고, 두 손가락으로는 넘겨 읽어요."))
        showPopup(box, anchor) {
            updateToolButtons()
            activeView?.invalidate()
        }
    }

    private fun closePopup() {
        popup?.dismiss()
        popup = null
    }

    private fun popupBox() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(px(16f), px(12f), px(16f), px(14f))
    }

    /** 설정 창: 길면 안에서 위아래로 밀어요. */
    private fun showPopup(box: View, anchor: View, onDismiss: () -> Unit) {
        val scroll = ScrollView(this).apply {
            background = GradientDrawable().apply { setColor(Color.WHITE); cornerRadius = 12 * dp; setStroke(max(1, px(1f)), Color.rgb(220, 220, 228)) }
            addView(box, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        val w = min(px(360f), max(px(240f), root.width - px(16f)))
        box.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        val maxH = max(px(200f), content.height - px(16f))
        val h = min(box.measuredHeight + px(2f), maxH)
        val pw = PopupWindow(scroll, w, h, true)
        pw.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        pw.isOutsideTouchable = true
        pw.elevation = 8 * dp
        pw.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        pw.setOnDismissListener {
            onDismiss()
            if (popup === pw) popup = null
        }
        popup = pw
        pw.showAsDropDown(anchor, -w / 2, 0)
    }

    /** 열린 설정 창의 높이를 안 내용에 다시 맞춰요(접힌 줄을 펼치거나 접을 때). 넘치면 창 안에서 밀어 봐요. */
    private fun refitPopup(box: View, anchor: View) {
        val pw = popup ?: return
        val w = pw.width
        box.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        val maxH = max(px(200f), content.height - px(16f))
        val h = min(box.measuredHeight + px(2f), maxH)
        pw.update(anchor, -w / 2, 0, w, h)
    }

    private fun menuItem(text: String, onClick: () -> Unit) = TextView(this).apply {
        this.text = text
        setTextColor(TEXT_DARK); setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, px(10f), 0, px(10f))
        setOnClickListener { onClick() }
    }

    private fun sectionTitle(text: String) = TextView(this).apply {
        this.text = text
        setTextColor(TEXT_DARK); setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f); typeface = Typeface.DEFAULT_BOLD
        setPadding(0, px(14f), 0, 0)
    }

    private fun switchRow(label: String, get: () -> Boolean, set: (Boolean) -> Unit): View = Switch(this).apply {
        text = label
        setTextColor(TEXT_DARK); setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        isChecked = get()
        setPadding(0, px(8f), 0, 0)
        setOnCheckedChangeListener { _, on -> set(on) }
    }

    // ───────────────────────── AI ▾ ─────────────────────────

    /**
     * AI 전역 스위치 3종(모든 문서 공통): 'AI가 PDF 읽기'(텍스트 PDF·스캔 PDF)와 'AI 형광펜 긋기'.
     * AI ▾와 ⋮ 설정에 같은 것을 넣어요. 바꾸면 열린 책 모두가 지금 쪽부터 다시 봐요(이미 칠한 띠는 그대로).
     */
    private fun addAiSwitches(box: LinearLayout, onChanged: () -> Unit = {}) {
        val paintNote = hint("")
        fun notePaint() {
            val off = listOfNotNull(if (!AppSet.aiReadText) "글자 고를 수 있는 PDF" else null, if (!AppSet.aiReadScan) "글자 고를 수 없는 PDF" else null)
            paintNote.text = if (AppSet.aiPaint && off.isNotEmpty()) "칠하려면 읽어야 해서, 읽기를 꺼 둔 ${off.joinToString("·")}도 함께 읽어요."
                else "켜면 보는 쪽부터 뒤쪽까지 AI가 칠해요. 쪽마다 한 번 물어요."
        }
        fun changed() { notePaint(); aiSwitchesChanged(); onChanged() }
        box.addView(sectionTitle("AI가 PDF 읽기").apply { setPadding(0, px(2f), 0, 0) })
        box.addView(hint("쪽을 AI에게 보내 판례 번호 자리와 글만 받아 와요. 색은 칠하지 않아요. 쪽마다 한 번 물어요.").apply { setPadding(0, px(4f), 0, 0) })
        box.addView(switchRow("글자 고를 수 있는 PDF", { AppSet.aiReadText }, { AppSet.aiReadText = it; changed() }))
        box.addView(hint("꺼도 이 PDF의 판례 번호 누르기·이 법리만 정리는 돼요. 앱이 PDF의 글자에서 직접 찾아요."))
        box.addView(switchRow("글자 고를 수 없는 PDF", { AppSet.aiReadScan }, { AppSet.aiReadScan = it; changed() }))
        box.addView(hint("스캔한 책이에요. 끄면 이 PDF에서 판례 번호 누르기·이 법리만 정리가 안 돼요."))
        box.addView(sectionTitle("AI 형광펜"))
        box.addView(switchRow("AI 형광펜 긋기", { AppSet.aiPaint }, { AppSet.aiPaint = it; changed() }))
        notePaint()
        box.addView(paintNote)
    }

    /** 바뀐 AI 스위치로 열린 책 모두가 지금 쪽부터 다시 봐요 */
    private fun aiSwitchesChanged() {
        for (t in tabs) t.session?.aiMarker?.settingsChanged()
        val v = activeView
        if (v != null) v.session.aiMarker?.onPage(v.currentPage())
    }

    private fun openAiMenu(anchor: View) {
        closePopup()
        commitEditors()
        val v = activeView
        if (v == null) { showStatus("먼저 PDF를 열어 주세요."); return }
        val s = v.session
        val box = popupBox()
        val aiActBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        fun syncAiActs() {
            aiActBox.visibility = if (AppSet.aiAny()) View.VISIBLE else View.GONE
        }
        addAiSwitches(box) { syncAiActs(); refitPopup(box, anchor) }
        aiActBox.addView(View(this).apply { setBackgroundColor(Color.rgb(228, 228, 234)) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, max(1, px(1f))).apply { topMargin = px(12f); bottomMargin = px(2f) })
        aiActBox.addView(menuItem("이 쪽 다시 칠하기") {
            closePopup()
            val p = v.currentPage()
            v.setBand(null)
            s.removeAi(p, false)
            s.aiMarker?.repaint(p)
            showStatus("${p + 1}쪽을 AI에게 다시 묻고 있어요. 다 되면 띠가 나타나요.")
        }.apply {
            val first = "이 쪽 다시 칠하기"
            val sb = android.text.SpannableStringBuilder(first + "\nAI에게 새로 물어요")
            sb.setSpan(android.text.style.RelativeSizeSpan(0.8f), first.length + 1, sb.length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            sb.setSpan(android.text.style.ForegroundColorSpan(TEXT_GRAY), first.length + 1, sb.length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            text = sb
        })
        aiActBox.addView(menuItem("이 쪽 AI 형광펜 지우기") {
            closePopup()
            v.setBand(null)
            val n = s.removeAi(v.currentPage(), true)
            showStatus(if (n > 0) "이 쪽 AI 형광펜을 지웠어요. 되돌리기로 살릴 수 있어요." else "이 쪽에는 AI 형광펜이 없어요.")
        })
        aiActBox.addView(menuItem(if (AppSet.aiHidden) "AI 형광펜 보이기" else "AI 형광펜 숨기기") {
            closePopup()
            AppSet.aiHidden = !AppSet.aiHidden
            for (t in tabs) t.view?.hideAi = AppSet.aiHidden
        })
        syncAiActs()
        box.addView(aiActBox)
        showPopup(box, anchor) {}
    }

    // ───────────────────────── 설정(⋮) ─────────────────────────

    private fun openAppSettings(anchor: View) {
        closePopup()
        commitEditors()
        val box = popupBox()
        box.addView(TextView(this).apply {
            text = "설정"
            setTextColor(TEXT_DARK); setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f); typeface = Typeface.DEFAULT_BOLD
        })

        box.addView(sectionTitle("쪽 넘기기"))
        val modeRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, px(6f), 0, 0) }
        val side = TextView(this); val down = TextView(this)
        fun styleMode() {
            for ((tv, on) in listOf(side to AppSet.paged, down to !AppSet.paged)) {
                tv.setTextColor(if (on) Color.WHITE else TEXT_DARK)
                tv.background = GradientDrawable().apply {
                    cornerRadius = 8 * dp
                    setColor(if (on) ACCENT else Color.WHITE)
                    setStroke(max(1, px(1f)), if (on) ACCENT else Color.rgb(200, 200, 210))
                }
            }
        }
        for ((tv, label) in listOf(side to "옆으로 한 쪽씩", down to "위아래로 이어서")) {
            tv.text = label
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            tv.gravity = Gravity.CENTER
            tv.setPadding(px(12f), px(8f), px(12f), px(8f))
            modeRow.addView(tv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = px(8f) })
        }
        val fitSection = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = if (AppSet.paged) View.VISIBLE else View.GONE
        }
        side.setOnClickListener { setPagedAll(true); styleMode(); fitSection.visibility = View.VISIBLE; refitPopup(box, anchor) }
        down.setOnClickListener { setPagedAll(false); styleMode(); fitSection.visibility = View.GONE; refitPopup(box, anchor) }
        styleMode()
        box.addView(modeRow)

        fitSection.addView(sectionTitle("쪽 맞춤"))
        val fitRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, px(6f), 0, 0) }
        val fitW = TextView(this); val fitP = TextView(this)
        fun styleFit() {
            for ((tv, on) in listOf(fitW to !AppSet.fitPage, fitP to AppSet.fitPage)) {
                tv.setTextColor(if (on) Color.WHITE else TEXT_DARK)
                tv.background = GradientDrawable().apply {
                    cornerRadius = 8 * dp
                    setColor(if (on) ACCENT else Color.WHITE)
                    setStroke(max(1, px(1f)), if (on) ACCENT else Color.rgb(200, 200, 210))
                }
            }
        }
        for ((tv, label) in listOf(fitW to "폭에 맞추기", fitP to "쪽 전체 보기")) {
            tv.text = label
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            tv.gravity = Gravity.CENTER
            tv.setPadding(px(12f), px(8f), px(12f), px(8f))
            fitRow.addView(tv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = px(8f) })
        }
        fitW.setOnClickListener { setFitAll(false); styleFit() }
        fitP.setOnClickListener { setFitAll(true); styleFit() }
        styleFit()
        fitSection.addView(fitRow)
        fitSection.addView(hint("옆으로 한 쪽씩 볼 때 처음 크기예요. 두 손가락으로 쪽 전체까지 줄일 수 있어요."))
        box.addView(fitSection)

        box.addView(sectionTitle("S펜"))
        box.addView(switchRow("S펜 옆 버튼으로 지우기", { AppSet.sideErase }, { AppSet.sideErase = it }))
        box.addView(hint("옆 버튼을 누른 채 쓰면 지우개로 지워요(지우개 크기 그대로). 펜을 떼면 고른 도구로 돌아가요. 손 모양을 고른 때도 돼요."))

        box.addView(sectionTitle("형광펜·밑줄"))
        box.addView(snapModePicker())
        box.addView(hint("스캔 PDF에서 글자 맞추기 때문에 중간이 끊길 때는 '자유롭게 긋고 일직선으로 펴기'나 '자유롭게 그대로 두기'로 바꿀 수 있어요."))
        val hlMore = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
        hlMore.addView(numberRow("형광펜 모서리", "%", ToolRanges.hlRound, { AppSet.hlRound.toFloat() }, { v ->
            AppSet.hlRound = v.roundToInt()
            for (t in tabs) t.view?.invalidate()
        }))
        hlMore.addView(hint("띠 높이에 대한 모서리 둥근 정도예요. 0이면 네모, 50이면 양 끝이 반원이에요."))
        val addRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        addRow.addView(smallButton("형광펜 단추 더하기") { closePopup(); addMark(false) }.apply { setPadding(0, 0, px(16f), 0) })
        addRow.addView(smallButton("밑줄 단추 더하기") { closePopup(); addMark(true) }.apply { setPadding(0, 0, px(16f), 0) })
        hlMore.addView(addRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(40f)))
        hlMore.addView(hint("단추를 길게 누르면 그 단추의 색·굵기를 바꾸거나 뺄 수 있어요."))
        val hlMoreRow = TextView(this).apply {
            text = "자세히 ▾   모서리 둥글기 · 단추 더하기"
            setTextColor(ACCENT); setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            gravity = Gravity.CENTER_VERTICAL
            minHeight = px(36f)
            setPadding(0, px(6f), 0, px(2f))
        }
        hlMoreRow.setOnClickListener {
            val open = hlMore.visibility != View.VISIBLE
            hlMore.visibility = if (open) View.VISIBLE else View.GONE
            hlMoreRow.text = if (open) "자세히 ▴" else "자세히 ▾   모서리 둥글기 · 단추 더하기"
            refitPopup(box, anchor)
        }
        box.addView(hlMoreRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        box.addView(hlMore, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        box.addView(sectionTitle("판례 번호·조문"))
        box.addView(switchRow("판례 번호·조문 표시", { AppSet.caseMarks }, { on ->
            AppSet.caseMarks = on
            for (t in tabs) t.view?.showCases = on
        }))
        box.addView(hint("찾은 판례 번호(파란 점선)와 조문(초록 점선) 아래에 연한 점선을 그어요(화면에만, PDF에는 넣지 않아요). 길게 누르면 [새 탭에서 보기][복사]가 떠요. 끄면 점선도 누르기도 없어요."))
        box.addView(TextView(this).apply {
            text = "판례·조문 점선 눌렀을 때"
            setTextColor(TEXT_DARK); setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            setPadding(0, px(6f), 0, px(4f))
        })
        val tapRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val tapPrev = TextView(this); val tapTab = TextView(this)
        fun styleTapMode() {
            val isPrev = AppSet.markTapMode == "preview"
            for ((tv, on) in listOf(tapPrev to isPrev, tapTab to !isPrev)) {
                tv.setTextColor(if (on) Color.WHITE else TEXT_DARK)
                tv.background = GradientDrawable().apply {
                    cornerRadius = 8 * dp
                    setColor(if (on) ACCENT else Color.WHITE)
                    setStroke(max(1, px(1f)), if (on) ACCENT else Color.rgb(200, 200, 210))
                }
            }
        }
        for ((tv, label) in listOf(tapPrev to "미리보기 카드 먼저 (기본)", tapTab to "바로 새 탭에서 열기")) {
            tv.text = label
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            tv.gravity = Gravity.CENTER
            tv.setPadding(px(10f), px(7f), px(10f), px(7f))
            tapRow.addView(tv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = px(6f) })
        }
        tapPrev.setOnClickListener { AppSet.markTapMode = "preview"; styleTapMode() }
        tapTab.setOnClickListener { AppSet.markTapMode = "tab"; styleTapMode() }
        styleTapMode()
        box.addView(tapRow)

        box.addView(sectionTitle("판례 미리 준비"))
        val prepSub = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = if (AppSet.prepOn) View.VISIBLE else View.GONE
        }
        box.addView(switchRow("쪽을 넘길 때 뒤쪽 판례를 미리 AI 표시·정리", { AppSet.prepOn }, { on ->
            AppSet.prepOn = on
            prepSub.visibility = if (on) View.VISIBLE else View.GONE
            refitPopup(box, anchor)
        }))
        prepSub.addView(numberRow("몇 쪽 뒤까지", "쪽", ToolRanges.ahead, { AppSet.prepN.toFloat() }, { AppSet.prepN = it.roundToInt() }))
        prepSub.addView(hint("쪽마다 판례가 여럿이면 구독 사용량이 그만큼 늘어요."))
        // [미리 준비한 판례 모두 다시 만들기]:
        // 현재 대기 건수 조회(로컬 또는 PC 경유). 클릭 시 현재 AI 설정으로 재요청(/api/prep/redo).
        val redoName = "미리 준비한 판례 모두 다시 만들기"
        val redo = smallButton(redoName) { }.apply { isEnabled = false; alpha = 0.5f; setPadding(0, 0, px(16f), 0) }
        val redoRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        redoRow.addView(redo)
        prepSub.addView(redoRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(40f)))
        prepSub.addView(hint("건수만큼 사용량이 들어요. 판례보기의 지금 AI 설정으로 다시 묻고, 새 답이 올 때까지 옛 답이 그대로 보여요. 미리 준비는 노트앱이 켜져 있는 동안 하고, 못 한 것은 앱이 스스로 다시 해요."))
        box.addView(prepSub)
        fun redoShow(n: Int) {
            redo.text = if (n < 0) (if (AppSet.aiWhere == "pc") "$redoName (PC에 닿지 못했어요)" else "$redoName (건수를 받지 못했어요)") else "$redoName (${n}건)"
            redo.isEnabled = n > 0
            redo.alpha = if (n > 0) 1f else 0.5f
        }
        fun redoCount() {
            Thread {
                val n = try { Net.getJson("/api/prep", 15000).optInt("redo", 0) } catch (e: Throwable) { -1 }
                runOnUiThread { redoShow(n) }
            }.start()
        }
        redo.setOnClickListener {
            redo.isEnabled = false; redo.alpha = 0.5f
            Thread {
                val msg = try {
                    val n = Net.postJson("/api/prep/redo", JSONObject(), 15000).optInt("n", 0)
                    if (n > 0) "미리 준비한 판례 ${n}건을 다시 만들어요. 새 답이 올 때까지 옛 답이 그대로 보여요." else "다시 만들 미리 준비 판례가 없어요."
                } catch (e: Throwable) {
                    if (AppSet.aiWhere == "pc") "PC의 판례보기에 닿지 못했어요. PC가 켜져 있는지 봐 주세요." else "다시 만들지 못했어요. " + Py.msg(e)
                }
                runOnUiThread { showStatus(msg); redoCount() }
            }.start()
        }
        redoCount()

        box.addView(sectionTitle("AI"))
        val aiAheadBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val aiLiteBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        fun syncAiSub() {
            aiAheadBox.visibility = if (AppSet.aiAny()) View.VISIBLE else View.GONE
            aiLiteBox.visibility = if (AppSet.aiPaint) View.VISIBLE else View.GONE
        }
        val aiBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        addAiSwitches(aiBox) { syncAiSub(); refitPopup(box, anchor) }
        box.addView(aiBox)
        aiAheadBox.addView(numberRow("몇 쪽 뒤까지", "쪽", ToolRanges.ahead, { AppSet.aiN.toFloat() }, { AppSet.aiN = it.roundToInt() }))
        aiAheadBox.addView(hint("보는 쪽부터 이만큼 뒤쪽까지 미리 읽거나 칠해요. 쪽마다 AI에게 한 번씩 물어서, 늘리면 구독 사용량이 그만큼 늘어요."))
        aiAheadBox.addView(hint("긋기를 켜면 판례 번호도 함께 읽어요. 그래서 전에 칠한 쪽도 다시 볼 때 한 번 더 물어요(판례 번호 표시를 끄면 묻지 않아요)."))
        box.addView(aiAheadBox)
        aiLiteBox.addView(numberRow("덜 중요한 어구 연하게", "%", ToolRanges.lite, { AppSet.liteK.toFloat() }, { AppSet.liteK = it.roundToInt() }))
        aiLiteBox.addView(hint("AI가 고른 덜 중요한 어구를 같은 색 연한 띠로 칠해요. 0이면 다른 어구와 같은 색이에요. 내가 그은 형광펜에는 쓰지 않아요."))
        box.addView(aiLiteBox)
        syncAiSub()

        try { addAiWhere(box, anchor) } catch (e: Throwable) { Guard.fail(Guard.AI, e) }

        // 법제처 키는 태블릿에서 판례·조문을 받는 데 꼭 있어야 해요. 아직 없으면 위에, 넣었으면 '자세히' 안에 둬요.
        val lawKeyHint = "판례·조문을 법제처에서 받을 때 써요. 이 태블릿 안에만 잠가 두고(PC·GitHub로 보내지 않고, 자료 보내기·받기로도 옮기지 않아요), 화면에는 끝 네 자만 보여요."
        val lawKeyTop = !Keys.has(Keys.LAW)
        if (lawKeyTop) {
            box.addView(sectionTitle("법제처 키"))
            box.addView(keyRow("법제처 키(OC)", Keys.LAW))
            box.addView(hint(lawKeyHint))
        }

        box.addView(sectionTitle("자료 보내기·받기"))
        val xferRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        xferRow.addView(smallButton("자료 보내기·받기") { closePopup(); xferDialog() }.apply { setPadding(0, 0, px(16f), 0) })
        box.addView(xferRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(40f)))
        box.addView(hint(
            if (BuildConfig.IS_PUBLIC) "이 태블릿의 판례 정리·형광펜·질문 대화·화면 설정을 한 파일(zip)로 백업하거나 복원합니다."
            else "PC와 이 태블릿은 따로 저장해요. 옮기고 싶을 때만 눌러서 주고받아요(같은 와이파이에서 PC QR 찍기, 또는 파일로)."
        ))

        // 자주 바꾸지 않는 것(법제처 키, PC 통해서 묻기, 판례 탭 주소, 튕김 기록): 처음엔 접어 두고 '자세히 ▾'를 누르면 펼쳐요.
        val detail = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
        if (!lawKeyTop) {
            detail.addView(sectionTitle("법제처 키"))
            detail.addView(keyRow("법제처 키(OC)", Keys.LAW))
            detail.addView(hint(lawKeyHint))
        }
        var addr: EditText? = null
        val oldAddr = AppSet.base()
        if (!BuildConfig.IS_PUBLIC) {
            detail.addView(sectionTitle("PC 통해서 묻기"))
            detail.addView(switchRow("PC 통해서 묻기(Tailscale)", { AppSet.aiWhere == "pc" }, { on ->
                AppSet.aiWhere = if (on) "pc" else "tablet"
                updateWaitBar()
                if (on && !Guard.isOff(Guard.PC)) Pc.probeSoon()
            }))
            detail.addView(hint("켜면 AI 묻기·답 저장·미리 준비·종이 묶음을 아래 주소의 PC 판례보기에 맡겨요. PC에 닿을 때까지 기다렸다가 물어요. 끄면(처음 값) 이 태블릿 안에서 바로 해요. 켜고 끈다고 답이 옮겨지지는 않아요. 옮기려면 [자료 보내기·받기]를 눌러요."))
            detail.addView(sectionTitle("판례 탭 주소"))
            addr = EditText(this).apply {
                setText(AppSet.server)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                isSingleLine = true
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                imeOptions = EditorInfo.IME_ACTION_DONE
            }
            detail.addView(addr, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            detail.addView(hint("'PC 통해서 묻기'를 켰을 때 물을 PC 판례보기의 주소예요. 비우면 처음 주소(${AppSet.DEFAULT_SERVER})로 돌아가요. 판례 탭 화면도 이 주소로 열려서, 바꾸면 화면의 보기 설정(펼침·글자 크기 등)은 새로 정해야 해요."))
            addr.setOnEditorActionListener { _, _, _ -> hideIme(addr); true }
        }
        addCrashRows(detail)
        val detailRow = TextView(this).apply {
            setTextColor(ACCENT); setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
            gravity = Gravity.CENTER_VERTICAL
            minHeight = px(40f)
            setPadding(0, px(14f), 0, px(4f))
        }
        fun styleDetail() {
            val open = detail.visibility == View.VISIBLE
            if (open) { detailRow.text = "자세히 ▴"; return }
            // 접혀 있을 때는 안에 무엇이 있는지 옅게 적어 둬요
            val head = "자세히 ▾"
            val tail = if (BuildConfig.IS_PUBLIC) (if (lawKeyTop) "" else "법제처 키 · ") + "튕김 기록"
                else (if (lawKeyTop) "" else "법제처 키 · ") + "PC 통해서 묻기 · 판례 탭 주소 · 튕김 기록"
            val sb = android.text.SpannableStringBuilder("$head   $tail")
            sb.setSpan(android.text.style.RelativeSizeSpan(0.86f), head.length, sb.length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            sb.setSpan(android.text.style.ForegroundColorSpan(TEXT_GRAY), head.length, sb.length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            detailRow.text = sb
        }
        detailRow.setOnClickListener {
            val open = detail.visibility != View.VISIBLE
            detail.visibility = if (open) View.VISIBLE else View.GONE
            styleDetail()
            refitPopup(box, anchor)
            if (open) (box.parent as? ScrollView)?.let { sv ->
                // 펼친 칸이 창 아래로 넘치면 그만큼만 내려서 보여 줘요
                sv.post { sv.smoothScrollTo(0, min(detailRow.top, max(0, detail.bottom - sv.height))) }
            }
        }
        styleDetail()
        box.addView(detailRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        box.addView(detail, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        showPopup(box, anchor) {
            if (!BuildConfig.IS_PUBLIC && addr != null) {
                val na = addr.text.toString().trim()
                AppSet.server = na.ifEmpty { AppSet.DEFAULT_SERVER }
                if (AppSet.base() != oldAddr) for (w in webTabs) w.web?.loadUrl(webUrl(w))
            }
            // 바뀐 설정으로 지금 쪽부터 다시 봐요
            val v = activeView
            if (v != null) v.session.notifyPage(v.currentPage())
        }
    }

    /** ⋮ 설정 '자세히'의 '튕김 기록': 마지막으로 앱이 꺼진 까닭과, 튕기지 않게 막은 오류 */
    private fun addCrashRows(box: LinearLayout) {
        box.addView(sectionTitle("튕김 기록"))
        val recs = try { Crash.records() } catch (e: Throwable) { emptyList() }
        if (recs.isEmpty()) {
            box.addView(hint("앱이 갑자기 꺼진 기록이 없어요."))
            return
        }
        for (r in recs) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, px(6f), 0, 0) }
            row.addView(TextView(this).apply {
                text = r.title + " · " + r.whenText
                setTextColor(TEXT_DARK); setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(smallButton("보기") { closePopup(); showCrash(r) })
            box.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(44f)))
        }
        box.addView(hint("앱이 갑자기 꺼지면 그 까닭을 이 태블릿 안에만 남겨요. [보기]에서 [보내기]를 누르면 메일·메신저 등으로 보낼 수 있어요. 키·토큰 값은 남기지 않아요."))
    }

    private fun showCrash(r: Crash.Rec) {
        val tv = TextView(this).apply {
            text = r.text
            setTextIsSelectable(true)
            typeface = Typeface.MONOSPACE
            setTextColor(TEXT_DARK); setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setPadding(px(20f), px(8f), px(20f), px(8f))
        }
        val sv = ScrollView(this).apply { addView(tv) }
        AlertDialog.Builder(this, android.R.style.Theme_Material_Light_Dialog_Alert)
            .setTitle(r.title + " · " + r.whenText)
            .setView(sv)
            .setPositiveButton("닫기", null)
            .setNeutralButton("복사") { _, _ -> copyText(r.text, "튕김 기록") }
            .setNegativeButton("보내기") { _, _ ->
                // 자동 전송 없이 안드로이드 공유 인텐트로만 내보냅니다.
                try {
                    val send = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_SUBJECT, "Law Player 튕김 기록 " + r.whenText)
                        putExtra(Intent.EXTRA_TEXT, r.text)
                    }
                    startActivity(Intent.createChooser(send, "튕김 기록 보내기"))
                } catch (e: Exception) { showStatus("보낼 앱을 열지 못했어요. [복사]로 옮겨 주세요.") }
            }
            .show()
    }

    private fun setPagedAll(on: Boolean) {
        if (AppSet.paged == on) return
        AppSet.paged = on
        for (t in tabs) {
            val v = t.view
            if (v != null) { v.setBand(null); v.setPaged(on); t.pos = v.position() }
            else if (t.pos.size >= 5) t.pos = floatArrayOf(t.pos[0], 0f, 1f, 0f, if (on) 1f else 0f, if (on && AppSet.fitPage) 2f else 1f)
        }
        saveSession()
    }

    /** 쪽 맞춤(옆으로 넘길 때): 쪽 전체 보기(on) / 폭에 맞추기. 열린 탭 모두 같은 쪽을 확대 없이. */
    private fun setFitAll(on: Boolean) {
        if (AppSet.fitPage == on) return
        AppSet.fitPage = on
        for (t in tabs) {
            val v = t.view
            if (v != null) { v.setBand(null); v.setFitPage(on); t.pos = v.position() }
            // 안 연 탭은 열 때 쪽 맞춤이 다른 것을 보고 같은 쪽을 확대 없이 보여 줘요
        }
        saveSession()
    }

    // ───────────────────────── AI 묻는 곳·태블릿에서 AI 부르는 법 ─────────────────────────

    /** 고르는 단추 줄(쪽 넘기기와 같은 모양). 고른 것은 파란 바탕 */
    private fun choiceRow(items: List<Pair<String, String>>, get: () -> String, set: (String) -> Unit): View {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, px(6f), 0, 0) }
        val tvs = ArrayList<Pair<TextView, String>>()
        fun style() {
            for ((tv, id) in tvs) {
                val on = get() == id
                tv.setTextColor(if (on) Color.WHITE else TEXT_DARK)
                tv.background = GradientDrawable().apply {
                    cornerRadius = 8 * dp
                    setColor(if (on) ACCENT else Color.WHITE)
                    setStroke(max(1, px(1f)), if (on) ACCENT else Color.rgb(200, 200, 210))
                }
            }
        }
        for ((id, label) in items) {
            val tv = TextView(this).apply {
                text = label
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                gravity = Gravity.CENTER
                setPadding(px(10f), px(8f), px(10f), px(8f))
                setOnClickListener { set(id); style() }
            }
            tvs.add(Pair(tv, id))
            row.addView(tv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = px(6f) })
        }
        style()
        return HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(row) }
    }

    /** 키 칸: 넣었으면 끝 네 자와 [지우기], 아니면 가린 입력 칸과 [저장]. 키는 Keys(Android Keystore로 잠금)에만 둬요. */
    private fun keyRow(label: String, name: String, onChange: () -> Unit = {}): View {
        val wrap = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        fun render() {
            wrap.removeAllViews()
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, px(6f), 0, 0) }
            row.addView(TextView(this).apply { text = label; setTextColor(TEXT_DARK); setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f) },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            if (Keys.has(name)) {
                val l4 = Keys.last4(name)
                row.addView(TextView(this).apply { text = if (l4.isNotEmpty()) "••••$l4" else "넣었음"; setTextColor(TEXT_GRAY); setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f) })
                row.addView(smallButton("지우기") { Keys.clear(name); render(); onChange() })
            } else {
                val ed = EditText(this).apply {
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                    isSingleLine = true
                    hint = "붙여 넣기"
                    inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                    imeOptions = EditorInfo.IME_ACTION_DONE
                    if (Build.VERSION.SDK_INT >= 26) importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
                }
                row.addView(ed, LinearLayout.LayoutParams(px(150f), ViewGroup.LayoutParams.WRAP_CONTENT))
                val save = {
                    val v = ed.text.toString().trim()
                    if (v.isNotEmpty()) { Keys.put(name, v); ed.setText(""); hideIme(ed); render(); onChange() }
                }
                ed.setOnEditorActionListener { _, _, _ -> save(); true }
                row.addView(smallButton("저장") { save() })
            }
            wrap.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(48f)))
        }
        render()
        return wrap
    }

    private fun openUrl(url: String) {
        try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE)) }
        catch (e: Exception) { showStatus("브라우저를 열지 못했어요.") }
    }

    /**
     * 설정의 태블릿 AI 호출 방식 및 API 키 구성.
     * 처음 값은 태블릿에서 바로이고, 'PC 통해서 묻기'는 '자세히' 안의 스위치예요.
     */
    private fun addAiWhere(box: LinearLayout, anchor: View) {
        box.addView(sectionTitle("태블릿에서 AI 부르는 법"))
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        fun render() {
            body.removeAllViews()
            if (AppSet.tabletAi == "chatgpt" && Guard.isOff(Guard.GPT)) {
                body.addView(hint("ChatGPT 로그인 기능에 문제가 생겨 이번에는 껐어요. 앱을 다시 켜면 다시 해요. API 키 길은 그대로 쓸 수 있어요."))
            } else if (AppSet.tabletAi == "chatgpt") {
                if (!ChatGpt.signedIn()) {
                    body.addView(hint("ChatGPT 요금제로 물어요. 이 앱에 따로 돈을 내지 않아요. 누르면 브라우저에서 ChatGPT 로그인 화면이 열리고, 허락하면 노트앱으로 돌아와요."))
                    val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
                    r.addView(smallButton("ChatGPT로 계속하기") { closePopup(); startGpt(false, false) }.apply { setPadding(0, 0, px(16f), 0) })
                    if (ChatGpt.hasSaved()) r.addView(smallButton("다른 계정으로") { closePopup(); startGpt(true, false) })
                    body.addView(r, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(44f)))
                } else {
                    val em = ChatGpt.email()
                    body.addView(hint("로그인한 ChatGPT 계정: " + em.ifEmpty { "(이름 없음)" }))
                    if (ChatGpt.planReady()) {
                        body.addView(TextView(this).apply {
                            text = "ChatGPT 요금제 사용 중"
                            setTextColor(TEXT_DARK); setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f); setPadding(0, px(8f), 0, 0)
                        })
                    } else {
                        body.addView(hint("ChatGPT 요금제 쓰기를 허락하지 않아서 꺼져 있어요. 켜려면 아래 [요금제 쓰기 켜기]를 눌러 다시 허락해 주세요. API 키 길을 골라도 돼요."))
                    }
                    val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
                    if (ChatGpt.planReady()) r.addView(smallButton("사용량 관리") { openUrl(AiCall.USAGE_URL) }.apply { setPadding(0, 0, px(16f), 0) })
                    else r.addView(smallButton("요금제 쓰기 켜기") { closePopup(); startGpt(false, true) }.apply { setPadding(0, 0, px(16f), 0) })
                    r.addView(smallButton("로그아웃") { gptSignOut(); render(); refitPopup(box, anchor) }.apply { setPadding(0, 0, px(16f), 0) })
                    r.addView(smallButton("다른 계정으로") { closePopup(); startGpt(true, false) })
                    body.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(r) },
                        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(44f)))
                }
                body.addView(switchRow("AI 읽기·형광펜도 ChatGPT 요금제로 묻기", { AppSet.gptBg }, { AppSet.gptBg = it }))
                body.addView(hint("AI 읽기·형광펜은 쪽을 넘길 때 앱이 뒤에서 물어요. 켜야 태블릿에서 바로 읽고 칠해요(ChatGPT 로그인 약관: 뒤에서 쓰기 전에 허락)."))
                body.addView(hint("클로드는 PC를 거치거나 API 키가 있어야 해요. 태블릿에서 클로드를 고른 묻기는 코덱스(ChatGPT)로 물어요."))
            } else {
                body.addView(hint("API 키는 쓴 만큼 돈이 나가요(구독 사용량과 따로)"))
                body.addView(keyRow("클로드 API 키", Keys.CLAUDE))
                body.addView(keyRow("OpenAI API 키", Keys.OPENAI))
                body.addView(hint("클로드는 Opus 5.5·Fable 5.2만 써요. 고른 AI의 키가 없으면 다른 키로 물어요. 키는 이 태블릿 안에만 잠가 두고(PC·GitHub로 보내지 않음), 화면에는 끝 네 자만 보여요."))
            }
            // 제미나이·딥시크·Grok·OpenRouter API 키. 어느 길을 골라도 넣을 수 있어요.
            body.addView(sectionTitle("다른 AI API 키"))
            body.addView(keyRow("제미나이 API 키", Keys.GEMINI) { aiKeysChanged() })
            body.addView(keyRow("딥시크 API 키", Keys.DEEPSEEK) { aiKeysChanged() })
            body.addView(keyRow("Grok (xAI) API 키", Keys.GROK) { aiKeysChanged() })
            body.addView(keyRow("OpenRouter API 키", Keys.OPENROUTER) { aiKeysChanged() })
            body.addView(hint("넣으면 판례보기 [AI]에서 고를 수 있어요(모델 이름을 직접 써도 돼요). 다른 AI 회사는 통합 '설정 및 설명' › 5. API 키 · 연결에서 무제한으로 추가할 수 있어요."))
            val kr = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            kr.addView(smallButton("제미나이 키 받는 법") { openUrl("https://aistudio.google.com/docs/api-key") }.apply { setPadding(0, 0, px(16f), 0) })
            kr.addView(smallButton("딥시크 키 받는 법") { openUrl("https://api-docs.deepseek.com/") })
            body.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(kr) },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(40f)))
        }
        box.addView(choiceRow(listOf("chatgpt" to "ChatGPT로 로그인", "key" to "API 키"), { AppSet.tabletAi }) { v ->
            AppSet.tabletAi = v
            render()
            refitPopup(box, anchor)
        })
        render()
        box.addView(body)
    }

    private fun startGpt(other: Boolean, consent: Boolean) {
        try { ChatGpt.start(this, other, consent) }
        catch (e: Exception) { showStatus("ChatGPT 로그인을 시작하지 못했어요. " + Py.msg(e)) }
        catch (e: Throwable) { Guard.fail(Guard.GPT, e) }
    }

    private fun gptSignOut() {
        showStatus("ChatGPT에서 로그아웃하는 중이에요.")
        Thread {
            val ok = try { ChatGpt.signOut() } catch (e: Throwable) { Crash.caught(Guard.GPT, e); false }
            runOnUiThread {
                showStatus(if (ok) "ChatGPT에서 로그아웃했어요." else "이 태블릿에서는 로그아웃했지만 ChatGPT 쪽에서 끊긴 것은 확인하지 못했어요. ChatGPT 설정에서 이 앱 연결을 끊을 수 있어요.")
            }
        }.start()
    }

    /** 처음 ChatGPT 요금제로 로그인했을 때 한 번만: 'ChatGPT 요금제를 쓰고 있어요'(OpenAI 화면 안내) */
    private fun gptWelcome() {
        if (Guard.isOff(Guard.GPT) || AppSet.gptWelcomed || isFinishing) return
        val ready = try { ChatGpt.planReady() } catch (e: Throwable) { Guard.fail(Guard.GPT, e); false }
        if (!ready) return
        AppSet.gptWelcomed = true
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(px(20f), px(8f), px(20f), 0) }
        box.addView(TextView(this).apply {
            text = "이 앱에서 AI에게 묻는 것은 ChatGPT 요금제 사용량으로 해요. 사용량은 ChatGPT 설정에서 관리해요."
            setTextColor(TEXT_DARK); setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
        })
        box.addView(switchRow("AI 읽기·형광펜도 ChatGPT 요금제로 묻기", { AppSet.gptBg }, { AppSet.gptBg = it }))
        box.addView(hint("켜면 쪽을 넘길 때 앱이 뒤에서 물어요. 나중에 ⋮ 설정에서 바꿀 수 있어요."))
        AlertDialog.Builder(this, android.R.style.Theme_Material_Light_Dialog_Alert)
            .setTitle("ChatGPT 요금제를 쓰고 있어요")
            .setView(box)
            .setPositiveButton("확인", null)
            .setNeutralButton("사용량 관리") { _, _ -> openUrl(AiCall.USAGE_URL) }
            .show()
    }

    /** ChatGPT 요금제 사용량이 다 찼을 때(OpenAI 화면 안내: [사용량 관리]가 먼저). 잇달아 와도 10분에 한 번만 */
    private fun showGptLimit(msg: String) {
        val now = System.currentTimeMillis()
        if (now - limitShownAt < 600_000 || isFinishing) return
        limitShownAt = now
        AlertDialog.Builder(this, android.R.style.Theme_Material_Light_Dialog_Alert)
            .setTitle("ChatGPT · 사용량이 다 찼어요")
            .setMessage("요금제나 이 앱의 한도를 ChatGPT 설정에서 확인해 주세요.")
            .setPositiveButton("사용량 관리") { _, _ -> openUrl(AiCall.USAGE_URL) }
            .setNegativeButton("닫기", null)
            .show()
    }

    /** 제미나이·딥시크 키를 넣거나 지웠어요: 열린 판례보기 화면의 AI 목록을 새로 받아요 */
    private fun aiKeysChanged() {
        for (w in webTabs) try { w.web?.evaluateJavascript("try{MODELS=null;loadModels();}catch(e){}", null) } catch (e: Throwable) { }
    }

    // ───────────────────────── 자료 보내기·받기 ─────────────────────────

    /** ⋮ 설정의 [자료 보내기·받기]: 세 가지 길 */
    private fun xferDialog() {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(px(20f), px(8f), px(20f), 0) }
        box.addView(TextView(this).apply {
            text = if (BuildConfig.IS_PUBLIC) {
                "이 태블릿의 판례 정리·형광펜·질문 대화·화면 설정을 한 파일(zip)로 백업하거나 복원합니다. AI 키·법제처 키는 옮기지 않습니다."
            } else {
                "PC와 이 태블릿은 따로 저장해요. 옮기고 싶을 때만 여기서 주고받아요.\n" +
                    "답·형광펜·문장 고침·질문 대화·종이 묶음 글·화면 설정을 옮기고, AI 키·법제처 키·ChatGPT 로그인은 옮기지 않아요. " +
                    "같은 것이 양쪽에 있으면 나중에 바뀐 것이 남고, 지우는 것은 없어요."
            }
            setTextColor(TEXT_DARK); setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        })
        var dlg: AlertDialog? = null
        fun item(label: String, sub: String, kind: String) {
            box.addView(menuItem(label) { dlg?.dismiss(); xferStart(kind) }.apply { setTextColor(ACCENT); setPadding(0, px(12f), 0, px(2f)) })
            box.addView(hint(sub).apply { setPadding(0, 0, 0, px(4f)) })
        }
        if (BuildConfig.IS_PUBLIC) {
            item("파일로 내보내기(백업)", "이 태블릿 자료를 한 파일(zip)로 백업합니다. 저장할 위치를 고르세요.", "export")
            item("파일에서 받기(복원)", "백업해 둔 파일(zip)을 골라 복원합니다.", "import")
        } else {
            item("PC QR 찍기", "같은 와이파이에서: PC 판례보기의 설정 ▸ 자세히 ▸ [같은 와이파이에서 주고받기]를 누르면 뜨는 QR을 카메라 앱으로 한 장 찍어요. 이 태블릿 자료를 PC에 보내고 PC 자료를 받아요.", "scan")
            item("파일로 내보내기", "이 태블릿 자료를 한 파일(zip)로 만들어요. 저장할 곳(구글 드라이브 등)을 골라요. PC 판례보기의 [파일에서 받기]로 그 파일을 골라요.", "export")
            item("파일에서 받기", "PC 판례보기의 [파일로 내보내기]로 만든 파일(구글 드라이브 'Law Player 자료' 폴더)을 골라요.", "import")
        }
        dlg = AlertDialog.Builder(this, android.R.style.Theme_Material_Light_Dialog_Alert)
            .setTitle("자료 보내기·받기")
            .setView(ScrollView(this).apply { addView(box) })
            .setNegativeButton("닫기", null)
            .show()
    }

    /** kind: scan(PC QR 찍기) · export(파일로 내보내기) · import(파일에서 받기). 판례보기 화면의 같은 버튼도 여기로 와요. */
    private fun xferStart(kind: String) {
        if (xferBusy) { showStatus("자료를 주고받는 중이에요. 끝나면 다시 눌러 주세요."); return }
        if (Guard.isOff(Guard.PANRYE)) { showStatus("판례 사본 기능을 이번에는 껐어요. 앱을 다시 켠 뒤 해 주세요."); return }
        when (kind) {
            "scan" -> {
                val i = shotIntent()
                xferShot = webShot; webShot = null
                if (i == null) { showStatus("카메라 앱을 찾지 못했어요. [파일로 내보내기]·[파일에서 받기]로 옮겨 주세요."); return }
                try { startActivityForResult(i, REQ_XFER_SHOT) } catch (e: Exception) { xferShot = null; showStatus("카메라 앱을 열지 못했어요.") }
            }
            "export" -> {
                val i = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "application/zip"
                    putExtra(Intent.EXTRA_TITLE, Xfer.fileName())
                }
                try { startActivityForResult(i, REQ_XFER_OUT) } catch (e: Exception) { showStatus("저장할 곳을 고르는 화면을 열지 못했어요.") }
            }
            "import" -> {
                val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "*/*"
                    putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream"))
                }
                try { startActivityForResult(i, REQ_XFER_IN) } catch (e: Exception) { showStatus("파일 고르는 화면을 열지 못했어요.") }
            }
        }
    }

    /** 뒤에서 주고받고, 끝나면 결과를 노란 줄로. 받은 것이 있으면 열린 판례보기 화면을 새로 불러요. */
    private fun xferRun(start: String, job: () -> Pair<String, Boolean>) {
        xferBusy = true
        showStatus(start)
        Thread({
            val (msg, reload) = try { job() } catch (e: Throwable) {
                if (e !is Exception) Crash.caught(Guard.PANRYE, e)
                Pair(Py.msg(e).ifEmpty { "주고받지 못했어요." }, false)
            }
            runOnUiThread {
                xferBusy = false
                if (isFinishing) return@runOnUiThread
                showStatus(msg)
                if (reload) for (w in webTabs) try { w.web?.let { if (w.ready) it.reload() } } catch (e: Throwable) { }
            }
        }, "xfer").start()
    }

    private fun xferResult(requestCode: Int, resultCode: Int, data: Intent?) {
        when (requestCode) {
            REQ_XFER_SHOT -> {
                val shot = xferShot
                xferShot = null
                val f = if (shot == null) null else ShotProvider.fileFor(this, shot)
                if (resultCode != RESULT_OK || f == null || f.length() <= 0L) { f?.delete(); return }
                xferRun("QR을 읽는 중이에요.") {
                    val bytes = try { f.readBytes() } finally { f.delete() }
                    val t = Xfer.readQr(bytes)?.trim()
                    when {
                        t == null -> Pair("사진에서 QR을 찾지 못했어요. QR이 화면 가운데 크게 오게 다시 찍어 주세요.", false)
                        !Xfer.qrOk(t) -> Pair("PC 판례보기의 [같은 와이파이에서 주고받기] QR이 아니에요.", false)
                        else -> Pair(Xfer.exchange(t), true)
                    }
                }
            }
            REQ_XFER_OUT -> {
                val u = data?.data
                if (resultCode != RESULT_OK || u == null) return
                xferRun("자료를 한 파일로 모으는 중이에요.") {
                    val zip = Xfer.pack()
                    contentResolver.openOutputStream(u, "wt")?.use { it.write(zip) } ?: throw IOException("고른 곳에 쓰지 못했어요.")
                    Pair("내보냈어요(${(zip.size + 1023) / 1024}KB). PC 판례보기의 설정 ▸ 자세히 ▸ [파일에서 받기]로 이 파일을 골라 주세요.", false)
                }
            }
            REQ_XFER_IN -> {
                val u = data?.data
                if (resultCode != RESULT_OK || u == null) return
                xferRun("받은 파일을 넣는 중이에요.") {
                    val bytes = contentResolver.openInputStream(u)?.use { readAll(it, 600L * 1024 * 1024) } ?: throw IOException("파일을 읽지 못했어요.")
                    val r = Xfer.importZip(bytes)
                    Pair(Xfer.importText(r), r.optInt("changed") > 0 || r.optBoolean("set"))
                }
            }
        }
    }

    /** 태블릿 미리 준비: 화면 없는 판례보기(?prep=1)를 1×1로 붙여 두고(숨긴 화면은 시계가 느려져서), PPrep이 켜고 꺼요. */
    private fun setPrepWeb(on: Boolean) {
        if (!on) {
            prepWeb?.let { w -> try { (w.parent as? ViewGroup)?.removeView(w); w.stopLoading(); w.destroy() } catch (e: Throwable) { } }
            try { prepBridge?.close() } catch (e: Throwable) { }
            prepWeb = null; prepBridge = null
            return
        }
        if (isFinishing || prepWeb != null) return
        try {
            val w = WebView(this)
            w.settings.javaScriptEnabled = true
            w.settings.domStorageEnabled = true
            w.settings.allowFileAccess = false
            val br = WebBridge(this, w)
            w.addJavascriptInterface(br, "NP")
            w.webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(view: WebView, req: WebResourceRequest): WebResourceResponse? = br.intercept(req)
                // 미리 준비 화면은 다른 곳으로 가지 않아요
                override fun shouldOverrideUrlLoading(view: WebView, req: WebResourceRequest): Boolean = true
            }
            w.alpha = 0f
            w.isFocusable = false
            w.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            content.addView(w, 0, FrameLayout.LayoutParams(1, 1))
            prepWeb = w; prepBridge = br
            w.loadUrl(AppSet.base() + "/?prep=1")
        } catch (e: Throwable) {
            Crash.caught(Guard.WEB, e)
            prepWeb = null; prepBridge = null
        }
    }

    /** 'PC 기다리는 중' 줄 */
    private fun updateWaitBar() {
        val vis = if (!Guard.isOff(Guard.PC) && Pc.waitingNow && AppSet.aiWhere == "pc") View.VISIBLE else View.GONE
        for (w in webTabs) w.wait?.visibility = vis
    }

    /** 로그인을 마친 브라우저가 noteplayer://chatgpt 로 앱을 다시 열어요 */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.data?.scheme == "noteplayer") { setIntent(intent); gptWelcome() }
    }

    private fun hint(s: String) = TextView(this).apply {
        text = s
        setTextColor(TEXT_GRAY); setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
        setPadding(0, px(10f), 0, 0)
    }

    /** 색 고르기. extra는 맨 위 줄에 먼저 보일 색(형광펜 여섯 가지 뜻의 색) */
    private fun colorPicker(get: () -> Int, set: (Int) -> Unit, extra: IntArray = IntArray(0)): View {
        val wrap = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, px(10f), 0, 0) }
        val swatches = ArrayList<Pair<Int, View>>()
        val hex = EditText(this)
        fun refresh() {
            val now = get()
            for ((c, v) in swatches) {
                (v.background as GradientDrawable).setStroke(if (c == now) px(3f) else max(1, px(1f)),
                    if (c == now) ACCENT else Color.rgb(190, 190, 198))
            }
        }
        fun addRow(colors: List<Pair<Int, String>>) {
            val row = LinearLayout(this)
            for ((c, name) in colors) {
                val sw = swatch(c, c == get()) {
                    set(c)
                    hex.setText(String.format(Locale.US, "#%06X", c and 0xFFFFFF))
                    refresh()
                }
                sw.contentDescription = name
                swatches.add(Pair(c, sw))
                row.addView(sw, LinearLayout.LayoutParams(px(34f), px(34f)).apply { rightMargin = px(8f); bottomMargin = px(6f) })
            }
            wrap.addView(row)
        }
        if (extra.isNotEmpty()) addRow(extra.map { c -> Pair(c, Marks6.name(c)) })
        val pal = Palette.colors.mapIndexed { i, c -> Pair(c, Palette.names[i]) }
        addRow(pal.subList(0, 5)); addRow(pal.subList(5, pal.size))
        val hexRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        hexRow.addView(TextView(this).apply { text = "색 번호"; setTextColor(TEXT_DARK); setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f) })
        hex.apply {
            setText(String.format(Locale.US, "#%06X", get() and 0xFFFFFF))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(e: Editable?) {
                    val c = parseHex(e?.toString() ?: "") ?: return
                    if (c != get()) { set(c); refresh() }
                }
            })
        }
        hexRow.addView(hex, LinearLayout.LayoutParams(px(120f), ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = px(10f) })
        hexRow.addView(TextView(this).apply { text = "(#000000~#FFFFFF)"; setTextColor(TEXT_GRAY); setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f) })
        wrap.addView(hexRow)
        return wrap
    }

    private fun parseHex(s: String): Int? {
        val t = s.trim().removePrefix("#")
        if (t.length != 6 || !t.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' }) return null
        return try { Color.parseColor("#$t") } catch (e: Exception) { null }
    }

    private fun numberRow(label: String, unit: String, r: Range, get: () -> Float, set: (Float) -> Unit): View {
        val wrap = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, px(12f), 0, 0) }
        val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        top.addView(TextView(this).apply { text = label; setTextColor(TEXT_DARK); setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f) },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val edit = EditText(this).apply {
            setText(fmt(get(), r.decimals))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            isSingleLine = true
            gravity = Gravity.END
            inputType = InputType.TYPE_CLASS_NUMBER or (if (r.decimals > 0) InputType.TYPE_NUMBER_FLAG_DECIMAL else 0)
            imeOptions = EditorInfo.IME_ACTION_DONE
        }
        top.addView(edit, LinearLayout.LayoutParams(px(76f), ViewGroup.LayoutParams.WRAP_CONTENT))
        top.addView(TextView(this).apply {
            text = " $unit  (${fmt(r.min, r.decimals)}~${fmt(r.max, r.decimals)})"
            setTextColor(TEXT_GRAY); setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        })
        wrap.addView(top)
        val steps = ((r.max - r.min) / r.step).roundToInt()
        val seek = SeekBar(this).apply { max = steps; progress = ((get() - r.min) / r.step).roundToInt().coerceIn(0, steps) }
        wrap.addView(seek, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        var syncing = false
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, p: Int, fromUser: Boolean) {
                if (!fromUser || syncing) return
                val v = (r.min + p * r.step).coerceIn(r.min, r.max)
                set(v)
                syncing = true; edit.setText(fmt(v, r.decimals)); syncing = false
                updateToolButtons()
            }
            override fun onStartTrackingTouch(sb: SeekBar) {}
            override fun onStopTrackingTouch(sb: SeekBar) {}
        })
        edit.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(e: Editable?) {
                if (syncing) return
                val v = e?.toString()?.replace(',', '.')?.toFloatOrNull() ?: return
                if (v < r.min || v > r.max) return
                set(v)
                syncing = true; seek.progress = ((v - r.min) / r.step).roundToInt().coerceIn(0, steps); syncing = false
            }
        })
        val fix = {
            val v = edit.text.toString().replace(',', '.').toFloatOrNull()
            val c = (v ?: get()).coerceIn(r.min, r.max)
            set(c)
            syncing = true
            edit.setText(fmt(c, r.decimals)); seek.progress = ((c - r.min) / r.step).roundToInt().coerceIn(0, steps)
            syncing = false
        }
        edit.setOnFocusChangeListener { _, has -> if (!has) fix() }
        edit.setOnEditorActionListener { _, _, _ -> fix(); hideIme(edit); true }
        return wrap
    }

    override fun style(t: ToolType): ToolStyle = styles[t]!!

    // ───────────────────────── 쪽 이동 ─────────────────────────

    private fun askPage() {
        val t = activeTab ?: return
        val s = t.session ?: return
        val v = t.view ?: return
        if (!s.opened) return
        val n = s.pages.size
        val edit = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            hint = "1~$n"
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_GO
            setText((v.currentPage() + 1).toString())
            selectAll()
        }
        val box = FrameLayout(this).apply { setPadding(px(22f), px(6f), px(22f), 0); addView(edit) }
        val dlg = AlertDialog.Builder(this, android.R.style.Theme_Material_Light_Dialog_Alert)
            .setTitle("몇 쪽으로 갈까요? (1~$n)")
            .setView(box)
            .setPositiveButton("이동") { _, _ -> goPage(edit, v, n) }
            .setNegativeButton("취소", null)
            .create()
        edit.setOnEditorActionListener { _, _, _ -> goPage(edit, v, n); dlg.dismiss(); true }
        dlg.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
        dlg.show()
        edit.requestFocus()
    }

    private fun goPage(edit: EditText, v: PdfDocView, n: Int) {
        val p = edit.text.toString().trim().toIntOrNull() ?: return
        v.goToPage(p.coerceIn(1, n) - 1)
    }

    private fun askHex(start: Int, done: (Int) -> Unit) {
        val edit = EditText(this).apply {
            setText(String.format(Locale.US, "#%06X", start and 0xFFFFFF))
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
        }
        val box = FrameLayout(this).apply { setPadding(px(22f), px(6f), px(22f), 0); addView(edit) }
        AlertDialog.Builder(this, android.R.style.Theme_Material_Light_Dialog_Alert)
            .setTitle("색 번호 (#000000~#FFFFFF)")
            .setView(box)
            .setPositiveButton("바꾸기") { _, _ ->
                val c = parseHex(edit.text.toString())
                if (c != null) done(c) else showStatus("색 번호는 #과 여섯 자리(0~9, A~F)로 적어 주세요. 예: #FF9800")
            }
            .setNegativeButton("취소", null)
            .show()
    }

    // ───────────────────────── 파일·그림 고르기 ─────────────────────────

    private fun pickPdf() {
        commitEditors()
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/pdf"
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        }
        try { startActivityForResult(i, REQ_OPEN) } catch (e: Exception) { showStatus("파일 고르는 화면을 열지 못했어요.") }
    }

    /**
     * '사진 찍기' 뜻. 찍은 사진은 앱 캐시(cache/webcam)에 두고, 그 한 자리만 카메라 앱에 빌려 줘요(ShotProvider).
     * 카메라 앱이 없으면 null을 돌려줘서 지금처럼 파일 고르기만 보여요. 어제 것보다 오래된 사진은 지워요.
     */
    private fun shotIntent(): Intent? {
        return try {
            val base = Intent(MediaStore.ACTION_IMAGE_CAPTURE)
            if (base.resolveActivity(packageManager) == null) return null
            val dir = ShotProvider.dir(this)
            for (f in dir.listFiles().orEmpty()) {
                if (System.currentTimeMillis() - f.lastModified() > 24L * 60 * 60 * 1000) f.delete()
            }
            val f = File(dir, "shot-" + System.currentTimeMillis() + ".jpg")
            val u = ShotProvider.uriFor(f)
            webShot = u
            base.putExtra(MediaStore.EXTRA_OUTPUT, u)
            base.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            // 안드로이드 판에 따라 Intent에 붙인 표만으로 안 될 수 있어 카메라 앱에 따로 한 번 더 빌려 줘요.
            for (ri in packageManager.queryIntentActivities(base, 0)) {
                try {
                    grantUriPermission(ri.activityInfo.packageName, u,
                        Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION)
                } catch (e: Exception) { }
            }
            base
        } catch (e: Exception) {
            webShot = null
            null
        }
    }

    private var myRefBtnId: String = ""
    private var myRefTab: WebTab? = null

    private fun pickMyRefFiles(btnId: String, wt: WebTab) {
        myRefBtnId = btnId
        myRefTab = wt
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        }
        try {
            startActivityForResult(i, REQ_MYREF)
        } catch (e: Exception) {
            showStatus("참고 파일 고르는 화면을 열지 못했어요.")
        }
    }

    private fun pickImage() {
        val i = if (Build.VERSION.SDK_INT >= 33) Intent(MediaStore.ACTION_PICK_IMAGES).apply { type = "image/*" }
        else Intent(Intent.ACTION_GET_CONTENT).apply { type = "image/*"; addCategory(Intent.CATEGORY_OPENABLE) }
        try { startActivityForResult(i, REQ_IMAGE) } catch (e: Exception) { showStatus("사진 고르는 화면을 열지 못했어요.") }
    }

    @Deprecated("Activity 결과")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_XFER_SHOT || requestCode == REQ_XFER_OUT || requestCode == REQ_XFER_IN) {
            xferResult(requestCode, resultCode, data)
            return
        }
        if (requestCode == REQ_WEBFILE) {
            val cb = webFileCb
            webFileCb = null
            val shot = webShot
            webShot = null
            var res = WebChromeClient.FileChooserParams.parseResult(resultCode, data)
            val clip = data?.clipData
            if (resultCode == RESULT_OK && clip != null && clip.itemCount > 0) {
                res = Array(clip.itemCount) { clip.getItemAt(it).uri }
            }
            // 사진을 찍고 왔으면 카메라 앱은 보통 아무것도 돌려주지 않아요. 찍힌 파일이 있으면 그것을 줘요.
            val shotFile = if (shot == null) null else ShotProvider.fileFor(this, shot)
            if (resultCode == RESULT_OK && res == null && shot != null && (shotFile?.length() ?: 0L) > 0L) {
                res = arrayOf(shot)
            } else {
                shotFile?.delete()   // 안 찍고 나왔거나 파일에서 골랐으면 빈 자리는 지워요
            }
            cb?.onReceiveValue(res)
            return
        }
        if (requestCode == REQ_MYREF) {
            val btnId = myRefBtnId
            val wt = myRefTab
            myRefBtnId = ""
            myRefTab = null
            if (resultCode != RESULT_OK || data == null || btnId.isEmpty()) return
            val uris = ArrayList<Uri>()
            val clip = data.clipData
            if (clip != null) for (k in 0 until clip.itemCount) clip.getItemAt(k).uri?.let { uris.add(it) }
            else data.data?.let { uris.add(it) }
            if (uris.isEmpty()) return
            Thread({
                val errs = mutableListOf<String>()
                var added = 0
                for (u in uris) {
                    val name = displayNameOf(u)
                    try {
                        val raw = contentResolver.openInputStream(u)?.use { readAll(it, 26L * 1024 * 1024) }
                            ?: throw IllegalArgumentException("파일을 열지 못했어요.")
                        if (AppSet.aiWhere == "pc") {
                            val text = MyRef.extractText(name, raw)
                            val payload = JSONObject().put("btn", btnId).put("name", name).put("text", text).toString().toByteArray(Charsets.UTF_8)
                            val r = Route.call("POST", "/api/myref/add", payload, 60_000, true)
                            if (!r.ok) {
                                val msg = r.json()?.optString("error")?.takeIf { it.isNotBlank() } ?: "PC에 저장하지 못했어요."
                                throw IllegalArgumentException(msg)
                            }
                        } else {
                            MyRef.addBytes(btnId, name, raw)
                        }
                        added++
                    } catch (e: Throwable) {
                        errs.add("$name: ${Py.msg(e)}")
                    }
                }
                val listJson = try {
                    if (AppSet.aiWhere == "pc") {
                        Route.call("GET", "/api/myref/list?btn=$btnId", null, 30_000, true).json() ?: JSONObject().put("files", org.json.JSONArray())
                    } else {
                        MyRef.list(btnId)
                    }
                } catch (e: Throwable) {
                    JSONObject().put("files", org.json.JSONArray())
                }
                val res = JSONObject()
                    .put("added", added)
                    .put("files", listJson.optJSONArray("files") ?: org.json.JSONArray())
                    .put("errors", org.json.JSONArray(errs))
                runOnUiThread {
                    val w = wt?.web ?: webCur?.web
                    w?.evaluateJavascript("window.__onMyRefDone&&window.__onMyRefDone(${JSONObject.quote(btnId)},${res})", null)
                    if (errs.isNotEmpty()) showStatus(errs.first())
                }
            }, "myref-import").start()
            return
        }
        if (resultCode != RESULT_OK || data == null) return
        when (requestCode) {
            REQ_OPEN -> {
                val uris = ArrayList<Uri>()
                val clip = data.clipData
                if (clip != null) for (k in 0 until clip.itemCount) clip.getItemAt(k).uri?.let { uris.add(it) }
                else data.data?.let { uris.add(it) }
                var last: Tab? = null
                for (u in uris) {
                    try {
                        contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                    } catch (e: Exception) {
                        try { contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (x: Exception) { }
                    }
                    last = openTab(u, null, false)
                }
                last?.let { activate(tabs.indexOf(it)) }
            }
            REQ_IMAGE -> {
                val u = data.data ?: return
                val t = activeTab ?: return
                val s = t.session ?: return
                s.importImage(u) { img, bmp ->
                    val v = t.view
                    if (img == null || v == null) { showStatus("이 그림을 읽지 못했어요. 다른 그림으로 해 보세요."); return@importImage }
                    // 도구는 그림 단추를 누르기 전 그대로예요. 넣은 그림만 골라진 채로 둬요.
                    v.insertImage(img, bmp)
                    showStatus("그림을 넣었어요. S펜으로 끌어 옮기고, 오른쪽 아래 동그라미로 크기를 바꿔요.")
                }
            }
        }
    }

    // ───────────────────────── 글상자 ─────────────────────────

    override fun editText(v: PdfDocView, page: Int, existing: Annot?, x: Float, y: Float) {
        commitEditors()
        val s = v.session
        val pi = s.pages.getOrNull(page) ?: return
        val st = styles[ToolType.TEXT]!!
        val fs = existing?.fontSize ?: max(1f, st.size * pi.widthUnit)
        val color = existing?.color ?: st.color
        val x0: Float
        val y0: Float
        if (existing != null) { x0 = existing.rect.left; y0 = existing.rect.top }
        else { x0 = x - TextLayout.pad(fs); y0 = y - TextLayout.pad(fs) - TextLayout.lineHeight(fs) / 2f }
        val edit = EditText(this).apply {
            setText(existing?.text ?: "")
            setTextColor(color)
            includeFontPadding = false
            typeface = Typeface.DEFAULT
            gravity = Gravity.TOP or Gravity.START
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            isSingleLine = false
            background = GradientDrawable().apply {
                setColor(Color.argb(30, 30, 79, 216))
                setStroke(max(1, px(1f)), ACCENT, 5 * dp, 3 * dp)
            }
            minWidth = px(80f)
            setOnKeyListener { _, code, ev ->
                if (code == KeyEvent.KEYCODE_ESCAPE && ev.action == KeyEvent.ACTION_UP) { commitEditors(); true } else false
            }
        }
        val te = TextEdit(v, page, existing, x0, y0, fs, color, edit)
        textEdit = te
        if (existing != null) v.editingId = existing.id
        content.addView(edit, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        placeTextEdit(te)
        edit.setSelection(edit.text.length)
        showIme(edit)
        updateBack()
    }

    private fun placeTextEdit(te: TextEdit) {
        val v = te.view
        val sc = v.scale
        val e = te.edit
        e.setTextSize(TypedValue.COMPLEX_UNIT_PX, te.fontSize * sc)
        val pad = (TextLayout.pad(te.fontSize) * sc).roundToInt()
        e.setPadding(pad, pad, pad, pad)
        e.translationX = v.screenX(te.page, te.x)
        e.translationY = v.screenY(te.page, te.y)
        val pi = v.session.pages[te.page]
        val right = v.screenX(te.page, pi.w)
        e.maxWidth = max(px(120f), (right - e.translationX).roundToInt())
    }

    private fun commitText() {
        val te = textEdit ?: return
        textEdit = null
        hideIme(te.edit)
        content.removeView(te.edit)
        te.view.commitText(te.page, te.existing, te.edit.text.toString(), te.x, te.y, te.fontSize, te.color)
        updateBack()
    }

    // ───────────────────────── 메모 ─────────────────────────

    override fun openNote(v: PdfDocView, a: Annot, isNew: Boolean) {
        commitEditors()
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(12f), px(10f), px(12f), px(6f))
            background = GradientDrawable().apply {
                setColor(Color.rgb(255, 252, 235)); cornerRadius = 12 * dp
                setStroke(max(1, px(1f)), Color.rgb(225, 210, 150))
            }
            elevation = 8 * dp
            isClickable = true
        }
        val edit = EditText(this).apply {
            setText(a.text)
            hint = "메모를 적어 주세요"
            setTextColor(TEXT_DARK)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            minLines = 3
            maxLines = 12
            gravity = Gravity.TOP or Gravity.START
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            background = null
        }
        card.addView(edit, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        row.addView(smallButton("메모 지우기") {
            val no = noteOpen ?: return@smallButton
            noteOpen = null
            hideIme(no.edit)
            content.removeView(no.card)
            no.view.deleteNote(no.annot, no.isNew)
            updateBack()
        }.apply { setTextColor(Color.rgb(200, 50, 40)) })
        row.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        row.addView(smallButton("닫기") { commitNote() })
        card.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(40f)))
        noteOpen = NoteOpen(v, a, isNew, card, edit)
        content.addView(card, FrameLayout.LayoutParams(px(320f), ViewGroup.LayoutParams.WRAP_CONTENT))
        placeNote()
        if (isNew || a.text.isEmpty()) showIme(edit)
        updateBack()
    }

    private fun placeNote() {
        val no = noteOpen ?: return
        val v = no.view
        val a = no.annot
        if (a.page !in v.session.pages.indices) return
        val ix = v.screenX(a.page, a.rect.left)
        val iy = v.screenY(a.page, a.rect.top)
        val w = px(320f)
        val h = if (no.card.height > 0) no.card.height else px(170f)
        var x = ix + 34 * dp
        if (x + w > content.width - px(8f)) x = ix - w - 8 * dp
        x = x.coerceIn(px(8f).toFloat(), max(px(8f).toFloat(), (content.width - w - px(8f)).toFloat()))
        val y = iy.coerceIn(px(8f).toFloat(), max(px(8f).toFloat(), (content.height - h - px(8f)).toFloat()))
        no.card.translationX = x
        no.card.translationY = y
    }

    private fun commitNote() {
        val no = noteOpen ?: return
        noteOpen = null
        hideIme(no.edit)
        content.removeView(no.card)
        no.view.finishNote(no.annot, no.edit.text.toString().trimEnd(), no.isNew)
        updateBack()
    }

    // ───────────────────────── 그림 크게 보기 ─────────────────────────

    override fun showImage(v: PdfDocView, a: Annot) {
        commitEditors()
        closeViewer()
        val iv = ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            a.bitmap?.let { setImageBitmap(it) }
        }
        val frame = FrameLayout(this).apply {
            setBackgroundColor(Color.WHITE)
            isClickable = true
            setOnClickListener { closeViewer() }
            addView(iv, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT).apply {
                setMargins(px(12f), px(12f), px(12f), px(36f))
            })
            addView(TextView(this@MainActivity).apply {
                text = "화면을 누르면 닫혀요"
                setTextColor(TEXT_GRAY); setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
                bottomMargin = px(10f)
            })
        }
        viewer = frame
        content.addView(frame, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        v.session.loadLargeImage(a, max(content.width, content.height).coerceAtLeast(1024)) { bmp ->
            if (viewer === frame && bmp != null) iv.setImageBitmap(bmp)
        }
        updateBack()
    }

    private fun closeViewer() {
        viewer?.let { content.removeView(it) }
        viewer = null
        updateBack()
    }

    // ───────────────────────── 편집기 공통 ─────────────────────────

    private fun commitEditors() {
        commitText()
        commitNote()
    }

    override fun onDocTap(): Boolean {
        if (textEdit == null && noteOpen == null) return false
        commitEditors()
        return true
    }

    override fun onViewport(v: PdfDocView) {
        textEdit?.let { if (it.view === v) placeTextEdit(it) }
        noteOpen?.let { if (it.view === v) placeNote() }
        if (v === activeView) {
            placeBandBar()
            placeSideBar()
        }
    }

    private fun keepEditorsVisible() {
        val te = textEdit
        if (te != null) {
            val bottom = content.height - px(12f)
            val lh = TextLayout.lineHeight(te.fontSize)
            val lines = max(1, te.edit.lineCount)
            te.view.reveal(te.page, te.y + lh * lines + TextLayout.pad(te.fontSize) * 2, bottom.toFloat())
            placeTextEdit(te)
        }
        placeNote()
    }

    private fun showIme(e: EditText) {
        e.requestFocus()
        e.post {
            val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
            imm.showSoftInput(e, InputMethodManager.SHOW_IMPLICIT)
        }
    }

    private fun hideIme(e: View) {
        val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(e.windowToken, 0)
        e.clearFocus()
    }

    // ───────────────────────── 뒤로 가기 ─────────────────────────

    private fun handleBack(): Boolean {
        if (viewer != null) { closeViewer(); return true }
        if (noteOpen != null) { commitNote(); return true }
        if (textEdit != null) { commitText(); return true }
        val v = activeView
        if (v != null && v.selection.isNotEmpty()) { v.clearSelection(); return true }
        if (v != null && v.bandSel != null) { v.setBand(null); return true }
        if (webBackReady()) {
            // 판례 번호·이 법리만 정리·법률 질문으로 연 바로 뒤: 판례보기에 지난 기록이 있어도 연 곳(보던 PDF 쪽이나 판례보기 탭)으로
            val wt = webCur!!
            val p = wt.retPdf?.takeIf { it in tabs }
            val r = wt.retWeb?.takeIf { it in webTabs }
            wt.retPdf = null
            wt.retWeb = null
            if (p != null) activate(tabs.indexOf(p)) else if (r != null) showWebTab(r)
            return true
        }
        val w = webCur?.web
        if (w != null && w.canGoBack()) { w.goBack(); return true }
        return false
    }

    private fun needBack(): Boolean =
        viewer != null || noteOpen != null || textEdit != null || (activeView?.selection?.isNotEmpty() == true) ||
            activeView?.bandSel != null || webBackReady() || (webCur?.web?.canGoBack() == true)

    private fun updateBack() {
        if (Build.VERSION.SDK_INT < 33) return
        val need = needBack()
        val cb = backCb
        if (need && cb == null) {
            val c = OnBackInvokedCallback { handleBack() }
            onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, c)
            backCb = c
        } else if (!need && cb != null) {
            onBackInvokedDispatcher.unregisterOnBackInvokedCallback(cb as OnBackInvokedCallback)
            backCb = null
        }
    }

    @Deprecated("안드로이드 12 이하")
    override fun onBackPressed() {
        if (handleBack()) return
        @Suppress("DEPRECATION")
        super.onBackPressed()
    }

    // ───────────────────────── 저장·되살리기 ─────────────────────────

    private fun saveSession() {
        val arr = JSONArray()
        for (t in tabs) {
            val pos = t.view?.let { if (t === activeTab || it.visibility == View.VISIBLE) it.position() else t.pos } ?: t.pos
            t.pos = pos
            arr.put(JSONObject().apply {
                put("u", t.uri.toString())
                put("n", t.name)
                put("p", pos[0].toDouble()); put("f", pos[1].toDouble()); put("z", pos[2].toDouble()); put("x", pos[3].toDouble())
                put("m", (if (pos.size >= 5) pos[4] else 0f).toDouble())
                put("fm", (if (pos.size >= 6) pos[5] else 0f).toDouble())
            })
        }
        // 판례보기 탭 상태 저장(해시 경로만 저장, 기본 주소는 현재 설정 사용)
        val wa = JSONArray()
        for (w in webTabs) {
            val o = JSONObject().put("k", w.kind).put("n", w.name).put("h", w.hash).put("c", w.caseNo).put("lm", w.lawMain)
            w.lone?.let { o.put("lt", it.text).put("lc", it.ctx).put("lf", it.from) }
            wa.put(o)
        }
        getSharedPreferences("ui", MODE_PRIVATE).edit()
            .putString("tabs", arr.toString())
            .putInt("active", active)
            .putBoolean("web", webOn)
            .putString("webTabs", wa.toString())
            .putInt("webAt", webCur?.let { webTabs.indexOf(it) } ?: -1)
            .apply()
    }

    private fun restoreSession() {
        val ui = getSharedPreferences("ui", MODE_PRIVATE)
        val s = ui.getString("tabs", null) ?: "[]"
        val act = ui.getInt("active", 0)
        // 판례보기 탭들은 PDF 탭을 열 때 저장이 한 번 돌아 덮이기 전에 먼저 읽어 둬요
        val webSaved = ui.getString("webTabs", null) ?: "[]"
        val wAt = ui.getInt("webAt", if (ui.getBoolean("web", false)) 0 else -1)
        val perms = contentResolver.persistedUriPermissions.map { it.uri }.toSet()
        try {
            val arr = JSONArray(s)
            for (k in 0 until arr.length()) {
                val o = arr.getJSONObject(k)
                val u = Uri.parse(o.getString("u"))
                if (u !in perms) {
                    showStatus("‘${o.optString("n", "PDF")}’에 다시 들어갈 권한이 없어 탭을 닫았어요. +로 다시 열어 주세요.")
                    continue
                }
                val pos = floatArrayOf(o.optDouble("p", 0.0).toFloat(), o.optDouble("f", 0.0).toFloat(),
                    o.optDouble("z", 1.0).toFloat(), o.optDouble("x", 0.0).toFloat(), o.optDouble("m", 0.0).toFloat(),
                    o.optDouble("fm", 0.0).toFloat())   // 쪽 맞춤 기본값 호환 처리(0이면 기본 맞춤 적용)
                val t = Tab(u, o.optString("n", "PDF"), pos)
                tabs.add(t)
                makeChip(t)
            }
        } catch (e: Exception) { }
        if (tabs.isNotEmpty()) activate(act.coerceIn(0, tabs.size - 1))
        // 판례보기 탭 복원(WebView는 해당 탭이 활성화될 때 지연 생성)
        try {
            val wa = JSONArray(webSaved)
            for (k in 0 until wa.length()) {
                val o = wa.getJSONObject(k)
                val h = o.optString("h", "").takeIf { it.isEmpty() || it.startsWith("#") } ?: ""
                if (k == 0) { homeWeb.hash = h; continue }
                val w = newWebTab(o.optString("k", "case"), o.optString("n", "판례"), h)
                w.caseNo = o.optString("c", "")
                w.lawMain = o.optBoolean("lm", false)
                val lt = o.optString("lt", "")
                if (w.kind == "lone" && lt.isNotBlank()) {
                    w.lone = LoneReq(w.caseNo, lt, o.optString("lc", ""), o.optString("lf", "책 PDF"))
                    // 주소가 아직 #lone?…이면 판례보기가 알아서 해요. 판례 번호 주소면 화면을 다 불러온 뒤 앱이 불러요.
                    if (!h.startsWith("#lone")) w.pendingLone = w.lone
                }
            }
        } catch (e: Exception) { }
        // 지난번에 판례보기 탭을 보고 있었으면 그대로
        val wShow = webTabs.getOrNull(wAt)
        if (wShow != null) showWebTab(wShow) else { styleChips(); saveSession() }
    }

    override fun onStart() {
        super.onStart()
        AppFront.set(true)
        // 뒤에 있는 동안 시작해 아직 도는 AI 묻기가 있으면 이제 전경 서비스를 켜요(뒤에서는 켤 수 없어요)
        try { AiService.update() } catch (e: Throwable) { }
    }

    override fun onStop() {
        AppFront.set(false)
        super.onStop()
    }

    /** 처음 AI를 물을 때 한 번만: 알림 권한(안드로이드 13+). AI가 답을 만드는 동안 알림에 보여요. 거절해도 묻기는 돼요. */
    private fun askNotifOnce() {
        if (Build.VERSION.SDK_INT < 33 || isFinishing) return
        val perm = "android.permission.POST_NOTIFICATIONS"
        if (checkSelfPermission(perm) == android.content.pm.PackageManager.PERMISSION_GRANTED) return
        val ui = getSharedPreferences("ui", MODE_PRIVATE)
        if (ui.getBoolean("notifAsked", false)) return
        ui.edit().putBoolean("notifAsked", true).apply()
        showStatus("AI가 답을 만드는 동안 알림에 보여요. 다른 앱으로 가도 끝까지 받아요. 알림을 거절해도 묻기는 그대로 돼요.")
        try { requestPermissions(arrayOf(perm), 2101) } catch (e: Throwable) { }
    }

    override fun onPause() {
        super.onPause()
        try { ChatGpt.foreground(false) } catch (e: Throwable) { }
        for (w in webTabs) pauseWeb(w)
        root.removeCallbacks(probeTick)
        commitEditors()
        closePopup()
        for (t in tabs) t.session?.flush()
        saveSession()
        ToolPrefs.save(this, styles)
    }

    override fun onResume() {
        super.onResume()
        // ChatGPT 로그인: 브라우저에서 받아 둔 코드를 앱이 앞에 온 지금 토큰으로 바꿔요
        if (!Guard.isOff(Guard.GPT)) try { ChatGpt.foreground(true) } catch (e: Throwable) { Guard.fail(Guard.GPT, e) }
        webCur?.let { resumeWeb(it) }   // 보는 판례보기 탭만 다시 움직여요
        // 'PC 통해서 묻기'일 때만 PC에 닿는지 30초마다 가볍게 봐요('PC 기다리는 중' 줄)
        root.removeCallbacks(probeTick)
        root.post(probeTick)
        updateWaitBar()
        failWaiting?.let { m -> failWaiting = null; root.post { if (!isFinishing) showStatus(m) } }
        for (t in tabs) {
            val s = t.session ?: continue
            if (!s.opened) continue
            s.checkOutside { reloadTab(t) }
        }
    }

    private fun reloadTab(t: Tab) {
        val i = tabs.indexOf(t)
        if (i < 0) return
        val pos = t.view?.position() ?: t.pos
        t.view?.let { content.removeView(it) }
        t.view = null
        t.session?.close()
        t.pos = pos
        val ns = DocSession(this, t.uri, this)
        t.session = ns
        ns.open()
        showStatus("다른 앱에서 바뀐 ‘${t.name}’${Josa.of(t.name, "을", "를")} 다시 불러왔어요.")
        if (i == active) updateBars()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        for ((i, t) in tabs.withIndex()) if (i != active) t.view?.release()
    }

    override fun onDestroy() {
        for (t in tabs) t.session?.close()
        Guard.attach(null)
        try { Pc.listeners.remove(pcListener) } catch (e: Throwable) { }
        try { ChatGpt.listeners.remove(gptListener) } catch (e: Throwable) { }
        try { AiCall.onLimit = null } catch (e: Throwable) { }
        try { AiCall.onFail = null; AiBusy.askPerm = null } catch (e: Throwable) { }
        try { PPrep.attach(null) } catch (e: Throwable) { }
        setPrepWeb(false)
        for (w in webTabs) {
            try { w.web?.destroy() } catch (e: Throwable) { }
            try { w.bridge?.close() } catch (e: Throwable) { }
            w.web = null; w.bridge = null
        }
        super.onDestroy()
    }

    // ───────────────────────── 톡 미리보기 · 분할 보기 · 왼쪽 서랍 · 홀짝 여백 자르기 ─────────────────────────

    /** 판례·조문 점선 짧게 톡 눌렀을 때 밝은 테마 미리보기 카드 */
    private fun showMarkPreviewDialog(v: PdfDocView, no: String, law: String, jo: String) {
        val isArt = jo.isNotBlank() && law.isNotBlank()
        val headLabel = if (isArt) ArtNo.label(law, jo) else no.replace(Regex("\\s"), "")
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.WHITE)
            setPadding(px(18f), px(16f), px(18f), px(14f))
        }
        val titleTv = TextView(this).apply {
            text = headLabel
            setTextColor(TEXT_DARK)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            typeface = Typeface.DEFAULT_BOLD
        }
        val subTv = TextView(this).apply {
            setTextColor(TEXT_GRAY)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            visibility = View.GONE
            setPadding(0, px(3f), 0, 0)
        }
        val aiTv = TextView(this).apply {
            setTextColor(ACCENT)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            visibility = View.GONE
            setPadding(px(10f), px(8f), px(10f), px(8f))
            background = GradientDrawable().apply { setColor(Color.rgb(239, 245, 255)); cornerRadius = 8 * dp }
        }
        val bodyTv = TextView(this).apply {
            text = "불러오는 중이에요…"
            setTextColor(TEXT_DARK)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            setLineSpacing(0f, 1.35f)
        }
        val sc = ScrollView(this).apply {
            addView(bodyTv, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        card.addView(titleTv)
        card.addView(subTv)
        card.addView(aiTv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = px(8f) })
        card.addView(sc, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(240f)).apply { topMargin = px(10f) })

        var copyPayload = headLabel
        val dlg = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Light_Dialog_Alert)
            .setView(card)
            .setPositiveButton("새 탭에서 열기") { d, _ ->
                d.dismiss()
                if (isArt) openArtDirect(v, law, jo) else openCaseDirect(v, no)
            }
            .setNeutralButton("복사") { d, _ ->
                copyText(copyPayload, if (isArt) "조문" else "판례")
                d.dismiss()
            }
            .setNegativeButton("닫기", null)
            .create()
        dlg.show()

        Thread({
            val res = try {
                Panrye.previewMark(no, law, jo)
            } catch (e: Throwable) {
                JSONObject().put("status", "error").put("msg", Py.msg(e))
            }
            runOnUiThread {
                if (!dlg.isShowing || isFinishing) return@runOnUiThread
                val st = res.optString("status", "")
                val t = res.optString("title", "")
                if (t.isNotEmpty()) titleTv.text = t
                if (st == "ok") {
                    val meta = listOf(res.optString("court", ""), res.optString("date", ""), res.optString("name", ""))
                        .filter { it.isNotBlank() }.joinToString(" · ")
                    if (meta.isNotEmpty()) { subTv.text = meta; subTv.visibility = View.VISIBLE }
                    val aiSum = res.optString("aiSummary", "")
                    if (aiSum.isNotEmpty()) { aiTv.text = "AI 요약: $aiSum"; aiTv.visibility = View.VISIBLE }
                    val bd = res.optString("body", "").ifEmpty { "(본문이 비어 있습니다.)" }
                    bodyTv.text = bd
                    copyPayload = listOf(t.ifEmpty { headLabel }, meta, bd).filter { it.isNotBlank() }.joinToString("\n")
                } else {
                    bodyTv.text = res.optString("msg", "미리보기를 불러오지 못했습니다. [새 탭에서 열기]를 눌러 주세요.")
                    copyPayload = headLabel
                }
            }
        }, "mark-preview").start()
    }

    /** 앱 내 좌우 분할 보기(왼쪽 PDF + 오른쪽 AI·판례·조문) 토글 */
    private fun toggleSplitMode() {
        val next = !AppSet.splitMode
        AppSet.splitMode = next
        if (next) {
            if (webCur == null) {
                webCur = homeWeb
                ensureWeb(homeWeb)
                resumeWeb(homeWeb)
            }
            if (active !in tabs.indices && tabs.isNotEmpty()) active = 0
            tabs.getOrNull(active)?.let { t ->
                if (t.session == null) {
                    val ns = DocSession(this, t.uri, this)
                    t.session = ns
                    ns.open()
                }
            }
        } else {
            // 분할 해제 시 PDF가 열려 있으면 PDF 단독 보기로, 없으면 AI 탭 단독 보기로
            if (active in tabs.indices) {
                hideWebTab()
            }
        }
        styleChips()
        updateBars()
        updateBack()
        saveSession()
    }

    /** splitMode·splitRatio에 맞춰 content / splitHandle / webHost 레이아웃 갱신 */
    private fun applySplitLayout() {
        val split = AppSet.splitMode
        splitBtn.setTextColor(if (split) Color.WHITE else TEXT_DARK)
        splitBtn.typeface = if (split) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        splitBtn.background = GradientDrawable().apply {
            cornerRadius = 7 * dp
            setColor(if (split) ACCENT else Color.WHITE)
            setStroke(max(1, px(1f)), if (split) ACCENT else Color.rgb(205, 210, 225))
        }
        val cLp = content.layoutParams as LinearLayout.LayoutParams
        val wLp = webHost.layoutParams as LinearLayout.LayoutParams
        if (split) {
            val ratio = AppSet.splitRatio
            content.visibility = View.VISIBLE
            splitHandle.visibility = View.VISIBLE
            webHost.visibility = View.VISIBLE
            cLp.width = 0; cLp.weight = ratio
            wLp.width = 0; wLp.weight = 1f - ratio
        } else if (webOn) {
            content.visibility = View.GONE
            splitHandle.visibility = View.GONE
            webHost.visibility = View.VISIBLE
            wLp.width = 0; wLp.weight = 1f
        } else {
            content.visibility = View.VISIBLE
            splitHandle.visibility = View.GONE
            webHost.visibility = View.GONE
            cLp.width = 0; cLp.weight = 1f
        }
        content.layoutParams = cLp
        webHost.layoutParams = wLp
    }

    /** 현재 쪽 책갈피 토글 및 아이콘 갱신 */
    private fun toggleCurrentBookmark() {
        val t = activeTab ?: return
        val v = t.view ?: return
        val p = v.currentPage()
        val added = BookmarkPrefs.toggle(this, t.uri, p)
        updateBookmarkIcon()
        showStatus(if (added) "${p + 1}쪽을 책갈피에 추가했어요." else "${p + 1}쪽 책갈피를 해제했어요.")
    }

    private fun updateBookmarkIcon() {
        val t = activeTab
        val v = t?.view
        if (t == null || v == null) return
        val on = BookmarkPrefs.isBookmarked(this, t.uri, v.currentPage())
        bmBtn.text = if (on) "★" else "☆"
        bmBtn.setTextColor(if (on) Color.rgb(224, 154, 0) else TEXT_GRAY)
    }

    /** PDF 왼쪽 서랍(목차 · 색별 형광펜 · 메모 · 책갈피) 열기/닫기 */
    private fun closePdfDrawer() {
        pdfDrawer?.let { content.removeView(it) }
        pdfDrawer = null
    }

    private fun togglePdfDrawer() {
        if (pdfDrawer != null) { closePdfDrawer(); return }
        val t = activeTab ?: return
        val s = t.session ?: return
        val v = t.view ?: return
        closePopup()
        closeCropPanel()

        val overlay = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(Color.argb(72, 20, 24, 34))
            isClickable = true
        }
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.WHITE)
            elevation = 10 * dp
            isClickable = true
        }
        val scrim = View(this).apply { setOnClickListener { closePdfDrawer() } }
        overlay.addView(panel, LinearLayout.LayoutParams(px(300f), ViewGroup.LayoutParams.MATCH_PARENT))
        overlay.addView(scrim, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))

        // 헤더
        val hdr = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(14f), px(10f), px(8f), px(8f))
            setBackgroundColor(BAR_BG)
        }
        hdr.addView(TextView(this).apply {
            text = "PDF 탐색"
            setTextColor(TEXT_DARK); setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f); typeface = Typeface.DEFAULT_BOLD
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        hdr.addView(TextView(this).apply {
            text = "×"
            setTextColor(TEXT_GRAY); setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            gravity = Gravity.CENTER
            setPadding(px(10f), 0, px(10f), 0)
            setOnClickListener { closePdfDrawer() }
        })
        panel.addView(hdr)

        // 4개 탭 버튼
        val tabBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(px(6f), px(6f), px(6f), px(6f))
            setBackgroundColor(BAR_BG)
        }
        val tabNames = listOf("목차", "형광펜", "메모", "책갈피")
        val tabViews = ArrayList<TextView>()
        val filterRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(10f), px(6f), px(10f), px(6f))
            visibility = View.GONE
        }
        val filterScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            visibility = View.GONE
            addView(filterRow)
        }
        val listBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(8f), px(6f), px(8f), px(16f))
        }
        val listScroll = ScrollView(this).apply {
            addView(listBox, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }

        var curTab = 0
        var hlColorFilter: Int? = null

        fun emptyHint(msg: String) = TextView(this).apply {
            text = msg
            setTextColor(TEXT_GRAY); setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            gravity = Gravity.CENTER
            setPadding(px(16f), px(28f), px(16f), px(28f))
        }

        fun jumpTo(page: Int) {
            v.goToPage(page)
            closePdfDrawer()
        }

        fun renderTab() {
            for ((idx, tv) in tabViews.withIndex()) {
                val on = idx == curTab
                tv.setTextColor(if (on) Color.WHITE else TEXT_DARK)
                tv.typeface = if (on) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                tv.background = GradientDrawable().apply {
                    cornerRadius = 7 * dp
                    setColor(if (on) ACCENT else Color.WHITE)
                    setStroke(max(1, px(1f)), if (on) ACCENT else Color.rgb(210, 214, 224))
                }
            }
            listBox.removeAllViews()
            filterScroll.visibility = if (curTab == 1) View.VISIBLE else View.GONE
            filterRow.visibility = if (curTab == 1) View.VISIBLE else View.GONE

            when (curTab) {
                0 -> {
                    val out = s.outline
                    if (out == null) {
                        listBox.addView(emptyHint("목차를 읽는 중이에요…"))
                        s.loadOutline { if (pdfDrawer != null && curTab == 0) renderTab() }
                    } else if (out.isEmpty()) {
                        listBox.addView(emptyHint("이 PDF에는 원본 목차가 없어요."))
                    } else {
                        for (item in out) {
                            val row = LinearLayout(this).apply {
                                orientation = LinearLayout.HORIZONTAL
                                gravity = Gravity.CENTER_VERTICAL
                                setPadding(px(8f + item.depth * 14f), px(8f), px(8f), px(8f))
                                setOnClickListener { jumpTo(item.page) }
                            }
                            row.addView(TextView(this).apply {
                                text = item.title
                                setTextColor(TEXT_DARK)
                                setTextSize(TypedValue.COMPLEX_UNIT_SP, if (item.depth == 0) 13.5f else 12.5f)
                                typeface = if (item.depth == 0) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                                maxLines = 2
                                ellipsize = TextUtils.TruncateAt.END
                            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                            row.addView(TextView(this).apply {
                                text = "${item.page + 1}쪽"
                                setTextColor(TEXT_GRAY); setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                                setPadding(px(8f), 0, 0, 0)
                            })
                            listBox.addView(row)
                            listBox.addView(View(this).apply { setBackgroundColor(Color.rgb(240, 241, 246)) },
                                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, max(1, px(0.7f))))
                        }
                    }
                }
                1 -> {
                    val all = ArrayList<Annot>()
                    for (p in s.pages.indices) {
                        val list = s.annots(p) ?: continue
                        for (a in list) {
                            if (a.kind == Kind.HIGHLIGHT || a.kind == Kind.UNDERLINE) all.add(a)
                        }
                    }
                    // 색별 필터 칩 구성
                    filterRow.removeAllViews()
                    val usedColors = LinkedHashSet<Int>()
                    for (m in Marks6.list) usedColors.add(m.third)
                    for (a in all) usedColors.add(a.color)
                    val allChip = TextView(this).apply {
                        text = "전체"
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                        val on = hlColorFilter == null
                        setTextColor(if (on) Color.WHITE else TEXT_DARK)
                        setPadding(px(10f), px(4f), px(10f), px(4f))
                        background = GradientDrawable().apply {
                            cornerRadius = 12 * dp
                            setColor(if (on) ACCENT else Color.rgb(242, 243, 247))
                        }
                        setOnClickListener { hlColorFilter = null; renderTab() }
                    }
                    filterRow.addView(allChip, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = px(6f) })
                    for (col in usedColors) {
                        val on = hlColorFilter == col
                        val dot = View(this).apply {
                            background = GradientDrawable().apply {
                                shape = GradientDrawable.OVAL
                                setColor(col)
                                setStroke(px(if (on) 2.5f else 1f), if (on) ACCENT else Color.rgb(185, 190, 200))
                            }
                            setOnClickListener { hlColorFilter = if (hlColorFilter == col) null else col; renderTab() }
                        }
                        filterRow.addView(dot, LinearLayout.LayoutParams(px(24f), px(24f)).apply { rightMargin = px(6f) })
                    }
                    val filtered = if (hlColorFilter == null) all else all.filter { it.color == hlColorFilter }
                    if (filtered.isEmpty()) {
                        listBox.addView(emptyHint("표시할 형광펜·밑줄이 없어요."))
                    } else {
                        for (a in filtered) {
                            val row = LinearLayout(this).apply {
                                orientation = LinearLayout.HORIZONTAL
                                gravity = Gravity.CENTER_VERTICAL
                                setPadding(px(8f), px(8f), px(8f), px(8f))
                                setOnClickListener { jumpTo(a.page) }
                            }
                            row.addView(View(this).apply {
                                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(a.color) }
                            }, LinearLayout.LayoutParams(px(12f), px(12f)).apply { rightMargin = px(8f) })
                            // 캐시된 글자 층이 있으면 띠 위치의 글자 미리보기 추출
                            var preview = ""
                            val g = s.glyphsOf(a.page)
                            if (g != null && !g.isEmpty && a.quads.isNotEmpty()) {
                                val r0 = Annot.quadRect(a.quads[0])
                                val sb = StringBuilder()
                                for (k in 0 until g.count) {
                                    val cx = (g.l[k] + g.r[k]) * 0.5f; val cy = (g.t[k] + g.b[k]) * 0.5f
                                    if (r0.contains(cx, cy)) sb.append(g.ch[k])
                                    if (sb.length >= 42) break
                                }
                                preview = sb.toString().trim()
                            }
                            if (preview.isEmpty()) {
                                val nm = Marks6.name(a.color)
                                preview = if (a.kind == Kind.UNDERLINE) "밑줄" else if (nm.isNotEmpty()) "$nm 형광펜" else "형광펜"
                            }
                            row.addView(TextView(this).apply {
                                text = "${a.page + 1}쪽  $preview"
                                setTextColor(TEXT_DARK); setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                                maxLines = 2; ellipsize = TextUtils.TruncateAt.END
                            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                            listBox.addView(row)
                            listBox.addView(View(this).apply { setBackgroundColor(Color.rgb(240, 241, 246)) },
                                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, max(1, px(0.7f))))
                        }
                    }
                }
                2 -> {
                    val notes = ArrayList<Annot>()
                    for (p in s.pages.indices) {
                        val list = s.annots(p) ?: continue
                        for (a in list) if (a.kind == Kind.NOTE || a.kind == Kind.FREETEXT) notes.add(a)
                    }
                    if (notes.isEmpty()) {
                        listBox.addView(emptyHint("작성한 메모나 글상자가 없어요."))
                    } else {
                        for (a in notes) {
                            val row = LinearLayout(this).apply {
                                orientation = LinearLayout.VERTICAL
                                setPadding(px(8f), px(8f), px(8f), px(8f))
                                setOnClickListener { jumpTo(a.page) }
                            }
                            row.addView(TextView(this).apply {
                                text = "${a.page + 1}쪽 · ${if (a.kind == Kind.NOTE) "메모" else "글상자"}"
                                setTextColor(ACCENT); setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f); typeface = Typeface.DEFAULT_BOLD
                            })
                            row.addView(TextView(this).apply {
                                text = a.text.ifBlank { "(내용 없음)" }
                                setTextColor(TEXT_DARK); setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                                maxLines = 2; ellipsize = TextUtils.TruncateAt.END
                                setPadding(0, px(2f), 0, 0)
                            })
                            listBox.addView(row)
                            listBox.addView(View(this).apply { setBackgroundColor(Color.rgb(240, 241, 246)) },
                                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, max(1, px(0.7f))))
                        }
                    }
                }
                3 -> {
                    val bms = BookmarkPrefs.load(this, t.uri).sorted()
                    if (bms.isEmpty()) {
                        listBox.addView(emptyHint("저장된 책갈피가 없어요.\n상단 ☆ 버튼을 눌러 현재 쪽을 추가해 보세요."))
                    } else {
                        for (p in bms) {
                            val row = LinearLayout(this).apply {
                                orientation = LinearLayout.HORIZONTAL
                                gravity = Gravity.CENTER_VERTICAL
                                setPadding(px(10f), px(8f), px(6f), px(8f))
                                setOnClickListener { jumpTo(p) }
                            }
                            row.addView(TextView(this).apply {
                                text = "★  ${p + 1}쪽"
                                setTextColor(TEXT_DARK); setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                            row.addView(TextView(this).apply {
                                text = "×"
                                setTextColor(TEXT_GRAY); setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
                                gravity = Gravity.CENTER
                                setPadding(px(10f), 0, px(10f), 0)
                                setOnClickListener {
                                    BookmarkPrefs.toggle(this@MainActivity, t.uri, p)
                                    updateBookmarkIcon()
                                    renderTab()
                                }
                            })
                            listBox.addView(row)
                            listBox.addView(View(this).apply { setBackgroundColor(Color.rgb(240, 241, 246)) },
                                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, max(1, px(0.7f))))
                        }
                    }
                }
            }
        }

        for ((idx, label) in tabNames.withIndex()) {
            val tv = TextView(this).apply {
                text = label
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                gravity = Gravity.CENTER
                setPadding(px(6f), px(6f), px(6f), px(6f))
                setOnClickListener {
                    curTab = idx
                    renderTab()
                    if (idx == 1 || idx == 2) s.loadAllAnnotatedPages { if (pdfDrawer != null && curTab == idx) renderTab() }
                }
            }
            tabViews.add(tv)
            tabBar.addView(tv, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                if (idx > 0) leftMargin = px(4f)
            })
        }

        panel.addView(tabBar)
        panel.addView(filterScroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        panel.addView(listScroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        pdfDrawer = overlay
        content.addView(overlay, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        renderTab()
    }

    /** 홀·짝 여백 자르기 · 왼쪽 첨부 여백 확장 · 내 프리셋 플로팅 패널 */
    private fun closeCropPanel() {
        val v = activeView
        if (v != null && v.cropEditMode) {
            v.onCropEditChanged = null
            v.setCropEdit(false)
        }
        cropPanel?.let { content.removeView(it) }
        cropPanel = null
    }

    private fun toggleCropPanel() {
        if (cropPanel != null) { closeCropPanel(); return }
        val t = activeTab ?: return
        val s = t.session ?: return
        val v = t.view ?: return
        closePopup()
        closePdfDrawer()

        var crop = v.docCrop
        var editOdd = (v.currentPage() % 2 == 0)

        fun curMargins(): CropMargins = if (crop.sameOddEven || editOdd) crop.odd else crop.even
        fun setCurMargins(m: CropMargins) {
            val c = m.clamped()
            crop = if (crop.sameOddEven) crop.copy(mode = "manual", odd = c, even = c)
            else if (editOdd) crop.copy(mode = "manual", odd = c)
            else crop.copy(mode = "manual", even = c)
            CropPrefs.save(this, t.uri, crop)
            v.updateCropEditMargins(c)
            if (!v.cropEditMode) v.setDocCrop(crop)
            updateBars()
        }

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(14f), px(12f), px(14f), px(12f))
            background = GradientDrawable().apply {
                setColor(Color.WHITE)
                cornerRadius = 14 * dp
                setStroke(max(1, px(1f)), Color.rgb(205, 212, 226))
            }
            elevation = 10 * dp
            isClickable = true
        }

        // 헤더
        val hdr = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        hdr.addView(TextView(this).apply {
            text = "여백 자르기 · 왼쪽 여백 늘리기 (보기 전용)"
            setTextColor(TEXT_DARK); setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f); typeface = Typeface.DEFAULT_BOLD
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        hdr.addView(TextView(this).apply {
            text = "적용·닫기"
            setTextColor(Color.WHITE); setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f); typeface = Typeface.DEFAULT_BOLD
            setPadding(px(10f), px(5f), px(10f), px(5f))
            background = GradientDrawable().apply { setColor(ACCENT); cornerRadius = 7 * dp }
            setOnClickListener {
                CropPrefs.save(this@MainActivity, t.uri, crop)
                v.onCropEditChanged = null
                v.setCropEdit(false)
                v.setDocCrop(crop)
                closeCropPanel()
                updateBars()
            }
        })
        card.addView(hdr)

        // 1단계: 방식
        val modeRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, px(8f), 0, 0) }
        val btnOff = TextView(this); val btnAuto = TextView(this); val btnManual = TextView(this)
        val manualBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, px(8f), 0, 0) }
        val oddBtn = TextView(this); val evenBtn = TextView(this); val sameBtn = TextView(this)
        val edTop = EditText(this); val edBot = EditText(this); val edLeft = EditText(this); val edRight = EditText(this)
        var syncingText = false

        fun fmtPct(f: Float): String = if (f == f.toInt().toFloat()) f.toInt().toString() else String.format(Locale.US, "%.1f", f)

        fun syncInputs() {
            val m = curMargins()
            syncingText = true
            edTop.setText(fmtPct(m.top))
            edBot.setText(fmtPct(m.bottom))
            edLeft.setText(fmtPct(m.left))
            edRight.setText(fmtPct(m.right))
            syncingText = false
        }

        fun styleToggle(tv: TextView, on: Boolean) {
            tv.setTextColor(if (on) Color.WHITE else TEXT_DARK)
            tv.typeface = if (on) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            tv.background = GradientDrawable().apply {
                cornerRadius = 7 * dp
                setColor(if (on) ACCENT else Color.WHITE)
                setStroke(max(1, px(1f)), if (on) ACCENT else Color.rgb(205, 210, 222))
            }
        }

        fun refreshPanel() {
            styleToggle(btnOff, crop.mode == "off")
            styleToggle(btnAuto, crop.mode == "auto")
            styleToggle(btnManual, crop.mode == "manual")
            manualBox.visibility = if (crop.mode == "manual") View.VISIBLE else View.GONE
            styleToggle(oddBtn, !crop.sameOddEven && editOdd)
            styleToggle(evenBtn, !crop.sameOddEven && !editOdd)
            styleToggle(sameBtn, crop.sameOddEven)
            syncInputs()
            if (crop.mode == "manual") {
                v.onCropEditChanged = { nm ->
                    setCurMargins(nm)
                    syncInputs()
                }
                v.setCropEdit(true, curMargins())
            } else {
                v.onCropEditChanged = null
                v.setCropEdit(false)
                v.setDocCrop(crop)
            }
        }

        for ((tv, label) in listOf(btnOff to "끄기 (원본)", btnAuto to "자동 (홀·짝 자동)", btnManual to "직접 정하기")) {
            tv.text = label
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            tv.gravity = Gravity.CENTER
            tv.setPadding(px(8f), px(7f), px(8f), px(7f))
            modeRow.addView(tv, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                if (tv !== btnOff) leftMargin = px(6f)
            })
        }
        btnOff.setOnClickListener {
            crop = crop.copy(mode = "off")
            CropPrefs.save(this, t.uri, crop)
            refreshPanel()
            updateBars()
        }
        btnAuto.setOnClickListener {
            showStatus("홀수·짝수 쪽 여백을 자동으로 계산하는 중이에요…")
            CropDetector.estimate(this, s) { est ->
                if (cropPanel == null || isFinishing) return@estimate
                crop = est
                CropPrefs.save(this, t.uri, crop)
                refreshPanel()
                updateBars()
                showStatus("홀·짝 자동 여백을 적용했어요.")
            }
        }
        btnManual.setOnClickListener {
            crop = crop.copy(mode = "manual")
            CropPrefs.save(this, t.uri, crop)
            refreshPanel()
            updateBars()
        }
        card.addView(modeRow)

        // 2단계: 직접 정하기 (홀수/짝수/같게 + 4변 숫자 칸)
        val parityRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for ((tv, label) in listOf(oddBtn to "홀수 쪽", evenBtn to "짝수 쪽", sameBtn to "모든 쪽 같게")) {
            tv.text = label
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            tv.gravity = Gravity.CENTER
            tv.setPadding(px(6f), px(6f), px(6f), px(6f))
            parityRow.addView(tv, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                if (tv !== oddBtn) leftMargin = px(5f)
            })
        }
        oddBtn.setOnClickListener { crop = crop.copy(sameOddEven = false); editOdd = true; refreshPanel() }
        evenBtn.setOnClickListener { crop = crop.copy(sameOddEven = false); editOdd = false; refreshPanel() }
        sameBtn.setOnClickListener {
            val m = curMargins()
            crop = crop.copy(sameOddEven = true, odd = m, even = m)
            CropPrefs.save(this, t.uri, crop)
            refreshPanel()
        }
        manualBox.addView(parityRow)

        fun numCell(label: String, ed: EditText, getter: () -> Float, setter: (Float) -> Unit): LinearLayout {
            val col = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            col.addView(TextView(this).apply {
                text = label; setTextColor(TEXT_DARK); setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            }, LinearLayout.LayoutParams(px(36f), ViewGroup.LayoutParams.WRAP_CONTENT))
            val minus = TextView(this).apply {
                text = "−"; setTextColor(TEXT_DARK); setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f); gravity = Gravity.CENTER
                background = GradientDrawable().apply { cornerRadius = 6 * dp; setColor(BAR_BG) }
                setOnClickListener { setter((getter() - 1f).coerceIn(-40f, 45f)); syncInputs() }
            }
            ed.apply {
                setTextColor(TEXT_DARK); setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f); gravity = Gravity.CENTER
                inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL or InputType.TYPE_NUMBER_FLAG_SIGNED
                setPadding(px(4f), px(2f), px(4f), px(2f))
                background = GradientDrawable().apply { cornerRadius = 6 * dp; setColor(Color.WHITE); setStroke(max(1, px(1f)), Color.rgb(205, 210, 222)) }
                addTextChangedListener(object : TextWatcher {
                    override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                    override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                    override fun afterTextChanged(s: Editable?) {
                        if (syncingText) return
                        val parsed = s?.toString()?.trim()?.toFloatOrNull() ?: return
                        setter(parsed.coerceIn(-40f, 45f))
                    }
                })
            }
            val plus = TextView(this).apply {
                text = "+"; setTextColor(TEXT_DARK); setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f); gravity = Gravity.CENTER
                background = GradientDrawable().apply { cornerRadius = 6 * dp; setColor(BAR_BG) }
                setOnClickListener { setter((getter() + 1f).coerceIn(-40f, 45f)); syncInputs() }
            }
            col.addView(minus, LinearLayout.LayoutParams(px(28f), px(28f)))
            col.addView(ed, LinearLayout.LayoutParams(px(48f), px(28f)).apply { leftMargin = px(3f); rightMargin = px(3f) })
            col.addView(plus, LinearLayout.LayoutParams(px(28f), px(28f)))
            col.addView(TextView(this).apply { text = "%"; setTextColor(TEXT_GRAY); setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f); setPadding(px(2f), 0, 0, 0) })
            return col
        }

        val grid1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, px(7f), 0, 0) }
        grid1.addView(numCell("위", edTop, { curMargins().top }, { setCurMargins(curMargins().copy(top = it)) }),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        grid1.addView(numCell("아래", edBot, { curMargins().bottom }, { setCurMargins(curMargins().copy(bottom = it)) }),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val grid2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, px(6f), 0, 0) }
        grid2.addView(numCell("왼쪽", edLeft, { curMargins().left }, { setCurMargins(curMargins().copy(left = it)) }),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        grid2.addView(numCell("오른쪽", edRight, { curMargins().right }, { setCurMargins(curMargins().copy(right = it)) }),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        manualBox.addView(grid1)
        manualBox.addView(grid2)
        manualBox.addView(TextView(this).apply {
            text = "양수(0–45%): 자르기 / 음수(-40–0%): 빈 여백 늘리기 (첨부·필기 공간). PDF 위 파란 점선도 끌 수 있어요."
            setTextColor(TEXT_GRAY); setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setPadding(0, px(6f), 0, 0)
        })
        card.addView(manualBox)

        // 3단계: 내 프리셋
        val presetRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, px(8f), 0, 0) }
        fun pBtn(label: String, act: () -> Unit) = TextView(this).apply {
            text = label; setTextColor(ACCENT); setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f); gravity = Gravity.CENTER
            setPadding(px(8f), px(6f), px(8f), px(6f))
            background = GradientDrawable().apply { cornerRadius = 7 * dp; setColor(Color.rgb(242, 245, 255)) }
            setOnClickListener { act() }
        }
        presetRow.addView(pBtn("기본 프리셋 저장") {
            CropPrefs.savePreset(this, crop)
            showStatus("현재 여백 설정을 내 기본 프리셋으로 저장했어요.")
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        presetRow.addView(pBtn("내 프리셋 적용") {
            val pr = CropPrefs.loadPreset(this)
            if (pr == null) showStatus("저장된 기본 프리셋이 아직 없어요.")
            else {
                crop = pr
                CropPrefs.save(this, t.uri, crop)
                refreshPanel()
                updateBars()
                showStatus("내 기본 프리셋을 적용했어요.")
            }
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = px(5f) })
        presetRow.addView(pBtn("초기화") {
            crop = DocCrop()
            CropPrefs.save(this, t.uri, crop)
            refreshPanel()
            updateBars()
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = px(5f) })
        card.addView(presetRow)

        val lp = FrameLayout.LayoutParams(min(px(460f), max(px(320f), content.width - px(24f))), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
        lp.bottomMargin = px(12f)
        cropPanel = card
        content.addView(card, lp)
        refreshPanel()
    }
}
