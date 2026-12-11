package com.lovemyshelf.lawplayer

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Color
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

enum class ToolType(val label: String) {
    HAND("손 모양"),        // 도구 없음: S펜이 손가락처럼 넘기고 누르기만 해요(그리거나 지우지 않음)
    PEN("펜"),
    MARK("형광펜·밑줄"),   // 어느 단추인지는 MarkTool로 따로 골라요
    ERASER("지우개"),
    SELECT("고르기"),
    TEXT("글상자"),
    NOTE("메모"),
    IMAGE("그림 넣기");

    val draws get() = this == PEN || this == MARK
}

/** 이름 뒤 조사(을/를, 이/가 …)를 끝소리 받침에 맞춰 골라요. 'PDF', '25' 같은 영문·숫자는 읽는 소리로(에프 → 를, 오 → 를). */
object Josa {
    fun of(word: String, withBatchim: String, without: String): String {
        for (k in word.indices.reversed()) {
            val c = word[k]
            when {
                c in '가'..'힣' -> return if ((c - '가') % 28 != 0) withBatchim else without
                c.isDigit() -> return if (c in "013678") withBatchim else without   // 영 일 삼 육 칠 팔
                c in 'a'..'z' || c in 'A'..'Z' -> return if (c.lowercaseChar() in "lmnr") withBatchim else without   // 엘 엠 엔 알
            }
        }
        return without
    }
}

/** 한 도구의 설정. width는 A4 쪽 기준 pt(지우개는 화면 dp), opacity는 0~1, size는 글자 크기(pt). */
class ToolStyle(var color: Int, var width: Float, var opacity: Float, var size: Float)

/** 숫자 칸의 범위 */
class Range(val min: Float, val max: Float, val step: Float, val decimals: Int)

object ToolRanges {
    val penWidth = Range(0.1f, 30f, 0.1f, 1)
    val hlWidth = Range(1f, 60f, 0.5f, 1)
    val ulWidth = Range(0.2f, 10f, 0.1f, 1)
    val eraser = Range(4f, 80f, 1f, 0)
    val opacity = Range(5f, 100f, 1f, 0)
    val font = Range(4f, 72f, 0.5f, 1)
    /** 글상자 테두리 두께(pt) */
    val borderW = Range(0.1f, 10f, 0.1f, 1)
    /** 메모 아이콘 크기(dp) */
    val noteIcon = Range(12f, 64f, 1f, 0)
    val lite = Range(0f, 80f, 1f, 0)
    val hlRound = Range(0f, 50f, 1f, 0)
    val ahead = Range(0f, 50f, 1f, 0)
}

object Palette {
    val colors = intArrayOf(
        Color.rgb(0, 0, 0),
        Color.rgb(31, 79, 216),
        Color.rgb(224, 50, 43),
        Color.rgb(30, 158, 74),
        Color.rgb(123, 63, 196),
        Color.rgb(255, 152, 0),
        Color.rgb(255, 79, 163),
        Color.rgb(255, 225, 77),
        Color.rgb(41, 182, 246),
        Color.rgb(138, 138, 138)
    )
    val names = arrayOf("검정", "파랑", "빨강", "초록", "보라", "주황", "분홍", "노랑", "하늘", "회색")
}

/**
 * AI 표시의 네 가지 뜻(판례보기의 HL_DEF·HL_NAME과 같은 색과 이름). 형광펜 단추 여섯 개는 아래 Marks6.
 * cat은 AI 표시 역할 코드: p 주제, d 예외(단서), c 결론, r 논거.
 */
object Cats {
    val list = listOf(
        Triple("p", "주제", Color.rgb(0x99, 0xCB, 0xFF)),
        Triple("d", "예외", Color.rgb(0xE5, 0xCC, 0xFF)),
        Triple("c", "결론", Color.rgb(0xFF, 0xCB, 0x99)),
        Triple("r", "논거", Color.rgb(0xFF, 0xCC, 0xCC))
    )

    fun defaultColor(cat: String): Int = list.firstOrNull { it.first == cat }?.third ?: list[2].third
    fun name(cat: String): String = list.firstOrNull { it.first == cat }?.second ?: ""
}

