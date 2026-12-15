package com.meixu6693.dshdeck.webshell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WebShellMediaPermissionTest {

    private val endpoint = WebShellMediaPermission.Origin("http", "127.0.0.1", 43199)

    @Test
    fun audioFromTheLoadedPageMapsToRecordAudio() {
        val plan = WebShellMediaPermission.plan(
            listOf(WebShellMediaPermission.AUDIO_CAPTURE),
            WebShellMediaPermission.Origin("http", "127.0.0.1", 43199),
            endpoint,
        )
        assertEquals(listOf(WebShellMediaPermission.AUDIO_CAPTURE), plan?.resources)
        assertEquals(listOf(WebShellMediaPermission.RECORD_AUDIO), plan?.androidPermissions)
    }

    @Test
    fun videoMapsToCamera() {
        val plan = WebShellMediaPermission.plan(
            listOf(WebShellMediaPermission.VIDEO_CAPTURE),
            endpoint,
            endpoint,
        )
        assertEquals(listOf(WebShellMediaPermission.CAMERA), plan?.androidPermissions)
    }

    @Test
    fun otherOriginsAreRejected() {
        assertNull(WebShellMediaPermission.plan(listOf(WebShellMediaPermission.AUDIO_CAPTURE), WebShellMediaPermission.Origin("http", "127.0.0.1", 43198), endpoint))
        assertNull(WebShellMediaPermission.plan(listOf(WebShellMediaPermission.AUDIO_CAPTURE), WebShellMediaPermission.Origin("https", "127.0.0.1", 43199), endpoint))
        assertNull(WebShellMediaPermission.plan(listOf(WebShellMediaPermission.AUDIO_CAPTURE), null, endpoint))
    }

    @Test
    fun unknownResourcesAreRejected() {
        assertNull(WebShellMediaPermission.plan(listOf("android.webkit.resource.MIDI_SYSEX"), endpoint, endpoint))
        assertNull(WebShellMediaPermission.plan(listOf(WebShellMediaPermission.AUDIO_CAPTURE, "other"), endpoint, endpoint))
        assertNull(WebShellMediaPermission.plan(emptyList(), endpoint, endpoint))
    }
}
