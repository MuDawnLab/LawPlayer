package com.lovemyshelf.lawplayer

import android.content.Context
import android.graphics.Canvas
import android.util.TypedValue
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.max

/**
 * 답을 받는 동안 맨 아래를 따라 내려가는 스크롤(AI 채팅 화면, 판례 옆 채팅, 법리·조문 탭 아래 채팅이 함께 써요).
 *
 * - 따라가기는 보낼 때·채팅을 열 때·[새 답 ↓]를 누를 때([toEnd]) 켜고,
 *   사용자가 손가락·마우스 휠·펜·키로 위로 올리면 바로 꺼요. 맨 아래에서 몇 dp 안인지(위치)가 아니라
 *   사용자의 손 동작으로 끄므로, 조금만 올려도 그 자리에 머물러요.
 * - 꺼져 있으면 글이 와도 스크롤을 옮기지 않고 [새 답 ↓]만 보여요([pillShown]).
 *   사용자가 스스로 맨 아래까지 내려오면 다시 켜요.
 * - 손가락이 화면에 닿아 있거나, 손을 뗀 뒤 관성으로 미끄러지거나, 휠·키로 움직이는 동안에는 스크롤을 옮기지 않아요.
 *   움직임이 멈춘 뒤 따라가기가 켜져 있을 때만 맨 아래로 맞춰요.
 */
internal class ChatFollow(private val sv: ScrollView) {
    /** 맨 아래를 따라 내려가는지 */
    var following = true
        private set
    /** 지금 따라 내려갈 때인지(법리·조문 탭은 그 탭의 채팅이 답을 받는 동안만). 거짓이면 스크롤을 옮기지 않아요. */
    var active: () -> Boolean = { true }
    /** [새 답 ↓]를 보이거나 숨길 때 */
    var onPill: ((Boolean) -> Unit)? = null
    var pillShown = false
        private set

    private var touching = false
    private var moving = false
    private var self = false
    private val endSlop = LawUi.dp(sv.context, 16f)
    private val still = Runnable { moving = false; catchUp() }

    init {
        // 스크롤 칸의 크기(키보드가 열리고 닫힘)나 안의 글 높이가 바뀌면 따라가기 중일 때 맨 아래로 맞춰요
        sv.addOnLayoutChangeListener { _, _, t, _, b, _, ot, _, ob -> if (b - t != ob - ot) catchUp() }
        sv.setOnHierarchyChangeListener(object : android.view.ViewGroup.OnHierarchyChangeListener {
            override fun onChildViewAdded(parent: View?, child: View?) {
                child?.addOnLayoutChangeListener { _, _, t, _, b, _, ot, _, ob -> if (b - t != ob - ot) catchUp() }
            }
            override fun onChildViewRemoved(parent: View?, child: View?) {}
        })
    }

    /** 끝까지 내릴 수 있는 스크롤 값 */
    fun maxY(): Int {
        val c = sv.getChildAt(0) ?: return 0
        return max(0, c.height + sv.paddingTop + sv.paddingBottom - sv.height)
    }

    fun atEnd(): Boolean = sv.scrollY >= maxY() - endSlop

    /** 사용자가 스크롤을 붙잡고 있거나 움직이는 중인지 */
    fun held(): Boolean = touching || moving

    /** 따라가기를 켜고 맨 아래로(보낼 때, 채팅을 열 때, [새 답 ↓]) */
    fun toEnd() {
        following = true
        pill(false)
        catchUp()
        sv.post { catchUp() }
    }

    /** 새 글이 왔을 때: 따라가는 중이면 맨 아래로, 아니면 [새 답 ↓] */
    fun grew() {
        if (following) catchUp() else if (active()) pill(true)
    }

    /** 따라가는 중이고 사용자가 손대지 않을 때만 맨 아래로 맞춰요 */
    fun catchUp() {
        if (!following || touching || moving || !active()) return
        val y = maxY()
        if (sv.scrollY != y) {
            self = true
            try { sv.scrollTo(sv.scrollX, y) } finally { self = false }
        }
        pill(false)
    }

