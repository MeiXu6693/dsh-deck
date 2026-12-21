package com.meixu6693.dshdeck.capsule

import com.meixu6693.dshdeck.webshell.PreviewVoice

internal fun CapsuleController.canTalk(): Boolean = window != null && !isBar() && !edgeHidden

/** An accessibility click uses the same capture and review flow as a long press. */
internal fun CapsuleController.toggleTalk() {
    if (PreviewVoice.fromCapsule && PreviewVoice.recording) PreviewVoice.finish()
    else PreviewVoice.start(capsule = true)
}
