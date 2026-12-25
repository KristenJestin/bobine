package org.bobine.app

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withContext
import org.bobine.core.Account
import org.bobine.core.BobineCore
import org.bobine.core.DownloadRow
import org.bobine.core.DownloadState
import org.bobine.core.Downloads
import org.bobine.core.DownloadsPage
import org.bobine.core.Server
import org.bobine.core.qualityCaps

/**
 * The downloads "Remove watched downloads" takes: finished and watched, a play finished offline
 * counted (the core's journal, as the Downloads page reads it). One queued again is kept.
 */
fun watchedDownloads(rows: List<DownloadRow>): List<DownloadRow> = rows.filter { it.watched && it.state == DownloadState.Done }

/** What the watched downloads take on the phone. */
private fun weight(rows: List<DownloadRow>): Long = rows.sumOf { it.size ?: it.received }

/** What "Remove watched downloads" asks: how many, and how much they take. */
fun removeQuestion(watched: List<DownloadRow>): String = when (watched.size) {
    1 -> "Remove 1 watched download? It takes ${size(weight(watched))}."
    else -> "Remove ${watched.size} watched downloads? They take ${size(weight(watched))}."
}

/** Removes the watched downloads ([watchedDownloads]), the others kept: how many went. */
suspend fun removeWatched(downloads: Downloads, io: CoroutineDispatcher = Dispatchers.IO): Int = withContext(io) {
    watchedDownloads(downloads.page().rows).count { runCatching { downloads.remove(it.id) }.isSuccess }
}

/**
 * The Settings page's values. Each change is kept at once and applies at once: the player reads
 * [prefs] at each film, the downloads' network follows [Downloading.setWifiOnly].
 */
class SettingsModel(
    private val context: Context,
    private val core: BobineCore,
    private val prefs: PlayerPrefs,
    private val downloads: Downloads?,
    private val scope: CoroutineScope,
    /** The qualities offered under Original, the player's ([qualityCaps]). */
    val qualities: List<Long> = emptyList(),
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    var fitMode by mutableStateOf(prefs.fitMode)
        private set
    var subtitleScale by mutableStateOf(prefs.subtitleScale)
        private set
    var skipIntros by mutableStateOf(prefs.skipIntros)
        private set
    var playNext by mutableStateOf(prefs.playNext)
        private set
    var wifiOnly by mutableStateOf(Downloading.wifiOnly(context))
        private set

    /** The quality a film of the server starts at on Wi-Fi, in bits per second; null for Original. */
    var wifiQuality by mutableStateOf(prefs.wifiQuality)
        private set

    /** The same over mobile data. */
    var mobileQuality by mutableStateOf(prefs.mobileQuality)
        private set

    /** What the downloads take and what is free; none until asked, or with no storage. */
    var space by mutableStateOf<DownloadsPage?>(null)
        private set
    var watched by mutableStateOf<List<DownloadRow>>(emptyList())
        private set

    /** Watched downloads removed by themselves (#299), and after how many days without a play. */
    var removeByThemselves by mutableStateOf(WatchedRemoval.on(context))
        private set
    var removeAfter by mutableStateOf(WatchedRemoval.days(context))
        private set

    /** Turning the switch on asks the server first, a few seconds at most: the switch says it waits. */
    var checking by mutableStateOf(false)
        private set

    /** Turning the switch on waits for a yes: how many downloads would go now; none while nothing is asked. */
    var turningOn by mutableStateOf<Int?>(null)
        private set

    /** The downloads [turningOn] counted: what the yes removes, and nothing else. */
    private var counted: List<String> = emptyList()

    /** The server's name and version, as it says them; none until it answered. */
    var server by mutableStateOf<Server?>(null)
        private set

    /** The date of the last crash kept on the phone (#334); none without one. */
    var lastCrash by mutableStateOf(Crashes.date(context))
        private set

    /** Removes the last crash, and its line with it. */
    fun deleteCrash() {
        Crashes.forget(context)
        lastCrash = null
    }

    fun pickFit(mode: FitMode) {
        prefs.fitMode = mode
        fitMode = mode
    }

    fun changeSubtitleSize(steps: Int) {
        val scale = subtitleScaleBy(subtitleScale, steps)
        prefs.subtitleScale = scale
        subtitleScale = scale
    }

    fun chooseWifiQuality(quality: Long?) {
        prefs.wifiQuality = quality
        wifiQuality = quality
    }

    fun chooseMobileQuality(quality: Long?) {
        prefs.mobileQuality = quality
        mobileQuality = quality
    }

    fun changeSkipIntros(on: Boolean) {
        prefs.skipIntros = on
        skipIntros = on
    }

    fun changePlayNext(on: Boolean) {
        prefs.playNext = on
        playNext = on
    }

    fun changeWifiOnly(on: Boolean) {
        wifiOnly = on
        scope.launch { Downloading.setWifiOnly(context, on, downloads ?: NoStorage, io) }
    }

    /** Off at once; on only once the viewer said yes to what it does now ([turningOn]). */
    fun changeRemoveByThemselves(on: Boolean) {
        if (!on) {
            WatchedRemoval.turn(context, false)
            removeByThemselves = false
            return
        }
        val kept = downloads ?: return
        if (checking) return
        checking = true
        scope.launch {
            // What the server knows first (an older download has no last play yet), a few seconds
            // at most: past them, what the phone knows counts.
            val synced = scope.async(io) { runCatching { kept.sync() } }
            withTimeoutOrNull(SYNC_WAIT_MS) { synced.await() }
            val leaving = runCatching { withContext(io) { kept.leaving(removeAfter) } }.getOrDefault(emptyMap())
            counted = leaving.filterValues { it == 0 }.keys.toList()
            checking = false
            turningOn = goingNow(leaving)
        }
    }

    /** Yes: the switch on, and what the question counted goes. From then on it is silent. */
    fun confirmTurnOn() {
        turningOn = null
        WatchedRemoval.turn(context, true)
        removeByThemselves = true
        val kept = downloads ?: return
        // Exactly what was counted: no sync, no run between the question and the removal.
        val going = counted
        counted = emptyList()
        scope.launch {
            withContext(io) { going.forEach { runCatching { kept.remove(it) } } }
            refresh()
        }
    }

    fun cancelTurnOn() {
        turningOn = null
    }

    fun chooseRemoveAfter(days: Int) {
        WatchedRemoval.choose(context, days)
        removeAfter = days
    }

    fun refresh() {
        scope.launch {
            val page = downloads?.let { runCatching { withContext(io) { it.page() } }.getOrNull() }
            space = page
            watched = page?.let { watchedDownloads(it.rows) }.orEmpty()
        }
    }

    fun askServer() {
        scope.launch {
            server = runCatching { withContext(io) { core.lastAddress()?.let(core::probe) } }.getOrNull()
        }
    }

    fun removeWatched() {
        val kept = downloads ?: return
        scope.launch {
            removeWatched(kept, io)
            refresh()
        }
    }
}

