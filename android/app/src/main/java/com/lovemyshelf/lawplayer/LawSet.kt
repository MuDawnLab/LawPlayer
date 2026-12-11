package com.lovemyshelf.lawplayer

import android.graphics.Color
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min

/**
 * 빌드 타입(BuildConfig.IS_PUBLIC)에 따른 배포판/개인판 모드 판별기.
 * 테스트에서만 publicOverride를 임시 설정해 배포판 격리 상태를 검증합니다.
 */
object AppEdition {
    @Volatile var publicOverride: Boolean? = null
    val isPublic: Boolean get() = publicOverride ?: BuildConfig.IS_PUBLIC
}

/**
 * 네이티브 판례 화면·AI·형광펜·계산식 통합 설정 저장소.
 * 기존 files/panrye/prepset.json 스키마(set JSON)를 그대로 승계·저장하고,
 * 변경 시 AppSet.calcJson 및 CalcCfg와 즉시 동기화한 뒤 모든 열린 네이티브 탭에 알립니다.
 */
object LawSet {
    data class CustomAi(
        val id: String,
        val name: String,
        val baseUrl: String,
        val model: String,
        val vision: Boolean = true,
        val web: Boolean = false
    ) {
        fun toJson(): JSONObject = JSONObject()
            .put("id", id)
            .put("name", name)
            .put("baseUrl", baseUrl)
            .put("model", model)
            .put("vision", vision)
            .put("web", web)

        companion object {
            fun fromJson(o: JSONObject?): CustomAi? {
                if (o == null) return null
                val id = o.optString("id", "").trim()
                if (!AiCall.CUSTOM_ID_RE.matches(id)) return null
                return CustomAi(
                    id = id,
                    name = o.optString("name", id).trim().ifEmpty { id },
                    baseUrl = o.optString("baseUrl", "").trim(),
                    model = o.optString("model", "").trim(),
                    vision = o.opt("vision") != false,
                    web = o.optBoolean("web", false)
                )
            }
        }
    }

    data class MyBtn(
        val id: String,
        val name: String,
        val guide: String,
        val web: Boolean = false
    ) {
        fun toJson(): JSONObject = JSONObject()
            .put("id", id)
            .put("name", name)
            .put("guide", guide)
            .put("web", web)

        companion object {
            private val ID_RE = Regex("^[0-9a-z]{1,16}$")
            fun fromJson(o: JSONObject?): MyBtn? {
                if (o == null) return null
                val id = o.optString("id", "").trim()
                if (!ID_RE.matches(id)) return null
                return MyBtn(
                    id = id,
                    name = o.optString("name", "내 버튼").trim().ifEmpty { "내 버튼" },
                    guide = o.optString("guide", ""),
                    web = o.optBoolean("web", false)
                )
            }
        }
    }

    data class CustomPrompt(
        val parts: List<String>,
        val base: String = "",
        val fullText: String = ""
    ) {
        fun toJson(): JSONObject = JSONObject().apply {
            put("parts", JSONArray(parts))
            if (base.isNotEmpty()) put("base", base)
            if (fullText.isNotEmpty()) put("fullText", fullText)
        }

        companion object {
            fun fromJson(o: JSONObject?): CustomPrompt? {
                if (o == null) return null
                val full = o.optString("fullText", "")
                val arr = o.optJSONArray("parts")
                val list = ArrayList<String>()
                if (arr != null) for (i in 0 until arr.length()) list.add(arr.optString(i, ""))
                if (list.isEmpty() && full.isEmpty()) return null
                return CustomPrompt(list, o.optString("base", ""), full)
            }
        }
    }

    private val main = Handler(Looper.getMainLooper())
    private val lock = Any()
    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    @Volatile private var loaded = false

    // ───────── 판례 화면 설정(SET)과 같은 이름의 설정 ─────────
    // 처음 값과 고를 수 있는 값, 읽을 때 고치는 값은 판례 화면 설정(SET)을 그대로 따릅니다.

    /** 판결문 글자 크기. 12–28 */
    @Volatile var fs: Int = 15
    /** 앱 글자 크기 배율(%). 판례 화면 설정에 없는 값이라 늘 100이고, 저장 파일에 남은 예전 값은 읽지도 지우지도 않아요. */
    @Volatile var uiFs: Int = 100
    @Volatile var showSrc: Boolean = false
    @Volatile var showRole: Boolean = false
    @Volatile var applyHl: Boolean = true
    @Volatile var chunk: Boolean = true
    @Volatile var slash: Boolean = true
    /** 오른쪽 판 탭: "src" | "note" | "law" | "ask" | "paper". 예전 이름 "statute"는 "law"로 받습니다. */
    @Volatile var pane: String = "src"
        set(value) { field = normPane(value) }
    /** 넓은 화면(가로 720dp 초과)의 오른쪽 판 폭(%) */
    @Volatile var pw: Int = PW_DEF
    /** 좁은 화면(가로 720dp 이하)의 오른쪽 판 폭(%) */
    @Volatile var pwN: Int = PWN_DEF
    @Volatile var dim: Boolean = true
    @Volatile var dimk: Int = 50
    /** 판례 키워드(AI) 표시: "line" | "double" | "bold" | "off" */
    @Volatile var mustStyle: String = "line"
    /** 판례 키워드 표시를 켰는지. mustStyle이 "off"가 아니면 참이에요. */
    val must: Boolean get() = mustStyle != "off"
    @Volatile var partyStyle: String = "hanja"   // "hanja" | "hangul"
    @Volatile var askWeb: Boolean = true
    @Volatile var lqWeb: Boolean = true
    @Volatile var factsFirst: String = "real"    // "real" | "ai"
    @Volatile var varMode: String = "tap"        // "tap" | "pre"
    @Volatile var ansPts: Int = 20
    /** 판결문 보기: "all" | "reason" | "law" */
    @Volatile var view: String = "all"
        set(value) { field = if (value == "reason" || value == "law") value else "all" }
    /** 설정 판 번호. 2가 아닌 설정을 읽으면 한 번 '참조된 판례 표시'와 'AI 형광펜'을 끄고 2로 맞춥니다. */
    @Volatile var v: Int = SET_V
    /** 형광펜 색 판 번호. 2가 아닌 설정을 읽으면 한 번 저장한 색을 비우고 2로 맞춥니다. */
    @Volatile var colV: Int = COL_V

    // AI · 모델 (사용자가 고른 것만 따르며 저절로 바꾸지 않음)
    /** 답할 AI: "auto" | "claude" | "codex" | "gemini" | "deepseek" | "grok" | "openrouter" | "custom_*" | "off" */
    @Volatile var ai: String = "auto"
    /** AI를 끄기 전에 쓰던 AI. 비어 있으면 없음. */
    @Volatile var aiLast: String = ""
    @Volatile var cm: String = ""
    @Volatile var ce: String = ""
    @Volatile var xm: String = ""
    @Volatile var xe: String = ""
    @Volatile var gm: String = ""
    @Volatile var ge: String = ""
    @Volatile var dm: String = ""
    @Volatile var de: String = ""
    @Volatile var dv: Boolean = false
    @Volatile var km: String = ""
    @Volatile var kv: Boolean = true
    @Volatile var kw: Boolean = false
    @Volatile var om: String = ""
    @Volatile var ov: Boolean = true
    @Volatile var ow: Boolean = false
    /** 같은 AI 동시에 몇 개. 0이면 제한 없음. */
    @Volatile var par: Int = 0

