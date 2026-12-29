package com.meixu6693.dshdeck.chat.ui

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.meixu6693.dshdeck.ui.theme.DeckShapes
import com.meixu6693.dshdeck.ui.theme.DeckType

/** 竖线的位置(从左边算起);步骤点、转圈的中心都在这条线上。 */
internal val StepRail = 8.dp

/** 输入栏外壳的左右留白。 */
internal val ComposerInset = 12.dp

internal val FileTileShape = DeckShapes.Tile
internal val BubbleText = DeckType.Body.copy(fontSize = 15.sp)
/** Deck 回答的正文:左对齐(两端对齐会把字撑开)、行高约 1.55 倍(段内紧凑,段与段靠段距拉开)、字距略松。 */
internal val AnswerText = DeckType.Body.copy(fontSize = 15.sp, lineHeight = 23.5.sp, letterSpacing = 0.2.sp, textAlign = TextAlign.Start)
internal val NowText = DeckType.Value
internal val ClockText = DeckType.Hint.copy(fontFeatureSettings = "tnum")
internal val StepText = DeckType.Caption
internal val StepCurrentText = DeckType.Caption.copy(fontWeight = FontWeight.Medium)
/** 插话收成的小字:14sp,比正文淡一点点。 */
internal val SupplementText = TextStyle(fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Normal)
/** 干活中插话的右侧胶囊:比用户气泡小一圈,右下尾角。 */
internal val SteerPillShape = RoundedCornerShape(14.dp, 14.dp, 5.dp, 14.dp)
internal val NoteText = DeckType.Hint
internal val DoneText = DeckType.Caption
internal val NeedTitle = DeckType.Value.copy(fontWeight = FontWeight.SemiBold)
internal val CardBody = DeckType.Body
internal val FileName = DeckType.Body.copy(fontWeight = FontWeight.Medium)
internal val FileMeta = DeckType.Hint
