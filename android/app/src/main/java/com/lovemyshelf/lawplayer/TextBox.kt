package com.lovemyshelf.lawplayer

import android.content.Context
import android.graphics.Color
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * 글상자 꾸미기 한 벌. 크기·두께는 A4 쪽 기준 pt(쪽이 작으면 쪽 폭에 맞춰 줄여 씀).
 * fill·border가 null이면 '없음'. 테두리가 없어도 두께 값은 남겨 둬요(다시 켤 때 그대로).
 */
data class BoxStyle(
    val color: Int = Color.rgb(31, 79, 216),
    val size: Float = 10f,
    val font: String = TextFonts.DEFAULT,
    val weight: Int = 400,
    val fill: Int? = DEFAULT_FILL,
    val border: Int? = null,
    val borderW: Float = 1f,
    val opacity: Float = 1f,
    /** 0 왼쪽, 1 가운데, 2 오른쪽 */
    val hAlign: Int = 0,
    /** 0 위, 1 가운데, 2 아래 */
    val vAlign: Int = 0,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("c", color); put("s", size.toDouble()); put("f", font); put("w", weight)
        put("bg", fill ?: JSONObject.NULL); put("b", border ?: JSONObject.NULL); put("bw", borderW.toDouble())
        put("o", opacity.toDouble()); put("h", hAlign); put("v", vAlign)
    }

    /** 이 꾸미기를 글상자 주석에 넣어요(크기는 쪽 폭 단위 wu를 곱해 display pt로) */
    fun applyTo(a: Annot, wu: Float) {
        a.color = color
        a.fontSize = kotlin.math.max(1f, size * wu)
        a.font = font
        a.weight = weight
        a.hasFill = fill != null
        a.fill = fill ?: 0
        a.borderColor = border ?: Color.BLACK
        a.width = if (border != null) borderW * wu else 0f
        a.borderKeep = borderW * wu
        a.opacity = opacity
        a.hAlign = hAlign
        a.vAlign = vAlign
    }

    /**
     * prev에서 바뀐 값만 글상자에 넣어요. 여러 글상자를 고르고 한 가지만 바꾸면 나머지(크기·글꼴 등)는 상자마다 그대로예요.
     * 테두리를 '없음'으로 하면 두께는 남겨 두었다가 다시 켤 때 써요.
     */
    fun applyChanged(prev: BoxStyle, a: Annot, wu: Float) {
        if (color != prev.color) a.color = color
        if (size != prev.size) a.fontSize = kotlin.math.max(1f, size * wu)
        if (font != prev.font) { a.font = font; a.weight = TextFonts.nearestWeight(font, a.weight) }
        if (weight != prev.weight) a.weight = TextFonts.nearestWeight(a.font, weight)
        if (fill != prev.fill) { a.hasFill = fill != null; a.fill = fill ?: 0 }
        if (border != prev.border) {
            if (border == null) {
                if (a.width > 0f) a.borderKeep = a.width
                a.width = 0f
            } else {
                a.borderColor = border
                if (a.width <= 0f) a.width = if (a.borderKeep > 0f) a.borderKeep else borderW * wu
            }
        }
        if (borderW != prev.borderW) {
            a.borderKeep = borderW * wu
            if (a.width > 0f) a.width = borderW * wu
        }
        if (opacity != prev.opacity) a.opacity = opacity
        if (hAlign != prev.hAlign) a.hAlign = hAlign
        if (vAlign != prev.vAlign) a.vAlign = vAlign
    }

    companion object {
        val DEFAULT_FILL: Int = Color.parseColor("#FFCCCC")

        fun fromJson(o: JSONObject?, base: BoxStyle = BoxStyle()): BoxStyle {
            if (o == null) return base
            fun optColor(k: String, d: Int?): Int? = if (!o.has(k)) d else if (o.isNull(k)) null else o.optInt(k)
            return BoxStyle(
                color = o.optInt("c", base.color),
                size = o.optDouble("s", base.size.toDouble()).toFloat().coerceIn(ToolRanges.font.min, ToolRanges.font.max),
                font = o.optString("f", base.font).ifBlank { TextFonts.DEFAULT },
                weight = o.optInt("w", base.weight),
                fill = optColor("bg", base.fill),
                border = optColor("b", base.border),
                borderW = o.optDouble("bw", base.borderW.toDouble()).toFloat().coerceIn(ToolRanges.borderW.min, ToolRanges.borderW.max),
                opacity = o.optDouble("o", base.opacity.toDouble()).toFloat().coerceIn(0.05f, 1f),
                hAlign = o.optInt("h", base.hAlign).coerceIn(0, 2),
                vAlign = o.optInt("v", base.vAlign).coerceIn(0, 2),
            )
        }

        /** 글상자 주석에서 꾸미기를 읽어요(wu: 쪽 폭 단위) */
        fun of(a: Annot, wu: Float): BoxStyle {
            val u = if (wu > 0f) wu else 1f
            return BoxStyle(
                color = a.color, size = a.fontSize / u, font = a.font, weight = a.weight,
                fill = if (a.hasFill) a.fill else null,
                border = if (a.width > 0f) a.borderColor else null,
                borderW = ((if (a.width > 0f) a.width else a.borderKeep) / u).takeIf { it > 0f } ?: 1f,
                opacity = a.opacity, hAlign = a.hAlign, vAlign = a.vAlign,
            )
        }
    }
}