    /**
     * AI 연결 방식: "off" | "chatgpt" | "key".
     * 따로 저장하지 않고 ai와 태블릿 연결 방식(AppSet.tabletAi)으로 정해집니다:
     * ai가 "off"면 끔, 아니면 tabletAi가 "key"일 때 API 키, 그 밖에는 ChatGPT 로그인.
     * 값을 넣으면 그 방식으로 바꾸고(저장은 하지 않음), 저장까지 하려면 setAiModeExplicit을 씁니다.
     */
    var aiMode: String
        get() = if (ai == "off") "off" else if (AppSet.tabletAi == "key") "key" else "chatgpt"
        set(value) { synchronized(lock) { applyAiModeLocked(value) } }

    // 컬렉션 설정
    private var customAisList = ArrayList<CustomAi>()
    private var orderList = ArrayList<String>()
    private var openCardsSet = LinkedHashSet<String>()   // 저장 이름 noteOpen
    private var needMap = LinkedHashMap<String, Boolean>()
    private var stepsMap = LinkedHashMap<String, Int>()
    @Volatile var stepN: Int = 5
    private var promptsMap = LinkedHashMap<String, CustomPrompt>()
    private var myBtnsList = ArrayList<MyBtn>()
    private var colMap = LinkedHashMap<String, String>()
    private var calcObj = JSONObject()
    /** 화면별 AI 설정(askAi, lawCm, ansXe …). 값이 없거나 SAME이면 기준 설정을 따릅니다. */
    private var cfgMap = LinkedHashMap<String, String>()

    // 알 수 없는 키 보존용 원본 스냅샷
    private var extraKeys = JSONObject()

    const val SET_V = 2
    const val COL_V = 2
    const val PW_DEF = 30
    const val PWN_DEF = 45
    /** 화면별 AI 설정에서 '기준과 같음'을 뜻하는 값 */
    const val SAME = "="
    val PANES = listOf("src", "note", "law", "ask", "paper")
    val AI_PROVS = listOf("claude", "codex", "gemini", "deepseek", "grok", "openrouter")
    /** 다른 기기에서 받은 설정 가운데 이 기기에 옮겨 적는 AI 설정 이름 */
    val AI_KEYS = listOf("ai", "cm", "ce", "xm", "xe", "gm", "ge", "dm", "de", "dv", "km", "kv", "kw", "om", "ov", "ow",
        "customAis", "par", "when", "steps", "stepN", "ansPts", "varMode", "need", "myBtns", "prompts", "calc")
    val CFG_PX = listOf("ask", "law", "ans")
    val CFG_SUF = listOf("Ai", "Cm", "Ce", "Xm", "Xe", "Gm", "Ge", "Dm", "De")
    private val CFG_BASE = mapOf("law" to "ask")
    private val CFG_KEY_RE = Regex("^(ask|law|ans)(Ai|Cm|Ce|Xm|Xe|Gm|Ge|Dm|De)$")
    /** 예전 이름으로 저장돼 있던 키. 읽은 뒤에는 새 이름으로만 씁니다. */
    /** 켜고 끌 수 없는 기본 분석 칸의 need 이름 */
    private val ALWAYS_JOBS = setOf("lower", "bg", "facts", "refs")
    private val OLD_KEYS = listOf("aiMode", "openCards", "customProvs", "models", "cme", "xme")
    private val HEX_RE = Regex("^#[0-9A-Fa-f]{6}$")

    /** 형광펜 색 단추 차례: 주제·결론·논거·예외·덜 중요한 내용·판례 키워드 */
    val HL_CODES = listOf("p", "c", "r", "d", "w", "m")

    /** 형광펜 처음 색. k는 예전 저장 이름표로 w와 같습니다. */
    val HL_DEF_HEX = mapOf(
        "p" to "#99CBFF",
        "c" to "#FFCB99",
        "r" to "#FFCCCC",
        "d" to "#E5CCFF",
        "w" to "#FFE5CC",
        "m" to "#FF9999",
        "k" to "#FFE5CC"
    )
    val HL_NAME = mapOf(
        "p" to "주제",
        "c" to "결론",
        "r" to "논거",
        "d" to "예외",
        "w" to "덜 중요한 내용",
        "m" to "판례 키워드",
        "k" to "덜 중요한 내용"
    )
    val HL_SWATCHES = listOf(
        "#FFF3A8", "#FFE066", "#FFE0C2", "#FFD3A6", "#FCD9CC", "#F7CDBE",
        "#FFD6E3", "#FFC6DA", "#F8D0EC", "#EFC3E6", "#E3E0FA", "#CECBF6",
        "#D6E8FB", "#B5D4F4", "#CFF2E5", "#9FE1CB", "#E3F2CC", "#C0DD97"
    )

    fun uiSp(baseSp: Float): Float = (baseSp * (uiFs.coerceIn(85, 130) / 100f))

    fun normPane(p: String?): String = when (val x = p?.trim().orEmpty()) {
        "statute" -> "law"
        in PANES -> x
        else -> "src"
    }

    /** 화면 가로(dp)에 맞는 오른쪽 판 폭 설정 이름: 720dp 초과면 "pw", 아니면 "pwN" */
    fun pwKey(widthDp: Int): String = if (widthDp > 720) "pw" else "pwN"
    fun pwDef(widthDp: Int): Int = if (widthDp > 720) PW_DEF else PWN_DEF
    /** 화면 가로(dp)에 맞는 오른쪽 판 폭(%). 0–100 밖이면 처음 값 */
    fun pwOf(widthDp: Int): Int {
        val x = if (widthDp > 720) pw else pwN
        return if (x in 0..100) x else pwDef(widthDp)
    }
    fun setPwOf(widthDp: Int, value: Int) {
        val x = value.coerceIn(0, 100)
        if (widthDp > 720) pw = x else pwN = x
    }

    fun init() {
        synchronized(lock) {
            if (loaded) return
            loaded = true
            if (Panrye.isReady()) {
                try { LawMigrate.runOnce() } catch (_: Throwable) {}
                val dirty = loadFromDiskLocked()
                aiSent = aiSubset(toJsonLocked()).toString()
                if (dirty) saveLocked()
                loadModelsCacheFromDisk()
            }
        }
    }

    fun reload() {
        synchronized(lock) {
            if (Panrye.isReady()) {
                try { LawMigrate.runOnce() } catch (_: Throwable) {}
                val dirty = loadFromDiskLocked()
                aiSent = aiSubset(toJsonLocked()).toString()
                if (dirty) saveLocked()
                loadModelsCacheFromDisk()
            }
        }
        notifyListeners()
    }

