package com.lovemyshelf.lawplayer

import android.animation.ValueAnimator
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.text.Spannable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextPaint
import android.text.TextWatcher
import android.text.style.ClickableSpan
import android.text.style.ForegroundColorSpan
import android.text.style.ReplacementSpan
import android.text.style.StyleSpan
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
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max
import kotlin.math.min

/**
 * 새 탭·창을 여는 길 가운데 LawNav에 없는 것. 앱 틀(MainActivity의 lawNav)이 함께 구현합니다.
 * 구현하지 않은 틀에서는 화면들이 지금 탭 안에서 같은 일을 대신합니다.
 */
interface LawNavMore {
    /** 지금 탭의 주소만 바꾸고 저장합니다(탭 이름은 그대로). */
    fun setTabHash(hash: String)
    /** 화면 v가 들어 있는 탭의 주소를 바꾸고 저장합니다. 그 탭이 앞에 있지 않아도 됩니다. */
    fun setTabHashOf(v: View, hash: String) { setTabHash(hash) }
    /** 새 AI 채팅 탭(주소 #chat?new=열쇠)을 엽니다. */
    fun openLawChatNew()
    /** 새 판례 탭("사건번호 · 이 법리만")을 열고 판례를 다 받은 뒤 그 탭의 오른쪽 판에서 '이 법리만 정리'를 합니다. */
    fun openLoneAt(no: String, text: String, ctx: String, from: String, imgKey: String)
    /** 법리 탭(#rule?t=…&no=…&c=…&f=…)을 엽니다. */
    fun openRuleAt(text: String, no: String, ctx: String, from: String, imgKey: String)
    /**
     * AI 채팅 탭을 엽니다. question이 있으면 새 채팅에서 바로 묻고, convId가 있으면 그 채팅을 엽니다.
     */
    fun openLawWindow(question: String, convId: String = "")
    /**
     * 판례 화면 위에 종이 묶음 창을 띄웁니다. onlyThis가 참이면 '이 판례만'으로 열고, 거짓이면 마지막 보기 모양 그대로 엽니다.
     * group이 0보다 크면 그 묶음을 후보 맨 위로 올려 깜빡입니다.
     */
    fun openPaperWindow(onlyThis: Boolean, group: Int)
    /** 판례 화면 위 창이 떠 있으면 닫습니다(판례를 새로 열 때). */
    fun closeLawWindow() {}

    /**
     * [파일]: 그림·PDF·글 파일을 고릅니다. 태블릿은 고르기 줄(사진 고르기·사진 찍기·파일 고르기·열린 PDF의 지금 쪽), 마우스는 파일 고르기 창.
     * 받은 그림은 data URL로, 그 밖은 붙인 파일로 돌려줍니다. 구현하지 않은 틀은 그림 고르기만 합니다.
     */
    fun pickFiles(anchor: View, cb: (imgs: List<String>, files: List<AiFiles.Att>) -> Unit) {
        (this as? LawNav)?.pickImage(false) { cb(it, emptyList()) }
    }
    /** 새 탭의 최근 PDF(최근 순): 주소, 이름, 마지막으로 본 때(ms) */
    fun recentPdfs(): List<Triple<String, String, Long>> = emptyList()
    /** 새 탭 화면 v에서 [PDF 열기]: 고른 PDF를 그 탭 자리에서 엽니다. */
    fun pickPdfHere(v: View) {}
    /** 새 탭 화면 v에서 최근 PDF 하나를 엽니다. 이미 열린 PDF면 그 탭으로 가고 새 탭은 닫습니다. */
    fun openPdfHere(v: View, uri: String) {}
    /** 새 AI 채팅 탭을 열고 질문 칸에 text를 넣습니다(보내지 않음). imgs는 붙일 그림(data URL). */
    fun askAiNewTab(text: String, imgs: List<String> = emptyList()) { openLawChatNew() }
    /** [이 법리 AI에게 질문하기]: 새 채팅 탭을 열고 고른 글을 인용으로 붙여요(보내지 않음). */
    fun askAiQuote(text: String, no: String, imgs: List<String> = emptyList()) { askAiNewTab("「$text」" + (if (no.isNotEmpty()) "($no)" else "") + "\n", imgs) }
    /** 화면 v가 들어 있는 탭의 이름을 바꿉니다. */
    fun setTabTitleOf(v: View, title: String) {}
    /** AI 채팅 탭을 엽니다(#chat?id=…, #chat?new=…, #chat?p=…). 같은 채팅을 연 탭이 있으면 그 탭으로 가요. */
    fun openChatTab(hash: String) { openLawChatNew() }
    /** 화면 except가 아닌 다른 탭이 이 주소의 채팅을 이미 보고 있으면 그 탭으로 가고 참을 돌려요 */
    fun showChatTabIfOpen(hash: String, except: View): Boolean = false
    /** 파일 고르기 창(여럿 고르기): 그림은 data URL로, 그 밖은 붙인 파일로 */
    fun pickDocs(cb: (imgs: List<String>, files: List<AiFiles.Att>) -> Unit) { (this as? LawNav)?.pickImage(false) { cb(it, emptyList()) } }
    /** 열린 PDF 탭이 있는지 */
    fun hasOpenPdf(): Boolean = false
    /** 열린 PDF의 지금 쪽(필기 포함 그림과 그 쪽 글) */
    fun pickPage(anchor: View, cb: (imgs: List<String>, files: List<AiFiles.Att>) -> Unit) {}
    /** 열린 PDF 통째로 */
    fun pickOpenPdf(anchor: View, cb: (List<AiFiles.Att>) -> Unit) {}
    /** 앱 안에 둔 PDF 사본을 PDF 탭으로 엽니다(프로젝트 파일). */
    fun openPdfCopy(name: String, file: java.io.File) {}
}

/**
 * 이 기기의 보기 상태(설정이 아닌 것): 마지막으로 본 법률 질문 대화, 대화마다 쓰던 글, 법률 질문 탭의 오른쪽 판 열림,
 * 종이 묶음 창의 열림·과목·보기 모양. 한 곳(SharedPreferences "panrye_view")에만 둡니다.
 */
object LawView {
    private var sp: SharedPreferences? = null

    private fun p(ctx: Context): SharedPreferences =
        sp ?: ctx.applicationContext.getSharedPreferences("panrye_view", Context.MODE_PRIVATE).also { sp = it }

    /** null: 한 번도 열지 않음, "": 새 대화를 시작한 뒤, 그 밖: 마지막으로 본 대화 번호 */
    fun lqConv(ctx: Context): String? = p(ctx).getString("lqConv", null)
    fun setLqConv(ctx: Context, id: String) { p(ctx).edit().also { it.putString("lqConv", id) }.apply() }

    private fun drafts(ctx: Context): JSONObject = try { JSONObject(p(ctx).getString("lqDrafts", "{}") ?: "{}") } catch (_: Throwable) { JSONObject() }
    fun draft(ctx: Context, key: String): String = if (key.isEmpty()) "" else drafts(ctx).optString(key, "")
    fun setDraft(ctx: Context, key: String, text: String, dropKey: String = "") {
        val d = drafts(ctx)
        if (dropKey.isNotEmpty()) d.remove(dropKey)
        if (key.isNotEmpty()) { if (text.isNotBlank()) d.put(key, text) else d.remove(key) }
        p(ctx).edit().also { it.putString("lqDrafts", d.toString()) }.apply()
    }

    fun lawCmp(ctx: Context): Boolean = p(ctx).getBoolean("lawCmp", false)
    fun setLawCmp(ctx: Context, on: Boolean) { p(ctx).edit().also { it.putBoolean("lawCmp", on) }.apply() }

    fun ppCur(ctx: Context): String = p(ctx).getString("ppCur", "") ?: ""
    fun setPpCur(ctx: Context, n: String) { p(ctx).edit().also { it.putString("ppCur", n) }.apply() }
    fun ppOnly(ctx: Context): Boolean = p(ctx).getBoolean("ppOnly", true)
    fun setPpOnly(ctx: Context, on: Boolean) { p(ctx).edit().also { it.putBoolean("ppOnly", on) }.apply() }
    /** 종이 묶음 창을 열어 둔 채였는지(앱을 다시 켤 때 창을 다시 띄우는 데 씀) */
    fun paperWindowOpen(ctx: Context): Boolean = p(ctx).getBoolean("pp", false)
    fun setPaperWindowOpen(ctx: Context, on: Boolean) { p(ctx).edit().also { it.putBoolean("pp", on) }.apply() }

    /** 법률 질문에 붙여 두고 아직 보내지 않은 이미지(대화마다). 앱 저장소의 파일 하나에 둡니다. */
    private fun imgFile(ctx: Context, key: String): File =
        File(File(ctx.applicationContext.filesDir, "lq-imgs"), key.replace(Regex("[^A-Za-z0-9_.-]"), "_") + ".json")
    fun imgsLoad(ctx: Context, key: String): JSONArray = try {
        val f = imgFile(ctx, key); if (f.exists()) JSONArray(f.readText(Charsets.UTF_8)) else JSONArray()
    } catch (_: Throwable) { JSONArray() }
    fun imgsSave(ctx: Context, key: String, list: JSONArray) {
        if (key.isEmpty()) return
        try {
            val f = imgFile(ctx, key)
            if (list.length() == 0) { f.delete(); return }
            f.parentFile?.mkdirs(); f.writeText(list.toString(), Charsets.UTF_8)
        } catch (_: Throwable) { }
    }
    fun imgsDrop(ctx: Context, key: String) { try { imgFile(ctx, key).delete() } catch (_: Throwable) { } }
}

/** 글 속 꾸밈(점선 밑줄·물결 밑줄)을 RtText가 그리게 표시해 두는 것 */
internal class DecoSpan(val kind: Int, val color: Int) {
    companion object { const val DOTTED = 1; const val WAVY = 2 }
}

/** 글 속 풍선말 표시: 이 자리 글에 마우스를 올리면 tip이 떠요(RtUi.attachSpanTips를 붙인 글 칸에서) */
internal class TipSpan(val tip: String)

/** 문장 안의 작은 이름표·단추 모양(둥근 바탕과 테두리). 같은 자리에 ClickableSpan을 붙이면 눌리는 단추가 됩니다. */
internal class PillSpan(
    private val fill: Int,
    private val stroke: Int,
    private val fg: Int,
    private val density: Float,
    private val scale: Float = 0.8f,
    private val bold: Boolean = true
) : ReplacementSpan() {
    private fun pad() = 7f * density
    override fun getSize(p: Paint, t: CharSequence, s: Int, e: Int, fm: Paint.FontMetricsInt?): Int {
        val old = p.textSize
        p.textSize = old * scale
        val w = p.measureText(t, s, e)
        p.textSize = old
        return (w + pad() * 2 + 4f * density).toInt()
    }

    override fun draw(c: Canvas, t: CharSequence, s: Int, e: Int, x: Float, top: Int, y: Int, bottom: Int, p: Paint) {
        val oldSize = p.textSize; val oldColor = p.color; val oldStyle = p.style; val oldBold = p.isFakeBoldText
        p.textSize = oldSize * scale
        val w = p.measureText(t, s, e)
        val r = RectF(x + 2f * density, y + p.ascent() - 2f * density, x + 2f * density + w + pad() * 2, y + p.descent() + 2f * density)
        p.style = Paint.Style.FILL; p.color = fill
        c.drawRoundRect(r, 5f * density, 5f * density, p)
        if (stroke != 0) {
            p.style = Paint.Style.STROKE; p.strokeWidth = density; p.color = stroke
            c.drawRoundRect(r, 5f * density, 5f * density, p)
        }
        p.style = Paint.Style.FILL; p.color = fg; p.isFakeBoldText = bold
        c.drawText(t, s, e, x + 2f * density + pad(), y.toFloat(), p)
        p.textSize = oldSize; p.color = oldColor; p.style = oldStyle; p.isFakeBoldText = oldBold
    }
}

/** 판례보기 글 칸: 고를 수 있고, 글 속 링크(ClickableSpan)는 눌리며, DecoSpan 밑줄을 그립니다. */
internal class RtText(ctx: Context) : TextView(ctx) {
    private val dens = resources.displayMetrics.density
    private val deco = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }

    override fun onDraw(c: Canvas) {
        super.onDraw(c)
        val sp = text as? Spanned ?: return
        val lay = layout ?: return
        val spans = sp.getSpans(0, sp.length, DecoSpan::class.java)
        if (spans.isEmpty()) return
        c.save()
        c.translate(totalPaddingLeft.toFloat(), totalPaddingTop.toFloat())
        for (s in spans) {
            val a = sp.getSpanStart(s); val b = sp.getSpanEnd(s)
            if (a < 0 || b <= a) continue
            deco.color = s.color
            deco.strokeWidth = if (s.kind == DecoSpan.WAVY) 1.2f * dens else 1.3f * dens
            deco.pathEffect = if (s.kind == DecoSpan.DOTTED) DashPathEffect(floatArrayOf(1.6f * dens, 2f * dens), 0f) else null
            val l0 = lay.getLineForOffset(a); val l1 = lay.getLineForOffset(max(a, b - 1))
            for (ln in l0..l1) {
                val ls = lay.getLineStart(ln); val le = lay.getLineEnd(ln)
                val s0 = max(a, ls); val e0 = min(b, le)
                if (e0 <= s0) continue
                val x0 = lay.getPrimaryHorizontal(s0)
                val x1 = if (e0 >= le) lay.getLineRight(ln) else lay.getPrimaryHorizontal(e0)
                val y = lay.getLineBaseline(ln) + 3f * dens
                if (s.kind == DecoSpan.WAVY) {
                    val path = Path(); var x = min(x0, x1); val end = max(x0, x1); var up = true
                    path.moveTo(x, y)
                    val step = 2.5f * dens
                    while (x < end) { val nx = min(end, x + step); path.lineTo(nx, if (up) y - 1.5f * dens else y + 0.5f * dens); up = !up; x = nx }
                    c.drawPath(path, deco)
                } else c.drawLine(min(x0, x1), y, max(x0, x1), y, deco)
            }
        }
        c.restore()
    }
}

/** 넓은 화면에서 글 줄이 너무 길어지지 않게 가운데 maxDp 폭 안에 둡니다. */
internal class CenterCol(ctx: Context, private val maxDp: Float, private val padDp: Float = 16f) : LinearLayout(ctx) {
    init { orientation = VERTICAL }
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val d = resources.displayMetrics.density
        val side = max((padDp * d).toInt(), ((w - maxDp * d) / 2f).toInt())
        if (paddingLeft != side || paddingRight != side) setPadding(side, paddingTop, side, paddingBottom)
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }
}

/**
 * 조문·법리·이 법리만 정리·법률 질문·종이 묶음 화면이 함께 쓰는 글 모양과 작은 도구.
 */
internal object RtUi {
    const val CIRC = "①②③④⑤⑥⑦⑧⑨⑩⑪⑫⑬⑭⑮⑯⑰⑱⑲⑳"
    val NUM = Regex("\\d{2,4}[가-힣]{1,3}\\d+")
    /** 답 속 사건번호(제136조, 12월3일 같은 것은 빼요) */
    val CASE_NO = Regex("(?<!\\d)(?:\\d{4}|\\d{2})(?![조항호년월일회번개명원쪽세분점])[가-힣]{1,3}\\d+")
    private val BOLD = Regex("\\*\\*(.+?)\\*\\*")
    private val AI_NAME = mapOf("claude" to "클로드", "codex" to "코덱스", "gemini" to "제미나이", "deepseek" to "딥시크",
        "grok" to "Grok (xAI)", "openrouter" to "OpenRouter", "auto" to "자동", "off" to "끔")
    val main = Handler(Looper.getMainLooper())

    /** 법제처 키가 없다는 답을 이 실행 동안 한 번이라도 받았는지 반대(처음 참) */
    @Volatile var hasOc = true

    /** 사건번호 → 법제처 판례 자료에 있는지(받은 것만) */
    val numOk = java.util.concurrent.ConcurrentHashMap<String, Boolean>()
    private val numBusy = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    /** 아직 모르는 사건번호를 법제처에서 찾아 봅니다. 하나 알게 될 때마다 done(메인 스레드). 받지 못한 것은 모르는 채로 둡니다. */
    fun checkNums(nos: Collection<String>, done: () -> Unit) {
        val want = nos.filter { it.isNotEmpty() && !numOk.containsKey(it) && numBusy.add(it) }
        if (want.isEmpty()) return
        Thread({
            for (no in want) {
                try { numOk[no] = LawApi.search(no).length() > 0 } catch (_: Throwable) { }
                numBusy.remove(no)
                main.post { done() }
            }
        }, "num-check").start()
    }

    val C_BADGE_BG = Color.parseColor("#EEF2F7"); val C_BADGE_FG = Color.parseColor("#2C3E50")
    val C_BADGE_B_BG = Color.parseColor("#E8F1FF"); val C_BADGE_B_FG = Color.parseColor("#1B4F9C")
    val C_OK = Color.parseColor("#1B7A4A"); val C_NO = Color.parseColor("#C6362F")
    val C_KEY_BG = Color.parseColor("#F4F8FF"); val C_KEY_LINE = Color.parseColor("#2B6CB0"); val C_KEY_FG = Color.parseColor("#1A2B42")
    val C_PILL_BG = Color.parseColor("#EBF3FF"); val C_PILL_FG = Color.parseColor("#1B5EC4"); val C_PILL_LINE = Color.parseColor("#C6DDFF")
    val C_QBOX_BG = Color.parseColor("#F7F8FA"); val C_QTAG_BG = Color.parseColor("#E8ECEF"); val C_QTAG_FG = Color.parseColor("#4E5968")
    val C_AUX_BG = Color.parseColor("#FAFBFD"); val C_AUX_LINE = Color.parseColor("#ECEFF4")
    val C_REQ = Color.parseColor("#1E293B")
    val C_WARN_FG = Color.parseColor("#8A4B00")
    val C_BAD = Color.parseColor("#C0392B")

    fun aiName(p: String?): String = AI_NAME[p ?: ""] ?: "AI"

    fun dp(ctx: Context, v: Float): Int = LawUi.dp(ctx, v)
    fun sp(v: Float): Float = LawUi.sp(v)

    private fun pad2(n: Int) = n.toString().padStart(2, '0')

    /** 초 단위 시각 → "2026. 1. 5. 09:03" */
    fun lqDate(t: Any?): String {
        val sec = when (t) { is Number -> t.toDouble(); null -> 0.0; else -> t.toString().toDoubleOrNull() ?: 0.0 }
        if (sec <= 0.0) return ""
        val c = Calendar.getInstance().apply { timeInMillis = (sec * 1000).toLong() }
        return "${c.get(Calendar.YEAR)}. ${c.get(Calendar.MONTH) + 1}. ${c.get(Calendar.DAY_OF_MONTH)}. ${pad2(c.get(Calendar.HOUR_OF_DAY))}:${pad2(c.get(Calendar.MINUTE))}"
    }

