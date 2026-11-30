package com.meixu6693.dshdeck.core.device.guest

import com.meixu6693.dshdeck.core.device.guest.GuestProtocol.receive
import com.meixu6693.dshdeck.core.device.guest.GuestProtocol.send
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.EOFException
import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertFalse

class GuestProtocolTest {
    @Test
    fun `frames preserve Unicode and keep commands separate`() {
        val out = ByteArrayOutputStream()
        val writer = GuestProtocol.Channel(ByteArrayInputStream(byteArrayOf()), out)
        val type = GuestCommand(GuestOperation.Type, "run", "screen", "@e1", "核对来宾输入")
        val back = GuestCommand(GuestOperation.Back, "run", "next-screen")
        writer.send(type)
        writer.send(back)
        val reader = GuestProtocol.Channel(ByteArrayInputStream(out.toByteArray()), ByteArrayOutputStream())
        assertEquals(type, reader.receive<GuestCommand>())
        assertEquals(back, reader.receive<GuestCommand>())
        assertThrows(EOFException::class.java) { reader.read() }
    }

    @Test
    fun `oversize and truncated wire frames fail closed`() {
        fun integerFrame(length: Int) = ByteArrayOutputStream().also { DataOutputStream(it).writeInt(length) }.toByteArray()
        val out = ByteArrayOutputStream()
        assertThrows(IllegalArgumentException::class.java) {
            GuestProtocol.Channel(ByteArrayInputStream(integerFrame(Int.MAX_VALUE)), out).read()
        }
        assertThrows(EOFException::class.java) {
            GuestProtocol.Channel(ByteArrayInputStream(integerFrame(1)), out).read()
        }
        assertFalse(GuestProtocol.constantEquals("paired", "wrong"))
    }
}