    private fun applyDefaultsLocked() {
        fs = 15; uiFs = 100
        showSrc = false; showRole = false; applyHl = true; chunk = true; slash = true
        pane = "src"; pw = PW_DEF; pwN = PWN_DEF
        dim = true; dimk = 50
        mustStyle = "line"; partyStyle = "hanja"
        askWeb = true; lqWeb = true; factsFirst = "real"; varMode = "tap"; ansPts = 20
        view = "all"; v = SET_V; colV = COL_V
        ai = "auto"; aiLast = ""
        cm = ""; ce = ""; xm = ""; xe = ""; gm = ""; ge = ""; dm = ""; de = ""; dv = false
        km = ""; kv = true; kw = false; om = ""; ov = true; ow = false
        par = 0
        customAisList.clear(); orderList.clear(); openCardsSet.clear(); needMap.clear(); stepsMap.clear()
        stepN = 5
        promptsMap.clear(); myBtnsList.clear(); colMap.clear(); cfgMap.clear()
        extraKeys = JSONObject()
    }

    /** 디스크의 설정을 읽어요. 읽으면서 값을 고쳐 저장해야 하면 참. */
    private fun loadFromDiskLocked(): Boolean {
        val root = try { Panrye.prepsetLoad() } catch (_: Throwable) { JSONObject() }
        val s = root.optJSONObject("set")
        applyDefaultsLocked()
        if (s == null) {
            // 기존 calcJson이 있으면 calcObj에 반영
            val cj = AppSet.calcJson
            calcObj = try { JSONObject(cj) } catch (_: Throwable) { JSONObject() }
            return false
        }
        return parseSetLocked(s)
    }

    /**
     * 설정 JSON 하나를 읽어 넣어요. 판례 화면 설정 이름을 먼저 읽고, 없으면 예전 이름(openCards, customProvs, models 등)을 읽습니다.
     * 판례 화면이 읽을 때 하던 값 고침(판례 키워드 모양, 당사자 표기, 설정 판 번호, 색 판 번호, 예전 모델 이름, 예전 실행 방식)을 그대로 합니다.
     * 고친 값을 저장해야 하면 참.
     */
    private fun parseSetLocked(s: JSONObject): Boolean {
        var dirty = false
        extraKeys = JSONObject(s.toString())
        for (k in OLD_KEYS) extraKeys.remove(k)
        fs = s.optInt("fs", 15).coerceIn(12, 28)
        showSrc = s.optBoolean("showSrc", false)
        showRole = s.optBoolean("showRole", false)
        applyHl = s.optBoolean("applyHl", true)
        chunk = s.optBoolean("chunk", true)
        slash = s.optBoolean("slash", true)
        pane = normPane(s.optString("pane", "src"))
        pw = s.optInt("pw", PW_DEF).let { if (it in 0..100) it else PW_DEF }
        pwN = s.optInt("pwN", PWN_DEF).let { if (it in 0..100) it else PWN_DEF }
        dim = s.optBoolean("dim", true)
        dimk = s.optInt("dimk", 50).coerceIn(0, 80)
        val ms = s.optString("mustStyle", "")
        mustStyle = if (ms in setOf("line", "double", "bold", "off")) ms
        else if (s.opt("must") == false) "off" else "line"
        val ps = s.optString("partyStyle", "")
        partyStyle = if (ps == "hanja" || ps == "hangul") ps else "hanja"
        askWeb = s.optBoolean("askWeb", true)
        lqWeb = s.optBoolean("lqWeb", true)
        factsFirst = if (s.optString("factsFirst", "real") == "ai") "ai" else "real"
        varMode = if (s.optString("varMode", "tap") == "pre") "pre" else "tap"
        ansPts = s.optInt("ansPts", 20).coerceIn(1, 100)
        view = s.optString("view", "all")

        // 설정 판 번호: 예전 판 설정이면 한 번 두 표시를 끔
        if (s.optInt("v", 0) != SET_V) {
            showSrc = false
            showRole = false
            dirty = true
        }
        v = SET_V

        ai = s.optString("ai", "auto").trim().ifEmpty { "auto" }
        aiLast = s.optString("aiLast", "").trim()

        // 모델·추론 수준 (평면 키 우선 + 예전 models 객체)
        val mObj = s.optJSONObject("models")
        cm = s.optString("cm", mObj?.optJSONObject("claude")?.optString("model", "") ?: "")
        ce = s.optString("ce", mObj?.optJSONObject("claude")?.optString("effort", "") ?: "")
        xm = s.optString("xm", mObj?.optJSONObject("codex")?.optString("model", "") ?: "")
        xe = s.optString("xe", mObj?.optJSONObject("codex")?.optString("effort", "") ?: "")
        gm = s.optString("gm", mObj?.optJSONObject("gemini")?.optString("model", "") ?: "")
        ge = s.optString("ge", mObj?.optJSONObject("gemini")?.optString("effort", "") ?: "")
        dm = s.optString("dm", mObj?.optJSONObject("deepseek")?.optString("model", "") ?: "")
        de = s.optString("de", mObj?.optJSONObject("deepseek")?.optString("effort", "") ?: "")
        dv = if (s.has("dv")) s.opt("dv") == true else (mObj?.optJSONObject("deepseek")?.optBoolean("vision", false) ?: false)
        km = s.optString("km", mObj?.optJSONObject("grok")?.optString("model", "") ?: "")
        kv = s.opt("kv") != false
        kw = s.opt("kw") == true
        om = s.optString("om", mObj?.optJSONObject("openrouter")?.optString("model", "") ?: "")
        ov = s.opt("ov") != false
        ow = s.opt("ow") == true
        par = s.optInt("par", 0).coerceAtLeast(0)

        // 화면별 AI 설정(askAi, lawCm, ansXe …)
        cfgMap.clear()
        for (k in s.keys()) {
            if (!CFG_KEY_RE.matches(k)) continue
            val x = s.opt(k)
            if (x is String) cfgMap[k] = x
            extraKeys.remove(k)
        }

        // 예전 Claude 모델 이름 정리(cm과 화면별 …Cm). Opus 5.5·Fable 5.2만 남깁니다.
        if (s.has("cme") || s.has("xme")) dirty = true
        val cmNew = fixClaudeModel(cm)
        if (cmNew != cm) { cm = cmNew; dirty = true }
        for (k in cfgMap.keys.toList()) {
            if (!k.endsWith("Cm")) continue
            val old = cfgMap[k] ?: continue
            val nv = fixClaudeModel(old)
            if (nv != old) { cfgMap[k] = nv; dirty = true }
        }

        customAisList.clear()
        val caArr = s.optJSONArray("customAis") ?: s.optJSONArray("customProvs")
        if (caArr != null) {
            for (i in 0 until caArr.length()) CustomAi.fromJson(caArr.optJSONObject(i))?.let { customAisList.add(it) }
        }

        orderList.clear()
        s.optJSONArray("order")?.let { arr ->
            for (i in 0 until arr.length()) arr.optString(i, "").takeIf { it.isNotEmpty() }?.let { orderList.add(it) }
        }

        openCardsSet.clear()
        (s.optJSONArray("noteOpen") ?: s.optJSONArray("openCards"))?.let { arr ->
            for (i in 0 until arr.length()) arr.optString(i, "").takeIf { it.isNotEmpty() }?.let { openCardsSet.add(it) }
        }

        needMap.clear()
        s.optJSONObject("need")?.let { o ->
            for (k in o.keys()) {
                // 기본 분석 칸(원심·배경 검색·사실·적용·참조 판례)은 늘 있으므로 예전에 끈 값은 읽지 않아요.
                if (k in ALWAYS_JOBS) { dirty = true; continue }
                needMap[k] = o.optBoolean(k, false)
            }
        }

        stepsMap.clear()
        val stepsObj = s.opt("steps") as? JSONObject
        stepsObj?.let { o ->
            for (k in o.keys()) {
                val n = o.opt(k)
                if (n is Int && n in 0..60) stepsMap[k] = n
                else if (n is Number && n.toDouble() == Math.floor(n.toDouble()) && n.toInt() in 0..60) stepsMap[k] = n.toInt()
            }
        }
        stepN = s.optInt("stepN", 5).coerceIn(1, 60)
        // 예전 실행 방식(run·runOrder → when → steps)을 단계로 옮겨요. 단계 설정이 이미 있으면 그대로.
        if (stepsObj == null) {
            var w = s.opt("when") as? JSONObject
            if (w == null && (s.has("run") || s.has("runOrder"))) {
                w = whenFromRun(s.optJSONObject("run"), s.optJSONArray("runOrder"))
                extraKeys.put("when", w)
                dirty = true
            }
            if (w != null) {
                val (st, n) = stepsFromWhen(w)
                stepsMap.putAll(st)
                stepN = n
                dirty = true
            }
        }

        promptsMap.clear()
        s.optJSONObject("prompts")?.let { o ->
            for (k in o.keys()) CustomPrompt.fromJson(o.optJSONObject(k))?.let { promptsMap[k] = it }
        }

        myBtnsList.clear()
        s.optJSONArray("myBtns")?.let { arr ->
            for (i in 0 until arr.length()) MyBtn.fromJson(arr.optJSONObject(i))?.let { myBtnsList.add(it) }
        }

        colMap.clear()
        s.optJSONObject("col")?.let { o ->
            for (k in o.keys()) {
                val hex = o.optString(k, "").trim()
                if (hex.matches(HEX_RE)) colMap[k] = hex
            }
        }
        // 색 판 번호: 예전 판 색이면 한 번 비움
        if (s.optInt("colV", 0) != COL_V) {
            colMap.clear()
            dirty = true
        }
        colV = COL_V

        // 비어 있는 calc 칸은 없는 것으로 보고 기기에 저장된 계산식 값을 가져와요.
        val cObj = s.optJSONObject("calc")?.takeIf { it.length() > 0 }
        calcObj = if (cObj != null) JSONObject(cObj.toString())
        else try { JSONObject(AppSet.calcJson) } catch (_: Throwable) { JSONObject() }
        AppSet.calcJson = calcObj.toString()
        return dirty
    }

