package com.lovemyshelf.lawplayer

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextPaint
import android.text.style.LineHeightSpan
import android.text.style.MetricAffectingSpan
import android.text.style.ReplacementSpan
import android.util.TypedValue
import android.view.ActionMode
import android.view.InputDevice
import android.view.Menu
import android.view.MenuItem
import android.view.MotionEvent
import android.view.PointerIcon
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.OverScroller
import android.widget.PopupWindow
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.text.BreakIterator
import java.util.TreeSet
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * 판결문 화면(왼쪽 판). 웹 화면 없이 StaticLayout과 Canvas로 그립니다.
 * - 판결 읽기 답이 있으면 이유 문단을 법리 상자·적용 상자로 나누고, 어구 형광펜·판례 키워드·당사자 표시·참조 판례 밑줄·조문 링크를 붙입니다.
 * - 화면이 덧붙인 글자(당사자 표시, 빗금, 예외 꺾쇠, 적용 번호)는 위치 계산에서 빼고 원문 글자만 셉니다.
 * - 내가 칠한 형광펜은 판결문 원문의 글자 자리로 저장합니다. 칸(판시사항 등)은 칸 글 전체 기준 {z:"h", sec, a, b, t, k},
 *   이유는 문단·문장 번호 기준 {z:"r", pi, s, a, b, t, k}이고, 글이 조금 달라져도 담아 둔 글(t)로 자리를 다시 찾습니다.
 * - 어구 고친 것은 문장 글(빈칸 뺌)을 열쇠로 글자 자리(끊기·잇기·역할)를 저장합니다.
 * 길이 단위는 dp이고, 웹 화면의 px 값을 그대로 dp로 씁니다.
 */
class LawDocView(ctx: Context) : View(ctx) {

    data class LineInkMetrics(
        val baseline: Float,
        val glyphTop: Float,
        val glyphBot: Float,
        val nextGlyphTop: Float,
        val hlTop: Float,
        val hlBottom: Float,
        val ul1Y: Float,
        val ul2Y1: Float,
        val ul2Y2: Float,
        val waveCenterY: Float
    )

    /** 판결문 맨 위 상태 줄(판결 읽기 답이 없을 때). on: [다시 켜기], again: [다시 묻기], go: [판결 읽기] */
    data class AiBar(val text: String, val on: Boolean = false, val again: Boolean = false, val go: Boolean = false)

    companion object {
        private const val CIRC = "①②③④⑤⑥⑦⑧⑨⑩⑪⑫⑬⑭⑮⑯⑰⑱⑲⑳"
        val ROLE_NAME = mapOf("c" to "결론", "r" to "논거", "p" to "주제", "d" to "예외", "" to "없음")
        val KIND_NAME = mapOf("copy" to "그대로 옮김", "edit" to "고쳐 씀", "none" to "앞선 판례에서 못 찾음")
        /** 내가 칠하기 도구의 차례: 주제·결론·논거·예외·덜 중요한 내용·판례 키워드 + 빨간 밑줄 */
        val HL_PICK = listOf("p", "c", "r", "d", "w", "m", "ul")
        const val HL_UNDO_MAX = 300

        private val HEAD = Regex("^\\s*(\\d+\\.|[가-하]\\.|\\d+\\)|[가-하]\\)|\\(\\d+\\)|\\([가-하]\\)|[①-⑳])\\s*")
        private val CITE_END = Regex("\\s*(\\((?:[^()]|\\([^()]*\\))*?참조\\)\\.?)\\s*$")
        private val CITE_TAIL = Regex("\\s*\\((?:[^()]|\\([^()]*\\))*?참조\\)\\.?\\s*$")
        private val NUM = Regex("\\d{2,4}[가-힣]{1,3}\\d+")
        private val HAS_WORD = Regex("[\\p{L}\\p{N}]")
        private val WS1 = Regex("\\s")
        private val TOK = Regex("[^\\s()\\[\\]{}「」『』,.]")
        private val LAW_CONT = Regex("^(\\s*(?:,|ㆍ|·|및|또는)\\s*)(제\\s*(\\d+)\\s*조(?:\\s*의\\s*(\\d+))?(?:\\s*제\\s*\\d+\\s*항)?(?:\\s*제\\s*\\d+\\s*호)?)")
        private val NO_CITES_A = Regex("\\([^()]*선고[^()]*\\)")
        private val NO_CITES_B = Regex("\\([^()]*참조\\)")

        private val HANJA = mapOf("甲" to "갑", "乙" to "을", "丙" to "병", "丁" to "정", "戊" to "무")
        private val HANGUL = mapOf("갑" to "甲", "을" to "乙", "병" to "丙", "정" to "丁", "무" to "戊")

        /** 당사자 표기: 한글이면 甲→갑, 한자면 갑→甲(글 전체가 한 글자일 때만 바꿈) */
        fun partyChar(s: String?): String {
            val c = s?.trim().orEmpty()
            if (c.isEmpty()) return ""
            return if (LawSet.partyStyle == "hangul") HANJA[c] ?: c else HANGUL[c] ?: c
        }

        fun partyIdx(asCh: String?): Int {
            val c = asCh?.trim().orEmpty()
            if (c.isEmpty()) return -1
            val i = "甲乙丙丁戊".indexOf(c)
            return if (i >= 0) i else "갑을병정무".indexOf(c)
        }

        fun noCites(s0: String): String {
            var s = s0
            while (true) {
                val p = s
                s = NO_CITES_B.replace(NO_CITES_A.replace(s, ""), "")
                if (s == p) return s
            }
        }

        /**
         * 판결 읽기 답이 아직 없을 때 판결문 맨 위에 보일 한 줄을 고릅니다. 값은 판례 화면이 가진 판결 읽기 상태를 그대로 넘깁니다.
         * state: "error" | "loading" | "check" | "", old: 예전 정리라 답이 없음, ok: 쓸 수 있는 답이 있음,
         * tapIdle: 판결 읽기를 누를 때만(또는 다른 일 뒤에) 하도록 되어 있어 아직 시작하지 않음, tapMode: "tap" | "after" | 그 밖,
         * afterNames: 먼저 끝나야 하는 일 이름, running: 지금 읽는 중, willStart: 곧 시작함.
         */
        fun aiStatus(
            aiOff: Boolean, state: String, err: String, old: Boolean, ok: Boolean,
            tapIdle: Boolean, tapMode: String, afterNames: String,
            jobsBusy: Boolean, running: Boolean, willStart: Boolean
        ): AiBar? {
            if (aiOff) return AiBar("AI가 꺼져 있어 판결문 글만 보여요.", on = true)
            if (state == "error") return AiBar("판결 읽기를 하지 못해 판결문 글만 보여요: $err", again = true)
            if (state == "loading") return AiBar("AI가 판결을 읽는 중이에요(1분쯤).")
            if (state == "check") return AiBar("저장해 둔 판결 읽기 답을 찾는 중이에요.")
            if (old) return AiBar("예전 정리라 판결 읽기 답이 없어요.", again = true)
            if (!ok) {
                if (tapIdle) return AiBar(
                    if (tapMode == "tap") "판결 읽기는 누를 때만 해요." else "판결 읽기는 $afterNames 끝나면 해요. 지금 하려면 누르세요.",
                    go = true
                )
                if (jobsBusy) return AiBar("저장해 둔 판결 읽기 답을 찾는 중이에요.")
                if (running) return AiBar("AI가 판결을 읽는 중이에요(1분쯤).")
                if (willStart) return AiBar(if (tapMode == "after") "판결 읽기는 $afterNames 끝나면 해요." else "판결 읽기를 곧 시작해요.")
                return AiBar("아직 판결 읽기 답이 없어요.", again = true)
            }
            return null
        }

        /**
         * StaticLayout의 한 줄에서 글자 위아래와 밑줄·형광펜 높이를 baseline과 FontMetrics(ascent/descent)로 계산합니다.
         * 형광펜과 밑줄이 다음 줄의 윗글자와 겹치지 않도록 다음 줄 글자 윗선 기준으로 한 번 더 묶습니다.
         */
        fun computeLineInkMetrics(sl: StaticLayout, ln: Int, textY: Float, dp: Float): LineInkMetrics {
            val fm = sl.paint.fontMetrics
            val baseline = textY + sl.getLineBaseline(ln)
            val glyphTop = baseline + fm.ascent
            val glyphBot = baseline + fm.descent
            val nextGlyphTop = if (ln + 1 < sl.lineCount) {
                textY + sl.getLineBaseline(ln + 1) + fm.ascent
            } else {
                glyphBot + 12f * dp
            }
            val hlTop = glyphTop - 1.5f * dp
            val hlBottom = min(glyphBot + 1.5f * dp, nextGlyphTop - 2.5f * dp)
            val ul1Y = min(glyphBot + 1.6f * dp, nextGlyphTop - 3.0f * dp)
            val ul2Y1 = min(glyphBot + 1.1f * dp, nextGlyphTop - 4.0f * dp)
            val ul2Y2 = ul2Y1 + 2.0f * dp
            val waveCenterY = min(glyphBot + 2.0f * dp, nextGlyphTop - 3.0f * dp)
            return LineInkMetrics(baseline, glyphTop, glyphBot, nextGlyphTop, hlTop, hlBottom, ul1Y, ul2Y1, ul2Y2, waveCenterY)
        }

        // 화면 색(판결문 내용 색은 웹 판례보기와 같게)
        private val PAPER = Color.parseColor("#ECEEF1")
        private val PANEL = Color.parseColor("#F4F5F7")
        private val LINE = Color.parseColor("#D3D7DD")
        private val STRONG = Color.parseColor("#C5CAD1")
        private val TEXT = Color.parseColor("#333D4B")
        private val SUBTLE = Color.parseColor("#6B7684")
        private val ACCENT = Color.parseColor("#3182F6")
        private val BOX_BG = Color.parseColor("#F7F8FA")
        private val APPLY_BAR = Color.parseColor("#3A8D6E")
        private val APPLY_LAB = Color.parseColor("#2A6B52")
        private val SRC = intArrayOf(Color.parseColor("#3182F6"), Color.parseColor("#0F9D76"), Color.parseColor("#9B59D0"))
        private val WAVE = Color.parseColor("#B7791F")
        private val MUST = Color.parseColor("#7A2E0E")
        private val BSEL = Color.rgb(30, 79, 216)
        private val JUMP = Color.parseColor("#FFE066")
        private val UL_COL = Color.parseColor("#E0322B")
        private val DEL_COL = Color.parseColor("#C0392B")
        private val SELECT_BG = Color.argb(0x4D, 0x33, 0x90, 0xFF)
        private val PB = intArrayOf(Color.parseColor("#378ADD"), Color.parseColor("#1D9E75"), Color.parseColor("#7F77DD"), Color.parseColor("#D85A30"), Color.parseColor("#D4537E"))
        private val PF = intArrayOf(Color.parseColor("#185FA5"), Color.parseColor("#0F6E56"), Color.parseColor("#534AB7"), Color.parseColor("#993C1D"), Color.parseColor("#993556"))
        private val PB0 = Color.parseColor("#888780")
        private val PF0 = Color.parseColor("#5F5E5A")
        private val TAG_STYLE = mapOf(
            "copy" to intArrayOf(Color.parseColor("#E3EEFD"), Color.parseColor("#B8D4FB"), Color.parseColor("#1B4F9C")),
            "edit" to intArrayOf(Color.parseColor("#FFE9B8"), Color.parseColor("#F0D08A"), Color.parseColor("#6B4A00")),
            "none" to intArrayOf(Color.parseColor("#F6E1E1"), Color.parseColor("#E9BDBD"), Color.parseColor("#7A2525")),
            "" to intArrayOf(PANEL, LINE, TEXT)
        )

        // 블록 종류
        private const val K_BAR = 0
        private const val K_TITLE = 1
        private const val K_META = 2
        private const val K_H2 = 3
        private const val K_PARA = 4
        private const val K_LAW = 5
        private const val K_APPLY = 6
        private const val K_NOTE = 7

        // 덧붙인 글자가 어느 원문 글자에 딸렸는지(그 글자를 감싼 표시가 이 글자도 감쌈)
        private const val AT_NONE = 0
        private const val AT_PREV = 1
        private const val AT_NEXT = 2
    }

    // ───────────────────────── 시험·다른 화면이 쓰는 모양 ─────────────────────────

    enum class BlockKind { BAR, TITLE, META, H2, PARA, LAW, APPLY, NOTE }

    /** AI 어구 하나(블록 화면 글 기준 자리). sentId·chunkIdx는 법리 문장 번호와 그 문장 안 덩어리 차례 */
    data class AiSpan(
        val start: Int,
        val end: Int,
        val role: String,
        val lite: Boolean = false,
        val sentId: String = "",
        val chunkIdx: Int = 0
    )

    /** 블록 하나를 밖에서 볼 때의 모양(시험용). text는 화면 글, aiSpans는 법리 상자의 AI 어구 */
    data class DocBlock(
        val kind: BlockKind,
        val text: String,
        val isLaw: Boolean,
        val isApply: Boolean,
        val sec: String,
        val pi: Int,
        val aiSpans: List<AiSpan>,
        val sentIds: List<String>
    )

    // ───────────────────────── 밖으로 알리는 곳 ─────────────────────────

    /** 예전 연결(조문 링크). onOpenLaw가 없을 때만 부릅니다. */
    var onLinkTap: ((no: String, law: String, jo: String, label: String) -> Unit)? = null
    /** 조문 링크를 눌렀을 때: 법 이름, 조 6자리(조 4자리 + '조의' 2자리), 보이는 이름 */
    var onOpenLaw: ((name: String, jo6: String, label: String) -> Unit)? = null
    /** 조문 메뉴 [이 조문 새 탭에서 보기]: 법 이름, 조 6자리, 판결 선고일(숫자 8자리). 열지 못했으면 false */
    var onOpenArtTab: ((name: String, jo6: String, ymd: String) -> Boolean)? = null
    /** [이 조문 새 탭에서 보기]로 열지 못했을 때(오른쪽 판 법조문 탭의 그 조문으로). 없으면 조문 링크를 누른 것과 같게 */
    var onArtMenuFail: ((law: String, jo6: String) -> Unit)? = null
    var onHlChanged: ((JSONArray) -> Unit)? = null
    var onEditsChanged: ((cut: JSONObject, role: JSONObject) -> Unit)? = null
    var onUndoRedoChanged: ((Boolean, Boolean) -> Unit)? = null
    /** 도구(색·지우개·범위)나 잡은 띠가 바뀌었을 때. 도구 줄을 다시 그리면 됩니다. */
    var onToolChanged: (() -> Unit)? = null
    /** 예전 연결. onRule·onLone이 없을 때만 부릅니다. */
    var onOpenRuleTab: ((String) -> Unit)? = null
    var onOpenLoneTab: ((String) -> Unit)? = null
    /** [이 법리 새 탭에서 보기]: 고른 글(또는 누른 어구), 곁들이는 문장(없으면 "") */
    var onRule: ((text: String, ctx: String) -> Unit)? = null
    /** [이 법리만 정리]: 고른 글(또는 누른 어구), 곁들이는 문장(없으면 "") */
    var onLone: ((text: String, ctx: String) -> Unit)? = null
    /** [이 판례 보며 AI에게 묻기]: 그 문장 글. 받는 쪽이 오른쪽 판 질문 탭(판례 옆 AI 채팅)에 인용으로 붙여요. */
    var onAskPrefill: ((String) -> Unit)? = null
    /** [이 법리 AI에게 질문하기]: 고른 글(또는 누른 어구·문장)과 이 판결의 사건번호(없으면 ""). 새 AI 채팅 탭의 질문 칸에 넣어요. */
    var onAskAi: ((text: String, no: String) -> Unit)? = null
    /** [종이 묶음 후보 보기]: 이 문장과 이어지는 사실·적용 묶음 번호(1부터, 없으면 0) */
    var onShowPaper: ((Int) -> Unit)? = null
    /** 짧은 알림. onSay가 없으면 onCopied로 보냅니다. */
    var onCopied: ((String) -> Unit)? = null
    var onSay: ((msg: String, ms: Int) -> Unit)? = null
    /** 법리 문장을 골랐을 때(누르기, Z·X) 그 문장 번호 */
    var onSrcSentenceTap: ((String) -> Unit)? = null
    /** 보기(all | reason | law)가 판결문 안에서 바뀌었을 때(오른쪽에서 누른 문장이 '법리만'에 없어 '판결이유만'으로 바꿈) */
    var onViewChanged: ((String) -> Unit)? = null
    var onAiTurnOn: (() -> Unit)? = null
    var onAiPressMark: (() -> Unit)? = null
    var onOpenKeys: (() -> Unit)? = null
    var onOpenUrl: ((String) -> Unit)? = null
    /** 참조판례(사건번호)를 아직 받는 중인지. 법리 상자 이름표 '앞선 판례 받는 중'에 씁니다. */
    var isCaseLoading: ((String) -> Boolean)? = null

    // ───────────────────────── 판결 데이터 ─────────────────────────

    private class LawItem(val id: String, val t: String, val gap: String, val mk: JSONObject)
    private class Part(val kind: Int, val text: String = "") {   // kind 0 글, 1 법리, 2 적용
        var cite = ""
        val nums = ArrayList<String>()
        val items = ArrayList<LawItem>()
        val sents = ArrayList<Int>()
    }
    private class Par(val pi: Int, val parts: List<Part>)
    private class Sent(
        val id: String, val t: String, val gap: String, val mk: JSONObject, val part: Part,
        val kind: String, val from: String, val diff: List<String>
    )
    private class Chunk(val a: Int, val b: Int, val to: Int, val role: String, val lite: Boolean, val fixed: Boolean, val ai: Boolean)
    private class ChunkRes(val list: List<Chunk>, val cite: String?)

    private var cur: LawPrompts.PreparedCase? = null
    private var markRes: JSONObject? = null
    private var refsResObj: JSONObject? = null
    private var factsResObj: JSONObject? = null
    private var othersCount = 0
    private var aiBar: AiBar? = null
    private var laws: List<Par> = emptyList()
    private val sents = ArrayList<Sent>()
    private var lawsBuiltWithAi = false
    private var reasonLines: List<String> = emptyList()

    private var viewMode = "all"     // all | reason | law
    private var srcFilter = "all"    // all | copy | edit | none
    private var sel = -1

    // 사람이 고친 어구(문장 글 열쇠)와 예전 방식으로 고친 색(어구 글 열쇠)
    private val edits = LinkedHashMap<String, JSONObject>()
    private val roleFix = LinkedHashMap<String, String>()
    private var editsLegacy: JSONObject? = null

    // 내가 칠한 것
    private var hls = ArrayList<JSONObject>()
    private val hlUndo = ArrayList<List<JSONObject>>()
    private val hlRedo = ArrayList<List<JSONObject>>()
    private var hlPre: List<JSONObject>? = null
    private var hlTool = ""          // p c r d w m ul er
    private var hlRange = ""         // rect | lasso
    private var hlSels = ArrayList<Int>()
    private var hlCut = -1

    // ───────────────────────── 여는 함수(판례 화면이 부름) ─────────────────────────

    fun setCaseData(
        c: LawPrompts.PreparedCase,
        mark: JSONObject?,
        hls: JSONArray,
        filter: String,
        refs: JSONObject?,
        facts: JSONObject?,
        edits: JSONObject?
    ) {
        closeMenu()
        clearTextSelection()
        jumpRanges = emptyList()
        cur = c
        markRes = mark
        refsResObj = refs
        factsResObj = facts
        reasonLines = c.reason.split("\n")
        othersCount = 0
        viewMode = if (filter in listOf("all", "reason", "law")) filter else "all"
        srcFilter = "all"
        sel = -1
        loadEdits(edits)
        hlReset()
        loadHls(hls)
        scroller.forceFinished(true)
        scrollYPos = 0f
        posWant = -1f
        posAgainY = -1f
        rebuild()
        notifyUndoRedo()
        onToolChanged?.invoke()
    }

    /** 판결 읽기 답이 새로 오면 이유를 다시 나눠 그립니다. */
    fun updateMarkResult(mark: JSONObject?) {
        markRes = mark
        if (cur != null) rebuild()
    }

    fun updateRefsResult(refs: JSONObject?) {
        refsResObj = refs
        if (cur == null) return
        analyse()
        render()
    }

    fun updateFactsResult(facts: JSONObject?) {
        factsResObj = facts
        if (cur != null) render()
    }

    /** 저장해 둔 어구 고친 것을 받아 그 판례 몫을 바꿔 끼우고 다시 그립니다. */
    fun updateEdits(e: JSONObject?) {
        loadEdits(e)
        if (cur != null) render()
    }

    /** 판결문 맨 위 상태 줄(판결 읽기 답이 없을 때만 보임). null이면 줄 없음 */
    fun setAiBar(bar: AiBar?) {
        aiBar = bar
        if (cur != null) render()
    }

    /** 같은 사건번호의 다른 판결 수(메타 줄 끝에 붙음) */
    fun setOthersCount(n: Int) {
        othersCount = max(0, n)
        if (cur != null) render()
    }

    /** 보기: all(판결문 전체) | reason(판결이유만) | law(법리만). 바꾸면 맨 위로 갑니다. */
    fun setFilterMode(mode: String) {
        val m = if (mode in listOf("all", "reason", "law")) mode else "all"
        if (cur == null) { viewMode = m; return }
        setView(m, false)
    }

    fun getFilterMode(): String = viewMode

    /** 출처 거르기: all | copy | edit | none. 참조 판례 표시가 꺼져 있으면 all처럼 그립니다. */
    fun setSrcFilter(kind: String) {
        srcFilter = if (kind in listOf("all", "copy", "edit", "none")) kind else "all"
        if (cur != null) render()
    }

    fun getSrcFilter(): String = if (srcOn()) srcFilter else "all"

    /** 고른 법리 문장(파란 테두리)을 바꾸거나 지웁니다. */
    fun setSelectedSentence(sentId: String?) {
        sel = if (sentId.isNullOrEmpty()) -1 else sents.indexOfFirst { it.id == sentId }
        invalidate()
    }

    fun selectedSentId(): String = sents.getOrNull(sel)?.id ?: ""

    /** 법리 문장이 사실·적용 답의 몇째 묶음에 드는지(1부터, 없으면 0) */
    fun factsGroupOf(id: String): Int {
        val gs = factsResObj?.optJSONArray("groups") ?: return 0
        for (i in 0 until gs.length()) {
            val g = gs.optJSONObject(i) ?: JSONObject()
            val ids = ArrayList<String>()
            ids.addAll(strs(g.optJSONArray("law")))
            ids.addAll(strs(g.optJSONArray("apply")))
            for (key in listOf("realFacts", "realApply")) {
                val arr = g.optJSONArray(key) ?: continue
                for (j in 0 until arr.length()) arr.optJSONObject(j)?.let { ids.addAll(strs(it.optJSONArray("ids"))) }
            }
            if (id in ids) return i + 1
        }
        return 0
    }

    // ── 형광펜 도구(도구 줄이 부름) ──

    /** 색(p c r d w m), 빨간 밑줄(ul), 지우개(er), 끔(""). 켜면 범위 도구는 꺼지고 잡은 띠는 풀립니다. */
    fun setActiveTool(toolCode: String) {
        hlTool = toolCode
        if (hlTool.isNotEmpty()) hlRange = ""
        hlCut = -1
        hlSelect(emptyList())
        onToolChanged?.invoke()
    }

    fun getActiveTool(): String = hlTool

    /** 범위로 고르기: rect | lasso | "". 켜면 색·지우개는 꺼집니다(잡은 띠는 그대로). */
    fun setScopeMode(mode: String) {
        hlRange = if (mode == "rect" || mode == "lasso") mode else ""
        if (hlRange.isNotEmpty()) hlTool = ""
        onToolChanged?.invoke()
    }

    fun getScopeMode(): String = hlRange

