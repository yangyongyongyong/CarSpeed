package com.thomas.carspeed

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest

class LogUploadPolicyTest {
    @Test
    fun deriveDeviceUidHasCspPrefixAndIsDeterministic() {
        val a = LogUploadPolicy.deriveDeviceUid("CarSpeed|com.thomas.carspeed|id1")
        val b = LogUploadPolicy.deriveDeviceUid("CarSpeed|com.thomas.carspeed|id1")
        assertEquals(a, b)
        assertTrue(LogUploadPolicy.validDeviceUid(a))
        assertTrue(a.startsWith("CSP-"))
        assertFalse(LogUploadPolicy.validDeviceUid("GPK-1234-ABCD-5678-EF90-1234"))
    }

    @Test
    fun buildRequestJsonProducesValidPayload() {
        val fakeZip = ByteArray(24)
        fakeZip[0] = 0x50
        fakeZip[1] = 0x4B
        fakeZip[2] = 0x03
        fakeZip[3] = 0x04
        val sha = MessageDigest.getInstance("SHA-256").digest(fakeZip)
            .joinToString("") { "%02x".format(it) }
        val uid = LogUploadPolicy.deriveDeviceUid("CarSpeed|test")
        val installId = LogUploadPolicy.newInstallId()
        val json = LogUploadPolicy.buildRequestJson(
            installId = installId,
            deviceUid = uid,
            note = "点击查路线跳回首页",
            appVersion = "1.5.21",
            versionCode = 155,
            androidRelease = "16",
            brand = "vivo",
            model = "iQOO",
            archiveName = "CarSpeed-logs-v1.5.21-155.zip",
            archive = fakeZip,
            archiveSha256 = sha
        )
        assertTrue(json.contains("\"schema\":1"))
        assertTrue(json.contains("\"deviceUid\":\"$uid\""))
        assertTrue(json.contains("\"versionCode\":155"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsNonZipArchive() {
        LogUploadPolicy.validateArchive("not-a-zip-file-at-all-12345".toByteArray())
    }
}
