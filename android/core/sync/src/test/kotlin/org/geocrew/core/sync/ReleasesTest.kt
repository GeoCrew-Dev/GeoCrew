package org.geocrew.core.sync

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

// protocol/docs/releases.md: versions compared as section 1 has it, a component's newest release found as section 3.
class ReleasesTest {
    private fun v(text: String) = ReleaseVersion.of(text)!!

    @Test
    fun versionsCompareByNumberThenSuffix() {
        assertTrue(v("0.10.0") > v("0.9.9"))
        assertTrue(v("1.0.0") > v("1.0.0-rc.2"), "a release after its candidates")
        assertTrue(v("1.0.0-rc.2") > v("1.0.0-rc.1"))
        assertTrue(v("0.2.0-nightly.10") > v("0.2.0-nightly.9"), "parts that are numbers go as numbers")
        assertTrue(v("0.2.0-nightly.1") < v("0.2.0-nightly.1.1"))
        assertTrue(v("0.2.0-nightly.12").nightly)
        assertTrue(!v("0.2.0").nightly)
        assertEquals(v("0.3.0"), v("v0.3.0"))
        assertEquals("0.3.0-rc.1", v("0.3.0-rc.1").toString())
        assertNull(ReleaseVersion.of("dev"), "a development build")
        assertNull(ReleaseVersion.of("9f2c1ab"))
    }

    private fun release(tag: String, draft: Boolean = false, prerelease: Boolean = false) =
        """{"tag_name": "$tag", "name": "$tag", "draft": $draft, "prerelease": $prerelease, "body": "notes of $tag",
            "html_url": "https://example.org/$tag", "published_at": "2026-11-29T03:00:00Z", "assets": [{"name": "SHA256SUMS", "browser_download_url": "https://example.org/$tag/SHA256SUMS"}]}"""

    @Test
    fun theNewestOfTheComponentIsFound() {
        val page = listOf(
            release("server-v0.9.0"), release("android-v0.2.0"), release("android-v0.3.0", draft = true),
            release("android-v0.2.1-rc.1", prerelease = true), release("android-v0.1.5"), release("v0.4.0"),
        ).joinToString(prefix = "[", postfix = "]")
        val newest = Releases.newest(page, "android-v")!!
        assertEquals(v("0.2.0"), newest.version, "no draft, no prerelease, no other component's, no bare v in a list")
        assertEquals("notes of android-v0.2.0", newest.notes)
        assertEquals("2026-11-29T03:00:00Z", newest.published)
        assertEquals("https://example.org/android-v0.2.0/SHA256SUMS", newest.files["SHA256SUMS"])
        assertNull(Releases.newest("[${release("server-v1.0.0")}]", "android-v"))
        // The nightly channel takes nightly builds too, and no other prerelease (releases.md 4.1).
        val nightlies = page.dropLast(1) + ", " + release("android-v0.2.1-nightly.3", prerelease = true) + "]"
        assertEquals(v("0.2.0"), Releases.newest(nightlies, "android-v")?.version, "not on the release channel")
        assertEquals(v("0.2.1-nightly.3"), Releases.newest(nightlies, "android-v", nightly = true)?.version)
        assertEquals(v("0.2.0"), Releases.newest(page, "android-v", nightly = true)?.version, "an rc is no nightly build")
        assertEquals(v("0.4.0"), Releases.newest(release("v0.4.0"), "android-v")?.version, "a single release may be tagged v")
        assertEquals(null, Releases.newest(release("android-v0.4.1-nightly.2", prerelease = true), "android-v", nightly = true), "a single release gives no nightly build")
        assertNull(Releases.newest("""{"message": "API rate limit exceeded"}""", "android-v"))
    }

    @Test
    fun pagesAreReadTillOneHasTheComponent() {
        val pages = mapOf(
            "https://feed/1" to Reply(200, "[${release("server-v0.9.0")}]", mapOf("link" to """<https://feed/2>; rel="next", <https://feed/9>; rel="last"""")),
            "https://feed/2" to Reply(200, "[${release("android-v0.2.0")}]"),
        )
        val read = mutableListOf<String>()
        val found = Releases.find("https://feed/1", "android-v") { url -> read += url; pages.getValue(url) }
        assertEquals(v("0.2.0"), found?.version)
        assertEquals(listOf("https://feed/1", "https://feed/2"), read)
        assertNull(Releases.find("https://feed/x", "android-v") { Reply(404, "") }, "nothing released yet")
    }

    @Test
    fun anAppAndAServerGoTogetherOfOneSeries() {
        assertEquals(true, Releases.sameSeries("0.3.2", "0.3.0"), "patches mix")
        assertEquals(false, Releases.sameSeries("0.3.2", "0.4.0"), "before 1.0 a minor apart does not")
        assertEquals(true, Releases.sameSeries("1.2.0", "1.5.1"), "after it, one major")
        assertEquals(false, Releases.sameSeries("1.2.0", "2.0.0"))
        assertNull(Releases.sameSeries("0.3.0", "dev"), "a development server says nothing")
    }

    @Test
    fun sumsAreReadAsSha256sumWritesThem() {
        val hash = "a".repeat(64)
        val sums = Releases.sums("$hash  geocrew-android-0.2.0.apk\n${"B".repeat(64)} *SHA-other\n\nnot a line\n")
        assertEquals(mapOf("geocrew-android-0.2.0.apk" to hash, "SHA-other" to "b".repeat(64)), sums)
    }
}
