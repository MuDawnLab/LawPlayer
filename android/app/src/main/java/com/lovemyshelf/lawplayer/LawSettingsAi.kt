package com.lovemyshelf.lawplayer

import android.app.Dialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.text.Html
import android.text.InputType
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.style.ReplacementSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar
import java.util.WeakHashMap
import com.lovemyshelf.lawplayer.LawSettingsDialog.SettingsHost

// 설정창의 AI 장 세 곳: 'AI · 실행 방식'(연결 방식·AI 회사·키·모델·자동 실행 단계·미리 준비),
// 'API 키 · 연결'(법제처 키·AI 키·직접 추가하는 AI·PC 통해서 묻기), '지침 보기 · 고치기'.
// 모두 설정창 한 벌의 상태와 공용 도구를 가진 SettingsHost의 확장 함수입니다.

/**
 * 마지막으로 받은 AI 사용량(LawApi.usage 모양: claude·codex·auto·tablet).
 * 판례 화면이 일 하나를 끝낼 때, 설정창이 AI 장을 열 때 새로 받아 넣고, 바뀌면 듣는 이에게 알려요(메인 스레드).
 * '자동'이 지금 고를 AI는 auto, AI마다 한 줄 글은 tablet에 있어요.
 */
object AiUsage {
    @Volatile var last: JSONObject = JSONObject()
        private set
    private val listeners = java.util.concurrent.CopyOnWriteArrayList<() -> Unit>()
    private val main = android.os.Handler(android.os.Looper.getMainLooper())

    /** 받은 사용량을 넣고 듣는 이에게 알려요 */
    fun put(j: JSONObject) {
        last = j
        main.post { for (l in listeners) try { l() } catch (_: Throwable) {} }
    }

    /** 사용량을 새로 받아 넣어요(뒤 스레드에서 불러요). 못 받으면 그대로 둬요. */
    fun load(): JSONObject? = try { LawApi.usage().also { put(it) } } catch (_: Throwable) { null }

    /** '자동'이 지금 고를 AI(받은 적이 없으면 이 기기에서 바로 정한 것) */
    fun autoProv(): String = last.optString("auto").ifEmpty { AiCall.autoProvider() }.ifEmpty { "claude" }

    fun listen(l: () -> Unit) { listeners.add(l) }
    fun unlisten(l: () -> Unit) { listeners.remove(l) }

    internal fun resetForTest() { last = JSONObject(); listeners.clear() }
}

object LawSettingsAi {
    // 다시 그려도(설정창을 닫았다 열어도) 남는 화면 상태
    internal var addCustom = false          // 2단계 [+ 다른 AI 추가] 펼침
    internal var keySel = "claude"          // 'API 키 · 연결'에서 고른 회사("__new__"면 새 AI 추가)
    internal var lawKeyEdit = false         // 법제처 키 [바꾸기]
    internal var prepListOpen = false       // 미리 준비 '목록 보기'
    internal var stepPick: String? = null   // 단계 고르기 줄을 연 일
    internal val own = HashSet<String>()    // 모델 고르기에서 '직접 쓰기'를 고른 칸

    // 받아 둔 목록(받는 동안은 앞 것을 그대로 보여요)
    @Volatile internal var models: JSONObject? = null
    internal var usage: JSONObject
        get() = AiUsage.last
        set(v) { AiUsage.put(v) }
    /** 설정창마다 사용량이 바뀌면 다시 그리는 듣는 이 */
    internal val usageL = WeakHashMap<SettingsHost, () -> Unit>()
    @Volatile internal var keys: JSONObject? = null
    @Volatile internal var keysErr: String = ""
    /** PC에서 키 상태 받기: 0 아직, 1 받는 중, 2 받음(설정창을 열거나 키를 바꾸면 다시 받아요) */
    @Volatile internal var keysPc = 0
    @Volatile internal var preps: JSONObject? = null
    /** 설정창마다 목록을 받은 장(받을 거리 이름 → 그때의 장). 같은 장을 다시 그릴 때는 다시 받지 않아요. */
    internal val loadedSec = WeakHashMap<SettingsHost, HashMap<String, String>>()

    val EFF_KO = mapOf("none" to "생각 안 함", "minimal" to "아주 낮음", "low" to "낮음", "medium" to "보통", "high" to "높음",
        "xhigh" to "엑스트라 하이", "max" to "최대", "ultra" to "울트라")
    fun effKo(e: String): String = if (e.isEmpty()) "기본" else EFF_KO[e] ?: e
    /** 코덱스 모델이 추론 수준 목록을 주지 않았을 때 */
    val CODEX_EFF = listOf("low", "medium", "high", "xhigh", "max")

    /** 키 보관함의 회사: 키 이름, 화면 이름, 키 발급 페이지 */
    val KEY_AI = listOf(
        Triple("claude", "클로드", "https://console.anthropic.com/settings/keys"),
        Triple("openai", "OpenAI", "https://platform.openai.com/api-keys"),
        Triple("gemini", "제미나이", "https://aistudio.google.com/docs/api-key"),
        Triple("deepseek", "딥시크", "https://api-docs.deepseek.com/"),
        Triple("grok", "Grok (xAI)", "https://console.x.ai/"),
        Triple("openrouter", "OpenRouter", "https://openrouter.ai/keys")
    )

    /** OpenAI 호환으로 묻는 정해 둔 회사 */
    data class Compat(val name: String, val baseUrl: String, val def: String, val keyUrl: String, val mk: String, val vk: String, val wk: String)
    val COMPAT = mapOf(
        "grok" to Compat("Grok (xAI)", "https://api.x.ai/v1", AiCall.GROK_DEF, "https://console.x.ai/", "km", "kv", "kw"),
        "openrouter" to Compat("OpenRouter", "https://openrouter.ai/api/v1", AiCall.OPENROUTER_DEF, "https://openrouter.ai/keys", "om", "ov", "ow")
    )

    fun isCustomAi(p: String): Boolean = AiCall.CUSTOM_ID_RE.matches(p)
    fun aiLabel(p: String): String = if (p.isEmpty()) "AI" else LawSet.providerLabel(p)
    /** 코덱스는 OpenAI 키로 물어요 */
    fun keyProvOf(k: String): String = if (k == "codex") "openai" else k

    /** 판례 화면 위 줄 AI 단추 글: "AI: 고른 AI"(자동이면 지금 묻는 AI를 괄호로) + 읽는 중·못 읽음 */
    fun topLabel(busy: Boolean, error: Boolean): String {
        val auto = if (LawSet.ai == "auto") " (${aiLabel(AiUsage.autoProv())})" else ""
        return "AI: ${aiLabel(LawSet.ai)}$auto" + (if (busy) " · 읽는 중" else if (error) " · 못 읽음" else "")
    }

    /** 코덱스 모델 하나가 가질 수 있는 추론 수준(모델마다 달라요). 모델 번호가 없으면 코덱스 기본 모델 것을 봐요. */
    fun codexEfforts(id: String): List<String> {
        val x = models?.optJSONObject("codex") ?: JSONObject()
        val want = id.ifEmpty { x.optString("default") }
        val ms = x.optJSONArray("models") ?: JSONArray()
        for (i in 0 until ms.length()) {
            val o = ms.optJSONObject(i) ?: continue
            if (o.optString("id") != want) continue
            val e = o.optJSONArray("efforts")
            if (e != null && e.length() > 0) return strs(e).filter { it.isNotEmpty() }
            break
        }
        return CODEX_EFF
    }

    /**
     * 모델을 바꿨을 때: 저장해 둔 추론 수준이 새 모델에 없으면 되돌려요(위 줄은 '기본', 화면별 설정은 '…과 같음').
     * 네 화면(위 줄·질문 탭·법률 질문 창·답안으로 쓰기)을 다 보고 바꾼 설정 이름을 돌려줘요.
     */
    fun cfgFixAll(): List<String> {
        val m = models ?: return emptyList()
        val claudeEff = strs(m.optJSONObject("claude")?.optJSONArray("efforts")).filter { it.isNotEmpty() }
        val out = ArrayList<String>()
        fun one(ek: String, px: String, codex: Boolean) {
            val e = if (px.isEmpty()) (if (ek == "ce") LawSet.ce else LawSet.xe) else (LawSet.cfgRaw(ek) ?: return)
            if (e.isEmpty() || e == LawSet.SAME) return
            val ok = if (codex) {
                var id = if (px.isEmpty()) LawSet.xm else LawSet.cfgRaw(px + "Xm")
                if (id == null || id == LawSet.SAME) id = if (px.isNotEmpty()) LawSet.baseVals(px)["Xm"].orEmpty() else ""
                e in codexEfforts(id)
            } else e in claudeEff
            if (ok) return
            if (px.isEmpty()) { if (ek == "ce") LawSet.ce = "" else LawSet.xe = ""; LawSet.save() } else LawSet.setCfg(ek, LawSet.SAME)
            out.add(ek)
        }
        one("ce", "", false); one("xe", "", true)
        for (px in listOf("ask", "law", "ans")) { one(px + "Ce", px, false); one(px + "Xe", px, true) }
        return out
    }

    /** 키를 저장해 둔 회사인지(받아 둔 키 상태 → 모델 목록의 key 순서로 봐요) */
    internal fun hasApiKey(k: String): Boolean {
        val kp = keyProvOf(k)
        if (keys?.optJSONObject("keys")?.optJSONObject(kp)?.optBoolean("has") == true) return true
        if (models?.optJSONObject(k)?.opt("key") == true) return true
        return false
    }

    /** 사용량 한 줄(태블릿에서는 어느 길로 묻는지, PC를 거치면 5시간·이번 주 몇 %) */
    internal fun usageText(p: String): CharSequence {
        val t = usage.optJSONObject("tablet")
        val tv = t?.opt(p)
        if (tv is String && tv.isNotEmpty()) return tv
        if (p == "claude") {
            val c = usage.optJSONObject("claude") ?: JSONObject()
            val sb = SpannableStringBuilder()
            c.optJSONObject("five_hour")?.let { sb.append("5시간 ").append(pctLine(it.opt("pct"))) }
            c.optJSONObject("seven_day")?.let { if (sb.isNotEmpty()) sb.append(" · "); sb.append("이번 주 ").append(pctLine(it.opt("pct"))) }
            return if (sb.isNotEmpty()) sb else "아직 모름 (한 번 부르면 보여요)"
        }
        if (p == "gemini" || p == "deepseek" || p == "grok" || p == "openrouter" || isCustomAi(p)) {
            val has: Any? = if (!isCustomAi(p)) models?.optJSONObject(p)?.opt("key")
                else keys?.optJSONObject("keys")?.optJSONObject(p)?.optBoolean("has") == true
            return if (has == false) "API 키가 아직 없어요" else "API 키로 물어요 · 쓴 만큼 요금"
        }
        val c = usage.optJSONObject("codex") ?: JSONObject()
        val h5 = c.opt("h5").takeIf { it != null && it != JSONObject.NULL }
        val wk = c.opt("week").takeIf { it != null && it != JSONObject.NULL }
        if (h5 == null && wk == null) return "아직 모름"
        return SpannableStringBuilder("5시간 ").append(pctLine(h5)).append(" · 이번 주 ").append(pctLine(wk))
    }

