package com.music.streamx

import com.music.streamx.data.listentogether.ListenTogether
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ListenTogetherReliabilityTest {

    @Test
    fun `normalizePartyCode maps ambiguous characters and strips punctuation`() {
        assertEquals("011AB2", ListenTogether.normalizePartyCode(" o-i l a b 2 "))
        assertEquals("0119Z8", ListenTogether.normalizePartyCode("OIl9z8"))
        assertEquals("ABC123", ListenTogether.normalizePartyCode("abc-123"))
    }

    @Test
    fun `isHealthyHealthzBody accepts spaced and compact ok json and rejects non-ok`() {
        assertTrue(ListenTogether.isHealthyHealthzBody("""{"ok":true,"serverMs":1789836652479}"""))
        assertTrue(ListenTogether.isHealthyHealthzBody("""{"ok": true, "serverMs": 1789836652479}"""))
        assertFalse(ListenTogether.isHealthyHealthzBody("""{"ok":false}"""))
        assertFalse(ListenTogether.isHealthyHealthzBody("""{"service":"streamx-listen-together","parties":0}"""))
        assertFalse(ListenTogether.isHealthyHealthzBody("<!DOCTYPE html><html></html>"))
        assertFalse(ListenTogether.isHealthyHealthzBody(""))
    }

    @Test
    fun `isTerminalPartyHttpStatus classifies 401 403 404 as terminal and 5xx as retryable`() {
        assertTrue(ListenTogether.isTerminalPartyHttpStatus(401))
        assertTrue(ListenTogether.isTerminalPartyHttpStatus(403))
        assertTrue(ListenTogether.isTerminalPartyHttpStatus(404))

        assertFalse(ListenTogether.isTerminalPartyHttpStatus(200))
        assertFalse(ListenTogether.isTerminalPartyHttpStatus(429))
        assertFalse(ListenTogether.isTerminalPartyHttpStatus(500))
        assertFalse(ListenTogether.isTerminalPartyHttpStatus(502))
        assertFalse(ListenTogether.isTerminalPartyHttpStatus(503))
    }
}
