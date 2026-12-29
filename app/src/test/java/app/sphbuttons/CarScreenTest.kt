package app.sphbuttons

import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.size
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import app.sphbuttons.ui.AppState
import app.sphbuttons.ui.CarTheme
import app.sphbuttons.ui.Knob
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Renders of the car screen with sample data. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [37])
class CarScreenRenderTest {
    @get:Rule
    val rule = createAndroidComposeRule<CarActivity>()

    @Before
    fun data() {
        TestReset.all()
        AppState.tickerEnabled = false
        val app = RuntimeEnvironment.getApplication()
        TestData.apps(app)
        Actions.prefs(app).edit().putString("home_address", "12 Elm St").apply()
        TestData.music(app, true)
        TestData.navigation()
        TestData.messages(app)
        AppState.bump()
    }

    private fun shot(name: String) {
        rule.waitForIdle()
        val bmp = rule.onRoot().captureToImage().asAndroidBitmap()
        val dir = File(System.getProperty("shots.dir", "build/shots")).apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun panels(suffix: String) {
        for (p in listOf(CarActivity.HOME, CarActivity.MEDIA, CarActivity.MESSAGES, CarActivity.PHONE, CarActivity.APPS)) {
            rule.runOnUiThread { rule.activity.show(p) }
            shot("car2_${p}_$suffix")
        }
        rule.runOnUiThread { rule.activity.confirmReply(Conversations.recent()[0], "Great, I'll grab us coffee on the way") }
        shot("car2_reply_$suffix")
    }

    @Test
    @Config(qualifiers = "w411dp-h891dp-port-xxhdpi")
    fun portrait() = panels("port")

    @Test
    @Config(qualifiers = "w891dp-h411dp-land-xxhdpi")
    fun landscape() = panels("land")

    @Test
    @Config(qualifiers = "w891dp-h411dp-land-xxhdpi")
    fun callInLandscape() {
        val app = RuntimeEnvironment.getApplication()
        fun pi(n: Int) = android.app.PendingIntent.getBroadcast(app, n, android.content.Intent("x$n"), android.app.PendingIntent.FLAG_IMMUTABLE)
        fun action(t: String, n: Int) = android.app.Notification.Action.Builder(android.graphics.drawable.Icon.createWithResource(app, android.R.drawable.ic_menu_call), t, pi(n)).build()
        val n = android.app.Notification.Builder(app, "c").setSmallIcon(android.R.drawable.sym_action_call)
            .setCategory(android.app.Notification.CATEGORY_CALL).setContentTitle("Alex Rivera").build()
        n.actions = arrayOf(action("Hang up", 1), action("Speaker", 2), action("Mute", 3))
        rule.runOnUiThread {
            CallWatcher.onPosted(app, android.service.notification.StatusBarNotification("com.samsung.android.dialer", "d", 1, null,
                android.os.Process.myUid(), 0, 0, n, android.os.Process.myUserHandle(), System.currentTimeMillis()))
            rule.activity.show(CarActivity.HOME)
        }
        rule.waitForIdle()
        rule.onNodeWithText("Hang up").assertExists()
        shot("car2_call_land")
        rule.runOnUiThread { CallScreen.quit(app) }
    }

    @Test
    @Config(qualifiers = "w411dp-h891dp-port-xxhdpi")
    fun knobRing() {
        val a = rule.activity
        var guard = 0
        while (a.knobFocus() != "Pause" && guard++ < 40) {
            rule.runOnUiThread { a.rotary("KNOB_RIGHT") }
            rule.waitForIdle()
        }
        assertEquals("knob reaches the play button on a real-phone render (touch mode)", "Pause", a.knobFocus())
        shot("car2_knob_port")
    }
}

/** Behavior of the Compose car screen: rail, voice replies, knob. Runs on every Android version tested. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp-port-xxhdpi")
class CarScreenTest {
    @get:Rule
    val rule = createAndroidComposeRule<CarActivity>()
    private val app get() = RuntimeEnvironment.getApplication()

    @Before
    fun data() {
        TestReset.all()
        AppState.tickerEnabled = false
        TestData.apps(app)
        Conversations.clear()
        TestData.messages(app)
        AppState.bump()
        rule.waitForIdle()
    }

    private fun replies(text: String) = org.robolectric.Shadows.shadowOf(app).broadcastIntents.count { b ->
        b.action == TestData.REPLY_ACTION &&
            android.app.RemoteInput.getResultsFromIntent(b)?.getCharSequence("reply_text")?.toString() == text
    }

    @Test
    fun railSwitchesPanelsAndBackReturnsHome() {
        rule.onNodeWithContentDescription("Music").performClick()
        assertEquals(CarActivity.MEDIA, rule.activity.panel())
        rule.onNodeWithContentDescription("Messages").performClick()
        assertEquals(CarActivity.MESSAGES, rule.activity.panel())
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        assertEquals(CarActivity.HOME, rule.activity.panel())
    }

    @Test
    fun voiceReplyIsConfirmedThenSentThroughTheAppsReplyAction() {
        val alex = Conversations.find(TestData.WHATSAPP + "|Alex")!!
        rule.runOnUiThread { rule.activity.startReply(alex) }
        val shadow = org.robolectric.Shadows.shadowOf(rule.activity)
        val listen = shadow.nextStartedActivityForResult
        assertEquals(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH, listen.intent.action)
        assertTrue(listen.intent.getStringExtra(android.speech.RecognizerIntent.EXTRA_PROMPT)!!.contains("Alex"))
        val said = android.content.Intent().putStringArrayListExtra(android.speech.RecognizerIntent.EXTRA_RESULTS, arrayListOf("Be there in five"))
        rule.runOnUiThread { shadow.receiveResult(listen.intent, android.app.Activity.RESULT_OK, said) }
        rule.waitForIdle()
        assertTrue("confirmation shown", rule.activity.confirmShowing())
        assertEquals("nothing sent before Send", 0, replies("Be there in five"))
        rule.onNodeWithText("Send").performClick()
        rule.waitForIdle()
        assertEquals(1, replies("Be there in five"))
        assertFalse(alex.unread)
        assertFalse(rule.activity.confirmShowing())
    }

    @Test
    fun noNavigationCardWithWaze() {
        rule.onNodeWithText("Where to?").assertExists()
        Actions.prefs(app).edit().putString("nav_package", Actions.WAZE).apply()
        AppState.bump()
        rule.waitForIdle()
        rule.onNodeWithText("Where to?").assertDoesNotExist()
        rule.onNodeWithContentDescription("Navigate").assertExists() // still on the sidebar
    }

    @Test
    fun cancelSendsNothing() {
        val sam = Conversations.find(TestData.WHATSAPP + "|Sam")!!
        rule.runOnUiThread { rule.activity.confirmReply(sam, "Not sending this") }
        rule.onNodeWithText("Cancel").performClick()
        rule.waitForIdle()
        assertEquals(0, replies("Not sending this"))
        assertFalse(rule.activity.confirmShowing())
    }

    @Test
    fun knobMovesFocusAndPushPresses() {
        val a = rule.activity
        assertEquals(null, a.knobFocus())
        rule.runOnUiThread { a.rotary("KNOB_RIGHT") }
        rule.waitForIdle()
        assertTrue("something highlighted", a.knobFocus() != null)
        var guard = 0
        while (a.knobFocus() != "Music" && guard++ < 60) {
            rule.runOnUiThread { a.rotary("KNOB_RIGHT") }
            rule.waitForIdle()
        }
        assertEquals("Music", a.knobFocus())
        var result = ""
        rule.runOnUiThread { result = a.rotary("KNOB_PUSH") }
        rule.waitForIdle()
        assertEquals("pressed Music", result)
        assertEquals(CarActivity.MEDIA, a.panel())
        rule.runOnUiThread { a.rotary("KNOB_LEFT") }
        rule.waitForIdle()
        assertEquals("Navigate", a.knobFocus())
        rule.runOnUiThread {
            a.dispatchTouchEvent(android.view.MotionEvent.obtain(0, 0, android.view.MotionEvent.ACTION_DOWN, 5f, 5f, 0))
        }
        assertEquals("touch hides the highlight", null, a.knobFocus())
    }

    @Test
    fun knobInsideTheConfirmationReachesItsButtons() {
        val a = rule.activity
        rule.runOnUiThread { a.confirmReply(Conversations.recent()[0], "On my way") }
        rule.waitForIdle()
        val seen = HashSet<String>()
        repeat(6) {
            var r = ""
            rule.runOnUiThread { r = a.rotary("KNOB_RIGHT") }
            rule.waitForIdle()
            a.knobFocus()?.let { seen.add(it) }
        }
        assertEquals("the confirmation's buttons, and only those", setOf("Send", "Again", "Cancel"), seen)
        // push on Cancel closes it
        while (a.knobFocus() != "Cancel") { rule.runOnUiThread { a.rotary("KNOB_RIGHT") }; rule.waitForIdle() }
        rule.runOnUiThread { a.rotary("KNOB_PUSH") }
        rule.waitForIdle()
        assertFalse(a.confirmShowing())
    }
}

/** The car bar on its own. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [37], qualifiers = "w411dp-h891dp-xxhdpi")
class CarBarRenderTest {
    @get:Rule
    val rule = createAndroidComposeRule<androidx.activity.ComponentActivity>()

    @Test
    fun render() {
        AppState.tickerEnabled = false
        val app = RuntimeEnvironment.getApplication()
        TestData.apps(app)
        TestData.music(app, true)
        TestData.messages(app)
        rule.mainClock.autoAdvance = false // keep it unfolded for the picture
        rule.setContent {
            CarTheme(true) {
                androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.background(androidx.compose.ui.graphics.Color(0xFFDDE6E1))) {
                    CarBarContent(app)
                }
            }
        }
        rule.mainClock.advanceTimeByFrame()
        rule.onNodeWithContentDescription("Pause").assertExists()
        rule.onNodeWithText("3").assertExists()
        val bmp = rule.onRoot().captureToImage().asAndroidBitmap()
        val dir = File(System.getProperty("shots.dir", "build/shots")).apply { mkdirs() }
        File(dir, "car2_bar.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}

/** The car screen in split screen beside Maps or Spotify: compact docks at different sizes. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [37])
class DockRenderTest {
    @get:Rule
    val rule = createAndroidComposeRule<CarActivity>()

    @Before
    fun data() {
        TestReset.all()
        AppState.tickerEnabled = false
        val app = RuntimeEnvironment.getApplication()
        TestData.apps(app)
        TestData.music(app, true)
        TestData.navigation()
        TestData.messages(app)
        AppState.bump()
    }

    private fun shot(name: String) {
        rule.waitForIdle()
        val bmp = rule.onRoot().captureToImage().asAndroidBitmap()
        val dir = File(System.getProperty("shots.dir", "build/shots")).apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    @Config(qualifiers = "w411dp-h260dp-xxhdpi")
    fun portraitThird() {
        rule.onNodeWithContentDescription("Phone").assertExists()
        shot("dock_strip_port30")
        rule.onNodeWithContentDescription("Messages").performClick()
        assertEquals(CarActivity.MESSAGES, rule.activity.panel())
        shot("dock_strip_messages")
        rule.onNodeWithContentDescription("Back").performClick()
        assertEquals(CarActivity.HOME, rule.activity.panel())
    }

    @Test
    @Config(qualifiers = "w411dp-h96dp-xxhdpi")
    fun portraitTenth() {
        rule.onNodeWithContentDescription("Voice assistant").assertExists()
        rule.onNodeWithContentDescription("Pause").assertExists()
        shot("dock_bar_port10")
    }

    @Test
    @Config(qualifiers = "w280dp-h390dp-xxhdpi")
    fun landscapeThird() {
        rule.onNodeWithText("Turn right onto Harbor Blvd").assertExists()
        shot("dock_column_land30")
    }

    @Test
    @Config(qualifiers = "w104dp-h390dp-xxhdpi")
    fun landscapeTenth() {
        rule.onNodeWithContentDescription("Voice assistant").assertExists()
        shot("dock_rail_land10")
    }

    @Test
    @Config(qualifiers = "w450dp-h390dp-xxhdpi")
    fun landscapeHalfUsesTheFullLayout() {
        rule.onNodeWithContentDescription("Leave car screen").assertExists()
        shot("dock_full_land50")
    }

    @Test
    fun sizes() {
        fun d(w: Int, h: Int) = dockFor(androidx.compose.ui.unit.Dp(w.toFloat()), androidx.compose.ui.unit.Dp(h.toFloat()))
        assertEquals(Dock.FULL, d(411, 860))   // portrait phone, full screen
        assertEquals(Dock.FULL, d(384, 800))
        assertEquals(Dock.FULL, d(360, 700))   // small phone
        assertEquals(Dock.FULL, d(860, 390))   // landscape phone, full screen
        assertEquals(Dock.FULL, d(740, 300))   // landscape, short screen
        assertEquals(Dock.STRIP, d(411, 255))  // portrait split 70:30
        assertEquals(Dock.BAR, d(411, 85))     // portrait split 90:10
        assertEquals(Dock.COLUMN, d(275, 390)) // landscape split 70:30
        assertEquals(Dock.RAIL, d(90, 390))    // landscape split 90:10
    }
}

/** The car bar folds into a tab after a few seconds and opens again when tapped. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [37], qualifiers = "w411dp-h891dp-xxhdpi")
class CarBarFoldTest {
    @get:Rule
    val rule = createAndroidComposeRule<androidx.activity.ComponentActivity>()

    @Test
    fun foldsAndOpens() {
        AppState.tickerEnabled = false
        val app = RuntimeEnvironment.getApplication()
        TestReset.all()
        TestData.apps(app)
        TestData.messages(app)
        rule.mainClock.autoAdvance = false
        rule.setContent { CarTheme(true) { CarBarContent(app) } }
        rule.mainClock.advanceTimeByFrame()
        rule.onNodeWithContentDescription("Navigation").assertExists()
        rule.mainClock.advanceTimeBy(CarBar.FOLD_AFTER_MS + 500)
        rule.onNodeWithContentDescription("Navigation").assertDoesNotExist()
        rule.onNodeWithContentDescription("Open the car bar").assertExists()
        val bmp = rule.onRoot().captureToImage().asAndroidBitmap()
        val dir = File(System.getProperty("shots.dir", "build/shots")).apply { mkdirs() }
        File(dir, "car2_bar_folded.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        rule.onNodeWithContentDescription("Open the car bar").performClick()
        rule.waitForIdle() // lets Compose see the state change (the main looper is paused in tests)
        rule.mainClock.advanceTimeBy(300)
        rule.onNodeWithContentDescription("Navigation").assertExists()
    }

    @Test
    fun staysOpenWhenFoldingIsOff() {
        AppState.tickerEnabled = false
        val app = RuntimeEnvironment.getApplication()
        TestReset.all()
        Actions.prefs(app).edit().putBoolean("car_bar_fold", false).apply()
        rule.mainClock.autoAdvance = false
        rule.setContent { CarTheme(true) { CarBarContent(app) } }
        rule.mainClock.advanceTimeBy(CarBar.FOLD_AFTER_MS * 3)
        rule.onNodeWithContentDescription("Navigation").assertExists()
    }
}

/** In split screen the car screen is only a bar of buttons; renders at 90:10 in both orientations. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [37], qualifiers = "w411dp-h891dp-xxhdpi")
class SplitBarRenderTest {
    @get:Rule
    val rule = createAndroidComposeRule<androidx.activity.ComponentActivity>()

    private fun render(name: String, w: Int, h: Int, vertical: Boolean) {
        AppState.tickerEnabled = false
        val app = RuntimeEnvironment.getApplication()
        TestReset.all()
        TestData.apps(app)
        TestData.music(app, true)
        TestData.navigation()
        TestData.messages(app)
        rule.setContent {
            CarTheme(true) {
                androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.size(w.dp, h.dp)) { SplitBar(app, vertical) }
            }
        }
        rule.waitForIdle()
        rule.onNodeWithContentDescription("Voice assistant").assertExists()
        rule.onNodeWithContentDescription("Pause").assertExists()
        rule.onNodeWithContentDescription("Music app").assertExists()
        val bmp = rule.onRoot().captureToImage().asAndroidBitmap()
        val dir = File(System.getProperty("shots.dir", "build/shots")).apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun portraitTenth() = render("split_bar_port10", 411, 84, vertical = false)
    @Test fun landscapeTenth() = render("split_rail_land10", 88, 390, vertical = true)
    @Test fun portraitHalf() = render("split_bar_port50", 411, 420, vertical = false)
}

/** The car screen switches to the bar alone when Android puts it in split screen. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp-port-xxhdpi")
class SplitScreenTest {
    @get:Rule
    val rule = createAndroidComposeRule<CarActivity>()

    @Test
    fun onlyTheBarInSplitScreen() {
        AppState.tickerEnabled = false
        TestReset.all()
        TestData.apps(RuntimeEnvironment.getApplication())
        rule.waitForIdle()
        rule.onNodeWithContentDescription("Leave car screen").assertExists()
        rule.runOnUiThread {
            org.robolectric.Shadows.shadowOf(rule.activity).setInMultiWindowMode(true)
            rule.activity.refreshWindowMode()
        }
        rule.waitForIdle()
        assertEquals("upright phone: a horizontal bar", false, rule.activity.splitState.value)
        rule.onNodeWithContentDescription("Leave car screen").assertDoesNotExist()
        rule.onNodeWithContentDescription("Music app").assertExists()
        rule.runOnUiThread {
            org.robolectric.Shadows.shadowOf(rule.activity).setInMultiWindowMode(false)
            rule.activity.refreshWindowMode()
        }
        rule.waitForIdle()
        rule.onNodeWithContentDescription("Leave car screen").assertExists()
    }
}
