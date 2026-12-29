package app.sphbuttons

import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.semantics.SemanticsActions
import app.sphbuttons.ui.AppState
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [37])
class SettingsScreenTest {
    @get:Rule
    val rule = createAndroidComposeRule<MainActivity>()

    @Before
    fun reset() {
        TestReset.all()
        AppState.tickerEnabled = false
    }

    private fun shot(name: String) {
        rule.waitForIdle()
        val bmp = rule.onRoot().captureToImage().asAndroidBitmap()
        val dir = File(System.getProperty("shots.dir", "build/shots")).apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    @Config(qualifiers = "w411dp-h891dp-notnight-xxhdpi")
    fun lightMain() = shot("settings_light")

    @Test
    @Config(qualifiers = "w411dp-h1600dp-night-xxhdpi")
    fun everyPageOpensAndGoesBack() {
        shot("settings_dark")
        for (p in SETTINGS_PAGES) {
            rule.onNode(hasScrollAction()).performScrollToNode(hasText(p.title))
            rule.onNodeWithText(p.title).performClick()
            rule.waitForIdle()
            rule.onAllNodesWithText(p.title).fetchSemanticsNodes().let { assert(it.isNotEmpty()) { "title of ${p.title}" } }
            rule.onNodeWithText("Finish setup").assertDoesNotExist()
            shot("settings_page_${p.id}")
            rule.onNodeWithContentDescription("Back").performClick()
            rule.waitForIdle()
            rule.onNode(hasScrollAction()).performScrollToNode(hasText("Troubleshooting"))
        }
    }

    @Test
    @Config(qualifiers = "w411dp-h891dp-night-xxhdpi")
    fun systemBackReturnsToTheList() {
        rule.onNode(hasScrollAction()).performScrollToNode(hasText("Voice"))
        rule.onNodeWithText("Voice").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Try it").assertExists()
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
        rule.onNodeWithText("Try it").assertDoesNotExist()
        rule.onNode(hasScrollAction()).performScrollToNode(hasText("Stereo buttons"))
    }

    @Test
    @Config(qualifiers = "w411dp-h891dp-night-xxhdpi")
    fun changingAButtonAction() {
        rule.onNode(hasScrollAction()).performScrollToNode(hasText("Stereo buttons"))
        rule.onNodeWithText("Stereo buttons").performClick()
        rule.waitForIdle()
        val list = rule.onNode(hasScrollAction())
        list.performScrollToNode(hasText("Navi (hold)"))
        // by its click action: after the scroll the row can sit under the top bar, where a tap would hit the bar
        rule.onNode(hasText("Navi") and hasClickAction()).performSemanticsAction(SemanticsActions.OnClick)
        // the dialog's list is taller than the test screen since "Navigate to home address" was added
        val radio = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton)
        rule.onNode(hasScrollAction() and hasAnyDescendant(radio)).performScrollToNode(hasText("Open music app"))
        rule.onNode(hasText("Open music app") and radio).performSemanticsAction(SemanticsActions.OnClick)
        val c = RuntimeEnvironment.getApplication()
        assertEquals("open_music_app", Actions.actionFor(c, "NAVI"))
        rule.waitForIdle()
        assert(rule.onAllNodesWithText("Open music app").fetchSemanticsNodes().isNotEmpty()) { "row shows the new action" }
    }
}
