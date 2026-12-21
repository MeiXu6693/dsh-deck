package com.meixu6693.dshdeck.core.device.guest

import com.meixu6693.dshdeck.core.screen.uistate.ScreenSnapshot
import com.meixu6693.dshdeck.core.screen.uistate.UiElement
import com.meixu6693.dshdeck.core.screen.uistate.UiWindowTree
import com.meixu6693.dshdeck.core.screen.uistate.Verification
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Wire format shared by the Android host and the guest copy of Deck. */
object GuestProtocol {
    const val VERSION = 1
    @PublishedApi
    internal val json = Json { ignoreUnknownKeys = true }
    private const val MAX_FRAME = 8 * 1024 * 1024

    class Channel(input: InputStream, output: OutputStream) {
        private val input = DataInputStream(input.buffered())
        private val output = DataOutputStream(output.buffered())

        fun read(): String {
            val length = input.readInt()
            require(length in 1..MAX_FRAME)
            val bytes = ByteArray(length)
            input.readFully(bytes)
            return bytes.decodeToString(throwOnInvalidSequence = true)
        }

        fun write(value: String) {
            val bytes = value.encodeToByteArray()
            require(bytes.size in 1..MAX_FRAME)
            output.writeInt(bytes.size)
            output.write(bytes)
            output.flush()
        }
    }

    inline fun <reified T> Channel.receive(): T = decode(read())
    inline fun <reified T> Channel.send(value: T) = write(encode(value))

    @PublishedApi
    internal inline fun <reified T> encode(value: T): String = json.encodeToString(value)

    @PublishedApi
    internal inline fun <reified T> decode(value: String): T = json.decodeFromString(value)

    fun constantEquals(expected: String, actual: String): Boolean =
        MessageDigest.isEqual(expected.encodeToByteArray(), actual.encodeToByteArray())
}

@Serializable
data class GuestHello(val version: Int, val secret: String, val instance: String, val generation: String)

@Serializable
data class GuestWelcome(val accepted: Boolean)

@Serializable
enum class GuestOperation {
    Probe, Snapshot, Peek, Screenshot, Apps, Tap, DoubleTap, Type, Clear, Scroll, Swipe, Back, Open, HandOver, HandBack,
}

@Serializable
data class GuestCommand(
    val operation: GuestOperation,
    val lease: String? = null,
    val snapshot: String? = null,
    val ref: String? = null,
    val text: String? = null,
    val coordinates: List<Int> = emptyList(),
    val durationMs: Long = 0,
    val down: Boolean = true,
    /** The foreground package observed by the host guard for the next action. */
    val expectedPackage: String? = null,
)

@Serializable
data class GuestApp(val packageName: String, val label: String)

@Serializable
data class GuestReply(
    val error: String? = null,
    val screen: GuestObservation? = null,
    val image: String? = null,
    val apps: List<GuestApp> = emptyList(),
    val status: Verification? = null,
    val secret: Boolean = false,
)

@Serializable
data class GuestObservation(
    val id: String,
    val packageName: String?,
    val elements: List<UiElement>,
    val windows: List<UiWindowTree>,
    val width: Int,
    val height: Int,
    val hasWindow: Boolean,
    val protected: Boolean,
) {
    fun snapshot(): ScreenSnapshot = ScreenSnapshot(
        id, packageName, elements, width, height, protected = protected, hasWindow = hasWindow, windows = windows,
    )
}