    /** 예전 Claude 모델 이름: opus·fable은 정식 이름으로, sonnet·haiku는 기본 모델(빈 값)로. 공개 판은 그 판의 모델로. */
    private fun fixClaudeModel(m: String): String = when (m) {
        "opus" -> "claude-opus-5-5"
        "fable" -> "claude-fable-5-2"
        "sonnet" -> if (AppEdition.isPublic) "claude-sonnet-5-5" else ""
        "haiku" -> if (AppEdition.isPublic) "claude-haiku-5-5" else ""
        else -> m
    }

    /** 예전 실행 방식(run, runOrder)을 when 모양으로 옮겨요. */
    private fun whenFromRun(run: JSONObject?, runOrder: JSONArray?): JSONObject {
        val old = listOf("mark", "search", "note", "refs", "answer")
        val def = mapOf("mark" to "now", "search" to "seq", "note" to "seq", "refs" to "tap", "answer" to "tap")
        fun mode(k: String): String { val x = run?.optString(k, "") ?: ""; return if (x in setOf("now", "seq", "tap")) x else def.getValue(k) }
        val order = ArrayList<String>()
        if (runOrder != null) for (i in 0 until runOrder.length()) {
            val k = runOrder.optString(i, "")
            if (k in old && k !in order) order.add(k)
        }
        for (k in old) if (k !in order) order.add(k)
        fun head(k: String) = if (k == "note") "bg" else k
        fun tail(k: String) = if (k == "note") "exam" else k
        val nows = old.filter { mode(it) == "now" }.map { tail(it) }
        val w = JSONObject()
        fun cfg(m: String, a: List<String>) = JSONObject().put("m", m).put("a", JSONArray(a))
        for (k in old) if (mode(k) != "seq") w.put(head(k), cfg(mode(k), emptyList()))
        var prev: String? = null
        for (k in order.filter { mode(it) == "seq" }) {
            w.put(head(k), if (prev != null) cfg("after", listOf(prev)) else if (nows.isNotEmpty()) cfg("after", nows) else cfg("now", emptyList()))
            prev = tail(k)
        }
        w.put("facts", cfg("after", listOf("bg")))
        w.put("review", cfg("after", listOf("facts")))
        w.put("exam", cfg("after", listOf("review")))
        w.put("paper", cfg("after", listOf("facts")))
        return w
    }

    /** 예전 when 설정을 단계(steps, stepN)로 옮겨요. */
    private fun stepsFromWhen(w: JSONObject): Pair<Map<String, Int>, Int> {
        fun c(m: String, vararg a: String) = Pair(m, a.toList())
        val old = linkedMapOf(
            "mark" to c("now"), "lower" to c("after", "mark"), "search" to c("after", "mark"), "bg" to c("after", "search"),
            "facts" to c("after", "bg"), "vfacts" to c("tap"), "review" to c("after", "facts"), "exam" to c("after", "review"),
            "rtip" to c("tap"), "paper" to c("after", "facts"), "refs" to c("tap"), "answer" to c("tap")
        )
        val keys = old.keys.toList()
        fun cfg(k: String): Pair<String, List<String>> {
            val o = w.optJSONObject(k) ?: return old.getValue(k)
            val m = o.optString("m", "")
            if (m !in setOf("now", "after", "tap")) return old.getValue(k)
            val arr = o.optJSONArray("a")
            val a = ArrayList<String>()
            if (arr != null) for (i in 0 until arr.length()) {
                val x = arr.optString(i, "")
                if (x != k && x in keys && x !in a) a.add(x)
            }
            return if (m == "after") (if (a.isNotEmpty()) Pair("after", a) else Pair("now", emptyList())) else Pair(m, emptyList())
        }
        fun lv(k: String, seen: Set<String>): Int {
            if (k in seen) return 0
            val cc = cfg(k)
            if (cc.first == "now") return 1
            if (cc.first == "tap") return 0
            val ps = cc.second.map { lv(it, seen + k) }
            return if (ps.all { it > 0 }) ps.maxOrNull()!! + 1 else 0
        }
        val l = keys.associateWith { lv(it, emptySet()) }
        fun first(vararg ks: String): Int { val xs = ks.map { l.getValue(it) }.filter { it > 0 }; return xs.minOrNull() ?: 0 }
        val st = linkedMapOf(
            "mark" to l.getValue("mark"), "lower" to l.getValue("lower"), "search" to l.getValue("search"), "bg" to l.getValue("bg"),
            "facts" to l.getValue("facts"), "vfacts" to l.getValue("vfacts"), "review" to l.getValue("review"), "paper" to l.getValue("paper"),
            "refs" to l.getValue("refs"), "choice" to l.getValue("exam"), "essay" to first("exam", "answer"), "record" to first("exam", "rtip")
        )
        val used = st.values.filter { it > 0 }.toSortedSet().toList()
        val map = used.withIndex().associate { (i, n) -> n to i + 1 }
        for (k in st.keys.toList()) st[k] = st.getValue(k).let { if (it > 0) map.getValue(it) else 0 }
        return Pair(st, max(1, used.size))
    }

