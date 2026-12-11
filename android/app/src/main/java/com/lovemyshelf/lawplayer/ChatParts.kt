package com.lovemyshelf.lawplayer

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.text.Editable
import android.text.InputType
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.TextWatcher
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.max

/** 채팅 화면이 함께 쓰는 색·글 칸·작은 단추 */
internal object ChatUi {
    val PAGE = LawUi.DOC_PAPER
    val SIDE = LawUi.PANEL
    val BUBBLE = Color.parseColor("#EEF0F3")
    val BOX_LINE = Color.parseColor("#CDD2D9")
    val SEND = Color.parseColor("#2B323C")
    val HOVER = Color.parseColor("#E6E9EE")
    val QUOTE_BAR = Color.parseColor("#9AA4B2")

    fun dp(ctx: Context, v: Float) = LawUi.dp(ctx, v)

    fun tv(ctx: Context, t: CharSequence, sp: Float = 14f, color: Int = LawUi.TEXT, weight: Int = 400): TextView = TextView(ctx).apply {
        LawFonts.apply(this, weight)
        text = t
        setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(sp))
        setTextColor(color)
    }

    /** 작은 글 단추(복사 · 다시 답하기 같은 것) */
    fun link(ctx: Context, t: String, tip: String = "", color: Int = LawUi.SUBTLE, onClick: (View) -> Unit): TextView = tv(ctx, t, 12.5f, color).apply {
        setPadding(dp(ctx, 6f), dp(ctx, 4f), dp(ctx, 6f), dp(ctx, 4f))
        minHeight = dp(ctx, 30f)
        gravity = Gravity.CENTER_VERTICAL
        background = RtUi.btnBg(ctx, false)
        if (tip.isNotEmpty()) tooltipText = tip
        setOnClickListener { onClick(it) }
    }

    /** 옆 목록 한 줄 */
    fun sideRow(ctx: Context, t: CharSequence, sp: Float = 14f, weight: Int = 400, on: Boolean = false, onClick: (View) -> Unit): TextView = tv(ctx, t, sp, LawUi.TEXT, weight).apply {
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        setPadding(dp(ctx, 10f), dp(ctx, 7f), dp(ctx, 10f), dp(ctx, 7f))
        minHeight = dp(ctx, 36f)
        gravity = Gravity.CENTER_VERTICAL
        background = RtUi.btnBg(ctx, on)
        setOnClickListener { onClick(it) }
    }

    fun copy(ctx: Context, t: String) {
        try {
            (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("답", t))
        } catch (_: Throwable) { }
    }

    /** 위에서 떠서 고르는 작은 목록(PopupWindow). items: (글, 할 일). 글이 "-"면 나눔 줄. */
    fun menu(anchor: View, items: List<Pair<String, (() -> Unit)?>>, widthDp: Float = 220f): PopupWindow {
        val ctx = anchor.context
        val col = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = LawUi.roundBg(ctx, LawUi.DOC_PAPER, LawUi.LINE, 10f)
            setPadding(dp(ctx, 4f), dp(ctx, 4f), dp(ctx, 4f), dp(ctx, 4f))
            elevation = dp(ctx, 6f).toFloat()
        }
        val pw = PopupWindow(col, dp(ctx, widthDp), ViewGroup.LayoutParams.WRAP_CONTENT, true)
        for ((t, fn) in items) {
            if (t == "-") { col.addView(View(ctx).apply { setBackgroundColor(LawUi.LINE) }, LinearLayout.LayoutParams(-1, 1).apply { topMargin = dp(ctx, 3f); bottomMargin = dp(ctx, 3f) }); continue }
            val r = sideRow(ctx, t, 13.5f) { pw.dismiss(); fn?.invoke() }
            if (fn == null) { r.isEnabled = false; r.alpha = 0.45f }
            col.addView(r, LinearLayout.LayoutParams(-1, -2))
        }
        pw.isOutsideTouchable = true
        pw.elevation = dp(ctx, 6f).toFloat()
        try { pw.showAsDropDown(anchor, 0, dp(ctx, 4f)) } catch (_: Throwable) { }
        lastMenu = pw
        return pw
    }

    /** 마지막으로 연 고르기 창(시험에서 그 안을 봐요) */
    @Volatile internal var lastMenu: PopupWindow? = null

    /** 글 한 칸을 받는 창(이름 바꾸기 등). 빈 글은 받지 않아요. */
    fun ask(ctx: Context, title: String, init: String, hint: String, okLabel: String = "저장", multi: Boolean = false, note: String = "", allowEmpty: Boolean = false, onOk: (String) -> Unit) {
        val d = android.app.Dialog(ctx)
        d.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        val col = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(ctx, 18f), dp(ctx, 16f), dp(ctx, 18f), dp(ctx, 14f))
            background = LawUi.roundBg(ctx, LawUi.DOC_PAPER, 0, 14f)
        }
        col.addView(tv(ctx, title, 16f, LawUi.TEXT, 700))
        if (note.isNotEmpty()) col.addView(tv(ctx, note, 12.5f, LawUi.SUBTLE).apply { setPadding(0, dp(ctx, 4f), 0, 0) })
        val ed = EditText(ctx).apply {
            LawFonts.apply(this, 400)
            setText(init)
            this.hint = hint
            setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(14f))
            setTextColor(LawUi.TEXT)
            background = LawUi.roundBg(ctx, LawUi.DOC_PAPER, BOX_LINE, 8f)
            setPadding(dp(ctx, 10f), dp(ctx, 8f), dp(ctx, 10f), dp(ctx, 8f))
            if (multi) {
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
                minLines = 8; maxLines = 18; gravity = Gravity.TOP or Gravity.START
            } else setSingleLine(true)
        }
        col.addView(ed, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(ctx, 12f) })
        val btns = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.END }
        btns.addView(LawUi.smallBtn(ctx, "취소") { d.dismiss() })
        btns.addView(LawUi.smallBtn(ctx, okLabel, true) {
            val t = ed.text.toString()
            if (t.isBlank() && !allowEmpty) return@smallBtn
            d.dismiss(); onOk(t.trim())
        }.apply { (layoutParams as? LinearLayout.LayoutParams)?.leftMargin = dp(ctx, 8f) }, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(ctx, 8f) })
        col.addView(btns, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(ctx, 12f) })
        d.setContentView(col)
        d.window?.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
        d.window?.setLayout(dp(ctx, if (multi) 620f else 420f).coerceAtMost((ctx.resources.displayMetrics.widthPixels * 0.94f).toInt()), ViewGroup.LayoutParams.WRAP_CONTENT)
        d.show()
        ed.requestFocus()
        ed.setSelection(ed.text.length)
    }

    /** 확인 창. check가 있으면 고르는 칸을 하나 둬요(처음 값 꺼짐). */
    fun confirm(ctx: Context, title: String, body: String, okLabel: String, check: String = "", onOk: (Boolean) -> Unit) {
        val d = android.app.Dialog(ctx)
        d.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        val col = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(ctx, 18f), dp(ctx, 16f), dp(ctx, 18f), dp(ctx, 14f))
            background = LawUi.roundBg(ctx, LawUi.DOC_PAPER, 0, 14f)
        }
        col.addView(tv(ctx, title, 16f, LawUi.TEXT, 700))
        col.addView(tv(ctx, body, 13.5f, LawUi.TEXT).apply { setPadding(0, dp(ctx, 8f), 0, 0); setLineSpacing(0f, 1.35f) })
        var on = false
        if (check.isNotEmpty()) {
            val cb = android.widget.CheckBox(ctx).apply {
                text = check; LawFonts.apply(this, 400); setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(13f)); setTextColor(LawUi.TEXT)
                setOnCheckedChangeListener { _, b -> on = b }
            }
            col.addView(cb, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(ctx, 8f) })
        }
        val btns = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.END }
        btns.addView(LawUi.smallBtn(ctx, "취소") { d.dismiss() })
        btns.addView(LawUi.smallBtn(ctx, okLabel, true) { d.dismiss(); onOk(on) }, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(ctx, 8f) })
        col.addView(btns, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(ctx, 14f) })
        d.setContentView(col)
        d.window?.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
        d.window?.setLayout(dp(ctx, 440f).coerceAtMost((ctx.resources.displayMetrics.widthPixels * 0.94f).toInt()), ViewGroup.LayoutParams.WRAP_CONTENT)
        d.show()
    }

    /** '프로젝트에 넣기': 프로젝트를 고르는 창(맨 위 [+ 새 프로젝트]) */
    fun pickProject(ctx: Context, cur: String, onPick: (String) -> Unit) {
        val d = android.app.Dialog(ctx)
        d.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        val col = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(ctx, 14f), dp(ctx, 14f), dp(ctx, 14f), dp(ctx, 12f))
            background = LawUi.roundBg(ctx, LawUi.DOC_PAPER, 0, 14f)
        }
        col.addView(tv(ctx, "프로젝트에 넣기", 16f, LawUi.TEXT, 700).apply { setPadding(dp(ctx, 4f), 0, 0, dp(ctx, 8f)) })
        col.addView(sideRow(ctx, "+ 새 프로젝트", 14f, 600) {
            d.dismiss()
            newProject(ctx) { p -> onPick(p.optString("id")) }
        })
        val list = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val ps = Chats.projects()
        if (ps.isEmpty()) list.addView(tv(ctx, "아직 프로젝트가 없어요.", 13f, LawUi.SUBTLE).apply { setPadding(dp(ctx, 10f), dp(ctx, 8f), 0, dp(ctx, 8f)) })
        for (p in ps) {
            val id = p.optString("id")
            list.addView(sideRow(ctx, (if (id == cur) "✓ " else "") + p.optString("name"), 14f, if (id == cur) 600 else 400, id == cur) { d.dismiss(); if (id != cur) onPick(id) })
        }
        col.addView(ScrollView(ctx).apply { addView(list) }, LinearLayout.LayoutParams(-1, -2))
        d.setContentView(col)
        d.window?.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
        d.window?.setLayout(dp(ctx, 380f).coerceAtMost((ctx.resources.displayMetrics.widthPixels * 0.94f).toInt()), ViewGroup.LayoutParams.WRAP_CONTENT)
        d.show()
    }

    /** 새 프로젝트: 이름(꼭)과 설명(골라서). [만들기]를 누르면 바로 그 프로젝트 화면으로 가요. */
    fun newProject(ctx: Context, onMade: (JSONObject) -> Unit) {
        val d = android.app.Dialog(ctx)
        d.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        val col = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(ctx, 18f), dp(ctx, 16f), dp(ctx, 18f), dp(ctx, 14f))
            background = LawUi.roundBg(ctx, LawUi.DOC_PAPER, 0, 14f)
        }
        col.addView(tv(ctx, "새 프로젝트", 17f, LawUi.TEXT, 700))
        fun field(label: String, hint: String, multi: Boolean): EditText {
            col.addView(tv(ctx, label, 13f, LawUi.TEXT, 600).apply { setPadding(0, dp(ctx, 12f), 0, dp(ctx, 4f)) })
            val ed = EditText(ctx).apply {
                LawFonts.apply(this, 400)
                this.hint = hint
                setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(14f))
                setTextColor(LawUi.TEXT)
                background = LawUi.roundBg(ctx, LawUi.DOC_PAPER, BOX_LINE, 8f)
                setPadding(dp(ctx, 10f), dp(ctx, 8f), dp(ctx, 10f), dp(ctx, 8f))
                if (multi) { inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE; minLines = 3; gravity = Gravity.TOP or Gravity.START } else setSingleLine(true)
            }
            col.addView(ed, LinearLayout.LayoutParams(-1, -2))
            return ed
        }
        val name = field("이름", "예: 형법 각론 정리", false)
        val desc = field("설명 (골라서)", "무엇을 하는 프로젝트인지 적어 두면 찾기 쉬워요. AI에게는 보내지 않아요.", true)
        val btns = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.END }
        btns.addView(LawUi.smallBtn(ctx, "취소") { d.dismiss() })
        btns.addView(LawUi.smallBtn(ctx, "만들기", true) {
            val n = name.text.toString().trim()
            if (n.isEmpty()) { name.error = "이름을 적어 주세요"; return@smallBtn }
            d.dismiss()
            onMade(Chats.newProject(n, desc.text.toString()))
        }, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(ctx, 8f) })
        col.addView(btns, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(ctx, 14f) })
        d.setContentView(col)
        d.window?.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
        d.window?.setLayout(dp(ctx, 460f).coerceAtMost((ctx.resources.displayMetrics.widthPixels * 0.94f).toInt()), ViewGroup.LayoutParams.WRAP_CONTENT)
        d.show()
        name.requestFocus()
    }

    fun ago(sec: Double): String = AgoText.of((sec * 1000).toLong())

    /** AI·모델 단추에 적을 글 */
    fun cfgLabel(models: JSONObject?, px: String = "law"): String {
        val cfg = LawSet.cfgOf(px)
        val p = if (cfg.ai == "auto" || cfg.ai.isEmpty()) "auto" else cfg.ai
        val ai = if (p == "auto") "자동" else LawSet.providerLabel(p)
        val m = cfg.models.optJSONObject(p)?.optString("model").orEmpty()
        val list = models?.optJSONObject(p)?.optJSONArray("models")
        var name = m
        if (list != null) for (i in 0 until list.length()) { val o = list.optJSONObject(i) ?: continue; if (o.optString("id") == m) name = o.optString("name").ifEmpty { m } }
        if (p == "claude" && m.isEmpty()) name = AiCall.claudeModel("").let { if (it.contains("fable")) "Fable 5.2" else "Opus 5.5" }
        return if (name.isEmpty()) ai else "$ai $name"
    }
}

