package pl.family.airchat.ui

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.ActivityManager
import android.bluetooth.BluetoothAdapter
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import pl.family.airchat.App
import pl.family.airchat.R
import pl.family.airchat.Session
import pl.family.airchat.Updater
import pl.family.airchat.bt.ChatService
import pl.family.airchat.bt.Notifier
import pl.family.airchat.core.ChatMessage
import pl.family.airchat.core.GROUP
import pl.family.airchat.core.Invite
import pl.family.airchat.core.Member

private const val MAX_NAME = 24

@Composable
fun OnboardingScreen(app: App) {
    val context = LocalContext.current
    val connect = rememberConnect()
    var name by rememberSaveable { mutableStateOf("") }
    val ready = name.isNotBlank()
    val scan = rememberQrScanner { text ->
        val invite = Invite.decode(text)
        if (invite == null) Toast.makeText(context, "To nie jest kod Rodzinnego Czatu", Toast.LENGTH_LONG).show()
        else {
            app.joinFamily(name.trim(), invite)
            connect()
        }
    }
    Column(
        Modifier.fillMaxSize().systemBarsPadding().imePadding().verticalScroll(rememberScrollState()).padding(24.dp),
        Arrangement.Center, Alignment.CenterHorizontally,
    ) {
        Box(Modifier.size(88.dp).background(MaterialTheme.colorScheme.primary, CircleShape), Alignment.Center) {
            Icon(painterResource(R.drawable.ic_plane), null, Modifier.size(48.dp), tint = MaterialTheme.colorScheme.onPrimary)
        }
        Spacer(Modifier.height(20.dp))
        Text("Rodzinny Czat", style = MaterialTheme.typography.headlineMedium)
        Spacer(Modifier.height(8.dp))
        Text("Rozmowy i zdjęcia przez Bluetooth, także w trybie samolotowym.", textAlign = TextAlign.Center)
        Spacer(Modifier.height(28.dp))
        OutlinedTextField(
            name, { name = it.take(MAX_NAME) }, Modifier.widthIn(max = 420.dp).fillMaxWidth(),
            label = { Text("Twoje imię") }, singleLine = true,
        )
        Spacer(Modifier.height(20.dp))
        Button({ app.createFamily(name.trim()); connect() }, Modifier.widthIn(max = 420.dp).fillMaxWidth(), ready) { Text("Załóż rodzinę") }
        Spacer(Modifier.height(8.dp))
        OutlinedButton(scan, Modifier.widthIn(max = 420.dp).fillMaxWidth(), ready) { Text("Dołącz, skanując kod") }
        Spacer(Modifier.height(16.dp))
        Text(
            "Rodzinę zakłada jedna osoba. Pozostali dołączają, skanując kod z jej telefonu.",
            style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center,
        )
    }
}

