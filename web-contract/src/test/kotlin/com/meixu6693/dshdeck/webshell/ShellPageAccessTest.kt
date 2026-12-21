package com.meixu6693.dshdeck.webshell

import org.junit.Assert.*
import org.junit.Test

class ShellPageAccessTest {
    @Test fun onlyTheCurrentCommittedLoopbackPageCanUseTheBridge() {
        val page = ShellPageAccess()
        val url = "http://127.0.0.1:8040/index"
        val origin = "http://127.0.0.1:8040"
        assertFalse(page.allowed)
        page.configure(origin)
        page.begin(origin)
        assertFalse(page.commit(url, "http://127.0.0.1:8041/index"))
        assertFalse(page.allowed)
        assertTrue(page.commit(url, url))
        val ticket = page.ticket
        assertTrue(page.accepts(ticket))
        page.begin(origin)
        assertFalse(page.allowed)
        assertTrue(page.commit(url, url))
        assertFalse(page.accepts(ticket))
        page.revoke()
        assertFalse(page.commit(url, url))
        assertFalse(page.allowed)
    }

    @Test fun aPortChangeOrFailedNavigationRevokesAccess() {
        val page = ShellPageAccess()
        val first = "http://127.0.0.1:8040"
        page.configure(first)
        page.begin(first)
        assertTrue(page.commit(first, first))
        page.begin("http://127.0.0.1:9000")
        assertFalse(page.commit(first, first))
        assertFalse(page.allowed)
        page.revoke()
        assertFalse(page.commit(null, null))
    }

    @Test fun onlyTheCurrentHostsProofWorksAfterCommit() {
        val page = ShellPageAccess()
        val first = "http://127.0.0.1:8040"
        val next = "http://127.0.0.1:8041"
        val previous = page.configure(first)
        page.begin(first)
        assertFalse(page.authorized(previous))
        assertTrue(page.commit(first, first))
        assertTrue(page.authorized(previous))
        assertFalse(page.authorized(""))
        assertFalse(page.authorized(null))
        val current = page.configure(next)
        assertFalse(page.authorized(previous))
        page.begin(first)
        assertFalse(page.commit(first, first))
        page.begin(next)
        assertTrue(page.commit(next, next))
        assertFalse(page.authorized(previous))
        assertTrue(page.authorized(current))
        page.revoke()
        assertFalse(page.authorized(current))
    }
}
