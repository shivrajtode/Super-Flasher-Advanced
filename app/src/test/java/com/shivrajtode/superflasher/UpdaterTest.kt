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
}
