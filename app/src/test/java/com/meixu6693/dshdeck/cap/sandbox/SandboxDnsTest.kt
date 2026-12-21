package com.meixu6693.dshdeck.cap.sandbox

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.net.InetAddress

class SandboxDnsTest {
    @Test
    fun usableServersDropsScopedAndLinkLocalAndPrefersIpv4() {
        val ipv6 = InetAddress.getByName("240e:5a::6666")
        val linkLocal = InetAddress.getByName("fe80::a63b:eff:fef0:58b5")
        val ipv4 = InetAddress.getByName("192.168.3.1")
        assertEquals(listOf(ipv4.hostAddress, ipv6.hostAddress), SandboxDns.usable(listOf(ipv6, linkLocal, ipv4)))
    }

    @Test
    fun resolvConfWritesOneNameserverPerLine() {
        assertArrayEquals(
            "nameserver 192.168.3.1\nnameserver 240e:5a::6666\n".toByteArray(),
            SandboxDns.resolvConf(listOf("192.168.3.1", "240e:5a::6666")),
        )
        assertArrayEquals(ByteArray(0), SandboxDns.resolvConf(emptyList()))
    }
}