    private fun pctLine(w: Any?): CharSequence {
        val n = (w as? Number)?.toDouble() ?: return "아직 모름"
        val num = if (n % 1.0 == 0.0) n.toLong().toString() else n.toString()
        val sb = SpannableStringBuilder("$num% ")
        val s = sb.length
        sb.append(" ")
        sb.setSpan(BarSpan(n.coerceIn(0.0, 100.0).toFloat()), s, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        return sb
    }

    /** 사용량 막대(42×6, 둥근 모서리). 글 줄 안에 그려요. */
    private class BarSpan(val pct: Float) : ReplacementSpan() {
        override fun getSize(paint: Paint, text: CharSequence?, start: Int, end: Int, fm: Paint.FontMetricsInt?): Int = (paint.textSize * 3.2f).toInt()
        override fun draw(c: Canvas, text: CharSequence?, start: Int, end: Int, x: Float, top: Int, y: Int, bottom: Int, paint: Paint) {
            val w = paint.textSize * 3f; val h = paint.textSize * 0.45f
            val cy = (top + bottom) / 2f
            val r = RectF(x, cy - h / 2, x + w, cy + h / 2)
            val p = Paint(Paint.ANTI_ALIAS_FLAG)
            p.color = Color.parseColor("#E3E7EE"); c.drawRoundRect(r, h / 2, h / 2, p)
            p.color = Color.parseColor("#3182F6"); c.drawRoundRect(RectF(r.left, r.top, r.left + w * pct / 100f, r.bottom), h / 2, h / 2, p)
        }
    }

    internal fun strs(a: JSONArray?): List<String> {
        if (a == null) return emptyList()
        return (0 until a.length()).map { val v = a.opt(it); if (v == null || v == JSONObject.NULL) "" else v.toString() }
    }

    internal fun esc(s: String): String = TextUtils.htmlEncode(s)

    /** 화면 글의 굵게·코드 표시(<b>, <code>, <br>)를 그대로 보여요 */
    internal fun html(s: String): CharSequence {
        val t = s.replace("<code>", "<tt>").replace("</code>", "</tt>")
        val sp = Html.fromHtml(t, Html.FROM_HTML_MODE_COMPACT)
        var end = sp.length
        while (end > 0 && sp[end - 1] == '\n') end--
        return sp.subSequence(0, end)
    }

    internal fun whenStr(t: Long): String {
        if (t <= 0) return ""
        val c = Calendar.getInstance().apply { timeInMillis = t * 1000 }
        return "${c.get(Calendar.MONTH) + 1}/${c.get(Calendar.DAY_OF_MONTH)} ${c.get(Calendar.HOUR_OF_DAY)}시"
    }

    /** 받침 있으면 a(은·을·이), 없으면 b(는·를·가). 숫자로 끝나면 읽는 소리로 봐요. */
    internal fun josaOf(w: String, a: String, b: String): String {
        val ch = w.lastOrNull() ?: return b
        if (ch.isDigit()) return if (ch in "013678") a else b
        val c = ch.code - 0xAC00
        return if (c in 0 until 11172 && c % 28 > 0) a else b
    }
    internal fun josa(w: String, a: String, b: String): String = w + josaOf(w, a, b)

    // ───────── 실행 방식(단계) 안내 ─────────

    internal fun runName(k: String): String = LawPrompts.jobName(k)
    internal fun runNames(list: Collection<String>): String = list.joinToString(", ") { runName(it) }
    internal fun stepJobs(n: Int): List<String> = LawPrompts.activeRunKeys().filter { LawSet.stepOf(it) == n }

    /** 꼭 있어야 하는 앞 일(이어서 모두) */
    private fun needsAll(k: String, seen: LinkedHashSet<String> = LinkedHashSet()): LinkedHashSet<String> {
        for (d in LawPrompts.RUN_NEED[k].orEmpty()) if (seen.add(d)) needsAll(d, seen)
        return seen
    }

    /** 저절로 하는 일의 앞 일이 더 늦은 단계나 누를 때만에 있으면 먼저 함께, 같은 단계면 끝난 뒤 */
    internal fun needNote(k: String): String {
        val s = LawSet.stepOf(k); if (s == 0) return ""
        val all = needsAll(k).toList()
        val late = all.filter { val t = LawSet.stepOf(it); t == 0 || t > s }
        val same = all.filter { LawSet.stepOf(it) == s }
        return listOf(if (late.isNotEmpty()) "${runNames(late)} 먼저 함께" else "", if (same.isNotEmpty()) "${runNames(same)} 끝난 뒤" else "")
            .filter { it.isNotEmpty() }.joinToString(", ")
    }

    internal fun runSummaryText(): String {
        val n = LawSet.stepCount()
        val parts = ArrayList<String>()
        for (s in 1..n) {
            val l = stepJobs(s)
            if (l.isNotEmpty()) parts.add("${s}단계: " + l.joinToString("·") { if (it == "mark") "판결 읽기" else runName(it) })
        }
        val tap = stepJobs(0)
        if (parts.isEmpty()) return "모두 누를 때만 실행"
        return parts.joinToString(" → ") + (if (tap.isNotEmpty()) " (그 외 ${tap.size}개는 누를 때만)" else "")
    }

    /** 지금 고른 대로면 판례 하나를 열 때 몇 번 묻는지, 처음에 몇 개가 함께 도는지 */
    internal fun runGuide(): String {
        val keys = LawPrompts.activeRunKeys()
        val asked = LinkedHashSet<String>(); val seen = HashSet<String>()
        fun add(k: String) { if (!seen.add(k)) return; if (k !in LawPrompts.NO_AI_JOBS) asked.add(k); LawPrompts.RUN_NEED[k].orEmpty().forEach { add(it) } }
        keys.filter { LawSet.stepOf(it) > 0 }.forEach { add(it) }
        val first = LinkedHashSet<String>()
        fun s0(k: String) { val n = LawPrompts.RUN_NEED[k].orEmpty(); if (n.isEmpty()) first.add(k) else n.forEach { s0(it) } }
        // 단계가 있는 일 가운데 앞에 일이 있는 단계가 없는 것(처음 단계)
        val firstStep = (1..LawSet.stepCount()).firstOrNull { stepJobs(it).isNotEmpty() }
        if (firstStep != null) stepJobs(firstStep).forEach { s0(it) }
        val par = if (LawSet.par > 0) LawSet.par else 0
        val taps = keys.filter { LawSet.stepOf(it) == 0 && it !in LawPrompts.NO_AI_JOBS }
        val pub = AppEdition.isPublic
        var t = "지금 고른 대로면 판례 하나를 처음 열 때 AI에게 ${asked.size}번 물어요(저장해 둔 답이 있는 일은 다시 묻지 않아요). 처음에는 ${if (par > 0) minOf(first.size, par) else first.size}개를 동시에 물어요" +
            (if (par > 0 && first.size > par) "(같은 AI는 ${par}개씩)" else "") + "."
        if (taps.isNotEmpty()) t += " 누를 때만인 일(${runNames(taps)})은 누를 때마다 한 번씩 더 물어요."
        return t + " 검토·변형 사실은 사실·적용 답이, 원심·사실·적용${if (pub) "" else "·선택형·사례형·기록형·종이 묶음"}·참조된 판례는 판결 읽기 답이 있어야 해서, 그 답이 없으면 그 일부터 함께 해요." +
            (if (pub) "" else " 종이 묶음은 AI에게 묻지 않고 판결 읽기 답으로 만들어요(사용량 없음). 사례형은 사례 문제와 답안까지, 기록형은 이 판례 부분의 답안까지 써서 선택형보다 사용량이 더 들어요.") +
            " 저장해 둔 답은 늘 바로 보여요" + (if (pub) "." else "(사례형·기록형 답안은 누를 때 펼쳐요).")
    }
}

// ───────── 공용 모양 ─────────

private val STEP_H = Color.parseColor("#1B4F9C")
private val DOT = Color.parseColor("#1D9E75")
private val WARN_BG = Color.parseColor("#FFF6E5")
private val WARN_LINE = Color.parseColor("#F0C36D")

/** 값을 바꾼 뒤 설정창 머리줄의 '저장했어요'를 잠깐 띄워요(머리줄에 tag "settings_saved" 칸이 있을 때) */
internal fun SettingsHost.flashSaved() {
    val v = rootFrame.findViewWithTag<View>("settings_saved") ?: return
    v.visibility = View.VISIBLE
    v.removeCallbacks(hideSaved)
    v.postDelayed(hideSaved, 1400)
}
private val SettingsHost.hideSaved: Runnable
    get() = savedHiders.getOrPut(this) { Runnable { rootFrame.findViewWithTag<View>("settings_saved")?.visibility = View.GONE } }
private val savedHiders = WeakHashMap<SettingsHost, Runnable>()

/** 알림(ms: 웹 판례보기와 같은 표시 시간) */
private fun SettingsHost.say(msg: String, @Suppress("UNUSED_PARAMETER") kind: String = "info", ms: Long = 2600L) = nav.toast(msg, ms)

/** 받아 온 목록으로 다시 그려요(글 칸에 쓰는 중이면 쓰던 글이 지워지지 않게 그리지 않아요) */
private fun SettingsHost.paneRefresh() {
    if (alive && rootFrame.findFocus() !is EditText) renderAll()
}

/** 누른 뒤 다시 그리기 */
private fun SettingsHost.paneRedraw() {
    if (!alive) return
    rootFrame.findFocus()?.clearFocus()
    renderAll()
}

private fun SettingsHost.tv(text: CharSequence, sizeSp: Float, color: Int = LawUi.TEXT, weight: Int = 400): TextView = TextView(ctx).apply {
    LawFonts.apply(this, weight)
    this.text = text
    setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(sizeSp))
    setTextColor(color)
    setLineSpacing(0f, 1.25f)
}

private fun SettingsHost.lp(w: Int = ViewGroup.LayoutParams.MATCH_PARENT, top: Float = 0f, bottom: Float = 0f) =
    LinearLayout.LayoutParams(w, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = LawUi.dp(ctx, top); bottomMargin = LawUi.dp(ctx, bottom) }

private fun SettingsHost.stepHead(parent: LinearLayout, text: String, q: String) {
    parent.addView(tv(if (q.isNotEmpty()) LawUi.highlightFound(text, q) else text, 12.5f, STEP_H, 700), lp(bottom = 6f))
}

/** 설명 한 줄(작은 회색 글) */
private fun SettingsHost.note(parent: LinearLayout, text: CharSequence, top: Float = 0f, bottom: Float = 10f, color: Int = LawUi.SUBTLE): TextView =
    tv(text, 12.5f, color).also { parent.addView(it, lp(top = top, bottom = bottom)) }

/** 더 작은 안내 한 줄 */
private fun SettingsHost.wnote(parent: LinearLayout, text: CharSequence): TextView =
    tv(text, 11.5f, LawUi.SUBTLE).also { it.setPadding(0, LawUi.dp(ctx, 3f), 0, LawUi.dp(ctx, 2f)); parent.addView(it, lp()) }

private fun SettingsHost.row(parent: LinearLayout, top: Float = 0f, bottom: Float = 6f): LinearLayout = LinearLayout(ctx).apply {
    orientation = LinearLayout.HORIZONTAL
    gravity = Gravity.CENTER_VERTICAL
    parent.addView(this, lp(top = top, bottom = bottom))
}

private fun SettingsHost.flow(parent: LinearLayout, top: Float = 0f, bottom: Float = 10f): LawFlowLayout =
    LawFlowLayout(ctx, 6f, 6f).also { parent.addView(it, lp(top = top, bottom = bottom)) }

private fun wrap() = ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)

/** 단추(primary면 파란 바탕) */
private fun SettingsHost.btn(label: String, primary: Boolean = false, enabled: Boolean = true, onClick: () -> Unit): TextView =
    LawUi.pillBtn(ctx, label, primary = primary && enabled, padH = 11f, padV = 5f) { onClick() }.apply {
        isEnabled = enabled
        if (!enabled) alpha = 0.45f
    }

/** 위에 선을 긋고 안쪽을 띄운 칸(3단계 등) */
private fun SettingsHost.section(parent: LinearLayout): LinearLayout {
    parent.addView(LawUi.divider(ctx), lp(top = 8f))
    return LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(0, LawUi.dp(ctx, 12f), 0, 0)
        parent.addView(this, lp())
    }
}

/** 고르는 칸(누르면 목록이 내려와요) */
private fun SettingsHost.selBtn(items: List<Pair<String, String>>, cur: String, onPick: (String) -> Unit): TextView {
    val label = items.firstOrNull { it.first == cur }?.second ?: items.firstOrNull()?.second.orEmpty()
    return TextView(ctx).apply {
        LawFonts.apply(this, 400)
        text = "$label ▾"
        setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(12.5f))
        setTextColor(LawUi.TEXT)
        background = LawUi.roundBg(ctx, Color.WHITE, LawUi.LINE, 6f)
        setPadding(LawUi.dp(ctx, 8f), LawUi.dp(ctx, 4f), LawUi.dp(ctx, 8f), LawUi.dp(ctx, 4f))
        maxLines = 2
        setOnClickListener { v ->
            val pm = PopupMenu(ctx, v)
            items.forEachIndexed { i, it -> pm.menu.add(0, i, i, it.second) }
            pm.setOnMenuItemClickListener { mi -> onPick(items[mi.itemId].first); true }
            pm.show()
        }
    }
}

/** 글 칸(masked면 가려요). 자동 완성·맞춤법 제안은 켜지 않아요. */
private fun SettingsHost.field(hint: String, value: String = "", masked: Boolean = false): EditText = LawUi.inputBox(ctx, hint).apply {
    setText(value)
    importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
    inputType = if (masked) InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        else InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
    if (masked) typeface = LawFonts.of(400)
}

private fun SettingsHost.check(label: String, on: Boolean, onChange: ((Boolean) -> Unit)? = null): CheckBox = CheckBox(ctx).apply {
    LawFonts.apply(this, 400)
    text = label
    isChecked = on
    setTextColor(LawUi.TEXT)
    setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(12.5f))
    if (onChange != null) setOnCheckedChangeListener { _, b -> onChange(b) }
}

private fun SettingsHost.link(text: String, url: String): TextView = tv(text, 12.5f, LawUi.FOUND, 600).apply {
    paintFlags = paintFlags or Paint.UNDERLINE_TEXT_FLAG
    setOnClickListener { nav.openUrlExternal(url) }
}

/** 고른 단추 줄(굵은 제목 + 작은 설명) */
private fun SettingsHost.choices(parent: LinearLayout, items: List<Triple<String, String, String>>, sel: String, onPick: (String) -> Unit) {
    val r = LinearLayout(ctx).apply { orientation = if (effWDp >= 560f) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL }
    items.forEachIndexed { i, (v, t, d) ->
        val c = LawUi.tileChoiceCard(ctx, t, d, v == sel) { onPick(v) }
        val p = if (r.orientation == LinearLayout.HORIZONTAL) LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply { if (i > 0) leftMargin = LawUi.dp(ctx, 8f) }
            else LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { if (i > 0) topMargin = LawUi.dp(ctx, 8f) }
        r.addView(c, p)
    }
    parent.addView(r, lp())
}

