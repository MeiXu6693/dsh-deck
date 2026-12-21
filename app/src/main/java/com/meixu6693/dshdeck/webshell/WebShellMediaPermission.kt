package com.meixu6693.dshdeck.webshell

/**
 * Maps the WebView's requested media resources to Android runtime permissions.
 * Only the exact loopback page the shell loaded may capture audio or video.
 */
internal object WebShellMediaPermission {
    const val AUDIO_CAPTURE = "android.webkit.resource.AUDIO_CAPTURE"
    const val VIDEO_CAPTURE = "android.webkit.resource.VIDEO_CAPTURE"
    const val RECORD_AUDIO = "android.permission.RECORD_AUDIO"
    const val CAMERA = "android.permission.CAMERA"

    data class Origin(val scheme: String?, val host: String?, val port: Int)

    data class Plan(val resources: List<String>, val androidPermissions: List<String>)

    fun plan(requested: List<String>, origin: Origin?, endpoint: Origin): Plan? {
        if (origin == null) return null
        if (!origin.scheme.equals(endpoint.scheme, ignoreCase = true)) return null
        if (!origin.host.equals(endpoint.host, ignoreCase = true)) return null
        if (origin.port != endpoint.port) return null
        val resources = mutableListOf<String>()
        val permissions = mutableListOf<String>()
        for (resource in requested) {
            when (resource) {
                AUDIO_CAPTURE -> {
                    resources += resource
                    permissions += RECORD_AUDIO
                }
                VIDEO_CAPTURE -> {
                    resources += resource
                    permissions += CAMERA
                }
                else -> return null
            }
        }
        if (resources.isEmpty()) return null
        return Plan(resources.distinct(), permissions.distinct())
    }
}
