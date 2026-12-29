@file:OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package app.sphbuttons

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.provider.CallLog
import android.provider.ContactsContract
import android.speech.RecognizerIntent
import android.text.format.DateFormat
import android.text.format.DateUtils
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.sphbuttons.crp.CrpSession
import app.sphbuttons.ui.AppIcon
import app.sphbuttons.ui.AppState
import app.sphbuttons.ui.CarTheme
import app.sphbuttons.ui.Knob
import app.sphbuttons.ui.LetterAvatar
import app.sphbuttons.ui.appLabel
import app.sphbuttons.ui.knobFocus
import app.sphbuttons.ui.observeApp
import app.sphbuttons.ui.rememberPrefBoolean
import app.sphbuttons.ui.rememberTicker
import java.lang.ref.WeakReference
import java.util.Date

/**
 * The car screen: navigation, music and messages at a glance, a navigation rail (landscape) or
 * bar (portrait) of large buttons, and panels for music, phone, messages and apps.
 * Jetpack Compose with Material 3 Expressive; always dark.
 */
class CarActivity : ComponentActivity() {
    private val panelState = mutableStateOf(HOME)
    internal val confirmState = mutableStateOf<Pair<Conversations.Conversation, String>?>(null)
    internal val exitAsk = mutableStateOf(false)
    private var replyKey: String? = null
    private var focusManager: FocusManager? = null
    private var knobActive = false