/** 회사 탭(키가 있으면 초록 점) */
private fun SettingsHost.provTab(label: String, on: Boolean, dotTitle: String?, onClick: () -> Unit): View = LinearLayout(ctx).apply {
    orientation = LinearLayout.HORIZONTAL
    gravity = Gravity.CENTER_VERTICAL
    background = if (on) LawUi.roundBg(ctx, Color.parseColor("#EFF5FF"), LawUi.ACCENT, 8f, 1f) else LawUi.roundBg(ctx, Color.WHITE, LawUi.LINE, 8f, 1f)
    setPadding(LawUi.dp(ctx, 12f), LawUi.dp(ctx, 6f), LawUi.dp(ctx, 12f), LawUi.dp(ctx, 6f))
    addView(tv(label, 13f, if (on) Color.parseColor("#1B4F9C") else LawUi.TEXT, if (on) 600 else 400))
    if (dotTitle != null) {
        val d = LawUi.dp(ctx, 7f)
        addView(View(ctx).apply { background = LawUi.roundBg(ctx, DOT, 0, 4f); contentDescription = dotTitle; tooltipText = dotTitle },
            LinearLayout.LayoutParams(d, d).apply { leftMargin = LawUi.dp(ctx, 6f) })
    }
    setOnClickListener { onClick() }
}

/** 안내 상자. more가 있으면 '? 자세히 보기'를 누를 때 펼쳐요. */
private fun SettingsHost.guideTip(parent: LinearLayout, text: String, more: String? = null) {
    val box = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        background = LawUi.roundBg(ctx, Color.parseColor("#F5F6F8"), Color.parseColor("#E3E7EE"), 8f)
        setPadding(LawUi.dp(ctx, 11f), LawUi.dp(ctx, 8f), LawUi.dp(ctx, 11f), LawUi.dp(ctx, 8f))
    }
    box.addView(tv(LawSettingsAi.html(text), 12.5f, Color.parseColor("#444C56")))
    if (more != null) {
        val body = tv(LawSettingsAi.html(more), 12f, Color.parseColor("#555E68")).apply { visibility = View.GONE; setPadding(0, LawUi.dp(ctx, 6f), 0, 0) }
        val sum = tv("? 자세히 보기", 12f, LawUi.ACCENT, 600).apply { setPadding(0, LawUi.dp(ctx, 4f), 0, 0) }
        sum.setOnClickListener { body.visibility = if (body.visibility == View.VISIBLE) View.GONE else View.VISIBLE }
        box.addView(sum); box.addView(body)
    }
    parent.addView(box, lp(top = 6f, bottom = 10f))
}

/** 접었다 펴는 칸. 머리를 누르면 펼침이 바뀌고 onToggle로 알려요. */
private fun SettingsHost.details(parent: LinearLayout, title: String, open: Boolean, onToggle: ((Boolean) -> Unit)? = null): LinearLayout {
    val body = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; visibility = if (open) View.VISIBLE else View.GONE; setPadding(LawUi.dp(ctx, 4f), LawUi.dp(ctx, 4f), 0, 0) }
    val head = tv((if (open) "▾ " else "▸ ") + title, 12.5f, LawUi.TEXT, 600)
    head.setOnClickListener {
        val now = body.visibility != View.VISIBLE
        body.visibility = if (now) View.VISIBLE else View.GONE
        head.text = (if (now) "▾ " else "▸ ") + title
        onToggle?.invoke(now)
    }
    parent.addView(head, lp(top = 6f))
    parent.addView(body, lp())
    return body
}

// ───────── 목록 받기 ─────────

private fun SettingsHost.loadKeysNow(force: Boolean = false) {
    val S = LawSettingsAi
    if (LawApi.keysViaPc()) {
        // PC 길: 그리는 동안 기다리지 않게 뒤에서 받고, 받으면 다시 그려요
        if (S.keysPc == 1 || (S.keysPc == 2 && !force)) return
        S.keysPc = 1
        Thread({
            var k: JSONObject? = null
            var err = ""
            try { k = LawApi.keysState() } catch (e: Throwable) { err = Py.msg(e) }
            main.post {
                S.keysPc = 2
                if (k != null) S.keys = k
                S.keysErr = err
                if (alive) paneRefresh()
            }
        }, "keys-pc").start()
        return
    }
    S.keysPc = 0
    try {
        LawSettingsAi.keys = LawApi.keysState()
        LawSettingsAi.keysErr = ""
    } catch (e: Throwable) {
        LawSettingsAi.keysErr = Py.msg(e)
    }
}

private fun SettingsHost.loadInBg(name: String, work: () -> Unit) {
    Thread({
        try { work() } catch (_: Throwable) {}
        main.post { paneRefresh() }
    }, name).start()
}

internal fun SettingsHost.loadModels() = loadInBg("ai-models") { LawSettingsAi.models = LawApi.models() }
internal fun SettingsHost.loadUsage() {
    // 판례 화면이 새 사용량을 넣으면 AI 장을 다시 그려요(설정창이 닫히면 듣지 않아요)
    if (LawSettingsAi.usageL[this] == null) {
        val host = java.lang.ref.WeakReference(this)
        lateinit var l: () -> Unit
        l = {
            val h = host.get()
            if (h == null || !h.alive) AiUsage.unlisten(l)
            else if (h.curSec == "ai" || h.curSec.startsWith("ai.")) h.paneRefresh()
        }
        LawSettingsAi.usageL[this] = l
        AiUsage.listen(l)
    }
    Thread({ AiUsage.load() }, "ai-usage").start()
}
internal fun SettingsHost.loadPreps() = loadInBg("ai-preps") {
    LawSettingsAi.preps = try {
        if (!AppEdition.isPublic && AppSet.aiWhere == "pc") Net.getJson("/api/prep", 15_000) else PPrep.status()
    } catch (e: Throwable) {
        JSONObject().put("err", Py.msg(e))
    }
}

/** 장을 열 때 한 번 받아요(같은 장을 다시 그릴 때는 받지 않아요) */
private fun SettingsHost.loadOnOpen(what: String, work: () -> Unit) {
    val m = LawSettingsAi.loadedSec.getOrPut(this) { HashMap() }
    if (m.values.any { it != curSec }) m.clear()   // 다른 장으로 옮겨 왔으면 모두 새로 받아요
    if (m[what] == curSec) return
    m[what] = curSec
    work()
}

// ───────── 2. AI · 실행 방식 ─────────

/** '2. AI · 실행 방식' 장 전체(머리글 + 1–3단계 + 4단계) */
internal fun SettingsHost.buildAiPane(parent: LinearLayout, q: String = "") {
    addHeading(parent, "2. AI · 실행 방식", "답할 AI와 모델, 생각 수준, 판례를 열 때 어떤 순서로 자동 실행할지 정해요. 바꾼 값은 바로 저장돼요.", q)
    buildAiModeCard(parent, q)
    buildStepsCard(parent, q)
}

/** 1단계 연결 방식, 2단계 ChatGPT 연결 또는 AI 회사 고르기, 3단계 키·모델, 열린 판례의 AI 상태 */
internal fun SettingsHost.buildAiModeCard(parent: LinearLayout, q: String) {
    val S = LawSettingsAi
    loadOnOpen("ai") {
        loadUsage()
        loadKeysNow(force = true)
        if (S.models == null) loadModels()
    }
    val signed = try { ChatGpt.signedIn() } catch (_: Throwable) { false }
    val email = try { ChatGpt.email() } catch (_: Throwable) { "" }
    val mode = if (LawSet.ai == "off") "off" else if (AppSet.tabletAi == "key") "key" else "chatgpt"

    fun pickAiMode(m: String) {
        S.addCustom = false
        LawSet.setAiModeExplicit(m)
        flashSaved()
        if (m != "off") loadUsage()
        paneRedraw()
    }

    // 1단계
    addCard(parent, "", q) { c ->
        stepHead(c, "1단계. AI 연결 방식 고르기", q)
        choices(c, listOf(
            Triple("off", "끄기 (기본)", "AI 없이 판례·조문만 바로 조회"),
            Triple("chatgpt", "ChatGPT 구독 로그인", if (signed) email.ifEmpty { "로그인돼 있어요" } else "내 ChatGPT 요금제로 바로 사용"),
            Triple("key", "API 키 사용", "원하는 AI 회사 API 키로 사용")
        ), mode) { pickAiMode(it) }
        if (mode == "off") note(c, "AI가 꺼져 있어요. 오프라인·무료 판례 조회와 필기만 사용하며 AI 사용량을 쓰지 않아요.", top = 10f, bottom = 0f)
    }
    if (mode == "off") return

    addCard(parent, "", q) { c ->
        if (mode == "chatgpt") {
            stepHead(c, "2단계. ChatGPT 구독 연결", q)
            val st = SpannableStringBuilder("상태: ")
            st.append(LawSettingsAi.html("<b>${if (signed) "로그인됨" else "로그인 필요"}</b>"))
            if (signed && email.isNotEmpty()) st.append(" (").append(email).append(")")
            st.append(" · ").append(S.usageText("codex"))
            note(c, st, bottom = 8f)
            val r = row(c, bottom = 10f)
            r.addView(btn(if (signed) "ChatGPT 로그아웃" else "ChatGPT로 로그인", primary = true) {
                if (try { ChatGpt.signedIn() } catch (_: Throwable) { false }) nav.logoutChatGpt() else nav.startChatGptLogin()
                main.postDelayed({ paneRefresh() }, 350)
            }, wrap())
            if (S.usage.optJSONObject("tablet")?.optBoolean("plan") == true) {
                val pr = row(c)
                pr.addView(tv("ChatGPT 요금제 사용 중 · ", 12.5f))
                pr.addView(link("사용량 관리", "https://chatgpt.com/settings/usage"))
            }
            modelRow(c, "codex")
        } else {
            val tabs = ArrayList<Pair<String, String>>()
            if (!AppEdition.isPublic || LawSet.savedKeyCount() >= 2) tabs.add("auto" to "자동")
            tabs.addAll(listOf("claude" to "클로드", "codex" to "OpenAI", "gemini" to "제미나이", "deepseek" to "딥시크", "grok" to "Grok (xAI)", "openrouter" to "OpenRouter"))
            for (ca in LawSet.customAis()) tabs.add(ca.id to ca.name.ifEmpty { ca.id })
            val selP = LawSet.ai
            stepHead(c, "2단계. 사용할 AI 회사 고르기", q)
            val f = flow(c)
            for ((k, n) in tabs) {
                f.addView(provTab(n, !S.addCustom && selP == k, if (isConn(k, signed)) "연결돼 있어요" else null) {
                    S.addCustom = false
                    LawSet.aiPick(k)
                    flashSaved()
                    paneRedraw()
                }, wrap())
            }
            f.addView(provTab("+ 다른 AI 추가", S.addCustom, null) { S.addCustom = !S.addCustom; paneRedraw() }.apply {
                tooltipText = "OpenAI 호환 API 회사를 제한 없이 추가해요"
            }, wrap())

            val sec = section(c)
            when {
                S.addCustom -> addCustomForm(sec, q)
                selP == "auto" -> {
                    val nowP = S.usage.optString("auto").ifEmpty { "claude" }
                    stepHead(sec, "3단계. 자동 선택 상태", q)
                    note(sec, LawSettingsAi.html("덜 쓴 AI로 알아서 물어요. 지금은 <b>${LawSettingsAi.esc(S.aiLabel(nowP))}</b> 차례예요."), bottom = 6f)
                    wnote(sec, SpannableStringBuilder("클로드: ").append(S.usageText("claude")).append(" · OpenAI/코덱스: ").append(S.usageText("codex")))
                }
                else -> {
                    val kp = S.keyProvOf(selP)
                    val kInfo = S.KEY_AI.firstOrNull { it.first == kp }
                    val curK = S.keys?.optJSONObject("keys")?.optJSONObject(kp) ?: JSONObject()
                    val has = curK.optBoolean("has")
                    val label = if (selP == "codex") "OpenAI" else S.aiLabel(selP)
                    stepHead(sec, "3단계. $label API 키 · 모델 설정", q)
                    val r = row(sec, bottom = 6f)
                    val inp = field(if (has) "새 키로 바꾸기" else "여기에 $label API 키 붙여 넣기", masked = true)
                    r.addView(inp, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = LawUi.dp(ctx, 8f) })
                    r.addView(btn("저장", primary = true) {
                        val v = inp.text.toString().trim()
                        if (v.isEmpty()) say("키를 먼저 입력해 주세요.") else saveKey(kp, v)
                    }, wrap())
                    if (has) r.addView(btn("지우기") { saveKey(kp, "") }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = LawUi.dp(ctx, 8f) })
                    val nr = row(sec, bottom = 10f)
                    nr.addView(tv(if (has) "저장된 $label 키: …${curK.optString("tail")}" else "저장된 $label 키가 없어요.", 12.5f, LawUi.SUBTLE))
                    if (kInfo != null) { nr.addView(tv(" · ", 12.5f, LawUi.SUBTLE)); nr.addView(link("키 발급 페이지 열기", kInfo.third)) }
                    modelRow(sec, selP)
                }
            }
        }

        // 열린 판례의 AI 상태
        val cv = LawCaseView.active()?.takeIf { it.sideCurrent() != null }
        val st = try { cv?.aiWindowStatus().orEmpty() } catch (_: Throwable) { "" }
        if (st.isNotEmpty()) c.addView(tv(st, 11.5f, LawUi.SUBTLE), lp(top = 8f))
        if (cv != null && LawSet.ai != "off") {
            val r = row(c, top = 8f, bottom = 0f)
            r.addView(btn("이 판례 다시 묻기", primary = true) { try { cv.redoAllJobs() } catch (_: Throwable) {}; paneRedraw() }, wrap())
        }
    }
}

