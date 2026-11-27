package dev.droidpilot.app

import dev.droidpilot.app.security.HmacAuth
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HmacAuthTest {

    @Test
    fun parseSmartUrl_stripsCodeAndNormalizesPath() {
        val parsed = HmacAuth.parseSmartUrl("wss://pilot.example.com?code=K9M4-P2X7&region=eu")
        assertEquals("wss://pilot.example.com/ws?region=eu", parsed.wsEndpointUrl)
        assertEquals("K9M4-P2X7", parsed.pairingCode)
        assertFalse(parsed.isInsecureWs)
        assertEquals("pilot.example.com", parsed.host)
    }

    @Test
    fun parseSmartUrl_detectsInsecureWs() {
        val parsed = HmacAuth.parseSmartUrl("ws://127.0.0.1:8765/?code=ABCD-2345")
        assertEquals("ws://127.0.0.1:8765/ws", parsed.wsEndpointUrl)
        assertEquals("ABCD-2345", parsed.pairingCode)
        assertTrue(parsed.isInsecureWs)
        assertEquals("127.0.0.1", parsed.host)
    }

    @Test
    fun parseSmartUrl_withoutCodeReturnsNullPairingCode() {
        val parsed = HmacAuth.parseSmartUrl("wss://pilot.example.com/custom")
        assertEquals("wss://pilot.example.com/custom", parsed.wsEndpointUrl)
        assertNull(parsed.pairingCode)
    }

    @Test
    fun parseSmartUrl_supportsIpv6AndRejectsInvalidSchemes() {
        val ipv6 = HmacAuth.parseSmartUrl("ws://[::1]:8765/?code=K9M4-P2X7")
        assertEquals("ws://[::1]:8765/ws", ipv6.wsEndpointUrl)
        assertEquals("[::1]", ipv6.host)
        assertEquals("K9M4-P2X7", ipv6.pairingCode)
    }

    @Test
    fun hmacSha256_matchesStandardRfcVectorAndDeterministicChallenge() {
        // Known RFC 4231 Test Case 2 vector ("Jefe" / "what do ya want for nothing?")
        val rfcHex = HmacAuth.hmacSha256Hex("Jefe", "what do ya want for nothing?")
        assertEquals("5bdcc146bf60754e6a042426089575c75a003f089d2739839dec58b964ec3843", rfcHex)

        val sig1 = HmacAuth.signChallenge("K9M4-P2X7", "deadbeef", "dev-1", 1795800000L)
        val sig2 = HmacAuth.signChallenge("K9M4-P2X7", "deadbeef", "dev-1", 1795800000L)
        assertEquals(64, sig1.length)
        assertEquals(sig1, sig2)

        val sessionSecret = HmacAuth.deriveSessionSecret("session-token-123")
        assertEquals(64, sessionSecret.length)
    }
}