/** How long turning the switch on waits for the server before it counts. */
private const val SYNC_WAIT_MS = 5_000L

/** The file of the licences, the repository's `THIRD-PARTY-NOTICES.md`, among the APK's assets. */
private const val NOTICES = "THIRD-PARTY-NOTICES.md"

/**
 * The Settings, as the desktop's: cards with a heading, each line with its name, a short
 * explanation and its control.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SettingsScreen(core: BobineCore, account: Account, scroll: ScrollState, back: () -> Unit, home: HomeModel? = null) {
    val context = LocalContext.current
    val downloads = LocalDownloads.current
    val scope = rememberCoroutineScope()
    val model = remember {
        val prefs = SharedPlayerPrefs(context.getSharedPreferences(SharedPlayerPrefs.NAME, Context.MODE_PRIVATE))
        val qualities = runCatching { qualityCaps() }.getOrDefault(emptyList())
        SettingsModel(context.applicationContext, core, prefs, downloads, scope, qualities).apply {
            refresh()
            askServer()
        }
    }
    val version = remember {
        runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull().orEmpty()
    }
    // Seerr's card (#246): what the core keeps, never the key itself.
    val seerr = remember { SeerrSettingsModel(core, scope).apply { load() } }
    // The watchlist (#338), with the Home: none chosen, its lines say None.
    val watchlist = remember { WatchlistSettingsModel(core, scope, home).apply { load() } }
    var licences by remember { mutableStateOf(false) }
    var asking by remember { mutableStateOf(false) }
    var crashOpen by remember { mutableStateOf(false) }
    // Edit Home (#284), here too: the Home's own sheet, over the Settings.
    var editingHome by remember { mutableStateOf(false) }
    if (editingHome && home != null) EditHomeSheet(home) { editingHome = false }
    if (licences) {
        Licences { licences = false }
        return
    }
    // The page ends above the keyboard: Seerr's fields, at its end, stay in sight while typed.
    Column(Modifier.fillMaxSize().background(Ink).imePadding()) {
        Bar("Settings", back)
        Column(
            Modifier.fillMaxSize().verticalScroll(scroll).testTag("settings-page").navigationBarsPadding()
                .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            val watchlistShown = watchlist.choices is Load.Ready
            if ((home != null && home.slots.isNotEmpty()) || watchlistShown) {
                SettingsCard("Home") {
                    if (home != null && home.slots.isNotEmpty()) {
                        SettingLine("Edit Home", "Move or hide the Home's rows.", Modifier.clickable { editingHome = true }.testTag("settings-edit-home"))
                    }
                    WatchlistSettings(watchlist) { label, hint, modifier, control -> SettingLine(label, hint, modifier, control) }
                }
            }
            SettingsCard("Playback") {
                SettingLine("Picture", "What the next film starts with.")
                FlowRow(
                    Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FitMode.entries.forEach { mode -> Pill(mode.label, model.fitMode == mode, Modifier.testTag("fit-${mode.name}")) { model.pickFit(mode) } }
                }
                SettingLine("Subtitle size", "What the next film's subtitles start with.")
                // Under its name, as the picture's: beside it, a large font leaves the name no room.
                Row(
                    Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Pill("A−", selected = false) { model.changeSubtitleSize(-1) }
                    Text(MpvOptions.number(model.subtitleScale).dropLast(2) + "×", color = Cream, fontSize = 14.sp)
                    Pill("A+", selected = false) { model.changeSubtitleSize(1) }
                }
                // Drawn at the size chosen, as the player draws a subtitle.
                Box(
                    Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 8.dp).clip(RoundedCornerShape(10.dp))
                        .background(Color.Black).heightIn(min = 64.dp).padding(12.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("The tide comes in at dawn.", color = Color.White, fontSize = (16 * model.subtitleScale).sp, textAlign = TextAlign.Center)
                }
                if (model.qualities.isNotEmpty()) {
                    QualityLine("Quality on Wi-Fi", "What a film of the server starts at on Wi-Fi.", "quality-wifi", model.qualities, model.wifiQuality) {
                        model.chooseWifiQuality(it)
                    }
                    QualityLine(
                        "Quality on mobile data",
                        "What it starts at over mobile data: a high one stops every few seconds there.",
                        "quality-mobile-data",
                        model.qualities,
                        model.mobileQuality,
                    ) { model.chooseMobileQuality(it) }
                }
                SwitchLine("Skip intros by itself", "Off: the Skip intro button shows.", model.skipIntros, "skip-intros") { model.changeSkipIntros(it) }
                SwitchLine("Play the next episode by itself", "After ten seconds to say no. Off: it waits for a tap.", model.playNext, "play-next") { model.changePlayNext(it) }
            }
            if (downloads != null) {
                SettingsCard("Downloads") {
                    SwitchLine("Only on Wi-Fi", "Off: the downloads use mobile data too.", model.wifiOnly, "wifi-only") { model.changeWifiOnly(it) }
                    SwitchLine(
                        "Remove watched downloads by themselves",
                        if (model.checking) "Asking the server…" else "Once watched and not played again for a while, here or on another device.",
                        model.removeByThemselves,
                        "remove-by-themselves",
                    ) { model.changeRemoveByThemselves(it) }
                    if (model.removeByThemselves) {
                        SettingLine("After", "Days without a play.", Modifier.testTag("remove-after"))
                        FlowRow(
                            Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            WatchedRemoval.DAYS.forEach { days ->
                                Pill("$days days", model.removeAfter == days, Modifier.testTag("remove-after-$days")) { model.chooseRemoveAfter(days) }
                            }
                        }
                    }
                    model.turningOn?.let { now ->
                        Question(
                            turnOnQuestion(now),
                            turnOnSays(model.removeAfter),
                            listOf(
                                Answer("Cancel") { model.cancelTurnOn() },
                                Answer(if (now > 0) "Remove and turn on" else "Turn on", "remove-by-themselves-confirm", removes = now > 0) { model.confirmTurnOn() },
                            ),
                            onDismiss = { model.cancelTurnOn() },
                            modifier = Modifier.testTag("remove-by-themselves-question"),
                        )
                    }
                    SettingLine("Space", model.space?.let { "${size(it.used)} used · ${size(it.free)} free" } ?: "…")
                    val watched = model.watched
                    SettingLine(
                        "Remove watched downloads",
                        if (watched.isEmpty()) "No watched download on the phone." else "${watched.size} · ${size(weight(watched))}",
                        Modifier.testTag("remove-watched"),
                    ) {
                        OutlinedButton(
                            onClick = { asking = true },
                            enabled = watched.isNotEmpty(),
                            border = BorderStroke(1.dp, Line),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = Cream),
                            contentPadding = PaddingValues(horizontal = 16.dp),
                        ) { Text("Remove", fontSize = 13.sp, maxLines = 1) }
                    }
                    if (asking) {
                        Question(
                            removeQuestion(watched),
                            "Their files are deleted from the phone. They can be downloaded again from their pages.",
                            listOf(
                                Answer("Keep") { asking = false },
                                Answer("Remove", "remove-watched-confirm", removes = true) {
                                    asking = false
                                    model.removeWatched()
                                },
                            ),
                            onDismiss = { asking = false },
                        )
                    }
                }
            }
            SettingsCard("Subtitles and audio") {
                SettingLine("Languages", "Your languages are those of your Jellyfin account.")
            }
            SettingsCard("Integrations") { Seerr(seerr) }
            SettingsCard("About") {
                SettingLine("Version", "Bobine $version")
                // Only when there is one (#334): kept on the phone, shared only from its sheet.
                model.lastCrash?.let { date ->
                    SettingLine("Last crash", date, Modifier.clickable(role = Role.Button) { crashOpen = true }.testTag("last-crash"))
                    if (crashOpen) {
                        Sheet("Last crash", "$date · Kept on this phone only, until you share it.", "last-crash-sheet", onDismiss = { crashOpen = false }) {
                            SheetLine("Share", null, "last-crash-share") {
                                crashOpen = false
                                Crashes.share(context)
                            }
                            SheetLine("Delete", null, "last-crash-delete") {
                                crashOpen = false
                                model.deleteCrash()
                            }
                        }
                    }
                }
                val server = model.server
                SettingLine("Server", listOfNotNull(server?.name ?: account.serverName, server?.version?.let { "Jellyfin $it" }).joinToString(" · "))
                // A build that looks for its next version (#242): it looks now, its card under it.
                // Get the betas (#387) above it: turned on, it looks too, and the card says so.
                val updates = remember { Updates.model(context) }
                if (updates != null) {
                    SwitchLine(
                        "Get the betas",
                        "New versions before they are finished. They can have defects.",
                        updates.betas,
                        "get-betas",
                    ) { updates.changeBetas(it) }
                    SettingLine(
                        "Check for updates",
                        "Bobine looks for its next version by itself. This looks now.",
                        Modifier.clickable { updates.check() }.testTag("check-updates"),
                    )
                    UpdateCard(updates, padding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 12.dp))
                }
                SettingLine(
                    "Licences",
                    "The libraries Bobine carries, and their licences.",
                    Modifier.clickable { licences = true }.testTag("licences"),
                )
            }
        }
    }
}

/**
 * Seerr's address and API key, Save and Test, and what they found, as the desktop's Integrations.
 * The key's field hides what is typed and is emptied once Seerr accepted it: a key kept is said
 * saved, never shown.
 */
