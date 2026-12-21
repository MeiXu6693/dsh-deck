package com.meixu6693.dshdeck.webshell

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Typeface
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer
import kotlin.math.roundToInt
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Paint as AndroidPaint

/**
 * 官方首页那只「代码填充的像素鲸鱼」的原生复刻。
 *
 * 网页版（@deepseek-ai/dsh-client-ui-brand-official 的 home-whale）把 137 帧的雪碧图当遮罩，
 * 盖在一层代码文字上，于是鲸鱼看上去是「二维码」质感的方块拼出来的。这里照同一套做法画：
 * 文字层只渲染一次，每帧用 ALPHA_8 遮罩按 [BlendMode.DstIn] 裁一次，代价只有两次贴图。
 *
 * 素材：assets/splash/breach-atlas.webp（192×108 一格，12 列，137 帧，取自运行时包）。
 */
private const val ATLAS_ASSET = "splash/breach-atlas.webp"
private const val CELL_WIDTH = 192
private const val CELL_HEIGHT = 108
private const val COLUMNS = 12
private const val FRAME_COUNT = 137
private const val FRAME_MS = 1000L / 24
private const val LOOP_GAP_MS = 620L

/** 字号与场景宽度的比值：比网页版（7 / 720）大一档，手机上看才不像一层灰雾。 */
private const val LETTER_SIZE_RATIO = 11f / 720f

/**
 * 鲸鱼在雪碧图一格里有大量留白（网页版场景很宽，手机上看就偏小），
 * 放大后居中裁掉边缘，让它在竖屏上占满视觉中心。
 */
private const val SCENE_SCALE = 1.5f

/** 网页版 artwork.ts 里的 16 句代码；顺序与内容都是设计的一部分。 */
private val PHRASES = listOf(
    "// Everything is a plugin", "ctx.plugin(Agent)", "await agent.run()",
    "ctx.on(\"turn/end\", next)", "const tools = ctx.tools", "await session.append(event)",
    "return next()", "ctx.effect(() => dispose)", "const { skills } = ctx",
    "yield tool.result", "type Context = Harness", "MCP.connect()",
    "useSession()", "const workspace = cwd", "await runtime.start()", "// Creator Mode",
)

/** 鲸鱼遮罩：只留每帧的绿色通道当 alpha，其余丢掉，省掉整张彩图的常驻内存。 */
private class WhaleAtlas(val mask: ImageBitmap) {
    val frames: Int get() = FRAME_COUNT

    companion object {
        @Volatile
        private var cached: WhaleAtlas? = null

        /** 解码一次，之后整个进程复用；失败返回 null，启动页退化成纯文字。 */
        suspend fun load(context: Context): WhaleAtlas? = withContext(Dispatchers.IO) {
            cached ?: decode(context.applicationContext)?.also { cached = it }
        }

        private fun decode(context: Context): WhaleAtlas? = runCatching {
            val options = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }
            val sheet = context.assets.open(ATLAS_ASSET).use { BitmapFactory.decodeStream(it, null, options) }
                ?: return@runCatching null
            try {
                val width = sheet.width
                val height = sheet.height
                val neededRows = (FRAME_COUNT + COLUMNS - 1) / COLUMNS
                require(width >= CELL_WIDTH * COLUMNS && height >= CELL_HEIGHT * neededRows) {
                    "atlas is ${width}x${height}, expected at least ${CELL_WIDTH * COLUMNS}x${CELL_HEIGHT * neededRows}"
                }
                val argb = IntArray(width * height)
                sheet.getPixels(argb, 0, width, 0, 0, width, height)
                val alpha = ByteArray(width * height)
                for (index in argb.indices) {
                    // 绿色通道就是帧的透明度（红通道是圆的半径），见网页版 renderer.ts。
                    alpha[index] = ((argb[index] ushr 8) and 0xFF).toByte()
                }
                WhaleAtlas(alphaMask(width, height, alpha).asImageBitmap())
            } finally {
                sheet.recycle()
            }
        }.getOrNull()
    }
}

/** ALPHA_8 最省内存；个别设备不支持从缓冲复制时退回 ARGB_8888。 */
private fun alphaMask(width: Int, height: Int, alpha: ByteArray): Bitmap = runCatching {
    Bitmap.createBitmap(width, height, Bitmap.Config.ALPHA_8).also {
        it.copyPixelsFromBuffer(ByteBuffer.wrap(alpha))
    }
}.getOrElse {
    val argb = IntArray(width * height) { index ->
        val a = alpha[index].toInt() and 0xFF
        (a shl 24) or 0x00FFFFFF
    }
    Bitmap.createBitmap(argb, width, height, Bitmap.Config.ARGB_8888)
}

