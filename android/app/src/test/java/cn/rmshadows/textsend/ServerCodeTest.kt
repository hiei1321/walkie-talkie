package cn.rmshadows.textsend

import cn.rmshadows.textsend.viewmodels.parseServerCode
import org.junit.Assert.*
import org.junit.Test
import protocol.PairingMaterial

class ServerCodeTest {
    @Test
    fun acceptsServerGeneratedCodesWithoutManualInput() {
        val material = PairingMaterial.generate()
        val ipv4 = parseServerCode(material.toPskUri("192.168.1.10", 54301))!!
        assertEquals("192.168.1.10", ipv4.host)
        assertEquals(54301, ipv4.port)
        assertEquals(material.pskB64, ipv4.k)
        val ipv6 = parseServerCode(material.toPinUri("::1", 54302))!!
        assertEquals("::1", ipv6.host)
        assertEquals(54302, ipv6.port)
        assertEquals(material.pin, ipv6.pin())
    }

    @Test
    fun ignoresInvalidScans() {
        for (code in listOf(null, "", "https://example.org", "ts://host:54300/kabc",
            "ts://host:0/k12345678", "ts://host:65536/k12345678")) {
            assertNull(parseServerCode(code))
        }
    }
}