    private val listenReply = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val said = spoken(r.resultCode, r.data) ?: return@registerForActivityResult
        Conversations.find(replyKey)?.let { confirmReply(it, said) }
    }
    private val listenPlace = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val said = spoken(r.resultCode, r.data) ?: return@registerForActivityResult
        AppLog.lastAction = Actions.navigateTo(this, said)
    }
    private val askContacts = registerForActivityResult(ActivityResultContracts.RequestPermission()) { AppState.bump() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppLog.init(this)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (Actions.prefs(this).getBoolean("car_over_lock", true)) {
            if (Build.VERSION.SDK_INT >= 27) setShowWhenLocked(true)
            else @Suppress("DEPRECATION") window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED)
        }
        savedInstanceState?.let {
            panelState.value = it.getString(EXTRA_PANEL, HOME)
            replyKey = it.getString(EXTRA_REPLY)
        }
        setContent {
            val wallpaper by rememberPrefBoolean("wallpaper_colors", true)
            focusManager = LocalFocusManager.current
            CarTheme(wallpaper) { CarScreen(this) }
        }
        handle(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handle(intent)
    }

    private fun handle(i: Intent?) {
        if (i == null) return
        i.getStringExtra(EXTRA_PANEL)?.let { show(it) }
        i.getStringExtra(EXTRA_REPLY)?.let { key ->
            i.removeExtra(EXTRA_REPLY)
            Conversations.find(key)?.let { c -> window.decorView.post { startReply(c) } }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(EXTRA_PANEL, panelState.value)
        outState.putString(EXTRA_REPLY, replyKey)
    }

    override fun onStart() {
        super.onStart()
        visible = true
        current = WeakReference(this)
        if (!CarMode.active) CarMode.start(this, false, "car screen opened")
        CarBar.update(this)
        PhoneListener.wake(this)
        PhoneListener.rescan()
    }

    override fun onPause() {
        if (resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) CallScreen.sawSideways()
        super.onPause()
    }

    override fun onStop() {
        visible = false
        CarBar.update(this)
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        refreshWindowMode()
        AppState.bump()
    }

    override fun onMultiWindowModeChanged(isInMultiWindowMode: Boolean, newConfig: Configuration) {
        super.onMultiWindowModeChanged(isInMultiWindowMode, newConfig)
        refreshWindowMode()
    }

    /** In split screen only the button bar is shown: a rail beside the app, or a bar above or below it. */
    internal val splitState = mutableStateOf<Boolean?>(null) // null: not in split screen; true: vertical rail

    internal fun refreshWindowMode() {
        splitState.value = if (isInMultiWindowMode) displayLandscape() else null
    }

    /** Whether the phone itself is sideways (then split screen puts the apps side by side). */
    private fun displayLandscape(): Boolean {
        if (Build.VERSION.SDK_INT >= 30) {
            val b = windowManager.maximumWindowMetrics.bounds
            return b.width() > b.height()
        }
        val p = android.graphics.Point()
        @Suppress("DEPRECATION") windowManager.defaultDisplay.getRealSize(p)
        return p.x > p.y
    }

    // ------------------------------------------------------------------ panels and state

    fun show(p: String) {
        panelState.value = p
    }

    fun panel(): String = panelState.value

    fun confirmShowing(): Boolean = confirmState.value != null

    internal fun goBack(): Boolean = when {
        confirmState.value != null -> { hideConfirm(); true }
        panelState.value != HOME -> { panelState.value = HOME; true }
        else -> false
    }

    // ------------------------------------------------------------------ voice: replies and destinations

    fun startReply(c: Conversations.Conversation) {
        if (!c.canReply()) {
            Toast.makeText(this, "${c.appLabel} doesn't allow replies from here", Toast.LENGTH_LONG).show()
            return
        }
        replyKey = c.key
        listen(listenReply, "Reply to ${c.from.ifEmpty { c.appLabel }}")
    }

    fun startDestinationSearch() = listen(listenPlace, "Where to?")

    private fun listen(launcher: androidx.activity.result.ActivityResultLauncher<Intent>, prompt: String) {
        Voice.prepareMic(this)
        Messages.stopSpeaking()
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_PROMPT, prompt)
            .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        try {
            launcher.launch(i)
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(this, "No speech recognition on this phone", Toast.LENGTH_LONG).show()
        }
    }

    private fun spoken(code: Int, data: Intent?): String? {
        if (code != RESULT_OK || data == null) return null
        return data.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.trim()?.takeIf { it.isNotEmpty() }
    }

    /** Shows (and optionally reads back) a voice reply before it is sent. */
    fun confirmReply(c: Conversations.Conversation, said: String) {
        confirmState.value = c to said
        if (Actions.prefs(this).getBoolean("read_back", true)) Messages.say(this, "Reply to ${c.from.ifEmpty { c.appLabel }}: $said")
    }

    internal fun sendConfirmed() {
        val (c, said) = confirmState.value ?: return
        val ok = Conversations.reply(this, c, said)
        if (ok) Conversations.markRead(this, c)
        hideConfirm()
        Toast.makeText(this, if (ok) "Sent to ${c.from.ifEmpty { c.appLabel }}" else "Couldn't send. Try opening ${c.appLabel}", Toast.LENGTH_LONG).show()
    }

    internal fun hideConfirm() {
        confirmState.value = null
        Messages.stopSpeaking()
    }

    internal fun againConfirmed() {
        val c = confirmState.value?.first ?: return
        hideConfirm()
        startReply(c)
    }

    // ------------------------------------------------------------------ phone helpers

    internal fun hasContacts() = checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED
    internal fun askContactsPermission() = askContacts.launch(Manifest.permission.READ_CONTACTS)

    /** Starred contacts with a phone number: (id, name). */
    internal fun starredContacts(): List<Pair<String, String>> {
        val out = ArrayList<Pair<String, String>>()
        try {
            contentResolver.query(
                ContactsContract.Contacts.CONTENT_URI,
                arrayOf(ContactsContract.Contacts._ID, ContactsContract.Contacts.DISPLAY_NAME_PRIMARY),
                "${ContactsContract.Contacts.STARRED}=1 AND ${ContactsContract.Contacts.HAS_PHONE_NUMBER}=1",
                null, "${ContactsContract.Contacts.DISPLAY_NAME_PRIMARY} ASC",
            )?.use { cur -> while (cur.moveToNext()) out.add(cur.getString(0) to (cur.getString(1) ?: "")) }
        } catch (e: RuntimeException) {
            AppLog.add("Could not read favorite contacts: ${e.message}")
        }
        return out
    }

    internal fun numbersFor(id: String): List<String> {
        val out = ArrayList<String>()
        try {
            contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI, arrayOf(ContactsContract.CommonDataKinds.Phone.NUMBER),
                "${ContactsContract.CommonDataKinds.Phone.CONTACT_ID}=?", arrayOf(id), null,
            )?.use { cur -> while (cur.moveToNext()) cur.getString(0)?.let { if (it !in out) out.add(it) } }
        } catch (ignored: RuntimeException) {
        }
        return out
    }

    internal fun openRecents() {
        val r = Actions.start(this, Intent(Intent.ACTION_VIEW, CallLog.Calls.CONTENT_URI), "call history")
        if (r.startsWith("no app")) Actions.perform(this, "open_dialer")
    }

    internal fun launch(pkg: String) {
        if (packageManager.getLaunchIntentForPackage(pkg) == null) {
            Toast.makeText(this, "That app isn't installed", Toast.LENGTH_SHORT).show()
            return
        }
        AppLog.lastAction = Actions.launch(this, pkg)
    }

    /** Picking a music app on the car screen makes it the music app that's followed and opened. */
    internal fun chooseMusic(pkg: String) {
        if (pkg != MediaBridge.chosenApp(this)) {
            Actions.prefs(this).edit().putString("music_package", pkg).apply()
            AppLog.add("Music app chosen on the car screen: $pkg")
            MediaBridge.refresh()
        }
        launch(pkg)
    }

    internal fun askExit() {
        exitAsk.value = true
    }

    // ------------------------------------------------------------------ knob control

    /**
     * The stereo's knob: turning moves focus through the screen (shown as a white ring),
     * pushing presses the focused element. Uses Compose's own focus system via key events.
     */
    fun rotary(knob: String): String {
        val firstUse = !knobActive
        knobActive = true
        // Key events reach Compose only while its view has Android's focus. After any touch the phone is
        // in touch mode, where views can't take focus; requestFocusFromTouch leaves touch mode first
        // (as a real keyboard would). Focus can also be lost when the focused element disappears.
        val root = (window.decorView.findViewById<android.view.ViewGroup>(android.R.id.content))?.getChildAt(0)
        if (root != null && (root.isInTouchMode || !root.hasFocus())) root.requestFocusFromTouch()
        val before = Knob.focusedLabel
        when (knob) {
            "KNOB_RIGHT" -> { Knob.focusedLabel = null; key(KeyEvent.KEYCODE_TAB, 0) }
            "KNOB_LEFT" -> {
                Knob.focusedLabel = null
                if (firstUse) key(KeyEvent.KEYCODE_TAB, 0) else key(KeyEvent.KEYCODE_TAB, KeyEvent.META_SHIFT_ON)
            }
            "KNOB_PUSH" -> {
                if (firstUse || before == null) {
                    Knob.focusedLabel = null
                    key(KeyEvent.KEYCODE_TAB, 0)
                } else {
                    key(KeyEvent.KEYCODE_DPAD_CENTER, 0)
                    return "pressed $before"
                }
            }
            else -> return "unknown knob action"
        }
        return Knob.focusedLabel?.let { "highlighted $it" } ?: "nothing to select"
    }

    /** What the knob has highlighted, or null. */
    fun knobFocus(): String? = if (knobActive) Knob.focusedLabel else null

    private fun key(code: Int, meta: Int) {
        val t = android.os.SystemClock.uptimeMillis()
        window.superDispatchKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_DOWN, code, 0, meta))
        window.superDispatchKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_UP, code, 0, meta))
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (knobActive && ev.actionMasked == MotionEvent.ACTION_DOWN) {
            knobActive = false
            Knob.focusedLabel = null
            focusManager?.clearFocus(force = true)
        }
        return super.dispatchTouchEvent(ev)
    }

    companion object {
        const val EXTRA_PANEL = "panel"
        const val EXTRA_REPLY = "reply_key"
        const val HOME = "home"
        const val MEDIA = "media"
        const val PHONE = "phone"
        const val MESSAGES = "messages"
        const val STEREO = "stereo"
        const val APPS = "apps"

        @JvmField
        @Volatile
        var visible = false
        private var current = WeakReference<CarActivity>(null)

        @JvmStatic
        fun open(c: Context, panel: String?) {
            val i = Intent(c, CarActivity::class.java).addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
            if (panel != null) i.putExtra(EXTRA_PANEL, panel)
            try {
                c.startActivity(i)
            } catch (e: RuntimeException) {
                AppLog.add("Car screen could not open: ${e.message}")
            }
        }

        /** Whether the navigation app puts its directions in its notification (Waze doesn't). */
        @JvmStatic
        fun navShared(c: Context): Boolean = Actions.prefs(c).getString("nav_package", Actions.MAPS) != Actions.WAZE

        @JvmStatic
        fun openReply(c: Context, conversationKey: String) {
            c.startActivity(Intent(c, CarActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                .putExtra(EXTRA_PANEL, MESSAGES).putExtra(EXTRA_REPLY, conversationKey))
        }

        @JvmStatic
        fun finishIfOpen() {
            current.get()?.let { if (!it.isFinishing) it.finishAndRemoveTask() }
        }

        /** The open car screen, for routing knob turns to it (null if not open). */
        @JvmStatic
        fun visibleInstance(): CarActivity? = current.get()?.takeIf { visible && !it.isFinishing }

        /** The apps on the Apps panel: the user's choice, or sensible defaults. */
        @JvmStatic
        fun carApps(c: Context): List<String> {
            val pm = c.packageManager
            val saved = Actions.prefs(c).getString("car_apps", "") ?: ""
            if (saved.isNotEmpty()) return saved.split(",").filter { it.isNotEmpty() && pm.getLaunchIntentForPackage(it) != null }
            val p = Actions.prefs(c)
            return listOf(
                p.getString("nav_package", Actions.MAPS), Actions.WAZE, p.getString("music_package", "com.spotify.music"),
                "com.google.android.apps.youtube.music", "com.spotify.music", "com.google.android.apps.podcasts",
                "com.audible.application", "com.pandora.android", "com.amazon.mp3",
                android.provider.Telephony.Sms.getDefaultSmsPackage(c), "com.whatsapp", "org.telegram.messenger", "org.thoughtcrime.securesms",
            ).filterNotNull().distinct().filter { pm.getLaunchIntentForPackage(it) != null }
        }
    }
}

