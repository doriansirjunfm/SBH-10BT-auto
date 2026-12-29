package app.sphbuttons

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.MediaStore
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.sphbuttons.crp.CrpSession
import app.sphbuttons.ui.AppIcon
import app.sphbuttons.ui.SectionTitle
import app.sphbuttons.ui.SphTheme
import app.sphbuttons.ui.appLabel
import app.sphbuttons.ui.observeApp
import app.sphbuttons.ui.rememberPrefBoolean
import app.sphbuttons.ui.rememberPrefString
import java.io.File
import java.io.FileInputStream
import java.net.Inet4Address

/** Settings: connection status, setup, apps, button actions, testing and the log. Material 3 in Compose. */
class MainActivity : ComponentActivity() {
    private val askPerms = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (hasBluetoothPermission() && !CrpService.running && autoStart()) CrpService.start(this)
        app.sphbuttons.ui.AppState.bump()
    }
    private val askCall = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        app.sphbuttons.ui.AppState.bump()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppLog.init(this)
        current = java.lang.ref.WeakReference(this)
        enableEdgeToEdge()
        val crash = App.takeLastCrash(this)
        setContent {
            val wallpaper by rememberPrefBoolean("wallpaper_colors", true)
            SphTheme(wallpaperColors = wallpaper) { SettingsScreen(this, crash) }
        }
        askPermissions()
    }

    override fun onResume() {
        super.onResume()
        // On demand (the default) the service starts when the phone connects to the stereo, not here.
        if (!CrpService.running && hasBluetoothPermission() && autoStart() && !CrpService.onDemand(this)) CrpService.start(this)
        getSystemService(android.app.NotificationManager::class.java).cancel(2) // "tap to connect", if shown
        PhoneListener.wake(this)
        if (hasBluetoothPermission()) BtLinks.start(this, null) // music / calls icons at the top
        app.sphbuttons.ui.AppState.bump()
    }

    private fun autoStart() = Actions.prefs(this).getBoolean("start_on_boot", true)

    fun askPermissions() {
        val need = buildList {
            if (Build.VERSION.SDK_INT >= 31) add(Manifest.permission.BLUETOOTH_CONNECT)
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
        }.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (need.isNotEmpty()) askPerms.launch(need.toTypedArray())
    }

    fun askCallPermission() = askCall.launch(Manifest.permission.CALL_PHONE)

    /** Every step on the Setup page done. */
    fun setupComplete(): Boolean = hasBluetoothPermission() && MediaBridge.hasAccess(this) &&
        Settings.canDrawOverlays(this) && ignoringBattery()

    fun hasBluetoothPermission() = Build.VERSION.SDK_INT < 31 ||
        checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    fun hasCallPermission() = checkSelfPermission(Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED

    fun toggleService() {
        if (CrpService.running) {
            CrpService.stop(this)
            CrpService.running = false
        } else {
            if (!hasBluetoothPermission()) {
                Toast.makeText(this, "Allow 'Nearby devices' first", Toast.LENGTH_LONG).show()
                askPermissions()
                return
            }
            CrpService.start(this)
        }
        app.sphbuttons.ui.AppState.bump()
    }

    /** Paired Bluetooth devices: (name, address). */
    @SuppressLint("MissingPermission")
    fun bondedDevices(): List<Pair<String, String>> {
        if (!hasBluetoothPermission()) {
            askPermissions()
            return emptyList()
        }
        val a = getSystemService(BluetoothManager::class.java)?.adapter
        if (a == null || !a.isEnabled) {
            Toast.makeText(this, "Turn on Bluetooth first", Toast.LENGTH_LONG).show()
            return emptyList()
        }
        return a.bondedDevices.map { (it.name ?: it.address) to it.address }
    }

    fun nudge(address: String) {
        startForegroundService(Intent(this, CrpService::class.java).setAction(CrpService.ACTION_NUDGE).putExtra(CrpService.EXTRA_ADDRESS, address))
    }

    /** "Connect now": reopen the app's listening and nudge the stereo at once (starts the service if needed). */
    fun retryConnect() {
        if (!hasBluetoothPermission()) {
            askPermissions()
            return
        }
        startForegroundService(Intent(this, CrpService::class.java).setAction(CrpService.ACTION_RETRY))
        Toast.makeText(this, "Connecting to the stereo\u2026", Toast.LENGTH_SHORT).show()
    }

    /** Connect the stereo's missing music or calls link; Bluetooth settings if neither the stereo nor Android can. */
    fun connectLink(music: Boolean) {
        if (!hasBluetoothPermission()) {
            askPermissions()
            return
        }
        val r = CrpService.connectLink(this, music)
        if (r != null) {
            Toast.makeText(this, r, Toast.LENGTH_LONG).show()
        } else {
            Toast.makeText(this, "Tap the stereo in Bluetooth settings (or its gear) and turn on " + (if (music) "Media audio" else "Calls"), Toast.LENGTH_LONG).show()
            open(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
        }
        if (!Hub.connected()) retryConnect() // the app's own link too, while at it
        BtLinks.refresh(this)
    }

    fun setTestServer(on: Boolean) {
        if (on && !hasBluetoothPermission()) {
            askPermissions()
            return
        }
        startForegroundService(Intent(this, CrpService::class.java).setAction(CrpService.ACTION_TEST_SERVER).putExtra(CrpService.EXTRA_ON, on))
        CrpService.testServerOn = on
        app.sphbuttons.ui.AppState.bump()
    }

    fun open(intent: Intent) {
        try {
            startActivity(intent)
        } catch (e: Exception) {
            Toast.makeText(this, "Couldn't open that setting on this phone", Toast.LENGTH_LONG).show()
        }
    }

    fun appSettings(pkg: String = packageName) = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$pkg"))

    @SuppressLint("BatteryLife")
    fun askBattery() {
        val pm = getSystemService(PowerManager::class.java)
        if (pm.isIgnoringBatteryOptimizations(packageName)) open(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        else open(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
    }

    fun ignoringBattery() = getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)

    fun installed(pkg: String) = try {
        packageManager.getApplicationInfo(pkg, 0); true
    } catch (e: PackageManager.NameNotFoundException) {
        false
    }

    /** The phone's IPv4 address on Wi-Fi, for the PC simulator. */
    fun wifiAddress(): String? = try {
        val cm = getSystemService(ConnectivityManager::class.java)
        cm.getLinkProperties(cm.activeNetwork)?.linkAddresses
            ?.map { it.address }?.firstOrNull { it is Inet4Address && !it.isLoopbackAddress }?.hostAddress
    } catch (e: RuntimeException) {
        null
    }

    private fun readLog(): String {
        val f: File = AppLog.file() ?: return ""
        if (!f.exists()) return ""
        return try {
            FileInputStream(f).use { input ->
                val skip = maxOf(0L, f.length() - 2_000_000)
                input.skip(skip)
                String(input.readBytes(), Charsets.UTF_8)
            }
        } catch (e: Exception) {
            "could not read log: $e"
        }
    }

    /** The log with a short header; the recent lines in memory if the log file is empty. */
    fun logText(): String {
        val version = try {
            packageManager.getPackageInfo(packageName, 0).versionName
        } catch (e: Exception) {
            "?"
        }
        val header = "SPH Buttons $version, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}), ${Build.MANUFACTURER} ${Build.MODEL}\n" +
            "State: ${AppLog.state}\n\n"
        val body = readLog().ifBlank { AppLog.recent(400) }.ifBlank { "(the log is empty)\n" }
        return header + body
    }

    /** Saves the log to Downloads, telling Android when it's complete so other apps see its full size. */
    fun saveLog() {
        if (Build.VERSION.SDK_INT < 29) {
            shareLog()
            return
        }
        val name = "sph-buttons-log-${System.currentTimeMillis()}.txt"
        val v = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "text/plain")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v)
        if (uri == null) {
            Toast.makeText(this, "Could not save", Toast.LENGTH_LONG).show()
            return
        }
        try {
            val bytes = logText().toByteArray(Charsets.UTF_8)
            contentResolver.openOutputStream(uri, "wt")?.use { it.write(bytes) } ?: throw java.io.IOException("no output stream")
            contentResolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            Toast.makeText(this, "Saved to Downloads as $name (${bytes.size / 1024 + 1} KB)", Toast.LENGTH_LONG).show()
        } catch (e: Exception) {
            contentResolver.delete(uri, null, null)
            Toast.makeText(this, "Could not save: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    /** Shares the log as a .txt attachment (a long log is too big to send as message text). */
    fun shareLog() {
        try {
            val dir = File(cacheDir, "logs").apply { mkdirs() }
            val f = File(dir, "sph-buttons-log.txt")
            f.writeText(logText(), Charsets.UTF_8)
            val uri = androidx.core.content.FileProvider.getUriForFile(this, "$packageName.files", f)
            val i = Intent(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_SUBJECT, "SPH Buttons log")
                .putExtra(Intent.EXTRA_STREAM, uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            i.clipData = android.content.ClipData.newRawUri("SPH Buttons log", uri)
            startActivity(Intent.createChooser(i, "Share log"))
        } catch (e: Exception) {
            Toast.makeText(this, "Could not share: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    companion object {
        const val SMART_SYNC = "jp.pioneer.carsync"
        private var current = java.lang.ref.WeakReference<MainActivity>(null)

        /** Closes the settings screen if it's open (the stereo disconnected). */
        @JvmStatic
        fun finishIfOpen() {
            current.get()?.let { if (!it.isFinishing) it.finishAndRemoveTask() }
        }

        val STEREO_BUTTONS = listOf("NAVI", "NAVI_DOUBLE", "NAVI_LONG", "MUSIC", "MUSIC_DOUBLE", "MUSIC_LONG",
            "PHONE", "PHONE_DOUBLE", "PHONE_LONG", "MAIL", "MAIL_DOUBLE", "MAIL_LONG",
            "VOICE", "VOICE_DOUBLE", "VOICE_LONG", "BACK", "BACK_DOUBLE", "BACK_LONG", "APP", "APP_DOUBLE", "AV")
        val KNOB = listOf("KNOB_PUSH", "KNOB_RIGHT", "KNOB_LEFT")
        val MEDIA = listOf("MEDIA_PLAY_PAUSE", "MEDIA_PLAY", "MEDIA_PAUSE", "MEDIA_NEXT", "MEDIA_PREVIOUS",
            "MEDIA_FAST_FORWARD", "MEDIA_REWIND", "APP_REQUEST")

        /** Plain-language name for a stereo button event. */
        @JvmStatic
        fun buttonName(name: String): String = if (name.endsWith("_DOUBLE")) buttonName(name.removeSuffix("_DOUBLE")) + " (double press)" else when (name) {
            "NAVI" -> "Navi"
            "NAVI_LONG" -> "Navi (hold)"
            "MUSIC" -> "Music"
            "MUSIC_LONG" -> "Music (hold)"
            "PHONE" -> "Phone"
            "PHONE_LONG" -> "Phone (hold)"
            "MAIL" -> "Messages"
            "MAIL_LONG" -> "Messages (hold)"
            "VOICE" -> "Mic"
            "VOICE_LONG" -> "Mic (hold)"
            "BACK" -> "Back"
            "BACK_LONG" -> "Back (hold)"
            "APP" -> "App"
            "AV" -> "App (hold)"
            "KNOB_PUSH" -> "Push knob"
            "KNOB_RIGHT" -> "Turn knob right"
            "KNOB_LEFT" -> "Turn knob left"
            "MEDIA_PLAY_PAUSE" -> "Play/pause"
            "MEDIA_PLAY" -> "Play"
            "MEDIA_PAUSE" -> "Pause"
            "MEDIA_NEXT" -> "Next track"
            "MEDIA_PREVIOUS" -> "Previous track"
            "MEDIA_FAST_FORWARD" -> "Fast forward"
            "MEDIA_REWIND" -> "Rewind"
            "APP_REQUEST" -> "Stereo asks to open an app"
            else -> name
        }
    }
}

// ---------------------------------------------------------------------------------------------- screen

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(a: MainActivity, initialCrash: String?) {
    val scroll = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    var crash by remember { mutableStateOf(initialCrash) }
    var mappingFor by remember { mutableStateOf<String?>(null) }
    var appPickerFor by remember { mutableStateOf<Pair<String, String>?>(null) }
    var stereoPicker by remember { mutableStateOf<List<Pair<String, String>>?>(null) }
    observeApp()

    var page by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<String?>(null) }
    androidx.activity.compose.BackHandler(enabled = page != null) { page = null }
    val current = SETTINGS_PAGES.firstOrNull { it.id == page }

    Scaffold(
        modifier = Modifier.nestedScroll(scroll.nestedScrollConnection),
        topBar = {
            TopAppBar(
                title = { Text(current?.title ?: "SPH Buttons") },
                navigationIcon = {
                    if (current != null) {
                        IconButton(onClick = { page = null }) { Icon(icon(R.drawable.ic_arrow_back), contentDescription = "Back") }
                    }
                },
                actions = { if (current == null) LinkIcons(a) }, // main screen; settings pages keep their title room
                scrollBehavior = scroll,
                colors = TopAppBarDefaults.topAppBarColors(scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer),
            )
        },
    ) { pad ->
        LazyColumn(
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = pad.calculateTopPadding() + 4.dp, bottom = pad.calculateBottomPadding() + 32.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            when (page) {
                null -> {
                    item { StatusCard(a, onConnect = { stereoPicker = a.bondedDevices().takeIf { it.isNotEmpty() } }) }
                    if (!a.setupComplete()) item { SetupReminder { page = "setup" } }
                    item { SettingsIndex { page = it } }
                }
                "car" -> item { CarScreenGroup(a) }
                "apps" -> item { AppsGroup(a) { label, key -> appPickerFor = label to key } }
                "music" -> item { MusicGroup() }
                "sound" -> item {
                    SettingsGroup("Sound", "Changes the stereo's own settings, as Smart Sync did. Only what this stereo offers is shown.") {
                        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            VolumeControls()
                            SoundControls()
                        }
                    }
                }
                "stereo_settings" -> item {
                    Column(verticalArrangement = Arrangement.spacedBy(20.dp)) {
                        StereoSettingsGroups { title, content ->
                            SettingsGroup(title) {
                                Box(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) { content() }
                            }
                        }
                    }
                }
                "voice" -> item { VoiceGroup() }
                "messages" -> item { MessagesGroup() }
                "buttons" -> {
                    item { ButtonsGroup("Button actions", "Tap a button to change what it does. The stereo decides how long a hold takes; a double press is quicker. A button with a double-press action waits a moment after a single press to see if a second one follows.", MainActivity.STEREO_BUTTONS) { mappingFor = it } }
                    if (Actions.prefs(a).getBoolean("knob_seen", false)) {
                        item { ButtonsGroup("Knob", "While the car screen is open, the knob moves around it instead (see Car screen).", MainActivity.KNOB) { mappingFor = it } }
                    }
                    item { ButtonsGroup("Media buttons", "Sent by the stereo while its source is App.", MainActivity.MEDIA) { mappingFor = it } }
                }
                "stereo" -> {
                    item { StereoGroup() }
                    item { ProfileGroup() }
                    item { ConnectionGroup() }
                }
                "setup" -> item { SetupGroup(a) }
                "help" -> {
                    item { NavigationCheckGroup() }
                    item { TestingGroup(a) }
                    item { LogGroup(a) }
                }
            }
        }
    }

    mappingFor?.let { button -> MappingDialog(button) { mappingFor = null } }
    appPickerFor?.let { (label, key) -> AppPickerDialog(label, key) { appPickerFor = null } }
    stereoPicker?.let { devices ->
        AlertDialog(
            onDismissRequest = { stereoPicker = null },
            title = { Text("Which device is your stereo?") },
            text = {
                Column {
                    devices.forEach { (name, addr) ->
                        ListItem(
                            headlineContent = { Text(name) },
                            supportingContent = { Text(addr) },
                            modifier = Modifier.clickable { stereoPicker = null; a.nudge(addr) },
                            colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
                        )
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { stereoPicker = null }) { Text("Cancel") } },
        )
    }
    crash?.let { report ->
        val first = report.lines().getOrNull(1) ?: report
        AlertDialog(
            onDismissRequest = { crash = null },
            title = { Text("SPH Buttons stopped unexpectedly last time") },
            text = { Text("The details are in the log:\n\n$first\n\nSave the log and send it so it can be fixed.") },
            confirmButton = { Button(onClick = { crash = null; a.saveLog() }) { Text("Save log") } },
            dismissButton = { TextButton(onClick = { crash = null }) { Text("Later") } },
        )
    }
}

// ---------------------------------------------------------------------------------------------- building blocks

/** A titled group of settings on a rounded surface. */
/** Phone calls while driving: where the call's sound and microphone go, and the call on the car screen. */
@Composable
private fun CallSettings() {
    observeApp()
    val c = LocalContext.current
    val where by rememberPrefString("call_audio", "stereo")
    // apply a change at once if the stereo is connected
    androidx.compose.runtime.LaunchedEffect(where) { if (Hub.connected()) CrpService.applyCallAudio(c) }
    SectionTitle("Phone calls", Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp))
    Text("Android uses the same device for a call's sound and its microphone, so the car speakers can't be combined with the phone's microphone. " +
        "For calls through the car speakers, plug a microphone into the back of the stereo.",
        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
    RadioRows("call_audio", "stereo", listOf(
        "stereo" to "On the stereo: its speakers and its microphone",
        "speaker" to "On the phone: loudspeaker and phone microphone",
        "earpiece" to "On the phone: earpiece and phone microphone"))
    val link = Hub.session?.takeIf { it.isStarted }?.phoneLink?.status ?: ""
    if (link.isNotEmpty()) Text("Stereo: $link", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
    ListItem(
        headlineContent = { Text("If calls still go to the stereo") },
        supportingContent = { Text("Open Bluetooth settings, tap the gear next to the stereo and turn off Calls. Music and this app keep working.") },
        leadingContent = { Icon(icon(R.drawable.ic_bluetooth), contentDescription = null) },
        colors = rowColors,
        modifier = Modifier.clickable { c.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) },
    )
    SwitchRow("Show calls on the car screen", "calls_on_car_screen", true, "With the phone app's own buttons, instead of its portrait call screen")
    SwitchRow("Keep the display sideways during calls", "call_keep_sideways", true, "If the phone was sideways when the call started")
}

/** A page of settings, opened from the main list. */
data class SettingsPage(val id: String, val title: String, val icon: Int, val summary: String)

val SETTINGS_PAGES = listOf(
    SettingsPage("car", "Car screen", R.drawable.ic_home, "Opening it, car bar, lock screen, colors"),
    SettingsPage("apps", "Your apps", R.drawable.ic_apps, "Navigation, music, custom app, home address, favorite"),
    SettingsPage("music", "Music", R.drawable.ic_music_note, "Which app is followed, stereo source"),
    SettingsPage("sound", "Stereo sound", R.drawable.ic_tune, "Equalizer, fader and balance, loudness, volume"),
    SettingsPage("stereo_settings", "Stereo settings", R.drawable.ic_radio, "Sound FX, illumination, radio, system: as in Smart Sync"),
    SettingsPage("voice", "Voice", R.drawable.ic_mic, "Microphone and assistant"),
    SettingsPage("messages", "Messages", R.drawable.ic_chat, "Alerts, reading aloud, auto-reply"),
    SettingsPage("buttons", "Stereo buttons", R.drawable.ic_dialpad, "What each button does"),
    SettingsPage("stereo", "Stereo and connection", R.drawable.ic_bluetooth, "Source, connecting, closing, notification"),
    SettingsPage("setup", "Setup", R.drawable.ic_done, "Permissions, notification access, battery"),
    SettingsPage("help", "Troubleshooting", R.drawable.ic_bug_report, "Navigation check, PC simulator, log"),
)

@Composable
fun SettingsIndex(open: (String) -> Unit) {
    Card(
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(vertical = 4.dp)) {
            SETTINGS_PAGES.forEach { p ->
                ListItem(
                    headlineContent = { Text(p.title) },
                    supportingContent = { Text(p.summary) },
                    leadingContent = { Icon(icon(p.icon), contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
                    trailingContent = { Icon(icon(R.drawable.ic_chevron_right), contentDescription = null) },
                    colors = rowColors,
                    modifier = Modifier.clickable { open(p.id) },
                )
            }
        }
    }
}

/** Shown on the main page until every setup step is done. */
@Composable
fun SetupReminder(open: () -> Unit) {
    Card(
        onClick = open,
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer),
        modifier = Modifier.fillMaxWidth(),
    ) {
        ListItem(
            headlineContent = { Text("Finish setup") },
            supportingContent = { Text("Some permissions are still needed for buttons, music or messages to work") },
            leadingContent = { Icon(icon(R.drawable.ic_done), contentDescription = null) },
            trailingContent = { Icon(icon(R.drawable.ic_chevron_right), contentDescription = null) },
            colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.tertiaryContainer),
        )
    }
}

@Composable
fun SettingsGroup(title: String, note: String? = null, content: @Composable () -> Unit) {
    Column {
        SectionTitle(title, Modifier.padding(start = 4.dp, bottom = 8.dp))
        if (note != null) {
            Text(note, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 4.dp, end = 4.dp, bottom = 8.dp))
        }
        Card(
            shape = RoundedCornerShape(24.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
            modifier = Modifier.fillMaxWidth(),
        ) { Column(Modifier.padding(vertical = 4.dp)) { content() } }
    }
}

private val rowColors @Composable get() = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainer)

@Composable
fun SwitchRow(title: String, key: String, default: Boolean, subtitle: String? = null) {
    var on by rememberPrefBoolean(key, default)
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = subtitle?.let { { Text(it) } },
        trailingContent = { Switch(checked = on, onCheckedChange = null) },
        colors = rowColors,
        modifier = Modifier.toggleable(value = on, role = Role.Switch) { on = it },
    )
}

@Composable
fun RadioRows(key: String, default: String, options: List<Pair<String, String>>) {
    var value by rememberPrefString(key, default)
    options.forEach { (v, label) ->
        ListItem(
            headlineContent = { Text(label) },
            leadingContent = { RadioButton(selected = value == v, onClick = null) },
            colors = rowColors,
            modifier = Modifier.selectable(selected = value == v, role = Role.RadioButton) { value = v },
        )
    }
}

@Composable
fun ClickRow(title: String, subtitle: String? = null, leading: (@Composable () -> Unit)? = null, onClick: () -> Unit) {
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = subtitle?.let { { Text(it) } },
        leadingContent = leading,
        trailingContent = { Icon(painterResource(R.drawable.ic_chevron_right), contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
        colors = rowColors,
        modifier = Modifier.clickable(onClick = onClick),
    )
}

@Composable
fun TextPref(label: String, key: String, keyboard: KeyboardType = KeyboardType.Text, supporting: String? = null) {
    var value by rememberPrefString(key, "")
    OutlinedTextField(
        value = value,
        onValueChange = { value = it },
        label = { Text(label) },
        supportingText = supporting?.let { { Text(it) } },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = keyboard),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
    )
}

@Composable
private fun StepMark(done: Boolean) {
    if (done) {
        Box(Modifier.size(28.dp).background(MaterialTheme.colorScheme.primary, CircleShape), contentAlignment = Alignment.Center) {
            Icon(painterResource(R.drawable.ic_done), contentDescription = "Done", tint = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.size(18.dp))
        }
    } else {
        Box(Modifier.size(28.dp).border(2.dp, MaterialTheme.colorScheme.outline, CircleShape))
    }
}

@Composable
private fun icon(res: Int): Painter = painterResource(res)

// ---------------------------------------------------------------------------------------------- links

/** One of the three connections to the stereo: the phone's music and calls links, and this app's own. */
private data class Link(val label: String, val icon: Int, val up: Boolean, val connecting: Boolean, val connect: () -> Unit)

private fun links(a: MainActivity): List<Link> = listOf(
    Link("Music", R.drawable.ic_music_note, BtLinks.musicUp(), BtLinks.music == android.bluetooth.BluetoothProfile.STATE_CONNECTING) { a.connectLink(true) },
    Link("Calls", R.drawable.ic_phone, BtLinks.callsUp(), BtLinks.calls == android.bluetooth.BluetoothProfile.STATE_CONNECTING) { a.connectLink(false) },
    Link("App", R.drawable.ic_bluetooth, Hub.connected(), false) { a.retryConnect() },
)

/** Small icons at the top: lit when connected, faded when not. Tap a faded one to connect it. */
@Composable
fun LinkIcons(a: MainActivity) {
    observeApp()
    links(a).forEach { l ->
        IconButton(onClick = {
            if (l.up) Toast.makeText(a, "${l.label}: connected", Toast.LENGTH_SHORT).show() else l.connect()
        }) {
            Icon(icon(l.icon), contentDescription = "${l.label}: " + if (l.up) "connected" else "not connected, tap to connect",
                tint = if (l.up) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.38f))
        }
    }
}

/** On the status card: what's connected, with Connect next to whatever isn't. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LinksRow(a: MainActivity) {
    observeApp()
    val all = links(a)
    val on = MaterialTheme.colorScheme.onPrimaryContainer
    val summary = when {
        BtLinks.musicUp() && BtLinks.callsUp() -> "Phone connected to the stereo for music and calls"
        BtLinks.musicUp() -> "Phone connected to the stereo for music only"
        BtLinks.callsUp() -> "Phone connected to the stereo for calls only"
        BtLinks.music == -1 && BtLinks.calls == -1 -> "Bluetooth links: unknown"
        else -> "Phone not connected to the stereo"
    }
    Text(summary, style = MaterialTheme.typography.bodyMedium, color = on)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        all.forEach { l ->
            FilterChip(
                selected = l.up,
                onClick = { if (!l.up) l.connect() },
                label = { Text(if (l.up) "${l.label} \u2713" else if (l.connecting) "${l.label}: connecting\u2026" else "${l.label}: Connect") },
                leadingIcon = { Icon(icon(l.icon), contentDescription = null, modifier = Modifier.size(18.dp)) },
            )
        }
    }
}

// ---------------------------------------------------------------------------------------------- groups

@Composable
fun StatusCard(a: MainActivity, onConnect: () -> Unit) {
    observeApp()
    val running = CrpService.running
    Card(shape = RoundedCornerShape(28.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
        modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(if (running) AppLog.state else if (CrpService.onDemand(a)) "Not running: starts when the phone connects to the stereo" else "Not running", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onPrimaryContainer)
            Text("Last button: ${AppLog.lastButton}", style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onPrimaryContainer)
            if (AppLog.lastAction.isNotEmpty()) Text(AppLog.lastAction, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onPrimaryContainer)
            val np = MediaBridge.nowPlaying
            if (np.isNotEmpty()) Text("Now playing: $np", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onPrimaryContainer)
            if (Messages.latestText.isNotEmpty()) {
                Text("Latest message: ${Messages.latestFrom} (${Messages.latestApp})", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onPrimaryContainer)
            }
            LinksRow(a)
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(onClick = { a.toggleService() }) { Text(if (running) "Stop" else "Start") }
                FilledTonalButton(onClick = onConnect) { Text("Connect to stereo") }
            }
        }
    }
}

@Composable
fun CarScreenGroup(a: MainActivity) {
    SettingsGroup("Car screen", "A driving-friendly screen with navigation, music, calls and messages, and a bar that stays on top of other apps while you drive.") {
        ListItem(
            headlineContent = { Text("Open the car screen") },
            leadingContent = { Icon(icon(R.drawable.ic_home), contentDescription = null) },
            colors = rowColors,
            modifier = Modifier.clickable { CarActivity.open(a, CarActivity.HOME) },
        )
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        SwitchRow("Open it when the stereo connects", "car_auto", true)
        SwitchRow("Car bar over other apps", "car_bar", false, "Optional shortcuts on the screen edge over Maps, Spotify and others. The stereo's buttons do the same")
        SwitchRow("Fold the car bar into a small tab", "car_bar_fold", true, "After a few seconds; tap the tab to open it")
        RadioRows("car_bar_side", "right", listOf("right" to "Car bar on the right edge", "left" to "Car bar on the left edge"))
        SwitchRow("Show on top of the lock screen", "car_over_lock", true)
        SwitchRow("Read my voice replies back before sending", "read_back", true)
        // Only stereos with a knob (other Pioneer models) send knob turns; the SPH-10BT has none.
        if (Actions.prefs(a).getBoolean("knob_seen", false)) SwitchRow("Stereo knob moves around the car screen", "knob_screen", true, "While the car screen is open")
        SwitchRow("Use wallpaper colors", "wallpaper_colors", true, if (Build.VERSION.SDK_INT >= 31) "Material You, here and on the car screen" else "Needs Android 12 or newer")
    }
}

@Composable
fun SetupGroup(a: MainActivity) {
    observeApp()
    SettingsGroup("Setup", "Each step only needs doing once.") {
        val c = LocalContext.current
        ListItem(headlineContent = { Text("Nearby devices and notifications permission") }, leadingContent = { StepMark(a.hasBluetoothPermission()) },
            colors = rowColors, modifier = Modifier.clickable { a.askPermissions() })
        val access = MediaBridge.hasAccess(c)
        ListItem(headlineContent = { Text("Notification access") }, supportingContent = { Text("Music and message apps") },
            leadingContent = { StepMark(access) }, colors = rowColors,
            modifier = Modifier.clickable { a.open(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) })
        if (!access) {
            ListItem(
                headlineContent = { Text("Switch greyed out?") },
                supportingContent = { Text("Tap here, then \u22EE (top right) \u2192 Allow restricted settings, and try again") },
                leadingContent = { Spacer(Modifier.size(28.dp)) },
                colors = rowColors,
                modifier = Modifier.clickable { a.open(a.appSettings()) },
            )
        }
        ListItem(headlineContent = { Text("Allow opening apps from the background") }, leadingContent = { StepMark(Settings.canDrawOverlays(c)) },
            colors = rowColors, modifier = Modifier.clickable { a.open(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${c.packageName}"))) })
        ListItem(headlineContent = { Text("Keep running in the background") }, supportingContent = { Text("No battery limits") },
            leadingContent = { StepMark(a.ignoringBattery()) }, colors = rowColors, modifier = Modifier.clickable { a.askBattery() })
        if (a.installed(MainActivity.SMART_SYNC)) {
            ListItem(
                headlineContent = { Text("Smart Sync is installed") },
                supportingContent = { Text("Tap to disable or force stop it, or it may answer the stereo instead of this app.") },
                leadingContent = { Icon(icon(R.drawable.ic_close), contentDescription = null, tint = MaterialTheme.colorScheme.error) },
                colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.errorContainer,
                    headlineColor = MaterialTheme.colorScheme.onErrorContainer, supportingColor = MaterialTheme.colorScheme.onErrorContainer),
                modifier = Modifier.clickable { a.open(a.appSettings(MainActivity.SMART_SYNC)) },
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun StereoGroup() {
    observeApp()
    val s = Hub.session
    val connected = s != null && s.isStarted
    SettingsGroup("Stereo") {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(if (connected && s!!.currentSource() >= 0) "Source: ${CrpSession.sourceName(s.currentSource())}" else "Not connected",
                style = MaterialTheme.typography.titleMedium)
            if (connected) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    s!!.supportedSources().filter { it != 8 && it != 13 && it != 14 }.forEach { code ->
                        FilterChip(
                            selected = s.currentSource() == code,
                            onClick = { Hub.send("Source switch") { it.switchSource(code) } },
                            label = { Text(CrpSession.sourceName(code)) },
                        )
                    }
                }
            }
            val info = AppLog.info.toString().trim()
            if (info.isNotEmpty()) Text(info, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
fun AppsGroup(a: MainActivity, pick: (String, String) -> Unit) {
    observeApp()
    val c = LocalContext.current
    SettingsGroup("Your apps") {
        for ((label, key, def) in listOf(Triple("Navigation app", "nav_package", Actions.MAPS), Triple("Music app", "music_package", "com.spotify.music"), Triple("Custom app", "custom_package", ""))) {
            val pkg = Actions.prefs(c).getString(key, def) ?: ""
            ClickRow(label, if (pkg.isEmpty()) "None" else if (a.installed(pkg)) appLabel(c, pkg) else "$pkg (not installed)",
                leading = { if (pkg.isNotEmpty()) AppIcon(c, pkg, 40.dp) else Spacer(Modifier.size(40.dp)) }) { pick(label, key) }
        }
        TextPref("Home address", "home_address", supporting = "For \u201CNavigate to home address\u201D")
        TextPref("Favorite phone number", "favorite_number", KeyboardType.Phone)
        ListItem(
            headlineContent = { Text("Allow direct calls") },
            supportingContent = { Text("Optional: \u201CCall favorite\u201D calls straight away instead of opening the dialer") },
            leadingContent = { StepMark(a.hasCallPermission()) },
            colors = rowColors,
            modifier = Modifier.clickable { a.askCallPermission() },
        )
    }
}

@Composable
fun MusicGroup() {
    val c = LocalContext.current
    val chosen = appLabel(c, MediaBridge.chosenApp(c))
    SettingsGroup("Music", "Which app the car screen, car bar and stereo's media buttons control:") {
        RadioRows("music_follow", "chosen", listOf(
            "chosen" to "Only $chosen (play starts it when it's closed)",
            "any" to "Any music app that's playing (never video calls or browsers)"))
        SwitchRow("Play $chosen when the stereo switches to App", "app_source_plays", true, "With the stereo's source button, as Smart Sync did")
        SectionTitle("When music starts playing and the stereo is on radio or off:", Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp))
        RadioRows("auto_source", "bt", listOf("bt" to "Switch the stereo to Bluetooth audio", "app" to "Switch to its App source (shows song details)", "none" to "Don't switch"))
    }
}

@Composable
fun VoiceGroup() = SettingsGroup("Voice", "Which microphone the assistant and voice replies use, which assistant opens, and where phone calls go.") {
    RadioRows("mic", "phone", listOf("phone" to "Phone's microphone", "stereo" to "Stereo's microphone (needs a mic plugged into the stereo)"))
    CallSettings()
    val c = LocalContext.current
    SectionTitle("Assistant for the mic buttons", Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp))
    RadioRows("assistant_app", "auto", listOf("auto" to "Automatic: the phone's default assistant, as holding the side button (Gemini)") +
        Voice.assistantApps(c).map { it to appLabel(c, it) })
    ListItem(headlineContent = { Text("Try it") }, colors = rowColors,
        modifier = Modifier.clickable { AppLog.lastAction = Voice.assistant(c) })
    ListItem(headlineContent = { Text("Phone's default assistant") }, supportingContent = { Text("Android's setting used by Automatic") },
        colors = rowColors, modifier = Modifier.clickable {
            try {
                c.startActivity(Intent(Settings.ACTION_VOICE_INPUT_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (e: android.content.ActivityNotFoundException) {
                c.startActivity(Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        })
}

@Composable
fun MessagesGroup() = SettingsGroup("Messages", "Works with texting and chat apps (Messages, WhatsApp, Telegram, Signal, Messenger and others). Hold the messages button to hear the latest one.") {
    SwitchRow("Show new messages on the stereo", "message_alert", true)
    SwitchRow("Read new messages aloud automatically", "read_messages", false)
    SwitchRow("Switch the stereo to its speech source while reading", "reading_source", true)
    SwitchRow("Auto-reply while driving", "auto_reply", false, "Once per person per drive, never to group chats")
    TextPref("Auto-reply text", "auto_reply_text", supporting = "Blank for \u201C${AutoReply.DEFAULT_TEXT}\u201D")
}

@Composable
fun ProfileGroup() {
    observeApp()
    val c = LocalContext.current
    var shown by remember { mutableStateOf(0) }
    val summary = remember(shown, AppLog.state) { Profile.summary(c) }
    SettingsGroup("Settings profile", "Keeps your settings when the car turns off: the app saves them as they change (in the app or on the stereo) and sets them again each time the stereo connects. Radio presets can't be included; the stereo keeps those itself.") {
        SwitchRow("Restore settings on connect", Profile.KEY_ON, true, summary)
        SwitchRow("Stereo volume", Profile.KEY_VOLUME, true, "Needs a stereo that reports its volume (protocol 4.1)")
        SwitchRow("Sound", Profile.KEY_SOUND, true, "Equalizer and custom bands, fader/balance, subwoofer, bass boost, loudness, sound retriever")
        SwitchRow("Phone call and music volume", Profile.KEY_PHONE, true, "The phone's own volume while it plays through the stereo")
        ClickRow("Forget saved settings", "The next connection saves the stereo's settings as they are then") {
            Profile.forget(c)
            shown++
            Toast.makeText(c, "Saved settings forgotten", Toast.LENGTH_SHORT).show()
        }
    }
}

@Composable
fun ConnectionGroup() = SettingsGroup("Connection") {
    SwitchRow("Start automatically", "start_on_boot", true, "When the phone connects to the stereo")
    SectionTitle("Listening for the stereo", Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp))
    RadioRows("listen_mode", "connected", listOf(
        "connected" to "Only while the phone is connected to the stereo (nothing runs and no notification between drives; needs no battery limits)",
        "always" to "All the time (a silent notification stays)"))
    SwitchRow("Ask the stereo to connect if it doesn't by itself", "auto_nudge", true)
    val c = LocalContext.current
    ListItem(
        headlineContent = { Text("Hide the \u201CWaiting for the stereo\u201D notification") },
        supportingContent = { Text("Android requires it while the app listens. It's already silent and folded away; turn it off here and the app keeps working") },
        colors = rowColors,
        modifier = Modifier.clickable {
            val i = if (Build.VERSION.SDK_INT >= 26) Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, c.packageName).putExtra(Settings.EXTRA_CHANNEL_ID, CrpService.CHANNEL)
            else Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${c.packageName}"))
            try {
                c.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (e: android.content.ActivityNotFoundException) {
                c.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, c.packageName)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        },
    )
    SwitchRow("Close the app when the stereo disconnects", "quit_on_disconnect", true,
        "When the car is switched off or Bluetooth is turned off. Off: wait a minute first. It still starts again when the stereo reconnects.")
}

@Composable
fun ButtonsGroup(title: String, note: String, buttons: List<String>, edit: (String) -> Unit) {
    observeApp()
    val c = LocalContext.current
    val seen = Actions.prefs(c).getStringSet("seen_buttons", emptySet()) ?: emptySet()
    val (has, notSeen) = if (seen.isEmpty()) buttons to emptyList() else buttons.partition { CrpService.baseButton(it) in seen || !it.matches(Regex("[A-Z]+(_LONG|_DOUBLE)?|AV")) }
    ButtonRows(title, note, has, edit)
    if (notSeen.isNotEmpty()) {
        Spacer(Modifier.height(16.dp))
        ButtonRows("Not seen from your stereo yet", "These buttons haven't been pressed on your stereo; it may not have them.", notSeen, edit)
    }
}

@Composable
private fun ButtonRows(title: String, note: String, buttons: List<String>, edit: (String) -> Unit) {
    val c = LocalContext.current
    SettingsGroup(title, note) {
        buttons.forEach { b ->
            ListItem(
                headlineContent = { Text(MainActivity.buttonName(b)) },
                trailingContent = { Text(Actions.label(Actions.actionFor(c, b)), color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodyMedium) },
                colors = rowColors,
                modifier = Modifier.clickable { edit(b) },
            )
        }
    }
}

@Composable
fun TestingGroup(a: MainActivity) {
    observeApp()
    SettingsGroup("Testing", "For testing at home with the PC stereo simulator (tools/stereo_sim.py). Turn it off when you're done: while it's on, anyone on your Wi-Fi network could press the app's buttons.") {
        val on = CrpService.testServerOn
        ListItem(
            headlineContent = { Text("Test stereo over Wi-Fi") },
            supportingContent = if (on) ({ Text("On the PC run:  python stereo_sim.py ${a.wifiAddress() ?: "<phone's Wi-Fi address>"}", fontFamily = FontFamily.Monospace) }) else null,
            trailingContent = { Switch(checked = on, onCheckedChange = null) },
            colors = rowColors,
            modifier = Modifier.toggleable(value = on, role = Role.Switch) { a.setTestServer(it) },
        )
    }
}

/** Shows what the navigation app shares, to explain an empty navigation card. */
@Composable
fun NavigationCheckGroup() {
    observeApp()
    val c = LocalContext.current
    val navPkg = Actions.prefs(c).getString("nav_package", Actions.MAPS) ?: Actions.MAPS
    val waze = navPkg == Actions.WAZE
    SettingsGroup("Navigation check", "The car screen reads the next turn from the navigation app's notification. " +
        "Start navigating, then tap Check now to see what ${appLabel(c, navPkg)} shares." +
        if (waze) " Waze doesn't share turn directions with other apps, so with Waze the car screen shows no navigation card; Google Maps does share them." else "") {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(if (PhoneListener.connected()) "Notification listener: connected" else "Notification listener: NOT connected (check Notification access above)",
                style = MaterialTheme.typography.bodyMedium)
            Text("Showing on the car screen: " + if (NavWatcher.active()) "${NavWatcher.title} ${NavWatcher.text}".trim() else "nothing",
                style = MaterialTheme.typography.bodyMedium)
            if (PhoneListener.lastScan.isNotEmpty()) Text(PhoneListener.lastScan, style = MaterialTheme.typography.bodySmall)
            val lines = synchronized(NavWatcher.seen) { NavWatcher.seen.toList() }
            if (lines.isEmpty()) Text("No notifications seen from navigation apps since SPH Buttons started.", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            lines.forEach { Text(it, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace) }
            FilledTonalButton(onClick = { PhoneListener.rescan(); app.sphbuttons.ui.AppState.bump() }) { Text("Check now") }
        }
    }
}

@Composable
fun LogGroup(a: MainActivity) {
    observeApp()
    SettingsGroup("Log") {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilledTonalButton(onClick = { a.saveLog() }) { Text("Save to Downloads") }
            OutlinedButton(onClick = { a.shareLog() }) { Text("Share") }
            TextButton(onClick = { AppLog.clear() }) { Text("Clear") }
        }
        SelectionContainer {
            Text(AppLog.recent(80), fontFamily = FontFamily.Monospace, fontSize = 11.sp, lineHeight = 14.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(16.dp).heightIn(min = 40.dp))
        }
    }
}

