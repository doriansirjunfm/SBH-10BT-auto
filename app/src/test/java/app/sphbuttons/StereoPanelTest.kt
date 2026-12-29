package app.sphbuttons

import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.geometry.Offset
import app.sphbuttons.crp.CrpSession
import app.sphbuttons.ui.AppState
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.PipedInputStream
import java.io.PipedOutputStream

/** The car screen's Stereo panel against the pretend stereo: radio and sound controls. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [37], qualifiers = "w411dp-h1500dp-port-xxhdpi")
class StereoPanelTest {
    @get:Rule
    val rule = createAndroidComposeRule<CarActivity>()
    private lateinit var stereo: FakeStereo
    private lateinit var session: CrpSession

    @Before
    fun connect() {
        TestReset.all()
        AppState.tickerEnabled = false
        val toStereo = PipedOutputStream()
        val stereoIn = PipedInputStream(toStereo, 65536)
        val toPhone = PipedOutputStream()
        val phoneIn = PipedInputStream(toPhone, 65536)
        stereo = FakeStereo(stereoIn, toPhone).apply { sound = true; source = 0 }
        Thread(stereo, "fake-stereo").apply { isDaemon = true }.start()
        val cfg = CrpSession.Config().apply { startDelayMs = 10; keepAliveMs = 300; idleTimeoutMs = 60_000 }
        session = CrpSession(phoneIn, toStereo, object : CrpSession.Listener {
            override fun onLog(line: String) {}
            override fun onState(state: String) {}
            override fun onInfo(key: String, value: String) {}
            override fun onButton(name: String) {}
            override fun onAppStart(text: String) {}
            override fun onSessionStarted(s: CrpSession) {
                Hub.session = s
                Hub.send("sound") { it.requestAudioSettings() }
                Hub.send("settings") { it.requestAllSettings() }
                Hub.send("radio") { it.switchSource(CrpSession.SOURCE_RADIO) }
            }
            override fun onStereoStateChanged() = AppState.bump()
        }, cfg)
        Thread({ try { session.run() } catch (_: Exception) {} }, "crp").apply { isDaemon = true }.start()
        val until = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < until && !(session.isStarted && session.audio.loudness >= 0 && session.tuner.station.isNotEmpty()
                && session.settings.value("radio_af") != null)) Thread.sleep(20)
        assertTrue("connected and read", session.audio.loudness >= 0 && session.tuner.station == "KQED")
        AppState.bump()
    }

    @After
    fun close() {
        session.close()
        Hub.session = null
    }

    private fun shot(name: String) {
        rule.waitForIdle()
        val bmp = rule.onRoot().captureToImage().asAndroidBitmap()
        val dir = File(System.getProperty("shots.dir", "build/shots")).apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun waitUntil(what: String, cond: () -> Boolean) {
        val until = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < until && !cond()) { Thread.sleep(20); AppState.bump(); rule.waitForIdle() }
        assertTrue(what, cond())
    }

    @Test
    @Config(qualifiers = "w411dp-h5200dp-port-xxhdpi")
    fun allSettingsOnTheStereoPanel() {
        rule.onNodeWithContentDescription("Stereo").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Super Todoroki (bass)").assertExists()
        rule.onNodeWithText("Key and display colour").assertExists()
        rule.onNodeWithText("Store the strongest stations as presets (BSM)").assertExists()
        shot("car2_stereo_all_settings")
        rule.onNodeWithText("Key and display colour").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Purple").performClick()
        waitUntil("colour sent") { stereo.changes["02 0B"]?.contentEquals(intArrayOf(10)) == true }
    }

    @Test
    fun stereoPanel() {
        rule.onNodeWithContentDescription("Stereo").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("98.1 MHz").assertExists()
        rule.onNodeWithText("KQED").assertExists()
        rule.onNodeWithText("Powerful").assertExists()
        shot("car2_stereo_port")
        rule.onNodeWithText("Seek").performClick()
        waitUntil("seek reached the stereo") { stereo.frequency == 98500L }
        rule.onNodeWithText("98.5 MHz").assertExists()
        rule.onAllNodesWithText("Flat")[0].performClick()
        waitUntil("flat picked") { stereo.eq == 10 }
        rule.onAllNodesWithText("High")[0].performClick()
        waitUntil("loudness high") { stereo.loudness == 3 }
        rule.onNodeWithText("Custom 1").performClick()
        waitUntil("custom") { stereo.eq == 11 }
        rule.onNodeWithText("12.5k").assertExists()
        // drag the lowest band to the top of the graph and the 8k band to the bottom
        val eqGraph = rule.onNode(hasContentDescription("Equalizer bands", substring = true))
        eqGraph.performTouchInput {
            down(Offset(width * 0.5f / 13, height * 0.5f)); moveTo(Offset(width * 0.5f / 13, 0f)); up()
        }
        waitUntil("50 Hz band at the top") { stereo.bands[0] == 6 }
        eqGraph.performTouchInput {
            down(Offset(width * 11.5f / 13, height * 0.5f)); moveTo(Offset(width * 11.5f / 13, height.toFloat())); up()
        }
        waitUntil("8k band at the bottom") { stereo.bands[11] == -6 }
        shot("car2_stereo_custom_eq")
        rule.onNodeWithText("Reset bands").performClick()
        waitUntil("custom flat") { stereo.bands.all { it == 0 } && stereo.eq == 11 }
        assertEquals(CarActivity.STEREO, rule.activity.panel())
    }
}