/** 키로 물을 수 있게 연결됐는지(초록 점) */
private fun isConn(k: String, signed: Boolean): Boolean {
    val S = LawSettingsAi
    fun hasUse(o: JSONObject?, vararg ks: String) = o != null && ks.any { val v = o.opt(it); v != null && v != JSONObject.NULL && v != false }
    return when {
        k == "codex" -> signed || S.hasApiKey("codex") || hasUse(S.usage.optJSONObject("codex"), "h5", "week")
        k == "claude" -> S.hasApiKey("claude") || hasUse(S.usage.optJSONObject("claude"), "five_hour", "seven_day")
        k in listOf("gemini", "deepseek", "grok", "openrouter") -> S.hasApiKey(k)
        S.isCustomAi(k) -> S.hasApiKey(k)
        else -> false
    }
}

/** 키 저장·지우기(빈 키면 지워요). 그 뒤 모델 목록과 사용량을 다시 받아요. */
private fun SettingsHost.saveKey(prov: String, value: String, failPre: String = "키를 저장하지 못했어요: ", after: (() -> Unit)? = null) {
    val S = LawSettingsAi
    fun done(k: JSONObject) {
        S.keys = k
        S.keysErr = ""
        if (prov == "law") S.lawKeyEdit = false
        flashSaved()
        S.models = null
        loadModels(); loadUsage()
        after?.invoke()
        paneRedraw()
    }
    if (LawApi.keysViaPc()) {
        // PC 길은 인터넷을 거쳐서 뒤 스레드에서 저장해요
        Thread({
            var k: JSONObject? = null
            var err: Throwable? = null
            try { k = LawApi.keysSet(prov, value) } catch (e: Throwable) { err = e }
            main.post {
                if (k != null) { S.keysPc = 2; if (alive) done(k) else S.keys = k }
                else say(failPre + Py.msg(err ?: Exception()), "warn", 5000L)
            }
        }, "keys-pc-set").start()
        return
    }
    try {
        done(LawApi.keysSet(prov, value))
    } catch (e: Throwable) {
        say(failPre + Py.msg(e), "warn", 5000L)
    }
}

/** 고른 AI의 모델·생각 수준 줄 */
private fun SettingsHost.modelRow(parent: LinearLayout, p: String) {
    val S = LawSettingsAi
    val models = S.models
    if (models == null && !S.isCustomAi(p)) return
    when {
        p == "claude" -> {
            val m = models!!.optJSONObject("claude") ?: JSONObject()
            val ms = m.optJSONArray("models") ?: JSONArray()
            val items = (0 until ms.length()).mapNotNull { ms.optJSONObject(it) }.map { it.optString("id") to it.optString("name").ifEmpty { "앱 기본" } }
            val r = flowRow(parent)
            r.addView(tv("모델", 12.5f), wrap())
            r.addView(selBtn(items, LawSet.cm) { v -> setModelKey("cm", v) }, wrap())
            r.addView(tv("생각", 12.5f), wrap())
            r.addView(selBtn(S.strs(m.optJSONArray("efforts")).map { it to S.effKo(it) }, LawSet.ce) { v -> setModelKey("ce", v) }, wrap())
        }
        p == "gemini" || p == "deepseek" -> apiModelRow(parent, p)
        p == "grok" || p == "openrouter" -> compatModelRow(parent, p)
        S.isCustomAi(p) -> customModelRow(parent, p)
        else -> {
            val m = models!!.optJSONObject("codex") ?: JSONObject()
            val ms = (m.optJSONArray("models") ?: JSONArray()).let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) } }
            val def = m.optString("default")
            val defName = if (def.isNotEmpty()) " (${ms.firstOrNull { it.optString("id") == def }?.optString("name")?.ifEmpty { null } ?: def})" else ""
            val de = m.optString("defaultEffort")
            val r = flowRow(parent)
            r.addView(tv("모델", 12.5f), wrap())
            r.addView(selBtn(listOf("" to "코덱스 기본$defName") + ms.map { it.optString("id") to it.optString("name") }, LawSet.xm) { v -> setModelKey("xm", v) }, wrap())
            r.addView(tv("생각", 12.5f), wrap())
            r.addView(selBtn(listOf("" to "기본${if (de.isNotEmpty()) " (${S.effKo(de)})" else ""}") + S.codexEfforts(LawSet.xm).map { it to S.effKo(it) }, LawSet.xe) { v -> setModelKey("xe", v) }, wrap())
        }
    }
}

private fun SettingsHost.flowRow(parent: LinearLayout): LawFlowLayout = flow(parent, bottom = 6f).apply {
    hGapPx = LawUi.dp(ctx, 6f)
}

private fun modelGet(k: String): String = when (k) {
    "cm" -> LawSet.cm; "ce" -> LawSet.ce; "xm" -> LawSet.xm; "xe" -> LawSet.xe
    "gm" -> LawSet.gm; "ge" -> LawSet.ge; "dm" -> LawSet.dm; "de" -> LawSet.de
    "km" -> LawSet.km; "om" -> LawSet.om
    else -> ""
}

private fun modelPut(k: String, v: String) {
    when (k) {
        "cm" -> LawSet.cm = v; "ce" -> LawSet.ce = v; "xm" -> LawSet.xm = v; "xe" -> LawSet.xe = v
        "gm" -> LawSet.gm = v; "ge" -> LawSet.ge = v; "dm" -> LawSet.dm = v; "de" -> LawSet.de = v
        "km" -> LawSet.km = v; "om" -> LawSet.om = v
    }
}

/** 모델·생각 고르기를 바꿨을 때. '직접 쓰기'를 고르면 이름 칸을 열어요. */
private fun SettingsHost.setModelKey(k: String, v: String) {
    val S = LawSettingsAi
    if (v == "__own") S.own.add(k) else { S.own.remove(k); modelPut(k, v) }
    if (S.cfgFixAll().isNotEmpty()) say("바꾼 모델에 없는 추론 수준이어서 기본으로 돌렸어요.")
    LawSet.save()
    flashSaved()
    paneRedraw()
}

/** '직접 쓰기' 이름 칸: 칸에 쓴 이름이 그대로 모델이 돼요(완료를 누르거나 칸을 떠날 때) */
private fun SettingsHost.ownInput(mk: String, cur: String, example: String, widthDp: Float): EditText = field("모델 이름 (예: $example)", cur).apply {
    imeOptions = EditorInfo.IME_ACTION_DONE
    var done = false
    fun commit() {
        if (done) return
        val v = text.toString().trim()
        if (v == modelGet(mk)) return
        done = true
        modelPut(mk, v); LawSet.save(); flashSaved(); post { paneRedraw() }
    }
    setOnEditorActionListener { _, a, _ -> if (a == EditorInfo.IME_ACTION_DONE) { commit(); true } else false }
    setOnFocusChangeListener { _, has -> if (!has) commit() }
    layoutParams = ViewGroup.LayoutParams(LawUi.dp(ctx, widthDp), ViewGroup.LayoutParams.WRAP_CONTENT)
}

/** 제미나이·딥시크: 목록에서 고르거나 '직접 쓰기'로 모델 이름을 써요. */
private fun SettingsHost.apiModelRow(parent: LinearLayout, p: String) {
    val S = LawSettingsAi
    val m = S.models?.optJSONObject(p) ?: JSONObject()
    val (mk, ek) = if (p == "gemini") "gm" to "ge" else "dm" to "de"
    val ms = (m.optJSONArray("models") ?: JSONArray()).let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) } }
    val cur = modelGet(mk).let { if (it == LawSet.SAME) "" else it }
    val listed = cur.isEmpty() || ms.any { it.optString("id") == cur }
    val own = !listed || mk in S.own
    val def = m.optString("default")
    val dn = if (def.isNotEmpty()) " (${ms.firstOrNull { it.optString("id") == def }?.optString("name")?.ifEmpty { null } ?: def})" else ""
    val r = flowRow(parent)
    r.addView(tv("모델", 12.5f), wrap())
    r.addView(selBtn(listOf("" to "${S.aiLabel(p)} 기본$dn") + ms.map { it.optString("id") to it.optString("name").ifEmpty { it.optString("id") } } + listOf("__own" to "직접 쓰기"),
        if (own) "__own" else cur) { v -> setModelKey(mk, v) }, wrap())
    if (own) r.addView(ownInput(mk, cur, def, 170f))
    r.addView(tv("생각", 12.5f), wrap())
    val e = modelGet(ek).let { if (it == LawSet.SAME) "" else it }
    r.addView(selBtn(listOf("" to "기본") + S.strs(m.optJSONArray("efforts")).map { it to S.effKo(it) }, e) { v -> setModelKey(ek, v) }, wrap())
    if (p == "deepseek") {
        parent.addView(check("이미지 보내기 지원 (DeepSeek 기본 꺼짐)", LawSet.dv) { b -> LawSet.dv = b; LawSet.save(); flashSaved(); paneRedraw() }, lp())
        guideTip(parent, "PDF 글자가 깨졌을 때 화면을 사진으로 찍어 AI에게 함께 보내는 기능입니다. <b>deepseek-chat</b>·<b>deepseek-reasoner</b>처럼 글자만 읽는 모델에서는 이 스위치가 꺼져 있어야 이미지 오류를 막을 수 있습니다.",
            "이미지를 지원하는 모델(예: deepseek-flash)을 쓸 때만 켜세요. 이미지 오류가 나면 이 스위치를 꺼 두면 텍스트만 깔끔하게 전송됩니다.")
    }
}

/** Grok·OpenRouter: 목록에서 고르거나 직접 쓰기, [모델 목록 불러오기], 이미지·웹 검색 지원 */
private fun SettingsHost.compatModelRow(parent: LinearLayout, p: String) {
    val S = LawSettingsAi
    val P = S.COMPAT.getValue(p)
    val m = S.models?.optJSONObject(p) ?: JSONObject()
    val cur = modelGet(P.mk)
    val list = (m.optJSONArray("models") ?: JSONArray()).let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) } }
    val listed = cur.isEmpty() || list.any { it.optString("id") == cur }
    val own = !listed || P.mk in S.own
    val r = flowRow(parent)
    r.addView(tv("모델", 12.5f), wrap())
    r.addView(selBtn(listOf("" to "${P.name} 기본 (${P.def})") + list.map { it.optString("id") to it.optString("name").ifEmpty { it.optString("id") } } + listOf("__own" to "직접 쓰기"),
        if (own) "__own" else cur) { v -> setModelKey(P.mk, v) }, wrap())
    if (own) r.addView(ownInput(P.mk, cur, P.def, 190f))
    lateinit var fb: TextView
    fb = btn("모델 목록 불러오기") {
        fb.isEnabled = false; fb.text = "불러오는 중…"
        Thread({
            var msg: String; var kind = "info"
            try {
                val got = LawApi.fetchCustomModels(p, P.baseUrl, "")
                if (got.length() == 0) msg = "모델 목록이 비어 있어요. 모델 이름을 직접 입력해 주세요."
                else {
                    val cur0 = S.models ?: JSONObject()
                    val o = cur0.optJSONObject(p) ?: JSONObject().also { cur0.put(p, it) }
                    o.put("models", got)
                    S.models = cur0
                    msg = "${S.aiLabel(p)} 모델 ${got.length()}개를 불러왔어요."
                }
            } catch (e: Throwable) { msg = Py.msg(e); kind = "warn" }
            main.post { say(msg, kind, if (kind == "warn") 6000L else 2600L); paneRedraw() }
        }, "ai-fetch-$p").start()
    }
    r.addView(fb, wrap())
    parent.addView(check("이미지 보내기 지원 (기본 켜짐)", if (p == "grok") LawSet.kv else LawSet.ov) { b -> if (p == "grok") LawSet.kv = b else LawSet.ov = b; LawSet.save(); flashSaved(); paneRedraw() }, lp())
    parent.addView(check("웹 검색 지원 (기본 꺼짐)", if (p == "grok") LawSet.kw else LawSet.ow) { b -> if (p == "grok") LawSet.kw = b else LawSet.ow = b; LawSet.save(); flashSaved(); paneRedraw() }, lp())
    guideTip(parent, "API 주소: <code>${S.esc(P.baseUrl)}</code> · 모델 이름을 직접 적거나 <b>[모델 목록 불러오기]</b>로 계정에서 쓸 수 있는 모델을 바로 가져올 수 있어요.",
        "<b>이미지 보내기 지원</b>: PDF 글자가 깨졌을 때 화면 사진을 함께 보내는 기능입니다. 글자만 읽는 모델에서 이미지 오류가 나면 이 스위치를 꺼 주세요.<br><b>웹 검색 지원</b>: 모델이 실시간 웹 검색을 지원할 때만 켜세요(OpenRouter는 켜면 모델 뒤에 <code>:online</code>이 붙습니다).<br><b>오류 대처</b>: 401/403은 API 키 확인, 402는 크레딧 충전, 404는 모델 이름 오타를 확인해 주세요.")
}