// ================================================================================================ UI

@Composable
fun CarScreen(a: CarActivity) {
    observeApp()
    val confirm = a.confirmStateValue()
    BackHandler(enabled = a.panel() != CarActivity.HOME || confirm != null) { a.goBack() }

    Surface(color = MaterialTheme.colorScheme.background, modifier = Modifier.fillMaxSize()) {
        BoxWithConstraints(Modifier.safeDrawingPadding()) {
            // In split screen next to Maps or Spotify the car screen gets a strip of the display:
            // it then shows a compact dock instead of the full layout.
            val split = a.splitState.value
            val dock = when (split) {
                true -> Dock.RAIL
                false -> Dock.BAR
                null -> dockFor(maxWidth, maxHeight)
            }
            val wide = maxWidth > maxHeight && maxWidth >= 600.dp
            val landscape = if (dock == Dock.FULL) wide else false
            if (confirm != null) {
                ConfirmReply(a, confirm.first, confirm.second, landscape)
            } else if (dock != Dock.FULL) {
                DockedScreen(a, dock)
            } else if (landscape) {
                Row(Modifier.fillMaxSize()) {
                    CarRail(a)
                    Column(Modifier.weight(1f).fillMaxHeight()) {
                        CarTopBar(a, withMic = true)
                        Box(Modifier.weight(1f)) { Panel(a, landscape = true) }
                    }
                }
            } else {
                Column(Modifier.fillMaxSize()) {
                    CarTopBar(a)
                    Box(Modifier.weight(1f)) { Panel(a, landscape = false) }
                    CarBottomBar(a)
                }
            }
        }
    }
    if (a.exitAskValue()) {
        AlertDialog(
            onDismissRequest = { a.setExitAsk(false) },
            title = { Text("Leave the car screen?") },
            text = { Text("The car bar will also be hidden until the stereo connects again or you open the car screen.") },
            confirmButton = { Button(onClick = { a.setExitAsk(false); CarMode.stop(a); a.finish() }) { Text("Leave") } },
            dismissButton = { TextButton(onClick = { a.setExitAsk(false) }) { Text("Stay") } },
        )
    }
}

internal fun CarActivity.confirmStateValue(): Pair<Conversations.Conversation, String>? = confirmState.value
internal fun CarActivity.exitAskValue(): Boolean = exitAsk.value
internal fun CarActivity.setExitAsk(v: Boolean) {
    exitAsk.value = v
}

@Composable
private fun Panel(a: CarActivity, landscape: Boolean) {
    when (a.panel()) {
        CarActivity.MEDIA -> MediaPanel(a, landscape)
        CarActivity.PHONE -> PhonePanel(a, landscape)
        CarActivity.MESSAGES -> MessagesPanel(a)
        CarActivity.APPS -> AppsPanel(a, landscape)
        CarActivity.STEREO -> StereoPanel()
        else -> HomePanel(a, landscape)
    }
}

// ------------------------------------------------------------------------------------------------ frame

@Composable
private fun CarTopBar(a: CarActivity, withMic: Boolean = false) {
    observeApp()
    val c = LocalContext.current
    val now = rememberTicker(1000)
    val s = Hub.session
    val status = if (s != null && s.isStarted) {
        if (s.currentSource() >= 0) CrpSession.sourceName(s.currentSource()) else "Stereo connected"
    } else "Not connected"
    Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 6.dp, bottom = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(DateFormat.getTimeFormat(c).format(Date(now)), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Medium)
        Text(status, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(start = 16.dp))
        if (withMic) {
            MicButton(a, 56.dp)
            Spacer(Modifier.width(8.dp))
        }
        IconButton(onClick = { a.startActivity(Intent(a, MainActivity::class.java)) }, modifier = Modifier.knobFocus("Settings").size(52.dp)) {
            Icon(painterResource(R.drawable.ic_settings), contentDescription = "Settings", tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        IconButton(onClick = { a.askExit() }, modifier = Modifier.knobFocus("Leave car screen").size(52.dp)) {
            Icon(painterResource(R.drawable.ic_close), contentDescription = "Leave car screen", tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

private data class Dest(val id: String, val icon: Int, val label: String)

private val DESTS = listOf(
    Dest(CarActivity.HOME, R.drawable.ic_home, "Home"),
    Dest("nav", R.drawable.ic_navigation, "Navigate"),
    Dest(CarActivity.MEDIA, R.drawable.ic_music_note, "Music"),
    Dest(CarActivity.STEREO, R.drawable.ic_radio, "Stereo"),
    Dest(CarActivity.PHONE, R.drawable.ic_phone, "Phone"),
    Dest(CarActivity.MESSAGES, R.drawable.ic_chat, "Messages"),
    Dest(CarActivity.APPS, R.drawable.ic_apps, "Apps"),
)

private fun go(a: CarActivity, id: String) {
    when (id) {
        "nav" -> AppLog.lastAction = Actions.perform(a, "open_nav_app")
        else -> a.show(id)
    }
}

@Composable
private fun DestIcon(d: Dest) {
    observeApp()
    val unread = if (d.id == CarActivity.MESSAGES) Conversations.unreadCount() else 0
    if (unread > 0) {
        BadgedBox(badge = { Badge { Text(if (unread > 9) "9+" else unread.toString()) } }) {
            Icon(painterResource(d.icon), contentDescription = d.label, modifier = Modifier.size(28.dp))
        }
    } else {
        Icon(painterResource(d.icon), contentDescription = d.label, modifier = Modifier.size(28.dp))
    }
}

@Composable
private fun MicButton(a: CarActivity, size: Dp) {
    FloatingActionButton(
        onClick = { Voice.assistant(a) },
        shape = CircleShape,
        containerColor = MaterialTheme.colorScheme.primary,
        contentColor = MaterialTheme.colorScheme.onPrimary,
        modifier = Modifier.knobFocus("Voice assistant").size(size),
    ) { Icon(painterResource(R.drawable.ic_mic), contentDescription = "Voice assistant", modifier = Modifier.size(size * 0.45f)) }
}

@Composable
private fun CarRail(a: CarActivity) {
    NavigationRail(containerColor = MaterialTheme.colorScheme.surfaceContainerLow, modifier = Modifier.width(96.dp)) {
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.SpaceEvenly,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            DESTS.forEach { d ->
                NavigationRailItem(
                    selected = a.panel() == d.id,
                    onClick = { go(a, d.id) },
                    icon = { DestIcon(d) },
                    label = null,
                    modifier = Modifier.knobFocus(d.label, RoundedCornerShape(20.dp)),
                )
            }
        }
    }
}

@Composable
private fun CarBottomBar(a: CarActivity) {
    NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
        DESTS.forEach { d ->
            NavigationBarItem(
                selected = a.panel() == d.id,
                onClick = { go(a, d.id) },
                icon = { DestIcon(d) },
                label = null,
                modifier = Modifier.knobFocus(d.label, RoundedCornerShape(20.dp)),
            )
        }
        Box(Modifier.padding(horizontal = 8.dp), contentAlignment = Alignment.Center) { MicButton(a, 64.dp) }
    }
}

// ------------------------------------------------------------------------------------------------ shared pieces

@Composable
private fun CarCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Card(
        shape = RoundedCornerShape(28.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        modifier = modifier.fillMaxWidth(),
    ) { Column(Modifier.padding(20.dp), content = content) }
}

@Composable
private fun CardHeader(icon: Int, text: String) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 12.dp)) {
        Icon(painterResource(icon), contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
        Text(text.uppercase(), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 8.dp))
    }
}

