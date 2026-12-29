package com.meixu6693.dshdeck.chat.ui

import kotlin.math.max

/** 长按菜单摆在哪:抬起的那一行的顶边(可能为了放下菜单挪过)、菜单的顶边、菜单是不是在那一行上面。 */
internal data class MenuPlacement(val rowTop: Float, val menuTop: Float, val above: Boolean)

/**
 * 长按菜单的位置。[top]、[bottom] 是能放东西的上下边(去掉状态栏、导航栏、键盘)。
 * 那一行先挪进这个范围;下面放得下菜单就放下面,不然上面放得下就放上面;两边都放不下(键盘占了大半屏)时把那一行往上挪,
 * 菜单接在它下面,还不够就让那一行顶到最上面。
 */
internal fun placeMenu(rowTop: Float, rowHeight: Float, menuHeight: Float, gap: Float, top: Float, bottom: Float): MenuPlacement {
    val row = rowTop.coerceIn(top, max(top, bottom - rowHeight))
    if (row + rowHeight + gap + menuHeight <= bottom) return MenuPlacement(row, row + rowHeight + gap, above = false)
    if (row - gap - menuHeight >= top) return MenuPlacement(row, row - gap - menuHeight, above = true)
    val moved = max(top, bottom - menuHeight - gap - rowHeight)
    return MenuPlacement(moved, moved + rowHeight + gap, above = false)
}
