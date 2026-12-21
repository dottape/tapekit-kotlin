package dev.dottape.tapekit

import android.app.Activity
import android.app.Instrumentation
import android.os.Bundle
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Run on a device with am instrument. Builds a tiny stereo archive locally. */
class ReaderCheck : Instrumentation() {
    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        start()
    }

    override fun onStart() {
        val file = File.createTempFile("test", ".tape", targetContext.cacheDir)
        try {
            checkStereoAndRejections(file)
            finish(Activity.RESULT_OK, Bundle().apply { putString("result", "PASS") })
        } catch (problem: Throwable) {
            finish(Activity.RESULT_CANCELED, Bundle().apply { putString("error", problem.stackTraceToString()) })
        } finally {
            file.delete()
        }
    }

    private fun checkStereoAndRejections(file: File) {
        val wav = ByteBuffer.allocate(44 + 32).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()).putInt(capacity() - 8).put("WAVEfmt ".toByteArray())
            putInt(16).putShort(1).putShort(2).putInt(8000).putInt(32000).putShort(4).putShort(16)
            put("data".toByteArray()).putInt(32)
            repeat(8) { putShort(100).putShort(-200) }
        }.array()
        val digest = MessageDigest.getInstance("SHA-256").digest(wav).joinToString("") { "%02x".format(it) }
        val manifest = """
            {"version":"0.1","profile":"self-contained","editionId":"test","title":"Test","publisher":"Test",
            "sideCapacityMs":900000,"assets":{"a":{"path":"audio/a.wav","mediaType":"audio/wav",
            "sha256":"$digest","byteLength":76}},"sides":[{"label":"A","items":[
            {"kind":"silence","durationMs":1},{"kind":"track","asset":"a","title":"Tone","durationMs":1}]},
            {"label":"B","items":[{"kind":"silence","durationMs":1}]}]}
        """.trimIndent()
        fun write(json: String) {
            ZipOutputStream(file.outputStream()).use { zip ->
                for ((name, data) in listOf("manifest.json" to json.toByteArray(), "audio/a.wav" to wav)) {
                    zip.putNextEntry(ZipEntry(name).apply {
                        method = ZipEntry.STORED
                        size = data.size.toLong()
                        compressedSize = size
                        crc = CRC32().apply { update(data) }.value
                    })
                    zip.write(data)
                    zip.closeEntry()
                }
            }
        }
        write(manifest)
        val tape = Tape.read(file)
        check(tape.cover == null && tape.sequence(0) == listOf("Tone"))
        check(tape.spine == null && tape.booklet.isEmpty())
        check(tape.sample(0, 7, 0).toInt() == 0 && tape.sample(0, 16, 0).toInt() == 0)
        check(tape.sample(0, 8, 0).toInt() == 100 && tape.sample(0, 15, 1).toInt() == -200)
        check(tape.titleAt(0, 1) == "Tone" && tape.titleAt(0, 2) == null && tape.titleAt(1, 0) == null)
        check(file.delete())
        write(manifest.replace(digest, "0".repeat(64)))
        check(runCatching { Tape.read(file) }.isFailure)
        for (extra in listOf("policy", "certification", "credits", "title")) {
            write(manifest.replaceFirst("{", "{\"$extra\":{},"))
            check(runCatching { Tape.read(file) }.isFailure)
        }
    }
}