/** 직접 추가한 AI: 모델·주소와 [상세 설정](API 키 · 연결의 그 AI 칸으로) */
private fun SettingsHost.customModelRow(parent: LinearLayout, id: String) {
    val S = LawSettingsAi
    val c = LawSet.customAi(id) ?: return
    val r = flowRow(parent)
    r.addView(tv(S.html("모델: <b>${S.esc(c.model.ifEmpty { "(미입력)" })}</b> · 주소: <code>${S.esc(c.baseUrl)}</code>"), 12.5f), wrap())
    r.addView(btn("상세 설정") { S.keySel = id; goKeys() }, wrap())
    wnote(parent, S.html("이미지 보내기 지원: <b>${if (c.vision) "켜짐" else "꺼짐"}</b> · 웹 검색 지원: <b>${if (c.web) "켜짐" else "꺼짐"}</b>"))
}

/** 'API 키 · 연결' 장으로 가요 */
private fun SettingsHost.goKeys() = goSection("keys")

/** 2단계 [+ 다른 AI 추가]: 새 AI 추가 칸 */
private fun SettingsHost.addCustomForm(sec: LinearLayout, q: String) {
    val S = LawSettingsAi
    stepHead(sec, "3단계. 새 AI 추가 (OpenAI 호환)", q)
    val f = customFields(sec, null, keyHint = "여기에 API 키 붙여 넣기",
        visionNote = "PDF 화면 캡처를 함께 보내는 기능이에요. 텍스트 전용 모델에서 이미지 오류가 나면 꺼 주세요.")
    val r = row(sec, top = 10f, bottom = 0f)
    r.addView(btn("추가하기", primary = true) {
        val name = f.name.text.toString().trim()
        val baseUrl = f.url.text.toString().trim().trimEnd('/')
        val model = f.model.text.toString().trim()
        val key = f.key.text.toString().trim()
        if (name.isEmpty()) { say("표시 이름을 입력해 주세요."); return@btn }
        if (!Regex("^https?://").containsMatchIn(baseUrl)) { say("API 주소는 https:// 로 시작해야 해요."); return@btn }
        if (model.isEmpty()) { say("모델 이름을 입력해 주세요."); return@btn }
        val id = newCustomId()
        LawSet.putCustomAi(LawSet.CustomAi(id, name, baseUrl, model, f.vision.isChecked, f.web.isChecked))
        LawSet.aiSetQuiet(id)
        if (key.isNotEmpty()) saveKey(id, key, failPre = "키는 저장하지 못했어요: ")
        S.addCustom = false
        flashSaved()
        S.models = null; loadModels(); loadUsage()
        paneRedraw()
        say("'$name' AI를 추가했어요.", ms = 4000L)
    }, wrap())
    r.addView(btn("취소") { S.addCustom = false; paneRedraw() }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = LawUi.dp(ctx, 8f) })
}

internal fun newCustomId(): String {
    val rnd = (1..4).map { "0123456789abcdefghijklmnopqrstuvwxyz"[(Math.random() * 36).toInt()] }.joinToString("")
    return "custom_" + java.lang.Long.toString(System.currentTimeMillis(), 36) + rnd
}

private class CustomFields(val name: EditText, val url: EditText, val key: EditText, val model: EditText, val vision: CheckBox, val web: CheckBox)

/** 직접 추가하는 AI 칸(표시 이름·API 주소·API 키·모델 이름·자세히 정하기). 두 장이 함께 써요. */
private fun SettingsHost.customFields(parent: LinearLayout, cur: LawSet.CustomAi?, keyHint: String,
    visionNote: String = "PDF 글자가 깨졌을 때 화면을 사진으로 찍어 함께 보내는 기능이에요. 텍스트 전용 모델에서 이미지 오류가 나면 꺼 주세요."): CustomFields {
    val S = LawSettingsAi
    fun labeled(label: String, v: View, extra: View? = null) {
        val r = row(parent, bottom = 8f)
        r.addView(tv(label, 12.5f, LawUi.TEXT, 600).apply { minWidth = LawUi.dp(ctx, 96f) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = LawUi.dp(ctx, 8f) })
        r.addView(v, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (extra != null) r.addView(extra, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = LawUi.dp(ctx, 8f) })
    }
    val name = field("예: Groq, Together, 로컬 Ollama", cur?.name.orEmpty())
    labeled("표시 이름", name)
    val url = field("예: https://api.groq.com/openai/v1", cur?.baseUrl.orEmpty())
    labeled("API 주소", url)
    val ex = details(parent, "? 예시", false)
    ex.addView(tv(S.html("회사 공식 문서의 <b>Base URL</b>(보통 <code>/v1</code>으로 끝남)을 넣으세요.<br>Groq: <code>https://api.groq.com/openai/v1</code><br>Together: <code>https://api.together.xyz/v1</code><br>Perplexity: <code>https://api.perplexity.ai</code><br>Fireworks: <code>https://api.fireworks.ai/inference/v1</code>"), 12f, LawUi.SUBTLE), lp(bottom = 6f))
    val key = field(keyHint, masked = true)
    labeled("API 키", key)
    val model = field("예: llama-3.3-70b-versatile", cur?.model.orEmpty())
    val listBox = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
    lateinit var fetch: TextView
    fetch = btn("모델 목록 불러오기") {
        val baseUrl = url.text.toString().trim()
        val k = key.text.toString().trim()
        if (baseUrl.isEmpty()) { say("먼저 API 주소(Base URL)를 입력해 주세요."); return@btn }
        fetch.isEnabled = false; fetch.text = "불러오는 중…"
        Thread({
            var got: JSONArray? = null; var err = ""
            try { got = LawApi.fetchCustomModels(cur?.id.orEmpty(), baseUrl, k) } catch (e: Throwable) { err = Py.msg(e) }
            main.post {
                fetch.isEnabled = true; fetch.text = "모델 목록 불러오기"
                val list = got
                when {
                    list == null -> say(err, "warn", 6000L)
                    list.length() == 0 -> { say("모델 목록이 비어 있어요. 모델 이름을 직접 입력해 주세요."); listBox.removeAllViews() }
                    else -> {
                        listBox.removeAllViews()
                        val items = (0 until list.length()).mapNotNull { i ->
                            val o = list.optJSONObject(i)
                            val id = o?.optString("id") ?: list.optString(i)
                            val nm = o?.optString("name").orEmpty()
                            if (id.isEmpty()) null else id to (if (nm.isNotEmpty() && nm != id) "$nm ($id)" else id)
                        }
                        listBox.addView(selBtn(listOf("" to "불러온 모델 ${items.size}개 중 고르기…") + items, "") { v -> if (v.isNotEmpty()) model.setText(v) }, lp(bottom = 6f))
                        say("모델 ${items.size}개를 불러왔어요.")
                    }
                }
            }
        }, "ai-custom-models").start()
    }
    labeled("모델 이름", model, fetch)
    parent.addView(listBox, lp())
    val det = details(parent, "자세히 정하기", cur != null && (!cur.vision || cur.web))
    val vision = check("이미지 보내기 지원 (기본 켬)", cur?.vision ?: true)
    det.addView(vision, lp())
    note(det, visionNote, top = 2f, bottom = 8f)
    val web = check("웹 검색 지원 (기본 끔)", cur?.web ?: false)
    det.addView(web, lp())
    note(det, "OpenAI 호환 요청에서 자체 웹 검색을 지원할 때만 켜세요.", top = 2f, bottom = 0f)
    return CustomFields(name, url, key, model, vision, web)
}

/** 모델·생각 수준은 'AI · 실행 방식'의 3단계 안에 있어요(따로 그리는 카드 없음). */
internal fun SettingsHost.buildModelEffortCard(parent: LinearLayout, q: String) {}

/** 4단계: AI 자동 실행 방식(요약 한 줄, 단계 고르기, 미리 준비를 늘 펼쳐 보여요) */
internal fun SettingsHost.buildStepsCard(parent: LinearLayout, q: String) {
    val S = LawSettingsAi
    if (LawSet.ai == "off") return
    loadOnOpen("preps") { loadPreps() }
    addCard(parent, "", q) { c ->
        stepHead(c, "4단계. AI 자동 실행 방식", q)
        c.addView(tv(S.runSummaryText(), 12.5f, LawUi.SUBTLE), lp())
        val inner = section(c)
        runModeRows(inner)
        val pp = section(inner)
        prepBox(pp)
    }
}

private fun SettingsHost.whenStepsDone() {
    flashSaved()
    paneRedraw()
}

