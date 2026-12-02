package com.thomas.carspeed

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdatePolicyTest {
    @Test
    fun parse_update_manifest_accepts_valid_carspeed_asset() {
        val manifest = """
            {
              "versionName": "1.5.18",
              "versionCode": 152,
              "apkName": "CarSpeed-v1.5.18-152.apk",
              "apkUrl": "https://github.com/yangyongyongyong/CarSpeed/releases/download/v1.5.18/CarSpeed-v1.5.18-152.apk",
              "sha256": "sha256:abcdef0123456789",
              "size": 140000000
            }
        """.trimIndent()
        val asset = AppUpdatePolicy.parseUpdateManifest(manifest)
        assertNotNull(asset)
        assertEquals("1.5.18", asset?.versionName)
        assertEquals(152, asset?.versionCode)
        assertTrue(AppUpdatePolicy.isNewer(152, 151))
        assertFalse(AppUpdatePolicy.isNewer(151, 151))
    }

    @Test
    fun parse_update_manifest_rejects_foreign_url_or_mismatched_version() {
        val foreignUrl = """
            {
              "versionName": "1.5.18",
              "versionCode": 152,
              "apkName": "CarSpeed-v1.5.18-152.apk",
              "apkUrl": "https://evil.example.com/CarSpeed-v1.5.18-152.apk",
              "sha256": "sha256:abc",
              "size": 100
            }
        """.trimIndent()
        assertNull(AppUpdatePolicy.parseUpdateManifest(foreignUrl))

        val mismatchedCode = """
            {
              "versionName": "1.5.18",
              "versionCode": 999,
              "apkName": "CarSpeed-v1.5.18-152.apk",
              "apkUrl": "https://github.com/yangyongyongyong/CarSpeed/releases/download/v1.5.18/CarSpeed-v1.5.18-152.apk",
              "sha256": "sha256:abc",
              "size": 100
            }
        """.trimIndent()
        assertNull(AppUpdatePolicy.parseUpdateManifest(mismatchedCode))
    }

    @Test
    fun parse_github_release_api_finds_versioned_apk() {
        val body = """
            {
              "draft": false,
              "prerelease": false,
              "assets": [
                {
                  "name": "CarSpeed-v1.5.18-152.apk",
                  "browser_download_url": "https://github.com/yangyongyongyong/CarSpeed/releases/download/v1.5.18/CarSpeed-v1.5.18-152.apk",
                  "size": 140000000
                }
              ]
            }
        """.trimIndent()
        val asset = AppUpdatePolicy.parseGithubReleaseApi(body)
        assertNotNull(asset)
        assertEquals(152, asset?.versionCode)
    }

    @Test
    fun check_interval_and_digest_matching_behave_safely() {
        assertTrue(AppUpdatePolicy.isCheckDue(10_000L, 0L, autoEnabled = true))
        assertFalse(AppUpdatePolicy.isCheckDue(10_000L, 5_000L, autoEnabled = true))
        assertTrue(AppUpdatePolicy.isCheckDue(AppUpdatePolicy.CHECK_INTERVAL_MS + 5_000L, 5_000L, autoEnabled = true))
        assertFalse(AppUpdatePolicy.isCheckDue(AppUpdatePolicy.CHECK_INTERVAL_MS + 5_000L, 0L, autoEnabled = false))

        assertTrue(AppUpdatePolicy.digestMatches("sha256:AbCd", "abcd"))
        assertFalse(AppUpdatePolicy.digestMatches("sha256:abcd", "1234"))
        assertEquals("CarSpeed-v1.5.18-152.apk", AppUpdatePolicy.safeFileName("../dir/CarSpeed-v1.5.18-152.apk"))
    }
}