    /** 도구 줄을 닫을 때: 켜 둔 색·지우개·범위 도구를 끄고 잡은 띠를 풉니다. */
    fun toolsOff() {
        hlTool = ""
        hlRange = ""
        hlCut = -1
        rgPts.clear()
        hlSelect(emptyList())
        invalidate()
        onToolChanged?.invoke()
    }

    /** 도구 줄 끝의 안내 글 */
    fun hlHint(): String {
        if (hlRange.isNotEmpty()) return (if (hlRange == "rect") "판결문 위를 끌어 네모를 그리면" else "판결문 위를 끌어 올가미를 그리면") +
            " 그 안의 표시가 한꺼번에 잡혀요. 한 번 쓰면 저절로 꺼져요."
        if (hlTool.isNotEmpty()) return "판결문 글을 끌면 칠해지고, 칠한 곳을 한 번 누르면 색을 바꾸거나 지울 수 있고, [끊기]를 누른 뒤 그 띠 안의 글자 자리를 누르면 그 자리에서 둘로 나눠요."
        return "쓸 색을 먼저 고르세요. 태블릿에서는 두 손가락으로 넘겨 읽어요."
    }

    fun canUndoHl(): Boolean = hlUndo.isNotEmpty()
    fun canRedoHl(): Boolean = hlRedo.isNotEmpty()
    fun undoHl() = hlStep(hlUndo, hlRedo)
    fun redoHl() = hlStep(hlRedo, hlUndo)

    /** 설정(형광펜·키워드·당사자 표기·글자 크기 등)이 바뀌면 다시 그립니다. */
    fun onStyleSettingsChanged() {
        if (cur == null) return
        if (useAI() != lawsBuiltWithAi) rebuild() else render()
    }

    /** Esc: 고른 법리 문장과 메뉴를 풉니다. */
    fun clearSelection() {
        sel = -1
        closeMenu()
        clearTextSelection()
        invalidate()
    }

    /** 예전 이름. 오른쪽 카드의 문장 번호로 왼쪽 판결문을 옮깁니다. */
    fun scrollToSentence(sentId: String) {
        if (!jumpIds(listOf(sentId))) say("왼쪽 판결문에서 그 문장을 찾지 못했어요.", 2600)
    }

    /** 예전 이름. Z·X: 법리 문장을 하나씩 고릅니다. */
    fun stepLaw(dir: Int) = step(dir)

    /** 예전 이름. 판례 키워드로 갑니다. */
    fun scrollToKeyword(kw: String) {
        if (!jumpText(kw)) say("왼쪽 판결문에서 이 말을 찾지 못했어요.", 2600)
    }

    /** 끌어 고른 글(화면 글 그대로). 없으면 "" */
    fun selectedText(): String = textSelString()

    // ───────────────────────── 판결 데이터 → 법리·적용 문장 ─────────────────────────

    private fun useAI(): Boolean = LawSet.isAiEnabled() && markRes?.optJSONArray("law") != null
    private fun srcOn(): Boolean = LawSet.showSrc && refsResObj != null
    private fun mustOn(): Boolean = LawSet.mustStyle != "off"

    private fun strs(a: JSONArray?): List<String> {
        if (a == null) return emptyList()
        val out = ArrayList<String>(a.length())
        for (i in 0 until a.length()) {
            val v = a.opt(i)
            if (v != null && v != JSONObject.NULL) out.add(v.toString())
        }
        return out
    }

    private fun rebuild() {
        val c = cur ?: return
        val ai = useAI()
        laws = if (ai) findLawAI(c.reason, markRes!!) else c.reason.split("\n").mapIndexed { pi, p -> Par(pi, listOf(Part(0, p))) }
        lawsBuiltWithAi = ai
        sel = -1
        analyse()
        render()
        // 읽던 자리로 돌려놓은 뒤 AI 표시가 와서 글 길이가 바뀌었으면 한 번 더 그 자리로
        if (posAgainY >= 0f) { val y = posAgainY; posAgainY = -1f; applyReadPos(y) }
    }

    // ───────────────────────── 읽던 자리 ─────────────────────────

    private var posWant = -1f      // 아직 글 높이를 몰라 맞추지 못한 자리
    private var posAgainY = -1f    // 다음에 글을 다시 짤 때 한 번 더 맞출 자리

    /** 지금 읽는 자리(판결문 스크롤 px) */
    fun readPos(): Float = scrollYPos

    /** 그 자리로 바로 가요(끝을 넘으면 끝). 다음에 글을 다시 짤 때 한 번 더 맞춰요. */
    fun setReadPos(y: Float) {
        scroller.forceFinished(true)
        posAgainY = if (y > 0f) y else -1f
        applyReadPos(y)
    }

    private fun applyReadPos(y: Float) {
        if (y <= 0f) { posWant = -1f; if (scrollYPos != 0f) { scrollYPos = 0f; invalidate() }; return }
        if (contentH <= 0f || height <= 0) { posWant = y; return }
        posWant = -1f
        scrollYPos = y.coerceIn(0f, maxScrollY())
        invalidate()
    }

    private fun findLawAI(reason: String, r: JSONObject): List<Par> {
        val lawSet = strs(r.optJSONArray("law")).toHashSet()
        val appSet = strs(r.optJSONArray("apply")).filter { it !in lawSet }.toHashSet()
        val mm = HashMap<String, JSONObject>()
        val am = HashMap<String, JSONObject>()
        r.optJSONArray("marks")?.let { a -> for (i in 0 until a.length()) a.optJSONObject(i)?.let { m -> val id = m.optString("id"); if (id.isNotEmpty()) mm[id] = m } }
        r.optJSONArray("applyMarks")?.let { a -> for (i in 0 until a.length()) a.optJSONObject(i)?.let { m -> val id = m.optString("id"); if (id.isNotEmpty()) am[id] = m } }
        val out = ArrayList<Par>()
        reason.split("\n").forEachIndexed { pi, p ->
            val parts = ArrayList<Part>()
            var last = 0
            var curPart: Part? = null
            fun close() { curPart?.let { parts.add(it) }; curPart = null }
            LawPrompts.sentRanges(p).forEachIndexed { si, rg ->
                val a = rg.first
                val b = rg.last + 1
                val id = "p${pi}s$si"
                val isLaw = id in lawSet
                val isApp = !isLaw && id in appSet
                if (!isLaw && !isApp) {
                    close(); parts.add(Part(0, p.substring(last, b))); last = b
                    return@forEachIndexed
                }
                var pre = p.substring(last, a)
                var body = p.substring(a, b)
                if (curPart == null) {
                    val hm = HEAD.find(body)
                    if (hm != null && hm.range.first == 0) { pre += hm.value; body = body.substring(hm.value.length) }
                }
                var cite = ""
                if (isLaw) {
                    val cm = CITE_END.find(body)
                    if (cm != null) { cite = cm.groupValues[1]; body = body.substring(0, cm.range.first) }
                }
                var gap = ""
                val c0 = curPart
                if (c0 != null && (c0.kind == 1) == isLaw && (c0.kind == 2) == isApp && pre.isBlank()) gap = pre
                else {
                    close()
                    if (pre.isNotEmpty()) parts.add(Part(0, pre))
                    curPart = Part(if (isLaw) 1 else 2)
                }
                val cp = curPart!!
                cp.items.add(LawItem(id, body.trimEnd(), gap, (if (isLaw) mm[id] else am[id]) ?: JSONObject()))
                if (cite.isNotEmpty()) {
                    cp.cite = cite
                    NUM.findAll(cite).forEach { cp.nums.add(it.value) }
                    close()
                }
                last = b
            }
            close()
            if (last < p.length) parts.add(Part(0, p.substring(last)))
            out.add(Par(pi, parts))
        }
        return out
    }

    /** 법리 문장 하나 = AI 답의 문장 하나. 판례 참조 표시도 참조 답(src) 그대로입니다. */
    private fun analyse() {
        sents.clear()
        val src = HashMap<String, JSONObject>()
        refsResObj?.optJSONArray("src")?.let { a ->
            for (i in 0 until a.length()) a.optJSONObject(i)?.let { x -> val id = x.optString("id"); if (id.isNotEmpty()) src[id] = x }
        }
        for (par in laws) for (part in par.parts) {
            if (part.kind != 1) continue
            part.sents.clear()
            for (it in part.items) {
                val s = src[it.id] ?: JSONObject()
                val k0 = s.optString("kind")
                val kind = if (k0 in listOf("copy", "edit", "none")) k0 else "none"
                val from = if (kind == "none") "" else WS1.replace(s.optString("case"), "")
                val diff = strs(s.optJSONArray("diff")).map { d -> d.trim() }.filter { d -> d.isNotEmpty() }
                part.sents.add(sents.size)
                sents.add(Sent(it.id, it.t, it.gap, it.mk, part, kind, from, diff))
            }
        }
        migrateLegacy()
    }

    /** 출처 판례마다 밑줄 색 하나(나온 차례대로 파랑·초록·보라를 돌려 씀) */
    private fun srcColor(no: String): Int {
        val nos = LinkedHashSet<String>()
        for (s in sents) if (s.from.isNotEmpty()) nos.add(s.from)
        val i = nos.indexOf(no)
        return if (i < 0) 0 else i % SRC.size
    }

    // ── 어구 덩어리: AI가 나눈 어구와 역할 위에 사람이 고친 것을 덮어요 ──

    private fun editKey(s: Sent): String = (cur?.no ?: "") + "|" + WS1.replace(s.t, "")
    private fun roleKey(t: String, from: Int, to: Int): String {
        val flat = WS1.replace(t.substring(from, to), "")
        return (cur?.no ?: "") + "|" + if (flat.length > 120) flat.substring(0, 120) else flat
    }

    private fun intList(a: JSONArray?): MutableList<Int> {
        val out = ArrayList<Int>()
        if (a == null) return out
        for (i in 0 until a.length()) {
            val v = a.opt(i)
            val n = when (v) { is Number -> v.toInt(); is String -> v.toIntOrNull(); else -> null }
            if (n != null) out.add(n)
        }
        return out
    }

    /** 문장의 고친 것(글자 자리). 예전 기록(어절 번호)은 그 어절 첫 글자 자리로 옮겨 둡니다. */
    private fun editsOf(s: Sent): JSONObject? {
        val key = editKey(s)
        val e = edits[key] ?: return null
        if (e.optInt("v", 0) != 2) {
            val w = Regex("\\S+").findAll(s.t).map { it.range.first }.toList()
            fun at(i: Int): Int? = if (i >= 0 && i < w.size) w[i] else null
            val role = JSONObject()
            e.optJSONObject("role")?.let { r -> r.keys().forEach { k -> val p = k.toIntOrNull()?.let { at(it) }; if (p != null) role.put(p.toString(), r.opt(k)) } }
            e.put("cut", JSONArray(intList(e.optJSONArray("cut")).mapNotNull { at(it) }))
            e.put("join", JSONArray(intList(e.optJSONArray("join")).mapNotNull { at(it) }))
            e.put("role", role)
            e.put("v", 2)
            editsDirty = true
        }
        return e
    }

    private var editsDirty = false

    private fun chunks(s: Sent): ChunkRes {
        val t = s.t
        val n = t.length
        if (t.isBlank()) return ChunkRes(emptyList(), null)
        class Sp(val from: Int, val to: Int, val role: String, val lite: Boolean)
        val spans = ArrayList<Sp>()
        var pos = 0
        var cite: String? = null
        s.mk.optJSONArray("chunks")?.let { arr ->
            for (i in 0 until arr.length()) {
                val c = arr.optJSONObject(i) ?: continue
                val raw = c.opt("text")?.takeIf { it != JSONObject.NULL }?.toString() ?: ""
                val tx = CITE_TAIL.replaceFirst(raw, "")
                val r0 = c.optString("role")
                val role = if (r0 in listOf("c", "r", "p", "d")) r0 else ""
                if (tx != raw && role.isNotEmpty()) cite = role
                val r = if (tx.isNotBlank()) findAny(t, tx, pos) else null
                if (r == null) continue
                spans.add(Sp(r.first, r.last + 1, role, c.opt("lite") == true))
                pos = r.last + 1
            }
        }
        val e = editsOf(s)
        val bset = TreeSet<Int>()
        bset.add(0)
        for (sp in spans) { bset.add(sp.from); bset.add(sp.to) }
        intList(e?.optJSONArray("cut")).forEach { p -> if (p in 1 until n) bset.add(p) }
        intList(e?.optJSONArray("join")).forEach { p ->
            for (q in bset.toList()) {
                if (q > 0 && q <= p && !HAS_WORD.containsMatchIn(t.substring(min(q, n), min(max(p, q), n)))) bset.remove(q)
            }
        }
        val bs = bset.filter { it in 0 until n }.sorted().toMutableList()
        bs.add(n)
        val segs = ArrayList<IntArray>()
        for (k in 0 until bs.size - 1) {
            var a = bs[k]
            var b = bs[k + 1]
            while (a < b && t[a].isWhitespace()) a++
            while (b > a && t[b - 1].isWhitespace()) b--
            if (a >= b) continue
            if (!HAS_WORD.containsMatchIn(t.substring(a, b)) && segs.isNotEmpty()) { segs[segs.size - 1][1] = b; continue }
            segs.add(intArrayOf(a, b))
        }
        val role = e?.optJSONObject("role")
        val list = segs.map { (a, b) ->
            var best: Sp? = null
            for (sp in spans) if (a >= sp.from && a < sp.to && (best == null || sp.from >= best.from)) best = sp
            val sp = best ?: spans.firstOrNull { it.from < b && a < it.to }
            val to = b - if (t[b - 1] == ',' && b - 1 > a) 1 else 0
            val fx = role != null && role.has(a.toString())
            val rf = roleFix[roleKey(t, a, b)]
            val r = when {
                fx -> role!!.opt(a.toString())?.takeIf { it != JSONObject.NULL }?.toString() ?: ""
                rf != null -> rf
                else -> sp?.role ?: ""
            }
            Chunk(a, b, to, r, !fx && rf == null && sp?.lite == true, fx || rf != null, !fx && rf == null && sp != null)
        }
        return ChunkRes(list, cite)
    }

    // ── 찾기: 그대로 → 띄어쓰기 느슨하게 → 띄어쓰기·문장부호 빼고 → 가장 비슷한 곳 ──

    private fun findIn(t: String, s: String, from: Int = 0): IntRange? = LawPrompts.findIn(t, s, from)
    private fun findAny(t: String, s: String, from: Int = 0): IntRange? = LawPrompts.findAny(t, s, from)

    /** 가장 비슷한 곳과 그 점수(2글자 묶음 겹침 비율). 여러 곳 가운데 하나를 고를 때 점수를 견줍니다. */
    private fun findNearScored(t: String, s: String): Pair<IntRange, Double>? {
        val r = LawPrompts.findNear(t, s, 0) ?: return null
        return r to diceScore(t, s)
    }

    private fun normSkip(ch: Char): Boolean {
        if (ch.isWhitespace()) return true
        return when (Character.getType(ch)) {
            Character.DASH_PUNCTUATION.toInt(), Character.START_PUNCTUATION.toInt(), Character.END_PUNCTUATION.toInt(),
            Character.CONNECTOR_PUNCTUATION.toInt(), Character.OTHER_PUNCTUATION.toInt(), Character.INITIAL_QUOTE_PUNCTUATION.toInt(),
            Character.FINAL_QUOTE_PUNCTUATION.toInt(), Character.MATH_SYMBOL.toInt(), Character.CURRENCY_SYMBOL.toInt(),
            Character.MODIFIER_SYMBOL.toInt(), Character.OTHER_SYMBOL.toInt() -> true
            else -> false
        }
    }

    private fun normStr(s: String): String {
        val sb = StringBuilder(s.length)
        for (ch in s) if (!normSkip(ch)) sb.append(ch.lowercaseChar())
        return sb.toString()
    }

    /** findNear가 고른 자리의 점수: 같은 폭 창 가운데 2글자 묶음이 가장 많이 겹치는 곳의 비율 */
    private fun diceScore(t: String, s: String): Double {
        val q = normStr(s)
        val tt = normStr(t)
        if (q.length < 4) return 0.0
        val w = min(q.length, tt.length)
        if (w < 2) return 0.0
        val want = HashMap<String, Int>()
        for (i in 0 until q.length - 1) { val g = q.substring(i, i + 2); want[g] = (want[g] ?: 0) + 1 }
        val have = HashMap<String, Int>()
        var common = 0
        fun add(g: String) { val h = have[g] ?: 0; if (h < (want[g] ?: 0)) common++; have[g] = h + 1 }
        fun rm(g: String) { val h = (have[g] ?: 0) - 1; have[g] = h; if (h < (want[g] ?: 0)) common-- }
        for (i in 0 until w - 1) add(tt.substring(i, i + 2))
        val denom = ((q.length - 1) + (w - 1)).toDouble()
        var best = common
        for (st in 1..tt.length - w) {
            rm(tt.substring(st - 1, st + 1))
            add(tt.substring(st + w - 2, st + w))
            if (common > best) best = common
        }
        return 2.0 * best / denom
    }

    // ── 조문 링크: 판결 읽기 답이 준 조문 언급(laws)을 원문에서 찾은 곳에만 ──

    private class LawRef(val from: Int, val to: Int, val name: String, val jo6: String, val old: Boolean, val label: String)
    private class AiLaw(val text: String, val name: String, val jo6: String, val old: Boolean, val label: String)

    private var aiLawsCache: List<AiLaw>? = null

    private fun aiLaws(): List<AiLaw> {
        aiLawsCache?.let { return it }
        val out = ArrayList<AiLaw>()
        val arr = if (useAI()) markRes?.optJSONArray("laws") else null
        if (arr != null) for (i in 0 until arr.length()) {
            val x = arr.optJSONObject(i) ?: continue
            val text = x.optString("text").trim()
            val name = x.optString("name").replace(Regex("[「」｢｣]"), "").replace(Regex("^구\\s+"), "").trim()
            val jo = x.opt("jo")?.toString()?.trim()?.let { Regex("^-?\\d+").find(it)?.value?.toIntOrNull() } ?: 0
            val ui = x.opt("ui")?.toString()?.trim()?.let { Regex("^-?\\d+").find(it)?.value?.toIntOrNull() } ?: 0
            if (text.isEmpty() || name.isEmpty() || jo <= 0 || jo >= 10000 || ui < 0 || ui > 99) continue
            val old = x.opt("old") == true
            val jo6 = jo.toString().padStart(4, '0') + ui.toString().padStart(2, '0')
            out.add(AiLaw(text, name, jo6, old, "${if (old) "구 " else ""}$name 제${jo}조${if (ui > 0) "의$ui" else ""}"))
        }
        aiLawsCache = out
        return out
    }

    private fun aiLawRefs(t: String): List<LawRef> {
        val laws0 = aiLaws()
        if (laws0.isEmpty() || t.isEmpty()) return emptyList()
        val out = ArrayList<LawRef>()
        val taken = BooleanArray(t.length)
        for (r in laws0.sortedByDescending { it.text.length }) {
            var from = 0
            while (from < t.length) {
                val m = findIn(t, r.text, from) ?: break
                val a = m.first
                val b = m.last + 1
                if (b <= a) break
                if ((a until b).none { taken[it] }) {
                    for (i in a until b) taken[i] = true
                    out.add(LawRef(a, b, r.name, r.jo6, r.old, r.label))
                }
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
                if ((a until b).none { taken[it] } && jo > 0 && jo < 10000 && ui <= 99) {
                    for (x in a until b) taken[x] = true
                    val jo6 = jo.toString().padStart(4, '0') + ui.toString().padStart(2, '0')
                    out.add(i + 1, LawRef(a, b, r.name, jo6, r.old, "${if (r.old) "구 " else ""}${r.name} 제${jo}조${if (ui > 0) "의$ui" else ""}"))
                }
            }
            i++
        }
        return out
    }

    // ── 실제 적용 줄 번호: 오른쪽 '실제 적용' 줄이 다루는 어구 바로 앞에 ①② ──

    private fun applyNums(): Map<String, MutableList<IntArray>> {
        val out = HashMap<String, MutableList<IntArray>>()
        val gs = factsResObj?.optJSONArray("groups") ?: return out
        var n = 0
        for (gi in 0 until gs.length()) {
            val g = gs.optJSONObject(gi) ?: continue
            val ra = g.optJSONArray("realApply") ?: continue
            for (ai in 0 until ra.length()) {
                val a = ra.optJSONObject(ai) ?: continue
                val req = a.opt("req")
                val fact = a.opt("fact")
                fun truthy(v: Any?) = v != null && v != JSONObject.NULL && v != false && v.toString().isNotEmpty() && v != 0
                if (!truthy(req) && !truthy(fact)) continue
                n++
                val tx = a.optString("chunk").trim()
                if (tx.isEmpty()) continue
                val law = a.optString("law")
                val all = sents.filter { it.id == law } + sents.filter { it.id != law }
                var hit = false
                for (s in all) {
                    val r = findIn(s.t, tx, 0)
                    if (r != null) { out.getOrPut(s.id) { ArrayList() }.add(intArrayOf(r.first, n)); hit = true; break }
                }
                if (!hit) {
                    var best: Pair<Sent, Pair<IntRange, Double>>? = null
                    for (s in all) {
                        val r = findNearScored(s.t, tx) ?: continue
                        if (best == null || r.second > best.second.second) best = s to r
                    }
                    best?.let { out.getOrPut(it.first.id) { ArrayList() }.add(intArrayOf(it.second.first.first, n)) }
                }
            }
        }
        return out
    }

    // ───────────────────────── 화면 블록 만들기 ─────────────────────────

    private class BgOp(val s: Int, val e: Int, val color: Int, val radius: Float, val padV: Float, val clone: Boolean)
    private class MarkOp(val s: Int, val e: Int, val color: Int, val wavy: Boolean)
    private class MustOp(val s: Int, val e: Int, val kw: String)
    private class LrefOp(val s: Int, val e: Int, val ref: LawRef, val text: String)
    private class ChipOp(val s: Int, val e: Int, val col: Int)
    private class SentOp(val k: Int, val s: Int, val e: Int)
    private class SegOp(val k: Int, val ci: Int, val s: Int, val e: Int, val title: String, val role: String, val lite: Boolean)
    private class BadgeOp(val s: Int, val e: Int, val n: Int)
    private class HlOp(val s: Int, val e: Int, val idx: Int, val k: String)
    private class LinkOp(val s: Int, val e: Int, val url: String)
    private class Btn(val label: String, val act: String, val title: String = "") { val rect = RectF(); var layout: StaticLayout? = null }
    private class Tag(val kind: String, val text: String) { val rect = RectF(); var layout: StaticLayout? = null }
    private class ChipEnd(val asCh: String, val col: Int, val name: Boolean)

    /** 하이라이트 대상 덩어리: 칸 글(h), 이유 일반 문단(r), 법리 상자의 문장(s) */
    private inner class UnitRef(val kind: Int, val sec: String, val pi: Int, val k: Int, val docStart: Int, val blk: Blk, val idx: Int) {
        var docEnd = docStart
        var text = ""
        var parOff = -1
    }

    private inner class Blk(val kind: Int) {
        var sec = ""
        var pi = -1
        var part: Part? = null
        var fontDp = 15f
        var lh = 1.85f
        var baseWeight = 400
        var baseColor = TEXT
        var mTop = 0f
        var mBot = 0f
        var disp = ""
        var dd = IntArray(0)
        var att = IntArray(0)
        var fg = IntArray(0)
        var wt = IntArray(0)
        var fg0 = IntArray(0)
        var wt0 = IntArray(0)
        var sz = FloatArray(0)
        var prevDoc = IntArray(0)
        var nextDoc = IntArray(0)
        val spacers = ArrayList<IntArray>()
        val bgs = ArrayList<BgOp>()
        val marks = ArrayList<MarkOp>()
        val musts = ArrayList<MustOp>()
        val lrefs = ArrayList<LrefOp>()
        val chips = ArrayList<ChipOp>()
        val sentOps = ArrayList<SentOp>()
        val segOps = ArrayList<SegOp>()
        val badges = ArrayList<BadgeOp>()
        val units = ArrayList<UnitRef>()
        val hlOps = ArrayList<HlOp>()
        val links = ArrayList<LinkOp>()
        val btns = ArrayList<Btn>()
        val tags = ArrayList<Tag>()
        val dims = ArrayList<IntArray>()
        var labText = ""
        var barKind = ""
        var citeBg = 0
        var citeS = -1
        var citeE = -1
        // 자리
        var layout: StaticLayout? = null
        var sig = ""
        var y = 0f
        var h = 0f
        var tx = 0f
        var ty = 0f
        var boxL = 0f
        var boxR = 0f
        var labLayout: StaticLayout? = null
        var labY = 0f
        var labH = 0f
    }

