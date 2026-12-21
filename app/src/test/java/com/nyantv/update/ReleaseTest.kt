package com.nyantv.update

import org.junit.Assert.*
import org.junit.Test

class ReleaseTest {
    private val feed = """{
        "draft":false, "prerelease":false, "tag_name":"v2.10.0",
        "body":"## Highlights\nNew controls\n## Installation\nMore text",
        "assets":[{"name":"NyanTV.apk","state":"uploaded","size":56000000,
        "digest":"sha256:${"a".repeat(64)}",
        "browser_download_url":"https://github.com/Huythvu/NyanTV/releases/download/v2.10.0/NyanTV.apk"}]
    }"""

    @Test fun comparesNumericComponents() {
        assertTrue(isNewer("2.10.0", "2.9.9"))
        assertTrue(isNewer("3.0.0", "2.10.0"))
        assertTrue(isNewer("2.1.1", "2.1.0"))
        assertFalse(isNewer("2.1.0", "2.1.0"))
        assertFalse(isNewer("2.0.9", "2.1.0"))
    }

    @Test fun stableAssetAndShortNotes() {
        val release = parseRelease(feed)
        assertEquals("2.10.0", release.version)
        assertEquals("New controls", release.notes)
        assertEquals(56000000L, release.bytes)
    }

    @Test fun rejectsDraftsAndPrereleases() {
        for (field in listOf("draft", "prerelease")) {
            assertThrows(IllegalArgumentException::class.java) {
                parseRelease(feed.replace("\"$field\":false", "\"$field\":true"))
            }
        }
        assertThrows(IllegalArgumentException::class.java) { parseRelease(feed.replace("v2.10.0", "v2.10.0-beta")) }
    }

    @Test fun rejectsUnexpectedAssets() {
        for ((key, replacement) in listOf(
            "github.com" to "github.com.invalid", "Huythvu" to "OtherOwner",
            "download/v2.10.0" to "download/v2.9.0", "https:" to "http:",
            "NyanTV.apk" to "Other.apk", "uploaded" to "pending",
            "sha256:" to "bad:", "56000000" to "999999999", "56000000" to "0"
        )) {
            assertTrue(key, runCatching { parseRelease(feed.replace(key, replacement)) }.isFailure)
        }
    }

    @Test fun automaticChecksAreThrottledAcrossLaunches() {
        assertTrue(checkDue(DAY_MS, 0))
        assertFalse(checkDue(DAY_MS, 1))
        assertTrue(checkDue(DAY_MS + 1, 1))
        assertTrue(checkDue(1, DAY_MS))
    }
}
