package com.meixu6693.dshdeck.webshell

import kotlin.math.roundToInt

/** 手机预览浮窗的宽高(像素)。 */
data class PopupSize(val width: Int, val height: Int)

/**
 * 预览浮窗的尺寸:小窗固定一条窄的,展开后占屏宽 [EXPANDED_WIDTH_SHARE],再按画面宽高比收进可用区域。
 * 纯函数,不碰 Android 类;横竖屏都由「先按宽度、放不下按高度反算」这一条规则覆盖,不写两套。
 */
object PopupSizing {
    /** 小窗宽(dp);高度按画面比例。 */
    const val SMALL_WIDTH_DP = 96

    /** 展开后占屏幕宽度的比例:黄金分割(1/φ ≈ 0.618)。 */
    const val EXPANDED_WIDTH_SHARE = 0.618f

    /** 展开时四周至少留出的边距(dp)。 */
    const val EXPANDED_MARGIN_DP = 16

    /** 展开后允许的缩放范围(和薄荷小窗一致)。 */
    const val MIN_SCALE = 0.65f
    const val MAX_SCALE = 1.8f

    /** 把用户给的缩放收进允许范围;不是数就当成 1。 */
    fun scale(value: Float): Float = if (value.isFinite()) value.coerceIn(MIN_SCALE, MAX_SCALE) else 1f

    /** 小窗:宽度固定,高度跟着画面比例。 */
    fun small(frameWidth: Int, frameHeight: Int, density: Float): PopupSize {
        val w = (SMALL_WIDTH_DP * density).roundToInt().coerceAtLeast(1)
        return PopupSize(w, scaled(frameWidth, frameHeight, w))
    }

    /**
     * 展开:宽取屏幕宽的 0.618(黄金分割),高按画面比例;放不下时按可用高度反算宽度(竖屏、竖画面自动收窄)。
     * [screenWidth]/[screenHeight] 与四条 [inset] 都来自无障碍浮层自己的可用区域。
     */
    fun expanded(
        frameWidth: Int,
        frameHeight: Int,
        screenWidth: Int,
        screenHeight: Int,
        density: Float,
        insetLeft: Int = 0,
        insetTop: Int = 0,
        insetRight: Int = 0,
        insetBottom: Int = 0,
        zoom: Float = 1f,
    ): PopupSize {
        val margin = (EXPANDED_MARGIN_DP * density).roundToInt()
        val availW = (screenWidth - insetLeft - insetRight - 2 * margin).coerceAtLeast(1)
        val availH = (screenHeight - insetTop - insetBottom - 2 * margin).coerceAtLeast(1)
        val wanted = (screenWidth * EXPANDED_WIDTH_SHARE * scale(zoom)).roundToInt().coerceIn(1, availW)
        var w = wanted
        var h = scaled(frameWidth, frameHeight, w)
        if (h > availH) {
            h = availH
            w = (h.toFloat() * frameWidth.coerceAtLeast(1) / frameHeight.coerceAtLeast(1)).roundToInt().coerceIn(1, availW)
        }
        return PopupSize(w, h)
    }

    private fun scaled(frameWidth: Int, frameHeight: Int, width: Int): Int =
        (width.toFloat() * frameHeight.coerceAtLeast(1) / frameWidth.coerceAtLeast(1)).roundToInt().coerceAtLeast(1)
}