/** A big rounded button with an icon and a label, sized for a car. */
@Composable
private fun BigButton(icon: Int, label: String, primary: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val content: @Composable () -> Unit = {
        Icon(painterResource(icon), contentDescription = null, modifier = Modifier.size(24.dp))
        Text(label, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 10.dp))
    }
    val m = modifier.knobFocus(label, RoundedCornerShape(50)).height(60.dp)
    if (primary) Button(onClick = onClick, modifier = m, contentPadding = ButtonDefaults.ContentPadding) { content() }
    else FilledTonalButton(onClick = onClick, modifier = m) { content() }
}

@Composable
private fun Scrolling(content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        content = content,
    )
}

// ------------------------------------------------------------------------------------------------ home

@Composable
private fun HomePanel(a: CarActivity, landscape: Boolean) {
    observeApp()
    // Waze doesn't share its directions with other apps: then navigation is only the sidebar button.
    val nav = CarActivity.navShared(LocalContext.current)
    if (CallWatcher.active()) {
        // a call takes the home screen: who, how long, and the phone app's own buttons
        Scrolling { CallCard(a); if (!landscape) MediaCard(a, false) }
        return
    }
    if (landscape) {
        Row(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f)) { Scrolling { if (nav) { NavCard(a); MessagesCard(a, 2) } else MessagesCard(a, 4) } }
            Box(Modifier.weight(1f)) { Scrolling { MediaCard(a, landscape) } }
        }
    } else {
        Scrolling { if (nav) NavCard(a); MediaCard(a, landscape); MessagesCard(a, if (nav) 3 else 4) }
    }
}