/**
 * 답 글을 화면으로: 제목·굵게·목록·표·코드·인용·나눔 줄. 사건번호는 누르면 판례가, 조문은 조문 탭이 열려요.
 * 법제처에서 찾지 못한 사건번호·조문은 빨간 물결로 보여요.
 */
internal object ChatMd {
    private val BOLD = Regex("\\*\\*(.+?)\\*\\*")
    private val CODE = Regex("`([^`\\n]+)`")
    /** 답 글의 '법 이름 제n조(의n)'. '같은 법'·'동법'처럼 이름이 아닌 것은 빼요. */
    val LAW_IN_TEXT = Regex("(?<![가-힣])([가-힣]{1,40}?(?:법률|법|령|규칙))\\s*제\\s*(\\d{1,4})\\s*조(?:\\s*의\\s*(\\d{1,2}))?")
    val LAW_NOT = setOf("법", "법률", "같은법", "동법", "이법", "본법", "위법", "구법", "현행법", "신법", "특별법", "일반법", "관계법", "해당법", "령", "규칙")
    const val LAW_BAD_TIP = "법제처 국가법령정보센터에서 이 조문을 찾지 못했어요. AI가 잘못 쓴 조문일 수 있어요."
    private const val MK_A = ""
    private const val MK_B = ""
    private val MK_RE = Regex("(\\d+)")
    private val HR = Regex("^\\s*(?:-{3,}|\\*{3,}|_{3,})\\s*$")
    private val HEAD = Regex("^\\s*(#{1,6})\\s+(.*)$")
    private val LI = Regex("^(\\s*)([-*•]|\\d{1,3}[.)])\\s+(.*)$")
    private val TROW = Regex("^\\s*\\|.*\\|\\s*$")
    private val TSEP = Regex("^\\s*\\|?\\s*:?-{2,}:?\\s*(\\|\\s*:?-{2,}:?\\s*)*\\|?\\s*$")

    class Mark(val name: String, val jo6: String, val text: String)
    private class LawSpan

    fun jo6(jo: Int, ui: Int): String = "%04d%02d".format(jo, ui)

    /** 이 답에 나오는 사건번호와 조문 */
    fun refs(text: String, laws: JSONArray?): Pair<Set<String>, List<LawArtList.Ref>> {
        val nos = LinkedHashSet<String>()
        for (m in RtUi.CASE_NO.findAll(text)) nos.add(m.value.replace(Regex("\\s"), ""))
        val refs = LinkedHashMap<String, LawArtList.Ref>()
        if (laws != null) for (i in 0 until laws.length()) {
            val x = laws.optJSONObject(i) ?: continue
            val jo = x.optInt("jo", 0); val nm = x.optString("name")
            if (nm.isNotEmpty() && jo > 0) { val j = jo6(jo, x.optInt("ui", 0)); refs.getOrPut("$nm|$j") { LawArtList.Ref(nm, j, nm, false) } }
        }
        for (m in LAW_IN_TEXT.findAll(text)) {
            val nm = m.groupValues[1]; val jo = m.groupValues[2].toIntOrNull() ?: 0
            if (nm in LAW_NOT || jo !in 1..9999) continue
            val j = jo6(jo, m.groupValues[3].toIntOrNull() ?: 0); refs.getOrPut("$nm|$j") { LawArtList.Ref(nm, j, nm, false) }
        }
        return nos to refs.values.toList()
    }

    /** 법제처에서 받아 본 조문이 없으면 참(아직 받는 중이거나 받지 못했으면 거짓) */
    fun lawBad(name: String, jo6: String): Boolean {
        val a = LawArtList.art("$name|$jo6", RtUi.ymdToday()) ?: return false
        return when (a.optString("status")) {
            "loading", "error", "no_oc" -> false
            "ok" -> a.optJSONObject("now")?.optString("text").isNullOrBlank()
            else -> true
        }
    }