/** 저장한 꾸미기. onBar면 도구 줄에 따로 단추가 생겨요. */
class SavedBoxStyle(val id: String, var name: String, var style: BoxStyle, var onBar: Boolean)

/** 저장한 꾸미기 목록(PDF가 바뀌어도 앱 설정에 남아요) */
object BoxStyles {
    private const val KEY = "boxStyles"

    fun list(ctx: Context): MutableList<SavedBoxStyle> {
        val p = ctx.getSharedPreferences("tools", Context.MODE_PRIVATE)
        val out = ArrayList<SavedBoxStyle>()
        try {
            val arr = JSONArray(p.getString(KEY, "[]"))
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                out.add(SavedBoxStyle(o.optString("id", UUID.randomUUID().toString()), o.optString("name", "꾸미기"),
                    BoxStyle.fromJson(o.optJSONObject("st")), o.optBoolean("bar", false)))
            }
        } catch (_: Exception) { }
        return out
    }

    fun save(ctx: Context, list: List<SavedBoxStyle>) {
        val arr = JSONArray()
        for (s in list) arr.put(JSONObject().apply {
            put("id", s.id); put("name", s.name); put("st", s.style.toJson()); put("bar", s.onBar)
        })
        ctx.getSharedPreferences("tools", Context.MODE_PRIVATE).edit().putString(KEY, arr.toString()).apply()
    }

    /** '꾸미기 N'에서 아직 안 쓴 가장 작은 N */
    fun nextName(ctx: Context): String {
        val names = list(ctx).map { it.name }.toSet()
        var k = 1
        while ("꾸미기 $k" in names) k++
        return "꾸미기 $k"
    }

    fun add(ctx: Context, name: String, style: BoxStyle, onBar: Boolean): SavedBoxStyle {
        val l = list(ctx)
        val s = SavedBoxStyle(UUID.randomUUID().toString(), name.trim().ifEmpty { nextName(ctx) }, style, onBar)
        l.add(s)
        save(ctx, l)
        return s
    }

    fun update(ctx: Context, id: String, change: (SavedBoxStyle) -> Unit) {
        val l = list(ctx)
        l.firstOrNull { it.id == id }?.let { change(it); save(ctx, l) }
    }

    fun remove(ctx: Context, id: String) {
        val l = list(ctx)
        if (l.removeAll { it.id == id }) save(ctx, l)
    }

    fun find(ctx: Context, id: String?): SavedBoxStyle? = if (id == null) null else list(ctx).firstOrNull { it.id == id }
}