/** The current call, from the phone app's notification, with its own buttons. */
@Composable
private fun CallCard(a: CarActivity) {
    observeApp()
    rememberTicker(1000)
    CarCard {
        CardHeader(R.drawable.ic_phone, CallWatcher.status.ifEmpty { "Call" })
        Text(CallWatcher.caller, style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (!CallWatcher.ringing && CallWatcher.since > 0) {
            val s = ((android.os.SystemClock.elapsedRealtime() - CallWatcher.since) / 1000).coerceAtLeast(0)
            Text("%d:%02d".format(s / 60, s % 60), style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.height(16.dp))
        CallWatcher.actions().chunked(2).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
                row.forEach { action ->
                    val end = action.role == CallWatcher.Role.END
                    val answer = action.role == CallWatcher.Role.ANSWER
                    Button(
                        onClick = { AppLog.lastAction = CallWatcher.press(a, action); AppState.bump() },
                        colors = when {
                            end -> ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError)
                            answer -> ButtonDefaults.buttonColors(containerColor = androidx.compose.ui.graphics.Color(0xFF2E7D32), contentColor = androidx.compose.ui.graphics.Color.White)
                            else -> ButtonDefaults.filledTonalButtonColors()
                        },
                        modifier = Modifier.weight(1f).height(72.dp).knobFocus(action.title, RoundedCornerShape(50)),
                    ) { Text(action.title, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                }
                if (row.size == 1) Spacer(Modifier.weight(1f))
            }
        }
        if (CallWatcher.actions().isEmpty()) {
            Text("The phone app didn't share its call buttons.", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun NavCard(a: CarActivity) {
    observeApp()
    val c = LocalContext.current
    CarCard {
        CardHeader(R.drawable.ic_navigation, "Navigation")
        if (NavWatcher.active()) {
            Row(verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.knobFocus("Open navigation", RoundedCornerShape(20.dp)).clip(RoundedCornerShape(20.dp))
                    .clickable { Actions.perform(a, "open_nav_app") }) {
                val turn = NavWatcher.turnIcon
                if (turn != null) Image(turn.asImageBitmap(), contentDescription = null, modifier = Modifier.size(76.dp))
                else Icon(painterResource(R.drawable.ic_navigation), contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(68.dp))
                Column(Modifier.padding(start = 16.dp)) {
                    Text(NavWatcher.title, style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.SemiBold, maxLines = 2)
                    if (NavWatcher.text.isNotEmpty()) Text(NavWatcher.text, style = MaterialTheme.typography.titleLarge, maxLines = 2)
                    if (NavWatcher.subText.isNotEmpty()) Text(NavWatcher.subText, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        } else {
            Text("Where to?", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Medium)

            Spacer(Modifier.height(12.dp))
            BigButton(R.drawable.ic_mic, "Say a place", primary = true, modifier = Modifier.fillMaxWidth()) { a.startDestinationSearch() }
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (Actions.prefs(c).getString("home_address", "")!!.isNotEmpty()) {
                    BigButton(R.drawable.ic_home, "Home", primary = false, modifier = Modifier.weight(1f)) { Actions.perform(a, "navigate_home") }
                }
                val navPkg = Actions.prefs(c).getString("nav_package", Actions.MAPS)!!
                BigButton(R.drawable.ic_navigation, appLabel(c, navPkg), primary = false, modifier = Modifier.weight(1f)) { Actions.perform(a, "open_nav_app") }
            }
        }
    }
}

@Composable
private fun Art(m: MediaBridge.Snapshot, size: Dp) {
    val c = LocalContext.current
    Box(Modifier.size(size).clip(RoundedCornerShape(20.dp)).background(MaterialTheme.colorScheme.surfaceContainerHighest), contentAlignment = Alignment.Center) {
        val art = m.art
        if (art != null) Image(art.asImageBitmap(), contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        else AppIcon(c, m.pkg, size * 0.5f)
    }
}

@Composable
private fun TrackProgress(m: MediaBridge.Snapshot) {
    val fraction = if (m.durationMs > 0) (m.positionMs.toFloat() / m.durationMs).coerceIn(0f, 1f) else 0f
    LinearWavyProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp))
}

@Composable
private fun Controls(a: CarActivity, m: MediaBridge.Snapshot, small: Dp, big: Dp) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
        FilledTonalIconButton(onClick = { Actions.perform(a, "previous") }, modifier = Modifier.knobFocus("Previous").size(small)) {
            Icon(painterResource(R.drawable.ic_skip_previous), contentDescription = "Previous", modifier = Modifier.size(small * 0.45f))
        }
        Spacer(Modifier.width(24.dp))
        FilledIconButton(onClick = { Actions.perform(a, "play_pause") }, modifier = Modifier.knobFocus(if (m.playing) "Pause" else "Play").size(big)) {
            Icon(painterResource(if (m.playing) R.drawable.ic_pause else R.drawable.ic_play_arrow),
                contentDescription = if (m.playing) "Pause" else "Play", modifier = Modifier.size(big * 0.45f))
        }
        Spacer(Modifier.width(24.dp))
        FilledTonalIconButton(onClick = { Actions.perform(a, "next") }, modifier = Modifier.knobFocus("Next").size(small)) {
            Icon(painterResource(R.drawable.ic_skip_next), contentDescription = "Next", modifier = Modifier.size(small * 0.45f))
        }
    }
}

@Composable
private fun MediaCard(a: CarActivity, landscape: Boolean) {
    observeApp()
    val c = LocalContext.current
    rememberTicker(1000)
    val m = MediaBridge.now()
    CarCard {
        CardHeader(R.drawable.ic_music_note, if (m.empty()) "Music" else m.appLabel)
        if (m.empty()) {
            Text("Nothing playing", style = MaterialTheme.typography.headlineSmall)
            if (!MediaBridge.hasAccess(c)) {
                Text("Allow notification access in SPH Buttons settings to see music here.", style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
            }
            Spacer(Modifier.height(12.dp))
            val music = Actions.prefs(c).getString("music_package", "com.spotify.music")!!
            BigButton(R.drawable.ic_play_arrow, "Open ${appLabel(c, music)}", primary = true) { Actions.perform(a, "open_music_app") }
            return@CarCard
        }
        Row(verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.knobFocus("Music details", RoundedCornerShape(20.dp)).clip(RoundedCornerShape(20.dp)).clickable { a.show(CarActivity.MEDIA) }) {
            Art(m, if (landscape) 112.dp else 96.dp)
            Column(Modifier.padding(start = 16.dp)) {
                Text(m.title.ifEmpty { m.appLabel }, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                val sub = if (m.closed) "Not playing \u00B7 press play to start" else m.artist
                if (sub.isNotEmpty()) Text(sub, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Spacer(Modifier.height(10.dp))
        if (!m.closed) TrackProgress(m)
        Controls(a, m, 60.dp, 80.dp)
    }
}

@Composable
private fun MessagesCard(a: CarActivity, max: Int) {
    observeApp()
    val list = Conversations.recent()
    CarCard {
        CardHeader(R.drawable.ic_chat, "Messages")
        if (list.isEmpty()) {
            Text("No new messages", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            return@CarCard
        }
        list.take(max).forEach { ConversationRow(a, it, full = false) }
        if (list.size > max) {
            TextButton(onClick = { a.show(CarActivity.MESSAGES) }, modifier = Modifier.knobFocus("All messages", RoundedCornerShape(50))) { Text("All messages") }
        }
    }
}

@Composable
private fun ConversationRow(a: CarActivity, c: Conversations.Conversation, full: Boolean) {
    observeApp()
    val name = c.from.ifEmpty { c.appLabel }
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 6.dp)) {
        LetterAvatar(name, if (full) 52.dp else 46.dp)
        Column(Modifier.weight(1f).padding(start = 14.dp, end = 8.dp)) {
            Text(name, style = MaterialTheme.typography.titleMedium, fontWeight = if (c.unread) FontWeight.Bold else FontWeight.Normal, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(c.text, style = MaterialTheme.typography.bodyLarge, maxLines = if (full) 3 else 1, overflow = TextOverflow.Ellipsis,
                color = if (c.unread) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
            Text("${c.appLabel} \u00B7 ${ago(c.time)}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
        }
        FilledTonalIconButton(onClick = { AppLog.lastAction = Messages.read(a, c); AppState.bump() },
            modifier = Modifier.knobFocus("Read aloud: $name").size(56.dp).semantics { contentDescription = "Read aloud" }) {
            Icon(painterResource(R.drawable.ic_record_voice_over), contentDescription = null, modifier = Modifier.size(26.dp))
        }
        if (c.canReply()) {
            Spacer(Modifier.width(8.dp))
            FilledIconButton(onClick = { a.startReply(c) }, modifier = Modifier.knobFocus("Reply: $name").size(56.dp).semantics { contentDescription = "Reply by voice" }) {
                Icon(painterResource(R.drawable.ic_reply), contentDescription = null, modifier = Modifier.size(26.dp))
            }
        }
    }
}

private fun ago(t: Long) = DateUtils.getRelativeTimeSpanString(t, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString()

// ------------------------------------------------------------------------------------------------ music panel

@Composable
private fun MediaPanel(a: CarActivity, landscape: Boolean) {
    observeApp()
    val c = LocalContext.current
    rememberTicker(1000)
    val m = MediaBridge.now()
    Scrolling {
        CarCard {
            if (m.empty()) {
                Text("Nothing playing", style = MaterialTheme.typography.headlineMedium)
                Text(if (MediaBridge.hasAccess(c)) "Pick an app below to start music." else "Allow notification access in SPH Buttons settings to see music here.",
                    style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp))
            } else {
                val info: @Composable () -> Unit = {
                    Column(horizontalAlignment = if (landscape) Alignment.Start else Alignment.CenterHorizontally,
                        modifier = if (landscape) Modifier.padding(start = 24.dp) else Modifier.fillMaxWidth().padding(top = 16.dp)) {
                        Text(m.title.ifEmpty { m.appLabel }, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold,
                            maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = if (landscape) TextAlign.Start else TextAlign.Center)
                        val sub = if (m.closed) "Not playing \u00B7 press play to start" else m.artist
                        if (sub.isNotEmpty()) Text(sub, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                        TextButton(onClick = { a.launch(m.pkg) }, modifier = Modifier.knobFocus("Open ${m.appLabel}", RoundedCornerShape(50))) { Text(m.appLabel) }
                    }
                }
                if (landscape) Row(verticalAlignment = Alignment.CenterVertically) { Art(m, 160.dp); info() }
                else Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) { Art(m, 220.dp); info() }
                Spacer(Modifier.height(8.dp))
                if (!m.closed) TrackProgress(m)
                Controls(a, m, 68.dp, 92.dp)
            }
        }
        CarCard {
            CardHeader(R.drawable.ic_library_music, "Music apps")
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                MediaBridge.mediaApps(c).forEach { pkg -> AppTile(a, pkg, selected = pkg == m.pkg) { a.chooseMusic(pkg) } }
            }
        }
    }
}

@Composable
private fun AppTile(a: CarActivity, pkg: String, selected: Boolean = false, modifier: Modifier = Modifier, onClick: () -> Unit = { a.launch(pkg) }) {
    val c = LocalContext.current
    val label = appLabel(c, pkg)
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier.widthIn(min = 92.dp).knobFocus(label, RoundedCornerShape(20.dp)).clip(RoundedCornerShape(20.dp))
            .background(if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainer)
            .clickable(onClick = onClick).padding(10.dp),
    ) {
        AppIcon(c, pkg, 56.dp)
        Text(label, style = MaterialTheme.typography.bodyMedium, maxLines = 2, textAlign = TextAlign.Center, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.width(88.dp).padding(top = 6.dp))
    }
}

// ------------------------------------------------------------------------------------------------ stereo panel

/** The stereo itself: source, volume, radio, and sound settings (decoded from Smart Sync). */
@Composable
private fun StereoPanel() {
    observeApp()
    Scrolling {
        if (!Hub.connected()) {
            CarCard {
                CardHeader(R.drawable.ic_radio, "Stereo")
                Text("Not connected to the stereo", style = MaterialTheme.typography.headlineSmall)
            }
            return@Scrolling
        }
        CarCard {
            CardHeader(R.drawable.ic_radio, "Source")
            SourceChips()
            Spacer(Modifier.height(12.dp))
            VolumeControls()
        }
        CarCard {
            CardHeader(R.drawable.ic_radio, "Radio")
            RadioControls()
        }
        CarCard {
            CardHeader(R.drawable.ic_tune, "Sound")
            SoundControls()
        }
        StereoSettingsGroups { title, content ->
            CarCard {
                CardHeader(R.drawable.ic_settings, title)
                content()
            }
        }
    }
}

// ------------------------------------------------------------------------------------------------ phone panel

@Composable
private fun PhonePanel(a: CarActivity, landscape: Boolean) {
    observeApp()
    val c = LocalContext.current
    var pickNumbers by remember { mutableStateOf<Pair<String, List<String>>?>(null) }
    Scrolling {
        CarCard {
            CardHeader(R.drawable.ic_phone, "Phone")
            val fav = Actions.prefs(c).getString("favorite_number", "")!!
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                BigButton(R.drawable.ic_mic, "Voice call", primary = true, modifier = Modifier.weight(1f)) { Voice.assistant(a) }
                if (fav.isNotEmpty()) BigButton(R.drawable.ic_star, "Favorite", primary = false, modifier = Modifier.weight(1f)) { Actions.perform(a, "call_favorite") }
            }
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                BigButton(R.drawable.ic_dialpad, "Keypad", primary = false, modifier = Modifier.weight(1f)) { Actions.perform(a, "open_dialer") }
                BigButton(R.drawable.ic_history, "Recents", primary = false, modifier = Modifier.weight(1f)) { a.openRecents() }
            }
        }
        CarCard {
            CardHeader(R.drawable.ic_star, "Favorite contacts")
            if (!a.hasContacts()) {
                Text("Show the contacts you've starred, for one-tap calls.", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(12.dp))
                BigButton(R.drawable.ic_star, "Show favorites", primary = true) { a.askContactsPermission() }
            } else {
                val starred = remember { a.starredContacts() }
                if (starred.isEmpty()) {
                    Text("Star contacts in your contacts app to see them here.", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                starred.chunked(if (landscape) 5 else 3).forEach { row ->
                    Row(Modifier.fillMaxWidth()) {
                        row.forEach { (id, name) ->
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                modifier = Modifier.weight(1f).knobFocus("Call $name", RoundedCornerShape(20.dp)).clip(RoundedCornerShape(20.dp)).clickable {
                                    val nums = a.numbersFor(id)
                                    when {
                                        nums.size == 1 -> AppLog.lastAction = Actions.call(a, nums[0], name)
                                        nums.size > 1 -> pickNumbers = name to nums
                                    }
                                }.padding(8.dp),
                            ) {
                                LetterAvatar(name, 64.dp)
                                Text(name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp))
                            }
                        }
                        repeat((if (landscape) 5 else 3) - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
        }
    }
    pickNumbers?.let { (name, nums) ->
        AlertDialog(
            onDismissRequest = { pickNumbers = null },
            title = { Text("Call $name") },
            text = {
                Column {
                    nums.forEach { n ->
                        ListItem(headlineContent = { Text(n) }, colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
                            modifier = Modifier.clickable { pickNumbers = null; AppLog.lastAction = Actions.call(a, n, name) })
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { pickNumbers = null }) { Text("Cancel") } },
        )
    }
}

// ------------------------------------------------------------------------------------------------ messages panel

@Composable
private fun MessagesPanel(a: CarActivity) {
    observeApp()
    val c = LocalContext.current
    val list = Conversations.recent()
    Scrolling {
        if (list.isEmpty()) {
            CarCard {
                Text("No new messages", style = MaterialTheme.typography.headlineMedium)
                Text(if (MediaBridge.hasAccess(c)) "Messages from your texting and chat apps will show here while you drive."
                else "Allow notification access in SPH Buttons settings to see messages here.",
                    style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp))
            }
        }
        list.forEach { conv ->
            CarCard {
                ConversationRow(a, conv, full = true)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(top = 4.dp)) {
                    if (conv.unread) {
                        BigButton(R.drawable.ic_done, "Mark read", primary = false, modifier = Modifier.weight(1f)) {
                            Conversations.markRead(a, conv)
                        }
                    }
                    BigButton(R.drawable.ic_exit_to_app, "Open", primary = false, modifier = Modifier.weight(1f)) { Conversations.open(a, conv) }
                }
            }
        }
    }
}

// ------------------------------------------------------------------------------------------------ apps panel

@Composable
private fun AppsPanel(a: CarActivity, landscape: Boolean) {
    val c = LocalContext.current
    var choosing by remember { mutableStateOf(false) }
    observeApp()
    Scrolling {
        CarCard {
            CardHeader(R.drawable.ic_apps, "Your car apps")
            val apps = CarActivity.carApps(c)
            val perRow = if (landscape) 6 else 4
            (apps.map<String, String?> { it } + listOf(null)).chunked(perRow).forEach { row ->
                Row(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                    row.forEach { pkg ->
                        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                            if (pkg != null) AppTile(a, pkg) else ChooseTile { choosing = true }
                        }
                    }
                    repeat(perRow - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
    if (choosing) ChooseCarApps(a) { choosing = false }
}

@Composable
private fun ChooseTile(onClick: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.widthIn(min = 92.dp).knobFocus("Choose car apps", RoundedCornerShape(20.dp)).clip(RoundedCornerShape(20.dp)).clickable(onClick = onClick).padding(10.dp)) {
        Box(Modifier.size(56.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceContainerHighest), contentAlignment = Alignment.Center) {
            Icon(painterResource(R.drawable.ic_settings), contentDescription = "Choose car apps")
        }
        Text("Choose", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 6.dp))
    }
}

@Composable
private fun ChooseCarApps(a: CarActivity, close: () -> Unit) {
    val c = LocalContext.current
    val all = remember {
        c.packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .map { it.loadLabel(c.packageManager).toString() to it.activityInfo.packageName }
            .distinctBy { it.second }.filter { it.second != c.packageName }.sortedBy { it.first.lowercase() }
    }
    val chosen = remember { mutableStateOf(CarActivity.carApps(c).toSet()) }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("Car apps") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                all.forEach { (name, pkg) ->
                    val on = pkg in chosen.value
                    ListItem(
                        headlineContent = { Text(name) },
                        leadingContent = { Checkbox(checked = on, onCheckedChange = null) },
                        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
                        modifier = Modifier.clickable { chosen.value = if (on) chosen.value - pkg else chosen.value + pkg },
                    )
                }
            }
        },
        confirmButton = {
            Button(onClick = {
                Actions.prefs(a).edit().putString("car_apps", all.map { it.second }.filter { it in chosen.value }.joinToString(",", postfix = ",")).apply()
                AppState.bump()
                close()
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = close) { Text("Cancel") } },
    )
}

// ------------------------------------------------------------------------------------------------ reply confirmation

@Composable
private fun ConfirmReply(a: CarActivity, c: Conversations.Conversation, said: String, landscape: Boolean) {
    val to = c.from.ifEmpty { c.appLabel }
    BoxWithConstraints(Modifier.fillMaxSize()) {
    Box(Modifier.verticalScroll(rememberScrollState()).fillMaxWidth().heightIn(min = maxHeight).padding(16.dp), contentAlignment = Alignment.Center) {
        Card(
            shape = RoundedCornerShape(32.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
            modifier = Modifier.widthIn(max = if (landscape) 620.dp else 560.dp).fillMaxWidth(),
        ) {
            Column(Modifier.padding(28.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("Reply to $to", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("\u201C$said\u201D", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center,
                    maxLines = 5, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(vertical = 20.dp))
                BigButton(R.drawable.ic_send, "Send", primary = true, modifier = Modifier.fillMaxWidth()) { a.sendConfirmed() }
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    BigButton(R.drawable.ic_mic, "Again", primary = false, modifier = Modifier.weight(1f)) { a.againConfirmed() }
                    BigButton(R.drawable.ic_close, "Cancel", primary = false, modifier = Modifier.weight(1f)) { a.hideConfirm() }
                }
            }
        }
    }
    }
}

// ------------------------------------------------------------------------------------------------ docked (split screen)

/** How much room the car screen has: all of it, or a strip beside another app in split screen. */
enum class Dock { FULL, STRIP, COLUMN, BAR, RAIL }

internal fun dockFor(w: Dp, h: Dp): Dock = when {
    w < 150.dp -> Dock.RAIL                 // a sliver beside the app (landscape, about 10%)
    h < 150.dp -> Dock.BAR                  // a sliver above or below it (portrait, about 10%)
    w < 340.dp && h > w -> Dock.COLUMN      // a third of a landscape screen
    h < 320.dp && w < 640.dp -> Dock.STRIP  // a third of a portrait screen
    else -> Dock.FULL
}

/**
 * The car screen beside another app: next turn, what's playing, the newest message, and buttons
 * for the assistant, phone and messages, so Maps or Spotify can have most of the screen.
 */
@Composable
fun DockedScreen(a: CarActivity, dock: Dock) {
    observeApp()
    val bg = MaterialTheme.colorScheme.surfaceContainerLow
    when (dock) {
        Dock.RAIL -> SplitBar(a, vertical = true)
        Dock.BAR -> SplitBar(a, vertical = false)
        Dock.STRIP, Dock.COLUMN -> {
            if (a.panel() != CarActivity.HOME) {
                Column(Modifier.fillMaxSize()) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
                        IconButton(onClick = { a.show(CarActivity.HOME) }, modifier = Modifier.knobFocus("Back").size(52.dp)) {
                            Icon(painterResource(R.drawable.ic_arrow_back), contentDescription = "Back")
                        }
                        Text(panelTitle(a.panel()), style = MaterialTheme.typography.titleLarge)
                    }
                    Box(Modifier.weight(1f)) { Panel(a, landscape = false) }
                }
                return
            }
            val unread = Conversations.recent().firstOrNull { it.unread }
            if (dock == Dock.STRIP) {
                Column(Modifier.fillMaxSize().background(bg).padding(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (CarActivity.navShared(a)) {
                            NavMini(a, Modifier.weight(1f))
                            if (unread != null) MessageMini(a, unread, Modifier.weight(1f), compact = true) else MiniPlayer(a, Modifier.weight(1f), next = false)
                        } else {
                            MiniPlayer(a, Modifier.weight(1f), next = false)
                            if (unread != null) MessageMini(a, unread, Modifier.weight(1f), compact = true)
                        }
                    }
                    DockButtons(a)
                }
            } else {
                Column(Modifier.fillMaxSize().background(bg).verticalScroll(rememberScrollState()).padding(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.weight(1f).padding(start = 8.dp)) { DockClock() }
                        MicButton(a, 56.dp)
                    }
                    if (CarActivity.navShared(a)) NavMini(a, Modifier.fillMaxWidth())
                    MiniPlayer(a, Modifier.fillMaxWidth(), next = true)
                    if (unread != null) MessageMini(a, unread, Modifier.fillMaxWidth())
                    DockButtons(a, mic = false)
                }
            }
        }
        Dock.FULL -> {}
    }
}

private fun panelTitle(p: String) = when (p) {
    CarActivity.MEDIA -> "Music"
    CarActivity.PHONE -> "Phone"
    CarActivity.MESSAGES -> "Messages"
    CarActivity.APPS -> "Apps"
    CarActivity.STEREO -> "Stereo"
    else -> ""
}

@Composable
private fun DockClock() {
    val c = LocalContext.current
    val now = rememberTicker(1000)
    Text(DateFormat.getTimeFormat(c).format(Date(now)), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Medium)
}

/** Phone, messages and apps as a row of large buttons (they open their panels in the dock). */
@Composable
private fun DockButtons(a: CarActivity, mic: Boolean = true) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
        if (mic) MicButton(a, 56.dp)
        DockIcon(R.drawable.ic_phone, "Phone") { a.show(CarActivity.PHONE) }
        DockIcon(R.drawable.ic_chat, "Messages", Conversations.unreadCount()) { a.show(CarActivity.MESSAGES) }
        DockIcon(R.drawable.ic_music_note, "Music") { a.show(CarActivity.MEDIA) }
        DockIcon(R.drawable.ic_apps, "Apps") { a.show(CarActivity.APPS) }
    }
}

/**
 * The car screen in split screen: only a bar of buttons, like Android Auto's taskbar. Apps open in
 * the other half. A vertical rail when the phone is sideways, a horizontal bar when upright.
 */
@Composable
fun SplitBar(c: Context, vertical: Boolean) {
    observeApp()
    val playing = MediaBridge.now().playing
    val navigating = NavWatcher.active()
    val items: @Composable () -> Unit = {
        FloatingActionButton(
            onClick = { Voice.assistant(c) }, shape = CircleShape,
            containerColor = MaterialTheme.colorScheme.primary, contentColor = MaterialTheme.colorScheme.onPrimary,
            modifier = Modifier.knobFocus("Voice assistant").size(56.dp),
        ) { Icon(painterResource(R.drawable.ic_mic), contentDescription = "Voice assistant", modifier = Modifier.size(26.dp)) }
        DockIcon(R.drawable.ic_navigation, if (navigating) "Navigation: ${NavWatcher.title}" else "Navigation",
            label = if (navigating) NavWatcher.title else null) { AppLog.lastAction = Actions.perform(c, "open_nav_app") }
        DockIcon(R.drawable.ic_library_music, "Music app") { AppLog.lastAction = Actions.perform(c, "open_music_app") }
        DockIcon(if (playing) R.drawable.ic_pause else R.drawable.ic_play_arrow, if (playing) "Pause" else "Play") { AppLog.lastAction = Actions.perform(c, "play_pause") }
        DockIcon(R.drawable.ic_phone, "Phone") { AppLog.lastAction = Actions.perform(c, "open_dialer") }
        DockIcon(R.drawable.ic_chat, "Messages", Conversations.unreadCount()) { AppLog.lastAction = Actions.perform(c, "open_messages") }
    }
    BoxWithConstraints(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceContainerLow)) {
        // Android opens split screen at half and half; only the user can drag the divider.
        val roomy = if (vertical) maxWidth > 200.dp else maxHeight > 200.dp
        val fullW = maxWidth
        val fullH = maxHeight
        val hint: @Composable () -> Unit = {
            if (roomy) Text("Drag the divider to make this smaller", style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center, modifier = Modifier.padding(12.dp).widthIn(max = 200.dp))
        }
        if (vertical) {
            Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.fillMaxHeight().verticalScroll(rememberScrollState()).heightIn(min = fullH),
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically)) { items() }
                hint()
            }
        } else {
            Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).widthIn(min = fullW),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceEvenly) { items() }
                hint()
            }
        }
    }
}

