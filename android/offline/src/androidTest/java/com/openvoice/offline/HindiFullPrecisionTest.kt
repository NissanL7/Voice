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

@RunWith(AndroidJUnit4::class)
class HindiFullPrecisionTest {
    private fun views(v: View): List<View> = listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { views(v.getChildAt(it)) } else emptyList()
    private fun waitFor(scenario: ActivityScenario<MainActivity>, wanted: String, timeout: Long = 120_000) {
        val end = System.currentTimeMillis() + timeout
        while (System.currentTimeMillis() < end) {
            var labels = emptyList<String>()
            scenario.onActivity { labels = views(it.window.decorView).filterIsInstance<TextView>().map { t -> t.text.toString() } }
            labels.firstOrNull { it.startsWith("Error:") }?.let { throw AssertionError(it) }
            if (wanted in labels) return
            Thread.sleep(1000)
        }
        throw AssertionError("Timed out waiting for $wanted")
    }
    @Test fun fullPrecisionHindiDownloadAndRealConversion() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            waitFor(scenario, "Ready. Choose a reference and enter text.")
            scenario.onActivity { activity ->
                views(activity.window.decorView).filterIsInstance<Button>().first { it.text.toString().equals("Download Hindi full-precision model", true) }.performClick()
            }
            waitFor(scenario, "Hindi full-precision model installed. Select Hindi — full precision.", 1_200_000)
            scenario.onActivity { activity ->
                val all = views(activity.window.decorView)
                all.filterIsInstance<CheckBox>().first().isChecked = true
                all.filterIsInstance<EditText>().first().setText("नमस्ते, आज का दिन अच्छा है।")
                all.filterIsInstance<Spinner>().first().setSelection(3)
                all.filterIsInstance<Button>().first { it.text.toString().equals("Generate on phone", true) }.performClick()
            }
            waitFor(scenario, "Finished. Play or export your AI-generated audio.", 900_000)
            scenario.onActivity { activity ->
                val wav = File(activity.filesDir, "generated.wav").readBytes()
                assertTrue(wav.size > 1000 && String(wav, 0, 4) == "RIFF")
            }
        }
    }
}
