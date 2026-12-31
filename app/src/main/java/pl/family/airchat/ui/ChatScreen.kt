package pl.family.airchat.ui

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import pl.family.airchat.App
import pl.family.airchat.R
import pl.family.airchat.Session
import pl.family.airchat.core.ChatMessage
import pl.family.airchat.core.GROUP
import pl.family.airchat.core.Status
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val HOUR = DateTimeFormatter.ofPattern("HH:mm")
private val DAY = DateTimeFormatter.ofPattern("d MMMM", Locale.forLanguageTag("pl"))

private fun local(ts: Long) = Instant.ofEpochMilli(ts).atZone(ZoneId.systemDefault())
fun time(ts: Long): String = if (local(ts).toLocalDate() == LocalDate.now()) HOUR.format(local(ts)) else DAY.format(local(ts))

/** Data i godzina; dzisiejsza data jest pomijana. */
fun moment(ts: Long): String = HOUR.format(local(ts)).let { if (local(ts).toLocalDate() == LocalDate.now()) it else "${DAY.format(local(ts))}, $it" }

private class ChatData(
    val messages: List<ChatMessage>,
    val names: Map<String, String>,
    /** Rozmówca; null w rozmowie grupowej. */
    val status: Status?,
    /** Autorem jestem ja: ile osób ma już wiadomość o danym numerze. */
    val delivery: (Long) -> String,
)

private fun readChat(session: Session, conv: String, limit: Int): ChatData {
    val me = session.engine.me.id
    val others = session.store.members(includeHidden = false).map { it.id }.filter { it != me }
    val mine = session.store.haves().filter { it.author == me && it.device != me }.associate { it.device to it.seq }
    fun has(device: String, seq: Long) = (mine[device] ?: 0) >= seq
    return ChatData(
        session.store.conversation(conv, limit), session.store.members().associate { it.id to it.name }, session.store.status(conv),
    ) { seq ->
        val got = others.count { has(it, seq) }
        when {
            conv != GROUP && has(conv, seq) -> "dostarczone"
            conv == GROUP && others.isNotEmpty() && got == others.size -> "dostarczone"
            conv == GROUP && got > 0 -> "dostarczone $got z ${others.size}"
            mine.keys.any { has(it, seq) } -> "wysłane"
            else -> "czeka na zasięg"
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(app: App, session: Session, conv: String, back: () -> Unit, openPhoto: (String) -> Unit) {
    val version by app.version.collectAsStateWithLifecycle()
    val online by app.online.collectAsStateWithLifecycle()
    val transfers by app.transfers.collectAsStateWithLifecycle()
    var limit by rememberSaveable { mutableIntStateOf(200) }
    val data by load<ChatData?>(null, version, limit) { readChat(session, conv, limit) }
    val me = session.engine.me.id
    val names = data?.names.orEmpty()
    val title = if (conv == GROUP) "Rodzina" else names[conv].orEmpty()

    var resumed by remember { mutableStateOf(false) }
    LifecycleResumeEffect(conv) {
        resumed = true
        app.visibleConversation = conv
        app.notifier.cancel(conv)
        onPauseOrDispose {
            resumed = false
            app.visibleConversation = null
        }
    }
    LaunchedEffect(version, resumed) {
        if (resumed && withContext(Dispatchers.IO) { session.store.markRead(conv) }) app.onChanged()
    }

    Scaffold(topBar = {
        TopAppBar(
            navigationIcon = { BackButton(back) },
            title = {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Avatar(conv, title, conv in online, 38.dp)
                    Column {
                        Text(title, style = MaterialTheme.typography.titleMedium)
                        val near = online.mapNotNull { names[it] }
                        Text(
                            when {
                                conv in online -> "w zasięgu"
                                conv != GROUP -> data?.status?.seen?.takeIf { it > 0 }?.let { "ostatnio w zasięgu: ${moment(it)}" } ?: "poza zasięgiem"
                                near.isEmpty() -> "nikogo w zasięgu"
                                else -> "w zasięgu: ${near.joinToString()}"
                            },
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1,
                        )
                    }
                }
            },
        )
    }) { inner ->
        Column(Modifier.padding(inner).consumeWindowInsets(inner).imePadding().fillMaxSize()) {
            data?.status?.takeIf { it.hasLocation }?.let { LocationRow(title, it) }
            val list = rememberLazyListState()
            val messages = data?.messages.orEmpty()
            val newest = messages.firstOrNull()
            LaunchedEffect(newest?.key) {
                // Nowa wiadomość przewija na dół, chyba że ktoś czyta starsze.
                if (newest != null && (newest.author == me || list.firstVisibleItemIndex <= 2)) list.animateScrollToItem(0)
            }
            val nearTop by remember { derivedStateOf { (list.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0) >= limit - 20 } }
            LaunchedEffect(nearTop) { if (nearTop) limit += 200 }
            LazyColumn(
                Modifier.weight(1f).fillMaxWidth(), list, reverseLayout = true,
                verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.Bottom),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp),
            ) {
                itemsIndexed(messages, key = { _, m -> m.key }) { i, m ->
                    val older = messages.getOrNull(i + 1)
                    val day = local(m.wallTs).toLocalDate()
                    Column(Modifier.fillMaxWidth()) {
                        if (older == null || local(older.wallTs).toLocalDate() != day) DayLabel(day)
                        val mine = m.author == me
                        Bubble(
                            session, m, mine,
                            author = names[m.author].takeIf { conv == GROUP && !mine && older?.author != m.author },
                            status = if (mine) data!!.delivery(m.seq) else null,
                            percent = transfers[m.blobId], version = version, onPhoto = { openPhoto(m.key) },
                        )
                    }
                }
            }
            Composer(app, session, conv)
        }
    }
}