/**
 * 기본 형광펜 단추 6종(판례보기 역할 색상과 동일하게 구성).
 * 주제·결론·논거·예외는 AI 표시와 같은 색(Cats), '덜 중요한 내용'은 읽기는 하지만 덜 중요한 부분에 칠하는 연한 색,
 * '판례 키워드'는 이미 칠한 문장 안에 덧붙여 긋는 빨간색이에요(형광펜은 곱하기로 겹쳐서 아래 색이 함께 보여요).
 */
object Marks6 {
    val WORD = Color.rgb(0xFF, 0xE5, 0xCC)   // 덜 중요한 내용
    val KEY = Color.rgb(0xFF, 0x99, 0x99)    // 판례 키워드
    val list = listOf(
        Triple("p", "주제", Cats.defaultColor("p")),
        Triple("c", "결론", Cats.defaultColor("c")),
        Triple("r", "논거", Cats.defaultColor("r")),
        Triple("d", "예외", Cats.defaultColor("d")),
        Triple("w", "덜 중요한 내용", WORD),
        Triple("m", "판례 키워드", KEY)
    )

    fun name(color: Int): String = list.firstOrNull { it.third == color }?.second ?: ""
}

/** 같은 색을 연하게: 흰색을 k%만큼 섞어요(판례보기 '덜 중요한 어구 연하게'와 같은 계산). */
object Lite {
    fun of(c: Int, k: Int): Int {
        val f = k.coerceIn(0, 80) / 100f
        fun ch(v: Int) = (v + (255 - v) * f + 0.5f).toInt().coerceIn(0, 255)
        return Color.rgb(ch(Color.red(c)), ch(Color.green(c)), ch(Color.blue(c)))
    }
}

/** 형광펜·밑줄 단추 하나. width는 A4 쪽 기준 pt(형광펜은 글자를 못 찾았을 때의 띠 굵기, 밑줄은 선 굵기). */
class MarkTool(
    val id: String,
    val underline: Boolean,
    var name: String,
    var cat: String,
    var color: Int,
    var width: Float,
    var opacity: Float
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id); put("ul", underline); put("name", name); put("cat", cat)
        put("c", color); put("w", width.toDouble()); put("o", opacity.toDouble())
    }

    companion object {
        fun fromJson(o: JSONObject): MarkTool = MarkTool(
            o.optString("id", UUID.randomUUID().toString()),
            o.optBoolean("ul", false),
            o.optString("name", ""),
            o.optString("cat", ""),
            o.optInt("c", Color.YELLOW),
            o.optDouble("w", 10.0).toFloat(),
            o.optDouble("o", 1.0).toFloat()
        )

        fun newHighlighter(): MarkTool =
            MarkTool(UUID.randomUUID().toString(), false, "형광펜", "", Color.rgb(255, 225, 77), 10f, 1f)

        fun newUnderline(): MarkTool =
            MarkTool(UUID.randomUUID().toString(), true, "밑줄", "", Color.rgb(224, 50, 43), 1.2f, 1f)
    }
}

/** 형광펜·밑줄 단추 목록을 기기에 남겨요. */
object MarkPrefs {
    /** 단추 목록 판. 2: 형광펜 여섯 개(주제·결론·논거·예외·덜 중요한 내용·판례 키워드) + 빨간 밑줄. 한 번만 처음 목록으로 맞춰요. */
    private const val V = 2

    fun defaults(): MutableList<MarkTool> {
        val out = ArrayList<MarkTool>()
        for ((cat, name, color) in Marks6.list) out.add(MarkTool("hl-$cat", false, name, cat, color, 10f, 1f))
        out.add(MarkTool("ul-red", true, "밑줄", "", Color.rgb(224, 50, 43), 1.2f, 1f))
        return out
    }

    fun load(ctx: Context): MutableList<MarkTool> {
        val p = ctx.getSharedPreferences("tools", Context.MODE_PRIVATE)
        val s = p.getString("marks", null)
        if (s == null || p.getInt("marksV", 1) < V) {
            val d = defaults()
            save(ctx, d)
            return d
        }
        return try {
            val arr = JSONArray(s)
            val out = ArrayList<MarkTool>()
            for (i in 0 until arr.length()) out.add(MarkTool.fromJson(arr.getJSONObject(i)))
            // 기본 파랑 형광펜 레이블 마이그레이션('쟁점' -> '주제'). 사용자 정의 단추는 유지합니다.
            var renamed = false
            for (m in out) if (m.name == "쟁점") { m.name = "주제"; renamed = true }
            // 기본 단추 '어절'은 '덜 중요한 내용'으로 이름이 바뀌었어요(색·저장 열쇠 w는 그대로)
            for (m in out) if (m.name == "어절" && !m.underline) { m.name = "덜 중요한 내용"; renamed = true }
            if (renamed) save(ctx, out)
            if (out.isEmpty()) defaults() else out
        } catch (e: Exception) {
            defaults()
        }
    }