    fun ymdToday(): String = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date())

    fun ymdStr(y0: Any?): String {
        val y = y0?.toString() ?: ""
        if (y.length != 8) return ""
        return "${y.substring(0, 4)}. ${y.substring(4, 6).toIntOrNull() ?: 0}. ${y.substring(6).toIntOrNull() ?: 0}."
    }

    fun joName(jo0: String?): String {
        val jo = jo0 ?: ""
        if (!Regex("\\d{6}").matches(jo)) return jo
        val ui = jo.substring(4).toInt()
        return "제${jo.substring(0, 4).toInt()}조" + (if (ui != 0) "의$ui" else "")
    }

    /** '형법 제13조', '형사소송법 제312조의2 제1항' → (법 이름, 조 6자리). 못 읽으면 null. */
    fun lawRefOf(t: String?): Pair<String, String>? {
        val m = Regex("^\\s*(?:구\\s*)?(.+?)\\s*제\\s*(\\d{1,4})\\s*조(?:\\s*의\\s*(\\d{1,2}))?").find(t ?: "") ?: return null
        val name = m.groupValues[1].replace(Regex("[「」『』]"), "").trim()
        if (name.isEmpty() || name.length > 40) return null
        val jo = m.groupValues[2].toInt().toString().padStart(4, '0') + (m.groupValues[3].toIntOrNull() ?: 0).toString().padStart(2, '0')
        return Pair(name, jo)
    }

    fun shortTxt(t: String?, n: Int): String {
        val s = (t ?: "").replace(Regex("\\s+"), " ").trim()
        return if (s.length > n) s.substring(0, n) + "…" else s
    }

    /** 고른 글 → 짧은 열쇠. 판례보기와 같은 값이 나와 저장한 '이 법리만 정리'를 같이 씁니다. */
    fun fnv(s: String): String = LawPrompts.fnv(s)

    /** 받침이 있으면 a, 없으면 b(숫자는 읽는 소리로) */
    fun josaOf(w: String, a: String, b: String): String {
        if (w.isEmpty()) return b
        val ch = w.last()
        val yes = if (ch.isDigit()) "013678".indexOf(ch) >= 0 else (ch.code - 0xAC00).let { it in 0 until 11172 && it % 28 > 0 }
        return if (yes) a else b
    }

    /** 배열이면 비지 않은 값만, 아니면 빈 목록 */
    fun list(x: Any?): List<Any> {
        val a = x as? JSONArray ?: return emptyList()
        val out = ArrayList<Any>()
        for (i in 0 until a.length()) {
            val v = a.opt(i)
            if (v == null || v == JSONObject.NULL) continue
            if (v is JSONObject || v.toString().isNotBlank()) out.add(v)
        }
        return out
    }

    fun str(o: JSONObject?, k: String): String {
        val v = o?.opt(k) ?: return ""
        return if (v == JSONObject.NULL) "" else v.toString()
    }

    // ───────── 글 꾸밈 ─────────

    /** 눌리는 글(사건번호·조문). 색만 바꾸고 밑줄은 DecoSpan으로 그립니다. */
    fun click(color: Int, onTap: () -> Unit): ClickableSpan = object : ClickableSpan() {
        override fun onClick(widget: View) { onTap() }
        override fun updateDrawState(ds: TextPaint) { ds.color = color; ds.isUnderlineText = false }
    }

    /** AI가 쓴 한 줄: 당사자 글자 모양, **굵게**, 사건번호(누르면 새 판례 탭) */
    fun aiLine(t0: String?, nav: LawNav?): SpannableStringBuilder {
        val s = LawSet.formatPartyText(t0 ?: "").trim()
        val sb = SpannableStringBuilder()
        var at = 0
        for (m in BOLD.findAll(s)) {
            sb.append(s, at, m.range.first)
            val st = sb.length
            sb.append(m.groupValues[1])
            sb.setSpan(StyleSpan(Typeface.BOLD), st, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            at = m.range.last + 1
        }
        sb.append(s.substring(at))
        if (nav != null) linkNums(sb, nav, NUM)
        return sb
    }

    fun linkNums(sb: SpannableStringBuilder, nav: LawNav, re: Regex = NUM, bad: (String) -> Boolean = { false }) {
        val txt = sb.toString()
        for (m in re.findAll(txt)) {
            val no = m.value.replace(Regex("\\s"), "")
            val a = m.range.first; val b = m.range.last + 1
            if (sb.getSpans(a, b, ClickableSpan::class.java).isNotEmpty()) continue
            if (bad(no)) {
                sb.setSpan(ForegroundColorSpan(C_BAD), a, b, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                sb.setSpan(DecoSpan(DecoSpan.WAVY, C_BAD), a, b, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                continue
            }
            sb.setSpan(click(LawUi.ACCENT) { nav.openCase(no, "", true) }, a, b, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            sb.setSpan(DecoSpan(DecoSpan.DOTTED, LawUi.ACCENT), a, b, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }

    /** ○는 초록, ×는 빨강 굵게 */
    fun sym(sb: SpannableStringBuilder): SpannableStringBuilder {
        for (i in sb.indices) {
            val c = sb[i]
            if (c == '○' || c == '×') {
                sb.setSpan(ForegroundColorSpan(if (c == '○') C_OK else C_NO), i, i + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                sb.setSpan(StyleSpan(Typeface.BOLD), i, i + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
        return sb
    }

    /** 문장 안의 이름표(딱지) */
    fun badge(ctx: Context, sb: SpannableStringBuilder, label: String, fill: Int, fg: Int, stroke: Int = 0, onTap: (() -> Unit)? = null) {
        val a = sb.length
        sb.append(label)
        sb.setSpan(PillSpan(fill, stroke, fg, ctx.resources.displayMetrics.density), a, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        if (onTap != null) sb.setSpan(click(fg, onTap), a, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }

    /** 문장 안의 단추 */
    fun inlineBtn(ctx: Context, sb: SpannableStringBuilder, label: String, onTap: () -> Unit) {
        val a = sb.length
        sb.append(label)
        sb.setSpan(PillSpan(LawUi.DOC_PAPER, LawUi.STRONG_LINE, LawUi.TEXT, ctx.resources.displayMetrics.density, 0.9f, false), a, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        sb.setSpan(click(LawUi.TEXT, onTap), a, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }

    // ───────── 칸 ─────────

    fun lp(top: Float = 0f, bottom: Float = 0f, ctx: Context): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(ctx, top); bottomMargin = dp(ctx, bottom)
        }

    fun text(ctx: Context, t: CharSequence, sizeSp: Float = 15f, color: Int = LawUi.TEXT, weight: Int = 400, line: Float = 1.45f, select: Boolean = true): RtText =
        RtText(ctx).apply {
            LawFonts.apply(this, weight)
            text = t
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(sizeSp))
            setTextColor(color)
            setLineSpacing(0f, line)
            if (select) setTextIsSelectable(true)
            LawUi.attachSafeLinkTap(this)
        }

    fun h1(ctx: Context, t: String): TextView = text(ctx, t, 19f, LawUi.TEXT, 700, 1.25f).apply {
        layoutParams = lp(6f, 4f, ctx)
    }

    /** 칸 이름: 굵게, 아래에 줄 */
    fun h2(ctx: Context, t: String, note: String = ""): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        val sb = SpannableStringBuilder(t)
        if (note.isNotEmpty()) {
            val a = sb.length
            sb.append("  ").append(note)
            sb.setSpan(android.text.style.RelativeSizeSpan(11.5f / 15f), a, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            sb.setSpan(ForegroundColorSpan(LawUi.SUBTLE), a, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        addView(text(ctx, sb, 15f, LawUi.TEXT, 700, 1.2f, false))
        addView(View(ctx).apply { setBackgroundColor(LawUi.LINE) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1).apply { topMargin = dp(ctx, 3f) })
        layoutParams = lp(18f, 6f, ctx)
    }

    /** 오른쪽 판 안의 칸 이름(작고 흐리게) */
    fun h2s(ctx: Context, t: String, note: String = ""): TextView {
        val sb = SpannableStringBuilder(t)
        if (note.isNotEmpty()) {
            val a = sb.length
            sb.append("  ").append(note)
            sb.setSpan(android.text.style.RelativeSizeSpan(11.5f / 13f), a, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            sb.setSpan(StyleSpan(Typeface.NORMAL), a, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        return text(ctx, sb, 13f, LawUi.SUBTLE, 600, 1.2f, false).apply { layoutParams = lp(14f, 5f, ctx) }
    }

    fun empty(ctx: Context, t: CharSequence, sizeSp: Float = 15f): RtText = text(ctx, t, sizeSp, LawUi.SUBTLE).apply { layoutParams = lp(4f, 8f, ctx) }

    fun whenLine(ctx: Context, t: CharSequence, sizeSp: Float = 12.5f): RtText = text(ctx, t, sizeSp, LawUi.SUBTLE, 400, 1.3f).apply { layoutParams = lp(8f, 3f, ctx) }

    fun box(ctx: Context, fill: Int, stroke: Int, radius: Float = 10f, padH: Float = 14f, padV: Float = 10f): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        background = LawUi.roundBg(ctx, fill, stroke, radius)
        setPadding(dp(ctx, padH), dp(ctx, padV), dp(ctx, padH), dp(ctx, padV))
    }

    /** 조문 글 상자 */
    fun artBox(ctx: Context, t: String): LinearLayout = box(ctx, LawUi.DOC_PAPER, LawUi.LINE).apply {
        addView(text(ctx, t, 15f))
        layoutParams = lp(0f, 4f, ctx)
    }

    /** 단추 바탕: 평소에는 바탕·테두리 없이, on이면 흰 바탕과 진한 테두리, 누르는 동안은 회색 */
    fun btnBg(ctx: Context, on: Boolean, fill: Int = Color.TRANSPARENT, stroke: Int = 0): android.graphics.drawable.StateListDrawable =
        android.graphics.drawable.StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), LawUi.roundBg(ctx, LawUi.RAISED, if (on) LawUi.STRONG_LINE else stroke, 6f))
            addState(intArrayOf(), if (on) LawUi.roundBg(ctx, LawUi.DOC_PAPER, LawUi.STRONG_LINE, 6f) else LawUi.roundBg(ctx, fill, stroke, 6f))
        }

    /** 단추: 평소에는 글자만, on이면 흰 바탕과 진한 테두리 */
    fun btn(ctx: Context, label: String, on: Boolean = false, tip: String = "", sizeSp: Float = 13f, onClick: (() -> Unit)? = null): TextView = TextView(ctx).apply {
        LawFonts.apply(this, 500)
        text = label
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(sizeSp))
        setTextColor(LawUi.TEXT)
        gravity = Gravity.CENTER
        minHeight = dp(ctx, 34f)
        setPadding(dp(ctx, 9f), dp(ctx, 4f), dp(ctx, 9f), dp(ctx, 4f))
        background = btnBg(ctx, on)
        if (tip.isNotEmpty()) tooltipText = tip
        if (onClick != null) setOnClickListener { onClick() }
    }

    /** 흰 바탕·옅은 테두리 단추(종이 묶음의 단추, [다시 만들기] 같은 것) */
    fun wbtn(ctx: Context, label: String, tip: String = "", sizeSp: Float = 12.5f, color: Int = LawUi.SUBTLE, onClick: (() -> Unit)? = null): TextView =
        btn(ctx, label, false, tip, sizeSp, onClick).apply {
            setTextColor(color)
            background = btnBg(ctx, false, LawUi.DOC_PAPER, LawUi.LINE)
            setPadding(dp(ctx, 12f), dp(ctx, 4f), dp(ctx, 12f), dp(ctx, 4f))
            minHeight = dp(ctx, 36f)
        }

    fun setOn(ctx: Context, b: TextView, on: Boolean) { b.background = btnBg(ctx, on) }

    fun setEnabledLook(b: View, en: Boolean) { b.isEnabled = en; b.alpha = if (en) 1f else 0.4f }

    /** 왼쪽 굵은 파란 줄 강조 상자(∴, 핵심:) */
    fun keyBox(ctx: Context, sb: CharSequence): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        background = GradientDrawable().apply {
            setColor(C_KEY_BG)
            val r = dp(ctx, 8f).toFloat()
            cornerRadii = floatArrayOf(0f, 0f, r, r, r, r, 0f, 0f)
        }
        addView(View(ctx).apply { setBackgroundColor(C_KEY_LINE) }, LinearLayout.LayoutParams(dp(ctx, 3.5f), ViewGroup.LayoutParams.MATCH_PARENT))
        addView(text(ctx, sb, 15f, C_KEY_FG, 600, 1.4f).apply {
            setPadding(dp(ctx, 13f), dp(ctx, 10f), dp(ctx, 13f), dp(ctx, 10f))
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        layoutParams = lp(10f, 10f, ctx)
    }

    /** 회색 원문 상자(이름표 + 글) */
    fun qBox(ctx: Context, tag: String, body: CharSequence, bodySp: Float = 14.5f): LinearLayout = box(ctx, C_QBOX_BG, LawUi.LINE, 10f, 14f, 12f).apply {
        addView(tagView(ctx, tag), LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(ctx, 6f) })
        addView(text(ctx, body, bodySp, LawUi.TEXT, 400, 1.5f))
        layoutParams = lp(10f, 14f, ctx)
    }

    fun tagView(ctx: Context, t: String): TextView = TextView(ctx).apply {
        LawFonts.apply(this, 700)
        text = t
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(11.5f))
        setTextColor(C_QTAG_FG)
        background = LawUi.roundBg(ctx, C_QTAG_BG, 0, 5f)
        setPadding(dp(ctx, 7f), dp(ctx, 1f), dp(ctx, 7f), dp(ctx, 1f))
    }

    /** 흰 카드(머리 + 몸통) */
    fun card(ctx: Context): LinearLayout = box(ctx, LawUi.DOC_PAPER, LawUi.LINE, 10f, 13f, 11f)

    /** 접는 칸(▸). 누르면 펼쳐져요. */
    fun details(ctx: Context, title: String, open: Boolean, titleSp: Float = 13f, onToggle: ((Boolean) -> Unit)? = null): Pair<LinearLayout, LinearLayout> {
        val wrap = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val body = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; visibility = if (open) View.VISIBLE else View.GONE }
        val head = TextView(ctx).apply {
            LawFonts.apply(this, 600)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(titleSp))
            setTextColor(LawUi.SUBTLE)
            minHeight = dp(ctx, 30f)
            gravity = Gravity.CENTER_VERTICAL
            text = (if (open) "▾ " else "▸ ") + title
        }
        head.setOnClickListener {
            val now = body.visibility != View.VISIBLE
            body.visibility = if (now) View.VISIBLE else View.GONE
            head.text = (if (now) "▾ " else "▸ ") + title
            onToggle?.invoke(now)
        }
        wrap.addView(head)
        wrap.addView(body)
        return Pair(wrap, body)
    }

    /** 법제처 키가 없을 때 띠 */
    fun noOcBanner(ctx: Context, nav: LawNav): View = LawFlowLayout(ctx, 10f, 6f).apply {
        background = LawUi.roundBg(ctx, Color.parseColor("#FFF8E8"), Color.parseColor("#E8C77B"), 10f)
        setPadding(dp(ctx, 12f), dp(ctx, 8f), dp(ctx, 12f), dp(ctx, 8f))
        addView(text(ctx, "법제처 키가 없어 AI 웹 검색으로 찾은 내용이에요. 법제처 키를 넣으면 국가법령정보센터 원문을 바로 받아 와 더 정확하고 AI 사용량도 줄어들어요",
            13f, Color.parseColor("#5C4200"), 400, 1.4f, false))
        addView(TextView(ctx).apply {
            LawFonts.apply(this, 600)
            text = "키 넣기"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(13f))
            setTextColor(Color.parseColor("#5C4200"))
            gravity = Gravity.CENTER
            minHeight = dp(ctx, 32f)
            setPadding(dp(ctx, 10f), dp(ctx, 4f), dp(ctx, 10f), dp(ctx, 4f))
            background = LawUi.roundBg(ctx, LawUi.DOC_PAPER, Color.parseColor("#D8B25C"), 7f)
            setOnClickListener { nav.openSettings("keys") }
        })
        layoutParams = lp(0f, 12f, ctx)
    }

    /** 맨 아래 출처·쓴 AI 줄과 [다시 묻기] */
    fun cite(ctx: Context, t: String, btnLabel: String = "", tip: String = "", onTap: (() -> Unit)? = null): View {
        if (btnLabel.isEmpty()) return text(ctx, t, 12f, LawUi.SUBTLE, 400, 1.35f).apply { layoutParams = lp(14f, 0f, ctx) }
        return LawFlowLayout(ctx, 6f, 4f).apply {
            addView(text(ctx, t, 12f, LawUi.SUBTLE, 400, 1.35f))
            addView(btn(ctx, btnLabel, false, tip, 12f, onTap))
            layoutParams = lp(14f, 0f, ctx)
        }
    }

    /** 바깥 굴러가는 칸(ScrollView)에서 v가 보이게 굴립니다. center면 가운데로. */
    fun scrollTo(v: View, center: Boolean) {
        var p = v.parent
        var y = v.top
        while (p is View && p !is ScrollView) { y += p.top; p = p.parent }
        val sv = p as? ScrollView ?: return
        val target = if (center) y - (sv.height - v.height) / 2 else y
        sv.smoothScrollTo(0, max(0, target))
    }

    /** 카드 테두리를 1.6초 파랗게 하고, 그동안 카드 바깥에 2dp 연파랑 고리를 둘러요(고리는 부모 칸 위에 덧그려요) */
    fun flashRing(ctx: Context, v: View, fill: Int = LawUi.DOC_PAPER, stroke: Int = LawUi.LINE, ms: Long = 1600) {
        v.background = LawUi.roundBg(ctx, fill, LawUi.ACCENT, 10f)
        val par = v.parent as? ViewGroup
        val w = dp(ctx, 2f)
        val ring = if (par == null) null else GradientDrawable().apply {
            setColor(Color.TRANSPARENT)
            cornerRadius = dp(ctx, 11f).toFloat()
            setStroke(w, Color.parseColor("#CFE0FB"))
            setBounds(v.left - w, v.top - w, v.right + w, v.bottom + w)
        }.also { par.overlay.add(it) }
        v.postDelayed({
            v.background = LawUi.roundBg(ctx, fill, stroke, 10f)
            if (ring != null) par?.overlay?.remove(ring)
        }, ms)
    }

    // ───────── 글 속 풍선말 ─────────

    /** 글 속 자리 [a, b)에 마우스를 올리면 tip이 뜨게 표시해요(그 글 칸에 attachSpanTips를 붙여야 떠요). */
    fun tipSpan(sb: SpannableStringBuilder, a: Int, b: Int, tip: String) {
        if (b > a && tip.isNotEmpty()) sb.setSpan(TipSpan(tip), a, b, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }

    /** 글 칸 안 (x, y) 자리 글자에 걸린 TipSpan 글(여럿이면 가장 짧은 구간). 글자 밖이면 null */
    private fun tipAt(tv: TextView, x: Float, y: Float): String? {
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
        return sp.getSpans(ch, ch + 1, TipSpan::class.java)
            .filter { sp.getSpanStart(it) <= ch && ch < sp.getSpanEnd(it) }
            .minByOrNull { sp.getSpanEnd(it) - sp.getSpanStart(it) }?.tip
    }

    /** 마우스 자리 옆의 작은 풍선 창(흰 바탕·회색 테두리) */
    private fun showTipWin(anchor: View, t: String, x: Float, y: Float): android.widget.PopupWindow? {
        if (!anchor.isAttachedToWindow) return null
        val ctx = anchor.context
        val d = ctx.resources.displayMetrics.density
        val tv = TextView(ctx).apply {
            text = t
            textSize = 12f
            setTextColor(LawUi.TEXT)
            maxWidth = (320f * d).toInt()
            setPadding((8f * d).toInt(), (4f * d).toInt(), (8f * d).toInt(), (4f * d).toInt())
            background = GradientDrawable().apply { setColor(Color.WHITE); cornerRadius = 4f * d; setStroke(max(1, d.toInt()), LawUi.STRONG_LINE) }
        }
        val root = anchor.rootView
        val vw = root.width.takeIf { it > 0 } ?: ctx.resources.displayMetrics.widthPixels
        val vh = root.height.takeIf { it > 0 } ?: ctx.resources.displayMetrics.heightPixels
        tv.measure(View.MeasureSpec.makeMeasureSpec(vw, View.MeasureSpec.AT_MOST), View.MeasureSpec.makeMeasureSpec(vh, View.MeasureSpec.AT_MOST))
        val pw = android.widget.PopupWindow(tv, tv.measuredWidth, tv.measuredHeight, false)
        pw.isTouchable = false
        val loc = IntArray(2)
        anchor.getLocationInWindow(loc)
        val px = (loc[0] + x + 12f * d).toInt().coerceIn(0, max(0, vw - tv.measuredWidth - 4))
        var py = (loc[1] + y + 20f * d).toInt()
        if (py + tv.measuredHeight > vh) py = (loc[1] + y - tv.measuredHeight - 8f * d).toInt()
        return try { pw.showAtLocation(anchor, Gravity.NO_GRAVITY, px, py); pw } catch (_: Throwable) { null }
    }

    /** 이미 풍선말을 붙인 글 칸(두 번 붙이지 않게) */
    private val tipWired = java.util.WeakHashMap<TextView, Boolean>()

    /**
     * 글 칸에 마우스를 올리면 그 자리 TipSpan의 풍선말을 띄워요. 글 칸에 자기 풍선말이 있으면 그 글을 잠시 TipSpan 글로 바꾸고,
     * 없으면 작은 풍선 창을 띄우며 그동안 바깥 칸들의 풍선말은 잠시 꺼 두어요(안쪽 풍선말 하나만 보이게).
     * 글 칸 자신의 풍선말은 비우지 않아요(마우스가 머무는 칸의 풍선말을 비우면 기기에서 오류가 날 수 있어서).
     * 글 칸의 마우스 올림 처리(setOnHoverListener)를 이 처리로 바꿔요.
     */
    fun attachSpanTips(tv: TextView) {
        if (tipWired.put(tv, true) != null) return
        var cur: String? = null
        var win: android.widget.PopupWindow? = null
        var run: Runnable? = null
        var own: CharSequence? = null
        val muted = ArrayList<Pair<View, CharSequence>>()
        fun clear() {
            run?.let { tv.removeCallbacks(it) }
            run = null
            try { win?.dismiss() } catch (_: Throwable) {}
            win = null
            own?.let { tv.tooltipText = it }
            own = null
            for ((v, t) in muted) v.tooltipText = t
            muted.clear()
            cur = null
        }
        tv.setOnHoverListener { _, ev ->
            val t = if (ev.actionMasked == MotionEvent.ACTION_HOVER_EXIT) null else tipAt(tv, ev.x, ev.y)
            if (t != cur) {
                clear()
                if (t != null) {
                    cur = t
                    val o = tv.tooltipText
                    if (!o.isNullOrEmpty()) { own = o; tv.tooltipText = t }
                    else {
                        var p = tv.parent
                        while (p is View) {
                            val pt = p.tooltipText
                            if (!pt.isNullOrEmpty()) { muted.add(p to pt); p.tooltipText = null }
                            p = p.parent
                        }
                        val x = ev.x
                        val y = ev.y
                        val r = Runnable { run = null; win = showTipWin(tv, t, x, y) }
                        run = r
                        tv.postDelayed(r, 600)
                    }
                }
            }
            false
        }
        tv.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {}
            override fun onViewDetachedFromWindow(v: View) { clear() }
        })
    }

    /** 뒤에서 받은 답: 바로 온 답이면 그대로, 일이면 끝날 때까지 기다려 메인 스레드에서 done. */
    fun settle(res: JSONObject, alive: () -> Boolean, done: (JSONObject) -> Unit, fail: (String) -> Unit) {
        if (res.optString("state") == "running" && res.has("job")) {
            LawApi.pollJob(res.optString("job"), alive, done, fail)
        } else if (res.optString("state") == "error") {
            main.post { if (alive()) fail(LawUi.friendlyError(raw = res.optString("error"))) }
        } else main.post { if (alive()) done(res) }
    }
}

/**
 * 조문 탭·법리 탭이 함께 쓰는 AI 글 모양: 줄마다 딱지·∴ 강조 상자·[법리 원문] 상자, 판례 카드, 맨 아래 접힌 보조 칸.
 */
internal object RtTab {
    private val AUX_RE = Regex("^\\[?(판결 이유의 법리 적용 원문|검토|참고사항)\\]?\\s*:?\\s*(.*)$")
    private val QUOTE_RE = Regex("^\\[법리 원문\\]\\s*:?\\s*(.*)$")
    private val BADGE_RE = Regex("^(의의|원칙|예외|요건|효과|이유|취지/예외|취지|핵심|결론|연혁|개정|입법취지)\\s*[:：]\\s*(.+)$")
    private val KEY_RE = Regex("^(∴|핵심\\s*[:：])")
    val NOT_WRITTEN = "AI가 적지 않았어요."

    class Aux(val title: String, val lines: MutableList<String> = ArrayList())

    /** "판결 이유의 법리 적용 원문·검토·참고사항" 줄부터는 aux로 모으고, 나머지는 줄마다 그려요 */
    fun explain(ctx: Context, nav: LawNav, lines: Any?, auxOut: MutableList<Aux>): View {
        val list = RtUi.list(lines)
        if (list.isEmpty()) return RtUi.empty(ctx, NOT_WRITTEN)
        var curAux: Aux? = null
        val box = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; layoutParams = RtUi.lp(8f, 12f, ctx) }
        for (raw in list) {
            val s = raw.toString().trim()
            if (s.isEmpty()) continue
            val am = AUX_RE.find(s)
            if (am != null) {
                val a = Aux(am.groupValues[1]); if (am.groupValues[2].trim().isNotEmpty()) a.lines.add(am.groupValues[2].trim())
                auxOut.add(a); curAux = a; continue
            }
            if (curAux != null) { curAux.lines.add(s); continue }
            val qm = QUOTE_RE.find(s)
            if (qm != null) { box.addView(RtUi.qBox(ctx, "법리 원문", RtUi.aiLine(qm.groupValues[1], nav)).apply { layoutParams = RtUi.lp(4f, 4f, ctx) }); continue }
            if (KEY_RE.containsMatchIn(s)) { box.addView(RtUi.keyBox(ctx, RtUi.sym(RtUi.aiLine(s, nav))).apply { layoutParams = RtUi.lp(2f, 2f, ctx) }); continue }
            val bm = BADGE_RE.find(s)
            val sb = SpannableStringBuilder()
            if (bm != null) {
                RtUi.badge(ctx, sb, bm.groupValues[1], RtUi.C_BADGE_BG, RtUi.C_BADGE_FG)
                sb.append(" ")
                sb.append(RtUi.sym(RtUi.aiLine(bm.groupValues[2], nav)))
            } else sb.append(RtUi.sym(RtUi.aiLine(s, nav)))
            box.addView(RtUi.text(ctx, sb, 15f, LawUi.TEXT, 400, 1.5f).apply { layoutParams = RtUi.lp(0f, 8f, ctx) })
        }
        return if (box.childCount > 0) box else RtUi.empty(ctx, NOT_WRITTEN)
    }

    /** 판례 카드: 판례 번호 알약(누르면 새 판례 탭)과 요점 */
    fun cases(ctx: Context, nav: LawNav, cs: Any?): View {
        val list = RtUi.list(cs)
        val box = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; layoutParams = RtUi.lp(8f, 12f, ctx) }
        for (c in list) {
            val o = c as? JSONObject
            val no = RtUi.str(o, "no").replace(Regex("\\s"), "")
            val card = RtUi.card(ctx).apply { layoutParams = RtUi.lp(0f, 9f, ctx) }
            if (no.isNotEmpty()) {
                val sb = SpannableStringBuilder()
                RtUi.badge(ctx, sb, no, RtUi.C_PILL_BG, RtUi.C_PILL_FG, RtUi.C_PILL_LINE) { nav.openCase(no, "", true) }
                card.addView(RtUi.text(ctx, sb, 15f, LawUi.TEXT, 700, 1.3f, false).apply { layoutParams = RtUi.lp(0f, 5f, ctx) })
            }
            card.addView(RtUi.text(ctx, RtUi.sym(RtUi.aiLine(RtUi.str(o, "point"), nav)), 14f, LawUi.TEXT, 400, 1.45f))
            box.addView(card)
        }
        return if (box.childCount > 0) box else RtUi.empty(ctx, NOT_WRITTEN)
    }

    /** 맨 아래 접힌 칸(▸)들 */
    fun aux(ctx: Context, nav: LawNav, aux: List<Aux>, into: LinearLayout) {
        for (a in aux) {
            if (a.lines.isEmpty()) continue
            val (wrap, body) = RtUi.details(ctx, a.title, false, 13f)
            wrap.background = LawUi.roundBg(ctx, RtUi.C_AUX_BG, LawUi.LINE, 9f)
            wrap.setPadding(RtUi.dp(ctx, 12f), RtUi.dp(ctx, 4f), RtUi.dp(ctx, 12f), RtUi.dp(ctx, 7f))
            val sb = SpannableStringBuilder()
            a.lines.forEachIndexed { i, x -> if (i > 0) sb.append("\n"); sb.append(RtUi.sym(RtUi.aiLine(x, nav))) }
            body.addView(View(ctx).apply { setBackgroundColor(RtUi.C_AUX_LINE) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1).apply { topMargin = RtUi.dp(ctx, 4f); bottomMargin = RtUi.dp(ctx, 8f) })
            body.addView(RtUi.text(ctx, sb, 13.5f, LawUi.TEXT, 400, 1.45f))
            into.addView(wrap, RtUi.lp(10f, 10f, ctx))
        }
    }

    /** AI 답을 기다리는 동안·못 받았을 때·AI가 꺼졌을 때·그 밖([AI에게 묻기]) */
    fun wait(ctx: Context, state: String, err: String, ask: () -> Unit): View {
        val sb = SpannableStringBuilder()
        when (state) {
            "loading" -> sb.append("AI가 쓰는 중이에요. 다 쓰면 여기에 나와요.")
            "error" -> { sb.append("AI가 답하지 못했어요: ").append(err).append(" "); RtUi.inlineBtn(ctx, sb, "다시 묻기", ask) }
            "off" -> { sb.append("AI가 꺼져 있어요. 위의 [AI]에서 답할 AI를 고른 뒤 "); RtUi.inlineBtn(ctx, sb, "AI에게 묻기", ask); sb.append("를 눌러 주세요.") }
            else -> RtUi.inlineBtn(ctx, sb, "AI에게 묻기", ask)
        }
        return RtUi.empty(ctx, sb)
    }

    fun who(ai: JSONObject?): String {
        val p = RtUi.str(ai, "provider"); val m = RtUi.str(ai, "model"); val at = ai?.opt("at")
        return RtUi.aiName(p) + (if (m.isNotEmpty()) " ($m)" else "") + RtUi.lqDate(at).let { if (it.isNotEmpty()) " · $it" else "" }
    }
}

/** 조문 탭·법리 탭의 바탕: 흰 바탕에 가운데 900dp 폭, AI 답은 탭을 열면 바로 물어요(저장한 답이 있으면 그것). */
abstract class RtTabView(ctx: Context, protected val nav: LawNav) : FollowScrollView(ctx), LawDestroyable {
    protected val alive = AtomicBoolean(true)
    internal val col = CenterCol(ctx, 900f)
    protected var ai: JSONObject? = null
    protected var state = ""
    protected var err = ""
    private val setListener: () -> Unit = { render() }

    init {
        LawFonts.init(ctx)
        setBackgroundColor(LawUi.DOC_PAPER)
        col.setPadding(col.paddingLeft, RtUi.dp(ctx, 12f), col.paddingRight, RtUi.dp(ctx, 40f))
        // 맨 아래 채팅이 답을 받을 때만 따라 내려가요(그 밖에는 읽던 자리 그대로). [새 답 ↓]는 이 탭이 직접 그려요.
        follow.active = { false }
        floatPill = true
        addView(col, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        LawSet.addListener(setListener)
    }

    override fun destroy() {
        alive.set(false)
        LawSet.removeListener(setListener)
        chatPane?.destroy()
    }

    internal fun isAliveForTest(): Boolean = alive.get()
    internal fun stateForTest(): String = state

    // ── 맨 아래 AI 채팅: 이 탭의 글과 AI 설명을 앞 내용으로 삼아 이어 물어요 ──
    private var chatPane: ChatPane? = null
    private var chatKey = ""
    /** 이 탭의 채팅 자리: key(이 탭을 가리키는 값), text(원문), no(사건번호). null이면 채팅 칸을 두지 않아요. */
    protected open fun chatCtx(): JSONObject? = null
    /** 보낼 때 함께 줄 이 탭의 글과 AI 설명 */
    protected open fun chatMaterial(): String = ""

    /** render() 맨 끝에서 불러요. 채팅 칸은 다시 그려도 같은 것을 붙여 입력 중인 글을 지켜요. */
    protected fun addChat() {
        if (AppEdition.isPublic || !LawSet.isAiEnabled()) return
        val c = chatCtx() ?: return
        val p = chatPane ?: ChatPane(context, nav, "rule", false).also { pane ->
            chatPane = pane
            pane.material = { chatMaterial() }
            // 탭 전체가 스크롤 칸이라 따라가기는 이 탭이 해요: 보내면 켜고, 위로 올리면 끄고, 이 채팅이 답을 받는 동안만 따라가요
            follow.active = { Chats.running(pane.chatId()) != null }
            pane.onSent = { follow.toEnd() }
            pane.onTick = { follow.grew() }
            pane.onChanged = { follow.catchUp() }
        }
        val k = c.optString("key")
        if (k != chatKey) { chatKey = k; p.bindTo(c) }
        (p.parent as? ViewGroup)?.removeView(p)
        col.addView(LawUi.divider(context), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1).apply { topMargin = RtUi.dp(context, 22f); bottomMargin = RtUi.dp(context, 10f) })
        col.addView(p, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    internal fun chatPaneForTest(): ChatPane? = chatPane

    protected abstract fun body(on: Boolean): JSONObject
    abstract fun render()

    protected val ok: Boolean get() = ai != null && state != "loading"

    /** force: [다시 묻기]·[AI에게 묻기](답이 있으면 저장한 답 대신 새로). AI가 꺼져 있으면 저장한 답만 찾아요. */
    fun ask(force: Boolean) {
        if (state == "loading") return
        val on = LawSet.isAiEnabled()
        val b = body(on)
        b.put("provider", LawSet.effectiveProvider()).put("models", LawSet.aiModelsJson()).put("par", max(0, LawSet.par))
            .put("run", on).put("force", force && on)
        state = "loading"; err = ""
        render()
        Thread({
            try {
                val res = LawApi.tabAi(b)
                RtUi.settle(res, { alive.get() }, { j ->
                    LawUi.notifySwitchNote(nav, j)
                    if (j.optString("status") == "ok") { ai = j; state = "ok" } else state = if (on) "" else "off"
                    render()
                }, { e -> state = "error"; err = e; render() })
            } catch (e: Throwable) {
                RtUi.main.post { if (alive.get()) { state = "error"; err = LawUi.friendlyError(e); render() } }
            }
        }, "tab-ask").start()
    }

    protected fun keepScroll(fn: () -> Unit) {
        val y = scrollY
        fn()
        post { scrollTo(0, y) }
    }
}

/**
 * 조문 탭(#art?law=형법&jo=001300&date=선고일): 조문 원문(법제처) → 입법취지 → 주요 판례 → 다른 조문과의 관계.
 * 입법취지·주요 판례·관계는 AI가 써요. 판례 번호는 새 판례 탭, 관련 조문은 그 조문 탭으로 열려요.
 */
class LawArtView(ctx: Context, nav: LawNav) : RtTabView(ctx, nav) {
    private var law = ""
    private var jo = ""
    private var date = ""
    private var src: JSONObject? = null

    internal fun bindForTest(law: String, jo: String, date: String, art: JSONObject, change: JSONObject? = null, ai: JSONObject? = null) {
        this.law = law; this.jo = jo; this.date = date.replace(Regex("\\D"), "")
        src = art; this.ai = ai; state = if (ai != null) "ok" else ""; err = ""
        render()
    }

    fun load(law: String, jo: String, date: String = "") {
        this.law = law.trim(); this.jo = jo.trim(); this.date = date.replace(Regex("\\D"), "")
        src = null; ai = null; state = ""; err = ""
        render()
        loadSrc()
        ask(false)
    }

    /** 법제처에서 조문을 받아요(판결 날짜로 열었으면 그날과 지금, 아니면 오늘). 키가 없으면 AI가 켜져 있을 때 AI 웹 검색으로. */
    private fun loadSrc() {
        val l = law; val j = jo; val d = date.ifEmpty { RtUi.ymdToday() }
        Thread({
            var out: JSONObject
            try {
                out = LawApi.article(l, j, d)
                if (out.optString("status") == "no_oc") {
                    RtUi.hasOc = false
                    if (LawSet.isAiEnabled()) {
                        val res = LawApi.webArticle(JSONObject().put("law", l).put("jo", j).put("provider", LawSet.effectiveProvider())
                            .put("models", LawSet.aiModelsJson()).put("par", max(0, LawSet.par)))
                        RtUi.settle(res, { alive.get() }, { w -> LawUi.notifySwitchNote(nav, w); src = w; render() },
                            { e -> src = JSONObject().put("status", "error").put("err", e); render() })
                        return@Thread
                    }
                }
            } catch (e: Throwable) {
                out = JSONObject().put("status", "error").put("err", LawUi.friendlyError(e))
            }
            RtUi.main.post { if (alive.get()) { src = out; render() } }
        }, "art-src").start()
    }

    override fun body(on: Boolean): JSONObject =
        JSONObject().put("kind", "lawtab").put("law", law).put("jo", jo).put("system", LawPrompts.sysP("lawtab"))

    private fun srcViews(ctx: Context) {
        val a = src
        if (a == null) { col.addView(RtUi.empty(ctx, "법제처에서 받는 중이에요.")); return }
        when (a.optString("status")) {
            "none" -> { col.addView(RtUi.empty(ctx, "법제처 법령 자료에서 이 법 이름을 찾지 못했어요. 줄여 쓴 이름이거나 바뀐 이름일 수 있어요.")); return }
            "error" -> { col.addView(RtUi.empty(ctx, "법제처에서 받지 못했어요: " + RtUi.str(a, "err"))); return }
        }
        val now = a.optJSONObject("now") ?: JSONObject()
        val then = a.optJSONObject("then")
        val nowText = RtUi.str(now, "text")
        if (nowText.isNotEmpty()) {
            val title = RtUi.str(now, "title")
            col.addView(RtUi.whenLine(ctx, "지금 시행 중인 조문 (시행 ${RtUi.ymdStr(RtUi.str(now, "ef"))})" + (if (title.isNotEmpty()) " · $title" else "")))
            col.addView(RtUi.artBox(ctx, nowText))
        } else col.addView(RtUi.empty(ctx, "지금은 이 조문이 없어요."))
        if (date.isNotEmpty() && then != null && !a.optBoolean("same", false)) {
            col.addView(RtUi.whenLine(ctx, "판결 선고일(${RtUi.ymdStr(date)})에 시행 중이던 조문 (시행 ${RtUi.ymdStr(RtUi.str(then, "ef"))}) · 지금과 달라요"))
            col.addView(RtUi.artBox(ctx, RtUi.str(then, "text").ifEmpty { "(이 판에는 이 조문이 없어요)" }))
        }
    }

    override fun render() {
        if (!alive.get()) return
        keepScroll {
            val ctx = context
            col.removeAllViews()
            val r = ai?.optJSONObject("result") ?: JSONObject()
            val s = src
            val webArt = (s != null && (s.optBoolean("web_src", false) || s.optString("status") == "no_oc")) ||
                (ai?.optJSONObject("keep")?.optBoolean("web_src", false) == true) || !RtUi.hasOc
            if (webArt) col.addView(RtUi.noOcBanner(ctx, nav))
            col.addView(RtUi.h1(ctx, "$law ${RtUi.joName(jo)}"))
            col.addView(RtUi.h2(ctx, "조문 원문"))
            srcViews(ctx)
            val aux = ArrayList<RtTab.Aux>()
            col.addView(RtUi.h2(ctx, "입법취지"))
            col.addView(if (ok) RtTab.explain(ctx, nav, r.opt("purpose"), aux) else RtTab.wait(ctx, state, err) { ask(ai != null) })
            val ch = ai?.optJSONObject("keep")?.optJSONArray("changes")
            if (ok && ch != null && ch.length() > 0) {
                val parts = (0 until min(8, ch.length())).map { i ->
                    val c = ch.optJSONObject(i)
                    val kind = RtUi.str(c, "kind")
                    "시행 ${RtUi.ymdStr(RtUi.str(c, "ef"))}" + (if (kind.isNotEmpty()) " $kind" else "")
                }
                col.addView(RtUi.text(ctx, "이 조문이 바뀐 판(법제처 연혁): " + parts.joinToString(", ") + (if (ch.length() > 8) " 외 ${ch.length() - 8}개" else ""),
                    13f, LawUi.SUBTLE, 400, 1.4f).apply { layoutParams = RtUi.lp(2f, 2f, ctx) })
            }
            if (ok) {
                col.addView(RtUi.h2(ctx, "주요 판례"))
                col.addView(RtTab.cases(ctx, nav, r.opt("cases")))
                col.addView(RtUi.h2(ctx, "다른 조문과의 관계"))
                val rel = RtUi.list(r.opt("relations"))
                if (rel.isEmpty()) col.addView(RtUi.empty(ctx, RtTab.NOT_WRITTEN))
                else {
                    val box = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; layoutParams = RtUi.lp(8f, 12f, ctx) }
                    for (x in rel) {
                        val o = x as? JSONObject
                        val ref = RtUi.str(o, "ref")
                        val lr = RtUi.lawRefOf(ref)
                        val card = RtUi.card(ctx).apply { layoutParams = RtUi.lp(0f, 9f, ctx) }
                        val head = SpannableStringBuilder()
                        RtUi.badge(ctx, head, ref, RtUi.C_BADGE_B_BG, RtUi.C_BADGE_B_FG, 0, if (lr != null) ({ nav.openArt(lr.first, lr.second, "", "", true) }) else null)
                        card.addView(RtUi.text(ctx, head, 15f, LawUi.TEXT, 700, 1.3f, false).apply {
                            layoutParams = RtUi.lp(0f, 5f, ctx)
                            if (lr != null) {
                                tooltipText = "이 조문 새 탭에서 보기"
                                // 길게 누르거나 오른쪽 클릭: [이 조문 새 탭에서 보기] [복사]
                                LawUi.attachLawLinkMenu(this, nav, "", fixed = Triple(lr.first, lr.second, ref))
                            }
                        })
                        card.addView(RtUi.text(ctx, RtUi.sym(RtUi.aiLine(RtUi.str(o, "how"), nav)), 14f, LawUi.TEXT, 400, 1.45f))
                        box.addView(card)
                    }
                    col.addView(box)
                }
                RtTab.aux(ctx, nav, aux, col)
                col.addView(RtUi.cite(ctx, "조문 원문은 법제처 국가법령정보센터에서 받았어요. 입법취지·주요 판례·다른 조문과의 관계는 ${RtTab.who(ai)}가 쓴 글이에요.",
                    "다시 묻기", "저장해 둔 답 대신 지금 고른 AI에게 새로 물어요") { ask(ai != null) })
            } else col.addView(RtUi.cite(ctx, "조문 원문: 법제처 국가법령정보센터"))
            addChat()
        }
    }

    override fun chatCtx(): JSONObject? = if (law.isEmpty() || jo.isEmpty()) null
        else JSONObject().put("key", "art:$law|$jo|$date").put("text", "$law ${RtUi.joName(jo)}").put("no", "")

    override fun chatMaterial(): String {
        val r = ai?.optJSONObject("result")
        return "조문: $law ${RtUi.joName(jo)}" + (if (date.isNotEmpty()) " (기준일 $date)" else "") + "\n" +
            "조문 원문 (법제처):\n" + (src?.toString() ?: "(아직 받지 못함)") + "\n\n" +
            (if (r != null) "앞서 AI가 쓴 입법취지·주요 판례·다른 조문과의 관계 (JSON):\n$r" else "(AI 설명은 아직 없음)")
    }
}

/**
 * 법리 탭(#rule?t=법리&no=사건번호&c=앞뒤 글&f=고른 곳): 법리 설명, 대표 판례, 간단한 사실관계와 적용.
 * 책 PDF에서 고른 곳이면 그 화면 이미지도 AI에게 보내요.
 */
class LawRuleView(ctx: Context, nav: LawNav) : RtTabView(ctx, nav) {
    private var t = ""
    private var no = ""
    private var c = ""
    private var from = ""
    private var imgUrl = ""

    internal fun bindForTest(text: String, no: String, ai: JSONObject) {
        t = text; this.no = no; c = ""; from = ""
        this.ai = ai; state = "ok"; err = ""
        render()
    }

    fun load(text: String, no: String = "", ctxStr: String = "", imgK: String = "", from: String = "") {
        t = text.replace(Regex("\\s+"), " ").trim()
        this.no = no.replace(Regex("\\s"), "")
        c = ctxStr.trim()
        this.from = from.trim()
        imgUrl = if (imgK.trim().isNotEmpty()) TempImgs.get(imgK.trim()) else ""
        ai = null; state = ""; err = ""
        render()
        ask(false)
    }

    override fun chatCtx(): JSONObject? = if (t.isEmpty()) null
        else JSONObject().put("key", "rule:" + Integer.toHexString((t + "|" + no).hashCode())).put("text", t).put("no", no)

    override fun chatMaterial(): String {
        val r = ai?.optJSONObject("result")
        return "법리 원문" + (if (no.isNotEmpty()) " ($no)" else "") + ":\n" + t + "\n\n" +
            (if (r != null) "앞서 AI가 쓴 법리 설명·대표 판례·사실관계와 적용 (JSON):\n$r" else "(AI 설명은 아직 없음)")
    }

    override fun body(on: Boolean): JSONObject {
        val b = JSONObject().put("kind", "doctab").put("text", t).put("no", no).put("ctx", c).put("system", LawPrompts.sysP("doctab"))
        if (imgUrl.isNotEmpty()) b.put("image", imgUrl)
        return b
    }

    override fun render() {
        if (!alive.get()) return
        keepScroll {
            val ctx = context
            col.removeAllViews()
            val r = ai?.optJSONObject("result") ?: JSONObject()
            val quote = (if (ok) RtUi.str(r, "quote") else "").ifEmpty { t }.trim()
            col.addView(RtUi.h1(ctx, "법리"))
            col.addView(RtUi.qBox(ctx, "법리 원문", quote))
            if (no.isNotEmpty() || from.isNotEmpty()) {
                val sb = SpannableStringBuilder()
                if (no.isNotEmpty()) { val n = no; RtUi.badge(ctx, sb, n, RtUi.C_PILL_BG, RtUi.C_PILL_FG, RtUi.C_PILL_LINE) { nav.openCase(n, "", true) } }
                if (no.isNotEmpty() && from.isNotEmpty()) sb.append(" · ")
                sb.append(from)
                col.addView(RtUi.whenLine(ctx, sb))
            }
            val aux = ArrayList<RtTab.Aux>()
            col.addView(RtUi.h2(ctx, "법리 설명"))
            col.addView(if (ok) RtTab.explain(ctx, nav, r.opt("explain"), aux) else RtTab.wait(ctx, state, err) { ask(ai != null) })
            if (ok) {
                col.addView(RtUi.h2(ctx, "대표 판례"))
                col.addView(RtTab.cases(ctx, nav, r.opt("cases")))
                val auxRe = Regex("^\\[?(판결 이유의 법리 적용 원문|검토|참고사항)\\]?\\s*:?\\s*(.*)$")
                val facts = ArrayList<String>()
                var fAux: RtTab.Aux? = null
                for (f in RtUi.list(r.opt("facts"))) {
                    val s = f.toString().trim(); if (s.isEmpty()) continue
                    val am = auxRe.find(s)
                    if (am != null) { val a = RtTab.Aux(am.groupValues[1]); if (am.groupValues[2].trim().isNotEmpty()) a.lines.add(am.groupValues[2].trim()); aux.add(a); fAux = a; continue }
                    if (fAux != null) { fAux.lines.add(s); continue }
                    facts.add(s)
                }
                col.addView(RtUi.h2(ctx, "간단한 사실관계와 적용"))
                if (facts.isNotEmpty()) {
                    val fb = RtUi.box(ctx, RtUi.C_QBOX_BG, LawUi.LINE, 10f, 14f, 11f).apply { layoutParams = RtUi.lp(8f, 12f, ctx) }
                    fb.addView(RtUi.tagView(ctx, "사실관계"), LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = RtUi.dp(ctx, 4f) })
                    facts.forEachIndexed { i, f ->
                        val sb = SpannableStringBuilder("${i + 1}. ").append(RtUi.aiLine(f, nav))
                        fb.addView(RtUi.text(ctx, sb, 15f, LawUi.TEXT, 400, 1.5f).apply { layoutParams = RtUi.lp(4f, 4f, ctx) })
                    }
                    col.addView(fb)
                } else col.addView(RtUi.empty(ctx, RtTab.NOT_WRITTEN))
                val ap = RtUi.list(r.opt("apply")).mapNotNull { it as? JSONObject }
                if (ap.isNotEmpty()) {
                    val box = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; layoutParams = RtUi.lp(8f, 12f, ctx) }
                    for (a in ap) {
                        val req = RtUi.str(a, "req").trim()
                        val fact = RtUi.str(a, "fact").trim().replace(Regex("^→\\s*"), "")
                        val res = RtUi.str(a, "res").trim().replace(Regex("^[○×]\\s*"), "")
                        val sb = SpannableStringBuilder()
                        val st = sb.length
                        sb.append(RtUi.aiLine(req, nav))
                        sb.setSpan(StyleSpan(Typeface.BOLD), st, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        sb.setSpan(ForegroundColorSpan(RtUi.C_REQ), st, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        sb.append(": ").append(RtUi.aiLine(fact, nav)).append(" → ")
                        sb.append(RtUi.sym(SpannableStringBuilder(if (a.opt("ok") == false) "×" else "○")))
                        sb.append(" ").append(RtUi.aiLine(res, nav))
                        box.addView(RtUi.box(ctx, LawUi.DOC_PAPER, RtUi.C_AUX_LINE, 8f, 12f, 9f).apply {
                            addView(RtUi.text(ctx, sb, 15f, LawUi.TEXT, 400, 1.45f))
                            layoutParams = RtUi.lp(0f, 9f, ctx)
                        })
                    }
                    col.addView(box)
                }
                val th = RtUi.str(r, "therefore").trim().replace(Regex("^∴\\s*"), "")
                if (th.isNotEmpty()) col.addView(RtUi.keyBox(ctx, SpannableStringBuilder("∴ ").append(RtUi.sym(RtUi.aiLine(th, nav)))))
                RtTab.aux(ctx, nav, aux, col)
                col.addView(RtUi.cite(ctx, "법리 설명·대표 판례·사실관계와 적용은 ${RtTab.who(ai)}가 쓴 글이에요.",
                    "다시 묻기", "저장해 둔 답 대신 지금 고른 AI에게 새로 물어요") { ask(ai != null) })
            }
            addChat()
        }
    }
}

/**
 * 판례 화면 오른쪽 판 [법조문] 탭: 참조조문 칸과 판결 이유에 적힌 조문을 법제처에서 받아(동시에 셋) 선고일 조문과 지금 조문을 보여 줘요.
 * 법제처 키가 없으면 AI가 켜져 있을 때 AI 웹 검색으로 받아요. 받은 것은 앱을 켜 둔 동안 다시 받지 않아요.
 */
object LawArtList {
    /** 조문 하나: 법 이름, 조 6자리(001300), 보이는 이름("구 형법 제13조"), 구법인지 */
    data class Ref(val name: String, val jo6: String, val label: String, val old: Boolean) {
        val key: String get() = "$name|$jo6"
    }

    private val arts = java.util.concurrent.ConcurrentHashMap<String, JSONObject>()
    private val pool = Executors.newFixedThreadPool(3)
    private val panes = ArrayList<java.lang.ref.WeakReference<ArtPane>>()
    private val C_NEW = Color.parseColor("#FFE9B8")
    private val C_NEW_FG = Color.parseColor("#6B4A00")

    /** 받은 조문(없으면 null). 열쇠는 Ref.key와 선고일. */
    fun art(key: String, ymd: String): JSONObject? = arts["$key|$ymd"]

    private val watchers = java.util.concurrent.CopyOnWriteArrayList<() -> Unit>()

    /** 조문을 하나 받을 때마다 부를 것을 둡니다(메인 스레드). 화면을 닫을 때 unwatch. */
    fun watch(f: () -> Unit) { watchers.add(f) }
    fun unwatch(f: () -> Unit) { watchers.remove(f) }

    /** 그 날짜에 시행 중인 조문을 법제처에서만 받아 둡니다(AI 웹 검색 없이, 동시에 셋). */
    fun loadPlain(refs: List<Ref>, ymd: String) = loadAll(null, refs, ymd)

    private fun loadAll(nav: LawNav?, refs: List<Ref>, ymd: String) {
        for (r in refs) {
            val k = "${r.key}|$ymd"
            if (arts.containsKey(k)) continue
            arts[k] = JSONObject().put("status", "loading")
            pool.execute {
                var out: JSONObject = try {
                    val j = LawApi.article(r.name, r.jo6, ymd)
                    if (j.optString("status") == "no_oc") {
                        RtUi.hasOc = false
                        if (nav != null && LawSet.isAiEnabled()) webWait(nav, r) else j
                    } else j
                } catch (e: Throwable) { JSONObject().put("status", "error").put("err", LawUi.friendlyError(e)) }
                if (out.optString("status").isEmpty() && out.optString("state") == "error") out = JSONObject().put("status", "error").put("err", out.optString("error"))
                arts[k] = out
                RtUi.main.post { redrawAll() }
            }
        }
    }

    /** AI 웹 검색 조문을 받는 동안 이 자리(동시에 셋)를 붙잡고 기다려요. */
    private fun webWait(nav: LawNav, r: Ref): JSONObject {
        val res = LawApi.webArticle(JSONObject().put("law", r.name).put("jo", r.jo6).put("provider", LawSet.effectiveProvider())
            .put("models", LawSet.aiModelsJson()).put("par", max(0, LawSet.par)))
        val latch = java.util.concurrent.CountDownLatch(1)
        var got: JSONObject = JSONObject().put("status", "error").put("err", "AI가 답하지 못했어요.")
        RtUi.settle(res, { true }, { j -> LawUi.notifySwitchNote(nav, j); got = j; latch.countDown() },
            { e -> got = JSONObject().put("status", "error").put("err", e); latch.countDown() })
        latch.await(10, java.util.concurrent.TimeUnit.MINUTES)
        return got
    }

    private fun redrawAll() {
        val it = panes.iterator()
        while (it.hasNext()) { val p = it.next().get(); if (p == null) it.remove() else p.render() }
        for (f in watchers) f()
    }

    internal class ArtPane(ctx: Context, val nav: LawNav) : LinearLayout(ctx) {
        var caseOpen = false; var readDone = false; var refs: List<Ref> = emptyList(); var ymd = ""; var dateLabel = ""
        var onGoto: (Ref) -> Unit = {}
        init { orientation = VERTICAL }

        fun render() {
            val ctx = context
            removeAllViews()
            if (!caseOpen) { addView(RtUi.empty(ctx, "판례를 열면 여기에 관련 조문이 나와요.", 14f)); return }
            if (!readDone) { addView(RtUi.empty(ctx, "판결 읽기가 끝나면 참조조문 칸과 판결 이유에 적힌 조문이 여기에 나와요.", 14f)); return }
            if (refs.isEmpty()) { addView(RtUi.empty(ctx, "AI가 이 판결의 참조조문 칸과 이유에서 조문을 찾지 못했어요.", 14f)); return }
            val anyWeb = !RtUi.hasOc || refs.any { r -> art(r.key, ymd)?.let { it.optBoolean("web_src", false) || it.optString("status") == "no_oc" } == true }
            if (anyWeb) addView(RtUi.noOcBanner(ctx, nav))
            addView(RtUi.text(ctx, "참조조문 칸과 판결 이유에 적힌 조문 ${refs.size}개예요." +
                (if (anyWeb) "" else " 판결 선고일(${dateLabel})에 시행 중이던 조문과 지금 조문을 법제처에서 받아 와요. 행위 당시 법은 선고일 법과 다를 수 있어요."),
                12.5f, LawUi.SUBTLE, 400, 1.4f).apply { layoutParams = RtUi.lp(0f, 10f, ctx) })
            for (r in refs) addView(card(ctx, r))
            if (!anyWeb) addView(RtUi.cite(ctx, "출처: 법제처 국가법령정보센터"))
        }

        private fun whenTv(ctx: Context, t: CharSequence): TextView = RtUi.text(ctx, t, 12f, LawUi.SUBTLE, 400, 1.3f).apply { layoutParams = RtUi.lp(6f, 2f, ctx) }
        private fun txtTv(ctx: Context, t: String): TextView = RtUi.text(ctx, t, 13.5f, LawUi.TEXT, 400, 1.7f)

        private fun card(ctx: Context, r: Ref): View {
            val a = art(r.key, ymd)
            val box = RtUi.box(ctx, LawUi.DOC_PAPER, LawUi.LINE, 10f, 12f, 10f).apply { layoutParams = RtUi.lp(0f, 10f, ctx); tag = "art:${r.key}" }
            val st = a?.optString("status") ?: "loading"
            val head = LawFlowLayout(ctx, 6f, 2f)
            val title = SpannableStringBuilder()
            if (st == "ok") {
                val now = a?.optJSONObject("now"); val then = a?.optJSONObject("then")
                val ui = r.jo6.substring(4).toIntOrNull() ?: 0
                val ttl = RtUi.str(now, "title").ifEmpty { RtUi.str(then, "title") }
                title.append("${RtUi.str(a, "name").ifEmpty { r.name }} 제${r.jo6.substring(0, 4).toIntOrNull() ?: 0}조" + (if (ui != 0) "의$ui" else "") + (if (ttl.isNotEmpty()) " ($ttl)" else ""))
            } else title.append(r.label)
            if (r.old) {
                val s0 = title.length
                title.append("  구법")
                title.setSpan(android.text.style.RelativeSizeSpan(11.5f / 13f), s0, title.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                title.setSpan(ForegroundColorSpan(LawUi.SUBTLE), s0, title.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            head.addView(RtUi.text(ctx, title, 13f, LawUi.TEXT, 600, 1.3f, false))
            head.addView(RtUi.btn(ctx, "판결문에서 찾기", false, "", 11.5f) { onGoto(r) }.apply { minHeight = RtUi.dp(ctx, 28f); setPadding(RtUi.dp(ctx, 6f), 0, RtUi.dp(ctx, 6f), 0) })
            box.addView(head, RtUi.lp(0f, 4f, ctx))
            val ef = { o: JSONObject? -> RtUi.ymdStr(RtUi.str(o, "ef")) }
            when (st) {
                "loading" -> box.addView(whenTv(ctx, "받는 중이에요"))
                "no_oc" -> box.addView(whenTv(ctx, "법제처 키가 없고 AI가 꺼져 있어 조문을 받지 못했어요."))
                "none" -> box.addView(whenTv(ctx, "법제처 법령 자료에서 '${r.name}'${RtUi.josaOf(r.name, "이라는", "라는")} 이름을 찾지 못했어요. 법 이름이 바뀌었거나 줄여 쓴 이름일 수 있어요."))
                "error" -> box.addView(whenTv(ctx, "받지 못했어요: " + RtUi.str(a, "err")))
                else -> {
                    val now = a?.optJSONObject("now") ?: JSONObject(); val then = a?.optJSONObject("then")
                    val nowT = RtUi.str(now, "text"); val thenT = RtUi.str(then, "text")
                    when {
                        nowT.isEmpty() && thenT.isEmpty() -> box.addView(whenTv(ctx, "이 조문을 찾지 못했어요."))
                        a?.optBoolean("web_src", false) == true -> {
                            box.addView(whenTv(ctx, "AI 웹 검색 조문" + (if (RtUi.str(now, "ef").isNotEmpty()) " (시행 ${ef(now)})" else "")))
                            box.addView(txtTv(ctx, nowT))
                        }
                        then == null -> {
                            box.addView(whenTv(ctx, "지금 조문 (시행 ${ef(now)}). 선고일에 시행 중이던 판은 법제처 자료에 없어요."))
                            box.addView(txtTv(ctx, nowT))
                        }
                        a?.optBoolean("same", false) == true -> {
                            val sb = SpannableStringBuilder("선고일 조문 (시행 ${ef(then)})")
                            val s0 = sb.length; sb.append("   지금 조문과 같아요")
                            sb.setSpan(android.text.style.RelativeSizeSpan(11.5f / 12f), s0, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                            box.addView(whenTv(ctx, sb))
                            box.addView(txtTv(ctx, thenT))
                        }
                        else -> {
                            val sb = SpannableStringBuilder("선고일 조문 (시행 ${ef(then)}) ")
                            RtUi.badge(ctx, sb, "지금과 달라요", C_NEW, C_NEW_FG)
                            box.addView(whenTv(ctx, sb))
                            box.addView(txtTv(ctx, thenT.ifEmpty { "(이 판에는 이 조문이 없어요)" }))
                            box.addView(whenTv(ctx, "지금 조문 (시행 ${ef(now)})"))
                            box.addView(txtTv(ctx, nowT.ifEmpty { "(지금은 이 조문이 없어요)" }))
                        }
                    }
                }
            }
            return box
        }
    }

    /**
     * [법조문] 탭 몸통. caseOpen: 판례를 열었는지, readDone: 판결 읽기 답이 있는지, ymd: 선고일(yyyymmdd), dateLabel: 선고일 글.
     * 조문을 받는 대로 저절로 다시 그려요. [판결문에서 찾기]는 onGoto로 알려요.
     */
    fun casePane(ctx: Context, nav: LawNav, caseOpen: Boolean, readDone: Boolean, refs: List<Ref>, ymd: String, dateLabel: String, onGoto: (Ref) -> Unit): LinearLayout {
        LawFonts.init(ctx)
        val p = ArtPane(ctx, nav)
        p.caseOpen = caseOpen; p.readDone = readDone; p.refs = refs; p.ymd = ymd.replace(Regex("\\D"), ""); p.dateLabel = dateLabel; p.onGoto = onGoto
        panes.add(java.lang.ref.WeakReference(p))
        if (caseOpen && readDone) loadAll(nav, refs, p.ymd)
        p.render()
        return p
    }

    /** 그 조문 카드로 내려가 1.6초 파랗게 보여요. */
    fun reveal(pane: View, key: String) {
        pane.postDelayed({
            val v = pane.findViewWithTag<View>("art:$key") ?: return@postDelayed
            RtUi.scrollTo(v, false)
            RtUi.flashRing(pane.context, v)
        }, 60)
    }
}

/** 단계 묻기 자료를 이 앱의 자료 길(LawApi)로 가져오는 곳 */
object LawSrc : LawPrompts.StageSrc {
    override fun search(q: String): JSONArray = LawApi.search(q)
    override fun precedent(id: String): JSONObject = LawApi.precedent(id)
    override fun lower(pid: String): JSONObject = LawApi.lower(pid)
    override fun exam(keywords: JSONArray, type: String): JSONObject = LawApi.exam(keywords, type)
}

/** '이 법리만 정리' 칸을 품는 판례 화면이 알려 주는 것 */
interface LoneHost {
    /** 판례 id(prec:123 꼴). 판례를 열지 않았으면 "" */
    val lonePid: String
    val loneNo: String
    /** 사건 머리·이유 같은 묻기 자료. 판례를 다 받지 않았으면 null */
    fun lonePrepared(): LawPrompts.PreparedCase?
    /** 판례 키워드(판결 읽기 답의 must) */
    fun loneMust(): List<String>
    /** 왼쪽 판결문을 그 문장 번호(p0s1 꼴)들로 옮기고 깜빡여요 */
    fun loneJump(ids: List<String>)
    /** 오른쪽 판이 열려 있고 [AI 정리] 탭이면 다시 그려요 */
    fun loneShow()
    /** open이면 오른쪽 판을 [AI 정리] 탭으로 열고, 판을 맨 위로 올려요 */
    fun loneFront(open: Boolean) { loneShow() }
}

/**
 * 판례 하나의 '이 법리만 정리': 고른 글마다 AI가 판결문에서 그 법리 문장을 찾고 사실·적용·기출·기록형을 써요.
 * 판례마다·고른 글마다 저장돼요. 같은 글을 다시 고르면 저장한 것을 보여 주고, [다시 만들기]로 새로 물어요.
 */
class LawLone(private val host: LoneHost, private val nav: LawNav) {
    private class Item(val sub: String, var target: String, var ctx: String, var from: String) {
        var state = ""; var data: JSONObject? = null; var err = ""
    }

    private val items = HashMap<String, Item>()
    private var cur = ""
    private var list: JSONArray? = null
    private var listing = false
    private val alive = AtomicBoolean(true)

    fun destroy() { alive.set(false) }

    private fun show() { if (alive.get()) RtUi.main.post { if (alive.get()) host.loneShow() } }

    private fun ids(it: Item): List<String> {
        val c = host.lonePrepared() ?: return emptyList()
        val law = it.data?.optJSONObject("result")?.optJSONArray("law") ?: return emptyList()
        val out = ArrayList<String>()
        for (i in 0 until law.length()) {
            val id = law.optString(i, "")
            if (Regex("^p\\d+s\\d+$").matches(id) && LawPrompts.sentText(c.reason, id).trim().isNotEmpty()) out.add(id)
        }
        return out
    }

    private fun jump(it: Item) { val x = ids(it); if (x.isNotEmpty()) RtUi.main.post { if (alive.get()) host.loneJump(x) } }

    private fun listLoad() {
        val pid = host.lonePid
        if (pid.isEmpty() || listing || list != null) return
        listing = true
        Thread({
            val a = try { LawApi.loneList(pid) } catch (_: Throwable) { JSONArray() }
            RtUi.main.post { list = a; listing = false; if (alive.get()) host.loneShow() }
        }, "lone-list").start()
    }

    private fun body(kind: JSONObject): JSONObject = kind.put("id", host.lonePid).put("v", LawPrompts.AI_V)
        .put("provider", LawSet.effectiveProvider()).put("models", LawSet.aiModelsJson()).put("par", max(0, LawSet.par))

    /** 저장해 둔 것만 찾아요(없으면 null) */
    private fun saved(sub: String): JSONObject? {
        val res = LawApi.aiRequest(body(JSONObject().put("kind", "lone").put("sub", sub).put("run", false)))
        return if (res.optString("status") == "ok") res else null
    }

    /** 뒤에서 받은 답을 끝까지 기다려요(이 스레드에서) */
    private fun waitJob(res: JSONObject): JSONObject {
        if (!(res.optString("state") == "running" && res.has("job"))) return res
        val latch = java.util.concurrent.CountDownLatch(1)
        var got = JSONObject()
        LawApi.pollJob(res.optString("job"), { alive.get() }, { j -> got = j; latch.countDown() },
            { e -> got = JSONObject().put("status", "error").put("error", e); latch.countDown() })
        latch.await(30, java.util.concurrent.TimeUnit.MINUTES)
        return got
    }

    /**
     * 고른 글 정리하기. target: 고른 글, ctx: 그 글이 있던 문장, from: 고른 곳(판례보기 판결문, 책 PDF),
     * sub: 저장 열쇠(저장한 것을 다시 만들 때만), imgKey: 책 PDF에서 고른 곳의 화면 이미지 열쇠.
     */
    fun run(target0: String, ctx0: String, force: Boolean, from: String, sub0: String = "", imgKey: String = "") {
        val c = host.lonePrepared()
        if (c == null || host.lonePid.isEmpty()) { nav.toast("판례를 연 뒤에 쓸 수 있어요."); return }
        if (!LawSet.isAiEnabled()) { nav.toast("AI가 꺼져 있어요. 위의 [AI]에서 클로드나 코덱스를 고르면 쓸 수 있어요.", 5000L); return }
        val rawTarget = target0.trim()
        val target = target0.replace(Regex("\\s+"), " ").trim()
        val ctx = ctx0.replace(Regex("\\s+"), " ").trim()
        if (target.isEmpty()) { nav.toast("고른 글이 없어요."); return }
        val sub = sub0.ifEmpty { RtUi.fnv(target + "\n" + ctx) }
        val it = items.getOrPut(sub) { Item(sub, target, ctx, from) }
        cur = sub
        if (from.isNotEmpty()) it.from = from
        host.loneFront(true)
        if (it.state == "loading" || it.state == "check") return
        if (it.data != null && !force) { jump(it); return }
        it.err = ""
        val img = if (imgKey.trim().isNotEmpty()) TempImgs.get(imgKey.trim()) else ""
        val must = host.loneMust()
        Thread({
            try {
                if (!force) {
                    it.state = "check"; show()
                    var j = saved(sub)
                    // 예전 판은 고른 글의 SHA-1 앞 12자를 열쇠로 저장했어요. 새 열쇠로 없으면 그 열쇠로도 찾아요.
                    if (j == null && sub0.isEmpty()) {
                        for (old in linkedSetOf(PTab.sha16(rawTarget).take(12), PTab.sha16(target).take(12))) {
                            j = saved(old); if (j != null) break
                        }
                    }
                    if (j != null) { it.data = j; it.state = "ok"; jump(it); show(); return@Thread }
                }
                it.state = "loading"; show()
                val markRes = JSONObject().put("must", JSONArray(must))
                val ex = LawPrompts.loneExtra(c, markRes, target, ctx, it.from, LawSrc, sub)
                val b = body(JSONObject().put("kind", "lone").put("sub", sub).put("run", true).put("force", force))
                for (k in listOf("system", "prompt", "book", "keep")) if (ex.has(k)) b.put(k, ex.get(k))
                if (img.isNotEmpty()) b.put("image", img)
                val r = waitJob(LawApi.aiRequest(b))
                RtUi.main.post { LawUi.notifySwitchNote(nav, r) }
                if (r.optString("status") == "ok") {
                    it.data = r; it.state = "ok"
                    RtUi.main.post { list = null; listLoad() }
                    jump(it)
                } else {
                    it.state = "error"
                    it.err = LawUi.friendlyError(raw = r.optString("error").ifEmpty { "AI가 답하지 못했어요." })
                }
            } catch (e: Throwable) {
                it.state = "error"; it.err = LawUi.friendlyError(e)
            }
            show()
        }, "lone-run").start()
    }

    /** 전에 만든 것 다시 보기(목록 단추) */
    fun open(sub: String) {
        val l = list ?: return
        var x: JSONObject? = null
        for (i in 0 until l.length()) { val o = l.optJSONObject(i); if (o != null && o.optString("sub") == sub) { x = o; break } }
        if (x == null) return
        val it = items.getOrPut(sub) { Item(sub, RtUi.str(x, "target"), "", "") }
        cur = sub
        host.loneFront(false)
        if (it.data != null || it.state == "loading" || it.state == "check") { host.loneShow(); if (it.data != null) jump(it); return }
        it.state = "check"; it.err = ""; host.loneShow()
        Thread({
            try {
                val j = saved(sub)
                if (j != null) {
                    val k = j.optJSONObject("keep") ?: JSONObject()
                    it.data = j; it.state = "ok"
                    it.target = RtUi.str(k, "target").ifEmpty { it.target }; it.ctx = RtUi.str(k, "ctx"); it.from = RtUi.str(k, "from")
                    jump(it)
                } else { it.state = "error"; it.err = "저장해 둔 것을 찾지 못했어요." }
            } catch (e: Throwable) { it.state = "error"; it.err = LawUi.friendlyError(e) }
            show()
        }, "lone-open").start()
    }

    internal fun bindForTest(target: String, data: JSONObject, from: String = "") {
        val sub = RtUi.fnv(target)
        items[sub] = Item(sub, target, "", from).apply { this.data = data; state = "ok" }
        cur = sub
        list = JSONArray()
    }

    private fun aiBar(ctx: Context, t: String, again: (() -> Unit)?): View = LawFlowLayout(ctx, 8f, 4f).apply {
        background = LawUi.roundBg(ctx, LawUi.DOC_PAPER, LawUi.LINE, 10f)
        setPadding(RtUi.dp(ctx, 12f), RtUi.dp(ctx, 6f), RtUi.dp(ctx, 12f), RtUi.dp(ctx, 6f))
        addView(RtUi.text(ctx, t, 13f, LawUi.SUBTLE, 400, 1.4f, false))
        if (again != null) addView(RtUi.btn(ctx, "다시 묻기", true, "", 12.5f, again))
        layoutParams = RtUi.lp(8f, 6f, ctx)
    }

    /** '이 법리만 정리' 칸과 '전에 만든 것' 목록. 그릴 것이 없으면 null */
    fun view(ctx: Context): View? {
        listLoad()
        val it = if (cur.isNotEmpty()) items[cur] else null
        val saved = ArrayList<JSONObject>()
        list?.let { l -> for (i in 0 until l.length()) l.optJSONObject(i)?.let { o -> if (o.optString("sub").isNotEmpty() && o.optString("sub") != cur) saved.add(o) } }
        if (it == null && saved.isEmpty()) return null
        val out = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        if (it != null) {
            val box = RtUi.box(ctx, LawUi.DOC_PAPER, LawUi.ACCENT, 10f, 12f, 8f)
            val head = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            head.addView(RtUi.text(ctx, "이 법리만 정리", 14f, LawUi.TEXT, 700, 1.3f, false), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            head.addView(RtUi.btn(ctx, "닫기", false, "이 칸을 닫아요. 만든 것은 저장돼 있어요.", 12.5f) { cur = ""; host.loneShow() })
            box.addView(head)
            box.addView(RtUi.text(ctx, "고른 글" + (if (it.from.isNotEmpty()) "(${it.from})" else "") + ": 「${RtUi.shortTxt(it.target, 300)}」",
                12.5f, LawUi.SUBTLE, 400, 1.4f).apply { layoutParams = RtUi.lp(4f, 2f, ctx) })
            val again = { run(it.target, it.ctx, true, it.from, it.sub) }
            when (it.state) {
                "check" -> box.addView(aiBar(ctx, "저장해 둔 것을 찾는 중이에요.", null))
                "loading" -> box.addView(aiBar(ctx, if (it.data != null) "다시 만드는 중이에요." else "이 법리만 정리하는 중이에요. 판결문에서 이 법리를 찾고 사실·적용·기출·기록형을 써요.", null))
                "error" -> box.addView(aiBar(ctx, "하지 못했어요: ${it.err}", if (it.target.isNotEmpty()) again else null))
            }
            val d = it.data
            if (d != null && d.optString("status") == "ok") bodyInto(ctx, box, it, d, again)
            out.addView(box, RtUi.lp(0f, 12f, ctx))
        }
        if (saved.isNotEmpty()) {
            val fl = LawFlowLayout(ctx, 4f, 4f)
            fl.addView(RtUi.text(ctx, "전에 만든 '이 법리만 정리'", 12f, LawUi.SUBTLE, 400, 1.3f, false))
            for (x in saved) {
                val sub = x.optString("sub")
                fl.addView(RtUi.btn(ctx, RtUi.shortTxt(RtUi.str(x, "target"), 24), false, RtUi.str(x, "target"), 12f) { open(sub) })
            }
            out.addView(fl, RtUi.lp(0f, 10f, ctx))
        }
        return out
    }

    private fun factsBox(ctx: Context): LinearLayout = RtUi.box(ctx, LawUi.DOC_PAPER, LawUi.LINE, 10f, 12f, 6f).apply { layoutParams = RtUi.lp(0f, 6f, ctx) }

    private fun row(ctx: Context, sb: CharSequence): TextView = RtUi.text(ctx, sb, 14f, LawUi.TEXT, 400, 1.55f).apply { layoutParams = RtUi.lp(1f, 1f, ctx) }

    private fun tagged(ctx: Context, sb: SpannableStringBuilder, t: String) {
        RtUi.badge(ctx, sb, t, LawUi.PANEL, LawUi.TEXT, LawUi.LINE)
    }

    private fun bodyInto(ctx: Context, box: LinearLayout, it: Item, d: JSONObject, again: () -> Unit) {
        val r = d.optJSONObject("result") ?: JSONObject()
        val keep = d.optJSONObject("keep") ?: JSONObject()
        val c = host.lonePrepared()
        val idl = ids(it)
        val what = RtUi.str(r, "what").trim()
        if (what.isNotEmpty()) box.addView(RtUi.text(ctx, RtUi.aiLine(what, nav), 14f, LawUi.TEXT, 600, 1.5f).apply { layoutParams = RtUi.lp(6f, 0f, ctx) })

        box.addView(RtUi.h2s(ctx, "법리"))
        if (idl.isNotEmpty() && c != null) {
            val q = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                background = LawUi.roundBg(ctx, LawUi.PANEL, 0, 4f)
                addView(View(ctx).apply { setBackgroundColor(LawUi.ACCENT) }, LinearLayout.LayoutParams(RtUi.dp(ctx, 3f), ViewGroup.LayoutParams.MATCH_PARENT))
                addView(RtUi.text(ctx, idl.joinToString(" ") { id -> LawPrompts.sentText(c.reason, id) }, 14f, LawUi.TEXT, 400, 1.55f, false).apply {
                    setPadding(RtUi.dp(ctx, 8f), RtUi.dp(ctx, 4f), RtUi.dp(ctx, 8f), RtUi.dp(ctx, 4f))
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                tooltipText = "누르면 왼쪽 판결문의 그 문장으로 가요"
                setOnClickListener { host.loneJump(idl) }
            }
            q.getChildAt(1).setOnClickListener { host.loneJump(idl) }
            box.addView(q, RtUi.lp(0f, 4f, ctx))
        } else box.addView(RtUi.text(ctx, "AI가 판결문에서 이 법리 문장을 찾지 못했어요.", 13.5f, LawUi.SUBTLE))

        val facts = RtUi.list(r.opt("facts")).map { x -> (if (x is JSONObject) RtUi.str(x, "text") else x.toString()).trim() }.filter { s -> s.isNotEmpty() }
        box.addView(RtUi.h2s(ctx, "사실"))
        if (facts.isNotEmpty()) {
            val fb = factsBox(ctx)
            facts.forEachIndexed { i, f ->
                val sb = SpannableStringBuilder()
                val num = if (i < RtUi.CIRC.length) RtUi.CIRC[i].toString() else "${i + 1}."
                sb.append(num)
                sb.setSpan(ForegroundColorSpan(LawUi.SUBTLE), 0, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                sb.append(" ").append(RtUi.aiLine(f, nav))
                fb.addView(row(ctx, sb))
            }
            box.addView(fb)
        } else box.addView(RtUi.text(ctx, "(없음)", 13.5f, LawUi.SUBTLE))

        val ap = RtUi.list(r.opt("apply")).mapNotNull { x -> (x as? JSONObject)?.takeIf { o -> RtUi.str(o, "req").trim().isNotEmpty() } }
        val tf = RtUi.str(r, "therefore").trim()
        box.addView(RtUi.h2s(ctx, "적용"))
        if (ap.isNotEmpty() || tf.isNotEmpty()) {
            val fb = factsBox(ctx)
            for (a in ap) {
                val sb = SpannableStringBuilder()
                tagged(ctx, sb, if (RtUi.str(a, "kind") == "d") "단서" else "주제")
                sb.append(" ").append(RtUi.aiLine(RtUi.str(a, "req"), nav))
                val fact = RtUi.str(a, "fact").trim()
                if (fact.isNotEmpty()) sb.append(" → ").append(RtUi.aiLine(fact, nav))
                val ok = a.opt("ok")
                sb.append(" ").append(if (ok == true) "○" else if (ok == false) "×" else "").append(" ").append(RtUi.aiLine(RtUi.str(a, "res"), nav))
                fb.addView(row(ctx, sb))
            }
            if (tf.isNotEmpty()) fb.addView(row(ctx, SpannableStringBuilder("∴ ").append(RtUi.aiLine(tf, nav))))
            box.addView(fb)
        } else box.addView(RtUi.text(ctx, "(없음)", 13.5f, LawUi.SUBTLE))

        val cands = RtUi.list(keep.opt("exam")).mapNotNull { x -> x as? JSONObject }
        val judge = HashMap<String, JSONObject>()
        for (x in RtUi.list(r.opt("exam"))) (x as? JSONObject)?.let { o -> val id = RtUi.str(o, "id"); if (id.isNotEmpty()) judge[id] = o }
        val rows = cands.filter { x -> judge[RtUi.str(x, "key")]?.opt("related") == true }
        box.addView(RtUi.h2s(ctx, "기출", "지금은 형사법 기출(1-15회)만 있어요"))
        if (rows.isNotEmpty()) for (x in rows) {
            val j = judge[RtUi.str(x, "key")]!!
            val why = RtUi.str(j, "why").trim()
            val ex = RtUi.box(ctx, LawUi.DOC_PAPER, LawUi.LINE, 8f, 10f, 5f)
            ex.addView(RtUi.text(ctx, LawPrompts.examHead(x), 14f, LawUi.TEXT, 600, 1.4f))
            val stem = RtUi.str(x, "stem")
            if (stem.isNotEmpty()) ex.addView(RtUi.text(ctx, stem, 13f, LawUi.SUBTLE, 400, 1.45f).apply { layoutParams = RtUi.lp(4f, 0f, ctx) })
            ex.addView(RtUi.text(ctx, RtUi.str(x, "text"), 14f, LawUi.TEXT, 400, 1.5f).apply { layoutParams = RtUi.lp(4f, 0f, ctx) })
            val (wrap, inner) = RtUi.details(ctx, "답 보기", false, 12.5f)
            (wrap.getChildAt(0) as TextView).setTextColor(LawUi.ACCENT)
            val ox = RtUi.str(j, "ox")
            if (RtUi.str(x, "type") == "선택형" && (ox == "맞음" || ox == "틀림")) {
                inner.addView(RtUi.text(ctx, "출제 당시 정답(AI 판단): $ox", 13f))
                if (why.isNotEmpty()) inner.addView(RtUi.text(ctx, "근거: $why", 13f))
            } else inner.addView(RtUi.text(ctx, "AI 판단: " + why.ifEmpty { "이 법리를 물음" }, 13f))
            val ans = RtUi.str(x, "answer")
            if (ans.isNotEmpty()) inner.addView(RtUi.text(ctx, "법무부 정답(출제 당시): $ans", 13f))
            ex.addView(wrap)
            box.addView(ex, RtUi.lp(0f, 6f, ctx))
        } else box.addView(RtUi.text(ctx, "이 법리를 묻는 기출 없음(형사법만)", 13.5f, LawUi.SUBTLE))

        box.addView(RtUi.h2s(ctx, "기록형에서는"))
        val fb = factsBox(ctx)
        val rec = r.optJSONObject("record") ?: JSONObject()
        fun ln(t: String, v0: String) {
            val v = v0.trim(); if (v.isEmpty()) return
            val sb = SpannableStringBuilder(t)
            sb.setSpan(StyleSpan(Typeface.BOLD), 0, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            sb.append(" ").append(RtUi.aiLine(v, nav))
            fb.addView(row(ctx, sb))
        }
        ln("기록에서", RtUi.str(rec, "where"))
        val slot = RtUi.str(rec, "slot").trim()
        if (slot.isNotEmpty()) {
            val sb = SpannableStringBuilder("답안 자리")
            sb.setSpan(StyleSpan(Typeface.BOLD), 0, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            sb.append(" "); tagged(ctx, sb, slot)
            fb.addView(row(ctx, sb))
        }
        ln("답안에는", RtUi.str(rec, "answer"))
        ln("놓치기 쉬운 것", RtUi.str(rec, "miss"))
        fb.addView(bookChips(ctx, keep, rec.opt("book")), RtUi.lp(3f, 2f, ctx))
        box.addView(fb)

        val rq = LinearLayout(ctx).apply { gravity = Gravity.END }
        rq.addView(RtUi.wbtn(ctx, "다시 만들기", "이 법리만 AI에게 새로 물어요", 11.5f, LawUi.TEXT, again).apply { minHeight = RtUi.dp(ctx, 30f); setPadding(RtUi.dp(ctx, 8f), 0, RtUi.dp(ctx, 8f), 0) })
        box.addView(rq, RtUi.lp(2f, 6f, ctx))
        box.addView(RtUi.text(ctx, "${RtUi.aiName(RtUi.str(d, "provider"))}가 쓴 글이에요. 법리 문장은 왼쪽 판결문 원문에서 그대로 옮겼어요.", 12f, LawUi.SUBTLE, 400, 1.35f))
    }

    /** 기록형 책 쟁점 목록에서 찾은 곳: "책 PDF 12~13쪽", 못 찾았으면 "책에는 없음" */
    private fun bookChips(ctx: Context, keep: JSONObject, ids: Any?): View {
        val k = RtUi.list(keep.opt("book")).mapNotNull { x -> (x as? JSONObject)?.takeIf { o -> RtUi.str(o, "id").isNotEmpty() } }
        val many = k.map { o -> RtUi.str(o, "book") }.toSet().size > 1
        val want = LinkedHashSet<String>(); RtUi.list(ids).forEach { x -> want.add(x.toString()) }
        val pick = want.mapNotNull { id -> k.firstOrNull { o -> RtUi.str(o, "id") == id } }
        val fl = LawFlowLayout(ctx, 4f, 2f)
        fun chip(t: String, on: Boolean, tip: String) = TextView(ctx).apply {
            LawFonts.apply(this, 400)
            text = t
            setTextSize(TypedValue.COMPLEX_UNIT_SP, RtUi.sp(11.5f))
            setTextColor(if (on) LawUi.ACCENT else LawUi.SUBTLE)
            background = LawUi.roundBg(ctx, LawUi.DOC_PAPER, if (on) LawUi.ACCENT else LawUi.LINE, 5f)
            setPadding(RtUi.dp(ctx, 6f), 0, RtUi.dp(ctx, 6f), 0)
            tooltipText = tip
        }
        if (pick.isEmpty()) {
            fl.addView(chip("책에는 없음", false, if (keep.opt("bookHave") == false) "기록형 책 쟁점 목록을 아직 만들지 않았어요." else "기록형 책 쟁점 목록에서 이 법리와 맞는 쟁점을 찾지 못했어요."))
        } else for (x in pick) {
            val p = RtUi.list(x.opt("pages")).mapNotNull { n -> n.toString().toDoubleOrNull()?.toInt() }.filter { n -> n > 0 }
            val pg = if (p.isEmpty()) "" else if (p.size < 2 || p[0] == p[1]) " ${p[0]}쪽" else " ${p[0]}~${p[1]}쪽"
            val slot = RtUi.str(x, "slot")
            fl.addView(chip((if (many) RtUi.str(x, "book").ifEmpty { "책" } else "책") + " PDF" + pg, true,
                "${RtUi.str(x, "book")} · ${RtUi.str(x, "name")}" + (if (slot.isNotEmpty()) " · $slot" else "")))
        }
        return fl
    }
}

/**
 * 예전 판에서 열어 둔 '이 법리만' 탭을 다시 열 때 쓰는 화면: 판례를 받아 '이 법리만 정리' 칸을 보여 줘요.
 * 새로 여는 '이 법리만 정리'는 판례 탭의 오른쪽 판에서 해요.
 */
class LawLoneView(ctx: Context, private val nav: LawNav) : ScrollView(ctx), LawDestroyable, LoneHost {
    private val alive = AtomicBoolean(true)
    private val col = CenterCol(ctx, 760f)
    private var no = ""
    private var pid = ""
    private var prepared: LawPrompts.PreparedCase? = null
    private var err = ""
    private val lone = LawLone(this, nav)

    init {
        LawFonts.init(ctx)
        setBackgroundColor(LawUi.PANEL)
        col.setPadding(col.paddingLeft, RtUi.dp(ctx, 12f), col.paddingRight, RtUi.dp(ctx, 32f))
        addView(col, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    override fun destroy() { alive.set(false); lone.destroy() }
    internal fun isAliveForTest(): Boolean = alive.get()

    override val lonePid: String get() = pid
    override val loneNo: String get() = no
    override fun lonePrepared(): LawPrompts.PreparedCase? = prepared
    override fun loneMust(): List<String> = emptyList()
    override fun loneJump(ids: List<String>) {}
    override fun loneShow() { if (alive.get()) { render(); scrollTo(0, 0) } }

    internal fun renderForTest(no: String, target: String, result: JSONObject, keep: JSONObject? = null): LinearLayout {
        this.no = no; pid = "prec:0"
        prepared = LawPrompts.PreparedCase("prec:0", no, "", "", "", "", "", "", "", "", "", "", "", JSONObject())
        lone.bindForTest(target, JSONObject().put("status", "ok").put("result", result).apply { if (keep != null) put("keep", keep) })
        render()
        return col
    }

    fun load(no0: String, text: String, imgK: String = "") {
        no = no0.replace(Regex("\\s"), "")
        err = ""; render()
        Thread({
            try {
                val hits = LawApi.search(no)
                var id = ""
                for (i in 0 until hits.length()) { val h = hits.optJSONObject(i) ?: continue; if (h.optString("no").replace(Regex("\\s"), "") == no) { id = h.optString("id"); break } }
                if (id.isEmpty() && hits.length() > 0) id = hits.optJSONObject(0)?.optString("id") ?: ""
                if (id.isEmpty()) throw IllegalStateException("'$no' 판례를 찾지 못했어요.")
                val prep = LawPrompts.prepareCase(id, LawApi.precedent(id), no)
                RtUi.main.post {
                    if (!alive.get()) return@post
                    pid = id; prepared = prep
                    lone.run(text, "", false, "", "", imgK)
                    render()
                }
            } catch (e: Throwable) {
                RtUi.main.post { if (alive.get()) { err = LawUi.friendlyError(e); render() } }
            }
        }, "lone-load").start()
    }

    private fun render() {
        val ctx = context
        col.removeAllViews()
        val head = LawFlowLayout(ctx, 8f, 4f)
        head.addView(RtUi.text(ctx, "$no · 이 법리만", 16f, LawUi.TEXT, 700, 1.3f, false))
        if (no.isNotEmpty()) head.addView(RtUi.btn(ctx, "판례 열기", false, "새 탭에서 이 판례 열기", 12.5f) { nav.openCase(no, "", true) })
        col.addView(head, RtUi.lp(0f, 10f, ctx))
        when {
            err.isNotEmpty() -> col.addView(RtUi.empty(ctx, "판례를 받지 못했어요: $err"))
            prepared == null -> col.addView(RtUi.empty(ctx, "판례를 받는 중이에요."))
            else -> lone.view(ctx)?.let { col.addView(it) }
        }
    }
}

/**
 * 종이 묶음 글의 공통 상태: 과목 글(읽은 글·해시·되돌리기), PDF 상태, 후보를 못 만든 판례, 판례마다 종이에 든 수·후보 수.
 * 창·탭·오른쪽 판이 같이 써요. 고침은 하나씩 차례로 저장해요(다른 곳에서 바뀌었으면 바뀐 글에 같은 고침을 다시 해요).
 */
object LawPaper {
    class DocSt {
        @Volatile var text = ""; @Volatile var hash = ""; @Volatile var at: Any = 0; @Volatile var seen: Any = 0
        @Volatile var exists = false; @Volatile var loaded = false
        val undo = java.util.Collections.synchronizedList(ArrayList<String>())
    }

    val names: List<String> get() = PPaper.NAMES
    private val docs = java.util.concurrent.ConcurrentHashMap<String, DocSt>()
    @Volatile var pdf: JSONObject = JSONObject()
    @Volatile var fail: JSONArray = JSONArray()
    private val ones = java.util.concurrent.ConcurrentHashMap<String, JSONObject>()
    @Volatile var msg = ""
    /** 겹쳐서 넣지 못한 고침(과목, 글) */
    @Volatile var lost: Pair<String, String>? = null
    @Volatile var busy = 0
    /** [종이 묶음 후보 보기]로 고른 묶음 번호(맨 위로), 깜빡일 묶음 번호 */
    @Volatile var top = 0
    @Volatile var blink = 0
    private val q = Executors.newSingleThreadExecutor { r -> Thread(r, "paper-save") }
    private val listeners = java.util.concurrent.CopyOnWriteArrayList<() -> Unit>()
    private var blinkOff: Runnable? = null

    fun addListener(l: () -> Unit) { if (!listeners.contains(l)) listeners.add(l) }
    fun removeListener(l: () -> Unit) { listeners.remove(l) }
    fun changed() { RtUi.main.post { for (l in listeners) try { l() } catch (_: Throwable) {} } }

    fun doc(n: String): DocSt = docs.getOrPut(n) { DocSt() }

    private fun setDoc(d: DocSt, j: JSONObject, text: String) {
        d.text = text; d.hash = j.optString("hash"); d.at = j.opt("at") ?: 0; d.seen = d.at
        d.exists = j.opt("exists") != false; d.loaded = true
    }

    /** 과목 글을 읽어요(저장하는 중이면 글은 그대로 둬요) */
    fun load(n: String) {
        Thread({
            try {
                val j = LawApi.paperRead(n)
                j.optJSONObject("pdf")?.let { p -> pdf = JSONObject(pdf.toString()).put(n, p) }
                if (j.has("error")) throw IllegalStateException(j.optString("error"))
                if (busy == 0) setDoc(doc(n), j, PPaperEdit.nl(j.optString("text")))
            } catch (e: Throwable) { msg = "$n 글을 읽지 못했어요: ${LawUi.friendlyError(e)}" }
            changed()
        }, "paper-read").start()
    }

    /** 그 판례가 어느 과목 종이의 어디에 있는지(종이에 든 수 kept, 후보 수 cands) */
    fun one(no: String): JSONObject? = ones[no.replace(Regex("\\s"), "")]

    fun oneLoad(pid: String, no0: String, then: (() -> Unit)? = null) {
        val no = no0.replace(Regex("\\s"), "")
        Thread({
            val j = try { LawApi.paperOne(pid, no) } catch (e: Throwable) {
                JSONObject().put("name", PPaper.subject(no)).put("no", no).put("state", "err").put("why", LawUi.friendlyError(e))
            }
            if (no.isNotEmpty()) ones[no] = j
            changed()
            if (then != null) RtUi.main.post(then)
        }, "paper-one").start()
    }

    internal fun putOneForTest(no: String, o: JSONObject) { ones[no] = o }

    internal fun setDocForTest(n: String, text: String) {
        val d = doc(n); d.text = PPaperEdit.nl(text); d.loaded = true; d.exists = true
    }

    /** 오른쪽 판 [종이 묶음] 탭 이름에 붙일 이 판례 후보 수 */
    fun candCount(no: String): Int {
        val o = one(no) ?: return 0
        return if (o.optString("no") == no.replace(Regex("\\s"), "")) (o.opt("cands")?.toString()?.toDoubleOrNull()?.toInt() ?: 0) else 0
    }

    /** 판결 읽기 답이 막 온 뒤: 후보 수가 보일 때까지 2초마다 몇 번 더 봐요 */
    fun countSoon(pid: String, no: String, tries: Int) {
        oneLoad(pid, no) {
            val o = one(no) ?: return@oneLoad
            val n = { k: String -> o.opt(k)?.toString()?.toDoubleOrNull() ?: 0.0 }
            if (tries <= 0 || n("cands") > 0 || n("kept") > 0 || o.optString("state") in listOf("off", "fail", "err") || o.optBoolean("done")) return@oneLoad
            RtUi.main.postDelayed({ countSoon(pid, no, tries - 1) }, 2000)
        }
    }

    /** PDF 상태·후보를 못 만든 판례를 새로 받고, 다른 곳에서 바뀐 과목 글은 다시 읽어요 */
    fun poll(cur: String) {
        Thread({
            try {
                val j = LawApi.paperFiles()
                j.optJSONObject("pdf")?.let { pdf = it }
                j.optJSONArray("fail")?.let { fail = it }
                val d = doc(cur)
                val fs = j.optJSONArray("files")
                var f: JSONObject? = null
                if (fs != null) for (i in 0 until fs.length()) fs.optJSONObject(i)?.let { if (it.optString("name") == cur) f = it }
                val ff = f
                if (ff != null && d.loaded && busy == 0 && ff.opt("at")?.toString() != d.seen.toString()) { load(cur); return@Thread }
            } catch (_: Throwable) { }
            changed()
        }, "paper-poll").start()
    }

    /** 고침 하나를 차례에 넣어요. after는 저장이 끝난 뒤 메인 스레드에서 불려요. */
    fun change(n: String, op: PPaperEdit.Op, after: (() -> Unit)? = null) {
        q.execute {
            save(n, op)
            if (after != null) RtUi.main.post(after)
        }
    }

    /** 앞서 넣은 고침이 다 저장된 뒤 메인 스레드에서 fn */
    fun afterQueue(fn: () -> Unit) { q.execute { RtUi.main.post(fn) } }

    private fun write(n: String, text: String, base: String, force: Boolean): JSONObject {
        val j = LawApi.paperWrite(n, text, base, force)
        if (j.has("error") && !j.optBoolean("ok") && !j.optBoolean("conflict")) throw IllegalStateException(j.optString("error"))
        return j
    }

    private fun save(n: String, op: PPaperEdit.Op) {
        val d = doc(n)
        busy++; changed()
        try {
            val before = d.text
            var text: String
            if (op.t == "set" || op.t == "force") text = op.text
            else {
                val b = PPaperEdit.parse(before)
                if (!PPaperEdit.apply(b, op)) { msg = "고칠 자리를 찾지 못했어요. 다른 곳에서 바뀌었을 수 있어요."; return }
                text = PPaperEdit.dump(b)
            }
            if (text == before) return
            var j = write(n, text, d.hash, op.t == "force")
            if (j.optBoolean("conflict")) {
                val cur = PPaperEdit.nl(j.optString("text")); val b = PPaperEdit.parse(cur); setDoc(d, j, cur)
                if (op.t != "set" && PPaperEdit.apply(b, op)) { text = PPaperEdit.dump(b); j = write(n, text, j.optString("hash"), false) }
                if (j.optBoolean("conflict")) {
                    if (j.has("text")) setDoc(d, j, PPaperEdit.nl(j.optString("text")))
                    msg = if (op.t == "set") "다른 곳에서 글이 바뀌어 되돌리지 못했어요. 지금 글을 보여 드려요."
                    else "다른 곳에서 같은 자리가 바뀌어 방금 고친 것을 넣지 못했어요. 지금 글을 보여 드려요."
                    lost = if (op.t == "set") null else Pair(n, text)
                    return
                }
            }
            if (op.t != "set") d.undo.add(if (d.text == before) before else d.text)
            setDoc(d, j, text); msg = ""; lost = null
            val p = JSONObject((pdf.optJSONObject(n) ?: JSONObject()).toString()).put("state", "building")
            pdf = JSONObject(pdf.toString()).put(n, p)
            RtUi.main.postDelayed({ poll(n) }, 4000)
        } catch (e: Throwable) {
            msg = "저장하지 못했어요: ${LawUi.friendlyError(e)}"
        } finally {
            busy--
            for ((no, o) in ones) if (o.optString("name") == n) oneLoad("", no)
            changed()
        }
    }

    /** [되돌리기]: 이 과목에서 한 고침을 하나 되돌려요 */
    fun undo(n: String) {
        val d = doc(n)
        if (d.undo.isEmpty()) return
        val prev = d.undo.removeAt(d.undo.size - 1)
        changed()
        change(n, PPaperEdit.Op("set", text = prev))
    }

    /** 이어지는 묶음(group)을 후보 맨 위로 올려 한 번 깜빡여요 */
    fun mark(group: Int) {
        top = if (group > 0) group else 0
        blink = top
        blinkOff?.let { RtUi.main.removeCallbacks(it) }
        val r = Runnable { blink = 0; changed() }
        blinkOff = r
        RtUi.main.postDelayed(r, 1500)
        changed()
    }

    /** 오른쪽 판 [종이 묶음] 탭에서 이어지는 묶음을 맨 위로 올려 깜빡이고 가운데로 */
    fun mark(view: View, group: Int) {
        mark(group)
        view.postDelayed({ view.findViewWithTag<View>("pp:hot")?.let { RtUi.scrollTo(it, true) } }, 120)
    }

    /** 오른쪽 판 [종이 묶음] 탭 몸통: 이 판례가 종이에 든 묶음, 후보, [종이 묶음 전체 보기] */
    fun paneView(ctx: Context, nav: LawNav, pid: String, no: String): LinearLayout = PaperPane(ctx, nav, pid, no.replace(Regex("\\s"), ""))

    /** 그 판례가 종이에 없을 때 묶음 자리에 보여 줄 까닭 한 줄 */
    fun whyText(o: JSONObject?, drop: Boolean): String {
        val st = o?.optString("state") ?: ""
        return when {
            drop || st == "cand" -> "아직 고른 묶음이 없어요. 아래 후보의 시간 단추([선택형]·[사례형]·[기록형])를 누르면 그 시간 종이에 들어가요."
            st == "fail" -> RtUi.str(o, "why").ifEmpty { "후보를 만들지 못했어요." }
            st == "off" -> "종이 묶음에 모으기가 꺼져 있어요."
            st == "err" -> "이 판례가 종이에 들어갔는지 확인하지 못했어요: " + RtUi.str(o, "why")
            o?.optBoolean("done") == true -> "이 판례의 묶음이 종이에도 후보에도 남아 있지 않아요."
            else -> "아직 후보를 만들지 않았어요. 사실·적용을 물으면 후보가 생겨요."
        }
    }

    /** 창 아래 줄: 저장 상태와 PDF 상태 */
    fun info(n: String): String {
        val p = pdf.optJSONObject(n) ?: JSONObject()
        val fs = p.optJSONArray("files")
        val pdfName = if (fs != null && fs.length() > 0) (0 until fs.length()).joinToString(", ") { fs.optString(it) } else RtUi.str(p, "file").ifEmpty { "종이 묶음\\$n.pdf" }
        var t = if (busy > 0) "저장하는 중이에요." else "고치면 저절로 저장돼요."
        val where = RtUi.str(p, "place").ifEmpty { "구글 드라이브" }
        val st = p.optString("state")
        val at = p.opt("at")?.toString()?.toDoubleOrNull() ?: 0.0
        if (st == "building") t += " $where PDF($pdfName)를 만드는 중이에요."
        else if (st == "error" || st == "error-drive") t += " $where PDF를 못 만들었어요: ${RtUi.str(p, "err")}"
        else if (at > 0) t += " $where $pdfName: ${RtUi.lqDate(at)}에 만듦."
        return t
    }
}

/** 종이 묶음 글을 그리는 곳(창·탭·오른쪽 판 공통) */
internal object PaperDraw {
    private val HEAD = Regex("^(.*?)\\s+(\\d{4}\\.\\s*\\d{1,2}\\.\\s*\\d{1,2}\\.)\\s+선고\\s+(\\S+)\\s*(.*)$")
    private val CLS = mapOf("주제" to 1, "결론" to 2, "논거" to 3, "예외" to 4)
    val C_HOT = Color.argb(33, 30, 79, 216)

    /** 글 한 줄: **키워드**는 굵게, {주제}는 밑줄. 표시 글자는 보이지 않아요. */
    fun md2span(t: String): SpannableStringBuilder {
        val sb = SpannableStringBuilder()
        var s = t
        val bold = Regex("\\*\\*(.+?)\\*\\*")
        var at = 0
        val tmp = SpannableStringBuilder()
        for (m in bold.findAll(s)) {
            tmp.append(s.substring(at, m.range.first).replace("**", ""))
            val a = tmp.length
            tmp.append(m.groupValues[1])
            tmp.setSpan(StyleSpan(Typeface.BOLD), a, tmp.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            at = m.range.last + 1
        }
        tmp.append(s.substring(at).replace("**", ""))
        s = tmp.toString()
        var i = 0
        val und = Regex("\\{([^{}]+)\\}")
        var last = 0
        for (m in und.findAll(s)) {
            sb.append(tmp.subSequence(last, m.range.first))
            val a = sb.length
            sb.append(tmp.subSequence(m.range.first + 1, m.range.last))
            sb.setSpan(UnderlineSpan(), a, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            last = m.range.last + 1
            i++
        }
        sb.append(tmp.subSequence(last, tmp.length))
        return sb
    }

    /** 고친 글(굵게·밑줄이 든 글) → MD 한 줄 */
    fun span2md(e: Spanned): String {
        val n = e.length
        val sb = StringBuilder()
        var i = 0
        fun b(k: Int) = e.getSpans(k, k + 1, StyleSpan::class.java).any { (it.style and Typeface.BOLD) != 0 }
        fun u(k: Int) = e.getSpans(k, k + 1, UnderlineSpan::class.java).isNotEmpty()
        while (i < n) {
            val bb = b(i); val uu = u(i)
            var j = i + 1
            while (j < n && b(j) == bb && u(j) == uu) j++
            var v = e.subSequence(i, j).toString().replace('\n', ' ')
            if (bb) v = "\u0001" + v + "\u0002"
            if (uu) v = "\u0003" + v + "\u0004"
            sb.append(v)
            i = j
        }
        var out = sb.toString()
        out = out.replace(Regex("\u0004(\\s*)\u0003"), "$1").replace(Regex("\u0002(\\s*)\u0001"), "$1").replace(Regex("[\\s ]+"), " ").replace("**", "")
        out = Regex("\u0001([^\u0002]*)\u0002").replace(out) { m ->
            val x = m.groupValues[1]
            val mm = Regex("^([\\s\\p{P}\\p{S}]*)([\\s\\S]*?)([\\s\\p{P}\\p{S}]*)$").find(x)
            if (mm != null && mm.groupValues[2].isNotEmpty()) mm.groupValues[1] + "**" + mm.groupValues[2] + "**" + mm.groupValues[3] else x
        }
        out = Regex("\u0003([^\u0004]*)\u0004").replace(out) { m ->
            val x = m.groupValues[1]
            val mm = Regex("^(\\s*)([\\s\\S]*?)(\\s*)$").find(x)
            if (mm != null && mm.groupValues[2].isNotEmpty()) mm.groupValues[1] + "{" + mm.groupValues[2] + "}" + mm.groupValues[3] else x
        }
        return out.replace(Regex("[\u0001-\u0004]"), "").replace(Regex("\\s+"), " ").trim()
    }

    /** 판례 머리: 사건번호는 크게, 법원·날짜·판결 종류는 작게 */
    fun head(ctx: Context, h: String, right: View?): View {
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
        }
        val line = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val m = HEAD.find(h)
        val sb = SpannableStringBuilder()
        if (m != null) {
            sb.append(m.groupValues[3])
            sb.setSpan(android.text.style.AbsoluteSizeSpan(RtUi.sp(17f).toInt(), true), 0, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            sb.setSpan(StyleSpan(Typeface.BOLD), 0, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            val meta = listOf(m.groupValues[1], m.groupValues[2], m.groupValues[4]).filter { it.isNotEmpty() }.joinToString(" ")
            if (meta.isNotEmpty()) {
                sb.append("   ")
                val a = sb.length
                sb.append(meta)
                sb.setSpan(android.text.style.AbsoluteSizeSpan(RtUi.sp(12f).toInt(), true), a, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                sb.setSpan(ForegroundColorSpan(LawUi.SUBTLE), a, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        } else {
            sb.append(md2span(h))
            sb.setSpan(android.text.style.AbsoluteSizeSpan(RtUi.sp(17f).toInt(), true), 0, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            sb.setSpan(StyleSpan(Typeface.BOLD), 0, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        line.addView(RtUi.text(ctx, sb, 15f, LawUi.TEXT, 800, 1.3f, false), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (right != null) line.addView(right)
        row.addView(line, RtUi.lp(0f, 4f, ctx))
        row.addView(View(ctx).apply { setBackgroundColor(LawUi.TEXT) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, RtUi.dp(ctx, 2f)))
        row.layoutParams = RtUi.lp(0f, 2f, ctx)
        return row
    }

    /** 이름표 칸(주제 실선, 결론 굵은 실선, 논거 점선, 예외 끊은 선) */
    private fun tag(ctx: Context, k: String): View {
        val tv = TextView(ctx).apply {
            LawFonts.apply(this, 700)
            text = k
            setTextSize(TypedValue.COMPLEX_UNIT_SP, RtUi.sp(12f))
            setTextColor(LawUi.TEXT)
            gravity = Gravity.CENTER
            setPadding(0, RtUi.dp(ctx, 1f), 0, RtUi.dp(ctx, 1f))
        }
        val d = ctx.resources.displayMetrics.density
        val bg = GradientDrawable().apply { cornerRadius = 4f * d; setColor(Color.TRANSPARENT) }
        when (CLS[k]) {
            1 -> bg.setStroke((1 * d).toInt().coerceAtLeast(1), LawUi.TEXT)
            2 -> bg.setStroke((2 * d).toInt(), LawUi.TEXT)
            3 -> bg.setStroke((1 * d).toInt().coerceAtLeast(1), LawUi.TEXT, 1.5f * d, 1.5f * d)
            4 -> bg.setStroke((1 * d).toInt().coerceAtLeast(1), LawUi.TEXT, 4f * d, 2.5f * d)
        }
        if (k.isNotEmpty()) tv.background = bg
        return tv
    }

    /** 묶음 줄들. 이름표 없는 묶음은 한 문단으로 흐르고 '· 적용 ①' 줄은 작게. onTap이 있으면 줄을 눌러 고쳐요. */
    fun rows(ctx: Context, b: List<Pair<String, String>>, keyOf: (Int) -> String, onTap: ((View, Int, Float, Float) -> Unit)?): List<View> {
        val flow = b.none { it.first.isNotEmpty() }
        return b.mapIndexed { li, x ->
            val ap = flow && Regex("^·\\s*적용").containsMatchIn(x.second)
            val tv = RtText(ctx).apply {
                LawFonts.apply(this, 400)
                text = md2span(x.second)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, RtUi.sp(if (ap) 13f else 15f))
                setTextColor(if (ap) LawUi.SUBTLE else LawUi.TEXT)
                setLineSpacing(0f, 1.6f)
                minHeight = RtUi.dp(ctx, 26f)
                tag = keyOf(li)
                setPadding(RtUi.dp(ctx, 5f), RtUi.dp(ctx, 3f), RtUi.dp(ctx, 5f), RtUi.dp(ctx, 3f))
                if (onTap != null) {
                    var tx = 0f; var ty = 0f
                    setOnTouchListener { _, ev -> if (ev.actionMasked == MotionEvent.ACTION_DOWN) { tx = ev.x; ty = ev.y }; false }
                    setOnClickListener { v -> onTap(v, li, tx, ty) }
                    background = RtUi.btnBg(ctx, false)
                }
            }
            if (flow) tv.apply { layoutParams = RtUi.lp(0f, 4f, ctx) }
            else LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                addView(tag(ctx, x.first), LinearLayout.LayoutParams(RtUi.dp(ctx, 44f), ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = RtUi.dp(ctx, 5f); rightMargin = RtUi.dp(ctx, 5f) })
                addView(tv, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                layoutParams = RtUi.lp(0f, 4f, ctx)
            }
        }
    }

    /** 시간 단추 하나(켜진 것은 파란 바탕) */
    fun secBtn(ctx: Context, name: String, on: Boolean, onClick: () -> Unit): TextView = TextView(ctx).apply {
        LawFonts.apply(this, 500)
        text = PPaperEdit.secBtn(name)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, RtUi.sp(12f))
        setTextColor(if (on) Color.WHITE else LawUi.SUBTLE)
        gravity = Gravity.CENTER
        minHeight = RtUi.dp(ctx, 36f)
        setPadding(RtUi.dp(ctx, 7f), RtUi.dp(ctx, 1f), RtUi.dp(ctx, 7f), RtUi.dp(ctx, 1f))
        background = if (on) RtUi.btnBg(ctx, false, LawUi.ACCENT, LawUi.ACCENT) else RtUi.btnBg(ctx, false, LawUi.DOC_PAPER, LawUi.LINE)
        tooltipText = "$name: " + if (on) "누르면 이 시간 종이에서 빼요" else "누르면 이 시간 종이에 넣어요"
        setOnClickListener { onClick() }
    }

    /** 깜빡임: 한 번 파랗게 물들었다 사라져요 */
    fun hot(v: View) {
        v.tag = "pp:hot"
        val anim = ValueAnimator.ofFloat(0f, 1f).setDuration(1400)
        anim.addUpdateListener { a ->
            val f = a.animatedValue as Float
            val alpha = if (f < 0.5f) 1f else (1f - (f - 0.5f) / 0.5f)
            v.setBackgroundColor(Color.argb((33 * alpha).toInt(), 30, 79, 216))
        }
        anim.start()
    }
}

/**
 * 종이 묶음 칸 하나(창·탭·오른쪽 판이 같이 쓰는 그리기와 단추). 고침은 '판례 번호 + 묶음 글'로 적어 LawPaper에 넘겨요.
 */
internal abstract class PaperBody(ctx: Context, protected val nav: LawNav) : LinearLayout(ctx) {
    /** 지금 보는 과목 */
    abstract val subj: String
    /** 줄을 눌러 고칠 수 있는지(창·탭만) */
    open val canEdit: Boolean get() = false
    protected open fun beforeAct(): Boolean = true

    init { orientation = VERTICAL }

    protected fun say(t: String) { nav.showNotice(t) }

    protected fun book(): PPaperEdit.Book = PPaperEdit.ensureSecs(PPaperEdit.parse(LawPaper.doc(subj).text))

    /** 단추 일: 고치던 줄을 먼저 저장하고, 앞선 저장이 끝난 뒤에 해요 */
    protected fun act(fn: () -> Unit) {
        if (!beforeAct()) return
        LawPaper.afterQueue(fn)
    }

    protected fun secToggle(secName: String, no: String, md: String, fromDrop: Boolean) = act {
        val d = book()
        val x = PPaperEdit.secOf(d, secName) ?: return@act
        val on = !fromDrop && PPaperEdit.locate(x.cases, no, md) != null
        if (on) {
            val other = PPaperEdit.conts(d).any { y -> y.cases !== x.cases && PPaperEdit.locate(y.cases, no, md) != null }
            LawPaper.change(subj, PPaperEdit.Op("unput", no = no, blk = md, sec = secName))
            say("'$secName'에서 뺐어요." + if (other) "" else " 다른 시간에도 없어서 후보로 옮겼어요.")
        } else {
            LawPaper.change(subj, PPaperEdit.Op("put", no = no, blk = md, sec = secName))
            say("'$secName' 종이에 넣었어요. PDF도 새로 만들어요.")
        }
    }

    protected fun dropBlk(no: String, md: String) = act {
        LawPaper.change(subj, PPaperEdit.Op("drop", no = no, blk = md))
        say("이 묶음을 종이에서 빼서 후보로 옮겼어요. [되돌리기]나 후보의 시간 단추로 되돌릴 수 있어요.")
    }

    protected fun dropCase(no: String, sec: String?) = act {
        LawPaper.change(subj, PPaperEdit.Op("dropcase", no = no, sec = sec))
        say(if (sec != null) "이 판례를 '$sec'에서 뺐어요. 다른 시간에도 없는 묶음은 후보로 옮겼어요." else "이 판례를 종이에서 빼서 후보로 옮겼어요. [되돌리기]나 후보의 시간 단추로 되돌릴 수 있어요.")
    }

    /** 묶음 아래 단추 줄: (나누기 전 이름표) 시간 단추들 ([빼기]) */
    protected fun actRow(ctx: Context, d: PPaperEdit.Book, no: String, md: String, fromDrop: Boolean, old: Boolean, dropBtn: Boolean, dropTip: String): View {
        val row = LinearLayout(ctx).apply { orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        if (old) row.addView(TextView(ctx).apply {
            LawFonts.apply(this, 400)
            text = "나누기 전"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, RtUi.sp(11.5f))
            setTextColor(LawUi.SUBTLE)
            background = LawUi.roundBg(ctx, Color.TRANSPARENT, LawUi.LINE, 4f)
            setPadding(RtUi.dp(ctx, 5f), 0, RtUi.dp(ctx, 5f), 0)
            tooltipText = "21판까지 종이에 넣은 묶음이에요. 시간 단추를 누르면 그 시간 종이로 옮겨요"
        })
        row.addView(View(ctx), LayoutParams(0, 1, 1f))
        val fl = LawFlowLayout(ctx, 3f, 3f)
        for (x in d.main.secs) {
            val on = !fromDrop && PPaperEdit.locate(x.cases, no, md) != null
            val nm = x.name
            fl.addView(PaperDraw.secBtn(ctx, nm, on) { secToggle(nm, no, md, fromDrop) })
        }
        if (dropBtn) fl.addView(RtUi.wbtn(ctx, "빼기", dropTip) { dropBlk(no, md) })
        row.addView(fl)
        return row
    }

    /** 묶음 하나(줄들 + 단추 줄) */
    protected fun blk(ctx: Context, d: PPaperEdit.Book, b: List<Pair<String, String>>, no: String, keyBase: String, fromDrop: Boolean,
                      old: Boolean, dropBtn: Boolean, dropTip: String, last: Boolean): LinearLayout {
        val md = PPaperEdit.md(b)
        val box = LinearLayout(ctx).apply { orientation = VERTICAL; setPadding(0, RtUi.dp(ctx, 8f), 0, RtUi.dp(ctx, 4f)) }
        val tap: ((View, Int, Float, Float) -> Unit)? = if (canEdit && !fromDrop) { v, li, x, y -> startEdit(v, no, md, li, b[li].second, x, y) } else null
        for (r in PaperDraw.rows(ctx, b, { li -> "$keyBase:$li" }, tap)) box.addView(r)
        box.addView(actRow(ctx, d, no, md, fromDrop, old, dropBtn, dropTip))
        if (fromDrop && LawPaper.blink > 0 && PPaperEdit.group(b) == LawPaper.blink) PaperDraw.hot(box)
        val wrap = LinearLayout(ctx).apply { orientation = VERTICAL }
        wrap.addView(box)
        if (!last) wrap.addView(View(ctx).apply { setBackgroundColor(LawUi.LINE) }, LayoutParams(LayoutParams.MATCH_PARENT, 1))
        return wrap
    }

    protected open fun startEdit(v: View, no: String, md: String, li: Int, old: String, x: Float, y: Float) {}

    protected fun caseBox(ctx: Context, panel: Boolean): LinearLayout =
        RtUi.box(ctx, if (panel) LawUi.PANEL else LawUi.DOC_PAPER, LawUi.LINE, 10f, 12f, 8f).apply {
            setPadding(RtUi.dp(ctx, 12f), RtUi.dp(ctx, 8f), RtUi.dp(ctx, 12f), RtUi.dp(ctx, 4f))
            layoutParams = RtUi.lp(0f, 10f, ctx)
        }

    /** 종이 쪽 판례 하나(창의 전체 보기) */
    protected fun mainCase(ctx: Context, d: PPaperEdit.Book, c: PPaper.Case, s: Int, sec: String?): View {
        val box = caseBox(ctx, false)
        val no = PPaperEdit.no(c.head)
        box.addView(PaperDraw.head(ctx, c.head, RtUi.wbtn(ctx, "판례 빼기",
            if (s < 0) "이 판례를 종이에서 통째로 빼서 아래 후보로 옮겨요" else "이 판례를 이 시간 종이에서 빼요. 다른 시간에도 없는 묶음은 후보로 가요") { dropCase(no, sec) }))
        c.blocks.forEachIndexed { bi, b ->
            box.addView(blk(ctx, d, b, no, "m:$s:${PPaperEdit.no(c.head)}:$bi", false, false, s < 0, "이 묶음을 종이에서 빼서 아래 후보로 옮겨요", bi == c.blocks.size - 1))
        }
        return box
    }

    /** 후보 쪽 판례 하나: [종이 묶음 후보 보기]로 고른 묶음이 맨 위로 */
    protected fun dropCaseView(ctx: Context, d: PPaperEdit.Book, c: PPaper.Case): View {
        val box = caseBox(ctx, true)
        val no = PPaperEdit.no(c.head)
        box.addView(PaperDraw.head(ctx, c.head, null))
        val ix = c.blocks.indices.toMutableList()
        if (LawPaper.top > 0) ix.sortBy { bi -> if (PPaperEdit.group(c.blocks[bi]) == LawPaper.top) 0 else 1 }
        ix.forEachIndexed { k, bi -> box.addView(blk(ctx, d, c.blocks[bi], no, "d:$bi", true, false, false, "", k == ix.size - 1)) }
        return box
    }

    /** 한 판례의 종이 묶음(이 판례만·오른쪽 판): 같은 묶음은 한 번만, 들어 있는 시간 단추가 켜져요 */
    protected fun oneCase(ctx: Context, d: PPaperEdit.Book, no: String): View? {
        val seen = HashSet<String>()
        var head = ""
        val items = ArrayList<Triple<List<Pair<String, String>>, Int, Int>>()
        PPaperEdit.conts(d).forEachIndexed { k, ct ->
            for (c in ct.cases) {
                if (PPaperEdit.no(c.head) != no) continue
                if (head.isEmpty()) head = c.head
                c.blocks.forEachIndexed { bi, b -> if (seen.add(PPaperEdit.md(b))) items.add(Triple(b, k - 1, bi)) }
            }
        }
        if (items.isEmpty()) return null
        val box = caseBox(ctx, false)
        box.addView(PaperDraw.head(ctx, head, null))
        items.forEachIndexed { i, (b, s, bi) ->
            box.addView(blk(ctx, d, b, no, "m:$s:$no:$bi", false, s < 0, true, "이 묶음을 모든 시간 종이에서 빼서 아래 후보로 옮겨요", i == items.size - 1))
        }
        return box
    }

    protected fun emptyLine(ctx: Context, t: String): TextView = RtUi.text(ctx, t, 14f, LawUi.SUBTLE, 400, 1.8f).apply {
        setPadding(RtUi.dp(ctx, 4f), RtUi.dp(ctx, 16f), RtUi.dp(ctx, 4f), RtUi.dp(ctx, 16f))
    }

    /** 이 판례의 후보 판례들 */
    protected fun dropOf(d: PPaperEdit.Book, no: String?): List<PPaper.Case> =
        d.drop.cases.filter { it.blocks.isNotEmpty() && (no == null || PPaperEdit.no(it.head) == no) }
}

/** 오른쪽 판 [종이 묶음] 탭 몸통(글은 고치지 않아요) */
internal class PaperPane(ctx: Context, nav: LawNav, private val pid: String, private val no: String) : PaperBody(ctx, nav) {
    private var cur = PPaper.subject(no)
    override val subj: String get() = cur
    private val listener: () -> Unit = { render() }
    private var loading = true

    init {
        LawFonts.init(ctx)
        render()
        if (no.isNotEmpty()) LawPaper.oneLoad(pid, no) {
            LawPaper.one(no)?.optString("name")?.let { n -> if (n in LawPaper.names) cur = n }
            loading = false
            val d = LawPaper.doc(cur)
            if (!d.loaded && LawPaper.busy == 0) LawPaper.load(cur) else render()
        } else loading = false
    }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); LawPaper.addListener(listener); render() }
    override fun onDetachedFromWindow() { LawPaper.removeListener(listener); super.onDetachedFromWindow() }

    fun render() {
        val ctx = context
        removeAllViews()
        if (no.isEmpty()) { addView(RtUi.empty(ctx, "판례를 열면 이 판례의 후보가 여기에 나와요.", 14f)); bottom(ctx); return }
        val one = LawPaper.one(no)
        val doc = LawPaper.doc(cur)
        if (loading || one == null || !doc.loaded) { addView(RtUi.empty(ctx, "불러오는 중이에요.", 14f)); bottom(ctx); return }
        val d = book()
        val dc = dropOf(d, no)
        val nd = dc.sumOf { it.blocks.size }
        addView(RtUi.h2s(ctx, "$cur 종이에 든 묶음"))
        addView(oneCase(ctx, d, no) ?: emptyLine(ctx, LawPaper.whyText(one, nd > 0)))
        addView(RtUi.h2s(ctx, "후보 ${nd}개 · 종이에는 안 나와요"))
        if (nd > 0) for (c in dc) addView(dropCaseView(ctx, d, c)) else addView(emptyLine(ctx, "이 판례의 후보가 없어요."))
        bottom(ctx)
    }

    private fun bottom(ctx: Context) {
        val fl = LawFlowLayout(ctx, 10f, 6f)
        fl.addView(RtUi.btn(ctx, "종이 묶음 전체 보기") {
            val more = nav as? LawNavMore
            if (more != null) more.openPaperWindow(false, 0) else nav.openPaper(cur)
        })
        fl.addView(RtUi.text(ctx, "이 과목 종이에 든 묶음을 모두 보고 글을 고치려면 창에서 봐요.", 12.5f, LawUi.SUBTLE, 400, 1.4f, false))
        addView(fl, RtUi.lp(4f, 10f, ctx))
    }
}

/** 줄 고치기 칸: 붙여넣기는 빈칸을 하나로 줄인 글자만 넣어요 */
internal class PpEdit(ctx: Context) : EditText(ctx) {
    override fun onTextContextMenuItem(id: Int): Boolean {
        if (id == android.R.id.paste || id == android.R.id.pasteAsPlainText) {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
            val t = cm?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString() ?: ""
            val v = t.replace(Regex("\\s+"), " ")
            val a = max(0, min(selectionStart, selectionEnd)); val b = max(0, max(selectionStart, selectionEnd))
            text.replace(a, b, v)
            return true
        }
        return super.onTextContextMenuItem(id)
    }
}

/**
 * 종이 묶음 창(판례 화면 위)과 종이 묶음 탭. 과목 탭, '이 판례만'·전체 보기, 시간 칸, 후보, 되돌리기.
 * 줄을 누르면 그 줄을 고쳐요([굵게] [보통] [완료] [그만두기], Enter·다른 곳 누르기 = 완료, Esc = 그만두기). 고치면 저절로 저장돼요.
 */
class LawPaperView(
    ctx: Context,
    nav: LawNav,
    autoLoad: Boolean = true,
    private val windowMode: Boolean = false,
    private val onClose: (() -> Unit)? = null
) : LinearLayout(ctx), LawDestroyable {
    private val body = Body(ctx, nav)
    private val alive = AtomicBoolean(true)
    private val pollTick = object : Runnable {
        override fun run() {
            if (!alive.get()) return
            if (isShown) body.poll()
            postDelayed(this, 5000)
        }
    }

    init {
        LawFonts.init(ctx)
        orientation = VERTICAL
        addView(body, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        if (autoLoad) body.open()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        body.attach(true)
        removeCallbacks(pollTick); postDelayed(pollTick, 5000)
        if (windowMode) LawView.setPaperWindowOpen(context, true)
    }

    override fun onDetachedFromWindow() {
        body.attach(false)
        removeCallbacks(pollTick)
        super.onDetachedFromWindow()
    }

    override fun destroy() { alive.set(false); body.attach(false); removeCallbacks(pollTick) }

    /** 과목 탭을 그 과목으로(탭에서 [종이 묶음]을 다시 누를 때) */
    fun loadSubject(name: String, focusCaseNo: String = "") { body.setSubject(name) }

    /** 창을 연 채 다른 판례를 열면 '이 판례만'이 그 판례로 따라가요 */
    fun followCase(pid: String, no: String) { body.follow(pid, no) }

    /** 창을 열 때: onlyThis면 '이 판례만'으로, group이 있으면 그 묶음을 후보 맨 위로 올려 깜빡여요 */
    fun show(onlyThis: Boolean, group: Int) { body.show(onlyThis, group) }

    internal fun bindForTest(subject: String, mdText: String, filterNo: String = "", pdfStatus: String = "") {
        LawPaper.setDocForTest(subject, mdText)
        body.bindForTest(subject, filterNo)
    }

    /** PDF 상태 한 줄(아래 줄 글과 같은 말) */
    internal fun formatPdfStatusText(pdf: JSONObject?): String {
        val p = pdf ?: JSONObject()
        val where = RtUi.str(p, "place").ifEmpty { "구글 드라이브" }
        return when (p.optString("state")) {
            "building" -> "$where PDF를 만드는 중이에요."
            "error", "error-drive" -> "$where PDF를 못 만들었어요: ${RtUi.str(p, "err")}"
            else -> { val at = p.opt("at")?.toString()?.toDoubleOrNull() ?: 0.0; if (at > 0) "$where PDF: ${RtUi.lqDate(at)}에 만듦." else "" }
        }
    }

    private inner class Body(ctx: Context, nav: LawNav) : PaperBody(ctx, nav) {
        var cur: String = LawView.ppCur(ctx).takeIf { it in LawPaper.names } ?: LawPaper.names.first()
        override val subj: String get() = cur
        override val canEdit: Boolean get() = true
        var only = if (windowMode) LawView.ppOnly(ctx) else false
        var casePid = ""; var caseNo = ""
        var dropOpen = false; var oneOpen = true; var failOpen = false
        private var edit: Triple<PpEdit, View, PPaperEdit.Op>? = null
        private var secEditing = false
        private var pendingFocus = ""
        private val listener: () -> Unit = { render() }

        private val top = LinearLayout(ctx).apply {
            orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(RtUi.dp(ctx, 14f), RtUi.dp(ctx, 4f), RtUi.dp(ctx, 8f), RtUi.dp(ctx, 4f))
        }
        private val leftBar = LawFlowLayout(ctx, 4f, 2f)
        private val rightBar = LinearLayout(ctx).apply { orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        private val msgBox = LinearLayout(ctx).apply { orientation = VERTICAL; setPadding(RtUi.dp(ctx, 14f), RtUi.dp(ctx, 6f), RtUi.dp(ctx, 14f), 0) }
        private val failBox = LinearLayout(ctx).apply { orientation = VERTICAL; setPadding(RtUi.dp(ctx, 14f), RtUi.dp(ctx, 6f), RtUi.dp(ctx, 14f), 0) }
        private val scroll = ScrollView(ctx)
        private val col: LinearLayout = if (windowMode) LinearLayout(ctx).apply { orientation = VERTICAL } else CenterCol(ctx, 900f, 14f)
        private val list = LinearLayout(ctx).apply { orientation = VERTICAL }
        private val drop = LinearLayout(ctx).apply { orientation = VERTICAL }
        private val infoTv = RtUi.text(ctx, "", 12f, LawUi.SUBTLE, 400, 1.5f, false).apply {
            setPadding(RtUi.dp(ctx, 14f), RtUi.dp(ctx, 5f), RtUi.dp(ctx, 14f), RtUi.dp(ctx, 7f))
        }

        init {
            setBackgroundColor(LawUi.PANEL)
            top.addView(leftBar, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            top.addView(rightBar)
            addView(top)
            addView(View(ctx).apply { setBackgroundColor(LawUi.LINE) }, LayoutParams(LayoutParams.MATCH_PARENT, 1))
            addView(msgBox); addView(failBox)
            col.setPadding(if (windowMode) RtUi.dp(ctx, 14f) else col.paddingLeft, RtUi.dp(ctx, 10f), if (windowMode) RtUi.dp(ctx, 14f) else col.paddingRight, RtUi.dp(ctx, 18f))
            col.addView(list); col.addView(drop, RtUi.lp(6f, 0f, ctx))
            scroll.addView(col, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(scroll, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
            addView(View(ctx).apply { setBackgroundColor(LawUi.LINE) }, LayoutParams(LayoutParams.MATCH_PARENT, 1))
            addView(infoTv)
        }

        fun attach(on: Boolean) { if (on) { LawPaper.addListener(listener); render() } else LawPaper.removeListener(listener) }

        private val onlyOn: Boolean get() = only && caseNo.isNotEmpty()

        /** 창의 과목·보기 모양만 적어요. 탭은 판례 화면의 보기 상태를 읽기만 해요. */
        private fun keep() { if (windowMode) { LawView.setPpCur(context, cur); LawView.setPpOnly(context, only) } }

        fun open() {
            render()
            if (onlyOn) {
                LawPaper.oneLoad(casePid, caseNo) {
                    LawPaper.one(caseNo)?.optString("name")?.let { n -> if (n in LawPaper.names) cur = n }
                    render(); LawPaper.load(cur); LawPaper.poll(cur)
                }
            } else { LawPaper.load(cur); LawPaper.poll(cur) }
        }

        fun show(onlyThis: Boolean, group: Int) {
            // [종이 묶음 후보 보기]: 후보 칸을 펼치고, 이어지는 묶음이 없으면(0) 앞서 올린 묶음도 제자리로 돌려요
            if (onlyThis) { oneOpen = true; LawPaper.mark(group) } else if (group > 0) LawPaper.mark(group)
            if (onlyThis && !only) { only = true; dropOpen = false; keep() }
            oneSync()
            postDelayed({ findViewWithTag<View>("pp:hot")?.let { RtUi.scrollTo(it, true) } }, 300)
        }

        fun setSubject(n: String) {
            if (n !in LawPaper.names) return
            act {
                if (n == cur && LawPaper.doc(n).loaded) return@act
                cur = n; LawPaper.msg = ""; LawPaper.lost = null; scroll.scrollTo(0, 0); keep(); render(); LawPaper.load(cur)
            }
        }

        fun follow(pid: String, no: String) {
            casePid = pid; caseNo = no.replace(Regex("\\s"), "")
            oneOpen = true; LawPaper.top = 0; LawPaper.blink = 0
            if (!onlyOn) { render(); if (caseNo.isNotEmpty()) LawPaper.oneLoad(casePid, caseNo); return }
            act { scroll.scrollTo(0, 0); dropOpen = false; render() }
            LawPaper.oneLoad(casePid, caseNo) { oneSync() }
        }

        fun bindForTest(subject: String, filterNo: String) {
            cur = subject
            if (filterNo.isNotEmpty()) {
                caseNo = filterNo.replace(Regex("\\s"), ""); only = true
                if (LawPaper.one(caseNo) == null) LawPaper.putOneForTest(caseNo, JSONObject().put("name", subject).put("no", caseNo).put("state", "none"))
            }
            render()
        }

        private fun oneSync() {
            if (!onlyOn) { render(); return }
            val o = LawPaper.one(caseNo)
            if (o == null) { LawPaper.oneLoad(casePid, caseNo) { oneSync() }; render(); return }
            val n = o.optString("name")
            if (n in LawPaper.names && n != cur) { cur = n; LawPaper.msg = ""; LawPaper.lost = null; keep(); render(); LawPaper.load(cur); return }
            render()
            if (!LawPaper.doc(cur).loaded) LawPaper.load(cur)
        }

        fun poll() {
            LawPaper.poll(cur)
            if (caseNo.isEmpty()) return
            val was = LawPaper.one(caseNo)?.optString("state")
            LawPaper.oneLoad(casePid, caseNo) {
                if (!onlyOn) return@oneLoad
                val o = LawPaper.one(caseNo) ?: return@oneLoad
                val n = o.optString("name")
                if (n in LawPaper.names && n != cur) { cur = n; LawPaper.msg = ""; LawPaper.lost = null; keep(); render(); LawPaper.load(cur) }
                else if (was != o.optString("state")) render()
            }
        }

        override fun beforeAct(): Boolean { if (edit != null) finish(true); return true }

        // ───────── 줄 고치기 ─────────

        override fun startEdit(v: View, no: String, md: String, li: Int, old: String, x: Float, y: Float) {
            val key = v.tag as? String ?: return
            if (edit != null) finish(true)
            LawPaper.afterQueue {
                val tv = list.findViewWithTag<TextView>(key) ?: return@afterQueue
                if (tv.text.toString() != PaperDraw.md2span(old).toString()) return@afterQueue
                begin(tv, PPaperEdit.Op("edit", no = no, blk = md, li = li, old = old), x, y)
            }
        }

        private fun begin(tv: TextView, op: PPaperEdit.Op, x: Float, y: Float) {
            val ctx = context
            val off = try { tv.getOffsetForPosition(x, y) } catch (_: Throwable) { tv.text.length }
            val parent = tv.parent as? ViewGroup ?: return
            val idx = parent.indexOfChild(tv)
            val et = PpEdit(ctx).apply {
                LawFonts.apply(this, 400)
                setText(PaperDraw.md2span(op.old), TextView.BufferType.EDITABLE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, RtUi.sp(15f))
                setTextColor(LawUi.TEXT)
                setLineSpacing(0f, 1.6f)
                background = LawUi.roundBg(ctx, LawUi.DOC_PAPER, LawUi.ACCENT, 6f, 2f)
                setPadding(RtUi.dp(ctx, 5f), RtUi.dp(ctx, 3f), RtUi.dp(ctx, 5f), RtUi.dp(ctx, 3f))
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                setHorizontallyScrolling(false)
                maxLines = Int.MAX_VALUE
                imeOptions = EditorInfo.IME_ACTION_DONE
                setOnEditorActionListener { _, a, _ -> if (a == EditorInfo.IME_ACTION_DONE) { finish(true); true } else false }
                setOnKeyListener { _, k, e ->
                    if (e.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
                    when (k) {
                        KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> { finish(true); true }
                        KeyEvent.KEYCODE_ESCAPE -> { finish(false); true }
                        else -> false
                    }
                }
            }
            parent.removeViewAt(idx)
            parent.addView(et, idx, tv.layoutParams)
            val row: View = if (parent is LinearLayout && parent.orientation == HORIZONTAL) parent else et
            val holder = row.parent as? ViewGroup ?: return
            val bar = LawFlowLayout(ctx, 4f, 4f).apply { setPadding(RtUi.dp(ctx, 54f), RtUi.dp(ctx, 4f), 0, RtUi.dp(ctx, 8f)) }
            bar.addView(RtUi.wbtn(ctx, "굵게", "고른 글을 굵게(키워드처럼)", 12.5f, LawUi.TEXT) { bold(et, true) })
            bar.addView(RtUi.wbtn(ctx, "보통", "고른 글을 보통 글씨로", 12.5f, LawUi.TEXT) { bold(et, false) })
            bar.addView(RtUi.btn(ctx, "완료", true, "", 12.5f) { finish(true) }.apply { minHeight = RtUi.dp(ctx, 36f) })
            bar.addView(RtUi.wbtn(ctx, "그만두기", "고치기 전으로 돌려요", 12.5f, LawUi.TEXT) { finish(false) })
            holder.addView(bar, holder.indexOfChild(row) + 1)
            edit = Triple(et, bar, op)
            et.setOnFocusChangeListener { _, has ->
                if (!has) et.postDelayed({ if (edit?.first === et && !et.hasFocus()) finish(true) }, 200)
            }
            et.requestFocus()
            et.setSelection(off.coerceIn(0, et.text.length))
            (ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)?.showSoftInput(et, 0)
        }

        private fun bold(et: EditText, on: Boolean) {
            val e = et.text
            val a = min(et.selectionStart, et.selectionEnd); val b = max(et.selectionStart, et.selectionEnd)
            if (a < 0 || b <= a) return
            for (sp in e.getSpans(a, b, StyleSpan::class.java)) {
                if ((sp.style and Typeface.BOLD) == 0) continue
                val s0 = e.getSpanStart(sp); val e0 = e.getSpanEnd(sp)
                e.removeSpan(sp)
                if (s0 < a) e.setSpan(StyleSpan(Typeface.BOLD), s0, a, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                if (e0 > b) e.setSpan(StyleSpan(Typeface.BOLD), b, e0, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            if (on) e.setSpan(StyleSpan(Typeface.BOLD), a, b, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }

        private fun finish(save: Boolean) {
            val ed = edit ?: return
            edit = null
            val (et, _, op) = ed
            val v = if (save) PaperDraw.span2md(et.text) else op.old
            (context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)?.hideSoftInputFromWindow(et.windowToken, 0)
            if (save && v != op.old) LawPaper.change(cur, op.copy(v = v)) else render()
        }

        // ───────── 그리기 ─────────

        fun render() {
            if (!alive.get() || edit != null || secEditing) return
            val ctx = context
            val n = cur
            val d = LawPaper.doc(n)
            val o = if (caseNo.isNotEmpty()) LawPaper.one(caseNo) else null
            val sy = scroll.scrollY
            // 위 줄
            leftBar.removeAllViews(); rightBar.removeAllViews()
            leftBar.addView(RtUi.text(ctx, "종이 묶음", 14f, LawUi.TEXT, 600, 1.3f, false).apply { setPadding(0, RtUi.dp(ctx, 6f), RtUi.dp(ctx, 6f), RtUi.dp(ctx, 6f)) })
            if (onlyOn) leftBar.addView(RtUi.text(ctx, listOf(caseNo, n).filter { it.isNotEmpty() }.joinToString(" · "), 13f, LawUi.SUBTLE, 400, 1.3f, false).apply { setPadding(0, RtUi.dp(ctx, 7f), 0, RtUi.dp(ctx, 6f)) })
            else for (x in LawPaper.names) leftBar.addView(RtUi.btn(ctx, x, x == n) { setSubject(x) })
            if (caseNo.isNotEmpty()) rightBar.addView(RtUi.btn(ctx, if (onlyOn) "종이 묶음 전체 보기" else "이 판례만", false,
                if (onlyOn) "이 과목 종이 묶음을 처음부터 다 보여 줘요" else "지금 보고 있는 판례의 묶음만 보여 줘요") {
                act { only = !only; scroll.scrollTo(0, 0); dropOpen = false; oneOpen = true; keep(); oneSync() }
            })
            if (!onlyOn) rightBar.addView(RtUi.btn(ctx, "되돌리기", false, "이 창에서 방금 한 고침이나 빼기를 하나씩 되돌려요") { act { LawPaper.undo(cur) } }.apply { RtUi.setEnabledLook(this, d.undo.isNotEmpty()) })
            if (windowMode) rightBar.addView(RtUi.btn(ctx, "✕", false, "종이 묶음 창 닫기", 15f) {
                beforeAct(); LawView.setPaperWindowOpen(context, false); onClose?.invoke()
            })
            // 알림 줄
            msgBox.removeAllViews()
            val lost = LawPaper.lost
            if (LawPaper.msg.isNotEmpty()) {
                val fl = LawFlowLayout(ctx, 4f, 2f)
                fl.addView(RtUi.text(ctx, LawPaper.msg, 13f, RtUi.C_WARN_FG, 400, 1.6f, false))
                if (lost != null && lost.first == n) fl.addView(RtUi.wbtn(ctx, "방금 고친 글로 저장", "다른 곳에서 바뀐 글 대신 방금 고친 글로 저장해요", 13f, LawUi.TEXT) {
                    act { val l = LawPaper.lost; if (l != null && l.first == cur) { LawPaper.lost = null; LawPaper.change(cur, PPaperEdit.Op("force", text = l.second)) } }
                })
                msgBox.addView(fl)
            }
            msgBox.visibility = if (msgBox.childCount > 0) VISIBLE else GONE
            fails(ctx)
            infoTv.text = LawPaper.info(n)
            list.removeAllViews(); drop.removeAllViews()
            if (!d.loaded || (onlyOn && o == null)) {
                list.addView(emptyLine(ctx, "불러오는 중이에요."))
                return
            }
            val bk = book()
            val dc = dropOf(bk, if (onlyOn) caseNo else null)
            val nd = dc.sumOf { it.blocks.size }
            if (onlyOn) list.addView(oneCase(ctx, bk, caseNo) ?: emptyLine(ctx, LawPaper.whyText(o, nd > 0)))
            else {
                val pre = bk.main.pre.joinToString("\n").trim()
                if (pre.isNotEmpty()) list.addView(RtUi.text(ctx, PaperDraw.md2span(pre), 14f, LawUi.SUBTLE, 400, 1.6f).apply { layoutParams = RtUi.lp(0f, 10f, ctx) })
                if (bk.main.cases.any { it.blocks.isNotEmpty() }) {
                    list.addView(secHead(ctx, null, -1, 0, n))
                    for (c in bk.main.cases) if (c.blocks.isNotEmpty()) list.addView(mainCase(ctx, bk, c, -1, null))
                }
                bk.main.secs.forEachIndexed { si, x ->
                    val cnt = x.cases.sumOf { it.blocks.size }
                    list.addView(secHead(ctx, x.name, si, cnt, n))
                    for (c in x.cases) if (c.blocks.isNotEmpty()) list.addView(mainCase(ctx, bk, c, si, x.name))
                    if (cnt == 0) list.addView(emptyLine(ctx, "아직 넣은 묶음이 없어요. 후보나 다른 묶음의 [${PPaperEdit.secBtn(x.name)}] 단추를 누르면 여기에 들어가요."))
                }
                list.addView(secRow(ctx).apply {
                    addView(RtUi.btn(ctx, "+ 시간 더하기", false, "시험 시간 칸을 하나 더 만들어요. 이름은 바로 고칠 수 있어요") { addSec() })
                })
            }
            if (nd > 0) {
                val open = if (onlyOn) oneOpen else dropOpen
                val title = if (onlyOn) "후보 ${nd}개 · 종이에는 안 나와요" else "후보 보기 (${nd}묶음) · 종이에는 안 나와요"
                val (wrap, inner) = RtUi.details(ctx, title, open, 14f) { on -> if (onlyOn) oneOpen = on else dropOpen = on }
                (wrap.getChildAt(0) as TextView).minHeight = RtUi.dp(ctx, 36f)
                for (c in dc) inner.addView(dropCaseView(ctx, bk, c))
                drop.addView(wrap)
            }
            scroll.post { scroll.scrollTo(0, sy) }
            if (pendingFocus.isNotEmpty()) {
                val nm = pendingFocus; pendingFocus = ""
                post { list.findViewWithTag<EditText>("secname:$nm")?.let { et -> et.requestFocus(); et.selectAll()
                    (ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)?.showSoftInput(et, 0) } }
            }
        }

        private fun secRow(ctx: Context): LinearLayout = LinearLayout(ctx).apply {
            orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            background = LawUi.roundBg(ctx, LawUi.PANEL, 0, 6f)
            setPadding(RtUi.dp(ctx, 8f), RtUi.dp(ctx, 4f), RtUi.dp(ctx, 8f), RtUi.dp(ctx, 4f))
            layoutParams = RtUi.lp(14f, 4f, ctx)
        }

        /** 시간 칸 머리: 이름(눌러서 고침)·묶음 수·PDF 이름·[지우기]. name이 null이면 '나누기 전' */
        private fun secHead(ctx: Context, name: String?, si: Int, cnt: Int, n: String): View {
            val row = secRow(ctx)
            val small = { t: String -> RtUi.text(ctx, t, 12f, LawUi.SUBTLE, 400, 1.3f, false) }
            if (name == null) {
                val fl = LawFlowLayout(ctx, 6f, 2f)
                fl.addView(RtUi.text(ctx, "나누기 전", 14f, LawUi.TEXT, 600, 1.3f, false))
                fl.addView(small("21판까지 종이에 넣은 묶음이에요($n.pdf). 시간 단추를 누르면 그 시간 종이로 옮겨요."))
                row.addView(fl, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
                return row
            }
            val et = EditText(ctx).apply {
                LawFonts.apply(this, 600)
                setText(name)
                tag = "secname:$name"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, RtUi.sp(14f))
                setTextColor(LawUi.TEXT)
                isSingleLine = true
                imeOptions = EditorInfo.IME_ACTION_DONE
                background = LawUi.roundBg(ctx, Color.TRANSPARENT, 0, 5f)
                setPadding(RtUi.dp(ctx, 4f), RtUi.dp(ctx, 1f), RtUi.dp(ctx, 4f), RtUi.dp(ctx, 1f))
                tooltipText = "눌러서 시간 이름을 고쳐요(Enter로 끝)"
                contentDescription = "시간 이름"
                setOnEditorActionListener { v, a, _ -> if (a == EditorInfo.IME_ACTION_DONE) { v.clearFocus(); true } else false }
                setOnKeyListener { v, k, e ->
                    if (e.action == KeyEvent.ACTION_DOWN && k == KeyEvent.KEYCODE_ESCAPE) { setText(name); v.clearFocus(); true }
                    else if (e.action == KeyEvent.ACTION_DOWN && (k == KeyEvent.KEYCODE_ENTER || k == KeyEvent.KEYCODE_NUMPAD_ENTER)) { v.clearFocus(); true }
                    else false
                }
                setOnFocusChangeListener { _, has ->
                    background = if (has) LawUi.roundBg(ctx, LawUi.DOC_PAPER, LawUi.ACCENT, 5f) else LawUi.roundBg(ctx, Color.TRANSPARENT, 0, 5f)
                    if (has) { secEditing = true; return@setOnFocusChangeListener }
                    secEditing = false
                    (ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)?.hideSoftInputFromWindow(windowToken, 0)
                    rename(name, text.toString())
                }
            }
            row.addView(et, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            row.addView(small("${cnt}묶음 · $n - $name.pdf"))
            if (cnt == 0) row.addView(RtUi.btn(ctx, "지우기", false, "빈 시간 칸을 지워요", 12.5f) { act { LawPaper.change(cur, PPaperEdit.Op("secdel", name = name)) } })
            return row
        }

        private fun rename(old: String, v: String) {
            val nm = PPaperEdit.secName(v)
            if (nm.isEmpty() || nm == old) { post { render() }; return }
            if (PPaperEdit.secOf(book(), nm) != null) { say("같은 이름의 시간이 벌써 있어요."); post { render() }; return }
            act { LawPaper.change(cur, PPaperEdit.Op("secname", old = old, name = nm)) }
        }

        private fun addSec() = act {
            val d = book()
            val have = d.main.secs.map { it.name }.toSet()
            var k = d.main.secs.size + 1
            var nm: String
            do { nm = "새 시간 ${k++}" } while (nm in have)
            val name = nm
            LawPaper.change(cur, PPaperEdit.Op("secadd", name = name)) { pendingFocus = name; render() }
        }

        /** 후보를 못 만든 판례: 이 과목 것만 판례마다 한 줄, 3줄 뒤는 접어 둬요 */
        private fun fails(ctx: Context) {
            failBox.removeAllViews()
            if (onlyOn) { failBox.visibility = GONE; return }
            val all = (0 until LawPaper.fail.length()).mapNotNull { LawPaper.fail.optJSONObject(it) }
            val mine = all.filter { it.optString("subj") == cur }
            val other = all.size - mine.size
            fun row(f: JSONObject): TextView {
                val sb = SpannableStringBuilder(f.optString("no").ifEmpty { "(사건번호 모름)" })
                sb.setSpan(StyleSpan(Typeface.BOLD), 0, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                sb.append(" ").append(f.optString("why"))
                return RtUi.text(ctx, sb, 12.5f, RtUi.C_WARN_FG, 400, 1.55f)
            }
            mine.take(3).forEach { failBox.addView(row(it)) }
            if (mine.size > 3) {
                val (wrap, inner) = RtUi.details(ctx, "후보를 못 만든 판례 ${mine.size - 3}개 더 보기", failOpen, 12.5f) { on -> failOpen = on }
                mine.drop(3).forEach { inner.addView(row(it)) }
                failBox.addView(wrap)
            }
            if (other > 0) failBox.addView(RtUi.text(ctx, "다른 과목에서 후보를 못 만든 판례 ${other}개는 그 과목 탭에 보여요.", 12.5f, RtUi.C_WARN_FG, 400, 1.55f))
            failBox.visibility = if (failBox.childCount > 0) VISIBLE else GONE
        }
    }
}