/** 글상자 도구의 지금 꾸미기(글자 색·크기·불투명도는 ToolPrefs의 TEXT 값과 같이 써요) */
object BoxPrefs {
    private const val KEY = "TEXT.box"

    fun load(ctx: Context, st: ToolStyle): BoxStyle {
        val raw = ctx.getSharedPreferences("tools", Context.MODE_PRIVATE).getString(KEY, null)
        val o = try { if (raw == null) null else JSONObject(raw) } catch (_: Exception) { null }
        return BoxStyle.fromJson(o).copy(color = st.color, size = st.size, opacity = st.opacity.coerceIn(0.05f, 1f))
    }

    fun save(ctx: Context, b: BoxStyle, st: ToolStyle) {
        st.color = b.color; st.size = b.size; st.opacity = b.opacity
        ctx.getSharedPreferences("tools", Context.MODE_PRIVATE).edit().putString(KEY, b.toJson().toString()).apply()
    }
}

/**
 * 메모 모양. [pdf]는 PDF의 /Name에 적는 이름, [label]은 화면 이름.
 * 앞의 열 가지는 안드로이드 PDF 앱들이 메모 아이콘에 흔히 쓰는 이름이고, 뒤는 PDF 표준 아이콘이에요.
 * 모르는 이름은 말풍선으로 그려요.
 */
enum class NoteShape(val pdf: String, val label: String) {
    COMMENT("Comment", "말풍선"),
    HELP("Help", "물음표"),
    CARET("InsertCaret", "꺾쇠"),
    STAR("Star", "별"),
    BULB("LightBulb", "전구"),
    NEW_PARAGRAPH("NewParagraph", "문단 기호"),
    CROSS("CrossMark", "엑스"),
    CHECK("CheckMark", "체크"),
    PIN("LocationPin", "위치 핀"),
    THUMB("ThumbsUp", "엄지"),
    NOTE("Note", "쪽지"),
    KEY("Key", "열쇠"),
    PARAGRAPH("Paragraph", "단락"),
    INSERT("Insert", "삽입");

    companion object {
        /** /Name 값으로 찾기. 다른 앱이 쓰는 비슷한 이름도 가까운 모양으로 */
        fun of(name: String?): NoteShape {
            if (name.isNullOrBlank()) return COMMENT
            val n = name.trim()
            values().firstOrNull { it.pdf.equals(n, true) }?.let { return it }
            return when (n.lowercase().replace(" ", "")) {
                "check", "checkmark" -> CHECK
                "cross", "crosshairs" -> CROSS
                "lightbulb", "idea" -> BULB
                "question" -> HELP
                "pin", "mappin" -> PIN
                "thumbsup", "thumb" -> THUMB
                else -> COMMENT
            }
        }
    }
}

/** 메모 도구 설정: 색은 ToolPrefs(NOTE), 나머지는 여기 */
object NotePrefs {
    fun shape(ctx: Context): NoteShape =
        NoteShape.of(ctx.getSharedPreferences("tools", Context.MODE_PRIVATE).getString("NOTE.shape", null))

    fun setShape(ctx: Context, s: NoteShape) =
        ctx.getSharedPreferences("tools", Context.MODE_PRIVATE).edit().putString("NOTE.shape", s.pdf).apply()

    /** 화면에 보이는 메모 아이콘 크기(dp) */
    fun iconDp(ctx: Context): Float =
        ctx.getSharedPreferences("tools", Context.MODE_PRIVATE).getFloat("NOTE.icon", 26f).coerceIn(ToolRanges.noteIcon.min, ToolRanges.noteIcon.max)

    fun setIconDp(ctx: Context, v: Float) =
        ctx.getSharedPreferences("tools", Context.MODE_PRIVATE).edit().putFloat("NOTE.icon", v).apply()
}