    fun save(ctx: Context, list: List<MarkTool>) {
        val arr = JSONArray()
        for (m in list) arr.put(m.toJson())
        ctx.getSharedPreferences("tools", Context.MODE_PRIVATE).edit()
            .putString("marks", arr.toString()).putInt("marksV", V).apply()
    }
}

/** 도구 설정을 기기에 남겨요. */
object ToolPrefs {
    private fun defaults(t: ToolType): ToolStyle = when (t) {
        ToolType.PEN -> ToolStyle(Color.rgb(31, 79, 216), 1.2f, 1f, 0f)
        ToolType.ERASER -> ToolStyle(0, 16f, 1f, 0f)
        ToolType.TEXT -> ToolStyle(Color.rgb(31, 79, 216), 0f, 1f, 10f)
        ToolType.NOTE -> ToolStyle(Color.rgb(255, 213, 79), 0f, 1f, 0f)
        else -> ToolStyle(0, 0f, 1f, 0f)
    }

    fun load(ctx: Context): HashMap<ToolType, ToolStyle> {
        val p = ctx.getSharedPreferences("tools", Context.MODE_PRIVATE)
        val out = HashMap<ToolType, ToolStyle>()
        for (t in ToolType.values()) {
            val d = defaults(t)
            out[t] = ToolStyle(
                p.getInt("${t.name}.c", d.color),
                p.getFloat("${t.name}.w", d.width),
                p.getFloat("${t.name}.o", d.opacity),
                p.getFloat("${t.name}.s", d.size)
            )
        }
        return out
    }

    fun save(ctx: Context, styles: Map<ToolType, ToolStyle>) {
        val e = ctx.getSharedPreferences("tools", Context.MODE_PRIVATE).edit()
        for ((t, s) in styles) {
            e.putInt("${t.name}.c", s.color)
            e.putFloat("${t.name}.w", s.width)
            e.putFloat("${t.name}.o", s.opacity)
            e.putFloat("${t.name}.s", s.size)
        }
        e.apply()
    }
}

/** 앱 전체 설정(설정 창 ⋮). 여러 스레드에서 읽어도 돼요. */
object AppSet {
    const val DEFAULT_SERVER = "https://app.lawplayer.local"
    private lateinit var p: SharedPreferences

    fun init(ctx: Context) {
        try {
            if (!::p.isInitialized) p = (ctx.applicationContext ?: ctx).getSharedPreferences("set", Context.MODE_PRIVATE)
            hlRoundNow = p.getInt("hlRound", HL_ROUND_DEF).coerceIn(0, 50)
            CalcCfg.updateFromJson(p.getString("calcJson", "{}"))
        } catch (_: Throwable) {
            hlRoundNow = HL_ROUND_DEF
        }
    }

    /** 형광펜 띠 모서리 둥근 정도의 처음 값(띠 높이의 %) */
    const val HL_ROUND_DEF = 35

    /**
     * 형광펜 띠 모서리 둥근 정도(띠 높이의 %, 0=네모, 50=알약). 띠를 그릴 때마다 읽어서 값을 따로 들고 있어요.
     * 바꾸면 hlGen이 올라가서 화면이 이미 그어 둔 띠도 새 모양으로 다시 그려요.
     */
    @Volatile var hlRoundNow = HL_ROUND_DEF
        private set
    @Volatile var hlGen = 0
        private set
    var hlRound: Int
        get() = hlRoundNow
        set(v) {
            val c = v.coerceIn(0, 50)
            if (c == hlRoundNow) return
            hlRoundNow = c; hlGen++
            if (::p.isInitialized) p.edit().putInt("hlRound", c).apply()
        }

    /** 옆으로 한 쪽씩 넘기기(true) / 위아래로 이어 보기(false) */
    var paged: Boolean
        get() = if (::p.isInitialized) p.getBoolean("paged", true) else true
        set(v) { if (::p.isInitialized) p.edit().putBoolean("paged", v).apply() }

