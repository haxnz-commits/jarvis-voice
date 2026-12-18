package app.jarvis.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceTest {
    @Test fun sse() {
        assertEquals("pong", parseSseDelta("""data: {"choices": [{"index": 0, "delta": {"content": "pong"}}]}"""))
        assertNull(parseSseDelta("""data: {"choices": [{"delta": {"reasoning_content": "hmm"}}]}"""))
        assertNull(parseSseDelta("""data: {"choices": [{"delta": {"role": "assistant"}}]}"""))
        assertNull(parseSseDelta("data: [DONE]"))
        assertNull(parseSseDelta(": keepalive"))
        assertNull(parseSseDelta("data: not json"))
    }

    @Test fun stop() {
        assertTrue(isStopPhrase("Stop."))
        assertTrue(isStopPhrase(" goodbye! "))
        assertFalse(isStopPhrase("stop the container"))
    }

    @Test fun clean() {
        assertEquals(
            "Done Run x (code omitted) then see the docs at link",
            cleanForSpeech("## Done\n- **Run** `x`\n```\nrm -rf /\n```\nthen see [the docs](https://a.b) at https://c.d/e"),
        )
    }

    @Test fun releaseTag() {
        assertEquals(7, buildNumberOf("v1.0.7"))
        assertEquals(12, buildNumberOf("1.0.12"))
        assertNull(buildNumberOf("latest"))
        assertNull(buildNumberOf("v1.0.7-beta"))
    }

    @Test fun split() {
        assertEquals(emptyList<String>(), splitForTts(""))
        assertEquals(listOf("One. Two."), splitForTts("One. Two."))
        assertEquals(listOf("One.", "Two."), splitForTts("One. Two.", max = 6))
        val chunks = splitForTts("x".repeat(25), max = 10)
        assertEquals(listOf(10, 10, 5), chunks.map { it.length })
    }
}
