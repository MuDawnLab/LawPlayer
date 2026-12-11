package com.lovemyshelf.lawplayer

import android.content.Context
import android.graphics.Typeface
import android.graphics.fonts.Font
import android.graphics.fonts.FontFamily
import android.graphics.fonts.FontStyle
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File

/**
 * 글상자 글꼴. 앱에 넣은 글꼴(모두 SIL OFL 1.1)과 사용자가 넣은 글꼴(TTF·OTF)을 이름으로 찾아요.
 * PDF의 /DS에는 [Def.name]을 적고, 다시 열 때 그 이름으로 같은 글꼴을 찾아요.
 *
 * 글꼴 파일은 압축하지 않고 APK에 넣어서(빌드 설정 noCompress) 글꼴을 통째로 메모리에 읽지 않고 비춰 써요.
 * 필요한 글꼴·굵기만 처음 쓸 때 만들어요.
 */
object TextFonts {
    const val DEFAULT = "Pretendard"
    /** 기기 기본 글꼴 */
    const val SYSTEM = "sans-serif"

    class Def(
        /** PDF에 적는 이름 */
        val name: String,
        /** 화면에 보이는 이름 */
        val label: String,
        /** 이 글꼴이 가진 굵기 */
        val weights: IntArray,
        /** 굵기마다 따로 된 파일(assets 경로) */
        val files: Map<Int, String> = emptyMap(),
        /** 굵기 축이 있는 파일 하나(assets 경로) */
        val vf: String? = null,
        /** 명조류는 없는 글자를 명조 쪽 시스템 글꼴로 채워요 */
        val serif: Boolean = false,
        /** 사용자가 넣은 글꼴 파일 */
        val user: File? = null,
    )

    private val builtIn = listOf(
        Def("Pretendard", "Pretendard", intArrayOf(400, 500, 600, 700)),
        Def("Noto Sans KR", "본고딕", intArrayOf(400, 500, 600, 700), vf = "fonts/NotoSansKR-VF.ttf"),
        Def("Noto Serif KR", "본명조", intArrayOf(400, 500, 600, 700), vf = "fonts/NotoSerifKR-VF.ttf", serif = true),
        Def("NanumGothic", "나눔고딕", intArrayOf(400, 700, 800), files = mapOf(
            400 to "fonts/NanumGothic-Regular.ttf", 700 to "fonts/NanumGothic-Bold.ttf", 800 to "fonts/NanumGothic-ExtraBold.ttf")),
        Def("NanumMyeongjo", "나눔명조", intArrayOf(400, 700, 800), serif = true, files = mapOf(
            400 to "fonts/NanumMyeongjo-Regular.ttf", 700 to "fonts/NanumMyeongjo-Bold.ttf", 800 to "fonts/NanumMyeongjo-ExtraBold.ttf")),
        Def("Nanum Pen Script", "나눔손글씨 펜", intArrayOf(400), files = mapOf(400 to "fonts/NanumPenScript-Regular.ttf")),
        // 글꼴 고르기가 생기기 전에 만든 글상자가 쓰던 기기 글꼴(모양을 그대로 두려고 남겨요)
        Def(SYSTEM, "기기 기본 글꼴", intArrayOf(400, 700)),
    )

    @Volatile private var app: Context? = null
    private val cache = HashMap<String, Typeface>()
    @Volatile private var userDefs: List<Def>? = null

    fun init(ctx: Context) {
        if (app == null) app = ctx.applicationContext ?: ctx
    }

    private fun userDir(ctx: Context) = File(ctx.filesDir, "userfonts")

    /** 사용자가 넣은 글꼴 목록(파일 이름 순) */
    fun userFonts(): List<Def> {
        userDefs?.let { return it }
        val ctx = app ?: return emptyList()
        val files = userDir(ctx).listFiles()?.filter { it.isFile && (it.name.endsWith(".ttf", true) || it.name.endsWith(".otf", true)) }
            ?.sortedBy { it.name.lowercase() } ?: emptyList()
        val list = files.map { f -> val n = f.nameWithoutExtension; Def(n, n, intArrayOf(400), user = f) }
        userDefs = list
        return list
    }

    fun all(): List<Def> = builtIn + userFonts()

    /** 이름(또는 화면 이름)으로 찾기. 없으면 null */
    fun find(name: String?): Def? {
        if (name.isNullOrBlank()) return null
        val n = name.trim().trim('\'', '"')
        return all().firstOrNull { it.name.equals(n, true) || it.label.equals(n, true) }
            ?: all().firstOrNull { it.name.replace(" ", "").equals(n.replace(" ", ""), true) }
    }

