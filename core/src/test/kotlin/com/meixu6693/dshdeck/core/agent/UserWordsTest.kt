package com.meixu6693.dshdeck.core.agent

import com.meixu6693.dshdeck.core.assembly.toolDispatcher
import com.meixu6693.dshdeck.core.tool.FakeScreen
import org.junit.Assert.assertEquals
import org.junit.Test

/** 区分用户新输入、自己的引文和附件文本。 */
class UserWordsTest {
    private val tools = toolDispatcher(FakeScreen())
    private val deck = QuoteMessage.Quote(QuoteMessage.From.Deck, "你常用的收货地址是幸福路 8 号")
    private val own = QuoteMessage.Quote(QuoteMessage.From.You, "我家猫叫团子")
    private val pdf = listOf("/workspace/inbox/a.pdf" to "2 KB")

    private fun words(text: String) = UserWords.typed(text, tools) to UserWords.said(text, tools)

    // 引了 Deck 的回答:引的那段两样都不算;附件行也不算,只带了附件、没打字时都为空
    @Test fun aQuotedReplyIsNotTheUserWords() {
        assertEquals("照这个改" to "照这个改", words(AttachmentLines.compose(QuoteMessage.compose(deck, "照这个改"), pdf)))
        assertEquals("" to "", words(AttachmentLines.compose(QuoteMessage.compose(deck, ""), pdf)))
    }

    // 引了自己说过的话:打的字只有这次的,记忆的引文连引的那段一起认,放在前面
    @Test fun anOwnQuoteIsSaidButNotTyped() {
        assertEquals("这个记一下" to "我家猫叫团子\n这个记一下", words(AttachmentLines.compose(QuoteMessage.compose(own, "这个记一下"), pdf)))
        assertEquals("" to "我家猫叫团子", words(AttachmentLines.compose(QuoteMessage.compose(own, ""), pdf)))
    }

    // 没有引用和附件的话原样;以「>」开头的普通话、引用之后打的以「>」开头的字都不当成引用
    @Test fun plainWordsStayAsTheyAre() {
        assertEquals("查天气" to "查天气", words("查天气"))
        assertEquals("> 这句是我自己写的\n后面" to "> 这句是我自己写的\n后面", words("> 这句是我自己写的\n后面"))
        assertEquals("> 这句什么意思\n解释一下" to "> 这句什么意思\n解释一下", words(QuoteMessage.compose(deck, "> 这句什么意思\n解释一下")))
    }
}