    /** 고르기 도구의 범위 모양: 네모(true) / 자유형 올가미(false) */
    var rangeRect: Boolean
        get() = if (::p.isInitialized) p.getBoolean("rangeRect", true) else true
        set(v) { if (::p.isInitialized) p.edit().putBoolean("rangeRect", v).apply() }

    /** 형광펜·밑줄 맞추기 방식: "snap"(글자에 맞추기), "straight"(자유롭게 긋고 일직선으로 펴기), "free"(자유롭게 그대로 두기) */
    var snapMode: String
        get() {
            if (!::p.isInitialized) return "snap"
            val s = p.getString("snapMode", null)
            if (s == "snap" || s == "straight" || s == "free") return s
            return if (p.getBoolean("snap", true)) "snap" else "free"
        }
        set(v) {
            val norm = when (v) {
                "straight", "free" -> v
                else -> "snap"
            }
            if (::p.isInitialized) p.edit().putString("snapMode", norm).putBoolean("snap", norm == "snap").apply()
        }

    /** 형광펜·밑줄을 글자에 맞추기 (하위 호환용) */
    var snap: Boolean
        get() = snapMode == "snap"
        set(v) { snapMode = if (v) "snap" else "free" }

    /** 연하게 정도(%) */
    var liteK: Int
        get() = if (::p.isInitialized) p.getInt("liteK", 50) else 50
        set(v) { if (::p.isInitialized) p.edit().putInt("liteK", v.coerceIn(0, 80)).apply() }

    /** 판례 탭과 AI가 부르는 판례보기 주소 */
    var server: String
        get() = if (::p.isInitialized) (p.getString("server", DEFAULT_SERVER) ?: DEFAULT_SERVER) else DEFAULT_SERVER
        set(v) { if (::p.isInitialized) p.edit().putString("server", v).apply() }

    var prepOn: Boolean
        get() = if (::p.isInitialized) p.getBoolean("prepOn", true) else true
        set(v) { if (::p.isInitialized) p.edit().putBoolean("prepOn", v).apply() }

    var prepN: Int
        get() = if (::p.isInitialized) p.getInt("prepN", 3) else 3
        set(v) { if (::p.isInitialized) p.edit().putInt("prepN", v.coerceIn(0, 50)).apply() }

    /**
     * AI가 PDF 읽기: 쪽을 AI에 보내 판례 번호 위치와 텍스트만 추출합니다(형광펜 미적용, 모든 문서 공통).
     * 글자 고를 수 있는 PDF(글자 층이 있는 쪽)는 앱이 글자 층에서 직접 찾아서 처음 값은 끔.
     */
    var aiReadText: Boolean
        get() = if (::p.isInitialized) p.getBoolean("aiReadText", false) else false
        set(v) { if (::p.isInitialized) p.edit().putBoolean("aiReadText", v).apply() }

    /** 글자 고를 수 없는 PDF(스캔한 쪽): 끄면 그 쪽의 판례 번호 누르기·이 법리만 정리가 안 돼요. 처음 값 켬. */
    var aiReadScan: Boolean
        get() = if (::p.isInitialized) p.getBoolean("aiReadScan", true) else true
        set(v) { if (::p.isInitialized) p.edit().putBoolean("aiReadScan", v).apply() }

    /** AI 형광펜 긋기(기본값 끔). 활성화 시 표시를 위해 읽기 꺼짐 유형도 함께 읽습니다. */
    var aiPaint: Boolean
        get() = if (::p.isInitialized) p.getBoolean("aiPaint", false) else false
        set(v) { if (::p.isInitialized) p.edit().putBoolean("aiPaint", v).apply() }

    /** AI를 부를 일이 하나라도 켜져 있는지 */
    fun aiAny(): Boolean = aiPaint || aiReadText || aiReadScan

    var aiN: Int
        get() = if (::p.isInitialized) p.getInt("aiN", 3) else 3
        set(v) { if (::p.isInitialized) p.edit().putInt("aiN", v.coerceIn(0, 50)).apply() }

    /** AI 형광펜 숨기기 */
    var aiHidden: Boolean
        get() = if (::p.isInitialized) p.getBoolean("aiHidden", false) else false
        set(v) { if (::p.isInitialized) p.edit().putBoolean("aiHidden", v).apply() }