private class HomeData(
    val members: List<Member>, val unread: Map<String, Int>, val last: Map<String, ChatMessage>,
    /** Kiedy kto był ostatnio w zasięgu. */
    val seen: Map<String, Long>,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(app: App, session: Session, open: (String) -> Unit) {
    val version by app.version.collectAsStateWithLifecycle()
    val online by app.online.collectAsStateWithLifecycle()
    val me = session.engine.me
    val data by load<HomeData?>(null, version) {
        val members = session.store.members(includeHidden = false).filter { it.id != me.id }
        val last = (members.map { it.id } + GROUP).mapNotNull { c -> session.store.conversation(c, 1).firstOrNull()?.let { c to it } }.toMap()
        HomeData(members, session.store.unreadCounts(), last, session.store.statuses().filter { it.seen > 0 }.associate { it.id to it.seen })
    }
    Scaffold(topBar = {
        TopAppBar(
            title = { Text("Rodzinny Czat") },
            actions = {
                IconButton({ open("add") }) { Icon(painterResource(R.drawable.ic_person_add), "Dodaj osobę") }
                IconButton({ open("settings") }) { Icon(painterResource(R.drawable.ic_more), "Ustawienia") }
            },
        )
    }) { inner ->
        val d = data ?: return@Scaffold
        val names = d.members.associate { it.id to it.name }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = inner) {
            item { UpdateBanner(app.updater) }
            item { Banners(app, session, d.members.filter { it.address.isEmpty() && it.id !in online }, d.members.isNotEmpty()) }
            item {
                val near = d.members.count { it.id in online }
                ConversationRow(
                    GROUP, "Rodzina", near > 0, d.last[GROUP]?.let { preview(it, me.id, names, group = true) } ?: "Napisz do wszystkich",
                    d.last[GROUP], d.unread[GROUP] ?: 0,
                ) { open("chat:$GROUP") }
            }
            items(d.members.sortedByDescending { it.id in online }, key = { it.id }) { m ->
                ConversationRow(
                    m.id, m.name, m.id in online,
                    d.last[m.id]?.let { preview(it, me.id, names, group = false) } ?: if (m.id in online) "W zasięgu" else "Poza zasięgiem",
                    d.last[m.id], d.unread[m.id] ?: 0, d.seen[m.id].takeIf { m.id !in online },
                ) { open("chat:${m.id}") }
            }
            if (d.members.isEmpty()) item {
                Banner("Nie ma tu jeszcze nikogo. Dodaj pierwszą osobę, najlepiej jeszcze przed lotem.", "Dodaj osobę") { open("add") }
            }
        }
    }
}

private fun preview(m: ChatMessage, me: String, names: Map<String, String>, group: Boolean): String {
    val who = if (m.author == me) "Ty: " else if (group) "${names[m.author] ?: "Ktoś"}: " else ""
    return who + Notifier.preview(m).replace('\n', ' ')
}

@Composable
private fun ConversationRow(
    id: String, name: String, online: Boolean, subtitle: String, last: ChatMessage?, unread: Int, seen: Long? = null, onClick: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 10.dp),
        Arrangement.spacedBy(14.dp), Alignment.CenterVertically,
    ) {
        Avatar(id, name, online)
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                subtitle, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                fontWeight = if (unread > 0) FontWeight.SemiBold else null,
                color = if (unread > 0) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (seen != null) Text(
                "Ostatnio w zasięgu: ${moment(seen)}", style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (last != null) Text(time(last.wallTs), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (unread > 0) Text(
                "$unread", Modifier.background(MaterialTheme.colorScheme.primary, CircleShape).padding(horizontal = 8.dp, vertical = 2.dp),
                color = MaterialTheme.colorScheme.onPrimary, style = MaterialTheme.typography.labelMedium,
            )
        }
    }
}

@Composable
fun Banner(
    text: String, action: String, enabled: Boolean = true, dismiss: String? = null, onDismiss: () -> Unit = {}, onClick: () -> Unit,
) {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.secondaryContainer).padding(16.dp),
    ) {
        Text(text, color = MaterialTheme.colorScheme.onSecondaryContainer)
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick, enabled = enabled) { Text(action) }
            if (dismiss != null) TextButton(onDismiss) { Text(dismiss) }
        }
    }
}

@Composable
private fun UpdateBanner(updater: Updater) {
    val state by updater.state.collectAsStateWithLifecycle()
    when (val s = state) {
        is Updater.State.Ready -> Banner("Wersja ${s.version} jest pobrana. Rozmowy zostaną zachowane.", "Zainstaluj") { updater.install(s) }
        is Updater.State.Available -> Banner(
            "Jest nowa wersja ${s.release.version} (${s.release.size / 1_000_000} MB). Czeka, bo nie masz teraz Wi-Fi.", "Pobierz teraz",
        ) { updater.download(s.release) }
        else -> Unit
    }
}

