package com.lovemyshelf.lawplayer

import android.content.Context
import android.graphics.Typeface
import android.graphics.fonts.Font
import android.graphics.fonts.FontFamily
import android.graphics.fonts.FontStyle
import android.view.View
import android.view.ViewGroup
import android.widget.TextView

/**
 * Pretendard 글꼴(OFL 1.1)과 안드로이드 시스템 한글·한자·기호 폴백 체인을 연결합니다.
 * API 29 이상에서 Typeface.CustomFallbackBuilder를 우선 사용하고,
 * 단위 테스트 런타임에서 폰트 빌더를 지원하지 않으면 에셋 단일 폰트 또는 기본 산세리프로 폴백합니다.
 */
object LawFonts {
    @Volatile private var initialized = false
    @Volatile var regular: Typeface = Typeface.SANS_SERIF
        private set
    @Volatile var medium: Typeface = Typeface.SANS_SERIF
        private set
    @Volatile var semiBold: Typeface = Typeface.DEFAULT_BOLD
        private set
    @Volatile var bold: Typeface = Typeface.DEFAULT_BOLD
        private set

    fun init(ctx: Context) {
        TextFonts.init(ctx)
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            val am = ctx.assets
            val built = try {
                val f400 = Font.Builder(am, "fonts/Pretendard-Regular.otf")
                    .setWeight(FontStyle.FONT_WEIGHT_NORMAL)
                    .setSlant(FontStyle.FONT_SLANT_UPRIGHT)
                    .build()
                val f500 = Font.Builder(am, "fonts/Pretendard-Medium.otf")
                    .setWeight(FontStyle.FONT_WEIGHT_MEDIUM)
                    .setSlant(FontStyle.FONT_SLANT_UPRIGHT)
                    .build()
                val f600 = Font.Builder(am, "fonts/Pretendard-SemiBold.otf")
                    .setWeight(FontStyle.FONT_WEIGHT_SEMI_BOLD)
                    .setSlant(FontStyle.FONT_SLANT_UPRIGHT)
                    .build()
                val f700 = Font.Builder(am, "fonts/Pretendard-Bold.otf")
                    .setWeight(FontStyle.FONT_WEIGHT_BOLD)
                    .setSlant(FontStyle.FONT_SLANT_UPRIGHT)
                    .build()
                val fam = FontFamily.Builder(f400)
                    .addFont(f500)
                    .addFont(f600)
                    .addFont(f700)
                    .build()
                regular = Typeface.CustomFallbackBuilder(fam)
                    .setStyle(FontStyle(FontStyle.FONT_WEIGHT_NORMAL, FontStyle.FONT_SLANT_UPRIGHT))
                    .setSystemFallback("sans-serif")
                    .build()
                medium = Typeface.CustomFallbackBuilder(fam)
                    .setStyle(FontStyle(FontStyle.FONT_WEIGHT_MEDIUM, FontStyle.FONT_SLANT_UPRIGHT))
                    .setSystemFallback("sans-serif")
                    .build()
                semiBold = Typeface.CustomFallbackBuilder(fam)
                    .setStyle(FontStyle(FontStyle.FONT_WEIGHT_SEMI_BOLD, FontStyle.FONT_SLANT_UPRIGHT))
                    .setSystemFallback("sans-serif")
                    .build()
                bold = Typeface.CustomFallbackBuilder(fam)
                    .setStyle(FontStyle(FontStyle.FONT_WEIGHT_BOLD, FontStyle.FONT_SLANT_UPRIGHT))
                    .setSystemFallback("sans-serif")
                    .build()
                true
            } catch (_: Throwable) {
                false
            }
            if (!built) {
                regular = loadAsset(am, "fonts/Pretendard-Regular.otf", Typeface.SANS_SERIF)
                medium = loadAsset(am, "fonts/Pretendard-Medium.otf", regular)
                semiBold = loadAsset(am, "fonts/Pretendard-SemiBold.otf", Typeface.DEFAULT_BOLD)
                bold = loadAsset(am, "fonts/Pretendard-Bold.otf", semiBold)
            }
            initialized = true
        }
    }

    private fun loadAsset(am: android.content.res.AssetManager, path: String, fallback: Typeface): Typeface =
        try { Typeface.createFromAsset(am, path) } catch (_: Throwable) { fallback }

    fun of(weight: Int): Typeface = when {
        weight >= 700 -> bold
        weight >= 600 -> semiBold
        weight >= 500 -> medium
        else -> regular
    }

    fun apply(tv: TextView, weight: Int = 400) {
        init(tv.context)
        tv.typeface = of(weight)
    }

    /** 뷰 트리 전체에 Pretendard 글꼴을 일괄 적용합니다. 굵은 글씨는 SemiBold로 승격합니다. */
    fun applyTree(root: View) {
        init(root.context)
        if (root is TextView) {
            val cur = root.typeface
            if (cur !== regular && cur !== medium && cur !== semiBold && cur !== bold) {
                val isBold = cur != null && cur.isBold
                root.typeface = if (isBold) semiBold else regular
            }
        }
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) applyTree(root.getChildAt(i))
        }
    }

    /** 테스트 격리용 상태 초기화 */
    internal fun resetForTest() {
        synchronized(this) {
            initialized = false
            regular = Typeface.SANS_SERIF
            medium = Typeface.SANS_SERIF
            semiBold = Typeface.DEFAULT_BOLD
            bold = Typeface.DEFAULT_BOLD
        }
    }
}