    fun defOf(name: String?): Def = find(name) ?: builtIn[0]

    /** 그 글꼴이 가진 굵기 가운데 가장 가까운 것 */
    fun nearestWeight(name: String?, w: Int): Int {
        val ws = defOf(name).weights
        return ws.minByOrNull { kotlin.math.abs(it - w) } ?: 400
    }

    fun weightLabel(w: Int): String = when (w) {
        100 -> "아주 가늘게"
        200, 300 -> "가늘게"
        400 -> "보통"
        500 -> "중간"
        600 -> "조금 굵게"
        700 -> "굵게"
        800 -> "아주 굵게"
        900 -> "가장 굵게"
        else -> "$w"
    }

    /** 글꼴·굵기의 Typeface. 만들 수 없으면(시험 환경 등) 시스템 글꼴의 같은 굵기 */
    @Synchronized
    fun typeface(name: String?, weight: Int): Typeface {
        val def = defOf(name)
        val w = nearestWeight(def.name, weight)
        val key = def.name + "#" + w
        cache[key]?.let { return it }
        val tf = build(def, w)
        cache[key] = tf
        return tf
    }

    private fun build(def: Def, w: Int): Typeface {
        val ctx = app
        if (def.name == DEFAULT) {
            if (ctx != null) LawFonts.init(ctx)
            return LawFonts.of(w)
        }
        if (def.name == SYSTEM) return Typeface.create(Typeface.DEFAULT, w, false)
        return try {
            val am = ctx?.assets ?: throw IllegalStateException("no context")
            val font = when {
                def.user != null -> Font.Builder(def.user).setWeight(400).build()
                def.vf != null -> Font.Builder(am, def.vf)
                    .setFontVariationSettings("'wght' $w")
                    .setWeight(w)
                    .setSlant(FontStyle.FONT_SLANT_UPRIGHT)
                    .build()
                else -> Font.Builder(am, def.files[w] ?: def.files.values.first())
                    .setWeight(w)
                    .setSlant(FontStyle.FONT_SLANT_UPRIGHT)
                    .build()
            }
            val fam = FontFamily.Builder(font).build()
            Typeface.CustomFallbackBuilder(fam)
                .setStyle(FontStyle(if (def.user != null) 400 else w, FontStyle.FONT_SLANT_UPRIGHT))
                .setSystemFallback(if (def.serif) "serif" else "sans-serif")
                .build()
        } catch (_: Throwable) {
            Typeface.create(if (def.serif) Typeface.SERIF else Typeface.SANS_SERIF, w, false)
        }
    }

    /**
     * 사용자가 고른 TTF·OTF를 앱 폴더로 옮겨 목록에 넣어요. 글꼴로 읽히지 않으면 지우고 null.
     * 이름이 앱 글꼴과 겹치면 뒤에 숫자를 붙여요.
     */
    fun addUserFont(ctx: Context, uri: Uri): Def? {
        init(ctx)
        val dir = userDir(ctx)
        dir.mkdirs()
        var display = "내 글꼴"
        try {
            ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0)?.let { display = it }
            }
        } catch (_: Throwable) { }
        val ext = if (display.endsWith(".otf", true)) "otf" else "ttf"
        var base = display.substringBeforeLast('.').replace(Regex("[\\\\/:*?\"<>|;]"), "_").trim().ifEmpty { "내 글꼴" }
        val taken = all().map { it.name.lowercase() }.toSet()
        if (base.lowercase() in taken) {
            var k = 2
            while ("$base $k".lowercase() in taken) k++
            base = "$base $k"
        }
        val out = File(dir, "$base.$ext")
        try {
            ctx.contentResolver.openInputStream(uri)?.use { inp -> out.outputStream().use { inp.copyTo(it) } } ?: return null
            Font.Builder(out).build()
        } catch (_: Throwable) {
            out.delete()
            return null
        }
        synchronized(this) { userDefs = null }
        return find(base)
    }

    fun removeUserFont(name: String): Boolean {
        val d = find(name) ?: return false
        val f = d.user ?: return false
        val ok = f.delete()
        synchronized(this) {
            userDefs = null
            cache.keys.filter { it.startsWith(d.name + "#") }.forEach { cache.remove(it) }
        }
        return ok
    }

    internal fun resetForTest() {
        synchronized(this) { cache.clear(); userDefs = null; app = null }
    }
}