@Composable
private fun DockIcon(icon: Int, desc: String, badge: Int = 0, label: String? = null, onClick: () -> Unit) {
    // A label (the next turn's distance) sits on the button's lower edge, so buttons stay in line.
    Box(contentAlignment = Alignment.BottomCenter) {
        FilledTonalIconButton(onClick = onClick, modifier = Modifier.knobFocus(desc).size(52.dp)) {
            if (badge > 0) {
                BadgedBox(badge = { Badge { Text(if (badge > 9) "9+" else badge.toString()) } }) {
                    Icon(painterResource(icon), contentDescription = desc, modifier = Modifier.size(26.dp))
                }
            } else Icon(painterResource(icon), contentDescription = if (label.isNullOrEmpty()) desc else null,
                modifier = Modifier.size(26.dp).then(if (label.isNullOrEmpty()) Modifier else Modifier.padding(bottom = 10.dp)))
        }
        if (!label.isNullOrEmpty()) {
            Text(label, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, maxLines = 1,
                color = MaterialTheme.colorScheme.onPrimary,
                modifier = Modifier.padding(bottom = 2.dp).clip(RoundedCornerShape(50)).background(MaterialTheme.colorScheme.primary)
                    .padding(horizontal = 6.dp, vertical = 1.dp).semantics { contentDescription = desc })
        }
    }
}