    /** 답 아래 한 줄: 법제처 확인 n건, 못 찾은 것은 빨갛게. 아직 모르면 null. */
    fun checkLine(ctx: Context, text: String, laws: JSONArray?): CharSequence? {
        val (nos, refs) = refs(text, laws)
        if (nos.isEmpty() && refs.isEmpty()) return null
        val badNo = nos.filter { RtUi.numOk[it] == false }
        val okNo = nos.count { RtUi.numOk[it] == true }
        val badLaw = refs.filter { lawBad(it.name, it.jo6) }
        val okLaw = refs.count { r -> LawArtList.art(r.key, RtUi.ymdToday())?.optString("status") == "ok" && !lawBad(r.name, r.jo6) }
        val known = okNo + okLaw + badNo.size + badLaw.size
        if (known == 0) return null
        val sb = SpannableStringBuilder("법제처 확인 ${okNo + okLaw}건")
        if (badNo.isNotEmpty() || badLaw.isNotEmpty()) {
            sb.append(" · ")
            val a = sb.length
            sb.append("법제처에 없음: ").append((badNo + badLaw.map { "${it.name} 제${it.jo6.substring(0, 4).toInt()}조" + (it.jo6.substring(4).toInt().let { u -> if (u > 0) "의$u" else "" }) }).joinToString(", "))
            sb.setSpan(ForegroundColorSpan(RtUi.C_BAD), a, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        return sb
    }

    /** 답 글 전체를 화면으로 */
    fun view(ctx: Context, nav: LawNav, text0: String, laws: JSONArray?, sizeSp: Float = 15f): LinearLayout {
        val box = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val marks = ArrayList<Mark>()
        var t = text0.replace("\r", "")
        if (laws != null) {
            val given = (0 until laws.length()).mapNotNull { laws.optJSONObject(it) }
                .filter { it.optString("text").isNotBlank() && it.optString("name").isNotEmpty() && it.optInt("jo", 0) > 0 }
                .sortedByDescending { it.optString("text").trim().length }
            for (x in given) {
                val s = x.optString("text").trim()
                if (!t.contains(s)) continue
                t = t.split(s).joinToString(MK_A + marks.size + MK_B)
                marks.add(Mark(x.optString("name"), jo6(x.optInt("jo"), x.optInt("ui", 0)), s))
            }
        }
        t = LAW_IN_TEXT.replace(t) { m ->
            val name = m.groupValues[1]; val jo = m.groupValues[2].toIntOrNull() ?: 0
            if (name in LAW_NOT || jo !in 1..9999) m.value
            else { marks.add(Mark(name, jo6(jo, m.groupValues[3].toIntOrNull() ?: 0), m.value)); MK_A + (marks.size - 1) + MK_B }
        }
        val lines = t.split("\n")
        var i = 0
        val para = ArrayList<String>()
        fun flushPara() {
            if (para.isEmpty()) return
            val s = para.joinToString("\n").trim('\n')
            para.clear()
            if (s.isBlank()) return
            box.addView(RtUi.text(ctx, inline(ctx, nav, s, marks), sizeSp, LawUi.TEXT, 400, 1.6f).apply { layoutParams = RtUi.lp(2f, 6f, ctx) })
        }
        while (i < lines.size) {
            val ln = lines[i]
            when {
                ln.trimStart().startsWith("```") -> {
                    flushPara()
                    val code = ArrayList<String>()
                    i++
                    while (i < lines.size && !lines[i].trimStart().startsWith("```")) { code.add(lines[i]); i++ }
                    box.addView(codeBlock(ctx, code.joinToString("\n").replace(MK_RE) { m -> marks.getOrNull(m.groupValues[1].toInt())?.text ?: "" }))
                }
                TROW.matches(ln) && i + 1 < lines.size && TSEP.matches(lines[i + 1]) -> {
                    flushPara()
                    val rows = ArrayList<List<String>>()
                    rows.add(cells(ln))
                    i += 2
                    while (i < lines.size && TROW.matches(lines[i])) { rows.add(cells(lines[i])); i++ }
                    box.addView(table(ctx, nav, rows, marks, sizeSp))
                    continue
                }
                HR.matches(ln) -> {
                    flushPara()
                    box.addView(View(ctx).apply { setBackgroundColor(LawUi.LINE) }, LinearLayout.LayoutParams(-1, 1).apply { topMargin = ChatUi.dp(ctx, 8f); bottomMargin = ChatUi.dp(ctx, 8f) })
                }
                HEAD.matches(ln) -> {
                    flushPara()
                    val m = HEAD.find(ln)!!
                    val lv = m.groupValues[1].length
                    val sz = when (lv) { 1 -> sizeSp + 4f; 2 -> sizeSp + 2.5f; 3 -> sizeSp + 1f; else -> sizeSp }
                    box.addView(RtUi.text(ctx, inline(ctx, nav, m.groupValues[2], marks), sz, LawUi.TEXT, 700, 1.35f).apply { layoutParams = RtUi.lp(10f, 4f, ctx) })
                }
                ln.trimStart().startsWith(">") -> {
                    flushPara()
                    val q = ArrayList<String>()
                    while (i < lines.size && lines[i].trimStart().startsWith(">")) { q.add(lines[i].trimStart().removePrefix(">").trimStart()); i++ }
                    box.addView(quoteBox(ctx, inline(ctx, nav, q.joinToString("\n"), marks), sizeSp))
                    continue
                }
                LI.matches(ln) -> {
                    flushPara()
                    val m = LI.find(ln)!!
                    val ind = m.groupValues[1].replace("\t", "    ").length / 2
                    val mark = m.groupValues[2].let { if (it in setOf("-", "*", "•")) "•" else it }
                    val body = StringBuilder(m.groupValues[3])
                    i++
                    while (i < lines.size && lines[i].isNotBlank() && !LI.matches(lines[i]) && lines[i].startsWith("  ") && !HEAD.matches(lines[i])) { body.append("\n").append(lines[i].trim()); i++ }
                    box.addView(listItem(ctx, mark, inline(ctx, nav, body.toString(), marks), ind, sizeSp))
                    continue
                }
                ln.isBlank() -> flushPara()
                else -> para.add(ln)
            }
            i++
        }
        flushPara()
        return box
    }

    private fun cells(ln: String): List<String> = ln.trim().removePrefix("|").removeSuffix("|").split("|").map { it.trim() }

    private fun codeBlock(ctx: Context, code: String): View {
        val hs = HorizontalScrollView(ctx).apply {
            background = LawUi.roundBg(ctx, LawUi.PANEL, LawUi.LINE, 8f)
            layoutParams = RtUi.lp(4f, 8f, ctx)
        }
        hs.addView(TextView(ctx).apply {
            text = code
            typeface = Typeface.MONOSPACE
            setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(13f))
            setTextColor(LawUi.TEXT)
            setTextIsSelectable(true)
            setPadding(ChatUi.dp(ctx, 12f), ChatUi.dp(ctx, 10f), ChatUi.dp(ctx, 12f), ChatUi.dp(ctx, 10f))
        })
        return hs
    }

    private fun table(ctx: Context, nav: LawNav, rows: List<List<String>>, marks: List<Mark>, sizeSp: Float): View {
        val n = rows.maxOf { it.size }
        val hs = HorizontalScrollView(ctx).apply { layoutParams = RtUi.lp(4f, 8f, ctx) }
        val grid = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; background = LawUi.roundBg(ctx, LawUi.DOC_PAPER, LawUi.LINE, 6f) }
        val wCol = ChatUi.dp(ctx, 170f)
        for ((ri, r) in rows.withIndex()) {
            val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; if (ri == 0) setBackgroundColor(LawUi.PANEL) }
            for (ci in 0 until n) {
                val cell = RtUi.text(ctx, inline(ctx, nav, r.getOrElse(ci) { "" }, marks), sizeSp - 1.5f, LawUi.TEXT, if (ri == 0) 700 else 400, 1.4f)
                cell.setPadding(ChatUi.dp(ctx, 8f), ChatUi.dp(ctx, 6f), ChatUi.dp(ctx, 8f), ChatUi.dp(ctx, 6f))
                row.addView(cell, LinearLayout.LayoutParams(wCol, ViewGroup.LayoutParams.MATCH_PARENT))
                if (ci < n - 1) row.addView(View(ctx).apply { setBackgroundColor(LawUi.LINE) }, LinearLayout.LayoutParams(1, ViewGroup.LayoutParams.MATCH_PARENT))
            }
            grid.addView(row, LinearLayout.LayoutParams(-2, -2))
            if (ri < rows.size - 1) grid.addView(View(ctx).apply { setBackgroundColor(LawUi.LINE) }, LinearLayout.LayoutParams(-1, 1))
        }
        hs.addView(grid)
        return hs
    }

    private fun quoteBox(ctx: Context, body: CharSequence, sizeSp: Float): View {
        val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; layoutParams = RtUi.lp(4f, 8f, ctx) }
        row.addView(View(ctx).apply { setBackgroundColor(ChatUi.QUOTE_BAR) }, LinearLayout.LayoutParams(ChatUi.dp(ctx, 3f), ViewGroup.LayoutParams.MATCH_PARENT))
        row.addView(RtUi.text(ctx, body, sizeSp - 0.5f, LawUi.SUBTLE, 400, 1.55f).apply { setPadding(ChatUi.dp(ctx, 10f), 0, 0, 0) }, LinearLayout.LayoutParams(0, -2, 1f))
        return row
    }

    private fun listItem(ctx: Context, mark: String, body: CharSequence, ind: Int, sizeSp: Float): View {
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(ChatUi.dp(ctx, 6f + 16f * ind.coerceAtMost(4)), 0, 0, 0)
            layoutParams = RtUi.lp(1f, 4f, ctx)
        }
        row.addView(RtUi.text(ctx, mark, sizeSp, LawUi.TEXT, if (mark == "•") 700 else 400, 1.6f, false), LinearLayout.LayoutParams(ChatUi.dp(ctx, if (mark.length > 2) 30f else 20f), -2))
        row.addView(RtUi.text(ctx, body, sizeSp, LawUi.TEXT, 400, 1.6f), LinearLayout.LayoutParams(0, -2, 1f))
        return row
    }

    /** 한 덩어리 글: 굵게, `코드`, 조문 자리표, 사건번호 */
    private fun inline(ctx: Context, nav: LawNav, s0: String, marks: List<Mark>): SpannableStringBuilder {
        val s = LawSet.formatPartyText(s0)
        val sb = SpannableStringBuilder()
        var at = 0
        for (m in BOLD.findAll(s)) {
            code(ctx, nav, sb, s.substring(at, m.range.first), marks)
            val b0 = sb.length
            code(ctx, nav, sb, m.groupValues[1], marks)
            sb.setSpan(StyleSpan(Typeface.BOLD), b0, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            at = m.range.last + 1
        }
        code(ctx, nav, sb, s.substring(at), marks)
        val txt = sb.toString()
        for (m in RtUi.CASE_NO.findAll(txt)) {
            val a = m.range.first; val b = m.range.last + 1
            if (sb.getSpans(a, b, LawSpan::class.java).isNotEmpty()) continue
            caseLink(nav, sb, a, b, m.value)
        }
        return sb
    }

    private fun code(ctx: Context, nav: LawNav, sb: SpannableStringBuilder, s: String, marks: List<Mark>) {
        var at = 0
        for (m in CODE.findAll(s)) {
            marked(nav, sb, s.substring(at, m.range.first), marks)
            val a = sb.length
            sb.append(m.groupValues[1])
            sb.setSpan(TypefaceSpan("monospace"), a, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            sb.setSpan(android.text.style.BackgroundColorSpan(LawUi.PANEL), a, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            at = m.range.last + 1
        }
        marked(nav, sb, s.substring(at), marks)
    }

    private fun marked(nav: LawNav, sb: SpannableStringBuilder, s: String, marks: List<Mark>) {
        var at = 0
        for (m in MK_RE.findAll(s)) {
            sb.append(s, at, m.range.first)
            val x = marks.getOrNull(m.groupValues[1].toInt())
            at = m.range.last + 1
            if (x == null) continue
            val a = sb.length
            sb.append(LawSet.formatPartyText(x.text))
            val b = sb.length
            sb.setSpan(LawSpan(), a, b, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            if (lawBad(x.name, x.jo6)) {
                sb.setSpan(ForegroundColorSpan(RtUi.C_BAD), a, b, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                sb.setSpan(DecoSpan(DecoSpan.WAVY, RtUi.C_BAD), a, b, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                sb.setSpan(RtUi.click(RtUi.C_BAD) { nav.showNotice(LAW_BAD_TIP) }, a, b, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            } else {
                sb.setSpan(DecoSpan(DecoSpan.DOTTED, LawUi.TEXT), a, b, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                sb.setSpan(RtUi.click(LawUi.TEXT) { nav.openArt(x.name, x.jo6, x.text, "", true) }, a, b, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
        sb.append(s.substring(at))
    }

    private fun caseLink(nav: LawNav, sb: SpannableStringBuilder, a: Int, b: Int, no0: String) {
        val no = no0.replace(Regex("\\s"), "")
        if (RtUi.numOk[no] == false) {
            sb.setSpan(ForegroundColorSpan(RtUi.C_BAD), a, b, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            sb.setSpan(DecoSpan(DecoSpan.WAVY, RtUi.C_BAD), a, b, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            sb.setSpan(RtUi.click(RtUi.C_BAD) { nav.showNotice("법제처 판례 자료에서 이 사건번호를 찾지 못했어요. AI가 잘못 쓴 번호일 수 있어요.") }, a, b, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            return
        }
        sb.setSpan(RtUi.click(LawUi.ACCENT) { nav.openCase(no, "", true) }, a, b, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        sb.setSpan(DecoSpan(DecoSpan.DOTTED, LawUi.ACCENT), a, b, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }
}

/**
 * 채팅 입력 칸: 둥근 상자 하나. 위에 인용·붙인 파일 칩, 가운데 여러 줄 글, 아래 줄 왼쪽 [+], 오른쪽 AI·모델 ▾와 보내기(↑).
 * 답을 받는 동안 보내기 단추는 [■ 멈추기]가 돼요.
 * 블루투스·PC 키보드: Enter 보내기, Shift+Enter 줄 바꿈. 화면 키보드: Enter 줄 바꿈, ↑로 보내기.
 */
internal class ChatComposer(ctx: Context, private val nav: LawNav, hint: String, val px: String = "law") : LinearLayout(ctx) {
    var onSend: ((q: String, quote: JSONObject?, imgs: List<String>, files: List<AiFiles.Att>) -> Unit)? = null
    var onStop: (() -> Unit)? = null
    /** [+] 메뉴의 '프로젝트에 넣기 ›'(없으면 그 줄을 빼요) */
    var onProject: (() -> Unit)? = null
    var projectLabel: String = "프로젝트에 넣기 ›"
    /** 쓰던 글과 붙여 둔 것을 지킬 자리(비면 지키지 않음) */
    var store: String = ""
        set(v) { if (field != v) { field = v; restore() } }

    private var quote: JSONObject? = null
    private val imgs = ArrayList<String>()
    private val files = ArrayList<AiFiles.Att>()
    private var busy = false
    private var models: JSONObject? = null
    private var modelsAsked = 0L

    private val openRow = LawFlowLayout(ctx, 6f, 4f)
    private val box = LinearLayout(ctx).apply { orientation = VERTICAL }
    private val quoteWrap = LinearLayout(ctx).apply { orientation = VERTICAL }
    private val chips = LawFlowLayout(ctx, 6f, 6f)
    private val limit = LinearLayout(ctx).apply { orientation = VERTICAL }
    val input: LqEdit = LqEdit(ctx)
    private val plus = TextView(ctx)
    private val cfgBtn = TextView(ctx)
    private val sendBtn = TextView(ctx)

    init {
        orientation = VERTICAL
        val d = { v: Float -> ChatUi.dp(ctx, v) }
        addView(openRow, LayoutParams(-1, -2).apply { bottomMargin = d(6f) })
        openRow.visibility = View.GONE
        box.background = LawUi.roundBg(ctx, LawUi.DOC_PAPER, ChatUi.BOX_LINE, 20f)
        box.setPadding(d(12f), d(10f), d(10f), d(8f))
        box.elevation = d(1f).toFloat()
        addView(box, LayoutParams(-1, -2))
        box.addView(quoteWrap, LayoutParams(-1, -2))
        box.addView(chips, LayoutParams(-1, -2))
        box.addView(limit, LayoutParams(-1, -2))
        input.apply {
            LawFonts.apply(this, 400)
            this.hint = hint
            setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(15f))
            setTextColor(LawUi.TEXT)
            setHintTextColor(LawUi.SUBTLE)
            background = null
            setPadding(d(4f), d(6f), d(4f), d(6f))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            minLines = 1; maxLines = 10
            gravity = Gravity.TOP or Gravity.START
            setOnKeyListener { _, code, e ->
                if (code == KeyEvent.KEYCODE_ENTER && e.action == KeyEvent.ACTION_DOWN && (e.flags and KeyEvent.FLAG_SOFT_KEYBOARD) == 0 && !e.isShiftPressed) {
                    send(); true
                } else false
            }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) { keepDraft(); openChip(); sendLook() }
            })
            onPasteImages = { got, txt ->
                if (txt.isNotEmpty()) {
                    val a = max(0, kotlin.math.min(selectionStart, selectionEnd))
                    val b = max(selectionStart, selectionEnd).coerceAtLeast(a)
                    text.replace(a, b, txt)
                }
                addUris(got)
            }
            clipImages = { ChatDrop.clipFiles(ctx) }
        }
        box.addView(input, LayoutParams(-1, -2))
        val bar = LinearLayout(ctx).apply { orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        plus.apply {
            LawFonts.apply(this, 400)
            text = "+"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(20f))
            setTextColor(LawUi.TEXT)
            gravity = Gravity.CENTER
            background = LawUi.roundBg(ctx, LawUi.DOC_PAPER, ChatUi.BOX_LINE, 17f)
            tooltipText = "파일 올리기 · 사진 · 열린 PDF의 지금 쪽"
            setOnClickListener { plusMenu(it) }
        }
        bar.addView(plus, LayoutParams(d(34f), d(34f)))
        bar.addView(View(ctx), LayoutParams(0, 1, 1f))
        cfgBtn.apply {
            LawFonts.apply(this, 400)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(13f))
            setTextColor(LawUi.SUBTLE)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.CENTER_VERTICAL
            setPadding(d(8f), d(4f), d(8f), d(4f))
            background = RtUi.btnBg(ctx, false)
            tooltipText = "답할 AI·모델·생각 수준과 인터넷 검색"
            setOnClickListener { modelMenu(it) }
        }
        bar.addView(cfgBtn, LayoutParams(-2, d(34f)).apply { rightMargin = d(6f) })
        sendBtn.apply {
            LawFonts.apply(this, 700)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(17f))
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setOnClickListener { if (busy) onStop?.invoke() else send() }
        }
        bar.addView(sendBtn, LayoutParams(d(36f), d(36f)))
        box.addView(bar, LayoutParams(-1, -2).apply { topMargin = d(4f) })
        refreshCfg()
        sendLook()
    }

    private fun sendLook() {
        val ctx = context
        if (busy) {
            sendBtn.text = "■"
            sendBtn.background = LawUi.roundBg(ctx, ChatUi.SEND, 0, 18f)
            sendBtn.alpha = 1f
            sendBtn.tooltipText = "멈추기: 답 받기를 멈춰요. 받은 데까지는 남아요."
            sendBtn.contentDescription = "멈추기"
        } else {
            sendBtn.text = "↑"
            val can = input.text.toString().isNotBlank() || imgs.isNotEmpty() || files.isNotEmpty() || quote != null
            sendBtn.background = LawUi.roundBg(ctx, if (can) ChatUi.SEND else LawUi.STRONG_LINE, 0, 18f)
            sendBtn.tooltipText = "보내기 (Enter)"
            sendBtn.contentDescription = "보내기"
        }
    }

    fun setBusy(b: Boolean) { busy = b; sendLook() }

    // 시험에서 보는 것
    internal fun quoteForTest(): JSONObject? = quote
    internal fun imgsForTest(): List<String> = imgs.toList()
    internal fun filesForTest(): List<AiFiles.Att> = files.toList()
    internal fun setFilesForTest(list: List<AiFiles.Att>) { files.clear(); files.addAll(list); renderAtt() }
    internal fun busyForTest(): Boolean = busy
    internal fun plusForTest(): View = plus
    internal fun cfgForTest(): TextView = cfgBtn
    internal fun sendForTest(): TextView = sendBtn
    internal fun openRowForTest(): View = openRow

    /** 인터넷 검색: 판례 옆 채팅은 판례 질문 설정, 그 밖은 AI 채팅 설정 */
    fun web(): Boolean = if (px == "ask") LawSet.askWeb else LawSet.lqWeb
    private fun setWeb(on: Boolean) { if (px == "ask") LawSet.askWeb = on else LawSet.lqWeb = on; LawSet.save() }

    fun refreshCfg() {
        cfgBtn.text = ChatUi.cfgLabel(models, px) + " ▾"
        if (models == null && System.currentTimeMillis() - modelsAsked > 15_000L) {
            modelsAsked = System.currentTimeMillis()
            Thread({
                val m = try { LawApi.models() } catch (_: Throwable) { null }
                RtUi.main.post { if (m != null) { models = m; cfgBtn.text = ChatUi.cfgLabel(models, px) + " ▾" } }
            }, "chat-models").start()
        }
    }

    // ───────── 인용·붙인 것 ─────────

    /** [이 법리 AI에게 질문하기]: 고른 글을 인용 칩으로(입력 칸은 비워 둬요) */
    fun setQuote(text: String, no: String) {
        val t = text.replace(Regex("\\s+"), " ").trim()
        quote = if (t.isEmpty()) null else JSONObject().put("text", t).put("no", no.replace(Regex("\\s"), ""))
        renderAtt(); keepDraft()
    }

    /** 붙여넣기·끌어놓기로 받은 파일: 그림은 그림으로, PDF·글 파일은 칩으로. 못 붙인 것은 까닭을 알려요. */
    fun addUris(uris: List<android.net.Uri>) {
        if (uris.isEmpty()) return
        AiAttachUi.readUris(context, uris) { got, fs, errs ->
            for (m in errs) nav.showNotice(m)
            addImgs(got); addFiles(fs)
        }
    }

    fun addImgs(list: List<String>) { if (list.isEmpty()) return; imgs.addAll(list); renderAtt(); keepDraft() }
    fun addFiles(list: List<AiFiles.Att>) { if (list.isEmpty()) return; files.addAll(list); renderAtt(); keepDraft() }

    fun prefill(text: String) {
        input.setText(text)
        input.setSelection(input.text.length)
        input.requestFocus()
    }

    fun focusInput() {
        input.requestFocus()
        try { (context.getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager).showSoftInput(input, 0) } catch (_: Throwable) { }
    }

    private fun renderAtt() {
        val ctx = context
        quoteWrap.removeAllViews()
        quote?.let { qt ->
            val row = LinearLayout(ctx).apply {
                orientation = HORIZONTAL
                background = LawUi.roundBg(ctx, LawUi.PANEL, 0, 8f)
                setPadding(0, 0, ChatUi.dp(ctx, 4f), 0)
            }
            row.addView(View(ctx).apply { setBackgroundColor(ChatUi.QUOTE_BAR) }, LayoutParams(ChatUi.dp(ctx, 3f), ViewGroup.LayoutParams.MATCH_PARENT))
            val sb = SpannableStringBuilder("인용").apply { setSpan(StyleSpan(Typeface.BOLD), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }
            qt.optString("no").takeIf { it.isNotEmpty() }?.let { sb.append(" · ").append(it) }
            sb.append("\n").append(qt.optString("text"))
            val tv = ChatUi.tv(ctx, sb, 12.5f, LawUi.SUBTLE).apply { maxLines = 3; ellipsize = TextUtils.TruncateAt.END; setPadding(ChatUi.dp(ctx, 8f), ChatUi.dp(ctx, 6f), ChatUi.dp(ctx, 4f), ChatUi.dp(ctx, 6f)) }
            row.addView(tv, LayoutParams(0, -2, 1f))
            row.addView(ChatUi.link(ctx, "×", "인용 빼기") { quote = null; renderAtt(); keepDraft(); sendLook() })
            quoteWrap.addView(row, LayoutParams(-1, -2).apply { bottomMargin = ChatUi.dp(ctx, 6f) })
        }
        chips.removeAllViews()
        for ((i, d) in imgs.withIndex()) {
            val c = LinearLayout(ctx).apply { orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; background = LawUi.roundBg(ctx, LawUi.PANEL, LawUi.LINE, 8f) }
            val iv = android.widget.ImageView(ctx).apply { scaleType = android.widget.ImageView.ScaleType.CENTER_CROP }
            try { val b = LqImg.bytesOf(d); iv.setImageBitmap(android.graphics.BitmapFactory.decodeByteArray(b, 0, b.size, android.graphics.BitmapFactory.Options().apply { inSampleSize = 8 })) } catch (_: Throwable) { }
            c.addView(iv, LayoutParams(ChatUi.dp(ctx, 40f), ChatUi.dp(ctx, 40f)))
            c.addView(ChatUi.link(ctx, "×", "그림 빼기") { imgs.removeAt(i); renderAtt(); keepDraft(); sendLook() })
            chips.addView(c)
        }
        for ((i, a) in files.withIndex()) {
            chips.addView(AiAttachUi.chip(ctx, a, { files.removeAt(i); renderAtt(); keepDraft(); sendLook() }, { v -> if (a.k == "pdf") AiAttachUi.rangePopup(v, a) { renderAtt(); keepDraft() } }))
        }
        chips.visibility = if (imgs.isEmpty() && files.isEmpty()) View.GONE else View.VISIBLE
        (chips.layoutParams as? LayoutParams)?.bottomMargin = if (chips.visibility == View.VISIBLE) ChatUi.dp(ctx, 6f) else 0
        limit.removeAllViews()
        val cfg = LawSet.cfgOf(px)
        val over = try { AiFiles.overLimit(files, emptyList(), AiCaps.resolve(cfg.ai)) } catch (_: Throwable) { null }
        if (over != null) limit.addView(AiAttachUi.limitLine(ctx, over))
        sendLook()
    }

    /** 입력 칸 글이 사건번호나 조문 하나뿐이면 [판례 열기] 칩 */
    private fun openChip() {
        val ctx = context
        openRow.removeAllViews()
        val t = input.text.toString().trim()
        if (t.isNotEmpty() && t.length <= 40) {
            val p = TopQuery.parse(t)
            if (p.no.isNotEmpty() && p.rest.isEmpty()) {
                openRow.addView(LawUi.pillBtn(ctx, "${p.no} 판례 열기") { nav.openCase(p.no, "", true); input.setText("") })
            } else {
                val lr = RtUi.lawRefOf(t)
                if (lr != null && Regex("^\\s*(?:구\\s*)?[^\\s].*?제\\s*\\d{1,4}\\s*조(?:\\s*의\\s*\\d{1,2})?\\s*$").matches(t)) {
                    openRow.addView(LawUi.pillBtn(ctx, "$t 조문 열기") { nav.openArt(lr.first, lr.second, t, "", true); input.setText("") })
                }
            }
        }
        openRow.visibility = if (openRow.childCount > 0) View.VISIBLE else View.GONE
    }

    fun send() {
        if (busy) return
        val q = input.text.toString().trim()
        if (q.isEmpty() && imgs.isEmpty() && files.isEmpty() && quote == null) return
        val qt = quote; val im = ArrayList(imgs); val fs = ArrayList(files)
        quote = null; imgs.clear(); files.clear()
        input.setText("")
        renderAtt()
        dropStore()
        onSend?.invoke(q, qt, im, fs)
    }

    /** 보내지 못했을 때 되돌려 넣어요 */
    fun putBack(q: String, qt: JSONObject?, im: List<String>, fs: List<AiFiles.Att>) {
        if (input.text.isBlank()) input.setText(q)
        if (quote == null) quote = qt
        imgs.addAll(0, im); files.addAll(0, fs)
        renderAtt(); keepDraft()
    }

    // ───────── 쓰던 글 지키기 ─────────

    private var restoring = false

    private fun keepDraft() {
        if (store.isEmpty() || restoring) return
        LawView.setDraft(context, store, input.text.toString())
        AiAttachUi.save(context, store, files)
        val a = JSONArray(); for (d in imgs) a.put(d)
        LawView.imgsSave(context, "$store.imgs", a)
        LawView.setDraft(context, "$store.quote", quote?.toString().orEmpty())
    }

    private fun restore() {
        if (store.isEmpty()) return
        restoring = true
        try {
            val t = LawView.draft(context, store)
            if (t.isNotEmpty() && input.text.isBlank()) input.setText(t)
            if (files.isEmpty()) files.addAll(AiAttachUi.load(context, store))
            if (imgs.isEmpty()) { val a = LawView.imgsLoad(context, "$store.imgs"); for (i in 0 until a.length()) imgs.add(a.optString(i)) }
            if (quote == null) LawView.draft(context, "$store.quote").takeIf { it.isNotEmpty() }?.let { quote = try { JSONObject(it) } catch (_: Throwable) { null } }
        } finally { restoring = false }
        renderAtt()
    }

    private fun dropStore() {
        if (store.isEmpty()) return
        LawView.setDraft(context, store, "")
        LawView.setDraft(context, "$store.quote", "")
        AiAttachUi.drop(context, store)
        LawView.imgsSave(context, "$store.imgs", JSONArray())
    }

    // ───────── [+] 메뉴와 AI·모델 고르기 ─────────

    private fun plusMenu(anchor: View) {
        val more = nav as? LawNavMore
        val items = ArrayList<Pair<String, (() -> Unit)?>>()
        items.add("파일 올리기" to { more?.pickDocs { im, fs -> addImgs(im); addFiles(fs) } ?: Unit })
        items.add("사진 고르기" to { nav.pickImage(false) { addImgs(it) } })
        items.add("사진 찍기" to { nav.pickImage(true) { addImgs(it) } })
        items.add("열린 PDF의 지금 쪽" to (if (more?.hasOpenPdf() == true) ({ more.pickPage(anchor) { im, fs -> addImgs(im); addFiles(fs) } }) else null))
        onProject?.let { p -> items.add("-" to null); items.add(projectLabel to p) }
        ChatUi.menu(anchor, items)
    }

    private fun modelMenu(anchor: View) {
        val ctx = context
        val M = models
        val B = LawSet.baseVals(px)
        fun raw(k: String) = LawSet.cfgRaw(px + k) ?: LawSet.SAME
        fun set(k: String, v: String) = LawSet.setCfg(px + k, v)
        val sameWord = if (px == "law") "판례 옆 채팅과 같음" else "AI 설정과 같음"
        val col = LinearLayout(ctx).apply {
            orientation = VERTICAL
            background = LawUi.roundBg(ctx, LawUi.DOC_PAPER, LawUi.LINE, 10f)
            setPadding(ChatUi.dp(ctx, 6f), ChatUi.dp(ctx, 6f), ChatUi.dp(ctx, 6f), ChatUi.dp(ctx, 6f))
        }
        val sv = ScrollView(ctx).apply { addView(col) }
        val maxH = (ctx.resources.displayMetrics.heightPixels * 0.7f).toInt()
        val pw = PopupWindow(sv, ChatUi.dp(ctx, 300f), ViewGroup.LayoutParams.WRAP_CONTENT, true)
        pw.elevation = ChatUi.dp(ctx, 6f).toFloat()
        fun head(t: String) = col.addView(ChatUi.tv(ctx, t, 12f, LawUi.SUBTLE, 600).apply { setPadding(ChatUi.dp(ctx, 8f), ChatUi.dp(ctx, 8f), 0, ChatUi.dp(ctx, 2f)) })
        fun pick(label: String, on: Boolean, fn: () -> Unit) = col.addView(ChatUi.sideRow(ctx, (if (on) "✓  " else "     ") + label, 13.5f, if (on) 600 else 400, on) { fn(); pw.dismiss(); refreshCfg(); renderAtt() })
        head("답할 AI")
        val ai = raw("Ai")
        val provs = arrayListOf("auto" to "자동 (덜 쓴 쪽으로)", "claude" to "클로드", "codex" to "코덱스", "gemini" to "제미나이", "deepseek" to "딥시크",
            "grok" to "Grok (xAI)", "openrouter" to "OpenRouter")
        for (c in LawSet.customAis()) provs.add(c.id to c.name.ifEmpty { c.id })
        pick("$sameWord (${LawSet.providerLabel(B["Ai"].orEmpty().ifEmpty { "auto" }.let { if (it == "off") "auto" else it })})", ai == LawSet.SAME) { set("Ai", LawSet.SAME) }
        for ((id, name) in provs) pick(name, ai == id) { set("Ai", id) }
        val p = LawSet.cfgOf(px).ai
        val keys = mapOf("claude" to ("Cm" to "Ce"), "codex" to ("Xm" to "Xe"), "gemini" to ("Gm" to "Ge"), "deepseek" to ("Dm" to "De"))[p]
        val P = M?.optJSONObject(p)
        if (keys != null && P != null) {
            val (mk, ek) = keys
            val nm = LawSet.providerLabel(p)
            val ms = P.optJSONArray("models") ?: JSONArray()
            fun mName(id: String): String {
                for (i in 0 until ms.length()) { val o = ms.optJSONObject(i) ?: continue; if (o.optString("id") == id) return o.optString("name").ifEmpty { id.ifEmpty { "앱 기본" } } }
                return if (id.isEmpty()) (if (p == "claude") "앱 기본" else "$nm 기본") else id
            }
            head("모델")
            val mr = raw(mk)
            pick("$sameWord (${mName(B[mk].orEmpty())})", mr == LawSet.SAME) { set(mk, LawSet.SAME) }
            if (p != "claude") pick("$nm 기본", mr == "") { set(mk, "") }
            for (i in 0 until ms.length()) {
                val o = ms.optJSONObject(i) ?: continue
                val id = o.optString("id")
                if (p != "claude" && id.isEmpty()) continue
                pick(o.optString("name").ifEmpty { id.ifEmpty { "앱 기본" } }, mr == id) { set(mk, id) }
            }
            val eff: List<String> = if (p == "codex") {
                val want = (LawSet.cfgOf(px).models.optJSONObject("codex")?.optString("model")).orEmpty().ifEmpty { P.optString("default") }
                var e: List<String> = CODEX_EFF
                for (i in 0 until ms.length()) {
                    val o = ms.optJSONObject(i) ?: continue
                    val x = o.optJSONArray("efforts")
                    if (o.optString("id") == want && x != null && x.length() > 0) e = (0 until x.length()).map { x.optString(it) }.filter { it.isNotEmpty() }
                }
                e
            } else P.optJSONArray("efforts")?.let { x -> (0 until x.length()).map { x.optString(it) } }.orEmpty()
            if (eff.isNotEmpty()) {
                head(if (p == "claude" || p == "codex") "추론 수준" else "생각")
                val er = raw(ek)
                pick("$sameWord (${EFF[B[ek].orEmpty()] ?: B[ek].orEmpty()})", er == LawSet.SAME) { set(ek, LawSet.SAME) }
                if (p != "claude") pick("기본", er == "") { set(ek, "") }
                for (id in eff) pick(EFF[id] ?: id, er == id) { set(ek, id) }
            }
        } else if (M == null && keys != null) col.addView(ChatUi.tv(ctx, "모델 목록을 받는 중이에요.", 12.5f, LawUi.SUBTLE).apply { setPadding(ChatUi.dp(ctx, 8f), ChatUi.dp(ctx, 4f), 0, ChatUi.dp(ctx, 4f)) })
        head("인터넷 검색")
        pick("켜기", web()) { setWeb(true) }
        pick("끄기", !web()) { setWeb(false) }
        col.addView(ChatUi.tv(ctx, "이어 물을 때마다 앞 대화 전부를 다시 보내요. 붙인 파일과 프로젝트 파일도 함께 가서, 파일이 크면 그만큼 사용량이 늘어요. 판례·조문 원문이 필요하면 AI가 요청한 만큼 더 물어요.", 11.5f, LawUi.SUBTLE).apply {
            setPadding(ChatUi.dp(ctx, 8f), ChatUi.dp(ctx, 6f), ChatUi.dp(ctx, 8f), ChatUi.dp(ctx, 4f)); setLineSpacing(0f, 1.3f)
        })
        pw.isOutsideTouchable = true
        col.measure(View.MeasureSpec.makeMeasureSpec(ChatUi.dp(ctx, 300f), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        if (col.measuredHeight > maxH) pw.height = maxH
        val h = kotlin.math.min(col.measuredHeight, maxH)
        try { pw.showAsDropDown(anchor, anchor.width - ChatUi.dp(ctx, 300f), -(anchor.height + h + ChatUi.dp(ctx, 6f))) } catch (_: Throwable) { }
    }

    companion object {
        private val EFF = mapOf("none" to "생각 안 함", "minimal" to "아주 낮음", "low" to "낮음", "medium" to "보통", "high" to "높음",
            "xhigh" to "엑스트라 하이", "max" to "최대", "ultra" to "울트라", "" to "기본")
        private val CODEX_EFF = listOf("low", "medium", "high", "xhigh", "max")
    }
}

/**
 * 대화 글 목록: 내 말은 오른쪽 말풍선, AI 답은 왼쪽에 말풍선 없이 넓게. 답 아래 [복사 · 다시 답하기 ▾], 내 말 아래 [고치기 · 복사]와 ‹ 1 / 2 ›.
 * 답을 받는 중이면 받은 데까지 보이고, 못 받았으면 내 말 아래 빨간 줄과 [다시 보내기].
 */
internal class ChatThread(ctx: Context, private val nav: LawNav) : LinearLayout(ctx) {
    var chat: JSONObject? = null
        private set
    /** 다시 보내기·다시 답하기·고친 질문 보내기(채팅 화면이 Chats로 보내요) */
    var onRetry: ((nid: String) -> Unit)? = null
    var onRegen: ((nid: String, other: Boolean, anchor: View) -> Unit)? = null
    var onEdit: ((nid: String, q: String) -> Unit)? = null
    var sizeSp = 15f
    private var editing = ""
    private var liveBox: LinearLayout? = null
    /** 받는 중인 답: 끝난 문단(빈 줄 앞)은 한 번만 그리고, 쓰는 중인 끝 문단만 새로 그려요 */
    private var liveDone: LinearLayout? = null
    private var liveTail: LinearLayout? = null
    private var liveDoneText = ""
    private val fenceRe = Regex("(?m)^\\s*```")
    private var liveNote: TextView? = null
    private val checkWatch: () -> Unit = { if (isAttachedToWindow) render() }
    private val checked = HashSet<String>()

    init { orientation = VERTICAL }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); LawArtList.watch(checkWatch) }
    override fun onDetachedFromWindow() { super.onDetachedFromWindow(); LawArtList.unwatch(checkWatch) }

    fun bind(c: JSONObject?) { chat = c; editing = ""; render() }
    fun update(c: JSONObject?) { chat = c; render() }

    fun render() {
        val ctx = context
        removeAllViews()
        liveBox = null; liveDone = null; liveTail = null; liveDoneText = ""; liveNote = null
        val c = chat ?: return
        val run = Chats.running(c.optString("id"))
        val path = Chats.path(c)
        for (n in path) {
            addView(userMsg(c, n))
            val nid = n.optString("id")
            val st = n.optString("state")
            when {
                run != null && run.nodeId == nid -> addView(live(run))
                st == "err" -> addView(failLine(n))
                st == "wait" -> addView(failLine(n.put("err", "답을 받는 중에 앱이 꺼졌어요.")))
                else -> addView(answer(c, n))
            }
        }
        check(path)
    }

    /** 받는 중인 답만 다시 그려요(답이 조금씩 올 때) */
    fun updateLive() {
        val c = chat ?: return
        val run = Chats.running(c.optString("id"))
        if (run == null || liveTail == null) { render(); return }
        val s = run.shown
        fillLive(s)
        liveNote?.text = liveNoteText(run)
        liveNote?.visibility = if (s.isEmpty() || run.phase == "fetch") View.VISIBLE else View.GONE
    }

    private fun liveNoteText(run: Chats.Run): String = when {
        run.phase == "fetch" -> "판례·조문 원문을 법제처에서 받는 중…"
        else -> "AI가 답을 쓰는 중…"
    }

    private fun check(path: List<JSONObject>) {
        val nos = HashSet<String>(); val refs = ArrayList<LawArtList.Ref>()
        for (n in path) { if (n.optString("state") != "ok") continue; val (a, b) = ChatMd.refs(n.optString("a"), n.optJSONArray("laws")); nos.addAll(a); refs.addAll(b) }
        val want = nos.filter { it !in checked }
        if (want.isNotEmpty()) { checked.addAll(want); RtUi.checkNums(want) { if (isAttachedToWindow) render() } }
        if (refs.isNotEmpty()) LawArtList.loadPlain(refs.distinctBy { it.key }, RtUi.ymdToday())
    }

    private fun userMsg(c: JSONObject, n: JSONObject): View {
        val ctx = context
        val nid = n.optString("id")
        val wrap = LinearLayout(ctx).apply { orientation = VERTICAL; gravity = Gravity.END; layoutParams = RtUi.lp(14f, 2f, ctx) }
        if (editing == nid) {
            val ed = EditText(ctx).apply {
                LawFonts.apply(this, 400)
                setText(n.optString("q"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(sizeSp))
                setTextColor(LawUi.TEXT)
                background = LawUi.roundBg(ctx, LawUi.DOC_PAPER, ChatUi.BOX_LINE, 14f)
                setPadding(ChatUi.dp(ctx, 12f), ChatUi.dp(ctx, 10f), ChatUi.dp(ctx, 12f), ChatUi.dp(ctx, 10f))
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
                minLines = 2
            }
            wrap.addView(ed, LayoutParams(-1, -2))
            val r = LinearLayout(ctx).apply { orientation = HORIZONTAL; gravity = Gravity.END }
            r.addView(LawUi.smallBtn(ctx, "취소") { editing = ""; render() })
            r.addView(LawUi.smallBtn(ctx, "보내기", true) { val q = ed.text.toString().trim(); if (q.isNotEmpty()) { editing = ""; onEdit?.invoke(nid, q) } },
                LayoutParams(-2, -2).apply { leftMargin = ChatUi.dp(ctx, 8f) })
            wrap.addView(r, LayoutParams(-1, -2).apply { topMargin = ChatUi.dp(ctx, 6f) })
            wrap.addView(ChatUi.tv(ctx, "고쳐 보내면 이 자리에서 새 갈래가 생겨요. 앞 갈래는 ‹ › 로 다시 볼 수 있어요.", 11.5f, LawUi.SUBTLE).apply { setPadding(0, ChatUi.dp(ctx, 4f), 0, 0) })
            post { ed.requestFocus(); ed.setSelection(ed.text.length) }
            return wrap
        }
        val bubble = LinearLayout(ctx).apply {
            orientation = VERTICAL
            background = LawUi.roundBg(ctx, ChatUi.BUBBLE, 0, 16f)
            setPadding(ChatUi.dp(ctx, 14f), ChatUi.dp(ctx, 10f), ChatUi.dp(ctx, 14f), ChatUi.dp(ctx, 10f))
        }
        n.optJSONObject("quote")?.let { qt ->
            val row = LinearLayout(ctx).apply { orientation = HORIZONTAL }
            row.addView(View(ctx).apply { setBackgroundColor(ChatUi.QUOTE_BAR) }, LayoutParams(ChatUi.dp(ctx, 3f), ViewGroup.LayoutParams.MATCH_PARENT))
            val sb = SpannableStringBuilder(qt.optString("text"))
            qt.optString("no").takeIf { it.isNotEmpty() }?.let { no ->
                sb.append(" (")
                val a = sb.length
                sb.append(no)
                sb.setSpan(RtUi.click(LawUi.ACCENT) { nav.openCase(no, "", true) }, a, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                sb.append(")")
            }
            row.addView(RtUi.text(ctx, sb, sizeSp - 1.5f, LawUi.SUBTLE, 400, 1.5f).apply { setPadding(ChatUi.dp(ctx, 8f), 0, 0, 0) }, LayoutParams(0, -2, 1f))
            bubble.addView(row, LayoutParams(-1, -2).apply { bottomMargin = if (n.optString("q").isNotBlank()) ChatUi.dp(ctx, 8f) else 0 })
        }
        val imgs = n.optJSONArray("imgs")
        val fs = AiFiles.Att.list(n.optJSONArray("files"))
        if ((imgs?.length() ?: 0) > 0 || fs.isNotEmpty()) {
            val fl = LawFlowLayout(ctx, 6f, 6f)
            if (imgs != null) for (i in 0 until imgs.length()) fl.addView(AiAttachUi.staticChip(ctx, "그림 ${i + 1}", ""))
            for (f in fs) fl.addView(AiAttachUi.staticChip(ctx, f.name, AiAttachUi.staticNote(f)))
            bubble.addView(fl, LayoutParams(-1, -2).apply { bottomMargin = ChatUi.dp(ctx, 6f) })
        }
        val q = n.optString("q")
        if (q.isNotBlank()) bubble.addView(RtUi.text(ctx, q, sizeSp, LawUi.TEXT, 400, 1.5f))
        val holder = LinearLayout(ctx).apply { orientation = HORIZONTAL; gravity = Gravity.END }
        holder.addView(View(ctx), LayoutParams(0, 1, 0.18f))
        holder.addView(bubble, LayoutParams(0, -2, 0.82f).apply { gravity = Gravity.END })
        // 말풍선이 글 길이만큼만 차지하게: 무게 대신 오른쪽 붙임
        holder.removeAllViews()
        holder.addView(bubble, LayoutParams(-2, -2))
        bubble.layoutParams = LayoutParams(-2, -2)
        (bubble.getChildAt(bubble.childCount - 1) as? TextView)?.maxWidth = (ctx.resources.displayMetrics.widthPixels * 0.62f).toInt()
        wrap.addView(holder, LayoutParams(-1, -2))
        // 아래 줄: ‹ 1 / 2 ›(고친 갈래) · 고치기 · 복사
        val tools = LinearLayout(ctx).apply { orientation = HORIZONTAL; gravity = Gravity.END or Gravity.CENTER_VERTICAL }
        val sibs = Chats.children(c, n.optString("p"))
        val qs = sibs.map { it.optString("q") }.toSet()
        if (sibs.size > 1 && qs.size > 1) tools.addView(switcher(c, sibs, nid))
        tools.addView(ChatUi.link(ctx, "고치기", "이 질문을 고쳐 다시 보내요") { editing = nid; render() })
        tools.addView(ChatUi.link(ctx, "복사") { ChatUi.copy(ctx, q); nav.toast("복사했어요.") })
        wrap.addView(tools, LayoutParams(-1, -2))
        return wrap
    }

    private fun switcher(c: JSONObject, sibs: List<JSONObject>, nid: String): View {
        val ctx = context
        val i = sibs.indexOfFirst { it.optString("id") == nid }
        val row = LinearLayout(ctx).apply { orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val id = c.optString("id")
        row.addView(ChatUi.link(ctx, "‹", "앞 갈래") { if (i > 0) Chats.select(id, sibs[i - 1].optString("id")) }.apply { alpha = if (i > 0) 1f else 0.35f })
        row.addView(ChatUi.tv(ctx, "${i + 1} / ${sibs.size}", 12.5f, LawUi.SUBTLE))
        row.addView(ChatUi.link(ctx, "›", "다음 갈래") { if (i < sibs.size - 1) Chats.select(id, sibs[i + 1].optString("id")) }.apply { alpha = if (i < sibs.size - 1) 1f else 0.35f })
        return row
    }

    private fun live(run: Chats.Run): View {
        val ctx = context
        val box = LinearLayout(ctx).apply { orientation = VERTICAL; layoutParams = RtUi.lp(10f, 6f, ctx) }
        val done = LinearLayout(ctx).apply { orientation = VERTICAL }
        val tail = LinearLayout(ctx).apply { orientation = VERTICAL }
        box.addView(done)
        box.addView(tail)
        val note = ChatUi.tv(ctx, liveNoteText(run), 13f, LawUi.SUBTLE)
        note.visibility = if (run.shown.isEmpty() || run.phase == "fetch") View.VISIBLE else View.GONE
        box.addView(note)
        liveBox = box; liveDone = done; liveTail = tail; liveDoneText = ""; liveNote = note
        fillLive(run.shown)
        return box
    }

    /** 받는 중인 글도 끝난 답과 같은 모양(제목·굵게·목록)으로 보여요. 코드 상자가 열려 있으면 닫힐 때까지 한 덩이로 둬요. */
    private fun fillLive(s: String) {
        val done = liveDone ?: return
        val tail = liveTail ?: return
        var cut = s.lastIndexOf("\n\n")
        while (cut > 0 && fenceRe.findAll(s.substring(0, cut)).count() % 2 == 1) cut = s.lastIndexOf("\n\n", cut - 1)
        val head = if (cut > 0) s.substring(0, cut) else ""
        val rest = if (cut > 0) s.substring(cut + 2) else s
        if (head != liveDoneText) {
            liveDoneText = head
            done.removeAllViews()
            if (head.isNotBlank()) done.addView(ChatMd.view(context, nav, head, null, sizeSp))
        }
        tail.removeAllViews()
        if (rest.isNotBlank()) tail.addView(ChatMd.view(context, nav, rest, null, sizeSp))
        done.visibility = if (head.isBlank()) View.GONE else View.VISIBLE
        tail.visibility = if (rest.isBlank()) View.GONE else View.VISIBLE
    }

    private fun failLine(n: JSONObject): View {
        val ctx = context
        val nid = n.optString("id")
        val row = LawFlowLayout(ctx, 6f, 4f).apply { layoutParams = RtUi.lp(6f, 8f, ctx) }
        row.addView(ChatUi.tv(ctx, "답을 받지 못했어요: " + n.optString("err").ifBlank { "까닭을 알 수 없어요." }, 13f, RtUi.C_BAD))
        row.addView(LawUi.smallBtn(ctx, "다시 보내기") { onRetry?.invoke(nid) })
        return LinearLayout(ctx).apply { orientation = VERTICAL; gravity = Gravity.END; addView(row) }
    }

    private fun answer(c: JSONObject, n: JSONObject): View {
        val ctx = context
        val box = LinearLayout(ctx).apply { orientation = VERTICAL; layoutParams = RtUi.lp(10f, 6f, ctx) }
        val read = n.optString("read")
        if (read.isNotBlank()) {
            val (w, body) = RtUi.details(ctx, "그림에서 읽은 글", false, 12.5f)
            body.addView(RtUi.text(ctx, read, sizeSp - 1.5f, LawUi.SUBTLE, 400, 1.5f))
            box.addView(w)
        }
        val a = n.optString("a")
        box.addView(ChatMd.view(ctx, nav, a, n.optJSONArray("laws"), sizeSp))
        if (n.optString("state") == "stopped") box.addView(ChatUi.tv(ctx, "답을 도중에 멈췄어요.", 12.5f, LawUi.SUBTLE).apply { setPadding(0, ChatUi.dp(ctx, 2f), 0, 0) })
        n.optString("refs").takeIf { it.isNotEmpty() }?.let { box.addView(ChatUi.tv(ctx, it, 12f, LawUi.SUBTLE).apply { setPadding(0, ChatUi.dp(ctx, 4f), 0, 0) }) }
        n.optString("note").takeIf { it.isNotEmpty() }?.let { box.addView(ChatUi.tv(ctx, it, 12f, LawUi.SUBTLE).apply { setPadding(0, ChatUi.dp(ctx, 2f), 0, 0) }) }
        val nid = n.optString("id")
        val tools = LinearLayout(ctx).apply { orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val sibs = Chats.children(c, n.optString("p"))
        val qs = sibs.map { it.optString("q") }.toSet()
        if (sibs.size > 1 && qs.size == 1) tools.addView(switcher(c, sibs, nid))
        tools.addView(ChatUi.link(ctx, "복사") { ChatUi.copy(ctx, a); nav.toast("복사했어요.") })
        tools.addView(ChatUi.link(ctx, "다시 답하기 ▾", "같은 질문으로 다시 답을 받아요. ▾를 누르면 다른 AI·모델로") { v -> onRegen?.invoke(nid, false, v) })
        val who = RtUi.aiName(n.optString("provider")) + n.optString("model").let { if (it.isNotEmpty()) " · ${it.substringBefore(" · ")}" else "" }
        ChatMd.checkLine(ctx, a, n.optJSONArray("laws"))?.let { line ->
            tools.addView(ChatUi.tv(ctx, line, 12f, LawUi.SUBTLE).apply { setPadding(ChatUi.dp(ctx, 8f), 0, 0, 0) })
        }
        tools.addView(View(ctx), LayoutParams(0, 1, 1f))
        tools.addView(ChatUi.tv(ctx, who, 11.5f, LawUi.SUBTLE).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
        box.addView(tools, LayoutParams(-1, -2))
        return box
    }
}

/** 클립보드·끌어놓기로 받는 파일 */
internal object ChatDrop {
    /** 클립보드의 파일(Uri, 그림·PDF·문서). 글은 따로 돌려줘요. */
    fun clipFiles(ctx: Context): Pair<List<android.net.Uri>, String>? {
        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return null
        val clip = cm.primaryClip ?: return null
        val cr = ctx.contentResolver
        val uris = ArrayList<android.net.Uri>()
        val text = StringBuilder()
        for (i in 0 until clip.itemCount) {
            val it = clip.getItemAt(i)
            val u = it.uri
            val t = if (u != null) (try { cr.getType(u).orEmpty() } catch (_: Throwable) { "" }) else ""
            if (u != null && !t.startsWith("text/")) uris.add(u) else it.text?.let { s -> text.append(s) }
        }
        return if (uris.isEmpty()) null else Pair(uris, text.toString())
    }

    /** 화면 v에 파일을 끌어 놓으면 onUris로. 끌어 오는 동안 둘레에 파란 점선. */
    fun wire(v: View, onUris: (List<android.net.Uri>) -> Unit) {
        val fg = Dash(v.context)
        v.setOnDragListener { _, e ->
            when (e.action) {
                android.view.DragEvent.ACTION_DRAG_STARTED -> {
                    val d = e.clipDescription ?: return@setOnDragListener false
                    (0 until d.mimeTypeCount).any { i -> val m = d.getMimeType(i); m != android.content.ClipDescription.MIMETYPE_TEXT_PLAIN && m != android.content.ClipDescription.MIMETYPE_TEXT_HTML }
                }
                android.view.DragEvent.ACTION_DRAG_ENTERED -> { v.foreground = fg; true }
                android.view.DragEvent.ACTION_DRAG_EXITED, android.view.DragEvent.ACTION_DRAG_ENDED -> { v.foreground = null; true }
                android.view.DragEvent.ACTION_DROP -> {
                    v.foreground = null
                    (v.context as? android.app.Activity)?.let { a -> try { a.requestDragAndDropPermissions(e) } catch (_: Throwable) { null } }
                    val uris = ArrayList<android.net.Uri>()
                    e.clipData?.let { c -> for (i in 0 until c.itemCount) c.getItemAt(i).uri?.let { uris.add(it) } }
                    onUris(uris)
                    true
                }
                else -> true
            }
        }
    }

    private class Dash(ctx: Context) : android.graphics.drawable.Drawable() {
        private val d = ctx.resources.displayMetrics.density
        private val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = LawUi.ACCENT; style = android.graphics.Paint.Style.STROKE; strokeWidth = 3f * d
            pathEffect = android.graphics.DashPathEffect(floatArrayOf(9f * d, 6f * d), 0f)
        }
        override fun draw(c: android.graphics.Canvas) {
            val b = bounds; val i = 7.5f * d
            c.drawRect(b.left + i, b.top + i, b.right - i, b.bottom - i, p)
        }
        override fun setAlpha(alpha: Int) {}
        override fun setColorFilter(cf: android.graphics.ColorFilter?) {}
        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = android.graphics.PixelFormat.TRANSLUCENT
    }
}
