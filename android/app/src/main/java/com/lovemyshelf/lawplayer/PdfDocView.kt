package com.lovemyshelf.lawplayer

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.RenderNode
import android.os.SystemClock
import android.view.GestureDetector
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.DecelerateInterpolator
import android.widget.OverScroller
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** 점(x,y)을 모으는 늘어나는 배열 */
class FloatList {
    var a = FloatArray(512)
    var size = 0
    fun add(x: Float, y: Float) {
        if (size + 2 > a.size) a = a.copyOf(a.size * 2)
        a[size++] = x; a[size++] = y
    }
    fun clear() { size = 0 }
    fun toArray(): FloatArray = a.copyOf(size)
    val count get() = size / 2
}

/** S펜 속도 적응형 저역통과 필터 (One-Euro Filter: f_c,min=1.5Hz, beta=0.007, f_c,d=1.0Hz) */
private class OneEuroFilter(
    private val minCutoff: Double = 1.5,
    private val beta: Double = 0.007,
    private val dCutoff: Double = 1.0
) {
    private var init = false
    private var xPrev = 0.0
    private var dxPrev = 0.0
    private var tPrev = 0L

    fun reset(x: Float, tMs: Long) {
        init = true
        xPrev = x.toDouble()
        dxPrev = 0.0
        tPrev = tMs
    }

    private fun alpha(cutoff: Double, dt: Double): Double {
        val tau = 1.0 / (2.0 * Math.PI * cutoff)
        return 1.0 / (1.0 + tau / dt)
    }

    fun filter(x: Float, tMs: Long): Float {
        if (!init) { reset(x, tMs); return x }
        val cfg = CalcCfg.current
        val dtMs = tMs - tPrev
        val dt = if (dtMs > 0L) (dtMs / 1000.0).coerceAtMost(0.2) else (1.0 / 120.0)
        if (dtMs > 0L) tPrev = tMs
        val xd = x.toDouble()
        val dx = (xd - xPrev) / dt
        val aD = alpha(cfg.fCD, dt)
        val dxHat = aD * dx + (1.0 - aD) * dxPrev
        val cutoff = cfg.fCMin + cfg.beta * abs(dxHat)
        val a = alpha(cutoff, dt)
        val xHat = a * xd + (1.0 - a) * xPrev
        xPrev = xHat
        dxPrev = dxHat
        return xHat.toFloat()
    }
}

/**
 * PDF 한 개를 보여 주고, 펜 입력을 받는 화면.
 * - 옆으로 넘기기(paged, 처음 값): 한 쪽씩. 확대했을 때는 손가락이 쪽 안에서 움직이고, 끝에서 더 밀면 다음 쪽이 따라 들어와요.
 * 옆 쪽은 넘긴 뒤 보일 자리 그대로 미리 그려 둬서, 넘길 때 멈칫하지 않아요.
 * - 위아래로 이어 보기: 세로 연속 스크롤 방식.
 * - 쪽 맞춤(옆으로 넘기기만): 폭에 맞추기(처음 값) / 쪽 전체 보기. 어느 쪽이든 손가락으로 쪽 전체까지 줄일 수 있어요.
 * - 옆으로 넘길 때 손가락 방향 고정: 처음 움직인 방향(위아래·옆)으로만 손을 뗄 때까지 움직여요(위아래로 읽다가 쪽이 옆으로 흔들리지 않게).
 * - 판례 번호 아래 연한 점선(화면에만): 손가락으로 누르면 판례 탭에서 열고, 길게 누르면 번호를 복사해요.
 * - 그림을 넣으면 도구는 그대로이고 넣은 그림만 골라져요. S펜이 그 그림·손잡이에 닿으면 옮기거나 크기를 바꾸고,
 * 밖에 닿으면 고른 것을 풀고 그 획은 고른 도구로 그대로 써요.
 * 손가락: 넘기기·확대·띠 고치기. 펜: 쓰기·지우기·고르기.
 * 좌표: 쪽 pt → 화면 px는 (쪽 왼쪽 + x - ox(쪽)) * scale + sh(쪽).
 */
@SuppressLint("ViewConstructor")
class PdfDocView(context: Context, val session: DocSession, private val host: Host) : View(context) {

    interface Host {
        val tool: ToolType
        fun style(t: ToolType): ToolStyle
        fun onSelectionChanged(v: PdfDocView)
        /** 열린 글상자·메모가 있으면 닫고 true(이번 누름은 그것으로 끝) */
        fun onDocTap(): Boolean
        fun openNote(v: PdfDocView, a: Annot, isNew: Boolean)
        /** 글상자 열기. 새 글상자는 w·h가 0이면 (x, y)에 글을 따라 늘어나는 것, 아니면 (x, y) 왼쪽 위에 그 크기로 */
        fun editText(v: PdfDocView, page: Int, existing: Annot?, x: Float, y: Float, w: Float, h: Float)
        fun showImage(v: PdfDocView, a: Annot)
        fun onViewport(v: PdfDocView)
        /** 지금 고른 형광펜·밑줄 단추 */
        fun mark(): MarkTool?
        /** 손가락으로 띠를 눌렀을 때(a가 null이면 닫기) */
        fun onBandTap(v: PdfDocView, a: Annot?)
        /** 판례 번호를 손가락으로 눌렀을 때: 판례 탭에서 열기 */
        fun openCase(v: PdfDocView, no: String)
        /** 조문을 손가락으로 눌렀을 때: 조문 탭에서 열기 */
        fun openArt(v: PdfDocView, law: String, jo: String)
        /** 판례 번호·조문을 길게 눌렀을 때: [새 탭에서 보기][복사]. sx·sy는 이 화면 안 자리 */
        fun markMenu(v: PdfDocView, m: CaseMark, sx: Float, sy: Float)
        /** 형광펜·밑줄 띠를 길게 눌렀을 때: [이 법리 새 탭에서 보기][이 법리만 정리] */
        fun bandMenu(v: PdfDocView, a: Annot, sx: Float, sy: Float)
        /** 일반 글자를 길게 눌렀을 때(판례 번호·형광펜 띠보다 뒤 차례) */
        fun textLongPress(v: PdfDocView, page: Int, px: Float, py: Float, sx: Float, sy: Float)
        /** 글자 선택 범위를 정하거나 손잡이를 놓았을 때 위 메뉴 표시 */
        fun textSelMenu(v: PdfDocView, page: Int, text: String, marks: List<LoneMark>, sx: Float, sy: Float)
        /** 글자 선택이 풀렸을 때 */
        fun textSelClear(v: PdfDocView)
        /** 형광펜을 그어 뗀 직후(왼쪽 끝 세로 6색 바 표시용) */
        fun onHlDrawn(v: PdfDocView, a: Annot)
        /** 새 획이나 터치가 시작될 때(띄워 둔 6색 바 자동 닫기용) */
        fun onStrokeStart(v: PdfDocView)
    }

    /** 일반 글자 길게 누르기로 잡은 문장 선택 범위(글자 층 또는 AI 읽은 줄) */
    class TextSel(val page: Int, val chars: String, val boxes: FloatArray, var start: Int, var end: Int)

    companion object {
        const val MIN_ZOOM = 0.25f
        const val MAX_ZOOM = 8f
        private const val TOOL_TYPE_PALM = 5
        private const val FLAG_CANCELED = 0x20
        private val BG = Color.rgb(232, 232, 235)
    }

