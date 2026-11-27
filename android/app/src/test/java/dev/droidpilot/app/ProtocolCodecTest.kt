package dev.droidpilot.app

import dev.droidpilot.app.protocol.BinaryFrameCodec
import dev.droidpilot.app.protocol.BinaryFrameMetadata
import dev.droidpilot.app.protocol.ProtocolJson
import dev.droidpilot.app.protocol.WsEnvelope
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class ProtocolCodecTest {

    @Test
    fun binaryFrameCodec_roundTripsHeaderAndPayload() {
        val pngHeader = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        val meta = BinaryFrameMetadata(
            id = "req-42",
            kind = "screenshot",
            mime = "image/png",
            chunkIndex = 0,
            totalChunks = 1,
            sha256 = "abcd",
        )
        val encoded = BinaryFrameCodec.encode(meta, pngHeader)
        val decoded = BinaryFrameCodec.decode(encoded)

        assertEquals(meta, decoded.metadata)
        assertArrayEquals(pngHeader, decoded.payload)
    }

    @Test(expected = IllegalArgumentException::class)
    fun binaryFrameCodec_rejectsShortFrames() {
        BinaryFrameCodec.decode(byteArrayOf(0x00, 0x01))
    }

    @Test
    fun wsEnvelope_decodesAuthChallenge() {
        val raw = """{"type":"auth_challenge","nonce":"abc123","serverTs":1795800000}"""
        val env = ProtocolJson.json.decodeFromString<WsEnvelope>(raw)
        assertEquals("auth_challenge", env.type)
        assertEquals("abc123", env.nonce)
        assertEquals(1795800000L, env.serverTs)
    }
}
