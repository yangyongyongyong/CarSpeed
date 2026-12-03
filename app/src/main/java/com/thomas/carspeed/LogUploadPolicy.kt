package com.thomas.carspeed

import java.security.MessageDigest
import java.util.Base64
import java.util.Locale
import java.util.UUID

/** 纯 Kotlin 日志上传约束与请求体构造，便于离线单测校验。 */
internal object LogUploadPolicy {
    const val ENDPOINT = "https://carspeedlog.mq.lucadesign.uk/v1/logs"
    const val MAX_ARCHIVE_BYTES = 1_800_000
    const val MAX_NOTE_CHARS = 800
    const val MIN_NOTE_CHARS = 4
    private const val MAX_META_CHARS = 80

    private val INSTALL_ID_REGEX = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")
    private val DEVICE_UID_REGEX = Regex("^CSP-[0-9A-F]{4}(?:-[0-9A-F]{4}){4}$")
    private val SHA256_REGEX = Regex("^[0-9a-f]{64}$")

    fun newInstallId(): String = UUID.randomUUID().toString().lowercase(Locale.ROOT)

    fun validInstallId(value: String?): Boolean = value != null && INSTALL_ID_REGEX.matches(value)

    fun validDeviceUid(value: String?): Boolean = value != null && DEVICE_UID_REGEX.matches(value)

    fun validIssueDescription(value: String?): Boolean = sanitizeNote(value).length >= MIN_NOTE_CHARS

    fun sanitizeNote(value: String?): String {
        if (value == null) return ""
        val cleaned = value
            .replace(Regex("[\\p{Cntrl}&&[^\\r\\n\\t]]"), "")
            .replace("\r\n", "\n")
            .replace('\r', '\n')
            .trim()
        return if (cleaned.length <= MAX_NOTE_CHARS) cleaned else cleaned.substring(0, MAX_NOTE_CHARS)
    }

    fun sanitizeMeta(value: String?): String {
        if (value == null) return "unknown"
        val cleaned = value.replace(Regex("[\\p{Cntrl}]"), " ").replace(Regex("\\s+"), " ").trim()
        if (cleaned.isEmpty()) return "unknown"
        return if (cleaned.length <= MAX_META_CHARS) cleaned else cleaned.substring(0, MAX_META_CHARS)
    }

    fun validateArchive(archive: ByteArray?) {
        if (archive == null || archive.size < 22 || !isZip(archive)) {
            throw IllegalArgumentException("日志包不是有效 ZIP")
        }
        if (archive.size > MAX_ARCHIVE_BYTES) {
            throw IllegalArgumentException("日志包超过 1.8 MB，请先清理旧日志后重试")
        }
    }

    fun archiveVersionTag(versionName: String?, versionCode: Long): String {
        var name = versionName.orEmpty().trim()
        if (name.isEmpty()) name = "unknown"
        name = name.replace(Regex("[^A-Za-z0-9._-]"), "-")
            .replace(Regex("-+"), "-")
            .replace(Regex("^-+|-+$"), "")
        if (name.isEmpty()) name = "unknown"
        if (name.length > 40) name = name.substring(0, 40)
        return String.format(Locale.ROOT, "v%s-%d", name, versionCode.coerceAtLeast(0L))
    }

    fun isZip(data: ByteArray?): Boolean {
        return data != null && data.size >= 4 &&
            data[0] == 0x50.toByte() && data[1] == 0x4B.toByte() &&
            (data[2] == 0x03.toByte() || data[2] == 0x05.toByte() || data[2] == 0x07.toByte()) &&
            (data[3] == 0x04.toByte() || data[3] == 0x06.toByte() || data[3] == 0x08.toByte())
    }

    fun deriveDeviceUid(material: String?): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest((material ?: "").toByteArray(Charsets.UTF_8))
        val hex = digest.joinToString("") { b -> String.format(Locale.ROOT, "%02x", b.toInt() and 0xFF) }
        val prefix = hex.substring(0, 20).uppercase(Locale.ROOT)
        return "CSP-${prefix.substring(0, 4)}-${prefix.substring(4, 8)}-${prefix.substring(8, 12)}-${prefix.substring(12, 16)}-${prefix.substring(16, 20)}"
    }

    fun buildRequestJson(
        installId: String,
        deviceUid: String,
        note: String,
        appVersion: String,
        versionCode: Int,
        androidRelease: String,
        brand: String,
        model: String,
        archiveName: String,
        archive: ByteArray,
        archiveSha256: String
    ): String {
        validateArchive(archive)
        require(validInstallId(installId)) { "安装 ID 无效" }
        require(validDeviceUid(deviceUid)) { "本机日志 UID 无效" }
        require(validIssueDescription(note)) { "请填写至少 4 个字符的异常现象" }
        val safeSha = archiveSha256.lowercase(Locale.ROOT)
        require(SHA256_REGEX.matches(safeSha)) { "日志校验值无效" }
        val safeAppVersion = sanitizeMeta(appVersion)
        require(safeAppVersion != "unknown" && versionCode > 0) { "缺少可核对的 App 版本，已拒绝上传" }
        val encodedZip = Base64.getEncoder().encodeToString(archive)
        return buildString {
            append('{')
            append("\"schema\":1,")
            append("\"installId\":\"").append(jsonEscape(installId)).append("\",")
            append("\"deviceUid\":\"").append(jsonEscape(deviceUid)).append("\",")
            append("\"note\":\"").append(jsonEscape(sanitizeNote(note))).append("\",")
            append("\"appVersion\":\"").append(jsonEscape(safeAppVersion)).append("\",")
            append("\"versionCode\":").append(versionCode).append(',')
            append("\"androidRelease\":\"").append(jsonEscape(sanitizeMeta(androidRelease))).append("\",")
            append("\"brand\":\"").append(jsonEscape(sanitizeMeta(brand))).append("\",")
            append("\"model\":\"").append(jsonEscape(sanitizeMeta(model))).append("\",")
            append("\"archiveName\":\"").append(jsonEscape(sanitizeMeta(archiveName))).append("\",")
            append("\"archiveSha256\":\"").append(safeSha).append("\",")
            append("\"archiveBase64\":\"").append(encodedZip).append('"')
            append('}')
        }
    }

    fun jsonEscape(value: String?): String {
        if (value == null) return ""
        val out = StringBuilder(value.length + 16)
        for (ch in value) {
            when (ch) {
                '"' -> out.append("\\\"")
                '\\' -> out.append("\\\\")
                '\b' -> out.append("\\b")
                '\u000C' -> out.append("\\f")
                '\n' -> out.append("\\n")
                '\r' -> out.append("\\r")
                '\t' -> out.append("\\t")
                else -> if (ch.code < 0x20) {
                    out.append(String.format(Locale.ROOT, "\\u%04x", ch.code))
                } else {
                    out.append(ch)
                }
            }
        }
        return out.toString()
    }
}