    /** 옆으로 넘길 때 쪽 맞춤: 쪽 전체 보기(true) / 폭에 맞추기(false, 처음 값). 이어 보기는 늘 폭에 맞춰요. */
    var fitPage: Boolean
        get() = if (::p.isInitialized) p.getBoolean("fitPage", false) else false
        set(v) { if (::p.isInitialized) p.edit().putBoolean("fitPage", v).apply() }

    /** 판례 번호 아래 점선 표시(누르면 판례 탭에서 열기) */
    var caseMarks: Boolean
        get() = if (::p.isInitialized) p.getBoolean("caseMarks", true) else true
        set(v) { if (::p.isInitialized) p.edit().putBoolean("caseMarks", v).apply() }

    /** S펜 옆 버튼을 누른 채 쓰면 지우개로 지우기 */
    var sideErase: Boolean
        get() = if (::p.isInitialized) p.getBoolean("sideErase", true) else true
        set(v) { if (::p.isInitialized) p.edit().putBoolean("sideErase", v).apply() }

    /** PDF에서 법리를 물을 때 선택한 영역의 화면 이미지를 함께 보내기(처음 값 켬) */
    var pdfSendImg: Boolean
        get() = if (::p.isInitialized) p.getBoolean("pdfSendImg", true) else true
        set(v) { if (::p.isInitialized) p.edit().putBoolean("pdfSendImg", v).apply() }

    /** 새 탭 첫 화면에 보이는 최근 PDF 수(더 있으면 [더 보기]) */
    var newTabPdfN: Int
        get() = if (::p.isInitialized) p.getInt("newTabPdfN", 5).coerceIn(1, 50) else 5
        set(v) { if (::p.isInitialized) p.edit().putInt("newTabPdfN", v.coerceIn(1, 50)).apply() }

    /** 새 탭 첫 화면에 보이는 지난 대화 수(더 있으면 [더 보기]) */
    var newTabConvN: Int
        get() = if (::p.isInitialized) p.getInt("newTabConvN", 5).coerceIn(1, 50) else 5
        set(v) { if (::p.isInitialized) p.edit().putInt("newTabConvN", v.coerceIn(1, 50)).apply() }

    /** 형광펜 처음 고를 때 길게 누르기 안내를 1회 보였는지 */
    var hlLongTipShown: Boolean
        get() = if (::p.isInitialized) p.getBoolean("hlLongTipShown", false) else false
        set(v) { if (::p.isInitialized) p.edit().putBoolean("hlLongTipShown", v).apply() }

    /** 끝의 / 를 뗀 서버 주소(비었으면 처음 값) */
    fun base(): String = server.trim().trimEnd('/').ifEmpty { DEFAULT_SERVER }

    /**
     * AI 묻는 곳: tablet = 태블릿에서 바로(기본값) / pc = PC 통해서(설정에서 켬).
     * 레거시 'auto' 값은 'tablet'으로 간주합니다.
     */
    var aiWhere: String
        get() = if (!AppEdition.isPublic && ::p.isInitialized && p.getString("aiWhere", "tablet") == "pc") "pc" else "tablet"
        set(v) { if (::p.isInitialized) p.edit().putString("aiWhere", if (!AppEdition.isPublic && v == "pc") "pc" else "tablet").apply() }

    /** 태블릿에서 AI 부르는 법: 배포용은 key(API 키) 기본, 개인용은 chatgpt(ChatGPT로 로그인) 기본 */
    var tabletAi: String
        get() {
            val def = if (AppEdition.isPublic) "key" else "chatgpt"
            return if (::p.isInitialized) (p.getString("tabletAi", def)?.takeIf { it == "chatgpt" || it == "key" } ?: def) else def
        }
        set(v) { if (::p.isInitialized) p.edit().putString("tabletAi", v).apply() }

    /** ChatGPT 요금제로 뒤에서 묻기(AI 형광펜) 허락. ChatGPT 로그인 약관: 뒤에서 쓰기 전에 분명한 동의 */
    var gptBg: Boolean
        get() = ::p.isInitialized && p.getBoolean("gptBg", false)
        set(v) { if (::p.isInitialized) p.edit().putBoolean("gptBg", v).apply() }

    /** AI 채팅 지침(모든 채팅). null이면 처음 지침 */
    var chatGuide: String?
        get() = if (::p.isInitialized) p.getString("chatGuide", null) else null
        set(v) { if (::p.isInitialized) p.edit().also { if (v == null) it.remove("chatGuide") else it.putString("chatGuide", v) }.apply() }

