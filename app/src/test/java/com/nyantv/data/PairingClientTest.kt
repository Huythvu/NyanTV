package com.nyantv.data

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.*
import org.junit.Test

class PairingClientTest {
    @Test fun requiresHttpsOrigin() {
        assertEquals("https://tv.example", pairingOrigin("https://tv.example/"))
        listOf("", "http://tv.example", "https://tv.example/path", "https://user@tv.example",
            "https://tv.example/?secret=1", "https://tv.example/#test").forEach {
            assertNull(pairingOrigin(it))
        }
    }

    private fun session(pin: String, key: String) = parsePairSession("https://tv.example", "mal",
        buildJsonObject {
            put("id", "a".repeat(32))
            put("pin", pin)
            put("pollKey", key)
            put("verifyUrl", "https://wrong.example")
        }
    )

    @Test fun qrContainsNeitherPollingCredentialNorPin() {
        val s = requireNotNull(session("000327", "b".repeat(64)))
        assertEquals("000327", s.pin)
        assertEquals("https://tv.example/pair?id=" + "a".repeat(32), s.verifyUrl)
        assertFalse(s.toString().contains(s.pollKey))
    }

    @Test fun malformedResponsesAreRejected() {
        assertNull(session("00000", "b".repeat(64)))
        assertNull(session("000000", "short"))
        assertNull(session("123456", "X".repeat(64)))
    }
}
