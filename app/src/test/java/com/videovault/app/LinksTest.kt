package com.videovault.app

import java.net.InetAddress
import org.junit.Assert.*
import org.junit.Test

class LinksTest {
    @Test fun blocksPrivateAddresses() {
        listOf("127.0.0.1", "10.0.0.1", "192.168.1.1", "::1", "fd00::1").forEach {
            assertFalse(it, Links.isPublic(InetAddress.getByName(it)))
        }
        assertTrue(Links.isPublic(InetAddress.getByName("8.8.8.8")))
    }
    @Test(expected = IllegalArgumentException::class) fun rejectsHttp() { Links.check("http://8.8.8.8/a.mp4") }
    @Test fun splitsFile() { assertEquals(listOf(0L..3L, 4L..7L, 8L..9L), chunks(10, 4)) }
    @Test fun cleansNames() { assertEquals("a_b.mp4", Links.safeName("a?b.exe", "mp4")) }
}
