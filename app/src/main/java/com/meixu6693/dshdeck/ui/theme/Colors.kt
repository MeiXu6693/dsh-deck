package com.meixu6693.dshdeck.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import com.meixu6693.dshdeck.settings.ThemeAccent

/**
 * 界面用到的全部颜色。页面一律从 [DeckTheme.colors] 取,不写死色值。
 * 颜色角色对应 DSH Web 的 design-platform.css。主操作用品牌黑白，链接与焦点用强调色。
 */
@Immutable
class DeckColors(
    /** 页面背景。 */
    val bg: Color,
    /** 卡片、分组。 */
    val surface: Color,
    /** 浅填充:次按钮、分段控件底、代码块底。 */
    val fill: Color,
    /** 文字三级:正文、次要、辅助。 */
    val ink: Color,
    val ink2: Color,
    val ink3: Color,
    /** 正文与辅助之间:比正文淡一点点的字(插话收成小字后用它)。 */
    val inkSoft: Color,
    /** 分隔线。 */
    val hair: Color,
    /** 卡片描边。 */
    val edge: Color,
    val accent: Color,
    val accentSoft: Color,
    /** 强调色上的文字和图标。 */
    val onAccent: Color,
    val ok: Color,
    val okSoft: Color,
    /** 「需要你」:[warn] 用于文字,[warnSolid] 用于圆点、描边。 */
    val warn: Color,
    val warnSolid: Color,
    val warnSoft: Color,
    val bad: Color,
    val badSoft: Color,
    /** 图标块的底。 */
    val neutralSoft: Color,
    /** Deck 回答的底:比页面背景深一点点的灰,和用户的蓝色气泡区分开。 */
    val answer: Color,
    /** DSH 三级描边、关着的开关。 */
    val greySoft: Color,
    /** 悬浮玻璃(输入栏、浮在内容上的按钮)的底和描边。 */
    val glass: Color,
    val glassEdge: Color,
    /** 普通分组不投影，仅保留描边。 */
    val cardShadow: Color,
    /** 悬浮元素的阴影。 */
    val floatShadow: Color,
    /** 开关的圆钮。 */
    val thumb: Color,
    /**
     * 图表里分类的颜色(例如每家服务商一种),按固定的先后取;超出的归到 [seriesOther]。
     * 只给图形上色,文字一律用 ink 三级。
     */
    val series: List<Color>,
    val seriesOther: Color,
    /** 图表的网格线。 */
    val grid: Color,
    val isDark: Boolean,
) {
    // DSH 的品牌色与一级文字相同，按钮前景在深色模式下仍使用品牌黑。
    val onBrand: Color get() = if (isDark) LightColors.ink else Color.White
    val input: Color get() = if (isDark) Color(0xFF232324) else Color.White
    val selector: Color get() = if (isDark) Color(0xFF353638) else Color(0xFFF5F6F7)
    val mask: Color get() = Color.Black.copy(alpha = if (isDark) .5f else .24f)

    /** 换一种强调色,其余不变;淡底的透明度和原来一样(浅色 10%、深色 16%)。 */
    fun withAccent(accent: Color, onAccent: Color) = DeckColors(
        bg = bg, surface = surface, fill = fill, ink = ink, ink2 = ink2, ink3 = ink3, inkSoft = inkSoft, hair = hair, edge = edge,
        accent = accent, accentSoft = accent.copy(alpha = if (isDark) 0x29 / 255f else 0x1A / 255f), onAccent = onAccent,
        ok = ok, okSoft = okSoft, warn = warn, warnSolid = warnSolid, warnSoft = warnSoft, bad = bad, badSoft = badSoft,
        neutralSoft = neutralSoft, answer = answer, greySoft = greySoft, glass = glass, glassEdge = glassEdge,
        cardShadow = cardShadow, floatShadow = floatShadow, thumb = thumb, series = series, seriesOther = seriesOther,
        grid = grid, isDark = isDark,
    )

    /**
     * 聊天页用的颜色:浅色下页面是纯白,Deck 的回答是浅灰实色气泡,用户气泡是实色淡强调色;
     * 深色下回答是比页面亮一级的实色。实色不叠透明黑,避免发灰发脏。
     */
    fun forChat(): DeckColors {
        val page = if (isDark) bg else surface
        return DeckColors(
            bg = page, surface = surface, fill = fill, ink = ink, ink2 = ink2, ink3 = ink3, inkSoft = inkSoft, hair = hair, edge = edge,
            accent = accent, accentSoft = accentSoft, onAccent = onAccent,
            ok = ok, okSoft = okSoft, warn = warn, warnSolid = warnSolid, warnSoft = warnSoft, bad = bad, badSoft = badSoft,
            neutralSoft = neutralSoft, answer = selector, greySoft = greySoft,
            glass = if (isDark) glass else Color(0xF5FFFFFF), glassEdge = glassEdge,
            cardShadow = cardShadow, floatShadow = floatShadow, thumb = thumb, series = series, seriesOther = seriesOther,
            grid = grid, isDark = isDark,
        )
    }

    /** 简约列表与普通设置页使用同一套 DSH 表面和描边。 */
    fun forPlainList(): DeckColors = this

    /** 用户气泡的底:淡强调色压成实色。 */
    val userBubble: Color
        get() = accent.copy(alpha = if (isDark) 0.24f else 0.09f).compositeOver(if (isDark) bg else surface)
}