/** 단계 줄(1단계 … N단계, 맨 아래 누를 때만)과 설정 셋 */
private fun SettingsHost.runModeRows(c: LinearLayout) {
    val S = LawSettingsAi
    val keys = LawPrompts.activeRunKeys()
    val n = LawSet.stepCount()
    val open = S.stepPick?.takeIf { it in keys }
    note(c, "같은 단계의 일은 함께 시작하고, 앞 단계의 일이 모두 끝나면 다음 단계를 시작해요. 일을 누르면 몇 단계에 할지 고를 수 있어요.")
    for (i in 0..n) {
        val s = if (i == n) 0 else i + 1
        val l = S.stepJobs(s)
        val r = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, LawUi.dp(ctx, 5f), 0, 0) }
        r.addView(tv(if (s > 0) "${s}단계" else "누를 때만", 12.5f), LinearLayout.LayoutParams(LawUi.dp(ctx, 64f), ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = LawUi.dp(ctx, 3f) })
        val jobs = LawFlowLayout(ctx, 4f, 4f)
        if (l.isNotEmpty()) {
            for (k in l) {
                val nn = S.needNote(k)
                val label = SpannableStringBuilder(if (k == "mark") "판결 읽기(법리·당사자·키워드)" else S.runName(k))
                if (nn.isNotEmpty()) {
                    val st = label.length
                    label.append(" ($nn)")
                    label.setSpan(android.text.style.ForegroundColorSpan(LawUi.SUBTLE), st, label.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    label.setSpan(android.text.style.RelativeSizeSpan(0.92f), st, label.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                val on = open == k
                jobs.addView(tv(label, 12f, if (on) LawUi.ACCENT else LawUi.TEXT).apply {
                    background = LawUi.roundBg(ctx, Color.WHITE, if (on) LawUi.ACCENT else LawUi.LINE, 6f)
                    setPadding(LawUi.dp(ctx, 8f), LawUi.dp(ctx, 2f), LawUi.dp(ctx, 8f), LawUi.dp(ctx, 2f))
                    tooltipText = "누르면 몇 단계에 할지 고를 수 있어요"
                    setOnClickListener { S.stepPick = if (S.stepPick == k) null else k; paneRedraw() }
                }, wrap())
            }
        } else if (s > 0) {
            jobs.addView(tv("비어 있어요(건너뛰어요)", 11.5f, LawUi.SUBTLE), wrap())
            jobs.addView(btn("지우기") { LawSet.delEmptyStep(s); whenStepsDone() }, wrap())
        } else {
            jobs.addView(tv("없어요", 11.5f, LawUi.SUBTLE), wrap())
        }
        r.addView(jobs, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        c.addView(r, lp())
        if (open != null && open in l) {
            val cur = LawSet.stepOf(open)
            val pick = LawFlowLayout(ctx, 4f, 4f).apply {
                background = LawUi.roundBg(ctx, Color.WHITE, LawUi.LINE, 8f)
                setPadding(LawUi.dp(ctx, 7f), LawUi.dp(ctx, 5f), LawUi.dp(ctx, 7f), LawUi.dp(ctx, 5f))
            }
            pick.addView(tv("${S.runName(open)}:", 12f), wrap())
            fun b(v: Int, label: String) = pick.addView(LawUi.smallBtn(ctx, label, active = v == cur) {
                if (open in LawPrompts.activeRunKeys()) { LawSet.setStep(open, v); S.stepPick = null; whenStepsDone() }
            }, wrap())
            for (x in 1..n) b(x, "${x}단계")
            b(n + 1, "새 단계")
            b(0, "누를 때만")
            c.addView(pick, lp(top = 4f, bottom = 2f).apply { leftMargin = LawUi.dp(ctx, 70f) })
        }
    }
    val ar = row(c, top = 6f)
    ar.addView(btn("+ 단계 더하기") { LawSet.addStep(); whenStepsDone() }, wrap())
    if (LawSet.stepOf("lower") > 0 && "lower" in keys) wnote(c, "원심 판결문이 법제처에 있으면 그것까지 AI가 읽어서, 읽을 양이 늘고 사용량이 더 들어요.")
    val fr = row(c, top = 4f, bottom = 2f)
    fr.addView(tv("사실·적용에서 먼저 보여 줄 것", 12.5f), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    fr.addView(selBtn(listOf("real" to "실제 사실", "ai" to "AI 추천에 따름"), if (LawSet.factsFirst == "ai") "ai" else "real") { v ->
        LawSet.factsFirst = if (v == "ai") "ai" else "real"; LawSet.save(); whenStepsDone()
    }, wrap())
    wnote(c, "'실제 사실'로 두면 AI가 변형 사실을 추천해도 실제 사실이 위에 와요. AI가 무엇을 추천했는지는 그대로 보여요.")
    val vr = row(c, top = 4f, bottom = 2f)
    vr.addView(tv("변형 사실", 12.5f), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    vr.addView(selBtn(listOf("tap" to "누를 때만 쓰기", "pre" to "미리 써 두고 접어 두기"), if (LawSet.varMode == "pre") "pre" else "tap") { v ->
        LawSet.varMode = if (v == "pre") "pre" else "tap"; LawSet.save(); whenStepsDone()
    }, wrap())
    wnote(c, "'누를 때만 쓰기'는 사실·적용을 물을 때 실제 사실만 써서 답이 더 일찍 오고, [변형 사실 보기]를 누를 때 변형만 한 번 더 물어요. '미리 써 두고 접어 두기'는 한 번에 함께 써 두어 누르면 기다림 없이 보이지만, 읽고 쓸 양이 늘어 사용량이 더 들어요.")
    val pr = row(c, top = 4f, bottom = 2f)
    pr.addView(tv("같은 AI 동시에", 12.5f), LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = LawUi.dp(ctx, 8f) })
    val pn = LawUi.inputBox(ctx, "제한 없음").apply {
        inputType = InputType.TYPE_CLASS_NUMBER
        setText(if (LawSet.par > 0) LawSet.par.toString() else "")
        imeOptions = EditorInfo.IME_ACTION_DONE
        var last = LawSet.par
        fun commit() {
            val t = text.toString().trim()
            val v = t.toIntOrNull()
            val nv = if (t.isNotEmpty() && v != null && v >= 1) v else 0
            if (nv == last) return
            last = nv
            LawSet.par = nv; LawSet.save(); flashSaved()
            post { clearFocus(); paneRedraw() }
        }
        setOnEditorActionListener { _, a, _ -> if (a == EditorInfo.IME_ACTION_DONE) { commit(); true } else false }
        setOnFocusChangeListener { _, has -> if (!has) commit() }
    }
    pr.addView(pn, LinearLayout.LayoutParams(LawUi.dp(ctx, 84f), ViewGroup.LayoutParams.WRAP_CONTENT))
    pr.addView(tv("개 ", 12.5f), wrap())
    pr.addView(tv("빈 칸이면 제한 없음", 11.5f, LawUi.SUBTLE), wrap())
    c.addView(tv(S.runGuide(), 11.5f, LawUi.SUBTLE), lp(top = 4f))
}

private val PREP_ST = mapOf("done" to "끝남", "waiting" to "기다림", "working" to "하는 중", "error" to "못 함")

/** 미리 준비: 몇 건인지, [모두 다시 만들기], 목록 */
private fun SettingsHost.prepBox(c: LinearLayout) {
    val S = LawSettingsAi
    val body = c
    body.addView(tv("미리 준비", 13.5f, LawUi.TEXT, 600), lp(top = 2f))
    val p = S.preps
    if (p == null) { wnote(body, "불러오는 중이에요."); return }
    if (p.has("err")) { wnote(body, "미리 준비 상태를 받지 못했어요: ${p.optString("err")}"); return }
    val cnt = p.optJSONObject("count") ?: JSONObject()
    val n = p.optInt("redo", 0)
    wnote(body, "노트앱에서 보낸 쪽의 판례를 빈 때에 미리 읽어 둔 것이에요. 끝남 ${cnt.optInt("done")}건 · 기다림 ${cnt.optInt("waiting")}건 · 하는 중 ${cnt.optInt("working")}건 · 못 함 ${cnt.optInt("error")}건. 못 한 것은 스스로 다시 해요.")
    val r = row(body, top = 4f, bottom = 2f)
    lateinit var rb: TextView
    rb = btn("미리 준비한 판례 모두 다시 만들기 (${n}건)", enabled = n > 0) {
        rb.isEnabled = false
        Thread({
            val msg = try {
                val j = if (!AppEdition.isPublic && AppSet.aiWhere == "pc") Net.postJson("/api/prep/redo", JSONObject(), 15_000) else PPrep.redo()
                val k = j.optInt("n", 0)
                if (k > 0) "미리 준비한 판례 ${k}건을 지금 AI 설정으로 다시 만들어요. 새 답이 올 때까지 옛 답이 그대로 보여요." else "다시 만들 미리 준비 판례가 없어요."
            } catch (e: Throwable) { "다시 만들기를 맡기지 못했어요: ${Py.msg(e)}" }
            main.post { say(msg, ms = if (msg.startsWith("다시 만들기를 맡기지 못했어요")) 5000L else 6000L) }
            try {
                S.preps = if (!AppEdition.isPublic && AppSet.aiWhere == "pc") Net.getJson("/api/prep", 15_000) else PPrep.status()
            } catch (e: Throwable) { S.preps = JSONObject().put("err", Py.msg(e)) }
            main.post { paneRefresh() }
        }, "ai-prep-redo").start()
    }
    r.addView(rb, wrap())
    wnote(body, "건수만큼 사용량이 들어요. 지금 AI 설정으로 다시 묻고, 새 답이 올 때까지 옛 답이 그대로 보여요.")
    val items = p.optJSONArray("items") ?: JSONArray()
    if (items.length() > 0) {
        val lb = details(body, "목록 보기", S.prepListOpen) { S.prepListOpen = it }
        for (i in 0 until items.length()) {
            val it = items.optJSONObject(i) ?: continue
            val st = Py.str(it, "state")
            val err = Py.str(it, "err")
            wnote(lb, S.html("<b>${S.esc(Py.str(it, "no"))}</b> ${S.esc(PREP_ST[st] ?: st)}${if (st == "error" && err.isNotEmpty()) " · ${S.esc(err)}" else ""}"))
        }
    }
}

// ───────── 5. API 키 · 연결 ─────────

/** '5. API 키 · 연결' 장 전체 */
internal fun SettingsHost.buildKeysPane(parent: LinearLayout, q: String = "") {
    addHeading(parent, "5. API 키 · 연결", "AI 회사의 API 키와 법제처 Open API 키를 관리해요. 키는 이 기기에만 암호화해 저장하고 밖으로 보내지 않아요.", q)
    buildKeysCard(parent, q)
}

/** 법제처 키, 저장된 AI API 키 모아 보기(직접 추가하는 AI 포함), PC 통해서 묻기 */
internal fun SettingsHost.buildKeysCard(parent: LinearLayout, q: String) {
    val S = LawSettingsAi
    loadKeysNow()
    val K = S.keys
    if (K == null) {
        addCard(parent, "API 키", q) { c -> note(c, "키 상태를 받지 못했어요: ${S.keysErr}", bottom = 0f) }
        return
    }
    val keys = K.optJSONObject("keys") ?: JSONObject()
    val customs = LawSet.customAis()
    val isNew = S.keySel == "__new__"
    val curCustom = if (S.isCustomAi(S.keySel)) LawSet.customAi(S.keySel) else null
    val curBuilt = if (!isNew && curCustom == null) (S.KEY_AI.firstOrNull { it.first == S.keySel } ?: S.KEY_AI[0]) else null
    val lawK = keys.optJSONObject("law") ?: JSONObject()
    val lawHas = lawK.optBoolean("has")

    // 1) 법제처 Open API 키
    if (lawHas && !S.lawKeyEdit) {
        addCard(parent, "법제처 Open API 키 (선택)", q) { c ->
            val r = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            r.addView(tv(S.html("저장된 법제처 키: <b>…${S.esc(lawK.optString("tail"))}</b>"), 13f), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            r.addView(btn("바꾸기") { S.lawKeyEdit = true; paneRedraw() }, wrap())
            r.addView(btn("지우기") { saveKey("law", "") }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = LawUi.dp(ctx, 6f) })
            c.addView(r, lp())
        }
    } else {
        val g = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = LawUi.roundBg(ctx, Color.parseColor("#F3F8FF"), Color.parseColor("#C2DAFC"), 11f)
            setPadding(LawUi.dp(ctx, 16f), LawUi.dp(ctx, 14f), LawUi.dp(ctx, 16f), LawUi.dp(ctx, 14f))
        }
        val title = "법제처 Open API 키 (선택 · 무료 · 2분 발급)"
        g.addView(tv(if (q.isNotEmpty()) LawUi.highlightFound(title, q) else title, 14f, Color.parseColor("#1B4F9C"), 700), lp(bottom = 6f))
        note(g, "법제처 키가 없어도 AI 웹 검색으로 판례와 조문을 바로 찾을 수 있어요. 다만 법제처 키를 넣으면 국가법령정보센터 공식 원문을 직접 받아 와서 정확도가 크게 올라가고 AI 사용량도 많이 줄어들어요.", bottom = 6f, color = LawUi.TEXT)
        val ol = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(LawUi.dp(ctx, 8f), LawUi.dp(ctx, 4f), 0, LawUi.dp(ctx, 8f)) }
        val l1 = row(ol, bottom = 2f)
        l1.addView(tv("1. ", 12.5f))
        val l1f = LawFlowLayout(ctx, 0f, 2f)
        l1f.addView(link("국가법령정보 공동활용(open.law.go.kr)", "https://open.law.go.kr/LSO/openApi/guideList.do"), wrap())
        l1f.addView(tv("에 들어가 로그인해요(완전 무료).", 12.5f), wrap())
        l1.addView(l1f, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        ol.addView(tv("2. 오픈 API 신청에서 판례·법령 조회를 신청하면 본인 아이디(OC 값)가 바로 키가 돼요.", 12.5f), lp(bottom = 2f))
        ol.addView(tv("3. 그 아이디를 아래 칸에 넣고 [저장]을 누르면 끝이에요.", 12.5f), lp())
        g.addView(ol, lp())
        val r = row(g, bottom = 0f)
        val inp = field(if (lawHas) "새 법제처 키로 바꾸기" else "법제처 OC 키 입력")
        r.addView(inp, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = LawUi.dp(ctx, 8f) })
        r.addView(btn("저장", primary = true) {
            val v = inp.text.toString().trim()
            if (v.isEmpty()) say("법제처 키를 먼저 입력해 주세요.") else saveKey("law", v)
        }, wrap())
        if (lawHas) {
            r.addView(btn("취소") { S.lawKeyEdit = false; paneRedraw() }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = LawUi.dp(ctx, 6f) })
            r.addView(btn("지우기") { saveKey("law", "") }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = LawUi.dp(ctx, 6f) })
        }
        note(g, if (lawHas) "저장된 법제처 키: …${lawK.optString("tail")}" else "아직 법제처 키가 없어요(AI 웹 검색으로 동작 중).", top = 6f, bottom = 0f)
        parent.addView(g, lp(bottom = 12f))
    }

    // 2) 저장된 AI API 키 모아 보기
    addCard(parent, "저장된 AI API 키 모아 보기", q) { c ->
        note(c, "2번 탭(AI · 실행 방식)과 같은 키 보관함을 써요. 이미 키가 저장된 회사는 초록 점(●)이 붙고, 다른 회사를 골라도 기존 키는 그대로 남아요.")
        val f = flow(c)
        fun has(p: String) = keys.optJSONObject(p)?.optBoolean("has") == true
        for ((p, n, _) in S.KEY_AI) f.addView(provTab(n, S.keySel == p, if (has(p)) "키가 저장돼 있어요" else null) { S.keySel = p; paneRedraw() }, wrap())
        for (ca in customs) f.addView(provTab(ca.name.ifEmpty { ca.id }, S.keySel == ca.id, if (has(ca.id)) "키가 저장돼 있어요" else null) { S.keySel = ca.id; paneRedraw() }, wrap())
        f.addView(provTab("+ 다른 AI 추가", isNew, null) { S.keySel = "__new__"; paneRedraw() }, wrap())

        if (curBuilt != null) {
            val (p, n, url) = curBuilt
            val curK = keys.optJSONObject(p) ?: JSONObject()
            val h = curK.optBoolean("has")
            val r = row(c, bottom = 0f)
            val inp = field(if (h) "새 키로 바꾸기" else "여기에 $n API 키 붙여 넣기", masked = true)
            r.addView(inp, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = LawUi.dp(ctx, 8f) })
            r.addView(btn("저장", primary = true) {
                val v = inp.text.toString().trim()
                if (v.isEmpty()) say("키를 먼저 입력해 주세요.") else saveKey(p, v)
            }, wrap())
            if (h) r.addView(btn("지우기") { saveKey(p, "") }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = LawUi.dp(ctx, 8f) })
            val nr = LawFlowLayout(ctx, 0f, 2f)
            nr.addView(tv(if (h) "저장된 $n 키: …${curK.optString("tail")}" else "저장된 $n 키가 없어요.", 12.5f, LawUi.SUBTLE), wrap())
            nr.addView(tv(" · ", 12.5f, LawUi.SUBTLE), wrap())
            nr.addView(link("키 발급 페이지 열기", url), wrap())
            c.addView(nr, lp(top = 8f, bottom = 4f))
            guideTip(c, "API 키는 이 기기에만 암호화해 저장하며 PC·서버·GitHub로 절대 보내지 않습니다. 키를 넣은 뒤 <b>2. AI · 실행 방식</b>에서 모델을 고를 수 있습니다.",
                "<b>자주 나는 오류 대처</b>: 401/403 오류는 키 오타나 만료, 402 오류는 회사 사이트에서 크레딧 충전 필요, 429 오류는 분당 요청 한도 초과입니다. DeepSeek처럼 글자만 읽는 모델에서 이미지 오류가 나면 <b>2. AI · 실행 방식</b>에서 <b>이미지 보내기 지원</b> 스위치를 꺼 주세요.")
        } else {
            val curK = if (curCustom != null) keys.optJSONObject(curCustom.id) ?: JSONObject() else JSONObject()
            val box = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                background = LawUi.roundBg(ctx, Color.parseColor("#FAFBFD"), LawUi.LINE, 10f)
                setPadding(LawUi.dp(ctx, 12f), LawUi.dp(ctx, 12f), LawUi.dp(ctx, 12f), LawUi.dp(ctx, 12f))
            }
            box.addView(tv(if (curCustom != null) "${curCustom.name} 설정 고치기" else "새 AI 회사 추가 (OpenAI 호환 규격)", 13f, LawUi.TEXT, 700), lp(bottom = 8f))
            val f2 = customFields(box, curCustom,
                keyHint = if (curK.optBoolean("has")) "저장된 키: …${curK.optString("tail")} (바꿀 때만 입력)" else "여기에 API 키 붙여 넣기")
            f2.name.hint = "예: Groq, Together, Mistral, 로컬 Ollama"
            val br = row(box, top = 10f, bottom = 0f)
            br.addView(btn(if (curCustom != null) "저장" else "추가하기", primary = true) {
                val name = f2.name.text.toString().trim()
                val baseUrl = f2.url.text.toString().trim().trimEnd('/')
                val model = f2.model.text.toString().trim()
                val key = f2.key.text.toString().trim()
                if (name.isEmpty()) { say("표시 이름을 입력해 주세요."); return@btn }
                if (!Regex("^https?://").containsMatchIn(baseUrl)) { say("API 주소는 https:// 로 시작해야 해요."); return@btn }
                if (model.isEmpty()) { say("모델 이름을 입력해 주세요."); return@btn }
                val id = curCustom?.id ?: newCustomId()
                LawSet.putCustomAi(LawSet.CustomAi(id, name, baseUrl, model, f2.vision.isChecked, f2.web.isChecked))
                S.keySel = id
                if (key.isNotEmpty()) saveKey(id, key)
                flashSaved()
                paneRedraw()
                say(if (curCustom != null) "'$name' 설정을 저장했어요." else "'$name' AI를 추가했어요. 이제 AI 선택 바에서 바로 고를 수 있어요.", ms = 5000L)
            }, wrap())
            if (curCustom != null) {
                br.addView(btn("이 AI 삭제") {
                    val delId = curCustom.id
                    val delName = curCustom.name
                    LawSet.removeCustomAi(delId)
                    fun done() {
                        loadKeysNow(force = true)
                        S.keySel = "claude"
                        flashSaved()
                        paneRedraw()
                        say("'$delName' AI를 삭제했어요.")
                    }
                    // 'PC 통해서 묻기'를 켜 두었으면 PC에 저장한 그 키도 지워요(못 지워도 삭제는 그대로)
                    if (LawApi.keysViaPc()) Thread({
                        try { LawApi.keysSet(delId, "") } catch (_: Throwable) {}
                        main.post { done() }
                    }, "keys-pc-del").start()
                    else done()
                }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = LawUi.dp(ctx, 8f) })
            }
            c.addView(box, lp(top = 10f))
        }
    }

    // 3) PC 통해서 묻기(개인용)
    if (!AppEdition.isPublic) {
        addCard(parent, "PC 통해서 묻기 (Tailscale)", q) { c ->
            note(c, "켜면 태블릿 대신 PC 판례보기 서버로 AI를 물어요. PC가 켜져 있어야 동작해요.")
            choices(c, listOf(
                Triple("tablet", "끄기 (태블릿에서 바로)", "PC 없이 태블릿 혼자 동작해요"),
                Triple("pc", "켜기 (PC 통해서)", "PC 구독·서버를 거쳐 물어요")
            ), if (AppSet.aiWhere == "pc") "pc" else "tablet") { v ->
                try { AppSet.aiWhere = v } catch (_: Throwable) {}
                flashSaved(); loadUsage(); paneRedraw()
            }
            // 물을 PC 판례보기 주소(비우면 처음 주소)
            c.addView(tv("PC 판례보기 주소", 12.5f, LawUi.TEXT, 600), lp(top = 10f))
            val cur = AppSet.server.trim()
            val addr = field(AppSet.DEFAULT_SERVER, if (cur == AppSet.DEFAULT_SERVER) "" else cur).apply {
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                isSingleLine = true
                imeOptions = EditorInfo.IME_ACTION_DONE
            }
            fun saveAddr() {
                val na = addr.text.toString().trim().ifEmpty { AppSet.DEFAULT_SERVER }
                AppSet.server = na; flashSaved()
            }
            addr.setOnEditorActionListener { _, _, _ -> saveAddr(); addr.clearFocus(); false }
            addr.setOnFocusChangeListener { _, has -> if (!has) saveAddr() }
            // 창을 바로 닫아도 쓴 주소가 남게 글이 바뀔 때마다 적어 둬요
            addr.addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(e: android.text.Editable?) { AppSet.server = e?.toString()?.trim().orEmpty().ifEmpty { AppSet.DEFAULT_SERVER } }
            })
            c.addView(addr, lp(top = 4f))
            note(c, "'PC 통해서 묻기'를 켰을 때 물을 PC 판례보기의 주소예요. 비우면 처음 주소(${AppSet.DEFAULT_SERVER})로 돌아가요.", top = 4f, bottom = 0f)
        }
    }
}