@Composable
private fun UpdateSettings(updater: Updater) {
    val state by updater.state.collectAsStateWithLifecycle()
    var automatic by remember { mutableStateOf(updater.automatic) }
    Header("Aktualizacje")
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        Text("Pobieraj automatycznie przez Wi-Fi", Modifier.weight(1f))
        Switch(automatic, { automatic = it; updater.automatic = it })
    }
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        val s = state
        Text(
            "Wersja ${updater.currentVersion}" + when (s) {
                Updater.State.Idle -> ""
                Updater.State.Checking -> " · sprawdzam…"
                Updater.State.UpToDate -> " · najnowsza"
                is Updater.State.Available -> " · dostępna ${s.release.version}"
                is Updater.State.Downloading -> " · pobieram ${s.version}: ${s.percent}%"
                is Updater.State.Ready -> " · pobrana ${s.version}"
                is Updater.State.Failed -> " · nie udało się: ${s.reason}"
            },
            Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        when (s) {
            is Updater.State.Ready -> TextButton({ updater.install(s) }) { Text("Zainstaluj") }
            is Updater.State.Available -> TextButton({ updater.download(s.release) }) { Text("Pobierz") }
            else -> TextButton(updater::checkNow, enabled = s != Updater.State.Checking && s !is Updater.State.Downloading) { Text("Sprawdź") }
        }
    }
}

/** Uprawnienia, włączenie Bluetooth, pierwsze połączenie z osobami [unmet], a gdy jest już [family], pytanie o położenie. */
@Composable
private fun Banners(app: App, session: Session, unmet: List<Member>, family: Boolean) {
    val context = LocalContext.current
    val connect = rememberConnect()
    val bluetoothOn by app.bluetoothOn.collectAsStateWithLifecycle()
    var allowed by remember { mutableStateOf(ChatService.hasPermission(context)) }
    LifecycleResumeEffect(Unit) {
        allowed = ChatService.hasPermission(context)
        onPauseOrDispose {}
    }
    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        allowed = ChatService.hasPermission(context)
        if (allowed) connect()
    }
    val enable = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { connect() }
    var asked by rememberSaveable { mutableIntStateOf(0) }
    val ask = {
        asked++
        permissions.launch(
            buildList {
                if (Build.VERSION.SDK_INT >= 31) addAll(ChatService.searchPermissions)
                if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
            }.toTypedArray()
        )
    }
    LaunchedEffect(Unit) { if (asked == 0 && Build.VERSION.SDK_INT >= 31 && !allowed) ask() }
    if (!allowed) {
        Banner("Aplikacja potrzebuje dostępu do urządzeń w pobliżu, żeby łączyć się z telefonami rodziny.", "Zezwól") {
            // Po dwóch odmowach system nie pokazuje już pytania, zostają ustawienia aplikacji.
            val canAsk = (context as? Activity)?.shouldShowRequestPermissionRationale(Manifest.permission.BLUETOOTH_CONNECT) == true
            if (asked < 2 || canAsk) ask()
            else context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")))
        }
    } else if (!bluetoothOn) {
        Banner("Bluetooth jest wyłączony. Tryb samolotowy zostaw włączony, Bluetooth można włączyć osobno.", "Włącz Bluetooth") {
            enable.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
        }
    } else {
        if (unmet.isNotEmpty()) FindBanner(session, unmet) else if (family) LocationBanner(app)
        BatteryBanner()
    }
}

/** Kod QR przekazał klucz, ale telefony jeszcze się nie połączyły. */
@Composable
private fun FindBanner(session: Session, unmet: List<Member>) {
    val context = LocalContext.current
    val searching by session.bt.searching.collectAsStateWithLifecycle()
    var started by rememberSaveable { mutableStateOf(false) }
    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (ChatService.canSearch(context)) session.bt.search()
        else Toast.makeText(context, "Bez tej zgody sparuj telefony ręcznie w ustawieniach Bluetooth", Toast.LENGTH_LONG).show()
    }
    val search = {
        started = true
        if (ChatService.canSearch(context)) session.bt.search() else permissions.launch(ChatService.searchPermissions.toTypedArray())
    }
    LaunchedEffect(Unit) {
        // Usługa Bluetooth potrzebuje chwili na start.
        delay(1500)
        if (!started) search()
    }
    Banner(
        "Jeszcze nie połączono z: ${unmet.joinToString { it.name }}. Na tamtym telefonie otwórz „Dodaj osobę” i zezwól na widoczność. " +
            "Gdy pojawi się pytanie o parowanie, potwierdź je na obu telefonach.",
        if (searching) "Szukam telefonu…" else "Szukaj telefonu", enabled = !searching, onClick = search,
    )
}