    fun toJson(): JSONObject = synchronized(lock) { toJsonLocked() }

    private fun toJsonLocked(): JSONObject {
        val o = try { JSONObject(extraKeys.toString()) } catch (_: Throwable) { JSONObject() }
        for (k in OLD_KEYS) o.remove(k)
        o.put("fs", fs)
        o.put("showSrc", showSrc)
        o.put("showRole", showRole)
        o.put("applyHl", applyHl)
        o.put("chunk", chunk)
        o.put("slash", slash)
        o.put("ai", ai)
        if (aiLast.isNotEmpty()) o.put("aiLast", aiLast) else o.remove("aiLast")
        o.put("cm", cm); o.put("ce", ce)
        o.put("xm", xm); o.put("xe", xe)
        o.put("gm", gm); o.put("ge", ge)
        o.put("dm", dm); o.put("de", de); o.put("dv", dv)
        o.put("km", km); o.put("kv", kv); o.put("kw", kw)
        o.put("om", om); o.put("ov", ov); o.put("ow", ow)
        o.put("par", par)
        o.put("pane", pane)
        o.put("pw", pw)
        o.put("pwN", pwN)
        o.put("dim", dim)
        o.put("dimk", dimk)
        o.put("must", mustStyle != "off")
        o.put("mustStyle", mustStyle)
        o.put("partyStyle", partyStyle)
        o.put("askWeb", askWeb)
        o.put("lqWeb", lqWeb)
        o.put("factsFirst", factsFirst)
        o.put("varMode", varMode)
        o.put("ansPts", ansPts)
        o.put("view", view)
        o.put("v", v)
        o.put("colV", colV)
        for ((k, x) in cfgMap) o.put(k, x)
        o.put("customAis", JSONArray(customAisList.map { it.toJson() }))
        o.put("order", JSONArray(orderList))
        o.put("noteOpen", JSONArray(openCardsSet.toList()))
        o.put("need", JSONObject().apply { for ((k, x) in needMap) put(k, x) })
        o.put("steps", JSONObject().apply { for ((k, x) in stepsMap) put(k, x) })
        o.put("stepN", stepN)
        o.put("prompts", JSONObject().apply { for ((k, x) in promptsMap) put(k, x.toJson()) })
        o.put("myBtns", JSONArray(myBtnsList.map { it.toJson() }))
        o.put("col", JSONObject().apply { for ((k, x) in colMap) put(k, x) })
        o.put("calc", JSONObject(calcObj.toString()))
        return o
    }

    fun save(notify: Boolean = true) {
        synchronized(lock) { saveLocked() }
        if (notify) notifyListeners()
    }

    private fun saveLocked() {
        val snap = toJsonLocked()
        AppSet.calcJson = snap.optJSONObject("calc")?.toString() ?: "{}"
        if (Panrye.isReady()) {
            try {
                Panrye.prepsetSave(JSONObject().put("set", snap))
            } catch (_: Throwable) {}
        }
        syncAiLocked(snap)
    }

    /** 마지막으로 알린 AI 설정 묶음(불러올 때 값으로 시작). 같으면 다시 보내지 않아요. */
    private var aiSent = ""

    /** 마지막으로 바뀐 AI 설정 묶음(PC에 보낼 {set: …}의 set) */
    @Volatile var lastAiSync: JSONObject? = null
        private set

    private val ANS_KEY_RE = Regex("^ans[A-Z]")

    /** 설정 가운데 AI 설정(AI_KEYS와 법률 답안 화면 설정 ans…)만 담은 묶음 */
    private fun aiSubset(snap: JSONObject): JSONObject {
        val o = JSONObject()
        val it = snap.keys()
        while (it.hasNext()) {
            val k = it.next()
            if (k in AI_KEYS || ANS_KEY_RE.containsMatchIn(k)) o.put(k, snap.opt(k))
        }
        return o
    }

    /**
     * 미리 준비가 이 화면과 같은 AI 설정으로 하도록, AI 설정 묶음이 바뀌면 기억하고
     * 'PC 통해서'이고 PC에 닿으면 PC에도 보내요(뒤 실, 실패는 조용히 넘김).
     */
    private fun syncAiLocked(snap: JSONObject) {
        val sub = aiSubset(snap)
        val str = sub.toString()
        if (str == aiSent) return
        aiSent = str
        lastAiSync = sub
        if (AppSet.aiWhere == "pc" && Pc.up) {
            val body = JSONObject().put("set", sub).toString().toByteArray()
            Thread({ try { Pc.call("POST", "/api/prepset", body, 15_000) } catch (_: Throwable) {} }, "prepset-pc").start()
        }
    }

    /**
     * 다른 기기(자료 옮기기 ZIP 등)에서 받은 설정 가운데 AI 설정(AI_KEYS)만 이 기기 설정에 옮겨 적어요.
     * 화면 설정(글자 크기, 오른쪽 판 등)은 이 기기 것을 그대로 둡니다. 바뀐 것이 있으면 저장하고 참.
     */
    fun applyImportedSet(s: JSONObject): Boolean {
        var ch = false
        synchronized(lock) {
            val cur = toJsonLocked()
            // 답안 쪽 설정(ans…)도 AI 설정이에요
            val keys = AI_KEYS + s.keys().asSequence().filter { it !in AI_KEYS && ANS_KEY_RE.containsMatchIn(it) }.toList()
            for (k in keys) {
                if (!s.has(k)) continue
                val nv = s.opt(k)
                if (jsonSame(nv, cur.opt(k))) continue
                cur.put(k, nv)
                ch = true
            }
            if (ch) {
                parseSetLocked(cur)
                saveLocked()
            }
        }
        if (ch) notifyListeners()
        return ch
    }

