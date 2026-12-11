package com.lovemyshelf.lawplayer

import android.app.AlertDialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ReplacementSpan
import android.text.style.StyleSpan
import android.text.TextWatcher
import android.util.TypedValue
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.text.TextUtils
import android.view.inputmethod.EditorInfo
import android.widget.PopupMenu
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * '+ 내 버튼 만들기' 공용 네이티브 편집 다이얼로그 (판례 우측 패널 및 설정창 공용).
 */
object MyBtnEditorDialog {
    fun show(ctx: Context, nav: LawNav, existing: LawSet.MyBtn?, onSaved: () -> Unit) {
        LawFonts.init(ctx)
        val btnId = existing?.id ?: ("b" + (System.currentTimeMillis() and 0xffffff).toString(36)).take(12)
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(LawUi.dp(ctx, 16f), LawUi.dp(ctx, 12f), LawUi.dp(ctx, 16f), LawUi.dp(ctx, 8f))
            setBackgroundColor(LawUi.PANEL)
        }
        val nameEd = LawUi.inputBox(ctx, "예: 요건별 판례 비교").apply { setText(existing?.name ?: "") }
        val guideEd = LawUi.inputBox(ctx, "AI에게 지시할 분석 방법을 자유롭게 적어 주세요.", singleLine = false).apply {
            minLines = 4; maxLines = 10; gravity = Gravity.TOP or Gravity.START
            setText(existing?.guide ?: "")
        }
        val webCb = CheckBox(ctx).apply {
            LawFonts.apply(this, 400)
            text = "웹 검색 함께 사용"
            setTextColor(LawUi.TEXT)
            isChecked = existing?.web ?: false
        }

        val refListBox = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        fun refreshRefs() {
            refListBox.removeAllViews()
            val files = LawApi.myRefList(btnId)
            if (files.length() == 0) {
                refListBox.addView(TextView(ctx).apply {
                    LawFonts.apply(this, 400)
                    text = "첨부된 참고 파일 없음 (.txt, .md, .pdf, .docx, .hwpx)"
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(11.5f))
                    setTextColor(LawUi.SUBTLE)
                })
                return
            }
            for (i in 0 until files.length()) {
                val f = files.optJSONObject(i) ?: continue
                val fid = f.optString("id")
                val row = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, LawUi.dp(ctx, 3f), 0, LawUi.dp(ctx, 3f))
                }
                row.addView(TextView(ctx).apply {
                    LawFonts.apply(this, 400)
                    text = "${f.optString("name")} (${f.optInt("chars")}자)"
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(12f))
                    setTextColor(LawUi.TEXT)
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                row.addView(LawUi.smallBtn(ctx, "삭제") { LawApi.myRefDel(btnId, fid); refreshRefs() })
                refListBox.addView(row)
            }
        }
        refreshRefs()

        fun addLbl(t: String) {
            root.addView(TextView(ctx).apply {
                LawFonts.apply(this, 600)
                text = t
                setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(12.5f))
                setTextColor(LawUi.TEXT)
                setPadding(0, LawUi.dp(ctx, 8f), 0, LawUi.dp(ctx, 4f))
            })
        }

        addLbl("버튼 이름")
        root.addView(nameEd)
        addLbl("AI 분석 지침")
        root.addView(guideEd)
        root.addView(webCb, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = LawUi.dp(ctx, 6f)
        })
        addLbl("참고 파일 첨부 (BM25·MMR 자동 발췌)")
        root.addView(LawUi.pillBtn(ctx, "+ 참고 파일 추가") {
            nav.pickMyRefFile(btnId) { refreshRefs() }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = LawUi.dp(ctx, 6f)
        })
        root.addView(refListBox)

        val sv = ScrollView(ctx).apply { addView(root) }
        val builder = AlertDialog.Builder(ctx, android.R.style.Theme_DeviceDefault_Light_Dialog_Alert)
            .setTitle(if (existing == null) "내 버튼 만들기" else "내 버튼 편집")
            .setView(sv)
            .setPositiveButton("저장") { _, _ ->
                val nm = nameEd.text.toString().trim().ifEmpty { "내 버튼" }
                val gd = guideEd.text.toString().trim()
                LawSet.putMyBtn(LawSet.MyBtn(btnId, nm, gd, webCb.isChecked))
                onSaved()
            }
            .setNegativeButton("취소", null)
        if (existing != null) {
            builder.setNeutralButton("삭제") { _, _ ->
                LawSet.removeMyBtn(existing.id)
                onSaved()
            }
        }
        builder.show()
    }
}

/**
 * 네이티브 판례 보기 화면.
 * - 상단 별도 바·하단 고정 형광펜 바 없이 본문 공간을 최대화하고, 하단 1줄(40dp)로 보기 모드·표시 토글·오른쪽 판을 제어합니다.
 * - 중앙 분할 막대는 0–100% 전체 범위 조절 및 더블탭 기본 폭 복원을 지원합니다.
 * - 오른쪽 5탭(개인용: 참조된 판례·AI 정리·법조문·질문·종이 묶음 / 배포용 4탭)을 제공합니다.
 * - 탭 전환 시 onDetachedFromWindow에서 생존 상태를 끄지 않고 실제 탭 닫기(destroy)에서만 정리합니다.
 */
class LawCaseView(ctx: Context, private val nav: LawNav) : FrameLayout(ctx), LawDestroyable, LawSideInfo, LoneHost, LawCaseMore, LawCaseKeys {

    companion object {
        @Volatile private var activeRef: java.lang.ref.WeakReference<LawCaseView>? = null
        /** 사건번호 → 법제처 판례 자료에 있음(참)/없음(거짓). 앱이 켜져 있는 동안 모든 판례 화면이 함께 써요. */
        private val NUMCHK = ConcurrentHashMap<String, Boolean>()
        private const val ASK_PX = "ask"
        /** 판례 질문 칸에 붙여 둔 파일을 두는 자리 */
        private const val ASK_FILES_STORE = "ask-case"
        private const val ASK_OWN = "__own"
        private val ASK_MOWN = java.util.Collections.synchronizedSet(HashSet<String>())
        private val CFG_OTHER = java.util.Collections.synchronizedSet(HashSet<String>())
        /** 조문 연혁: "법 이름|조 6자리|시험일" → 법제처 답 */
        private val LAWCHG = ConcurrentHashMap<String, JSONObject>()
        private val ASK_EFF_KO = mapOf("none" to "생각 안 함", "minimal" to "아주 낮음", "low" to "낮음", "medium" to "보통", "high" to "높음",
            "xhigh" to "엑스트라 하이", "max" to "최대", "ultra" to "울트라")
        private val ASK_CODEX_EFF = listOf("low", "medium", "high", "xhigh", "max")
        /** 지금 보이는 판례 화면. AI 창이 상태 글(aiWindowStatus)과 [이 판례 다시 묻기](redoAllJobs)에 써요. */
        fun active(): LawCaseView? = activeRef?.get()?.takeIf { it.isShown }

        private val CIRC = "①②③④⑤⑥⑦⑧⑨⑩⑪⑫⑬⑭⑮⑯⑰⑱⑲⑳"
        private val EXC_COLOR = Color.parseColor("#9B59D0")
        private const val PREF_PANE_OPEN = "cmpOpen"
        private const val PREF_POS = "pos"
        /** 오른쪽 판 탭: 참조된 판례 · AI 정리 · 법조문 · 질문 · 종이 묶음 */
        internal val ALL_PANES = listOf("src" to "참조된 판례", "note" to "AI 정리", "law" to "법조문", "ask" to "질문", "paper" to "종이 묶음")
        private fun uiPrefs(ctx: Context) = ctx.getSharedPreferences("ui", Context.MODE_PRIVATE)
        /** 저장된 탭 값: 예전 값 "statute"는 법조문 탭("law")으로 읽어요. */
        internal fun normPane(v: String?): String = if (v == "statute") "law" else (v ?: "")
    }

    /**
     * 가운데 막대: 7dp(좁은 화면 16dp) 회색 막대에 손잡이 줄 두 개. 끄는 동안 바탕이 진해져요.
     */
    private inner class SplitBar(c: Context) : View(c) {
        var narrow = false
            set(v) { if (field != v) { field = v; requestLayout(); invalidate() } }
        var dragging = false
            set(v) { if (field != v) { field = v; invalidate() } }
        private val pt = Paint(Paint.ANTI_ALIAS_FLAG)
        init {
            if (android.os.Build.VERSION.SDK_INT >= 26) tooltipText = "끌어서 왼쪽·오른쪽 폭 조절 (두 번 누르면 처음 폭)"
            contentDescription = "끌어서 왼쪽·오른쪽 폭 조절 (두 번 누르면 처음 폭)"
        }
        fun widthPx(): Int = LawUi.dp(context, if (narrow) 16f else 7f)
        override fun onDraw(canvas: Canvas) {
            val d = resources.displayMetrics.density
            canvas.drawColor(if (dragging) LawUi.RAISED else LawUi.PANEL)
            pt.color = LawUi.LINE
            canvas.drawRect(0f, 0f, d, height.toFloat(), pt)
            pt.color = LawUi.STRONG_LINE
            val lineW = if (narrow) 2f * d else 1f * d
            val left = (if (narrow) 5f else 2f) * d
            val gap = (if (narrow) 2f else 1f) * d
            val h = (if (narrow) 48f else 34f) * d
            val top = height / 2f - h / 2f
            canvas.drawRect(left, top, left + lineW, top + h, pt)
            canvas.drawRect(left + lineW + gap, top, left + lineW + gap + lineW, top + h, pt)
        }
    }

    private val main = Handler(Looper.getMainLooper())
    private val alive = AtomicBoolean(true)

    // LawTabHost 연동 콜백
    var onCaseLoadedHook: ((String) -> Unit)? = null
    /** 판례를 열기 시작할 때(위 칸 글을 그 번호로 바꿔요) */
    var onCaseLoadStartHook: ((String) -> Unit)? = null
    var onUndoRedoHook: ((Boolean, Boolean) -> Unit)? = null
    var onToolChangedHook: (() -> Unit)? = null

    // 현재 로드된 판례 상태
    private var currentNo = ""
    private var currentPid = ""
    private var prepared: LawPrompts.PreparedCase? = null
    private var filterMode = LawSet.view.let { if (it in listOf("all", "reason", "law")) it else "all" }
    private var panelOpen = uiPrefs(ctx).getBoolean(PREF_PANE_OPEN, false)

    // 종이 묶음 탭 이름 뒤 후보 수: 이 판례의 종이 묶음 상태(paperOne)를 받은 뒤에만 붙어요.

    // AI 단계별 상태
    private val exShow = HashSet<String>()      // 기출 [답 보기] 펼침(칸|후보), 판례를 열 때마다 다시 숨김
    private val xOpen = HashSet<String>()       // 사례형·기록형 답안 펼침, 판례를 열 때마다 다시 접힘
    private var ansOpt = false                  // 사례형 [배점·AI ▾] 열림
    private var lone: LawLone? = null           // 이 판례의 '이 법리만 정리'
    @Volatile private var othersN = 0           // 같은 사건번호의 다른 판결 수
    private var pendingLone: Array<String>? = null   // 판례를 받은 뒤 할 '이 법리만 정리'(글, 문장, 어디서, 그림)
    private var artPane: View? = null           // 법조문 탭 몸통
    private var paperPane: View? = null         // 종이 묶음 탭 몸통
    private val paperListener: () -> Unit = { if (prepared != null) renderPaneTabs(currentPane()) }

    // 참조판례 탭 상태
    private var selectedSrcSentId = ""


    /** 오른쪽 판 '질문': 이 판례를 자료로 함께 보내는 AI 채팅(AI 채팅 탭과 같은 채팅) */
    private val askChat: ChatPane by lazy {
        ChatPane(context, nav, "case", true).apply {
            material = { askMaterial(run) }
            setPadding(LawUi.dp(context, 10f), LawUi.dp(context, 6f), LawUi.dp(context, 10f), LawUi.dp(context, 10f))
            visibility = View.GONE
        }
    }
    private var askChatNo = ""
    private var askChatBound = false

    // 질문(ask) 대화 및 하단 고정 입력 상태 (갱신 시 보존)
    private var askConv: JSONObject? = null
    private val pendingAskImgs = ArrayList<String>()
    /** 붙여 둔(아직 안 보낸) 파일: PDF·글 파일·열린 PDF의 쪽 */
    private val pendingAskFiles = ArrayList<AiFiles.Att>()
    private var askRangePw: android.widget.PopupWindow? = null
    private val askLimitBox = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
    private var askDraftText = ""
    private var askSending = false
    private var pendingAskText: String? = null
    private var pendingAskNo: String = ""
    internal var onSubmitAskForTest: ((String, String) -> Unit)? = null

    // 뷰 구성