    /** 채팅 제목을 AI가 짧게 지어 주는지(처음 값 켬) */
    var chatAutoTitle: Boolean
        get() = !::p.isInitialized || p.getBoolean("chatAutoTitle", true)
        set(v) { if (::p.isInitialized) p.edit().putBoolean("chatAutoTitle", v).apply() }

    /** 'ChatGPT 요금제를 쓰고 있어요' 첫 안내를 보였는지(한 번만 보여요) */
    var gptWelcomed: Boolean
        get() = ::p.isInitialized && p.getBoolean("gptWelcomed", false)
        set(v) { if (::p.isInitialized) p.edit().putBoolean("gptWelcomed", v).apply() }

    /** 앱 속 계산식 설정(JSON 문자열). 바뀔 때마다 즉시 CalcCfg.current를 갱신해요. */
    var calcJson: String
        get() = if (::p.isInitialized) (p.getString("calcJson", "{}") ?: "{}") else "{}"
        set(v) {
            val s = v.ifBlank { "{}" }
            if (::p.isInitialized) p.edit().putString("calcJson", s).apply()
            CalcCfg.updateFromJson(s)
        }

    /** 판례·조문 점선 눌렀을 때 동작 ("preview" 미리보기 카드 먼저 기본 / "tab" 바로 새 탭에서 열기) */
    var markTapMode: String
        get() = if (::p.isInitialized && p.getString("markTapMode", "preview") == "tab") "tab" else "preview"
        set(v) {
            val norm = if (v == "tab") "tab" else "preview"
            if (::p.isInitialized) p.edit().putString("markTapMode", norm).apply()
        }

    /** 앱 내 좌우 분할 보기 (왼쪽 PDF + 오른쪽 AI·판례·조문) */
    var splitMode: Boolean
        get() = ::p.isInitialized && p.getBoolean("splitMode", false)
        set(v) { if (::p.isInitialized) p.edit().putBoolean("splitMode", v).apply() }

    /** 좌우 분할 비율 (왼쪽 PDF 폭 비율, 0.20–0.80, 기본 0.50) */
    var splitRatio: Float
        get() = if (::p.isInitialized) p.getFloat("splitRatio", 0.50f).coerceIn(0.20f, 0.80f) else 0.50f
        set(v) { if (::p.isInitialized) p.edit().putFloat("splitRatio", v.coerceIn(0.20f, 0.80f)).apply() }

    /** 이 기기의 ChatGPT 로그인 기기 번호(ext_agent_host_id). 한 번 만들면 바꾸지 않아요. 비밀이 아니라 이름표예요. */
    @Synchronized fun gptHost(): String {
        val v = p.getString("gptHost", "") ?: ""
        if (v.startsWith("urn:uuid:")) return v
        val n = "urn:uuid:" + java.util.UUID.randomUUID().toString()
        p.edit().putString("gptHost", n).commit()
        return n
    }
}

/** 문서 URI별 책갈피 쪽 번호 저장(0-based page index) */
object BookmarkPrefs {
    private fun key(uri: android.net.Uri): String = "bm_" + uri.toString().hashCode().toUInt().toString(16)

    fun load(ctx: Context, uri: android.net.Uri): MutableSet<Int> {
        val p = ctx.getSharedPreferences("bookmarks", Context.MODE_PRIVATE)
        val raw = p.getString(key(uri), null) ?: return LinkedHashSet()
        val out = LinkedHashSet<Int>()
        for (s in raw.split(',')) s.trim().toIntOrNull()?.let { if (it >= 0) out.add(it) }
        return out
    }

    fun save(ctx: Context, uri: android.net.Uri, pages: Set<Int>) {
        val p = ctx.getSharedPreferences("bookmarks", Context.MODE_PRIVATE)
        val s = pages.sorted().joinToString(",")
        if (s.isEmpty()) p.edit().remove(key(uri)).apply()
        else p.edit().putString(key(uri), s).apply()
    }

    fun isBookmarked(ctx: Context, uri: android.net.Uri, page: Int): Boolean = page in load(ctx, uri)