    private fun jsonSame(a: Any?, b: Any?): Boolean =
        JSONArray().put(a ?: JSONObject.NULL).toString() == JSONArray().put(b ?: JSONObject.NULL).toString()

    fun addListener(l: () -> Unit) {
        if (!listeners.contains(l)) listeners.add(l)
    }

    fun removeListener(l: () -> Unit) {
        listeners.remove(l)
    }

    fun notifyListeners() {
        main.post {
            for (l in listeners) {
                try { l() } catch (_: Throwable) {}
            }
        }
    }

    /** 지금 실제로 묻는 AI: 끔이면 "off", ChatGPT 로그인이면 "codex", API 키면 고른 AI(비었으면 "auto"). */
    fun effectiveProvider(): String = when (aiMode) {
        "off" -> "off"
        "chatgpt" -> "codex"
        else -> {
            val cur = ai
            if (cur == "off" || cur.isBlank()) "auto" else cur
        }
    }

    fun isAiEnabled(): Boolean = ai != "off"

    /** API 키를 저장해 둔 AI인지(코덱스는 OpenAI 키) */
    fun hasApiKey(prov: String): Boolean = try {
        Keys.has(if (prov == "codex") Keys.OPENAI else prov)
    } catch (_: Throwable) { false }

    fun allAiProvs(): List<String> = AI_PROVS + customAis().map { it.id }

    /** 키를 저장해 둔 AI 수 */
    fun savedKeyCount(): Int = allAiProvs().count { hasApiKey(it) }

    private fun aiPickLocked(p: String) {
        if (p == "off" && ai != "off") aiLast = ai
        ai = p
    }

    /** AI를 고른 횟수: 같은 AI를 다시 골라도 열린 판례가 고른 문장을 풀고 새로 묻게 해요. */
    @Volatile var aiPickSeq = 0
        private set

    /** 고르기 없이 바꾼 AI 묶음(aiMode|ai). 열린 판례는 이것으로 바뀐 때 새로 묻지 않고 다음에 물을 때부터 써요. */
    @Volatile var aiQuietSig = ""
        private set

    /** AI 고르기. 끌 때는 쓰던 AI를 aiLast에 기억해 둡니다. 저장까지 합니다. */
    fun aiPick(p: String) {
        synchronized(lock) { aiPickLocked(p) }
        aiQuietSig = ""
        aiPickSeq++
        save()
    }

    /** 고르기 없이 쓸 AI만 바꿔 적어요(직접 추가한 AI를 저장할 때). 열린 판례는 다음에 물을 때부터 써요. */
    fun aiSetQuiet(p: String) {
        synchronized(lock) { aiPickLocked(p) }
        aiQuietSig = "$aiMode|$p"
        save()
    }

    /** 끈 AI를 다시 켜요: 쓰던 AI(aiLast)가 있으면 그것, 없으면 자동. */
    fun aiTurnOn() {
        val ok = listOf("auto") + allAiProvs()
        aiPick(if (aiLast in ok) aiLast else "auto")
    }

    private fun applyAiModeLocked(mode: String) {
        when (mode) {
            "off" -> aiPickLocked("off")
            "chatgpt" -> {
                AppSet.tabletAi = "chatgpt"
                aiPickLocked("codex")
            }
            else -> {
                AppSet.tabletAi = "key"
                val keyCount = savedKeyCount()
                if (ai == "off") {
                    val ok = ArrayList<String>()
                    if (!AppEdition.isPublic || keyCount >= 2) ok.add("auto")
                    ok.addAll(allAiProvs())
                    aiPickLocked(if (aiLast.isNotEmpty() && aiLast in ok) aiLast else "claude")
                } else if (ai == "auto" && AppEdition.isPublic && keyCount < 2) {
                    aiPickLocked("claude")
                }
            }
        }
    }

    /** 1단계 연결 방식 바꾸기(사용자가 누를 때만): 끄기 / ChatGPT 로그인 / API 키. 저장까지 합니다. */
    fun setAiModeExplicit(mode: String) {
        synchronized(lock) { applyAiModeLocked(mode) }
        save()
    }

    /** API 키 모드에서 답할 AI 고르기 */
    fun selectKeyProvider(prov: String) {
        aiPick(prov.trim().ifEmpty { "auto" })
    }

    // ───────── 화면별 AI 설정(질문 탭 ask · 법률 질문 창 law · 답안 ans) ─────────

    /** 화면별 AI 설정 값. 없으면 null(기준과 같음). */
    fun cfgRaw(key: String): String? = synchronized(lock) { cfgMap[key] }

    /** 화면별 AI 설정 값을 넣어요(null이면 지움). 이름은 askAi, lawCm, ansXe 꼴만 받습니다. */
    fun setCfg(key: String, value: String?) {
        if (!CFG_KEY_RE.matches(key)) return
        synchronized(lock) {
            if (value == null) cfgMap.remove(key) else cfgMap[key] = value
        }
        save()
    }

    /** 그 화면의 기준 값: 질문 탭·답안은 위 줄 AI 설정, 법률 질문 창은 질문 탭 설정. 키는 Ai, Cm, Ce, Xm, Xe, Gm, Ge, Dm, De. */
    fun baseVals(px: String): Map<String, String> {
        val b = CFG_BASE[px]
        if (b == null) return mapOf("Ai" to ai, "Cm" to cm, "Ce" to ce, "Xm" to xm, "Xe" to xe, "Gm" to gm, "Ge" to ge, "Dm" to dm, "De" to de)
        val base = baseVals(b)
        return CFG_SUF.associateWith { k ->
            val x = cfgRaw(b + k)
            if (x == null || x == SAME) base[k] ?: "" else x
        }
    }

    data class AiCfg(val ai: String, val models: JSONObject)

    /** 그 화면에서 실제로 쓸 AI와 모델 묶음. AI가 "off"면 "auto"로 묻습니다. */
    fun cfgOf(px: String): AiCfg {
        val base = baseVals(px)
        fun g(k: String): String {
            val x = cfgRaw(px + k)
            return if (x == null || x == SAME) base[k] ?: "" else x
        }
        val a = g("Ai")
        val m = aiModelsJson()
        m.put("claude", JSONObject().put("model", g("Cm")).put("effort", g("Ce")))
        m.put("codex", JSONObject().put("model", g("Xm")).put("effort", g("Xe")))
        m.put("gemini", JSONObject().put("model", g("Gm")).put("effort", g("Ge")))
        m.put("deepseek", JSONObject().put("model", g("Dm")).put("effort", g("De")).put("vision", dv))
        return AiCfg(if (a == "off") "auto" else a, m)
    }

