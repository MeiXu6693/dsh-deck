package com.meixu6693.dshdeck.voice

import com.meixu6693.dshdeck.R
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class WakeReplyBankTest {
    private val stella = listOf(R.raw.wake_stella_hello, R.raw.wake_frog,
        R.raw.wake_stella_listening, R.raw.wake_stella_here)
    private val tide = listOf(R.raw.wake_tide_hello, R.raw.wake_frog,
        R.raw.wake_tide_listening, R.raw.wake_tide_here)
    private fun phrase(clip: Int) = maxOf(stella.indexOf(clip), tide.indexOf(clip))

    @Test fun fixedVoicesShuffleEveryLineOnceWithNoRepeatAtTheBoundary() {
        for ((id, clips) in listOf("stella" to stella, "tide" to tide)) {
            val bank = WakeReplyBank(Random(403))
            val rounds = List(500) { List(4) { bank.next(id) } }
            assertEquals(4, clips.distinct().size)
            assertEquals(24, rounds.distinct().size)
            assertFalse(rounds.any { it.toSet() != clips.toSet() })
            assertFalse(rounds.flatten().zipWithNext().any { (a, b) -> a == b })
        }
    }

    @Test fun randomUsesBothVoicesAndAllFourPhrasesEveryRound() {
        val bank = WakeReplyBank(Random(7))
        val draws = List(2000) { bank.next("random") }
        assertEquals((stella + tide).toSet(), draws.toSet())
        val spoken = draws.filter { it != R.raw.wake_frog }
        assertEquals(1500, spoken.size)
        for (pair in spoken.chunked(2)) assertEquals(1, pair.count { it in tide })
        for (round in draws.chunked(4)) assertEquals(listOf(0, 1, 2, 3), round.map(::phrase).sorted())
        assertFalse(draws.map(::phrase).zipWithNext().any { (a, b) -> a == b })
    }

    @Test fun switchingVoicesKeepsTheCurrentPhraseOrder() {
        val bank = WakeReplyBank(Random(29))
        val ids = listOf("stella", "random", "tide")
        val draws = List(400) { phrase(bank.next(ids[it % ids.size])) }
        for (round in draws.chunked(4)) assertEquals(listOf(0, 1, 2, 3), round.sorted())
        assertFalse(draws.zipWithNext().any { (a, b) -> a == b })
    }

    @Test fun switchingPreviewsRestartsWithTheGreetingThenTheSingleCroak() {
        val bank = WakeReplyBank()
        assertEquals(stella.first(), bank.preview("stella"))
        assertEquals(tide, List(4) { bank.preview("tide") })
        assertEquals(tide.first(), bank.preview("tide"))
        assertEquals(stella, List(4) { bank.preview("stella") })
        val random = listOf(stella[0], tide[0], R.raw.wake_frog, stella[2], tide[2], stella[3], tide[3])
        assertEquals(random, List(7) { bank.preview("random") })
        assertEquals(stella.first(), bank.preview("random"))
    }

    @Test fun previewsNeverChangeTheRandomSequence() {
        val a = WakeReplyBank(Random(9))
        val b = WakeReplyBank(Random(9))
        repeat(100) {
            b.preview("random")
            b.preview("tide")
            assertEquals(a.next("random"), b.next("random"))
        }
    }
}