    fun toggle(ctx: Context, uri: android.net.Uri, page: Int): Boolean {
        val set = load(ctx, uri)
        val added = if (set.contains(page)) { set.remove(page); false } else { set.add(page); true }
        save(ctx, uri, set)
        return added
    }
}

/**
 * PDF 보기 전용 여백 자르기/확장(% 단위).
 * 양수(0–45%): 안쪽으로 자르기 / 음수(-40–0%): 바깥쪽으로 빈 흰 여백 늘리기(첨부·필기 공간).
 */
data class CropMargins(
    val top: Float = 0f,
    val bottom: Float = 0f,
    val left: Float = 0f,
    val right: Float = 0f
) {
    fun clamped(): CropMargins = CropMargins(
        top = top.coerceIn(-40f, 45f),
        bottom = bottom.coerceIn(-40f, 45f),
        left = left.coerceIn(-40f, 45f),
        right = right.coerceIn(-40f, 45f)
    )

    fun isZero(): Boolean = top == 0f && bottom == 0f && left == 0f && right == 0f

    fun toJson(): JSONObject = JSONObject().apply {
        put("t", top.toDouble()); put("b", bottom.toDouble())
        put("l", left.toDouble()); put("r", right.toDouble())
    }

    companion object {
        fun fromJson(o: JSONObject?): CropMargins {
            if (o == null) return CropMargins()
            return CropMargins(
                top = o.optDouble("t", 0.0).toFloat(),
                bottom = o.optDouble("b", 0.0).toFloat(),
                left = o.optDouble("l", 0.0).toFloat(),
                right = o.optDouble("r", 0.0).toFloat()
            ).clamped()
        }
    }
}

/** 문서별 홀수/짝수 여백 자르기 설정 (비파괴 보기 전용) */
data class DocCrop(
    val mode: String = "off",          // "off" | "auto" | "manual"
    val sameOddEven: Boolean = false,
    val odd: CropMargins = CropMargins(),
    val even: CropMargins = CropMargins()
) {
    fun marginsForPage(pageIndex0: Int): CropMargins {
        if (mode == "off") return CropMargins()
        if (sameOddEven) return odd
        // 0-based index 0 -> 1쪽(홀수), index 1 -> 2쪽(짝수)
        return if (pageIndex0 % 2 == 0) odd else even
    }

    fun toJson(): JSONObject = JSONObject().apply {
        put("mode", mode)
        put("same", sameOddEven)
        put("odd", odd.toJson())
        put("even", even.toJson())
    }

    companion object {
        fun fromJson(o: JSONObject?): DocCrop {
            if (o == null) return DocCrop()
            val m = when (o.optString("mode", "off")) {
                "auto", "manual" -> o.optString("mode")
                else -> "off"
            }
            return DocCrop(
                mode = m,
                sameOddEven = o.optBoolean("same", false),
                odd = CropMargins.fromJson(o.optJSONObject("odd")),
                even = CropMargins.fromJson(o.optJSONObject("even"))
            )
        }
    }
}

/** 문서별 여백 설정 및 사용자 기본 프리셋 저장 */
object CropPrefs {
    private fun key(uri: android.net.Uri): String = "crop_" + uri.toString().hashCode().toUInt().toString(16)
    private const val PRESET_KEY = "crop_preset_default"

    fun load(ctx: Context, uri: android.net.Uri): DocCrop {
        val p = ctx.getSharedPreferences("crops", Context.MODE_PRIVATE)
        val s = p.getString(key(uri), null) ?: return DocCrop()
        return try { DocCrop.fromJson(JSONObject(s)) } catch (_: Exception) { DocCrop() }
    }

    fun save(ctx: Context, uri: android.net.Uri, crop: DocCrop) {
        val p = ctx.getSharedPreferences("crops", Context.MODE_PRIVATE)
        p.edit().putString(key(uri), crop.toJson().toString()).apply()
    }

    fun loadPreset(ctx: Context): DocCrop? {
        val p = ctx.getSharedPreferences("crops", Context.MODE_PRIVATE)
        val s = p.getString(PRESET_KEY, null) ?: return null
        return try { DocCrop.fromJson(JSONObject(s)) } catch (_: Exception) { null }
    }

    fun savePreset(ctx: Context, crop: DocCrop) {
        val p = ctx.getSharedPreferences("crops", Context.MODE_PRIVATE)
        p.edit().putString(PRESET_KEY, crop.toJson().toString()).apply()
    }
}
