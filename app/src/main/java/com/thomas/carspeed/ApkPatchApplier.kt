package com.thomas.carspeed

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.GZIPInputStream

/**
 * 纯 Kotlin 增量补丁合成器（CSPATCH1 格式）：
 * 根据本机已安装的旧版 APK 与紧凑差量补丁流式合成完整新版 APK，并校验输入/输出 SHA-256。
 */
internal object ApkPatchApplier {
    private val MAGIC = byteArrayOf(
        'C'.code.toByte(),
        'S'.code.toByte(),
        'P'.code.toByte(),
        'A'.code.toByte(),
        'T'.code.toByte(),
        'C'.code.toByte(),
        'H'.code.toByte(),
        '1'.code.toByte()
    )
    private const val OP_EOF = 0
    private const val OP_COPY = 1
    private const val OP_INSERT = 2
    private const val BUFFER_BYTES = 64 * 1024

    fun sha256File(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        BufferedInputStream(FileInputStream(file), BUFFER_BYTES).use { input ->
            val buf = ByteArray(BUFFER_BYTES)
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                digest.update(buf, 0, n)
            }
        }
        return toHex(digest.digest())
    }

    /**
     * 从 [oldApk] 与 [patchFile] 合成 [outApk]。
     * 若传入 [expectedNewSha256]，合成完成后会校验全包 SHA-256 完全一致。
     */
    fun apply(
        oldApk: File,
        patchFile: File,
        outApk: File,
        expectedNewSha256: String? = null
    ) {
        if (!oldApk.isFile) throw IOException("找不到本地旧版安装包")
        if (!patchFile.isFile) throw IOException("增量补丁文件不存在")

        val actualOldSha = sha256File(oldApk)
        val outDigest = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(BUFFER_BYTES)

        DataInputStream(BufferedInputStream(GZIPInputStream(FileInputStream(patchFile)), BUFFER_BYTES)).use { patch ->
            val magic = ByteArray(MAGIC.size)
            patch.readFully(magic)
            if (!magic.contentEquals(MAGIC)) {
                throw IOException("增量补丁格式不支持")
            }
            val expectedOldSize = patch.readLong()
            val expectedNewSize = patch.readLong()
            if (expectedOldSize <= 0L || expectedNewSize <= 0L || expectedNewSize > AppUpdatePolicy.MAX_APK_BYTES) {
                throw IOException("增量补丁大小声明异常")
            }
            if (oldApk.length() != expectedOldSize) {
                throw IOException("本地旧包大小与补丁不匹配")
            }
            val oldShaBytes = ByteArray(32)
            val newShaBytes = ByteArray(32)
            patch.readFully(oldShaBytes)
            patch.readFully(newShaBytes)
            val expectedOldSha = toHex(oldShaBytes)
            val headerNewSha = toHex(newShaBytes)
            if (!actualOldSha.equals(expectedOldSha, ignoreCase = true)) {
                throw IOException("本地旧包校验和与补丁基线不一致")
            }
            if (!expectedNewSha256.isNullOrBlank() &&
                !AppUpdatePolicy.digestMatches(expectedNewSha256, headerNewSha)
            ) {
                throw IOException("补丁目标校验和与清单不一致")
            }

            var written = 0L
            RandomAccessFile(oldApk, "r").use { raf ->
                BufferedOutputStream(FileOutputStream(outApk), BUFFER_BYTES).use { out ->
                    loop@ while (true) {
                        val op = patch.read()
                        if (op < 0) throw IOException("增量补丁意外截断")
                        when (op) {
                            OP_EOF -> break@loop
                            OP_COPY -> {
                                val oldOff = patch.readLong()
                                val len = patch.readInt().toLong() and 0xFFFF_FFFFL
                                if (oldOff < 0L || len <= 0L || oldOff + len > expectedOldSize) {
                                    throw IOException("增量补丁 COPY 越界")
                                }
                                if (written + len > expectedNewSize) {
                                    throw IOException("增量合成超出目标包大小")
                                }
                                raf.seek(oldOff)
                                var remaining = len
                                while (remaining > 0L) {
                                    val chunk = minOf(remaining, buf.size.toLong()).toInt()
                                    raf.readFully(buf, 0, chunk)
                                    out.write(buf, 0, chunk)
                                    outDigest.update(buf, 0, chunk)
                                    remaining -= chunk
                                }
                                written += len
                            }
                            OP_INSERT -> {
                                val len = patch.readInt().toLong() and 0xFFFF_FFFFL
                                if (len <= 0L || written + len > expectedNewSize) {
                                    throw IOException("增量补丁 INSERT 长度异常")
                                }
                                var remaining = len
                                while (remaining > 0L) {
                                    val chunk = minOf(remaining, buf.size.toLong()).toInt()
                                    patch.readFully(buf, 0, chunk)
                                    out.write(buf, 0, chunk)
                                    outDigest.update(buf, 0, chunk)
                                    remaining -= chunk
                                }
                                written += len
                            }
                            else -> throw IOException("未知补丁指令: $op")
                        }
                    }
                    out.flush()
                }
            }
            if (written != expectedNewSize) {
                throw IOException("增量合成大小不一致：期望 $expectedNewSize，实际 $written")
            }
            val actualNewSha = toHex(outDigest.digest())
            if (!actualNewSha.equals(headerNewSha, ignoreCase = true)) {
                throw IOException("增量合成包 SHA-256 校验失败")
            }
        }
    }

    private fun toHex(bytes: ByteArray): String =
        bytes.joinToString("") { b -> String.format(Locale.ROOT, "%02x", b.toInt() and 0xFF) }
}
