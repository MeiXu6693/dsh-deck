package com.meixu6693.dshdeck.chat.ui

import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.meixu6693.dshdeck.ui.theme.DeckType
import com.meixu6693.dshdeck.ui.theme.DeckShapes

internal val DrawerWidth = 360.dp

internal val NavShape = DeckShapes.Chip
internal val SectionText = DeckType.Hint.copy(fontWeight = FontWeight.Medium)
// 标题用常规字重,一列看下来不发黑;只有当前对话加粗
internal val ConversationTitle = DeckType.Body.copy(fontSize = 15.sp, letterSpacing = 0.1.sp)
internal val ConversationTitleCurrent = ConversationTitle.copy(fontWeight = FontWeight.Medium)
internal val ConversationTime = DeckType.Hint.copy(fontSize = 11.5.sp)
internal val ConversationTag = DeckType.Micro.copy(fontWeight = FontWeight.Medium)
