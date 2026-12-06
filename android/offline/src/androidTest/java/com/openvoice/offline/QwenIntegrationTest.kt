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
class QwenIntegrationTest {
    private fun views(v: View): List<View> = listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { views(v.getChildAt(it)) } else emptyList()
    private fun waitFor(scenario: ActivityScenario<MainActivity>, text: String, timeout: Long) {
        val end = System.currentTimeMillis() + timeout
        while (System.currentTimeMillis() < end) {
            var labels = emptyList<String>()
            scenario.onActivity { labels = views(it.window.decorView).filterIsInstance<TextView>().map { t -> t.text.toString() } }
            labels.firstOrNull { it.startsWith("Error:") }?.let { throw AssertionError(it) }
            if (text in labels) return
            Thread.sleep(1000)
        }
        throw AssertionError("Timed out waiting for $text")
    }
    @Test fun realQwenEnglishCloneOnDevice() {
        assertEquals(listOf("Hello world.", "This is another sentence."), QwenSynthesis.chunks("Hello world. This is another sentence."))
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            waitFor(scenario, "Ready. Choose a reference and enter text.", 120_000)
            scenario.onActivity { activity ->
                val all = views(activity.window.decorView)
                all.filterIsInstance<CheckBox>().first().isChecked = true
                all.filterIsInstance<EditText>().first().setText("Hello world.")
                all.filterIsInstance<Spinner>().first().setSelection(2)
                all.filterIsInstance<Button>().first { it.text.toString().equals("Generate on phone", true) }.performClick()
            }
            waitFor(scenario, "Finished. Play or export your AI-generated audio.", 1_200_000)
            scenario.onActivity { activity ->
                val output = File(activity.filesDir, "generated.wav").readBytes()
                assertTrue(output.size > 10000 && String(output, 0, 4) == "RIFF")
                assertTrue(output.drop(44).any { it.toInt() != 0 })
                assertFalse(File(activity.filesDir, "qwen-reference.tmp.json").exists())
                views(activity.window.decorView).filterIsInstance<Button>().first { it.text.toString().equals("Play last output", true) }.performClick()
            }
            waitFor(scenario, "Playing generated audio.", 60_000)
        }
    }
}