@Composable
private fun DayLabel(day: LocalDate) = Box(Modifier.fillMaxWidth().padding(vertical = 8.dp), Alignment.Center) {
    Text(
        when (day) {
            LocalDate.now() -> "Dzisiaj"
            LocalDate.now().minusDays(1) -> "Wczoraj"
            else -> DAY.format(day)
        },
        style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun Bubble(
    session: Session, m: ChatMessage, mine: Boolean, author: String?, status: String?, percent: Int?, version: Long, onPhoto: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Box(Modifier.fillMaxWidth(), if (mine) Alignment.CenterEnd else Alignment.CenterStart) {
        Column(
            Modifier.widthIn(max = 300.dp)
                .clip(RoundedCornerShape(18.dp, 18.dp, if (mine) 4.dp else 18.dp, if (mine) 18.dp else 4.dp))
                .background(if (mine) colors.primaryContainer else colors.surfaceContainerHigh)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            Arrangement.spacedBy(4.dp),
        ) {
            if (author != null) Text(author, color = colorOf(m.author), fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.labelLarge)
            val photo = m.body.photo
            if (photo != null) {
                val thumb = remember(m.blobId) { Photos.thumb(m)?.asImageBitmap() }
                val full by load<androidx.compose.ui.graphics.ImageBitmap?>(null, m.blobId, version) {
                    Photos.load(session.blobs, m, 900)?.asImageBitmap()
                }
                val ratio = (photo.width.toFloat() / photo.height.coerceAtLeast(1)).coerceIn(0.6f, 1.8f)
                val shape = Modifier.width(if (ratio < 1) 200.dp else 270.dp).aspectRatio(ratio).clip(RoundedCornerShape(12.dp))
                (full ?: thumb)?.let {
                    Image(it, "Zdjęcie", shape.clickable(full != null, onClick = onPhoto), contentScale = ContentScale.Crop)
                }
                when {
                    percent != null -> Column(Modifier.width(200.dp), Arrangement.spacedBy(4.dp)) {
                        LinearProgressIndicator({ percent / 100f }, Modifier.fillMaxWidth())
                        Text(if (mine) "Wysyłanie $percent%" else "Odbieranie $percent%", style = MaterialTheme.typography.labelSmall)
                    }
                    full == null && !session.blobs.has(m.blobId) -> Text("Czeka na zdjęcie", style = MaterialTheme.typography.labelSmall)
                }
            }
            if (m.body.text.isNotEmpty()) SelectionContainer { Text(m.body.text) }
            Text(
                listOfNotNull(HOUR.format(local(m.wallTs)), status).joinToString(" · "), Modifier.align(Alignment.End),
                style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun Composer(app: App, session: Session, conv: String) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var text by rememberSaveable(conv) { mutableStateOf("") }
    var cameraFile by rememberSaveable { mutableStateOf("") }

    fun send(uris: List<Uri>) {
        // Podpis trafia pod pierwsze zdjęcie.
        var caption = text.trim()
        if (uris.isNotEmpty()) text = ""
        scope.launch(Dispatchers.IO) {
            var failed = 0
            uris.forEach { uri ->
                try {
                    val p = Photos.prepare(app, uri)
                    session.engine.sendPhoto(conv, p.jpeg, p.width, p.height, p.thumb, caption)
                    caption = ""
                } catch (_: Exception) {
                    failed++
                }
            }
            if (failed > 0) withContext(Dispatchers.Main) {
                Toast.makeText(context, "Nie udało się otworzyć zdjęć: $failed. Zdjęcie z chmury trzeba pobrać przed lotem.", Toast.LENGTH_LONG).show()
            }
        }
    }

    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(10)) { send(it) }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        if (ok) send(listOf(Uri.fromFile(File(cameraFile))))
    }
    val shoot = {
        val file = File(context.cacheDir, "camera").apply { mkdirs() }.let { File(it, "zdjecie.jpg") }
        cameraFile = file.path
        try {
            camera.launch(FileProvider.getUriForFile(context, "${context.packageName}.files", file))
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(context, "Brak aplikacji aparatu", Toast.LENGTH_LONG).show()
        }
    }
    val cameraPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { if (it) shoot() }

    Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton({ gallery.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }) {
            Icon(painterResource(R.drawable.ic_photo), "Wyślij zdjęcia z galerii", tint = MaterialTheme.colorScheme.primary)
        }
        IconButton({
            if (context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) shoot()
            else cameraPermission.launch(Manifest.permission.CAMERA)
        }) { Icon(painterResource(R.drawable.ic_camera), "Zrób zdjęcie", tint = MaterialTheme.colorScheme.primary) }
        OutlinedTextField(
            text, { text = it.take(4000) }, Modifier.weight(1f), placeholder = { Text("Wiadomość") }, maxLines = 5,
            shape = RoundedCornerShape(24.dp), keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
        )
        IconButton({ session.engine.sendText(conv, text.trim()); text = "" }, enabled = text.isNotBlank()) {
            Icon(
                painterResource(R.drawable.ic_send), "Wyślij",
                tint = if (text.isBlank()) MaterialTheme.colorScheme.outline else MaterialTheme.colorScheme.primary,
            )
        }
    }
}

/** Zdjęcie na pełnym ekranie; [key] to „autor:numer”. */
@Composable
fun PhotoScreen(app: App, session: Session, key: String, back: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val message by load<ChatMessage?>(null, key) {
        session.store.message(key.substringBefore(':'), key.substringAfter(':').toLong())
    }
    val bitmap by load<androidx.compose.ui.graphics.ImageBitmap?>(null, message) {
        message?.let { Photos.load(session.blobs, it, 1600)?.asImageBitmap() }
    }
    val save = {
        message?.let { m ->
            scope.launch {
                val ok = withContext(Dispatchers.IO) { Photos.saveToGallery(app, session.blobs, m) }
                Toast.makeText(context, if (ok) "Zapisano w galerii" else "Nie udało się zapisać", Toast.LENGTH_SHORT).show()
            }
        }
        Unit
    }
    val storage = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) save()
        else Toast.makeText(context, "Bez zgody na dostęp do plików nie można zapisać zdjęcia", Toast.LENGTH_LONG).show()
    }
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    Box(
        Modifier.fillMaxSize().background(Color.Black).pointerInput(Unit) {
            detectTransformGestures { _, pan, zoom, _ ->
                scale = (scale * zoom).coerceIn(1f, 5f)
                val x = size.width * (scale - 1) / 2
                val y = size.height * (scale - 1) / 2
                offset = Offset((offset.x + pan.x).coerceIn(-x, x), (offset.y + pan.y).coerceIn(-y, y))
            }
        }
    ) {
        bitmap?.let {
            Image(it, "Zdjęcie", Modifier.fillMaxSize().graphicsLayer {
                scaleX = scale; scaleY = scale; translationX = offset.x; translationY = offset.y
            }, contentScale = ContentScale.Fit)
        }
        Row(Modifier.fillMaxWidth().systemBarsPadding().padding(4.dp), Arrangement.SpaceBetween) {
            IconButton(back) { Icon(painterResource(R.drawable.ic_back), "Wstecz", tint = Color.White) }
            IconButton({
                val permission = Manifest.permission.WRITE_EXTERNAL_STORAGE
                val allowed = Build.VERSION.SDK_INT >= 29 || context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
                if (allowed) save() else storage.launch(permission)
            }) { Icon(painterResource(R.drawable.ic_download), "Zapisz w galerii", tint = Color.White) }
        }
    }
}