/** Next turn (or a button to start navigating), small. */
@Composable
private fun NavMini(a: CarActivity, modifier: Modifier = Modifier) {
    observeApp()
    val c = LocalContext.current
    val shape = RoundedCornerShape(20.dp)
    Row(verticalAlignment = Alignment.CenterVertically,
        modifier = modifier.knobFocus("Open navigation", shape).clip(shape).background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .clickable { AppLog.lastAction = Actions.perform(a, "open_nav_app") }.padding(10.dp)) {
        val turn = NavWatcher.turnIcon
        if (NavWatcher.active() && turn != null) Image(turn.asImageBitmap(), contentDescription = null, modifier = Modifier.size(44.dp))
        else Icon(painterResource(R.drawable.ic_navigation), contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(36.dp))
        Column(Modifier.padding(start = 10.dp)) {
            if (NavWatcher.active()) {
                Text(NavWatcher.title.ifEmpty { NavWatcher.text }, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (NavWatcher.title.isNotEmpty() && NavWatcher.text.isNotEmpty()) {
                    Text(NavWatcher.text, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            } else {
                Text("Navigate", style = MaterialTheme.typography.titleMedium, maxLines = 1)
                Text(appLabel(c, Actions.prefs(c).getString("nav_package", Actions.MAPS)!!), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** What's playing, with play/pause (and next, if there's room). */
@Composable
private fun MiniPlayer(a: CarActivity, modifier: Modifier = Modifier, next: Boolean) {
    observeApp()
    rememberTicker(1000)
    val m = MediaBridge.now()
    val shape = RoundedCornerShape(20.dp)
    Row(verticalAlignment = Alignment.CenterVertically,
        modifier = modifier.clip(shape).background(MaterialTheme.colorScheme.surfaceContainerHigh).padding(8.dp)) {
        Box(Modifier.knobFocus("Music", shape).clip(RoundedCornerShape(12.dp)).clickable { a.show(CarActivity.MEDIA) }) { Art(m, 48.dp) }
        Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
            Text(if (m.empty()) "Music" else m.title.ifEmpty { m.appLabel }, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            val sub = when {
                m.empty() -> "Nothing playing"
                m.closed -> "Not playing"
                else -> m.artist
            }
            if (sub.isNotEmpty()) Text(sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        FilledIconButton(onClick = { AppLog.lastAction = Actions.perform(a, "play_pause") }, modifier = Modifier.knobFocus(if (m.playing) "Pause" else "Play").size(48.dp)) {
            Icon(painterResource(if (m.playing) R.drawable.ic_pause else R.drawable.ic_play_arrow), contentDescription = if (m.playing) "Pause" else "Play")
        }
        if (next) IconButton(onClick = { Actions.perform(a, "next") }, modifier = Modifier.knobFocus("Next").size(44.dp)) {
            Icon(painterResource(R.drawable.ic_skip_next), contentDescription = "Next")
        }
    }
}

/** The newest unread message, with read-aloud and reply (compact: tap it to hear it, two lines of text). */
@Composable
private fun MessageMini(a: CarActivity, c: Conversations.Conversation, modifier: Modifier = Modifier, compact: Boolean = false) {
    val name = c.from.ifEmpty { c.appLabel }
    val shape = RoundedCornerShape(20.dp)
    val read = { AppLog.lastAction = Messages.read(a, c); AppState.bump() }
    Row(verticalAlignment = Alignment.CenterVertically,
        modifier = modifier.clip(shape).background(MaterialTheme.colorScheme.tertiaryContainer)
            .then(if (compact) Modifier.knobFocus("Read aloud: $name", shape).clickable { read() } else Modifier).padding(8.dp)) {
        if (!compact) LetterAvatar(name, 40.dp)
        Column(Modifier.weight(1f).padding(horizontal = 8.dp)) {
            Text(name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onTertiaryContainer, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(c.text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onTertiaryContainer,
                maxLines = if (compact) 3 else 1, overflow = TextOverflow.Ellipsis)
        }
        if (!compact) IconButton(onClick = read, modifier = Modifier.knobFocus("Read aloud: $name").size(44.dp)) {
            Icon(painterResource(R.drawable.ic_record_voice_over), contentDescription = "Read aloud", tint = MaterialTheme.colorScheme.onTertiaryContainer)
        }
        if (c.canReply()) IconButton(onClick = { a.startReply(c) }, modifier = Modifier.knobFocus("Reply: $name").size(44.dp)) {
            Icon(painterResource(R.drawable.ic_reply), contentDescription = "Reply by voice", tint = MaterialTheme.colorScheme.onTertiaryContainer)
        }
    }
}
