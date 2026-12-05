package com.openvoice.offline

import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.Spinner
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Runs the public UI against actual downloaded Hindi and OpenVoice models, never a fixture output. */
@RunWith(AndroidJUnit4::class)
class HindiIntegrationTest {
    private fun views(root: View): List<View> = listOf(root) + if (root is ViewGroup)
        (0 until root.childCount).flatMap { views(root.getChildAt(it)) } else emptyList()

    private fun waitFor(scenario: ActivityScenario<MainActivity>, wanted: String, timeoutMs: Long = 120_000) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            var labels = emptyList<String>()
            scenario.onActivity { a -> labels = views(a.window.decorView).filterIsInstance<TextView>().map { it.text.toString() } }
            if (labels.any { it == wanted }) return
            val error = labels.firstOrNull { it.startsWith("Error:") }
            if (error != null) throw AssertionError(error)
            Thread.sleep(1000)
        }
        throw AssertionError("Timed out waiting for $wanted")
    }
    @Test fun hindiDownloadAndGenerationWithSelectedPitch() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            waitFor(scenario, "Ready. Choose a reference WAV and enter English text.")
            scenario.onActivity { activity ->
                val all = views(activity.window.decorView)
                all.filterIsInstance<Button>().first { it.text.toString().equals("Download Hindi model", true) }.performClick()
            }
            waitFor(scenario, "Hindi model installed. Select Hindi and enter Devanagari text.", 1_200_000)
            scenario.onActivity { activity ->
                val all = views(activity.window.decorView)
                val text = "नमस्ते दुनिया। आज का दिन बहुत सुंदर है।"
                val edit = all.filterIsInstance<EditText>().first()
                edit.setText(text)
                edit.setSelection(0, text.indexOf(' '))
                all.filterIsInstance<CheckBox>().first().isChecked = true
                all.filterIsInstance<Button>().first { it.text.toString().equals("Mark selected words for pitch", true) }.performClick()
                assertTrue(all.filterIsInstance<TextView>().any { it.text.toString().startsWith("Marked ") })
                val spinners = all.filterIsInstance<Spinner>()
                assertEquals(2, spinners.size)
                spinners[0].setSelection(1) // Hindi
                spinners[1].setSelection(1) // higher pitch, selected phrase only
                all.filterIsInstance<Button>().first { it.text.toString().equals("Generate on phone", true) }.performClick()
            }
            waitFor(scenario, "Finished. Play or export your AI-generated audio.", 900_000)
            scenario.onActivity { activity ->
                val wav = File(activity.filesDir, "generated.wav").readBytes()
                assertTrue("Expected generated RIFF WAV", wav.size > 1000 && String(wav, 0, 4) == "RIFF")
                views(activity.window.decorView).filterIsInstance<Button>().first { it.text.toString().equals("Play last output", true) }.performClick()
            }
            waitFor(scenario, "Playing generated audio.")
        }
    }
}
