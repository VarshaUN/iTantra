package com.itantra.transceiver.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceProtocolTest {

    @Test
    fun roundTripKeepsHindiTextAndPipes() {
        val original = VoiceProtocol.VoiceMessage(VoiceLanguage.HINDI, VoiceProtocol.Kind.MSG, "नमस्ते | दोस्त\nकैसे हो")
        val line = VoiceProtocol.encode(original)

        assertTrue(line.startsWith("V1|hi|MSG|"))
        assertFalse(line.contains('\n'))
        val decoded = VoiceProtocol.decode(line)
        assertNotNull(decoded)
        assertEquals(VoiceLanguage.HINDI, decoded!!.language)
        assertEquals("नमस्ते | दोस्त कैसे हो", decoded.text)
    }

    @Test
    fun sosMayHaveEmptyTextButMessageMayNot() {
        assertEquals(VoiceProtocol.Kind.SOS, VoiceProtocol.decode("V1|kn|SOS|")?.kind)
        assertNull(VoiceProtocol.decode("V1|kn|MSG|   "))
    }

    @Test
    fun rejectsMalformedLines() {
        assertNull(VoiceProtocol.decode("hello"))
        assertNull(VoiceProtocol.decode("V1|xx|MSG|hi"))
        assertNull(VoiceProtocol.decode("V1|hi|FOO|hi"))
        assertNull(VoiceProtocol.decode("V1|hi|MSG"))
    }

    @Test
    fun longTextIsTruncated() {
        val line = VoiceProtocol.encode(
            VoiceProtocol.VoiceMessage(VoiceLanguage.ENGLISH, VoiceProtocol.Kind.MSG, "a".repeat(1000))
        )
        assertTrue(line.length <= "V1|en|MSG|".length + VoiceProtocol.MAX_TEXT_CHARS)
    }

    @Test
    fun supportsAllIndicTtsLanguages() {
        for (lang in listOf(VoiceLanguage.MARATHI, VoiceLanguage.TAMIL, VoiceLanguage.TELUGU, VoiceLanguage.ODIA)) {
            val encoded = VoiceProtocol.encode(VoiceProtocol.VoiceMessage(lang, VoiceProtocol.Kind.MSG, "test"))
            val decoded = VoiceProtocol.decode(encoded)
            assertNotNull(decoded)
            assertEquals(lang, decoded!!.language)
        }
    }
}