@Composable
private fun Seerr(model: SeerrSettingsModel) {
    SettingLine("Seerr", "Request films and series that are not on your server.")
    val field = OutlinedTextFieldDefaults.colors(
        focusedBorderColor = Cream,
        unfocusedBorderColor = Line,
        cursorColor = Cream,
        focusedTextColor = Cream,
        unfocusedTextColor = Cream,
        focusedLabelColor = Cream,
        unfocusedLabelColor = Muted,
    )
    // While a field of the card is typed in, Save and Test stay in sight above the keyboard: again
    // at each step of the keyboard's rise, the last one once it stands.
    var typing by remember { mutableStateOf(false) }
    val buttons = remember { BringIntoViewRequester() }
    val keyboard = WindowInsets.ime.getBottom(LocalDensity.current)
    LaunchedEffect(typing, keyboard) { if (typing) buttons.bringIntoView() }
    val typed = Modifier.onFocusChanged { typing = it.isFocused }
    Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        OutlinedTextField(
            value = model.address,
            onValueChange = { model.address = it },
            modifier = Modifier.fillMaxWidth().then(typed).testTag("seerr-address"),
            label = { Text("Address") },
            placeholder = { Text("https://seerr.example.org", color = Muted) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
            colors = field,
        )
        OutlinedTextField(
            value = model.key,
            onValueChange = { model.key = it },
            modifier = Modifier.fillMaxWidth().then(typed).testTag("seerr-key"),
            label = { Text("API key") },
            placeholder = { Text("Seerr's Settings, General", color = Muted) },
            // A key kept is said saved, never shown.
            supportingText = if (model.keySaved) ({ Text("A key is saved: type another to replace it.", color = Muted) }) else null,
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { model.save() }),
            colors = field,
        )
        Row(Modifier.bringIntoViewRequester(buttons), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedButton(
                onClick = { model.save() },
                enabled = !model.busy,
                border = BorderStroke(1.dp, Line),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = Cream),
                modifier = Modifier.testTag("seerr-save"),
            ) { Text("Save", fontSize = 13.sp) }
            OutlinedButton(
                onClick = { model.test() },
                enabled = !model.busy,
                border = BorderStroke(1.dp, Line),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = Cream),
                modifier = Modifier.testTag("seerr-test"),
            ) { Text("Test", fontSize = 13.sp) }
        }
        val said = if (model.busy) "Testing…" else model.said
        said?.let {
            Text(it, color = if (model.failed) Danger else Muted, fontSize = 13.sp, modifier = Modifier.testTag("seerr-check"))
        }
        model.ownerLine?.let { Text(it, color = Muted, fontSize = 12.sp, modifier = Modifier.testTag("seerr-owner")) }
    }
    Box(Modifier.heightIn(min = 8.dp))
}