val LightColors = DeckColors(
    bg = Color(0xFFFFFFFF),
    surface = Color(0xFFFFFFFF),
    fill = Color(0x0F263148),
    ink = Color(0xFF0F1115),
    ink2 = Color(0xFF61666B),
    ink3 = Color(0xFF81858C),
    inkSoft = Color(0xFF43454A),
    hair = Color(0x1A000000),
    edge = Color(0x29000000),
    accent = Color(0xFF4176E6),
    accentSoft = Color(0x1A4176E6),
    onAccent = Color(0xFFFFFFFF),
    ok = Color(0xFF1F9D55),
    okSoft = Color(0x1F1F9D55),
    warn = Color(0xFFB86E00),
    warnSolid = Color(0xFFF59E0B),
    warnSoft = Color(0x1FFF9F0A),
    bad = Color(0xFFEC1313),
    badSoft = Color(0x1AEC1313),
    neutralSoft = Color(0x0F263148),
    answer = Color(0x09000000),
    greySoft = Color(0x1F000000),
    glass = Color(0xB8FFFFFF),
    glassEdge = Color(0x0F000000),
    cardShadow = Color.Transparent,
    floatShadow = Color(0xFF000000),
    thumb = Color(0xFFFFFFFF),
    series = listOf(Color(0xFF2A78D6), Color(0xFFEB6834), Color(0xFF1BAF7A)),
    seriesOther = Color(0xFFB4B5BC),
    grid = Color(0x0F000000),
    isDark = false,
)

val DarkColors = DeckColors(
    bg = Color(0xFF151517),
    surface = Color(0xFF2C2C2E),
    fill = Color(0x14FFFFFF),
    ink = Color(0xFFF9FAFB),
    ink2 = Color(0xFFCFD3D6),
    ink3 = Color(0xFFADB2B8),
    inkSoft = Color(0xFFEBEEF2),
    hair = Color(0x1FFFFFFF),
    edge = Color(0x33FFFFFF),
    accent = Color(0xFF7AAAFF),
    accentSoft = Color(0x297AAAFF),
    onAccent = Color(0xFFFFFFFF),
    ok = Color(0xFF3CCF7A),
    okSoft = Color(0x243CCF7A),
    warn = Color(0xFFFFB340),
    warnSolid = Color(0xFFF59E0B),
    warnSoft = Color(0x29FF9F0A),
    bad = Color(0xFFF25A5A),
    badSoft = Color(0x24F25A5A),
    neutralSoft = Color(0x12FFFFFF),
    answer = Color(0x0DFFFFFF),
    greySoft = Color(0x29FFFFFF),
    glass = Color(0xB82C2C2E),
    glassEdge = Color(0x14FFFFFF),
    cardShadow = Color.Transparent,
    floatShadow = Color(0xFF000000),
    thumb = Color(0xFFADB2B8),
    series = listOf(Color(0xFF3987E5), Color(0xFFD95926), Color(0xFF199E70)),
    seriesOther = Color(0xFF5A5B62),
    grid = Color(0x12FFFFFF),
    isDark = true,
)

/** 按深浅色和强调色取整套颜色。蓝色就是 [LightColors] / [DarkColors] 本身;别的颜色只换强调色那三项。 */
fun palette(dark: Boolean, accent: ThemeAccent): DeckColors {
    val base = if (dark) DarkColors else LightColors
    if (accent == ThemeAccent.Blue) return base
    val (color, on) = accentTone(accent, dark)
    return base.withAccent(color, on)
}

/**
 * 强调色在浅色 / 深色下的取值,和它上面的文字、图标色。
 * 文字的对比度不低于默认蓝色,和页面背景的对比度不低于 3:1(见 `AccentPaletteTest`)。
 */
fun accentTone(accent: ThemeAccent, dark: Boolean): Pair<Color, Color> = when (accent) {
    ThemeAccent.Blue -> (if (dark) DarkColors else LightColors).let { it.accent to it.onAccent }
    ThemeAccent.Indigo -> Color(if (dark) 0xFF7D7AFF else 0xFF5856D6) to Color.White
    ThemeAccent.Purple -> Color(if (dark) 0xFFBF5AF2 else 0xFF9B3FD9) to Color.White
    ThemeAccent.Pink -> Color(if (dark) 0xFFFF4F80 else 0xFFE0306A) to Color.White
    ThemeAccent.Teal -> Color(if (dark) 0xFF1E9E97 else 0xFF07817C) to Color.White
    // 深色下的石墨是浅灰,上面配深色字
    ThemeAccent.Graphite -> if (dark) Color(0xFFE5E5EA) to Color(0xFF0F1115) else Color(0xFF3A3A3C) to Color.White
}

/** 没有包在 [DeckTheme] 里时(比如界面测试)按浅色。 */
val LocalDeckColors = staticCompositionLocalOf { LightColors }