// ───────── PDF 쪽: 태블릿에서 AI 부르는 법 ─────────

/**
 * 'PDF · 필기' 장(노트 쪽 ⋮ 설정 자리)의 '태블릿에서 AI 부르는 법' 카드.
 * [ChatGPT로 로그인] / [API 키]는 태블릿에서 부르는 길(AppSet.tabletAi)만 바꾸고 판례 화면의 AI 고르기는 그대로 둬요.
 * ChatGPT 길이면 로그인·요금제 상태와 '뒤에서 묻기' 허락 스위치, API 키 길이면 클로드·OpenAI 키 칸.
 * 다른 AI(제미나이·딥시크·Grok·OpenRouter) 키 칸은 어느 길이든 보여요. 키는 Keys(Android Keystore)에만 둬요.
 */
internal fun SettingsHost.buildTabletAiCard(parent: LinearLayout, q: String = "") {
    addCard(parent, "태블릿에서 AI 부르는 법", q) { c ->
        val body = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        lateinit var render: () -> Unit
        fun startGpt(other: Boolean, consent: Boolean) {
            try { ChatGpt.start(ctx, other, consent) }
            catch (e: Exception) { say("ChatGPT 로그인을 시작하지 못했어요. " + Py.msg(e)) }
            catch (e: Throwable) { Guard.fail(Guard.GPT, e) }
        }
        fun keysChanged() { LawSettingsAi.models = null; LawSettingsAi.keys = null; LawSettingsAi.keysPc = 0 }
        fun keyRow(label: String, name: String, onChange: () -> Unit = {}): View {
            val wrap = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
            fun draw() {
                wrap.removeAllViews()
                val r = row(wrap, top = 6f, bottom = 0f)
                r.addView(tv(label, 14f), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                if (Keys.has(name)) {
                    val l4 = Keys.last4(name)
                    r.addView(tv(if (l4.isNotEmpty()) "••••$l4" else "넣었음", 14f, LawUi.SUBTLE), wrap())
                    r.addView(btn("지우기") { Keys.clear(name); draw(); onChange() }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = LawUi.dp(ctx, 8f) })
                } else {
                    val ed = field("붙여 넣기", masked = true).apply { imeOptions = EditorInfo.IME_ACTION_DONE }
                    r.addView(ed, LinearLayout.LayoutParams(LawUi.dp(ctx, 150f), ViewGroup.LayoutParams.WRAP_CONTENT))
                    val save = {
                        val v = ed.text.toString().trim()
                        if (v.isNotEmpty()) { Keys.put(name, v); ed.setText(""); ed.clearFocus(); draw(); onChange() }
                    }
                    ed.setOnEditorActionListener { _, _, _ -> save(); true }
                    r.addView(btn("저장") { save() }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = LawUi.dp(ctx, 8f) })
                }
            }
            draw()
            return wrap
        }
        fun buttons(vararg bs: Pair<String, () -> Unit>) {
            val r = LawFlowLayout(ctx, 8f, 6f)
            for ((t, f) in bs) r.addView(btn(t) { f() }, wrap())
            body.addView(r, lp(top = 6f, bottom = 4f))
        }
        val gptBox = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        render = {
            body.removeAllViews()
            val gptOff = try { Guard.isOff(Guard.GPT) } catch (_: Throwable) { false }
            if (AppSet.tabletAi == "chatgpt" && gptOff) {
                wnote(body, "ChatGPT 로그인 기능에 문제가 생겨 이번에는 껐어요. 앱을 다시 켜면 다시 해요. API 키 길은 그대로 쓸 수 있어요.")
            } else if (AppSet.tabletAi == "chatgpt") {
                val signed = try { ChatGpt.signedIn() } catch (_: Throwable) { false }
                if (!signed) {
                    wnote(body, "ChatGPT 요금제로 물어요. 이 앱에 따로 돈을 내지 않아요. 누르면 브라우저에서 ChatGPT 로그인 화면이 열리고, 허락하면 이 앱으로 돌아와요.")
                    val saved = try { ChatGpt.hasSaved() } catch (_: Throwable) { false }
                    if (saved) buttons("ChatGPT로 계속하기" to { startGpt(false, false) }, "다른 계정으로" to { startGpt(true, false) })
                    else buttons("ChatGPT로 계속하기" to { startGpt(false, false) })
                } else {
                    val em = try { ChatGpt.email() } catch (_: Throwable) { "" }
                    wnote(body, "로그인한 ChatGPT 계정: " + em.ifEmpty { "(이름 없음)" })
                    val plan = try { ChatGpt.planReady() } catch (_: Throwable) { false }
                    if (plan) body.addView(tv("ChatGPT 요금제 사용 중", 14f), lp(top = 8f))
                    else wnote(body, "ChatGPT 요금제 쓰기를 허락하지 않아서 꺼져 있어요. 켜려면 아래 [요금제 쓰기 켜기]를 눌러 다시 허락해 주세요. API 키 길을 골라도 돼요.")
                    val logout = "로그아웃" to { nav.logoutChatGpt(); render() }
                    val other = "다른 계정으로" to { startGpt(true, false) }
                    if (plan) buttons("사용량 관리" to { nav.openUrlExternal(AiCall.USAGE_URL) }, logout, other)
                    else buttons("요금제 쓰기 켜기" to { startGpt(false, true) }, logout, other)
                }
                gptBox.removeAllViews()
                addSwitchRow(gptBox, "AI 읽기·형광펜도 ChatGPT 요금제로 묻기", "", AppSet.gptBg, q) { AppSet.gptBg = it }
                body.addView(gptBox, lp())
                wnote(body, "AI 읽기·형광펜은 쪽을 넘길 때 앱이 뒤에서 물어요. 켜야 태블릿에서 바로 읽고 칠해요(ChatGPT 로그인 약관: 뒤에서 쓰기 전에 허락).")
                wnote(body, "클로드는 PC를 거치거나 API 키가 있어야 해요. 태블릿에서 클로드를 고른 묻기는 코덱스(ChatGPT)로 물어요.")
            } else {
                wnote(body, "API 키는 쓴 만큼 돈이 나가요(구독 사용량과 따로)")
                body.addView(keyRow("클로드 API 키", Keys.CLAUDE) { keysChanged() }, lp())
                body.addView(keyRow("OpenAI API 키", Keys.OPENAI) { keysChanged() }, lp())
                wnote(body, "클로드는 Opus 5.5·Fable 5.2만 써요. 고른 AI의 키가 없으면 다른 키로 물어요. 키는 이 태블릿 안에만 잠가 두고(PC·GitHub로 보내지 않음), 화면에는 끝 네 자만 보여요.")
            }
            // 제미나이·딥시크·Grok·OpenRouter API 키. 어느 길을 골라도 넣을 수 있어요.
            body.addView(tv("다른 AI API 키", 13f, LawUi.TEXT, 600), lp(top = 12f, bottom = 2f))
            body.addView(keyRow("제미나이 API 키", Keys.GEMINI) { keysChanged() }, lp())
            body.addView(keyRow("딥시크 API 키", Keys.DEEPSEEK) { keysChanged() }, lp())
            body.addView(keyRow("Grok (xAI) API 키", Keys.GROK) { keysChanged() }, lp())
            body.addView(keyRow("OpenRouter API 키", Keys.OPENROUTER) { keysChanged() }, lp())
            wnote(body, "넣으면 판례 화면 [AI]에서 고를 수 있어요(모델 이름을 직접 써도 돼요). 다른 AI 회사는 '설정 및 설명' › 5. API 키 · 연결에서 무제한으로 추가할 수 있어요.")
            buttons("제미나이 키 받는 법" to { nav.openUrlExternal("https://aistudio.google.com/docs/api-key") },
                "딥시크 키 받는 법" to { nav.openUrlExternal("https://api-docs.deepseek.com/") })
        }
        val ways = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        fun drawWays() {
            ways.removeAllViews()
            val r = LawFlowLayout(ctx, 6f, 6f)
            for ((id, label) in listOf("chatgpt" to "ChatGPT로 로그인", "key" to "API 키")) {
                r.addView(LawUi.pillBtn(ctx, label, active = AppSet.tabletAi == id) {
                    AppSet.tabletAi = id
                    drawWays(); render()
                }, wrap())
            }
            ways.addView(r, lp(bottom = 4f))
        }
        drawWays()
        render()
        c.addView(ways, lp())
        c.addView(body, lp())
    }
}

// ───────── 7. 지침 보기 · 고치기 ─────────