    private val dp = resources.displayMetrics.density
    private val slop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private val pages: List<PageInfo> get() = session.pages
    private var tops = FloatArray(0)
    private var maxW = 1f
    private var maxH = 1f
    private var docH = 1f
    /** 보기 전용 홀·짝 여백 자르기/확장 설정 (원본 PDF 비파괴) */
    var docCrop: DocCrop = DocCrop()
        private set
    /** 여백 직접 정하기 드래그 오버레이 활성 여부 */
    var cropEditMode: Boolean = false
        private set
    private var cropEditMargins: CropMargins = CropMargins()
    private var cropEditDragEdge = -1   // 0: top, 1: bottom, 2: left, 3: right
    var onCropEditChanged: ((CropMargins) -> Unit)? = null
    private val cropViewR = RectF()
    private val cropClipR = RectF()
    private val cropEdgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = Color.rgb(30, 79, 216); strokeWidth = 2f * resources.displayMetrics.density
        pathEffect = DashPathEffect(floatArrayOf(8f * resources.displayMetrics.density, 5f * resources.displayMetrics.density), 0f)
    }
    private val cropShadePaint = Paint().apply { style = Paint.Style.FILL; color = Color.argb(72, 20, 30, 50) }
    private val cropGuidePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = Color.argb(90, 120, 140, 180); strokeWidth = 1f * resources.displayMetrics.density
        pathEffect = DashPathEffect(floatArrayOf(4f * resources.displayMetrics.density, 4f * resources.displayMetrics.density), 0f)
    }

    /** 쪽 p의 보기 영역(PDF 원본 display pt 기준). 양수=안쪽 자르기, 음수=바깥쪽 빈 여백 확장. */
    fun viewRect(p: Int, out: RectF = cropViewR): RectF {
        val pi = pages[p]
        if (cropEditMode) {
            // 편집 모드에서는 원본 전체 + 음수 여백까지 보이게 열어 둬요
            val m = cropEditMargins
            val vl = min(0f, pi.w * (m.left / 100f))
            val vr = max(pi.w, pi.w * (1f - m.right / 100f))
            val vt = min(0f, pi.h * (m.top / 100f))
            val vb = max(pi.h, pi.h * (1f - m.bottom / 100f))
            out.set(vl, vt, vr, vb)
            return out
        }
        val m = docCrop.marginsForPage(p)
        if (m.isZero()) {
            out.set(0f, 0f, pi.w, pi.h)
            return out
        }
        var vl = pi.w * (m.left / 100f)
        var vr = pi.w * (1f - m.right / 100f)
        var vt = pi.h * (m.top / 100f)
        var vb = pi.h * (1f - m.bottom / 100f)
        val minW = pi.w * 0.25f
        val minH = pi.h * 0.25f
        if (vr - vl < minW) {
            val mid = (vl + vr) * 0.5f
            vl = mid - minW * 0.5f; vr = mid + minW * 0.5f
        }
        if (vb - vt < minH) {
            val mid = (vt + vb) * 0.5f
            vt = mid - minH * 0.5f; vb = mid + minH * 0.5f
        }
        out.set(vl, vt, vr, vb)
        return out
    }

    private fun vl(p: Int): Float = viewRect(p).left
    private fun vt(p: Int): Float = viewRect(p).top
    private fun vw(p: Int): Float = viewRect(p).width()
    private fun vh(p: Int): Float = viewRect(p).height()

    /** 문서 여백 설정 적용(원본 PDF 비파괴, 현재 쪽 유지) */
    fun setDocCrop(crop: DocCrop) {
        docCrop = crop
        if (width > 0 && pages.isNotEmpty()) {
            val pos = if (laidOut) position() else pendingPos
            stopTurn()
            scroller.forceFinished(true)
            relayout()
            if (pos != null) applyPosition(pos) else clamp()
        }
        lastWantKey = ""
        invalidate()
    }

    /** PDF 위 4변 드래그 여백 편집 모드 켜기/끄기 */
    fun setCropEdit(on: Boolean, margins: CropMargins = CropMargins()) {
        val changed = cropEditMode != on
        cropEditMode = on
        cropEditMargins = margins.clamped()
        cropEditDragEdge = -1
        if (changed && width > 0 && pages.isNotEmpty()) {
            val pos = if (laidOut) position() else pendingPos
            relayout()
            if (pos != null) applyPosition(pos) else clamp()
        }
        invalidate()
    }

    fun updateCropEditMargins(margins: CropMargins) {
        cropEditMargins = margins.clamped()
        if (cropEditMode) invalidate()
    }
    /** 옆으로 한 쪽씩(true) / 위아래로 이어서(false) */
    var paged = AppSet.paged
        private set
    /** 옆으로 넘길 때 쪽 전체 보기(true) / 폭에 맞추기(false). 이어 보기는 늘 폭에 맞춰요. */
    var fitPage = AppSet.fitPage
        private set
    /** 지금 쪽 맞춤: 1 폭에 맞추기, 2 쪽 전체 보기 */
    private fun fitCode() = if (paged && fitPage) 2f else 1f
    /** 옆으로 넘기기: 지금 쪽 */
    private var cur = 0
    /** 옆으로 넘기기: 쪽을 끝에서 더 밀어 옆으로 밀린 만큼(화면 px, 왼쪽으로 밀리면 음수) */
    private var shift = 0f
    private var turnAnim: ValueAnimator? = null
    private var flingVX = 0f
    private var flingVY = 0f
    private val pageGapPx get() = 16f * dp
    /** AI 형광펜 숨기기 */
    var hideAi = AppSet.aiHidden
        set(v) { field = v; invalidate() }
    /** 판례 번호 점선 보이기(끄면 누르기도 안 돼요) */
    var showCases = AppSet.caseMarks
        set(v) { field = v; if (!v) cancelPress(); invalidate() }
    private var gapPt = 8f
    private var fitScale = 1f
    var zoom = 1f
        private set
    var offX = 0f
        private set
    var offY = 0f
        private set
    val scale: Float get() = fitScale * zoom
    private var laidOut = false
    private var pendingPos: FloatArray? = null

    // ───── 그리기 도구 ─────
    private val white = Paint().apply { color = Color.WHITE }
    private val bmpPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val numPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(170, 170, 175); textAlign = Paint.Align.CENTER; textSize = 28f * resources.displayMetrics.density
    }
    private val livePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val selPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = Color.rgb(30, 79, 216); strokeWidth = 1.5f * resources.displayMetrics.density
        pathEffect = DashPathEffect(floatArrayOf(6f * resources.displayMetrics.density, 4f * resources.displayMetrics.density), 0f)
    }
    private val rangeFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = Color.argb(26, 30, 79, 216) }
    // 고른 것 둘레: 흰 여백 + 파란 실선. 색은 바꾸지 않고 둘레만 그려요.
    private val ringWhite = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = Color.WHITE; strokeJoin = Paint.Join.ROUND; strokeCap = Paint.Cap.ROUND
    }
    private val ringBlue = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = SelRing.BLUE; strokeJoin = Paint.Join.ROUND; strokeCap = Paint.Cap.ROUND
    }
    /** 획 둘레만 남기려고 획 자리를 도려내요(획 밑에 그린 것처럼 보여요) */
    private val ringCut = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; blendMode = BlendMode.DST_OUT; color = Color.BLACK
        strokeJoin = Paint.Join.ROUND; strokeCap = Paint.Cap.ROUND
    }
    /** 여럿을 고른 때 모두를 감싸는 옅은 회색 점선 */
    private val selOuter = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = Color.argb(150, 150, 150, 158); strokeWidth = 1f * resources.displayMetrics.density
        pathEffect = DashPathEffect(floatArrayOf(5f * resources.displayMetrics.density, 4f * resources.displayMetrics.density), 0f)
    }
    private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(30, 79, 216) }
    private val handleInner = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val cursorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = Color.rgb(90, 90, 90); strokeWidth = 1f * resources.displayMetrics.density
    }
    private val livePath = Path()
    private val oneEuroX = OneEuroFilter(1.5, 0.007, 1.0)
    private val oneEuroY = OneEuroFilter(1.5, 0.007, 1.0)
    private val tmpPath = Path()
    private val dst = RectF()
    private val tmpR = RectF()
    private val tmpR2 = RectF()
    private val visible = ArrayList<Int>()

    private class NodeCache(val node: RenderNode, var version: Int, var editing: Int, var hidden: Boolean, var gen: Int = AppSet.hlGen, var inkGen: Int = CalcCfg.inkGen)
    private val nodes = HashMap<Int, NodeCache>()
    // 방향·속도 적응형 프리페치 추적
    private var navDir = 0
    private var navVel = 0f
    private var navLastPage = -1
    private var navLastMs = 0L

    // ───── 손가락 ─────
    private val scroller = OverScroller(context)
    private var fingerActive = false
    private var fingerBlocked = false
    private var scaling = false
    private var lastMove = 0L
    private val idleRun = Runnable { invalidate() }
    /** 옆으로 넘길 때 손가락 방향 고정: 0 아직, 1 옆, 2 위아래 */
    private var axis = 0
    /** 두 손가락으로 줄이고 키운 뒤 한 손가락이 남았을 때: 다시 방향을 정할 때까지 모은 움직임 */
    private var reAxis = false
    private var accX = 0f
    private var accY = 0f
    private val longPressMs = ViewConfiguration.getLongPressTimeout().toLong()
    /** 길게 누르기를 기다리는 판례 번호·조문, 형광펜·밑줄 띠, 또는 일반 글자 */
    private var pressCase: CaseMark? = null
    private var pressBand: Annot? = null
    private var pressTextPage = -1
    private var pressX = 0f
    private var pressY = 0f
    private var pressDone = false
    var textSel: TextSel? = null
        private set
    private var textDrag = -1
    private val textSelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL; color = Color.argb(145, 170, 212, 255)
    }
    private val textHandleFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL; color = Color.rgb(30, 79, 216)
    }
    private val textHandleRing = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = Color.WHITE; strokeWidth = 2f * resources.displayMetrics.density
    }
    private val pressRun = Runnable {
        val c = pressCase
        val b = pressBand
        val tp = pressTextPage
        if ((c != null || b != null || tp >= 0) && fingerActive && !scaling) {
            pressDone = true
            pressCase = null
            pressBand = null
            pressTextPage = -1
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            if (c != null) host.markMenu(this, c, pressX, pressY)
            else if (b != null) host.bandMenu(this, b, pressX, pressY)
            else if (tp >= 0) host.textLongPress(this, tp, toPageX(tp, pressX), toPageY(tp, pressY), pressX, pressY)
        }
    }
    private val casePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = Color.argb(170, 90, 140, 230); strokeWidth = 1.5f * resources.displayMetrics.density
        pathEffect = DashPathEffect(floatArrayOf(2.5f * resources.displayMetrics.density, 2.5f * resources.displayMetrics.density), 0f)
    }
    /** 조문 아래 점선: 판례 번호와 가리게 초록빛으로 */
    private val artPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = Color.argb(170, 40, 150, 110); strokeWidth = 1.5f * resources.displayMetrics.density
        pathEffect = DashPathEffect(floatArrayOf(2.5f * resources.displayMetrics.density, 2.5f * resources.displayMetrics.density), 0f)
    }

    private val gd = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean {
            scroller.forceFinished(true)
            turnAnim?.end()
            flingVX = 0f; flingVY = 0f
            axis = 0; reAxis = false
            return true
        }

        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
            if (fingerSel) return true   // 손가락으로 범위를 그리는 중에는 쪽을 밀지 않아요
            cancelPress()
            if (paged) { lockedScroll(e1, e2, dx, dy); return true }
            offX += dx / scale
            offY += dy / scale
            clamp(); moved(); invalidate()
            return true
        }

        override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx0: Float, vy0: Float): Boolean {
            var vx = vx0; var vy = vy0
            if (paged) {
                // 방향 고정: 옆으로 시작했으면 위아래로 미끄러지지 않고, 위아래로 시작했으면 쪽이 넘어가지 않아요
                if (axis == 1) vy = 0f
                if (axis == 2) { vx = if (pageWiderThanScreen()) vx else 0f }
                flingVX = if (axis == 2) 0f else vx; flingVY = vy
                if (shift == 0f && pages.isNotEmpty()) {
                    // 쪽 안에서 미끄러지기(쪽 끝을 넘지 않음)
                    val s = scale
                    val pw = vw(cur); val ph = vh(cur)
                    val vwS = width / s; val vhS = height / s
                    val minX: Int; val maxX: Int
                    if (pw <= vwS) { minX = (offX * s).toInt(); maxX = minX } else { minX = 0; maxX = ((pw - vwS) * s).toInt() }
                    val minY: Int; val maxY: Int
                    if (ph <= vhS) { minY = (offY * s).toInt(); maxY = minY } else { minY = 0; maxY = ((ph - vhS) * s).toInt() }
                    scroller.fling((offX * s).toInt(), (offY * s).toInt(), (-vx).toInt(), (-vy).toInt(), minX, maxX, minY, maxY)
                    postInvalidateOnAnimation()
                }
                return true
            }
            val s = scale
            val vwPx = width.toFloat(); val vhPx = height.toFloat()
            val minX: Int; val maxX: Int
            if (maxW * s <= vwPx) { minX = (offX * s).toInt(); maxX = minX } else { minX = 0; maxX = (maxW * s - vwPx).toInt() }
            val minY: Int; val maxY: Int
            if (docH * s <= vhPx) { minY = (offY * s).toInt(); maxY = minY } else { minY = 0; maxY = (docH * s - vhPx).toInt() }
            scroller.fling((offX * s).toInt(), (offY * s).toInt(), (-vx).toInt(), (-vy).toInt(), minX, maxX, minY, maxY)
            postInvalidateOnAnimation()
            return true
        }

        override fun onSingleTapUp(e: MotionEvent): Boolean {
            // 길게 누르기는 따로 봐요(제스처 길게 누르기는 끈 채라 오래 누른 뒤 뗀 것은 누르기로 치지 않아요)
            if (pressDone || e.eventTime - e.downTime >= longPressMs) return true
            fingerTap(e.x, e.y)
            return true
        }
    }).apply { setIsLongpressEnabled(false) }

    private val sd = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScaleBegin(d: ScaleGestureDetector): Boolean { scaling = true; cancelPress(); return true }
        override fun onScale(d: ScaleGestureDetector): Boolean {
            val nz = (zoom * d.scaleFactor).coerceIn(minZoom(), MAX_ZOOM)
            val fx = d.focusX - (if (paged) shift else 0f); val fy = d.focusY
            val dx = offX + fx / scale; val dy = offY + fy / scale
            zoom = nz
            offX = dx - fx / scale; offY = dy - fy / scale
            clamp(); moved(); invalidate()
            return true
        }
        override fun onScaleEnd(d: ScaleGestureDetector) {
            scaling = false; moved()
            // 한 손가락이 남아 계속 밀면 그때 다시 방향을 정해요
            axis = 0; reAxis = true; accX = 0f; accY = 0f
        }
    }).apply { isQuickScaleEnabled = false }

    // ───── 펜 ─────
    private enum class Mode { NONE, DRAW, ERASE, LASSO, MOVE, RESIZE, TAP, BOX, NOTEMOVE }

    /** 글상자 도구로 끌고 있는 네모(쪽 좌표: 처음 누른 자리와 지금 자리) */
    private val boxDrag = RectF()
    /** 메모 도구로 끌고 있는 메모 */
    private var noteDrag: Annot? = null
    /** 글상자 크기를 바꾸기 시작할 때의 모습(되돌리기용) */
    private var resizeBox: Annot? = null
    private var mode = Mode.NONE
    private var penId = -1
    private var penPage = -1
    private var penHover = false
    /** 펜이 떠 있는 동안 옆 버튼을 누르고 있는지(지우개 동그라미를 보여 줘요) */
    private var hoverErase = false
    /** 이번 획은 지우개로(옆 버튼·지우개 끝). 펜이 닿을 때 정하고, 펜을 뗄 때까지 그대로예요. */
    private var penErase = false
    /** 손 모양: 이번에 닿은 S펜을 손가락 하나처럼(넘기기·누르기). 펜이 닿을 때 정해요. */
    private var penFinger = false
    /** 넣은 그림을 골라 둔 채(고르기 아닌 도구) S펜이 그 그림·손잡이에 닿았어요: 이번 획은 옮기기·크기 바꾸기. 펜이 닿을 때 정해요. */
    private var penPlaced = false
    /** 형광펜·밑줄을 고른 채 S펜이 닿은 자리에 있던 기존 띠. 그대로 떼면 그 띠를 잡고, 그으면 새 띠를 덧그어요. */
    private var markBand: Annot? = null
    private var penFingerDown = 0L
    private var lastPenTime = 0L
    private var penSX = 0f
    private var penSY = 0f
    private var downSX = 0f
    private var downSY = 0f
    private var downPX = 0f
    private var downPY = 0f
    private var moved = false
    private var lastPX = 0f
    private var lastPY = 0f
    private val live = FloatList()
    private val lasso = FloatList()
    /*
     * 범위로 고를 때(다른 표준 PDF 앱처럼): 범위에 조금이라도 들어오면 잡아요.
     * 펜 글씨는 점 하나라도 범위 안이거나 선이 범위 테두리를 지나면, 형광펜·밑줄은 띠 하나라도 범위와 겹치면,
     * 네모·그림·글상자 등은 조금이라도 겹치면 잡습니다. 메모 아이콘은 왼쪽 위 기준점으로 판정합니다.
     */
    /** 지금 그리는 범위가 네모인지(고르기 설정에서 바꿔요). 끌기 시작할 때 한 번 읽어 둬요. */
    private var rangeRect = true
    /** 손가락 하나로 범위를 그리는 중(두 손가락이 닿으면 넘겨 읽기로 넘겨 줘요) */
    private var fingerSel = false
    /** 고르기 도구에서 손가락이 닿아 있고, 끌기 시작하면 범위를 그릴 자리 */
    private var fingerSelReady = false
    private var fingerSelSX = 0f
    private var fingerSelSY = 0f
    private var predicted: FloatArray? = null
    private val predictor = Predictor(context)
    private var appliedDX = 0f
    private var appliedDY = 0f
    private var tapHit: Annot? = null
    private var tapWasSelected = false
    private val resizeStart = RectF()
    private val erOrig = HashMap<Int, Array<FloatArray>>()
    private val erTouched = LinkedHashMap<Int, Annot>()
    private val erRemoved = LinkedHashSet<Int>()

    // ───── 손가락으로 누른 띠(형광펜·밑줄) ─────
    var bandSel: Annot? = null
        private set
    private var bandDrag = -1          // 0: 앞 손잡이, 1: 뒤 손잡이
    private var bandStart: Array<FloatArray>? = null
    private val rbuf = RasterBuf()

    // ───── 고르기 ─────
    val selection = ArrayList<Annot>()
    var selPage = -1
        private set
    var editingId = -1
        set(v) { field = v; invalidate() }

    private var lastS = -1f
    private var lastOX = Float.NaN
    private var lastOY = Float.NaN
    private var lastSh = Float.NaN
    private var lastPageShown = -1
    private var lastWantKey = ""

    init {
        isFocusable = false
        setBackgroundColor(BG)
    }

    // ───────────────────────── 배치 ─────────────────────────

    /** 쪽 맞춤에 쓰는 높이: 자판이 올라와 잠깐 낮아진 것은 빼요(쪽이 작아졌다 커졌다 하지 않게). */
    private var fitW = 0
    private var fitH = 0

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w != fitW) { fitW = w; fitH = h } else fitH = max(fitH, h)
        val keep = if (laidOut) position() else pendingPos
        relayout()
        if (keep != null) applyPosition(keep) else clamp()
        pendingPos = null
        invalidate()
    }

    fun onPagesReady() {
        if (width > 0) {
            val keep = pendingPos
            relayout()
            if (keep != null) applyPosition(keep) else clamp()
            pendingPos = null
        }
        invalidate()
    }

    private fun relayout() {
        val list = pages
        if (list.isEmpty() || width == 0) return
        maxW = list.indices.maxOf { vw(it) }.coerceAtLeast(1f)
        maxH = list.indices.maxOf { vh(it) }.coerceAtLeast(1f)
        // 옆으로 넘기기는 설정에 따라 폭에 맞게(처음 값) 또는 한 쪽이 다 보이게, 이어 보기는 늘 폭에 맞게
        fitScale = if (paged && fitPage) wholeScale() else width / maxW
        cur = cur.coerceIn(0, list.size - 1)
        gapPt = 10f * dp / fitScale
        tops = FloatArray(list.size)
        var y = gapPt
        for ((i, p) in list.withIndex()) {
            val pw = vw(i); val ph = vh(i)
            p.left = (maxW - pw) / 2f
            p.top = y
            tops[i] = y
            y += ph + gapPt
        }
        docH = y
        laidOut = true
        session.renderer?.setBaseScale(fitScale)
        nodes.values.forEach { it.node.discardDisplayList() }
        nodes.clear()
    }

    private fun modeF() = if (paged) 1f else 0f

    /** 쪽 전체가 보이는 배율(px/pt) */
    private fun wholeScale(): Float = min(width / maxW, max(1, fitH) / maxH)

    /** 손가락으로 줄일 수 있는 가장 작은 확대: 늘 쪽 전체가 보일 만큼은 줄어요 */
    private fun minZoom(): Float {
        if (!laidOut || fitScale <= 0f || width == 0) return MIN_ZOOM
        return min(MIN_ZOOM, wholeScale() / fitScale * 0.9f)
    }

    /** [쪽, 쪽 안 위치(0~1), 확대, 가로 위치(0~1), 보기 방식(0 이어 보기, 1 옆으로 넘기기), 쪽 맞춤(1 폭, 2 쪽 전체)] */
    fun position(): FloatArray {
        if (!laidOut || pages.isEmpty()) return pendingPos ?: floatArrayOf(0f, 0f, 1f, 0f, modeF(), fitCode())
        if (paged) {
            return floatArrayOf(cur.toFloat(), offY / max(1f, vh(cur)), zoom, offX / max(1f, vw(cur)), 1f, fitCode())
        }
        val p = pageAtDocY(offY + 1f)
        val pi = pages[p]
        val frac = ((offY - pi.top) / max(1f, vh(p))).coerceIn(-0.2f, 1f)
        return floatArrayOf(p.toFloat(), frac, zoom, if (maxW > 0) offX / maxW else 0f, 0f, 1f)
    }

    fun applyPosition(pos: FloatArray) {
        if (!laidOut || pages.isEmpty()) { pendingPos = pos; return }
        stopTurn()
        scroller.forceFinished(true)
        val p = pos[0].toInt().coerceIn(0, pages.size - 1)
        val wasPaged = pos.size >= 5 && pos[4] >= 0.5f
        if (wasPaged != paged) {
            // 보기 방식이 바뀌었으면 같은 쪽의 처음부터, 확대 없이
            zoom = 1f
            if (paged) { cur = p; land(p, true) } else { offY = pages[p].top - gapPt / 2f; offX = 0f }
            clamp(); moved(); invalidate()
            return
        }
        // 쪽 맞춤 미지정 시 기본값(가로 넘기기: 쪽 전체, 세로 연속: 폭 맞춤)
        val savedFit = if (pos.size >= 6 && pos[5] > 0f) pos[5] else if (wasPaged) 2f else 1f
        val pi = pages[p]
        val pw = vw(p); val ph = vh(p)
        if (paged && savedFit != fitCode()) {
            // 쪽 맞춤이 바뀌었으면 같은 쪽, 확대 없이, 보던 높이(쪽 전체를 보던 것이면 맨 위)
            zoom = 1f
            cur = p
            offY = pos[1].coerceAtLeast(0f) * ph
            offX = 0f
            clamp(); moved(); invalidate()
            return
        }
        zoom = pos[2].coerceIn(minZoom(), MAX_ZOOM)
        if (paged) {
            cur = p
            offY = pos[1] * ph
            offX = pos[3] * pw
        } else {
            offY = pi.top + pos[1] * ph
            offX = pos[3] * maxW
        }
        clamp(); moved(); invalidate()
    }

    /** 옆으로 넘기기 ↔ 위아래로 이어 보기. 보던 쪽은 그대로. */
    fun setPaged(v: Boolean) {
        if (v == paged) return
        val p = currentPage()
        stopTurn()
        scroller.forceFinished(true)
        paged = v
        if (width > 0 && pages.isNotEmpty()) {
            relayout()
            zoom = 1f
            if (paged) { cur = p.coerceIn(0, pages.size - 1); land(cur, true) }
            else { offY = pages[p.coerceIn(0, pages.size - 1)].top - gapPt / 2f; offX = 0f }
            clamp(); moved()
        } else {
            pendingPos = floatArrayOf(p.toFloat(), 0f, 1f, 0f, modeF(), fitCode())
        }
        lastWantKey = ""
        invalidate()
    }

    /** 쪽 맞춤 바꾸기(⋮). 같은 쪽을 확대 없이 보여 줘요. */
    fun setFitPage(v: Boolean) {
        if (v == fitPage) return
        val pos = if (laidOut) position() else pendingPos
        fitPage = v
        if (width > 0 && pages.isNotEmpty()) {
            stopTurn()
            scroller.forceFinished(true)
            relayout()
            if (pos != null) applyPosition(pos) else clamp()
        } else if (pos != null) {
            pendingPos = pos
        }
        lastWantKey = ""
        invalidate()
    }

    private fun clamp() {
        val s = scale
        if (s <= 0f || width == 0) return
        val vwS = width / s; val vhS = height / s
        if (paged) {
            if (pages.isEmpty()) return
            val cIdx = cur.coerceIn(0, pages.size - 1)
            val pw = vw(cIdx); val ph = vh(cIdx)
            offX = if (pw <= vwS) -(vwS - pw) / 2f else offX.coerceIn(0f, pw - vwS)
            offY = if (ph <= vhS) -(vhS - ph) / 2f else offY.coerceIn(0f, ph - vhS)
            return
        }
        offX = if (maxW <= vwS) -(vwS - maxW) / 2f else offX.coerceIn(0f, maxW - vwS)
        offY = if (docH <= vhS) -(vhS - docH) / 2f else offY.coerceIn(0f, docH - vhS)
    }

    private fun moved() {
        lastMove = SystemClock.uptimeMillis()
        session.userActive()
        removeCallbacks(idleRun)
        postDelayed(idleRun, 140)
    }

    private fun isIdle(): Boolean =
        !fingerActive && !scaling && scroller.isFinished && SystemClock.uptimeMillis() - lastMove >= 120

    fun goToPage(p: Int) {
        if (!laidOut || pages.isEmpty()) { pendingPos = floatArrayOf(p.toFloat(), 0f, zoom, 0f, modeF(), fitCode()); return }
        val i = p.coerceIn(0, pages.size - 1)
        scroller.forceFinished(true)
        if (paged) {
            stopTurn()
            cur = i
            land(i, true)
        } else offY = pages[i].top - gapPt / 2f
        clamp(); moved(); invalidate()
    }

    // ───────────────────────── 찾은 곳 보이기 ─────────────────────────

    private var flashPage = -1
    private val flashRect = RectF()
    private var flashStart = 0L
    private val flashPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val flashLine = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }

    /**
     * 찾은 곳으로 가요: 그 쪽을 열고 r(쪽 좌표)이 화면 위쪽 1/3쯤 오게 옮긴 뒤 잠깐 깜빡여요.
     * r이 null이면 쪽만 열어요.
     */
    fun showSpot(p: Int, r: RectF?, note: Boolean = false) {
        if (p !in pages.indices) return
        goToPage(p)
        if (r == null || !laidOut) return
        val sy = screenY(p, r.centerY())
        val sx = screenX(p, r.centerX())
        offY += (sy - height / 3f) / scale
        if (sx < 0f || sx > width) offX += (sx - width / 2f) / scale
        clamp(); moved()
        flashPage = p
        flashRect.set(r)
        // 메모는 화면에 같은 크기로 그리는 아이콘 자리를 깜빡여요
        if (note) flashRect.set(r.left, r.top, r.left + noteSize() / scale, r.top + noteSize() / scale)
        flashRect.inset(-3f, -2f)
        flashStart = SystemClock.uptimeMillis()
        invalidate()
    }

    private fun drawFlash(c: Canvas) {
        if (flashPage < 0) return
        val t = SystemClock.uptimeMillis() - flashStart
        if (t > 1600L || flashPage !in visible) { flashPage = -1; return }
        // 세 번 밝아졌다 흐려져요
        val k = (0.5f - 0.5f * kotlin.math.cos(t / 1600.0 * 6.0 * Math.PI).toFloat()) * (1f - t / 1600f * 0.4f)
        val p = flashPage
        dst.set(screenX(p, flashRect.left), screenY(p, flashRect.top), screenX(p, flashRect.right), screenY(p, flashRect.bottom))
        flashPaint.color = Color.argb((120 * k).toInt(), 255, 200, 0)
        c.drawRoundRect(dst, 4f * dp, 4f * dp, flashPaint)
        flashLine.color = Color.argb((255 * k).toInt(), 30, 79, 216)
        flashLine.strokeWidth = 2f * dp
        c.drawRoundRect(dst, 4f * dp, 4f * dp, flashLine)
        postInvalidateOnAnimation()
    }

    // ───────────────────────── 옆으로 넘기기 ─────────────────────────

    /** 옆 쪽으로 넘어갔을 때 처음 보일 자리(앞으로: 왼쪽 위, 뒤로: 오른쪽 아래). 확대는 그대로. */
    private fun landingX(p: Int, forward: Boolean): Float {
        val vwS = width / scale; val w = vw(p)
        return if (w <= vwS) -(vwS - w) / 2f else if (forward) 0f else w - vwS
    }

    private fun landingY(p: Int, forward: Boolean): Float {
        val vhS = height / scale; val h = vh(p)
        return if (h <= vhS) -(vhS - h) / 2f else if (forward) 0f else h - vhS
    }

    private fun land(p: Int, forward: Boolean) {
        offX = landingX(p, forward); offY = landingY(p, forward)
    }

    /** 쪽 p를 그릴 때의 왼쪽 위(쪽 pt)와 옆으로 밀린 만큼(화면 px) */
    private fun ox(p: Int): Float = if (p == cur) offX else landingX(p, p > cur)
    private fun oy(p: Int): Float = if (p == cur) offY else landingY(p, p > cur)
    private fun sh(p: Int): Float = shift + (p - cur) * (width + pageGapPx)

    private fun pageWiderThanScreen(): Boolean {
        if (pages.isEmpty() || width == 0) return false
        return vw(cur.coerceIn(0, pages.size - 1)) * scale > width + 0.5f
    }

    /**
     * 옆으로 넘길 때 손가락 방향 고정. 두 손가락으로 줄이고 키우는 동안은 고정하지 않아요.
     * - 옆으로 시작: 위아래로는 움직이지 않고, 쪽이 화면보다 넓으면 쪽 안에서 먼저 움직인 뒤 끝에서 옆 쪽으로 넘어가요.
     * - 위아래로 시작: 손을 뗄 때까지 쪽이 옆으로 밀리거나 넘어가지 않아요(쪽이 화면보다 넓으면 쪽 안에서 옆으로는 움직여요).
     */
    private fun lockedScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float) {
        if (scaling || e2.pointerCount > 1) { pagedScroll(dx, dy); return }
        if (reAxis) {
            accX -= dx; accY -= dy
            if (hypot(accX, accY) < slop) return
            axis = if (abs(accX) > abs(accY)) 1 else 2
            reAxis = false
            return
        }
        if (axis == 0) {
            val tx = if (e1 != null) e2.x - e1.x else -dx
            val ty = if (e1 != null) e2.y - e1.y else -dy
            axis = if (abs(tx) > abs(ty)) 1 else 2
        }
        if (axis == 1) pagedScroll(dx, 0f)
        else pagedScroll(if (pageWiderThanScreen()) dx else 0f, dy, inPageOnly = true)
    }

    private fun pagedScroll(dx: Float, dy: Float, inPageOnly: Boolean = false) {
        val s = scale
        if (s <= 0f || pages.isEmpty()) return
        if (scaling) {
            offX += dx / s; offY += dy / s
            clamp(); moved(); invalidate()
            return
        }
        val pw = vw(cur)
        val vwS = width / s
        offY += dy / s
        val minX: Float; val maxX: Float
        if (pw <= vwS) { minX = -(vwS - pw) / 2f; maxX = minX } else { minX = 0f; maxX = pw - vwS }
        // 쪽 안에서 먼저 움직이고, 쪽 끝을 넘는 만큼은 옆 쪽이 따라 들어와요
        val pos = offX * s - shift + dx
        val nx = pos.coerceIn(minX * s, maxX * s)
        var sh = if (inPageOnly) shift else nx - pos
        if (sh < 0f && cur + 1 >= pages.size) sh = 0f
        if (sh > 0f && cur <= 0) sh = 0f
        val lim = width + pageGapPx
        shift = sh.coerceIn(-lim, lim)
        offX = nx / s
        clamp(); moved(); invalidate()
    }

    /** 투영 정지 거리 기반 쪽 넘김 스냅 물리식 */
    private fun settle() {
        if (!paged || shift == 0f) return
        val w = width + pageGapPx
        val cfg = CalcCfg.current
        val fastLimit = 500f * dp
        val aFricPx = max(1f, cfg.snapFric * dp)
        val xEnd = shift + (flingVX * abs(flingVX)) / (2f * aFricPx)
        val threshold = width * cfg.snapRatio
        val goNext = shift < 0f && flingVX <= fastLimit && xEnd <= -threshold
        val goPrev = shift > 0f && flingVX >= -fastLimit && xEnd >= threshold
        val target = when { goNext -> -w; goPrev -> w; else -> 0f }
        val from = cur
        animateShift(target) {
            if (goNext) turned(from + 1, true) else if (goPrev) turned(from - 1, false)
        }
    }

    private fun animateShift(target: Float, end: () -> Unit) {
        turnAnim?.let { turnAnim = null; it.cancel() }
        val from = shift
        val dur = (90f + 170f * abs(target - from) / max(1f, width.toFloat())).toLong().coerceIn(60L, 260L)
        val an = ValueAnimator.ofFloat(from, target)
        an.duration = dur
        an.interpolator = DecelerateInterpolator(1.5f)
        an.addUpdateListener { if (turnAnim === it) { shift = it.animatedValue as Float; moved(); invalidate() } }
        an.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                if (turnAnim !== an) return
                turnAnim = null
                shift = target
                end()
                invalidate()
            }
        })
        turnAnim = an
        an.start()
    }

    /** 넘기던 것을 멈추고 지금 쪽에 바로 둬요(쪽 이동·보기 방식 바꿀 때) */
    private fun stopTurn() {
        val a = turnAnim
        turnAnim = null
        a?.cancel()
        shift = 0f
    }

    private fun turned(p: Int, forward: Boolean) {
        cur = p.coerceIn(0, pages.size - 1)
        shift = 0f
        land(cur, forward)
        clamp(); moved()
    }

    /** 문서 y가 들어 있는 쪽(쪽 사이 틈이면 위쪽 쪽) */
    private fun pageAtDocY(y: Float): Int {
        val n = tops.size
        if (n == 0) return 0
        var lo = 0; var hi = n - 1; var ans = 0
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (tops[mid] <= y) { ans = mid; lo = mid + 1 } else hi = mid - 1
        }
        return ans
    }

    fun currentPage(): Int {
        if (!laidOut || pages.isEmpty()) return pendingPos?.get(0)?.toInt() ?: 0
        if (paged) return cur
        return pageAtDocY(offY + height / scale / 2f)
    }

    /** 화면 점이 가리키는 쪽(틈이면 가까운 쪽) */
    private fun pageAtScreen(sx: Float, sy: Float): Int {
        if (pages.isEmpty() || !laidOut) return -1
        if (paged) {
            if (shift < 0f && cur + 1 < pages.size && sx > screenX(cur + 1, vl(cur + 1)) - pageGapPx / 2f) return cur + 1
            if (shift > 0f && cur > 0 && sx < screenX(cur - 1, viewRect(cur - 1).right) + pageGapPx / 2f) return cur - 1
            return cur
        }
        val y = offY + sy / scale
        val p = pageAtDocY(y)
        val pi = pages[p]
        val ph = vh(p)
        if (y > pi.top + ph && p + 1 < pages.size) {
            val next = pages[p + 1]
            if (next.top - y < y - (pi.top + ph)) return p + 1
        }
        return p
    }

    fun toPageX(p: Int, sx: Float) = if (paged) vl(p) + ox(p) + (sx - sh(p)) / scale else vl(p) + offX + sx / scale - pages[p].left
    fun toPageY(p: Int, sy: Float) = if (paged) vt(p) + oy(p) + sy / scale else vt(p) + offY + sy / scale - pages[p].top
    fun screenX(p: Int, x: Float) = if (paged) ((x - vl(p)) - ox(p)) * scale + sh(p) else (pages[p].left + (x - vl(p)) - offX) * scale
    fun screenY(p: Int, y: Float) = if (paged) ((y - vt(p)) - oy(p)) * scale else (pages[p].top + (y - vt(p)) - offY) * scale

    /** 글자를 쓰는 곳이 자판에 가리면 문서를 올려요. */
    fun reveal(p: Int, y: Float, bottomPx: Float) {
        if (!laidOut || p !in pages.indices) return
        val sy = screenY(p, y)
        if (sy > bottomPx) {
            offY += (sy - bottomPx) / scale
            clamp(); moved(); invalidate()
        }
    }

    // ───────────────────────── 그리기 ─────────────────────────

    override fun computeScroll() {
        if (scroller.computeScrollOffset()) {
            val s = scale
            offX = scroller.currX / s
            offY = scroller.currY / s
            clamp(); moved()
            postInvalidateOnAnimation()
        }
    }

    override fun onDraw(c: Canvas) {
        if (!laidOut || pages.isEmpty()) return
        val s = scale
        val r = session.renderer
        val n = pages.size
        visible.clear()
        if (paged) {
            cur = cur.coerceIn(0, n - 1)
            if (shift > 0f && cur > 0) visible.add(cur - 1)
            visible.add(cur)
            if (shift < 0f && cur + 1 < n) visible.add(cur + 1)
        } else {
            var i = pageAtDocY(offY)
            if (i < n && tops[i] + vh(i) < offY) i++
            val bottom = offY + height / s
            while (i < n && tops[i] <= bottom) { visible.add(i); i++ }
        }

        val bs = r?.baseScale() ?: 0f
        val useThumbFirst = bs > 0f && s < bs * 0.45f
        for (p in visible) {
            session.requestPage(p)
            val pi = pages[p]
            val vr = viewRect(p, cropViewR)
            cropClipR.set(screenX(p, vr.left), screenY(p, vr.top), screenX(p, vr.right), screenY(p, vr.bottom))
            c.drawRect(cropClipR, white)
            c.save()
            c.clipRect(cropClipR)
            dst.set(screenX(p, 0f), screenY(p, 0f), screenX(p, pi.w), screenY(p, pi.h))
            val b: Bitmap? = if (r == null) null else if (useThumbFirst) (r.getThumb(p) ?: r.getBase(p)) else (r.getBase(p) ?: r.getThumb(p))
            if (b != null) c.drawBitmap(b, null, dst, bmpPaint)
            else c.drawText((p + 1).toString(), cropClipR.centerX(), cropClipR.centerY(), numPaint)
            if (r != null) {
                for (d in r.getDetails()) {
                    if (d.page != p) continue
                    val sharper = (!useThumbFirst && d.scale >= bs * 0.99f) || (s < bs * 0.95f && abs(d.scale - s) <= s * 0.1f)
                    if (!sharper) continue
                    dst.set(screenX(d.page, d.rect.left), screenY(d.page, d.rect.top), screenX(d.page, d.rect.right), screenY(d.page, d.rect.bottom))
                    c.drawBitmap(d.bitmap, null, dst, bmpPaint)
                }
            }
            if (vr.left < -1f && !cropEditMode) {
                val gx = screenX(p, 0f)
                c.drawLine(gx, cropClipR.top, gx, cropClipR.bottom, cropGuidePaint)
            }
            c.restore()
        }
        // 가까운 쪽 주석도 미리 읽어 둬요
        if (visible.isNotEmpty()) {
            session.requestPage(visible.first() - 1)
            session.requestPage(visible.last() + 1)
        }
        for (p in visible) drawAnnots(c, p)
        drawCases(c)
        drawNotes(c)
        drawSelection(c)
        drawBandSel(c)
        drawTextSel(c)
        drawLasso(c)
        drawBoxDrag(c)
        drawFlash(c)
        drawCropOverlay(c)
        drawEraserCursor(c)
        afterDraw()
    }

    /** 직접 여백 정하기 4변 드래그 파란 점선 테두리 오버레이 */
    private fun drawCropOverlay(c: Canvas) {
        if (!cropEditMode || pages.isEmpty()) return
        val p = currentPage().coerceIn(0, pages.size - 1)
        if (!visible.contains(p)) return
        val pi = pages[p]
        val m = cropEditMargins
        val fl = screenX(p, pi.w * (m.left / 100f))
        val fr = screenX(p, pi.w * (1f - m.right / 100f))
        val ft = screenY(p, pi.h * (m.top / 100f))
        val fb = screenY(p, pi.h * (1f - m.bottom / 100f))
        val vr = viewRect(p, cropViewR)
        val pl = screenX(p, vr.left); val pr = screenX(p, vr.right)
        val pt = screenY(p, vr.top); val pb = screenY(p, vr.bottom)
        // 잘려 나갈 바깥 영역을 연하게 가려 줘요
        if (ft > pt) c.drawRect(pl, pt, pr, ft, cropShadePaint)
        if (fb < pb) c.drawRect(pl, fb, pr, pb, cropShadePaint)
        val midT = max(pt, ft); val midB = min(pb, fb)
        if (midB > midT) {
            if (fl > pl) c.drawRect(pl, midT, fl, midB, cropShadePaint)
            if (fr < pr) c.drawRect(fr, midT, pr, midB, cropShadePaint)
        }
        c.drawRect(fl, ft, fr, fb, cropEdgePaint)
        val hr = 8f * dp
        val cx = (fl + fr) * 0.5f
        val cy = (ft + fb) * 0.5f
        for ((hx, hy) in arrayOf(cx to ft, cx to fb, fl to cy, fr to cy)) {
            c.drawCircle(hx, hy, hr, handlePaint)
            c.drawCircle(hx, hy, hr * 0.52f, handleInner)
        }
    }

    private fun hitCropEdge(sx: Float, sy: Float): Int {
        if (!cropEditMode || pages.isEmpty()) return -1
        val p = currentPage().coerceIn(0, pages.size - 1)
        val pi = pages[p]
        val m = cropEditMargins
        val fl = screenX(p, pi.w * (m.left / 100f))
        val fr = screenX(p, pi.w * (1f - m.right / 100f))
        val ft = screenY(p, pi.h * (m.top / 100f))
        val fb = screenY(p, pi.h * (1f - m.bottom / 100f))
        val tol = 24f * dp
        val dT = if (sx in (fl - tol)..(fr + tol)) abs(sy - ft) else Float.MAX_VALUE
        val dB = if (sx in (fl - tol)..(fr + tol)) abs(sy - fb) else Float.MAX_VALUE
        val dL = if (sy in (ft - tol)..(fb + tol)) abs(sx - fl) else Float.MAX_VALUE
        val dR = if (sy in (ft - tol)..(fb + tol)) abs(sx - fr) else Float.MAX_VALUE
        var best = -1; var bd = tol
        if (dT < bd) { bd = dT; best = 0 }
        if (dB < bd) { bd = dB; best = 1 }
        if (dL < bd) { bd = dL; best = 2 }
        if (dR < bd) { bd = dR; best = 3 }
        return best
    }

    private fun dragCropEdge(edge: Int, sx: Float, sy: Float) {
        if (pages.isEmpty()) return
        val p = currentPage().coerceIn(0, pages.size - 1)
        val pi = pages[p]
        val px = toPageX(p, sx)
        val py = toPageY(p, sy)
        val curM = cropEditMargins
        fun r1(v: Float) = kotlin.math.round(v * 2f) / 2f
        val next = when (edge) {
            0 -> curM.copy(top = r1((py / pi.h * 100f).coerceIn(-40f, min(45f, 75f - curM.bottom))))
            1 -> curM.copy(bottom = r1(((1f - py / pi.h) * 100f).coerceIn(-40f, min(45f, 75f - curM.top))))
            2 -> curM.copy(left = r1((px / pi.w * 100f).coerceIn(-40f, min(45f, 75f - curM.right))))
            3 -> curM.copy(right = r1(((1f - px / pi.w) * 100f).coerceIn(-40f, min(45f, 75f - curM.left))))
            else -> curM
        }.clamped()
        if (next != cropEditMargins) {
            cropEditMargins = next
            onCropEditChanged?.invoke(next)
            invalidate()
        }
    }

    private val needBmp: (Annot) -> Unit = { a -> session.requestStampBitmap(a, 1024) }

    private fun drawAnnots(c: Canvas, p: Int) {
        val list = session.annots(p)
        val drawLive = mode == Mode.DRAW && penPage == p && live.count > 0
        if (list == null && !drawLive) return
        val pi = pages[p]
        val s = scale
        val vr = viewRect(p, cropViewR)
        c.save()
        c.clipRect(screenX(p, vr.left), screenY(p, vr.top), screenX(p, vr.right), screenY(p, vr.bottom))
        c.translate(screenX(p, 0f), screenY(p, 0f))
        c.scale(s, s)
        val hide = hideAi
        if (list != null && list.isNotEmpty()) {
            if (c.isHardwareAccelerated) {
                val ver = session.version(p)
                val old = nodes[p]
                val nc: NodeCache
                // 한동안 안 그린 쪽은 시스템이 그림 기록을 버릴 수 있어요(넘겼다 돌아오면 빈 채로 보이던 까닭). 그때는 다시 기록해요.
                val gen = AppSet.hlGen   // 형광펜 모서리 설정을 바꾸면 다시 기록해요
                val inkGen = CalcCfg.inkGen   // S펜 Catmull-Rom 설정을 바꾸면 다시 기록해요
                if (old == null || old.version != ver || old.editing != editingId || old.hidden != hide || old.gen != gen || old.inkGen != inkGen || !old.node.hasDisplayList()) {
                    val node = old?.node ?: RenderNode("page$p")
                    node.setPosition(0, 0, ceil(pi.w).toInt() + 1, ceil(pi.h).toInt() + 1)
                    node.setClipToBounds(false)
                    val rc = node.beginRecording()
                    try {
                        for (a in list) if (a.id != editingId && !(hide && a.isAi)) AnnotPainter.draw(rc, a, needBmp)
                    } finally {
                        node.endRecording()
                    }
                    if (old == null) {
                        nc = NodeCache(node, ver, editingId, hide, gen, inkGen)
                        nodes[p] = nc
                    } else {
                        old.version = ver; old.editing = editingId; old.hidden = hide; old.gen = gen; old.inkGen = inkGen
                        nc = old
                    }
                } else {
                    nc = old
                }
                c.drawRenderNode(nc.node)
            } else {
                for (a in list) if (a.id != editingId && !(hide && a.isAi)) AnnotPainter.draw(c, a, needBmp)
            }
        }
        if (drawLive) drawLiveStroke(c, p)
        c.restore()
    }

    private fun drawLiveStroke(c: Canvas, p: Int) {
        val t = host.tool
        val m = if (t == ToolType.MARK) host.mark() else null
        val color: Int; val opacity: Float; val w: Float; val mul: Boolean
        if (m != null) {
            color = m.color; opacity = m.opacity; w = m.width; mul = !m.underline
        } else {
            val st = host.style(t)
            color = st.color; opacity = st.opacity; w = st.width; mul = false
        }
        livePath.reset()
        val pts = live.toArray()
        Annot.buildSmoothPath(pts, livePath, true)
        val pr = predicted
        if (pr != null && pr.size >= 2) {
            var k = 0
            while (k + 1 < pr.size) { livePath.lineTo(toPageX(p, pr[k]), toPageY(p, pr[k + 1])); k += 2 }
        }
        val a = (255 * opacity.coerceIn(0f, 1f)).toInt()
        livePaint.color = Color.argb(a, Color.red(color), Color.green(color), Color.blue(color))
        livePaint.strokeWidth = max(0.05f, w * pages[p].widthUnit)
        livePaint.blendMode = if (mul) BlendMode.MULTIPLY else null
        c.drawPath(livePath, livePaint)
        livePaint.blendMode = null
    }

    /** 새 메모 모양. 메모 설정에서 바꿔요 */
    var noteShape = NoteShape.COMMENT

    /** 메모 아이콘 크기(dp). 메모 설정에서 바꿔요 */
    var noteIconDp = 26f
        set(v) { field = v; invalidate() }

    private fun noteSize() = noteIconDp * dp

    /** 판례 번호·조문 아래 연한 점선(화면에만, PDF에는 넣지 않아요) */
    private fun drawCases(c: Canvas) {
        if (!showCases) return
        val cf = session.cases ?: return
        val off = 1.5f * dp
        for (p in visible) {
            val list = cf.marks(p) ?: continue
            for (m in list) {
                val y = screenY(p, m.rect.bottom) + off
                c.drawLine(screenX(p, m.rect.left), y, screenX(p, m.rect.right), y, if (m.art) artPaint else casePaint)
            }
        }
    }

    /** 손가락 자리의 판례 번호(점선을 그린 것만) */
    private fun caseAt(sx: Float, sy: Float): CaseMark? {
        if (!showCases || !laidOut) return null
        val cf = session.cases ?: return null
        val p = pageAtScreen(sx, sy)
        if (p < 0) return null
        val list = cf.marks(p) ?: return null
        val tx = 4f * dp; val ty = 8f * dp
        var best: CaseMark? = null; var bd = Float.MAX_VALUE
        for (m in list) {
            val l = screenX(p, m.rect.left) - tx; val r = screenX(p, m.rect.right) + tx
            val t = screenY(p, m.rect.top) - ty; val b = screenY(p, m.rect.bottom) + ty
            if (sx < l || sx > r || sy < t || sy > b) continue
            val d = abs(sy - (t + b) / 2f)
            if (d < bd) { bd = d; best = m }
        }
        return best
    }

    private fun cancelPress() {
        if (pressCase != null || pressBand != null || pressTextPage >= 0) {
            pressCase = null; pressBand = null; pressTextPage = -1; removeCallbacks(pressRun)
        }
    }

    private fun drawNotes(c: Canvas) {
        val sz = noteSize()
        for (p in visible) {
            val list = session.annots(p) ?: continue
            for (a in list) {
                if (a.kind != Kind.NOTE) continue
                AnnotPainter.drawNoteIcon(c, screenX(p, a.rect.left), screenY(p, a.rect.top), sz, a)
            }
        }
    }

    private fun selectionBounds(out: RectF): Boolean {
        if (selection.isEmpty() || selPage !in pages.indices) return false
        out.setEmpty()
        var first = true
        for (a in selection) {
            val r = if (a.kind == Kind.NOTE) noteRectPage(a) else a.rect
            if (first) { out.set(r); first = false } else out.union(r)
        }
        return !first
    }

    private fun noteRectPage(a: Annot): RectF {
        val sz = noteSize() / scale
        return RectF(a.rect.left, a.rect.top, a.rect.left + sz, a.rect.top + sz)
    }

    private fun drawSelection(c: Canvas) {
        if (!selectionBounds(tmpR)) return
        val p = selPage
        if (p !in visible) return
        for (a in selection) drawRing(c, a, p)
        if (selection.size > 1) {
            val pad = 9f * dp
            dst.set(screenX(p, tmpR.left) - pad, screenY(p, tmpR.top) - pad, screenX(p, tmpR.right) + pad, screenY(p, tmpR.bottom) + pad)
            c.drawRect(dst, selOuter)
        }
        if (selection.size == 1 && (selection[0].kind == Kind.STAMP || selection[0].kind == Kind.FREETEXT)) {
            val a = selection[0]
            val hx = screenX(p, a.rect.right); val hy = screenY(p, a.rect.bottom)
            c.drawCircle(hx, hy, 9f * dp, handlePaint)
            c.drawCircle(hx, hy, 5f * dp, handleInner)
        }
    }

    /** 화면 좌표 네모 바깥에 흰 여백과 파란 실선 */
    private fun ringRect(c: Canvas, l: Float, t: Float, r: Float, b: Float) = SelRing.rect(c, l, t, r, b, dp)

    /** 고른 것 하나의 둘레. 형광펜류는 띠마다, 획은 획을 따라, 나머지는 네모로 */
    private fun drawRing(c: Canvas, a: Annot, p: Int) {
        when (a.kind) {
            Kind.HIGHLIGHT, Kind.UNDERLINE, Kind.STRIKEOUT, Kind.SQUIGGLY -> for (q in a.quads) {
                // 밑줄·취소선도 띠(글줄) 높이로 잡아서 얇아도 보여요
                Annot.quadRect(q, tmpR2)
                ringRect(c, screenX(p, tmpR2.left), screenY(p, tmpR2.top), screenX(p, tmpR2.right), screenY(p, tmpR2.bottom))
            }
            Kind.INK, Kind.LINE, Kind.POLYLINE, Kind.POLYGON -> {
                if (a.kind == Kind.INK && a.inkGenBuilt != CalcCfg.inkGen) a.rebuild()
                val path = a.path ?: return
                val s = scale
                val sw = max(0.05f, a.width)
                val g = SelRing.GAP * dp / s; val w = SelRing.LINE * dp / s
                path.computeBounds(tmpR2, false)
                val m = sw / 2f + g + w + 1f / s
                c.save()
                c.translate(screenX(p, 0f), screenY(p, 0f))
                c.scale(s, s)
                val layer = c.saveLayer(tmpR2.left - m, tmpR2.top - m, tmpR2.right + m, tmpR2.bottom + m, null)
                ringBlue.strokeWidth = sw + 2f * (g + w)
                c.drawPath(path, ringBlue)
                ringWhite.strokeWidth = sw + 2f * g
                c.drawPath(path, ringWhite)
                ringCut.strokeWidth = sw
                ringCut.style = if (a.kind == Kind.POLYGON && a.hasFill) Paint.Style.FILL_AND_STROKE else Paint.Style.STROKE
                c.drawPath(path, ringCut)
                c.restoreToCount(layer)
                c.restore()
            }
            Kind.NOTE -> {
                val r = noteRectPage(a)
                ringRect(c, screenX(p, r.left), screenY(p, r.top), screenX(p, r.right), screenY(p, r.bottom))
            }
            else -> ringRect(c, screenX(p, a.rect.left), screenY(p, a.rect.top), screenX(p, a.rect.right), screenY(p, a.rect.bottom))
        }
    }

    /** 손가락으로 누른 띠: 줄마다 흰 여백+파란 실선, 앞뒤에 손잡이 */
    private fun drawBandSel(c: Canvas) {
        val a = bandSel ?: return
        val p = a.page
        if (p !in visible || a.quads.isEmpty()) return
        for (q in a.quads) {
            Annot.quadRect(q, tmpR)
            ringRect(c, screenX(p, tmpR.left), screenY(p, tmpR.top), screenX(p, tmpR.right), screenY(p, tmpR.bottom))
        }
        val e = bandEnds(a)
        for (k in 0..1) {
            val hx = screenX(p, e[k * 2]); val hy = screenY(p, e[k * 2 + 1])
            c.drawCircle(hx, hy, 9f * dp, handlePaint)
            c.drawCircle(hx, hy, 5f * dp, handleInner)
        }
    }

    /** 고른 띠가 화면에서 차지하는 곳(고치기 줄을 띠 바로 위에 띄우려고). 안 보이면 false */
    fun bandScreenBounds(out: RectF): Boolean {
        val a = bandSel ?: return false
        return annotScreenBounds(a, out)
    }

    /** 특정 주석이 화면에서 차지하는 영역(왼쪽 끝 세로 6색 바 배치용). 안 보이면 false */
    fun annotScreenBounds(a: Annot, out: RectF): Boolean {
        if (a.page !in pages.indices || !laidOut) return false
        out.setEmpty()
        if (a.quads.isNotEmpty()) {
            for (q in a.quads) {
                Annot.quadRect(q, tmpR)
                val r = RectF(screenX(a.page, tmpR.left), screenY(a.page, tmpR.top), screenX(a.page, tmpR.right), screenY(a.page, tmpR.bottom))
                if (out.isEmpty) out.set(r) else out.union(r)
            }
        } else {
            val pr = if (a.kind == Kind.NOTE) noteRectPage(a) else a.rect
            if (pr.isEmpty) return false
            out.set(screenX(a.page, pr.left), screenY(a.page, pr.top), screenX(a.page, pr.right), screenY(a.page, pr.bottom))
        }
        return !out.isEmpty && out.right > 0f && out.left < width && out.bottom > 0f && out.top < height
    }

    /** 범위 선택(네모·올가미)이 화면에서 차지하는 영역(왼쪽 끝 세로 6색+지우기 바 배치용) */
    fun selectionScreenBounds(out: RectF): Boolean {
        if (!selectionBounds(tmpR) || !laidOut) return false
        val p = selPage
        out.set(screenX(p, tmpR.left), screenY(p, tmpR.top), screenX(p, tmpR.right), screenY(p, tmpR.bottom))
        return out.right > 0f && out.left < width && out.bottom > 0f && out.top < height
    }

    /** 일반 글자 선택 범위의 쪽 좌표 바운딩 박스 */
    fun textSelPageBounds(): RectF? {
        val sel = textSel ?: return null
        val rs = textSelRects(sel)
        if (rs.isEmpty()) return null
        val out = RectF(rs[0])
        for (i in 1 until rs.size) out.union(rs[i])
        return out
    }

    /** 선택한 쪽 영역(쪽 pt)을 적당한 여백과 함께 JPEG data URL로 잘라내요. */
    fun cropSelectionImage(page: Int, rectPage: RectF): String? {
        val r = session.renderer ?: return null
        val pi = pages.getOrNull(page) ?: return null
        if (rectPage.isEmpty || pi.w <= 0f || pi.h <= 0f) return null
        val padX = max(24f, rectPage.height() * 0.8f)
        val padY = max(18f, rectPage.height() * 0.6f)
        val crop = RectF(
            max(0f, rectPage.left - padX),
            max(0f, rectPage.top - padY),
            min(pi.w, rectPage.right + padX),
            min(pi.h, rectPage.bottom + padY)
        )
        if (crop.width() < 2f || crop.height() < 2f) return null
        var srcBmp: Bitmap? = null
        var bx = 0f; var by = 0f; var sx = 0f; var sy = 0f
        for (d in r.getDetails()) {
            if (d.page == page && !d.bitmap.isRecycled &&
                d.rect.left <= crop.left + 0.5f && d.rect.top <= crop.top + 0.5f &&
                d.rect.right >= crop.right - 0.5f && d.rect.bottom >= crop.bottom - 0.5f) {
                srcBmp = d.bitmap; bx = d.rect.left; by = d.rect.top; sx = d.scale; sy = d.scale
                break
            }
        }
        if (srcBmp == null) {
            val base = r.getBase(page)?.takeIf { !it.isRecycled } ?: return null
            srcBmp = base; bx = 0f; by = 0f; sx = base.width / pi.w; sy = base.height / pi.h
        }
        val x0 = ((crop.left - bx) * sx).toInt().coerceIn(0, srcBmp.width - 1)
        val y0 = ((crop.top - by) * sy).toInt().coerceIn(0, srcBmp.height - 1)
        val x1 = ((crop.right - bx) * sx).toInt().coerceIn(x0 + 1, srcBmp.width)
        val y1 = ((crop.bottom - by) * sy).toInt().coerceIn(y0 + 1, srcBmp.height)
        val cw = x1 - x0; val ch = y1 - y0
        if (cw < 4 || ch < 4) return null
        return try {
            var sub = Bitmap.createBitmap(srcBmp, x0, y0, cw, ch)
            val maxDim = 1280
            if (sub.width > maxDim || sub.height > maxDim) {
                val k = maxDim.toFloat() / max(sub.width, sub.height)
                val scaled = Bitmap.createScaledBitmap(sub, max(1, (sub.width * k).toInt()), max(1, (sub.height * k).toInt()), true)
                if (scaled !== sub) sub.recycle()
                sub = scaled
            }
            val bos = java.io.ByteArrayOutputStream()
            sub.compress(Bitmap.CompressFormat.JPEG, 86, bos)
            sub.recycle()
            "data:image/jpeg;base64," + android.util.Base64.encodeToString(bos.toByteArray(), android.util.Base64.NO_WRAP)
        } catch (_: Throwable) {
            null
        }
    }

    /** 앞 손잡이(첫 줄 왼쪽 아래)와 뒤 손잡이(끝 줄 오른쪽 아래), 쪽 pt [x0, y0, x1, y1] */
    private fun bandEnds(a: Annot): FloatArray {
        val f = Annot.quadRect(a.quads.first())
        val l = Annot.quadRect(a.quads.last())
        return floatArrayOf(f.left, f.bottom, l.right, l.bottom)
    }

    private fun drawLasso(c: Canvas) {
        if (mode != Mode.LASSO || lasso.count < 2 || penPage < 0) return
        tmpPath.reset()
        val p = penPage
        tmpPath.moveTo(screenX(p, lasso.a[0]), screenY(p, lasso.a[1]))
        var k = 2
        while (k + 1 < lasso.size) { tmpPath.lineTo(screenX(p, lasso.a[k]), screenY(p, lasso.a[k + 1])); k += 2 }
        tmpPath.close()   // 자유형은 끝점이 시작점에 저절로 이어요
        c.drawPath(tmpPath, rangeFill)
        c.drawPath(tmpPath, selPaint)
    }

    /** 글상자 도구로 끄는 동안 그 크기 네모 */
    private fun drawBoxDrag(c: Canvas) {
        if (mode != Mode.BOX || penPage < 0) return
        val p = penPage
        val l = screenX(p, min(boxDrag.left, boxDrag.right)); val t = screenY(p, min(boxDrag.top, boxDrag.bottom))
        val r = screenX(p, max(boxDrag.left, boxDrag.right)); val b = screenY(p, max(boxDrag.top, boxDrag.bottom))
        c.drawRect(l, t, r, b, rangeFill)
        c.drawRect(l, t, r, b, selPaint)
    }

    private fun drawEraserCursor(c: Canvas) {
        // 지우개 도구로 떠 있을 때, 옆 버튼을 누른 채 떠 있을 때, 지우는 동안
        if (mode != Mode.ERASE && !(penHover && (host.tool == ToolType.ERASER || hoverErase))) return
        c.drawCircle(penSX, penSY, host.style(ToolType.ERASER).width * dp / 2f, cursorPaint)
    }

    private fun afterDraw() {
        val s = scale
        val cpNow = currentPage()
        val nowMs = SystemClock.uptimeMillis()
        if (navLastPage < 0) {
            navLastPage = cpNow
            navLastMs = nowMs
            navDir = 0
            navVel = 0f
        } else if (cpNow != navLastPage) {
            val dpPage = cpNow - navLastPage
            val dtMs = nowMs - navLastMs
            val dtSec = max(0.05f, dtMs / 1000f)
            navDir = if (dpPage > 0) 1 else -1
            val inst = (abs(dpPage) / dtSec).coerceAtMost(20f)
            navVel = if (dtMs > 1500L) inst else (0.6f * navVel + 0.4f * inst)
            navLastPage = cpNow
            navLastMs = nowMs
        } else if (nowMs - navLastMs > 1500L && navVel > 0.01f) {
            val overSec = (nowMs - navLastMs - 1500L) / 1000.0
            navVel *= kotlin.math.exp(-overSec).toFloat()
            if (navVel < 0.05f) { navVel = 0f; navDir = 0 }
        }
        val r = session.renderer
        if (r != null && visible.isNotEmpty()) {
            val idle = isIdle()
            val bs = r.baseScale()
            // 키웠을 때, 그리고 쪽 전체를 보려고 많이 줄였을 때(쪽 그림을 줄이면 글자가 거칠어요) 지금 크기로 다시 그려요
            val wantDetail = idle && bs > 0f && (s > bs * 1.1f || s < bs * 0.9f)
            if (idle && showCases) session.cases?.let { cf -> for (p in visible) cf.want(p) }
            if (idle && AppSet.snap) for (p in visible) session.wantGlyphs(p)   // 형광펜 맞추기용 글자 네모(쪽마다 한 번)
            val key = "${visible.first()}:${visible.last()}:$cpNow:$navDir:$s:$idle:" + (if (wantDetail) "$offX:$offY" else "")
            if (key != lastWantKey) {
                lastWantKey = key
                val pieces = ArrayList<PageRenderer.Piece>()
                if (wantDetail) {
                    val wpx = width.toFloat(); val hpx = height.toFloat()
                    for (p in visible) {
                        addPiece(pieces, p, toPageX(p, -0.15f * wpx), toPageY(p, -0.15f * hpx), toPageX(p, 1.15f * wpx), toPageY(p, 1.15f * hpx))
                    }
                    if (paged) {
                        // 옆 쪽: 넘긴 뒤 처음 보일 자리를 미리 확대해서 그려 둬요(넘길 때 흐릿하지 않게)
                        val vw = wpx / s; val vh = hpx / s
                        for (p in intArrayOf(cur + 1, cur - 1)) {
                            if (p !in pages.indices || visible.contains(p)) continue
                            val lx = landingX(p, p > cur); val ly = landingY(p, p > cur)
                            addPiece(pieces, p, lx - vw * 0.15f, ly - vh * 0.15f, lx + vw * 1.15f, ly + vh * 1.15f)
                        }
                    }
                }
                r.setWant(PageRenderer.Want(visible.toIntArray(), cpNow, s, idle, pieces, bs <= 0f || s >= bs * 0.45f, navDir, navVel))
            }
        }
        // 오래된 그림 기록 버리기
        if (nodes.size > 8 && visible.isNotEmpty()) {
            val lo = visible.first() - 2; val hi = visible.last() + 2
            val it = nodes.entries.iterator()
            while (it.hasNext()) {
                val e = it.next()
                if (e.key < lo || e.key > hi) { e.value.node.discardDisplayList(); it.remove() }
            }
        }
        val cp = currentPage()
        if (cp != lastPageShown) { lastPageShown = cp; session.notifyPage(cp) }
        if (s != lastS || offX != lastOX || offY != lastOY || shift != lastSh) {
            lastS = s; lastOX = offX; lastOY = offY; lastSh = shift
            host.onViewport(this)
        }
        // 고른 띠가 지워졌거나(되돌리기 등) 숨겨졌으면 고치기 줄을 닫아요
        bandSel?.let { b -> if (session.find(b.id) !== b || (hideAi && b.isAi)) post { if (bandSel === b) setBand(null) } }
    }

    private fun addPiece(out: ArrayList<PageRenderer.Piece>, p: Int, l: Float, t: Float, r: Float, b: Float) {
        val pi = pages[p]
        val l2 = max(0f, l); val t2 = max(0f, t); val r2 = min(pi.w, r); val b2 = min(pi.h, b)
        if (r2 > l2 && b2 > t2) out.add(PageRenderer.Piece(p, RectF(l2, t2, r2, b2)))
    }

    /** 화면에서 안 보일 때 */
    fun release() {
        nodes.values.forEach { it.node.discardDisplayList() }
        nodes.clear()
        lastWantKey = ""
        session.renderer?.trim()
    }

    // ───────────────────────── 손가락·펜 나누기 ─────────────────────────

    private fun isPen(e: MotionEvent, i: Int): Boolean {
        val t = e.getToolType(i)
        return t == MotionEvent.TOOL_TYPE_STYLUS || t == MotionEvent.TOOL_TYPE_ERASER
    }

    internal fun currentScrollOffsetY(): Float = offY
    internal fun currentPageIndex(): Int = cur

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        val now = SystemClock.uptimeMillis()
        session.userActive()
        var hasPen = false
        var hasPalm = false
        for (i in 0 until e.pointerCount) {
            if (isPen(e, i)) hasPen = true
            else if (e.getToolType(i) == TOOL_TYPE_PALM) hasPalm = true
        }
        if (hasPen || penId != -1) {
            // 손 모양으로 S펜이 손가락 노릇을 하는 동안에는 그 흐름을 끊지 않아요
            if (!penFinger) cancelFinger(e)
            handlePen(e, penAction(e))
            lastPenTime = SystemClock.uptimeMillis()
            return true
        }
        if (hasPalm) { cancelFinger(e); return true }
        return fingerEvent(e, now, false)
    }

    /** 손가락 하나하나의 흐름. fromPen: 손 모양에서 S펜 한 점을 손가락처럼 넘긴 것(손바닥 막기를 하지 않아요) */
    private fun fingerEvent(e: MotionEvent, now: Long, fromPen: Boolean): Boolean {
        val act = e.actionMasked
        if (act == MotionEvent.ACTION_DOWN) {
            fingerBlocked = !fromPen && (penHover || now - lastPenTime < 300)
            fingerActive = !fingerBlocked
            if (fingerActive) parent?.requestDisallowInterceptTouchEvent(true)
        }
        if (fingerBlocked) {
            if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) fingerBlocked = false
            return true
        }
        if (!fingerActive) return true
        // 직접 여백 정하기 4변 드래그 처리
        if (cropEditMode) {
            if (act == MotionEvent.ACTION_DOWN) {
                val edge = hitCropEdge(e.x, e.y)
                if (edge >= 0) { cropEditDragEdge = edge; return true }
            }
            if (cropEditDragEdge >= 0) {
                when (act) {
                    MotionEvent.ACTION_MOVE -> dragCropEdge(cropEditDragEdge, e.x, e.y)
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { cropEditDragEdge = -1; fingerActive = false }
                }
                return true
            }
        }
        // 일반 글자 선택 양 끝 손잡이 끌기
        if (act == MotionEvent.ACTION_DOWN && textSel != null) {
            val tk = nearTextHandle(e.x, e.y)
            if (tk >= 0) { textDrag = tk; host.textSelClear(this); return true }
        }
        if (textDrag >= 0) {
            when (act) {
                MotionEvent.ACTION_MOVE -> dragTextHandle(e.x, e.y)
                MotionEvent.ACTION_UP -> {
                    dragTextHandle(e.x, e.y)
                    textDrag = -1; fingerActive = false
                    showTextSelMenu()
                }
                MotionEvent.ACTION_CANCEL -> { textDrag = -1; fingerActive = false }
            }
            return true
        }
        // 고른 띠의 손잡이를 손가락으로 끌기
        if (act == MotionEvent.ACTION_DOWN && bandSel != null) {
            val k = nearBandHandle(e.x, e.y)
            if (k >= 0) { startBandDrag(k); return true }
        }
        if (bandDrag >= 0) {
            when (act) {
                MotionEvent.ACTION_MOVE -> dragBand(e.x, e.y, false)
                MotionEvent.ACTION_UP -> { dragBand(e.x, e.y, true); finishBandDrag(); fingerActive = false }
                MotionEvent.ACTION_CANCEL -> { cancelBandDrag(); fingerActive = false }
            }
            return true
        }
        if (act == MotionEvent.ACTION_CANCEL || (act == MotionEvent.ACTION_POINTER_UP && (e.flags and FLAG_CANCELED) != 0)) {
            cancelFinger(e)
            return true
        }
        when (act) {
            MotionEvent.ACTION_DOWN -> {
                pressDone = false
                cancelPress()
                // 판례 번호·조문을 길게 누르면 [새 탭에서 보기][복사], 형광펜·밑줄 띠를 길게 누르면 [이 법리 새 탭에서 보기](손가락 하나, 그 자리에서)
                pressX = e.x; pressY = e.y
                val c = caseAt(e.x, e.y)
                if (c != null) { pressCase = c; postDelayed(pressRun, longPressMs) }
                else {
                    val p = pageAtScreen(e.x, e.y)
                    val b = if (p >= 0) hitBand(p, e.x, e.y) else null
                    if (b != null && (b.kind == Kind.HIGHLIGHT || b.kind == Kind.UNDERLINE)) { pressBand = b; postDelayed(pressRun, longPressMs) }
                    else if (p >= 0) { pressTextPage = p; postDelayed(pressRun, longPressMs) }
                }
            }
            MotionEvent.ACTION_POINTER_DOWN -> cancelPress()
        }
        // 고르기 도구: 손가락 하나로 끌면 범위 그리기. 톡 누르기는 지금처럼 띠 고르기이고, 두 손가락은 넘겨 읽기예요.
        when (act) {
            MotionEvent.ACTION_DOWN -> {
                fingerSelReady = host.tool == ToolType.SELECT && mode == Mode.NONE && pageAtScreen(e.x, e.y) >= 0
                fingerSelSX = e.x; fingerSelSY = e.y
            }
            MotionEvent.ACTION_POINTER_DOWN -> cancelFingerSel()
            MotionEvent.ACTION_MOVE -> fingerSelMove(e.x, e.y)
            MotionEvent.ACTION_UP -> if (fingerSel) { penMove(e.x, e.y); penUp(); fingerSel = false; fingerSelReady = false; invalidate() } else fingerSelReady = false
            MotionEvent.ACTION_CANCEL -> cancelFingerSel()
        }
        sd.onTouchEvent(e)
        gd.onTouchEvent(e)
        if (act == MotionEvent.ACTION_UP) {
            cancelPress()
            fingerActive = false
            moved()
            settle()
        }
        return true
    }

    /** 고르기 도구에서 손가락을 끌기 시작하면 범위를 그려요(S펜과 같은 길로 보내요). */
    private fun fingerSelMove(sx: Float, sy: Float) {
        if (fingerSel) { penMove(sx, sy); invalidate(); return }
        if (!fingerSelReady) return
        if (hypot(sx - fingerSelSX, sy - fingerSelSY) < slop * 0.5f) return
        val p = pageAtScreen(fingerSelSX, fingerSelSY)
        if (p < 0) { fingerSelReady = false; return }
        cancelPress()
        fingerSel = true; fingerSelReady = false
        penPage = p; moved = true
        downSX = fingerSelSX; downSY = fingerSelSY
        downPX = toPageX(p, fingerSelSX); downPY = toPageY(p, fingerSelSY)
        lastPX = downPX; lastPY = downPY
        clearSelection()
        mode = Mode.LASSO
        rangeRect = AppSet.rangeRect
        lasso.clear(); lasso.add(downPX, downPY)
        penMove(sx, sy)
        invalidate()
    }

    private fun cancelFingerSel() {
        fingerSelReady = false
        if (!fingerSel) return
        fingerSel = false
        mode = Mode.NONE
        lasso.clear()
        invalidate()
    }

    private fun cancelFinger(e: MotionEvent) {
        cancelPress()
        if (!fingerActive) return
        if (bandDrag >= 0) { cancelBandDrag(); fingerActive = false; return }
        val c = MotionEvent.obtain(e)
        c.action = MotionEvent.ACTION_CANCEL
        sd.onTouchEvent(c)
        gd.onTouchEvent(c)
        c.recycle()
        fingerActive = false
        scaling = false
        moved()
        flingVX = 0f
        settle()
    }

    override fun onHoverEvent(e: MotionEvent): Boolean {
        if (e.pointerCount > 0 && isPen(e, 0)) {
            penHover = e.actionMasked != MotionEvent.ACTION_HOVER_EXIT
            lastPenTime = SystemClock.uptimeMillis()
            penSX = e.x; penSY = e.y
            val he = penHover && wantsErase(e, 0)
            if (host.tool == ToolType.ERASER || he || hoverErase) invalidate()
            hoverErase = he
            return true
        }
        return super.onHoverEvent(e)
    }

    /**
     * 펜 동작. 옛 삼성 기기는 옆 버튼을 누른 채 닿으면 211·212·213(닿음·뗌·움직임)을 보낸다고 알려져 있어
     * 같은 뜻으로 받아요(지금 태블릿이 이것을 보내는지는 확인 못 함. 보통은 getButtonState로 와요).
     */
    private fun penAction(e: MotionEvent): Int = when (e.actionMasked) {
        211 -> MotionEvent.ACTION_DOWN
        212 -> MotionEvent.ACTION_UP
        213 -> MotionEvent.ACTION_MOVE
        else -> e.actionMasked
    }

    /** 이 펜 점으로 지울지: 펜의 지우개 끝은 늘, S펜 옆 버튼은 ⋮ 'S펜 옆 버튼으로 지우기'가 켜져 있을 때 */
    private fun wantsErase(e: MotionEvent, i: Int): Boolean {
        if (e.getToolType(i) == MotionEvent.TOOL_TYPE_ERASER) return true
        if (!AppSet.sideErase) return false
        if (e.actionMasked in 211..213) return true
        return (e.buttonState and (MotionEvent.BUTTON_STYLUS_PRIMARY or MotionEvent.BUTTON_STYLUS_SECONDARY)) != 0
    }

    /** 손 모양: S펜 한 점만 손가락 하나처럼 넘겨요(같이 닿은 손바닥·손가락은 빼고). 움직임은 사이 점까지 넣어 튕기기 빠르기가 맞게. */
    private fun feedFinger(e: MotionEvent, i: Int, act: Int) {
        val ev: MotionEvent
        if (act == MotionEvent.ACTION_MOVE && e.historySize > 0) {
            ev = MotionEvent.obtain(penFingerDown, e.getHistoricalEventTime(0), act, e.getHistoricalX(i, 0), e.getHistoricalY(i, 0), 0)
            for (h in 1 until e.historySize) ev.addBatch(e.getHistoricalEventTime(h), e.getHistoricalX(i, h), e.getHistoricalY(i, h), 1f, 1f, 0)
            ev.addBatch(e.eventTime, e.getX(i), e.getY(i), 1f, 1f, 0)
        } else {
            ev = MotionEvent.obtain(penFingerDown, e.eventTime, act, e.getX(i), e.getY(i), 0)
        }
        fingerEvent(ev, SystemClock.uptimeMillis(), true)
        ev.recycle()
    }

    private fun handlePen(e: MotionEvent, act: Int) {
        when (act) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val i = e.actionIndex
                if (isPen(e, i) && penId == -1) {
                    penId = e.getPointerId(i)
                    scroller.forceFinished(true)
                    parent?.requestDisallowInterceptTouchEvent(true)
                    // 닿는 순간 정한 것으로 이 획을 끝까지 해요(도중에 옆 버튼을 누르거나 놓아도 그대로)
                    penErase = wantsErase(e, i)
                    // 넣은 그림이 골라진 채(고르기 아닌 도구): 그 그림·손잡이에 닿으면 옮기기·크기 바꾸기,
                    // 밖에 닿으면 고른 것을 풀고 이 획은 고른 도구로 그대로 써요(첫 획을 잃지 않게)
                    penPlaced = false
                    if (host.tool != ToolType.SELECT && selection.isNotEmpty()) {
                        val stampSel = selection.size == 1 && selection[0].kind == Kind.STAMP
                        if (!penErase && stampSel && onSelection(e.getX(i), e.getY(i))) {
                            penPlaced = true
                        } else if (penErase || host.tool != ToolType.MARK) {
                            // 형광펜·밑줄은 펜을 뗄 때 정해요(누르기만 하면 그 자리 띠를 잡고, 그으면 덧그어요)
                            clearSelection()
                        }
                    }
                    penFinger = !penErase && !penPlaced && host.tool == ToolType.HAND
                    if (penFinger) {
                        penFingerDown = e.eventTime
                        feedFinger(e, i, MotionEvent.ACTION_DOWN)
                        return
                    }
                    requestUnbufferedDispatch(e)
                    predictor.record(e)
                    predicted = null
                    penDown(e.getX(i), e.getY(i), e.eventTime)
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (penId == -1) return
                val i = e.findPointerIndex(penId)
                if (i < 0) return
                if (penFinger) { feedFinger(e, i, MotionEvent.ACTION_MOVE); return }
                for (h in 0 until e.historySize) penMove(e.getHistoricalX(i, h), e.getHistoricalY(i, h), e.getHistoricalEventTime(h))
                penMove(e.getX(i), e.getY(i), e.eventTime)
                if (mode == Mode.DRAW) {
                    predictor.record(e)
                    predicted = predictor.predict(penId)
                }
                invalidate()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                val i = e.actionIndex
                if (penId != -1 && e.getPointerId(i) == penId) {
                    if (penFinger) {
                        feedFinger(e, i, MotionEvent.ACTION_UP)
                        penFinger = false
                        penId = -1
                        return
                    }
                    penMove(e.getX(i), e.getY(i), e.eventTime)
                    penUp()
                    penId = -1
                    penErase = false
                    penPlaced = false
                    predicted = null
                    invalidate()
                }
            }
            MotionEvent.ACTION_CANCEL -> {
                if (penId != -1) {
                    if (penFinger) { cancelFinger(e); penFinger = false; penId = -1; return }
                    penUp(); penId = -1; penErase = false; penPlaced = false; predicted = null; invalidate()
                }
            }
        }
    }

    // ───────────────────────── 펜 동작 ─────────────────────────

    private fun penDown(sx: Float, sy: Float, timeMs: Long = SystemClock.uptimeMillis()) {
        penSX = sx; penSY = sy; downSX = sx; downSY = sy
        moved = false
        mode = Mode.NONE
        host.onStrokeStart(this)
        if (host.onDocTap()) return
        if (bandSel != null) setBand(null)
        val p = pageAtScreen(sx, sy)
        if (p < 0) return
        penPage = p
        val px = toPageX(p, sx); val py = toPageY(p, sy)
        downPX = px; downPY = py; lastPX = px; lastPY = py
        // 옆 버튼(또는 지우개 끝)으로 닿았으면 고른 도구와 상관없이 지우개. 골라 둔 넣은 그림에 닿았으면 고르기처럼 옮기기·크기 바꾸기.
        val tool = when {
            penErase -> ToolType.ERASER
            penPlaced -> ToolType.SELECT
            else -> host.tool
        }
        when (tool) {
            ToolType.HAND -> mode = Mode.NONE   // 손 모양은 손가락 흐름으로 가요(여기 오지 않음)
            ToolType.PEN, ToolType.MARK -> {
                if (tool == ToolType.MARK && host.mark() == null) return
                mode = Mode.DRAW
                oneEuroX.reset(sx, timeMs)
                oneEuroY.reset(sy, timeMs)
                live.clear(); live.add(px, py)
                // 형광펜·밑줄: 닿은 자리에 기존 띠가 있으면 기억해 둬요(그대로 떼면 그 띠를 잡아요)
                markBand = if (tool == ToolType.MARK) hitBand(p, sx, sy) else null
                if (tool == ToolType.MARK && AppSet.snap) session.wantGlyphs(p)   // 아직 안 읽은 쪽이면 긋는 동안 뒤에서 읽어요
                if (markBand == null && selection.isNotEmpty()) clearSelection()
            }
            ToolType.ERASER -> {
                mode = Mode.ERASE
                erOrig.clear(); erTouched.clear(); erRemoved.clear()
                eraseSegment(p, px, py, px, py)
            }
            ToolType.SELECT -> selectDown(p, px, py, sx, sy)
            ToolType.TEXT, ToolType.NOTE -> {
                mode = Mode.TAP
                appliedDX = 0f; appliedDY = 0f
                noteDrag = if (tool == ToolType.NOTE) hitKind(p, sx, sy, Kind.NOTE) else null
            }
            ToolType.IMAGE -> mode = Mode.NONE
        }
        invalidate()
    }

    private fun penMove(sx: Float, sy: Float, timeMs: Long = SystemClock.uptimeMillis()) {
        penSX = sx; penSY = sy
        if (!moved && hypot(sx - downSX, sy - downSY) > slop * 0.5f) moved = true
        val p = penPage
        if (p < 0 || mode == Mode.NONE) return
        val px = toPageX(p, sx); val py = toPageY(p, sy)
        when (mode) {
            Mode.DRAW -> {
                if (moved && markBand != null) {
                    // 그으면 잡은 것을 풀고 새 띠를 덧그어요
                    markBand = null
                    if (selection.isNotEmpty()) clearSelection()
                }
                val fx = toPageX(p, oneEuroX.filter(sx, timeMs))
                val fy = toPageY(p, oneEuroY.filter(sy, timeMs))
                if (hypot(fx - lastPX, fy - lastPY) * scale >= 0.35f) {
                    live.add(fx, fy); lastPX = fx; lastPY = fy
                }
            }
            Mode.ERASE -> {
                eraseSegment(p, lastPX, lastPY, px, py)
                lastPX = px; lastPY = py
            }
            Mode.LASSO -> {
                if (rangeRect) {
                    // 네모: 처음 누른 자리와 지금 자리로 네 꼭짓점을 다시 만들어요(안쪽 셈은 자유형과 같은 길로)
                    lasso.clear()
                    lasso.add(downPX, downPY); lasso.add(px, downPY); lasso.add(px, py); lasso.add(downPX, py)
                } else if (hypot(px - lastPX, py - lastPY) * scale >= 2f) {
                    lasso.add(px, py); lastPX = px; lastPY = py
                }
            }
            Mode.MOVE -> {
                if (!moved) return
                val tx = px - downPX; val ty = py - downPY
                val dx = tx - appliedDX; val dy = ty - appliedDY
                if (dx != 0f || dy != 0f) {
                    for (a in selection) a.translate(dx, dy)
                    appliedDX = tx; appliedDY = ty
                    session.touch(p)
                }
            }
            Mode.TAP -> {
                if (!moved) return
                val nd = noteDrag
                if (nd != null) { mode = Mode.NOTEMOVE; penMove(sx, sy, timeMs); return }
                // 글상자 도구로 빈 곳을 끌면 그 크기의 글상자(글은 너비에서 줄을 나누고 넘치면 아래로 늘어나요)
                if (host.tool == ToolType.TEXT && hitKind(p, downSX, downSY, Kind.FREETEXT) == null) {
                    mode = Mode.BOX
                    boxDrag.set(downPX, downPY, px, py)
                    invalidate()
                }
            }
            Mode.BOX -> { boxDrag.right = px; boxDrag.bottom = py; invalidate() }
            Mode.NOTEMOVE -> {
                val a = noteDrag ?: return
                val tx = px - downPX; val ty = py - downPY
                val dx = tx - appliedDX; val dy = ty - appliedDY
                if (dx != 0f || dy != 0f) {
                    a.translate(dx, dy)
                    appliedDX = tx; appliedDY = ty
                    session.touch(p)
                    invalidate()
                }
            }
            Mode.RESIZE -> {
                if (!moved || selection.size != 1) return
                val a = selection[0]
                if (a.kind == Kind.FREETEXT) {
                    // 오른쪽 아래 손잡이: 너비를 정하고 그 너비에서 줄을 다시 나눠요(높이는 끈 만큼, 글이 넘치면 더 늘어남)
                    val minW = a.fontSize + 2f * TextLayout.inset(a.fontSize, a.width)
                    a.autoW = false
                    a.clearApLayout()
                    a.rect.right = a.rect.left + max(minW, px - a.rect.left)
                    val minH = max(0f, py - a.rect.top)
                    a.rect.set(TextLayout.fit(a, pages[p].w, minH))
                    session.touch(p)
                    return
                }
                val aspect = if (resizeStart.width() > 0f) resizeStart.height() / resizeStart.width() else 1f
                val minW = 16f * dp / scale
                val w = max(minW, px - resizeStart.left)
                a.rect.set(resizeStart.left, resizeStart.top, resizeStart.left + w, resizeStart.top + w * aspect)
                session.touch(p)
            }
            else -> {}
        }
    }

    private fun penUp() {
        val p = penPage
        when (mode) {
            Mode.DRAW -> finishStroke(p)
            Mode.ERASE -> finishErase()
            Mode.LASSO -> finishLasso(p)
            Mode.MOVE -> finishMove(p)
            Mode.RESIZE -> finishResize()
            Mode.TAP -> if (!moved && p >= 0) tapAction(p)
            Mode.BOX -> finishBox(p)
            Mode.NOTEMOVE -> finishNoteMove()
            Mode.NONE -> {}
        }
        noteDrag = null
        mode = Mode.NONE
        markBand = null
        live.clear()
        lasso.clear()
    }

    private fun finishStroke(p: Int) {
        if (p < 0 || live.count < 1) return
        val t = host.tool
        if (t == ToolType.MARK) {
            if (!moved) {
                // 누르기만 하고 뗐어요: 그 자리 띠(맨 위 하나)를 잡고, 띠가 없으면 아무 일도 없어요
                val a = markBand
                if (a != null) setSelection(p, listOf(a)) else if (selection.isNotEmpty()) clearSelection()
                return
            }
            host.mark()?.let { finishMark(p, it) }
            return
        }
        val st = host.style(t)
        val a = Annot(session.newId(), p, Kind.INK)
        a.color = st.color
        a.opacity = st.opacity.coerceIn(0.05f, 1f)
        a.width = max(0.05f, st.width * pages[p].widthUnit)
        a.multiply = false
        val cfg = CalcCfg.current
        val eps = max(cfg.rdpMinEps, cfg.rdpStrokeRatio * a.width)
        a.paths = arrayOf(rdpCompress(live.toArray(), eps))
        a.rebuild()
        addNew(a)
    }

    /** Ramer-Douglas-Peucker(RDP) 점 압축. 시작점·끝점은 반드시 보존해요. */
    private fun rdpCompress(pts: FloatArray, eps: Float): FloatArray {
        val n = pts.size / 2
        if (n <= 2) return pts
        val keep = BooleanArray(n)
        keep[0] = true
        keep[n - 1] = true
        val stack = IntArray(n * 2)
        var top = 0
        stack[top++] = 0
        stack[top++] = n - 1
        while (top >= 2) {
            val b = stack[--top]
            val a = stack[--top]
            if (b - a <= 1) continue
            val ax = pts[2 * a]; val ay = pts[2 * a + 1]
            val bx = pts[2 * b]; val by = pts[2 * b + 1]
            var maxD = -1f
            var maxIdx = -1
            for (i in a + 1 until b) {
                val d = Annot.distToSegment(pts[2 * i], pts[2 * i + 1], ax, ay, bx, by)
                if (d > maxD) { maxD = d; maxIdx = i }
            }
            if (maxD > eps && maxIdx > a) {
                keep[maxIdx] = true
                stack[top++] = a; stack[top++] = maxIdx
                stack[top++] = maxIdx; stack[top++] = b
            }
        }
        var cnt = 0
        for (i in 0 until n) if (keep[i]) cnt++
        val out = FloatArray(cnt * 2)
        var k = 0
        for (i in 0 until n) {
            if (keep[i]) {
                out[k++] = pts[2 * i]
                out[k++] = pts[2 * i + 1]
            }
        }
        return out
    }

    /** 호 길이 가중 Huber M-추정 중심선 (이상치 강건 평균) */
    private fun huberCenter(vals: FloatArray, weights: FloatArray): Float {
        val n = vals.size
        if (n == 0) return 0f
        if (n == 1) return vals[0]
        val sorted = vals.copyOf().also { it.sort() }
        val m0 = if (n % 2 == 1) sorted[n / 2] else (sorted[n / 2 - 1] + sorted[n / 2]) / 2f
        val devs = FloatArray(n) { abs(vals[it] - m0) }.also { it.sort() }
        val mad = if (n % 2 == 1) devs[n / 2] else (devs[n / 2 - 1] + devs[n / 2]) / 2f
        val sigma = max(1.4826f * mad, 1e-3f)
        val delta = 1.345f * sigma
        var c = m0
        repeat(3) {
            var num = 0.0
            var den = 0.0
            for (i in 0 until n) {
                val r = max(abs(vals[i] - c), 1e-4f)
                val psi = min(1f, delta / r)
                val w = weights[i].toDouble() * psi.toDouble()
                num += w * vals[i]
                den += w
            }
            if (den > 0.0) c = (num / den).toFloat()
        }
        return c
    }

    private fun iqr(vals: FloatArray): Float {
        val n = vals.size
        if (n < 2) return 0f
        val s = vals.copyOf().also { it.sort() }
        val q25 = s[((n - 1) * 0.25f).toInt()]
        val q75 = s[((n - 1) * 0.75f).toInt()]
        return q75 - q25
    }

    private fun addNew(a: Annot) {
        session.addLocal(a)
        session.commit(UndoEntry(listOf(OpRemove(a.id)), listOf(OpRestore(a.id))), listOf(OpAdd(a)))
    }

    /**
     * 형광펜·밑줄: 그은 줄에 조금이라도 닿은 글자를 통째로 덮는 띠(밑줄은 글자 바로 아래 곧은 선)로 바꿔요.
     * ① PDF 글자 층의 글자 네모(GlyphSnap). 글자 층이 없거나, 아직 다 못 읽었거나, 그림과 어긋난 쪽이면
     * ② 쪽 그림의 실제 점(TextFinder: 펜 굵기를 세고 먹 덩어리를 글자 하나 크기로 묶어요).
     * 글자를 못 찾으면 그은 높이에 곧은 띠. '글자에 맞추기'를 끄면 그은 그대로.
     */
    private fun finishMark(p: Int, m: MarkTool) {
        val pts = live.toArray()
        val pi = pages[p]
        val wu = pi.widthUnit
        val color = m.color
        val opacity = m.opacity.coerceIn(0.05f, 1f)
        val w = max(0.05f, m.width * wu)
        val mode = AppSet.snapMode
        if (mode == "free") {
            val cfg = CalcCfg.current
            val a = Annot(session.newId(), p, Kind.INK)
            a.color = color; a.opacity = opacity; a.width = w
            a.multiply = !m.underline
            val eps = max(cfg.rdpMinEps, cfg.rdpStrokeRatio * w)
            a.paths = arrayOf(rdpCompress(pts, eps))
            a.rebuild()
            addNew(a)
            if (!m.underline) host.onHlDrawn(this, a)
            return
        }
        var l = Float.MAX_VALUE; var t = Float.MAX_VALUE; var r = -Float.MAX_VALUE; var b = -Float.MAX_VALUE
        val n = pts.size / 2
        if (n == 0) return
        val xs = FloatArray(n); val ys = FloatArray(n)
        for (i in 0 until n) {
            val x = pts[2 * i]; val y = pts[2 * i + 1]
            xs[i] = x; ys[i] = y
            l = min(l, x); r = max(r, x); t = min(t, y); b = max(b, y)
        }
        var rects: List<RectF>? = null
        if (mode == "snap") {
            val region = RectF(0f, max(0f, t - 40f * wu), pi.w, min(pi.h, b + 40f * wu))
            val ras = rasterOf(p, region)
            val gl = session.glyphsOf(p)
            rects = if (gl != null && !gl.isEmpty) GlyphSnap.snapStroke(gl, pts, w, m.underline, w, ras, pi.w) else null
            if (rects == null) rects = ras?.let { TextFinder.snapStroke(it, pts, m.underline, w, w, pi.w) }
        }
        if (rects == null) {
            // 호 길이 가중 공분산 PCA 주축 각도 + Huber M-추정 중심선
            val ws = FloatArray(n)
            if (n == 1) {
                ws[0] = 1f
            } else {
                var wSum = 0f
                for (i in 0 until n) {
                    var seg = 0f
                    if (i > 0) seg += hypot(xs[i] - xs[i - 1], ys[i] - ys[i - 1])
                    if (i + 1 < n) seg += hypot(xs[i + 1] - xs[i], ys[i + 1] - ys[i])
                    ws[i] = 0.5f * seg
                    wSum += ws[i]
                }
                if (wSum <= 1e-5f) ws.fill(1f)
            }
            var sw = 0.0; var mx0 = 0.0; var my0 = 0.0
            for (i in 0 until n) { sw += ws[i]; mx0 += ws[i] * xs[i]; my0 += ws[i] * ys[i] }
            mx0 /= sw; my0 /= sw
            var sxx = 0.0; var syy = 0.0; var sxy = 0.0
            for (i in 0 until n) {
                val dx = xs[i] - mx0; val dy = ys[i] - my0
                sxx += ws[i] * dx * dx
                syy += ws[i] * dy * dy
                sxy += ws[i] * dx * dy
            }
            val cfg = CalcCfg.current
            val deskewDeg = session.glyphsOf(p)?.deskewDeg() ?: 0f
            val thetaDeg = 0.5 * atan2(2.0 * sxy, sxx - syy) * (180.0 / Math.PI)
            val adjTheta = thetaDeg - deskewDeg
            val isVertical = !m.underline && abs(90.0 - abs(adjTheta)) <= cfg.pcaVertDeg && iqr(xs) < cfg.pcaIqrRatio * w && (b - t) >= 0.5f
            val vr = viewRect(p, cropViewR)
            if (isVertical) {
                val mx = huberCenter(xs, ws)
                val rt = max(vr.top, t - w / 2f)
                val rb = min(vr.bottom, b + w / 2f)
                rects = listOf(RectF(max(vr.left, mx - w / 2f), rt, min(vr.right, mx + w / 2f), rb))
            } else {
                if (r - l < 0.5f) return
                val my = huberCenter(ys, ws)
                val rl = max(vr.left, l - w / 2f)
                val rr = min(vr.right, r + w / 2f)
                if (abs(deskewDeg) >= 0.25f) {
                    // 스캔 미세 기울기에 맞춘 평행 형광펜/밑줄 띠 생성
                    val rad = Math.toRadians(deskewDeg.toDouble())
                    val tanA = kotlin.math.tan(rad).toFloat()
                    val cx = (rl + rr) * 0.5f
                    val yL = my + (rl - cx) * tanA
                    val yR = my + (rr - cx) * tanA
                    val topOff = if (m.underline) 8f * wu else w / 2f
                    val botOff = w / 2f
                    val q = floatArrayOf(rl, yL - topOff, rr, yR - topOff, rl, yL + botOff, rr, yR + botOff)
                    val a = Annot(session.newId(), p, if (m.underline) Kind.UNDERLINE else Kind.HIGHLIGHT)
                    a.color = color; a.opacity = opacity
                    a.multiply = !m.underline
                    if (m.underline) a.lineW = w
                    a.quads = arrayOf(q)
                    a.rebuild()
                    addNew(a)
                    if (a.kind == Kind.HIGHLIGHT) host.onHlDrawn(this, a)
                    return
                }
                rects = listOf(
                    if (m.underline) RectF(rl, max(vr.top, my - 8f * wu), rr, min(vr.bottom, my + w / 2f))
                    else RectF(rl, max(vr.top, my - w / 2f), rr, min(vr.bottom, my + w / 2f))
                )
            }
        }
        val a = Annot(session.newId(), p, if (m.underline) Kind.UNDERLINE else Kind.HIGHLIGHT)
        a.color = color; a.opacity = opacity
        a.multiply = !m.underline
        if (m.underline) a.lineW = w
        a.quads = rects.map { Annot.quadOf(it) }.toTypedArray()
        a.rebuild()
        addNew(a)
        if (a.kind == Kind.HIGHLIGHT) host.onHlDrawn(this, a)
    }

    /**
     * 쪽 p 그림에서 region(쪽 pt) 부분의 글자 점. 확대해서 그린 부분 그림이 그곳을 다 덮으면 그것을(더 정확),
     * 아니면 쪽 그림을 써요. 아직 그림이 없으면 null.
     */
    private fun rasterOf(p: Int, region: RectF): Raster? {
        val r = session.renderer ?: return null
        val pi = pages[p]
        val bs = r.baseScale()
        for (d in r.getDetails()) {
            if (d.page != p || d.scale < bs * 0.99f) continue
            if (d.rect.left <= region.left + 0.5f && d.rect.top <= region.top + 0.5f &&
                d.rect.right >= region.right - 0.5f && d.rect.bottom >= region.bottom - 0.5f &&
                region.width() * region.height() * d.scale * d.scale <= 4_000_000f) {
                return TextFinder.rasterAt(d.bitmap, d.rect.left, d.rect.top, d.scale, d.scale, region, rbuf)
            }
        }
        val b = r.getBase(p) ?: return null
        return TextFinder.raster(b, pi.w, pi.h, region, rbuf)
    }

    private fun eraserRadius() = host.style(ToolType.ERASER).width * dp / 2f / scale

    private fun deepCopy(paths: Array<FloatArray>) = Array(paths.size) { paths[it].copyOf() }

    /** 지우개 이동 선분 E0-E1의 확장 AABB 사전 필터링 + 잉크 선분-선분 최단거리 판정 */
    private fun eraseSegment(p: Int, x0: Float, y0: Float, x1: Float, y1: Float) {
        val list = session.annots(p) ?: return
        val r = eraserRadius()
        val segL = min(x0, x1); val segR = max(x0, x1)
        val segT = min(y0, y1); val segB = max(y0, y1)
        var changed = false
        for (a in list.toList()) {
            if (!a.kind.erasable) continue
            if (hideAi && a.isAi) continue
            val pad = r + a.width
            if (segR < a.rect.left - pad || segL > a.rect.right + pad || segB < a.rect.top - pad || segT > a.rect.bottom + pad) continue
            when (a.kind) {
                Kind.INK, Kind.LINE, Kind.POLYLINE, Kind.POLYGON -> {
                    val thresh = r + a.width / 2f
                    val keep = a.paths.filter { Annot.distSegmentToPolyline(x0, y0, x1, y1, it) > thresh }
                    if (keep.size == a.paths.size) continue
                    if (!erOrig.containsKey(a.id)) erOrig[a.id] = deepCopy(a.paths)
                    erTouched[a.id] = a
                    if (a.kind == Kind.INK && keep.isNotEmpty()) {
                        a.paths = keep.toTypedArray()
                        a.rebuild()
                        session.touch(p)
                    } else {
                        erRemoved.add(a.id)
                        session.applyUi(OpRemove(a.id))
                    }
                    changed = true
                }
                Kind.HIGHLIGHT, Kind.UNDERLINE, Kind.STRIKEOUT, Kind.SQUIGGLY -> {
                    var hit = false
                    for (q in a.quads) {
                        tmpR.setEmpty()
                        Annot.boundsOfPaths(arrayOf(q), 0f, tmpR)
                        if (Annot.segmentIntersectsRect(x0, y0, x1, y1, tmpR.left - r, tmpR.top - r, tmpR.right + r, tmpR.bottom + r)) {
                            hit = true; break
                        }
                    }
                    if (!hit) continue
                    erTouched[a.id] = a
                    erRemoved.add(a.id)
                    session.applyUi(OpRemove(a.id))
                    changed = true
                }
                Kind.SQUARE, Kind.CIRCLE -> {
                    val hitOuter = Annot.segmentIntersectsRect(x0, y0, x1, y1, a.rect.left - pad, a.rect.top - pad, a.rect.right + pad, a.rect.bottom + pad)
                    if (!hitOuter) continue
                    val inL = a.rect.left + pad; val inR = a.rect.right - pad
                    val inT = a.rect.top + pad; val inB = a.rect.bottom - pad
                    val strictlyInside = inL < inR && inT < inB &&
                        x0 > inL && x0 < inR && y0 > inT && y0 < inB &&
                        x1 > inL && x1 < inR && y1 > inT && y1 < inB
                    if (!a.hasFill && strictlyInside) continue
                    erTouched[a.id] = a
                    erRemoved.add(a.id)
                    session.applyUi(OpRemove(a.id))
                    changed = true
                }
                else -> {}
            }
        }
        if (changed) invalidate()
    }

    private fun finishErase() {
        if (erTouched.isEmpty()) return
        val undo = ArrayList<Op>()
        val redo = ArrayList<Op>()
        for ((id, a) in erTouched) {
            val orig = erOrig[id]
            if (id in erRemoved) {
                if (orig != null) { a.paths = deepCopy(orig); a.rebuild() }
                redo.add(OpRemove(id))
                undo.add(OpRestore(id))
            } else if (orig != null) {
                redo.add(OpPaths(id, deepCopy(a.paths)))
                undo.add(OpPaths(id, deepCopy(orig)))
            }
        }
        // 지운 순서의 반대로 되살려야 자리가 맞아요
        val undoOrdered = ArrayList<Op>()
        undoOrdered.addAll(undo.filterIsInstance<OpPaths>())
        undoOrdered.addAll(undo.filterIsInstance<OpRestore>().reversed())
        session.commit(UndoEntry(undoOrdered, redo))
        erOrig.clear(); erTouched.clear(); erRemoved.clear()
    }

    // ───────────────────────── 고르기 ─────────────────────────

    fun setSelection(p: Int, list: List<Annot>) {
        selection.clear()
        selection.addAll(list)
        selPage = if (list.isEmpty()) -1 else p
        host.onSelectionChanged(this)
        invalidate()
    }

    fun clearSelection() {
        if (selection.isEmpty()) return
        setSelection(-1, emptyList())
    }

    private fun nearHandle(sx: Float, sy: Float): Boolean {
        if (selection.size != 1 || (selection[0].kind != Kind.STAMP && selection[0].kind != Kind.FREETEXT) || selPage < 0) return false
        val a = selection[0]
        return hypot(sx - screenX(selPage, a.rect.right), sy - screenY(selPage, a.rect.bottom)) <= 22f * dp
    }

    /** 화면 (sx, sy)가 골라 둔 것이나 그 손잡이 위인지(selectDown이 옮기기·크기 바꾸기로 받는 곳과 같아요) */
    private fun onSelection(sx: Float, sy: Float): Boolean {
        if (selection.isEmpty() || selPage !in pages.indices) return false
        if (nearHandle(sx, sy)) return true
        val p = pageAtScreen(sx, sy)
        if (p != selPage || !selectionBounds(tmpR)) return false
        val px = toPageX(p, sx); val py = toPageY(p, sy)
        val tol = 8f * dp / scale
        return px >= tmpR.left - tol && px <= tmpR.right + tol && py >= tmpR.top - tol && py <= tmpR.bottom + tol
    }

    private fun selectDown(p: Int, px: Float, py: Float, sx: Float, sy: Float) {
        appliedDX = 0f; appliedDY = 0f
        if (nearHandle(sx, sy)) {
            mode = Mode.RESIZE
            resizeStart.set(selection[0].rect)
            resizeBox = if (selection[0].kind == Kind.FREETEXT) selection[0].copy() else null
            return
        }
        if (selection.isNotEmpty() && selPage == p && selectionBounds(tmpR)) {
            val tol = 8f * dp / scale
            if (px >= tmpR.left - tol && px <= tmpR.right + tol && py >= tmpR.top - tol && py <= tmpR.bottom + tol) {
                mode = Mode.MOVE
                tapHit = hitTest(p, px, py, sx, sy)
                tapWasSelected = true
                return
            }
        }
        val hit = hitTest(p, px, py, sx, sy)
        if (hit != null) {
            setSelection(p, listOf(hit))
            mode = Mode.MOVE
            tapHit = hit
            tapWasSelected = false
            return
        }
        clearSelection()
        mode = Mode.LASSO
        rangeRect = AppSet.rangeRect
        lasso.clear(); lasso.add(px, py)
    }

    private fun finishMove(p: Int) {
        if (moved && (appliedDX != 0f || appliedDY != 0f)) {
            val dx = appliedDX; val dy = appliedDY
            session.commit(UndoEntry(selection.map { OpMove(it.id, -dx, -dy) }, selection.map { OpMove(it.id, dx, dy) }))
        } else if (!moved) {
            val h = tapHit
            if (tapWasSelected && h != null && selection.size == 1 && selection[0] === h) {
                when (h.kind) {
                    Kind.FREETEXT -> host.editText(this, p, h, h.rect.left, h.rect.top, 0f, 0f)
                    Kind.NOTE -> host.openNote(this, h, false)
                    Kind.STAMP -> host.showImage(this, h)
                    else -> {}
                }
            }
        }
        appliedDX = 0f; appliedDY = 0f
        tapHit = null
    }

    private fun finishBox(p: Int) {
        if (p < 0) return
        val l = min(boxDrag.left, boxDrag.right); val t = min(boxDrag.top, boxDrag.bottom)
        val w = abs(boxDrag.right - boxDrag.left); val h = abs(boxDrag.bottom - boxDrag.top)
        invalidate()
        // 아주 작게 끌었으면 톡 누른 것처럼(글에 맞춰 늘어나는 글상자)
        if (w * scale < 24f * dp) { host.editText(this, p, null, downPX, downPY, 0f, 0f); return }
        host.editText(this, p, null, l, t, w, h)
    }

    private fun finishNoteMove() {
        val a = noteDrag ?: return
        val dx = appliedDX; val dy = appliedDY
        appliedDX = 0f; appliedDY = 0f
        if (dx == 0f && dy == 0f) return
        session.commit(UndoEntry(listOf(OpMove(a.id, -dx, -dy)), listOf(OpMove(a.id, dx, dy))))
    }

    private fun finishResize() {
        if (selection.size != 1 || !moved) { resizeBox = null; return }
        val a = selection[0]
        val rb = resizeBox
        resizeBox = null
        if (a.kind == Kind.FREETEXT && rb != null) {
            if (a.rect == rb.rect && a.autoW == rb.autoW) return
            session.commit(UndoEntry(listOf(OpBox(a.id, rb)), listOf(OpBox(a.id, a.copy()))))
            return
        }
        if (a.rect == resizeStart) return
        session.commit(UndoEntry(listOf(OpRect(a.id, RectF(resizeStart))), listOf(OpRect(a.id, RectF(a.rect)))))
    }

    private fun insideLasso(x: Float, y: Float): Boolean {
        val n = lasso.count
        if (n < 3) return false
        var inside = false
        var j = n - 1
        val pts = lasso.a
        for (i in 0 until n) {
            val xi = pts[2 * i]; val yi = pts[2 * i + 1]
            val xj = pts[2 * j]; val yj = pts[2 * j + 1]
            if ((yi > y) != (yj > y) && x < (xj - xi) * (y - yi) / (yj - yi) + xi) inside = !inside
            j = i
        }
        return inside
    }

    /** 선분 (ax,ay)-(bx,by)와 (cx,cy)-(dx,dy)가 만나는지(끝이 닿는 것도 만남) */
    private fun segCross(ax: Float, ay: Float, bx: Float, by: Float, cx: Float, cy: Float, dx: Float, dy: Float): Boolean {
        fun side(px: Float, py: Float, qx: Float, qy: Float, rx: Float, ry: Float) = (qx - px) * (ry - py) - (qy - py) * (rx - px)
        val d1 = side(cx, cy, dx, dy, ax, ay); val d2 = side(cx, cy, dx, dy, bx, by)
        val d3 = side(ax, ay, bx, by, cx, cy); val d4 = side(ax, ay, bx, by, dx, dy)
        if (((d1 > 0f && d2 < 0f) || (d1 < 0f && d2 > 0f)) && ((d3 > 0f && d4 < 0f) || (d3 < 0f && d4 > 0f))) return true
        fun on(px: Float, py: Float, qx: Float, qy: Float, rx: Float, ry: Float) =
            rx >= min(px, qx) && rx <= max(px, qx) && ry >= min(py, qy) && ry <= max(py, qy)
        return (d1 == 0f && on(cx, cy, dx, dy, ax, ay)) || (d2 == 0f && on(cx, cy, dx, dy, bx, by)) ||
            (d3 == 0f && on(ax, ay, bx, by, cx, cy)) || (d4 == 0f && on(ax, ay, bx, by, dx, dy))
    }

    /** 선분 하나가 범위 테두리(마지막 점에서 첫 점으로 닫힌 선 포함)를 지나는지 */
    private fun segCrossesRange(ax: Float, ay: Float, bx: Float, by: Float): Boolean {
        val n = lasso.count
        if (n < 2) return false
        val pts = lasso.a
        var j = n - 1
        for (i in 0 until n) {
            if (segCross(ax, ay, bx, by, pts[2 * j], pts[2 * j + 1], pts[2 * i], pts[2 * i + 1])) return true
            j = i
        }
        return false
    }

    /** 범위를 감싸는 네모(쪽 자리). 범위와 멀리 떨어진 표시는 이것으로 먼저 걸러요. */
    private val rangeBox = RectF()
    private fun measureRange() {
        val n = lasso.count; val pts = lasso.a
        var l = Float.MAX_VALUE; var t = Float.MAX_VALUE; var r = -Float.MAX_VALUE; var b = -Float.MAX_VALUE
        for (i in 0 until n) { l = min(l, pts[2 * i]); r = max(r, pts[2 * i]); t = min(t, pts[2 * i + 1]); b = max(b, pts[2 * i + 1]) }
        rangeBox.set(l, t, r, b)
    }

    /** 쪽 자리의 네모 하나가 범위와 조금이라도 겹치는지 */
    private fun touchesRange(r: RectF): Boolean {
        if (r.right < rangeBox.left || r.left > rangeBox.right || r.bottom < rangeBox.top || r.top > rangeBox.bottom) return false
        if (rangeRect && lasso.count == 4) return true   // 네모끼리는 감싸는 네모가 곧 범위예요
        if (insideLasso(r.left, r.top) || insideLasso(r.right, r.top) || insideLasso(r.left, r.bottom) ||
            insideLasso(r.right, r.bottom) || insideLasso(r.centerX(), r.centerY())) return true
        val n = lasso.count; val pts = lasso.a
        for (i in 0 until n) if (r.contains(pts[2 * i], pts[2 * i + 1])) return true
        return segCrossesRange(r.left, r.top, r.right, r.top) || segCrossesRange(r.right, r.top, r.right, r.bottom) ||
            segCrossesRange(r.right, r.bottom, r.left, r.bottom) || segCrossesRange(r.left, r.bottom, r.left, r.top)
    }

    /** 펜 글씨 한 줄이 범위에 조금이라도 들어오는지: 점 하나라도 안이거나, 두 점 사이 선이 범위 테두리를 지나면 */
    private fun pathTouchesRange(path: FloatArray, closed: Boolean): Boolean {
        val m = path.size / 2
        if (m == 0) return false
        for (k in 0 until m) if (insideLasso(path[2 * k], path[2 * k + 1])) return true
        if (lasso.count < 3) return false
        for (k in 0 until m - 1) if (segCrossesRange(path[2 * k], path[2 * k + 1], path[2 * k + 2], path[2 * k + 3])) return true
        return closed && m > 2 && segCrossesRange(path[2 * m - 2], path[2 * m - 1], path[0], path[1])
    }

    private fun finishLasso(p: Int) {
        if (p < 0 || !moved || lasso.count < 3) { clearSelection(); return }
        val list = session.annots(p) ?: return
        measureRange()
        val found = ArrayList<Annot>()
        for (a in list) {
            if (hideAi && a.isAi) continue
            val inside = when (a.kind) {
                Kind.INK, Kind.LINE, Kind.POLYLINE, Kind.POLYGON -> {
                    // 펜 글씨: 굵기만큼 넓힌 테두리 네모가 범위와 겹칠 때만 점과 선을 하나씩 봐요
                    tmpR.set(a.rect); tmpR.inset(-a.width / 2f, -a.width / 2f)
                    touchesRange(tmpR) && a.paths.any { pathTouchesRange(it, a.kind == Kind.POLYGON) } ||
                        (a.kind == Kind.POLYGON && a.hasFill && touchesRange(a.rect))
                }
                Kind.HIGHLIGHT, Kind.UNDERLINE, Kind.STRIKEOUT, Kind.SQUIGGLY -> {
                    // 형광펜·밑줄: 줄마다 있는 띠 가운데 하나라도 범위와 겹치면
                    a.quads.any { q -> Annot.boundsOfPaths(arrayOf(q), 0f, tmpR); touchesRange(tmpR) }
                }
                Kind.NOTE -> insideLasso(a.rect.left, a.rect.top)
                else -> touchesRange(a.rect)
            }
            if (inside) found.add(a)
        }
        setSelection(p, found)
    }

    /** 펜·손가락 끝에 있는 주석(맨 위부터) */
    private fun hitTest(p: Int, px: Float, py: Float, sx: Float, sy: Float): Annot? {
        val list = session.annots(p) ?: return null
        val tol = 10f * dp / scale
        val sz = noteSize()
        for (k in list.indices.reversed()) {
            val a = list[k]
            if (hideAi && a.isAi) continue
            val hit = when (a.kind) {
                Kind.NOTE -> {
                    val x = screenX(p, a.rect.left); val y = screenY(p, a.rect.top)
                    sx >= x - 6 * dp && sx <= x + sz + 6 * dp && sy >= y - 6 * dp && sy <= y + sz + 6 * dp
                }
                Kind.INK, Kind.LINE, Kind.POLYLINE -> {
                    if (px < a.rect.left - tol || px > a.rect.right + tol || py < a.rect.top - tol || py > a.rect.bottom + tol) false
                    else a.paths.any { Annot.distToPolyline(px, py, it) <= a.width / 2f + tol }
                }
                Kind.POLYGON -> {
                    if (px < a.rect.left - tol || px > a.rect.right + tol || py < a.rect.top - tol || py > a.rect.bottom + tol) false
                    else (a.hasFill && a.rect.contains(px, py)) || a.paths.any { Annot.distToPolyline(px, py, it) <= a.width / 2f + tol }
                }
                Kind.HIGHLIGHT, Kind.UNDERLINE, Kind.STRIKEOUT, Kind.SQUIGGLY -> {
                    a.quads.any { q ->
                        Annot.boundsOfPaths(arrayOf(q), 0f, tmpR)
                        px >= tmpR.left - tol / 2 && px <= tmpR.right + tol / 2 && py >= tmpR.top - tol / 2 && py <= tmpR.bottom + tol / 2
                    }
                }
                else -> px >= a.rect.left - tol && px <= a.rect.right + tol && py >= a.rect.top - tol && py <= a.rect.bottom + tol
            }
            if (hit) return a
        }
        return null
    }

    private fun hitKind(p: Int, sx: Float, sy: Float, kind: Kind): Annot? {
        val list = session.annots(p) ?: return null
        val px = toPageX(p, sx); val py = toPageY(p, sy)
        val sz = noteSize()
        val tol = 6f * dp / scale
        for (k in list.indices.reversed()) {
            val a = list[k]
            if (a.kind != kind) continue
            if (kind == Kind.NOTE) {
                val x = screenX(p, a.rect.left); val y = screenY(p, a.rect.top)
                if (sx >= x - 6 * dp && sx <= x + sz + 6 * dp && sy >= y - 6 * dp && sy <= y + sz + 6 * dp) return a
            } else if (px >= a.rect.left - tol && px <= a.rect.right + tol && py >= a.rect.top - tol && py <= a.rect.bottom + tol) return a
        }
        return null
    }

    private fun tapAction(p: Int) {
        when (host.tool) {
            ToolType.TEXT -> {
                val hit = hitKind(p, downSX, downSY, Kind.FREETEXT)
                if (hit != null) host.editText(this, p, hit, hit.rect.left, hit.rect.top, 0f, 0f)
                else host.editText(this, p, null, downPX, downPY, 0f, 0f)
            }
            ToolType.NOTE -> {
                val hit = hitKind(p, downSX, downSY, Kind.NOTE)
                if (hit != null) host.openNote(this, hit, false)
                else host.openNote(this, createNote(p, downPX, downPY), true)
            }
            else -> {}
        }
    }

    private fun fingerTap(sx: Float, sy: Float) {
        if (textSel != null) { clearTextSel(); return }
        if (host.onDocTap()) return
        val p = pageAtScreen(sx, sy)
        if (p < 0) return
        hitKind(p, sx, sy, Kind.NOTE)?.let { host.openNote(this, it, false); return }
        hitKind(p, sx, sy, Kind.STAMP)?.let { host.showImage(this, it); return }
        caseAt(sx, sy)?.let { c ->
            if (bandSel != null) setBand(null)
            if (c.art) host.openArt(this, c.law, c.jo) else host.openCase(this, c.no)
            return
        }
        val band = hitBand(p, sx, sy)
        if (band != null) { setBand(band); return }
        if (bandSel != null) { setBand(null); return }
        if (selection.isNotEmpty()) clearSelection()
    }

    // ───────────────────────── 띠 고치기(손가락) ─────────────────────────

    private fun hitBand(p: Int, sx: Float, sy: Float): Annot? {
        val list = session.annots(p) ?: return null
        val px = toPageX(p, sx); val py = toPageY(p, sy)
        val tol = 4f * dp / scale
        for (k in list.indices.reversed()) {
            val a = list[k]
            if (!a.kind.isMarkup || (hideAi && a.isAi)) continue
            for (q in a.quads) {
                Annot.quadRect(q, tmpR)
                if (px >= tmpR.left - tol && px <= tmpR.right + tol && py >= tmpR.top - tol && py <= tmpR.bottom + tol) return a
            }
        }
        return null
    }

    /** 띠 고르기(null이면 닫기) */
    fun setBand(a: Annot?) {
        if (bandDrag >= 0) cancelBandDrag()
        bandSel = a
        session.bandSelId = a?.id ?: -1
        host.onBandTap(this, a)
        invalidate()
    }

    // ───────────────────────── 일반 글자 선택 ─────────────────────────

    fun setTextSel(sel: TextSel?) {
        textDrag = -1
        textSel = sel
        invalidate()
        if (sel != null) showTextSelMenu() else host.textSelClear(this)
    }

    fun clearTextSel() {
        if (textSel == null && textDrag < 0) return
        textDrag = -1
        textSel = null
        host.textSelClear(this)
        invalidate()
    }

    private fun textSelRects(sel: TextSel): List<RectF> {
        val out = ArrayList<RectF>()
        val b = sel.boxes
        val s = sel.start.coerceIn(0, sel.chars.length - 1)
        val e = sel.end.coerceIn(s, sel.chars.length - 1)
        var cur: RectF? = null
        for (i in s..e) {
            if (i * 4 + 3 >= b.size) break
            val l = b[i * 4]; val t = b[i * 4 + 1]; val r = b[i * 4 + 2]; val bt = b[i * 4 + 3]
            if (l.isNaN() || r <= l || bt <= t) continue
            val c = cur
            val sameLine = c != null && abs((t + bt) * 0.5f - (c.top + c.bottom) * 0.5f) <= max(bt - t, c.height()) * 0.65f && l >= c.left - 4f
            if (sameLine && c != null) {
                c.left = min(c.left, l); c.top = min(c.top, t); c.right = max(c.right, r); c.bottom = max(c.bottom, bt)
            } else {
                cur = RectF(l, t, r, bt)
                out.add(cur)
            }
        }
        return out
    }

    private fun textSelText(sel: TextSel): String {
        val s = sel.start.coerceIn(0, sel.chars.length - 1)
        val e = sel.end.coerceIn(s, sel.chars.length - 1)
        return sel.chars.substring(s, e + 1).replace(Regex("\\s+"), " ").trim()
    }

    private fun showTextSelMenu() {
        val sel = textSel ?: return
        val rs = textSelRects(sel)
        if (rs.isEmpty()) return
        val top = rs.minByOrNull { it.top } ?: rs[0]
        val sx = screenX(sel.page, (top.left + top.right) * 0.5f)
        val sy = screenY(sel.page, top.top)
        val txt = textSelText(sel)
        if (txt.isEmpty()) return
        val marks = rs.map { LoneMark(it, false) }
        host.textSelMenu(this, sel.page, txt, marks, sx, sy)
    }

    private fun textHandlePos(sel: TextSel, which: Int): Pair<Float, Float>? {
        val b = sel.boxes
        val s = sel.start.coerceIn(0, sel.chars.length - 1)
        val e = sel.end.coerceIn(s, sel.chars.length - 1)
        val idx = if (which == 0) {
            (s..e).firstOrNull { it * 4 + 3 < b.size && !b[it * 4].isNaN() }
        } else {
            (e downTo s).firstOrNull { it * 4 + 3 < b.size && !b[it * 4].isNaN() }
        } ?: return null
        val x = if (which == 0) screenX(sel.page, b[idx * 4]) else screenX(sel.page, b[idx * 4 + 2])
        val y = screenY(sel.page, b[idx * 4 + 3]) + 6f * dp
        return Pair(x, y)
    }

    private fun nearTextHandle(sx: Float, sy: Float): Int {
        val sel = textSel ?: return -1
        val hit = 26f * dp
        for (k in 0..1) {
            val pos = textHandlePos(sel, k) ?: continue
            if (hypot(sx - pos.first, sy - pos.second) <= hit) return k
        }
        return -1
    }

    private fun dragTextHandle(sx: Float, sy: Float) {
        val sel = textSel ?: return
        val px = toPageX(sel.page, sx)
        val py = toPageY(sel.page, sy - 10f * dp)
        val b = sel.boxes
        var best = -1
        var bd = Float.MAX_VALUE
        for (i in sel.chars.indices) {
            if (i * 4 + 3 >= b.size) break
            val l = b[i * 4]; val t = b[i * 4 + 1]; val r = b[i * 4 + 2]; val bt = b[i * 4 + 3]
            if (l.isNaN() || r <= l || bt <= t) continue
            val dx = when { px < l -> l - px; px > r -> px - r; else -> 0f }
            val dy = when { py < t -> t - py; py > bt -> py - bt; else -> 0f }
            val d = dy * 2.5f + dx
            if (d < bd) { bd = d; best = i }
        }
        if (best < 0) return
        if (textDrag == 0) sel.start = min(best, sel.end)
        else if (textDrag == 1) sel.end = max(best, sel.start)
        invalidate()
    }

    private fun drawTextSel(c: Canvas) {
        val sel = textSel ?: return
        if (!visible.contains(sel.page)) return
        val rs = textSelRects(sel)
        if (rs.isEmpty()) return
        val rad = 3f * dp
        for (r in rs) {
            tmpR.set(screenX(sel.page, r.left), screenY(sel.page, r.top), screenX(sel.page, r.right), screenY(sel.page, r.bottom))
            c.drawRoundRect(tmpR, rad, rad, textSelPaint)
        }
        val hr = 7.5f * dp
        for (k in 0..1) {
            val pos = textHandlePos(sel, k) ?: continue
            c.drawCircle(pos.first, pos.second, hr, textHandleFill)
            c.drawCircle(pos.first, pos.second, hr, textHandleRing)
        }
    }

    private fun nearBandHandle(sx: Float, sy: Float): Int {
        val a = bandSel ?: return -1
        if (a.quads.isEmpty() || a.page !in visible) return -1
        val e = bandEnds(a)
        var best = -1; var bd = 26f * dp
        for (k in 0..1) {
            val d = hypot(sx - screenX(a.page, e[k * 2]), sy - screenY(a.page, e[k * 2 + 1]))
            if (d <= bd) { bd = d; best = k }
        }
        return best
    }

    private var dragRaster: Raster? = null
    /** 손잡이를 끌 때 쓸 글자 네모(글자 층이 없거나 그림과 어긋난 쪽이면 null → 쪽 그림으로) */
    private var dragGlyphs: PageGlyphs? = null
    private var dragLast = 0L
    private var dragAnchor = FloatArray(2)
    private var dragLift = 0f

    private fun startBandDrag(k: Int) {
        val a = bandSel ?: return
        bandDrag = k
        bandStart = deepCopy(a.quads)
        val pi = pages[a.page]
        dragRaster = rasterOf(a.page, RectF(0f, 0f, pi.w, pi.h))
        dragGlyphs = session.glyphsOf(a.page)?.takeIf { g ->
            if (g.isEmpty) false
            else { val ras = dragRaster; ras == null || GlyphSnap.alignedNear(g, a.quads.map { Annot.quadRect(it) }, ras) }
        }
        // 움직이지 않는 쪽 끝(그 끝 글자 안쪽 한 점)
        val f = Annot.quadRect(a.quads.first())
        val l = Annot.quadRect(a.quads.last())
        if (k == 0) {
            dragAnchor[0] = l.right - l.height() * 0.15f; dragAnchor[1] = l.centerY()
            dragLift = f.height() / 2f
        } else {
            dragAnchor[0] = f.left + f.height() * 0.15f; dragAnchor[1] = f.centerY()
            dragLift = l.height() / 2f
        }
        dragLast = 0L
        parent?.requestDisallowInterceptTouchEvent(true)
        invalidate()
    }

    private fun dragBand(sx: Float, sy: Float, last: Boolean) {
        val a = bandSel ?: return
        val r = dragRaster
        if (r == null && dragGlyphs == null) return
        val now = SystemClock.uptimeMillis()
        if (!last && now - dragLast < 30) return
        dragLast = now
        val p = a.page
        // 손잡이는 줄 아래에 있으니 손가락 자리에서 줄 가운데로 올려서 봐요
        val px = toPageX(p, sx); val py = toPageY(p, sy) - dragLift
        val ul = a.kind == Kind.UNDERLINE
        val g = dragGlyphs
        val pw = pages.getOrNull(p)?.w ?: 0f
        val rects = if (g != null) {
            if (bandDrag == 0) GlyphSnap.snapRange(g, px, py, dragAnchor[0], dragAnchor[1], ul, a.lineW, r, pw)
            else GlyphSnap.snapRange(g, dragAnchor[0], dragAnchor[1], px, py, ul, a.lineW, r, pw)
        } else if (r != null) {
            if (bandDrag == 0) TextFinder.snapRange(r, px, py, dragAnchor[0], dragAnchor[1], ul, a.lineW, pw)
            else TextFinder.snapRange(r, dragAnchor[0], dragAnchor[1], px, py, ul, a.lineW, pw)
        } else null
        if (rects.isNullOrEmpty()) return
        // 다른 앱이 그은 밑줄(선 굵기 0)은 띠 상자 아래쪽에 맞춰 그려져요
        a.quads = rects.map { Annot.quadOf(it) }.toTypedArray()
        a.rebuild()
        session.touch(p)
        invalidate()
        host.onViewport(this)
    }

    private fun finishBandDrag() {
        val a = bandSel
        val start = bandStart
        bandDrag = -1
        bandStart = null
        dragRaster = null
        dragGlyphs = null
        rbuf.px = IntArray(0)
        if (a == null || start == null) return
        val same = start.size == a.quads.size && start.indices.all { start[it].contentEquals(a.quads[it]) }
        if (same) { invalidate(); return }
        val undo = ArrayList<Op>(); val redo = ArrayList<Op>()
        undo.add(OpQuads(a.id, start)); redo.add(OpQuads(a.id, deepCopy(a.quads)))
        if (a.isAi) {
            // 사용자가 고친 AI 형광펜은 사용자 것이 돼요
            undo.add(OpAuthor(a.id, Annot.AI)); redo.add(OpAuthor(a.id, ""))
            session.applyUi(OpAuthor(a.id, ""))
        }
        session.commit(UndoEntry(undo, redo))
        invalidate()
    }

    private fun cancelBandDrag() {
        val a = bandSel
        val start = bandStart
        bandDrag = -1
        bandStart = null
        dragRaster = null
        dragGlyphs = null
        rbuf.px = IntArray(0)
        if (a != null && start != null) {
            a.quads = start
            a.rebuild()
            session.touch(a.page)
        }
        invalidate()
    }

    /** 고른 띠의 색을 바꿔요(형광펜 뜻 고르기). */
    fun recolorBand(color: Int) {
        val a = bandSel ?: return
        val undo = ArrayList<Op>(); val redo = ArrayList<Op>()
        if (a.color != color) { undo.add(OpColor(a.id, a.color)); redo.add(OpColor(a.id, color)) }
        if (a.isAi) { undo.add(OpAuthor(a.id, Annot.AI)); redo.add(OpAuthor(a.id, "")) }
        if (redo.isEmpty()) return
        for (op in redo) session.applyUi(op)
        session.commit(UndoEntry(undo, redo))
        invalidate()
    }

    fun deleteBand() {
        val a = bandSel ?: return
        session.applyUi(OpRemove(a.id))
        session.commit(UndoEntry(listOf(OpRestore(a.id)), listOf(OpRemove(a.id))))
        setBand(null)
    }

    // ───────────────────────── 메모·글상자·그림 ─────────────────────────

    private fun createNote(p: Int, x: Float, y: Float): Annot {
        val a = Annot(session.newId(), p, Kind.NOTE)
        val half = noteSize() / scale / 2f
        val size = 20f * pages[p].widthUnit
        a.rect.set(x - half, y - half, x - half + size, y - half + size)
        val st = host.style(ToolType.NOTE)
        a.color = st.color
        a.opacity = st.opacity.coerceIn(0.05f, 1f)
        a.noteName = noteShape.pdf
        a.text = ""
        session.addLocal(a)
        invalidate()
        return a
    }

    /** 메모 창을 닫을 때 */
    fun finishNote(a: Annot, text: String, isNew: Boolean) {
        if (isNew) {
            if (text.isBlank()) session.applyUi(OpRemove(a.id))
            else {
                a.text = text
                session.touch(a.page)
                session.commit(UndoEntry(listOf(OpRemove(a.id)), listOf(OpRestore(a.id))), listOf(OpAdd(a)))
            }
        } else if (text != a.text) {
            val old = a.text
            session.applyUi(OpText(a.id, text, null))
            session.commit(UndoEntry(listOf(OpText(a.id, old, null)), listOf(OpText(a.id, text, null))))
        }
        invalidate()
    }

    fun deleteNote(a: Annot, isNew: Boolean) {
        session.applyUi(OpRemove(a.id))
        if (!isNew) session.commit(UndoEntry(listOf(OpRestore(a.id)), listOf(OpRemove(a.id))))
        selection.remove(a)
        if (selection.isEmpty()) selPage = -1
        host.onSelectionChanged(this)
        invalidate()
    }

    /**
     * 글상자 글을 PDF에 넣어요. box는 열 때 정한 모습(왼쪽 위·너비·꾸미기), minH는 끈 높이(글에 맞추는 상자는 0).
     * 이미 있던 글상자는 글이 바뀌었을 때만 새로 써요(바탕·테두리 같은 꾸미기는 그대로).
     */
    fun commitText(p: Int, existing: Annot?, text: String, box: Annot, minH: Float) {
        editingId = -1
        val clean = text.replace("\r\n", "\n").trimEnd()
        val pw = pages.getOrNull(p)?.w ?: return
        if (existing == null) {
            if (clean.isBlank()) return
            val a = box.copy(session.newId(), p)
            a.text = clean
            a.rect.set(TextLayout.fit(a, pw, minH))
            session.addLocal(a)
            session.commit(UndoEntry(listOf(OpRemove(a.id)), listOf(OpRestore(a.id))), listOf(OpAdd(a)))
        } else {
            if (clean == existing.text) { session.touch(p); invalidate(); return }
            if (clean.isBlank()) {
                session.applyUi(OpRemove(existing.id))
                session.commit(UndoEntry(listOf(OpRestore(existing.id)), listOf(OpRemove(existing.id))))
                selection.remove(existing)
                if (selection.isEmpty()) selPage = -1
                host.onSelectionChanged(this)
            } else {
                val old = existing.copy()
                val nb = existing.copy()
                nb.text = clean
                nb.clearApLayout()
                nb.rect.set(TextLayout.fit(nb, pw, if (nb.autoW) 0f else existing.rect.height()))
                session.applyUi(OpBox(existing.id, nb))
                session.commit(UndoEntry(listOf(OpBox(existing.id, old)), listOf(OpBox(existing.id, nb.copy()))))
            }
        }
        invalidate()
    }

    /** 고른 글상자들에 꾸미기를 입혀요(한 번에 되돌려요). 글자 크기를 바꾸면 크기도 글에 맞춰 다시 정해요 */
    fun styleBoxes(list: List<Annot>, apply: (Annot) -> Unit) {
        val undo = ArrayList<Op>(); val redo = ArrayList<Op>()
        for (a in list) {
            if (a.kind != Kind.FREETEXT) continue
            val pw = pages.getOrNull(a.page)?.w ?: continue
            val old = a.copy()
            val nb = a.copy()
            apply(nb)
            nb.clearApLayout()
            nb.rect.set(TextLayout.fit(nb, pw, if (nb.autoW) 0f else old.rect.height()))
            session.applyUi(OpBox(a.id, nb))
            undo.add(OpBox(a.id, old)); redo.add(OpBox(a.id, nb.copy()))
        }
        if (redo.isEmpty()) return
        session.commit(UndoEntry(undo, redo))
        invalidate()
    }

    /** 고른 메모들의 색·불투명도·모양 */
    fun styleNotes(list: List<Annot>, color: Int?, opacity: Float?, shape: NoteShape?) {
        val undo = ArrayList<Op>(); val redo = ArrayList<Op>()
        for (a in list) {
            if (a.kind != Kind.NOTE) continue
            val op = OpNote(a.id, color ?: a.color, opacity ?: a.opacity, shape?.pdf ?: a.noteName)
            undo.add(OpNote(a.id, a.color, a.opacity, a.noteName))
            session.applyUi(op)
            redo.add(op)
        }
        if (redo.isEmpty()) return
        session.commit(UndoEntry(undo, redo))
        invalidate()
    }

    /** 고른 메모들을 조금 옆에 하나씩 더 만들어요(새로 만든 것을 골라 둬요) */
    fun duplicateNotes(list: List<Annot>) {
        val made = ArrayList<Annot>()
        val off = 12f * dp / scale
        for (a in list) {
            if (a.kind != Kind.NOTE) continue
            val b = a.copy(session.newId())
            b.translate(off, off)
            session.addLocal(b)
            made.add(b)
        }
        if (made.isEmpty()) return
        session.commit(UndoEntry(made.map { OpRemove(it.id) }, made.map { OpRestore(it.id) }), made.map { OpAdd(it) })
        setSelection(made[0].page, made)
    }

    /** 그림 넣기: 도구는 그대로 두고, 넣은 그림만 골라진 채로 둬요(S펜으로 바로 옮기거나 손잡이로 크기를 바꿔요). */
    fun insertImage(img: EncodedImage, bmp: Bitmap?) {
        if (pages.isEmpty()) return
        if (bandSel != null) setBand(null)
        val p = currentPage()
        val pi = pages[p]
        var w = pi.w * 0.25f
        var h = w * img.height / max(1, img.width)
        if (h > pi.h * 0.3f) { h = pi.h * 0.3f; w = h * img.width / max(1, img.height) }
        val x = pi.w - w - pi.w * 0.03f
        val visTop = max(0f, toPageY(p, 0f))
        val visBot = min(pi.h, toPageY(p, height.toFloat()))
        val cy = if (visBot > visTop) (visTop + visBot) / 2f else pi.h / 2f
        val y = (cy - h / 2f).coerceIn(0f, max(0f, pi.h - h))
        val a = Annot(session.newId(), p, Kind.STAMP)
        a.rect.set(x, y, x + w, y + h)
        a.localImage = img
        a.bitmap = bmp
        a.bitmapRequested = bmp != null
        session.addLocal(a)
        session.commit(UndoEntry(listOf(OpRemove(a.id)), listOf(OpRestore(a.id))), listOf(OpAdd(a)))
        setSelection(p, listOf(a))
    }

    fun recolorSelection(color: Int) {
        val targets = selection.filter { it.kind.colorEditable && it.color != color }
        if (targets.isEmpty()) return
        val undo = targets.map { OpColor(it.id, it.color) }
        val redo = targets.map { OpColor(it.id, color) }
        for (op in redo) session.applyUi(op)
        session.commit(UndoEntry(undo, redo))
        invalidate()
    }

    fun deleteSelection() {
        if (selection.isEmpty()) return
        val ids = selection.map { it.id }
        for (id in ids) session.applyUi(OpRemove(id))
        session.commit(UndoEntry(ids.reversed().map { OpRestore(it) }, ids.map { OpRemove(it) }))
        clearSelection()
        invalidate()
    }

    fun onToolChanged() {
        if (host.tool != ToolType.SELECT) clearSelection()
        if (bandSel != null) setBand(null)
        fingerSel = false; fingerSelReady = false
        mode = Mode.NONE
        live.clear(); lasso.clear()
        invalidate()
    }

    fun refresh() {
        invalidate()
    }
}