@SuppressLint("BatteryLife") // Aplikacja instalowana ręcznie; bez tego telefon usypia łączność.
@Composable
private fun BatteryBanner() {
    val context = LocalContext.current
    var unrestricted by remember { mutableStateOf(true) }
    LifecycleResumeEffect(Unit) {
        unrestricted = context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName)
        onPauseOrDispose {}
    }
    if (!unrestricted) {
        Banner("Telefon może usypiać aplikację przy wygaszonym ekranie i wtedy wiadomości nie dojdą.", "Wyłącz oszczędzanie baterii") {
            context.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}")))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddPersonScreen(app: App, back: () -> Unit) {
    val context = LocalContext.current
    val version by app.version.collectAsStateWithLifecycle()
    val online by app.online.collectAsStateWithLifecycle()
    val connected by load(emptyList<String>(), version, online) {
        app.session?.store?.members().orEmpty().filter { it.id in online }.map { it.name }
    }
    var refresh by remember { mutableIntStateOf(0) }
    val invite by load<String?>(null, refresh) { app.invite() }
    var visible by rememberSaveable { mutableStateOf(false) }
    val discoverable = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        visible = it.resultCode != Activity.RESULT_CANCELED
        app.refreshBluetooth()
    }
    val show = {
        discoverable.launch(
            Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE).putExtra(BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, 300)
        )
    }
    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        refresh++ // Nazwa telefonu w kodzie wymaga zgody.
        if (ChatService.hasPermission(context)) show()
    }
    val makeVisible = {
        if (Build.VERSION.SDK_INT < 31 || ChatService.canSearch(context)) show()
        else permissions.launch(ChatService.searchPermissions.toTypedArray())
    }
    var asked by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (!asked) {
            asked = true
            makeVisible()
        }
    }
    Scaffold(topBar = { TopAppBar({ Text("Dodaj osobę") }, navigationIcon = { BackButton(back) }) }) { inner ->
        Column(
            Modifier.padding(inner).fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
            Arrangement.spacedBy(12.dp), Alignment.CenterHorizontally,
        ) {
            Step("1. Pokaż ten telefon", "Zezwól na widoczność, żeby nowy telefon mógł go znaleźć. Trwa to 5 minut.")
            if (visible) Text("Telefon jest widoczny", color = OnlineGreen, fontWeight = FontWeight.SemiBold)
            else OutlinedButton(makeVisible) { Text("Zezwól na widoczność") }
            Step("2. Zeskanujcie kod", "Na nowym telefonie wpisz imię, wybierz „Dołącz, skanując kod” i skieruj aparat tutaj.")
            invite?.let { text ->
                val qr = remember(text) { Photos.qr(text).asImageBitmap() }
                Image(
                    qr, "Kod zaproszenia", Modifier.widthIn(max = 320.dp).fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(16.dp)),
                    filterQuality = FilterQuality.None,
                )
            }
            Step("3. Potwierdźcie parowanie", "Pytanie pojawi się na obu telefonach. Zostań na tym ekranie, aż zobaczysz połączenie.")
            Text(
                if (connected.isEmpty()) "Czekam na połączenie…" else "Połączono: ${connected.joinToString()}",
                color = if (connected.isEmpty()) MaterialTheme.colorScheme.onSurfaceVariant else OnlineGreen, fontWeight = FontWeight.SemiBold,
            )
            TextButton({ context.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) }) { Text("Nie działa? Sparuj ręcznie") }
            Text(
                "Pokazuj ten kod tylko rodzinie. Kto go zeskanuje, może dołączyć i czytać rozmowę grupową.",
                style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun Step(title: String, text: String) = Column(Modifier.fillMaxWidth()) {
    Text(title, style = MaterialTheme.typography.titleMedium)
    Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(app: App, session: Session, back: () -> Unit) {
    val context = LocalContext.current
    val connect = rememberConnect()
    val version by app.version.collectAsStateWithLifecycle()
    val online by app.online.collectAsStateWithLifecycle()
    val log by app.log.collectAsStateWithLifecycle()
    val me = session.engine.me
    var name by rememberSaveable { mutableStateOf(me.name) }
    var refresh by remember { mutableIntStateOf(0) }
    var confirmReset by remember { mutableStateOf(false) }
    val members by load(emptyList<Pair<Member, Boolean>>(), version, refresh) {
        val visible = session.store.members(includeHidden = false).mapTo(HashSet()) { it.id }
        session.store.members().filter { it.id != me.id }.map { it to (it.id in visible) }
    }
    Scaffold(topBar = { TopAppBar({ Text("Ustawienia") }, navigationIcon = { BackButton(back) }) }) { inner ->
        LazyColumn(Modifier.fillMaxSize().imePadding(), contentPadding = inner) {
            item {
                Row(Modifier.padding(16.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                    OutlinedTextField(name, { name = it.take(MAX_NAME) }, Modifier.weight(1f), label = { Text("Twoje imię") }, singleLine = true)
                    TextButton({ app.rename(name.trim()) }, enabled = name.isNotBlank() && name.trim() != me.name) { Text("Zapisz") }
                }
            }
            item { BatteryBanner() }
            item { Column { UpdateSettings(app.updater) } }
            item { Column { Header("Położenie"); LocationSettings(app) } }
            item { Header("Osoby") }
            items(members, key = { it.first.id }) { (m, visible) ->
                Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                    Avatar(m.id, m.name, m.id in online, 36.dp)
                    Text(m.name, Modifier.weight(1f))
                    TextButton({ session.store.setHidden(m.id, visible); refresh++; app.onChanged() }) { Text(if (visible) "Ukryj" else "Pokaż") }
                }
            }
            item {
                Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                    Header("Dziennik połączeń")
                    TextButton(connect, Modifier.padding(end = 8.dp)) { Text("Połącz teraz") }
                }
            }
            if (log.isNotEmpty()) item {
                TextButton({
                    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Dziennik", log.joinToString("\n")))
                }, Modifier.padding(horizontal = 4.dp)) { Text("Kopiuj dziennik") }
            }
            if (log.isEmpty()) item { Text("Pusto", Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant) }
            items(log) { Text(it, Modifier.padding(horizontal = 16.dp, vertical = 2.dp), style = MaterialTheme.typography.bodySmall) }
            item {
                HorizontalDivider(Modifier.padding(vertical = 16.dp))
                TextButton({ confirmReset = true }, Modifier.padding(horizontal = 8.dp)) {
                    Text("Opuść rodzinę i usuń wszystkie dane", color = MaterialTheme.colorScheme.error)
                }
            }
        }
    }
    if (confirmReset) AlertDialog(
        onDismissRequest = { confirmReset = false },
        title = { Text("Usunąć wszystkie dane?") },
        text = { Text("Z tego telefonu znikną wszystkie rozmowy i zdjęcia. Tego nie da się cofnąć. Aplikacja się zamknie.") },
        confirmButton = {
            TextButton({ (context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).clearApplicationUserData() }) {
                Text("Usuń", color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = { TextButton({ confirmReset = false }) { Text("Anuluj") } },
    )
}

@Composable
private fun Header(text: String) = Text(
    text, Modifier.padding(start = 16.dp, top = 16.dp, bottom = 6.dp),
    style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary,
)
