package com.meixu6693.dshdeck.task

import com.meixu6693.dshdeck.core.action.ActionExecutor
import com.meixu6693.dshdeck.core.action.ActionRecorder
import com.meixu6693.dshdeck.core.action.Origin
import com.meixu6693.dshdeck.core.action.execution
import com.meixu6693.dshdeck.core.assembly.toolDispatcher
import com.meixu6693.dshdeck.core.cap.transcribe.TranscribePort
import com.meixu6693.dshdeck.core.cap.transcribe.Transcript
import com.meixu6693.dshdeck.core.safety.guard.OperationGuards
import com.meixu6693.dshdeck.core.model.Part
import com.meixu6693.dshdeck.core.run.record.RunSink
import com.meixu6693.dshdeck.core.run.RunOrigin
import com.meixu6693.dshdeck.core.tool.ToolDispatcher
import com.meixu6693.dshdeck.core.screen.uistate.ActionResult
import com.meixu6693.dshdeck.core.screen.uistate.ScreenPort
import com.meixu6693.dshdeck.core.screen.uistate.ScreenSnapshot
import com.meixu6693.dshdeck.settings.Provider
import com.meixu6693.dshdeck.voice.SpeechChoice
import com.meixu6693.dshdeck.voice.model.FakeVoiceProviderAccountSource
import com.meixu6693.dshdeck.voice.model.MemoryVoiceCatalogBackend
import com.meixu6693.dshdeck.voice.model.SttBinding
import com.meixu6693.dshdeck.voice.model.SttProtocol
import com.meixu6693.dshdeck.voice.model.SttSelectionController
import com.meixu6693.dshdeck.voice.model.VoiceAccount
import com.meixu6693.dshdeck.voice.model.VoiceCapability
import com.meixu6693.dshdeck.voice.model.VoiceCatalogStore
import com.meixu6693.dshdeck.voice.model.VoiceCredentials
import com.meixu6693.dshdeck.voice.model.VoiceModel
import com.meixu6693.dshdeck.voice.model.VoiceModelRef
import com.meixu6693.dshdeck.voice.model.VoiceOwnedAccountSource
import com.meixu6693.dshdeck.voice.model.VoiceProviderAccountSource
import com.meixu6693.dshdeck.voice.model.VoiceService
import com.meixu6693.dshdeck.voice.model.voiceTestEnvironment
import com.meixu6693.dshdeck.voice.model.voiceTestProvider
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TaskRunTranscribeTest {
    private object UnusedTranscribePort : TranscribePort {
        override suspend fun transcribe(path: String, language: String?) = Transcript("unused")
    }

    private class RecordingTranscribePort : TranscribePort {
        var calls = 0
            private set

        override suspend fun transcribe(path: String, language: String?): Transcript {
            calls++
            return Transcript("transcribed", language)
        }
    }

    private class EmptyScreen : ScreenPort {
        override suspend fun snapshot() = ScreenSnapshot("snapshot", "test", emptyList(), 1080, 2400)
        override suspend fun peek() = snapshot()
        override suspend fun screenshotPng(): ByteArray? = null
        override suspend fun tapRef(ref: String, snapshotId: String) = ActionResult.Ok()
        override suspend fun tapXY(x: Int, y: Int) = ActionResult.Ok()
        override suspend fun typeText(ref: String?, snapshotId: String?, text: String) = ActionResult.Ok()
        override suspend fun clearText(ref: String?, snapshotId: String?) = ActionResult.Ok()
        override suspend fun scroll(ref: String?, snapshotId: String?, down: Boolean) = ActionResult.Ok()
        override suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long) = ActionResult.Ok()
        override suspend fun back() = ActionResult.Ok()
        override suspend fun pressKey(keyCode: Int) = ActionResult.Ok()
        override suspend fun openApp(packageName: String, cold: Boolean) = ActionResult.Ok()
        override suspend fun waitStable(timeoutMs: Long) = true
        override suspend fun listApps() = emptyList<Pair<String, String>>()
    }

    private data class Fixture(
        val backend: MemoryVoiceCatalogBackend,
        val catalog: VoiceCatalogStore,
        val batchRef: VoiceModelRef,
        val streamingRef: VoiceModelRef,
        val provider: Provider,
    )

    private fun fixture(account: VoiceAccount = VoiceAccount.ExistingProvider("p1")): Fixture {
        val provider = voiceTestProvider()
        val backend = MemoryVoiceCatalogBackend()
        val catalog = VoiceCatalogStore(backend, migrated = true)
        catalog.upsertService(VoiceService("batch-service", "Batch", account))
        catalog.upsertModel(VoiceModel(
            "batch-service", "batch", "Batch",
            stt = SttBinding(SttProtocol.AudioTranscriptions),
        ))
        catalog.upsertService(VoiceService("stream-service", "Stream", VoiceAccount.None))
        catalog.upsertModel(VoiceModel(
            "stream-service", "stream", "Stream",
            stt = SttBinding(SttProtocol.FunAsrStreaming, endpoint = "ws://localhost:10095"),
        ))
        return Fixture(
            backend,
            catalog,
            VoiceModelRef("batch-service", "batch", VoiceCapability.STT),
            VoiceModelRef("stream-service", "stream", VoiceCapability.STT),
            provider,
        )
    }

    private fun controller(
        fixture: Fixture,
        providers: VoiceProviderAccountSource = FakeVoiceProviderAccountSource(fixture.provider),
        owned: VoiceOwnedAccountSource? = null,
    ): SttSelectionController {
        val environment = if (owned == null) {
            voiceTestEnvironment(fixture.catalog, providers)
        } else {
            voiceTestEnvironment(fixture.catalog, providers, owned)
        }
        return environment.stt
    }

    private fun phoneTools(
        stt: SttSelectionController,
        port: TranscribePort = UnusedTranscribePort,
    ): ToolDispatcher = toolDispatcher(
        EmptyScreen(),
        transcribeProvider = {
            taskTranscribePort(
                RunOrigin.Ui,
                stt,
                legacyPort = { null },
                migratedPort = { port },
            )
        },
    )

    private fun ToolDispatcher.offersTranscription() = definitions().any { it.name == "audio_transcribe" }

    @Test fun `assembled phone runtime refreshes transcription definitions and execution`() = runTest {
        val fixture = fixture()
        val stt = controller(fixture)
        val port = RecordingTranscribePort()
        stt.select(SpeechChoice.Auto)
        val tools = phoneTools(stt, port)
        val executor = ActionExecutor(
            tools,
            OperationGuards(),
            null,
            gate = {},
            recorder = ActionRecorder(RunSink.NONE),
            autonomous = true,
        )
        var step = 0
        suspend fun transcribe() = executor.run(
            Part.ToolCall("transcribe-${++step}", "audio_transcribe", """{"path":"/workspace/audio.wav"}"""),
            Origin.Model(step),
        ).execution().content

        assertFalse(tools.offersTranscription())
        stt.select(fixture.batchRef)
        assertTrue(tools.offersTranscription())
        assertEquals("transcribed", transcribe()["text"]?.jsonPrimitive?.content)
        assertEquals(1, port.calls)

        stt.select(SpeechChoice.System)
        assertFalse(tools.offersTranscription())
        assertEquals("unknown_tool", transcribe()["error"]?.jsonPrimitive?.content)
        assertEquals(1, port.calls)

        stt.select(fixture.batchRef)
        assertTrue(tools.offersTranscription())
        assertEquals("transcribed", transcribe()["text"]?.jsonPrimitive?.content)
        assertEquals(2, port.calls)

        stt.select(fixture.streamingRef)
        assertFalse(tools.offersTranscription())
        stt.select(fixture.batchRef)
        assertTrue(tools.offersTranscription())
        stt.select(SpeechChoice.Off)
        assertFalse(tools.offersTranscription())
        assertEquals("unknown_tool", transcribe()["error"]?.jsonPrimitive?.content)
        assertEquals(2, port.calls)

        stt.select(fixture.batchRef)
        assertTrue(tools.offersTranscription())
        assertEquals("transcribed", transcribe()["text"]?.jsonPrimitive?.content)
        assertEquals(3, port.calls)
    }

    @Test fun `legacy migration gate keeps the original port decision`() {
        val legacy = VoiceCatalogStore(MemoryVoiceCatalogBackend(), migrated = false)
        val stt = voiceTestEnvironment(legacy).stt
        var legacyCalls = 0
        var migratedCalls = 0

        val tools = toolDispatcher(
            EmptyScreen(),
            transcribe = taskTranscribePort(
                RunOrigin.Ui,
                stt,
                legacyPort = { legacyCalls++; UnusedTranscribePort },
                migratedPort = { migratedCalls++; UnusedTranscribePort },
            ),
        )

        assertTrue(tools.offersTranscription())
        assertEquals(1, legacyCalls)
        assertEquals(0, migratedCalls)
    }

    @Test fun `removed provider makes transcription unavailable without aborting phone tools`() {
        val fixture = fixture()
        val stt = controller(fixture, providers = FakeVoiceProviderAccountSource())
        stt.select(fixture.batchRef)

        val tools = phoneTools(stt)

        assertFalse(tools.offersTranscription())
        assertTrue(tools.definitions().any { it.name == "phone_observe" })
    }

    @Test fun `missing owned credentials make transcription unavailable without aborting phone tools`() {
        val fixture = fixture(VoiceAccount.VoiceOwned("missing-secret"))
        val missing = object : VoiceOwnedAccountSource {
            override fun read(secretId: String): VoiceCredentials? = null
            override fun credentialsConfigured(secretId: String) = false
            override fun configurationToken(secretId: String) = "missing"
        }
        val stt = controller(fixture, providers = FakeVoiceProviderAccountSource(), owned = missing)
        stt.select(fixture.batchRef)

        val tools = phoneTools(stt)

        assertFalse(tools.offersTranscription())
        assertTrue(tools.definitions().any { it.name == "phone_observe" })
    }

    @Test fun `corrupt catalog makes transcription unavailable without aborting phone tools`() {
        val fixture = fixture()
        controller(fixture).select(fixture.batchRef)
        fixture.backend.value = fixture.backend.value!!.replace(
            "\"schemaVersion\":1",
            "\"schemaVersion\":2",
        )
        val corrupt = VoiceCatalogStore(fixture.backend, migrated = true)
        val stt = controller(fixture.copy(catalog = corrupt))

        val tools = phoneTools(stt)

        assertFalse(tools.offersTranscription())
        assertTrue(tools.definitions().any { it.name == "phone_observe" })
    }
}
