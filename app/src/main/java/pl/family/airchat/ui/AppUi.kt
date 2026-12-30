package pl.family.airchat.ui

import android.app.Activity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.journeyapps.barcodescanner.CaptureActivity
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import pl.family.airchat.App
import pl.family.airchat.MainActivity
import pl.family.airchat.R
import pl.family.airchat.core.GROUP

/** Osobna klasa tylko po to, by zablokować pion w manifeście. */
class QrScanActivity : CaptureActivity()

val OnlineGreen = Color(0xFF2E9E5B)

private val Light = lightColorScheme(
    primary = Color(0xFF0B5CAD), onPrimary = Color.White,
    primaryContainer = Color(0xFFD3E4FA), onPrimaryContainer = Color(0xFF0A2F57),
    secondaryContainer = Color(0xFFDDE7F2), onSecondaryContainer = Color(0xFF1B2F45),
    background = Color(0xFFF7F9FC), surface = Color(0xFFF7F9FC),
    surfaceContainerHigh = Color(0xFFE6EBF2),
)
private val Dark = darkColorScheme(
    primary = Color(0xFF9CC6F7), onPrimary = Color(0xFF07305B),
    primaryContainer = Color(0xFF154A80), onPrimaryContainer = Color(0xFFDCEBFD),
    secondaryContainer = Color(0xFF2B3B4D), onSecondaryContainer = Color(0xFFD9E5F2),
    background = Color(0xFF10151B), surface = Color(0xFF10151B),
    surfaceContainerHigh = Color(0xFF232B35),
)

@Composable
fun AppUi(app: App, requested: MutableStateFlow<String?>) {
    MaterialTheme(if (isSystemInDarkTheme()) Dark else Light) {
        Surface(color = MaterialTheme.colorScheme.background) {
            val session by app.sessionFlow.collectAsStateWithLifecycle()
            val current = session ?: return@Surface OnboardingScreen(app)
            var stack by rememberSaveable { mutableStateOf(listOf("home")) }
            val open = { route: String -> stack = stack + route }
            val back = { if (stack.size > 1) stack = stack.dropLast(1) }
            val target by requested.collectAsStateWithLifecycle()
            LaunchedEffect(target) {
                target?.let { stack = listOf("home", "chat:$it") }
                requested.value = null
            }
            BackHandler(stack.size > 1) { back() }
            val route = stack.last()
            val arg = route.substringAfter(':', "")
            when (route.substringBefore(':')) {
                "chat" -> ChatScreen(app, current, arg, back) { open("photo:$it") }
                "photo" -> PhotoScreen(app, current, arg, back)
                "add" -> AddPersonScreen(app, back)
                "settings" -> SettingsScreen(app, current, back)
                else -> HomeScreen(app, current, open)
            }
        }
    }
}

/** Czyta dane w tle i odświeża je po każdej zmianie [keys]. */
@Composable
fun <T> load(initial: T, vararg keys: Any?, read: () -> T): State<T> =
    produceState(initial, *keys) { value = withContext(Dispatchers.IO) { read() } }

@Composable
fun BackButton(onBack: () -> Unit) = IconButton(onBack) { Icon(painterResource(R.drawable.ic_back), "Wstecz") }

private val avatarColors = listOf(0xFF1769AA, 0xFF8E4585, 0xFF2F7D5B, 0xFFB3541E, 0xFF5A55B0, 0xFF9A3B4B, 0xFF3B7A86).map(::Color)

fun colorOf(id: String): Color = if (id == GROUP) avatarColors[0] else avatarColors[(id.hashCode() and 0x7fffffff) % avatarColors.size]

@Composable
fun Avatar(id: String, name: String, online: Boolean, size: Dp = 48.dp) {
    Box(Modifier.size(size)) {
        Box(Modifier.size(size).background(colorOf(id), CircleShape), Alignment.Center) {
            if (id == GROUP) Icon(painterResource(R.drawable.ic_plane), null, Modifier.size(size / 2), tint = Color.White)
            else Text(name.take(1).uppercase(), color = Color.White, fontSize = (size.value * 0.42f).sp, fontWeight = FontWeight.SemiBold)
        }
        if (online) Box(
            Modifier.align(Alignment.BottomEnd).size(size / 3.4f).background(MaterialTheme.colorScheme.background, CircleShape),
            Alignment.Center,
        ) { Box(Modifier.size(size / 4.8f).background(OnlineGreen, CircleShape)) }
    }
}

/** Zwraca funkcję uruchamiającą skaner kodu QR. */
@Composable
fun rememberQrScanner(onText: (String) -> Unit): () -> Unit {
    val launcher = rememberLauncherForActivityResult(ScanContract()) { it.contents?.let(onText) }
    return {
        launcher.launch(
            ScanOptions().setCaptureActivity(QrScanActivity::class.java).setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                .setPrompt("Skieruj aparat na kod z telefonu rodziny").setBeepEnabled(false).setOrientationLocked(false)
        )
    }
}

@Composable
fun rememberConnect(): () -> Unit {
    val activity = LocalContext.current as? Activity
    return { (activity as? MainActivity)?.connect() }
}
