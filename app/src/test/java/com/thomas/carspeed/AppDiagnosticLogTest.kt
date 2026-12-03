package com.thomas.carspeed

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppDiagnosticLogTest {
    @Test
    fun format_report_includes_metadata_crash_and_masked_keys() {
        val report = AppDiagnosticLog.formatReport(
            versionName = "1.5.20",
            versionCode = 154,
            packageName = "com.thomas.carspeed",
            sha1 = "12:01:AF",
            deviceInfo = "vivo iQOO / Android 15",
            privacyAgreed = true,
            providerMode = "amap_first",
            amapOverrideMasked = "abcd…1234",
            amapBundledMasked = "未配置",
            amapEffectiveReady = true,
            baiduAkMasked = "未配置",
            baiduSkConfigured = false,
            radarActive = false,
            plannedRouteSummary = "公司 (2条路线)",
            updateStatus = "已是最新版本",
            lastCrash = "java.lang.NullPointerException: test",
            recentEvents = listOf("2026-12-03 [RadarQuery] onCreate start"),
            radarTraceTail = listOf("时间,事件,...")
        )
        assertTrue(report.contains("v1.5.20 (154)"))
        assertTrue(report.contains("com.thomas.carspeed"))
        assertTrue(report.contains("abcd…1234"))
        assertTrue(report.contains("java.lang.NullPointerException: test"))
        assertTrue(report.contains("[RadarQuery] onCreate start"))
        assertTrue(report.contains("最近雷达留档"))
        assertFalse(report.contains("1234567890abcdef"))
    }
}