    fun aiModelsJson(): JSONObject = synchronized(lock) {
        val out = JSONObject()
        out.put("claude", JSONObject().put("model", cm).put("effort", ce))
        out.put("codex", JSONObject().put("model", xm).put("effort", xe))
        out.put("gemini", JSONObject().put("model", gm).put("effort", ge))
        out.put("deepseek", JSONObject().put("model", dm).put("effort", de).put("vision", dv))
        out.put("grok", JSONObject().put("model", km).put("effort", "").put("baseUrl", "https://api.x.ai/v1")
            .put("name", "Grok (xAI)").put("vision", kv).put("web", kw))
        out.put("openrouter", JSONObject().put("model", om).put("effort", "").put("baseUrl", "https://openrouter.ai/api/v1")
            .put("name", "OpenRouter").put("vision", ov).put("web", ow))
        for (c in customAisList) {
            out.put(c.id, JSONObject().put("model", c.model).put("effort", "")
                .put("baseUrl", c.baseUrl).put("name", c.name).put("vision", c.vision).put("web", c.web))
        }
        out
    }

    // 컬렉션 접근자
    fun customAis(): List<CustomAi> = synchronized(lock) { customAisList.toList() }
    fun customAi(id: String): CustomAi? = synchronized(lock) { customAisList.firstOrNull { it.id == id } }

    fun putCustomAi(c: CustomAi) {
        synchronized(lock) {
            val idx = customAisList.indexOfFirst { it.id == c.id }
            if (idx >= 0) customAisList[idx] = c else customAisList.add(c)
        }
        save()
    }

    fun removeCustomAi(id: String) {
        synchronized(lock) {
            customAisList.removeAll { it.id == id }
            if (ai == id) ai = "claude"
        }
        Keys.clear(id)
        save()
    }

    fun providerLabel(p: String): String = when (p) {
        "claude" -> "클로드"
        "codex" -> "코덱스"
        "gemini" -> "제미나이"
        "deepseek" -> "딥시크"
        "grok" -> "Grok (xAI)"
        "openrouter" -> "OpenRouter"
        "auto" -> "자동"
        "off" -> "끔"
        else -> customAi(p)?.name ?: p
    }

    fun myBtns(): List<MyBtn> = synchronized(lock) { myBtnsList.toList() }
    fun myBtn(key: String): MyBtn? = synchronized(lock) {
        val id = key.removePrefix("my_")
        myBtnsList.firstOrNull { it.id == id }
    }

    fun putMyBtn(b: MyBtn) {
        synchronized(lock) {
            val idx = myBtnsList.indexOfFirst { it.id == b.id }
            if (idx >= 0) myBtnsList[idx] = b else myBtnsList.add(b)
        }
        save()
    }

    fun removeMyBtn(id: String) {
        synchronized(lock) {
            myBtnsList.removeAll { it.id == id }
            needMap.remove("my_$id")
            orderList.remove("my_$id")
            openCardsSet.remove("my_$id")
            stepsMap.remove("my_$id")
        }
        try { MyRef.del(JSONObject().put("btn", id).put("all", true)) } catch (_: Throwable) {}
        save()
    }

    fun needOn(k: String): Boolean {
        if (AppEdition.isPublic && k in LawPrompts.BAR_ONLY_KEYS) return false
        synchronized(lock) {
            needMap[k]?.let { return it }
        }
        return LawPrompts.NEED_DEF[k] ?: true
    }

    fun setNeed(k: String, on: Boolean) {
        if (AppEdition.isPublic && k in LawPrompts.BAR_ONLY_KEYS) return
        synchronized(lock) { needMap[k] = on }
        save()
    }

    fun order(): List<String> = synchronized(lock) { orderList.toList() }
    fun setOrder(list: List<String>) {
        synchronized(lock) {
            orderList.clear()
            orderList.addAll(list)
        }
        save()
    }

    /** AI 정리 카드 가운데 처음부터 펼쳐 둘 카드(저장 이름 noteOpen) */
    fun noteOpen(): List<String> = synchronized(lock) { openCardsSet.toList() }

    fun isCardOpenDefault(k: String): Boolean = synchronized(lock) { k in openCardsSet }
    fun setCardOpenDefault(k: String, open: Boolean) {
        synchronized(lock) {
            if (open) openCardsSet.add(k) else openCardsSet.remove(k)
        }
        save()
    }

    fun stepOf(k: String): Int {
        if (AppEdition.isPublic && k in LawPrompts.BAR_ONLY_KEYS) return 0
        synchronized(lock) {
            stepsMap[k]?.let { return it }
        }
        return LawPrompts.STEP_DEF[k] ?: 0
    }

    /** 단계 바꾸기: 지금 켠 일들의 단계로 새로 적어요(꺼 둔 일의 단계는 지워져 다시 켜면 처음 값). */
    fun setStep(k: String, s: Int) {
        val clamped = s.coerceIn(0, 60)
        synchronized(lock) {
            val n0 = stepCount()
            val nm = LinkedHashMap<String, Int>()
            for (x in LawPrompts.activeRunKeys()) nm[x] = stepOf(x)
            nm[k] = clamped
            stepsMap.clear(); stepsMap.putAll(nm)
            stepN = max(n0, clamped)
        }
        save()
    }

    fun stepCount(): Int = synchronized(lock) {
        val maxUsed = LawPrompts.activeRunKeys().maxOfOrNull { stepOf(it) } ?: 1
        max(1, max(stepN, maxUsed))
    }

    fun addStep(): Int {
        synchronized(lock) { stepN = (stepCount() + 1).coerceAtMost(60) }
        save()
        return stepN
    }

    /** 빈 단계 지우기: 뒤 단계를 하나씩 당기고, 켠 일들의 단계로만 새로 적어요. */
    fun delEmptyStep(n: Int) {
        synchronized(lock) {
            val keys = LawPrompts.activeRunKeys()
            if (keys.any { stepOf(it) == n }) return
            val n0 = stepCount()
            val nm = LinkedHashMap<String, Int>()
            for (k in keys) { val s = stepOf(k); nm[k] = if (s > n) s - 1 else s }
            stepsMap.clear(); stepsMap.putAll(nm)
            stepN = max(1, n0 - 1)
        }
        save()
    }

    fun customPrompt(id: String): CustomPrompt? = synchronized(lock) { promptsMap[id] }
    fun setCustomPrompt(id: String, cp: CustomPrompt?) {
        synchronized(lock) {
            if (cp == null) promptsMap.remove(id) else promptsMap[id] = cp
        }
        save()
    }

    /** 형광펜 색(#RRGGBB, 대문자). 예전 이름표 k는 w로 봅니다. */
    fun hlHex(code: String): String = synchronized(lock) {
        val c = if (code == "k") "w" else code
        (colMap[c]?.takeIf { it.matches(HEX_RE) } ?: HL_DEF_HEX[c] ?: "#FFCB99").uppercase(Locale.US)
    }

    fun hlColor(code: String): Int {
        val hex = hlHex(code)
        return try { Color.parseColor(hex) } catch (_: Throwable) { Color.rgb(0xFF, 0xCB, 0x99) }
    }

    fun setHlHex(code0: String, hex: String?) {
        val code = if (code0 == "k") "w" else code0
        synchronized(lock) {
            if (hex.isNullOrBlank()) colMap.remove(code)
            else if (hex.matches(HEX_RE)) colMap[code] = hex.uppercase(Locale.US)
        }
        save()
    }