/** A card of the page: its heading, then its lines. */
@Composable
private fun SettingsCard(title: String, content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(16.dp)
    Column(Modifier.fillMaxWidth().clip(shape).background(Raised).border(1.dp, Line, shape).padding(vertical = 8.dp)) {
        Text(
            title,
            Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            color = Cream,
            fontSize = 16.sp,
            fontWeight = FontWeight.SemiBold,
        )
        content()
    }
}

/** A line of a card: its name, what it means under it, and its control at the end. */
@Composable
private fun SettingLine(label: String, hint: String?, modifier: Modifier = Modifier, control: @Composable () -> Unit = {}) {
    Row(
        modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(label, color = Cream, fontSize = 15.sp)
            hint?.let { Text(it, color = Muted, fontSize = 13.sp) }
        }
        control()
    }
}

/**
 * A quality to start at, one line that says its choice (#309): its press opens the app's sheet,
 * Original and each of [qualities], the one [chosen] checked; a choice closes it.
 */
@Composable
private fun QualityLine(label: String, hint: String, tag: String, qualities: List<Long>, chosen: Long?, choose: (Long?) -> Unit) {
    var open by remember { mutableStateOf(false) }
    SettingLine(label, hint, Modifier.clickable(role = Role.Button) { open = true }.testTag(tag)) {
        Text(qualityLabel(chosen), color = Cream, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1)
    }
    if (open) {
        Sheet(label, hint, "$tag-sheet", onDismiss = { open = false }) {
            (listOf<Long?>(null) + qualities).forEach { offered ->
                SheetLine(qualityLabel(offered), null, "$tag-${offered ?: 0}", chosen = offered == chosen) {
                    open = false
                    choose(offered)
                }
            }
        }
    }
}

/** A line whose whole width turns [on] over, its switch at the end. */
@Composable
private fun SwitchLine(label: String, hint: String, on: Boolean, tag: String, onChange: (Boolean) -> Unit) {
    SettingLine(label, hint, Modifier.toggleable(value = on, role = Role.Switch, onValueChange = onChange).testTag(tag)) {
        Switch(on)
    }
}

/**
 * The licences, as `THIRD-PARTY-NOTICES.md` says them, read as a text (#309): headings, paragraphs
 * that wrap by themselves, links that open. Back goes back to the Settings.
 */
@Composable
private fun Licences(back: () -> Unit) {
    val context = LocalContext.current
    val blocks = remember {
        runCatching { notices(context.assets.open(NOTICES).bufferedReader().use { it.readText() }) }
            .getOrDefault(listOf(NoticeBlock(NoticeKind.Paragraph, "The licences could not be read.")))
    }
    BackHandler(onBack = back)
    Column(Modifier.fillMaxSize().background(Ink)) {
        Bar("Licences", back)
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(16.dp).testTag("licences-text"),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            blocks.forEach { Notice(it) }
        }
    }
}