    private var blocks = ArrayList<Blk>()
    private var units = ArrayList<UnitRef>()
    private var allDoc = StringBuilder()
    private val bounds = java.util.BitSet()
    private val labelMask = java.util.BitSet()
    private var chipsOn = false
    private val chipStartAt = HashMap<Int, Int>()
    private val chipEndAt = HashMap<Int, ChipEnd>()
    private var rsnStart = 0
    private var rsnEnd = 0
    private var nums: Map<String, MutableList<IntArray>> = emptyMap()
    private var mustSent: Map<Int, List<IntArray>> = emptyMap()
    private var mustPara: Map<Int, List<Pair<IntArray, String>>> = emptyMap()
    private var contentH = 0f

    /** 화면 글 한 블록을 만드는 도구. 원문 글자는 판결문 전체 원문 글(allDoc)의 자리를 함께 적어 둡니다. */
    private inner class DB(val b: Blk) {
        val sb = StringBuilder()
        var dd = IntArray(64)
        var att = IntArray(64)
        var fg = IntArray(64)
        var wt = IntArray(64)
        var sz = FloatArray(64)
        var fgc = b.baseColor
        var w = b.baseWeight
        var size = 1f
        private var chipOpen = -1
        /** 법리·적용 상자처럼 빈칸을 줄이는 칸: 이어진 빈칸은 하나만, 칸 첫머리 빈칸은 보이지 않게(원문 글자는 그대로 셉니다) */
        var collapse = false
        private var lastWs = true

        fun len() = sb.length

        private fun put(ch: Char, doc: Int, a: Int) {
            val i = sb.length
            if (i >= dd.size) {
                val n = dd.size * 2
                dd = dd.copyOf(n); att = att.copyOf(n); fg = fg.copyOf(n); wt = wt.copyOf(n); sz = sz.copyOf(n)
            }
            sb.append(ch)
            dd[i] = doc; att[i] = a; fg[i] = fgc; wt[i] = w; sz[i] = size
        }

        fun doc(text: String) {
            for (ch in text) {
                val g = allDoc.length
                if (chipsOn) chipStartAt[g]?.let { spacer(7.5f, AT_NEXT); chipOpen = sb.length - 1 }
                val ws = ch == ' ' || ch == '\t' || ch == '\n' || ch == '\r' || ch == '\u000C'
                if (collapse && ws) {
                    if (!lastWs) put(if (chipOpen >= 0) '\u00A0' else ' ', g, AT_NONE)
                    lastWs = true
                } else {
                    put(if (chipOpen >= 0 && ch == ' ') '\u00A0' else ch, g, AT_NONE)
                    lastWs = false
                }
                allDoc.append(ch)
                if (chipsOn) chipEndAt[g]?.let { ce ->
                    val st = if (ce.name && chipOpen >= 0) chipOpen else { spacer(7.5f, AT_PREV); sb.length - 1 }
                    val sf = fgc; val sw = w; val ss = size
                    fgc = if (ce.col in 0..4) PF[ce.col] else PF0; w = 700; size = ss * 0.86f
                    spacer(1f, AT_PREV)
                    added("(" + ce.asCh + ")", AT_PREV)
                    fgc = sf; w = sw; size = ss
                    spacer(7.5f, AT_PREV)
                    b.chips.add(ChipOp(st, sb.length, ce.col))
                    chipOpen = -1
                }
            }
        }

        fun added(text: String, a: Int = AT_NONE) {
            for (ch in text) put(ch, -1, a)
            if (text.isNotEmpty()) lastWs = false
        }

        fun spacer(widthDp: Float, a: Int = AT_NONE) {
            b.spacers.add(intArrayOf(sb.length, (widthDp * dp).roundToInt()))
            put(' ', -1, a)
        }

        fun styled(color: Int, weight: Int, sizeMul: Float, f: () -> Unit) {
            val sf = fgc; val sw = w; val ss = size
            fgc = color; w = weight; size = ss * sizeMul
            f()
            fgc = sf; w = sw; size = ss
        }

        fun finish() {
            val n = sb.length
            b.disp = sb.toString()
            b.dd = dd.copyOf(n); b.att = att.copyOf(n); b.fg0 = fg.copyOf(n); b.wt0 = wt.copyOf(n); b.sz = sz.copyOf(n)
            b.fg = b.fg0.copyOf(); b.wt = b.wt0.copyOf()
        }
    }

    private fun bound() { bounds.set(allDoc.length) }

    private fun secText(sec: String): String {
        val c = cur ?: return ""
        return when (sec) {
            "holding" -> c.holding
            "summary" -> c.summary
            "refLaws" -> c.refLaws
            "refCases" -> c.refCases
            "head" -> c.head
            else -> ""
        }
    }

    /** 판결문 전체를 다시 그립니다(글·표시·내가 칠한 것). */
    private fun render() {
        val c = cur
        if (c == null) { blocks = ArrayList(); units = ArrayList(); contentH = 0f; invalidate(); return }
        if (!srcOn()) srcFilter = "all"
        aiLawsCache = null
        editsDirty = false
        nums = if (factsResObj != null) applyNums() else emptyMap()
        mustSent = computeMust()
        // 1차: 당사자 표시 없이 그려 원문 글과 글 덩어리 경계를 얻어요
        bounds.clear(); labelMask.clear()
        chipsOn = false; chipStartAt.clear(); chipEndAt.clear()
        build(c)
        mustPara = computeMustApply()
        for ((ui, list) in mustPara) {
            val u = units.getOrNull(ui) ?: continue
            for ((r, _) in list) { bounds.set(u.docStart + r[0]); bounds.set(u.docStart + r[1]) }
        }
        computeParties()
        // 2차: 당사자 표시를 넣어 다시
        chipsOn = true
        build(c)
        if (editsDirty) { editsDirty = false; emitEditsSave() }
        computeHlOps()
        for (b in blocks) finalizeBlock(b)
        relayout()
        invalidate()
    }

    private fun build(c: LawPrompts.PreparedCase) {
        blocks = ArrayList()
        units = ArrayList()
        allDoc = StringBuilder()
        val fs = LawSet.fs.toFloat()
        val src = c.raw.optJSONObject("src")
        val hasOc = Keys.has(Keys.LAW)
        if (src != null) {
            if (!hasOc) blocks.add(noOcBar())
            blocks.add(webBar(src, hasOc, fs))
        }
        if (!useAI()) aiBar?.let { blocks.add(aiBarBlk(it)) }
        blocks.add(simpleBlk(K_TITLE, c.title, fs + 5f, 600, TEXT, 1.45f, 0f, 4f))
        val meta = "${c.court} ${c.date} 선고 ${c.no} ${c.kind}" + if (othersCount > 0) " · 같은 번호의 다른 판결 ${othersCount}건이 더 있어요" else ""
        blocks.add(simpleBlk(K_META, meta, fs - 2f, 400, SUBTLE, 1.85f, 0f, 18f))
        if (viewMode == "all") {
            for ((sec, title) in listOf("holding" to "판시사항", "summary" to "판결요지", "refLaws" to "참조조문", "refCases" to "참조판례", "head" to "당사자와 주문")) {
                val t = secText(sec)
                if (t.isEmpty()) continue
                blocks.add(h2Blk(title, fs))
                paraPk(sec, t, fs)
            }
        }
        val lawOnly = viewMode == "law"
        if (!lawOnly) blocks.add(h2Blk("이유", fs))
        rsnStart = allDoc.length
        for (par in laws) {
            val hasLaw = par.parts.any { it.kind == 1 }
            if (lawOnly && !hasLaw) continue
            val line = StringBuilder()
            for (part in par.parts) {
                when {
                    part.kind == 1 -> { if (line.isNotBlank()) paraPi(par.pi, line.toString(), fs); line.setLength(0); lawBox(part, fs) }
                    part.kind == 2 && !lawOnly -> { if (line.isNotBlank()) paraPi(par.pi, line.toString(), fs); line.setLength(0); applyBox(part, fs) }
                    part.kind == 0 && !lawOnly -> line.append(part.text)
                }
            }
            if (line.isNotBlank()) paraPi(par.pi, line.toString(), fs)
        }
        rsnEnd = allDoc.length
        if (useAI() && sents.isEmpty()) blocks.add(simpleBlk(K_NOTE, "AI가 이 판결의 이유에서 일반 법리 문장을 찾지 못했어요. 사실관계에 적용만 한 판결일 수 있어요.", fs, 400, SUBTLE, 1.85f, 20f, 10f))
        if (src == null) blocks.add(simpleBlk(K_NOTE, "출처: 법제처 국가법령정보센터", 12f, 400, SUBTLE, 1.85f, 30f, 10f))
        for (u in units) {
            u.text = allDoc.substring(u.docStart, u.docEnd)
            u.parOff = when (u.kind) {
                0 -> secText(u.sec).indexOf(u.text)
                else -> reasonLines.getOrNull(u.pi)?.indexOf(u.text) ?: -1
            }
        }
    }

    private fun simpleBlk(kind: Int, text: String, fontDp: Float, weight: Int, color: Int, lh: Float, mTop: Float, mBot: Float): Blk {
        val b = Blk(kind)
        b.fontDp = fontDp; b.baseWeight = weight; b.baseColor = color; b.lh = lh; b.mTop = mTop; b.mBot = mBot
        val db = DB(b)
        db.added(text)
        db.finish()
        return b
    }

    private fun h2Blk(title: String, fs: Float): Blk = simpleBlk(K_H2, title, fs - 1f, 600, SUBTLE, 1.85f, 22f, 6f)

    private fun noOcBar(): Blk {
        val b = Blk(K_BAR)
        b.barKind = "nooc"; b.fontDp = 13f; b.lh = 1.5f; b.baseColor = Color.parseColor("#5C4200"); b.mBot = 12f
        val db = DB(b)
        db.added("법제처 키가 없어 AI 웹 검색으로 찾은 내용이에요. 법제처 키를 넣으면 국가법령정보센터 원문을 바로 받아 와 더 정확하고 AI 사용량도 줄어들어요")
        db.finish()
        b.btns.add(Btn("키 넣기", "keys"))
        return b
    }

    private fun webBar(src: JSONObject, hasOc: Boolean, fs: Float): Blk {
        val b = Blk(K_BAR)
        b.barKind = "web"; b.fontDp = fs; b.lh = 1.85f; b.baseWeight = 600; b.baseColor = Color.parseColor("#8A4B08"); b.mBot = 10f
        val db = DB(b)
        db.added((if (hasOc) "법제처에 없는 판결" else "AI 웹 검색 판결") + " — " + (if (src.optString("kind") == "검색") "검색한 자료로 채운 글. " else "") + "출처: ")
        val urls = strs(src.optJSONArray("urls"))
        val titles = strs(src.optJSONArray("titles"))
        var n = 0
        urls.forEachIndexed { i, u ->
            if (!Regex("^https?://", RegexOption.IGNORE_CASE).containsMatchIn(u)) return@forEachIndexed
            if (n++ > 0) db.added(" · ")
            val t = titles.getOrNull(i)?.trim().orEmpty().ifEmpty { try { android.net.Uri.parse(u).host ?: u } catch (_: Throwable) { u } }
            val s = db.len()
            db.added(t)
            b.links.add(LinkOp(s, db.len(), u))
        }
        if (n == 0) db.added("(주소 없음)")
        db.finish()
        return b
    }

    private fun aiBarBlk(a: AiBar): Blk {
        val b = Blk(K_BAR)
        b.barKind = "ai"; b.fontDp = 13f; b.lh = 1.85f; b.baseColor = SUBTLE; b.mBot = 14f
        val db = DB(b)
        db.added(a.text)
        db.finish()
        if (a.on) b.btns.add(Btn("다시 켜기", "on", "끄기 전에 쓰던 AI로 다시 켜요(없으면 자동)"))
        if (a.again || a.go) b.btns.add(Btn(if (a.go) "판결 읽기" else "다시 묻기", "mark"))
        return b
    }

    private fun addUnit(kind: Int, sec: String, pi: Int, k: Int, b: Blk): UnitRef {
        val u = UnitRef(kind, sec, pi, k, allDoc.length, b, units.size)
        units.add(u)
        b.units.add(u)
        return u
    }

    private fun paraPk(sec: String, t: String, fs: Float) {
        val b = Blk(K_PARA)
        b.sec = sec; b.fontDp = fs; b.mBot = 10f
        val db = DB(b)
        bound()
        val u = addUnit(0, sec, -1, -1, b)
        if (sec == "refLaws") lawLinks(db, t) else db.doc(t)
        u.docEnd = allDoc.length
        bound()
        db.finish()
        blocks.add(b)
    }

    private fun paraPi(pi: Int, line: String, fs: Float) {
        val b = Blk(K_PARA)
        b.pi = pi; b.fontDp = fs; b.mBot = 10f
        val db = DB(b)
        bound()
        val u = addUnit(1, "", pi, -1, b)
        lawLinks(db, line)
        u.docEnd = allDoc.length
        bound()
        db.finish()
        blocks.add(b)
    }

    /** 조문 언급에 파란 점선 밑줄(누르면 조문으로) */
    private fun lawLinks(db: DB, t: String) {
        val refs = aiLawRefs(t)
        if (refs.isEmpty()) { db.doc(t); return }
        var at = 0
        for (r in refs) {
            db.doc(t.substring(at, r.from))
            bound()
            val s = db.len()
            db.styled(ACCENT, db.w, 1f) { db.doc(t.substring(r.from, r.to)) }
            db.b.lrefs.add(LrefOp(s, db.len(), r, t.substring(r.from, r.to)))
            bound()
            at = r.to
        }
        db.doc(t.substring(at))
    }

    private fun roleColor(r: String): Int = LawSet.hlColor(r)

    private fun lawBox(part: Part, fs: Float) {
        val b = Blk(K_LAW)
        b.part = part; b.fontDp = fs; b.mTop = 8f; b.mBot = 14f
        val mine = part.sents
        val on = srcOn()
        // 이름표: 법리 + 판례 참조 딱지
        if (on) {
            for (k in mine.map { sents[it].kind }.distinct()) b.tags.add(Tag(k, KIND_NAME[k] ?: ""))
            if (Regex("취지\\s*참조").containsMatchIn(part.cite)) b.tags.add(Tag("", "법원이 '취지 참조'라고 적음: 말을 그대로 옮기지 않고 뜻을 따왔다는 표시"))
            if (part.cite.isEmpty()) b.tags.add(Tag("", "참조한 판례를 적지 않은 법리"))
            if (part.nums.any { isCaseLoading?.invoke(it) == true }) b.tags.add(Tag("", "앞선 판례 받는 중"))
        }
        b.labText = "법리"
        bound()
        val labStart = allDoc.length
        allDoc.append("법리 ")
        for (tg in b.tags) { bound(); allDoc.append(tg.text); bound() }
        allDoc.append("   ")
        labelMask.set(labStart, allDoc.length)
        bound()
        val db = DB(b).also { it.collapse = true }
        mine.forEachIndexed { i, k ->
            if (i > 0) {
                if (LawSet.slash && sents[mine[i - 1]].mk.opt("slash") == true) {
                    bound(); db.styled(ACCENT, 700, 1.12f) { db.added(" / ") }; bound()
                } else db.doc(sents[k].gap.ifEmpty { " " })
            }
            buildSentence(db, b, k)
        }
        db.doc(" ")
        bound()
        val cr = if (LawSet.showRole && mine.isNotEmpty()) chunks(sents[mine.last()]).cite else null
        b.citeS = db.len()
        db.styled(SUBTLE, db.w, 1f) { db.doc(part.cite) }
        b.citeE = db.len()
        if (cr != null) b.bgs.add(BgOp(b.citeS, b.citeE, roleColor(cr), 0f, 0f, false))
        bound()
        db.finish()
        blocks.add(b)
    }

    private fun buildSentence(db: DB, b: Blk, k: Int) {
        val s = sents[k]
        val t = s.t
        val on = srcOn()
        val showRole = LawSet.showRole
        val flat = !LawSet.chunk
        val sc = if (s.kind == "none") -1 else srcColor(s.from)
        val mark = IntArray(t.length) { sc }
        if (s.kind == "edit") for (d in s.diff) { val r = findAny(t, d, 0); if (r != null) for (p in r) if (p < mark.size) mark[p] = -1 }
        val cres = chunks(s)
        val list = cres.list
        val nq = ArrayList(nums[s.id].orEmpty().sortedBy { it[0] })
        fun lite(c: Chunk) = LawSet.dim && c.lite && c.role.isNotEmpty()
        fun badge(to: Int) {
            while (nq.isNotEmpty() && nq[0][0] < to) {
                val n = nq.removeAt(0)[1]
                val txt = if (n in 1..CIRC.length) CIRC[n - 1].toString() else ""
                bound()
                val st = db.len()
                db.styled(ACCENT, 700, 1f) { db.added(txt) }
                if (txt.isNotEmpty()) db.spacer(2f, AT_PREV)
                b.badges.add(BadgeOp(st, db.len(), n))
                bound()
            }
        }
        fun inner(from: Int, to: Int) {
            var curMark = Int.MIN_VALUE
            var bufStart = from
            fun flush(p: Int) {
                if (p <= bufStart) return
                val piece = t.substring(bufStart, p)
                if (!on) db.doc(piece)
                else {
                    bound()
                    val st = db.len()
                    db.doc(piece)
                    b.marks.add(MarkOp(st, db.len(), if (curMark >= 0) SRC[curMark] else WAVE, curMark < 0))
                    bound()
                }
                bufStart = p
            }
            for (p in from until to) {
                if (nq.isNotEmpty() && nq[0][0] <= p) { flush(p); badge(p + 1) }
                if (mark[p] != curMark) { flush(p); curMark = mark[p] }
            }
            flush(to)
        }
        bound()
        val unit = addUnit(2, "", Regex("^p(\\d+)s").find(s.id)?.groupValues?.get(1)?.toIntOrNull() ?: -1, k, b)
        val sStart = db.len()
        var last = 0
        list.forEachIndexed { ci, c ->
            val pr = if (ci > 0) list[ci - 1] else null
            val nx = list.getOrNull(ci + 1)
            val r = c.role
            if (last < c.a) {
                if (flat && showRole && r.isNotEmpty() && pr != null && pr.role == r && !lite(c) && !lite(pr)) {
                    bound(); val ws = db.len(); inner(last, c.a); b.bgs.add(BgOp(ws, db.len(), roleColor(r), 0f, 0f, false)); bound()
                } else inner(last, c.a)
            }
            badge(c.a + 1)
            if (showRole && r == "d" && pr?.role != "d") { bound(); db.styled(ACCENT, 700, 1.08f) { db.spacer(1f); db.added("<"); db.spacer(1f) }; bound() }
            bound()
            val segS = db.len()
            val hasHl = showRole && r.isNotEmpty()
            val kMode = hasHl && !flat
            if (kMode) db.spacer(3f)
            inner(c.a, c.to)
            if (kMode) db.spacer(3f)
            val segE = db.len()
            if (hasHl) {
                val col = if (lite(c)) LawUi.blendWithWhite(roleColor(r), LawSet.dimk) else roleColor(r)
                b.bgs.add(BgOp(segS, segE, col, if (kMode) 8f else 3f, if (kMode) 1f else 0f, kMode))
            }
            val tt = if (showRole) (ROLE_NAME[r] ?: "없음") + (if (c.fixed) " (직접 고침)" else if (c.ai) " (AI)" else "") + " · 길게 누르거나 오른쪽 클릭으로 고치기" else ""
            b.segOps.add(SegOp(k, ci, segS, segE, tt, r, c.lite))
            bound()
            if (showRole && r == "d" && nx?.role != "d") { bound(); db.styled(ACCENT, 700, 1.08f) { db.spacer(1f); db.added(">"); db.spacer(1f) }; bound() }
            last = c.to
        }
        if (last < t.length) inner(last, t.length)
        badge(Int.MAX_VALUE)
        unit.docEnd = allDoc.length
        b.sentOps.add(SentOp(k, sStart, db.len()))
        mustSent[k]?.forEach { r -> bounds.set(unit.docStart + r[0]); bounds.set(unit.docStart + r[1]) }
        bound()
    }

    private fun applyBox(part: Part, fs: Float) {
        val b = Blk(K_APPLY)
        b.part = part; b.fontDp = fs; b.mTop = 8f; b.mBot = 14f
        b.labText = "적용"
        bound()
        val labStart = allDoc.length
        allDoc.append("적용")
        labelMask.set(labStart, allDoc.length)
        bound()
        val db = DB(b).also { it.collapse = true }
        part.items.forEachIndexed { i, it ->
            if (i > 0) db.doc(it.gap.ifEmpty { " " })
            applySent(db, b, it)
        }
        bound()
        db.finish()
        blocks.add(b)
    }

    private fun applySent(db: DB, b: Blk, item: LawItem) {
        val t = item.t
        val arr = item.mk.optJSONArray("chunks")
        if (!LawSet.showRole || !LawSet.applyHl || arr == null || arr.length() == 0) { lawLinks(db, t); return }
        val flat = !LawSet.chunk
        class Sp(val from: Int, val to: Int, val role: String, val lite: Boolean)
        fun lite(c: Sp) = LawSet.dim && c.lite && c.role.isNotEmpty()
        val spans = ArrayList<Sp>()
        var pos = 0
        for (i in 0 until arr.length()) {
            val ch = arr.optJSONObject(i) ?: continue
            val text = ch.opt("text")?.takeIf { it != JSONObject.NULL }?.toString() ?: ""
            if (text.isEmpty()) continue
            val r0 = ch.optString("role")
            val role = if (r0 in listOf("c", "r", "p", "d", "")) r0 else ""
            val f = findIn(t, text, pos) ?: findIn(t, text, 0) ?: continue
            if (f.last + 1 <= f.first) continue
            if (spans.isNotEmpty() && f.first < spans.last().to) continue
            val lv = ch.opt("lite")
            spans.add(Sp(f.first, f.last + 1, role, lv != null && lv != JSONObject.NULL && lv != false && lv != 0 && lv != ""))
            pos = f.last + 1
        }
        if (spans.isEmpty()) { lawLinks(db, t); return }
        var last = 0
        spans.forEachIndexed { ci, c ->
            val pr = if (ci > 0) spans[ci - 1] else null
            val nx = spans.getOrNull(ci + 1)
            val r = c.role
            if (last < c.from) {
                if (flat && r.isNotEmpty() && pr != null && pr.role == r && !lite(c) && !lite(pr)) {
                    bound(); val ws = db.len(); lawLinks(db, t.substring(last, c.from)); b.bgs.add(BgOp(ws, db.len(), roleColor(r), 0f, 0f, false)); bound()
                } else lawLinks(db, t.substring(last, c.from))
            }
            if (r == "d" && pr?.role != "d") { bound(); db.styled(ACCENT, 700, 1.08f) { db.spacer(1f); db.added("<"); db.spacer(1f) }; bound() }
            if (r.isNotEmpty()) {
                bound()
                val segS = db.len()
                if (!flat) db.spacer(3f)
                lawLinks(db, t.substring(c.from, c.to))
                if (!flat) db.spacer(3f)
                val col = if (lite(c)) LawUi.blendWithWhite(roleColor(r), LawSet.dimk) else roleColor(r)
                b.bgs.add(BgOp(segS, db.len(), col, if (!flat) 8f else 3f, if (!flat) 1f else 0f, !flat))
                bound()
            } else lawLinks(db, t.substring(c.from, c.to))
            if (r == "d" && nx?.role != "d") { bound(); db.styled(ACCENT, 700, 1.08f) { db.spacer(1f); db.added(">"); db.spacer(1f) }; bound() }
            last = c.to
        }
        if (last < t.length) lawLinks(db, t.substring(last))
    }