    /** 스크롤 칸이 받은 손가락·펜·마우스 누름(손을 떼면 관성이 멈출 때까지 기다려요) */
    fun touch(ev: MotionEvent) {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> { touching = true; sv.removeCallbacks(still) }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { touching = false; settle() }
        }
    }

    /** 휠·키처럼 손가락 없이 사용자가 움직일 때: 그 사이 생긴 스크롤을 사용자 것으로 봐요 */
    fun <T> user(fn: () -> T): T {
        moving = true
        sv.removeCallbacks(still)
        try { return fn() } finally { settle() }
    }

    private fun settle() {
        moving = true
        sv.removeCallbacks(still)
        sv.postDelayed(still, SETTLE_MS)
    }

    /** 스크롤 값이 바뀌었을 때(이 도우미가 옮긴 것은 빼요) */
    fun scrolled(y: Int, oldY: Int) {
        if (self || !(touching || moving)) return
        if (!touching) settle()  // 관성·휠로 움직이는 동안은 멈출 때까지 기다려요
        if (y < oldY) following = false
        else if (y > oldY && atEnd()) { following = true; pill(false) }
    }

    private fun pill(on: Boolean) {
        if (pillShown == on) return
        pillShown = on
        onPill?.invoke(on)
        sv.invalidate()
    }

    companion object {
        /** 마지막 스크롤 움직임 뒤 이만큼 조용하면 멈춘 것으로 봐요(밀리초) */
        const val SETTLE_MS = 90L

        /** [새 답 ↓] 모양 */
        fun pillView(ctx: Context): TextView = TextView(ctx).apply {
            LawFonts.apply(this, 600)
            text = "새 답 ↓"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(12.5f))
            setTextColor(LawUi.TEXT)
            background = LawUi.roundBg(ctx, LawUi.DOC_PAPER, ChatUi.BOX_LINE, 16f)
            val d = { v: Float -> LawUi.dp(ctx, v) }
            setPadding(d(14f), d(6f), d(14f), d(6f))
            elevation = d(3f).toFloat()
            contentDescription = "새 답 보기: 맨 아래로"
        }
    }
}

/**
 * 따라가기([ChatFollow])가 붙은 스크롤 칸. 손가락·휠·키 움직임을 도우미에게 알려요.
 * floatPill이 참이면 [새 답 ↓]를 이 칸이 직접 화면 아래 가운데에 그리고 눌림도 받아요
 * (법리·조문 탭처럼 탭 전체가 스크롤 칸이라 바깥에 단추를 띄울 자리가 없는 화면).
 */
open class FollowScrollView(ctx: Context) : ScrollView(ctx) {
    internal val follow = ChatFollow(this)
    internal var floatPill = false
    private var pillV: TextView? = null
    private var pillDown = false

    private fun pill(): TextView = pillV ?: ChatFollow.pillView(context).also { pillV = it }

    /** 그린 [새 답 ↓]의 자리(이 칸 왼쪽 위 기준, 스크롤과 상관없이) */
    private fun pillBox(): IntArray {
        val p = pill()
        p.measure(MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        p.layout(0, 0, p.measuredWidth, p.measuredHeight)
        val l = (width - p.measuredWidth) / 2
        val t = height - p.measuredHeight - LawUi.dp(context, 10f)
        return intArrayOf(l, t, l + p.measuredWidth, t + p.measuredHeight)
    }

    internal fun pillBoxForTest(): IntArray? = if (floatPill && follow.pillShown) pillBox() else null

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (floatPill && (follow.pillShown || pillDown)) {
            val b = pillBox()
            val inside = ev.x >= b[0] && ev.x <= b[2] && ev.y >= b[1] && ev.y <= b[3]
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> if (inside) { pillDown = true; return true }
                MotionEvent.ACTION_UP -> if (pillDown) { pillDown = false; if (inside) follow.toEnd(); return true }
                MotionEvent.ACTION_CANCEL -> if (pillDown) { pillDown = false; return true }
                else -> if (pillDown) return true
            }
        }
        follow.touch(ev)
        return super.dispatchTouchEvent(ev)
    }

    override fun dispatchGenericMotionEvent(ev: MotionEvent): Boolean =
        if (ev.actionMasked == MotionEvent.ACTION_SCROLL) follow.user { super.dispatchGenericMotionEvent(ev) }
        else super.dispatchGenericMotionEvent(ev)

    override fun dispatchKeyEvent(ev: KeyEvent): Boolean =
        if (ev.keyCode in NAV_KEYS) follow.user { super.dispatchKeyEvent(ev) } else super.dispatchKeyEvent(ev)

    override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) {
        super.onScrollChanged(l, t, oldl, oldt)
        follow.scrolled(t, oldt)
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        if (!floatPill || !follow.pillShown) return
        val b = pillBox()
        canvas.save()
        canvas.translate((scrollX + b[0]).toFloat(), (scrollY + b[1]).toFloat())
        pill().draw(canvas)
        canvas.restore()
    }

    private companion object {
        val NAV_KEYS = setOf(
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_PAGE_UP, KeyEvent.KEYCODE_PAGE_DOWN,
            KeyEvent.KEYCODE_MOVE_HOME, KeyEvent.KEYCODE_MOVE_END,
        )
    }
}