    fun resetHlColors() {
        synchronized(lock) { colMap.clear() }
        save()
    }

    fun calcSnapshot(): JSONObject = synchronized(lock) { JSONObject(calcObj.toString()) }

    fun updateCalc(patch: Map<String, Any?>) {
        synchronized(lock) {
            for ((k, v) in patch) {
                if (v == null) calcObj.remove(k) else calcObj.put(k, v)
            }
        }
        save()
    }

    fun resetAllCalc() {
        synchronized(lock) { calcObj = JSONObject() }
        save()
    }

    // 당사자 표기 변환(한자 기본 / 한글 선택)
    private val HANJA_TO_HANGUL = mapOf('甲' to '갑', '乙' to '을', '丙' to '병', '丁' to '정', '戊' to '무')
    private val HANGUL_TO_HANJA = mapOf('갑' to '甲', '을' to '乙', '병' to '丙', '정' to '丁', '무' to '戊')

    fun partyChar(s: String?): String {
        val c = s?.trim().orEmpty()
        if (c.isEmpty()) return ""
        val ch = c[0]
        return if (partyStyle == "hangul") (HANJA_TO_HANGUL[ch] ?: ch).toString()
        else (HANGUL_TO_HANJA[ch] ?: ch).toString()
    }

    fun formatPartyText(s: String): String {
        if (partyStyle != "hangul") return s
        val sb = StringBuilder(s.length)
        for (ch in s) sb.append(HANJA_TO_HANGUL[ch] ?: ch)
        return sb.toString()
    }

    /** 망각곡선(FSRS) 복습 우선순위 계산(개인용 전용). */
    data class FsrsScore(val priority: Double, val retention: Double, val dtDays: Double)

    fun fsrsMetrics(item: JSONObject, nowSec: Long): FsrsScore {
        val cfg = CalcCfg.current
        val v = max(1.0, item.optDouble("views", 1.0))
        val a = max(0.0, item.optDouble("asks", 0.0))
        val e = max(0.0, item.optDouble("edits", 0.0))
        val rv = max(0.0, item.optDouble("revs", 0.0))
        val g = if (BuildConfig.IS_PUBLIC) 0.0 else max(0.0, item.optDouble("exams", 0.0))
        val lastAt = item.optLong("lastAt", 0L)
        val dtDays = if (lastAt > 0L) max(0.0, (nowSec - lastAt).toDouble() / 86400.0) else 3.0
        val s = cfg.fsrsSBase * (1.0 + cfg.fsrsSRev * rv + cfg.fsrsSView * ln(1.0 + v))
        val d = min(4.0, cfg.fsrsDAsk * a + cfg.fsrsDEdit * e)
        val r = 1.0 / (1.0 + dtDays / (9.0 * max(1e-6, s)))
        val p = cfg.evalFsrsPriority(dtDays, s, d, r, v, rv, a, e, g)
        return FsrsScore(p, r, dtDays)
    }

    /** 왼쪽 서랍과 설정창이 실시간으로 공유하는 의견 보내기 상태 */
    object FeedbackState {
        var body: String = ""
        var email: String = ""
        var emailOpen: Boolean = false
        var infoOpen: Boolean = false
        var sending: Boolean = false
        var resText: String = ""
        var resErr: Boolean = false

        private val fbListeners = CopyOnWriteArrayList<(String) -> Unit>()

        fun addListener(l: (String) -> Unit) {
            if (!fbListeners.contains(l)) fbListeners.add(l)
        }

        fun removeListener(l: (String) -> Unit) {
            fbListeners.remove(l)
        }

        fun notifyAll(skipScope: String = "") {
            main.post {
                for (l in fbListeners) {
                    try { l(skipScope) } catch (_: Throwable) {}
                }
            }
        }

        fun submit(onDone: (Boolean, String) -> Unit = { _, _ -> }) {
            if (sending) return
            val b = body.trim()
            // 빈 글은 보내기 단추를 둔 화면이 먼저 막아요.
            if (b.isEmpty()) return
            sending = true
            resText = ""
            resErr = false
            notifyAll()
            val em = email.trim()
            Thread({
                val ok = try {
                    Panrye.sendFeedbackDirect(b, em).first
                } catch (_: Throwable) {
                    false
                }
                main.post {
                    sending = false
                    if (ok) {
                        body = ""
                        resText = "의견을 보냈습니다."
                        resErr = false
                    } else {
                        resText = "전송하지 못했습니다. 인터넷 연결을 확인한 뒤 다시 시도해 주십시오."
                        resErr = true
                    }
                    notifyAll()
                    onDone(ok, resText)
                }
            }, "feedback-send").start()
        }
    }

    /** 공급자별 자동 조회 모델 목록 디스크 캐시(Panrye.root/models-cache.json) 및 실패 상태 */
    private val fetchedModelsMap = java.util.concurrent.ConcurrentHashMap<String, List<Pair<String, String>>>()
    private val modelFetchFailedSet = java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap<String, Boolean>())
    private val modelsCacheFile get() = java.io.File(Panrye.root, "models-cache.json")

    fun fetchedModelsOf(prov: String): List<Pair<String, String>> = fetchedModelsMap[prov].orEmpty()

    fun setFetchedModels(prov: String, list: List<Pair<String, String>>) {
        if (list.isNotEmpty()) {
            fetchedModelsMap[prov] = list
            modelFetchFailedSet.remove(prov)
            saveModelsCacheToDisk()
        }
    }

    private fun saveModelsCacheToDisk() {
        if (!Panrye.isReady()) return
        try {
            val root = JSONObject()
            for ((prov, items) in fetchedModelsMap) {
                val arr = JSONArray()
                for ((id, name) in items) arr.put(JSONObject().put("id", id).put("name", name))
                root.put(prov, arr)
            }
            Py.write(modelsCacheFile, root.toString())
        } catch (_: Throwable) {}
    }

    internal fun loadModelsCacheFromDisk() {
        if (!Panrye.isReady()) return
        try {
            val root = Py.readJson(modelsCacheFile) ?: return
            for (prov in root.keys()) {
                val arr = root.optJSONArray(prov) ?: continue
                val list = ArrayList<Pair<String, String>>()
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val id = o.optString("id").trim()
                    if (id.isNotEmpty()) list.add(id to o.optString("name", id).ifEmpty { id })
                }
                if (list.isNotEmpty()) fetchedModelsMap[prov] = list
            }
        } catch (_: Throwable) {}
    }

    fun isModelFetchFailed(prov: String): Boolean = modelFetchFailedSet.contains(prov)

    fun setModelFetchFailed(prov: String, failed: Boolean) {
        if (failed) modelFetchFailedSet.add(prov) else modelFetchFailedSet.remove(prov)
    }

    fun clearModelFetchState() {
        fetchedModelsMap.clear()
        modelFetchFailedSet.clear()
    }
}
