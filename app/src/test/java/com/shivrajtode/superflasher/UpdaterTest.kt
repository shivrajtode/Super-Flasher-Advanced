package com.shivrajtode.superflasher

import com.shivrajtode.superflasher.core.Updater
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdaterTest {
    @Test fun versionCompare() {
        assertTrue(Updater.isNewer("1.0.1", "1.0.0"))
        assertTrue(Updater.isNewer("v1.1.0", "1.0.9"))
        assertTrue(Updater.isNewer("2.0", "1.9.9"))
        assertFalse(Updater.isNewer("1.0.0", "1.0.0"))
        assertFalse(Updater.isNewer("1.0.0", "1.0.1"))
        assertEquals(0, Updater.compareVersions("v1.0.0", "1.0"))
    }

    @Test fun parseReleasePicksApkAsset() {
        val json = """
            {"tag_name":"v1.2.0","name":"Super Flasher Advanced v1.2.0",
             "body":"- Faster sideload","html_url":"https://example.invalid/r",
             "assets":[
               {"name":"notes.txt","browser_download_url":"https://example.invalid/n","size":10},
               {"name":"SuperFlasherAdvanced-v1.2.0.apk",
                "browser_download_url":"https://example.invalid/app.apk","size":12345}]}
        """.trimIndent()
        val rel = Updater.parseRelease(json)!!
        assertEquals("1.2.0", rel.version)
        assertEquals("https://example.invalid/app.apk", rel.apkUrl)
        assertEquals(12345L, rel.apkSize)
        assertTrue(rel.notes.contains("Faster"))
    }

    @Test fun betaPrereleasesAreFoundInReleasesList() {
        val json = """
            [{"tag_name":"v1.0.1-beta","prerelease":true,"name":"Beta",
              "body":"beta","html_url":"https://example.invalid/b",
              "assets":[{"name":"SuperFlasherAdvanced-v1.0.1-beta.apk",
                "browser_download_url":"https://example.invalid/beta.apk","size":99}]},
             {"tag_name":"v1.0.0","prerelease":true,"name":"Beta",
              "body":"beta","html_url":"https://example.invalid/a",
              "assets":[{"name":"SuperFlasherAdvanced-v1.0.0.apk",
                "browser_download_url":"https://example.invalid/old.apk","size":98}]},
             {"tag_name":"v9.9.9","draft":true,"assets":[
               {"name":"x.apk","browser_download_url":"https://example.invalid/x.apk","size":1}]}]
        """.trimIndent()
        val rel = Updater.parseReleases(json)!!
        assertEquals("1.0.1-beta", rel.version)
        assertTrue(Updater.isNewer(rel.version, "1.0.0"))
        assertFalse(Updater.isNewer(rel.version, "1.0.1-beta"))
    }

    @Test fun parseReleaseWithoutApkIsNull() {
        assertNull(Updater.parseRelease("""{"tag_name":"v9.9.9","assets":[]}"""))
    }

    private val updateJson = """
        {"version":"1.0.2-beta","versionCode":46,
         "name":"Super Flasher Advanced v1.0.2-beta (Beta)",
         "notes":"- Tools tab",
         "apkUrl":"https://example.invalid/SuperFlasherAdvanced-v1.0.2-beta.apk",
         "apkSize":38294883,
         "pageUrl":"https://example.invalid/releases/v1.0.2-beta"}
    """.trimIndent()

    @Test fun parseUpdateJsonFields() {
        val rel = Updater.parseUpdateJson(updateJson)!!
        assertEquals("1.0.2-beta", rel.version)
        assertEquals(46, rel.versionCode)
        assertEquals(38294883L, rel.apkSize)
        assertTrue(rel.apkUrl.endsWith(".apk"))
        assertTrue(rel.pageUrl.contains("v1.0.2-beta"))
        // Newer than 1.0.1-beta, not newer than itself.
        assertTrue(Updater.isNewer(rel, "1.0.1-beta", 44))
        assertFalse(Updater.isNewer(rel, "1.0.2-beta", 46))
    }

    @Test fun parseUpdateJsonRejectsBadPayloads() {
        assertNull(Updater.parseUpdateJson("not json"))
        assertNull(Updater.parseUpdateJson("""{"version":"1.0.3-beta"}"""))
        assertNull(Updater.parseUpdateJson("""{"apkUrl":"https://example.invalid/a.apk"}"""))
        assertNull(Updater.parseUpdateJson(""))
    }

    @Test fun sameVersionNameHigherVersionCodeIsUpdate() {
        // user's case: installed 1.0.2-beta vc45, published vc46.
        val rel = Updater.parseUpdateJson(updateJson)!!
        assertTrue(Updater.isNewer(rel, "1.0.2-beta", 45))
        assertTrue(
            Updater.decide(rel, "1.0.2-beta", 45)
                is Updater.CheckResult.UpdateAvailable
        )
        // vc46 vs vc46: no update.
        assertFalse(Updater.isNewer(rel, "1.0.2-beta", 46))
        assertEquals(
            Updater.CheckResult.UpToDate,
            Updater.decide(rel, "1.0.2-beta", 46),
        )
        // Unknown remote code never triggers by itself.
        val noCode = rel.copy(versionCode = 0)
        assertFalse(Updater.isNewer(noCode, "1.0.2-beta", 45))
        // Version-name leg still works on its own.
        assertTrue(Updater.isNewer(rel.copy(version = "1.0.3-beta", versionCode = 0),
            "1.0.2-beta", 46))
    }

    @Test fun extractVersionCodeFromNotesAndAssetName() {
        assertEquals(46, Updater.extractVersionCode("versionCode: 46"))
        assertEquals(47, Updater.extractVersionCode("Version code 47"))
        assertEquals(46, Updater.extractVersionCode("", "SuperFlasherAdvanced-v1.0.2-beta-vc46.apk"))
        assertEquals(0, Updater.extractVersionCode("no code here"))
        val rel = Updater.parseRelease(
            """{"tag_name":"v1.0.2-beta","body":"Build vc46","html_url":"https://example.invalid/r",
                "assets":[{"name":"SuperFlasherAdvanced-v1.0.2-beta.apk",
                  "browser_download_url":"https://example.invalid/a.apk","size":1}]}"""
        )!!
        assertEquals(46, rel.versionCode)
        assertTrue(Updater.isNewer(rel, "1.0.2-beta", 45))
    }

    @Test fun fallbackUsedWhenPrimaryFails() {
        val rel = Updater.parseUpdateJson(updateJson)!!
        var primaryCalls = 0
        val found = Updater.fetchLatest(
            primary = { primaryCalls++; null },
            fallback = { rel },
        )
        assertEquals(rel, found)
        assertEquals(1, primaryCalls)
    }

    @Test fun retryOnceThenFailedNotUpToDate() {
        var calls = 0
        val found = Updater.fetchLatest(
            primary = { calls++; null },
            fallback = { calls++; null },
        )
        assertNull(found)
        assertEquals(4, calls) // primary+fallback, retried once
        // Failure must never be reported as up-to-date.
        assertEquals(
            Updater.CheckResult.Failed,
            Updater.decide(found, "1.0.2-beta", 45),
        )
    }

    @Test fun retrySucceedsOnSecondAttempt() {
        val rel = Updater.parseUpdateJson(updateJson)!!
        var attempts = 0
        val found = Updater.fetchLatest(
            primary = { attempts++; if (attempts == 2) rel else null },
            fallback = { null },
        )
        assertEquals(rel, found)
    }
}
