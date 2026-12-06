package com.openvoice.offline

import android.content.Intent
import android.net.Uri
import android.widget.CheckBox
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

@RunWith(AndroidJUnit4::class)
class ReferenceImportTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val app get() = instrumentation.targetContext
    private fun fixture(name: String): File {
        val f = File(app.cacheDir, "test-$name")
        instrumentation.context.assets.open(name).use { input -> f.outputStream().use { input.copyTo(it) } }
        return f
    }
    private fun verifyWav(file: File, seconds: Double) {
        val data = file.readBytes()
        assertEquals("RIFF", String(data, 0, 4))
        assertEquals("WAVE", String(data, 8, 4))
        val header = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(1, header.getShort(22).toInt())
        assertEquals(16, header.getShort(34).toInt())
        val rate = header.getInt(24)
        assertEquals(data.size - 44, header.getInt(40))
        assertEquals(seconds, (data.size - 44).toDouble() / (rate * 2), 0.02)
        assertTrue(data.drop(44).any { it.toInt() != 0 })
    }
    @Test fun decodeTrimAndUseMp3Mp4AndWav() {
        val destination = File(app.cacheDir, "import-test.wav")
        val mp3 = fixture("reference.mp3")
        val mp4 = fixture("long-video.mp4")
        val wav = fixture("reference.wav")
        try {
            val first = ReferenceImporter.import(app, Uri.fromFile(mp3), destination)
            assertTrue(first.seconds in 6.0..60.0); assertFalse(first.trimmed)
            verifyWav(destination, first.seconds)
            val stable = destination.readBytes()
            for (bad in listOf("short.mp3", "silent.mp3", "video-only.mp4", "invalid.mp3")) {
                val badFile = fixture(bad)
                try {
                    try { ReferenceImporter.import(app, Uri.fromFile(badFile), destination); fail("Expected import failure for $bad") }
                    catch (expected: Exception) { /* expected */ }
                    assertArrayEquals("Failed import must keep old reference", stable, destination.readBytes())
                } finally { badFile.delete() }
            }
            val converted = ReferenceImporter.import(app, Uri.fromFile(mp4), destination)
            assertEquals(60.0, converted.seconds, 0.001); assertTrue(converted.trimmed)
            verifyWav(destination, converted.seconds)
            val wavResult = ReferenceImporter.import(app, Uri.fromFile(wav), destination)
            assertTrue(wavResult.seconds in 6.0..60.0); verifyWav(destination, wavResult.seconds)

            // Exercise the Activity's actual result/import path, including consent reset.
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                fun labels(v: android.view.View): List<String> = (if (v is android.widget.TextView) listOf(v.text.toString()) else emptyList()) +
                    if (v is android.view.ViewGroup) (0 until v.childCount).flatMap { labels(v.getChildAt(it)) } else emptyList()
                fun waitFor(prefix: String) {
                    val end = System.currentTimeMillis() + 120_000
                    while (System.currentTimeMillis() < end) {
                        var texts = emptyList<String>()
                        scenario.onActivity { texts = labels(it.window.decorView) }
                        texts.firstOrNull { it.startsWith("Error:") }?.let { throw AssertionError(it) }
                        if (texts.any { it.startsWith(prefix) }) return
                        Thread.sleep(500)
                    }
                    throw AssertionError("Timed out waiting for $prefix")
                }
                waitFor("Ready.")
                scenario.onActivity { activity ->
                    fun boxes(v: android.view.View): List<CheckBox> = (if (v is CheckBox) listOf(v) else emptyList()) +
                        if (v is android.view.ViewGroup) (0 until v.childCount).flatMap { boxes(v.getChildAt(it)) } else emptyList()
                    val consent = boxes(activity.window.decorView).first()
                    consent.isChecked = true
                    val method = MainActivity::class.java.getDeclaredMethod("onActivityResult", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType, Intent::class.java)
                    method.isAccessible = true
                    method.invoke(activity, 10, android.app.Activity.RESULT_OK, Intent().setData(Uri.fromFile(mp3)))
                    assertFalse(consent.isChecked)
                }
                waitFor("Reference ready:")
                val reference = File(app.filesDir, "reference.wav")
                assertArrayEquals(stable, reference.readBytes())
                // Imported MP3 is accepted by the real OpenVoice reference encoder.
                val out = File(app.cacheDir, "import-generation.wav")
                val error = NativeEngine.generate(File(app.filesDir, "models").path, File(app.filesDir, "textdata").path,
                    File(app.applicationInfo.nativeLibraryDir, "libonnxruntime.so").path, reference.path,
                    out.path, "Hello world.", "", "", 1f, 1f)
                assertEquals("", error)
                assertTrue(out.length() > 1000); out.delete()
            }
        } finally { mp3.delete(); mp4.delete(); wav.delete(); destination.delete() }
    }
}
