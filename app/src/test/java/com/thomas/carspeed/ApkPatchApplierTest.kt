package com.thomas.carspeed

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.zip.GZIPOutputStream

class ApkPatchApplierTest {
    @get:Rule
    val tempDir = TemporaryFolder()

    @Test
    fun appliesCopyAndInsertPatchAndVerifiesSha256() {
        val oldData = ("HEADER-OLD-" + "A".repeat(4096) + "-TAIL-OLD").toByteArray(Charsets.UTF_8)
        val newData = ("HEADER-NEW-" + "A".repeat(4096) + "-EXTRA-NEW").toByteArray(Charsets.UTF_8)
        val oldFile = tempDir.newFile("old.apk").apply { writeBytes(oldData) }
        val outFile = File(tempDir.root, "out.apk")
        val patchFile = tempDir.newFile("test.cpatch")

        val copyOffset = "HEADER-OLD-".length.toLong()
        val copyLength = 4096
        writePatch(
            patchFile = patchFile,
            oldData = oldData,
            newData = newData,
            ops = listOf(
                Op.Insert("HEADER-NEW-".toByteArray(Charsets.UTF_8)),
                Op.Copy(copyOffset, copyLength),
                Op.Insert("-EXTRA-NEW".toByteArray(Charsets.UTF_8))
            )
        )

        val expectedSha = sha256Hex(newData)
        ApkPatchApplier.apply(oldFile, patchFile, outFile, expectedNewSha256 = "sha256:$expectedSha")
        assertArrayEquals(newData, outFile.readBytes())
        assertEquals(expectedSha, ApkPatchApplier.sha256File(outFile))
    }

    @Test(expected = IOException::class)
    fun rejectsMismatchedOldApk() {
        val oldData = "OLD-1234567890".toByteArray()
        val newData = "NEW-1234567890".toByteArray()
        val wrongOld = tempDir.newFile("wrong.apk").apply { writeBytes("BAD-1234567890".toByteArray()) }
        val outFile = File(tempDir.root, "out2.apk")
        val patchFile = tempDir.newFile("bad.cpatch")

        writePatch(
            patchFile = patchFile,
            oldData = oldData,
            newData = newData,
            ops = listOf(Op.Insert(newData))
        )
        ApkPatchApplier.apply(wrongOld, patchFile, outFile)
    }

    private sealed class Op {
        data class Copy(val offset: Long, val length: Int) : Op()
        data class Insert(val data: ByteArray) : Op()
    }

    private fun writePatch(patchFile: File, oldData: ByteArray, newData: ByteArray, ops: List<Op>) {
        val raw = ByteArrayOutputStream()
        DataOutputStream(raw).use { dos ->
            dos.write("CSPATCH1".toByteArray(Charsets.US_ASCII))
            dos.writeLong(oldData.size.toLong())
            dos.writeLong(newData.size.toLong())
            dos.write(MessageDigest.getInstance("SHA-256").digest(oldData))
            dos.write(MessageDigest.getInstance("SHA-256").digest(newData))
            for (op in ops) {
                when (op) {
                    is Op.Copy -> {
                        dos.writeByte(1)
                        dos.writeLong(op.offset)
                        dos.writeInt(op.length)
                    }
                    is Op.Insert -> {
                        dos.writeByte(2)
                        dos.writeInt(op.data.size)
                        dos.write(op.data)
                    }
                }
            }
            dos.writeByte(0)
        }
        GZIPOutputStream(FileOutputStream(patchFile)).use { gz ->
            gz.write(raw.toByteArray())
        }
    }

    private fun sha256Hex(data: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }
}
