package com.meixu6693.dshdeck.remote

import androidx.webkit.WebViewFeature
import org.junit.Assert.assertEquals
import org.junit.Test

class RemoteWebSupportTest {
    @Test fun integratedPageRequiresEveryExtension() {
        val features = listOf(WebViewFeature.WEB_MESSAGE_LISTENER, WebViewFeature.MULTI_PROFILE,
            WebViewFeature.DOCUMENT_START_SCRIPT)
        for (mask in 0..7) {
            val supported = features.filterIndexed { index, _ -> mask and (1 shl index) != 0 }
            assertEquals("features=$supported", mask == 7, RemoteWebSupport.integrated { it in supported })
        }
    }
}