    private val caseRoot = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(LawUi.PAPER)
    }
    private val caseBannerBox = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        visibility = View.GONE
    }
    /** 판결문 자리의 안내(받는 중·찾지 못함·인터넷에서 찾는 중). 보이는 동안 판결문은 숨겨요. */
    private val msgBox = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        visibility = View.GONE
        setPadding(LawUi.dp(ctx, 20f), 0, LawUi.dp(ctx, 20f), LawUi.dp(ctx, 20f))
        tag = "msgBox"
    }
    /** 법제처에 없어 인터넷에서 구하는 판결문 하나: state = loading | ok | none | fail | error */
    private class WebCur(val no: String) {
        @Volatile var state = "loading"
        @Volatile var err = ""
        @Volatile var why = ""
    }
    @Volatile private var webCur: WebCur? = null
    @Volatile private var openToken = 0
    private val splitRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
    private val leftPane = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(LawUi.DOC_PAPER)
    }
    private val docView = LawDocView(ctx)
    private val splitHandle = SplitBar(ctx)
    private val rightPane = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(LawUi.PAPER)
    }
    private val rightSubTabWrap = FrameLayout(ctx).apply {
        setBackgroundColor(LawUi.PANEL)
    }
    private val rightSubTabRow = LawFlowLayout(ctx, hGapDp = 4f, vGapDp = 4f).apply {
        setPadding(LawUi.dp(ctx, 8f), LawUi.dp(ctx, 6f), LawUi.dp(ctx, 8f), LawUi.dp(ctx, 6f))
    }
    private val rightBodyScroll = ScrollView(ctx).apply {
        isFillViewport = true
        setBackgroundColor(LawUi.PAPER)
    }
    private val rightBody = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(LawUi.dp(ctx, 10f), LawUi.dp(ctx, 10f), LawUi.dp(ctx, 10f), LawUi.dp(ctx, 20f))
    }

    // 질문 탭 하단 고정 입력 바 (rightBodyScroll 바깥에 배치)
    private val askPinnedWrap = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(LawUi.PANEL)
        visibility = View.GONE
    }
    private val askPendingRow = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(LawUi.dp(ctx, 10f), LawUi.dp(ctx, 6f), LawUi.dp(ctx, 10f), 0)
        visibility = View.GONE
    }
    // 질문 칸: 클립보드에 이미지가 있으면 붙여넣기(메뉴·Ctrl+V)로 그림을 붙여요(askPasteHere). 모양은 LawUi.inputBox와 같아요.
    private val askInputEd: EditText = object : EditText(ctx) {
        override fun onTextContextMenuItem(id: Int): Boolean {
            if ((id == android.R.id.paste || id == android.R.id.pasteAsPlainText) && askPasteHere()) return true
            return super.onTextContextMenuItem(id)
        }
    }.apply {
        LawFonts.apply(this, 400)
        // 터치 화면이면 Enter는 줄 바꿈이고 [묻기]로 물어요. 마우스 화면이면 Enter로 물어요.
        hint = if (askCoarse()) "질문을 쓰고 [묻기]. 그림·PDF·글 파일은 [파일]로 붙여요" else "질문을 쓰고 Enter (줄 바꿈은 Shift+Enter). 그림·파일은 붙여넣기, 끌어놓기, [파일]"
        setHintTextColor(LawUi.SUBTLE)
        setTextColor(LawUi.TEXT)
        isSingleLine = false
        minLines = 2; gravity = Gravity.TOP or Gravity.START
        setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(14f))
        background = LawUi.roundBg(ctx, Color.WHITE, LawUi.LINE, 8f)
        setPadding(LawUi.dp(ctx, 8f), LawUi.dp(ctx, 6f), LawUi.dp(ctx, 8f), LawUi.dp(ctx, 6f))
    }
    private val askCtrlRow = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.BOTTOM
        setPadding(LawUi.dp(ctx, 10f), LawUi.dp(ctx, 6f), LawUi.dp(ctx, 10f), LawUi.dp(ctx, 10f))
    }
    private val askPrefs get() = context.getSharedPreferences("law_case_ask", Context.MODE_PRIVATE)
    private var askErr = ""
    private var askPend: Triple<String, String, List<String>>? = null   // 보내는 중인 질문: 글, 사건번호, 붙인 그림
    private var askPendFiles: List<AiFiles.Att> = emptyList()
    private var askOpt = false
    private var askLoaded = false
    private val askDraftSave = Runnable { askPrefs.edit().also { it.putString("draft", askDraftText) }.apply() }
    private val askImgsFile get() = java.io.File(context.filesDir, "ask-imgs.json")

    private var askModels: JSONObject? = null
    private var askAutoProv = ""
    private var askModelsGoing = false
    private var askModelsTry = 0L
    private val askOptBox = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }

    private val askPicBtn: TextView = onBtnPlain("파일", "파일 붙이기: 그림, PDF, 글·문서 파일. 붙인 파일은 고른 AI로 보내져요.") {
        val more = nav as? LawNavMore
        if (more != null) more.pickFiles(askPicBtnRef()) { list, fs -> askAddImgs(list); askAddFiles(fs) }
        else nav.pickImage(false) { list -> askAddImgs(list) }
    }
    private val askCfgBtn: TextView = onBtnPlain("▾", "질문에 쓸 AI·모델·추론 수준과 인터넷 검색을 고르는 곳이에요.") {
        askOpt = !askOpt
        if (askOpt) akNeedModels()
        refreshAskComposerControls()
    }.apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }
    private val askGoBtn: TextView = onBtnPlain("묻기", "") { submitAsk() }


    // 아래 줄: 보기 묶음·표시 묶음(좁으면 묶음째 아랫줄로) + 늘 오른쪽 끝 [오른쪽 판]
    private var bottomBarTier = 0 // 0: 키 글자 보임(폭 1100dp 넘음), 1: 키 글자 숨김
    private val bottomBarWrap = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setBackgroundColor(LawUi.PANEL)
    }
    private val bottomBarRow = LawFlowLayout(ctx, hGapDp = 14f, vGapDp = 2f).apply {
        setPadding(LawUi.dp(ctx, 5f), LawUi.dp(ctx, 3f), LawUi.dp(ctx, 5f), LawUi.dp(ctx, 3f))
    }
    private val bottomBarRightPin = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(LawUi.dp(ctx, 14f), LawUi.dp(ctx, 3f), LawUi.dp(ctx, 5f), LawUi.dp(ctx, 3f))
    }

    private var lastShowSrc = LawSet.showSrc
    private val setListener: () -> Unit = {
        // 판례 참조 표시를 끄면 출처 거르기와 고른 문장은 처음으로
        if (lastShowSrc && !LawSet.showSrc) { docView.setSrcFilter("all"); docView.setSelectedSentence(null) }
        lastShowSrc = LawSet.showSrc
        onAiSettingChanged()
        // 필요한 버튼·내 버튼·단계를 바꾸면 지금 판을 이어서, 시작할 때가 된 일을 시작해요
        if (prepared != null) kick(run)
        docView.onStyleSettingsChanged()
        rebuildBottomBar()
        applySplitWeights()
        if (prepared != null) renderRightPane()
    }

    init {
        LawFonts.init(ctx)

        leftPane.addView(msgBox, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        leftPane.addView(docView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        rightSubTabWrap.addView(rightSubTabRow, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        rightPane.addView(rightSubTabWrap, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        rightPane.addView(LawUi.divider(ctx))
        rightBodyScroll.addView(rightBody)
        rightPane.addView(rightBodyScroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        buildPinnedAskComposer()
        rightPane.addView(askPinnedWrap, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        rightPane.addView(askChat, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        splitRow.addView(leftPane, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 62f))
        splitRow.addView(splitHandle, LinearLayout.LayoutParams(LawUi.dp(ctx, 7f), ViewGroup.LayoutParams.MATCH_PARENT))
        splitRow.addView(rightPane, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 38f))

        bottomBarWrap.addView(bottomBarRow, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        bottomBarWrap.addView(bottomBarRightPin, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        caseRoot.addView(caseBannerBox, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        caseRoot.addView(splitRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        caseRoot.addView(LawUi.divider(ctx))
        caseRoot.addView(bottomBarWrap, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        addView(caseRoot, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        wireDocCallbacks()
        wireSplitHandle()
        LawSet.addListener(setListener)
        LawPaper.addListener(paperListener)
    }

    // ───────────────────────── 판례마다 읽던 자리 ─────────────────────────
    // 판례를 떠나거나 다른 판례를 열거나 화면이 숨을 때 왼쪽 판결문·오른쪽 판 스크롤을 판례마다 적어 두고,
    // 그 판례를 다시 열면 돌려놓아요(기억이 없으면 맨 위). AI 표시가 와서 글 길이가 바뀌면 한 번 더 맞춰요.
    private var posAgainCmp: Pair<String, Int>? = null

    private fun posAll(): JSONObject = try { JSONObject(uiPrefs(context).getString(PREF_POS, "{}") ?: "{}") } catch (_: Throwable) { JSONObject() }

    internal fun keepPos() {
        val no = currentNo
        if (prepared == null || no.isEmpty()) return
        val o = posAll()
        o.put(no, JSONObject().put("main", docView.readPos().roundToInt()).put("cmp", rightBodyScroll.scrollY).put("t", System.currentTimeMillis()))
        uiPrefs(context).edit().also { it.putString(PREF_POS, o.toString()) }.apply()
    }

    private fun applyPos(no: String) {
        val p = posAll().optJSONObject(no)
        val m = p?.optInt("main", 0) ?: 0
        val cmp = p?.optInt("cmp", 0) ?: 0
        docView.setReadPos(if (m > 0) m.toFloat() else 0f)
        posAgainCmp = if (cmp > 0) no to cmp else null
        if (cmp > 0) rightBodyScroll.post { rightBodyScroll.scrollTo(0, cmp) }
    }

    private fun posAgain() {
        val p = posAgainCmp ?: return
        posAgainCmp = null
        if (p.first == currentNo) rightBodyScroll.post { rightBodyScroll.scrollTo(0, p.second) }
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility != View.VISIBLE) keepPos()
    }

    override fun onDetachedFromWindow() {
        keepPos()
        super.onDetachedFromWindow()
    }

    /** 실제 탭 닫기·액티비티 종료 시에만 호출(탭 전환 시 onDetachedFromWindow에서는 유지). */
    override fun destroy() {
        keepPos()
        alive.set(false)
        LawSet.removeListener(setListener)
        LawPaper.removeListener(paperListener)
        lone?.destroy()
        askChat.destroy()
    }

    internal fun isAliveForTest(): Boolean = alive.get()

    fun getCurrentCaseNo(): String = currentNo
    fun getDocView(): LawDocView = docView
    fun isPanelOpen(): Boolean = panelOpen

    fun togglePanelOpen() {
        setPaneOpen(!panelOpen)
    }

    /** 오른쪽 판 여닫기. 연 채로 두었는지는 다음에 켤 때도 그대로예요. */
    private fun setPaneOpen(open: Boolean) {
        panelOpen = open
        uiPrefs(context).edit().also { it.putBoolean(PREF_PANE_OPEN, open) }.apply()
        rebuildBottomBar()
        applySplitWeights()
    }

    fun selectRightPaneTab(tabId: String) {
        val norm = normPane(tabId).let { if (AppEdition.isPublic && it == "paper") "note" else it }
        setPane(norm, true)
    }

    /** 오른쪽 판에 보일 탭: 종이 묶음은 개인용이고 '필요한 기능'에서 켰을 때만. */
    private fun activePanes(): List<Pair<String, String>> =
        ALL_PANES.filter { (k, _) -> k != "paper" || (!AppEdition.isPublic && LawSet.needOn("paper")) }

    /** 지금 열 탭: 기억한 탭이 쓸 수 없으면 참조된 판례. */
    private fun currentPane(): String {
        val want = normPane(LawSet.pane).ifEmpty { "src" }
        return if (activePanes().any { it.first == want }) want else "src"
    }

    /** 탭을 바꾸고 기억해요. open이 null이 아니면 오른쪽 판도 열거나 닫아요. */
    private fun setPane(tab: String?, open: Boolean? = null) {
        if (!tab.isNullOrEmpty()) {
            LawSet.pane = tab
            LawSet.save(notify = false)
        }
        if (open != null && open != panelOpen) {
            panelOpen = open
            uiPrefs(context).edit().also { it.putBoolean(PREF_PANE_OPEN, open) }.apply()
            rebuildBottomBar()
        }
        applySplitWeights()
        renderRightPane()
    }

    /** 탭 단추를 눌렀을 때: 탭마다 시작하는 일과 스크롤 자리. */
    private fun onPaneTabTap(k: String) {
        setPane(k)
        val c = prepared
        if (k == "note" && c != null && LawSet.isAiEnabled() && aiRunning["mark"] != true && !markOk()) startJobs(false)
        if (k == "ask") {
            rightBodyScroll.post { rightBodyScroll.fullScroll(View.FOCUS_DOWN) }
            if (!askSending) reloadAskConversation()
        } else {
            rightBodyScroll.post { rightBodyScroll.scrollTo(0, 0) }
        }
    }

    /** 카드 펼침 상태 지정(UI 상태 제어 및 스냅샷 테스트 공용) */
    fun setCardOpen(key: String, open: Boolean) {
        cardOpenState[key] = open
        if (prepared != null && currentPane() == "note") renderRightPane()
    }

    /** 사건번호와 질문을 함께 입력했을 때 해당 판례를 열고 질문 탭으로 바로 전송 */
    fun loadCaseAndAsk(rawNo: String, question: String) {
        val no = Py.WS.replace(rawNo, "")
        val q = question.trim()
        if (no.isEmpty()) return
        // 이미 연 판례여도 다시 연 뒤에(못 열어도) 질문 탭에 물어요
        loadCaseByNo(no)
        if (q.isNotEmpty()) { pendingAskText = q; pendingAskNo = no }
    }

    internal fun pendingAskTextForTest(): String? = pendingAskText
    internal fun finishCaseLoadForTest(pid: String, data: JSONObject, no: String) {
        onCaseJsonLoaded(pid, data, no)
    }
    internal fun factsSysPromptId(): String = if (LawSet.varMode == "pre") "facts" else "factsR"

    /** 로컬 캐시 실데이터를 메인 스레드에서 즉시 바인딩(단위 테스트·시각 스냅샷용) */
    fun bindLoadedCaseForTest(
        pid: String,
        data: JSONObject,
        no: String,
        aiMap: Map<String, JSONObject>,
        hls: JSONArray? = null,
        filter: String = filterMode,
        statutes: Map<String, JSONObject> = emptyMap(),
        askConversation: JSONObject? = null
    ) {
        val c = LawPrompts.prepareCase(pid, data, no)
        currentPid = pid
        currentNo = c.no
        prepared = c
        filterMode = filter
        run = CaseRun(pid, c).also { r ->
            r.data.putAll(aiMap)
            for (k in aiMap.keys) r.state[k] = "ok"
        }
        // statutes는 쓰지 않아요(법조문 탭이 조문을 스스로 받아요).
        lone?.destroy()
        lone = LawLone(this, nav)
        if (askConversation != null) {
            askConv = askConversation
            askLoaded = true
        }
        caseRoot.visibility = View.VISIBLE
        hideCaseBanner()
        showMsg(false)
        docView.setCaseData(
            c = c,
            mark = aiResults["mark"]?.optJSONObject("result"),
            hls = hls ?: JSONArray(),
            filter = filterMode,
            refs = aiResults["refs"]?.optJSONObject("result"),
            facts = aiResults["facts"]?.optJSONObject("result"),
            edits = null
        )
        rebuildBottomBar()
        applySplitWeights()
        renderAiBar()
        renderRightPane()
    }

    /** 시험용: 판례를 연 것처럼 저장 답 찾기와 단계 실행을 시작해요. */
    internal fun startJobsForTest() = startJobs(run, false)
    internal fun startRoundForTest(old: Boolean) { run.oldCase = old; startRound(run, false, old) }
    internal fun redoAllForTest(): Boolean = redoAllJobs()
    internal fun hasAnswerForTest(k: String): Boolean = run.data.containsKey(k)
    internal fun pressMarkForTest() = pressMark()
    internal fun goStageForTest(k: String) = goStage(k)

    internal fun renderFactsCardForTest(body: LinearLayout, factsResult: JSONObject, reviewResult: JSONObject? = null) {
        if (reviewResult != null) { aiResults["review"] = JSONObject().put("status", "ok").put("result", reviewResult); run.state["review"] = "ok" }
        aiResults["facts"] = JSONObject().put("status", "ok").put("result", factsResult); run.state["facts"] = "ok"
        renderFactsCard(body, factsResult)
        applyMust()
    }

    private fun wireDocCallbacks() {
        docView.onLinkTap = { no, law, jo, label ->
            val dateHint = prepared?.date ?: ""
            nav.onLinkTap(no, law, jo, label, dateHint)
        }
        // 내가 칠한 것·고친 문장: 저장하고 최근 목록의 그 판례 고침 수를 하나 올려요. 못 하면 5초 알림
        docView.onHlChanged = { arr ->
            val no = currentNo
            if (no.isNotEmpty()) {
                val title = prepared?.title ?: ""
                bg("hl-save") {
                    try { LawApi.hlSave(no, arr); LawApi.bumpRecent(no, title, "edits") }
                    catch (e: Throwable) { main.post { nav.toast("내가 칠한 것을 저장하지 못했어요: ${errText(e)}", 5000L) } }
                }
            }
        }
        docView.onEditsChanged = { cut, role ->
            val no = currentNo
            val r = run
            if (no.isNotEmpty()) {
                val title = prepared?.title ?: ""
                r.edits = JSONObject().put("cut", cut).put("role", role)
                bg("edits-save") {
                    try { LawApi.editsSave(no, cut, role); LawApi.bumpRecent(no, title, "edits") }
                    catch (e: Throwable) { main.post { nav.toast("문장을 고친 것을 저장하지 못했어요: ${errText(e)}", 5000L) } }
                }
                paperSoon(r)
            }
        }
        docView.onUndoRedoChanged = { canU, canR -> onUndoRedoHook?.invoke(canU, canR) }
        docView.onToolChanged = { onToolChangedHook?.invoke() }
        docView.onViewChanged = { v -> filterMode = v; rebuildBottomBar() }
        docView.onSay = { msg, ms -> nav.toast(msg, ms.toLong()) }
        docView.onCopied = { msg -> nav.toast(msg) }
        docView.onOpenKeys = { nav.openSettings("keys") }
        docView.onAiTurnOn = { aiTurnOn() }
        docView.onAiPressMark = { pressMark() }
        docView.onOpenUrl = { url -> nav.openUrlExternal(url) }
        docView.isCaseLoading = { no -> refStore[no]?.status == "loading" }
        // 판결문의 조문을 누르면 오른쪽 판 법조문 탭의 그 조문으로
        docView.onOpenLaw = { name, jo6, _ -> openLaw("$name|$jo6") }
        docView.onOpenArtTab = { name, jo6, ymd -> nav.openArt(name, jo6, "", ymd, true); true }
        docView.onArtMenuFail = { law, jo6 -> openLaw("$law|$jo6") }
        docView.onAskPrefill = { t -> prefillAsk(t) }
        docView.onAskAi = { t, no -> (nav as? LawNavMore)?.askAiQuote(t, no) }
        docView.onRule = { t, cx -> openRuleTab(t, cx, "판례보기 판결문") }
        docView.onLone = { t, cx -> loneTab(t, cx, "판례보기 판결문") }
        docView.onShowPaper = { g -> showPaperBlock(g) }
        // 법리 문장을 고르면: 참조된 판례 표시가 켜져 있고 판이 닫혀 있으면 참조된 판례 탭을 열고, 종이 묶음 탭이면 이어지는 묶음을 맨 위로
        docView.onSrcSentenceTap = { sid ->
            selectedSrcSentId = sid
            if (LawSet.showSrc && refsOk() && !panelOpen) setPane("src", true)
            else if (panelOpen && currentPane() == "src") renderRightPane()
            else if (panelOpen && currentPane() == "paper" && sid.isNotEmpty()) paperPane?.let { LawPaper.mark(it, docView.factsGroupOf(sid)) }
        }
    }

    // 오른쪽 판 폭: 창 폭 720dp를 넘으면(PC) pw, 그 이하(태블릿)는 pwN. 처음 값 PC 30%, 태블릿 45%.
    private fun winWidthDp(): Float {
        val d = resources.displayMetrics.density
        return if (width > 0) width / d else resources.configuration.screenWidthDp.toFloat()
    }
    private fun pwWide(): Boolean = winWidthDp() > 720f
    /** 창 폭 720dp를 넘으면 pw(처음 30%), 그 이하면 pwN(처음 45%) */
    private fun pwDef(): Int = LawSet.pwDef(winWidthDp().toInt())
    private fun pwGet(): Int = LawSet.pwOf(winWidthDp().toInt())
    private fun pwPut(v: Int) = LawSet.setPwOf(winWidthDp().toInt(), v)

    private fun wireSplitHandle() {
        val gd = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDoubleTap(e: MotionEvent): Boolean {
                val d = pwDef()
                pwPut(d)
                LawSet.save(notify = false)
                applySplitWeights()
                nav.toast("오른쪽 판 폭을 처음(${d}%)으로 돌렸어요")
                splitDblTap = true
                return true
            }
        })
        splitHandle.setOnTouchListener { _, ev ->
            gd.onTouchEvent(ev)
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    splitHandle.dragging = true
                    splitHandle.parent?.requestDisallowInterceptTouchEvent(true)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val totalW = splitRow.width.toFloat()
                    if (totalW > 100f) {
                        val rightW = (totalW - ev.rawX + getLocationX(splitRow)).coerceIn(0f, totalW)
                        val pct = ((rightW / totalW) * 100f).roundToInt().coerceIn(0, 100)
                        if (pct != pwGet()) {
                            pwPut(pct)
                            applySplitWeights()
                        }
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    splitHandle.dragging = false
                    LawSet.save(notify = false)
                    // 두 번 누르기로 처음 폭을 알린 뒤에는 폭 알림으로 덮지 않아요.
                    if (splitDblTap) splitDblTap = false
                    else if (ev.actionMasked == MotionEvent.ACTION_UP) nav.toast("오른쪽 판 폭 ${pwGet()}%")
                    true
                }
                else -> true
            }
        }
    }

    private var splitDblTap = false

    private fun getLocationX(v: View): Int {
        val loc = IntArray(2)
        v.getLocationOnScreen(loc)
        return loc[0]
    }

    /**
     * 오른쪽 판 폭 적용. 0%면 오른쪽 판이 안 보이고 가운데 막대만 남아요.
     * 좁은 화면(720dp 이하)에서는 오른쪽 판이 적어도 180dp예요.
     */
    private fun applySplitWeights() {
        val lpL = leftPane.layoutParams as LinearLayout.LayoutParams
        val lpR = rightPane.layoutParams as LinearLayout.LayoutParams
        val lpS = splitHandle.layoutParams as? LinearLayout.LayoutParams
        if (!panelOpen) {
            splitHandle.visibility = View.GONE
            rightPane.visibility = View.GONE
            leftPane.visibility = View.VISIBLE
            lpL.width = 0; lpL.weight = 1f
            splitRow.requestLayout()
            return
        }
        val wide = pwWide()
        splitHandle.narrow = !wide
        if (lpS != null) lpS.width = splitHandle.widthPx()
        splitHandle.visibility = View.VISIBLE
        val pw = pwGet()
        when (pw) {
            0 -> {
                leftPane.visibility = View.VISIBLE
                rightPane.visibility = View.GONE
                lpL.width = 0; lpL.weight = 1f
            }
            100 -> {
                leftPane.visibility = View.GONE
                rightPane.visibility = View.VISIBLE
                lpR.width = 0; lpR.weight = 1f
            }
            else -> {
                leftPane.visibility = View.VISIBLE
                rightPane.visibility = View.VISIBLE
                val total = splitRow.width - splitHandle.widthPx()
                if (total > 0) {
                    var rw = (total * pw / 100f).roundToInt()
                    if (!wide) rw = max(rw, LawUi.dp(context, 180f))
                    rw = rw.coerceAtMost(total)
                    lpR.width = rw; lpR.weight = 0f
                    lpL.width = 0; lpL.weight = 1f
                } else {
                    lpL.width = 0; lpL.weight = (100 - pw).toFloat()
                    lpR.width = 0; lpR.weight = pw.toFloat()
                }
            }
        }
        splitRow.requestLayout()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val wMode = MeasureSpec.getMode(widthMeasureSpec)
        val wPx = MeasureSpec.getSize(widthMeasureSpec)
        if (wMode != MeasureSpec.UNSPECIFIED && wPx > 0) {
            val wDp = wPx / resources.displayMetrics.density
            val nextTier = if (wDp <= 1100f) 1 else 0
            if (nextTier != bottomBarTier) {
                bottomBarTier = nextTier
                if (prepared != null) rebuildBottomBar()
            }
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (prepared != null && w != oldw) post { if (alive.get()) applySplitWeights() }
    }

    // ───────────────────────── 판례 로딩 & 웹 검색 폴백 ─────────────────────────

    fun loadCaseByNo(rawNo: String) {
        val no = Py.WS.replace(rawNo, "")
        if (no.isEmpty()) return
        keepPos()   // 떠나기 전에 어디까지 읽었는지 적어 둬요
        onCaseLoadStartHook?.invoke(no)
        currentNo = no
        currentPid = ""
        prepared = null
        run = CaseRun("", null)
        pendingAskText = null
        pendingAskNo = ""
        exShow.clear()
        xOpen.clear()
        caseRoot.visibility = View.VISIBLE
        nav.updateTabTitle(no)
        webCur = null
        val my = ++openToken
        hideCaseBanner()
        message("받는 중이에요", "${josa(no, "을", "를")} 법제처에서 받고 있어요.")
        rebuildBottomBar()

        Thread({
            // 못 받았을 때(이 판례를 여는 중일 때만): 사건번호 모양이면 인터넷에서 찾고, 아니면 안내
            fun failed(err: String) = main.post {
                if (!alive.get() || my != openToken || prepared != null) return@post
                if (err.isEmpty() && WEB_NO_RE.matches(no)) { renderRightPane(); sideChanged(); webCase(no, my); return@post }
                if (err.isEmpty()) message("찾지 못했어요", "법제처 판례 자료에 ${josa(no, "이", "가")} 없어요. 사건번호를 다시 확인해 주세요. 하급심 판결은 공개되지 않은 것이 많아요.")
                else message("받지 못했어요", err)
                renderRightPane(); sideChanged()
                pendingLone = null
                flushAsk(no)
            }
            try {
                othersN = 0
                val cached = findLocalCachedCase(no)
                if (cached != null) {
                    onCaseJsonLoaded(cached.first, cached.second, no, my)
                    return@Thread
                }
                val hits = LawApi.search(no)
                if (hits.length() > 0) {
                    val best = pickBestHit(hits)
                    othersN = hits.length() - 1
                    val pid = best.optString("id")
                    val data = LawApi.precedent(pid)
                    onCaseJsonLoaded(pid, data, best.optString("no").ifEmpty { no }, my)
                    return@Thread
                }
                failed("")
            } catch (e: NoLawKey) {
                failed("")     // 법제처 키가 없으면 인터넷에서 찾아요
            } catch (e: Throwable) {
                failed(Py.msg(e))
            }
        }, "case-load").start()
    }

    /** 판결문 자리에 제목과 안내 글(판결문은 숨겨요) */
    private fun message(title: String, body: String) {
        val ctx = context
        msgBox.removeAllViews()
        msgBox.gravity = Gravity.CENTER_HORIZONTAL
        msgBox.addView(View(ctx), LinearLayout.LayoutParams(1, (resources.displayMetrics.heightPixels * 0.18f).toInt()))
        msgBox.addView(TextView(ctx).apply {
            LawFonts.apply(this, 600)
            text = title
            setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(17f))
            setTextColor(LawUi.TEXT)
            gravity = Gravity.CENTER
            tag = "msgTitle"
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = LawUi.dp(ctx, 8f) })
        msgBox.addView(TextView(ctx).apply {
            LawFonts.apply(this, 400)
            text = body
            setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(15f))
            setTextColor(LawUi.SUBTLE)
            setLineSpacing(0f, 1.5f)
            gravity = Gravity.CENTER
            tag = "msgBody"
        })
        showMsg(true)
    }

    private fun showMsg(on: Boolean) {
        msgBox.visibility = if (on) View.VISIBLE else View.GONE
        docView.visibility = if (on) View.GONE else View.VISIBLE
    }

    /** 인터넷에서 판결문을 찾는 중·못 찾음 화면 */
    private fun webDraw(w: WebCur) {
        if (w.state == "none") {
            message("찾지 못했어요", "법제처 판례 자료에 ${josa(w.no, "이", "가")} 없어요. 사건번호를 다시 확인해 주세요. 하급심 판결은 공개되지 않은 것이 많아요. 위의 [AI]를 켜면 인터넷에서 판결문을 찾아요.")
            return
        }
        val ctx = context
        msgBox.removeAllViews()
        msgBox.gravity = Gravity.START
        msgBox.addView(View(ctx), LinearLayout.LayoutParams(1, LawUi.dp(ctx, 20f)))
        msgBox.addView(TextView(ctx).apply {
            LawFonts.apply(this, 600)
            text = "법제처에 없는 판결"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(14f))
            setTextColor(Color.parseColor("#8A4B08"))
            background = LawUi.roundBg(ctx, Color.parseColor("#FFF4E5"), Color.parseColor("#F0C27B"), 8f)
            setPadding(LawUi.dp(ctx, 12f), LawUi.dp(ctx, 8f), LawUi.dp(ctx, 12f), LawUi.dp(ctx, 8f))
            tag = "webbar"
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        msgBox.addView(TextView(ctx).apply {
            LawFonts.apply(this, 600)
            text = w.no
            setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(15f))
            setTextColor(LawUi.TEXT)
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = LawUi.dp(ctx, 10f); bottomMargin = LawUi.dp(ctx, 4f)
        })
        val t = when (w.state) {
            "loading" -> "법제처 판례 자료에 ${josa(w.no, "이", "가")} 없어서 AI가 인터넷에서 판결문을 찾는 중이에요. 판결문 원문을 찾으면 그대로 받아 오고, 못 찾으면 검색한 자료로 채워요. 받은 뒤에는 다른 판례처럼 판결 읽기와 AI 정리를 해요. 다른 판례를 열어도 뒤에서 계속 찾고, 다 찾으면 저장해 둬요."
            "error" -> "인터넷에서 판결문을 구하지 못했어요: ${w.err}"
            else -> "${w.why.trim().ifEmpty { "인터넷에서도 이 사건번호의 판결을 찾지 못했어요." }} 사건번호를 다시 확인해 주세요. 하급심 판결은 공개되지 않은 것이 많아요."
        }
        msgBox.addView(TextView(ctx).apply {
            LawFonts.apply(this, 400)
            text = t
            setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(15f))
            setTextColor(LawUi.SUBTLE)
            setLineSpacing(0f, 1.3f)
            tag = "webMsg"
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = LawUi.dp(ctx, 10f) })
        if (w.state != "loading") msgBox.addView(onBtn("다시 찾기") { webCase(w.no, openToken, true) }.apply { tag = "webAgain" },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        showMsg(true)
    }

    /** 법제처에 없는 판결문을 AI가 인터넷에서 구해 평소처럼 열어요. 다시 찾기(force)는 저장해 둔 결과를 쓰지 않아요. */
    private fun webCase(no: String, my: Int, force: Boolean = false) {
        val w = WebCur(no)
        webCur = w
        webDraw(w)
        if (pendingAskText != null && pendingAskNo == no) nav.toast("인터넷에서 이 판결문을 구한 뒤에 질문 탭에 물어요.", 5000L)
        // 이 판례를 보고 있을 때만 화면을 바꿔요(다른 판례로 옮겨도 서버는 끝까지 찾아 저장해요)
        fun done() {
            if (!alive.get() || my != openToken || webCur !== w || prepared != null) return
            webDraw(w)
            loadUsage()
            loneFailed()
            flushAsk(no)
        }
        fun got(d: JSONObject) {
            LawUi.notifySwitchNote(nav, d)
            when (d.optString("status")) {
                "ok" -> {
                    val pid = d.optString("id")
                    val gotNo = d.optString("no").ifEmpty { no }
                    bg("webcase-open") {
                        try {
                            val data = LawApi.precedent(pid)
                            w.state = "ok"
                            if (my == openToken && webCur === w) onCaseJsonLoaded(pid, data, gotNo, my)
                        } catch (e: Throwable) {
                            w.state = "error"; w.err = Py.msg(e)
                            main.post { done() }
                        }
                    }
                    return
                }
                "fail" -> { w.state = "fail"; w.why = d.optString("why") }
                "error" -> { w.state = "error"; w.err = d.optString("error").ifEmpty { d.optString("msg") } }
                else -> w.state = "none"     // AI가 꺼져 있고 전에 구해 둔 판결문도 없어요
            }
            done()
        }
        val req = JSONObject()
            .put("no", no).put("run", aiOn()).put("force", force)
            .put("provider", LawSet.effectiveProvider())
            .put("models", LawSet.aiModelsJson())
            .put("par", LawSet.par)
            .put("system", LawPrompts.sysP("webfind"))
            .put("prompt", "찾을 사건번호: $no\n오늘: ${LawPrompts.todayStr()}")
            .put("write", LawPrompts.sysP("webwrite"))
        bg("webcase") {
            try {
                val res = LawApi.webCase(req)
                if (res.optString("state") == "running" && res.has("job")) {
                    LawApi.pollJob(res.optString("job"), { alive.get() }, { got(it) }) { err -> w.state = "error"; w.err = err; done() }
                } else main.post { if (alive.get()) got(res) }
            } catch (e: Throwable) {
                main.post { w.state = "error"; w.err = Py.msg(e); done() }
            }
        }
    }

    /** 판례를 끝내 열지 못했어도 기다리던 질문은 질문 탭에 물어요 */
    private fun flushAsk(no: String) {
        val q = pendingAskText ?: return
        if (pendingAskNo.isNotEmpty() && pendingAskNo != no) return
        pendingAskText = null
        pendingAskNo = ""
        askFromBox(q)
    }

    internal fun messageForTest(): List<String> = if (msgBox.visibility == View.VISIBLE) texts(msgBox) else emptyList()
    private fun texts(v: View): List<String> = when (v) {
        is TextView -> listOf(v.text.toString())
        is ViewGroup -> (0 until v.childCount).flatMap { texts(v.getChildAt(it)) }
        else -> emptyList()
    }

    private fun findLocalCachedCase(noKey: String): Pair<String, JSONObject>? {
        val files = Panrye.cache.listFiles() ?: return null
        for (f in files) {
            val fn = f.name
            if (!fn.endsWith(".json")) continue
            val prefix = when {
                fn.startsWith("prec-") -> "prec:"
                fn.startsWith("detc-") -> "detc:"
                fn.startsWith("net-") -> "net:"
                else -> continue
            }
            val d = Py.readJson(f) ?: continue
            val cno = Py.WS.replace(Py.str(d, "사건번호"), "")
            if (cno == noKey || (cno.isNotEmpty() && Py.CASE_NUM.findAll(cno).any { it.value == noKey })) {
                val idPart = fn.removeSuffix(".json").substringAfter('-')
                return Pair(prefix + idPart, d)
            }
        }
        return null
    }

    private fun pickBestHit(hits: JSONArray): JSONObject {
        for (i in 0 until hits.length()) {
            val h = hits.optJSONObject(i) ?: continue
            if (h.optString("court") in setOf("대법원", "헌법재판소")) return h
        }
        return hits.getJSONObject(0)
    }

    private fun showCaseBanner(msg: String, isError: Boolean) {
        caseBannerBox.removeAllViews()
        caseBannerBox.visibility = View.VISIBLE
        val pad = LawUi.dp(context, 8f)
        caseBannerBox.setPadding(pad, pad, pad, 0)
        caseBannerBox.addView(LawUi.banner(context, msg, isError))
    }

    private fun hideCaseBanner() {
        caseBannerBox.removeAllViews()
        caseBannerBox.visibility = View.GONE
    }

    /** 받은 판결문을 그려요(법제처에서 받은 것과 인터넷에서 구한 것이 같은 길. 인터넷 판결문 맨 위 한 줄은 판결문이 그려요). my: 이 판례를 열기 시작한 차례 */
    private fun onCaseJsonLoaded(pid: String, data: JSONObject, no: String, my: Int = openToken) {
        val c = LawPrompts.prepareCase(pid, data, no)
        val hls = LawApi.hlLoad(c.no).optJSONArray("list") ?: JSONArray()
        val edits = LawApi.editsLoad(c.no)
        LawApi.bumpRecent(c.no, c.title, "views", date = c.ymd.ifEmpty { c.date })

        main.post {
            if (!alive.get() || my != openToken) return@post
            currentPid = pid
            currentNo = c.no
            prepared = c
            // 판례를 열 때마다 새 실행 상태. 저장해 둔 답은 startJobs가 찾아 칸마다 보여요.
            run = CaseRun(pid, c).also { it.edits = edits }
            selectedSrcSentId = ""
            cardOpenState.remove("kw")   // 판례 키워드 줄은 판례를 열 때마다 접힌 채로 시작해요
            lone?.destroy()
            lone = LawLone(this, nav)
            hideCaseBanner()
            showMsg(false)
            webCur = null
            nav.updateTabTitle(c.no)
            onCaseLoadedHook?.invoke(c.no)
            docView.setCaseData(
                c = c,
                mark = null,
                hls = hls,
                filter = filterMode,
                refs = null,
                facts = null,
                edits = edits
            )
            docView.setSrcFilter("all")
            rebuildBottomBar()
            applySplitWeights()
            renderAiBar()
            renderRightPane()
            applyPos(c.no)

            val queuedAsk = pendingAskText
            val queuedNo = pendingAskNo
            if (!queuedAsk.isNullOrBlank() && (queuedNo.isEmpty() || queuedNo == Py.WS.replace(c.no, "") || queuedNo == Py.WS.replace(no, ""))) {
                pendingAskText = null
                pendingAskNo = ""
                askFromBox(queuedAsk)
            }

            startJobs(run, false)
            docView.setOthersCount(othersN)
            if (!AppEdition.isPublic) LawPaper.oneLoad(pid, c.no)
            pendingLone?.let { p -> startLone(p[0], p[1], p[2], p[3]) }
        }
    }

    // ───────────────────────── 하단 1줄 (40dp, #F4F5F7) ─────────────────────────

    private fun rebuildBottomBar() {
        bottomBarRow.removeAllViews()
        bottomBarRightPin.removeAllViews()
        val ctx = context
        val showKey = bottomBarTier == 0

        /** 아래 줄 단추: 켜지면 흰 바탕에 회색 테두리, 꺼지면 바탕·테두리 없음. 키 글자는 작은 회색(좁으면 숨김) */
        fun barBtn(lbl: String, key: String, on: Boolean, tip: String, tagS: String, onClick: () -> Unit): TextView = TextView(ctx).apply {
            LawFonts.apply(this, 400)
            val sb = SpannableStringBuilder(lbl)
            if (key.isNotEmpty() && showKey) {
                val s0 = sb.length
                sb.append(" ").append(key)
                sb.setSpan(android.text.style.AbsoluteSizeSpan(LawUi.sp(11f).roundToInt(), true), s0, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                sb.setSpan(android.text.style.ForegroundColorSpan(LawUi.SUBTLE), s0, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            text = sb
            setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(13f))
            setTextColor(LawUi.TEXT)
            maxLines = 1
            gravity = Gravity.CENTER
            setPadding(LawUi.dp(ctx, 9f), LawUi.dp(ctx, 4f), LawUi.dp(ctx, 9f), LawUi.dp(ctx, 4f))
            // 꺼진 단추는 마우스를 올리면 옅은 회색 바탕·테두리, 누르는 동안은 진한 회색 바탕
            background = if (on) LawUi.roundBg(ctx, Color.WHITE, LawUi.STRONG_LINE, 6f) else android.graphics.drawable.StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_pressed), LawUi.roundBg(ctx, LawUi.RAISED, LawUi.LINE, 6f))
                addState(intArrayOf(android.R.attr.state_hovered), LawUi.roundBg(ctx, LawUi.PANEL, LawUi.LINE, 6f))
                addState(intArrayOf(), LawUi.roundBg(ctx, Color.TRANSPARENT, 0, 6f))
            }
            if (tip.isNotEmpty() && android.os.Build.VERSION.SDK_INT >= 26) tooltipText = tip
            tag = tagS
            setOnClickListener { onClick() }
        }

        fun group(): LinearLayout = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        fun lp() = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = LawUi.dp(ctx, 3f) }

        val g1 = group()
        for ((m, lbl, tip) in listOf(
            Triple("all", "판결문 전체", ""),
            Triple("reason", "판결이유만", "판시사항·판결요지·참조조문·참조판례·당사자와 주문을 빼고 '이유'부터 보여요"),
            Triple("law", "법리만", ""))) {
            g1.addView(barBtn(lbl, "", filterMode == m, tip, "view:$m") { setView(m) }, lp())
        }
        bottomBarRow.addView(g1)
        val g2 = group()
        g2.addView(barBtn("참조된 판례 표시", "V", LawSet.showSrc && refsOk(), "앞선 판례에 있는 말(밑줄)과 못 찾은 말(물결 밑줄)을 보여 주고 숨겨요", "bSrc") { toggleSet("showSrc") }, lp())
        g2.addView(barBtn("AI 형광펜", "B", LawSet.showRole, "AI 형광펜(결론·논거·주제·예외)을 보여 주고 숨겨요", "bRole") { toggleSet("showRole") }, lp())
        bottomBarRow.addView(g2)
        bottomBarRightPin.addView(barBtn("오른쪽 판", "C", panelOpen, "오른쪽 판(참조된 판례, AI 정리, 법조문, 질문, 종이 묶음) 열고 닫기", "bCmp") { keyTogglePane() })
    }

    /** 보기 바꾸기: 판결문 전체·판결이유만·법리만. 맨 위로 가고, 고른 보기는 다음에도 그대로 */
    private fun setView(v: String) {
        filterMode = v
        if (prepared == null) { LawSet.view = v; LawSet.save(notify = false) }
        docView.setFilterMode(v)    // 판례가 열려 있으면 판결문이 보기를 저장하고 맨 위로 가요
        rebuildBottomBar()
    }

    internal fun bottomBarForTest(): View = bottomBarWrap

    // ───────────────────────── AI 실행 엔진 ─────────────────────────
    // 판례 하나를 열 때마다 CaseRun을 새로 만들어요. 늦게 온 답은 자기 CaseRun에만 쓰여 다른 판례 화면을 건드리지 않아요.
    // 일마다 몇 단계에 할지(LawSet.stepOf): 같은 단계의 일은 함께 시작하고, 앞 단계의 일이 모두 끝나면(잘 되든 못 되든)
    // 다음 단계를 시작해요. 꼭 필요한 앞 일(RUN_NEED)이 늦은 단계나 '누를 때만'에 있으면 그 앞 일을 먼저 함께 해요.

    /** 판례 하나의 한 판: fin = 이번 판에 끝난 일, ran = 이번 판에 AI에게 물은 일, redo = 다시 묻기로 새로 물을 일 */
    private class Round {
        val fin = HashSet<String>()
        val ran = HashSet<String>()
        val redo = HashSet<String>()
        var old = false
    }

    /** 앞서 받은 참조판례 원문 하나 */
    internal data class RefCase(
        val status: String,            // "loading" | "ok" | "none" | "error"
        val no: String = "",
        val id: String = "",
        val court: String = "",
        val date: String = "",
        val summary: String = "",
        val reason: String = "",
        val err: String = ""
    )

    private inner class CaseRun(val pid: String, val c: LawPrompts.PreparedCase?) {
        val data = ConcurrentHashMap<String, JSONObject>()      // 일 → 받은 답 {status, result, …}
        val state = ConcurrentHashMap<String, String>()         // 일 → "check" | "loading" | "ok" | "error" | ""
        val err = ConcurrentHashMap<String, String>()
        val busy = ConcurrentHashMap<String, Boolean>()         // 도는 일(앞 일을 기다리는 중 포함)
        val waiters = HashMap<String, MutableList<() -> Unit>>()
        var round: Round? = null
        var jobsBusy = false
        var jobsAgain = false
        var oldCase: Boolean? = null
        var lowerL: JSONObject? = null                          // 원심 받기 결과(판례마다 한 번)
        var lowerLo: LawPrompts.PreparedCase? = null            // 받은 원심 판결문(문장 번호로 원문을 찾을 때)
        var lowerWait = false
        var lowerFail = false
        var refsBusy = false
        var refsDone = false
        var paperGo = false
        var paperSeq = 0
        var edits: JSONObject? = null                           // 고친 어구·역할 {cut, role}(종이 묶음 후보에 씀)
    }

    private var run = CaseRun("", null)
    /** 판례 id → 이 화면에서 처음 열 때 이미 정리된 판례였는지(다시 열어도 바뀌지 않아요) */
    private val oldCaseMemo = HashMap<String, Boolean>()
    /** 앞선 판례 원문(참조된 판례): 사건번호 → 받은 것 */
    private val refStore = ConcurrentHashMap<String, RefCase>()
    private var lastAiSig = aiSig()

    private val aiResults: ConcurrentHashMap<String, JSONObject> get() = run.data
    private val aiRunning: Map<String, Boolean>
        get() = HashMap<String, Boolean>().also { m ->
            for ((k, v) in run.state) if (v == "loading" || v == "check") m[k] = true
            for (k in run.busy.keys) m[k] = true
        }
    private val aiErrors: Map<String, String>
        get() = HashMap<String, String>().also { m -> for ((k, v) in run.state) if (v == "error") m[k] = run.err[k].orEmpty() }

    private fun aiOn(): Boolean = LawSet.isAiEnabled()
    private fun aiSig(): String = "${LawSet.aiMode}|${LawSet.ai}"

    private fun stageOk(r: CaseRun, k: String): Boolean {
        val d = r.data[k] ?: return false
        return d.optString("status") == "ok" && d.opt("result") != null && d.opt("result") != JSONObject.NULL
    }
    private fun aiOk(r: CaseRun): Boolean = stageOk(r, "mark") && r.data["mark"]?.optJSONObject("result") != null
    /** 예전 모양 판결 읽기 답(법리 문장 번호 law가 없는 것) */
    private fun aiOld(r: CaseRun): Boolean = aiOk(r) && r.data["mark"]?.optJSONObject("result")?.optJSONArray("law") == null
    private fun useAI(r: CaseRun = run): Boolean = aiOn() && aiOk(r) && !aiOld(r)
    private fun markOk(): Boolean = aiOk(run)

    // 예전 한 번짜리 정리 답(note)은 그대로 읽어 칸에 나눠 보여요. 새로 물은 칸은 새것.
    private fun partOld(k: String, res: JSONObject): Boolean = when (k) {
        "bg" -> res.optJSONArray("background") != null
        "facts", "review" -> res.optJSONArray("groups") != null
        "exam" -> res.optJSONArray("exam") != null
        else -> false
    }
    private val partOldKeys = setOf("bg", "facts", "review", "exam", "vfacts")
    private fun partSrc(r: CaseRun, k: String): JSONObject? {
        if (stageOk(r, k)) return r.data[k]
        val rd = r.round
        if (rd != null && k in rd.redo && k !in rd.fin) return null   // 다시 묻는 중이면 예전 답은 안 써요
        val o = if (stageOk(r, "note")) r.data["note"] else null
        return if (o != null && k in partOldKeys && partOld(k, o.optJSONObject("result") ?: JSONObject())) o else null
    }
    private fun partOk(r: CaseRun, k: String): Boolean = useAI(r) && partSrc(r, k) != null

    private fun jobDone(r: CaseRun, k: String): Boolean = when {
        k == "mark" -> aiOk(r) && !aiOld(r)
        k in partOldKeys -> partSrc(r, k) != null
        else -> stageOk(r, k)
    }
    private fun jobErr(r: CaseRun, k: String): Boolean = r.state[k] == "error"
    private fun running(r: CaseRun, k: String): Boolean = r.busy[k] == true

    private fun runKeys(): List<String> = LawPrompts.activeRunKeys()
    private fun runName(k: String): String = LawPrompts.jobName(k)
    private fun runNames(list: List<String>): String = list.joinToString(", ") { runName(it) }
    private fun runIng(k: String): String =
        LawPrompts.RUN_ING[k] ?: if (LawPrompts.isMyKey(k)) "${runName(k)} 답을 쓰는 중이에요." else "${runName(k)}${josaOf(runName(k), "을", "를")} 쓰는 중이에요."

    private data class RunCfg(val m: String, val a: List<String>)
    private fun runCfg(k: String): RunCfg {
        val s = LawSet.stepOf(k)
        if (s <= 0) return RunCfg("tap", emptyList())
        val keys = runKeys()
        for (p in s - 1 downTo 1) {
            val a = keys.filter { LawSet.stepOf(it) == p }
            if (a.isNotEmpty()) return RunCfg("after", a)
        }
        return RunCfg("now", emptyList())
    }
    private fun noAi(k: String): Boolean = k in LawPrompts.NO_AI_JOBS

    private fun finished(r: CaseRun, a: String): Boolean {
        val rd = r.round ?: return jobDone(r, a)
        return a in rd.fin || (a !in rd.redo && jobDone(r, a)) || (rd.old && a !in rd.redo && !noAi(a))
    }
    /** 앞 자료를 누르지 않고 채울 수 있는지(앞 일이 실패해 있으면 누를 때까지 기다려요) */
    private fun needOk(r: CaseRun, k: String): Boolean =
        (LawPrompts.RUN_NEED[k] ?: emptyList()).all { d -> jobDone(r, d) || running(r, d) || (!jobErr(r, d) && needOk(r, d)) }

    /** 지금 상태로 누르지 않아도 시작할 일인지 */
    private fun willStart(r: CaseRun, k: String, seen: MutableSet<String> = HashSet()): Boolean {
        val rd = r.round ?: return LawSet.stepOf(k) > 0
        if (rd.old && k != "mark" && !noAi(k)) return false
        val c = runCfg(k)
        if (c.m == "tap" || k in seen || !needOk(r, k)) return false
        if (c.m == "now") return true
        seen.add(k)
        return c.a.all { a -> finished(r, a) || running(r, a) || willStart(r, a, HashSet(seen)) }
    }

    /** 시작할 때가 된 일을 모두 시작해요. 일 하나가 끝날 때마다 불려요. */
    private fun kick(r: CaseRun) {
        val rd = r.round ?: return
        if (!aiOn() || r.c == null || aiOld(r) || r.jobsBusy || r.jobsAgain) return
        var more = true
        while (more) {
            more = false
            for (k in runKeys()) {
                if (running(r, k) || k in rd.ran || (k !in rd.redo && jobDone(r, k))) continue
                val c = runCfg(k)
                if (c.m == "tap") continue
                if (rd.old && !noAi(k)) continue   // 전에 정리한 판례: 빠진 일은 누를 때만(종이 묶음은 그대로 해요)
                if (c.m == "after" && !c.a.all { finished(r, it) }) continue
                // 앞 자료가 실패해 시작할 수 없으면 끝난 것으로 보고, 이 일을 기다리던 일은 이어가요
                if (!needOk(r, k)) { if (rd.fin.add(k)) more = true; continue }
                runJob(r, k, k in rd.redo)
            }
        }
    }

    /** 다시 묻기로 도는 판이 아직 남았는지 */
    private fun liveRound(r: CaseRun): Boolean {
        val rd = r.round ?: return false
        return rd.redo.isNotEmpty() && rd.redo.any { it !in rd.fin && (running(r, it) || willStart(r, it)) }
    }

    /**
     * 일 하나를 해요. 앞 일이 없으면 먼저 하고(앞 일이 실패해 있으면 press일 때만 다시), 같은 일이 돌고 있으면 그것을 기다려요.
     * then은 이 일이 끝난 뒤(잘 되든 못 되든) 불려요.
     */
    private fun runJob(r: CaseRun, k: String, force: Boolean, press: Boolean = false, then: (() -> Unit)? = null) {
        if (then != null) r.waiters.getOrPut(k) { ArrayList() }.add(then)
        if (r.busy[k] == true) return
        r.busy[k] = true
        val needs = LawPrompts.RUN_NEED[k] ?: emptyList()
        fun end() {
            r.busy.remove(k)
            r.round?.fin?.add(k)
            val ws = r.waiters.remove(k)
            if (r.jobsAgain) {
                if (r.busy.isEmpty() && !r.jobsBusy) { r.jobsAgain = false; startJobs(r, true) }
            } else kick(r)
            showStage(r)
            if (r === run) loadUsage()
            ws?.forEach { it() }
        }
        fun go(i: Int) {
            if (i < needs.size) {
                val d = needs[i]
                if (!jobDone(r, d) && (press || !jobErr(r, d))) {
                    runJob(r, d, d == "mark" && aiOld(r), press) { if (!jobDone(r, d)) end() else go(i + 1) }
                    return
                }
                if (!jobDone(r, d)) { end(); return }
                go(i + 1)
                return
            }
            r.round?.ran?.add(k)
            if (k == "mark") askMark(r, force) { end() } else askStage(r, k, true, force) { end() }
        }
        showStage(r)
        go(0)
    }

    /** 판례를 열 때와 [이 판례 다시 묻기]. force: 판결 읽기를 먼저 새로 묻고 '누를 때만'이 아닌 일을 모두 다시 물어요. */
    private fun startJobs(r: CaseRun, force: Boolean) {
        if (!aiOn() || r.c == null) return
        if (r.jobsBusy) { if (force) r.jobsAgain = true; return }
        if (force && r.busy.isNotEmpty()) { r.jobsAgain = true; showStage(r); return }   // 돌던 일이 끝나면 다시 물어요
        if (!force && liveRound(r)) { kick(r); return }
        if (force) { startRound(r, true, false); return }
        r.jobsBusy = true
        val keys = checkStages().filter { !stageOk(r, it) }
        var left = 1 + keys.size
        val one: () -> Unit = {
            left--
            if (left == 0) {
                r.jobsBusy = false
                paperSoon(r)
                // 이 화면에서 처음 열 때 판결 읽기 답이 이미 있으면 전에 정리한 판례예요. 한 번 정하면 이 화면에서는 바꾸지 않아요.
                oldCaseMemo[r.pid]?.let { r.oldCase = it }
                if (r.oldCase == null) {
                    val v = jobDone(r, "mark") && !aiOld(r)
                    r.oldCase = v
                    oldCaseMemo[r.pid] = v
                }
                var f = false
                if (r.jobsAgain) { r.jobsAgain = false; f = true }
                startRound(r, f, r.oldCase == true)
            }
        }
        showStage(r)
        checkMark(r, one)
        for (k in keys) askStage(r, k, false, false, one)
    }

    private fun startRound(r: CaseRun, force: Boolean, wasDone: Boolean) {
        val rd = Round()
        r.round = rd
        if (!force) rd.old = wasDone
        if (force) {
            for (k in runKeys()) if (k == "mark" || runCfg(k).m != "tap") rd.redo.add(k)
            for (k in rd.redo) {
                if (k == "mark") continue
                val s = r.state[k]
                if (s != "check" && s != "loading") { r.data.remove(k); r.state.remove(k); r.err.remove(k) }
            }
            if ("mark" in rd.redo) runJob(r, "mark", true)
        }
        if (aiOld(r) && !force) { showStage(r); return }   // 예전 모양 판결 읽기 답만 있으면 [다시 묻기]를 기다려요
        kick(r)
        showStage(r)
        if (r === run) loadUsage()
    }

    /** 저장해 둔 답을 찾는 일들. 꺼 둔 일은 저장된 답도 찾지 않아요. exam·rtip·answer·note·search는 예전 답이에요. */
    private fun checkStages(): List<String> {
        val pub = AppEdition.isPublic
        val base = listOf("search", "note", "bg", "facts", "vfacts", "review") +
            (if (pub) emptyList() else listOf("choice", "essay", "record", "exam", "rtip", "answer", "paper", "outline", "predict", "recscan", "barlink", "trap", "flash")) +
            listOf("compare", "structure", "critique", "practice", "plain", "refs", "lower", "pro", "intl")
        val named = LawPrompts.BASE_JOBS.map { it.first }.toSet()
        return base.filter { it !in named || LawSet.needOn(it) } + runKeys().filter { LawPrompts.isMyKey(it) }
    }

    /** 판결 읽기 답이 아직 없고 누르지 않으면 시작하지 않을 때 */
    private fun markTapIdle(r: CaseRun): Boolean =
        r.c != null && aiOn() && !aiOk(r) && r.state["mark"].isNullOrEmpty() && !running(r, "mark") && !willStart(r, "mark")

    /** [판결 읽기]·[다시 묻기](판결 읽기): 판결 읽기를 묻고, 판결 읽기를 기다리던 일을 이어서 해요. */
    private fun pressMark() {
        val r = run
        if (r.c == null || !aiOn()) return
        runJob(r, "mark", aiOld(r), true) { startJobs(r, false) }
    }

    /** 칸마다 [다시 묻기]: 그 칸만 다시 물어요. 검색을 다시 물으면 배경 설명도 새 검색 답으로 다시 써요. */
    private fun againStage(k: String) {
        val r = run
        if (r.c == null) return
        if (r.round == null) r.round = Round()
        val bgHad = k == "search" && jobDone(r, "bg")
        runJob(r, k, true, true) {
            if (k == "search" && stageOk(r, "search") && (bgHad || runCfg("bg").m != "tap")) runJob(r, "bg", bgHad, true)
        }
    }

    /** [○○하기] 단추: 앞 일이 없으면 앞 일부터(실패한 앞 일도 다시) 하고 이어서 그 일을 해요. */
    private fun goStage(k: String) {
        val r = run
        if (r.c == null) return
        if (r.round == null) r.round = Round()
        val bgHad = k == "search" && jobDone(r, "bg")
        runJob(r, k, false, true) {
            if (bgHad && stageOk(r, "search")) runJob(r, "bg", true, true)
        }
    }

    /** 예전 코드 길: 답이 있으면 그 칸만 다시, 없으면 [하기]와 같아요. */
    private fun runAiJob(key: String, force: Boolean) {
        if (!aiOn()) return
        if (force || jobDone(run, key)) againStage(key) else goStage(key)
    }
    private fun kickAutoSteps() = startJobs(run, false)
    private fun startJobs(force: Boolean) = startJobs(run, force)

    private fun showStage(r: CaseRun) {
        if (r !== run || !alive.get()) return
        renderAiBar()
        if (prepared != null) renderRightPane()
        sideChanged()
    }

    // ── 왼쪽 목록·위 줄 AI 단추에 알려 주는 것 ──

    private var sideListener: (() -> Unit)? = null
    override fun setSideChangedListener(l: (() -> Unit)?) { sideListener = l }
    private fun sideChanged() { try { sideListener?.invoke() } catch (_: Throwable) {} }

    override fun sideCurrent(): Pair<String, String>? = prepared?.let { it.no to "${it.court} ${it.date}" }

    /** "busy": 판결 읽기나 칸 하나라도 묻는 중이거나 질문 답을 기다리는 중, "error": 판결 읽기를 못 함 */
    override fun sideAiState(): String {
        val r = run
        val s = r.state["mark"]
        val busy = s == "loading" || r.state.values.any { it == "loading" } || askSending
        return if (busy) "busy" else if (s == "error") "error" else ""
    }

    /** 참조한 판례: AI 참조 답이 있으면 판례마다 여기서 온 법리 문장 수 */
    override fun sideCited(): List<Pair<String, String>> {
        val r = run
        val c = r.c ?: return emptyList()
        val ok = refsOk(r)
        val list = if (ok) srcSents(r) else emptyList()
        return LawPrompts.citedNumbers(c).map { no ->
            val st = refStore[no]
            val date = if (st?.status == "ok") " · ${st.date}" else ""
            val u = list.filter { it.from == no }
            val sub = if (ok) (if (u.isNotEmpty()) "AI: 여기서 온 법리 문장 ${u.size}개 (그대로 옮김 ${u.count { it.kind == "copy" }} · 고쳐 씀 ${u.count { it.kind == "edit" }})" else "AI: 여기서 온 법리 문장 없음") + date
                else when (st?.status) { null -> ""; "ok" -> st.date; "loading" -> "받는 중"; "none" -> "법제처 자료에 없음"; else -> "받지 못함" }
            no to sub
        }
    }

    /** 아래 줄과 그 위 1px 선까지 */
    override fun sideBottomBarPx(): Int = if (bottomBarWrap.visibility == View.VISIBLE) bottomBarWrap.height + 1 else 0

    /** 붙은 목록 폭만큼 알림 띠와 판결문·오른쪽 판을 밀어요. 아래 줄과 그 위 선은 화면 폭 그대로예요. */
    override fun setSideInset(px: Int): Boolean {
        var changed = false
        for (v in arrayOf<View>(caseBannerBox, splitRow)) {
            val lp = v.layoutParams as? LinearLayout.LayoutParams ?: continue
            if (lp.leftMargin != px) { lp.leftMargin = px; v.layoutParams = lp; changed = true }
        }
        // 판결문·오른쪽 판 자리 폭이 바뀌어도 이 화면 폭은 그대로라 오른쪽 판 폭을 다시 맞춰요
        if (changed) post { if (alive.get() && prepared != null) applySplitWeights() }
        return true
    }

    private fun loadUsage() {
        Thread({ AiUsage.load() }, "usage").start()
    }

    // ── 서버에 묻기 ──

    /** 기본 요청 틀: 판례 id·AI·추론 수준·동시 수 */
    private fun aiBody(r: CaseRun, extra: JSONObject): JSONObject {
        val b = JSONObject()
            .put("id", r.pid)
            .put("provider", LawSet.effectiveProvider())
            .put("v", LawPrompts.AI_V)
            .put("par", if (LawSet.par > 0) LawSet.par else 0)
            .put("models", LawSet.aiModelsJson())
        val it = extra.keys()
        while (it.hasNext()) { val k = it.next(); b.put(k, extra.get(k)) }
        return b
    }
    private fun kindOf(k: String): JSONObject =
        if (LawPrompts.isMyKey(k)) JSONObject().put("kind", "my").put("sub", k.removePrefix("my_")) else JSONObject().put("kind", k)

    /** 뒤 스레드에서 불러요. 새로 물어야 하면 끝날 때까지 기다려요. 오류면 그 글로 예외를 던져요. */
    private fun postAI(body: JSONObject): JSONObject {
        var j = LawApi.aiRequest(body)
        if (j.optString("state") == "running" && j.has("job")) j = waitJob(j.optString("job"), "AI가 답하지 못했어요.")
        val e = j.optString("error", "")
        if (e.isNotBlank() && j.optString("status") != "ok") throw RuntimeException(e)
        val jj = j
        main.post { if (alive.get()) LawUi.notifySwitchNote(nav, jj) }
        return j
    }
    private fun waitJob(key: String, what: String): JSONObject {
        var delay = 350L
        while (alive.get()) {
            val st = LawApi.jobState(key)
            when (st.optString("state")) {
                "done" -> return st.optJSONObject("r") ?: JSONObject()
                "error" -> throw RuntimeException(st.optString("error").ifBlank { what })
                "none" -> throw RuntimeException("묻던 것이 멈췄어요. 판례보기를 다시 켠 것 같아요. [다시 묻기]를 눌러 주세요.")
            }
            Thread.sleep(delay)
            if (delay < 1000L) delay += 150L
        }
        throw RuntimeException(what)
    }
    /** 서버가 준 오류 글을 그대로 보여요. */
    private fun errText(e: Throwable): String = e.message?.trim()?.ifEmpty { null } ?: e.javaClass.simpleName

    private fun bg(name: String, work: () -> Unit) {
        Thread({ try { work() } catch (_: Throwable) {} }, name).start()
    }

    /** 저장해 둔 판결 읽기 답이 있으면 바로 보여요(실행 방식과 상관없이). */
    private fun checkMark(r: CaseRun, done: () -> Unit) {
        val s = r.state["mark"]
        if (aiOk(r) || s == "check" || s == "loading") { done(); return }
        r.err.remove("mark"); r.state["mark"] = "check"
        bg("mark-check") {
            val res = try { Result.success(postAI(aiBody(r, JSONObject().put("kind", "mark").put("run", false)))) } catch (e: Throwable) { Result.failure(e) }
            main.post {
                res.onSuccess { j ->
                    if (j.optString("status") == "ok") { r.data["mark"] = j; r.state["mark"] = "ok"; onMarkArrived(r) } else r.state["mark"] = ""
                }.onFailure { e -> r.state["mark"] = "error"; r.err["mark"] = errText(e) }
                done()
            }
        }
    }

    /** 판결 읽기를 물어요. 오면 왼쪽에 바로 칠해요. */
    private fun askMark(r: CaseRun, force: Boolean, done: () -> Unit) {
        val c = r.c
        val s = r.state["mark"]
        if (c == null || s == "check" || s == "loading") { done(); return }
        r.err.remove("mark"); r.state["mark"] = "loading"
        showStage(r)
        bg("mark-ask") {
            val res = try {
                Result.success(postAI(aiBody(r, JSONObject().put("kind", "mark").put("run", true).put("force", force)
                    .put("system", LawPrompts.sysP("mark")).put("prompt", LawPrompts.markPrompt(c)))))
            } catch (e: Throwable) { Result.failure(e) }
            main.post {
                res.onSuccess { j -> r.data["mark"] = j; r.state["mark"] = "ok"; onMarkArrived(r) }
                    .onFailure { e -> r.state["mark"] = "error"; r.err["mark"] = errText(e); if (r === run) nav.toast(errText(e)) }
                done()
            }
        }
    }

    private fun onMarkArrived(r: CaseRun) {
        paperSoon(r)
        if (r !== run) return
        docView.updateMarkResult(aiResults["mark"]?.optJSONObject("result"))
        posAgain()
        r.c?.let { c -> if (!AppEdition.isPublic) LawPaper.countSoon(r.pid, c.no, 5) }
    }

    /** 저장 답 찾기(runIt=false)와 묻기(runIt=true). 상태는 r.state[k], 답은 r.data[k]. */
    private fun askStage(r: CaseRun, k: String, runIt: Boolean, force: Boolean, done: (() -> Unit)? = null) {
        val c = r.c
        val s0 = r.state[k]
        if (c == null || s0 == "check" || s0 == "loading") { done?.invoke(); return }
        r.err.remove(k)
        fun finish() {
            if (k == "refs") { if (r.state[k] == "ok") loadRefs(r); if (r === run) { docView.updateRefsResult(refsRes()); rebuildBottomBar() } }
            if (k == "facts" && r.state[k] == "ok") { if (r === run) docView.updateFactsResult(partSrc(r, "facts")?.optJSONObject("result")); paperSoon(r) }
            showStage(r)
            done?.invoke()
        }
        fun ask() {
            if (!runIt || k == "note") { r.state[k] = ""; finish(); return }   // 예전 한 번짜리 정리(note)는 읽기만 해요
            r.state[k] = "loading"
            showStage(r)
            bg("ai-$k") {
                val res = try { Result.success(postAI(aiBody(r, stageExtra(r, c, k, force)))) } catch (e: Throwable) { Result.failure(e) }
                main.post {
                    res.onSuccess { j -> r.data[k] = j; r.state[k] = "ok" }
                        .onFailure { e -> r.state[k] = "error"; r.err[k] = errText(e) }
                    finish()
                }
            }
        }
        if (!force) {
            r.state[k] = "check"
            bg("ai-check-$k") {
                val res = try { Result.success(postAI(aiBody(r, kindOf(k).put("run", false)))) } catch (e: Throwable) { Result.failure(e) }
                main.post {
                    val j = res.getOrNull()
                    when {
                        j != null && j.optString("status") == "ok" -> { r.data[k] = j; r.state[k] = "ok"; finish() }
                        // 저장 답 찾기가 오류로 끝나면 그 칸을 오류로 두고([다시 묻기]) 이어 묻지 않아요
                        res.isFailure -> { r.state[k] = "error"; r.err[k] = res.exceptionOrNull()?.let { errText(it) }.orEmpty(); finish() }
                        else -> ask()
                    }
                }
            }
        } else ask()
    }

    /** 단계 묻기에 쓰는 판례·원심·기출 받기. 원심은 판례마다 한 번만 받아요. */
    private fun stageSrc(r: CaseRun): LawPrompts.StageSrc = object : LawPrompts.StageSrc {
        override fun search(q: String): JSONArray = LawApi.search(q)
        override fun precedent(id: String): JSONObject = LawApi.precedent(id)
        override fun lower(pid: String): JSONObject = lowerGet(r)
        override fun exam(keywords: JSONArray, type: String): JSONObject = LawApi.exam(keywords, type)
    }

    /** 일마다 묻는 글. 뒤 스레드에서 불려요(원심·참조판례·기출 후보는 여기서 받아요). */
    private fun stageExtra(r: CaseRun, c: LawPrompts.PreparedCase, k: String, force: Boolean): JSONObject {
        val markR = if (useAI(r)) r.data["mark"]?.optJSONObject("result") else null
        val factsR = partSrc(r, "facts")?.optJSONObject("result")
        val e = if (k == "refs") {
            // 참조판례 원문은 참조된 판례 탭과 같은 것을 써요(넷씩 받아 판결요지·이유 전문)
            loadRefsBlocking(r, c)
            JSONObject().put("system", LawPrompts.sysP("refs")).put("prompt", LawPrompts.refsPrompt(c, markR, refsText(c)))
        } else LawPrompts.stageExtra(c, k, markR, factsR, stageSrc(r), LawPrompts.essayCfg())
        if (k in XAM_KEYS && !AppEdition.isPublic) {
            val n = e.optJSONObject("keep")?.optJSONArray("exam")?.length() ?: 0
            if (n > 0) LawApi.bumpRecent(c.no, c.title, "", n, date = c.ymd.ifEmpty { c.date })
        }
        val x = kindOf(k).put("run", true).put("force", force)
        val it = e.keys()
        while (it.hasNext()) { val key = it.next(); x.put(key, e.get(key)) }
        return x
    }

    /** 원심 판결문: 서버가 【원심판결】란으로 법제처에서 찾아요(판례마다 한 번). 뒤 스레드에서 불려요. */
    private fun lowerGet(r: CaseRun): JSONObject {
        r.lowerL?.let { return it }
        val lo = LawApi.lower(r.pid)
        val hit = lo.optJSONObject("hit")
        val data = lo.optJSONObject("data")
        if (lo.optString("status") == "ok" && data != null && hit != null) {
            r.lowerLo = try { LawPrompts.prepareCase(hit.optString("id"), data, hit.optString("no")) } catch (_: Throwable) { null }
        }
        r.lowerL = lo
        return lo
    }
    // ── 참조판례 원문: 넷씩 받아요. 다 받은 뒤에 AI에게 물어요. ──

    private fun loadRefs(r: CaseRun) {
        val c = r.c ?: return
        if (r.refsBusy || r.refsDone) return
        r.refsBusy = true
        bg("refs-load") {
            loadRefsBlocking(r, c)
            main.post { r.refsBusy = false; if (r === run && currentPane() == "src") renderRightPane() }
        }
    }

    /** 뒤 스레드에서 불러요. 받을 때마다 참조된 판례 탭을 다시 그려요. */
    private fun loadRefsBlocking(r: CaseRun, c: LawPrompts.PreparedCase) {
        val todo = LawPrompts.citedNumbers(c).filter { val s = refStore[it]?.status; s == null || s == "error" }
        val queue = java.util.concurrent.ConcurrentLinkedQueue(todo)
        for (no in todo) refStore[no] = RefCase("loading", no)
        val ths = (0 until min(4, todo.size)).map { i ->
            Thread({
                while (true) {
                    val no = queue.poll() ?: break
                    refStore[no] = fetchRef(no)
                    main.post { if (r === run && alive.get() && currentPane() == "src") renderRightPane() }
                }
            }, "ref-$i").also { t -> t.start() }
        }
        ths.forEach { it.join() }
        r.refsDone = true
    }

    private fun fetchRef(no: String): RefCase = try {
        val list = LawApi.search(no)
        if (list.length() == 0) RefCase("none", no) else {
            var pick = list.getJSONObject(0)
            for (i in 0 until list.length()) {
                val h = list.optJSONObject(i) ?: continue
                if (h.optString("court") == "대법원" || h.optString("court") == "헌법재판소") { pick = h; break }
            }
            val id = pick.optString("id")
            val rc = LawPrompts.prepareCase(id, LawApi.precedent(id), no)
            RefCase("ok", no, id, rc.court, rc.date, rc.summary, rc.reason)
        }
    } catch (e: Throwable) { RefCase("error", no, err = errText(e)) }

    /** 참조판례는 판결요지와 이유를 자르지 않고 보내요. */
    private fun refsText(c: LawPrompts.PreparedCase): String =
        LawPrompts.citedNumbers(c).mapNotNull { no ->
            val rr = refStore[no]
            if (rr == null || rr.status != "ok") null
            else "### $no (${rr.court} ${rr.date} 선고)\n" + (if (rr.summary.isNotEmpty()) "판결요지:\n${rr.summary}\n" else "") + "이유:\n${rr.reason}"
        }.joinToString("\n\n")

    private fun refsOk(r: CaseRun = run): Boolean = useAI(r) && stageOk(r, "refs")
    private fun refsRes(r: CaseRun = run): JSONObject? = if (refsOk(r)) r.data["refs"]?.optJSONObject("result") else null

    // ── 종이 묶음: AI에게 묻지 않고 판결 읽기 답으로 만들어요. 답·역할·사실·적용이 바뀌면 1.5초 뒤 다시 만들어 보내요. ──

    private fun paperSoon(r: CaseRun) {
        val seq = ++r.paperSeq
        main.postDelayed({ if (seq == r.paperSeq) paperSync(r) }, 1500L)
    }

    private fun paperSync(r: CaseRun) {
        val c = r.c ?: return
        if (!aiOk(r) || aiOld(r) || !stageOk(r, "paper") || running(r, "paper") || r.paperGo) return
        val s = r.state["paper"]
        if (s == "check" || s == "loading") return
        val loc = LawPrompts.paperBuild(c, r.data["mark"]?.optJSONObject("result"), partSrc(r, "facts")?.optJSONObject("result"), r.edits)
        val cur = r.data["paper"]?.optJSONObject("result")?.optJSONArray("paper")
        if (cur != null && cur.toString() == loc.optJSONArray("paper")?.toString()) return
        r.paperGo = true
        bg("paper-sync") {
            val j = try { postAI(aiBody(r, JSONObject().put("kind", "paper").put("run", true).put("force", true).put("local", loc))) } catch (_: Throwable) { null }
            main.post {
                r.paperGo = false
                if (j != null && j.optString("status") == "ok") { r.data["paper"] = j; showStage(r) }
            }
        }
    }

    // ── 판결 읽기 상태(판결문 위 회색 줄, AI 정리 탭 맨 위) ──

    /** 판결 읽기 상태 한 줄(판결문이 맨 위에 그려요). 쓸 수 있는 답이 있으면 null */
    private fun aiStatus(r: CaseRun = run): LawDocView.AiBar? {
        val c = runCfg("mark")
        return LawDocView.aiStatus(
            aiOff = !aiOn(), state = r.state["mark"].orEmpty(), err = r.err["mark"].orEmpty(),
            old = aiOld(r), ok = aiOk(r), tapIdle = markTapIdle(r), tapMode = c.m, afterNames = runNames(c.a),
            jobsBusy = r.jobsBusy, running = running(r, "mark"), willStart = willStart(r, "mark")
        )
    }

    /** 판결문 위 회색 줄: 판결 읽기 답을 쓸 수 있으면 안 보여요. */
    private fun renderAiBar() {
        val bar = if (prepared != null && !useAI()) aiStatus() else null
        if (bar != lastAiBar) { lastAiBar = bar; docView.setAiBar(bar) }
    }
    private var lastAiBar: LawDocView.AiBar? = null

    /** 끄기 전에 쓰던 AI로 다시 켜요(없으면 자동). 바뀐 설정을 받으면 지금 판례를 바로 묻기 시작해요. */
    private fun aiTurnOn() {
        LawSet.aiTurnOn()
    }

    /** AI를 켜거나 바꾸면: 다시 그린 뒤 켠 AI면 지금 판례를 바로 묻기 시작해요. */
    private fun onAiSettingChanged() {
        val sig = aiSig()
        val seq = LawSet.aiPickSeq
        val picked = seq != lastPickSeq
        if (sig == lastAiSig && !picked) return
        lastAiSig = sig
        lastPickSeq = seq
        if (!picked && sig == LawSet.aiQuietSig) return   // 고르기 없이 바꾼 AI: 다음에 물을 때부터 써요
        if (prepared == null) return
        if (picked) docView.setSelectedSentence(null)     // AI를 고르면 고른 문장을 풀어요
        renderAiBar()
        if (aiOn()) startJobs(run, false)
    }
    private var lastPickSeq = LawSet.aiPickSeq

    // ── 다른 화면(설정의 AI 창)에서 쓰는 것 ──

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (isVisible) activeRef = java.lang.ref.WeakReference(this)
    }

    /** AI 창의 상태 글: 묻는 중 / 못 함 / 누가 언제 몇 초 걸려 읽었는지. 판례가 없으면 "". */
    fun aiWindowStatus(): String {
        val r = run
        if (r.c == null) return ""
        val s = r.state["mark"]
        if (s == "loading") return "지금 이 판례를 AI가 읽고 있어요. 처음 여는 판례는 1–3분쯤 걸릴 수 있어요. 그동안은 판결문 글만 보여요."
        if (s == "error") return "이 판례를 읽지 못했어요: ${r.err["mark"].orEmpty()}"
        if (aiOld(r)) return "이 판례는 예전 정리만 있어 판결 읽기 답이 없어요. [이 판례 다시 묻기]를 누르면 새로 물어요."
        val a = r.data["mark"]
        if (a != null && a.optString("status") == "ok") {
            val secs = ArrayList<String>()
            a.optInt("sec", 0).takeIf { it > 0 }?.let { secs.add("판결 읽기 ${it}초") }
            for (k in runKeys()) {
                if (k == "mark") continue
                r.data[k]?.optInt("sec", 0)?.takeIf { it > 0 }?.let { secs.add("${runName(k)} ${it}초") }
            }
            r.data["note"]?.optInt("sec", 0)?.takeIf { it > 0 }?.let { secs.add("정리 ${it}초") }
            val prov = a.optString("provider")
            val model = a.optString("model")
            val at = a.optLong("at", 0L)
            val whenS = LawSettingsAi.whenStr(at)
            val t = secs.joinToString(" · ")
            return "이 판례는 ${LawSettingsAi.aiLabel(prov)}${if (model.isNotEmpty()) " ($model)" else ""}가 읽었어요 ($whenS${if (t.isNotEmpty()) ", $t" else ""})."
        }
        return ""
    }

    /** AI 창의 [이 판례 다시 묻기]: 판결 읽기와 '누를 때만'이 아닌 일을 모두 새로 물어요. 묻는 중인 일이 있으면 끝난 뒤에. */
    fun redoAllJobs(): Boolean {
        if (run.c == null || !aiOn()) return false
        startJobs(run, true)
        return true
    }

    // ── 칸 자리의 한 줄: 하는 중 / 찾는 중 / 못 함(다시 묻기) / 기다리는 중 / [하기] 단추 ──

    /** 받침 있으면 a(은·을·이), 없으면 b(는·를·가). 숫자로 끝나면 읽는 소리로(0·1·3·6·7·8만 받침). */
    private fun josaOf(w: String, a: String, b: String): String {
        if (w.isEmpty()) return b
        val ch = w.last()
        val has = if (ch.isDigit()) ch in "013678" else { val code = ch.code - 0xAC00; code in 0 until 11172 && code % 28 > 0 }
        return if (has) a else b
    }
    private fun josa(w: String, a: String, b: String): String = w + josaOf(w, a, b)

    /** jobLine의 글과 단추. 단추: "go"([하기]), "again"([다시 묻기]), "" */
    internal data class JobLine(val text: String, val btn: String)

    private fun jobLineOf(r: CaseRun, k: String, quiet: Boolean = false): JobLine? {
        val n = runName(k)
        val s = r.state[k].orEmpty()
        val c = runCfg(k)
        if (s == "loading") return JobLine(runIng(k), "")
        if (s == "check") return JobLine("저장해 둔 ${josa(n, "을", "를")} 찾는 중이에요.", "")
        if (running(r, k)) return JobLine("${josa(n, "은", "는")} ${runNames((LawPrompts.RUN_NEED[k] ?: emptyList()).filter { !jobDone(r, it) }).ifEmpty { "앞 일" }}부터 하는 중이에요.", "")
        if (s == "error") return JobLine("${josa(n, "을", "를")} 하지 못했어요: ${r.err[k].orEmpty()}", "again")
        if (r.jobsBusy) return if (quiet) null else JobLine("저장해 둔 ${josa(n, "을", "를")} 찾는 중이에요.", "")
        if (willStart(r, k)) return if (quiet) null else JobLine(
            if (c.m == "after") "${josa(n, "은", "는")} ${LawSet.stepOf(k)}단계예요. 앞 단계(${runNames(c.a)})가 끝나면 해요." else "${josa(n, "은", "는")} 곧 해요.", "")
        val need = (LawPrompts.RUN_NEED[k] ?: emptyList()).filter { !jobDone(r, it) }
        val pre = if (need.isNotEmpty()) " 누르면 ${runNames(need)}부터 해요." else ""
        // 전에 정리한 판례: 그 뒤에 새로 생긴 일이나 빠진 일은 누를 때 해요
        if (r.round?.old == true && c.m != "tap" && !noAi(k)) return JobLine("전에 정리한 판례예요. ${josa(n, "은", "는")} 누르면 해요.$pre", "go")
        if (c.m == "tap") return JobLine(if (k == "vfacts") "변형 사실은 아직 없어요. 누르면 AI가 써요." else "${josa(n, "은", "는")} 누를 때만 해요.$pre", "go")
        if (!needOk(r, k)) return JobLine("${josa(n, "은", "는")} ${josa(runNames(need), "이", "가")} 있어야 해요.$pre", "go")
        return JobLine("${josa(n, "은", "는")} ${LawSet.stepOf(k)}단계예요. 앞 단계(${runNames(c.a)})가 끝나면 해요. 지금 하려면 누르세요.$pre", "go")
    }

    /** jobLine을 회색 테두리 흰 줄로 그려요. quiet이고 그릴 것이 없으면 null. */
    private fun jobLineView(k: String, quiet: Boolean = false, onGo: (() -> Unit)? = null): View? {
        val jl = jobLineOf(run, k, quiet) ?: return null
        val ctx = context
        val row = LawFlowLayout(ctx, hGapDp = 8f, vGapDp = 6f).apply {
            background = LawUi.roundBg(ctx, Color.WHITE, LawUi.LINE, 10f)
            setPadding(LawUi.dp(ctx, 12f), LawUi.dp(ctx, 7f), LawUi.dp(ctx, 12f), LawUi.dp(ctx, 7f))
            tag = "jobline:$k"
        }
        row.addView(TextView(ctx).apply {
            LawFonts.apply(this, 400)
            text = jl.text
            setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(13f))
            setTextColor(LawUi.SUBTLE)
        })
        when (jl.btn) {
            "go" -> row.addView(onBtn(LawPrompts.goLabel(k)) {
                onGo?.invoke()
                goStage(k)
            })
            "again" -> row.addView(onBtn("다시 묻기") { againStage(k) })
        }
        return row
    }

    internal fun jobLineForTest(k: String): JobLine? = jobLineOf(run, k)
    internal fun aiStatusTextForTest(): String? = aiStatus()?.text
    internal fun aiBarForTest(): LawDocView.AiBar? = lastAiBar
    internal fun runningKeysForTest(): Set<String> = run.busy.keys.toSet() + run.state.filter { it.value == "loading" }.keys
    internal fun isOldCaseForTest(): Boolean = run.round?.old == true

    // ───────────────────────── 오른쪽 5탭 (개인용) / 4탭 (배포용) ─────────────────────────

    /** 종이 묶음 탭 이름: 지금 판례의 후보가 있으면 "종이 묶음 8"처럼 수를 붙여요. */
    private fun paneLabel(k: String, l: String): String {
        if (k != "paper") return l
        val n = LawPaper.candCount(currentNo)
        return if (n > 0) "$l $n" else l
    }

    private fun renderPaneTabs(activePane: String) {
        val ctx = context
        rightSubTabRow.removeAllViews()
        for ((id, lbl) in activePanes()) {
            rightSubTabRow.addView(LawUi.pillBtn(ctx, paneLabel(id, lbl), active = activePane == id, primary = false, padH = 8f, padV = 3.5f) {
                onPaneTabTap(id)
            }.apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(11.2f))
                maxLines = 1
                tag = "pane:$id"
            })
        }
    }

    private fun renderRightPane() {
        val activePane = currentPane()
        renderPaneTabs(activePane)

        // 질문 탭은 AI 채팅(판례 옆 채팅)을 보여요
        askPinnedWrap.visibility = View.GONE
        val askOn = activePane == "ask"
        askChat.visibility = if (askOn) View.VISIBLE else View.GONE
        rightBodyScroll.visibility = if (askOn) View.GONE else View.VISIBLE
        if (askOn) bindAskChat()

        val top = rightBodyScroll.scrollY
        rightBody.removeAllViews()
        when (activePane) {
            "src" -> renderSrcPane()
            "law" -> renderStatutePane()
            "ask" -> {}
            "paper" -> renderPaperSubPane()
            else -> renderNoteCardsPane()
        }
        wireSpanTips(rightBody)
        // 다시 그려도 보던 자리를 지켜요(탭을 누를 때만 맨 위·맨 아래로 옮겨요).
        rightBodyScroll.post { rightBodyScroll.scrollTo(0, top) }
    }

    internal fun currentPaneForTest(): String = currentPane()
    internal fun paneTabLabelsForTest(): List<String> =
        (0 until rightSubTabRow.childCount).mapNotNull { (rightSubTabRow.getChildAt(it) as? TextView)?.text?.toString() }
    internal fun tapPaneTabForTest(k: String) = onPaneTabTap(k)
    internal fun applySplitForTest() = applySplitWeights()
    internal fun rightPaneWidthForTest(): Int = rightPane.layoutParams.width
    internal fun setPaperOneForTest(o: JSONObject?) { LawPaper.putOneForTest(Py.WS.replace(o?.optString("no") ?: currentNo, ""), o ?: JSONObject()); renderPaneTabs(currentPane()) }

    // ───────────────────────── AI 글 꾸미기 ─────────────────────────
    // 정리 글의 사건번호·판례 키워드·당사자 글자를 웹 판례보기와 같은 모양으로 그려요.

    /** 글자 밑에 줄을 긋는 꾸밈(한 줄·두 줄·점선·물결). 글자 색도 함께 정해요. */
    private class DecoSpan(val kind: Int, val lineColor: Int, val textColor: Int?, val dp: Float) : ReplacementSpan() {
        override fun getSize(paint: Paint, text: CharSequence, start: Int, end: Int, fm: Paint.FontMetricsInt?): Int {
            if (fm != null) paint.getFontMetricsInt(fm)
            return kotlin.math.ceil(paint.measureText(text, start, end)).toInt()
        }

        override fun draw(canvas: Canvas, text: CharSequence, start: Int, end: Int, x: Float, top: Int, y: Int, bottom: Int, paint: Paint) {
            val old = paint.color
            textColor?.let { paint.color = it }
            canvas.drawText(text, start, end, x, y.toFloat(), paint)
            paint.color = old
            val w = paint.measureText(text, start, end)
            val lp = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = lineColor; style = Paint.Style.STROKE }
            val base = y + 3f * dp
            when (kind) {
                SOLID -> { lp.strokeWidth = 1.5f * dp; canvas.drawLine(x, base, x + w, base, lp) }
                DOUBLE -> { lp.strokeWidth = 1f * dp; canvas.drawLine(x, base, x + w, base, lp); canvas.drawLine(x, base + 2.5f * dp, x + w, base + 2.5f * dp, lp) }
                DOT -> {
                    lp.strokeWidth = 1f * dp
                    lp.pathEffect = android.graphics.DashPathEffect(floatArrayOf(1f * dp, 2f * dp), 0f)
                    canvas.drawLine(x, base, x + w, base, lp)
                }
                WAVE -> {
                    lp.strokeWidth = 1f * dp
                    val path = android.graphics.Path()
                    val step = 2f * dp
                    var px = x
                    var up = true
                    path.moveTo(px, base + 1f * dp)
                    while (px < x + w) {
                        px += step
                        path.lineTo(px, if (up) base - 0.5f * dp else base + 1.5f * dp)
                        up = !up
                    }
                    canvas.drawPath(path, lp)
                }
            }
        }

        companion object { const val NONE = 0; const val SOLID = 1; const val DOUBLE = 2; const val DOT = 3; const val WAVE = 4 }
    }

    /** 읽는 법 견본: bg가 0이 아니면 글자 높이만큼 바탕(좌우 padH 여백), line이 0이 아니면 글자 바로 아래 2dp 밑줄 */
    private class SwatchSpan(val bg: Int, val padH: Float, val line: Int, val dp: Float) : ReplacementSpan() {
        override fun getSize(paint: Paint, text: CharSequence, start: Int, end: Int, fm: Paint.FontMetricsInt?): Int {
            if (fm != null) paint.getFontMetricsInt(fm)
            return kotlin.math.ceil(paint.measureText(text, start, end) + 2f * padH * dp).toInt()
        }

        override fun draw(canvas: Canvas, text: CharSequence, start: Int, end: Int, x: Float, top: Int, y: Int, bottom: Int, paint: Paint) {
            val w = paint.measureText(text, start, end) + 2f * padH * dp
            val fm = paint.fontMetrics
            if (bg != 0) canvas.drawRect(x, y + fm.ascent, x + w, y + fm.descent, Paint().apply { color = bg })
            canvas.drawText(text, start, end, x + padH * dp, y.toFloat(), paint)
            if (line != 0) canvas.drawRect(x, y + fm.descent, x + w, y + fm.descent + 2f * dp, Paint().apply { color = line })
        }
    }

    /** 당사자 글자 칩(테두리 둥근 칸 안에 甲·乙 …). 이 판례 당사자일 때만 붙여요. */
    private class PartyChipSpan(val border: Int, val fg: Int, val dp: Float) : ReplacementSpan() {
        override fun getSize(paint: Paint, text: CharSequence, start: Int, end: Int, fm: Paint.FontMetricsInt?): Int {
            if (fm != null) paint.getFontMetricsInt(fm)
            return kotlin.math.ceil(paint.measureText(text, start, end) + 2 * 5f * dp + 2 * 1.5f * dp).toInt()
        }

        override fun draw(canvas: Canvas, text: CharSequence, start: Int, end: Int, x: Float, top: Int, y: Int, bottom: Int, paint: Paint) {
            val w = paint.measureText(text, start, end)
            val fmx = paint.fontMetrics
            val bp = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.5f * dp; color = border }
            val r = android.graphics.RectF(x + 0.75f * dp, y + fmx.ascent + 0.75f * dp, x + w + 2 * 5f * dp + 2.25f * dp, y + fmx.descent - 0.75f * dp)
            canvas.drawRoundRect(r, r.height() / 2f, r.height() / 2f, bp)
            val old = paint.color
            val oldFake = paint.isFakeBoldText
            paint.color = fg
            paint.isFakeBoldText = true
            canvas.drawText(text, start, end, x + 1.5f * dp + 5f * dp, y.toFloat(), paint)
            paint.color = old
            paint.isFakeBoldText = oldFake
        }
    }

    private val PC_BORDER = intArrayOf(Color.parseColor("#378ADD"), Color.parseColor("#1D9E75"), Color.parseColor("#7F77DD"), Color.parseColor("#D85A30"), Color.parseColor("#D4537E"))
    private val PC_FG = intArrayOf(Color.parseColor("#185FA5"), Color.parseColor("#0F6E56"), Color.parseColor("#534AB7"), Color.parseColor("#993C1D"), Color.parseColor("#993556"))
    private val MUST_LINE = Color.parseColor("#7A2E0E")
    private val BAD_RED = Color.parseColor("#C0392B")
    private val BAD_NO_TIP = "법제처 판례 자료에서 이 사건번호를 찾지 못했어요. AI가 잘못 쓴 번호일 수 있어요."

    /** 답 속 사건번호(제136조, 12월3일 같은 것은 빼요) */
    private val CASE_NO_RE = Regex("(?<!\\d)(?:\\d{4}|\\d{2})(?![조항호년월일회번개명원쪽세분점])[가-힣]{1,3}\\d+")
    private val NUM_RE = Regex("\\d{2,4}[가-힣]{1,3}\\d+")
    private val WEB_NO_RE = Regex("^\\d{2,4}[가-힣]{1,3}\\d+$")    // 사건번호 모양이면 법제처에 없을 때 인터넷에서 찾아요
    private val BOLD_RE = Regex("\\*\\*(.+?)\\*\\*")
    private val JOSA = "(?:으로부터|에게서|이라고|이라는|에게|한테|으로|부터|까지|조차|보다|처럼|과의|와의|에서|이고|이며|이나|이|가|은|는|을|를|의|에|와|과|도|만|로|측)"

    /** 당사자 표기 설정대로(한글이면 甲→갑, 한 글자 한글은 한자로) */
    private fun hj(s: String): String =
        if (LawSet.partyStyle == "hangul") LawSet.formatPartyText(s) else if (s.length == 1) LawSet.partyChar(s) else s

    private fun partyIdx(a: String): Int {
        val c = a.trim()
        val i = "甲乙丙丁戊".indexOf(c)
        return if (i >= 0 && c.length == 1) i else if (c.length == 1) "갑을병정무".indexOf(c) else -1
    }

    /** 사건번호 확인 결과: 사건번호 → 법제처 판례 자료에 있음/없음 */
    private val numChk: ConcurrentHashMap<String, Boolean> get() = NUMCHK
    private val numAsked = java.util.Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())

    /** 그린 글의 사건번호를 법제처에서 찾아요. 없는 번호가 나오면 다시 그려 빨간 물결로 보여요. */
    private fun checkNumbers(nums: Collection<String>) {
        val todo = nums.filter { !numChk.containsKey(it) && numAsked.add(it) }
        if (todo.isEmpty()) return
        bg("num-check") {
            var bad = false
            for (no in todo) {
                val ok = try { LawApi.search(no).length() > 0 } catch (_: Throwable) { numAsked.remove(no); continue }
                numChk[no] = ok
                if (!ok) bad = true
            }
            if (bad) main.post { if (alive.get() && prepared != null) renderRightPane() }
        }
    }

    /** 굵게(**…**)와 사건번호. dotted면 사건번호를 파란 점선 밑줄로. 없는 번호는 빨간 물결. */
    private fun inlineAi(text: String, numRe: Regex, dotted: Boolean, nums: MutableSet<String>): SpannableStringBuilder {
        val sb = SpannableStringBuilder()
        var at = 0
        for (m in BOLD_RE.findAll(text)) {
            sb.append(text, at, m.range.first)
            val s0 = sb.length
            sb.append(m.groupValues[1])
            sb.setSpan(StyleSpan(Typeface.BOLD), s0, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            at = m.range.last + 1
        }
        sb.append(text, at, text.length)
        val d = resources.displayMetrics.density
        for (m in numRe.findAll(sb.toString())) {
            val no = m.value
            nums.add(no)
            val span = when {
                numChk[no] == false -> DecoSpan(DecoSpan.WAVE, BAD_RED, BAD_RED, d)
                dotted -> DecoSpan(DecoSpan.DOT, LawUi.ACCENT, LawUi.ACCENT, d)
                else -> null
            }
            if (span != null) sb.setSpan(span, m.range.first, m.range.last + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            if (numChk[no] == false) {
                sb.setSpan(BadNoSpan(), m.range.first, m.range.last + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                RtUi.tipSpan(sb, m.range.first, m.range.last + 1, BAD_NO_TIP)
            }
        }
        return sb
    }

    /** 법제처 판례 자료에 없는 사건번호: 누르면 알림으로 까닭을 보여요(마우스를 올리면 TipSpan 풍선말). 모양은 바꾸지 않아요. */
    private inner class BadNoSpan : android.text.style.ClickableSpan() {
        override fun onClick(widget: View) { nav.toast(BAD_NO_TIP) }
        override fun updateDrawState(ds: android.text.TextPaint) {}
    }

    /** 오른쪽 판의 글 가운데 글 속 풍선말(TipSpan: 없는 사건번호, 키워드, 링크 주소, [사실]·[법리]·[적용] 등)이 있는 글 칸에 마우스 풍선말을 붙여요. */
    private fun wireSpanTips(v: View) {
        if (v is ViewGroup) { for (i in 0 until v.childCount) wireSpanTips(v.getChildAt(i)); return }
        val tv = v as? TextView ?: return
        val sp = tv.text as? Spanned ?: return
        if (sp.getSpans(0, sp.length, TipSpan::class.java).isNotEmpty()) RtUi.attachSpanTips(tv)
    }

    /** 이 판례 당사자 글자(甲·乙 …)를 칩으로. 낱말 속 글자('정당', '돈을')는 그대로. */
    private fun chipParties(sb: SpannableStringBuilder) {
        if (!useAI()) return
        val ps = run.data["mark"]?.optJSONObject("result")?.optJSONArray("parties") ?: return
        val letters = LinkedHashSet<String>()
        for (i in 0 until ps.length()) {
            val a = LawSet.partyChar(ps.optJSONObject(i)?.optString("as"))
            if (a.length == 1 && partyIdx(a) >= 0) letters.add(a)
        }
        if (letters.isEmpty()) return
        val re = Regex("(?<![가-힣一-龥])(${letters.joinToString("|") { Regex.escape(it) }})(?=$JOSA?(?![가-힣一-龥]))")
        val d = resources.displayMetrics.density
        val s = sb.toString()
        for (m in re.findAll(s)) {
            val st = m.groups[1]!!.range.first
            if (sb.getSpans(st, st + 1, ReplacementSpan::class.java).isNotEmpty()) continue
            val i = partyIdx(m.groupValues[1]).coerceAtLeast(0)
            sb.setSpan(PartyChipSpan(PC_BORDER[i], PC_FG[i], d), st, st + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }

    /** AI가 쓴 한 줄(배경·사실·적용·검토·원심·기출 줄): 당사자 표기, 굵게, 사건번호, 당사자 칩 */
    private fun aiLine(t: String, nums: MutableSet<String>): SpannableStringBuilder {
        val sb = inlineAi(hj(t).trim(), NUM_RE, false, nums)
        chipParties(sb)
        return sb
    }

    /** 판례 키워드 모양(설정: 한 줄 밑줄·두 줄 밑줄·굵게·끔). 끔이면 아무것도 안 붙여요. */
    private fun mustDeco(sb: SpannableStringBuilder, start: Int, end: Int) {
        val d = resources.displayMetrics.density
        when (LawSet.mustStyle) {
            "off" -> return
            "bold" -> {}
            "double" -> sb.setSpan(DecoSpan(DecoSpan.DOUBLE, MUST_LINE, null, d), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            else -> sb.setSpan(DecoSpan(DecoSpan.SOLID, MUST_LINE, null, d), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        sb.setSpan(StyleSpan(Typeface.BOLD), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }

    /** 글 속 판례 키워드를 키워드 모양으로(사실·적용 요건 줄, 답안 '관련 법리' 줄) */
    private fun markMust(sb: SpannableStringBuilder) {
        if (!LawSet.must) return
        val ms = LawPrompts.mustList(if (useAI()) run.data["mark"]?.optJSONObject("result") else null).sortedByDescending { it.length }
        if (ms.isEmpty()) return
        val s = sb.toString()
        val taken = BooleanArray(s.length)
        for (kw in ms) {
            var from = 0
            while (true) {
                val i = s.indexOf(kw, from)
                if (i < 0) break
                from = i + kw.length
                if ((i until i + kw.length).any { taken[it] }) continue
                if (sb.getSpans(i, i + kw.length, ReplacementSpan::class.java).isNotEmpty()) continue
                for (j in i until i + kw.length) taken[j] = true
                mustDeco(sb, i, i + kw.length)
            }
        }
    }

    /** 글 칸 답(줄바꿈 그대로, 줄 간격 1.7): '#' 줄은 굵게, '---'는 가로줄, 굵게, 사건번호는 파란 점선 밑줄(dotted가 거짓이면 꾸밈 없음) */
    private fun mdLiteView(t: String, sizeSp: Float = 14f, dotted: Boolean = true): View {
        val ctx = context
        val nums = HashSet<String>()
        val box = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; tag = "txa" }
        val hrRe = Regex("^\\s*(?:-{3,}|\\*{3,}|_{3,})\\s*$")
        val headRe = Regex("^\\s*#{1,6}\\s+(.*)$")
        val segs = ArrayList<MutableList<String>>()
        segs.add(ArrayList())
        for (line in t.replace("\r", "").split("\n")) {
            if (hrRe.matches(line)) segs.add(ArrayList()) else segs.last().add(line)
        }
        segs.forEachIndexed { si, lines0 ->
            val lines = lines0.toMutableList()
            if (si > 0) while (lines.isNotEmpty() && lines.first().isEmpty()) lines.removeAt(0)
            if (si < segs.size - 1) while (lines.isNotEmpty() && lines.last().isEmpty()) lines.removeAt(lines.size - 1)
            val sb = SpannableStringBuilder()
            var blank = 0
            var first = true
            for (line in lines) {
                if (line.isEmpty()) { blank++; if (blank > 1) continue } else blank = 0
                if (!first) sb.append("\n")
                first = false
                val hm = headRe.find(line)
                val part = inlineAi(hj(hm?.groupValues?.get(1) ?: line), CASE_NO_RE, dotted, nums)
                if (hm != null) part.setSpan(StyleSpan(Typeface.BOLD), 0, part.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                sb.append(part)
            }
            if (si > 0) box.addView(View(ctx).apply { setBackgroundColor(LawUi.LINE) },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, LawUi.dp(ctx, 1f)).apply {
                    topMargin = LawUi.dp(ctx, 2f); bottomMargin = LawUi.dp(ctx, 2f)
                })
            if (sb.isNotEmpty()) box.addView(TextView(ctx).apply {
                LawFonts.apply(this, 400)
                text = sb
                setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(sizeSp))
                setTextColor(LawUi.TEXT)
                setLineSpacing(0f, 1.7f / 1.2f)
                setTextIsSelectable(true)
                LawUi.attachSafeLinkTap(this)
            })
        }
        checkNumbers(nums)
        return box
    }

    internal fun numCheckForTest(no: String, ok: Boolean) { numChk[no] = ok }
    internal fun aiLineForTest(t: String): CharSequence = aiLine(t, HashSet())
    internal fun mdLiteForTest(t: String): View = mdLiteView(t)

    // ───────────────────────── 1) AI 정리 탭 ─────────────────────────
    // 칸마다 접힌 한 줄(≡ · 이름 · 상태 · [하기])로 시작하고, 머리 줄을 누르면 펼쳐요. 답이 없으면 그 자리에 하는 중·기다리는 중·[하기].

    /** 흰 바탕·짙은 테두리 단추(누르는 일) */
    private fun onBtn(label: String, sizeSp: Float = 13f, padH: Float = 9f, padV: Float = 4f, onClick: () -> Unit): TextView =
        TextView(context).apply {
            LawFonts.apply(this, 400)
            text = label
            setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(sizeSp))
            setTextColor(LawUi.TEXT)
            gravity = Gravity.CENTER
            maxLines = 1
            setPadding(LawUi.dp(context, padH), LawUi.dp(context, padV), LawUi.dp(context, padH), LawUi.dp(context, padV))
            background = LawUi.roundBg(context, Color.WHITE, LawUi.STRONG_LINE, 6f)
            setOnClickListener { onClick() }
        }

    private fun citeText(t: CharSequence, sizeSp: Float = 14f): TextView = TextView(context).apply {
        LawFonts.apply(this, 400)
        text = t
        setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(sizeSp))
        setTextColor(LawUi.SUBTLE)
        setLineSpacing(LawUi.dp(context, 2f).toFloat(), 1.1f)
    }

    /** 칸마다 [○○ 다시 묻기]: 그 칸만 AI에게 다시 물어요 */
    private fun againBtn(k: String): TextView =
        TextView(context).apply {
            LawFonts.apply(this, 400)
            text = "${runName(k)} 다시 묻기"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(11f))
            setTextColor(LawUi.TEXT)
            maxLines = 1
            setPadding(LawUi.dp(context, 7f), LawUi.dp(context, 1f), LawUi.dp(context, 7f), LawUi.dp(context, 1f))
            background = LawUi.roundBg(context, Color.WHITE, LawUi.LINE, 6f)
            if (android.os.Build.VERSION.SDK_INT >= 26) tooltipText = "이 칸만 AI에게 다시 물어요"
            tag = "again:$k"
            setOnClickListener { againStage(k) }
        }

    /** 칸 맨 아래 오른쪽의 [○○ 다시 묻기] 줄 */
    private fun againRow(k: String): View = LinearLayout(context).apply {
        gravity = Gravity.END
        setPadding(0, LawUi.dp(context, 2f), 0, LawUi.dp(context, 6f))
        addView(againBtn(k))
    }

    /** 답이 비었을 때의 회색 한 줄과 [○○ 다시 묻기] */
    private fun revLine(t: String, k: String): View = LawFlowLayout(context, hGapDp = 6f, vGapDp = 4f).apply {
        setPadding(0, LawUi.dp(context, 4f), 0, LawUi.dp(context, 6f))
        addView(citeText(t, 13f))
        addView(againBtn(k))
    }

    /** 판례마다 따로 기억하는 칸 펼침: 판례 id → (칸 → 펼침) */
    private val cardOpenByCase = HashMap<String, HashMap<String, Boolean>>()
    private val cardOpenState: HashMap<String, Boolean> get() = cardOpenByCase.getOrPut(currentPid) { HashMap() }
    private fun cardOpen(k: String): Boolean = cardOpenState[k] ?: LawSet.isCardOpenDefault(k)

    private fun bgLines(r: CaseRun): List<Triple<String, String, String>> {
        val out = ArrayList<Triple<String, String, String>>()
        val seen = HashSet<String>()
        fun add(text: String, url: String, kind: String) {
            val t = text.trim()
            if (t.isEmpty()) return
            val key = t.take(40) + "|" + url
            if (!seen.add(key)) return
            out.add(Triple(t, if (Regex("^https?://").containsMatchIn(url.trim())) url.trim() else "", kind))
        }
        partSrc(r, "bg")?.optJSONObject("result")?.optJSONArray("background")?.let { a ->
            for (i in 0 until a.length()) a.optJSONObject(i)?.let { b ->
                add(b.optString("text"), b.optString("url"), when (b.optString("kind").ifEmpty { "explain" }) { "same" -> "same"; "explain" -> "explain"; else -> "similar" })
            }
        }
        if (stageOk(r, "search")) r.data["search"]?.optJSONObject("result")?.optJSONArray("items")?.let { a ->
            for (i in 0 until a.length()) a.optJSONObject(i)?.let { x ->
                add(x.optString("text"), x.optString("url"), if (x.opt("same") == false) "similar" else "same")
            }
        }
        return out
    }

    private fun firstLine(t: String): String =
        t.split("\n").map { it.replace(Regex("^#+\\s*"), "").replace("**", "").trim() }.firstOrNull { it.isNotEmpty() }.orEmpty()

    private fun xamDone(r: CaseRun, k: String): Boolean = stageOk(r, k)

    /** '다 됨' 뒤에 붙는 첫 줄 */
    private fun cardFirst(r: CaseRun, k: String): String = try {
        when {
            k == "lower" -> {
                val f = r.data["lower"]?.optJSONObject("result")?.optJSONObject("flow")
                (f?.optString("sc")?.trim()?.ifEmpty { null } ?: f?.optString("lower")?.trim()).orEmpty()
            }
            k == "bg" -> bgLines(r).firstOrNull()?.first ?: "배경 검색 결과 없음"
            k == "facts" -> {
                val g = partSrc(r, "facts")?.optJSONObject("result")?.optJSONArray("groups")?.optJSONObject(0) ?: JSONObject()
                val th = g.optString("therefore").trim()
                if (th.isNotEmpty()) "∴ $th" else {
                    val f0 = g.optJSONArray("realFacts")?.opt(0)
                    (if (f0 is JSONObject) f0.optString("text") else f0?.toString().orEmpty()).trim()
                }
            }
            k in XAM_KEYS -> {
                if (!xamDone(r, k)) "" else {
                    val d = r.data[k]!!
                    val res = d.optJSONObject("result") ?: JSONObject()
                    val j = HashMap<String, JSONObject>()
                    res.optJSONArray("exam")?.let { a -> for (i in 0 until a.length()) a.optJSONObject(i)?.let { x -> if (x.optString("id").isNotEmpty()) j[x.optString("id")] = x } }
                    val cands = d.optJSONObject("keep")?.optJSONArray("exam") ?: JSONArray()
                    var n = 0
                    for (i in 0 until cands.length()) { val c = cands.optJSONObject(i) ?: continue; if (j[c.optString("key")]?.opt("related") == true) n++ }
                    "기출 ${n}개 · 팁 ${res.optJSONArray("tips")?.length() ?: 0}개"
                }
            }
            LawPrompts.isTextJob(k) -> firstLine(if (stageOk(r, k)) r.data[k]?.optJSONObject("result")?.optString("text").orEmpty() else "")
            else -> ""
        }
    } catch (_: Throwable) { "" }

    private fun cardDone(r: CaseRun, k: String): Boolean = when {
        k == "bg" -> partOk(r, "bg") || stageOk(r, "search")
        k == "facts" -> partOk(r, k)
        else -> stageOk(r, k)
    }

    /** 칸 머리의 상태 글. c: "" | "ok" | "err" */
    internal data class CardSt(val c: String, val t: String, val go: Boolean = false)

    private fun cardState(r: CaseRun, k: String): CardSt {
        val s = r.state[k].orEmpty()
        val done = cardDone(r, k)
        if (s == "loading") return CardSt("", "쓰는 중")
        if (running(r, k)) return CardSt("", "쓰는 중 (앞 일부터)")
        if (s == "check") return CardSt("", "저장해 둔 답 찾는 중")
        if (s == "error" && !done) return CardSt("err", "실패 · ${r.err[k].orEmpty()}")
        if (done) { val f = cardFirst(r, k); return CardSt("ok", "다 됨" + if (f.isNotEmpty()) " · $f" else "") }
        if (r.jobsBusy) return CardSt("", "저장해 둔 답 찾는 중")
        if (willStart(r, k)) return CardSt("", "기다리는 중 · ${LawSet.stepOf(k)}단계")
        return CardSt("", "누를 때만", go = true)
    }

    private val XAM_KEYS = listOf("choice", "essay", "record")

    private fun renderNoteCardsPane() {
        val ctx = context
        mustItems.clear()
        if (prepared == null) { rightBody.addView(citeText("판례를 열면 여기에 정리가 나와요.")); return }
        lone?.view(ctx)?.let { rightBody.addView(it, mpWrap(8f)) }
        if (!aiOn()) { rightBody.addView(citeText("정리는 AI가 써요. 위의 [AI]에서 클로드나 코덱스를 고르면 만들어져요.")); return }
        val r = run
        if (!useAI(r)) {
            val a = aiStatus(r) ?: LawDocView.AiBar("")
            rightBody.addView(citeText(a.text).apply { tag = "noteStatus" }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = LawUi.dp(ctx, 8f)
            })
            if (a.again || a.go) rightBody.addView(onBtn(if (a.go) "판결 읽기" else "다시 묻기") { pressMark() },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = LawUi.dp(ctx, 12f) })
            // 판결 읽기를 누르기 전에도 다른 일 단추를 보여요(누르면 필요한 앞 일부터)
            if (a.go) for (k in listOf("lower", "bg", "facts", "review") + XAM_KEYS.filter { LawSet.needOn(it) }) {
                if (jobDone(r, k)) continue
                jobLineView(k, quiet = true)?.let { v ->
                    rightBody.addView(v, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = LawUi.dp(ctx, 8f) })
                }
            }
            return
        }

        val cardsContainer = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        rightBody.addView(cardsContainer, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // 놓을 자리를 알려 주는 파란 3dp 줄
        val dropGuide = View(ctx).apply {
            setBackgroundColor(LawUi.ACCENT)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, LawUi.dp(ctx, 3f)).apply {
                bottomMargin = LawUi.dp(ctx, 5f)
            }
            tag = "__drop_guide__"
        }

        for ((key, title) in LawPrompts.orderedNoteCards()) {
            val card = if (key == "kw") buildKwRow(cardsContainer, dropGuide) else buildDraggableCard(cardsContainer, dropGuide, key, title)
            cardsContainer.addView(card, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = LawUi.dp(ctx, if (key == "kw") 6f else 8f)
            })
        }
        rightBody.addView(noteFootNote(r), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = LawUi.dp(ctx, 6f)
        })
        applyMust()
    }

    /** 카드들 맨 아래 작은 회색 안내: 누가 쓴 글인지와 누르면 어디로 가는지 */
    private fun noteFootNote(r: CaseRun): TextView {
        val who = (listOf("bg", "facts", "review", "exam") + XAM_KEYS)
            .mapNotNull { k -> if (partOk(r, k)) partSrc(r, k)?.optString("provider")?.ifEmpty { null } else null }
            .distinct().joinToString("·") { LawSet.providerLabel(it) }.ifEmpty { "AI" }
        val sb = android.text.SpannableStringBuilder()
        sb.append("배경 검색·사실·적용·검토${if (AppEdition.isPublic) "" else "와 선택형·사례형·기록형"}은 ${who}가 쓴 글이에요. 맨 위 사건의 길과 ")
        val s0 = sb.length
        sb.append(" 원심 ")
        sb.setSpan(android.text.style.BackgroundColorSpan(LawUi.BG_WARN), s0, sb.length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        sb.setSpan(android.text.style.ForegroundColorSpan(LawUi.AMBER), s0, sb.length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        sb.append(" 이름표가 붙은 줄도 AI가 판결문을 읽고 쓴 글이에요. 판결문은 왼쪽 법제처 원문을 보세요. 실제 사실과 적용 줄을 누르면 왼쪽 근거 문장으로, 키워드를 누르면 그 말이 있는 곳으로 가요. AI 글의 사건번호가 법제처에 없으면 ")
        val s1 = sb.length
        sb.append("빨간 물결")
        // 견본도 없는 사건번호와 같은 빨간 글자·빨간 물결 밑줄
        sb.setSpan(DecoSpan(DecoSpan.WAVE, BAD_RED, BAD_RED, resources.displayMetrics.density), s1, sb.length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        sb.append("로 표시해요.")
        return citeText(sb, 12f).apply { tag = "noteFoot" }
    }

    private fun dragHandleView(): TextView = TextView(context).apply {
        LawFonts.apply(this, 400)
        text = "≡"
        setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(15f))
        setTextColor(LawUi.SUBTLE)
        setPadding(LawUi.dp(context, 5f), LawUi.dp(context, 2f), LawUi.dp(context, 5f), LawUi.dp(context, 2f))
        if (android.os.Build.VERSION.SDK_INT >= 26) tooltipText = "끌어서 순서 바꾸기"
        // 마우스를 올리면 연한 파랑 바탕·파란 글자(끌기를 시작하면 wireDrag가 같은 모양을 이어받아요)
        setOnHoverListener { v, ev ->
            val tv = v as TextView
            when (ev.actionMasked) {
                MotionEvent.ACTION_HOVER_ENTER, MotionEvent.ACTION_HOVER_MOVE -> if (tv.background == null) {
                    tv.background = LawUi.roundBg(tv.context, Color.parseColor("#EEF3FA"), 0, 4f)
                    tv.setTextColor(LawUi.ACCENT)
                }
                MotionEvent.ACTION_HOVER_EXIT -> {
                    tv.background = null
                    tv.setTextColor(LawUi.SUBTLE)
                }
            }
            false
        }
    }

    /** ≡를 누른 채 끌면 끄는 칸이 흐려지고 파란 테두리가 되며, 놓을 자리에 파란 줄이 생겨요. 놓으면 순서를 저장하고 다시 그려요. */
    private fun wireDrag(dragHandle: TextView, card: View, container: LinearLayout, dropGuide: View, normalBg: android.graphics.drawable.Drawable) {
        val ctx = context
        var targetInsertIdx = -1
        dragHandle.setOnTouchListener { _, ev ->
            val loc = IntArray(2)
            container.getLocationOnScreen(loc)
            val localY = ev.rawY - loc[1]
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    card.elevation = LawUi.dp(ctx, 6f).toFloat()
                    card.alpha = 0.55f
                    card.background = LawUi.roundBg(ctx, Color.parseColor("#F5F9FF"), LawUi.ACCENT, 10f)
                    dragHandle.background = LawUi.roundBg(ctx, Color.parseColor("#EEF3FA"), 0, 4f)
                    dragHandle.setTextColor(LawUi.ACCENT)
                    rightBodyScroll.requestDisallowInterceptTouchEvent(true)
                    targetInsertIdx = container.indexOfChild(card)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    (dropGuide.parent as? ViewGroup)?.removeView(dropGuide)
                    val realChildren = (0 until container.childCount).map { container.getChildAt(it) }
                    var ins = realChildren.size
                    for (i in realChildren.indices) {
                        val ch = realChildren[i]
                        if (ch === card) continue
                        if (localY < ch.top + ch.height * 0.5f) { ins = i; break }
                    }
                    targetInsertIdx = ins
                    container.addView(dropGuide, ins.coerceIn(0, container.childCount))
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    (dropGuide.parent as? ViewGroup)?.removeView(dropGuide)
                    card.elevation = 0f
                    card.alpha = 1f
                    card.background = normalBg
                    dragHandle.background = null
                    dragHandle.setTextColor(LawUi.SUBTLE)
                    rightBodyScroll.requestDisallowInterceptTouchEvent(false)
                    val curIdx = container.indexOfChild(card)
                    if (curIdx >= 0 && targetInsertIdx >= 0) {
                        val adj = if (targetInsertIdx > curIdx) targetInsertIdx - 1 else targetInsertIdx
                        val clamped = adj.coerceIn(0, container.childCount - 1)
                        if (clamped != curIdx) {
                            container.removeViewAt(curIdx)
                            container.addView(card, clamped)
                        }
                    }
                    val newOrder = (0 until container.childCount).mapNotNull {
                        val t = container.getChildAt(it).tag as? String
                        if (t != null && t != "__drop_guide__") t else null
                    }
                    if (newOrder != LawSet.order()) {
                        LawSet.setOrder(newOrder)
                        renderRightPane()
                    }
                    true
                }
                else -> false
            }
        }
    }

    /** 판례 키워드 줄: 얇은 흰 상자 한 줄(≡ · 판례 키워드 · n개 · ▸). 판례를 열 때마다 접힌 채 시작해요. */
    private fun buildKwRow(container: LinearLayout, dropGuide: View): LinearLayout {
        val ctx = context
        val ms = LawPrompts.mustList(if (useAI()) run.data["mark"]?.optJSONObject("result") else null)
        val open = cardOpenState["kw"] ?: false
        val normalBg = LawUi.roundBg(ctx, Color.WHITE, LawUi.LINE, 10f)
        val row = LinearLayout(ctx).apply {
            tag = "kw"
            orientation = LinearLayout.VERTICAL
            background = normalBg
            setPadding(LawUi.dp(ctx, 4f), LawUi.dp(ctx, 2f), LawUi.dp(ctx, 4f), LawUi.dp(ctx, 2f))
        }
        val head = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val handle = dragHandleView()
        wireDrag(handle, row, container, dropGuide, normalBg)
        head.addView(handle)
        val btn = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(LawUi.dp(ctx, 10f), LawUi.dp(ctx, 4f), LawUi.dp(ctx, 10f), LawUi.dp(ctx, 4f))
            tag = "head:kw"
            if (android.os.Build.VERSION.SDK_INT >= 26) tooltipText = if (open) "누르면 접어요" else "누르면 펼쳐요"
            setOnClickListener { cardOpenState["kw"] = !open; renderRightPane() }
        }
        btn.addView(TextView(ctx).apply {
            LawFonts.apply(this, 600)
            text = "판례 키워드"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(14f))
            setTextColor(LawUi.SUBTLE)
        })
        btn.addView(TextView(ctx).apply {
            LawFonts.apply(this, 400)
            text = "${ms.size}개"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(12.5f))
            setTextColor(LawUi.SUBTLE)
            setPadding(LawUi.dp(ctx, 6f), 0, 0, 0)
        })
        btn.addView(View(ctx), LinearLayout.LayoutParams(0, 1, 1f))
        btn.addView(TextView(ctx).apply {
            text = if (open) "▾" else "▸"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(14f))
            setTextColor(LawUi.SUBTLE)
        })
        head.addView(btn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(head)
        if (!open) return row
        val lp = { LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            leftMargin = LawUi.dp(ctx, 10f); rightMargin = LawUi.dp(ctx, 10f)
        } }
        if (ms.isEmpty()) {
            row.addView(citeText("AI가 고른 키워드가 없어요.", 11.5f).apply { setPadding(0, 0, 0, LawUi.dp(ctx, 6f)) }, lp())
            return row
        }
        val flow = LawFlowLayout(ctx, hGapDp = 5f, vGapDp = 5f).apply { tag = "mustlist" }
        for (kw in ms) {
            flow.addView(TextView(ctx).apply {
                LawFonts.apply(this, 400)
                text = kw
                setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(13f))
                setTextColor(LawUi.TEXT)
                setPadding(LawUi.dp(ctx, 7f), 0, LawUi.dp(ctx, 7f), 0)
                // 마우스를 올리거나 누르면 테두리만 파랗게
                background = android.graphics.drawable.StateListDrawable().apply {
                    val on = LawUi.roundBg(ctx, Color.WHITE, LawUi.ACCENT, 6f)
                    addState(intArrayOf(android.R.attr.state_hovered), on)
                    addState(intArrayOf(android.R.attr.state_pressed), on)
                    addState(intArrayOf(), LawUi.roundBg(ctx, Color.WHITE, LawUi.LINE, 6f))
                }
                if (android.os.Build.VERSION.SDK_INT >= 26) tooltipText = "왼쪽 판결문에서 이 말이 있는 곳으로 가요"
                setOnClickListener { jumpText(kw) }
            })
        }
        row.addView(flow, lp().apply { topMargin = LawUi.dp(ctx, 4f) })
        val note = SpannableStringBuilder("AI가 법리 원문에서 고른 말이에요. 법리 상자에 ")
        val s0 = note.length
        note.append("굵은 글씨와 밑줄")
        mustDeco(note, s0, note.length)
        note.append("로 보여요.")
        row.addView(citeText(note, 11.5f).apply { setPadding(0, LawUi.dp(ctx, 4f), 0, LawUi.dp(ctx, 6f)) }, lp())
        return row
    }

    /** 왼쪽 판결문에서 그 말이 있는 곳으로 옮겨요. */
    private fun jumpText(t: String) {
        if (!docView.jumpText(t)) nav.toast("왼쪽 판결문에서 이 말을 찾지 못했어요.")
    }

    /** 접힌 한 줄로 시작하는 정리 칸. ≡를 끌어 순서를 바꿔요. */
    private fun buildDraggableCard(container: LinearLayout, dropGuide: View, key: String, title: String): LinearLayout {
        val ctx = context
        val r = run
        val isOpen = cardOpen(key)
        val displayTitle = title
        val normalBg = LawUi.roundBg(ctx, Color.WHITE, LawUi.LINE, 10f)

        val card = LinearLayout(ctx).apply {
            tag = key
            orientation = LinearLayout.VERTICAL
            background = normalBg
        }

        val header = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(LawUi.dp(ctx, 12f), LawUi.dp(ctx, 7f), LawUi.dp(ctx, 12f), LawUi.dp(ctx, 7f))
            tag = "head:$key"
        }

        // 머리 줄 차례: ▸(펼치면 ▾) → ≡ → 이름
        header.addView(TextView(ctx).apply {
            text = if (isOpen) "▾" else "▸"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(13.5f))
            setTextColor(LawUi.SUBTLE)
            setPadding(0, 0, LawUi.dp(ctx, 8f), 0)
        })

        val dragHandle = dragHandleView()
        wireDrag(dragHandle, card, container, dropGuide, normalBg)
        header.addView(dragHandle)

        header.addView(TextView(ctx).apply {
            LawFonts.apply(this, 600)
            text = displayTitle
            setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(13.5f))
            setTextColor(LawUi.TEXT)
            maxLines = 1
            setPadding(LawUi.dp(ctx, 8f), 0, 0, 0)
        })

        kotlin.run {
            val st = cardState(r, key)
            header.addView(TextView(ctx).apply {
                LawFonts.apply(this, 400)
                text = st.t
                setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(13.5f))
                setTextColor(when (st.c) { "ok" -> LawUi.TEXT; "err" -> Color.parseColor("#C0392B"); else -> LawUi.SUBTLE })
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                setPadding(LawUi.dp(ctx, 8f), 0, 0, 0)
                if (android.os.Build.VERSION.SDK_INT >= 26) tooltipText = st.t
                tag = "nst:$key"
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            if (st.go) header.addView(onBtn(LawPrompts.goLabel(key), sizeSp = 12f, padH = 8f, padV = 0f) { goStage(key) }.apply { tag = "go:$key" },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = LawUi.dp(ctx, 8f) })
        }
        header.setOnClickListener {
            cardOpenState[key] = !isOpen
            renderRightPane()
        }
        card.addView(header)

        if (isOpen) {
            card.addView(LawUi.divider(ctx))
            val body = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(LawUi.dp(ctx, 12f), LawUi.dp(ctx, 2f), LawUi.dp(ctx, 12f), LawUi.dp(ctx, 10f))
            }
            populateCardBody(body, key)
            card.addView(body)
        }
        return card
    }

    /** 칸 본문의 상태 줄(위아래 여백 8·6) */
    private fun addJobLine(body: LinearLayout, k: String) {
        jobLineView(k)?.let { v ->
            body.addView(v, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = LawUi.dp(context, 8f); bottomMargin = LawUi.dp(context, 6f)
            })
        }
    }

    private fun populateCardBody(body: LinearLayout, key: String) {
        val ctx = context
        val r = run
        val pt = prepared?.date ?: ""
        when {
            key == "lower" -> {
                val res = if (stageOk(r, "lower")) r.data["lower"]?.optJSONObject("result") else null
                if (res == null) { addJobLine(body, "lower"); return }
                renderLowerCard(body, res)
                body.addView(againRow("lower"))
            }
            key == "bg" -> {
                if (!partOk(r, "bg") && !stageOk(r, "search")) { addJobLine(body, "bg"); return }
                if (bgLines(r).isEmpty()) { body.addView(revLine("배경 검색 결과 없음", "bg")); return }
                renderBgCard(body, partSrc(r, "bg")?.optJSONObject("result") ?: JSONObject())
                body.addView(againRow("bg"))
            }
            key == "facts" -> {
                val res = if (partOk(r, "facts")) partSrc(r, "facts")?.optJSONObject("result") else null
                if (res == null) { renderFactsPending(body); return }
                renderFactsCard(body, res)
            }
            key in XAM_KEYS -> {
                if (AppEdition.isPublic) return
                renderXam(body, key)
            }
            else -> {
                if (!stageOk(r, key)) { addJobLine(body, key); return }
                val t = r.data[key]?.optJSONObject("result")?.optString("text", "")?.trim().orEmpty()
                if (t.isNotEmpty()) body.addView(mdLiteView(t), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                else body.addView(citeText("답이 비어 있어요.", 13f).apply { setPadding(0, LawUi.dp(ctx, 4f), 0, LawUi.dp(ctx, 6f)) })
                body.addView(againRow(key))
            }
        }
    }

    internal fun cardStateForTest(k: String): CardSt = cardState(run, k)
    internal fun tapCardHeadForTest(k: String) { findViewWithTag<View>("head:$k")?.performClick() }
    internal fun isCardOpenForTest(k: String): Boolean = if (k == "kw") cardOpenState["kw"] ?: false else cardOpen(k)
    internal fun noteViewForTest(): View = rightBody

    // ───────────────────────── 원심 칸 ─────────────────────────

    /** 작은 이름표(원심: 주황, 그 밖: 회색). 글 앞에 붙여요. */
    private class LabelSpan(val label: String, val bg: Int, val border: Int, val fg: Int, val sizePx: Float, val dp: Float, val padH: Float = 5f) : ReplacementSpan() {
        private fun lp(p: Paint) = Paint(p).apply { textSize = sizePx; isFakeBoldText = false; typeface = p.typeface }
        override fun getSize(paint: Paint, text: CharSequence, start: Int, end: Int, fm: Paint.FontMetricsInt?): Int {
            if (fm != null) paint.getFontMetricsInt(fm)
            return kotlin.math.ceil(lp(paint).measureText(label) + 2 * padH * dp + 2f * dp + 5f * dp).toInt()
        }

        override fun draw(canvas: Canvas, text: CharSequence, start: Int, end: Int, x: Float, top: Int, y: Int, bottom: Int, paint: Paint) {
            val p = lp(paint)
            val w = p.measureText(label)
            val fm = p.fontMetrics
            val cy = y + (paint.fontMetrics.ascent + paint.fontMetrics.descent) / 2f - 1f * dp
            val h = (fm.descent - fm.ascent) + 0f
            val r = android.graphics.RectF(x + 0.5f * dp, cy - h / 2f, x + w + 2 * padH * dp + 1.5f * dp, cy + h / 2f)
            canvas.drawRoundRect(r, 5f * dp, 5f * dp, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = bg })
            canvas.drawRoundRect(r, 5f * dp, 5f * dp, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = border; style = Paint.Style.STROKE; strokeWidth = 1f * dp })
            p.color = fg
            canvas.drawText(label, x + 1f * dp + padH * dp, cy - (fm.ascent + fm.descent) / 2f, p)
        }
    }

    private val LT_LO_BG = Color.parseColor("#FFF1E0")
    private val LT_LO_LINE = Color.parseColor("#F0C990")
    private val LT_LO_FG = Color.parseColor("#8A4B00")
    private val OX_YES = Color.parseColor("#0F7B5C")

    /** 이름표 하나를 sb 끝에 붙여요. lo: 원심(주황) */
    private fun appendLt(sb: SpannableStringBuilder, label: String, lo: Boolean) {
        val d = resources.displayMetrics.density
        val s0 = sb.length
        sb.append("￼")
        val px = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(11f), resources.displayMetrics)
        sb.setSpan(if (lo) LabelSpan(label, LT_LO_BG, LT_LO_LINE, LT_LO_FG, px, d) else LabelSpan(label, LawUi.PANEL, LawUi.LINE, LawUi.SUBTLE, px, d),
            s0, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }

    private fun lineTv(sb: CharSequence, sizeSp: Float = 14f, lineMul: Float = 1.75f): TextView = TextView(context).apply {
        LawFonts.apply(this, 400)
        text = sb
        setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(sizeSp))
        setTextColor(LawUi.TEXT)
        setLineSpacing(0f, lineMul / 1.2f)
    }

    /** 칸 안 작은 회색 제목(h2) */
    private fun h2(sb: CharSequence): TextView = TextView(context).apply {
        LawFonts.apply(this, 600)
        text = sb
        setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(13f))
        setTextColor(LawUi.SUBTLE)
        setPadding(0, LawUi.dp(context, 14f), 0, LawUi.dp(context, 5f))
    }

    /** 흰 상자(둥근 모서리, 회색 테두리) */
    private fun whiteBox(radius: Float = 10f, padV: Float = 6f, padH: Float = 12f): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        background = LawUi.roundBg(context, Color.WHITE, LawUi.LINE, radius)
        setPadding(LawUi.dp(context, padH), LawUi.dp(context, padV), LawUi.dp(context, padH), LawUi.dp(context, padV))
    }

    private fun mpWrap(bottom: Float = 6f) = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
        bottomMargin = LawUi.dp(context, bottom)
    }

    /** 왼쪽 판결문을 그 문장 번호(p0s1 꼴)들로 옮겨요. */
    private fun jumpIds(ids: List<String>) {
        if (ids.isEmpty()) return
        if (!docView.jumpIds(ids)) nav.toast("왼쪽 판결문에서 그 문장을 찾지 못했어요.")
    }

    private fun circ(i: Int): String = if (i < CIRC.length) CIRC[i].toString() else "${i + 1}."

    private fun hostOf(u: String): String = try { (java.net.URI(u).host ?: "").removePrefix("www.").ifEmpty { "출처" } } catch (_: Throwable) { "출처" }

    /** 원심 판결문 문장(w0s1 꼴 → 원심 판결문의 p0s1) */
    private fun wText(lo: LawPrompts.PreparedCase?, id: String): String {
        val m = Regex("^w(\\d+s\\d+)$").find(id) ?: return ""
        return if (lo != null) LawPrompts.sentText(lo.reason, "p" + m.groupValues[1]) else ""
    }

    private fun lowerRes(r: CaseRun): JSONObject? = if (stageOk(r, "lower")) r.data["lower"] else null

    /** 사건의 길(당사자마다 굵은 한 줄)과 원심·대법원 판단 두 줄 */
    private fun lowerTopView(r: CaseRun, nums: MutableSet<String>): View? {
        val d = lowerRes(r) ?: return jobLineView("lower", quiet = true)
        val res = d.optJSONObject("result") ?: JSONObject()
        val box = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = LawUi.roundBg(context, Color.WHITE, LawUi.LINE, 10f)
            setPadding(LawUi.dp(context, 12f), LawUi.dp(context, 6f), LawUi.dp(context, 12f), LawUi.dp(context, 6f))
            if (android.os.Build.VERSION.SDK_INT >= 26) tooltipText = "AI가 대법원 판결문의 주문·【원심판결】란과 (법제처에 있으면) 원심 판결문을 읽고 쓴 줄이에요"
            tag = "lowerTop"
        }
        var any = false
        res.optJSONArray("path")?.let { a ->
            for (i in 0 until a.length()) {
                val p = a.optJSONObject(i) ?: continue
                val steps = ArrayList<SpannableStringBuilder>()
                p.optJSONArray("steps")?.let { sa ->
                    for (j in 0 until sa.length()) {
                        val s = sa.optJSONObject(j) ?: continue
                        if (s.optString("res").trim().isEmpty()) continue
                        steps.add(SpannableStringBuilder(s.optString("court").trim() + " ").append(aiLine(s.optString("res"), nums)))
                    }
                }
                if (steps.isEmpty()) continue
                val sb = SpannableStringBuilder()
                val who = p.optString("who").trim()
                if (who.isNotEmpty()) sb.append(aiLine(who, nums)).append(": ")
                steps.forEachIndexed { k, st -> if (k > 0) sb.append(" → "); sb.append(st) }
                box.addView(lineTv(sb, 13.5f, 1.6f).apply { LawFonts.apply(this, 600) })
                any = true
            }
        }
        val f = res.optJSONObject("flow") ?: JSONObject()
        val lw = f.optString("lower").trim()
        val sc = f.optString("sc").trim()
        if (lw.isNotEmpty()) { val sb = SpannableStringBuilder(); appendLt(sb, "원심", true); sb.append(aiLine(lw, nums)); box.addView(lineTv(sb, 13.5f, 1.6f)); any = true }
        if (sc.isNotEmpty()) { val sb = SpannableStringBuilder(); appendLt(sb, "대법원", false); sb.append(aiLine(sc, nums)); box.addView(lineTv(sb, 13.5f, 1.6f)); any = true }
        return if (any) box else null
    }

    /** 회색 한 줄(.rev) */
    private fun revTv(sb: CharSequence): TextView = TextView(context).apply {
        LawFonts.apply(this, 400)
        text = sb
        setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(13f))
        setTextColor(LawUi.SUBTLE)
        setPadding(0, LawUi.dp(context, 4f), 0, LawUi.dp(context, 6f))
        LawUi.attachSafeLinkTap(this)
    }

    /** 원심 사실: AI가 준 줄은 모두 보여요. 원심 판결문을 받았으면 줄마다 그 원문을 풍선말로. */
    private fun lowerFactsViews(r: CaseRun, body: LinearLayout, nums: MutableSet<String>) {
        val d = lowerRes(r) ?: return
        if (d.optBoolean("local", false)) return
        val m = d.optJSONObject("keep")?.optJSONObject("lower") ?: JSONObject()
        val res = d.optJSONObject("result") ?: JSONObject()
        val src = ArrayList<Pair<String, String>>()
        res.optJSONArray("sources")?.let { a ->
            for (i in 0 until a.length()) {
                val x = a.optJSONObject(i) ?: continue
                val u = x.optString("url").trim()
                if (Regex("^https?://").containsMatchIn(u)) src.add(x.optString("title").trim() to u)
            }
        }
        val srcV: View? = if (src.isEmpty()) null else {
            val sb = SpannableStringBuilder()
            appendLt(sb, "원심", true)
            sb.append("AI가 찾아 읽은 자료: ")
            src.forEachIndexed { i, (t, u) ->
                if (i > 0) sb.append(", ")
                val s0 = sb.length
                sb.append(t.ifEmpty { hostOf(u) })
                sb.setSpan(object : android.text.style.ClickableSpan() {
                    override fun onClick(widget: View) { nav.openUrlExternal(u) }
                    override fun updateDrawState(ds: android.text.TextPaint) { ds.color = LawUi.ACCENT; ds.isUnderlineText = true }
                }, s0, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                RtUi.tipSpan(sb, s0, sb.length, u)   // 마우스를 올리면 전체 주소
            }
            revTv(sb).apply { tag = "lowerSrc" }
        }
        val raw = ArrayList<Pair<String, List<String>>>()
        res.optJSONArray("facts")?.let { a ->
            for (i in 0 until a.length()) {
                val f = a.opt(i)
                val t = (if (f is JSONObject) f.optString("text") else f?.toString().orEmpty()).trim()
                if (t.isEmpty()) continue
                raw.add(t to (if (f is JSONObject) Py.strs(f.optJSONArray("ids")) else emptyList()))
            }
        }
        var where = ""
        var lo: LawPrompts.PreparedCase? = null
        var note = ""
        val status = m.optString("status")
        if (status != "ok") {
            note = when (status) {
                "nonum" -> "【원심판결】란에 사건번호가 없어 법제처에서 원심 판결문을 찾지 못했어요."
                "noline" -> "판결문에 【원심판결】란이 없어요."
                "other" -> "법제처에 원심 판결문이 없어요. 같은 번호는 다른 법원 판결만 있어요(${m.optJSONArray("others")?.optString(0).orEmpty()})."
                else -> "법제처에 원심 판결문이 없어요${m.optString("line").let { if (it.isNotEmpty()) " ($it)" else "" }}."
            }
        } else {
            val hit = m.optJSONObject("hit")
            where = if (hit != null) "${hit.optString("court")} ${hit.optString("no")}".trim() else ""
            if (r.lowerL == null) {
                if (!r.lowerWait) {
                    // 원심 판결문은 뒤에서 받아요. 받으면 다시 그려 원문을 이어요.
                    r.lowerWait = true
                    bg("lower-get") {
                        try { lowerGet(r) } catch (_: Throwable) { r.lowerFail = true }
                        main.post { if (r === run && alive.get() && currentPane() == "note") renderRightPane() }
                    }
                }
                if (r.lowerFail) note = "원심 판결문($where)을 받지 못해 원심 문장으로 이어 주지 못해요. 판례를 다시 열면 다시 받아요."
            } else lo = r.lowerLo
        }
        val noteV: View? = if (note.isEmpty()) null else revTv(SpannableStringBuilder().also { appendLt(it, "원심", true); it.append(note) }).apply { tag = "lowerNote" }
        if (raw.isEmpty()) {
            noteV?.let { body.addView(it) }
            if (lo != null) body.addView(revTv(SpannableStringBuilder().also { appendLt(it, "원심", true); it.append("원심 판결문($where)에서 더할 사실 없음") }))
            srcV?.let { body.addView(it) }
            return
        }
        val from = if (where.isNotEmpty()) "$where 판결문에서" else if (src.isNotEmpty()) "AI가 찾은 자료에서" else ""
        val title = SpannableStringBuilder("원심 사실 ")
        appendLt(title, "원심", true)
        if (from.isNotEmpty()) {
            val s0 = title.length
            title.append(from)
            title.setSpan(android.text.style.AbsoluteSizeSpan(LawUi.sp(11.5f).roundToInt(), true), s0, title.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            title.setSpan(StyleSpan(Typeface.NORMAL), s0, title.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        body.addView(h2(title))
        noteV?.let { body.addView(it) }
        val box = whiteBox().apply { tag = "lowerFacts" }
        raw.forEachIndexed { i, (t, ids) ->
            val srcText = if (lo != null) ids.map { wText(lo, it) }.filter { it.isNotBlank() }.joinToString(" ") else ""
            box.addView(factRow(circ(i), aiLine(t, nums)).apply {
                if (srcText.isNotEmpty() && android.os.Build.VERSION.SDK_INT >= 26) tooltipText = "원심 판결문: $srcText"
            })
        }
        body.addView(box, mpWrap())
        srcV?.let { body.addView(it) }
    }

    /** 번호(회색) + 글, 둘째 줄부터 번호 폭만큼 들여 써요. */
    private fun factRow(mark: String, t: CharSequence): TextView {
        val sb = SpannableStringBuilder()
        sb.append(mark)
        sb.setSpan(android.text.style.ForegroundColorSpan(LawUi.SUBTLE), 0, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        sb.append(" ")
        sb.append(t)
        val tv = lineTv(sb)
        val ind = tv.paint.measureText("$mark ").roundToInt()
        sb.setSpan(android.text.style.LeadingMarginSpan.Standard(0, ind), 0, sb.length, Spanned.SPAN_INCLUSIVE_INCLUSIVE)
        tv.text = sb
        return tv
    }

    /** 원심과 대법원(OX): 파기 판결이면 원심(X) vs 대법원(O), 상고기각이면 배척된 상고 주장(X) vs 대법원(O) */
    private fun lowerOxViews(r: CaseRun, body: LinearLayout, nums: MutableSet<String>) {
        val d = lowerRes(r) ?: return
        if (d.optBoolean("local", false)) return
        val c = r.c ?: return
        val res = d.optJSONObject("result") ?: JSONObject()
        val same = res.optJSONObject("flow")?.optBoolean("same", false) == true
        fun okIds(a: JSONArray?): List<String> = Py.strs(a).filter { Regex("^p\\d+s\\d+$").matches(it) && LawPrompts.sentText(c.reason, it).isNotBlank() }
        val pairs = ArrayList<Triple<Pair<String, List<String>>, Pair<String, List<String>>, Unit>>()
        res.optJSONArray("ox")?.let { a ->
            for (i in 0 until a.length()) {
                val p = a.optJSONObject(i) ?: continue
                val x = p.optString("x").trim()
                val o = p.optString("o").trim()
                if (x.isEmpty() || o.isEmpty()) continue
                pairs.add(Triple(x to okIds(p.optJSONArray("xIds")), o to okIds(p.optJSONArray("oIds")), Unit))
            }
        }
        if (pairs.isEmpty()) return
        body.addView(h2(if (same) "상고 주장 vs 대법원 판단 (OX)" else "원심과 대법원 (OX)"))
        val xLabel = if (same) "배척된 상고 주장" else "원심(대법원이 받아들이지 않음)"
        for ((xp, op, _) in pairs) {
            val box = whiteBox(8f, 5f, 10f).apply { tag = "oxp" }
            box.addView(oxRow(false, xLabel, true, xp.first, xp.second, nums))
            box.addView(oxRow(true, "대법원", false, op.first, op.second, nums))
            body.addView(box, mpWrap())
        }
    }

    private fun oxRow(yes: Boolean, label: String, lo: Boolean, t: String, ids: List<String>, nums: MutableSet<String>): TextView {
        val sb = SpannableStringBuilder(if (yes) "O" else "X")
        sb.setSpan(android.text.style.ForegroundColorSpan(if (yes) OX_YES else BAD_RED), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        sb.setSpan(StyleSpan(Typeface.BOLD), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        sb.append(" ")
        appendLt(sb, label, lo)
        sb.append(aiLine(t, nums))
        val tv = lineTv(sb)
        val ind = tv.paint.measureText("X ").roundToInt()
        sb.setSpan(android.text.style.LeadingMarginSpan.Standard(0, ind), 0, sb.length, Spanned.SPAN_INCLUSIVE_INCLUSIVE)
        tv.text = sb
        tv.setPadding(0, LawUi.dp(context, 2f), 0, LawUi.dp(context, 2f))
        if (ids.isNotEmpty()) {
            if (android.os.Build.VERSION.SDK_INT >= 26) tv.tooltipText = "누르면 왼쪽 판결문의 그 문장으로 가요"
            tv.background = android.graphics.drawable.StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_pressed), LawUi.roundBg(context, LawUi.PANEL, 0, 4f))
                addState(intArrayOf(android.R.attr.state_hovered), LawUi.roundBg(context, LawUi.PANEL, 0, 4f))
            }
            tv.setOnClickListener { jumpIds(ids) }
            tv.tag = "oxr:" + ids.joinToString(",")
        }
        return tv
    }

    internal fun labelsForTest(v: TextView): List<String> =
        (v.text as? Spanned)?.let { sp -> sp.getSpans(0, sp.length, LabelSpan::class.java).sortedBy { sp.getSpanStart(it) }.map { it.label } } ?: emptyList()

    /** 원심 칸 본문: 사건의 길, 원심 사실, OX, [원심 다시 묻기] */
    private fun renderLowerCard(body: LinearLayout, @Suppress("UNUSED_PARAMETER") res: JSONObject) {
        val r = run
        val nums = HashSet<String>()
        body.addView(View(context), LinearLayout.LayoutParams(1, LawUi.dp(context, 8f)))
        lowerTopView(r, nums)?.let { body.addView(it, mpWrap()) }
        lowerFactsViews(r, body, nums)
        lowerOxViews(r, body, nums)
        checkNumbers(nums)
    }

    /** 배경 검색 줄: "· 글", 비슷한 사건이면 [비슷한 보도] 딱지, 출처가 있으면 끝에 사이트 이름 링크 */
    private fun renderBgCard(body: LinearLayout, @Suppress("UNUSED_PARAMETER") res: JSONObject) {
        val nums = HashSet<String>()
        val d = resources.displayMetrics.density
        body.addView(View(context), LinearLayout.LayoutParams(1, LawUi.dp(context, 4f)))
        for ((text, url, kind) in bgLines(run)) {
            val sb = SpannableStringBuilder("· ")
            sb.append(aiLine(text, nums))
            if (kind == "similar") {
                sb.append(" ")
                val s0 = sb.length
                sb.append("\uFFFC")
                val px = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(11.5f), resources.displayMetrics)
                sb.setSpan(LabelSpan("비슷한 보도", LawUi.PANEL, LawUi.LINE, LawUi.TEXT, px, d, 7f), s0, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            if (url.isNotEmpty()) {
                // 사이트 이름 링크는 글(또는 딱지) 바로 뒤에 보통 링크 모양으로, 마우스를 올리면 전체 주소
                val s0 = sb.length
                sb.append(hostOf(url))
                sb.setSpan(object : android.text.style.ClickableSpan() {
                    override fun onClick(widget: View) { nav.openUrlExternal(url) }
                    override fun updateDrawState(ds: android.text.TextPaint) { ds.color = LawUi.ACCENT; ds.isUnderlineText = true }
                }, s0, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                RtUi.tipSpan(sb, s0, sb.length, url)
            }
            val tv = lineTv(sb)
            val ind = tv.paint.measureText("· ").roundToInt()
            sb.setSpan(android.text.style.LeadingMarginSpan.Standard(0, ind), 0, sb.length, Spanned.SPAN_INCLUSIVE_INCLUSIVE)
            tv.text = sb
            tv.tag = "bl"
            tv.setPadding(0, LawUi.dp(context, 2f), 0, LawUi.dp(context, 2f))
            LawUi.attachSafeLinkTap(tv)
            body.addView(tv)
        }
        checkNumbers(nums)
    }

    // ───────────────────────── 사실·적용·검토 칸 ─────────────────────────

    /** 글 속 단추처럼 그리는 누르는 자리(밑줄·글자색을 바꾸지 않아요) */
    private class TapSpan(val f: () -> Unit) : android.text.style.ClickableSpan() {
        override fun onClick(widget: View) { f() }
        override fun updateDrawState(ds: android.text.TextPaint) {}
    }

    /** 이름과 (甲) 글자를 색 테두리 칩으로(당사자 줄) */
    private class NameChipSpan(val name: String, val letter: String, val border: Int, val fg: Int, val dp: Float) : ReplacementSpan() {
        private fun lp(p: Paint) = Paint(p).apply { textSize = p.textSize * 0.86f; isFakeBoldText = true }
        override fun getSize(paint: Paint, text: CharSequence, start: Int, end: Int, fm: Paint.FontMetricsInt?): Int {
            if (fm != null) paint.getFontMetricsInt(fm)
            return kotlin.math.ceil(paint.measureText(name) + lp(paint).measureText("($letter)") + 2 * 6f * dp + 3f * dp + 2f * dp).toInt()
        }

        override fun draw(canvas: Canvas, text: CharSequence, start: Int, end: Int, x: Float, top: Int, y: Int, bottom: Int, paint: Paint) {
            val nw = paint.measureText(name)
            val p2 = lp(paint)
            val lw = p2.measureText("($letter)")
            val fmx = paint.fontMetrics
            val r = android.graphics.RectF(x + 0.75f * dp, y + fmx.ascent + 0.75f * dp, x + nw + lw + 2 * 6f * dp + 2.25f * dp, y + fmx.descent - 0.75f * dp)
            canvas.drawRoundRect(r, r.height() / 2f, r.height() / 2f, Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.5f * dp; color = border })
            val old = paint.color
            paint.color = LawUi.TEXT
            canvas.drawText(name, x + 1.5f * dp + 6f * dp, y.toFloat(), paint)
            paint.color = old
            p2.color = fg
            canvas.drawText("($letter)", x + 1.5f * dp + 6f * dp + nw, y.toFloat(), p2)
        }
    }

    /** 판례 키워드를 표시할 글(사실·적용 요건 줄, 답안 '관련 법리' 줄). 한 번 그릴 때 모아 두었다가 끝에 한꺼번에 찾아요. */
    private val mustItems = ArrayList<Pair<TextView, SpannableStringBuilder>>()

    private fun mustLater(tv: TextView, sb: SpannableStringBuilder) { mustItems.add(tv to sb) }

    /** 키워드마다: 글자 그대로 있는 곳 모두 → 없으면 띄어쓰기·문장부호를 빼고 → 그래도 없으면 가장 비슷한 한 곳 */
    private fun applyMust() {
        val items = ArrayList(mustItems)
        mustItems.clear()
        if (!LawSet.must || items.isEmpty()) return
        val ms = LawPrompts.mustList(if (useAI()) run.data["mark"]?.optJSONObject("result") else null)
        if (ms.isEmpty()) return
        val offs = items.map { (tv, sb) -> mustRanges[tv] ?: (0 to sb.length) }
        val texts = items.mapIndexed { i, (_, sb) -> sb.substring(offs[i].first, offs[i].second) }
        val ranges = items.map { ArrayList<IntRange>() }
        for (m in ms) {
            var any = false
            texts.forEachIndexed { i, t ->
                var at = t.indexOf(m)
                while (at >= 0) { ranges[i].add(at until at + m.length); any = true; at = t.indexOf(m, at + m.length) }
            }
            if (!any) texts.forEachIndexed { i, t -> LawPrompts.findIn(t, m, 0)?.let { ranges[i].add(it); any = true } }
            if (!any) {
                var best: Pair<Int, IntRange>? = null
                var bestS = -1.0
                texts.forEachIndexed { i, t ->
                    val r = LawPrompts.findNear(t, m) ?: return@forEachIndexed
                    val s = dice(normStr(t.substring(r)), normStr(m))
                    if (s > bestS) { bestS = s; best = i to r }
                }
                best?.let { (i, r) -> ranges[i].add(r) }
            }
        }
        items.forEachIndexed { i, (tv, sb) ->
            if (ranges[i].isEmpty()) return@forEachIndexed
            val on = BooleanArray(sb.length)
            for (r in ranges[i]) for (j in r) if (j + offs[i].first in on.indices) on[j + offs[i].first] = true
            var j = 0
            while (j < on.size) {
                if (!on[j]) { j++; continue }
                var e = j
                while (e < on.size && on[e]) e++
                // 칩·이름표처럼 그려 넣은 자리는 건너뛰어요
                var a = j
                while (a < e) {
                    var b = a
                    while (b < e && sb.getSpans(b, b + 1, ReplacementSpan::class.java).isEmpty()) b++
                    if (b > a) {
                        mustDeco(sb, a, b)
                        if (LawSet.mustStyle != "off") RtUi.tipSpan(sb, a, b, "판례 키워드 (AI가 고름)")
                    }
                    a = b + 1
                }
                j = e
            }
            tv.text = sb
        }
    }

    /** 견주기용 글: 띄어쓰기·문장부호·기호를 빼고 영문은 소문자로 */
    private fun normStr(s: String): String = buildString {
        for (ch in s) {
            if (ch.isWhitespace()) continue
            when (Character.getType(ch).toByte()) {
                Character.CONNECTOR_PUNCTUATION, Character.DASH_PUNCTUATION, Character.START_PUNCTUATION, Character.END_PUNCTUATION,
                Character.INITIAL_QUOTE_PUNCTUATION, Character.FINAL_QUOTE_PUNCTUATION, Character.OTHER_PUNCTUATION,
                Character.MATH_SYMBOL, Character.CURRENCY_SYMBOL, Character.MODIFIER_SYMBOL, Character.OTHER_SYMBOL -> continue
            }
            append(ch.lowercaseChar())
        }
    }

    private fun dice(a: String, b: String): Double {
        if (a.length < 2 || b.length < 2) return if (a == b) 1.0 else 0.0
        val want = HashMap<String, Int>()
        for (i in 0 until b.length - 1) { val g = b.substring(i, i + 2); want[g] = (want[g] ?: 0) + 1 }
        var common = 0
        for (i in 0 until a.length - 1) {
            val g = a.substring(i, i + 2)
            val n = want[g] ?: 0
            if (n > 0) { common++; want[g] = n - 1 }
        }
        return 2.0 * common / ((a.length - 1) + (b.length - 1))
    }

    /** 판결 이유에 실제로 있는 문장 번호(p3s1 꼴)만 */
    private fun okSentIds(c: LawPrompts.PreparedCase?, a: JSONArray?): List<String> =
        Py.strs(a).filter { Regex("^p\\d+s\\d+$").matches(it) && c != null && LawPrompts.sentText(c.reason, it).isNotBlank() }

    // ── [사실] 단추가 갈 곳: 판결문의 사실관계 부분 ──
    // 사실관계 구간은 AI가 준 사실 문장 번호를 먼저 쓰고, 글자 찾기는 그다음이에요.
    private val FACT_HEAD = Regex("^(사안의 개요|사안의 요지|사건의 개요|이 사건의 경과|이 사건 공소사실의 요지|이 부분 공소사실의 요지|공소사실의 요지|사실관계|기본적 사실관계|인정 사실|인정사실|기초 사실|기초사실)")
    private val FACT_STOP = Regex("^(관련 법리|관련 규정 및 법리|관련 규정과 법리|법리|대법원의 판단|판단|구체적 판단|이 사건의 해결|이 사건에 관한 판단|원심의 판단|제1심의 판단|상고이유에 대한 판단|직권판단|결론)")
    private val FACT_LEAD = Regex("(원심판결 이유에 의하면|기록에 의하면|원심이 적법하게 채택|다음과 같은 사실|사실관계는 다음과 같다|사실을 알 수 있다|사실을 인정할 수 있다)")
    private val FACT_END = Regex("(앞서 본 법리에 비추어|위 법리에 비추어|이러한 법리에 비추어|이러한 법리에 따라|위 법리와 기록에 비추어|위 사실관계에)")
    private val FACT_MARK = Regex("^(?:\\d+\\.|\\d+\\)|\\(\\d+\\)|[가-하]\\.|\\([가-하]\\)|[①-⑳])\\s*")

    private data class Sent(val id: String, val pi: Int, val text: String)

    private fun sentList(reason: String): List<Sent> {
        val out = ArrayList<Sent>()
        reason.split("\n").forEachIndexed { pi, par ->
            LawPrompts.sentRanges(par).forEachIndexed { si, r -> out.add(Sent("p${pi}s$si", pi, par.substring(r.first, r.last + 1))) }
        }
        return out
    }

    private fun isHead(t: String, re: Regex): Boolean {
        val x = t.trim()
        return x.length <= 40 && re.containsMatchIn(x.replace(FACT_MARK, "").trim())
    }

    private fun factsRange(c: LawPrompts.PreparedCase?, factIds: List<String>): List<String> {
        val l = sentList(c?.reason ?: return emptyList())
        if (l.isEmpty()) return emptyList()
        val want = factIds.toSet()
        val at = l.indices.filter { l[it].id in want }
        if (at.isNotEmpty()) return l.subList(at.min(), at.max() + 1).map { it.id }
        fun stop(t: String) = isHead(t, FACT_STOP) || isHead(t, FACT_HEAD) || FACT_END.containsMatchIn(t)
        val hi = l.indexOfFirst { isHead(it.text, FACT_HEAD) }
        if (hi >= 0) {
            var e = hi + 1
            while (e < l.size && !stop(l[e].text)) e++
            return l.subList(hi, e).map { it.id }
        }
        val li = l.indexOfFirst { FACT_LEAD.containsMatchIn(it.text) }
        if (li >= 0) {
            val p0 = l[li].pi
            var a = li
            while (a > 0 && l[a - 1].pi == p0) a--
            var e = a + 1
            while (e < l.size && l[e].pi - p0 < 6 && !stop(l[e].text)) e++
            return l.subList(a, e).map { it.id }
        }
        return emptyList()
    }

    /** 왼쪽 판결문에서 그 줄의 법리 문장(주제·단서 어구)으로 */
    private fun jumpLaw(law: String, chunk: String): Boolean = docView.jumpLaw(law, chunk)

    /** 사실·적용 칸에서 접힌 쪽(실제/변형)도 펼쳤나: 판례마다 기억해요 */
    private val otherOpenByCase = HashMap<String, Boolean>()

    private fun reviewList(r: CaseRun): List<String>? {
        val d = partSrc(r, "review") ?: return null
        val res = d.optJSONObject("result") ?: return emptyList()
        return if (stageOk(r, "review")) Py.strs(res.optJSONArray("review"))
        else res.optJSONArray("groups")?.let { a -> (0 until a.length()).map { a.optJSONObject(it)?.optString("review").orEmpty() } } ?: emptyList()
    }

    private fun varSrcGroup(r: CaseRun, g: JSONObject, gi: Int): JSONObject {
        if ((g.optJSONArray("varFacts")?.length() ?: 0) > 0) return g
        return partSrc(r, "vfacts")?.optJSONObject("result")?.optJSONArray("groups")?.optJSONObject(gi) ?: JSONObject()
    }

    private fun varHave(r: CaseRun, groups: List<JSONObject>): Boolean = groups.withIndex().any { (gi, g) ->
        val v = varSrcGroup(r, g, gi)
        (v.optJSONArray("varFacts")?.length() ?: 0) > 0 || (v.optJSONArray("varApply")?.length() ?: 0) > 0
    }

    private fun lineText(f: Any?): String = (if (f is JSONObject) f.optString("text") else if (f is String) f else "").trim()

    /** 당사자 줄: 판결 읽기에서 찾은 당사자 가운데 이 묶음에 나오는 사람을 甲·乙 차례로 */
    private fun castView(r: CaseRun, g: JSONObject, nums: MutableSet<String>): View? {
        val cast = g.opt("cast")
        val sb = SpannableStringBuilder()
        if (cast is String && cast.isNotBlank()) sb.append(aiLine(cast, nums))
        else {
            val want = (cast as? JSONArray)?.takeIf { it.length() > 0 }?.let { a -> (0 until a.length()).map { LawSet.partyChar(a.optString(it)) } }
            val ps = r.data["mark"]?.optJSONObject("result")?.optJSONArray("parties") ?: JSONArray()
            val list = (0 until ps.length()).mapNotNull { ps.optJSONObject(it) }
                .filter { it.optString("as").isNotEmpty() && it.optString("name").isNotEmpty() && (want == null || LawSet.partyChar(it.optString("as")) in want) }
                .sortedBy { partyIdx(LawSet.partyChar(it.optString("as"))) }
            val d = resources.displayMetrics.density
            list.forEachIndexed { i, p ->
                if (i > 0) sb.append(" · ")
                val s0 = sb.length
                val name = p.optString("name").trim()
                val ch = LawSet.partyChar(p.optString("as"))
                sb.append(name)
                val pi = partyIdx(ch)
                sb.setSpan(NameChipSpan(name, ch, if (pi >= 0) PC_BORDER[pi] else Color.parseColor("#888780"), if (pi >= 0) PC_FG[pi] else Color.parseColor("#5F5E5A"), d),
                    s0, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                val desc = p.optString("desc").trim()
                if (desc.isNotEmpty()) {
                    sb.append(" ")
                    val a = sb.length
                    sb.append(desc)
                    sb.setSpan(android.text.style.ForegroundColorSpan(LawUi.SUBTLE), a, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    sb.setSpan(android.text.style.AbsoluteSizeSpan(LawUi.sp(13f).roundToInt(), true), a, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
            }
        }
        if (sb.isEmpty()) return null
        return whiteBox().apply { tag = "cast"; addView(lineTv(sb)) }
    }

    /** 회색 '(없음)' */
    private fun noneLine(): TextView = citeText("(없음)").apply { setPadding(0, LawUi.dp(context, 2f), 0, LawUi.dp(context, 8f)) }

    /** 글 속 작은 단추([사실]·[법리]·[적용]) */
    private fun appendFref(sb: SpannableStringBuilder, label: String, tip: String, tag: String, tips: MutableList<String>, onTap: () -> Unit) {
        val d = resources.displayMetrics.density
        sb.append(" ")
        val s0 = sb.length
        sb.append("￼")
        val px = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(11f), resources.displayMetrics)
        sb.setSpan(LabelSpan(label, Color.WHITE, LawUi.LINE, LawUi.SUBTLE, px, d), s0, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        sb.setSpan(TapSpan(onTap), s0, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        RtUi.tipSpan(sb, s0, sb.length, tip)   // 단추에 마우스를 올리면 갈 곳 풍선말
        tips.add("$tag:$tip")
    }

    /** 적용 카드: 윗줄 번호·[주제]/[예외]·요건·[사실][법리][적용], 아랫줄 → 사실 → ○× 결과 */
    private fun applyViews(c: LawPrompts.PreparedCase?, list: JSONArray?, w: String, num: () -> Int, gap: List<String>, fids: List<String>, nums: MutableSet<String>): List<View> {
        val items = (0 until (list?.length() ?: 0)).mapNotNull { list!!.optJSONObject(it) }
            .filter { it.optString("req").isNotBlank() || it.optString("fact").isNotBlank() }
        if (items.isEmpty()) return listOf(noneLine())
        val ctx = context
        val dn = resources.displayMetrics.density
        return items.map { a ->
            val n = num()
            val isD = a.optString("kind") == "d"
            val ids = if (w == "v") emptyList() else Py.strs(a.optJSONArray("ids")).filter { Regex("^p\\d+s\\d+$").matches(it) }
            val res = a.optString("res").trim()
            val fact = a.optString("fact").trim()
            // AI가 문장 번호를 ["p1s0"]처럼 목록으로 줄 때도 있어요. 웹 판례보기처럼 쉼표로 이어 한 글로 봐요.
            val alaw = a.opt("law").let { l -> if (l is JSONArray) (0 until l.length()).joinToString(",") { l.optString(it) } else a.optString("law") }.trim()
            val achunk = a.optString("chunk").trim()
            val vlaw = if (w == "v") alaw else ""
            val vchunk = if (w == "v") achunk else ""
            val goIds = ids.ifEmpty { gap }
            val band = LawSet.hlColor(if (isD) "d" else "p")
            val bandBg = android.graphics.drawable.GradientDrawable().apply { cornerRadius = 8f * dn; setColor(band) }
            val edge = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = 8f * dn; setColor(Color.TRANSPARENT); setStroke(LawUi.dp(ctx, 1f), LawUi.LINE)
            }
            val card = object : LinearLayout(ctx) {
                private var hoverOn = false
                // 마우스가 카드 위에 있으면(안쪽 글 위에 있어도) 왼쪽 띠까지 테두리 전체가 파랑
                override fun dispatchHoverEvent(event: MotionEvent): Boolean {
                    val on = event.actionMasked != MotionEvent.ACTION_HOVER_EXIT
                    if (on != hoverOn) {
                        hoverOn = on
                        edge.setStroke(LawUi.dp(ctx, 1f), if (on) LawUi.ACCENT else LawUi.LINE)
                        bandBg.setColor(if (on) LawUi.ACCENT else band)
                    }
                    return super.dispatchHoverEvent(event)
                }
            }.apply {
                orientation = LinearLayout.VERTICAL
                val r8 = 8f * dn
                val face = android.graphics.drawable.GradientDrawable().apply {
                    cornerRadii = floatArrayOf(0f, 0f, r8, r8, r8, r8, 0f, 0f); setColor(Color.WHITE)
                }
                background = android.graphics.drawable.LayerDrawable(arrayOf(bandBg, face, edge)).apply { setLayerInset(1, LawUi.dp(ctx, 5f), LawUi.dp(ctx, 1f), LawUi.dp(ctx, 1f), LawUi.dp(ctx, 1f)) }
                setPadding(LawUi.dp(ctx, 15f), LawUi.dp(ctx, 5f), LawUi.dp(ctx, 10f), LawUi.dp(ctx, 5f))
                tag = "ap:$w"
            }
            val tips = ArrayList<String>()
            val top = SpannableStringBuilder()
            top.append(circ(n - 1))
            top.setSpan(android.text.style.ForegroundColorSpan(LawUi.ACCENT), 0, top.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            top.setSpan(StyleSpan(Typeface.BOLD), 0, top.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            top.append(" ")
            val t0 = top.length
            top.append("￼")
            val px = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(11f), resources.displayMetrics)
            top.setSpan(LabelSpan(if (isD) "예외" else "주제", band, band, LawUi.TEXT, px, dn), t0, top.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            val req = aiLine(a.optString("req"), nums)
            val r0 = top.length
            top.append(req)
            appendFref(top, "사실", if (w == "v") "이 법리를 판결이 적용한 실제 사실관계로 가요" else "왼쪽 판결문의 사실관계 부분으로 가요", "fact", tips) {
                if (fids.isNotEmpty()) jumpIds(fids) else nav.toast("이 판례에는 사실관계 부분이 따로 적혀 있지 않아요.")
            }
            if (alaw.isNotEmpty() || achunk.isNotEmpty()) appendFref(top, "법리", "왼쪽 판결문에서 이 요건이 있는 법리 문장${if (achunk.isNotEmpty()) "의 주제·단서 어구" else ""}으로 가요", "law", tips) {
                if (!jumpLaw(alaw, achunk)) nav.toast("왼쪽 판결문에서 이 줄의 법리 문장을 찾지 못했어요.")
            }
            if (goIds.isNotEmpty()) appendFref(top, "적용", if (ids.isNotEmpty()) "왼쪽 판결문에서 이 판단을 한 문장으로 가요" else "이 묶음의 법리를 판결이 실제로 적용한 자리로 가요", "apply", tips) {
                jumpIds(goIds)
            }
            val topTv = lineTv(top).apply { tag = "apTop" }
            card.addView(topTv)
            // 요건 글에만 판례 키워드 모양을 입혀요(앞 번호·딱지·뒤 단추 자리는 빼고)
            mustLaterRange(topTv, top, r0, r0 + req.length)
            val bot = SpannableStringBuilder("→ ")
            val parts = ArrayList<CharSequence>()
            if (fact.isNotEmpty()) parts.add(aiLine(fact, nums))
            val okv = a.opt("ok")
            if (okv == true || okv == false) {
                val o = SpannableStringBuilder(if (okv == true) "○" else "×")
                if (res.isNotEmpty()) o.append(" ").append(aiLine(res, nums))
                o.setSpan(android.text.style.ForegroundColorSpan(if (okv == true) OX_YES else BAD_RED), 0, o.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                o.setSpan(StyleSpan(Typeface.BOLD), 0, o.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                parts.add(o)
            } else if (res.isNotEmpty()) parts.add(aiLine(res, nums))
            parts.forEachIndexed { i, p -> if (i > 0) bot.append(" → "); bot.append(p) }
            card.addView(lineTv(bot).apply { setPadding(LawUi.dp(ctx, 14f), 0, 0, 0); tag = "apFact" })
            val cardTap: (() -> Unit)? = when {
                ids.isNotEmpty() -> ({ jumpIds(ids) })
                vlaw.isNotEmpty() || vchunk.isNotEmpty() -> ({ if (!jumpLaw(vlaw, vchunk)) nav.toast("왼쪽 판결문에서 이 줄의 법리 문장을 찾지 못했어요.") })
                else -> null
            }
            if (cardTap != null) {
                if (android.os.Build.VERSION.SDK_INT >= 26) card.tooltipText =
                    if (ids.isNotEmpty()) "누르면 왼쪽 판결문의 근거 문장으로 가요" else "누르면 왼쪽 판결문의 이 줄 법리 문장(주제·단서 어구)으로 가요"
                card.setOnClickListener { cardTap() }
            }
            // 글 속 단추를 누르면 그 단추만, 다른 자리를 누르면 카드 전체로
            for (i in 0 until card.childCount) (card.getChildAt(i) as TextView).let { tv ->
                LawUi.attachSafeLinkTap(tv)
                tv.setOnClickListener { cardTap?.invoke() }
            }
            apTips[card] = tips
            card
        }
    }

    /** 요건 글 구간만 판례 키워드 찾기에 넣어요 */
    private fun mustLaterRange(tv: TextView, whole: SpannableStringBuilder, a: Int, b: Int) {
        mustRanges[tv] = a to b
        mustLater(tv, whole)
    }
    private val mustRanges = java.util.WeakHashMap<TextView, Pair<Int, Int>>()

    /** 사실·적용 칸: 실제 사실 → 적용 → 변형 사실 → 적용 → ∴ → 검토 */
    private fun renderFactsCard(body: LinearLayout, @Suppress("UNUSED_PARAMETER") res0: JSONObject) {
        val r = run
        val c = r.c
        val nums = HashSet<String>()
        val rv = if (partOk(r, "review")) reviewList(r).orEmpty() else emptyList()
        val res = partSrc(r, "facts")?.optJSONObject("result") ?: JSONObject()
        val groups = res.optJSONArray("groups")?.let { a -> (0 until a.length()).map { a.optJSONObject(it) } } ?: emptyList()
        var apN = 0
        body.addView(View(context), LinearLayout.LayoutParams(1, LawUi.dp(context, 4f)))
        val rec = res.optString("recommend").let { if (it == "real" || it == "var") it else "" }
        val why = res.optString("recommendWhy").trim()
        if (rec.isNotEmpty()) {
            val sb = SpannableStringBuilder("AI 추천: ${if (rec == "real") "실제 사실" else "변형 사실"}")
            sb.setSpan(StyleSpan(Typeface.BOLD), 0, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            if (why.isNotEmpty()) sb.append(" — ").append(aiLine(why, nums))
            body.addView(revTv(sb).apply { tag = "factsRec" })
        }
        val nonNull = groups.filterNotNull()
        val vHave = varHave(r, nonNull)
        val first = if (LawSet.factsFirst == "ai" && rec == "var" && vHave) "var" else "real"
        val both = rec.isEmpty() && vHave
        val open = both || otherOpenByCase[r.pid] == true
        if (!both) {
            if (first == "real" && !vHave) jobLineView("vfacts") { otherOpenByCase[r.pid] = true }?.let { body.addView(it, mpWrap()) }
            else body.addView(LinearLayout(context).apply {
                setPadding(0, LawUi.dp(context, 4f), 0, LawUi.dp(context, 8f))
                addView(onBtn(if (first == "real") (if (open) "변형 사실 접기" else "변형 사실 보기") else (if (open) "실제 사실 접기" else "실제 사실 보기")) {
                    otherOpenByCase[r.pid] = otherOpenByCase[r.pid] != true
                    renderRightPane()
                }.apply { tag = "factsOther"; background = plainBtnBg() })
            })
        }
        val showR = first == "real" || open
        val showV = vHave && (first == "var" || open)
        groups.forEachIndexed { gi, g ->
            if (g == null) return@forEachIndexed
            val n = if (groups.size > 1) "${gi + 1}" else ""
            castView(r, g, nums)?.let { body.addView(it, mpWrap()) }
            val vg = varSrcGroup(r, g, gi)
            val rfArr = g.optJSONArray("realFacts")
            val rf = ArrayList<Pair<String, List<String>>>()
            for (i in 0 until (rfArr?.length() ?: 0)) {
                val f = rfArr!!.opt(i) ?: continue
                val t = lineText(f)
                if (t.isEmpty()) continue
                rf.add(t to okSentIds(c, (f as? JSONObject)?.optJSONArray("ids")))
            }
            val vf = (0 until (vg.optJSONArray("varFacts")?.length() ?: 0)).map { lineText(vg.optJSONArray("varFacts")!!.opt(it)) }.filter { it.isNotEmpty() }
            val gap = okSentIds(c, g.optJSONArray("apply"))
            val fj = factsRange(c, rf.flatMap { it.second })
            val realViews = ArrayList<View>()
            realViews.add(h2("실제 사실$n"))
            if (rf.isEmpty()) realViews.add(noneLine()) else realViews.add(whiteBox().apply {
                tag = "realFacts"
                rf.forEachIndexed { i, (t, ids) ->
                    addView(factRow(circ(i), aiLine(t, nums)).apply {
                        if (ids.isNotEmpty()) {
                            tag = "rf:" + ids.joinToString(",")
                            if (android.os.Build.VERSION.SDK_INT >= 26) tooltipText = "누르면 왼쪽 판결문의 그 문장으로 가요"
                            background = android.graphics.drawable.StateListDrawable().apply {
                                addState(intArrayOf(android.R.attr.state_pressed), LawUi.roundBg(context, LawUi.PANEL, 0, 4f))
                                addState(intArrayOf(android.R.attr.state_hovered), LawUi.roundBg(context, LawUi.PANEL, 0, 4f))
                            }
                            setOnClickListener { jumpIds(ids) }
                        }
                    })
                }
            })
            realViews.add(h2("적용$n"))
            realViews.addAll(applyViews(c, g.optJSONArray("realApply"), "r", { ++apN }, gap, fj, nums))
            val varViews = ArrayList<View>()
            varViews.add(h2("변형 사실$n"))
            if (vf.isEmpty()) varViews.add(noneLine()) else varViews.add(whiteBox().apply {
                tag = "varFacts"
                vf.forEachIndexed { i, t -> addView(factRow(circ(i), aiLine(t, nums))) }
            })
            var vn = 0
            varViews.add(h2("적용$n"))
            varViews.addAll(applyViews(c, vg.optJSONArray("varApply"), "v", { ++vn }, gap, fj, nums))
            if (stageOk(r, "vfacts") && gi == groups.size - 1) varViews.add(againRow("vfacts"))
            val order = if (first == "var") varViews + (if (showR) realViews else emptyList()) else realViews + (if (showV) varViews else emptyList())
            for (v in order) body.addView(v, if (v is LinearLayout && v.tag != null) mpWrap() else LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            val tf = g.optString("therefore").trim()
            if (tf.isNotEmpty()) body.addView(whiteBox().apply {
                tag = "ther"
                addView(lineTv(SpannableStringBuilder("∴ ").append(aiLine(tf, nums))).apply { LawFonts.apply(this, 600) })
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = LawUi.dp(context, 4f); bottomMargin = LawUi.dp(context, 6f)
            })
            val rvt = rv.getOrNull(gi)?.trim().orEmpty()
            if (rvt.isNotEmpty()) body.addView(reviewLine(rvt, nums))
        }
        body.addView(againRow("facts"))
        reviewTail(body, r, rv, true, nums)
        checkNumbers(nums)
    }

    /** 굵은 '검토' + 검토 글(회색 13) */
    private fun reviewLine(t: String, nums: MutableSet<String>): TextView {
        val sb = SpannableStringBuilder("검토")
        sb.setSpan(StyleSpan(Typeface.BOLD), 0, 2, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        sb.append(" ").append(aiLine(t, nums))
        return revTv(sb).apply { tag = "rev" }
    }

    /** 검토 줄: 답이 없으면 그 자리에 상태나 [검토하기], 있으면 [검토 다시 묻기](모두 빈 글이면 '검토 없음') */
    private fun reviewTail(body: LinearLayout, r: CaseRun, rv: List<String>, facts: Boolean, nums: MutableSet<String>) {
        if (!partOk(r, "review")) { jobLineView("review")?.let { body.addView(it, mpWrap()) }; return }
        val any = rv.any { it.isNotBlank() }
        if (!facts) rv.map { it.trim() }.filter { it.isNotEmpty() }.forEach { body.addView(reviewLine(it, nums)) }
        if (any) body.addView(againRow("review")) else body.addView(revLine("검토 없음", "review"))
    }

    /** 사실·적용 답이 아직 없을 때: 상태 줄 + 검토 */
    private fun renderFactsPending(body: LinearLayout) {
        val r = run
        val nums = HashSet<String>()
        addJobLine(body, "facts")
        reviewTail(body, r, if (partOk(r, "review")) reviewList(r).orEmpty() else emptyList(), false, nums)
        checkNumbers(nums)
    }

    internal fun factsRangeForTest(factIds: List<String>): List<String> = factsRange(run.c, factIds)
    private val apTips = java.util.WeakHashMap<View, List<String>>()
    internal fun tipsForTest(v: View): List<String> = apTips[v] ?: emptyList()
    internal fun docViewForTest(): LawDocView = docView

    /** 선택형·사례형·기록형 (개인용 전용): [답 보기]/[답안 펼치기] 기본 접힘, 개정 경고 배지, 책 쪽수 칩, ansPts 표시 */
    // ── 선택형·사례형·기록형: 관련 기출(AI가 이 판례 법리를 묻는다고 본 것만, [답 보기]) → 팁 → (사례형·기록형) 답안(처음엔 접힘) ──

    private val XAM_TYPE = mapOf("choice" to "선택형", "essay" to "사례형", "record" to "기록형")
    private val EXW = Color.parseColor("#B45309")

    /** 기출 후보와 AI 판단: cands(후보), have(기출 자료 있음), j(후보 열쇠 → AI 판단), d(저장된 답 전체) */
    private class XamSrc(val cands: List<JSONObject>, val have: Boolean, val j: Map<String, JSONObject>, val d: JSONObject)

    private fun xamSrcOf(d: JSONObject?): XamSrc? {
        d ?: return null
        val keep = d.optJSONObject("keep") ?: JSONObject()
        val ca = keep.optJSONArray("exam") ?: JSONArray()
        val ex = d.optJSONObject("result")?.optJSONArray("exam") ?: JSONArray()
        val j = HashMap<String, JSONObject>()
        for (i in 0 until ex.length()) ex.optJSONObject(i)?.let { x -> x.optString("id").takeIf { it.isNotEmpty() }?.let { j[it] = x } }
        return XamSrc((0 until ca.length()).mapNotNull { ca.optJSONObject(it) }, keep.opt("examHave") != false, j, d)
    }

    private fun xamSrc(r: CaseRun, k: String): XamSrc? = if (xamDone(r, k)) xamSrcOf(r.data[k]) else null

    /** 지문 속 조문(AI가 적은 laws): 법 이름, 조 6자리, 보일 이름 */
    private data class ExLaw(val name: String, val jo: String, val label: String)

    private fun examLaws(j: JSONObject?): List<ExLaw> {
        val out = ArrayList<ExLaw>()
        val a = j?.optJSONArray("laws") ?: return out
        for (i in 0 until a.length()) {
            val x = a.optJSONObject(i) ?: continue
            val name = x.optString("name").replace(Regex("[「」｢｣]"), "").replace(Regex("^구\\s+"), "").trim()
            val jo = Py.s(x.opt("jo")).trim().takeWhile { it.isDigit() }.toIntOrNull() ?: 0
            val ui = Py.s(x.opt("ui")).trim().takeWhile { it.isDigit() }.toIntOrNull() ?: 0
            if (name.isEmpty() || jo !in 1..9999 || ui !in 0..99) continue
            val j6 = jo.toString().padStart(4, '0') + ui.toString().padStart(2, '0')
            if (out.none { it.name == name && it.jo == j6 }) out.add(ExLaw(name, j6, "$name 제${jo}조${if (ui > 0) "의$ui" else ""}"))
        }
        return out
    }

    private fun roundOf(c: JSONObject): Int = Py.s(c.opt("round")).trim().toIntOrNull() ?: 0

    /** [답 보기]를 펼칠 때 지문 속 조문의 연혁을 받아요(받은 것은 앱이 꺼질 때까지 기억) */
    private fun loadExamLaws(r: CaseRun, x: XamSrc, ck: String) {
        val c = x.cands.firstOrNull { it.optString("key") == ck } ?: return
        val day = LawPrompts.examDay(roundOf(c)).first
        for (L in examLaws(x.j[ck])) {
            val key = "${L.name}|${L.jo}|$day"
            if (LAWCHG.containsKey(key)) continue
            LAWCHG[key] = JSONObject().put("status", "loading")
            bg("lawchange") {
                LAWCHG[key] = try { LawApi.lawChange(L.name, L.jo, day) } catch (e: Throwable) { JSONObject().put("status", "error").put("err", e.message.orEmpty()) }
                main.post { if (r === run && alive.get() && isPanelOpen() && currentPane() == "note") renderRightPane() }
            }
        }
    }

    /** [답 보기] 안 주황 줄: 시험 뒤 판례, 시험 뒤 조문 개정, 변경된 판례. 연혁을 받는 중이거나 못 받으면 회색 */
    private fun examWarn(c: JSONObject, j: JSONObject?): List<Pair<String, Boolean>> {
        val out = ArrayList<Pair<String, Boolean>>()
        val day = LawPrompts.examDay(roundOf(c)).first
        val today = java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.KOREA).format(java.util.Date())
        val ymd = prepared?.ymd.orEmpty()
        if (ymd.isNotEmpty() && ymd > day) out.add("이 판례는 시험 뒤에 나옴 → 출제 당시 정답과 다를 수 있음" to false)
        for (L in examLaws(j)) {
            val x = LAWCHG["${L.name}|${L.jo}|$day"]
            when {
                x == null || x.optString("status") == "loading" -> out.add("${L.label} 연혁 확인 중" to true)
                x.optString("status") != "ok" -> out.add("${L.label} 연혁 확인 못 함" to true)
                else -> {
                    val ch = x.optJSONArray("changes") ?: JSONArray()
                    if (ch.length() > 0) out.add("${L.label} 시험 뒤 개정(${(0 until ch.length()).joinToString(", ") { i ->
                        val ef = Py.s(ch.optJSONObject(i)?.opt("ef"))
                        "${LawPrompts.ymdStr(ef)} ${if (ef > today) "시행 예정" else "시행"}"
                    }})" to false)
                }
            }
        }
        val changed = Py.strs(j?.optJSONArray("changed")).map { it.replace(Regex("\\s"), "") }
        val ct = c.optString("text").replace(Regex("\\s"), "")
        val hit = prepared?.let { LawPrompts.overruled(it) }.orEmpty().filter { it in changed || ct.contains(it) }
        if (hit.isNotEmpty()) out.add("변경된 판례(${hit.joinToString(", ")})" to false)
        return out
    }

    private fun smallTv(t: CharSequence, sizeSp: Float, color: Int, weight: Int = 400, lineMul: Float = 1.6f): TextView = TextView(context).apply {
        LawFonts.apply(this, weight)
        text = t
        setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(sizeSp))
        setTextColor(color)
        setLineSpacing(0f, lineMul / 1.2f)
    }

    /** 켜짐 모양 단추(흰 바탕 진한 테두리), 꺼짐은 보통 단추(평소엔 글자만) */
    private fun togBtn(label: String, on: Boolean, sizeSp: Float, onClick: () -> Unit): TextView = onBtn(label, sizeSp, 9f, 3f, onClick).apply {
        background = if (on) LawUi.roundBg(context, Color.WHITE, LawUi.STRONG_LINE, 6f) else plainBtnBg()
    }

    /** 보통 단추 바탕: 평소엔 글자만, 마우스를 올리면 회색 바탕·테두리, 누르는 동안 조금 더 진한 회색 */
    private fun plainBtnBg(): android.graphics.drawable.StateListDrawable = android.graphics.drawable.StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_pressed), LawUi.roundBg(context, LawUi.RAISED, LawUi.LINE, 6f))
        addState(intArrayOf(android.R.attr.state_hovered), LawUi.roundBg(context, LawUi.PANEL, LawUi.LINE, 6f))
        addState(intArrayOf(), LawUi.roundBg(context, Color.TRANSPARENT, 0, 6f))
    }

    /** 작은 테두리 단추(.rmv) 바탕: 켜지면 흰 바탕 진한 테두리, 꺼지면 흰 바탕 옅은 테두리(마우스를 올리면 회색 바탕) */
    private fun rmvBg(on: Boolean): android.graphics.drawable.Drawable =
        if (on) LawUi.roundBg(context, Color.WHITE, LawUi.STRONG_LINE, 6f)
        else android.graphics.drawable.StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), LawUi.roundBg(context, LawUi.RAISED, LawUi.LINE, 6f))
            addState(intArrayOf(android.R.attr.state_hovered), LawUi.roundBg(context, LawUi.PANEL, LawUi.LINE, 6f))
            addState(intArrayOf(), LawUi.roundBg(context, Color.WHITE, LawUi.LINE, 6f))
        }

    /** 관련 기출 상자들. k: 어느 칸의 답인지(예전 기출 판단은 exam), type: 그 종류만 */
    private fun examRows(r: CaseRun, k: String, x: XamSrc, type: String): List<View> {
        val ctx = context
        val rows = x.cands.filter { c -> (type.isEmpty() || c.optString("type") == type) && x.j[c.optString("key")]?.opt("related") == true }
        return rows.map { c ->
            val ck = c.optString("key")
            val j = x.j[ck]!!
            val key = "$k|$ck"
            val show = key in exShow
            val why = j.optString("why").trim()
            val box = whiteBox(8f, 5f, 10f).apply { tag = "ex:$key" }
            box.addView(smallTv(LawPrompts.examHead(c), 14f, LawUi.TEXT, 600).apply { tag = "exh" })
            c.optString("stem").takeIf { it.isNotBlank() }?.let { box.addView(smallTv(it, 13f, LawUi.SUBTLE).apply { setPadding(0, LawUi.dp(ctx, 4f), 0, 0) }) }
            box.addView(smallTv(c.optString("text"), 14f, LawUi.TEXT).apply { setPadding(0, LawUi.dp(ctx, 4f), 0, 0) })
            box.addView(LinearLayout(ctx).apply {
                setPadding(0, LawUi.dp(ctx, 6f), 0, LawUi.dp(ctx, 2f))
                addView(togBtn("답 보기", show, 12.5f) {
                    if (show) exShow.remove(key) else { exShow.add(key); loadExamLaws(r, x, ck) }
                    renderRightPane()
                }.apply { tag = "exb:$key" })
            })
            if (show) {
                val a = LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    tag = "exa:$key"
                    setPadding(0, LawUi.dp(ctx, 4f), 0, 0)
                    background = object : android.graphics.drawable.Drawable() {
                        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                            style = Paint.Style.STROKE; strokeWidth = resources.displayMetrics.density; color = LawUi.LINE
                            pathEffect = android.graphics.DashPathEffect(floatArrayOf(3f * resources.displayMetrics.density, 2f * resources.displayMetrics.density), 0f)
                        }
                        override fun draw(cv: Canvas) { cv.drawLine(bounds.left.toFloat(), bounds.top + p.strokeWidth / 2f, bounds.right.toFloat(), bounds.top + p.strokeWidth / 2f, p) }
                        override fun setAlpha(alpha: Int) {}
                        override fun setColorFilter(cf: android.graphics.ColorFilter?) {}
                        @Deprecated("Deprecated in Java") override fun getOpacity(): Int = android.graphics.PixelFormat.TRANSLUCENT
                    }
                }
                for ((t, g) in examWarn(c, j)) a.addView(smallTv(t, 12f, if (g) LawUi.SUBTLE else EXW, 400, 1.55f).apply { tag = if (g) "exw.g" else "exw" })
                val lines = ArrayList<String>()
                val ox = j.optString("ox")
                if (c.optString("type") == "선택형" && (ox == "맞음" || ox == "틀림")) {
                    if (j.has("now")) {
                        val now = Py.s(j.opt("now")).trim().ifEmpty { "확인 못 함" }
                        val nw = j.optString("nowWhy").trim()
                        lines.add("출제 당시 정답(AI 판단): $ox")
                        if (why.isNotEmpty()) lines.add("근거: $why")
                        lines.add("지금 기준(AI 판단): $now")
                        if (nw.isNotEmpty()) lines.add("이유: $nw")
                    } else {
                        lines.add("AI 판단: $ox")
                        if (why.isNotEmpty()) lines.add("근거: $why")
                    }
                } else lines.add("AI 판단: ${why.ifEmpty { "이 판례 법리를 물음" }}")
                c.optString("answer").takeIf { it.isNotBlank() }?.let { lines.add("법무부 정답(출제 당시): $it") }
                for (t in lines) a.addView(smallTv(t, 13f, LawUi.TEXT))
                box.addView(a, mpWrap(0f).apply { topMargin = LawUi.dp(ctx, 4f) })
            }
            box.layoutParams = mpWrap(6f)
            box
        }
    }

    /** 회색 굵은 작은 제목(선택형 팁, 사례형 답안 …) */
    private fun xsub(t: String): TextView = smallTv(t, 12.5f, LawUi.SUBTLE, 600, 1.4f).apply {
        setPadding(0, LawUi.dp(context, 8f), 0, LawUi.dp(context, 4f))
        tag = "xsub"
    }

    /** 글 속 [법리]: 그 팁의 법리 문장으로 */
    private fun appendLawBtn(sb: SpannableStringBuilder, ids: List<String>) {
        if (ids.isEmpty()) return
        appendFref(sb, "법리", "왼쪽 판결문의 그 법리 문장으로 가요", "law", ArrayList()) { jumpIds(ids) }
    }

    private fun tapLine(sb: SpannableStringBuilder, hasBtn: Boolean): TextView = lineTv(sb).apply {
        if (hasBtn) {
            // 풍선말은 줄 전체가 아니라 [법리] 단추에만(appendFref의 TipSpan)
            LawUi.attachSafeLinkTap(this)
            setOnClickListener { }
        }
    }

    /** 책 쟁점 칩: AI가 고른 쟁점 가운데 서버가 넘긴 것만 '책 PDF n~m쪽'. 없으면 '책에는 없음' */
    private fun bookChips(keep: JSONObject, ids: JSONArray?): View {
        val ctx = context
        val all = keep.optJSONArray("book") ?: JSONArray()
        val K = (0 until all.length()).mapNotNull { all.optJSONObject(it) }.filter { it.optString("id").isNotEmpty() }
        val many = K.map { it.optString("book") }.toSet().size > 1
        val pick = Py.strs(ids).distinct().mapNotNull { id -> K.firstOrNull { it.optString("id") == id } }
        fun chip(t: String, tip: String, no: Boolean) = TextView(ctx).apply {
            LawFonts.apply(this, 400)
            text = t
            setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(11.5f))
            setTextColor(if (no) LawUi.SUBTLE else LawUi.ACCENT)
            background = LawUi.roundBg(ctx, Color.WHITE, if (no) LawUi.LINE else LawUi.ACCENT, 5f)
            setPadding(LawUi.dp(ctx, 6f), 0, LawUi.dp(ctx, 6f), 0)
            if (android.os.Build.VERSION.SDK_INT >= 26) tooltipText = tip
            tag = if (no) "bkc.no" else "bkc"
        }
        return LawFlowLayout(ctx, hGapDp = 4f, vGapDp = 2f).apply {
            setPadding(0, LawUi.dp(ctx, 2f), 0, 0)
            if (pick.isEmpty()) addView(chip("책에는 없음", if (keep.opt("bookHave") == false) "기록형 책 쟁점 목록을 아직 만들지 않았어요." else "기록형 책 쟁점 목록에서 이 법리와 맞는 쟁점을 찾지 못했어요.", true))
            for (x in pick) {
                val pa = x.optJSONArray("pages") ?: JSONArray()
                val p = (0 until pa.length()).map { Py.s(pa.opt(it)).toDoubleOrNull()?.toInt() ?: 0 }.filter { it > 0 }
                val pg = if (p.isEmpty()) "" else if (p.size < 2 || p[0] == p[1]) " ${p[0]}쪽" else " ${p[0]}~${p[1]}쪽"
                val slot = x.optString("slot")
                addView(chip("${if (many) x.optString("book").ifEmpty { "책" } else "책"} PDF$pg", "${x.optString("book")} · ${x.optString("name")}${if (slot.isNotEmpty()) " · $slot" else ""}", false))
            }
        }
    }

    /** 팁: 선택형·사례형은 한 상자에 한 줄씩, 기록형은 팁마다 상자(무엇·기록에서·답안 자리·답안에는·놓치기 쉬운 것·책 쪽) */
    private fun xamTips(body: LinearLayout, k: String, res: JSONObject, keep: JSONObject, old: Boolean, nums: MutableSet<String>) {
        val T = XAM_TYPE[k].orEmpty()
        val reason = prepared?.reason.orEmpty()
        val ta = res.optJSONArray("tips") ?: JSONArray()
        val tips = (0 until ta.length()).mapNotNull { ta.optJSONObject(it) }
        fun ids(t: JSONObject) = Py.strs(t.optJSONArray("law")).filter { Regex("^p\\d+s\\d+$").matches(it) && LawPrompts.sentText(reason, it).isNotBlank() }
        body.addView(xsub("${if (old) "예전 " else ""}$T 팁"))
        if (tips.isEmpty()) { body.addView(revTv("AI가 이 판례에는 ${T}에서 따로 볼 팁이 없다고 봤어요.").apply { tag = "tipNone" }); return }
        if (k == "record") {
            for (t in tips) {
                val L = ids(t)
                val box = whiteBox().apply { tag = "rtip" }
                val what = t.optString("what").trim()
                if (what.isNotEmpty() || L.isNotEmpty()) {
                    val sb = aiLine(what.ifEmpty { "법리" }, nums)
                    sb.setSpan(StyleSpan(Typeface.BOLD), 0, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    appendLawBtn(sb, L)
                    box.addView(tapLine(sb, L.isNotEmpty()))
                }
                fun ln(lab: String, v: String) {
                    val x = v.trim()
                    if (x.isEmpty()) return
                    val sb = SpannableStringBuilder(lab)
                    sb.setSpan(StyleSpan(Typeface.BOLD), 0, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    sb.append(" ").append(aiLine(x, nums))
                    box.addView(lineTv(sb))
                }
                ln("기록에서", t.optString("where"))
                t.optString("slot").trim().takeIf { it.isNotEmpty() }?.let { slot ->
                    val sb = SpannableStringBuilder("답안 자리")
                    sb.setSpan(StyleSpan(Typeface.BOLD), 0, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    sb.append(" ")
                    appendTag(sb, slot, "")
                    box.addView(lineTv(sb).apply { tag = "slot" })
                }
                ln("답안에는", t.optString("answer"))
                ln("놓치기 쉬운 것", t.optString("miss"))
                box.addView(bookChips(keep, t.optJSONArray("book")))
                body.addView(box, mpWrap(8f))
            }
            return
        }
        val box = whiteBox().apply { tag = "tips" }
        for (t in tips) {
            val x = t.optString("text").trim()
            if (x.isEmpty()) continue
            val L = ids(t)
            val sb = aiLine(x, nums)
            appendLawBtn(sb, L)
            val tv = factRow("·", sb)
            if (L.isNotEmpty()) {
                LawUi.attachSafeLinkTap(tv)
                tv.setOnClickListener { }
            }
            box.addView(tv)
        }
        body.addView(box, mpWrap(6f))
    }

    /** 답안 줄: 당사자 표기, **굵게**, ⟦판결문 밖 내용⟧은 'AI 설명' 딱지와 회색 글, 사건번호 확인 */
    private fun ansLine(t: String, nums: MutableSet<String>): SpannableStringBuilder {
        val src = hj(t.trim())
        val sb = SpannableStringBuilder()
        var at = 0
        val d = resources.displayMetrics.density
        val px = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(10.5f), resources.displayMetrics)
        for (m in Regex("⟦([\\s\\S]*?)⟧").findAll(src)) {
            sb.append(inlineAi(src.substring(at, m.range.first), CASE_NO_RE, false, nums))
            val s0 = sb.length
            sb.append("￼")
            sb.setSpan(LabelSpan("AI 설명", LawUi.PANEL, LawUi.LINE, LawUi.SUBTLE, px, d, 4f), s0, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            sb.append(" ")
            val s1 = sb.length
            sb.append(inlineAi(m.groupValues[1], CASE_NO_RE, false, nums))
            sb.setSpan(android.text.style.ForegroundColorSpan(LawUi.SUBTLE), s1, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            at = m.range.last + 1
        }
        sb.append(inlineAi(src.substring(at), CASE_NO_RE, false, nums))
        chipParties(sb)
        return sb
    }

    /** 이 판례를 답안 방식으로 쓴 것: 사례형은 사례·물음(배점)·답안, 기록형은 목차와 글. 처음엔 접혀 있어요. */
    private fun xamWrite(body: LinearLayout, k: String, d: JSONObject, old: Boolean, nums: MutableSet<String>) {
        val ctx = context
        val R = d.optJSONObject("result") ?: JSONObject()
        fun list(v: Any?): List<String> = when (v) {
            is JSONArray -> (0 until v.length()).map { Py.s(v.opt(it)).trim() }
            null, JSONObject.NULL -> emptyList()
            else -> listOf(Py.s(v).trim())
        }.filter { it.isNotEmpty() }
        val raw = if (k == "essay") R.optJSONArray("answer") else R.optJSONArray("write")
        val secs = (0 until (raw?.length() ?: 0)).mapNotNull { raw!!.optJSONObject(it) }
        val prob = list(R.opt("problem"))
        if (secs.isEmpty() && prob.isEmpty()) {
            if (k == "record" && !old) body.addView(revTv("AI가 이 판례 부분은 기록형 답안에서 따로 쓸 일이 없다고 봤어요.").apply { tag = "writeNone" })
            return
        }
        val ok = k + if (old) "old" else ""
        val open = ok in xOpen
        val doc = R.optString("doc").trim()
        body.addView(LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, LawUi.dp(ctx, 6f))
            addView(smallTv("${if (old) "예전 " else ""}${if (k == "essay") "사례형 답안" else "기록형 답안"}${if (doc.isNotEmpty()) " ($doc)" else ""}", 12.5f, LawUi.SUBTLE, 600, 1.4f).apply { tag = "ansTitle" })
            addView(togBtn(if (open) "접기" else "펼치기", !open, 13f) {
                if (open) xOpen.remove(ok) else xOpen.add(ok)
                renderRightPane()
            }.apply { tag = "xopen:$ok" }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = LawUi.dp(ctx, 4f) })
        })
        if (!open) return
        if (k == "essay") {
            val pts = Py.s(d.optJSONObject("keep")?.opt("pts")).trim()
            val box = whiteBox(10f, 8f, 12f).apply { tag = "ans:case" }
            box.addView(smallTv("사례", 14f, LawUi.TEXT, 700).apply { setPadding(0, 0, 0, LawUi.dp(ctx, 2f)) })
            for (x in prob) box.addView(lineTv(ansLine(x, nums)).apply { setPadding(0, 0, 0, LawUi.dp(ctx, 4f)) })
            R.optString("question").trim().takeIf { it.isNotEmpty() }?.let { q ->
                val sb = ansLine(q, nums)
                if (pts.isNotEmpty()) sb.append(" (${pts}점)")
                sb.setSpan(StyleSpan(Typeface.BOLD), 0, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                box.addView(lineTv(sb).apply { tag = "anq"; setPadding(0, LawUi.dp(ctx, 6f), 0, LawUi.dp(ctx, 2f)) })
            }
            body.addView(box, mpWrap(8f))
        }
        if (secs.isNotEmpty()) {
            val box = whiteBox(10f, 8f, 12f).apply { tag = "ans" }
            secs.forEachIndexed { i, sec ->
                val title = sec.optString("title").trim()
                val law = sec.opt("law") == true || Regex("관련\\s*법리").containsMatchIn(title)
                box.addView(smallTv(title, 14f, LawUi.TEXT, 700, 1.4f).apply {
                    setPadding(0, LawUi.dp(ctx, if (i == 0) 2f else 10f), 0, LawUi.dp(ctx, 4f))
                    tag = "h4"
                })
                for (x in list(sec.opt("lines"))) {
                    val sb = ansLine(x, nums)
                    val tv = lineTv(sb).apply { setPadding(0, 0, 0, LawUi.dp(ctx, 5f)); tag = if (law) "anlaw" else "anl" }
                    if (law) mustLater(tv, sb)
                    box.addView(tv)
                }
            }
            body.addView(box, mpWrap(8f))
        }
        val prov = d.optString("provider")
        val sb = SpannableStringBuilder("답안은 ${if (prov.isEmpty()) "AI" else LawSet.providerLabel(prov)}가 쓴 글이에요. ")
        val s0 = sb.length
        sb.append("￼")
        sb.setSpan(LabelSpan("AI 설명", LawUi.PANEL, LawUi.LINE, LawUi.SUBTLE, TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(10.5f), resources.displayMetrics), resources.displayMetrics.density, 4f), s0, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        sb.append("은 판결문에 없는 내용이라고 AI가 표시한 부분이에요.")
        body.addView(citeText(sb, 12f).apply { tag = "ansNote"; setPadding(0, LawUi.dp(ctx, 2f), 0, LawUi.dp(ctx, 8f)) })
    }

    /** 예전 답: 기출 판단은 종류대로 그 칸에, 답안은 사례형에, 기록형 팁은 기록형에 */
    private fun xamOld(body: LinearLayout, r: CaseRun, k: String, nums: MutableSet<String>) {
        val E = if (partOk(r, "exam")) xamSrcOf(partSrc(r, "exam")) else null
        if (E != null) {
            val rows = examRows(r, "exam", E, XAM_TYPE[k].orEmpty())
            if (rows.isNotEmpty()) { body.addView(xsub("예전 기출 판단")); rows.forEach { body.addView(it) } }
        }
        if (k == "essay" && useAI(r) && stageOk(r, "answer")) r.data["answer"]?.let { xamWrite(body, "essay", it, true, nums) }
        if (k == "record" && useAI(r) && stageOk(r, "rtip")) r.data["rtip"]?.let { d ->
            xamTips(body, "record", d.optJSONObject("result") ?: JSONObject(), d.optJSONObject("keep") ?: JSONObject(), true, nums)
        }
    }

    /** 칸 맨 위: 기출 범위 안내와 (사례형) [배점·AI ▾], 펼치면 배점 칸과 사례형 AI 고르기 */
    private fun xamHead(body: LinearLayout, k: String, x: XamSrc?) {
        val ctx = context
        val note = if (x == null || x.have) "지금은 형사법 기출(1-15회)만 있어요" else ""
        if (note.isEmpty() && k != "essay") return
        body.addView(LawFlowLayout(ctx, hGapDp = 6f, vGapDp = 4f).apply {
            setPadding(0, LawUi.dp(ctx, 6f), 0, LawUi.dp(ctx, 2f))
            if (note.isNotEmpty()) addView(smallTv(note, 11.5f, LawUi.SUBTLE, 400, 1.4f).apply { tag = "exnote" })
            // 작은 테두리 단추: 글자 11, 안쪽 여백 위아래 1·좌우 7
            if (k == "essay") addView(onBtn("배점·AI ▾", 11f, 7f, 1f) {
                ansOpt = !ansOpt
                if (ansOpt) akNeedModels()
                renderRightPane()
            }.apply {
                background = rmvBg(ansOpt)
                tag = "ansMore"
                if (android.os.Build.VERSION.SDK_INT >= 26) tooltipText = "사례형 답안의 배점, 사례형에 쓸 AI·모델·추론 수준"
            })
        })
        if (k != "essay" || !ansOpt) return
        val box = whiteBox(8f, 6f, 8f).apply { tag = "aopt" }
        val row = LawFlowLayout(ctx, hGapDp = 6f, vGapDp = 2f).apply { setPadding(0, LawUi.dp(ctx, 2f), 0, LawUi.dp(ctx, 2f)) }
        row.addView(smallTv("배점", 12.5f, LawUi.SUBTLE, 400, 1.4f))
        row.addView(EditText(ctx).apply {
            LawFonts.apply(this, 400)
            tag = "ansPts"
            setText(LawSet.ansPts.toString())
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            setSingleLine(true)
            imeOptions = EditorInfo.IME_ACTION_DONE
            setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(12.5f))
            setTextColor(LawUi.TEXT)
            background = LawUi.roundBg(ctx, LawUi.PANEL, LawUi.LINE, 6f)
            setPadding(LawUi.dp(ctx, 5f), LawUi.dp(ctx, 2f), LawUi.dp(ctx, 5f), LawUi.dp(ctx, 2f))
            minWidth = LawUi.dp(ctx, 58f)
            val commit = {
                val v0 = text.toString().trim().toDoubleOrNull()?.let { Math.round(it).toInt() }
                val v = (if (v0 == null || v0 < 1) LawSet.ansPts else v0).coerceIn(1, 100)
                if (text.toString() != v.toString()) setText(v.toString())
                if (v != LawSet.ansPts) { LawSet.ansPts = v; LawSet.save() }
            }
            setOnEditorActionListener { _, _, _ -> commit(); clearFocus(); true }
            setOnFocusChangeListener { _, has -> if (!has) commit() }
        })
        row.addView(smallTv("점", 12.5f, LawUi.SUBTLE, 400, 1.4f))
        row.addView(smallTv("사례형 답안 분량이 배점에 맞춰져요. 바꾼 배점은 다음에 사례형을 만들 때부터 써요.", 11f, LawUi.SUBTLE, 400, 1.4f))
        box.addView(row)
        box.addView(akCfgPanel("ans").apply { background = null; setPadding(0, 0, 0, 0) })
        body.addView(box, mpWrap(6f))
    }

    /** 선택형·사례형·기록형 칸 */
    private fun renderXam(body: LinearLayout, k: String) {
        val r = run
        val x = xamSrc(r, k)
        val nums = HashSet<String>()
        xamHead(body, k, x)
        if (x == null) {
            addJobLine(body, k)
            val rd = r.round
            if (!(rd != null && k in rd.redo && k !in rd.fin)) xamOld(body, r, k, nums)
            checkNumbers(nums)
            return
        }
        val T = XAM_TYPE[k].orEmpty()
        if (!x.have) body.addView(citeText("기출 자료 없음", 13f).apply { tag = "exNone"; setPadding(0, LawUi.dp(context, 2f), 0, LawUi.dp(context, 8f)) })
        else {
            val rows = examRows(r, k, x, "")
            if (rows.isEmpty()) body.addView(citeText("이 판례 키워드로 찾은 $T 기출 없음", 13f).apply { tag = "exNone"; setPadding(0, LawUi.dp(context, 2f), 0, LawUi.dp(context, 8f)) })
            else rows.forEach { body.addView(it) }
        }
        xamTips(body, k, x.d.optJSONObject("result") ?: JSONObject(), x.d.optJSONObject("keep") ?: JSONObject(), false, nums)
        if (k != "choice") xamWrite(body, k, x.d, false, nums)
        body.addView(againRow(k))
        checkNumbers(nums)
    }

    internal fun setLawChangeForTest(key: String, v: JSONObject) { LAWCHG[key] = v }

    // ───────────────────────── 2) 참조된 판례 (src) 서브탭 ─────────────────────────

    private val SRC_COLORS = intArrayOf(Color.parseColor("#3182F6"), Color.parseColor("#0F9D76"), Color.parseColor("#9B59D0"))
    private val SRC_KIND = mapOf("copy" to "그대로 옮김", "edit" to "고쳐 씀", "none" to "앞선 판례에서 못 찾음")
    private val NUM_IN = Regex("\\d{2,4}[가-힣]{1,3}\\d+")

    /** 법리 문장 하나의 출처: 종류(copy·edit·none), 출처 판례, 달라진 구절 */
    private data class SrcSent(val id: String, val kind: String, val from: String, val diff: List<String>)

    /** 판결 읽기 답의 법리 문장마다 참조 답(src)의 종류를 붙여요. 답에 없는 문장은 '못 찾음' */
    private fun srcSents(r: CaseRun): List<SrcSent> {
        val c = r.c ?: return emptyList()
        val law = Py.strs(r.data["mark"]?.optJSONObject("result")?.optJSONArray("law")).filter { LawPrompts.sentText(c.reason, it).isNotBlank() }
        val src = HashMap<String, JSONObject>()
        refsRes(r)?.optJSONArray("src")?.let { a -> for (i in 0 until a.length()) a.optJSONObject(i)?.let { x -> x.optString("id").takeIf { it.isNotEmpty() }?.let { src[it] = x } } }
        return law.map { id ->
            val s = src[id] ?: JSONObject()
            val kind = s.optString("kind").let { if (it in SRC_KIND) it else "none" }
            SrcSent(id, kind, if (kind == "none") "" else s.optString("case").replace(Regex("\\s"), ""),
                Py.strs(s.optJSONArray("diff")).map { it.trim() }.filter { it.isNotEmpty() })
        }
    }

    /** 출처 판례마다 색 하나(나온 차례대로 파랑·초록·보라를 돌려 씀) */
    private fun srcColorOf(list: List<SrcSent>, no: String): Int {
        val nos = LinkedHashSet<String>()
        for (s in list) if (s.from.isNotEmpty()) nos.add(s.from)
        val i = nos.indexOf(no)
        return SRC_COLORS[if (i < 0) 0 else i % SRC_COLORS.size]
    }

    private fun emptyP(t: String): TextView = citeText(t, 13f).apply { setPadding(0, LawUi.dp(context, 2f), 0, LawUi.dp(context, 8f)); tag = "srcEmpty" }

    /** 왼쪽 색 띠(4dp)를 두른 흰 상자 */
    private fun bandBox(color: Int): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        val r10 = 10f * resources.displayMetrics.density
        val band = android.graphics.drawable.GradientDrawable().apply { cornerRadius = r10; setColor(color) }
        val face = android.graphics.drawable.GradientDrawable().apply { cornerRadii = floatArrayOf(0f, 0f, r10, r10, r10, r10, 0f, 0f); setColor(Color.WHITE) }
        val edge = android.graphics.drawable.GradientDrawable().apply { cornerRadius = r10; setColor(Color.TRANSPARENT); setStroke(LawUi.dp(context, 1f), LawUi.LINE) }
        background = android.graphics.drawable.LayerDrawable(arrayOf(band, face, edge)).apply { setLayerInset(1, LawUi.dp(context, 4f), LawUi.dp(context, 1f), LawUi.dp(context, 1f), LawUi.dp(context, 1f)) }
        setPadding(LawUi.dp(context, 16f), LawUi.dp(context, 10f), LawUi.dp(context, 12f), LawUi.dp(context, 10f))
    }

    /** 상자 머리: [번호 열기] 법원 날짜 … */
    private fun srcHead(no: String, tail: String): View = LawFlowLayout(context, hGapDp = 6f, vGapDp = 4f).apply {
        if (no.isNotEmpty()) addView(onBtn("$no 열기", 12.5f, 6f, 1f) { nav.openCase(no, "", false) }.apply { tag = "open:$no" })
        if (tail.isNotEmpty()) addView(citeText(tail, 12.5f))
    }

    private fun whenTv(t: String): TextView = citeText(t, 12f).apply { setPadding(0, LawUi.dp(context, 6f), 0, LawUi.dp(context, 2f)) }

    private fun refsGoViews(nos: List<String>) {
        val r = run
        if (running(r, "refs") || willStart(r, "refs")) rightBody.addView(emptyP("참조된 판례는 차례가 오면 AI가 봐요."))
        rightBody.addView(LinearLayout(context).apply {
            setPadding(0, 0, 0, LawUi.dp(context, 6f))
            addView(onBtn("참조된 판례 보기") { goStage("refs") }.apply { tag = "refsGo"; background = LawUi.roundBg(context, Color.WHITE, LawUi.STRONG_LINE, 6f) })
        })
        rightBody.addView(emptyP("[참조된 판례 보기]를 누르면 AI가 봐요. 참조판례 ${nos.size}건을 받아 무엇을 어떻게 가져왔는지 설명해요."))
    }

    /** 참조된 판례 탭: 출처 거르기, 고른 법리 문장의 출처, 참조판례별 설명 */
    private fun renderSrcPane() {
        val r = run
        val c = r.c
        val nos = c?.let { LawPrompts.citedNumbers(it) } ?: emptyList()
        if (!useAI(r)) {
            if (markTapIdle(r) && nos.isNotEmpty()) refsGoViews(nos)
            else rightBody.addView(emptyP("판결 읽기가 끝나면 법리 문장을 눌러 어느 판례에서 왔는지 볼 수 있어요."))
            return
        }
        if (nos.isEmpty()) { rightBody.addView(emptyP("이 판결문에는 참조로 적은 판례가 없어요.")); return }
        if (!refsOk(r)) {
            when (r.state["refs"]) {
                "loading" -> { rightBody.addView(emptyP("참조판례 ${nos.size}건을 받고 AI가 보는 중이에요(1~3분쯤).")); return }
                "check" -> { rightBody.addView(emptyP("저장해 둔 참조된 판례를 찾는 중이에요.")); return }
                "error" -> rightBody.addView(emptyP("받지 못했어요: ${r.err["refs"].orEmpty()}"))
            }
            refsGoViews(nos)
            return
        }
        val list = srcSents(r)
        // 출처 거르기: 판례 참조 표시가 켜져 있을 때만
        if (LawSet.showSrc) {
            val cnt = mapOf("all" to list.size, "copy" to list.count { it.kind == "copy" }, "edit" to list.count { it.kind == "edit" }, "none" to list.count { it.kind == "none" })
            val cur = docView.getSrcFilter()
            rightBody.addView(LawFlowLayout(context, hGapDp = 4f, vGapDp = 4f).apply {
                setPadding(0, 0, 0, LawUi.dp(context, 8f))
                for ((k, l) in listOf("all" to "전체", "copy" to "그대로 옮김", "edit" to "고쳐 씀", "none" to "못 찾음")) {
                    addView(onBtn("$l ${cnt[k]}", 12.5f, 8f, 3f) {
                        docView.setSrcFilter(k)
                        renderRightPane()
                    }.apply {
                        tag = "flt:$k"
                        background = LawUi.roundBg(context, Color.WHITE, if (cur == k) LawUi.STRONG_LINE else LawUi.LINE, 6f)
                        if (android.os.Build.VERSION.SDK_INT >= 26) tooltipText = if (k == "all") "법리 문장을 모두 진하게 보여요" else "왼쪽 법리 문장 가운데 '$l'만 진하게 보여요"
                    })
                }
            })
        }
        val s = list.firstOrNull { it.id == selectedSrcSentId }
        if (s == null) {
            rightBody.addView(emptyP("법리 문장을 누르면 어느 판례에서 왔는지, 어디가 바뀌었는지 여기에 나와요."))
            refsListViews(r, list)
            return
        }
        val kindLab = SpannableStringBuilder()
        appendTag(kindLab, SRC_KIND[s.kind].orEmpty(), s.kind)
        rightBody.addView(lineTv(kindLab, 13f).apply { tag = "srcKind"; setPadding(0, 0, 0, LawUi.dp(context, 8f)) })
        val got = nos.count { refStore[it]?.status == "ok" }
        if (s.kind == "none") rightBody.addView(emptyP("AI가 받아 온 참조판례 ${got}건에서 이 문장을 찾지 못했어요. 공개되지 않은 판례에 있을 수는 있어요."))
        else {
            val box = bandBox(srcColorOf(list, s.from)).apply { tag = "srcBox" }
            if (s.from.isNotEmpty()) {
                val rc = refStore[s.from]
                val pi = Regex("^p(\\d+)s").find(s.id)?.groupValues?.get(1)?.toIntOrNull()
                val par = if (pi != null) c!!.reason.split("\n").getOrNull(pi).orEmpty() else ""
                val inPart = NUM_IN.findAll(par).any { it.value == s.from }
                box.addView(srcHead(s.from, listOfNotNull(if (rc?.status == "ok") "${rc.court} ${rc.date}" else null, if (inPart) "· 이 부분에서 참조로 적은 판례" else null).joinToString(" ")))
            } else box.addView(citeText("AI가 어느 판례인지 적지 않았어요.", 12.5f))
            box.addView(lineTv(if (s.kind == "copy") "앞선 판례의 문장을 그대로 옮겼어요." else "앞선 판례의 문장을 고쳐 썼어요.", 14f))
            rightBody.addView(box, mpWrap(10f))
            if (s.kind == "edit") {
                rightBody.addView(h2("달라진 구절"))
                if (s.diff.isEmpty()) rightBody.addView(emptyP("AI가 달라진 구절을 주지 않았어요."))
                else rightBody.addView(LawFlowLayout(context, hGapDp = 5f, vGapDp = 5f).apply {
                    tag = "diffs"
                    for (d in s.diff) addView(TextView(context).apply {
                        LawFonts.apply(this, 400)
                        text = d
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(13f))
                        setTextColor(LawUi.TEXT)
                        setPadding(LawUi.dp(context, 7f), 0, LawUi.dp(context, 7f), 0)
                        background = LawUi.roundBg(context, Color.WHITE, LawUi.LINE, 6f)
                    })
                })
            }
        }
        rightBody.addView(TextView(context).apply {
            LawFonts.apply(this, 400)
            // 견본 말은 왼쪽 판결문에 칠하는 모양 그대로(결론·논거 바탕색, 판례 색 밑줄, 물결 밑줄)
            val d = resources.displayMetrics.density
            val sb = SpannableStringBuilder()
            fun sw(t: String, span: Any) { val s = sb.length; sb.append(t); sb.setSpan(span, s, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }
            sw("주황", SwatchSpan(LawSet.hlColor("c"), 4f, 0, d))
            sb.append(" 결론, ")
            sw("분홍", SwatchSpan(LawSet.hlColor("r"), 4f, 0, d))
            sb.append(" 논거 (덩어리를 길게 누르거나 오른쪽 클릭으로 고치기)\n")
            sw("밑줄", SwatchSpan(0, 0f, LawUi.SRC_COLORS[0], d))
            sb.append(": 앞선 판례에서 온 말 (판례마다 색이 달라요)\n")
            sw("물결 밑줄", DecoSpan(DecoSpan.WAVE, Color.parseColor("#B7791F"), null, d))
            sb.append(": 고쳐 쓴 문장에서 달라진 구절, 또는 앞선 판례에서 못 찾은 문장\n출처와 달라진 구절은 AI가 참조판례 원문과 견주어 정한 것이에요.")
            text = sb
            setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(12f))
            setTextColor(LawUi.SUBTLE)
            setLineSpacing(0f, 1.7f / 1.2f)
            setPadding(0, LawUi.dp(context, 10f), 0, 0)
            tag = "legend"
        })
        refsListViews(r, list)
    }

    /** 작은 딱지(그대로 옮김: 파랑, 고쳐 씀: 노랑, 못 찾음: 빨강, 그 밖: 회색) */
    private fun appendTag(sb: SpannableStringBuilder, label: String, kind: String) {
        val (bg, line, fg) = when (kind) {
            "copy" -> Triple(Color.parseColor("#E3EEFD"), Color.parseColor("#B8D4FB"), Color.parseColor("#1B4F9C"))
            "edit" -> Triple(Color.parseColor("#FFE9B8"), Color.parseColor("#F0D08A"), Color.parseColor("#6B4A00"))
            "none" -> Triple(Color.parseColor("#F6E1E1"), Color.parseColor("#E9BDBD"), Color.parseColor("#7A2525"))
            else -> Triple(LawUi.PANEL, LawUi.LINE, LawUi.TEXT)
        }
        val s0 = sb.length
        sb.append("￼")
        val px = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(11.5f), resources.displayMetrics)
        sb.setSpan(LabelSpan(label, bg, line, fg, px, resources.displayMetrics.density, 7f), s0, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }

    /** 참조판례마다: 어떻게 가져왔나, 가져온 부분(받아 둔 원문에서 찾은 것만), 사실관계, 검토 */
    private fun refsListViews(r: CaseRun, list: List<SrcSent>) {
        val arr = refsRes(r)?.optJSONArray("refs") ?: return
        val items = (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }.filter { it.optString("case").isNotBlank() }
        if (items.isEmpty()) return
        val title = SpannableStringBuilder("참조판례별 설명 ")
        appendTag(title, "AI 설명", "")
        rightBody.addView(h2(title))
        for (x in items) {
            val no = x.optString("case").replace(Regex("\\s"), "")
            val rc = refStore[no]
            val t = if (rc?.status == "ok") "${rc.summary}\n${rc.reason}" else ""
            val box = bandBox(srcColorOf(list, no)).apply { tag = "ref:$no" }
            box.addView(srcHead(no, if (rc?.status == "ok") "${rc.court} ${rc.date}" else ""))
            fun line(lab: String, v: String) {
                if (v.isBlank()) return
                box.addView(whenTv(lab))
                box.addView(lineTv(v.trim(), 14f))
            }
            line("어떻게 가져왔나", x.optString("how"))
            val qa = Py.strs(x.optJSONArray("quote")).map { it.trim() }.filter { it.isNotEmpty() }
            val qs = qa.map { v -> val f = if (t.isNotEmpty()) LawPrompts.findAny(t, v, 0) else null; if (f != null) t.substring(f.first, f.last + 1) to true else v to false }
            val hit = qs.filter { it.second }
            val miss = qs.filter { !it.second }
            val wait = rc?.status == "loading"
            if (hit.isNotEmpty()) {
                box.addView(whenTv("가져온 부분 (원문 그대로)"))
                for ((v, _) in hit) box.addView(lineTv(v, 14f).apply {
                    background = LawUi.roundBg(context, Color.WHITE, LawUi.LINE, 10f)
                    setPadding(LawUi.dp(context, 14f), LawUi.dp(context, 10f), LawUi.dp(context, 14f), LawUi.dp(context, 10f))
                    tag = "orig"
                }, mpWrap(14f))
            }
            if (miss.isNotEmpty()) {
                box.addView(whenTv("가져온 부분 (AI가 적은 글${if (t.isNotEmpty()) ", 원문에서 찾지 못함" else if (wait) ", 원문 받는 중" else ", 원문을 받지 못함"})"))
                for ((v, _) in miss) box.addView(lineTv(v, 14f))
            }
            if (t.isEmpty() && qa.isEmpty()) box.addView(whenTv(if (wait) "원문 받는 중" else "원문을 받지 못했어요."))
            line("사실관계", x.optString("facts"))
            line("검토", x.optString("review"))
            rightBody.addView(box, mpWrap(10f))
        }
    }

    internal fun selectSrcForTest(id: String) { selectedSrcSentId = id; renderRightPane() }

    // ───────────────────────── 3) 법조문 서브탭 ─────────────────────────

    /** 판결문 속 조문 자리 하나: 글 구간과 조문 */
    private class ArtHit(val from: Int, val to: Int, val ref: LawArtList.Ref)

    private val LAW_CONT = Regex("^(\\s*(?:,|ㆍ|·|및|또는)\\s*)(제\\s*(\\d+)\\s*조(?:\\s*의\\s*(\\d+))?(?:\\s*제\\s*\\d+\\s*항)?(?:\\s*제\\s*\\d+\\s*호)?)")

    /** 판결 읽기 답의 조문(laws): 글, 조문 */
    private fun aiLaws(): List<Pair<String, LawArtList.Ref>> {
        val arr = if (useAI()) run.data["mark"]?.optJSONObject("result")?.optJSONArray("laws") else null
        val out = ArrayList<Pair<String, LawArtList.Ref>>()
        if (arr != null) for (i in 0 until arr.length()) {
            val x = arr.optJSONObject(i) ?: continue
            val text = x.optString("text").trim()
            val name = x.optString("name").replace(Regex("[「」｢｣]"), "").replace(Regex("^구\\s+"), "").trim()
            val jo = x.opt("jo")?.toString()?.trim()?.let { Regex("^-?\\d+").find(it)?.value?.toIntOrNull() } ?: 0
            val ui = x.opt("ui")?.toString()?.trim()?.let { Regex("^-?\\d+").find(it)?.value?.toIntOrNull() } ?: 0
            if (text.isEmpty() || name.isEmpty() || jo <= 0 || jo >= 10000 || ui < 0 || ui > 99) continue
            val old = x.opt("old") == true
            val jo6 = jo.toString().padStart(4, '0') + ui.toString().padStart(2, '0')
            out.add(text to LawArtList.Ref(name, jo6, "${if (old) "구 " else ""}$name 제${jo}조${if (ui > 0) "의$ui" else ""}", old))
        }
        return out
    }

    /** 글 속 AI 조문 자리(긴 것부터, 겹치지 않게). '형법 제16조, 제136조'처럼 이어 적은 조문은 앞 조문의 법 이름으로 */
    private fun aiLawHits(t: String): List<ArtHit> {
        val laws = aiLaws()
        if (laws.isEmpty() || t.isEmpty()) return emptyList()
        val out = ArrayList<ArtHit>()
        val taken = BooleanArray(t.length)
        for ((text, ref) in laws.sortedByDescending { it.first.length }) {
            var from = 0
            while (from < t.length) {
                val m = LawPrompts.findIn(t, text, from) ?: break
                val a = m.first
                val b = m.last + 1
                if (b <= a) break
                if ((a until b).none { taken[it] }) { for (i in a until b) taken[i] = true; out.add(ArtHit(a, b, ref)) }
                from = b
            }
        }
        out.sortBy { it.from }
        var i = 0
        while (i < out.size) {
            val r = out[i]
            val m = LAW_CONT.find(t.substring(r.to, min(t.length, r.to + 60)))
            if (m != null) {
                val a = r.to + m.groupValues[1].length
                val b = a + m.groupValues[2].length
                val jo = m.groupValues[3].toIntOrNull() ?: 0
                val ui = m.groupValues[4].toIntOrNull() ?: 0
                if ((a until b).none { taken[it] } && jo in 1..9999 && ui <= 99) {
                    for (x in a until b) taken[x] = true
                    val jo6 = jo.toString().padStart(4, '0') + ui.toString().padStart(2, '0')
                    out.add(i + 1, ArtHit(a, b, LawArtList.Ref(r.ref.name, jo6, "${if (r.ref.old) "구 " else ""}${r.ref.name} 제${jo}조${if (ui > 0) "의$ui" else ""}", r.ref.old)))
                }
            }
            i++
        }
        return out
    }

    /** 조문 탭: AI 조문 가운데 참조조문 칸·이유에 있는 것과 두 곳에서 찾은 자리, 같은 조문은 한 번. 판결문에서 찾을 글도 함께 */
    private fun caseRefs(c: LawPrompts.PreparedCase): List<Pair<LawArtList.Ref, String>> {
        val seen = HashSet<String>()
        val out = ArrayList<Pair<LawArtList.Ref, String>>()
        for ((text, ref) in aiLaws()) {
            if (LawPrompts.findIn(c.refLaws, text, 0) == null && LawPrompts.findIn(c.reason, text, 0) == null) continue
            if (seen.add(ref.key)) out.add(ref to text)
        }
        for (src in listOf(c.refLaws, c.reason)) for (h in aiLawHits(src)) if (seen.add(h.ref.key)) out.add(h.ref to src.substring(h.from, h.to))
        return out
    }

    /** 조문 탭을 열고 그 조문 카드로 내려가 잠깐 파랗게 보여요 */
    private fun openLaw(key: String) {
        setPane("law", true)
        artPane?.let { LawArtList.reveal(it, key) }
    }

    private fun renderStatutePane() {
        val c = prepared
        val refs = if (c != null) caseRefs(c) else emptyList()
        val p = LawArtList.casePane(context, nav, c != null, c != null && useAI(), refs.map { it.first }, c?.ymd.orEmpty(), c?.date.orEmpty()) { r ->
            // [판결문에서 찾기]: 왼쪽 판결문에서 그 조문 표시 가운데 첫째로(전체 보기면 참조조문 칸이 이유보다 앞)
            docView.jumpLref(r.key)
        }
        artPane = p
        rightBody.addView(p, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    internal fun caseRefKeysForTest(): List<String> = prepared?.let { caseRefs(it).map { r -> r.first.key } } ?: emptyList()

    // ───────────────────────── 4) 질문 (ask) 서브탭 + 하단 고정 입력 바 ─────────────────────────
    // 판례를 옮겨도, 길어져도 대화는 이어져요. 매번 앞 대화 전부 + 지금 보는 판례 자료를 보내요. [새 대화 시작하기]는 처음부터(지난 대화는 남김).

    /** 붙여 둔 그림은 기기 안에 남겨 두어 창을 닫았다 열어도 그대로예요. 붙인 파일도 같아요. */
    private fun askImgsKeep() {
        val copy = ArrayList(pendingAskImgs)
        Thread({ try { askImgsFile.writeText(JSONArray(copy).toString()) } catch (_: Throwable) {} }, "ask-imgs").start()
        AiAttachUi.save(context, ASK_FILES_STORE, ArrayList(pendingAskFiles))
    }

    private fun askImgsRestore() {
        try {
            if (askImgsFile.exists()) {
                val a = JSONArray(askImgsFile.readText())
                pendingAskImgs.clear()
                for (i in 0 until a.length()) a.optString(i).takeIf { it.startsWith("data:") }?.let { pendingAskImgs.add(it) }
            }
        } catch (_: Throwable) {}
        pendingAskFiles.clear()
        pendingAskFiles.addAll(AiAttachUi.load(context, ASK_FILES_STORE))
    }

    private fun askPicBtnRef(): View = askPicBtn

    private fun askAddFiles(fs: List<AiFiles.Att>) {
        if (fs.isEmpty()) return
        for (f in fs) if (pendingAskFiles.none { it.file == f.file && it.k == f.k && it.page == f.page }) pendingAskFiles.add(f)
        askImgsKeep()
        renderAskPendingThumbs()
    }

    /** 이 대화의 앞 질문들에 붙인 파일(이어 물을 때 다시 보내요) */
    private fun askPriorFiles(): List<AiFiles.Att> {
        val turns = askConv?.optJSONArray("turns") ?: return emptyList()
        val out = ArrayList<AiFiles.Att>()
        for (i in 0 until turns.length()) out.addAll(AiFiles.Att.list(turns.optJSONObject(i)?.optJSONArray("files")).filter { AiFiles.exists(it) })
        return out
    }

    /** 지금 고른 AI가 붙인 파일을 다 받을 수 있는지(넘으면 칩 아래에 적을 한 줄) */
    private fun askOverLimit(): String? {
        val prior = askPriorFiles()
        if (pendingAskFiles.none { it.k == "pdf" } && prior.none { it.k == "pdf" }) return null
        val ai = LawSet.cfgOf("ask").ai.let { if (it == "off") "auto" else it }
        return try { AiFiles.overLimit(pendingAskFiles, prior, AiCaps.resolve(ai, LawApi.viaPc())) } catch (_: Throwable) { null }
    }

    /** 질문 탭을 다시 열 때: 답을 기다리는 중이 아니면 가장 최근 대화를 새로 받아요. */
    private fun reloadAskConversation() {
        askLoaded = false
        if (currentPane() == "ask") renderRightPane()
    }

    /** 가장 최근 대화([새 대화 시작하기]를 누른 뒤 아직 묻지 않았으면 빈 대화) */
    private fun loadAsk() {
        askLoaded = true
        Thread({
            val j = try { LawApi.askLoad("") } catch (_: Throwable) { null }
            main.post {
                if (!alive.get()) return@post
                val nw = askPrefs.getLong("new", 0L)
                if (j != null && !askSending) {
                    val turns = j.optJSONArray("turns")
                    askConv = if (turns != null && turns.length() > 0 && j.optLong("at") * 1000 > nw) j else null
                }
                if (currentPane() == "ask") { renderRightPane(); rightBodyScroll.post { rightBodyScroll.fullScroll(View.FOCUS_DOWN) } }
            }
        }, "ask-load").start()
    }

    private fun buildPinnedAskComposer() {
        val ctx = context
        askPinnedWrap.setBackgroundColor(LawUi.PANEL)
        askPinnedWrap.addView(LawUi.divider(ctx))
        askPinnedWrap.addView(askOptBox, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            leftMargin = LawUi.dp(ctx, 10f); rightMargin = LawUi.dp(ctx, 10f); topMargin = LawUi.dp(ctx, 6f)
        })
        val pendScroll = HorizontalScrollView(ctx).apply {
            isHorizontalScrollBarEnabled = false
            addView(askPendingRow)
        }
        askPinnedWrap.addView(pendScroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            leftMargin = LawUi.dp(ctx, 10f); topMargin = LawUi.dp(ctx, 6f)
        })
        askPinnedWrap.addView(askLimitBox, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            leftMargin = LawUi.dp(ctx, 10f); rightMargin = LawUi.dp(ctx, 10f); topMargin = LawUi.dp(ctx, 4f)
        })
        askDraftText = askPrefs.getString("draft", "").orEmpty()
        askImgsRestore()
        askInputEd.setText(askDraftText)
        askInputEd.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                askDraftText = s?.toString().orEmpty()
                main.removeCallbacks(askDraftSave)
                main.postDelayed(askDraftSave, 500L)
            }
        })
        // 마우스 화면에서는 Enter로 묻고 Shift+Enter로 줄을 바꿔요(한글을 조합하는 중에는 묻지 않아요). 터치 화면에서는 Enter가 줄 바꿈이에요.
        askInputEd.setOnKeyListener { _, code, ev ->
            if ((code == android.view.KeyEvent.KEYCODE_ENTER || code == android.view.KeyEvent.KEYCODE_NUMPAD_ENTER) && ev.action == android.view.KeyEvent.ACTION_DOWN &&
                !ev.isShiftPressed && !askCoarse() && android.view.inputmethod.BaseInputConnection.getComposingSpanStart(askInputEd.text) < 0) { submitAsk(); true } else false
        }
        wireAskDrop()
        askCtrlRow.removeAllViews()
        askCtrlRow.addView(askInputEd, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        askCtrlRow.addView(askPicBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = LawUi.dp(ctx, 4f) })
        askCtrlRow.addView(askCfgBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = LawUi.dp(ctx, 4f) })
        askCtrlRow.addView(askGoBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = LawUi.dp(ctx, 4f) })
        askCtrlRow.addOnLayoutChangeListener { _, l, _, r, _, ol, _, or, _ -> if (r - l != or - ol) main.post { akFitCfgBtn() } }
        askPinnedWrap.addView(askCtrlRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        refreshAskComposerControls()
    }

    /** 흰 바탕·진한 테두리 단추(웹 판례보기 button과 같은 모양) */
    private fun onBtnPlain(label: String, tip: String, onClick: () -> Unit): TextView = TextView(context).apply {
        LawFonts.apply(this, 400)
        text = label
        setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(13f))
        setTextColor(LawUi.TEXT)
        gravity = Gravity.CENTER
        minHeight = LawUi.dp(context, 34f)
        setPadding(LawUi.dp(context, 10f), LawUi.dp(context, 4f), LawUi.dp(context, 10f), LawUi.dp(context, 4f))
        background = LawUi.roundBg(context, Color.WHITE, LawUi.LINE, 6f)
        if (tip.isNotEmpty() && android.os.Build.VERSION.SDK_INT >= 26) tooltipText = tip
        setOnClickListener { onClick() }
    }

    /** 그림 붙이기: 받은 그림을 질문 칸 위 작은 그림 줄에 더해요. */
    private fun askAddImgs(list: List<String>) {
        if (list.isEmpty()) return
        pendingAskImgs.addAll(list)
        askImgsKeep()
        renderAskPendingThumbs()
    }

    /** 터치 화면이면 참(Enter는 줄 바꿈, [묻기]로 물어요) */
    private fun askCoarse(): Boolean = resources.configuration.touchscreen != android.content.res.Configuration.TOUCHSCREEN_NOTOUCH

    /** 클립보드의 이미지(Uri)와 함께 온 글. 이미지가 없으면 null */
    private fun askClipImages(): Pair<List<android.net.Uri>, String>? {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager ?: return null
        val clip0: android.content.ClipData? = try { cm.primaryClip } catch (_: Throwable) { null }
        val clip = clip0 ?: return null
        val cr = context.contentResolver
        val uris = ArrayList<android.net.Uri>()
        val text = StringBuilder()
        for (i in 0 until clip.itemCount) {
            val it = clip.getItemAt(i)
            val u = it.uri
            val t = if (u != null) (try { cr.getType(u).orEmpty() } catch (_: Throwable) { "" }) else ""
            if (u != null && !t.startsWith("text/")) uris.add(u)
            else it.text?.let { s -> text.append(s) }
        }
        return if (uris.isEmpty()) null else Pair(uris, text.toString())
    }

    /** 글 칸 붙여넣기: 클립보드에 이미지가 있으면 그림으로 붙이고, 함께 온 글이 있을 때만 그 글을 글 칸에 넣어요. 이미지가 없으면 false(보통 붙여넣기) */
    private fun askPasteHere(): Boolean {
        val c = askClipImages() ?: return false
        if (c.second.isNotEmpty()) {
            val ed = askInputEd
            val a = max(0, min(ed.selectionStart, ed.selectionEnd))
            val b = max(ed.selectionStart, ed.selectionEnd).coerceAtLeast(a)
            ed.text.replace(a, b, c.second)
        }
        askAddUris(c.first)
        return true
    }

    /** 질문 탭이 열려 있으면 글 칸 밖에서 누른 Ctrl+V로도 클립보드 이미지를 붙여요(다른 글 칸에 있을 때는 앱이 부르지 않아요). 붙였으면 true */
    internal fun keyPasteImages(): Boolean {
        if (!rightPane.isShown || currentPane() != "ask") return false
        val c = ChatDrop.clipFiles(context) ?: return false
        askChat.composer.addUris(c.first)
        return true
    }

    /** 질문 탭 채팅을 지금 판례에 붙여요. 보던 채팅이 있으면 그대로 이어 가고(자료만 이 판례로), 없으면 이 판례의 지난 채팅이나 새 채팅. */
    private fun bindAskChat() {
        val no = Py.WS.replace(currentNo, "")
        if (askChatBound && no == askChatNo) return
        askChatBound = true
        askChatNo = no
        askChat.bindTo(JSONObject().put("no", no))
    }

    internal fun askChatForTest(): ChatPane = askChat

    /** 붙여넣기·끌어놓기로 받은 파일(Uri): 그림은 그림 줄에, PDF·글 파일은 칩으로. 못 붙인 것은 까닭을 알려요. */
    private fun askAddUris(uris: List<android.net.Uri>) {
        if (uris.isEmpty()) return
        AiAttachUi.readUris(context, uris) { got, fs, errs ->
            if (!alive.get()) return@readUris
            for (m in errs) nav.toast(m)
            askAddImgs(got)
            askAddFiles(fs)
        }
    }

    /**
     * 이미지 파일을 오른쪽 판에 끌어 오면(질문 탭일 때) 판 둘레에 파란 점선이 나오고, 놓으면 그림으로 붙여요.
     * 질문 칸 위에 놓아도 같아요. 글만 끌어 올 때는 질문 칸이 보통대로 글을 받아요.
     */
    private fun wireAskDrop() {
        val dropFg = AskDropDash(context)
        var files = false
        val l = View.OnDragListener { _, e ->
            if (e.action == android.view.DragEvent.ACTION_DRAG_STARTED) {
                val d = e.clipDescription
                files = currentPane() == "ask" && d != null && (0 until d.mimeTypeCount).any { i ->
                    val m = d.getMimeType(i); m != android.content.ClipDescription.MIMETYPE_TEXT_PLAIN && m != android.content.ClipDescription.MIMETYPE_TEXT_HTML
                }
                return@OnDragListener files
            }
            if (!files) return@OnDragListener false
            when (e.action) {
                android.view.DragEvent.ACTION_DRAG_ENTERED -> { rightPane.foreground = dropFg; true }
                android.view.DragEvent.ACTION_DRAG_EXITED -> { rightPane.foreground = null; true }
                android.view.DragEvent.ACTION_DRAG_ENDED -> { rightPane.foreground = null; files = false; true }
                android.view.DragEvent.ACTION_DROP -> {
                    rightPane.foreground = null
                    (context as? android.app.Activity)?.let { a -> try { a.requestDragAndDropPermissions(e) } catch (_: Throwable) { null } }
                    val clip = e.clipData
                    val uris = ArrayList<android.net.Uri>()
                    if (clip != null) for (i in 0 until clip.itemCount) clip.getItemAt(i).uri?.let { uris.add(it) }
                    askAddUris(uris)
                    true
                }
                else -> true
            }
        }
        rightPane.setOnDragListener(l)
        askInputEd.setOnDragListener(l)
    }

    /** 한 번에 20장이 넘으면 긴 변 2000px를 넘는 그림만 보내기 직전에 줄여요(붙여 둔 그림은 그대로). 뒤 스레드에서 불러요. */
    private fun askFitMany(list: List<String>): List<String> {
        if (list.size <= LqImg.MANY) return list
        return list.map { d ->
            try {
                val raw = LqImg.bytesOf(d)
                val o = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                android.graphics.BitmapFactory.decodeByteArray(raw, 0, raw.size, o)
                if (o.outWidth > 0 && o.outHeight > 0 && max(o.outWidth, o.outHeight) <= LqImg.MANY_PX) d else LqImg.shrinkData(raw, LqImg.MANY_PX)
            } catch (_: Throwable) { d }
        }
    }

    /** 이미지를 끌어 올 때 오른쪽 판 둘레의 파란 점선(3px, 안쪽 6px) */
    private class AskDropDash(ctx: Context) : android.graphics.drawable.Drawable() {
        private val d = ctx.resources.displayMetrics.density
        private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = LawUi.ACCENT; style = Paint.Style.STROKE; strokeWidth = 3f * d
            pathEffect = android.graphics.DashPathEffect(floatArrayOf(9f * d, 6f * d), 0f)
        }
        override fun draw(c: Canvas) {
            val b = bounds
            val i = 7.5f * d
            c.drawRect(b.left + i, b.top + i, b.right - i, b.bottom - i, p)
        }
        override fun setAlpha(alpha: Int) {}
        override fun setColorFilter(cf: android.graphics.ColorFilter?) {}
        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = android.graphics.PixelFormat.TRANSLUCENT
    }

    private fun renderAskPendingThumbs() {
        val ctx = context
        askPendingRow.removeAllViews()
        askLimitBox.removeAllViews()
        val over = if (pendingAskFiles.isEmpty()) null else askOverLimit()
        askLimitBox.visibility = if (over == null) View.GONE else View.VISIBLE
        if (over != null) askLimitBox.addView(AiAttachUi.limitLine(ctx, over))
        if (pendingAskImgs.isEmpty() && pendingAskFiles.isEmpty()) { askPendingRow.visibility = View.GONE; return }
        askPendingRow.visibility = View.VISIBLE
        for (f in ArrayList(pendingAskFiles)) askPendingRow.addView(AiAttachUi.chip(ctx, f, onRemove = {
            pendingAskFiles.remove(f); askImgsKeep(); renderAskPendingThumbs()
        }, onTap = { v ->
            askRangePw?.dismiss()
            askRangePw = AiAttachUi.rangePopup(v, f) { askImgsKeep(); renderAskPendingThumbs() }
        }), LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = LawUi.dp(ctx, 6f); topMargin = LawUi.dp(ctx, 7f) })
        val h = LawUi.dp(ctx, 110f)
        for ((idx, dataUrl) in pendingAskImgs.withIndex()) {
            val box = FrameLayout(ctx).apply { setPadding(0, LawUi.dp(ctx, 7f), LawUi.dp(ctx, 7f), 0) }
            val iv = ImageView(ctx).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                adjustViewBounds = true
                maxWidth = LawUi.dp(ctx, 160f)
                background = LawUi.roundBg(ctx, Color.WHITE, LawUi.LINE, 6f)
                contentDescription = "붙인 이미지 ${idx + 1}"
            }
            LqImg.thumb(dataUrl, h) { b -> if (b != null) iv.setImageBitmap(b) }
            box.addView(iv, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, h))
            val rm = TextView(ctx).apply {
                text = "×"
                gravity = Gravity.CENTER
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setTextColor(LawUi.TEXT)
                background = LawUi.roundBg(ctx, Color.WHITE, LawUi.STRONG_LINE, 11f)
                if (android.os.Build.VERSION.SDK_INT >= 26) tooltipText = "이 이미지 빼기"
                setOnClickListener {
                    if (idx in pendingAskImgs.indices) { pendingAskImgs.removeAt(idx); askImgsKeep(); renderAskPendingThumbs() }
                }
            }
            val rs = LawUi.dp(ctx, 22f)
            box.addView(rm, FrameLayout.LayoutParams(rs, rs, Gravity.TOP or Gravity.END))
            askPendingRow.addView(box, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = LawUi.dp(ctx, 1f) })
        }
    }

    private fun refreshAskComposerControls() {
        if (askInputEd.text.toString() != askDraftText) {
            askInputEd.setText(askDraftText)
            askInputEd.setSelection(askInputEd.text.length)
        }
        askInputEd.maxHeight = (resources.displayMetrics.heightPixels * 0.4f).toInt()
        renderAskPendingThumbs()
        askOptBox.removeAllViews()
        askOptBox.visibility = if (askOpt) View.VISIBLE else View.GONE
        if (askOpt) askOptBox.addView(akCfgPanel())
        askCfgBtn.background = LawUi.roundBg(context, Color.WHITE, if (askOpt) LawUi.STRONG_LINE else LawUi.LINE, 6f)
        askGoBtn.background = LawUi.roundBg(context, Color.WHITE, LawUi.STRONG_LINE, 6f)
        askGoBtn.isEnabled = !askSending
        askGoBtn.alpha = if (askSending) 0.5f else 1f
        akFitCfgBtn()
    }

    /** [새 대화 시작하기]: 앞 대화 없이 처음부터. 지난 대화는 지우지 않아요. */
    private fun askNew() {
        if (askSending) { nav.toast("답을 받은 뒤에 눌러 주세요."); return }
        askConv = null
        askErr = ""
        askPrefs.edit().also { it.putLong("new", System.currentTimeMillis()) }.apply()
        renderRightPane()
        nav.toast("새 대화를 시작해요. 지난 대화는 저장해 둔 그대로예요.")
    }

    /** 지금 보는 판례 자료: 판결문 전문, 판결 읽기 답, 정리 답, 받아 둔 참조판례 원문 */
    private fun askMaterial(r: CaseRun): String {
        val c = r.c ?: return ""
        val mark = if (useAI(r)) r.data["mark"]?.optJSONObject("result")?.toString() ?: "(없음)" else "(없음)"
        val fx = partSrc(r, "facts")
        fun xr(k: String): Any? = if (stageOk(r, k)) r.data[k]?.optJSONObject("result") else null
        val notePart = listOf("bg", "facts", "review", "exam", "vfacts").any { partSrc(r, it) != null } || XAM_KEYS.any { stageOk(r, it) }
        val note = if (!notePart) "(없음)" else {
            val o = JSONObject(fx?.optJSONObject("result")?.toString() ?: "{}")
            o.put("background", JSONArray().apply { bgLines(r).forEach { (t, u, k) -> put(JSONObject().put("text", t).put("url", u).put("kind", k)) } })
            o.put("review", JSONArray(reviewList(r).orEmpty()))
            o.put("exam", partSrc(r, "exam")?.optJSONObject("result")?.optJSONArray("exam") ?: JSONArray())
            for (k in listOf("choice", "essay", "record")) xr(k)?.let { o.put(k, it) }
            o.toString()
        }
        return "사건: ${c.court} ${c.date} 선고 ${c.no} ${c.kind}\n사건명: ${c.title}\n\n판시사항:\n${c.holding.ifEmpty { "(없음)" }}\n\n판결요지:\n${c.summary.ifEmpty { "(없음)" }}\n\n참조조문:\n${c.refLaws.ifEmpty { "(없음)" }}\n\n" +
            "이유 (문장 번호 붙임. 표시 답·정리 답의 \"p3s1\" 같은 번호가 이 번호입니다):\n${LawPrompts.numbered(c.reason)}\n\n" +
            "표시 답 (판결문 위 표시를 위해 앞서 AI에게 받은 것):\n$mark\n\n정리 답 (앞서 AI에게 받은 배경 검색·사실·적용·검토·기출 판단·선택형·사례형·기록형):\n$note\n\n" +
            "받아 둔 참조판례 원문:\n${refsText(c).ifEmpty { "(없음)" }}"
    }

    private fun submitAsk() {
        val q = askDraftText.trim()
        if (askSending || (q.isEmpty() && pendingAskImgs.isEmpty() && pendingAskFiles.isEmpty())) return
        if (onSubmitAskForTest == null) askOverLimit()?.let { nav.toast(it); renderAskPendingThumbs(); return }
        onSubmitAskForTest?.let { cb ->
            askDraftText = ""
            askInputEd.setText("")
            cb(currentNo, q)
            return
        }
        val r = run
        val imgs = ArrayList(pendingAskImgs)
        val files = ArrayList(pendingAskFiles)
        askSending = true
        askErr = ""
        askPend = Triple(q, if (r.c != null) currentNo else currentNo, imgs)
        askPendFiles = files
        askRangePw?.dismiss()
        pendingAskImgs.clear()
        pendingAskFiles.clear()
        askImgsKeep()
        askDraftText = ""
        askInputEd.setText("")
        askPrefs.edit().also { it.putString("draft", "") }.apply()
        refreshAskComposerControls()
        renderRightPane()
        rightBodyScroll.post { rightBodyScroll.fullScroll(View.FOCUS_DOWN) }
        sideChanged()
        val convId = askConv?.optString("id").orEmpty()
        bg("ask-send") {
            var conv: JSONObject? = null
            var err = ""
            try {
                var material = ""
                r.c?.let { c -> loadRefsBlocking(r, c); material = askMaterial(r) }
                val cfg = LawSet.cfgOf("ask")
                val req = JSONObject()
                    .put("conv", convId)
                    .put("question", q)
                    .put("case", if (r.c != null) JSONObject().put("no", r.c.no).put("id", r.pid.removePrefix("prec:")) else if (currentNo.isNotEmpty()) JSONObject().put("no", currentNo) else JSONObject())
                    .put("system", LawPrompts.sysP("ask"))
                    .put("material", material)
                    .put("images", JSONArray(askFitMany(imgs)))
                    .put("files", AiFiles.toJson(files))
                    .put("provider", cfg.ai)
                    .put("models", cfg.models)
                    .put("web", LawSet.askWeb)
                var j = LawApi.askSend(req)
                if (j.optString("state") == "running" && j.has("job")) j = waitJob(j.optString("job"), "답을 받지 못했어요.")
                val e = j.optString("error")
                if (e.isNotBlank() && !j.has("turns")) throw RuntimeException(e)
                conv = j
            } catch (e: Throwable) { err = errText(e) }
            main.post {
                askSending = false
                askPend = null
                askPendFiles = emptyList()
                if (conv != null) {
                    askConv = conv
                    LawUi.notifySwitchNote(nav, conv)
                    if (r.c != null) LawApi.recentStat(r.c.no, "asks", 1L, false)
                } else {
                    askErr = "답을 받지 못했어요: $err"
                    if (askDraftText.isBlank()) askDraftText = q
                    pendingAskImgs.addAll(0, imgs)
                    pendingAskFiles.addAll(0, files)
                    askImgsKeep()
                }
                if (!alive.get()) return@post
                refreshAskComposerControls()
                renderRightPane()
                rightBodyScroll.post { rightBodyScroll.fullScroll(View.FOCUS_DOWN) }
                sideChanged()
                loadUsage()
            }
        }
    }

    /** 질문 칸 끝에 판결문 글을 「 」로 묶어 넣고 질문 탭을 열어요(쓰던 글이 있으면 그 아래 줄). */
    fun prefillAsk(text: String) {
        val t = text.trim()
        if (t.isEmpty()) return
        setPane("ask", true)
        renderRightPane()
        askChat.composer.setQuote(t, currentNo)
        askChat.composer.focusInput()
    }

    /** 묻고 답한 것 하나: "(사건번호) 보며"/"판례 없이", 질문 상자, 붙인 그림, 답 */
    private fun qaView(q: String, no: String, a: String?, imgs: List<Pair<String, Boolean>>, n0: Int, files: List<Pair<String, String>> = emptyList()): View {
        val ctx = context
        val box = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; tag = "qa" }
        val ind = LawUi.dp(ctx, 22f)
        box.addView(TextView(ctx).apply {
            LawFonts.apply(this, 400)
            text = if (no.isNotEmpty()) "$no 보며" else "판례 없이"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(11.5f))
            setTextColor(LawUi.SUBTLE)
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = ind; bottomMargin = LawUi.dp(ctx, 2f) })
        if (files.isNotEmpty()) box.addView(LawFlowLayout(ctx, hGapDp = 6f, vGapDp = 6f).apply {
            for ((n, note) in files) addView(AiAttachUi.staticChip(ctx, n, note))
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = ind; bottomMargin = LawUi.dp(ctx, 6f) })
        if (q.isNotBlank()) box.addView(TextView(ctx).apply {
            LawFonts.apply(this, 400)
            text = q
            setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(14f))
            setTextColor(LawUi.TEXT)
            setTextIsSelectable(true)
            background = LawUi.roundBg(ctx, Color.WHITE, LawUi.LINE, 10f)
            setPadding(LawUi.dp(ctx, 10f), LawUi.dp(ctx, 5f), LawUi.dp(ctx, 10f), LawUi.dp(ctx, 5f))
            tag = "q"
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = ind; bottomMargin = LawUi.dp(ctx, 6f) })
        if (imgs.isNotEmpty()) {
            val row = LawFlowLayout(ctx, hGapDp = 8f, vGapDp = 8f)
            val h = LawUi.dp(ctx, 110f)
            imgs.forEachIndexed { i, (src, isFile) ->
                val fig = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
                val iv = ImageView(ctx).apply {
                    scaleType = ImageView.ScaleType.FIT_CENTER; adjustViewBounds = true; maxWidth = LawUi.dp(ctx, 160f)
                    background = LawUi.roundBg(ctx, Color.WHITE, LawUi.LINE, 6f)
                    contentDescription = "이미지 ${n0 + i}"
                }
                if (isFile) LqImg.thumbFile(src, h) { b -> if (b != null) iv.setImageBitmap(b) } else LqImg.thumb(src, h) { b -> if (b != null) iv.setImageBitmap(b) }
                // 누르면 원본을 크게 봐요
                iv.setOnClickListener { LqImg.showBig(ctx, if (isFile) src else null, if (isFile) null else src) }
                iv.pointerIcon = android.view.PointerIcon.getSystemIcon(ctx, android.view.PointerIcon.TYPE_HAND)
                fig.addView(iv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, h))
                fig.addView(TextView(ctx).apply { text = "이미지 ${n0 + i}"; setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(11f)); setTextColor(LawUi.SUBTLE) })
                row.addView(fig)
            }
            box.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = ind; bottomMargin = LawUi.dp(ctx, 6f) })
        }
        val ans = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            val r8 = 8f * resources.displayMetrics.density
            val band = android.graphics.drawable.GradientDrawable().apply { cornerRadius = r8; setColor(LawUi.ACCENT) }
            val face = android.graphics.drawable.GradientDrawable().apply { cornerRadii = floatArrayOf(0f, 0f, r8, r8, r8, r8, 0f, 0f); setColor(Color.WHITE) }
            val edge = android.graphics.drawable.GradientDrawable().apply { cornerRadius = r8; setColor(Color.TRANSPARENT); setStroke(LawUi.dp(ctx, 1f), LawUi.LINE) }
            background = android.graphics.drawable.LayerDrawable(arrayOf(band, face, edge)).apply { setLayerInset(1, LawUi.dp(ctx, 3f), LawUi.dp(ctx, 1f), LawUi.dp(ctx, 1f), LawUi.dp(ctx, 1f)) }
            setPadding(LawUi.dp(ctx, 13f), LawUi.dp(ctx, 6f), LawUi.dp(ctx, 10f), LawUi.dp(ctx, 6f))
            tag = "a"
        }
        if (a == null) ans.addView(TextView(ctx).apply {
            LawFonts.apply(this, 400)
            text = "AI가 답하는 중이에요."
            setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(13.5f))
            setTextColor(LawUi.SUBTLE)
        }) else ans.addView(mdLiteView(a, 13.5f, dotted = false))
        box.addView(ans)
        return box
    }

    private fun renderAskPane() {
        val ctx = context
        if (!askLoaded && !askSending) loadAsk()
        rightBody.addView(LinearLayout(ctx).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, LawUi.dp(ctx, 8f))
            addView(onBtnPlain("새 대화 시작하기", "앞 대화 없이 처음부터 물어요. 지난 대화는 지우지 않고 남겨 둬요.") { askNew() }.apply { tag = "askNew" })
        })
        val turns = askConv?.optJSONArray("turns")
        val n = turns?.length() ?: 0
        if (n == 0 && askPend == null) rightBody.addView(TextView(ctx).apply {
            LawFonts.apply(this, 400)
            text = "지금 보는 판례에 대해 물어보세요. 판례를 옮겨도 대화가 이어지고, [새 대화 시작하기]를 누르면 처음부터 물어요. 책 사진이나 PDF·글 파일을 [파일]로 붙여 물어도 돼요. 맨 위 칸에 써서 물어도 돼요."
            setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(13f))
            setTextColor(LawUi.SUBTLE)
            setLineSpacing(0f, 1.3f)
            tag = "askEmpty"
        })
        var imgN = 1
        for (i in 0 until n) {
            val t = turns!!.optJSONObject(i) ?: continue
            val im = Py.strs(t.optJSONArray("imgs")).map { it to true }
            val (pcNames, q) = AiFiles.splitPc(t.optString("q"))
            val fl = AiFiles.Att.list(t.optJSONArray("files")).map { it.name to AiAttachUi.staticNote(it) } + pcNames.map { it to "" }
            rightBody.addView(qaView(q, t.optJSONObject("case")?.optString("no").orEmpty(), t.optString("a"), im, imgN, fl), mpWrap(12f))
            imgN += im.size
        }
        askPend?.let { (q, no, im) -> rightBody.addView(qaView(q, no, null, im.map { it to false }, imgN, askPendFiles.map { it.name to AiAttachUi.staticNote(it) }), mpWrap(12f)) }
        if (askErr.isNotEmpty()) rightBody.addView(TextView(ctx).apply {
            LawFonts.apply(this, 400)
            text = askErr
            setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(13f))
            setTextColor(LawUi.SUBTLE)
            background = LawUi.roundBg(ctx, Color.WHITE, LawUi.LINE, 10f)
            setPadding(LawUi.dp(ctx, 12f), LawUi.dp(ctx, 7f), LawUi.dp(ctx, 12f), LawUi.dp(ctx, 7f))
            tag = "askErr"
        }, mpWrap())
    }

    internal fun askNewForTest() = askNew()
    internal fun askInputForTest(): String = askInputEd.text.toString()
    internal fun setPaneForTest(k: String) { setPane(k, true); renderRightPane() }
    internal fun askMaterialForTest(): String = askMaterial(run)
    internal fun setAskConvForTest(j: JSONObject?) { askConv = j; askLoaded = true }
    internal fun setAskErrForTest(e: String) { askErr = e }

    // ── 질문에 쓸 AI·모델·추론 수준(▾) ──

    private fun akEffKo(e: String): String = if (e.isEmpty()) "기본" else ASK_EFF_KO[e] ?: e
    private fun akArr(a: JSONArray?): List<JSONObject> = if (a == null) emptyList() else (0 until a.length()).mapNotNull { a.optJSONObject(it) }
    private fun akStrs(a: JSONArray?): List<String> = if (a == null) emptyList() else (0 until a.length()).map { a.optString(it) }

    /** 모델 목록을 한 번 받아요. auto(단추 글을 채우려고 저절로 받을 때)면 못 받은 뒤 10초 안에는 다시 하지 않아요. */
    private fun akNeedModels(auto: Boolean = false) {
        if (askModels != null || askModelsGoing) return
        if (auto && System.currentTimeMillis() - askModelsTry < 10_000L) return
        askModelsGoing = true
        askModelsTry = System.currentTimeMillis()
        Thread({
            val m = try { LawApi.models() } catch (_: Throwable) { null }
            val a = try { AiUsage.load()?.optString("auto").orEmpty() } catch (_: Throwable) { "" }
            main.post {
                askModelsGoing = false
                if (!alive.get()) return@post
                askModels = m; askAutoProv = a
                refreshAskComposerControls()
                if (ansOpt && currentPane() == "note") renderRightPane()
            }
        }, "lq-askModels").start()
    }

    private fun akAiLabel(p: String): String = if (p.isEmpty()) "AI" else LawSet.providerLabel(p)

    /** '자동'이면 지금 실제로 쓰일 쪽(덜 쓴 쪽) */
    private fun akUseAi(p: String): String = if (p == "auto" || p == "off" || p.isEmpty()) askAutoProv.ifEmpty { "claude" } else p

    private fun akCur(k: String, px: String = ASK_PX): String = LawSet.cfgRaw(px + k) ?: LawSet.SAME

    /** 고른 뒤 다시 그리기: 질문 칸이면 질문 줄, 사례형 ▾면 AI 정리 판 */
    private fun akRefresh(px: String) { if (px == ASK_PX) refreshAskComposerControls() else renderRightPane() }

    private fun akCodexEfforts(id: String): List<String> {
        val x = askModels?.optJSONObject("codex") ?: JSONObject()
        val ms = x.optJSONArray("askModels") ?: JSONArray()
        val want = id.ifEmpty { x.optString("default") }
        for (i in 0 until ms.length()) {
            val o = ms.optJSONObject(i) ?: continue
            if (o.optString("id") == want) {
                val e = o.optJSONArray("efforts")
                if (e != null && e.length() > 0) return (0 until e.length()).map { e.optString(it) }.filter { it.isNotEmpty() }
            }
        }
        return ASK_CODEX_EFF
    }

    private fun akCfgPanel(px: String = ASK_PX): View {
        val ctx = context
        val box = RtUi.box(ctx, LawUi.DOC_PAPER, LawUi.LINE, 8f, 8f, 6f)
        val B = LawSet.baseVals(px)
        fun same(t: String) = "정리와 같음 ($t)"
        val provs = arrayListOf(
            LawSet.SAME to same(akAiLabel(if (B["Ai"] == "off") "auto" else B["Ai"].orEmpty())),
            "auto" to "자동 (덜 쓴 쪽으로)", "claude" to "클로드", "codex" to "코덱스", "gemini" to "제미나이", "deepseek" to "딥시크",
            "grok" to "Grok (xAI)", "openrouter" to "OpenRouter")
        for (c in LawSet.customAis()) provs.add(c.id to c.name.ifEmpty { c.id })
        box.addView(akCrow("답할 AI", akSelect(px, "Ai", provs)))
        val M = askModels
        if (M == null) {
            box.addView(RtUi.text(ctx, "모델 목록을 받는 중이에요.", 12f, LawUi.SUBTLE, 400, 1.4f, false).apply { setPadding(0, LawUi.dp(context, 2f), 0, LawUi.dp(context, 2f)) })
        } else {
            val C = M.optJSONObject("claude") ?: JSONObject()
            val cms = akArr(C.optJSONArray("askModels"))
            fun cn(id: String) = cms.firstOrNull { it.optString("id") == id }?.optString("name")?.ifEmpty { null } ?: "앱 기본"
            val claudeRows = listOf(
                akCrow("클로드 모델", akSelect(px, "Cm", listOf(LawSet.SAME to same(cn(B["Cm"].orEmpty()))) + cms.map { it.optString("id") to it.optString("name").ifEmpty { "앱 기본" } })),
                akCrow("클로드 추론 수준", akSelect(px, "Ce", listOf(LawSet.SAME to same(akEffKo(B["Ce"].orEmpty()))) + akStrs(C.optJSONArray("efforts")).map { it to akEffKo(it) })))
            val X = M.optJSONObject("codex") ?: JSONObject()
            val xms = akArr(X.optJSONArray("askModels"))
            val codexRows: List<View> = if (xms.isEmpty()) emptyList() else {
                val xid = akCur("Xm", px).let { if (it == LawSet.SAME) B["Xm"].orEmpty() else it }
                fun xn(id: String) = if (id.isEmpty()) "코덱스 기본" else xms.firstOrNull { it.optString("id") == id }?.optString("name")?.ifEmpty { null } ?: id
                listOf(
                    akCrow("코덱스 모델", akSelect(px, "Xm", listOf(LawSet.SAME to same(xn(B["Xm"].orEmpty())), "" to "코덱스 기본") + xms.map { it.optString("id") to it.optString("name") })),
                    akCrow("코덱스 추론 수준", akSelect(px, "Xe", listOf(LawSet.SAME to same(akEffKo(B["Xe"].orEmpty())), "" to "기본") + akCodexEfforts(xid).map { it to akEffKo(it) })))
            }
            fun apiRows(q: String, mk: String, ek: String): List<View> {
                val P = M.optJSONObject(q) ?: return emptyList()
                val ms = akArr(P.optJSONArray("askModels"))
                val nm = akAiLabel(q)
                val v = akCur(mk, px)
                val own = ASK_MOWN.contains(px + mk) || (v != LawSet.SAME && v.isNotEmpty() && ms.none { it.optString("id") == v })
                val items = listOf(LawSet.SAME to same(B[mk].orEmpty().ifEmpty { "$nm 기본" }), "" to "$nm 기본") +
                    ms.map { it.optString("id") to it.optString("name").ifEmpty { it.optString("id") } } + listOf(ASK_OWN to "직접 쓰기")
                val row = akCrow("$nm 모델", akSelect(px, mk, items, if (own) ASK_OWN else v))
                if (own) row.addView(akOwnInput(px, mk, if (v == LawSet.SAME) "" else v))
                return listOf(row, akCrow("$nm 생각", akSelect(px, ek, listOf(LawSet.SAME to same(akEffKo(B[ek].orEmpty())), "" to "기본") + akStrs(P.optJSONArray("efforts")).map { it to akEffKo(it) })))
            }
            val rowsOf = mapOf(
                "claude" to claudeRows,
                "codex" to codexRows.ifEmpty { claudeRows },
                "gemini" to apiRows("gemini", "Gm", "Ge"),
                "deepseek" to apiRows("deepseek", "Dm", "De"))
            // 지금 쓰일 AI의 줄만 보여 주고, 다른 쪽은 접어 둬요
            val p = akUseAi(LawSet.cfgOf(px).ai)
            for (v in rowsOf[p] ?: claudeRows) box.addView(v)
            val other = listOf("claude", "codex", "gemini", "deepseek").filter { it != p && !(it == "codex" && codexRows.isEmpty()) }
            val otherViews = other.flatMap { q ->
                if (q == "claude" || q == "codex") {
                    // 같은 줄을 두 곳에 붙일 수 없어서 다시 만들어요
                    if (q == "claude") listOf(
                        akCrow("클로드 모델", akSelect(px, "Cm", listOf(LawSet.SAME to same(cn(B["Cm"].orEmpty()))) + cms.map { it.optString("id") to it.optString("name").ifEmpty { "앱 기본" } })),
                        akCrow("클로드 추론 수준", akSelect(px, "Ce", listOf(LawSet.SAME to same(akEffKo(B["Ce"].orEmpty()))) + akStrs(C.optJSONArray("efforts")).map { it to akEffKo(it) })))
                    else codexRows
                } else rowsOf[q].orEmpty()
            }.filter { it.parent == null }
            if (otherViews.isNotEmpty()) {
                val (wrap, body) = RtUi.details(ctx, "다른 AI 설정도 보기", CFG_OTHER.contains(px), 12f) { if (it) CFG_OTHER.add(px) else CFG_OTHER.remove(px) }
                for (v in otherViews) body.addView(v)
                box.addView(wrap)
            }
        }
        if (px != ASK_PX) return box
        // 인터넷 검색
        val web = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        web.addView(akCname("인터넷 검색"))
        web.addView(RtUi.btn(ctx, "켜기", LawSet.askWeb, "", 12.5f) { akSetWeb(true) }.apply { minHeight = LawUi.dp(context, 30f) })
        web.addView(RtUi.btn(ctx, "끄기", !LawSet.askWeb, "", 12.5f) { akSetWeb(false) }.apply { minHeight = LawUi.dp(context, 30f) })
        box.addView(web, RtUi.lp(2f, 2f, ctx))
        return box
    }

    private fun akSetWeb(on: Boolean) {
        LawSet.askWeb = on
        LawSet.save()
        refreshAskComposerControls()
    }

    private fun akCname(t: String): TextView = TextView(context).apply {
        LawFonts.apply(this, 400)
        text = t
        setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(12f))
        setTextColor(LawUi.TEXT)
        layoutParams = LinearLayout.LayoutParams(LawUi.dp(context, 84f), ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = LawUi.dp(context, 6f) }
    }

    private fun akCrow(name: String, sel: View): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, LawUi.dp(context, 2f), 0, LawUi.dp(context, 2f))
        addView(akCname(name))
        addView(sel, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    }

    /** 고르기 칸: 지금 고른 것을 보이고, 누르면 목록이 떠요. 고르면 바로 저장해요. */
    private fun akSelect(px: String, k: String, items: List<Pair<String, String>>, shown: String? = null): TextView {
        val ctx = context
        val curV = shown ?: akCur(k, px)
        val label = items.firstOrNull { it.first == curV }?.second ?: items.firstOrNull()?.second.orEmpty()
        return TextView(ctx).apply {
            LawFonts.apply(this, 400)
            text = "$label  ▾"
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(12f))
            setTextColor(LawUi.TEXT)
            background = LawUi.roundBg(ctx, LawUi.PANEL, LawUi.LINE, 6f)
            setPadding(LawUi.dp(context, 6f), LawUi.dp(context, 4f), LawUi.dp(context, 6f), LawUi.dp(context, 4f))
            minHeight = LawUi.dp(context, 30f)
            gravity = Gravity.CENTER_VERTICAL
            setOnClickListener { v ->
                val pm = PopupMenu(ctx, v)
                for ((i, it) in items.withIndex()) pm.menu.add(0, i, i, it.second).apply { isCheckable = true; isChecked = it.first == curV }
                pm.menu.setGroupCheckable(0, true, true)
                pm.setOnMenuItemClickListener { mi ->
                    val v2 = items.getOrNull(mi.itemId)?.first ?: return@setOnMenuItemClickListener true
                    akPick(px, k, v2)
                    true
                }
                pm.show()
            }
        }
    }

    private fun akPick(px: String, k: String, v: String) {
        if (v == ASK_OWN) {
            ASK_MOWN.add(px + k)
            val c = akCur(k, px)
            if (c == LawSet.SAME) LawSet.setCfg(px + k, "") else akRefresh(px)
            return
        }
        ASK_MOWN.remove(px + k)
        LawSet.setCfg(px + k, v)
        if (akCfgFix(px)) nav.toast("바꾼 모델에 없는 추론 수준이어서 처음 값으로 돌렸어요.")
        akRefresh(px)
    }

    /** 모델을 바꿨을 때 저장해 둔 추론 수준이 그 모델에 없으면 '질문 탭과 같음'으로 되돌려요. 되돌렸으면 참. */
    private fun akCfgFix(px: String = ASK_PX): Boolean {
        val M = askModels ?: return false
        var fixed = false
        val ce = akCur("Ce", px)
        if (ce != LawSet.SAME && ce.isNotEmpty() && ce !in akStrs(M.optJSONObject("claude")?.optJSONArray("efforts")).filter { it.isNotEmpty() }) {
            LawSet.setCfg(px + "Ce", LawSet.SAME); fixed = true
        }
        val xe = akCur("Xe", px)
        if (xe != LawSet.SAME && xe.isNotEmpty()) {
            val id = akCur("Xm", px).let { if (it == LawSet.SAME) LawSet.baseVals(px)["Xm"].orEmpty() else it }
            if (xe !in akCodexEfforts(id)) { LawSet.setCfg(px + "Xe", LawSet.SAME); fixed = true }
        }
        return fixed
    }

    private fun akOwnInput(px: String, k: String, v: String): EditText = EditText(context).apply {
        LawFonts.apply(this, 400)
        setText(v)
        hint = "모델 이름"
        setSingleLine(true)
        imeOptions = EditorInfo.IME_ACTION_DONE
        setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(12f))
        setTextColor(LawUi.TEXT)
        background = LawUi.roundBg(context, LawUi.PANEL, LawUi.LINE, 6f)
        setPadding(LawUi.dp(context, 6f), LawUi.dp(context, 3f), LawUi.dp(context, 6f), LawUi.dp(context, 3f))
        layoutParams = LinearLayout.LayoutParams(LawUi.dp(context, 150f), ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = LawUi.dp(context, 6f) }
        val commit = { val t = text.toString().trim(); if (t != akCur(k, px)) LawSet.setCfg(px + k, t) }
        setOnEditorActionListener { _, _, _ -> commit(); clearFocus(); true }
        setOnFocusChangeListener { _, has -> if (!has) commit() }
    }

    /** [▾] 단추에 적을 글, 뜻이 많은 것부터 */
    private fun akCfgPicks(): List<String> {
        val c = LawSet.cfgOf(ASK_PX)
        val p = akUseAi(c.ai)
        val ai = akAiLabel(p)
        val M = askModels?.optJSONObject(p)
        val m = c.models.optJSONObject(p) ?: JSONObject()
        if (M == null) {
            val mm = m.optString("model")
            return if (mm.isNotEmpty()) listOf("$ai · $mm", ai) else listOf(ai)
        }
        val id = m.optString("model").ifEmpty { if (p != "claude") M.optString("default") else "" }
        val x = akArr(M.optJSONArray("askModels")).firstOrNull { it.optString("id") == id }
        val real = x != null && x.optString("name").isNotEmpty()
        val name = if (real) x!!.optString("name") else id.ifEmpty { if (p != "claude") "$ai 기본" else "앱 기본" }
        val eff = akEffKo(m.optString("effort").ifEmpty { if (p != "claude") M.optString("defaultEffort") else "" })
        val out = arrayListOf("$ai · $name · $eff", "$ai · $name")
        if (real) { out.add("$name · $eff"); out.add(name) }
        out.add(ai)
        return out.distinct()
    }

    /** [▾] 단추 글: 그 줄에서 [파일]·[묻기]와 질문 칸이 쓸 자리를 뺀 나머지에 들어가는 첫째 글 */
    private fun akFitCfgBtn() {
        // 모델 목록이 없으면 받아 와요(받는 동안은 AI 이름만, 오면 모델·추론 수준까지 다시 적어요)
        if (askModels == null && askPinnedWrap.visibility == View.VISIBLE) akNeedModels(auto = true)
        val picks = akCfgPicks()
        askCfgBtn.tooltipText = "${picks[0]} · 누르면 질문에 쓸 AI·모델·추론 수준과 인터넷 검색을 고르는 곳이 열려요."
        val rowW = askCtrlRow.width
        var room = 0f
        if (rowW > 0) {
            val used = askPicBtn.width + askGoBtn.width + LawUi.dp(context, 8f)
            room = rowW - used - max(LawUi.dp(context, 140f).toFloat(), rowW * 0.38f) - (askCfgBtn.paddingLeft + askCfgBtn.paddingRight)
        }
        var t = picks.last()
        if (room > 0) for (p in picks) if (askCfgBtn.paint.measureText("$p ▾") <= room) { t = p; break }
        val label = "$t ▾"
        if (askCfgBtn.text.toString() != label) askCfgBtn.text = label
        askCfgBtn.maxWidth = if (room > 0) max(LawUi.dp(context, 40f), (room + askCfgBtn.paddingLeft + askCfgBtn.paddingRight).roundToInt()) else Int.MAX_VALUE
    }

    // ───────────────────────── 5) 종이 묶음 (paper) 서브탭 (개인용 전용) ─────────────────────────

    /** 종이 묶음 탭 몸통: 이 판례가 종이에 든 묶음, 후보, [종이 묶음 전체 보기] */
    private fun renderPaperSubPane() {
        val p = LawPaper.paneView(context, nav, currentPid, currentNo)
        paperPane = p
        rightBody.addView(p, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    // ───────────────────────── 이 법리만 정리·법리 탭·글자 키 ─────────────────────────

    override val lonePid: String get() = currentPid
    override val loneNo: String get() = currentNo
    override fun lonePrepared(): LawPrompts.PreparedCase? = prepared
    override fun loneMust(): List<String> = LawPrompts.mustList(if (useAI()) run.data["mark"]?.optJSONObject("result") else null)
    override fun loneJump(ids: List<String>) = jumpIds(ids)
    override fun loneShow() {
        if (panelOpen && currentPane() == "note") renderRightPane()
    }

    override fun loneFront(open: Boolean) {
        if (open) setPane("note", true) else loneShow()
        rightBodyScroll.post { rightBodyScroll.scrollTo(0, 0) }
    }

    override fun currentPid(): String = currentPid

    /** 이 판례 오른쪽 판에서 '이 법리만 정리'. 판례를 받는 중이면 다 받은 뒤에 해요. */
    override fun startLone(text: String, ctx: String, from: String, imgKey: String) {
        if (prepared == null) { pendingLone = arrayOf(text, ctx, from, imgKey); return }
        pendingLone = null
        val t = text.replace(Regex("\\s+"), " ").trim()
        if (t.isEmpty()) { nav.toast("고른 곳의 글을 읽지 못해서 판례만 열었어요.", 6000L); return }
        lone?.run(t, ctx, false, from.ifEmpty { "책 PDF" }, "", imgKey)
    }

    /** 판례를 끝내 받지 못했을 때: 기다리던 '이 법리만 정리'는 고른 글만으로 질문 탭에 물어요 */
    private fun loneFailed() {
        val p = pendingLone ?: return
        pendingLone = null
        val t = p[0].replace(Regex("\\s+"), " ").trim()
        if (t.isEmpty()) return
        nav.toast("이 판례의 판결문을 구하지 못해 고른 글을 질문 탭에 물었어요.", 6000L)
        askFromBox("「$t」")
    }

    /** 위 칸의 글을 질문 탭에 보내요. 질문 칸에 쓰던 글은 보낸 뒤 그대로 돌려놔요. 앞 질문의 답을 받는 중이면 질문 칸에 넣어만 둬요. */
    private fun askFromBox(text: String) {
        val t = text.trim()
        if (t.isEmpty()) return
        setPane("ask", true)
        renderRightPane()
        onSubmitAskForTest?.let { it(currentNo, t); return }
        if (Chats.running(askChat.chatId()) != null) {
            askChat.composer.prefill(t)
            nav.toast("앞 질문의 답을 받는 중이에요. 입력 칸에 넣어 두었으니 답이 오면 보내 주세요.", 6000L)
            return
        }
        askChat.askNow(t)
    }

    /** 판결문 메뉴 [이 법리만 정리]: 새 판례 탭에서(틀이 못 열면 이 화면에서) */
    private fun loneTab(text: String, cx: String, from: String) {
        if (prepared == null || currentNo.isEmpty()) { nav.toast("판례를 연 뒤에 쓸 수 있어요."); return }
        val m = nav as? LawNavMore
        if (m != null && text.isNotBlank()) m.openLoneAt(currentNo, text, cx, from, "") else startLone(text, cx, from, "")
    }

    /** 판결문 메뉴 [이 법리 새 탭에서 보기]: 고른 글 3,000자, 그 문장 1,500자(고른 글과 같으면 뺌) */
    private fun openRuleTab(text0: String, cx: String, from: String) {
        val text = text0.replace(Regex("\\s+"), " ").trim()
        if (text.isEmpty()) { nav.toast("법리 글을 찾지 못했어요."); return }
        val t = text.take(3000)
        val c = if (cx.isNotEmpty() && cx != text) cx.take(1500) else ""
        val m = nav as? LawNavMore
        if (m != null) m.openRuleAt(t, currentNo, c, from, "") else nav.openRule(t, currentNo, c, "", true)
    }

    /** 종이 묶음 탭이 열려 있으면 그 묶음을 맨 위로 올려 깜빡이고, 아니면 종이 묶음 창으로 */
    private fun showPaperBlock(g: Int) {
        val p = paperPane
        if (panelOpen && currentPane() == "paper" && p != null) { LawPaper.mark(p, g); return }
        val m = nav as? LawNavMore
        if (m != null) m.openPaperWindow(true, g)
        else { setPane("paper", true); paperPane?.let { LawPaper.mark(it, g) } }
    }

    override fun keyStep(d: Int) = docView.stepLaw(d)

    override fun keyTogglePane() { setPane(null, !panelOpen) }

    override fun keyToggleSet(key: String) = toggleSet(key)

    override fun keyEscape() = docView.clearSelection()

    /** 참조된 판례 표시·AI 형광펜 켜고 끄기. 참조된 판례 답이 없으면 켜지 않고 지금 할 수 있는 것을 알려요. */
    private fun toggleSet(key: String) {
        val c = prepared
        if (key == "showSrc" && !refsOk() && !LawSet.showSrc) {
            when {
                !aiOn() -> nav.toast("AI가 꺼져 있어요. 위의 [AI]에서 켜면 참조된 판례를 볼 수 있어요.")
                c != null && LawPrompts.citedNumbers(c).isEmpty() -> nav.toast("이 판결문에는 참조로 적은 판례가 없어요.")
                c != null && run.state["refs"] == "loading" -> nav.toast("AI가 참조된 판례를 보는 중이에요. 끝나면 켤 수 있어요.")
                useAI() || markTapIdle(run) -> { setPane("src", true); nav.toast("[참조된 판례 보기]를 누르면 AI가 봐요.") }
                else -> nav.toast("판결 읽기가 끝난 뒤에 참조된 판례를 볼 수 있어요.")
            }
            return
        }
        val on: Boolean
        if (key == "showSrc") { LawSet.showSrc = !LawSet.showSrc; on = LawSet.showSrc } else { LawSet.showRole = !LawSet.showRole; on = LawSet.showRole }
        LawSet.save()
        val name = if (key == "showSrc") "참조된 판례 표시" else "AI 형광펜"
        nav.toast("$name${josaOf(name, "을", "를")} ${if (on) "켰어요" else "껐어요"}.")
    }

    internal fun toggleSetForTest(key: String) = toggleSet(key)
    internal fun isPanelOpenForTest(): Boolean = panelOpen

}