// ---------------------------------------------------------------------------------------------- dialogs

@Composable
fun MappingDialog(button: String, close: () -> Unit) {
    val c = LocalContext.current
    val current = Actions.actionFor(c, button)
    AlertDialog(
        onDismissRequest = close,
        title = { Text(MainActivity.buttonName(button)) },
        text = {
            LazyColumn(Modifier.heightIn(max = 480.dp)) {
                items(Actions.IDS.indices.toList()) { i ->
                    val id = Actions.IDS[i]
                    ListItem(
                        headlineContent = { Text(Actions.LABELS[i]) },
                        leadingContent = { RadioButton(selected = id == current, onClick = null) },
                        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
                        modifier = Modifier.selectable(selected = id == current, role = Role.RadioButton) {
                            Actions.prefs(c).edit().putString("map_$button", id).apply()
                            app.sphbuttons.ui.AppState.bump()
                            close()
                        },
                    )
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = close) { Text("Cancel") } },
    )
}

@Composable
fun AppPickerDialog(label: String, key: String, close: () -> Unit) {
    val c = LocalContext.current
    val apps = remember {
        val q = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        c.packageManager.queryIntentActivities(q, 0)
            .map { it.loadLabel(c.packageManager).toString() to it.activityInfo.packageName }
            .distinctBy { it.second }.filter { it.second != c.packageName }
            .sortedBy { it.first.lowercase() }
    }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(label) },
        text = {
            LazyColumn(Modifier.heightIn(max = 480.dp)) {
                items(apps) { (name, pkg) ->
                    ListItem(
                        headlineContent = { Text(name) },
                        leadingContent = { AppIcon(c, pkg, 36.dp) },
                        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
                        modifier = Modifier.clickable {
                            Actions.prefs(c).edit().putString(key, pkg).apply()
                            app.sphbuttons.ui.AppState.bump()
                            close()
                        },
                    )
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = close) { Text("Cancel") } },
    )
}