/** '7. 지침 보기 · 고치기' 장 전체 */
internal fun SettingsHost.buildPromptsPane(parent: LinearLayout, q: String = "") {
    addHeading(parent, "7. 지침 보기 · 고치기", "AI 채팅이 답할 때 따를 지침과, 버튼마다 AI에게 보내는 지침을 보고 원하는 대로 고칠 수 있어요. 화면이 읽는 JSON 모양 부분은 회색으로 따로 분리해 보호해요.", q)
    buildChatGuideCard(parent, q)
    buildPromptEditorCard(parent, q)
}

/** AI 채팅 지침: 모든 채팅(AI 채팅 탭·판례 옆 채팅·법리 탭 채팅)에 적용돼요. 앱이 늘 붙이는 규칙은 따로 보여요. */
internal fun SettingsHost.buildChatGuideCard(parent: LinearLayout, q: String) {
    val card = addCard(parent, "AI 채팅 지침", q) { c ->
        c.addView(tv("AI가 답할 때 따를 지침", 12.5f, LawUi.TEXT, 600), lp(top = 2f, bottom = 4f))
        val ed = LawUi.inputBox(ctx, "예: 음슴체로 짧게. 판례는 사건번호를 꼭 적기.", singleLine = false).apply {
            setText(ChatGuide.user())
            minLines = 6; maxLines = 18
            gravity = Gravity.TOP or Gravity.START
            setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(13f))
            tag = "chatGuideEd"
        }
        c.addView(ed, lp())
        val r = row(c, top = 8f, bottom = 4f)
        r.addView(btn("저장", primary = true) {
            ChatGuide.save(ed.text.toString())
            flashSaved()
            say("저장했어요. 다음 질문부터 이 지침으로 답해요.")
        }.apply { tag = "chatGuideSave" }, wrap())
        r.addView(android.widget.Space(ctx), LinearLayout.LayoutParams(LawUi.dp(ctx, 8f), 1))
        r.addView(btn("처음 값으로") {
            ChatGuide.save(null)
            AppSet.chatGuide = null
            ed.setText(ChatGuide.DEFAULT)
            say("지침을 처음 값으로 되돌렸어요.")
        }.apply { tag = "chatGuideReset" }, wrap())
        note(c, "모든 채팅에 적용돼요. 프로젝트 안 채팅에는 프로젝트 지침이 더해져요.", top = 4f, bottom = 6f)
        val rules = details(c, "앱이 늘 붙이는 규칙 보기", false)
        rules.addView(tv("판례 번호·조문을 누를 수 있게 적는 법과 법제처 확인처럼, 앱 기능에 꼭 필요한 규칙이에요. 위 지침을 지워도 늘 함께 가요.", 11.5f, LawUi.SUBTLE), lp(bottom = 4f))
        rules.addView(tv(ChatGuide.RULES_TEXT, 12f, LawUi.SUBTLE).apply {
            background = LawUi.roundBg(ctx, LawUi.PANEL, LawUi.LINE, 6f)
            setPadding(LawUi.dp(ctx, 8f), LawUi.dp(ctx, 6f), LawUi.dp(ctx, 8f), LawUi.dp(ctx, 6f))
            setTextIsSelectable(true)
        }, lp())
        c.addView(LawUi.divider(ctx), lp(top = 10f, bottom = 8f))
        c.addView(check("채팅 이름 저절로 짓기", AppSet.chatAutoTitle) { on -> AppSet.chatAutoTitle = on; flashSaved() }.apply { tag = "chatAutoTitle" }, lp())
        wnote(c, "첫 답을 받은 뒤 고른 AI에게 짧은 이름을 한 번 더 물어요. 사용량이 아주 조금 들어요. 끄면 첫 질문 앞부분이 이름이 돼요.")
    }
    card.tag = "anchor:prompts.chat"
}

/** 새 기본 지침 알림 줄과 '버튼별 AI 지침' 목록 */
internal fun SettingsHost.buildPromptEditorCard(parent: LinearLayout, q: String) {
    val list = LawPrompts.PROMPT_LIST
    val fresh = list.filter { LawPrompts.promptNew(it.id) }
    if (fresh.isNotEmpty()) {
        val w = LawFlowLayout(ctx, 6f, 4f).apply {
            background = LawUi.roundBg(ctx, WARN_BG, WARN_LINE, 10f)
            setPadding(LawUi.dp(ctx, 12f), LawUi.dp(ctx, 10f), LawUi.dp(ctx, 12f), LawUi.dp(ctx, 10f))
        }
        w.addView(tv("새 기본 지침이 있어요:", 12.5f), wrap())
        for (p in fresh) {
            w.addView(tv(p.name, 12.5f), wrap())
            w.addView(LawUi.smallBtn(ctx, "견주기") { openPrompt(p.id, true) }, wrap())
        }
        parent.addView(w, lp(bottom = 12f))
    }
    val card = addCard(parent, "버튼별 AI 지침", q) { c ->
        note(c, "일마다 AI에게 주는 지침이에요. 고친 지침은 새 판에서도 그대로 남아요. 답 모양(JSON)을 정한 부분은 화면이 읽어야 해서 회색으로 보이기만 해요.")
        // 채팅 지침은 위 'AI 채팅 지침' 한 곳에서만 고쳐요
        val r0 = row(c, bottom = 2f)
        r0.addView(tv(if (q.isNotEmpty()) LawUi.highlightFound("AI 채팅 (판례 옆·법리 탭 채팅 포함)", q) else "AI 채팅 (판례 옆·법리 탭 채팅 포함)", 13f), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = LawUi.dp(ctx, 6f) })
        r0.addView(LawUi.smallBtn(ctx, "AI 채팅 지침으로") { goSection("prompts.chat") }.apply { tag = "toChatGuide" }, wrap())
        for (p in list) {
            if (p.id == "ask" || p.id == "law") continue
            val r = row(c, bottom = 2f)
            val name = SpannableStringBuilder(if (q.isNotEmpty()) LawUi.highlightFound(p.name, q) else p.name)
            if (LawPrompts.promptMine(p.id) != null) {
                val st = name.length
                name.append(" 고침")
                name.setSpan(android.text.style.ForegroundColorSpan(LawUi.ACCENT), st, name.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                name.setSpan(android.text.style.RelativeSizeSpan(0.88f), st, name.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            r.addView(tv(name, 13f), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = LawUi.dp(ctx, 6f) })
            r.addView(LawUi.smallBtn(ctx, "보기·고치기") { openPrompt(p.id, false) }, wrap())
        }
    }
    card.tag = "anchor:prompts.list"
}

/** 지침 보기·고치기 창. cmp면 새 기본 지침과 견주는 모양으로 열어요. */
internal fun SettingsHost.openPrompt(id: String, cmp: Boolean) {
    val spec = LawPrompts.PROMPT_BY[id] ?: return
    val def = spec.get()
    val segs = LawPrompts.promptSplit(def)
    val editable = segs.filter { !it.fix }
    val m = LawPrompts.promptMine(id)
    val parts = m?.parts
    val dlg = Dialog(ctx)
    dlg.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
    val col = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(LawUi.dp(ctx, 16f), LawUi.dp(ctx, 14f), LawUi.dp(ctx, 16f), LawUi.dp(ctx, 14f))
    }
    val head = SpannableStringBuilder("${spec.name} 지침")
    if (m != null) {
        val st = head.length
        head.append(" 고침")
        head.setSpan(android.text.style.ForegroundColorSpan(LawUi.ACCENT), st, head.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        head.setSpan(android.text.style.RelativeSizeSpan(0.85f), st, head.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }
    col.addView(tv(head, 14f, LawUi.TEXT, 600), lp())
    col.addView(tv("흰 칸은 고칠 수 있어요. 회색 칸은 답 모양이라 보기만 해요. 지침이 길어지면 AI가 읽을 양이 늘어 사용량이 조금 더 들어요.", 11.5f, LawUi.SUBTLE), lp(bottom = 4f))

    fun close() { try { dlg.dismiss() } catch (_: Throwable) {} }
    fun after(msg: String) { if (alive) renderAll(); say(msg) }

    fun fixBox(text: String, tall: Boolean = false, textColor: Int = LawUi.SUBTLE): View {
        val t = tv(text, 12.5f, textColor).apply {
            background = LawUi.roundBg(ctx, LawUi.PANEL, LawUi.LINE, 6f)
            setPadding(LawUi.dp(ctx, 8f), LawUi.dp(ctx, 6f), LawUi.dp(ctx, 8f), LawUi.dp(ctx, 6f))
            tooltipText = "답 모양: 화면이 이 모양을 읽어야 해서 고치지 않아요"
            setTextIsSelectable(true)
        }
        val sv = ScrollView(ctx).apply { addView(t); isVerticalScrollBarEnabled = true }
        val maxH = LawUi.dp(ctx, if (tall) 320f else 220f)
        return object : LinearLayout(ctx) {
            override fun onMeasure(w: Int, h: Int) {
                super.onMeasure(w, MeasureSpec.makeMeasureSpec(maxH, MeasureSpec.AT_MOST))
            }
        }.apply { orientation = LinearLayout.VERTICAL; addView(sv) }
    }

    if (cmp || LawPrompts.promptNew(id)) {
        val w = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = LawUi.roundBg(ctx, WARN_BG, WARN_LINE, 8f)
            setPadding(LawUi.dp(ctx, 10f), LawUi.dp(ctx, 6f), LawUi.dp(ctx, 10f), LawUi.dp(ctx, 6f))
        }
        val wr = LawFlowLayout(ctx, 6f, 4f)
        wr.addView(tv("새 기본 지침이 있어요. 지금은 내가 고친 지침을 써요.", 12.5f), wrap())
        if (!cmp) wr.addView(LawUi.smallBtn(ctx, "견주기") { close(); openPrompt(id, true) }, wrap())
        w.addView(wr)
        col.addView(w, lp(top = 6f, bottom = 6f))
        if (cmp) {
            col.addView(tv("새 기본 지침 (고칠 수 있는 부분)", 13f, LawUi.TEXT, 700), lp(top = 4f))
            col.addView(fixBox(editable.joinToString("\n\n— — —\n\n") { it.text.trim() }, tall = true, textColor = LawUi.TEXT), lp(top = 6f, bottom = 6f))
            val br = row(col, top = 4f, bottom = 6f)
            br.addView(btn("새 기본 지침 쓰기", primary = true) {
                LawSet.setCustomPrompt(id, null); close(); after("새 기본 지침을 써요.")
            }, wrap())
            br.addView(btn("내 지침 그대로 쓰기") {
                val mm = LawPrompts.promptMine(id)
                if (mm != null) LawSet.setCustomPrompt(id, mm.copy(base = LawPrompts.promptHash(def)))
                if (alive) renderAll()
                close(); openPrompt(id, false)
                say("내가 고친 지침을 그대로 써요.")
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = LawUi.dp(ctx, 8f) })
        }
    }

    val eds = ArrayList<EditText>()
    var ei = 0
    for (s in segs) {
        if (s.fix) { col.addView(fixBox(s.text.trim()), lp(top = 6f, bottom = 6f)); continue }
        val v = if (parts != null && ei < parts.size) parts[ei] else s.text.trim()
        ei++
        val lines = v.split("\n").size
        val ed = LawUi.inputBox(ctx, "", singleLine = false).apply {
            setText(v)
            gravity = Gravity.TOP or Gravity.START
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            setLines(minOf(18, maxOf(4, lines + 1)))
            setHorizontallyScrolling(false)
        }
        eds.add(ed)
        col.addView(ed, lp(top = 4f, bottom = 4f))
    }

    val bar = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    bar.addView(btn("저장", primary = true) {
        val ps = eds.map { it.text.toString() }
        val same = ps.size == editable.size && ps.indices.all { ps[it].trim() == editable[it].text.trim() }
        if (same) LawSet.setCustomPrompt(id, null)
        else LawSet.setCustomPrompt(id, LawSet.CustomPrompt(ps, LawPrompts.promptHash(def)))
        close()
        after(if (same) "처음 지침과 같아서 처음 지침을 써요." else "${spec.name} 지침을 저장했어요. 다음에 물을 때부터 써요.")
    }, wrap())
    bar.addView(btn("처음 지침으로", enabled = m != null) {
        LawSet.setCustomPrompt(id, null); close(); after("${spec.name} 지침을 처음 지침으로 돌렸어요.")
    }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = LawUi.dp(ctx, 8f) })
    bar.addView(View(ctx), LinearLayout.LayoutParams(0, 1, 1f))
    bar.addView(btn("닫기") { close() }, wrap())
    col.addView(bar, lp(top = 8f))

    val sv = ScrollView(ctx).apply { addView(col); setBackgroundColor(Color.WHITE) }
    dlg.setContentView(sv)
    dlg.window?.let { w ->
        w.setBackgroundDrawable(LawUi.roundBg(ctx, Color.WHITE, LawUi.STRONG_LINE, 12f))
        val dm = ctx.resources.displayMetrics
        val wpx = minOf((dm.widthPixels * 0.94f).toInt(), LawUi.dp(ctx, 760f))
        w.setLayout(wpx, (dm.heightPixels * 0.9f).toInt())
    }
    dlg.setOnDismissListener { LawSettingsDialog.untrackNoticeDialog(dlg) }
    dlg.show()
    LawSettingsDialog.trackNoticeDialog(dlg)
}
