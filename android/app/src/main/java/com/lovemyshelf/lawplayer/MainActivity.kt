package com.lovemyshelf.lawplayer

import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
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
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.text.style.BackgroundColorSpan
import android.text.style.StyleSpan
import android.text.style.ForegroundColorSpan
import android.text.SpannableString
import android.graphics.RectF
import android.os.SystemClock
import android.widget.BaseAdapter
import android.widget.ListView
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
import kotlin.math.abs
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
        private const val REQ_LAW_IMG = 13
        /** 자료 보내기·받기: PC QR 찍기, 파일로 내보내기, 파일에서 받기 */
        private const val REQ_XFER_SHOT = 14
        private const val REQ_XFER_OUT = 15
        private const val REQ_XFER_IN = 16
        private const val REQ_MYREF = 17
        private const val REQ_FONT = 18
        private const val REQ_LAW_FILE = 19
        /** 시험: 안드로이드 PdfRenderer 대신 쪽 바탕 그림을 주는 곳(쪽, 폭, 높이) */
        @Volatile internal var pageBmpForTest: ((Int, Int, Int) -> android.graphics.Bitmap?)? = null
        private val BAR_BG get() = LawUi.PANEL
        private val TEXT_DARK get() = LawUi.TEXT
        private val TEXT_GRAY get() = LawUi.SUBTLE
        private val ACCENT get() = LawUi.ACCENT
        /** 펜 도구를 모아 두는 쿨그레이 둥근 띠 */
        private val PILL_BG get() = LawUi.RAISED
    }

    private inner class Tab(val uri: Uri, var name: String, var pos: FloatArray) {
        var session: DocSession? = null
        var view: PdfDocView? = null
        lateinit var chip: LinearLayout
        lateinit var label: TextView
    }

    private val dp by lazy { resources.displayMetrics.density }
    private fun px(v: Float) = (v * dp).roundToInt()

    private lateinit var rootFrame: FrameLayout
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
    private lateinit var lawHost: LawTabHost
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
    /** 도구 줄에 둔 저장한 꾸미기 단추들 */
    private lateinit var boxRow: LinearLayout
    private var searchBtn: IconButton? = null
    private val boxButtons = HashMap<String, StyleChip>()
    private val markButtons = HashMap<String, IconButton>()

    // 손가락으로 누른 띠
    private var band: Annot? = null

    // 네이티브 판례·조문·법리·AI 채팅 탭 목록
    private val lawTabs = ArrayList<LawTab>()
    /** 보고 있는 판례·채팅 탭(PDF 단독 보기이면 null) */
    private var lawCur: LawTab? = null
    private val lawOn: Boolean get() = lawCur != null
    private val probeTick = object : Runnable {
        override fun run() { if (!Guard.isOff(Guard.PC) && AppSet.aiWhere == "pc") Pc.probeSoon(); root.postDelayed(this, 30_000) }
    }
    private val pcListener: () -> Unit = { runOnUiThread { updateWaitBar() } }
    private val gptListener: (String) -> Unit = { msg -> runOnUiThread { if (msg.isNotEmpty()) showStatus(msg); gptWelcome(); LawSet.notifyListeners() } }
    private var limitShownAt = 0L
    /** 노트앱이 뒤에 있을 때 실패한 AI 묻기의 글(앞에 오면 노란 줄에 보여요) */
    private var failWaiting: String? = null
    private var lawImgCb: ((List<String>) -> Unit)? = null
    /** [파일] 고르기 창에서 받은 것을 돌려줄 곳 */
    private var lawFileCb: ((List<String>, List<AiFiles.Att>) -> Unit)? = null
    /** 새 탭의 [PDF 열기]: 고른 PDF를 이 탭 자리에서 열어요 */
    private var pdfHere: LawTab? = null
    private var camShot: Uri? = null   // '사진 찍기'로 갔을 때 카메라 앱이 쓸 자리(앱 캐시)
    private var xferShot: Uri? = null   // [PC QR 찍기]로 갔을 때 카메라 앱이 쓸 자리(앱 캐시)
    @Volatile private var xferBusy = false

    private val tabs = ArrayList<Tab>()
    private var active = -1
    override var tool = ToolType.PEN
        private set
    private lateinit var styles: HashMap<ToolType, ToolStyle>
    private var imeBottom = 0

    // 열린 글상자
    private class TextEdit(val view: PdfDocView, val page: Int, val existing: Annot?, val box: Annot, val minH: Float,
                           val edit: EditText, val frame: FrameLayout) {
        /** 지금 칠해 둔 바탕·테두리(같으면 다시 만들지 않아요) */
        var bgKey: String? = null
    }
    private var textEdit: TextEdit? = null

    // 열린 메모
    private class NoteOpen(val view: PdfDocView, val annot: Annot, val isNew: Boolean, val card: View, val edit: EditText)
    private var noteOpen: NoteOpen? = null

    private var viewer: View? = null
    private var popup: PopupWindow? = null
    private var backCb: Any? = null
    private val hideStatus = Runnable { statusView.visibility = View.GONE }

    /** 보고 있는 PDF 탭(분할 보기 중이거나 PDF 단일 보기일 때) */
    private val activeTab: Tab? get() = if (lawOn && !AppSet.splitMode) null else tabs.getOrNull(active)
    private val activeView: PdfDocView? get() = activeTab?.view

    // ───────────────────────── 시작 ─────────────────────────

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        LawFonts.init(this)
        PDFBoxResourceLoader.init(applicationContext)
        AppSet.init(this)
        // 확장 기능 초기화는 개별 예외 격리(Guard)로 감싸 실패 시 해당 기능만 비활성화합니다.
        Guard.run(Guard.KEYS) { Keys.init(this) }
        Guard.run(Guard.PANRYE) { Panrye.init(this); LawSet.init() }
        LawApi.recentCopyFile = java.io.File(filesDir, "recent-copy.json")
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
        // 태블릿 미리 준비: 순수 Kotlin 백그라운드 워커(PrepWorker)를 PPrep에 연결합니다.
        Guard.run(Guard.PANRYE) { PPrep.attach { on -> PrepWorker.setRunning(on) }; PPrep.resume() }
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

        // 탭 추가 +: 마지막 탭 바로 뒤(탭이 줄보다 많으면 줄 오른쪽 끝)
        plusBtn = IconButton(this, IconButton.Icon.PLUS).apply {
            contentDescription = "새 탭"; tooltipText = "새 탭"
            setOnClickListener { openNewTab() }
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
            if (t == ToolType.TEXT) {
                boxRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
                pill.addView(boxRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT))
            }
        }
        rebuildMarks()
        boxStyleId = getSharedPreferences("ui", MODE_PRIVATE).getString("boxStyle", "") ?: ""
        rebuildBoxStyles()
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
        searchBtn = IconButton(this, IconButton.Icon.SEARCH).apply {
            contentDescription = "찾기"; tooltipText = "찾기: 본문·글상자·메모"
            setOnClickListener { toggleSearch() }
        }
        toolLine.addView(searchBtn, LinearLayout.LayoutParams(px(40f), ViewGroup.LayoutParams.MATCH_PARENT))
        toolLine.addView(undoBtn, LinearLayout.LayoutParams(px(40f), ViewGroup.LayoutParams.MATCH_PARENT))
        toolLine.addView(redoBtn, LinearLayout.LayoutParams(px(40f), ViewGroup.LayoutParams.MATCH_PARENT))
        // 설정 및 설명: 둘째 줄 오른쪽 끝. AI(판례보기) 탭에서는 화면 안의 [⚙ 설정 및 설명] 버튼 하나로 통일하고 숨겨요.
        moreBtn = IconButton(this, IconButton.Icon.MORE).apply {
            contentDescription = "설정 및 설명"; tooltipText = "설정 및 설명"
        }
        moreBtn.setOnClickListener { openUnifiedSettings("pdf") }
        toolLine.addView(moreBtn, LinearLayout.LayoutParams(px(40f), ViewGroup.LayoutParams.MATCH_PARENT))

        root.addView(toolLine, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(40f)))
        root.addView(View(this).apply { setBackgroundColor(LawUi.LINE) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, max(1, px(1f))))

        content = FrameLayout(this).apply { setBackgroundColor(LawUi.PAPER) }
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

        // 좌우 분할 컨테이너 (왼쪽 content[PDF] + 가운데 드래그 막대 8dp + 오른쪽 lawHost[네이티브 AI·판례·조문])
        splitContainer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(LawUi.LINE)
        }
        splitHandle = View(this).apply {
            setBackgroundColor(LawUi.STRONG_LINE)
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
        lawHost = LawTabHost(this, lawNav).apply {
            visibility = View.GONE
            onCaseShown = { v, no -> onLawCaseShown(v, no) }
        }
        LawSettingsDialog.noticeFallback = { msg, ms -> if (::lawHost.isInitialized) lawHost.toast(msg, ms) }
        splitContainer.addView(content, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        splitContainer.addView(splitHandle, LinearLayout.LayoutParams(px(8f), ViewGroup.LayoutParams.MATCH_PARENT))
        splitContainer.addView(lawHost, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        root.addView(splitContainer, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        rootFrame = FrameLayout(this)
        rootFrame.addView(root, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        LawFonts.applyTree(root)
        setContentView(rootFrame)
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

    /** AI·판례 단독 탭에서는 중복 ⋮ 버튼을 숨기고, PDF 탭(또는 나란히 보기)에서는 둘째 줄 끝에 보여요 */
    private fun placeMore() {
        moreBtn.visibility = if (lawOn && !AppSet.splitMode) View.GONE else View.VISIBLE
        if (moreBtn.parent === toolLine) return
        (moreBtn.parent as? ViewGroup)?.removeView(moreBtn)
        toolLine.addView(moreBtn, LinearLayout.LayoutParams(px(40f), ViewGroup.LayoutParams.MATCH_PARENT))
    }

    private fun chipBg(on: Boolean) = GradientDrawable().apply {
        cornerRadius = 7 * dp
        setColor(if (on) LawUi.ACCENT_TINT else Color.TRANSPARENT)
        if (on) setStroke(max(1, px(1.2f)), LawUi.ACCENT)
    }

    private fun styleChips() {
        val split = AppSet.splitMode
        for (w in lawTabs) {
            val on = w === lawCur
            w.chip.background = chipBg(on)
            w.label.setTextColor(if (on) LawUi.ACCENT else TEXT_GRAY)
            w.label.typeface = if (on) LawFonts.semiBold else LawFonts.regular
        }
        for ((i, t) in tabs.withIndex()) {
            val on = (split || !lawOn) && i == active
            t.chip.background = chipBg(on)
            t.label.setTextColor(if (on) LawUi.ACCENT else TEXT_GRAY)
            t.label.typeface = if (on) LawFonts.semiBold else LawFonts.regular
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
        if (i != active) closeSearch()
        if (i !in tabs.indices) return
        commitEditors()
        closePopup()
        closePdfDrawer()
        closeCropPanel()
        if (lawOn && !AppSet.splitMode) hideLawTab()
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
        noteRecent(t)
        saveSession()
    }

    // ───────────────────────── 새 탭 ─────────────────────────

    /** [+]: 새 채팅 탭(입력 칸·[PDF 열기]·최근 PDF)을 열어 앞에 둬요 */
    private fun openNewTab() {
        commitEditors()
        closePopup()
        val lt = newChatTab()
        lt.retPdf = if (!lawOn) tabs.getOrNull(active) else null
        lt.retLaw = if (lt.retPdf == null) lawCur else null
        lt.jumpIdx = -1
        showLawTab(lt)
        updateBack()
    }

    /** 최근 PDF(새 탭 목록): 본 때를 적어 두고, 최근 순으로 60개까지 */
    private fun noteRecent(t: Tab) {
        val ui = getSharedPreferences("ui", MODE_PRIVATE)
        val old = try { JSONArray(ui.getString("recentPdf", "[]") ?: "[]") } catch (_: Exception) { JSONArray() }
        val u = t.uri.toString()
        val out = JSONArray().put(JSONObject().put("u", u).put("n", t.name).put("t", System.currentTimeMillis()))
        for (i in 0 until old.length()) {
            val o = old.optJSONObject(i) ?: continue
            if (o.optString("u") != u && out.length() < 60) out.put(o)
        }
        ui.edit().putString("recentPdf", out.toString()).apply()
    }

    /** 최근 PDF 가운데 아직 열 수 있는 것(권한이 남은 것) */
    private fun recentList(): List<Triple<String, String, Long>> {
        val perms = try { contentResolver.persistedUriPermissions.map { it.uri.toString() }.toSet() } catch (_: Exception) { emptySet() }
        val arr = try { JSONArray(getSharedPreferences("ui", MODE_PRIVATE).getString("recentPdf", "[]") ?: "[]") } catch (_: Exception) { JSONArray() }
        val out = ArrayList<Triple<String, String, Long>>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val u = o.optString("u")
            if (u.isEmpty() || u !in perms) continue
            out.add(Triple(u, o.optString("n", "PDF"), o.optLong("t", 0L)))
        }
        return out
    }

    /** 새 탭 자리에서 PDF를 열어요. 이미 다른 탭에 열려 있으면 그 탭으로 가고 새 탭은 닫아요. */
    private fun pdfIntoNewTab(lt: LawTab, u: Uri) {
        val at = tabsRow.indexOfChild(lt.chip)
        val existing = tabs.firstOrNull { it.uri == u }
        dropLawTabQuiet(lt)
        if (existing != null) { activate(tabs.indexOf(existing)); updateBack(); return }
        val t = openTab(u, null, false)
        if (at >= 0) {
            val lp = t.chip.layoutParams
            tabsRow.removeView(t.chip)
            tabsRow.addView(t.chip, min(at, tabsRow.childCount), lp)
        }
        activate(tabs.indexOf(t))
        updateBack()
    }

    /** 새 탭을 아무 데로도 옮기지 않고 없애요(그 자리에 PDF를 열 때) */
    private fun dropLawTabQuiet(lt: LawTab) {
        if (lt.main || lt !in lawTabs) return
        lawTabs.remove(lt)
        tabsRow.removeView(lt.chip)
        (lt.view as? LawDestroyable)?.destroy()
        lt.view = null
        for (o in lawTabs) if (o.retLaw === lt) o.retLaw = null
        if (lawCur === lt) {
            lawCur = null
            if (AppSet.splitMode) showLawTab(recentLaw() ?: newChatTab()) else hideLawTab()
        }
    }

    /** 가장 최근에 본 판례·조문·법리·채팅 탭 */
    private fun recentLaw(): LawTab? = lawTabs.maxByOrNull { it.shownAt }

    /** 새 채팅 탭(아직 보이지 않음) */
    private fun newChatTab(): LawTab = newLawTab("chat", "새 채팅", "#chat?new=" + java.lang.Long.toString(System.currentTimeMillis(), 36))

    /** 이 주소의 채팅을 이미 보고 있는 탭 */
    private fun chatTabFor(hash: String): LawTab? = lawTabs.firstOrNull { it.kind == "chat" && it.hash == hash }

    /** 채팅 탭을 열어요(같은 채팅을 연 탭이 있으면 그 탭) */
    private fun openChatTabAt(hash: String, back: Tab? = null): LawTab {
        val lt = chatTabFor(hash) ?: newLawTab("chat", "새 채팅", hash)
        lt.retPdf = back
        lt.retLaw = if (back == null) lawCur else null
        lt.jumpIdx = -1
        showLawTab(lt)
        (lt.view as? ChatView)?.let { setLawName(lt, it.tabTitle()) }
        updateBack()
        return lt
    }

    /** 새 채팅 탭을 열고 입력 칸에 글을 넣어요. 보내지 않아요. back은 닫을 때 돌아갈 PDF 탭. */
    private fun openAskTab(text: String, imgs: List<String>, back: Tab?) {
        val lt = openChatTabAt("#chat?new=" + java.lang.Long.toString(System.currentTimeMillis(), 36), back)
        (lt.view as? ChatView)?.prefill(text, imgs)
    }

    /** 새 채팅 탭을 열고 고른 글을 인용 칩으로 붙여요(보내지 않음). */
    private fun openQuoteTab(text: String, no: String, imgs: List<String>, back: Tab?) {
        val lt = openChatTabAt("#chat?new=" + java.lang.Long.toString(System.currentTimeMillis(), 36), back)
        (lt.view as? ChatView)?.quote(text, no, imgs)
    }

    /** PDF에서 고른 글로 [이 법리 AI에게 질문하기]: 새 채팅에 고른 글을 인용으로, 글을 못 읽었거나 그림 보내기를 켰으면 고른 부분 그림도 */
    private fun askAiFromPdf(v: PdfDocView, no: String, text: String, img: String?) {
        val t = text.replace(Regex("\\s+"), " ").trim()
        val imgs = if (img != null && (t.isEmpty() || AppSet.pdfSendImg)) listOf(img) else emptyList()
        if (t.isEmpty() && imgs.isEmpty()) {
            showStatus(if (AppSet.aiReadScan || AppSet.aiPaint) "고른 곳의 글을 읽지 못했어요. 스캔한 쪽은 AI가 그 쪽을 읽은 뒤에 다시 눌러 주세요."
                else "고른 곳의 글을 읽지 못했어요. 스캔한 쪽은 AI ▾의 '글자 고를 수 없는 PDF'를 켜야 읽어요.")
            return
        }
        val back = tabs.getOrNull(active)?.takeIf { it.view === v && (AppSet.splitMode || !lawOn) }
        openQuoteTab(t, no, imgs, back)
    }

    // ───────────────────────── [파일] 고르기 ─────────────────────────

    private fun isCoarse(): Boolean = resources.configuration.touchscreen != android.content.res.Configuration.TOUCHSCREEN_NOTOUCH

    /** [파일]: 태블릿은 고르기 줄(사진 고르기·사진 찍기·파일 고르기·열린 PDF의 지금 쪽), 마우스는 파일 고르기 창 */
    private fun pickFilesAt(anchor: View, cb: (List<String>, List<AiFiles.Att>) -> Unit) {
        if (!isCoarse()) { pickAnyFiles(cb); return }
        val items = arrayListOf<Pair<String, () -> Unit>>(
            "사진 고르기" to { pickLawImages(false, plain = true) { cb(it, emptyList()) } },
            "사진 찍기" to { pickLawImages(true) { cb(it, emptyList()) } },
            "파일 고르기" to { pickAnyFiles(cb) })
        if (tabs.isNotEmpty()) items.add("열린 PDF의 지금 쪽" to { pickOpenPage(anchor, cb) })
        showRowAt(anchor, items, horizontal = true)
    }

    /** 단추 곁에 뜨는 줄(가로) 또는 목록(세로). 아래가 좁으면 위로 띄워요. */
    private fun showRowAt(anchor: View, items: List<Pair<String, () -> Unit>>, horizontal: Boolean) {
        closePopup()
        val box = LinearLayout(this).apply {
            orientation = if (horizontal) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
            setPadding(px(6f), px(2f), px(6f), px(2f))
            background = GradientDrawable().apply { setColor(Color.WHITE); cornerRadius = 12 * dp; setStroke(max(1, px(1f)), Color.rgb(220, 220, 228)) }
        }
        val pw = PopupWindow(box, ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, true)
        for ((label, act) in items) box.addView(menuItem(label) { pw.dismiss(); act() }.apply {
            setPadding(px(12f), px(10f), px(12f), px(10f))
            if (!horizontal) minWidth = px(200f)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.MIDDLE
            if (!horizontal) maxWidth = px(360f)
        })
        pw.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        pw.isOutsideTouchable = true
        pw.elevation = 8 * dp
        pw.setOnDismissListener { if (popup === pw) popup = null }
        box.measure(View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        val loc = IntArray(2)
        anchor.getLocationInWindow(loc)
        val rh = root.height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
        val below = loc[1] + anchor.height + box.measuredHeight + px(8f) <= rh
        val yOff = if (below) px(4f) else -(anchor.height + box.measuredHeight + px(4f))
        popup = pw
        try { pw.showAsDropDown(anchor, anchor.width - box.measuredWidth, yOff) } catch (_: Exception) { }
    }

    /** 열린 PDF의 지금 쪽: PDF 탭이 하나면 바로, 여럿이면 PDF 이름 목록에서 골라요 */
    private fun pickOpenPage(anchor: View, cb: (List<String>, List<AiFiles.Att>) -> Unit) {
        val got: (AiFiles.Att?) -> Unit = { a ->
            if (a != null) cb(emptyList(), listOf(a)) else lawToast("그 PDF의 쪽을 붙이지 못했어요. PDF 탭을 한 번 연 뒤 다시 해 주세요.", 4000L)
        }
        if (tabs.size == 1) { grabOpenPage(tabs[0], got); return }
        showRowAt(anchor, tabs.map { t -> t.name to { grabOpenPage(t, got) } }, horizontal = false)
    }

    /** 열린 PDF 통째로(프로젝트 파일 넣기): PDF 탭이 하나면 바로, 여럿이면 PDF 이름 목록에서 골라요 */
    private fun pickWholePdf(anchor: View, cb: (List<AiFiles.Att>) -> Unit) {
        fun grab(t: Tab) {
            lawToast("'${t.name}'을 넣는 중이에요.", 2000L)
            Thread({
                val r: Pair<AiFiles.Att?, String> = try {
                    val raw = contentResolver.openInputStream(t.uri)?.use { it.readBytes() } ?: throw IllegalStateException("PDF를 읽지 못했어요.")
                    Pair(AiFiles.attach(t.name, raw, "application/pdf"), "")
                } catch (e: IllegalArgumentException) { Pair(null, e.message ?: "PDF를 넣지 못했어요.") }
                  catch (e: Throwable) { Pair(null, "PDF를 읽지 못했어요. PDF 탭을 한 번 연 뒤 다시 해 주세요.") }
                runOnUiThread { if (r.first != null) cb(listOf(r.first!!)) else lawToast(r.second, 4000L) }
            }, "pdf-attach").start()
        }
        if (tabs.size == 1) { grab(tabs[0]); return }
        showRowAt(anchor, tabs.map { t -> t.name to { grab(t) } }, horizontal = false)
    }

    /**
     * PDF 탭의 지금 쪽을 붙일 파일로: 필기(형광펜·펜·글상자 등)까지 그린 쪽 그림과 그 쪽 글.
     * 글은 찾기 색인과 같은 글자 층(PdfStore.textLayer)에서 뽑아요. 탭을 아직 열지 않았으면 PDF를 잠깐 따로 열어 읽어요.
     */
    private fun grabOpenPage(t: Tab, done: (AiFiles.Att?) -> Unit) {
        val p0 = t.view?.currentPage() ?: (t.pos.getOrNull(0)?.toInt() ?: 0)
        val ses = t.session?.takeIf { it.opened && it.pages.isNotEmpty() }
        lawToast("'${t.name}' ${p0 + 1}쪽을 붙이는 중이에요.", 2000L)
        if (ses != null) {
            val p = p0.coerceIn(0, ses.pages.size - 1)
            val pi = ses.pages[p]
            val shown = ses.annots(p)?.let { ArrayList(it) }
            ses.onDoc({ st ->
                Pair(try { st.textLayer(p, false).text } catch (_: Throwable) { "" },
                    if (shown == null) (try { st.loadAnnots(p) } catch (_: Throwable) { null }) else null)
            }) { r ->
                val text = r?.first ?: ""
                val an: List<Annot> = shown ?: r?.second ?: emptyList()
                Thread({
                    val a = try { pageAtt(t, p, pi, an, text) } catch (_: Throwable) { null }
                    runOnUiThread { done(a) }
                }, "page-attach").start()
            }
            return
        }
        Thread({
            var st: PdfStore? = null
            val a = try {
                val s = PdfStore(this, t.uri, java.util.concurrent.atomic.AtomicInteger(1)) { }
                st = s
                val pages = s.open()
                val p = p0.coerceIn(0, pages.size - 1)
                pageAtt(t, p, pages[p], s.loadAnnots(p) ?: emptyList(), try { s.textLayer(p, false).text } catch (_: Throwable) { "" })
            } catch (_: Throwable) { null } finally { try { st?.close() } catch (_: Throwable) { } }
            runOnUiThread { done(a) }
        }, "page-attach").start()
    }

    /** 쪽 그림(필기 포함, 긴 변 1600px 안팎)을 그려 붙일 파일로 */
    private fun pageAtt(t: Tab, p: Int, pi: PageInfo, annots: List<Annot>, text: String): AiFiles.Att? {
        val s = (1600f / max(pi.w, pi.h)).coerceIn(1f, 3f)
        val bw = max(1, (pi.w * s).roundToInt()); val bh = max(1, (pi.h * s).roundToInt())
        val bmp = pageBase(t.uri, p, bw, bh) ?: return null
        val c = android.graphics.Canvas(bmp)
        c.scale(bw / pi.w, bh / pi.h)
        val hide = AppSet.aiHidden
        for (a in annots) if (!(hide && a.isAi)) try { AnnotPainter.draw(c, a) { } } catch (_: Throwable) { }
        val bo = java.io.ByteArrayOutputStream()
        bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 88, bo)
        bmp.recycle()
        return AiFiles.pageAtt(t.name, p + 1, bo.toByteArray(), "jpg", text)
    }

    /** PDF 쪽 p를 bw×bh 흰 바탕 그림으로(필기 없이) */
    private fun pageBase(uri: Uri, p: Int, bw: Int, bh: Int): android.graphics.Bitmap? {
        pageBmpForTest?.let { return it(p, bw, bh) }
        val fd = contentResolver.openFileDescriptor(uri, "r") ?: return null
        fd.use { pfd ->
            android.graphics.pdf.PdfRenderer(pfd).use { r ->
                if (p !in 0 until r.pageCount) return null
                val bmp = android.graphics.Bitmap.createBitmap(bw, bh, android.graphics.Bitmap.Config.ARGB_8888)
                bmp.eraseColor(Color.WHITE)
                r.openPage(p).use { page ->
                    val m = android.graphics.Matrix()
                    m.setScale(bw / page.width.toFloat(), bh / page.height.toFloat())
                    PageDraw.render(page, bmp, m)
                }
                return bmp
            }
        }
    }

    /** 모든 파일 고르기 창(여러 개). 그림은 그림으로, 그 밖은 붙인 파일로 돌려줘요. */
    private fun pickAnyFiles(cb: (List<String>, List<AiFiles.Att>) -> Unit) {
        lawFileCb = cb
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        }
        try { startActivityForResult(i, REQ_LAW_FILE) } catch (e: Exception) {
            lawFileCb = null
            showStatus("파일 고르는 화면을 열지 못했어요.")
        }
    }

    // ───────────────────────── 네이티브 판례·조문·법리·질문 다중 탭 ─────────────────────────

    /**
     * 네이티브 판례·조문·법리·AI 채팅 탭 상태.
     * kind: case(판례) · art(조문) · rule(법리) · lone(이 법리만 정리) · chat(AI 채팅) · paper(종이 묶음)
     */
    private inner class LawTab(val main: Boolean, var kind: String, var name: String, var hash: String) {
        var view: View? = null
        var lone: LoneReq? = null
        var artLaw: String = ""
        var artJo: String = ""
        var artDate: String = ""
        var ruleText: String = ""
        var ruleCtx: String = ""
        /** 법리 탭을 연 곳(PDF 파일 이름 등). 주소의 f. */
        var ruleFrom: String = ""
        var ruleImgKey: String = ""
        /** 채팅 탭을 처음 그릴 때 바로 물을 질문 */
        var chatQ: String = ""
        /** 마지막으로 보인 때(ms). 탭을 닫을 때·분할 보기를 켤 때 갈 곳을 고르는 데 써요. */
        var shownAt: Long = 0L
        var paperSubj: String = ""
        var retPdf: Tab? = null
        var retLaw: LawTab? = null
        /** 연 곳에서 이 탭으로 왔을 때 판례 화면 기록의 자리. 그 뒤로 더 가지 않았으면 뒤로 가기가 연 곳으로 돌아가요. */
        var jumpIdx = -1
        var caseNo: String = ""
        /** 판례 화면 위 창(종이 묶음 창)과 그 종류("pp") */
        var win: View? = null
        var winKind: String = ""
        /** 이 탭을 처음 보일 때 종이 묶음 창을 다시 띄울지 봤는지 */
        var winChecked: Boolean = false
        /** 판례를 다 열면 그 탭에서 시작할 '이 법리만 정리' */
        var pendingLone: LoneReq? = null
        lateinit var chip: LinearLayout
        lateinit var label: TextView
    }

    /** 이 법리만 정리 요청 데이터 */
    private class LoneReq(val no: String, val text: String, val ctx: String, val from: String, val imgKey: String = "")

    /** 판례 화면 위 창 안 화면이 쓰는 nav: 탭 이름은 바꾸지 않아요. */
    private val windowNav: LawNav by lazy {
        object : LawNav by lawNav, LawNavMore by (lawNav as LawNavMore) {
            override fun updateTabTitle(title: String) {}
        }
    }

    private val lawNav: LawNav = object : LawNav, LawNavMore {
        override fun setTabHash(hash: String) { lawCur?.let { tabHash(it, hash) } }

        /** 화면 v가 들어 있는 탭의 주소를 바꿔요. 다른 탭을 보는 사이에 바뀐 탭도 그 탭 주소를 고쳐요. */
        override fun setTabHashOf(v: View, hash: String) { lawTabs.firstOrNull { it.view === v }?.let { tabHash(it, hash) } }

        private fun tabHash(cur: LawTab, hash: String) {
            if (!hash.startsWith("#")) return
            cur.hash = hash
            saveSession()
        }

        override fun setTabTitleOf(v: View, title: String) {
            val lt = lawTabs.firstOrNull { it.view === v } ?: return
            if (title.isNotBlank() && title != lt.name) { setLawName(lt, title); saveSession() }
        }

        override fun openLawChatNew() { openChatTabAt("#chat?new=" + java.lang.Long.toString(System.currentTimeMillis(), 36)) }

        override fun openChatTab(hash: String) { openChatTabAt(hash) }

        override fun showChatTabIfOpen(hash: String, except: View): Boolean {
            val lt = lawTabs.firstOrNull { it.kind == "chat" && it.hash == hash && it.view !== except } ?: return false
            showLawTab(lt)
            return true
        }

        override fun pickDocs(cb: (imgs: List<String>, files: List<AiFiles.Att>) -> Unit) { pickAnyFiles(cb) }

        override fun hasOpenPdf(): Boolean = tabs.isNotEmpty()

        override fun pickPage(anchor: View, cb: (imgs: List<String>, files: List<AiFiles.Att>) -> Unit) { pickOpenPage(anchor, cb) }

        override fun pickOpenPdf(anchor: View, cb: (List<AiFiles.Att>) -> Unit) { pickWholePdf(anchor, cb) }

        override fun openPdfCopy(name: String, file: java.io.File) {
            if (!file.exists()) { lawToast("파일 사본을 찾지 못했어요.", 3000L); return }
            val u = Uri.fromFile(file)
            val t = tabs.firstOrNull { it.uri == u } ?: openTab(u, null, false).also { it.name = name; it.label.text = name }
            activate(tabs.indexOf(t))
            updateBack()
        }

        override fun openLoneAt(no: String, text: String, ctx: String, from: String, imgKey: String) {
            val n = Py.WS.replace(no, "")
            if (n.isEmpty() || text.isBlank()) {
                val cv = lawCur?.view as? LawCaseMore
                if (cv != null) cv.startLone(text, ctx, from, imgKey) else openLone(no, text, imgKey, true)
                return
            }
            if (caseLoneReady) loneTab(n, LoneReq(n, text, ctx, from, imgKey), null) else openLone(n, text, imgKey, true)
        }

        override fun openRuleAt(text: String, no: String, ctx: String, from: String, imgKey: String) {
            val lt = ruleTabFor(text, no, ctx, from, imgKey) ?: return
            lt.retLaw = lawCur
            lt.retPdf = null
            lt.jumpIdx = lt.view?.let { lawHost.historyIndex(it) } ?: -1
            showLawTab(lt)
        }

        override fun openLawWindow(question: String, convId: String) {
            if (convId.isNotEmpty()) { openChatTabAt("#chat?id=" + Uri.encode(convId)); return }
            val lt = openChatTabAt("#chat?new=" + java.lang.Long.toString(System.currentTimeMillis(), 36))
            if (question.isNotBlank()) (lt.view as? ChatView)?.askNow(question)
        }

        override fun openPaperWindow(onlyThis: Boolean, group: Int) { openPaperWin(onlyThis, group) }

        override fun openCase(no: String, title: String, newTab: Boolean) {
            val n = Py.WS.replace(no, "")
            if (n.isEmpty()) return
            val cur = lawCur
            if (!newTab && cur != null && cur.kind == "case") {
                ensureLawView(cur)
                cur.caseNo = n
                cur.hash = "#" + Uri.encode(n)
                if (!cur.main) setLawName(cur, title.ifBlank { n })
                (cur.view as? LawCaseView)?.loadCaseByNo(n)
                saveSession()
                return
            }
            val lt = caseTabFor(n) ?: newLawTab("case", title.ifBlank { n }, "#" + Uri.encode(n)).also { it.caseNo = n }
            lt.retLaw = cur
            lt.retPdf = null
            lt.jumpIdx = lt.view?.let { lawHost.historyIndex(it) } ?: -1
            showLawTab(lt)
        }

        override fun openCaseAndAsk(no: String, question: String) {
            val n = Py.WS.replace(no, "")
            if (n.isEmpty()) return
            val cur = lawCur
            if (cur != null && cur.kind == "case") {
                ensureLawView(cur)
                cur.caseNo = n
                cur.hash = "#" + Uri.encode(n)
                if (!cur.main) setLawName(cur, n)
                (cur.view as? LawCaseView)?.loadCaseAndAsk(n, question)
                saveSession()
                return
            }
            val lt = caseTabFor(n) ?: newLawTab("case", n, "#" + Uri.encode(n)).also { it.caseNo = n }
            lt.retLaw = cur
            lt.retPdf = null
            lt.jumpIdx = lt.view?.let { lawHost.historyIndex(it) } ?: -1
            showLawTab(lt)
            (lt.view as? LawCaseView)?.loadCaseAndAsk(n, question)
        }

        override fun openArt(law: String, jo: String, label: String, date: String, newTab: Boolean) {
            if (law.isBlank() || !Regex("\\d{6}").matches(jo)) return
            // 같은 조문 탭은 법 이름·조문 번호·판결 날짜까지 같을 때만 다시 써요. 탭 이름은 열 때 정한 그대로예요.
            val hash = artHash(law, jo, date)
            val lt = lawTabs.firstOrNull { !it.main && it.kind == "art" && it.hash == hash }
                ?: newLawTab("art", ArtNo.label(law, jo), hash).also {
                    it.artLaw = law; it.artJo = jo; it.artDate = date
                }
            lt.retLaw = lawCur
            lt.retPdf = null
            lt.jumpIdx = lt.view?.let { lawHost.historyIndex(it) } ?: -1
            showLawTab(lt)
        }

        override fun openRule(text: String, no: String, ctx: String, imgKey: String, newTab: Boolean) {
            val lt = ruleTabFor(text, no, ctx, "", imgKey) ?: return
            lt.retLaw = lawCur
            lt.retPdf = null
            lt.jumpIdx = lt.view?.let { lawHost.historyIndex(it) } ?: -1
            showLawTab(lt)
        }

        override fun openLone(no: String, text: String, imgKey: String, newTab: Boolean) {
            val n = Py.WS.replace(no, "")
            val lt = newLawTab("lone", if (n.isNotEmpty()) "$n · 이 법리만" else "이 법리만", if (n.isNotEmpty()) "#" + Uri.encode(n) else "").also {
                it.caseNo = n
                it.lone = LoneReq(n, text, "", "판례", imgKey)
            }
            lt.retLaw = lawCur
            lt.retPdf = null
            lt.jumpIdx = lt.view?.let { lawHost.historyIndex(it) } ?: -1
            showLawTab(lt)
        }

        override fun openLawChat(initialQuestion: String, convId: String, newTab: Boolean) {
            if (convId.isNotEmpty()) { openChatTabAt("#chat?id=" + Uri.encode(convId)); return }
            val lt = openChatTabAt("#chat?new=" + java.lang.Long.toString(System.currentTimeMillis(), 36))
            if (initialQuestion.isNotBlank()) (lt.view as? ChatView)?.askNow(initialQuestion)
        }

        override fun openPaper(subject: String) {
            if (BuildConfig.IS_PUBLIC) return
            val lt = lawTabs.firstOrNull { !it.main && it.kind == "paper" }
                ?: newLawTab("paper", "종이 묶음", "#paper").also { it.paperSubj = subject }
            if (subject.isNotEmpty()) {
                lt.paperSubj = subject
                (lt.view as? LawPaperView)?.loadSubject(subject)
            }
            lt.retLaw = lawCur
            lt.retPdf = null
            lt.jumpIdx = lt.view?.let { lawHost.historyIndex(it) } ?: -1
            showLawTab(lt)
        }

        override fun onLinkTap(no: String, law: String, jo: String, label: String, date: String) {
            if (jo.isNotBlank() && law.isNotBlank()) {
                openArt(law, jo, label, date, true)
            } else if (no.isNotBlank()) {
                openCase(no, label, true)
            }
        }

        override fun openSettings(section: String) {
            openUnifiedSettings(section)
        }

        override fun pickImage(fromCamera: Boolean, cb: (List<String>) -> Unit) {
            pickLawImages(fromCamera, cb = cb)
        }

        override fun pickMyRefFile(btnId: String, cb: (JSONObject) -> Unit) {
            pickMyRefFiles(btnId, cb)
        }

        override fun pickFiles(anchor: View, cb: (imgs: List<String>, files: List<AiFiles.Att>) -> Unit) { pickFilesAt(anchor, cb) }

        override fun recentPdfs(): List<Triple<String, String, Long>> = recentList()

        override fun pickPdfHere(v: View) {
            pdfHere = lawTabs.firstOrNull { it.view === v }
            pickPdf()
        }

        override fun openPdfHere(v: View, uri: String) {
            val lt = lawTabs.firstOrNull { it.view === v } ?: return
            val u = Uri.parse(uri)
            val ok = try { contentResolver.persistedUriPermissions.any { it.uri == u } } catch (_: Exception) { false }
            if (!ok) { lawToast("이 PDF에 다시 들어갈 권한이 없어요. [PDF 열기]로 다시 골라 주세요.", 4000L); return }
            pdfIntoNewTab(lt, u)
        }

        override fun askAiNewTab(text: String, imgs: List<String>) { openAskTab(text, imgs, null) }

        override fun askAiQuote(text: String, no: String, imgs: List<String>) { openQuoteTab(text, no, imgs, null) }

        override fun updateTabTitle(title: String) {
            val cur = lawCur ?: return
            // 조문·법리·이 법리만 탭의 이름은 열 때 정한 그대로 둬요.
            if (cur.kind == "art" || cur.kind == "rule" || cur.kind == "lone") return
            if (!cur.main && title.isNotBlank()) {
                setLawName(cur, title)
                saveSession()
            }
        }

        override fun showNotice(msg: String) { lawToast(msg, 2600L) }
        override fun showNotice(msg: String, kind: String) { lawToast(msg, 2600L) }
        override fun toast(msg: String, ms: Long) { lawToast(msg, ms) }
        override fun showAppStatus(msg: String) { showStatus(msg) }
        override fun openUrlExternal(url: String) { openUrl(url) }
        override fun startChatGptLogin() { startGpt(false, false) }
        override fun logoutChatGpt() { gptSignOut() }
        override fun exportXfer() { xferStart("export") }
        override fun importXfer() { xferStart("import") }
        override fun scanPcQr() { if (!BuildConfig.IS_PUBLIC) xferStart("scan") }
        override fun openMarkToolsManager() { showMarkToolsManagerDialog() }
        override fun openCrashLog() {
            val recs = try { Crash.records() } catch (e: Throwable) { emptyList() }
            if (recs.isEmpty()) showStatus("앱이 갑자기 꺼진 기록이 없어요.") else showCrash(recs[0])
        }
        override fun redoPrep() {
            Thread({
                val msg = try {
                    val n = if (!BuildConfig.IS_PUBLIC && AppSet.aiWhere == "pc") {
                        Net.postJson("/api/prep/redo", JSONObject(), 15000).optInt("n", 0)
                    } else {
                        PPrep.redo().optInt("n", 0)
                    }
                    if (n > 0) "미리 준비한 판례 ${n}건을 다시 만듭니다." else "다시 만들 미리 준비 판례가 없습니다."
                } catch (e: Throwable) {
                    "미리 준비 재실행 실패: ${Py.msg(e)}"
                }
                runOnUiThread { showStatus(msg) }
            }, "prep-redo").start()
        }
        override fun onPdfSettingsChanged() {
            for (t in tabs) {
                val v = t.view
                if (v != null) {
                    // 쪽 넘기기·쪽 맞춤이 바뀌면 골라 둔 형광펜 띠를 풀고 같은 쪽을 확대 없이 보여요
                    val turn = v.paged != AppSet.paged || (AppSet.paged && v.fitPage != AppSet.fitPage)
                    if (turn) v.setBand(null)
                    v.showCases = AppSet.caseMarks
                    v.hideAi = AppSet.aiHidden
                    v.setPaged(AppSet.paged)
                    if (AppSet.paged) v.setFitPage(AppSet.fitPage)
                    if (turn) t.pos = v.position()
                    v.invalidate()
                } else if (t.pos.size >= 5 && (t.pos[4] == 1f) != AppSet.paged) {
                    // 아직 안 연 탭은 같은 쪽 처음부터 새 방식으로 열려요
                    t.pos = floatArrayOf(t.pos[0], 0f, 1f, 0f, if (AppSet.paged) 1f else 0f, if (AppSet.paged && AppSet.fitPage) 2f else 1f)
                }
                t.session?.aiMarker?.settingsChanged()
            }
            activeView?.let { v -> v.session.notifyPage(v.currentPage()) }
            saveSession()
            updateBack()
        }
    }

    private fun showMarkToolsManagerDialog() {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(18f), px(12f), px(18f), px(10f))
        }
        box.addView(TextView(this).apply {
            text = "PDF 필기 툴바의 형광펜·밑줄 단추를 추가할 수 있습니다. 각 단추를 길게 누르면 색·굵기·삭제를 바로 설정합니다."
            setTextColor(TEXT_DARK)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
        })
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Light_Dialog_Alert)
            .setTitle("형광펜 단추 관리")
            .setView(box)
            .setPositiveButton("형광펜 단추 추가") { _, _ -> addMark(false); showStatus("새 형광펜 단추를 추가했습니다.") }
            .setNeutralButton("밑줄 단추 추가") { _, _ -> addMark(true); showStatus("새 밑줄 단추를 추가했습니다.") }
            .setNegativeButton("닫기", null)
            .show()
    }

    private fun ensureLawView(lt: LawTab): View {
        lt.view?.let { return it }
        val v: View = when (lt.kind) {
            "art" -> LawArtView(this, lawNav).apply {
                if (lt.artLaw.isEmpty() && lt.hash.startsWith("#art")) {
                    val q = try { Uri.parse("np://x/?" + lt.hash.substringAfter('?', "")) } catch (_: Exception) { null }
                    lt.artLaw = q?.getQueryParameter("law") ?: ""
                    lt.artJo = q?.getQueryParameter("jo") ?: ""
                }
                if (lt.artLaw.isNotEmpty() && lt.artJo.isNotEmpty()) load(lt.artLaw, lt.artJo, lt.artDate)
            }
            "rule" -> LawRuleView(this, lawNav).apply {
                if (lt.ruleText.isEmpty() && lt.hash.startsWith("#rule")) {
                    val q = try { Uri.parse("np://x/?" + lt.hash.substringAfter('?', "")) } catch (_: Exception) { null }
                    lt.ruleText = q?.getQueryParameter("t") ?: ""
                    lt.caseNo = q?.getQueryParameter("no") ?: lt.caseNo
                    lt.ruleCtx = q?.getQueryParameter("c") ?: ""
                    lt.ruleFrom = q?.getQueryParameter("f") ?: ""
                    lt.ruleImgKey = q?.getQueryParameter("img") ?: ""
                }
                if (lt.ruleText.isNotEmpty() || lt.ruleImgKey.isNotEmpty()) load(lt.ruleText, lt.caseNo, lt.ruleCtx, lt.ruleImgKey, lt.ruleFrom)
            }
            "lone" -> if (caseLoneReady) LawCaseView(this, lawNav).apply {
                // 이 법리만 정리 탭은 판례 탭으로 열고, 판례를 다 열면 그 탭에서 정리해요(예전 세션의 탭도 같아요)
                val lr = lt.lone
                lt.lone = null
                if (lt.pendingLone == null && lr != null && lr.text.isNotBlank()) lt.pendingLone = lr
                val start = lt.caseNo.ifEmpty { lr?.no.orEmpty() }.ifEmpty { lastCaseNo().ifEmpty { "2023도16951" } }
                lt.caseNo = start
                if (!lt.hash.startsWith("#") || lt.hash == "#" || lt.hash.startsWith("#lone")) lt.hash = "#" + Uri.encode(start)
                loadCaseByNo(start)
            } else LawLoneView(this, lawNav).apply {
                val lr = lt.lone
                if (lr != null) load(lr.no, lr.text, lr.imgKey)
                else if (lt.caseNo.isNotEmpty()) load(lt.caseNo, "", "")
            }
            "chat" -> ChatView(this, lawNav).apply {
                open(lt.hash)
                lt.hash = hash
                lt.name = tabTitle(); lt.label.text = lt.name
                if (lt.chatQ.isNotBlank()) { val q = lt.chatQ; lt.chatQ = ""; post { askNow(q) } }
            }
            "paper" -> if (!BuildConfig.IS_PUBLIC) LawPaperView(this, lawNav).apply {
                if (lt.paperSubj.isNotEmpty()) loadSubject(lt.paperSubj)
            } else LawCaseView(this, lawNav)
            else -> LawCaseView(this, lawNav).apply {
                val no = lt.caseNo.ifEmpty {
                    if (lt.hash.length > 1 && !lt.hash.startsWith("#law") && !lt.hash.startsWith("#art") &&
                        !lt.hash.startsWith("#rule") && !lt.hash.startsWith("#paper") && !lt.hash.startsWith("#lone")) {
                        Uri.decode(lt.hash.substring(1)).replace(Regex("\\s"), "")
                    } else ""
                }
                // 연 판례가 없으면 마지막으로 본 판례(어느 탭이든), 그것도 없으면 2023도16951을 열어요
                val start = no.ifEmpty { lastCaseNo().ifEmpty { "2023도16951" } }
                lt.caseNo = start
                if (lt.hash.isEmpty() || lt.hash == "#") lt.hash = "#" + Uri.encode(start)
                loadCaseByNo(start)
            }
        }
        lt.view = v
        return v
    }

    private fun lastCaseNo(): String = getSharedPreferences("ui", MODE_PRIVATE).getString("lastCase", "").orEmpty()

    /** 판례 화면이 판례를 다 열면: 그 탭의 주소를 그 판례로 바꾸고 마지막으로 본 판례로 남겨요. */
    private fun onLawCaseShown(v: View, no: String) {
        val n = Py.WS.replace(no, "")
        if (n.isEmpty()) return
        getSharedPreferences("ui", MODE_PRIVATE).edit().putString("lastCase", n).apply()
        val lt = lawTabs.firstOrNull { it.view === v } ?: return
        lt.pendingLone?.let { pl ->
            if (pl.no == n) {
                lt.pendingLone = null
                (v as? LawCaseMore)?.startLone(pl.text, pl.ctx, pl.from, pl.imgKey)
            }
        }
        // 이 법리만 정리 탭은 그 판례에 있는 동안 이름을 그대로 두고, 다른 판례로 가면 판례 탭이 돼요
        if (lt.kind == "lone" && n != lt.caseNo) {
            lt.kind = "case"
            setLawName(lt, n)
        }
        (lt.win as? LawPaperView)?.followCase((v as? LawCaseMore)?.currentPid().orEmpty(), n)
        if (lt.kind != "case") return
        if (lt.caseNo != n) {
            lt.caseNo = n
            lt.hash = "#" + Uri.encode(n)
            saveSession()
        }
        updateBack()
    }

    /** 판례 화면 아래쪽 가운데 알림(판례 화면이 보이지 않으면 보이지 않아요). */
    private fun lawToast(msg: String, ms: Long) {
        // 설정창이 떠 있으면 알림을 설정창 위에 띄워요(앱 화면 아래 알림은 설정창 뒤에 가려요)
        if (LawSettingsDialog.overlayNotice(msg, ms)) return
        if (::lawHost.isInitialized) lawHost.toast(msg, ms)
    }

    /** 판례 화면이 '이 법리만 정리'를 받을 수 있는지(아니면 예전 '이 법리만' 화면으로 열어요) */
    private val caseLoneReady: Boolean get() = LawCaseMore::class.java.isAssignableFrom(LawCaseView::class.java)

    /** 새 판례 탭("사건번호 · 이 법리만")에 그 판례를 열고, 다 열리면 그 탭에서 이 법리만 정리해요. */
    private fun loneTab(n: String, req: LoneReq, back: Tab?) {
        val lt = newLawTab("lone", "$n · 이 법리만", "#" + Uri.encode(n))
        lt.caseNo = n
        lt.pendingLone = req
        lt.retPdf = back
        lt.retLaw = if (back == null) lawCur else null
        lt.jumpIdx = -1
        showLawTab(lt)
        updateBack()
    }

    /** 판례 화면 위 창을 없애요. 종이 묶음 창을 사용자가 닫거나 다른 창으로 바꾸면 다시 켤 때 띄우지 않게 적어요. */
    private fun closeCaseWin(lt: LawTab, remember: Boolean = false) {
        val w = lt.win ?: return
        if (lt.winKind == "pp" && !remember) LawView.setPaperWindowOpen(this, false)
        lt.win = null
        lt.winKind = ""
        if (lawCur === lt) lawHost.setCaseWindow("", null)
        (w as? LawDestroyable)?.destroy()
    }

    /** 판례 화면 위에 종이 묶음 창을 띄워요(이미 떠 있으면 그 창). */
    private fun openPaperWin(onlyThis: Boolean, group: Int) {
        if (BuildConfig.IS_PUBLIC) return
        val lt = lawCur
        if (lt == null || lt.view !is LawCaseView) { lawNav.openPaper(""); return }
        val pv = (lt.win as? LawPaperView) ?: LawPaperView(this, windowNav, autoLoad = true, windowMode = true, onClose = { closeCaseWin(lt) }).also { p ->
            closeCaseWin(lt)
            lt.win = p
            lt.winKind = "pp"
            lawHost.setCaseWindow("pp", p)
            if (lt.caseNo.isNotEmpty()) p.followCase((lt.view as? LawCaseMore)?.currentPid().orEmpty(), lt.caseNo)
        }
        pv.show(onlyThis, group)
    }

    private fun showLawTab(lt: LawTab) {
        commitEditors()
        closePopup()
        hideSideBar()
        val prev = lawCur
        val cur = if (prev == null && !AppSet.splitMode) tabs.getOrNull(active) else null
        cur?.view?.let { v ->
            v.clearSelection()
            v.setBand(null)
            cur.pos = v.position()
            v.visibility = View.GONE
            v.release()
        }
        lawCur = lt
        lt.shownAt = System.currentTimeMillis()
        val view = ensureLawView(lt)
        lawHost.setContentView(view)
        lawHost.setCaseWindow(lt.winKind, lt.win)
        if (!lt.winChecked && view is LawCaseView) {
            lt.winChecked = true
            // 종이 묶음 창을 열어 둔 채 껐으면 다시 띄워요
            if (!BuildConfig.IS_PUBLIC && lt.win == null && LawView.paperWindowOpen(this)) openPaperWin(false, 0)
        }
        lawHost.updatePcWaitBar()
        if (settingsHidden && settingsOwner === lt) {
            settingsHidden = false
            settingsDlg?.show()
        }
        styleChips()
        lt.chip.post { tabsScroll.smoothScrollTo(max(0, lt.chip.left - px(40f)), 0) }
        updateBars()
        updateBack()
        saveSession()
    }

    private fun hideLawTab() {
        if (lawCur == null) return
        lawCur = null
        lawHost.closeDrawer()
        updateBack()
    }

    /** 새 네이티브 판례·조문·법리·질문 탭 추가 */
    private fun newLawTab(kind: String, name: String, hash: String): LawTab {
        val lt = LawTab(false, kind, name, hash)
        lawTabs.add(lt)
        makeLawTabChip(lt)
        return lt
    }

    private fun makeLawTabChip(lt: LawTab) {
        val chip = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(10f), 0, px(2f), 0)
        }
        val label = TextView(this).apply {
            text = lt.name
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
            setOnClickListener { closeLawTab(lt) }
        }
        chip.addView(label, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        chip.addView(close, LinearLayout.LayoutParams(px(30f), ViewGroup.LayoutParams.MATCH_PARENT))
        chip.setOnClickListener { lt.retPdf = null; lt.retLaw = null; showLawTab(lt) }
        lt.chip = chip
        lt.label = label
        tabsRow.addView(chip, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, px(34f)).apply { leftMargin = px(3f) })
    }

    private fun setLawName(lt: LawTab, n: String) {
        if (lt.main || n.isBlank() || n == lt.name) return
        lt.name = n
        lt.label.text = n
    }

    private fun closeLawTab(lt: LawTab) {
        if (lt.main || lt !in lawTabs) return
        commitEditors()
        closePopup()
        val wasCur = lawCur === lt
        lawTabs.remove(lt)
        tabsRow.removeView(lt.chip)
        closeCaseWin(lt, remember = true)
        if (settingsOwner === lt) {
            settingsDlg?.dismiss()
            settingsDlg = null
            settingsOwner = null
            settingsHidden = false
        }
        (lt.view as? LawDestroyable)?.destroy()
        lt.view = null
        for (o in lawTabs) if (o.retLaw === lt) o.retLaw = null
        if (wasCur) {
            lawCur = null
            val p = lt.retPdf?.takeIf { it in tabs }
            val w = lt.retLaw?.takeIf { it in lawTabs }
            when {
                p != null -> activate(tabs.indexOf(p))
                w != null -> showLawTab(w)
                active in tabs.indices -> activate(active)
                else -> showLawTab(recentLaw() ?: newChatTab())
            }
        }
        styleChips()
        updateBars()
        updateBack()
        saveSession()
    }

    private fun caseTabFor(no: String): LawTab? = lawTabs.firstOrNull { !it.main && it.kind == "case" && it.caseNo == no }

    // ───────────────────────── PDF의 판례 번호 ─────────────────────────

    /** 판례 번호를 손가락으로 눌렀을 때(미리보기 카드 또는 바로 새 탭) */
    override fun openCase(v: PdfDocView, no: String) {
        if (AppSet.markTapMode == "preview") showMarkPreviewDialog(v, no, "", "")
        else openCaseDirect(v, no)
    }

    /** 판례 번호를 새 판례 탭(분할 보기 중이면 오른쪽 판)에서 바로 열어요. */
    private fun openCaseDirect(v: PdfDocView?, no: String) {
        val back = if (v != null) tabs.getOrNull(active)?.takeIf { it.view === v && (AppSet.splitMode || !lawOn) } else null
        val n = no.replace(Regex("\\s"), "")
        if (n.isEmpty()) return
        val lt = caseTabFor(n) ?: newLawTab("case", n, "#" + Uri.encode(n)).also { it.caseNo = n }
        lt.retPdf = back
        lt.jumpIdx = lt.view?.let { lawHost.historyIndex(it) } ?: -1
        lt.retLaw = if (back == null) lawCur else null
        showLawTab(lt)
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
        val imgKey = if (AppSet.pdfSendImg && !bounds.isEmpty) v.cropSelectionImage(p, bounds)?.let { TempImgs.put(it) } ?: "" else ""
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

    /** 새 네이티브 '이 법리만 정리' 탭을 엽니다. */
    private fun openLone(v: PdfDocView, no: String, text: String, imgKey: String = "") {
        val back = tabs.getOrNull(active)?.takeIf { it.view === v && (AppSet.splitMode || !lawOn) } ?: return
        val n = no.replace(Regex("\\s"), "")
        if (n.isEmpty()) {
            // 이 쪽에서 사건번호를 못 찾았으면 새 탭에 보던 판례를 열고 고른 글만 그 판례 질문 탭에 물어요.
            // 글을 못 읽고 화면 이미지만 있으면 「(화면 이미지)」를 물어요.
            val t = text.replace(Regex("\\s+"), " ").trim()
            if (t.isEmpty()) return
            val start = lastCaseNo().ifEmpty { "2023도16951" }
            val lt = newLawTab("case", "이 법리만", "#" + Uri.encode(start)).also { it.caseNo = start }
            lt.retPdf = back
            lt.jumpIdx = -1
            showLawTab(lt)
            lawToast("이 쪽에서 사건번호를 찾지 못해 고른 글만으로 질문 탭에 물었어요.", 6000L)
            (lt.view as? LawCaseView)?.loadCaseAndAsk(start, "「$t」")
            updateBack()
            return
        }
        if (caseLoneReady) { loneTab(n, LoneReq(n, text, "", "책 PDF", imgKey), back); return }
        val lt = newLawTab("lone", if (n.isNotEmpty()) "$n · 이 법리만" else "이 법리만", if (n.isNotEmpty()) "#" + Uri.encode(n) else "")
        lt.caseNo = n
        lt.lone = LoneReq(n, text, "", "책 PDF", imgKey)
        lt.retPdf = back
        lt.jumpIdx = lt.view?.let { lawHost.historyIndex(it) } ?: -1
        showLawTab(lt)
        updateBack()
    }

    /** 조문 탭 주소: 법 이름·조문 번호·판결 날짜(있으면). */
    private fun artHash(law: String, jo: String, date: String): String =
        "#art?law=" + Uri.encode(law) + "&jo=" + jo + (if (date.isNotBlank()) "&date=" + Uri.encode(date) else "")

    /**
     * 법리 탭: 같은 글·사건번호·앞뒤 글·연 곳이면 연 탭을 다시 쓰고, 아니면 새 탭("법리 · 앞 14자…").
     * 글이 비면 알림만 띄우고 null.
     */
    private fun ruleTabFor(text: String, no: String, ctx: String, from: String, imgKey: String): LawTab? {
        val t = text.replace(Regex("\\s+"), " ").trim()
        if (t.isEmpty() && imgKey.isEmpty()) { lawToast("법리 글을 찾지 못했어요.", 2600L); return null }
        val n = no.replace(Regex("\\s"), "")
        val c = if (ctx.isNotBlank() && ctx != t) ctx.take(1500) else ""
        val hash = "#rule?t=" + Uri.encode(t.take(3000)) + (if (n.isNotEmpty()) "&no=" + Uri.encode(n) else "") +
            (if (c.isNotEmpty()) "&c=" + Uri.encode(c) else "") + (if (from.isNotEmpty()) "&f=" + Uri.encode(from) else "") +
            (if (imgKey.isNotEmpty()) "&img=" + Uri.encode(imgKey) else "")
        return lawTabs.firstOrNull { !it.main && it.kind == "rule" && it.hash == hash }
            ?: newLawTab("rule", "법리 · " + (if (t.length > 14) t.take(14) + "…" else t), hash).also {
                it.ruleText = t.take(3000); it.caseNo = n; it.ruleCtx = c; it.ruleFrom = from; it.ruleImgKey = imgKey
            }
    }

    /** 네이티브 법리 탭(#rule): 고른 글의 법리 설명·대표 판례·사실관계와 적용. */
    private fun openRule(v: PdfDocView, no: String, text: String, imgKey: String = "") {
        val back = tabs.getOrNull(active)?.takeIf { it.view === v && (AppSet.splitMode || !lawOn) } ?: return
        val lt = ruleTabFor(text, no, "", back.name, imgKey) ?: return
        lt.retPdf = back
        lt.jumpIdx = lt.view?.let { lawHost.historyIndex(it) } ?: -1
        lt.retLaw = null
        showLawTab(lt)
        updateBack()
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
        if (v !== activeView || (lawOn && !AppSet.splitMode)) return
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

    /** 조문을 네이티브 조문 탭(#art, 분할 보기 중이면 오른쪽 판)에서 바로 엽니다. */
    private fun openArtDirect(v: PdfDocView?, law: String, jo: String, date: String = "") {
        val back = if (v != null) tabs.getOrNull(active)?.takeIf { it.view === v && (AppSet.splitMode || !lawOn) } else null
        if (law.isBlank() || !Regex("\\d{6}").matches(jo)) return
        val hash = artHash(law, jo, date)
        val lt = lawTabs.firstOrNull { !it.main && it.kind == "art" && it.hash == hash }
            ?: newLawTab("art", ArtNo.label(law, jo), hash).also { it.artLaw = law; it.artJo = jo; it.artDate = date }
        lt.retPdf = back
        lt.jumpIdx = lt.view?.let { lawHost.historyIndex(it) } ?: -1
        lt.retLaw = if (back == null) lawCur else null
        showLawTab(lt)
        updateBack()
    }

    /** 형광펜·밑줄 띠를 길게 누르면: [이 법리 AI에게 질문하기][이 법리 새 탭에서 보기][이 법리만 정리] */
    override fun bandMenu(v: PdfDocView, a: Annot, sx: Float, sy: Float) {
        if (v !== activeView || (lawOn && !AppSet.splitMode)) return
        showMenuAt(v, sx, sy, listOf(
            "이 법리 AI에게 질문하기" to { askFromBand(a) },
            "이 법리 새 탭에서 보기" to { loneFrom(listOf(a), true) },
            "이 법리만 정리" to { loneFrom(listOf(a)) }))
    }

    /** 형광펜·밑줄 띠의 글(글자 층, 없으면 AI가 읽은 글)과 사건번호로 [이 법리 AI에게 질문하기] */
    private fun askFromBand(a: Annot) {
        val v = activeView ?: return
        if (a.kind != Kind.HIGHLIGHT && a.kind != Kind.UNDERLINE) return
        val p = a.page
        val marks = ArrayList<LoneMark>()
        val bounds = android.graphics.RectF()
        for (q in a.quads) {
            val r = Annot.quadRect(q, android.graphics.RectF())
            marks.add(LoneMark(r, a.kind == Kind.UNDERLINE))
            if (bounds.isEmpty) bounds.set(r) else bounds.union(r)
        }
        if (marks.isEmpty()) return
        val img = if (!bounds.isEmpty) v.cropSelectionImage(p, bounds) else null
        val ses = v.session
        val shown = ses.cases?.marks(p)?.filter { !it.art } ?: emptyList()
        ses.onDoc({ st -> val layer = st.textLayer(p); LoneText.Found(LoneText.fromLayer(layer, marks), LoneText.layerCases(layer)) }) { f ->
            val cands = (f?.cases ?: emptyList()) + shown
            val text = f?.text ?: ""
            val ai = ses.aiMarker
            if (text.isNotBlank() || ai == null) { askAiFromPdf(v, LoneText.pickCase(text, cands, marks), text, img); return@onDoc }
            ai.readMarks(p, marks) { t -> askAiFromPdf(v, LoneText.pickCase(t, cands, marks), t, img) }
        }
    }

    /** PDF 일반 글자 꾹 누르기 — 글자 층 우선, 없으면 스캔 PDF의 AI 읽은 줄 사용 */
    override fun textLongPress(v: PdfDocView, page: Int, px: Float, py: Float, sx: Float, sy: Float) {
        if (v !== activeView || (lawOn && !AppSet.splitMode)) return
        v.session.onDoc({ st -> st.textLayer(page) }) { layer ->
            if (v !== activeView || (lawOn && !AppSet.splitMode)) return@onDoc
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
                if (v !== activeView || (lawOn && !AppSet.splitMode)) return@readLayer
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
        if (v !== activeView || (lawOn && !AppSet.splitMode)) return
        val pickNo: () -> String = {
            val cands = (v.session.cases?.marks(page)?.filter { !it.art } ?: emptyList())
            LoneText.pickCase(text, cands, marks)
        }
        val captureImg: () -> String = {
            val bounds = v.textSelPageBounds()
            if (AppSet.pdfSendImg && bounds != null) v.cropSelectionImage(page, bounds)?.let { TempImgs.put(it) } ?: "" else ""
        }
        showMenuAt(v, sx, sy, listOf(
            "이 법리 AI에게 질문하기" to {
                val b = v.textSelPageBounds()
                val img = if (b != null) v.cropSelectionImage(page, b) else null
                v.clearTextSel()
                askAiFromPdf(v, pickNo(), text, img)
            },
            "이 법리 새 탭에서 보기" to { val ik = captureImg(); v.clearTextSel(); openRule(v, pickNo(), text, ik) },
            "이 법리만 정리" to { val ik = captureImg(); v.clearTextSel(); openLone(v, pickNo(), text, ik) },
            "복사" to { copyText(text, "고른 글"); v.clearTextSel() }
        ))
    }

    override fun textSelClear(v: PdfDocView) {
        closePopup()
    }

    /** 네이티브 통합 '설정 및 설명' 창 열기 */
    private fun openUnifiedSettings(tab: String) {
        closePopup()
        commitEditors()
        settingsDlg?.let { if (it.isShowing || settingsHidden) it.dismiss() }
        settingsDlg = null
        settingsHidden = false
        // PDF에서 열면 가장 최근에 본 판례·채팅 탭(없으면 새 채팅)으로 옮겨 열고, 뒤로 가기로 그 PDF에 돌아와요
        val back = tabs.getOrNull(active)?.takeIf { !lawOn }
        if (back != null && ::lawHost.isInitialized) {
            val lt = recentLaw() ?: newChatTab()
            lt.retPdf = back
            lt.jumpIdx = lt.view?.let { lawHost.historyIndex(it) } ?: -1
            lt.retLaw = null
            showLawTab(lt)
            lt.retPdf = back
            lt.jumpIdx = lt.view?.let { lawHost.historyIndex(it) } ?: -1
        }
        settingsOwner = lawCur
        val dlg = LawSettingsDialog.show(this, lawNav, tab, onBack = { settingsBack() })
        settingsDlg = dlg
        if (Build.VERSION.SDK_INT >= 33) {
            // 뒤로 가기가 키 대신 이 콜백으로만 오는 기기에서도 같은 길로 가요.
            dlg.onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT) {
                if (!settingsBack()) dlg.dismiss()
            }
        }
        updateBack()
    }

    /** 열린 설정창(뒤로 가기로 PDF 탭에 가면 숨겨 두었다가 그 판례 탭으로 돌아오면 다시 보여요) */
    private var settingsDlg: Dialog? = null
    private var settingsOwner: LawTab? = null
    private var settingsHidden = false

    /**
     * 설정창이 떠 있을 때 기기 뒤로 가기: 창은 닫지 않아요.
     * PDF(⋮)에서 열었으면 그 PDF 탭으로 돌아가고, 그 밖에는 판례 화면의 앞 기록으로 가요. 갈 곳이 없으면 거짓.
     */
    private fun settingsBack(): Boolean {
        val lt = lawCur ?: return false
        if (lawBackReady()) {
            val p = lt.retPdf?.takeIf { it in tabs }
            val r = lt.retLaw?.takeIf { it in lawTabs }
            lt.retPdf = null
            lt.retLaw = null
            if (p != null || r != null) {
                settingsDlg?.takeIf { it.isShowing }?.let { it.hide(); settingsHidden = true }
            }
            if (p != null) activate(tabs.indexOf(p)) else if (r != null) showLawTab(r)
            updateBack()
            return true
        }
        if (lawOn && ::lawHost.isInitialized && lawHost.navigateBack()) { updateBack(); return true }
        return false
    }

    /** 뒤로 가기로 연 곳(PDF 탭 또는 이전 판례 탭)으로 돌아갈 수 있는지 */
    private fun lawBackReady(): Boolean {
        val lt = lawCur ?: return false
        if (lt.retPdf?.takeIf { it in tabs } == null && lt.retLaw?.takeIf { it in lawTabs } == null) return false
        val v = lt.view ?: return true
        return lawHost.historyIndex(v) <= lt.jumpIdx + 1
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
            // PDF를 다 닫았고 판례·채팅 탭도 안 보이면 가장 최근 탭이나 새 채팅을 보여요
            if (!lawOn && !AppSet.splitMode && ::lawHost.isInitialized) showLawTab(recentLaw() ?: newChatTab())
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
        v.noteShape = NotePrefs.shape(this)
        v.noteIconDp = NotePrefs.iconDp(this)
        v.hideAi = AppSet.aiHidden
        v.setDocCrop(CropPrefs.load(this, s.uri))
        t.view = v
        content.addView(v, 0, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        v.applyPosition(t.pos)
        v.onPagesReady()
        t.name = s.name
        t.label.text = s.name
        val isActive = (AppSet.splitMode || !lawOn) && tabs.indexOf(t) == active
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
        // 찾기 창이 열려 있으면 고친 글상자·메모가 바로 찾은 것에 들어가요
        if (searchOpen() && s === searchSession && !searchEdit?.text.isNullOrBlank()) {
            root.removeCallbacks(searchRun)
            root.postDelayed(searchRun, 150)
        }
    }

    // ───────────────────────── 위 줄 ─────────────────────────

    private fun updateBars() {
        val split = AppSet.splitMode
        val t = activeTab
        emptyView.visibility = if (tabs.isEmpty() && (split || !lawOn)) View.VISIBLE else View.GONE
        toolLine.visibility = if (lawOn && !split) View.GONE else View.VISIBLE
        // 연 PDF가 없으면 펜 도구·되돌리기는 쓸 데가 없어 숨기고 ⋮만 둬요
        val noPdf = if (tabs.isEmpty()) View.GONE else View.VISIBLE
        toolScroll.visibility = noPdf
        undoBtn.visibility = noPdf
        redoBtn.visibility = noPdf
        placeMore()
        for ((i, tb) in tabs.withIndex()) {
            tb.view?.visibility = if ((split || !lawOn) && i == active) View.VISIBLE else View.GONE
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
        for ((id, b) in boxButtons) b.picked = tool == ToolType.TEXT && id == boxStyleId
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

    /** 탭 줄 오른쪽 노란 알림: 글 그대로, 40자가 넘으면 9초 아니면 5초 보이고 누르면 사라져요. */
    private fun showStatus(msg: String, @Suppress("UNUSED_PARAMETER") kind: String = "info") {
        val ms = if (msg.length > 40) 9000L else 5000L
        if (!::statusView.isInitialized) { LawSettingsDialog.overlayNotice(msg, ms); return }
        statusView.text = msg
        statusView.visibility = View.VISIBLE
        statusView.maxWidth = (root.width * 0.42f).toInt().coerceAtLeast(px(200f))
        statusView.removeCallbacks(hideStatus)
        statusView.postDelayed(hideStatus, ms)
        // 설정창이 떠 있으면 탭 줄 노란 알림이 그 뒤에 가려서, 자리를 잡은 뒤 같은 모양·자리의 알림을 설정창 위에도 띄워요
        if (LawSettingsDialog.hasOpenDialog()) {
            val sv = statusView
            sv.viewTreeObserver.addOnGlobalLayoutListener(object : android.view.ViewTreeObserver.OnGlobalLayoutListener {
                override fun onGlobalLayout() {
                    sv.viewTreeObserver.removeOnGlobalLayoutListener(this)
                    if (sv.visibility != View.VISIBLE || sv.text.toString() != msg) return
                    val shown = LawSettingsDialog.overlayStatus(sv, ms) { sv.removeCallbacks(hideStatus); sv.visibility = View.GONE }
                    if (!shown) LawSettingsDialog.overlayNotice(msg, ms)
                }
            })
            sv.requestLayout()
        }
    }

    /** 판례 화면이 보일 때의 단축키(글 칸에 쓰는 중이면 건드리지 않아요) */
    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        if (handleLawKeyEvent(event)) return true
        return super.dispatchKeyEvent(event)
    }

    /**
     * 글자 키는 자판 자리로 봐서 한글 입력 상태에서도 돼요. Ctrl·Alt·Win을 함께 누른 것(Ctrl+C 복사 등)은 건드리지 않아요.
     * - AI 채팅 탭: 받지 않아요(입력 칸이 글자를 받음).
     * - 판례 화면: Alt+←/→ 뒤로·앞으로, Esc 고른 문장 풀기, Ctrl+Z 형광펜 되돌리기(Shift면 다시), Ctrl+Y 다시,
     *   Z·X 앞·뒤 법리 문장, C 오른쪽 판, V 참조된 판례 표시, B AI 형광펜.
     */
    internal fun handleLawKeyEvent(event: android.view.KeyEvent): Boolean {
        if (event.action != android.view.KeyEvent.ACTION_DOWN) return false
        if (currentFocus is EditText) return false
        if (!::lawHost.isInitialized || (!lawOn && !AppSet.splitMode)) return false
        val ctrl = event.isCtrlPressed || event.isMetaPressed
        val alt = event.isAltPressed
        val shift = event.isShiftPressed
        val content = lawHost.getActiveContentView()
        val code = event.keyCode

        if (content is ChatView) return false
        val activeCase = content as? LawCaseView ?: return false
        val keys = activeCase as? LawCaseKeys
        // 질문 탭이 열려 있으면 글 칸 밖의 Ctrl+V로 클립보드 이미지를 질문에 붙여요
        if (ctrl && !alt && code == android.view.KeyEvent.KEYCODE_V && activeCase.keyPasteImages()) return true

        if (alt && code == android.view.KeyEvent.KEYCODE_DPAD_LEFT) { lawHost.navigateBack(); return true }
        if (alt && code == android.view.KeyEvent.KEYCODE_DPAD_RIGHT) { lawHost.navigateForward(); return true }
        if (code == android.view.KeyEvent.KEYCODE_ESCAPE) {
            if (keys != null) keys.keyEscape() else activeCase.getDocView().clearSelection()
            return true
        }
        if (ctrl && !alt && code == android.view.KeyEvent.KEYCODE_Z) {
            if (shift) activeCase.getDocView().redoHl() else activeCase.getDocView().undoHl()
            return true
        }
        if (ctrl && !alt && code == android.view.KeyEvent.KEYCODE_Y) { activeCase.getDocView().redoHl(); return true }
        if (ctrl || alt) return false
        return when (code) {
            android.view.KeyEvent.KEYCODE_Z -> { if (keys != null) keys.keyStep(-1) else activeCase.getDocView().stepLaw(-1); true }
            android.view.KeyEvent.KEYCODE_X -> { if (keys != null) keys.keyStep(1) else activeCase.getDocView().stepLaw(1); true }
            android.view.KeyEvent.KEYCODE_C -> { if (keys != null) keys.keyTogglePane() else activeCase.togglePanelOpen(); true }
            android.view.KeyEvent.KEYCODE_V -> {
                if (keys != null) keys.keyToggleSet("showSrc") else { LawSet.showSrc = !LawSet.showSrc; LawSet.save() }
                true
            }
            android.view.KeyEvent.KEYCODE_B -> {
                if (keys != null) keys.keyToggleSet("showRole") else { LawSet.showRole = !LawSet.showRole; LawSet.save() }
                true
            }
            else -> false
        }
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
        val nBox = sel.count { it.kind == Kind.FREETEXT }
        val nNote = sel.count { it.kind == Kind.NOTE }
        if (nBox > 0) selBar.addView(smallButton(if (nNote > 0) "글상자 꾸미기" else "꾸미기") { openBoxStyleForSel(selBar) })
        if (nNote > 0) selBar.addView(smallButton(if (nBox > 0) "메모 꾸미기" else "꾸미기") { openNoteStyleForSel(selBar) })
        if (nNote > 0) selBar.addView(smallButton("복제") { activeView?.let { v -> v.duplicateNotes(v.selection.filter { it.kind == Kind.NOTE }) } })
        selBar.addView(smallButton("지우기") { activeView?.deleteSelection() })
        if (nBox > 0) {
            lateinit var more: TextView
            more = smallButton("⋯") { openBoxMore(more) }
            more.contentDescription = "더보기"
            selBar.addView(more)
        }
        selBar.addView(smallButton("끝") { activeView?.clearSelection() })
        showSideBarForSel()
        updateBack()
    }

    override fun onSelectionChanged(v: PdfDocView) {
        if (v === activeView) updateSelBar()
    }

    override fun onHlDrawn(v: PdfDocView, a: Annot) {
        if (v !== activeView || lawOn) return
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
        // 고른 개수를 맨 위에 작게
        sideBar.addView(TextView(this).apply {
            text = "${v.selection.size}개"
            setTextColor(TEXT_GRAY)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, px(4f))
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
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
        if (sideMode.isEmpty() || v == null || sideBar.visibility == View.GONE || lawOn) return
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
        if (t == ToolType.TEXT) { openTextSettings(anchor); return }
        if (t == ToolType.NOTE) { openNoteSettings(anchor); return }
        closePopup()
        commitEditors()
        val st = styles[t]!!
        val box = popupBox()
        box.addView(TextView(this).apply {
            text = t.label
            setTextColor(TEXT_DARK); setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f); typeface = Typeface.DEFAULT_BOLD
        })
        val hasColor = t == ToolType.PEN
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

    private fun switchRow(label: String, get: () -> Boolean, set: (Boolean) -> Unit): View = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, px(8f), 0, px(2f))
        val tv = TextView(this@MainActivity).apply {
            LawFonts.apply(this, 500)
            text = label
            setTextColor(TEXT_DARK)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        }
        val sw = LawUi.cleanSwitch(this@MainActivity, get()) { on -> set(on) }
        addView(tv, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = px(8f) })
        addView(sw)
        setOnClickListener { sw.toggle() }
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

    // ───────────────────────── 튕김 기록 · ChatGPT · 자료 보내기/받기 ─────────────────────────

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

    private fun openUrl(url: String) {
        try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE)) }
        catch (e: Exception) { showStatus("브라우저를 열지 못했어요.") }
    }

    private fun startGpt(other: Boolean, consent: Boolean) {
        try { ChatGpt.start(this, other, consent) }
        catch (e: Exception) { showStatus("ChatGPT 로그인을 시작하지 못했어요. " + Py.msg(e)) }
        catch (e: Throwable) { Guard.fail(Guard.GPT, e) }
    }

    private fun gptSignOut() {
        Thread {
            val ok = try { ChatGpt.signOut(); true } catch (e: Throwable) { Crash.caught(Guard.GPT, e); false }
            runOnUiThread {
                if (ok) showStatus("ChatGPT 로그아웃했어요.")
                LawSet.notifyListeners()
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

    // ───────────────────────── 자료 보내기·받기 ─────────────────────────

    /** kind: scan(PC QR 찍기) · export(파일로 내보내기) · import(파일에서 받기). */
    private fun xferStart(kind: String) {
        if (xferBusy) { showStatus("자료를 주고받는 중이에요. 끝나면 다시 눌러 주세요."); return }
        if (Guard.isOff(Guard.PANRYE)) { showStatus("판례 사본 기능을 이번에는 껐어요. 앱을 다시 켠 뒤 해 주세요."); return }
        when (kind) {
            "scan" -> {
                if (AppEdition.isPublic) return
                val i = shotIntent()
                xferShot = camShot; camShot = null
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
                if (reload) {
                    LawSet.reload()
                    if (::lawHost.isInitialized) for (lt in lawTabs) if (lt.kind == "case") lt.view?.let { lawHost.reloadCase(it) }
                    Chats.reload()
                }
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
                    Pair(Xfer.exportText(zip.size), false)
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

    /** 'PC 기다리는 중' 배너 상태 갱신 */
    private fun updateWaitBar() {
        if (::lawHost.isInitialized) lawHost.updatePcWaitBar()
    }

    /** ChatGPT OAuth 완료 후 브라우저에서 딥링크로 앱을 다시 엽니다. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        val sc = intent.data?.scheme
        if (sc == BuildConfig.APP_SCHEME) {
            setIntent(intent)
            gptWelcome()
            LawSet.notifyListeners()
        }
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

    // ───────────────────────── 찾기 ─────────────────────────

    private var searchPanel: LinearLayout? = null
    private var searchEdit: EditText? = null
    private var searchStatus: TextView? = null
    private var searchList: ListView? = null
    private var searchListBtn: TextView? = null
    private var searchHits: List<SearchHit> = emptyList()
    private var searchCur = -1
    private var searchGen = 0
    private var searchSession: DocSession? = null
    private var searchListOpen = true
    private var lastSearchRun = 0L
    private val searchRun = Runnable { runSearch() }

    private fun searchOpen() = searchPanel?.visibility == View.VISIBLE

    private fun toggleSearch() {
        if (searchOpen()) closeSearch() else openSearch()
    }

    private fun openSearch() {
        val t = activeTab
        val s = t?.session
        if (t?.view == null || s == null) { showStatus("먼저 PDF를 열어 주세요."); return }
        commitEditors()
        closePopup()
        if (searchPanel == null) buildSearchPanel()
        val panel = searchPanel!!
        panel.visibility = View.VISIBLE
        panel.bringToFront()
        searchBtn?.picked = true
        if (searchSession !== s) {
            searchSession = s
            searchHits = emptyList()
            searchCur = -1
            (searchList?.adapter as? BaseAdapter)?.notifyDataSetChanged()
        }
        s.startIndex { onIndexProgress(s) }
        updateSearchStatus()
        fitSearchList()
        searchEdit?.let { it.requestFocus(); it.selectAll(); showIme(it) }
        updateBack()
    }

    private fun closeSearch() {
        val p = searchPanel ?: return
        if (p.visibility != View.VISIBLE) return
        root.removeCallbacks(searchRun)
        searchEdit?.let { hideIme(it) }
        p.visibility = View.GONE
        searchBtn?.picked = false
        updateBack()
    }

    private fun buildSearchPanel() {
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.WHITE)
            elevation = 6 * dp
            visibility = View.GONE
            isClickable = true
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(10f), px(4f), px(4f), px(4f))
        }
        val edit = EditText(this).apply {
            hint = "찾을 글 (띄어쓰기·대소문자 상관없이)"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            setOnEditorActionListener { _, _, _ ->
                root.removeCallbacks(searchRun)
                runSearch(goFirst = true)
                true
            }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(e: Editable?) {
                    root.removeCallbacks(searchRun)
                    root.postDelayed(searchRun, 250)
                }
            })
        }
        row.addView(edit, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val status = TextView(this).apply {
            setTextColor(TEXT_GRAY); setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setPadding(px(6f), 0, px(4f), 0)
        }
        row.addView(status)
        row.addView(smallButton("↑") { stepHit(-1) }.apply { contentDescription = "앞에 찾은 것"; layoutParams = LinearLayout.LayoutParams(px(40f), px(40f)) })
        row.addView(smallButton("↓") { stepHit(1) }.apply { contentDescription = "다음 찾은 것"; layoutParams = LinearLayout.LayoutParams(px(40f), px(40f)) })
        val listBtn = smallButton("목록 접기") {
            searchListOpen = !searchListOpen
            fitSearchList()
        }.apply { layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, px(40f)) }
        row.addView(listBtn)
        row.addView(smallButton("닫기") { closeSearch() }.apply { layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, px(40f)) })
        panel.addView(row)
        val list = ListView(this).apply {
            dividerHeight = max(1, px(1f))
            adapter = object : BaseAdapter() {
                override fun getCount() = searchHits.size
                override fun getItem(i: Int) = searchHits[i]
                override fun getItemId(i: Int) = i.toLong()
                override fun getView(i: Int, convert: View?, parent: ViewGroup?): View {
                    val cell = (convert as? LinearLayout) ?: LinearLayout(this@MainActivity).apply {
                        orientation = LinearLayout.VERTICAL
                        setPadding(px(14f), px(7f), px(14f), px(7f))
                        addView(TextView(this@MainActivity).apply { setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f) })
                        addView(TextView(this@MainActivity).apply {
                            setTextColor(TEXT_DARK); setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                            maxLines = 2; ellipsize = TextUtils.TruncateAt.END
                        })
                    }
                    val h = searchHits[i]
                    val head = cell.getChildAt(0) as TextView
                    val body = cell.getChildAt(1) as TextView
                    val tag = SpannableString("${h.page + 1}쪽  ${h.tag}")
                    val ts = tag.length - h.tag.length
                    tag.setSpan(ForegroundColorSpan(TEXT_GRAY), 0, ts, 0)
                    tag.setSpan(ForegroundColorSpan(when (h.kind) { 1 -> Color.rgb(196, 90, 20); 2 -> Color.rgb(150, 110, 0); else -> ACCENT }), ts, tag.length, 0)
                    tag.setSpan(StyleSpan(Typeface.BOLD), ts, tag.length, 0)
                    head.text = tag
                    val sn = SpannableString(h.snippet)
                    if (h.hlEnd > h.hlStart && h.hlEnd <= sn.length) {
                        sn.setSpan(StyleSpan(Typeface.BOLD), h.hlStart, h.hlEnd, 0)
                        sn.setSpan(BackgroundColorSpan(Color.argb(90, 255, 200, 0)), h.hlStart, h.hlEnd, 0)
                    }
                    body.text = sn
                    cell.setBackgroundColor(if (i == searchCur) Color.argb(26, 49, 130, 246) else Color.TRANSPARENT)
                    return cell
                }
            }
            setOnItemClickListener { _, _, i, _ -> goHit(i) }
        }
        panel.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0))
        panel.addView(View(this).apply { setBackgroundColor(LawUi.LINE) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, max(1, px(1f))))
        content.addView(panel, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP))
        searchPanel = panel
        searchEdit = edit
        searchStatus = status
        searchList = list
        searchListBtn = listBtn
    }

    /** 목록 높이: 찾은 것만큼, 화면의 40%까지(쪽을 다 가리지 않게) */
    private fun fitSearchList() {
        val list = searchList ?: return
        val n = searchHits.size
        val lp = list.layoutParams
        lp.height = if (!searchListOpen || n == 0) 0 else min(px(58f) * n, (content.height * 0.4f).toInt())
        list.layoutParams = lp
        list.visibility = if (lp.height == 0) View.GONE else View.VISIBLE
        searchListBtn?.text = if (searchListOpen) "목록 접기" else "목록 (${n})"
        searchListBtn?.visibility = if (n == 0) View.GONE else View.VISIBLE
    }

    private fun onIndexProgress(s: DocSession) {
        if (s !== searchSession || !searchOpen()) return
        updateSearchStatus()
        val q = searchEdit?.text?.toString() ?: ""
        if (q.isBlank()) return
        val idx = s.search ?: return
        // 읽는 동안에도 찾은 것이 늘어나게(너무 자주 다시 찾지는 않게)
        if (idx.finished || SystemClock.uptimeMillis() - lastSearchRun > 700L) runSearch()
    }

    private fun runSearch(goFirst: Boolean = false) {
        val s = searchSession ?: return
        val q = searchEdit?.text?.toString() ?: ""
        val gen = ++searchGen
        lastSearchRun = SystemClock.uptimeMillis()
        if (q.isBlank()) { showHits(emptyList(), false); return }
        val body: Array<NormText?> = s.search?.body?.copyOf() ?: arrayOfNulls(s.pages.size)
        val ann = s.annotTexts()
        Thread({
            val hits = try { SearchRun.run(q, body, ann) } catch (e: Throwable) { emptyList() }
            runOnUiThread { if (gen == searchGen && searchSession === s) showHits(hits, goFirst) }
        }, "search").start()
    }

    private fun showHits(hits: List<SearchHit>, goFirst: Boolean) {
        val prev = searchHits.getOrNull(searchCur)
        searchHits = hits
        // 고쳐서 다시 찾았을 때 보던 것을 그대로 가리켜요
        searchCur = if (prev == null) -1 else hits.indexOfFirst { it.page == prev.page && it.kind == prev.kind && it.annotId == prev.annotId && it.nth == prev.nth }
        (searchList?.adapter as? BaseAdapter)?.notifyDataSetChanged()
        fitSearchList()
        updateSearchStatus()
        if (goFirst && hits.isNotEmpty()) goHit(0)
    }

    private fun updateSearchStatus() {
        val st = searchStatus ?: return
        val idx = searchSession?.search
        val n = searchSession?.pages?.size ?: 0
        val q = searchEdit?.text?.toString() ?: ""
        val reading = idx != null && !idx.finished
        val found = when {
            q.isBlank() -> ""
            searchHits.isEmpty() -> if (reading) "" else "없어요"
            searchCur >= 0 -> "${searchCur + 1}/${searchHits.size}"
            else -> "${searchHits.size}개"
        }
        st.text = if (reading) listOf("찾는 중 ${idx!!.done}/${n}쪽", found).filter { it.isNotEmpty() }.joinToString(" · ") else found
    }

    private fun stepHit(d: Int) {
        if (searchHits.isEmpty()) return
        val n = searchHits.size
        goHit(if (searchCur < 0) (if (d > 0) 0 else n - 1) else ((searchCur + d) % n + n) % n)
    }

    private fun goHit(i: Int) {
        val h = searchHits.getOrNull(i) ?: return
        val t = activeTab ?: return
        val v = t.view ?: return
        val s = t.session ?: return
        if (s !== searchSession) return
        searchCur = i
        (searchList?.adapter as? BaseAdapter)?.notifyDataSetChanged()
        searchList?.smoothScrollToPosition(i)
        updateSearchStatus()
        searchEdit?.let { hideIme(it) }
        if (h.kind == 0) {
            val q = NormText.query(searchEdit?.text?.toString() ?: "")
            s.onDoc({ st -> st.textLayer(h.page) }) { layer ->
                var r: RectF? = null
                if (layer != null && q.isNotEmpty()) {
                    val nt = NormText(layer.text)
                    val at = nt.findAll(q).getOrNull(h.nth)
                    if (at != null) r = boxesUnion(layer.boxes, nt.rawRange(at, q.length))
                }
                v.showSpot(h.page, r)
            }
        } else {
            val a = s.annots(h.page)?.firstOrNull { it.id == h.annotId }
            v.showSpot(h.page, RectF(a?.rect ?: h.rect ?: return), h.kind == 2)
        }
    }

    /** 글자 칸들(글자마다 4개)의 [range] 범위를 모두 덮는 네모. 빈칸·줄바꿈(NaN)은 빼요 */
    private fun boxesUnion(boxes: FloatArray, range: IntRange): RectF? {
        var l = Float.MAX_VALUE; var t = Float.MAX_VALUE; var r = -Float.MAX_VALUE; var b = -Float.MAX_VALUE
        for (i in range) {
            if (i * 4 + 3 >= boxes.size) break
            val x0 = boxes[i * 4]
            if (x0.isNaN()) continue
            l = min(l, x0); t = min(t, boxes[i * 4 + 1]); r = max(r, boxes[i * 4 + 2]); b = max(b, boxes[i * 4 + 3])
        }
        return if (r > l && b > t) RectF(l, t, r, b) else null
    }

    // ───────────────────────── 글상자·메모 꾸미기 ─────────────────────────

    private var fontPickCb: ((TextFonts.Def?) -> Unit)? = null

    /** 내 글꼴 추가: TTF·OTF 파일을 골라 앱 안에 복사해요 */
    private fun pickUserFont(cb: (TextFonts.Def?) -> Unit) {
        fontPickCb = cb
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
        }
        try { startActivityForResult(i, REQ_FONT) } catch (e: Exception) { fontPickCb = null; showStatus("파일을 고르는 화면을 열지 못했어요.") }
    }

    private fun fontPicked(resultCode: Int, data: Intent?) {
        val cb = fontPickCb
        fontPickCb = null
        val uri = if (resultCode == RESULT_OK) data?.data else null
        if (uri == null) { cb?.invoke(null); return }
        Thread({
            val def = TextFonts.addUserFont(this, uri)
            runOnUiThread {
                if (def == null) showStatus("TTF·OTF 글꼴 파일이 아니라서 넣지 못했어요.")
                else showStatus("'${def.label}' 글꼴을 넣었어요.")
                cb?.invoke(def)
            }
        }, "font-add").start()
    }

    /** 접고 펴는 줄. refresh()는 제목 줄 오른쪽 요약(색 동그라미 등)을 다시 그려요 */
    private class Fold(val view: LinearLayout, val refresh: () -> Unit)

    private fun foldRow(label: String, summary: () -> View, body: () -> View, refit: () -> Unit): Fold {
        val wrap = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, px(8f), 0, 0) }
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = px(38f)
        }
        head.addView(TextView(this).apply { text = label; setTextColor(TEXT_DARK); setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f) },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val sum = FrameLayout(this)
        head.addView(sum, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val chev = TextView(this).apply {
            text = "›"; setTextColor(TEXT_GRAY); setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            gravity = Gravity.CENTER
        }
        head.addView(chev, LinearLayout.LayoutParams(px(28f), px(28f)).apply { leftMargin = px(6f) })
        wrap.addView(head)
        var open: View? = null
        val refresh = {
            sum.removeAllViews()
            val v = summary()
            sum.addView(v, if (v is TextView) FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                else FrameLayout.LayoutParams(px(22f), px(22f)))
        }
        refresh()
        head.setOnClickListener {
            val o = open
            if (o != null) { wrap.removeView(o); open = null; chev.rotation = 0f }
            else { val b = body(); wrap.addView(b); open = b; chev.rotation = 90f }
            refit()
        }
        return Fold(wrap, refresh)
    }

    /** 접힌 색 줄 오른쪽에 보이는 지금 색(없으면 '없음') */
    private fun colorDot(c: Int?): View =
        if (c == null) TextView(this).apply { text = "없음"; setTextColor(TEXT_GRAY); setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f) }
        else View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(c)
                setStroke(max(1, px(1f)), Color.rgb(190, 190, 198))
            }
        }

    private fun chip(text: String, on: Boolean, onClick: () -> Unit) = TextView(this).apply {
        this.text = text
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
        gravity = Gravity.CENTER
        setPadding(px(12f), px(6f), px(12f), px(6f))
        paintChip(this, on)
        setOnClickListener { onClick() }
    }

    private fun paintChip(t: TextView, on: Boolean) {
        t.setTextColor(if (on) Color.WHITE else TEXT_DARK)
        t.background = GradientDrawable().apply { cornerRadius = 16 * dp; setColor(if (on) ACCENT else Color.rgb(238, 240, 245)) }
    }

    /** 이름 + 고르는 단추들. 두 번째 값을 부르면 단추 목록을 새로 만들어요(글꼴이 바뀌어 굵기 목록이 달라질 때) */
    private fun segRow(label: String, opts: () -> List<Pair<Int, String>>, get: () -> Int, set: (Int) -> Unit): Pair<View, () -> Unit> {
        val wrap = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, px(12f), 0, 0) }
        wrap.addView(TextView(this).apply { text = label; setTextColor(TEXT_DARK); setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f) })
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, px(6f), 0, 0) }
        wrap.addView(HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(row)
        })
        lateinit var build: () -> Unit
        build = {
            row.removeAllViews()
            for ((v, t) in opts()) {
                row.addView(chip(t, v == get()) { set(v); build() },
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = px(6f) })
            }
        }
        build()
        return Pair(wrap, build)
    }

    /** 색 고르기 몸. allowNone이면 맨 앞에 '없음' */
    private fun colorBody(allowNone: Boolean, get: () -> Int?, set: (Int?) -> Unit): View {
        val wrap = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        var none: TextView? = null
        var picker: View? = null
        lateinit var addPicker: () -> Unit
        addPicker = {
            picker?.let { wrap.removeView(it) }
            val p = colorPicker({ get() ?: 0 }, { c -> set(c); none?.let { paintChip(it, false) } })
            picker = p
            wrap.addView(p)
        }
        if (allowNone) {
            val n = chip("없음", get() == null) {
                set(null)
                none?.let { paintChip(it, true) }
                addPicker()
            }
            none = n
            wrap.addView(n, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = px(8f) })
        }
        addPicker()
        return wrap
    }

    /** 글꼴 목록: 이름을 그 글꼴로 보여 줘요. 맨 아래 [내 글꼴 추가] */
    private fun fontBody(get: () -> BoxStyle, set: (BoxStyle) -> Unit, refit: () -> Unit): View {
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, px(4f), 0, 0) }
        lateinit var build: () -> Unit
        build = {
            list.removeAllViews()
            val cur = TextFonts.defOf(get().font).name
            for (d in TextFonts.all()) {
                if (d.name == TextFonts.SYSTEM && cur != TextFonts.SYSTEM) continue
                val on = cur == d.name
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(px(10f), 0, px(4f), 0)
                    background = GradientDrawable().apply {
                        cornerRadius = 8 * dp
                        setColor(if (on) Color.argb(28, 49, 130, 246) else Color.TRANSPARENT)
                        if (on) setStroke(max(1, px(1f)), ACCENT)
                    }
                }
                row.addView(TextView(this).apply {
                    text = if (d.name == TextFonts.DEFAULT) "${d.label} (처음 값)" else d.label
                    typeface = TextFonts.typeface(d.name, 400)
                    setTextColor(TEXT_DARK); setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                    isSingleLine = true; ellipsize = TextUtils.TruncateAt.END
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                if (d.user != null) {
                    row.addView(smallButton("지우기") {
                        AlertDialog.Builder(this, android.R.style.Theme_Material_Light_Dialog_Alert)
                            .setTitle("'${d.label}' 글꼴을 지울까요?")
                            .setMessage("앱 안에 복사해 둔 글꼴 파일만 지워요. 이 글꼴로 쓴 글상자는 다음에 고칠 때 처음 글꼴(Pretendard)로 바뀌어요.")
                            .setPositiveButton("지우기") { _, _ ->
                                TextFonts.removeUserFont(d.name)
                                if (get().font == d.name) set(get().copy(font = TextFonts.DEFAULT, weight = TextFonts.nearestWeight(TextFonts.DEFAULT, get().weight)))
                                build(); refit()
                            }
                            .setNegativeButton("그만", null)
                            .show()
                    }.apply { layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, px(36f)) })
                }
                row.setOnClickListener {
                    set(get().copy(font = d.name, weight = TextFonts.nearestWeight(d.name, get().weight)))
                    build()
                }
                list.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(42f)).apply { bottomMargin = px(2f) })
            }
            list.addView(smallButton("+ 내 글꼴 추가") {
                pickUserFont { def ->
                    if (def != null) set(get().copy(font = def.name, weight = TextFonts.nearestWeight(def.name, get().weight)))
                    build(); refit()
                }
            }.apply { layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, px(40f)) })
            list.addView(hint("TTF·OTF 글꼴 파일을 골라 넣을 수 있어요. 앱 안에 복사해 두고, 여기서 지울 수 있어요."))
        }
        build()
        return list
    }

    /**
     * 글상자 꾸미기 칸들(위에서 아래로): 미리보기, 글자 색, 글자 크기, 글꼴, 글자 굵기, 상자 배경색, 테두리 색,
     * 테두리 두께, 불투명도, 가로 정렬, 세로 정렬. 바뀔 때마다 set으로 알려요.
     */
    private fun boxStyleEditor(get: () -> BoxStyle, set: (BoxStyle) -> Unit, refit: () -> Unit): LinearLayout {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val preview = BoxPreview(this).apply { style = get() }
        box.addView(preview, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(92f)).apply { topMargin = px(8f) })
        val folds = ArrayList<Fold>()
        var borderW: View? = null
        var weights: (() -> Unit)? = null
        val changed = { ns: BoxStyle ->
            set(ns)
            preview.style = ns
            for (f in folds) f.refresh()
            borderW?.alpha = if (ns.border == null) 0.45f else 1f
        }
        val fText = foldRow("글자 색", { colorDot(get().color) }, { colorBody(false, { get().color }) { c -> if (c != null) changed(get().copy(color = c)) } }, refit)
        folds.add(fText); box.addView(fText.view)
        box.addView(numberRow("글자 크기", "pt", ToolRanges.font, { get().size }, { changed(get().copy(size = it)) }))
        val fFont = foldRow("글꼴", {
            val d = TextFonts.defOf(get().font)
            TextView(this).apply { text = d.label; typeface = TextFonts.typeface(d.name, 400); setTextColor(TEXT_DARK); setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f) }
        }, { fontBody(get, { ns -> changed(ns); weights?.invoke() }, refit) }, refit)
        folds.add(fFont); box.addView(fFont.view)
        val (wRow, wBuild) = segRow("글자 굵기",
            { TextFonts.defOf(get().font).weights.map { Pair(it, TextFonts.weightLabel(it)) } },
            { TextFonts.nearestWeight(get().font, get().weight) }, { changed(get().copy(weight = it)) })
        weights = wBuild
        box.addView(wRow)
        val fFill = foldRow("상자 배경색", { colorDot(get().fill) }, { colorBody(true, { get().fill }) { c -> changed(get().copy(fill = c)) } }, refit)
        folds.add(fFill); box.addView(fFill.view)
        val fBorder = foldRow("테두리 색", { colorDot(get().border) }, { colorBody(true, { get().border }) { c -> changed(get().copy(border = c)) } }, refit)
        folds.add(fBorder); box.addView(fBorder.view)
        val bw = numberRow("테두리 두께", "pt", ToolRanges.borderW, { get().borderW }, { changed(get().copy(borderW = it)) })
        bw.alpha = if (get().border == null) 0.45f else 1f
        borderW = bw
        box.addView(bw)
        box.addView(numberRow("불투명도", "%", ToolRanges.opacity, { get().opacity * 100f }, { changed(get().copy(opacity = it / 100f)) }))
        box.addView(hint("불투명도는 상자 바탕·테두리·글자에 함께 들어가요. 테두리 색이 '없음'이면 두께는 흐리게 보이고 값은 남아 있어요."))
        box.addView(segRow("가로 정렬", { listOf(0 to "왼쪽", 1 to "가운데", 2 to "오른쪽") }, { get().hAlign }, { changed(get().copy(hAlign = it)) }).first)
        box.addView(segRow("세로 정렬", { listOf(0 to "위", 1 to "가운데", 2 to "아래") }, { get().vAlign }, { changed(get().copy(vAlign = it)) }).first)
        return box
    }

    private fun askName(title: String, start: String, done: (String) -> Unit) {
        val edit = EditText(this).apply {
            setText(start)
            isSingleLine = true
            selectAll()
        }
        val box = FrameLayout(this).apply { setPadding(px(22f), px(6f), px(22f), 0); addView(edit) }
        AlertDialog.Builder(this, android.R.style.Theme_Material_Light_Dialog_Alert)
            .setTitle(title)
            .setView(box)
            .setPositiveButton("저장") { _, _ -> val n = edit.text.toString().trim(); if (n.isNotEmpty()) done(n) }
            .setNegativeButton("그만", null)
            .show()
        showIme(edit)
    }

    /** 저장한 꾸미기 한 줄: 견본, 이름, (도구 설정 창이면) '도구 줄에 두기' */
    private fun savedStyleRow(sv: SavedBoxStyle, barToggle: Boolean, onTap: () -> Unit, onChanged: () -> Unit): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = px(44f)
            background = GradientDrawable().apply { cornerRadius = 8 * dp; setColor(Color.rgb(246, 247, 250)) }
            setPadding(px(4f), 0, px(6f), 0)
        }
        row.addView(StyleChip(this).apply { style = sv.style }, LinearLayout.LayoutParams(px(38f), px(38f)))
        row.addView(TextView(this).apply {
            text = sv.name; setTextColor(TEXT_DARK); setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            isSingleLine = true; ellipsize = TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = px(8f) })
        if (barToggle) {
            row.addView(TextView(this).apply { text = "도구 줄에 두기"; setTextColor(TEXT_GRAY); setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f) })
            row.addView(LawUi.cleanSwitch(this, sv.onBar) { on ->
                sv.onBar = on
                BoxStyles.update(this, sv.id) { it.onBar = on }
                rebuildBoxStyles()
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = px(6f) })
        }
        row.setOnClickListener { onTap() }
        row.setOnLongClickListener { savedStyleMenu(sv, row, onChanged); true }
        return row
    }

    /** 저장한 꾸미기를 길게 누르면: 고치기·이름 바꾸기·지우기 */
    private fun savedStyleMenu(sv: SavedBoxStyle, anchor: View, onChanged: () -> Unit) {
        val pm = PopupMenu(this, anchor)
        pm.menu.add(0, 1, 0, "고치기")
        pm.menu.add(0, 2, 1, "이름 바꾸기")
        pm.menu.add(0, 3, 2, "지우기")
        pm.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> editSavedStyle(sv)
                2 -> askName("이름 바꾸기", sv.name) { n ->
                    BoxStyles.update(this, sv.id) { it.name = n }
                    onChanged(); rebuildBoxStyles()
                }
                3 -> AlertDialog.Builder(this, android.R.style.Theme_Material_Light_Dialog_Alert)
                    .setTitle("'${sv.name}'을 지울까요?")
                    .setMessage("저장한 꾸미기와 도구 줄 단추만 지워요. 이 꾸미기로 이미 만든 글상자는 그대로예요.")
                    .setPositiveButton("지우기") { _, _ ->
                        BoxStyles.remove(this, sv.id)
                        if (boxStyleId == sv.id) boxStyleId = ""
                        onChanged(); rebuildBoxStyles()
                    }
                    .setNegativeButton("그만", null)
                    .show()
            }
            true
        }
        pm.show()
    }

    /** 저장한 꾸미기 고치기: 창을 닫을 때 저장해요(도구 줄 단추도 바뀜) */
    private fun editSavedStyle(sv: SavedBoxStyle) {
        val anchor = toolButtons[ToolType.TEXT] ?: return
        closePopup()
        commitEditors()
        var cur = sv.style
        val box = popupBox()
        box.addView(TextView(this).apply {
            text = "꾸미기 고치기 · ${sv.name}"
            setTextColor(TEXT_DARK); setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f); typeface = Typeface.DEFAULT_BOLD
        })
        box.addView(boxStyleEditor({ cur }, { cur = it }) { refitPopup(box, anchor) })
        box.addView(hint("창을 닫으면 저장돼요."))
        showPopup(box, anchor) {
            BoxStyles.update(this, sv.id) { it.style = cur }
            if (boxStyleId == sv.id) {
                val st = styles[ToolType.TEXT]!!
                BoxPrefs.save(this, cur, st)
                ToolPrefs.save(this, styles)
            }
            rebuildBoxStyles()
        }
    }

    /** 지금 글상자 도구 꾸미기가 저장한 것 가운데 무엇과 같은지(도구 줄 단추 표시용) */
    private var boxStyleId = ""

    private fun useSavedStyle(sv: SavedBoxStyle) {
        val st = styles[ToolType.TEXT]!!
        BoxPrefs.save(this, sv.style, st)
        ToolPrefs.save(this, styles)
        boxStyleId = sv.id
        getSharedPreferences("ui", MODE_PRIVATE).edit().putString("boxStyle", sv.id).apply()
        setTool(ToolType.TEXT)
    }

    /** 도구 줄의 저장한 꾸미기 단추들(글상자 단추 바로 뒤) */
    private fun rebuildBoxStyles() {
        if (!::boxRow.isInitialized) return
        boxRow.removeAllViews()
        boxButtons.clear()
        for (sv in BoxStyles.list(this)) {
            if (!sv.onBar) continue
            val b = StyleChip(this).apply {
                style = sv.style
                contentDescription = "글상자 꾸미기 ${sv.name}"
                tooltipText = "${sv.name} (길게: 고치기·이름 바꾸기·지우기)"
            }
            b.setOnClickListener { useSavedStyle(sv) }
            b.setOnLongClickListener { savedStyleMenu(sv, b) { rebuildBoxStyles() }; true }
            boxButtons[sv.id] = b
            boxRow.addView(b, LinearLayout.LayoutParams(px(36f), ViewGroup.LayoutParams.MATCH_PARENT))
        }
        updateToolButtons()
    }

    /** 글상자 도구 설정: 저장한 꾸미기 목록, 꾸미기 칸들, [이 꾸미기 저장] */
    private fun openTextSettings(anchor: View) {
        closePopup()
        commitEditors()
        val st = styles[ToolType.TEXT]!!
        var cur = BoxPrefs.load(this, st)
        val box = popupBox()
        box.addView(TextView(this).apply {
            text = ToolType.TEXT.label
            setTextColor(TEXT_DARK); setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f); typeface = Typeface.DEFAULT_BOLD
        })
        val refit = { refitPopup(box, anchor) }
        val saved = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        box.addView(saved)
        val holder = FrameLayout(this)
        box.addView(holder)
        val setCur = { ns: BoxStyle -> cur = ns; st.color = ns.color; st.size = ns.size; st.opacity = ns.opacity; updateToolButtons() }
        val buildEditor = {
            holder.removeAllViews()
            holder.addView(boxStyleEditor({ cur }, setCur, refit))
        }
        lateinit var buildSaved: () -> Unit
        buildSaved = {
            saved.removeAllViews()
            val list = BoxStyles.list(this)
            if (list.isNotEmpty()) {
                saved.addView(sectionTitle("저장한 꾸미기"))
                for (sv in list) {
                    saved.addView(savedStyleRow(sv, true, {
                        setCur(sv.style)
                        boxStyleId = sv.id
                        buildEditor(); refit()
                        showStatus("'${sv.name}'을 불러왔어요.")
                    }, { buildSaved(); refit() }), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = px(6f) })
                }
                saved.addView(hint("누르면 그 꾸미기를 불러와요. 길게 누르면 고치기·이름 바꾸기·지우기."))
            }
        }
        buildSaved()
        buildEditor()
        box.addView(TextView(this).apply {
            text = "이 꾸미기 저장"
            setTextColor(Color.WHITE); setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply { cornerRadius = 10 * dp; setColor(ACCENT) }
            setOnClickListener {
                askName("이 꾸미기 저장", BoxStyles.nextName(this@MainActivity)) { n ->
                    val sv = BoxStyles.add(this@MainActivity, n, cur, false)
                    boxStyleId = sv.id
                    buildSaved(); refit()
                    showStatus("'${sv.name}'으로 저장했어요. 목록에서 '도구 줄에 두기'를 켜면 도구 줄에 단추가 생겨요.")
                }
            }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(42f)).apply { topMargin = px(14f) })
        box.addView(hint("S펜으로 누르면 글에 맞춰 늘어나는 글상자가, 끌면 그 크기의 글상자가 생겨요(글은 너비에서 줄을 나누고 넘치면 아래로 늘어나요). 다른 곳을 누르면 저장돼요."))
        box.addView(hint("이미 있는 글상자는 '고르기'로 고른 뒤 [꾸미기]로 바꿔요. 모서리 손잡이를 끌면 너비가 바뀌고 줄이 다시 나뉘어요."))
        showPopup(box, anchor) {
            BoxPrefs.save(this, cur, st)
            ToolPrefs.save(this, styles)
            if (boxStyleId.isNotEmpty() && BoxStyles.find(this, boxStyleId)?.style != cur) boxStyleId = ""
            getSharedPreferences("ui", MODE_PRIVATE).edit().putString("boxStyle", boxStyleId).apply()
            updateToolButtons()
            activeView?.invalidate()
        }
    }

    /** 고른 글상자 꾸미기: 바꾸는 대로 바로 보이고, 창을 닫을 때 한 번에 되돌릴 수 있게 남겨요 */
    private fun openBoxStyleForSel(anchor: View) {
        val v = activeView ?: return
        val boxes = v.selection.filter { it.kind == Kind.FREETEXT }
        if (boxes.isEmpty()) return
        closePopup()
        commitEditors()
        val olds = boxes.map { it.copy() }
        fun wu(a: Annot) = v.session.pages.getOrNull(a.page)?.widthUnit ?: 1f
        var cur = BoxStyle.of(boxes[0], wu(boxes[0]))
        var touched = false
        val reflow = { i: Int, nb: Annot ->
            nb.clearApLayout()
            val pw = v.session.pages.getOrNull(nb.page)?.w
            if (pw != null) nb.rect.set(TextLayout.fit(nb, pw, if (nb.autoW) 0f else olds[i].rect.height()))
            v.session.applyUi(OpBox(nb.id, nb))
        }
        val applyChanged = { prev: BoxStyle, ns: BoxStyle ->
            for ((i, a) in boxes.withIndex()) {
                val nb = a.copy()
                ns.applyChanged(prev, nb, wu(a))
                reflow(i, nb)
            }
            touched = true
            v.invalidate()
        }
        val applyAll = { ns: BoxStyle ->
            for ((i, a) in boxes.withIndex()) {
                val nb = a.copy()
                ns.applyTo(nb, wu(a))
                reflow(i, nb)
            }
            touched = true
            v.invalidate()
        }
        val box = popupBox()
        box.addView(TextView(this).apply {
            text = if (boxes.size > 1) "글상자 꾸미기 · ${boxes.size}개" else "글상자 꾸미기"
            setTextColor(TEXT_DARK); setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f); typeface = Typeface.DEFAULT_BOLD
        })
        val refit = { refitPopup(box, anchor) }
        val holder = FrameLayout(this)
        val buildEditor = {
            holder.removeAllViews()
            holder.addView(boxStyleEditor({ cur }, { ns -> val prev = cur; cur = ns; applyChanged(prev, ns) }, refit))
        }
        val list = BoxStyles.list(this)
        if (list.isNotEmpty()) {
            box.addView(sectionTitle("저장한 꾸미기"))
            for (sv in list) {
                box.addView(savedStyleRow(sv, false, {
                    cur = sv.style
                    applyAll(sv.style)
                    buildEditor(); refit()
                }, {}), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = px(6f) })
            }
        }
        box.addView(holder)
        buildEditor()
        if (boxes.size > 1) box.addView(hint("바꾼 것만 고른 글상자 모두에 들어가요. 나머지는 글상자마다 그대로예요."))
        showPopup(box, anchor) {
            if (!touched) return@showPopup
            val undo = ArrayList<Op>(); val redo = ArrayList<Op>()
            for ((i, a) in boxes.withIndex()) {
                undo.add(OpBox(a.id, olds[i]))
                redo.add(OpBox(a.id, a.copy()))
            }
            v.session.commit(UndoEntry(undo, redo))
            v.invalidate()
        }
    }

    /** 글상자를 골랐을 때 [⋯]: 평탄화(쪽에 새기기) */
    private fun openBoxMore(anchor: View) {
        val pm = PopupMenu(this, anchor)
        pm.menu.add(0, 1, 0, "평탄화(쪽에 새기기)")
        pm.setOnMenuItemClickListener { if (it.itemId == 1) askFlatten(); true }
        pm.show()
    }

    private fun askFlatten() {
        val t = activeTab ?: return
        val v = t.view ?: return
        val s = t.session ?: return
        val ids = v.selection.filter { it.kind == Kind.FREETEXT }.map { it.id }
        if (ids.isEmpty()) return
        commitEditors()
        AlertDialog.Builder(this, android.R.style.Theme_Material_Light_Dialog_Alert)
            .setTitle(if (ids.size > 1) "글상자 ${ids.size}개를 쪽에 새길까요?" else "글상자를 쪽에 새길까요?")
            .setMessage("쪽에 새기면 다시 고치거나 옮길 수 없어요. 다른 PDF 앱의 검색에도 걸려요.")
            .setPositiveButton("새기기") { _, _ ->
                v.clearSelection()
                s.flatten(ids) { ok ->
                    if (ok) SearchIndex.cacheFile(this, t.uri).delete()
                    if (ok) reloadTab(t, if (ids.size > 1) "글상자 ${ids.size}개를 쪽에 새겼어요." else "글상자를 쪽에 새겼어요.")
                    else showStatus("쪽에 새기지 못했어요. 글상자는 그대로예요.")
                }
            }
            .setNegativeButton("그만", null)
            .show()
    }

    /** 메모 모양 단추들(다섯 개씩 줄) */
    private fun noteShapeGrid(get: () -> NoteShape, color: () -> Int, set: (NoteShape) -> Unit): View {
        val wrap = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, px(12f), 0, 0) }
        wrap.addView(TextView(this).apply { text = "모양"; setTextColor(TEXT_DARK); setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f) })
        val cells = ArrayList<NoteShapeView>()
        var row: LinearLayout? = null
        for ((k, sh) in NoteShape.values().withIndex()) {
            if (k % 5 == 0) {
                row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, px(4f), 0, 0) }
                wrap.addView(row)
            }
            val cell = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
            val iv = NoteShapeView(this).apply {
                shape = sh; this.color = color(); picked = sh == get()
                contentDescription = sh.label
            }
            cells.add(iv)
            cell.addView(iv, LinearLayout.LayoutParams(px(44f), px(44f)))
            cell.addView(TextView(this).apply {
                text = sh.label; setTextColor(TEXT_GRAY); setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
                gravity = Gravity.CENTER; isSingleLine = true
            })
            cell.setOnClickListener {
                set(sh)
                for (c in cells) c.picked = c.shape == sh
            }
            row!!.addView(cell, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        // 마지막 줄이 덜 차면 빈칸으로 맞춰요
        val rest = (5 - NoteShape.values().size % 5) % 5
        repeat(rest) { row!!.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f)) }
        wrap.tag = cells
        return wrap
    }

    /** 메모 도구 설정: 미리보기, 색, 불투명도, 모양, 아이콘 크기 */
    private fun openNoteSettings(anchor: View) {
        closePopup()
        commitEditors()
        val st = styles[ToolType.NOTE]!!
        var shape = NotePrefs.shape(this)
        var icon = NotePrefs.iconDp(this)
        val box = popupBox()
        box.addView(TextView(this).apply {
            text = ToolType.NOTE.label
            setTextColor(TEXT_DARK); setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f); typeface = Typeface.DEFAULT_BOLD
        })
        val preview = NoteShapeView(this).apply {
            this.shape = shape; color = st.color; opacity = st.opacity; iconDp = icon
            background = GradientDrawable().apply { setColor(Color.WHITE); setStroke(max(1, px(1f)), Color.rgb(220, 222, 230)) }
        }
        box.addView(preview, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(78f)).apply { topMargin = px(8f) })
        var grid: View? = null
        val recolorGrid = { @Suppress("UNCHECKED_CAST") (grid?.tag as? List<NoteShapeView>)?.forEach { it.color = st.color } }
        box.addView(colorPicker({ st.color }, { st.color = it; preview.color = it; recolorGrid(); updateToolButtons() }))
        box.addView(numberRow("불투명도", "%", ToolRanges.opacity, { st.opacity * 100f }, { st.opacity = it / 100f; preview.opacity = st.opacity }))
        val g = noteShapeGrid({ shape }, { st.color }) { shape = it; preview.shape = it }
        grid = g
        box.addView(g)
        box.addView(numberRow("아이콘 크기", "dp", ToolRanges.noteIcon, { icon }, { icon = it; preview.iconDp = it }))
        box.addView(hint("S펜으로 누른 곳에 메모가 붙어요. 메모 표시를 누르면 열리고, 메모 도구로 끌면 옮겨져요."))
        box.addView(hint("이미 있는 메모는 '고르기'로 고른 뒤 [꾸미기]로 색·모양을 바꿔요. 아이콘 크기는 화면에 보이는 크기예요."))
        showPopup(box, anchor) {
            ToolPrefs.save(this, styles)
            NotePrefs.setShape(this, shape)
            NotePrefs.setIconDp(this, icon)
            for (t in tabs) t.view?.let { it.noteShape = shape; it.noteIconDp = icon }
            updateToolButtons()
        }
    }

    /** 고른 메모 꾸미기: 색·불투명도·모양(고른 메모 모두에, 닫을 때 한 번에 되돌릴 수 있게) */
    private fun openNoteStyleForSel(anchor: View) {
        val v = activeView ?: return
        val notes = v.selection.filter { it.kind == Kind.NOTE }
        if (notes.isEmpty()) return
        closePopup()
        commitEditors()
        val olds = notes.map { OpNote(it.id, it.color, it.opacity, it.noteName) }
        var color = notes[0].color
        var opacity = notes[0].opacity
        var shape = NoteShape.of(notes[0].noteName)
        var touched = false
        val apply = { c: Int?, o: Float?, s: NoteShape? ->
            for (a in notes) v.session.applyUi(OpNote(a.id, c ?: a.color, o ?: a.opacity, s?.pdf ?: a.noteName))
            touched = true
            v.invalidate()
        }
        val box = popupBox()
        box.addView(TextView(this).apply {
            text = if (notes.size > 1) "메모 꾸미기 · ${notes.size}개" else "메모 꾸미기"
            setTextColor(TEXT_DARK); setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f); typeface = Typeface.DEFAULT_BOLD
        })
        var grid: View? = null
        box.addView(colorPicker({ color }, { c ->
            color = c; apply(c, null, null)
            @Suppress("UNCHECKED_CAST") (grid?.tag as? List<NoteShapeView>)?.forEach { it.color = c }
        }))
        box.addView(numberRow("불투명도", "%", ToolRanges.opacity, { opacity * 100f }, { opacity = it / 100f; apply(null, opacity, null) }))
        val g = noteShapeGrid({ shape }, { color }) { shape = it; apply(null, null, it) }
        grid = g
        box.addView(g)
        showPopup(box, anchor) {
            if (!touched) return@showPopup
            val redo = notes.map { OpNote(it.id, it.color, it.opacity, it.noteName) }
            v.session.commit(UndoEntry(olds, redo))
            v.invalidate()
        }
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
            camShot = u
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
            camShot = null
            null
        }
    }

    private var myRefBtnId: String = ""
    private var myRefCb: ((JSONObject) -> Unit)? = null

    private fun pickLawImages(fromCamera: Boolean, plain: Boolean = false, cb: (List<String>) -> Unit) {
        lawImgCb = cb
        camShot = null
        val intent = if (fromCamera) {
            shotIntent() ?: run {
                lawImgCb = null
                showStatus("카메라 앱을 열지 못했어요.")
                return
            }
        } else {
            // 그림 고르기 창 하나에 사진·파일 고르기와 사진 찍기를 함께 보여요.
            // 찍은 사진은 앱 캐시에만 두고 갤러리에는 남기지 않아요(새 권한은 받지 않아요).
            val pick = Intent(Intent.ACTION_GET_CONTENT).apply {
                type = "image/*"
                addCategory(Intent.CATEGORY_OPENABLE)
                putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
            }
            val cam = if (plain) null else shotIntent()
            if (cam == null) pick else Intent.createChooser(pick, "그림 고르기").apply {
                putExtra(Intent.EXTRA_INITIAL_INTENTS, arrayOf(cam))
            }
        }
        try {
            startActivityForResult(intent, REQ_LAW_IMG)
        } catch (e: Exception) {
            lawImgCb = null
            camShot?.let { ShotProvider.fileFor(this, it)?.delete() }
            camShot = null
            showStatus("파일 고르는 화면을 열지 못했어요.")
        }
    }

    private fun pickMyRefFiles(btnId: String, cb: (JSONObject) -> Unit) {
        myRefBtnId = btnId
        myRefCb = cb
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        }
        try {
            startActivityForResult(i, REQ_MYREF)
        } catch (e: Exception) {
            myRefCb = null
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
        if (requestCode == REQ_FONT) { fontPicked(resultCode, data); return }
        if (requestCode == REQ_XFER_SHOT || requestCode == REQ_XFER_OUT || requestCode == REQ_XFER_IN) {
            xferResult(requestCode, resultCode, data)
            return
        }
        if (requestCode == REQ_LAW_IMG) {
            val cb = lawImgCb
            lawImgCb = null
            val shot = camShot
            camShot = null
            val uris = ArrayList<Uri>()
            if (resultCode == RESULT_OK) {
                val clip = data?.clipData
                if (clip != null && clip.itemCount > 0) {
                    for (k in 0 until clip.itemCount) clip.getItemAt(k).uri?.let { uris.add(it) }
                } else if (data?.data != null) {
                    data.data?.let { uris.add(it) }
                } else if (shot != null) {
                    val sf = ShotProvider.fileFor(this, shot)
                    if (sf != null && sf.length() > 0L) uris.add(shot)
                }
            }
            if (uris.isEmpty()) {
                shot?.let { ShotProvider.fileFor(this, it)?.delete() }
                return
            }
            Thread({
                val out = ArrayList<String>()
                val errs = ArrayList<String>()
                for (u in uris) {
                    try {
                        // 붙여넣기·끌어놓기와 같은 한도로 읽고, 보낼 수 있는 크기·종류(7.5MB, 8000px, PNG·JPG·GIF·WEBP)로 맞춰요
                        val raw = contentResolver.openInputStream(u)?.use { readAll(it, 64L * 1024 * 1024) }
                            ?: throw IllegalArgumentException("파일을 열지 못했어요.")
                        out.add(LqImg.prep(raw).first)
                    } catch (t: Throwable) {
                        errs.add(Py.msg(t))
                    }
                }
                shot?.let { ShotProvider.fileFor(this, it)?.delete() }
                runOnUiThread {
                    for (m in errs) lawToast("이미지를 붙이지 못했어요: $m", 2600L)
                    if (out.isNotEmpty()) cb?.invoke(out)
                }
            }, "law-img-encode").start()
            return
        }
        if (requestCode == REQ_LAW_FILE) {
            val cb = lawFileCb
            lawFileCb = null
            if (resultCode != RESULT_OK || data == null || cb == null) return
            val uris = ArrayList<Uri>()
            val clip = data.clipData
            if (clip != null) for (k in 0 until clip.itemCount) clip.getItemAt(k).uri?.let { uris.add(it) }
            else data.data?.let { uris.add(it) }
            AiAttachUi.readUris(this, uris) { imgs, files, errs ->
                for (m in errs) lawToast(m, 4000L)
                if (imgs.isNotEmpty() || files.isNotEmpty()) cb(imgs, files)
            }
            return
        }
        if (requestCode == REQ_OPEN && (resultCode != RESULT_OK || data == null)) pdfHere = null
        if (requestCode == REQ_MYREF) {
            val btnId = myRefBtnId
            val cb = myRefCb
            myRefBtnId = ""
            myRefCb = null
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
                        if (!BuildConfig.IS_PUBLIC && AppSet.aiWhere == "pc") {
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
                    if (!BuildConfig.IS_PUBLIC && AppSet.aiWhere == "pc") {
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
                    cb?.invoke(res)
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
                // 새 탭의 [PDF 열기]로 골랐으면 첫 PDF는 그 탭 자리에서 열어요
                var here = pdfHere?.takeIf { it in lawTabs }
                pdfHere = null
                var usedHere = false
                for (u in uris) {
                    try {
                        contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                    } catch (e: Exception) {
                        try { contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (x: Exception) { }
                    }
                    val h = here
                    if (h != null) { here = null; usedHere = true; pdfIntoNewTab(h, u); continue }
                    last = openTab(u, null, false)
                }
                if (!usedHere) last?.let { activate(tabs.indexOf(it)) }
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

    override fun editText(v: PdfDocView, page: Int, existing: Annot?, x: Float, y: Float, w: Float, h: Float) {
        commitEditors()
        val s = v.session
        val pi = s.pages.getOrNull(page) ?: return
        val st = styles[ToolType.TEXT]!!
        val box: Annot
        var minH = 0f
        if (existing != null) {
            box = existing.copy()
            box.clearApLayout()
            if (!existing.autoW) minH = existing.rect.height()
        } else {
            box = Annot(-1, page, Kind.FREETEXT)
            BoxPrefs.load(this, st).applyTo(box, pi.widthUnit)
            if (w > 0f && h > 0f) {
                box.autoW = false
                box.rect.set(x, y, x + w, y + h)
                minH = h
            } else {
                box.autoW = true
                val ins = TextLayout.inset(box.fontSize, box.width)
                val l = x - ins
                val t = y - ins - TextLayout.lineHeight(box.fontSize, box.font, box.weight) / 2f
                box.rect.set(l, t, l, t)
            }
        }
        val edit = EditText(this).apply {
            setText(existing?.text ?: "")
            includeFontPadding = false
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            isSingleLine = false
            setOnKeyListener { _, code, ev ->
                if (code == KeyEvent.KEYCODE_ESCAPE && ev.action == KeyEvent.ACTION_UP) { commitEditors(); true } else false
            }
        }
        // 바깥 얇은 파란 점선은 '쓰는 중' 표시, 안쪽은 저장될 바탕·테두리·글 그대로
        val frame = FrameLayout(this).apply {
            val m = px(3f)
            setPadding(m, m, m, m)
            background = GradientDrawable().apply {
                setColor(Color.TRANSPARENT)
                setStroke(max(1, px(1f)), ACCENT, 5 * dp, 3 * dp)
            }
            addView(edit, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        val te = TextEdit(v, page, existing, box, minH, edit, frame)
        textEdit = te
        if (existing != null) v.editingId = existing.id
        content.addView(frame, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        placeTextEdit(te)
        edit.setSelection(edit.text.length)
        showIme(edit)
        updateBack()
    }

    private fun placeTextEdit(te: TextEdit) {
        val v = te.view
        val sc = v.scale
        val b = te.box
        val e = te.edit
        val op = b.opacity.coerceIn(0.05f, 1f)
        fun withA(c: Int) = Color.argb((255 * op).roundToInt(), Color.red(c), Color.green(c), Color.blue(c))
        // 이 함수는 화면이 다시 놓일 때마다 불려요. 값이 같을 때 다시 넣으면 또 다시 놓기를 불러
        // 쓰는 동안 매 순간 다시 놓기가 되풀이되므로, 바뀐 것만 넣어요
        val tf = TextFonts.typeface(b.font, b.weight)
        if (e.typeface !== tf) e.typeface = tf
        val tc = withA(b.color)
        if (e.currentTextColor != tc) e.setTextColor(tc)
        val ts = b.fontSize * sc
        if (abs(e.textSize - ts) > 0.01f) e.setTextSize(TypedValue.COMPLEX_UNIT_PX, ts)
        val bw = if (b.width > 0f) max(1, (b.width * sc).roundToInt()) else 0
        val fillC = if (b.hasFill) withA(b.fill) else Color.TRANSPARENT
        val bc = withA(b.borderColor)
        val key = "$fillC/$bw/$bc"
        if (te.bgKey != key) {
            te.bgKey = key
            e.background = GradientDrawable().apply {
                setColor(fillC)
                if (bw > 0) setStroke(bw, bc)
            }
        }
        val ins = (TextLayout.inset(b.fontSize, b.width) * sc).roundToInt()
        if (e.paddingLeft != ins || e.paddingTop != ins || e.paddingRight != ins || e.paddingBottom != ins) e.setPadding(ins, ins, ins, ins)
        val gr = (when (b.hAlign) { 1 -> Gravity.CENTER_HORIZONTAL; 2 -> Gravity.END; else -> Gravity.START }) or
            (when (b.vAlign) { 1 -> Gravity.CENTER_VERTICAL; 2 -> Gravity.BOTTOM; else -> Gravity.TOP })
        if (e.gravity != gr) e.gravity = gr
        val lp = e.layoutParams as FrameLayout.LayoutParams
        val minW: Int
        val maxW: Int
        val lw: Int
        if (b.autoW) {
            lw = ViewGroup.LayoutParams.WRAP_CONTENT
            val pi = v.session.pages[te.page]
            val right = v.screenX(te.page, pi.w)
            minW = max(px(40f), (b.fontSize * sc).roundToInt() + 2 * ins)
            maxW = max(px(120f), (right - v.screenX(te.page, b.rect.left)).roundToInt())
        } else {
            lw = max(px(24f), (b.rect.width() * sc).roundToInt())
            minW = 0
            maxW = Int.MAX_VALUE
        }
        if (e.minWidth != minW) e.minWidth = minW
        if (e.maxWidth != maxW) e.maxWidth = maxW
        val minH = (te.minH * sc).roundToInt()
        if (e.minHeight != minH) e.minHeight = minH
        if (lp.width != lw) { lp.width = lw; e.layoutParams = lp }
        val m = te.frame.paddingLeft
        te.frame.translationX = v.screenX(te.page, b.rect.left) - m
        te.frame.translationY = v.screenY(te.page, b.rect.top) - m
    }

    private fun commitText() {
        val te = textEdit ?: return
        textEdit = null
        hideIme(te.edit)
        content.removeView(te.frame)
        te.view.commitText(te.page, te.existing, te.edit.text.toString(), te.box, te.minH)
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
            val b = te.box
            val lh = TextLayout.lineHeight(b.fontSize, b.font, b.weight)
            val lines = max(1, te.edit.lineCount)
            te.view.reveal(te.page, b.rect.top + max(lh * lines + TextLayout.inset(b.fontSize, b.width) * 2, te.minH), bottom.toFloat())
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
        if (searchOpen()) { closeSearch(); return true }
        val v = activeView
        if (v != null && v.selection.isNotEmpty()) { v.clearSelection(); return true }
        if (v != null && v.bandSel != null) { v.setBand(null); return true }
        if (lawBackReady()) {
            val lt = lawCur!!
            val p = lt.retPdf?.takeIf { it in tabs }
            val r = lt.retLaw?.takeIf { it in lawTabs }
            lt.retPdf = null
            lt.retLaw = null
            if (p != null) activate(tabs.indexOf(p)) else if (r != null) showLawTab(r)
            return true
        }
        // 그 밖에는 이 판례 화면에서 앞서 본 판례로
        if (lawOn && ::lawHost.isInitialized && lawHost.navigateBack()) return true
        return false
    }

    private fun needBack(): Boolean =
        viewer != null || noteOpen != null || textEdit != null || searchOpen() || (activeView?.selection?.isNotEmpty() == true) ||
            activeView?.bandSel != null || lawBackReady() || (lawOn && ::lawHost.isInitialized && lawHost.canNavigateBack())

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
        // 네이티브 판례·조문·법리·질문 탭 상태 저장(기존 webTabs 키 스키마 100% 호환)
        val wa = JSONArray()
        for (w in lawTabs) {
            val o = JSONObject().put("k", w.kind).put("n", w.name).put("h", w.hash).put("c", w.caseNo)
            w.lone?.let { o.put("lt", it.text).put("lc", it.ctx).put("lf", it.from) }
            wa.put(o)
        }
        getSharedPreferences("ui", MODE_PRIVATE).edit()
            .putString("tabs", arr.toString())
            .putInt("active", active)
            .putBoolean("web", lawOn)
            .putString("webTabs", wa.toString())
            .putInt("webAt", lawCur?.let { lawTabs.indexOf(it) } ?: -1)
            .apply()
    }

    private fun restoreSession() {
        val ui = getSharedPreferences("ui", MODE_PRIVATE)
        val s = ui.getString("tabs", null) ?: "[]"
        val act = ui.getInt("active", 0)
        // 판례 탭들은 PDF 탭을 열 때 저장이 한 번 돌아 덮이기 전에 먼저 읽어 둡니다.
        val webSaved = ui.getString("webTabs", null) ?: "[]"
        val wAt = ui.getInt("webAt", if (ui.getBoolean("web", false)) 0 else -1)
        val perms = contentResolver.persistedUriPermissions.map { it.uri }.toSet()
        try {
            val arr = JSONArray(s)
            for (k in 0 until arr.length()) {
                val o = arr.getJSONObject(k)
                val u = Uri.parse(o.getString("u"))
                val own = u.scheme == "file" && (u.path?.let { java.io.File(it).exists() } == true)
                if (u !in perms && !own) {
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
        // 네이티브 판례 탭 복원(실제 화면 뷰는 활성화 시 지연 생성).
        // 예전 판의 'AI' 탭(k=home)은 없애고, 그 탭이 보던 판례가 있으면 판례 탭으로 남겨요. 예전 새 탭·법률 질문 탭은 채팅 탭이 돼요.
        var wShow: LawTab? = null
        try {
            val wa = JSONArray(webSaved)
            for (k in 0 until wa.length()) {
                val o = wa.getJSONObject(k)
                val h = o.optString("h", "").takeIf { it.isEmpty() || it.startsWith("#") } ?: ""
                var kind = o.optString("k", "case")
                if (BuildConfig.IS_PUBLIC && kind == "paper") continue
                var name = o.optString("n", "판례")
                var hh = h
                val c = o.optString("c", "")
                when (kind) {
                    "home" -> {
                        val no = c.ifEmpty { if (h.length > 1 && !h.startsWith("#law") && !h.startsWith("#new")) Uri.decode(h.substring(1)).replace(Regex("\\s"), "") else "" }
                        if (no.isEmpty() || caseTabFor(no) != null) continue
                        kind = "case"; name = no; hh = "#" + Uri.encode(no)
                    }
                    "new" -> { kind = "chat"; name = "새 채팅"; hh = "#chat?new=" + h.substringAfter("k=", "").ifEmpty { java.lang.Long.toString(System.currentTimeMillis() + k, 36) } }
                    "law" -> {
                        kind = "chat"
                        val q = try { Uri.parse("np://x/?" + h.substringAfter('?', "")) } catch (_: Exception) { null }
                        val conv = q?.getQueryParameter("conv").orEmpty()
                        val nw = q?.getQueryParameter("new").orEmpty()
                        hh = when {
                            conv.isNotEmpty() -> "#chat?id=$conv"
                            nw.isNotEmpty() -> "#chat?new=$nw"
                            else -> Chats.list().firstOrNull()?.let { "#chat?id=" + it.id } ?: ("#chat?new=" + java.lang.Long.toString(System.currentTimeMillis() + k, 36))
                        }
                    }
                }
                val w = newLawTab(kind, name, hh)
                w.caseNo = if (kind == "case" && c.isEmpty() && o.optString("k") == "home") name else c
                val lt = o.optString("lt", "")
                if (w.kind == "lone" && lt.isNotBlank()) {
                    w.lone = LoneReq(w.caseNo, lt, o.optString("lc", ""), o.optString("lf", "책 PDF"))
                }
                if (k == wAt) wShow = w
            }
        } catch (e: Exception) { }
        when {
            wShow != null -> showLawTab(wShow!!)
            tabs.isEmpty() -> showLawTab(recentLaw() ?: newChatTab())
            else -> { styleChips(); saveSession() }
        }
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

    private fun reloadTab(t: Tab, msg: String? = null) {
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
        showStatus(msg ?: "다른 앱에서 바뀐 ‘${t.name}’${Josa.of(t.name, "을", "를")} 다시 불러왔어요.")
        if (i == active) updateBars()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        for ((i, t) in tabs.withIndex()) if (i != active) t.view?.release()
    }

    override fun onDestroy() {
        try { settingsDlg?.dismiss() } catch (e: Throwable) { }
        settingsDlg = null
        for (t in tabs) t.session?.close()
        Guard.attach(null)
        try { Pc.listeners.remove(pcListener) } catch (e: Throwable) { }
        try { ChatGpt.listeners.remove(gptListener) } catch (e: Throwable) { }
        try { AiCall.onLimit = null } catch (e: Throwable) { }
        try { AiCall.onFail = null; AiBusy.askPerm = null } catch (e: Throwable) { }
        try { PPrep.attach(null) } catch (e: Throwable) { }
        PrepWorker.setRunning(false)
        for (w in lawTabs) {
            (w.view as? LawDestroyable)?.destroy()
            w.view = null
        }
        if (::lawHost.isInitialized) lawHost.destroy()
        super.onDestroy()
    }

    // ───────────────────────── 톡 미리보기 · 분할 보기 · 왼쪽 서랍 · 홀짝 여백 자르기 ─────────────────────────

    /** PDF의 판례·조문 점선을 짧게 톡 눌렀을 때 밝은 미리보기 카드 */
    private fun showMarkPreviewDialog(v: PdfDocView?, no: String, law: String, jo: String, date: String = "") {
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
        LawFonts.applyTree(card)

        var copyPayload = headLabel
        val dlg = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Light_Dialog_Alert)
            .setView(card)
            .setPositiveButton("새 탭에서 열기") { d, _ ->
                d.dismiss()
                if (isArt) openArtDirect(v, law, jo, date) else openCaseDirect(v, no)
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
            if (lawCur == null) {
                val lt = recentLaw() ?: newChatTab()
                lawCur = lt
                lt.shownAt = System.currentTimeMillis()
                lawHost.setContentView(ensureLawView(lt))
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
            // 분할 해제 시 PDF가 열려 있으면 PDF 단독 보기로, 없으면 판례·채팅 탭 단독 보기로
            if (active in tabs.indices) {
                hideLawTab()
            }
        }
        styleChips()
        updateBars()
        updateBack()
        saveSession()
    }

    /** splitMode·splitRatio에 맞춰 content / splitHandle / lawHost 레이아웃 갱신 */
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
        val wLp = lawHost.layoutParams as LinearLayout.LayoutParams
        if (split) {
            val ratio = AppSet.splitRatio
            content.visibility = View.VISIBLE
            splitHandle.visibility = View.VISIBLE
            lawHost.visibility = View.VISIBLE
            cLp.width = 0; cLp.weight = ratio
            wLp.width = 0; wLp.weight = 1f - ratio
        } else if (lawOn) {
            content.visibility = View.GONE
            splitHandle.visibility = View.GONE
            lawHost.visibility = View.VISIBLE
            wLp.width = 0; wLp.weight = 1f
        } else {
            content.visibility = View.VISIBLE
            splitHandle.visibility = View.GONE
            lawHost.visibility = View.GONE
            cLp.width = 0; cLp.weight = 1f
        }
        content.layoutParams = cLp
        lawHost.layoutParams = wLp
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