    // ── 판례 키워드: 법리 상자 문장에서 글자 그대로 → 띄어쓰기·문장부호 빼고 → 가장 비슷한 한 곳 ──

    private fun computeMust(): Map<Int, List<IntArray>> {
        val out = HashMap<Int, MutableList<IntArray>>()
        if (!mustOn() || !useAI()) return out
        val ms = LawPrompts.mustList(markRes)
        if (ms.isEmpty()) return out
        for (m in ms) {
            var any = false
            for ((k, s) in sents.withIndex()) {
                var i = s.t.indexOf(m)
                while (i >= 0) { out.getOrPut(k) { ArrayList() }.add(intArrayOf(i, i + m.length)); any = true; i = s.t.indexOf(m, i + m.length) }
            }
            if (!any) for ((k, s) in sents.withIndex()) {
                val r = findIn(s.t, m, 0) ?: continue
                out.getOrPut(k) { ArrayList() }.add(intArrayOf(r.first, r.last + 1)); any = true
            }
            if (!any) {
                var best: Pair<Int, Pair<IntRange, Double>>? = null
                for ((k, s) in sents.withIndex()) {
                    val r = findNearScored(s.t, m) ?: continue
                    if (best == null || r.second > best.second.second) best = k to r
                }
                best?.let { out.getOrPut(it.first) { ArrayList() }.add(intArrayOf(it.second.first.first, it.second.first.last + 1)) }
            }
        }
        // 겹치는 구간은 하나로
        for ((k, list) in out) {
            list.sortBy { it[0] }
            val merged = ArrayList<IntArray>()
            for (r in list) { val l = merged.lastOrNull(); if (l != null && r[0] <= l[1]) l[1] = max(l[1], r[1]) else merged.add(intArrayOf(r[0], r[1])) }
            out[k] = merged
        }
        return out
    }

    /** 판결 이유의 적용 문단(법리 상자 밖)에서 키워드마다 AI가 준 '적용한 구절'을 찾아요. 이미 칠한 곳과 겹치면 빼요. */
    private fun computeMustApply(): Map<Int, List<Pair<IntArray, String>>> {
        val out = HashMap<Int, MutableList<Pair<IntArray, String>>>()
        if (!mustOn() || !useAI()) return out
        val l = markRes?.optJSONArray("mustApply") ?: return out
        if (l.length() == 0) return out
        val paras = units.withIndex().filter { it.value.kind == 1 }
        for (i in 0 until l.length()) {
            val x = l.optJSONObject(i) ?: continue
            val kw = x.optString("must").trim()
            val tx = x.optString("text").trim()
            if (tx.isEmpty()) continue
            val m = Regex("^p(\\d+)s\\d+$").find(x.optString("id"))
            val own = if (m != null) paras.filter { it.value.pi.toString() == m.groupValues[1] } else emptyList()
            val cand = own + paras.filter { it !in own }
            var hit: Pair<Int, IntRange>? = null
            for (p in cand) { val r = findIn(p.value.text, tx, 0); if (r != null) { hit = p.index to r; break } }
            if (hit == null) {
                var best = -1.0
                for (p in cand) {
                    val r = findNearScored(p.value.text, tx) ?: continue
                    if (hit == null || r.second > best) { hit = p.index to r.first; best = r.second }
                }
            }
            val h = hit ?: continue
            val prev = out.getOrPut(h.first) { ArrayList() }
            val a = h.second.first
            val b = h.second.last + 1
            if (prev.any { it.first[0] < b && a < it.first[1] }) continue
            prev.add(intArrayOf(a, b) to kw)
        }
        return out
    }

    // ── 당사자: 판결 이유의 호칭 뒤에 (甲). 호칭이 글 덩어리 하나 안에 있으면 호칭과 (甲)을 칩 하나로 ──

    private fun computeParties() {
        chipStartAt.clear(); chipEndAt.clear()
        if (!useAI()) return
        val arr = markRes?.optJSONArray("parties") ?: return
        class P(val name: String, val asCh: String)
        val ps = ArrayList<P>()
        for (i in 0 until arr.length()) {
            val p = arr.optJSONObject(i) ?: continue
            val a = p.opt("as")?.takeIf { it != JSONObject.NULL }?.toString() ?: ""
            val name = p.opt("name")?.takeIf { it != JSONObject.NULL }?.toString()?.trim() ?: ""
            if (a.isEmpty() || name.isEmpty()) continue
            ps.add(P(name, partyChar(a)))
        }
        if (ps.isEmpty()) return
        val sorted = ps.sortedByDescending { it.name.length }
        val map = HashMap<String, String>()
        for (p in sorted) { val k = WS1.replace(p.name, ""); if (k !in map) map[k] = p.asCh }
        val alt = sorted.joinToString("|") { pp -> pp.name.split(Regex("\\s+")).joinToString("\\s*") { w -> Regex.escape(w) } }
        val re = try { Regex("(?<![가-힣\\d])(?:$alt)(?!\\s*\\d|들|\\s*[(（])") } catch (_: Throwable) { return }
        if (rsnEnd <= rsnStart) return
        val text = allDoc.substring(rsnStart, rsnEnd)
        for (m in re.findAll(text)) {
            val asCh = map[WS1.replace(m.value, "")] ?: continue
            val s = rsnStart + m.range.first
            val e = rsnStart + m.range.last + 1
            if (labelMask[s] || labelMask[e - 1]) continue
            val nb = bounds.nextSetBit(s + 1)
            val same = nb < 0 || nb >= e
            val col = partyIdx(asCh)
            if (same) { chipStartAt[s] = col; chipEndAt[e - 1] = ChipEnd(asCh, col, true) }
            else chipEndAt[e - 1] = ChipEnd(asCh, col, false)
        }
    }

    // ───────────────────────── 표시 자리 맞추기 ─────────────────────────

    /** 원문 글자 구간 → 그 표시가 감싸는 화면 글 구간(덧붙인 글자 가운데 이 구간에 딸린 것도 넣음) */
    private fun elemRange(b: Blk, gs: Int, ge: Int): IntArray? {
        val n = b.disp.length
        var i0 = -1
        var i1 = -1
        for (i in 0 until n) { val d = b.dd[i]; if (d in gs until ge) { if (i0 < 0) i0 = i; i1 = i } }
        if (i0 < 0) return null
        while (i0 > 0 && b.dd[i0 - 1] < 0 && b.att[i0 - 1] == AT_NEXT) i0--
        while (i1 + 1 < n && b.dd[i1 + 1] < 0 && b.att[i1 + 1] == AT_PREV) i1++
        return intArrayOf(i0, i1 + 1)
    }

    /** 원문 글자 구간 → 화면 글 구간(처음 원문 글자부터 끝 원문 글자까지, 사이의 덧붙인 글자 포함) */
    private fun innerRange(b: Blk, gs: Int, ge: Int): IntArray? {
        var i0 = -1
        var i1 = -1
        for (i in 0 until b.disp.length) { val d = b.dd[i]; if (d in gs until ge) { if (i0 < 0) i0 = i; i1 = i } }
        return if (i0 < 0) null else intArrayOf(i0, i1 + 1)
    }

    /** 원문 글자 구간 → 원문 글자만 이어진 화면 글 조각들(덧붙인 글자에서 끊김) */
    private inline fun textRuns(b: Blk, gs: Int, ge: Int, f: (Int, Int) -> Unit) {
        var s = -1
        val n = b.disp.length
        for (i in 0..n) {
            val inside = i < n && b.dd[i] in gs until ge
            if (inside && s < 0) s = i
            if (!inside && s >= 0) { f(s, i); s = -1 }
        }
    }

    private class Spot(val text: String, val o0: Int, val o1: Int)

    /** 내가 칠한 것 하나의 자리를 판결문 원문(그 칸 글 또는 그 문단 글)의 글자 자리로 풉니다. */
    private fun hlSpot(r: JSONObject): Spot? {
        val t = r.optString("t")
        if (r.optString("z") == "h") {
            val tx = secText(r.optString("sec"))
            if (tx.isEmpty()) return null
            return hlFix(tx, t, r.optInt("a", -1), r.optInt("b", -1))
        }
        val par = reasonLines.getOrNull(r.optInt("pi", -1)) ?: return null
        val rg = LawPrompts.sentRanges(par).getOrNull(r.optInt("s", 0)) ?: return null
        return hlFix(par, t, rg.first + r.optInt("a", 0), rg.first + r.optInt("b", 0))
    }

    /** 글이 조금 달라졌으면 칠한 글자를 가까운 곳에서 다시 찾습니다. */
    private fun hlFix(text: String, t: String, o0: Int, o1: Int): Spot? {
        if (o0 in 0..o1 && o1 <= text.length && text.substring(o0, o1) == t) return Spot(text, o0, o1)
        if (t.isEmpty()) return null
        val f = findIn(text, t, max(0, o0 - 60)) ?: findIn(text, t, 0) ?: return null
        return Spot(text, f.first, f.last + 1)
    }

    /** 그 칸(또는 그 문단)을 그린 덩어리들. 법리 상자의 문장도 같은 문단에 듭니다. */
    private fun hlUnits(r: JSONObject): List<UnitRef> =
        if (r.optString("z") == "h") { val sec = r.optString("sec"); units.filter { it.kind == 0 && it.sec == sec } }
        else { val pi = r.optInt("pi", -1); units.filter { it.kind != 0 && it.pi == pi } }

    private fun computeHlOps() {
        for (b in blocks) b.hlOps.clear()
        val order = hls.indices.sortedBy { if (hls[it].optString("k") == "m") 1 else 0 }
        for (i in order) {
            val rec = hls[i]
            val sp = hlSpot(rec) ?: continue
            val k = rec.optString("k")
            for (u in hlUnits(rec)) {
                val bs = u.parOff
                val len = u.docEnd - u.docStart
                if (bs < 0 || len <= 0) continue
                val x = max(sp.o0, bs)
                val y = min(sp.o1, bs + len)
                if (x >= y) continue
                textRuns(u.blk, u.docStart + x - bs, u.docStart + y - bs) { s, e -> u.blk.hlOps.add(HlOp(s, e, i, k)) }
            }
        }
    }

    private fun alpha35(c: Int): Int = Color.argb((Color.alpha(c) * 0.35f).roundToInt(), Color.red(c), Color.green(c), Color.blue(c))

    private fun finalizeBlock(b: Blk) {
        val n = b.disp.length
        b.fg = b.fg0.copyOf()
        b.wt = b.wt0.copyOf()
        val nd = IntArray(n + 1)
        var end = -1
        for (i in 0 until n) if (b.dd[i] >= 0) end = b.dd[i] + 1
        nd[n] = end
        for (i in n - 1 downTo 0) nd[i] = if (b.dd[i] >= 0) b.dd[i] else nd[i + 1]
        b.nextDoc = nd
        b.musts.clear()
        for (u in b.units) {
            if (u.kind == 2) mustSent[u.k]?.forEach { r -> elemRange(b, u.docStart + r[0], u.docStart + r[1])?.let { b.musts.add(MustOp(it[0], it[1], "")) } }
            else if (u.kind == 1) mustPara[u.idx]?.forEach { (r, kw) -> elemRange(b, u.docStart + r[0], u.docStart + r[1])?.let { b.musts.add(MustOp(it[0], it[1], kw)) } }
        }
        for (m in b.musts) for (i in m.s until m.e) if (b.dd[i] >= 0) b.wt[i] = 700
        for (h in b.hlOps) if (h.k == "m") for (i in h.s until h.e) b.wt[i] = 700
        b.dims.clear()
        if (srcFilter != "all") for (so in b.sentOps) if (sents.getOrNull(so.k)?.kind != srcFilter) {
            b.dims.add(intArrayOf(so.s, so.e))
            for (i in so.s until so.e) b.fg[i] = alpha35(b.fg[i])
        }
        var h = b.disp.hashCode().toLong()
        h = h * 31 + b.fg.contentHashCode()
        h = h * 31 + b.wt.contentHashCode()
        h = h * 31 + b.sz.contentHashCode()
        for (sp in b.spacers) h = h * 31 + sp[0] * 7919 + sp[1]
        b.sig = "${b.kind}|${b.fontDp}|${b.baseWeight}|${b.baseColor}|${b.lh}|$n|$h"
    }

    private fun dimmed(b: Blk, pos: Int): Boolean = b.dims.any { pos >= it[0] && pos < it[1] }
    private fun dimCol(b: Blk, pos: Int, c: Int): Int = if (dimmed(b, pos)) alpha35(c) else c

    // ───────────────────────── 글 모양 ─────────────────────────

