package com.itantra.transceiver.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceProtocolTest {

    @Test
    fun v1RoundTripKeepsHindiTextAndPipes() {
        val original = VoiceProtocol.VoiceMessage(
            language = VoiceLanguage.HINDI,
            kind = VoiceProtocol.Kind.MSG,
            text = "नमस्ते | दोस्त\nकैसे हो",
            version = 1,
        )
        val line = VoiceProtocol.encode(original)

        assertTrue(line.startsWith("V1|hi|MSG|"))
        assertFalse(line.contains('\n'))
        val decoded = VoiceProtocol.decode(line)
        assertNotNull(decoded)
        assertEquals(1, decoded!!.version)
        assertEquals(VoiceLanguage.HINDI, decoded.language)
        assertEquals("नमस्ते | दोस्त कैसे हो", decoded.text)
        assertTrue(decoded.crcOk)
    }

    @Test
    fun v2RoundTripIncludesSenderIdAndValidCrc32() {
        val original = VoiceProtocol.VoiceMessage(
            language = VoiceLanguage.HINDI,
            kind = VoiceProtocol.Kind.SOS,
            text = "मुझे मदद चाहिए | जल्दी",
            messageId = "ab12cd34",
            sender = "Rahul|Phone",
            version = 2,
        )
        val line = VoiceProtocol.encode(original)

        assertTrue(line.startsWith("V2|ab12cd34|hi|SOS|Rahul Phone|"))
        assertTrue(VoiceProtocol.isVoiceLine(line))
        val decoded = VoiceProtocol.decode(line)
        assertNotNull(decoded)
        assertEquals(2, decoded!!.version)
        assertEquals("ab12cd34", decoded.messageId)
        assertEquals("Rahul Phone", decoded.sender)
        assertEquals(VoiceProtocol.Kind.SOS, decoded.kind)
        assertEquals("मुझे मदद चाहिए | जल्दी", decoded.text)
        assertTrue(decoded.crcOk)
    }

    @Test
    fun v2DetectsCorruptedTextViaCrc32() {
        val line = VoiceProtocol.encode(
            VoiceProtocol.VoiceMessage(
                language = VoiceLanguage.ENGLISH,
                kind = VoiceProtocol.Kind.MSG,
                text = "hello world",
                messageId = "deadbeef",
                sender = "PhoneA",
            )
        )
        val tampered = line.replace("hello world", "h3llo world")
        val decoded = VoiceProtocol.decode(tampered)
        assertNotNull(decoded)
        assertFalse(decoded!!.crcOk)
    }

    @Test
    fun v2AckRoundTripAndValidation() {
        val okAck = VoiceProtocol.VoiceAck("ab12cd34", VoiceProtocol.ACK_OK, "S23|RX")
        val encoded = VoiceProtocol.encodeAck(okAck)
        assertTrue(VoiceProtocol.isVoiceLine(encoded))
        assertTrue(VoiceProtocol.isAckLine(encoded))
        val decoded = VoiceProtocol.decodeAck(encoded)
        assertNotNull(decoded)
        assertTrue(decoded!!.ok)
        assertEquals("ab12cd34", decoded.messageId)
        assertEquals("S23 RX", decoded.receiver)

        val badAck = VoiceProtocol.decodeAck("V2ACK|ab12cd34|badcrc|S23")
        assertNotNull(badAck)
        assertFalse(badAck!!.ok)

        assertNull(VoiceProtocol.decodeAck("V2ACK|ab12cd34|maybe|S23"))
        assertNull(VoiceProtocol.decodeAck("V2ACK||ok|S23"))
    }

    @Test
    fun sosMayHaveEmptyTextButMessageMayNot() {
        assertEquals(VoiceProtocol.Kind.SOS, VoiceProtocol.decode("V1|kn|SOS|")?.kind)
        assertNull(VoiceProtocol.decode("V1|kn|MSG|   "))
        val v2Sos = VoiceProtocol.encode(
            VoiceProtocol.VoiceMessage(VoiceLanguage.KANNADA, VoiceProtocol.Kind.SOS, "", messageId = "01020304", sender = "A")
        )
        assertEquals(VoiceProtocol.Kind.SOS, VoiceProtocol.decode(v2Sos)?.kind)
        assertTrue(VoiceProtocol.decode(v2Sos)!!.crcOk)
    }

    @Test
    fun rejectsMalformedLines() {
        assertNull(VoiceProtocol.decode("hello"))
        assertNull(VoiceProtocol.decode("V1|xx|MSG|hi"))
        assertNull(VoiceProtocol.decode("V1|hi|FOO|hi"))
        assertNull(VoiceProtocol.decode("V1|hi|MSG"))
        assertNull(VoiceProtocol.decode("V2|bad|hi|MSG|A|1234|hi")) // CRC too short
        assertNull(VoiceProtocol.decode("V2||hi|MSG|A|12345678|hi")) // empty ID
    }

    @Test
    fun longTextIsTruncated() {
        val line = VoiceProtocol.encode(
            VoiceProtocol.VoiceMessage(VoiceLanguage.ENGLISH, VoiceProtocol.Kind.MSG, "a".repeat(1000), version = 1)
        )
        assertTrue(line.length <= "V1|en|MSG|".length + VoiceProtocol.MAX_TEXT_CHARS)
    }

    @Test
    fun supportsAllIndicTtsLanguages() {
        for (lang in listOf(VoiceLanguage.MARATHI, VoiceLanguage.TAMIL, VoiceLanguage.TELUGU, VoiceLanguage.ODIA)) {
            val encoded = VoiceProtocol.encode(
                VoiceProtocol.VoiceMessage(lang, VoiceProtocol.Kind.MSG, "test", messageId = "id1", sender = "P1")
            )
            val decoded = VoiceProtocol.decode(encoded)
            assertNotNull(decoded)
            assertEquals(lang, decoded!!.language)
            assertTrue(decoded.crcOk)
        }
    }

    @Test
    fun csvEscapeHandlesQuotesAndCommas() {
        assertEquals("plain", VoiceProtocol.csvEscape("plain"))
        assertEquals("\"hello, \"\"world\"\"\"", VoiceProtocol.csvEscape("hello, \"world\""))
    }

    @Test
    fun compressionRatioMathMatches16kHzPcmAndCodec2() {
        assertEquals(960_000, VoiceProtocol.rawPcmBytes(30f))
        assertEquals(4_500, VoiceProtocol.codec2Bytes(30f))
        assertEquals(64_000, VoiceProtocol.rawPcmBytes(2f))
        assertEquals(300, VoiceProtocol.codec2Bytes(2f))
        val ratioPcm = VoiceProtocol.compressionRatio(64_000, 64)
        assertNotNull(ratioPcm)
        assertEquals(1000.0, ratioPcm!!, 0.01)
        val ratioCodec2 = VoiceProtocol.compressionRatio(300, 60)
        assertEquals(5.0, ratioCodec2!!, 0.01)
        assertNull(VoiceProtocol.compressionRatio(0, 50))
        assertNull(VoiceProtocol.compressionRatio(50, 0))
    }

    @Test
    fun v2SosWithOfflineGpsCoordinatesRoundTripsCleanly() {
        val original = VoiceProtocol.VoiceMessage(
            language = VoiceLanguage.ENGLISH,
            kind = VoiceProtocol.Kind.SOS,
            text = "I need help immediately [GPS:12.30520,76.63940]",
            messageId = "f00dbabe",
            sender = "A50s-4GB",
            version = 2,
        )
        val line = VoiceProtocol.encode(original)
        val decoded = VoiceProtocol.decode(line)
        assertNotNull(decoded)
        assertTrue(decoded!!.crcOk)
        assertEquals(VoiceProtocol.Kind.SOS, decoded.kind)
        assertTrue(decoded.text.contains("[GPS:12.30520,76.63940]"))
    }
}
