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

    @Test
    fun parse_update_plan_selects_arm64_and_matching_patch() {
        val manifest = """
            {
              "versionName": "1.5.22",
              "versionCode": 156,
              "apkName": "CarSpeed-v1.5.22-156.apk",
              "apkUrl": "https://github.com/yangyongyongyong/CarSpeed/releases/download/v1.5.22/CarSpeed-v1.5.22-156.apk",
              "sha256": "sha256:univsha",
              "size": 132000000,
              "arm64": {
                "apkName": "CarSpeed-v1.5.22-156-arm64.apk",
                "apkUrl": "https://github.com/yangyongyongyong/CarSpeed/releases/download/v1.5.22/CarSpeed-v1.5.22-156-arm64.apk",
                "sha256": "sha256:arm64sha",
                "size": 86000000
              },
              "patches": [
                {
                  "fromVersionCode": 155,
                  "fromSha256": "sha256:old155sha",
                  "target": "universal",
                  "patchName": "CarSpeed-patch-155-univ-to-156-universal.cpatch",
                  "patchUrl": "https://github.com/yangyongyongyong/CarSpeed/releases/download/v1.5.22/CarSpeed-patch-155-univ-to-156-universal.cpatch",
                  "patchSha256": "sha256:p1sha",
                  "patchSize": 3200000
                },
                {
                  "fromVersionCode": 155,
                  "fromSha256": "sha256:old155sha",
                  "target": "arm64",
                  "patchName": "CarSpeed-patch-155-univ-to-156-arm64.cpatch",
                  "patchUrl": "https://github.com/yangyongyongyong/CarSpeed/releases/download/v1.5.22/CarSpeed-patch-155-univ-to-156-arm64.cpatch",
                  "patchSha256": "sha256:p2sha",
                  "patchSize": 3100000
                }
              ]
            }
        """.trimIndent()
        val plan = AppUpdatePolicy.parseUpdatePlan(manifest)
        assertNotNull(plan)
        val arm64Full = AppUpdatePolicy.selectFullAsset(plan!!, arrayOf("arm64-v8a", "armeabi-v7a"))
        assertEquals("CarSpeed-v1.5.22-156-arm64.apk", arm64Full.name)
        val armeabiFull = AppUpdatePolicy.selectFullAsset(plan, arrayOf("armeabi-v7a"))
        assertEquals("CarSpeed-v1.5.22-156.apk", armeabiFull.name)

        val arm64Patch = AppUpdatePolicy.selectPatch(plan, 155, "old155sha", arrayOf("arm64-v8a"))
        assertEquals("CarSpeed-patch-155-univ-to-156-arm64.cpatch", arm64Patch?.patchName)
        val univPatch = AppUpdatePolicy.selectPatch(plan, 155, "old155sha", arrayOf("armeabi-v7a"))
        assertEquals("CarSpeed-patch-155-univ-to-156-universal.cpatch", univPatch?.patchName)
        assertNull(AppUpdatePolicy.selectPatch(plan, 155, "wrongsha", arrayOf("arm64-v8a")))
    }
}