    private val dp: Float = resources.displayMetrics.density
    private val spU: Float get() = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 1f, resources.displayMetrics)

    private class RunSpan(val color: Int, val weight: Int, val size: Float) : MetricAffectingSpan() {
        override fun updateMeasureState(tp: TextPaint) { tp.typeface = LawFonts.of(weight); tp.textSize = size }
        override fun updateDrawState(tp: TextPaint) { tp.typeface = LawFonts.of(weight); tp.textSize = size; tp.color = color }
    }

    private class SpacerSpan(val w: Int) : ReplacementSpan() {
        override fun getSize(p: Paint, t: CharSequence?, s: Int, e: Int, fm: Paint.FontMetricsInt?): Int {
            if (fm != null) p.getFontMetricsInt(fm)
            return w
        }
        override fun draw(c: Canvas, t: CharSequence?, s: Int, e: Int, x: Float, top: Int, y: Int, bottom: Int, p: Paint) {}
    }

    /** 줄 높이를 글자 크기 × 배수로 고정하고 남는 높이는 위아래로 반씩 나눕니다. */
    private class FixedLine(val asc: Int, val desc: Int, val h: Int) : LineHeightSpan {
        override fun chooseHeight(text: CharSequence, start: Int, end: Int, spanstartv: Int, lineHeight: Int, fm: Paint.FontMetricsInt) {
            val top = asc - (h - (desc - asc)) / 2
            fm.ascent = top; fm.top = top
            fm.descent = top + h; fm.bottom = top + h
        }
    }

    private fun basePaint(fontDp: Float, weight: Int, color: Int): TextPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = LawFonts.of(weight)
        textSize = fontDp * spU
        this.color = color
    }

    private val layoutCache = object : LinkedHashMap<String, StaticLayout>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, StaticLayout>?): Boolean = size > 500
    }

    private fun makeLayout(text: CharSequence, tp: TextPaint, w: Int): StaticLayout =
        StaticLayout.Builder.obtain(text, 0, text.length, tp, max(1, w))
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setIncludePad(false)
            .setLineSpacing(0f, 1f)
            .setBreakStrategy(Layout.BREAK_STRATEGY_SIMPLE)
            .setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE)
            .build()

    private fun plainLayout(text: String, fontDp: Float, weight: Int, color: Int, lh: Float, w: Int): StaticLayout {
        val key = "plain|$fontDp|$weight|$color|$lh|$w|$text"
        layoutCache[key]?.let { return it }
        val tp = basePaint(fontDp, weight, color)
        val fm = tp.fontMetricsInt
        val ssb = SpannableStringBuilder(text)
        ssb.setSpan(FixedLine(fm.ascent, fm.descent, (lh * tp.textSize).roundToInt()), 0, ssb.length, Spanned.SPAN_INCLUSIVE_INCLUSIVE)
        return makeLayout(ssb, tp, w).also { layoutCache[key] = it }
    }

    private fun blockLayout(b: Blk, w: Int): StaticLayout {
        val key = b.sig + "|" + w
        layoutCache[key]?.let { return it }
        val tp = basePaint(b.fontDp, b.baseWeight, b.baseColor)
        val base = tp.textSize
        val ssb = SpannableStringBuilder(b.disp)
        val n = b.disp.length
        var i = 0
        while (i < n) {
            var j = i + 1
            while (j < n && b.fg[j] == b.fg[i] && b.wt[j] == b.wt[i] && b.sz[j] == b.sz[i]) j++
            ssb.setSpan(RunSpan(b.fg[i], b.wt[i], b.sz[i] * base), i, j, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            i = j
        }
        for (sp in b.spacers) if (sp[0] < n) ssb.setSpan(SpacerSpan(sp[1]), sp[0], sp[0] + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        val fm = tp.fontMetricsInt
        if (n > 0) ssb.setSpan(FixedLine(fm.ascent, fm.descent, (b.lh * base).roundToInt()), 0, n, Spanned.SPAN_INCLUSIVE_INCLUSIVE)
        return makeLayout(ssb, tp, w).also { layoutCache[key] = it }
    }

    // ───────────────────────── 자리 잡기 ─────────────────────────

    private val scroller = OverScroller(context)
    private var scrollYPos = 0f
    private var laidW = -1

    private fun maxScrollY(): Float = max(0f, contentH - height)

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        super.onSizeChanged(w, h, ow, oh)
        if (w != laidW) relayout() else scrollYPos = scrollYPos.coerceIn(0f, maxScrollY())
        if (posWant >= 0f) applyReadPos(posWant)
    }

    private fun relayout() {
        val w = width
        laidW = w
        if (w <= 0 || blocks.isEmpty()) { contentH = 0f; return }
        val outer = min(860f * dp, w.toFloat())
        val left = (w - outer) / 2f + 28f * dp
        val cw = max(40f * dp, outer - 56f * dp)
        var y = 22f * dp
        var prevBot = 0f
        blocks.forEachIndexed { i, b ->
            y += if (i == 0) b.mTop * dp else max(prevBot, b.mTop * dp)
            layBlock(b, left, cw)
            b.y = y
            y += b.h
            prevBot = b.mBot * dp
        }
        contentH = y + prevBot + 60f * dp
        scrollYPos = scrollYPos.coerceIn(0f, maxScrollY())
        if (posWant >= 0f && height > 0) applyReadPos(posWant)
    }

    private fun btnSize(bt: Btn, fontDp: Float, weight: Int, color: Int): Pair<Float, Float> {
        val sl = plainLayout(bt.label, fontDp, weight, color, 1.85f, 2000)
        bt.layout = sl
        return (sl.getLineMax(0) + 18f * dp + 2f * dp) to (sl.height + 8f * dp + 2f * dp)
    }

    private fun layBlock(b: Blk, left: Float, cw: Float) {
        b.boxL = left
        b.boxR = left + cw
        when (b.kind) {
            K_LAW, K_APPLY -> {
                val bl = if (b.kind == K_APPLY) 4f * dp else 1f * dp
                val inner = cw - bl - 1f * dp - 28f * dp
                b.tx = left + bl + 14f * dp
                // 이름표 줄: 이름 + 딱지(넘치면 다음 줄)
                val labW = if (b.kind == K_APPLY) 600 else 400
                val labCol = if (b.kind == K_APPLY) APPLY_LAB else SUBTLE
                b.labLayout = plainLayout(b.labText, 12f, labW, labCol, 1.85f, inner.toInt())
                var x = (b.labLayout?.getLineMax(0) ?: 0f) + 8f * dp
                var rowTop = 0f
                var rowH = b.labLayout?.height?.toFloat() ?: 0f
                for (tg in b.tags) {
                    val st = TAG_STYLE[tg.kind] ?: TAG_STYLE[""]!!
                    val maxText = (inner - 16f * dp).toInt()
                    val tl = plainLayout(tg.text, 11.5f, 400, st[2], 1.85f, max(20, maxText))
                    tg.layout = tl
                    val tw = tl.getLineMax(0).let { if (tl.lineCount > 1) maxText.toFloat() else it } + 16f * dp
                    val th = tl.height + 4f * dp
                    if (x + tw > inner && x > 0f) { rowTop += rowH + 8f * dp; x = 0f; rowH = 0f }
                    tg.rect.set(x, rowTop, x + tw, rowTop + th)
                    x += tw + 8f * dp
                    rowH = max(rowH, th)
                }
                val labH = rowTop + rowH
                // 이름표 줄 안에서 가운데 맞춤
                b.labH = labH
                b.labY = 1f * dp + 12f * dp
                b.layout = blockLayout(b, inner.toInt())
                b.ty = b.labY + labH + 4f * dp
                b.h = b.ty + (b.layout?.height ?: 0) + 12f * dp + 1f * dp
            }
            K_BAR -> {
                val padV = if (b.barKind == "ai") 7f * dp else 8f * dp
                var btnsW = 0f
                var btnH = 0f
                val bw = if (b.barKind == "nooc") 600 else 400
                for (bt in b.btns) { val (w0, h0) = btnSize(bt, b.fontDp, bw, if (b.barKind == "nooc") Color.parseColor("#5C4200") else TEXT); bt.rect.set(0f, 0f, w0, h0); btnsW += w0 + (if (b.barKind == "nooc") 10f else 8f) * dp; btnH = max(btnH, h0) }
                val inner = cw - 2f * dp - 24f * dp
                var textW = inner - btnsW
                var wrapBtns = false
                var btnX = -1f
                if (b.barKind == "nooc" && textW < 180f * dp) { textW = inner; wrapBtns = true }
                if (b.barKind == "ai") {
                    // 단추는 안내 글 바로 뒤 8dp에 붙고, 한 줄에 다 들어가지 않으면 글 아래 줄로 내려가요
                    textW = inner
                    val one = blockLayout(b, max(20f, inner).toInt())
                    val natW = if (one.lineCount == 1) one.getLineMax(0) else inner
                    // btnsW는 단추마다 앞 간격 8dp를 더한 값이라, 글 + 간격 + 단추들이 한 줄에 들어가는지와 같아요
                    if (b.btns.isNotEmpty() && natW + btnsW > inner) wrapBtns = true else btnX = natW + 8f * dp
                }
                b.layout = blockLayout(b, max(20f, textW).toInt())
                val th = (b.layout?.height ?: 0).toFloat()
                b.tx = left + 1f * dp + 12f * dp
                val rowH = if (wrapBtns) th else max(th, btnH)
                b.ty = 1f * dp + padV + (rowH - th) / 2f
                val rowGap = if (b.barKind == "ai") 8f * dp else 6f * dp
                var bx = if (wrapBtns) b.tx else if (btnX >= 0f) b.tx + btnX else b.tx + textW + (if (b.barKind == "nooc") 10f else 8f) * dp
                var by = if (wrapBtns) 1f * dp + padV + th + rowGap else 1f * dp + padV + (rowH - btnH) / 2f
                for (bt in b.btns) {
                    val w0 = bt.rect.width(); val h0 = bt.rect.height()
                    bt.rect.set(bx, by, bx + w0, by + h0)
                    bx += w0 + 8f * dp
                }
                b.h = 1f * dp + padV + rowH + (if (wrapBtns && b.btns.isNotEmpty()) rowGap + btnH else 0f) + padV + 1f * dp
            }
            else -> {
                b.tx = left
                b.ty = 0f
                b.layout = blockLayout(b, cw.toInt())
                b.h = (b.layout?.height ?: 0).toFloat()
            }
        }
    }

    // ───────────────────────── 그리기 ─────────────────────────

    private val fillP = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strokeP = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val rTmp = RectF()
    private val pathTmp = Path()
    private var jumpRanges: List<Pair<Int, IntArray>> = emptyList()
    private var jumpUntil = 0L
    private var hoverSent = -1

    /** 화면 글 구간이 걸친 줄마다(줄 번호, 왼쪽 x, 오른쪽 x). x는 글 상자 기준 */
    private inline fun forLines(b: Blk, s: Int, e: Int, f: (ln: Int, x1: Float, x2: Float) -> Unit) {
        val sl = b.layout ?: return
        if (e <= s || s < 0) return
        val n = sl.text.length
        val s1 = min(s, n)
        val e1 = min(e, n)
        if (e1 <= s1) return
        val l0 = sl.getLineForOffset(s1)
        val l1 = sl.getLineForOffset(e1 - 1)
        for (ln in l0..l1) {
            val ls = sl.getLineStart(ln)
            val le = sl.getLineEnd(ln)
            val a = max(s1, ls)
            val bb = min(e1, le)
            if (bb <= a) continue
            val x1 = sl.getPrimaryHorizontal(a)
            val x2 = if (bb < le) sl.getPrimaryHorizontal(bb) else sl.getLineLeft(ln) + sl.getLineMax(ln)
            if (x2 > x1) f(ln, x1, x2)
        }
    }

    private fun lineBase(b: Blk, ln: Int): Float = b.y + b.ty + (b.layout?.getLineBaseline(ln) ?: 0)

    private fun fm(b: Blk): Paint.FontMetrics = b.layout!!.paint.fontMetrics

    /** 글 구간의 줄 조각들(내용 높이 = 글꼴 위아래). padV만큼 위아래로 넓힘 */
    private fun rangeRects(b: Blk, s: Int, e: Int, padV: Float = 0f): List<RectF> {
        val out = ArrayList<RectF>()
        if (b.layout == null) return out
        val m = fm(b)
        forLines(b, s, e) { ln, x1, x2 ->
            val base = lineBase(b, ln)
            out.add(RectF(b.tx + x1, base + m.ascent - padV, b.tx + x2, base + m.descent + padV))
        }
        return out
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(PAPER)
        if (width != laidW) relayout()
        val top = scrollYPos
        val bot = top + height
        canvas.save()
        canvas.translate(0f, -top)
        val now = SystemClock.uptimeMillis()
        if (jumpRanges.isNotEmpty() && now >= jumpUntil) jumpRanges = emptyList()
        blocks.forEachIndexed { bi, b -> if (b.y + b.h >= top && b.y <= bot) drawBlock(canvas, bi, b) }
        drawRange(canvas)
        drawHandles(canvas)
        drawUBar(canvas)
        canvas.restore()
        if (jumpRanges.isNotEmpty()) postInvalidateDelayed(max(16L, jumpUntil - now))
    }

    private fun drawBlock(c: Canvas, bi: Int, b: Blk) {
        when (b.kind) {
            K_LAW, K_APPLY -> drawBox(c, b)
            K_BAR -> drawBar(c, b)
        }
        val sl = b.layout ?: return
        // AI 어구 색
        for (op in b.bgs) {
            fillP.color = dimCol(b, op.s, op.color)
            val r = op.radius * dp
            for (rc in rangeRects(b, op.s, op.e, op.padV * dp)) c.drawRoundRect(rc, r, r, fillP)
        }
        // 앞선 판례 밑줄(실선)
        for (m in b.marks) if (!m.wavy) {
            fillP.color = dimCol(b, m.s, m.color)
            for (rc in rangeRects(b, m.s, m.e)) c.drawRect(rc.left, rc.bottom, rc.right, rc.bottom + 2f * dp, fillP)
        }
        // 당사자 칩
        strokeP.strokeWidth = 1.5f * dp
        for (ch in b.chips) {
            strokeP.color = dimCol(b, ch.s, if (ch.col in 0..4) PB[ch.col] else PB0)
            for (rc in rangeRects(b, ch.s, ch.e)) {
                rc.inset(0.75f * dp, 0.75f * dp)
                c.drawRoundRect(rc, rc.height() / 2f, rc.height() / 2f, strokeP)
            }
        }
        // 내가 칠한 것
        for (h in b.hlOps) {
            when (h.k) {
                "m" -> {}
                "ul" -> { fillP.color = UL_COL; for (rc in rangeRects(b, h.s, h.e)) c.drawRect(rc.left, rc.bottom - 2f * dp, rc.right, rc.bottom, fillP) }
                else -> { fillP.color = LawSet.hlColor(h.k); for (rc in rangeRects(b, h.s, h.e)) c.drawRoundRect(rc, 3f * dp, 3f * dp, fillP) }
            }
        }
        // 옮겨 온 자리 잠깐 노랗게
        if (jumpRanges.isNotEmpty()) {
            fillP.color = JUMP
            for ((jb, r) in jumpRanges) if (jb == bi) for (rc in rangeRects(b, r[0], r[1])) c.drawRect(rc, fillP)
        }
        // 끌어 고른 글
        textSelRange(bi)?.let { r ->
            fillP.color = SELECT_BG
            for (rc in rangeRects(b, r[0], r[1])) c.drawRect(rc, fillP)
        }
        // 글
        c.save()
        c.translate(b.tx, b.y + b.ty)
        sl.draw(c)
        c.restore()
        val m = fm(b)
        // 판례 키워드 밑줄
        val ms = LawSet.mustStyle
        if (ms == "line" || ms == "double") for (mu in b.musts) {
            fillP.color = dimCol(b, mu.s, MUST)
            forLines(b, mu.s, mu.e) { ln, x1, x2 ->
                val y = lineBase(b, ln) + 3f * dp
                if (ms == "line") c.drawRect(b.tx + x1, y, b.tx + x2, y + 1.5f * dp, fillP)
                else { c.drawRect(b.tx + x1, y, b.tx + x2, y + 1f * dp, fillP); c.drawRect(b.tx + x1, y + 2.5f * dp, b.tx + x2, y + 3.5f * dp, fillP) }
            }
        }
        // 내가 칠한 판례 키워드: 굵게 + 밑줄(색 없이)
        fillP.color = MUST
        for (h in b.hlOps) if (h.k == "m") forLines(b, h.s, h.e) { ln, x1, x2 ->
            val y = lineBase(b, ln) + 3f * dp
            c.drawRect(b.tx + x1, y, b.tx + x2, y + 1.5f * dp, fillP)
        }
        // 물결 밑줄(고쳐 쓴 구절, 못 찾은 문장)
        strokeP.strokeWidth = 1f * dp
        for (mk in b.marks) if (mk.wavy) {
            strokeP.color = dimCol(b, mk.s, WAVE)
            forLines(b, mk.s, mk.e) { ln, x1, x2 ->
                val y = lineBase(b, ln) + 4f * dp + 1.5f * dp
                pathTmp.reset()
                val x0 = b.tx + x1
                val wl = 6f * dp
                var x = x0
                pathTmp.moveTo(x, y)
                while (x < b.tx + x2) {
                    x = min(x + 1f * dp, b.tx + x2)
                    pathTmp.lineTo(x, y + 1.5f * dp * sin(2.0 * Math.PI * (x - x0) / wl).toFloat())
                }
                c.drawPath(pathTmp, strokeP)
            }
        }
        // 조문 링크 점선 밑줄
        fillP.color = ACCENT
        for (lr in b.lrefs) forLines(b, lr.s, lr.e) { ln, x1, x2 ->
            val y = lineBase(b, ln) + 3f * dp
            var x = b.tx + x1
            while (x < b.tx + x2) { c.drawRect(x, y, min(x + 1f * dp, b.tx + x2), y + 1f * dp, fillP); x += 2f * dp }
        }
        // 웹 판결 출처 링크 밑줄
        fillP.color = b.baseColor
        for (lk in b.links) forLines(b, lk.s, lk.e) { ln, x1, x2 ->
            val y = lineBase(b, ln) + m.descent * 0.35f
            c.drawRect(b.tx + x1, y, b.tx + x2, y + 1f * dp, fillP)
        }
        // 고른 문장·마우스를 올린 문장 테두리
        for (so in b.sentOps) {
            val isSel = so.k == sel
            val isHover = so.k == hoverSent && !isSel
            if (!isSel && !isHover) continue
            strokeP.color = if (isSel) ACCENT else STRONG
            strokeP.strokeWidth = (if (isSel) 2f else 1f) * dp
            for (rc in rangeRects(b, so.s, so.e, 1f * dp)) {
                rc.inset(-strokeP.strokeWidth / 2f, -strokeP.strokeWidth / 2f)
                c.drawRoundRect(rc, 4f * dp, 4f * dp, strokeP)
            }
        }
        // 잡은 띠
        if (hlSels.isNotEmpty()) {
            // 띠 색은 그대로 두고 줄마다 흰 여백+파란 실선을 둘러요
            for (h in b.hlOps) if (h.idx in hlSels) for (rc in rangeRects(b, h.s, h.e)) {
                SelRing.rect(c, rc.left, rc.top, rc.right, rc.bottom, dp)
            }
        }
    }

    private fun drawBox(c: Canvas, b: Blk) {
        rTmp.set(b.boxL, b.y, b.boxR, b.y + b.h)
        val r = 10f * dp
        if (b.kind == K_APPLY) {
            fillP.color = LINE
            c.drawRoundRect(rTmp, r, r, fillP)
            c.save()
            c.clipRect(b.boxL, b.y, b.boxL + 10f * dp, b.y + b.h)
            fillP.color = APPLY_BAR
            c.drawRoundRect(rTmp, r, r, fillP)
            c.restore()
            fillP.color = BOX_BG
            rTmp.set(b.boxL + 4f * dp, b.y + 1f * dp, b.boxR - 1f * dp, b.y + b.h - 1f * dp)
            c.drawRoundRect(rTmp, 7f * dp, 9f * dp, fillP)
        } else {
            fillP.color = BOX_BG
            c.drawRoundRect(rTmp, r, r, fillP)
            strokeP.color = LINE
            strokeP.strokeWidth = 1f * dp
            rTmp.inset(0.5f * dp, 0.5f * dp)
            c.drawRoundRect(rTmp, r, r, strokeP)
        }
        val lab = b.labLayout ?: return
        val ly = b.y + b.labY
        val rowH0 = if (b.tags.isEmpty()) lab.height.toFloat() else b.tags.filter { it.rect.top == 0f }.maxOfOrNull { it.rect.height() }?.let { max(it, lab.height.toFloat()) } ?: lab.height.toFloat()
        c.save()
        c.translate(b.tx, ly + (rowH0 - lab.height) / 2f)
        lab.draw(c)
        c.restore()
        for (tg in b.tags) {
            val st = TAG_STYLE[tg.kind] ?: TAG_STYLE[""]!!
            rTmp.set(b.tx + tg.rect.left, ly + tg.rect.top, b.tx + tg.rect.right, ly + tg.rect.bottom)
            fillP.color = st[0]
            c.drawRoundRect(rTmp, 5f * dp, 5f * dp, fillP)
            strokeP.color = st[1]
            strokeP.strokeWidth = 1f * dp
            rTmp.inset(0.5f * dp, 0.5f * dp)
            c.drawRoundRect(rTmp, 5f * dp, 5f * dp, strokeP)
            val tl = tg.layout ?: continue
            c.save()
            c.translate(b.tx + tg.rect.left + 8f * dp, ly + tg.rect.top + 2f * dp)
            tl.draw(c)
            c.restore()
        }
    }

    private fun drawBar(c: Canvas, b: Blk) {
        rTmp.set(b.boxL, b.y, b.boxR, b.y + b.h)
        val (bg, line, r) = when (b.barKind) {
            "nooc" -> Triple(Color.parseColor("#FFF8E8"), Color.parseColor("#E8C77B"), 10f)
            "web" -> Triple(Color.parseColor("#FFF4E5"), Color.parseColor("#F0C27B"), 8f)
            else -> Triple(Color.WHITE, LINE, 10f)
        }
        fillP.color = bg
        c.drawRoundRect(rTmp, r * dp, r * dp, fillP)
        strokeP.color = line
        strokeP.strokeWidth = 1f * dp
        rTmp.inset(0.5f * dp, 0.5f * dp)
        c.drawRoundRect(rTmp, r * dp, r * dp, strokeP)
        for ((i, bt) in b.btns.withIndex()) {
            rTmp.set(bt.rect.left, b.y + bt.rect.top, bt.rect.right, b.y + bt.rect.bottom)
            if (b.barKind == "nooc") {
                fillP.color = Color.WHITE
                c.drawRoundRect(rTmp, 6f * dp, 6f * dp, fillP)
                strokeP.color = Color.parseColor("#D8B25C")
                c.drawRoundRect(rTmp, 6f * dp, 6f * dp, strokeP)
            } else if (b.barKind == "ai") {
                // AI 상태 줄 단추는 늘 흰 바탕·진한 회색 테두리(마우스를 올리거나 눌러도 그대로)
                fillP.color = Color.WHITE
                c.drawRoundRect(rTmp, 6f * dp, 6f * dp, fillP)
                strokeP.color = STRONG
                c.drawRoundRect(rTmp, 6f * dp, 6f * dp, strokeP)
            } else if (pressedBtn == b to i || hoverBtn == b to i) {
                fillP.color = PANEL
                c.drawRoundRect(rTmp, 6f * dp, 6f * dp, fillP)
                strokeP.color = LINE
                c.drawRoundRect(rTmp, 6f * dp, 6f * dp, strokeP)
            }
            val tl = bt.layout ?: continue
            c.save()
            c.translate(rTmp.left + 10f * dp, rTmp.top + 5f * dp)
            tl.draw(c)
            c.restore()
        }
    }

    private var pressedBtn: Pair<Blk, Int>? = null
    private var hoverBtn: Pair<Blk, Int>? = null

    // ───────────────────────── 저장된 것 읽기·쓰기 ─────────────────────────

    private val OLD_CUT_KEY = Regex("^(.+)\\|([pw]\\d+s\\d+)$")
    private val OLD_ROLE_KEY = Regex("^(.+)\\|([pw]\\d+s\\d+)\\|(\\d+)$")
    // 예전 판이 문장 번호로 저장한 어구 고침(이 판결문에서 자리를 찾으면 글자 자리 모양으로 옮김)
    private val legacyCut = HashMap<String, JSONArray>()
    private val legacyRole = HashMap<String, HashMap<Int, String>>()
    private val legacyRawCut = LinkedHashMap<String, JSONObject>()
    private val legacyRawRole = LinkedHashMap<String, String>()

    private fun loadEdits(e: JSONObject?) {
        edits.clear(); roleFix.clear()
        legacyCut.clear(); legacyRole.clear(); legacyRawCut.clear(); legacyRawRole.clear()
        e?.optJSONObject("cut")?.let { cut ->
            for (k in cut.keys()) {
                val o = cut.optJSONObject(k) ?: continue
                val m = OLD_CUT_KEY.matchEntire(k)
                if (m != null && o.has("chunks")) { o.optJSONArray("chunks")?.let { legacyCut[m.groupValues[2]] = it }; legacyRawCut[k] = o }
                else edits[k] = JSONObject(o.toString())
            }
        }
        e?.optJSONObject("role")?.let { r ->
            for (k in r.keys()) {
                val v = r.opt(k) as? String ?: continue
                val m = OLD_ROLE_KEY.matchEntire(k)
                if (m != null) { legacyRole.getOrPut(m.groupValues[2]) { HashMap() }[m.groupValues[3].toInt()] = v; legacyRawRole[k] = v }
                else roleFix[k] = v
            }
        }
        if (sents.isNotEmpty()) migrateLegacy()
    }

    /** 예전 판의 어구 고침을 지금 문장 글로 옮깁니다. 문장을 찾지 못한 것은 예전 모양 그대로 둡니다. */
    private fun migrateLegacy() {
        if (legacyCut.isEmpty() && legacyRole.isEmpty()) return
        var changed = false
        for (sid in (legacyCut.keys + legacyRole.keys).toSet()) {
            val s = sents.firstOrNull { it.id == sid } ?: continue
            val e = LawMigrate.convertSentence(s.t, s.mk.optJSONArray("chunks"), legacyCut[sid], legacyRole[sid] ?: emptyMap())
            val key = editKey(s)
            if (e.length() > 0 && !edits.containsKey(key)) edits[key] = e
            legacyCut.remove(sid); legacyRole.remove(sid)
            legacyRawCut.keys.removeAll { OLD_CUT_KEY.matchEntire(it)?.groupValues?.get(2) == sid }
            legacyRawRole.keys.removeAll { OLD_ROLE_KEY.matchEntire(it)?.groupValues?.get(2) == sid }
            changed = true
        }
        if (changed) emitEditsSave()
    }

    private fun emitEditsSave() {
        val cut = JSONObject()
        for ((k, v) in edits) cut.put(k, v)
        for ((k, v) in legacyRawCut) if (!cut.has(k)) cut.put(k, v)
        val role = JSONObject()
        for ((k, v) in roleFix) role.put(k, v)
        for ((k, v) in legacyRawRole) if (!role.has(k)) role.put(k, v)
        onEditsChanged?.invoke(cut, role)
    }

    private fun hlReset() {
        hls = ArrayList(); hlSels = ArrayList(); hlUndo.clear(); hlRedo.clear(); hlPre = null; hlCut = -1
    }

    /** 칠한 것을 읽습니다. 이름표 k는 w(덜 중요한 내용)로, 예전 판의 화면 덩어리 기준 자리는 원문 기준 자리로 옮깁니다. */
    private fun loadHls(arr: JSONArray) {
        val c = cur
        var changed = false
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            var rec = JSONObject(o.toString())
            if (rec.optString("k") == "k") { rec.put("k", "w"); changed = true }
            if (c != null && LawMigrate.isOldHl(rec)) LawMigrate.convertHl(rec, c)?.let { rec = it; changed = true }
            hls.add(rec)
        }
        if (changed) hlSave()
    }

    private fun hlSave() { onHlChanged?.invoke(JSONArray().apply { for (h in hls) put(h) }) }

    private fun notifyUndoRedo() {
        onUndoRedoChanged?.invoke(canUndoHl(), canRedoHl())
        onToolChanged?.invoke()
    }

    private fun say(msg: String, ms: Int = 2600) {
        val s = onSay
        if (s != null) s(msg, ms) else onCopied?.invoke(msg)
    }

    // ───────────────────────── 내가 칠한 것 고치기 ─────────────────────────

    private fun snapshot(): List<JSONObject> = hls.map { JSONObject(it.toString()) }

    private fun hlBegin() { if (hlPre == null) hlPre = snapshot() }

    private fun hlCommit() {
        val pre = hlPre ?: return
        hlUndo.add(pre)
        while (hlUndo.size > HL_UNDO_MAX) hlUndo.removeAt(0)
        hlRedo.clear()
        hlPre = null
        hlSave()
        repaintHl()
        notifyUndoRedo()
    }

    private fun hlEdit(fn: () -> Boolean) {
        hlBegin()
        if (fn()) hlCommit() else hlPre = null
    }

    private fun hlStep(from: ArrayList<List<JSONObject>>, to: ArrayList<List<JSONObject>>) {
        if (from.isEmpty()) return
        to.add(snapshot())
        hls = ArrayList(from.removeAt(from.size - 1).map { JSONObject(it.toString()) })
        hlSels = ArrayList()
        hlCut = -1
        hlSave()
        repaintHl()
        notifyUndoRedo()
    }

    private fun hlSelect(list: List<Int>) {
        if (list == hlSels) return
        hlSels = ArrayList(list)
        if (cur != null) repaintHl() else invalidate()
        onToolChanged?.invoke()
    }

    /** 내가 칠한 것만 다시 칠합니다(판결문 글과 AI 표시는 그대로). */
    private fun repaintHl() {
        if (cur == null) { invalidate(); return }
        computeHlOps()
        for (b in blocks) finalizeBlock(b)
        relayout()
        invalidate()
    }

    private fun hlName(k: String): String = when (k) { "ul" -> "빨간 밑줄"; "er" -> "지우개"; else -> LawSet.HL_NAME[k] ?: "" }

    private fun hlColorOf(k: String): Int = if (k == "ul") UL_COL else LawSet.hlColor(k)

    private fun hlSame(a: JSONObject, b: JSONObject): Boolean {
        if (a.optString("z") != b.optString("z") || !a.has("k")) return false
        val same = if (a.optString("z") == "h") a.optString("sec") == b.optString("sec") else a.optInt("pi") == b.optInt("pi") && a.optInt("s") == b.optInt("s")
        return same && a.optInt("a") == b.optInt("a") && a.optInt("b") == b.optInt("b")
    }

    /** 그 덩어리 글의 [lo, hi)를 저장 모양으로. 앞뒤 빈칸은 뗍니다. */
    private fun hlRecord(u: UnitRef, lo0: Int, hi0: Int, k: String): JSONObject? {
        val bt = u.text
        var lo = lo0
        var hi = hi0
        while (lo < hi && bt[lo].isWhitespace()) lo++
        while (hi > lo && bt[hi - 1].isWhitespace()) hi--
        if (hi <= lo) return null
        if (u.kind == 0) {
            val t = secText(u.sec)
            val bs = t.indexOf(bt)
            if (bs < 0) return null
            return JSONObject().put("z", "h").put("sec", u.sec).put("a", bs + lo).put("b", bs + hi).put("t", t.substring(bs + lo, bs + hi)).put("k", k)
        }
        val par = reasonLines.getOrNull(u.pi) ?: return null
        val bs = par.indexOf(bt)
        if (bs < 0) return null
        val o0 = bs + lo
        val o1 = bs + hi
        val rs = LawPrompts.sentRanges(par)
        var si = rs.indexOfFirst { o0 >= it.first && o0 <= it.last }
        if (si < 0) si = 0
        val st = rs.getOrNull(si) ?: return null
        return JSONObject().put("z", "r").put("pi", u.pi).put("s", si).put("a", o0 - st.first).put("b", o1 - st.first).put("t", par.substring(o0, o1)).put("k", k)
    }

    /** 화면 자리(커서)를 판결문 원문 글자 번호로. 글자 없는 블록이면 다음 블록의 처음 */
    private fun docOf(p: Pos): Int {
        for (bi in p.bi until blocks.size) {
            val b = blocks[bi]
            val v = if (bi == p.bi) b.nextDoc.getOrElse(min(p.off, b.disp.length)) { -1 } else b.nextDoc.getOrElse(0) { -1 }
            if (v >= 0) return v
        }
        return allDoc.length
    }

    /** 끌어 고른 구간을 덩어리마다 하나씩 칠합니다. 같은 자리를 다시 칠하면 색만 바뀝니다. */
    private fun hlAddRange(p0: Pos, p1: Pos, k: String) {
        val a = if (cmpPos(p0, p1) <= 0) p0 else p1
        val b = if (a === p0) p1 else p0
        val g0 = docOf(a)
        val g1 = docOf(b)
        if (g1 <= g0) return
        val added = ArrayList<JSONObject>()
        for (u in units) {
            if (u.docEnd <= g0 || u.docStart >= g1) continue
            val lo = max(g0, u.docStart) - u.docStart
            val hi = min(g1, u.docEnd) - u.docStart
            hlRecord(u, lo, hi, k)?.let { added.add(it) }
        }
        if (added.isEmpty()) return
        hlEdit {
            hls = ArrayList(hls.filter { x -> added.none { y -> hlSame(x, y) } })
            hls.addAll(added)
            hlSels = ArrayList()
            true
        }
    }

    private fun hlText(r: JSONObject) {
        if (r.optString("z") == "h") {
            val t = secText(r.optString("sec"))
            r.put("t", t.substring(r.optInt("a").coerceIn(0, t.length), r.optInt("b").coerceIn(0, t.length)))
            return
        }
        val par = reasonLines.getOrNull(r.optInt("pi", -1)) ?: ""
        val rs = LawPrompts.sentRanges(par).getOrNull(r.optInt("s", 0)) ?: return
        val a = (rs.first + r.optInt("a")).coerceIn(0, par.length)
        val b = (rs.first + r.optInt("b")).coerceIn(a, par.length)
        r.put("t", par.substring(a, b))
    }

    /** 화면 한 자리를 그 표시가 쓰는 글자 번호로(a·b와 같은 기준). 같은 칸·문단 안에서만 셉니다. */
    private fun hlOffAt(r: JSONObject, x: Float, y: Float): Int? {
        val p = caretAt(x, y) ?: return null
        val b = blocks.getOrNull(p.bi) ?: return null
        val g = b.nextDoc.getOrElse(min(p.off, b.disp.length)) { -1 }
        if (g < 0) return null
        val us = hlUnits(r)
        val u = us.firstOrNull { it.blk === b && g >= it.docStart && g <= it.docEnd } ?: return null
        if (u.parOff < 0) return null
        val off = u.parOff + (g - u.docStart)
        if (r.optString("z") == "h") return off
        val par = reasonLines.getOrNull(r.optInt("pi", -1)) ?: return null
        val rs = LawPrompts.sentRanges(par).getOrNull(r.optInt("s", 0)) ?: return null
        return off - rs.first
    }

    private fun hlCutAt(x: Float, y: Float) {
        val i = hlCut
        hlCut = -1
        val rec = hls.getOrNull(i) ?: return
        val o = hlOffAt(rec, x, y)
        if (o == null || o <= rec.optInt("a") || o >= rec.optInt("b")) { say("띠 안의 글자 자리를 눌러야 끊어요. [끊기]를 다시 누르세요.", 3200); return }
        fun trim(r: JSONObject): Boolean {
            hlText(r)
            val t = r.optString("t")
            r.put("a", r.optInt("a") + (t.length - t.trimStart().length))
            r.put("b", r.optInt("b") - (t.length - t.trimEnd().length))
            hlText(r)
            return r.optInt("b") > r.optInt("a")
        }
        hlEdit {
            val r1 = JSONObject(rec.toString()).put("b", o)
            val r2 = JSONObject(rec.toString()).put("a", o)
            val keep = listOfNotNull(if (trim(r1)) r1 else null, if (trim(r2)) r2 else null)
            hls.removeAt(i)
            hls.addAll(i, keep)
            hlSels = ArrayList()
            true
        }
    }

    /** 칠한 띠 위의 가장 위(나중에 칠한) 띠 번호 */
    private fun bandAt(x: Float, y: Float): Int {
        val p = charAt(x, y) ?: return -1
        val b = blocks[p.bi]
        for (h in b.hlOps.asReversed()) if (p.off >= h.s && p.off < h.e) return h.idx
        return -1
    }

    private var hlErased = false

    private fun hlEraseAt(x: Float, y: Float) {
        val i = bandAt(x, y)
        if (i < 0) return
        hlBegin()
        hls.removeAt(i)
        hlSels = ArrayList()
        hlErased = true
        repaintHl()
    }

    // ───────────────────────── 고르기·옮기기 ─────────────────────────

    private fun visibleSents(): List<Int> {
        val f = getSrcFilter()
        return sents.indices.filter { f == "all" || sents[it].kind == f }
    }

    private fun step(d: Int) {
        val v = visibleSents()
        if (v.isEmpty()) return
        var i = v.indexOf(sel)
        i = if (i < 0) (if (d > 0) 0 else v.size - 1) else min(v.size - 1, max(0, i + d))
        select(v[i])
    }

    private fun select(k: Int) {
        sel = k
        invalidate()
        sents.getOrNull(k)?.let { onSrcSentenceTap?.invoke(it.id) }
        for (b in blocks) for (so in b.sentOps) if (so.k == k) {
            val rs = rangeRects(b, so.s, so.e)
            if (rs.isEmpty()) return
            val top = rs.first().top
            val bot = rs.last().bottom
            smoothTo((top + bot) / 2f - height / 2f)
            return
        }
    }

    private fun setView(v: String, notify: Boolean) {
        viewMode = v
        LawSet.view = v
        LawSet.save(notify = false)
        render()
        scroller.forceFinished(true)
        scrollYPos = 0f
        invalidate()
        if (notify) onViewChanged?.invoke(v)
    }

    private fun smoothTo(target: Float) {
        val t = target.coerceIn(0f, maxScrollY())
        scroller.forceFinished(true)
        val dy = (t - scrollYPos).roundToInt()
        if (dy == 0) return
        scroller.startScroll(0, scrollYPos.roundToInt(), 0, dy, 350)
        postInvalidateOnAnimation()
    }

    private fun rsnText(): String = if (rsnEnd > rsnStart) allDoc.substring(rsnStart, rsnEnd) else ""

    /** 원문 글자 구간들을 잠깐 노랗게 보이고, 첫 구간이 화면 위에서 1/3 자리에 오게 옮깁니다. */
    private fun flash(ranges: List<IntArray>): Boolean {
        if (ranges.isEmpty()) return false
        val out = ArrayList<Pair<Int, IntArray>>()
        for (r in ranges) blocks.forEachIndexed { bi, b ->
            val lo = b.nextDoc.getOrElse(0) { -1 }
            val hi = b.nextDoc.getOrElse(b.disp.length) { -1 }
            if (lo < 0 || hi <= r[0] || lo >= r[1]) return@forEachIndexed
            innerRange(b, r[0], r[1])?.let { out.add(bi to it) }
        }
        if (out.isEmpty()) return false
        jumpRanges = out
        jumpUntil = SystemClock.uptimeMillis() + 1800
        val (bi, r) = out.first()
        val rs = rangeRects(blocks[bi], r[0], r[1])
        if (rs.isNotEmpty()) smoothTo(rs.first().top - height / 3f)
        invalidate()
        return true
    }

    /** 판결 이유에서 그 말로 갑니다(법리 상자 안을 먼저). 못 찾으면 false */
    fun jumpText(str: String): Boolean {
        if (cur == null || str.isEmpty()) return false
        val t = rsnText()
        val hits = ArrayList<IntArray>()
        var i = t.indexOf(str)
        while (i >= 0) { hits.add(intArrayOf(i, i + str.length)); i = t.indexOf(str, i + str.length) }
        if (hits.isEmpty()) (findIn(t, str, 0) ?: LawPrompts.findNear(t, str, 0))?.let { hits.add(intArrayOf(it.first, it.last + 1)) }
        if (hits.isEmpty()) return false
        val inLaw = hits.firstOrNull { h -> units.any { u -> u.kind == 2 && rsnStart + h[0] >= u.docStart && rsnStart + h[0] < u.docEnd } }
        val h = inLaw ?: hits[0]
        return flash(listOf(intArrayOf(rsnStart + h[0], rsnStart + h[1])))
    }

    /** 조문 표시(점선 밑줄) 가운데 판결문 위에서 첫째인 것(key: 법 이름|조 6자리)이 화면 가운데에 오게 부드럽게 옮깁니다. 없으면 false */
    fun jumpLref(key: String): Boolean {
        for (b in blocks) {
            val lr = b.lrefs.firstOrNull { "${it.ref.name}|${it.ref.jo6}" == key } ?: continue
            val rs = rangeRects(b, lr.s, lr.e)
            if (rs.isEmpty()) continue
            smoothTo(rs.first().centerY() - height / 2f)
            return true
        }
        return false
    }

    /** 문장 번호(p0s1 꼴)들로 갑니다. '법리만' 보기에 없으면 '판결이유만'으로 바꿔 다시 찾습니다. 못 찾으면 false */
    fun jumpIds(ids: List<String>): Boolean {
        val c = cur ?: return false
        fun find(): List<IntArray> {
            val t = rsnText()
            val out = ArrayList<IntArray>()
            for (id in ids) {
                val core = HEAD.replaceFirst(noCites(LawPrompts.sentText(c.reason, id)), "").trim()
                if (core.isEmpty()) continue
                var a = t.indexOf(core.take(30))
                var b = min(t.length, a + core.length)
                if (a < 0) {
                    val f = findIn(t, core, 0) ?: LawPrompts.findNear(t, core, 0) ?: continue
                    a = f.first; b = f.last + 1
                }
                out.add(intArrayOf(rsnStart + a, rsnStart + b))
            }
            return out
        }
        var rs = find()
        if (rs.isEmpty() && viewMode == "law") { setView("reason", true); rs = find() }
        return flash(rs)
    }

    /**
     * 변형 사실 적용 줄의 법리 문장(law) 안 어구(chunk)로 갑니다. 어구는 그 법리 문장에서 먼저, 없으면 다른 법리 문장에서 찾고,
     * 못 찾으면 그 법리 문장 전체로, 그것도 없으면(법리 상자 밖 문장) 판결 이유에서 그 문장으로 갑니다. 못 찾으면 false
     */
    fun jumpLaw(law: String, chunk: String): Boolean {
        val c = cur ?: return false
        fun find(): List<IntArray> {
            val su = units.filter { it.kind == 2 }
            val own = su.filter { sents.getOrNull(it.k)?.id == law }
            val rest = su.filter { sents.getOrNull(it.k)?.id != law }
            if (chunk.isNotEmpty()) {
                for (u in own + rest) { val r = findIn(u.text, chunk, 0); if (r != null) return listOf(intArrayOf(u.docStart + r.first, u.docStart + r.last + 1)) }
                var best: Pair<UnitRef, Pair<IntRange, Double>>? = null
                for (u in own + rest) { val r = findNearScored(u.text, chunk) ?: continue; if (best == null || r.second > best.second.second) best = u to r }
                best?.let { return listOf(intArrayOf(it.first.docStart + it.second.first.first, it.first.docStart + it.second.first.last + 1)) }
            }
            val out = own.filter { it.text.isNotBlank() }.map { intArrayOf(it.docStart, it.docEnd) }
            if (out.isNotEmpty()) return out
            if (!Regex("^p\\d+s\\d+$").matches(law)) return emptyList()
            val t = rsnText()
            val core = HEAD.replaceFirst(noCites(LawPrompts.sentText(c.reason, law)), "").trim()
            if (core.isEmpty()) return emptyList()
            if (chunk.isNotEmpty()) findAny(t, chunk, 0)?.let { return listOf(intArrayOf(rsnStart + it.first, rsnStart + it.last + 1)) }
            val a = t.indexOf(core.take(30))
            return if (a >= 0) listOf(intArrayOf(rsnStart + a, rsnStart + min(t.length, a + core.length))) else emptyList()
        }
        var rs = find()
        if (rs.isEmpty() && viewMode == "law") { setView("reason", true); rs = find() }
        return flash(rs)
    }

    // ───────────────────────── 메뉴(길게 누르기·오른쪽 클릭) ─────────────────────────

    private class MenuAt(
        val k: Int = -1, val c: Chunk? = null, val ci: Int = -1, val pos: Int = -1, val tok: IntArray? = null,
        val pg: Int = 0, val ask: String = "", val lref: LawRef? = null, val lrefText: String = ""
    )

    private class MItem(val label: String, val act: String, val swatch: Int = 0, val swBorder: Boolean = false, val header: Boolean = false)

    private var menuAt: MenuAt? = null
    private var menu: PopupWindow? = null
    private var menuTs = 0L

    private fun closeMenu() {
        val m = menu
        menu = null
        menuAt = null
        try { m?.dismiss() } catch (_: Throwable) {}
    }

    private fun menuOpen(items: List<MItem>, vx: Float, vy: Float) {
        closeMenu()
        val ctx = context
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (6f * dp).roundToInt()
            setPadding(pad, pad, pad, pad)
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(Color.WHITE); cornerRadius = 10f * dp; setStroke(max(1, dp.roundToInt()), LINE)
            }
            elevation = 8f * dp
        }
        for (it in items) {
            val tv = TextView(ctx)
            tv.text = it.label
            if (it.header) {
                tv.textSize = 12f
                tv.setTextColor(SUBTLE)
                tv.setPadding((9f * dp).roundToInt(), (4f * dp).roundToInt(), (9f * dp).roundToInt(), (4f * dp).roundToInt())
            } else {
                tv.textSize = 13f
                tv.setTextColor(TEXT)
                tv.setPadding((10f * dp).roundToInt(), (5f * dp).roundToInt(), (10f * dp).roundToInt(), (5f * dp).roundToInt())
                tv.background = android.graphics.drawable.StateListDrawable().apply {
                    val on = android.graphics.drawable.GradientDrawable().apply { setColor(PANEL); cornerRadius = 6f * dp; setStroke(max(1, dp.roundToInt()), LINE) }
                    val down = android.graphics.drawable.GradientDrawable().apply { setColor(LawUi.RAISED); cornerRadius = 6f * dp; setStroke(max(1, dp.roundToInt()), LINE) }
                    addState(intArrayOf(android.R.attr.state_pressed), down)
                    addState(intArrayOf(android.R.attr.state_hovered), on)
                    addState(intArrayOf(), android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
                }
                tv.isClickable = true
                if (it.swatch != 0 || it.swBorder) {
                    val sw = android.graphics.drawable.GradientDrawable().apply {
                        setColor(if (it.swBorder) Color.TRANSPARENT else it.swatch); cornerRadius = 3f * dp
                        if (it.swBorder) setStroke(max(1, dp.roundToInt()), LINE)
                    }
                    val s = (11f * dp).roundToInt()
                    sw.setBounds(0, 0, s, s)
                    tv.setCompoundDrawables(sw, null, null, null)
                    tv.compoundDrawablePadding = (7f * dp).roundToInt()
                }
                val act = it.act
                tv.setOnClickListener { menuAct(act) }
            }
            box.addView(tv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        val root = rootView
        val vw = root.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
        val vh = root.height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
        val maxW = (vw - 16f * dp).roundToInt()
        box.minimumWidth = min((200f * dp).roundToInt(), maxW)
        box.measure(View.MeasureSpec.makeMeasureSpec(maxW, View.MeasureSpec.AT_MOST), View.MeasureSpec.makeMeasureSpec((vh - 16f * dp).roundToInt(), View.MeasureSpec.AT_MOST))
        val pw = PopupWindow(box, box.measuredWidth, box.measuredHeight, false)
        pw.isOutsideTouchable = true
        pw.setTouchInterceptor { _, ev ->
            if (ev.action == MotionEvent.ACTION_OUTSIDE) { closeMenu(); true } else false
        }
        val loc = IntArray(2)
        getLocationInWindow(loc)
        val x = (loc[0] + vx).roundToInt().coerceIn((8f * dp).roundToInt(), max((8f * dp).roundToInt(), vw - box.measuredWidth - (8f * dp).roundToInt()))
        val y = (loc[1] + vy).roundToInt().coerceIn((8f * dp).roundToInt(), max((8f * dp).roundToInt(), vh - box.measuredHeight - (8f * dp).roundToInt()))
        try { pw.showAtLocation(this, android.view.Gravity.NO_GRAVITY, x, y) } catch (_: Throwable) { return }
        menu = pw
        menuTs = SystemClock.uptimeMillis()
    }

    private val TOK_RE = Regex("[^\\s()\\[\\]{}「」『』,.]")
    private fun tokCh(t: String, i: Int) = i in t.indices && TOK_RE.matches(t[i].toString())
    private fun skipSp(t: String, p0: Int): Int { var p = p0; while (p < t.length && t[p].isWhitespace()) p++; return p }

    /** 어구 메뉴: 역할 바꾸기, 앞 덩어리와 잇기, 누른 글자 자리에서 끊기 */
    private fun openRoleMenu(k: Int, ci: Int, pos0: Int, vx: Float, vy: Float): Boolean {
        val s = sents.getOrNull(k) ?: return false
        val t = s.t
        val c = chunks(s).list.getOrNull(ci) ?: return false
        var pos = pos0
        if (pos < c.a || pos > c.b) pos = -1
        var tok: IntArray? = null
        if (pos >= 0) {
            var st = pos
            if (st > c.a && (st >= c.b || !tokCh(t, st)) && tokCh(t, st - 1)) st--
            if (st < c.b && tokCh(t, st)) {
                var e2 = st
                while (st > c.a && tokCh(t, st - 1)) st--
                while (e2 < c.b && tokCh(t, e2)) e2++
                tok = intArrayOf(st, e2)
            }
        }
        menuAt = null
        val at = MenuAt(k = k, c = c, ci = ci, pos = pos, tok = tok, pg = factsGroupOf(s.id))
        fun cut1(x: String) = if (x.length > 12) x.substring(0, 12) + "…" else x
        val word = if (tok != null) cut1(t.substring(tok[0], tok[1])) else ""
        val here = if (pos > c.a && pos < c.b && (tok == null || (pos != tok[0] && pos != tok[1])))
            "'" + t.substring(max(c.a, pos - 4), pos) + "|" + t.substring(pos, min(c.b, pos + 4)) + "'" else ""
        val items = ArrayList<MItem>()
        if (onAskAi != null) items.add(MItem("이 법리 AI에게 질문하기", "askai"))
        items.add(MItem("이 판례 보며 AI에게 묻기", "ask"))
        items.add(MItem("이 법리 새 탭에서 보기", "rule"))
        items.add(MItem("이 법리만 정리", "lone"))
        if (!AppEdition.isPublic) items.add(MItem("종이 묶음 후보 보기", "paper"))
        items.add(MItem("지금: ${ROLE_NAME[c.role] ?: "없음"}${if (c.fixed) " (직접 고침)" else if (c.ai) " (AI)" else ""}. 이 덩어리를", "", header = true))
        items.add(MItem("결론으로", "c", swatch = roleColor("c")))
        items.add(MItem("논거로", "r", swatch = roleColor("r")))
        items.add(MItem("색 없이", "none", swBorder = true))
        if (ci > 0) items.add(MItem("앞 덩어리와 잇기", "join"))
        if (tok != null && tok[0] > c.a) items.add(MItem("'$word' 앞에서 끊기", "cutB"))
        if (tok != null && skipSp(t, tok[1]) < c.b) items.add(MItem("'$word' 뒤에서 끊기", "cutA"))
        if (here.isNotEmpty()) items.add(MItem("$here 여기서 끊기", "cutH"))
        items.add(MItem("이 문장을 AI 표시대로 되돌리기", "reset"))
        menuOpen(items, vx, vy)
        menuAt = at
        return true
    }

    /** 법리 상자 밖 문단: 그 문장으로 묻기·정리·종이 묶음 후보 */
    private fun openSentMenu(bi: Int, off: Int, vx: Float, vy: Float): Boolean {
        val b = blocks.getOrNull(bi) ?: return false
        if (b.kind != K_PARA && b.kind != K_NOTE) return false
        if (b.segOps.any { off >= it.s && off < it.e }) return false
        textSelRange(bi)?.let { return false }
        val text: String
        val pos: Int
        val u = b.units.firstOrNull()
        if (u != null) {
            text = u.text
            pos = b.nextDoc.getOrElse(off) { -1 }.let { if (it < 0) -1 else it - u.docStart }
        } else { text = b.disp; pos = off }
        val r = LawPrompts.sentRanges(text).firstOrNull { pos >= it.first && pos <= it.last } ?: return false
        val items = ArrayList<MItem>()
        if (onAskAi != null) items.add(MItem("이 법리 AI에게 질문하기", "askai"))
        items.addAll(listOf(MItem("이 판례 보며 AI에게 묻기", "ask"), MItem("이 법리 새 탭에서 보기", "rule"), MItem("이 법리만 정리", "lone")))
        if (!AppEdition.isPublic) items.add(MItem("종이 묶음 후보 보기", "paper"))
        menuOpen(items, vx, vy)
        menuAt = MenuAt(ask = text.substring(r.first, r.last + 1).trim(), pg = 0)
        return true
    }

    private fun openLrefMenu(lr: LrefOp, vx: Float, vy: Float): Boolean {
        menuOpen(listOf(MItem("이 조문 새 탭에서 보기", "artTab"), MItem("복사", "copy")), vx, vy)
        menuAt = MenuAt(lref = lr.ref, lrefText = lr.text)
        return true
    }

    /** 조문 링크 → 어구 → 문단 차례로 메뉴를 엽니다. 연 메뉴가 없으면 false */
    private fun openDocMenu(x: Float, y: Float, vx: Float, vy: Float): Boolean {
        val p = charAt(x, y) ?: return false
        val b = blocks[p.bi]
        b.lrefs.firstOrNull { p.off >= it.s && p.off < it.e }?.let { return openLrefMenu(it, vx, vy) }
        b.segOps.firstOrNull { p.off >= it.s && p.off < it.e }?.let { sg ->
            val u = b.units.firstOrNull { it.kind == 2 && it.k == sg.k } ?: return false
            val g = b.nextDoc.getOrElse(p.off) { -1 }
            val pos = if (g < 0) -1 else g - u.docStart
            return openRoleMenu(sg.k, sg.ci, pos, vx, vy)
        }
        return openSentMenu(p.bi, p.off, vx, vy)
    }

    private fun loneTarget(m: MenuAt): Pair<String, String> {
        val sel0 = WS_RUN.replace(textSelString(), " ").trim()
        if (sel0.length >= 2) return sel0 to ""
        val s = sents.getOrNull(m.k)
        val c = m.c
        if (s != null && c != null) {
            val tx = s.t.substring(c.a, c.b)
            return if (tx.isNotBlank()) tx to s.t else s.t to ""
        }
        return m.ask to ""
    }

    private val WS_RUN = Regex("\\s+")

    private fun openLaw(r: LawRef) {
        val f = onOpenLaw
        if (f != null) f(r.name, r.jo6, r.label) else onLinkTap?.invoke(cur?.no ?: "", r.name, r.jo6, r.label)
    }

    private fun copyText(t: String) {
        val ok = try {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("판결문", t))
            true
        } catch (_: Throwable) { false }
        if (ok) say("복사했어요.", 2500) else say("복사하지 못했어요. 글을 끌어 골라 복사해 주세요.", 5000)
    }

    private fun menuAct(act: String) {
        val m = menuAt ?: return
        when (act) {
            "ask" -> { closeMenu(); onAskPrefill?.invoke(m.ask.ifEmpty { sents.getOrNull(m.k)?.t ?: "" }); return }
            "askai" -> { val (t, _) = loneTarget(m); closeMenu(); onAskAi?.invoke(t, cur?.no ?: ""); return }
            "paper" -> { closeMenu(); onShowPaper?.invoke(m.pg); return }
            "lone" -> { val (t, ctx) = loneTarget(m); closeMenu(); val f = onLone; if (f != null) f(t, ctx) else onOpenLoneTab?.invoke(t); return }
            "rule" -> { val (t, ctx) = loneTarget(m); closeMenu(); val f = onRule; if (f != null) f(t, ctx) else onOpenRuleTab?.invoke(t); return }
            "artTab" -> {
                closeMenu()
                val l = m.lref ?: return
                if (onOpenArtTab?.invoke(l.name, l.jo6, cur?.ymd ?: "") != true) {
                    val f = onArtMenuFail
                    if (f != null) f(l.name, l.jo6) else openLaw(l)
                }
                return
            }
            "copy" -> { closeMenu(); if (m.lref != null) copyText(m.lrefText); return }
        }
        closeMenu()
        editAct(m, act)
    }

    /** 어구 고치기: 역할(c r none), 잇기(join), 끊기(cutB cutA cutH), 되돌리기(reset) */
    private fun editAct(m: MenuAt, act: String) {
        val s = sents.getOrNull(m.k) ?: return
        val c = m.c ?: return
        val key = editKey(s)
        val t = s.t
        if (act == "reset") {
            edits.remove(key)
            val pre = (cur?.no ?: "") + "|"
            val flat = WS1.replace(s.t, "")
            roleFix.keys.removeAll { it.startsWith(pre) && flat.contains(it.substring(pre.length)) }
        } else {
            editsOf(s)
            val e = edits.getOrPut(key) { JSONObject().put("v", 2).put("cut", JSONArray()).put("join", JSONArray()).put("role", JSONObject()) }
            val cut = intList(e.optJSONArray("cut"))
            val join = intList(e.optJSONArray("join"))
            val role = e.optJSONObject("role") ?: JSONObject()
            when (act) {
                "c", "r", "p", "d", "none" -> role.put(c.a.toString(), if (act == "none") "" else act)
                "join" -> {
                    cut.removeAll { skipSp(t, it) == c.a }
                    if (c.a !in join) join.add(c.a)
                    role.remove(c.a.toString())
                }
                "cutB", "cutA", "cutH" -> {
                    val i = when (act) { "cutB" -> m.tok?.get(0); "cutA" -> m.tok?.get(1); else -> m.pos } ?: return
                    if (i < 0) return
                    val a2 = skipSp(t, i)
                    join.remove(a2)
                    if (i !in cut) cut.add(i)
                    role.put(a2.toString(), c.role)
                    if (!role.has(c.a.toString())) role.put(c.a.toString(), c.role)
                }
                else -> return
            }
            e.put("v", 2).put("cut", JSONArray(cut)).put("join", JSONArray(join)).put("role", role)
        }
        emitEditsSave()
        if (!LawSet.showRole) { LawSet.showRole = true; LawSet.save() }
        render()
    }

    // ───────────────────────── 화면 자리 → 글자 자리 ─────────────────────────

    private class Pos(val bi: Int, val off: Int)

    private fun cmpPos(a: Pos, b: Pos): Int = if (a.bi != b.bi) a.bi - b.bi else a.off - b.off

    /** 누른 자리의 글자 사이(커서 자리). 블록 사이 빈 곳이면 아래 블록의 첫 줄로 봅니다. (x, y는 판결문 전체 기준) */
    private fun caretAt(x: Float, y: Float): Pos? {
        if (blocks.isEmpty()) return null
        var bi = blocks.indexOfFirst { y < it.y + it.h }
        if (bi < 0) bi = blocks.size - 1
        val b = blocks[bi]
        val sl = b.layout ?: return null
        if (sl.height <= 0) return Pos(bi, 0)
        val ly = (y - b.y - b.ty).coerceIn(0f, sl.height - 1f)
        val ln = sl.getLineForVertical(ly.toInt())
        return Pos(bi, sl.getOffsetForHorizontal(ln, x - b.tx))
    }

    /** 누른 자리 아래의 글자(글자 밖이면 null) */
    private fun charAt(x: Float, y: Float): Pos? {
        val bi = blocks.indexOfFirst { y >= it.y && y < it.y + it.h }
        if (bi < 0) return null
        val b = blocks[bi]
        val sl = b.layout ?: return null
        val ly = y - b.y - b.ty
        if (ly < 0 || ly >= sl.height) return null
        val ln = sl.getLineForVertical(ly.toInt())
        val lx = x - b.tx
        val left = sl.getLineLeft(ln)
        if (lx < left || lx > left + sl.getLineMax(ln)) return null
        var off = sl.getOffsetForHorizontal(ln, lx)
        if (off > sl.getLineStart(ln) && sl.getPrimaryHorizontal(off) > lx) off--
        val le = sl.getLineEnd(ln)
        if (off >= le) off = le - 1
        if (off < 0) return null
        return Pos(bi, off)
    }

    // ───────────────────────── 손가락·마우스 ─────────────────────────

    private val mNone = 0
    private val mPend = 1
    private val mScroll = 2
    private val mHlPend = 3
    private val mHlDraw = 4
    private val mErase = 5
    private val mRange = 6
    private val mHandle = 7
    private val mSelH = 8
    private val mMselPend = 9
    private val mMsel = 10
    private val mUbar = 11
    private val mBar = 12
    private val mTwo = 13

    private var mode = mNone
    private var downX = 0f
    private var downY = 0f
    private var lastY = 0f
    private var vt: VelocityTracker? = null
    private val vc = ViewConfiguration.get(context)
    private val handler = Handler(Looper.getMainLooper())
    private var lpRun: Runnable? = null
    private var lpEatUntil = 0L
    private var ctxTs = 0L
    private var handleEnd = -1
    private var selHandle = -1
    private val rgPts = ArrayList<FloatArray>()

    private fun scrollByPx(dy: Float) {
        val n = (scrollYPos + dy).coerceIn(0f, maxScrollY())
        if (n != scrollYPos) { scrollYPos = n; invalidate() }
    }

    private fun focusY(ev: MotionEvent): Float {
        var s = 0f
        var n = 0
        for (i in 0 until ev.pointerCount) if (!(ev.actionMasked == MotionEvent.ACTION_POINTER_UP && i == ev.actionIndex)) { s += ev.getY(i); n++ }
        return if (n > 0) s / n else ev.y
    }

    private fun cancelLp() { lpRun?.let { handler.removeCallbacks(it) }; lpRun = null }

    private fun scheduleLp(x: Float, y: Float, vy: Float) {
        if (hlTool.isNotEmpty() || hlRange.isNotEmpty() || cur == null) return
        val r = Runnable {
            lpRun = null
            if (mode != mPend) return@Runnable
            if (selA != null) {
                // 글을 고른 채 길게 누르면 메뉴 없이 그 자리 낱말을 새로 고르고, 손을 떼도 누르기로 치지 않아요
                lpEatUntil = SystemClock.uptimeMillis() + 900
                mode = mNone
                if (wordSelect(x, y)) {
                    performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                    startSelMode()
                }
                return@Runnable
            }
            if (openDocMenu(x, y, x, vy)) {
                lpEatUntil = SystemClock.uptimeMillis() + 900
                performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                mode = mNone
            } else if (wordSelect(x, y)) {
                lpEatUntil = SystemClock.uptimeMillis() + 900
                performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                mode = mNone
                startSelMode()
            }
        }
        lpRun = r
        handler.postDelayed(r, 500)
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        val x = ev.x
        val vy = ev.y
        val y = vy + scrollYPos
        val isMouse = ev.getToolType(0) == MotionEvent.TOOL_TYPE_MOUSE
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                scroller.forceFinished(true)
                vt?.recycle()
                vt = VelocityTracker.obtain().also { it.addMovement(ev) }
                downX = x; downY = vy; lastY = vy
                cancelLp()
                hideTip()
                if (isMouse && (ev.buttonState and MotionEvent.BUTTON_SECONDARY) != 0) { contextAt(x, y, x, vy); mode = mNone; return true }
                if (uBarItemAt(x, y) != null) { mode = mUbar; return true }
                handleAt(x, y).let { if (it >= 0) { handleEnd = it; mode = mHandle; return true } }
                selHandleAt(x, y).let { if (it >= 0) { selHandle = it; mode = mSelH; return true } }
                barBtnAt(x, y)?.let { pressedBtn = it; mode = mBar; invalidate(); return true }
                if (hlRange.isNotEmpty() && cur != null) { rgPts.clear(); rgPts.add(floatArrayOf(x, y)); mode = mRange; return true }
                if (hlTool == "er" && cur != null) { hlErased = false; mode = mErase; hlEraseAt(x, y); return true }
                if (hlTool.isNotEmpty() && cur != null) { mode = mHlPend; return true }
                if (isMouse) { mode = mMselPend; return true }
                mode = mPend
                scheduleLp(x, y, vy)
                return true
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                cancelLp()
                when (mode) {
                    mRange -> rgPts.clear()
                    mHlDraw, mHlPend -> { selA = null; selB = null }
                    mErase -> if (hlErased) hlCommit() else hlPre = null
                    mHandle -> { handleEnd = -1; if (hlPre != null) hlCommit() }
                }
                mode = mTwo
                lastY = focusY(ev)
                invalidate()
                return true
            }
            MotionEvent.ACTION_POINTER_UP -> {
                if (mode == mTwo) lastY = focusY(ev)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                vt?.addMovement(ev)
                when (mode) {
                    mPend -> {
                        if (abs(x - downX) > 10f * dp || abs(vy - downY) > 10f * dp) cancelLp()
                        if (abs(vy - downY) > vc.scaledTouchSlop || abs(x - downX) > vc.scaledTouchSlop) { cancelLp(); mode = mScroll; scrollByPx(lastY - vy); lastY = vy }
                    }
                    mScroll -> { scrollByPx(lastY - vy); lastY = vy }
                    mTwo -> { val fy = focusY(ev); scrollByPx(lastY - fy); lastY = fy }
                    mHlPend -> if (hypot(x - downX, vy - downY) >= 6f * dp) {
                        mode = mHlDraw
                        selA = caretAt(downX, downY + scrollYPos)
                        selB = caretAt(x, y)
                        invalidate()
                    }
                    mHlDraw -> { selB = caretAt(x, y); invalidate() }
                    mErase -> if (hypot(x - downX, vy - downY) >= 6f * dp) hlEraseAt(x, y)
                    mRange -> {
                        if (hlRange == "rect") { if (rgPts.size < 2) rgPts.add(floatArrayOf(x, y)) else rgPts[1] = floatArrayOf(x, y) }
                        else { val l = rgPts.last(); if (hypot(x - l[0], y - l[1]) >= 3f * dp) rgPts.add(floatArrayOf(x, y)) }
                        invalidate()
                    }
                    mHandle -> hlHMove(x, y)
                    mSelH -> {
                        val p = caretAt(x, y - 24f * dp)
                        if (p != null) { if (selHandle == 0) selA = p else selB = p; invalidate() }
                    }
                    mMselPend -> if (hypot(x - downX, vy - downY) > vc.scaledTouchSlop) {
                        clearTextSelection()
                        selA = caretAt(downX, downY + scrollYPos)
                        selB = caretAt(x, y)
                        mode = mMsel
                        invalidate()
                    }
                    mMsel -> { selB = caretAt(x, y); invalidate() }
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                cancelLp()
                when (mode) {
                    mPend, mMselPend -> tap(x, y)
                    mScroll -> {
                        val v = vt
                        if (v != null) {
                            v.computeCurrentVelocity(1000, vc.scaledMaximumFlingVelocity.toFloat())
                            val fv = v.yVelocity
                            if (abs(fv) > vc.scaledMinimumFlingVelocity) {
                                scroller.fling(0, scrollYPos.roundToInt(), 0, (-fv).roundToInt(), 0, 0, 0, maxScrollY().roundToInt())
                                postInvalidateOnAnimation()
                            }
                        }
                    }
                    mHlPend -> hlTap(x, y)
                    mHlDraw -> {
                        val a = selA
                        val b = caretAt(x, y)
                        selA = null; selB = null
                        if (a != null && b != null) hlAddRange(a, b, hlTool)
                        invalidate()
                    }
                    mErase -> {
                        if (hlErased) hlCommit() else hlPre = null
                        if (hypot(x - downX, vy - downY) < 6f * dp) tap(x, y)
                    }
                    mRange -> rangeUp()
                    mHandle -> { handleEnd = -1; hlCommit() }
                    mSelH -> { selHandle = -1; startSelMode() }
                    mMsel -> { if (textSelString().isNotEmpty()) startSelMode() else clearTextSelection() }
                    mUbar -> uBarItemAt(x, y)?.let { uBarAct(it.second) }
                    mBar -> {
                        val p = pressedBtn
                        pressedBtn = null
                        val q = barBtnAt(x, y)
                        if (p != null && q != null && p.first === q.first && p.second == q.second) barAct(p.first.btns[p.second].act)
                        invalidate()
                    }
                }
                mode = mNone
                vt?.recycle(); vt = null
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                cancelLp()
                when (mode) {
                    mHandle -> { handleEnd = -1; hlPre = null; repaintHl() }
                    mErase -> if (hlErased) hlCommit() else hlPre = null
                    mRange -> rgPts.clear()
                    mHlDraw -> { selA = null; selB = null }
                }
                pressedBtn = null
                mode = mNone
                vt?.recycle(); vt = null
                invalidate()
                return true
            }
        }
        return true
    }

    /** 도구를 켠 채 끌지 않고 누름: 끊기 → 띠 잡기 → 잡은 띠 풀기, 그 밖은 보통 누르기 */
    private fun hlTap(x: Float, y: Float) {
        if (hlCut >= 0) { hlCutAt(x, y); return }
        val i = bandAt(x, y)
        if (i >= 0) { hlSelect(listOf(i)); return }
        if (hlSels.isNotEmpty()) hlSelect(emptyList())
        tap(x, y)
    }

    private fun tap(x: Float, y: Float) {
        if (SystemClock.uptimeMillis() < lpEatUntil) return
        if (hlCut >= 0) { hlCutAt(x, y); return }
        if (selA != null) clearTextSelection()
        val p = charAt(x, y)
        if (p != null) {
            val b = blocks[p.bi]
            b.links.firstOrNull { p.off >= it.s && p.off < it.e }?.let { onOpenUrl?.invoke(it.url); return }
            b.musts.firstOrNull { it.kw.isNotEmpty() && p.off >= it.s && p.off < it.e }?.let {
                if (!jumpText(it.kw)) say("법리 상자에서 이 키워드를 찾지 못했어요.")
                return
            }
            b.lrefs.firstOrNull { p.off >= it.s && p.off < it.e }?.let { openLaw(it.ref); return }
            b.sentOps.firstOrNull { p.off >= it.s && p.off < it.e }?.let { select(it.k); return }
        }
        if (sel >= 0) { sel = -1; invalidate() }
    }

    /** 오른쪽 클릭: 조문 링크·어구·문단 메뉴. 고른 글 위면 복사 메뉴 */
    private fun contextAt(x: Float, y: Float, vx: Float, vy: Float) {
        val now = SystemClock.uptimeMillis()
        if (now < lpEatUntil || now - ctxTs < 300) return
        ctxTs = now
        if (openDocMenu(x, y, vx, vy)) return
        if (selA != null) startSelMode()
    }

    private fun barBtnAt(x: Float, y: Float): Pair<Blk, Int>? {
        for (b in blocks) {
            if (b.kind != K_BAR || y < b.y || y > b.y + b.h) continue
            b.btns.forEachIndexed { i, bt -> if (x >= bt.rect.left && x <= bt.rect.right && y >= b.y + bt.rect.top && y <= b.y + bt.rect.bottom) return b to i }
        }
        return null
    }

    private fun barAct(act: String) {
        when (act) {
            "keys" -> onOpenKeys?.invoke()
            "on" -> onAiTurnOn?.invoke()
            "mark" -> onAiPressMark?.invoke()
        }
    }

    override fun onGenericMotionEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_SCROLL) {
            val v = ev.getAxisValue(MotionEvent.AXIS_VSCROLL)
            if (v != 0f) {
                scroller.forceFinished(true)
                scrollYPos = (scrollYPos - v * 72f * dp).coerceIn(0f, maxScrollY())
                invalidate()
                return true
            }
        }
        if (ev.actionMasked == MotionEvent.ACTION_BUTTON_PRESS && ev.actionButton == MotionEvent.BUTTON_SECONDARY) {
            contextAt(ev.x, ev.y + scrollYPos, ev.x, ev.y)
            return true
        }
        return super.onGenericMotionEvent(ev)
    }

    override fun computeScroll() {
        if (scroller.computeScrollOffset()) {
            scrollYPos = scroller.currY.toFloat().coerceIn(0f, maxScrollY())
            postInvalidateOnAnimation()
        }
    }

    override fun onDetachedFromWindow() {
        closeMenu()
        hideTip()
        cancelLp()
        super.onDetachedFromWindow()
    }

    // ───────────────────────── 마우스를 올렸을 때 ─────────────────────────

    private var tipWin: PopupWindow? = null
    private var tipText: String? = null
    private var tipRun: Runnable? = null

    override fun onHoverEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_HOVER_ENTER, MotionEvent.ACTION_HOVER_MOVE -> {
                val x = ev.x
                val y = ev.y + scrollYPos
                val p = charAt(x, y)
                val k = if (p == null) -1 else blocks[p.bi].sentOps.firstOrNull { p.off >= it.s && p.off < it.e }?.k ?: -1
                if (k != hoverSent) { hoverSent = k; invalidate() }
                val hb = barBtnAt(x, y)
                if (hb?.first !== hoverBtn?.first || hb?.second != hoverBtn?.second) { hoverBtn = hb; invalidate() }
                scheduleTip(tooltipAt(x, y, p), ev.x, ev.y)
            }
            MotionEvent.ACTION_HOVER_EXIT -> { hoverSent = -1; hoverBtn = null; scheduleTip(null, 0f, 0f); invalidate() }
        }
        return true
    }

    /** 법리 상자로 가는 판례 키워드(적용한 곳) 위에서는 마우스 모양을 손가락으로 */
    override fun onResolvePointerIcon(event: MotionEvent, pointerIndex: Int): PointerIcon? {
        val p = charAt(event.getX(pointerIndex), event.getY(pointerIndex) + scrollYPos)
        if (p != null && blocks.getOrNull(p.bi)?.musts?.firstOrNull { p.off >= it.s && p.off < it.e }?.kw?.isNotEmpty() == true)
            return PointerIcon.getSystemIcon(context, PointerIcon.TYPE_HAND)
        return super.onResolvePointerIcon(event, pointerIndex)
    }

    private fun josaOf(w: String, a: String, b: String): String {
        if (w.isEmpty()) return b
        val ch = w.last()
        if (ch.isDigit()) return if ("013678".indexOf(ch) >= 0) a else b
        val c = ch.code - 0xAC00
        return if (c in 0 until 11172 && c % 28 > 0) a else b
    }

    private fun tooltipAt(x: Float, y: Float, p: Pos?): String? {
        uBarItemAt(x, y)?.let { (_, act) ->
            if (act in HL_PICK) return "${hlName(act)}(으)로 바꾸기"
            if (act == "cut") return "누른 뒤 이 띠 안의 글자 자리를 누르면 그 자리에서 둘로 나눠요"
            return null
        }
        when (handleAt(x, y)) {
            0 -> return "여기를 끌면 칠한 구간의 앞이 늘거나 줄어요"
            1 -> return "여기를 끌면 칠한 구간의 뒤가 늘거나 줄어요"
        }
        barBtnAt(x, y)?.let { (b, i) -> return b.btns[i].title.ifEmpty { null } }
        if (p == null) return null
        val b = blocks[p.bi]
        b.hlOps.lastOrNull { p.off >= it.s && p.off < it.e }?.let { return "내가 칠한 ${hlName(it.k)} (한 번 누르면 색 바꾸기·지우기)" }
        b.badges.firstOrNull { p.off >= it.s && p.off < it.e }?.let {
            return "오른쪽 AI 정리의 적용 ${if (it.n in 1..CIRC.length) CIRC[it.n - 1].toString() else it.n.toString()}"
        }
        b.musts.firstOrNull { p.off >= it.s && p.off < it.e }?.let {
            return if (it.kw.isEmpty()) "판례 키워드 (AI가 고름)" else "판례 키워드 '${it.kw}'${josaOf(it.kw, "을", "를")} 이 사건에 적용한 곳 (누르면 법리 상자의 그 키워드로)"
        }
        b.lrefs.firstOrNull { p.off >= it.s && p.off < it.e }?.let { return "${it.ref.label} 조문 보기" }
        b.segOps.firstOrNull { p.off >= it.s && p.off < it.e && it.title.isNotEmpty() }?.let { return it.title }
        return null
    }

    private fun scheduleTip(t: String?, vx: Float, vy: Float) {
        if (t == tipText) return
        hideTip()
        tipText = t
        if (t == null) return
        val r = Runnable { showTip(t, vx, vy) }
        tipRun = r
        handler.postDelayed(r, 600)
    }

    private fun hideTip() {
        tipRun?.let { handler.removeCallbacks(it) }
        tipRun = null
        tipText = null
        try { tipWin?.dismiss() } catch (_: Throwable) {}
        tipWin = null
    }

    private fun showTip(t: String, vx: Float, vy: Float) {
        tipRun = null
        if (!isAttachedToWindow) return
        val tv = TextView(context).apply {
            text = t
            textSize = 12f
            setTextColor(TEXT)
            maxWidth = (320f * dp).roundToInt()
            setPadding((8f * dp).roundToInt(), (4f * dp).roundToInt(), (8f * dp).roundToInt(), (4f * dp).roundToInt())
            background = android.graphics.drawable.GradientDrawable().apply { setColor(Color.WHITE); cornerRadius = 4f * dp; setStroke(max(1, dp.roundToInt()), STRONG) }
        }
        val root = rootView
        val vw = root.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
        val vh = root.height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
        tv.measure(View.MeasureSpec.makeMeasureSpec(vw, View.MeasureSpec.AT_MOST), View.MeasureSpec.makeMeasureSpec(vh, View.MeasureSpec.AT_MOST))
        val pw = PopupWindow(tv, tv.measuredWidth, tv.measuredHeight, false)
        pw.isTouchable = false
        val loc = IntArray(2)
        getLocationInWindow(loc)
        var px = (loc[0] + vx + 12f * dp).roundToInt()
        var py = (loc[1] + vy + 20f * dp).roundToInt()
        px = px.coerceIn(0, max(0, vw - tv.measuredWidth - 4))
        if (py + tv.measuredHeight > vh) py = (loc[1] + vy - tv.measuredHeight - 8f * dp).roundToInt()
        try { pw.showAtLocation(this, android.view.Gravity.NO_GRAVITY, px, py); tipWin = pw } catch (_: Throwable) {}
    }

    // ───────────────────────── 끌어 고른 글(복사) ─────────────────────────

    private var selA: Pos? = null
    private var selB: Pos? = null
    private var actionMode: ActionMode? = null
    private var selKeep = false

    private fun selOrdered(): Pair<Pos, Pos>? {
        val a = selA ?: return null
        val b = selB ?: return null
        return if (cmpPos(a, b) <= 0) a to b else b to a
    }

    private fun textSelRange(bi: Int): IntArray? {
        val (a, b) = selOrdered() ?: return null
        if (cmpPos(a, b) == 0 || bi < a.bi || bi > b.bi) return null
        val n = blocks.getOrNull(bi)?.disp?.length ?: return null
        val s = if (bi == a.bi) a.off.coerceIn(0, n) else 0
        val e = if (bi == b.bi) b.off.coerceIn(0, n) else n
        return if (e > s) intArrayOf(s, e) else null
    }

    private fun textSelString(): String {
        val (a, b) = selOrdered() ?: return ""
        val sb = StringBuilder()
        for (bi in a.bi..b.bi) {
            val r = textSelRange(bi) ?: continue
            val blk = blocks[bi]
            if (sb.isNotEmpty()) sb.append('\n')
            for (i in r[0] until r[1]) {
                val ch = blk.disp[i]
                if (ch == ' ') { if (blk.dd[i] >= 0) sb.append(' ') } else sb.append(ch)
            }
        }
        return sb.toString()
    }

    private fun clearTextSelection() {
        selA = null
        selB = null
        val m = actionMode
        actionMode = null
        if (m != null) { selKeep = true; try { m.finish() } catch (_: Throwable) {}; selKeep = false }
        invalidate()
    }

    /** 길게 누른 자리의 낱말을 고릅니다. */
    private fun wordSelect(x: Float, y: Float): Boolean {
        val p = charAt(x, y) ?: return false
        val t = blocks[p.bi].disp
        if (t.isEmpty()) return false
        val wi = BreakIterator.getWordInstance(java.util.Locale.KOREAN)
        wi.setText(t)
        var e = wi.following(p.off)
        if (e == BreakIterator.DONE) e = t.length
        var s = wi.previous()
        if (s == BreakIterator.DONE) s = 0
        if (e <= s || t.substring(s, e).isBlank()) { s = p.off; e = p.off + 1 }
        selA = Pos(p.bi, s)
        selB = Pos(p.bi, e)
        invalidate()
        return true
    }

    private val selCb = object : ActionMode.Callback2() {
        override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean {
            menu.add(Menu.NONE, 1, 0, "복사")
            menu.add(Menu.NONE, 2, 1, "모두 선택")
            return true
        }
        override fun onPrepareActionMode(mode: ActionMode, menu: Menu): Boolean = false
        override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean {
            when (item.itemId) {
                1 -> {
                    val t = textSelString()
                    try {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText("판결문", t))
                    } catch (_: Throwable) {}
                    mode.finish()
                }
                2 -> {
                    if (blocks.isNotEmpty()) { selA = Pos(0, 0); selB = Pos(blocks.size - 1, blocks.last().disp.length) }
                    invalidate()
                    mode.invalidateContentRect()
                }
            }
            return true
        }
        override fun onDestroyActionMode(mode: ActionMode) {
            if (actionMode === mode) actionMode = null
            if (!selKeep) { selA = null; selB = null; invalidate() }
        }
        override fun onGetContentRect(mode: ActionMode, view: View, outRect: Rect) {
            val (a, b) = selOrdered() ?: run { outRect.set(0, 0, width, 1); return }
            var l = Float.MAX_VALUE; var t = Float.MAX_VALUE; var r = -Float.MAX_VALUE; var bt = -Float.MAX_VALUE
            for (bi in a.bi..b.bi) {
                val rg = textSelRange(bi) ?: continue
                for (rc in rangeRects(blocks[bi], rg[0], rg[1])) {
                    if (rc.bottom < scrollYPos || rc.top > scrollYPos + height) continue
                    l = min(l, rc.left); t = min(t, rc.top); r = max(r, rc.right); bt = max(bt, rc.bottom)
                }
            }
            if (l > r) { outRect.set(0, 0, width, 1); return }
            outRect.set(l.toInt(), (t - scrollYPos).toInt(), ceil(r).toInt(), ceil(bt - scrollYPos).toInt())
        }
    }

    private fun startSelMode() {
        if (textSelString().isEmpty()) return
        val m = actionMode
        if (m != null) { m.invalidateContentRect(); return }
        actionMode = try { startActionMode(selCb, ActionMode.TYPE_FLOATING) } catch (_: Throwable) { null }
    }

    private fun themeDrawable(attr: Int): Drawable? = try {
        val a = context.obtainStyledAttributes(intArrayOf(attr))
        val d = a.getDrawable(0)
        a.recycle()
        d
    } catch (_: Throwable) { null }

    private val handleL: Drawable? by lazy { themeDrawable(android.R.attr.textSelectHandleLeft) }
    private val handleR: Drawable? by lazy { themeDrawable(android.R.attr.textSelectHandleRight) }
    private val selHRects = arrayOf(RectF(), RectF())
    private var selHOn = false

    /** 고른 글 끝 자리(x, 줄 아래). start면 그 글자 앞, 아니면 그 글자 뒤 */
    private fun caretXY(p: Pos, start: Boolean): FloatArray? {
        val b = blocks.getOrNull(p.bi) ?: return null
        val sl = b.layout ?: return null
        val n = sl.text.length
        val off = p.off.coerceIn(0, n)
        val ln = if (start || off == 0) sl.getLineForOffset(off) else sl.getLineForOffset(off - 1)
        val x = if (off < sl.getLineEnd(ln) || ln == sl.lineCount - 1) sl.getPrimaryHorizontal(off) else sl.getLineLeft(ln) + sl.getLineMax(ln)
        return floatArrayOf(b.tx + x, lineBase(b, ln) + fm(b).descent)
    }

    private fun selHandleAt(x: Float, y: Float): Int {
        if (!selHOn) return -1
        for (i in 0..1) { val r = selHRects[i]; if (x >= r.left - 6f * dp && x <= r.right + 6f * dp && y >= r.top - 6f * dp && y <= r.bottom + 6f * dp) return i }
        return -1
    }

    // ───────────────────────── 잡은 띠·범위 그리기 ─────────────────────────

    private val hdl = arrayOfNulls<FloatArray>(2)

    private fun bandRects(i: Int): List<RectF> {
        val out = ArrayList<RectF>()
        for (b in blocks) for (h in b.hlOps) if (h.idx == i) out.addAll(rangeRects(b, h.s, h.e))
        return out
    }

    private fun handleAt(x: Float, y: Float): Int {
        if (hlSels.size != 1) return -1
        for (i in 0..1) { val h = hdl[i] ?: continue; if (hypot(x - h[0], y - h[1]) <= 15f * dp) return i }
        return -1
    }

    private fun hlHMove(x: Float, y: Float) {
        if (hlSels.size != 1) return
        val rec = hls.getOrNull(hlSels[0]) ?: return
        val o = hlOffAt(rec, x, y) ?: return
        var a = rec.optInt("a")
        var b = rec.optInt("b")
        if (handleEnd == 0) a = min(o, b - 1) else b = max(o, a + 1)
        if (a == rec.optInt("a") && b == rec.optInt("b")) return
        hlBegin()
        rec.put("a", a).put("b", b)
        hlText(rec)
        repaintHl()
    }

    private fun drawHandles(c: Canvas) {
        hdl[0] = null; hdl[1] = null
        if (hlSels.size == 1) {
            val rs = bandRects(hlSels[0])
            if (rs.isNotEmpty()) {
                hdl[0] = floatArrayOf(rs.first().left, rs.first().bottom)
                hdl[1] = floatArrayOf(rs.last().right, rs.last().bottom)
                for (h in hdl) {
                    if (h == null) continue
                    fillP.color = Color.argb(0x59, 0, 0, 0)
                    c.drawCircle(h[0], h[1] + 1f * dp, 8.5f * dp, fillP)
                    fillP.color = Color.WHITE
                    c.drawCircle(h[0], h[1], 9.5f * dp, fillP)
                    fillP.color = BSEL
                    c.drawCircle(h[0], h[1], 7.5f * dp, fillP)
                    fillP.color = Color.WHITE
                    c.drawCircle(h[0], h[1], 2.5f * dp, fillP)
                }
            }
        }
        selHOn = false
        val (a, b) = selOrdered() ?: return
        if (cmpPos(a, b) == 0 || mode == mHlDraw || mode == mMsel) return
        val pa = caretXY(a, true) ?: return
        val pb = caretXY(b, false) ?: return
        val dl = handleL
        val dr = handleR
        val lw = dl?.intrinsicWidth?.toFloat() ?: 22f * dp
        val lh = dl?.intrinsicHeight?.toFloat() ?: 22f * dp
        val rw = dr?.intrinsicWidth?.toFloat() ?: 22f * dp
        val rh = dr?.intrinsicHeight?.toFloat() ?: 22f * dp
        val startR = RectF(pa[0] - lw * 0.75f, pa[1], pa[0] + lw * 0.25f, pa[1] + lh)
        val endR = RectF(pb[0] - rw * 0.25f, pb[1], pb[0] + rw * 0.75f, pb[1] + rh)
        // 손잡이 0은 selA, 1은 selB를 움직입니다(끌다가 앞뒤가 바뀔 수 있음).
        val aFirst = cmpPos(selA!!, selB!!) <= 0
        selHRects[0].set(if (aFirst) startR else endR)
        selHRects[1].set(if (aFirst) endR else startR)
        if (dl != null && dr != null) {
            dl.setBounds(startR.left.toInt(), startR.top.toInt(), startR.right.toInt(), startR.bottom.toInt()); dl.draw(c)
            dr.setBounds(endR.left.toInt(), endR.top.toInt(), endR.right.toInt(), endR.bottom.toInt()); dr.draw(c)
        } else {
            fillP.color = ACCENT
            c.drawCircle(pa[0], pa[1] + 8f * dp, 8f * dp, fillP)
            c.drawCircle(pb[0], pb[1] + 8f * dp, 8f * dp, fillP)
        }
        selHOn = true
    }

    private val uItems = ArrayList<Pair<RectF, String>>()

    private fun uBarItemAt(x: Float, y: Float): Pair<RectF, String>? = uItems.firstOrNull { it.first.contains(x, y) }

    private fun uBarAct(act: String) {
        when (act) {
            in HL_PICK -> hlEdit {
                var ch = false
                for (i in hlSels) { val r = hls.getOrNull(i) ?: continue; if (r.optString("k") != act) { r.put("k", act); ch = true } }
                ch
            }
            "cut" -> { if (hlSels.isNotEmpty()) { hlCut = hlSels[0]; say("이 띠 안에서 끊을 글자 자리를 누르세요.", 4000) } }
            "del" -> hlEdit {
                if (hlSels.isEmpty()) false
                else {
                    val s = hlSels.toSet()
                    hls = ArrayList(hls.filterIndexed { i, _ -> i !in s })
                    hlSels = ArrayList()
                    true
                }
            }
            "end" -> hlSelect(emptyList())
        }
    }

    private fun drawUBar(c: Canvas) {
        uItems.clear()
        if (hlSels.isEmpty() || hls.getOrNull(hlSels[0]) == null) return
        val rs = bandRects(hlSels[0])
        if (rs.isEmpty()) return
        val r = rs.first()
        val top = scrollYPos
        if (r.bottom < top + 2f * dp || r.top > top + height - 2f * dp) return
        val n = hlSels.size
        val only = if (n == 1) hls[hlSels[0]] else null
        val lab = plainLayout(if (n > 1) "고른 것 ${n}개" else "내가 칠한 것", 12f, 400, SUBTLE, 1.2f, 2000)
        class It(val w: Float, val h: Float, val act: String, val sl: StaticLayout?)
        val items = ArrayList<It>()
        items.add(It(lab.getLineMax(0) + 6f * dp, lab.height.toFloat(), "", lab))
        for (k in HL_PICK) items.add(It(26f * dp, 22f * dp, k, null))
        fun tb(label: String, act: String, col: Int) { val sl = plainLayout(label, 13f, 400, col, 1.2f, 2000); items.add(It(sl.getLineMax(0) + 20f * dp, sl.height + 10f * dp, act, sl)) }
        if (only != null) tb("끊기", "cut", TEXT)
        tb("지우기", "del", DEL_COL)
        tb("끝", "end", TEXT)
        val gap = 4f * dp
        val w = items.sumOf { it.w.toDouble() }.toFloat() + gap * (items.size - 1) + 10f * dp + 2f * dp
        val hh = (items.maxOf { it.h }) + 6f * dp + 2f * dp
        var y = r.top - hh - 6f * dp
        if (y < top + 4f * dp) y = r.bottom + 6f * dp
        y = y.coerceIn(top + 6f * dp, max(top + 6f * dp, top + height - hh - 6f * dp))
        val x = max(6f * dp, min(r.left, width - w - 6f * dp))
        rTmp.set(x, y, x + w, y + hh)
        fillP.color = Color.argb(0x24, 0, 0, 0)
        rTmp.offset(0f, 2f * dp)
        c.drawRoundRect(rTmp, 8f * dp, 8f * dp, fillP)
        rTmp.offset(0f, -2f * dp)
        fillP.color = PAPER
        c.drawRoundRect(rTmp, 8f * dp, 8f * dp, fillP)
        strokeP.color = STRONG
        strokeP.strokeWidth = 1f * dp
        c.drawRoundRect(rTmp, 8f * dp, 8f * dp, strokeP)
        var cx = x + 1f * dp + 5f * dp
        val cy = y + hh / 2f
        for (it in items) {
            val rr = RectF(cx, cy - it.h / 2f, cx + it.w, cy + it.h / 2f)
            when {
                it.act.isEmpty() -> { c.save(); c.translate(cx + 3f * dp, cy - it.h / 2f); it.sl?.draw(c); c.restore() }
                it.act in HL_PICK -> {
                    val on = only != null && only.optString("k") == it.act
                    if (it.act == "ul") {
                        fillP.color = UL_COL
                        c.drawRect(rr.left + 1f * dp, rr.bottom - 3f * dp, rr.right - 1f * dp, rr.bottom, fillP)
                    } else {
                        fillP.color = hlColorOf(it.act)
                        c.drawRoundRect(rr, 5f * dp, 5f * dp, fillP)
                    }
                    strokeP.color = if (on) STRONG else LINE
                    strokeP.strokeWidth = 1f * dp
                    if (it.act != "ul") c.drawRoundRect(rr, 5f * dp, 5f * dp, strokeP)
                    if (on) {
                        strokeP.color = ACCENT
                        strokeP.strokeWidth = 2f * dp
                        val ir = RectF(rr); ir.inset(2f * dp, 2f * dp)
                        c.drawRoundRect(ir, 4f * dp, 4f * dp, strokeP)
                    }
                    uItems.add(rr to it.act)
                }
                else -> {
                    c.save(); c.translate(cx + 10f * dp, cy - it.h / 2f + 5f * dp); it.sl?.draw(c); c.restore()
                    uItems.add(rr to it.act)
                }
            }
            cx += it.w + gap
        }
    }

    private fun drawRange(c: Canvas) {
        if (mode != mRange || rgPts.size < 2) return
        val white = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = Color.argb(0xE6, 0xFF, 0xFF, 0xFF); strokeWidth = 3.5f * dp }
        val blue = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = BSEL; strokeWidth = 2f * dp }
        fillP.color = Color.argb(0x1A, 30, 79, 216)
        if (hlRange == "rect") {
            val a = rgPts[0]
            val b = rgPts[1]
            rTmp.set(min(a[0], b[0]), min(a[1], b[1]), max(a[0], b[0]), max(a[1], b[1]))
            c.drawRect(rTmp, fillP)
            c.drawRect(rTmp, white)
            c.drawRect(rTmp, blue)
            for (p in listOf(rTmp.left to rTmp.top, rTmp.right to rTmp.top, rTmp.left to rTmp.bottom, rTmp.right to rTmp.bottom)) {
                val dot = Paint(Paint.ANTI_ALIAS_FLAG)
                dot.color = Color.WHITE
                c.drawCircle(p.first, p.second, 6f * dp, dot)
                dot.color = BSEL
                c.drawCircle(p.first, p.second, 5f * dp, dot)
            }
        } else {
            pathTmp.reset()
            pathTmp.moveTo(rgPts[0][0], rgPts[0][1])
            for (i in 1 until rgPts.size) pathTmp.lineTo(rgPts[i][0], rgPts[i][1])
            pathTmp.close()
            val dash = DashPathEffect(floatArrayOf(5f * dp, 4f * dp), 0f)
            white.pathEffect = dash
            blue.pathEffect = dash
            c.drawPath(pathTmp, fillP)
            c.drawPath(pathTmp, white)
            c.drawPath(pathTmp, blue)
        }
    }

    private fun inPoly(x: Float, y: Float, p: List<FloatArray>): Boolean {
        var c = false
        var j = p.size - 1
        for (i in p.indices) {
            val xi = p[i][0]; val yi = p[i][1]; val xj = p[j][0]; val yj = p[j][1]
            if ((yi > y) != (yj > y) && x < (xj - xi) * (y - yi) / (yj - yi) + xi) c = !c
            j = i
        }
        return c
    }

    private fun segX(ax: Float, ay: Float, bx: Float, by: Float, cx: Float, cy: Float, dx: Float, dy: Float): Boolean {
        fun s(px: Float, py: Float, qx: Float, qy: Float, rx: Float, ry: Float) = (qx - px) * (ry - py) - (qy - py) * (rx - px)
        val d1 = s(cx, cy, dx, dy, ax, ay); val d2 = s(cx, cy, dx, dy, bx, by)
        val d3 = s(ax, ay, bx, by, cx, cy); val d4 = s(ax, ay, bx, by, dx, dy)
        return ((d1 > 0 && d2 < 0) || (d1 < 0 && d2 > 0)) && ((d3 > 0 && d4 < 0) || (d3 < 0 && d4 > 0))
    }

    private fun polyTouch(r: RectF, pts: List<FloatArray>): Boolean {
        if (inPoly(r.left, r.top, pts) || inPoly(r.right, r.top, pts) || inPoly(r.left, r.bottom, pts) || inPoly(r.right, r.bottom, pts) ||
            inPoly(r.centerX(), r.centerY(), pts)) return true
        val e = arrayOf(floatArrayOf(r.left, r.top, r.right, r.top), floatArrayOf(r.right, r.top, r.right, r.bottom),
            floatArrayOf(r.right, r.bottom, r.left, r.bottom), floatArrayOf(r.left, r.bottom, r.left, r.top))
        var j = pts.size - 1
        for (i in pts.indices) {
            val x = pts[i][0]; val y = pts[i][1]
            if (x >= r.left && x <= r.right && y >= r.top && y <= r.bottom) return true
            for (q in e) if (segX(pts[j][0], pts[j][1], x, y, q[0], q[1], q[2], q[3])) return true
            j = i
        }
        return false
    }

    private fun rangeUp() {
        val pts = ArrayList(rgPts)
        val kind = hlRange
        rgPts.clear()
        invalidate()
        if (pts.size < 2) return
        val l = pts.minOf { it[0] }; val r = pts.maxOf { it[0] }
        val t = pts.minOf { it[1] }; val b = pts.maxOf { it[1] }
        if (r - l < 6f * dp && b - t < 6f * dp) return
        hlRange = ""
        onToolChanged?.invoke()
        val box = RectF(l, t, r, b)
        class Got(val i: Int, val top: Float, val left: Float)
        val got = ArrayList<Got>()
        val vTop = scrollYPos
        val vBot = scrollYPos + height
        for (i in hls.indices) {
            var hit = false
            var first: RectF? = null
            for (rc in bandRects(i)) {
                if (rc.bottom < vTop || rc.top > vBot) continue
                if (!hit) hit = RectF.intersects(rc, box) && (kind == "rect" || polyTouch(rc, pts))
                if (first == null) first = rc
            }
            if (hit) got.add(Got(i, first?.top ?: 0f, first?.left ?: 0f))
        }
        got.sortWith(compareBy<Got>({ it.top }, { it.left }))
        hlSelect(got.map { it.i })
        if (got.isEmpty()) say("범위 안에 내가 칠한 표시가 없어요.", 2200)
    }

    // ───────────────────────── 시험용 ─────────────────────────

    internal fun currentScrollY(): Float = scrollYPos
    internal fun blockCount(): Int = blocks.size

    internal fun blockAtForTest(idx: Int): DocBlock? {
        val b = blocks.getOrNull(idx) ?: return null
        val kind = when (b.kind) {
            K_BAR -> BlockKind.BAR; K_TITLE -> BlockKind.TITLE; K_META -> BlockKind.META; K_H2 -> BlockKind.H2
            K_PARA -> BlockKind.PARA; K_LAW -> BlockKind.LAW; K_APPLY -> BlockKind.APPLY; else -> BlockKind.NOTE
        }
        val spans = b.segOps.map { AiSpan(it.s, it.e, it.role, it.lite, sents.getOrNull(it.k)?.id ?: "", it.ci) }
        return DocBlock(kind, b.disp, b.kind == K_LAW, b.kind == K_APPLY, b.sec, b.pi, spans, b.sentOps.map { sents.getOrNull(it.k)?.id ?: "" })
    }

    /** 시험: 문장 k의 어구 덩어리 ci 메뉴를 열고 메뉴 글들을 돌려줘요 */
    internal fun openRoleMenuForTest(k: Int, ci: Int): List<String> { openRoleMenu(k, ci, -1, 40f, 40f); return menuLabelsForTest() }
    /** 시험: 문단 bi의 off 글자 자리 문장 메뉴 */
    internal fun openSentMenuForTest(bi: Int, off: Int): List<String> { openSentMenu(bi, off, 40f, 40f); return menuLabelsForTest() }
    internal fun menuLabelsForTest(): List<String> {
        val box = menu?.contentView as? ViewGroup ?: return emptyList()
        return (0 until box.childCount).mapNotNull { (box.getChildAt(it) as? TextView)?.text?.toString() }
    }
    internal fun menuViewForTest(): View? = menu?.contentView
    internal fun menuActForTest(act: String) = menuAct(act)
    internal fun sentCountForTest(): Int = sents.size
    internal fun blockCountForTest(): Int = blocks.size

    internal fun userHighlightsForTest(): JSONArray = JSONArray().apply { for (h in hls) put(JSONObject(h.toString())) }

    internal fun addHighlightForTest(blockIdx: Int, startChar: Int, endChar: Int, colorCode: String) {
        if (blockIdx !in blocks.indices) return
        hlAddRange(Pos(blockIdx, startChar), Pos(blockIdx, endChar), colorCode)
    }

    internal fun applyAiRoleEditForTest(sentId: String, chunkIdx: Int, roleCode: String) {
        val k = sents.indexOfFirst { it.id == sentId }
        val c = sents.getOrNull(k)?.let { chunks(it).list.getOrNull(chunkIdx) } ?: return
        editAct(MenuAt(k = k, c = c, ci = chunkIdx), if (roleCode.isEmpty()) "none" else roleCode)
    }

    internal fun applyAiCutSplitForTest(blockIdx: Int, sentId: String, localIdx: Int, splitOff: Int) {
        val b = blocks.getOrNull(blockIdx) ?: return
        val segs = b.segOps.filter { sents.getOrNull(it.k)?.id == sentId }
        val sg = segs.getOrNull(localIdx) ?: return
        val u = b.units.firstOrNull { it.kind == 2 && it.k == sg.k } ?: return
        val g = b.nextDoc.getOrElse(splitOff.coerceIn(0, b.disp.length)) { -1 }
        if (g < 0) return
        val pos = g - u.docStart
        val c = chunks(sents[sg.k]).list.getOrNull(sg.ci) ?: return
        if (pos <= c.a || pos >= c.b) return
        editAct(MenuAt(k = sg.k, c = c, ci = sg.ci, pos = pos), "cutH")
    }

    internal fun applyAiCutMergeForTest(blockIdx: Int, sentId: String, localIdx: Int) {
        val b = blocks.getOrNull(blockIdx) ?: return
        val segs = b.segOps.filter { sents.getOrNull(it.k)?.id == sentId }
        val sg = segs.getOrNull(localIdx) ?: return
        if (sg.ci <= 0) return
        val c = chunks(sents[sg.k]).list.getOrNull(sg.ci) ?: return
        editAct(MenuAt(k = sg.k, c = c, ci = sg.ci), "join")
    }

    internal fun measureLineMetricsForTest(sampleText: String, spSize: Float, widthPx: Int): List<LineInkMetrics> {
        val tp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, spSize, resources.displayMetrics)
            typeface = LawFonts.regular
        }
        val sl = StaticLayout.Builder.obtain(sampleText, 0, sampleText.length, tp, max(60, widthPx))
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setLineSpacing(0f, 1.55f)
            .setIncludePad(false)
            .build()
        return (0 until sl.lineCount).map { ln -> computeLineInkMetrics(sl, ln, 0f, dp) }
    }

    /** 시험용: 화면 글 자리 구간의 판결문 원문 글자 구간이 지금 노랗게 보이는지 */
    internal fun jumpRangesForTest(): List<Pair<Int, IntArray>> = jumpRanges
    internal fun clearJumpForTest(scrollY: Float = -1f) {
        jumpRanges = emptyList()
        scroller.forceFinished(true)
        if (scrollY >= 0f) scrollYPos = scrollY.coerceIn(0f, maxScrollY())
    }
    /** 시험용: 굴러가는 중이면 그 끝 자리, 아니면 지금 자리 */
    internal fun scrollEndForTest(): Float = if (!scroller.isFinished) scroller.finalY.toFloat() else scrollYPos
    internal fun maxScrollForTest(): Float = maxScrollY()
    /** 시험용: 블록 bi의 화면 글 구간 [s, e) 첫 줄 위쪽(판결문 전체 기준) */
    internal fun rangeTopForTest(bi: Int, s: Int, e: Int): Float = blocks.getOrNull(bi)?.let { rangeRects(it, s, e).firstOrNull()?.top } ?: -1f

    /** 시험용: 블록의 당사자 칩·판례 키워드·출처 밑줄·내가 칠한 것(화면 글 자리) */
    internal fun chipsForTest(idx: Int): List<IntArray> = blocks.getOrNull(idx)?.chips?.map { intArrayOf(it.s, it.e, it.col) } ?: emptyList()
    internal fun mustsForTest(idx: Int): List<IntArray> = blocks.getOrNull(idx)?.musts?.map { intArrayOf(it.s, it.e) } ?: emptyList()
    internal fun srcMarksForTest(idx: Int): List<Pair<IntArray, Boolean>> = blocks.getOrNull(idx)?.marks?.map { intArrayOf(it.s, it.e, it.color) to it.wavy } ?: emptyList()
    internal fun hlOpsForTest(idx: Int): List<Pair<IntArray, String>> = blocks.getOrNull(idx)?.hlOps?.map { intArrayOf(it.s, it.e, it.idx) to it.k } ?: emptyList()
    internal fun weightAtForTest(idx: Int, off: Int): Int = blocks.getOrNull(idx)?.wt?.getOrNull(off) ?: 0
}