/** 和网页版一样的确定性伪随机，保证每次启动的文字排布一致。 */
private class Lcg(seed: Long) {
    private var state = seed
    fun next(): Float {
        state = (state * 1664525L + 1013904223L) and 0xFFFFFFFFL
        return state.toFloat() / 4_294_967_296f
    }
}

/** 把代码短语按网格铺满画布；只在尺寸或颜色变化时重算一次。 */
private fun renderLettering(width: Int, height: Int, color: Color, density: Float): ImageBitmap {
    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    val canvas = AndroidCanvas(bitmap)
    val paint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
        this.color = color.toArgb()
        typeface = Typeface.MONOSPACE
        textSize = (width * LETTER_SIZE_RATIO).coerceIn(5f * density, 15f * density)
        textAlign = AndroidPaint.Align.LEFT
    }
    val random = Lcg(0x9E3779B9L)
    val lineHeight = paint.textSize * 1.2f
    var baseline = paint.textSize
    while (baseline < height + paint.textSize) {
        var x = -random.next() * paint.textSize * 10f
        while (x < width) {
            val phrase = PHRASES[(random.next() * PHRASES.size).toInt().coerceIn(0, PHRASES.lastIndex)]
            val room = paint.measureText(phrase)
            paint.alpha = ((0.65f + random.next() * 0.35f) * 255f).toInt().coerceIn(0, 255)
            canvas.drawText(phrase, x, baseline, paint)
            x += room + paint.textSize * (0.35f + random.next() * 0.65f)
        }
        baseline += lineHeight
    }
    paint.alpha = 255
    return bitmap.asImageBitmap()
}

/**
 * 画一只会跳的像素鲸鱼：137 帧循环，一轮 5.7 秒，轮与轮之间停一下。
 *
 * [reduceMotion] 为真（系统关了动画）时只画第一帧，不跑帧循环。
 * 解码失败、尺寸还没量出来时什么都不画，启动页照常显示文字和进度条。
 */
@Composable
internal fun PixelWhale(
    modifier: Modifier = Modifier,
    color: Color,
    reduceMotion: Boolean,
) {
    val context = LocalContext.current
    val density = LocalDensity.current.density
    var atlas by remember { mutableStateOf<WhaleAtlas?>(null) }
    var boxSize by remember { mutableStateOf(IntSize.Zero) }
    var frame by remember { mutableIntStateOf(0) }

    LaunchedEffect(Unit) { atlas = WhaleAtlas.load(context) }

    val scene = remember(boxSize) {
        IntSize(
            (boxSize.width * SCENE_SCALE).toInt().coerceAtLeast(1),
            (boxSize.height * SCENE_SCALE).toInt().coerceAtLeast(1),
        )
    }
    val lettering = remember(scene, color) {
        if (boxSize.width <= 0 || boxSize.height <= 0) {
            null
        } else {
            runCatching { renderLettering(scene.width, scene.height, color, density) }.getOrNull()
        }
    }

    LaunchedEffect(atlas, reduceMotion) {
        val loaded = atlas ?: return@LaunchedEffect
        if (reduceMotion) {
            frame = 0
            return@LaunchedEffect
        }
        var index = 0
        while (true) {
            delay(FRAME_MS)
            index += 1
            if (index >= loaded.frames) {
                index = 0
                frame = 0
                delay(LOOP_GAP_MS)
            } else {
                frame = index
            }
        }
    }

    Canvas(modifier.onSizeChanged { boxSize = it }) {
        val mask = atlas?.mask ?: return@Canvas
        val letters = lettering ?: return@Canvas
        if (size.width <= 0f || size.height <= 0f) return@Canvas
        val column = frame % COLUMNS
        val row = frame / COLUMNS
        // 放大后居中对齐：留白被裁掉，鲸鱼本体落在画布中央。
        val offset = IntOffset(
            -((scene.width - size.width) / 2f).roundToInt(),
            -((scene.height - size.height) / 2f).roundToInt(),
        )
        drawIntoCanvas { canvas ->
            canvas.saveLayer(Rect(0f, 0f, size.width, size.height), Paint())
            drawImage(letters, dstOffset = offset, dstSize = scene)
            drawImage(
                image = mask,
                srcOffset = IntOffset(column * CELL_WIDTH, row * CELL_HEIGHT),
                srcSize = IntSize(CELL_WIDTH, CELL_HEIGHT),
                dstOffset = offset,
                dstSize = scene,
                blendMode = BlendMode.DstIn,
                filterQuality = FilterQuality.None,
            )
            canvas.restore()
        }
    }
}