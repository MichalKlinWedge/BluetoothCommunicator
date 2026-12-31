package pl.family.airchat.ui

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import pl.family.airchat.App
import pl.family.airchat.R
import pl.family.airchat.core.Status
import java.util.Locale
import kotlin.math.roundToInt

/** Zwraca funkcję, która pyta o zgodę na lokalizację i włącza udostępnianie. */
@Composable
private fun rememberShareLocation(app: App): () -> Unit {
    val context = LocalContext.current
    val activity: Activity? = LocalActivity.current
    val connect = rememberConnect()
    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (app.locator.allowed) {
            app.shareLocation(true)
            connect() // Usługa w tle musi się dowiedzieć, że wolno jej używać GPS.
        } else {
            Toast.makeText(context, "Potrzebna jest zgoda na dokładną lokalizację", Toast.LENGTH_LONG).show()
            // Po dwóch odmowach system nie pokazuje już pytania, zostają ustawienia aplikacji.
            if (activity?.shouldShowRequestPermissionRationale(Manifest.permission.ACCESS_FINE_LOCATION) == false)
                context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")))
        }
    }
    return { permissions.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)) }
}

/** Pyta raz o udostępnianie, a potem ostrzega tylko, gdy włączone udostępnianie nie działa. */
@Composable
fun LocationBanner(app: App) {
    val context = LocalContext.current
    val sharing by app.locator.sharing.collectAsStateWithLifecycle()
    val share = rememberShareLocation(app)
    var allowed by remember { mutableStateOf(app.locator.allowed) }
    var gpsOn by remember { mutableStateOf(app.locator.gpsOn) }
    LifecycleResumeEffect(sharing) {
        allowed = app.locator.allowed
        gpsOn = app.locator.gpsOn
        onPauseOrDispose {}
    }
    when {
        sharing == null -> Banner(
            "Czy rodzina ma widzieć ostatnie położenie tego telefonu z GPS? Trafi tylko do telefonów rodziny, przez Bluetooth. Możesz to zmienić w ustawieniach.",
            "Udostępnij", dismiss = "Nie teraz", onDismiss = { app.shareLocation(false) }, onClick = share,
        )
        sharing == false -> Unit
        !allowed -> Banner("Rodzina nie widzi Twojego położenia, bo aplikacja nie ma zgody na dokładną lokalizację.", "Zezwól", onClick = share)
        !gpsOn -> Banner("Rodzina nie widzi Twojego położenia, bo lokalizacja w telefonie jest wyłączona.", "Włącz lokalizację") {
            context.startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
        }
    }
}

@Composable
fun LocationSettings(app: App) {
    val sharing by app.locator.sharing.collectAsStateWithLifecycle()
    val share = rememberShareLocation(app)
    val connect = rememberConnect()
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Udostępniaj rodzinie moje położenie")
            Text(
                "Z GPS, co 2 minuty, gdy ktoś jest w zasięgu. Wyłączenie usuwa położenie z telefonów rodziny przy następnym połączeniu.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(sharing == true, { on ->
            if (on) share() else {
                app.shareLocation(false)
                connect()
            }
        })
    }
}

/** Ostatnie położenie osoby; dotknięcie otwiera mapę. */
@Composable
fun LocationRow(name: String, status: Status) {
    val context = LocalContext.current
    val place = String.format(Locale.ROOT, "%.5f,%.5f", status.lat, status.lon)
    Row(
        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.secondaryContainer)
            .clickable(onClickLabel = "Pokaż na mapie") { openMap(context, place, name) }.padding(horizontal = 16.dp, vertical = 8.dp),
        Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
    ) {
        val color = MaterialTheme.colorScheme.onSecondaryContainer
        Icon(painterResource(R.drawable.ic_place), null, tint = color)
        Column(Modifier.weight(1f)) {
            Text("Ostatnie położenie: ${moment(status.locTs)}", color = color, style = MaterialTheme.typography.bodyMedium)
            Text("${place.replace(",", ", ")} · z dokładnością do ${status.accuracy.roundToInt()} m", color = color, style = MaterialTheme.typography.bodySmall)
        }
        Text("Mapa", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
    }
}

private fun openMap(context: Context, place: String, name: String) {
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("geo:$place?q=$place(${Uri.encode(name)})")))
    } catch (_: ActivityNotFoundException) {
        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Położenie", place))
        Toast.makeText(context, "Brak aplikacji z mapą. Współrzędne są w schowku.", Toast.LENGTH_LONG).show()
    }
}
