package com.meixu6693.dshdeck.webshell

import org.junit.Assert.*
import org.junit.Test

class ShellOriginTest {
    @Test fun onlyExactHttpLoopbackWithAnExplicitPort() {
        assertEquals(8080, ShellOrigin.parse("http://127.0.0.1:8080/path?q=1")?.port)
        for (raw in listOf("http://localhost:80", "https://127.0.0.1:443", "http://127.0.0.1",
            "http://127.0.0.1:0", "http://127.0.0.1:65536", "http://user@127.0.0.1:80",
            "http://127.0.0.1:80@example.org", "http://127.0.0.1:80.evil", "file:///tmp/file")) {
            assertNull(raw, ShellOrigin.parse(raw))
        }
    }
}
