package pl.family.airchat

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import pl.family.airchat.bt.ChatService
import pl.family.airchat.bt.Notifier
import pl.family.airchat.ui.AppUi
import kotlinx.coroutines.flow.MutableStateFlow

class MainActivity : ComponentActivity() {
    /** Rozmowa wskazana przez dotknięte powiadomienie. */
    private val requested = MutableStateFlow<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) requested.value = intent.getStringExtra(Notifier.EXTRA_CONV)
        setContent { AppUi(application as App, requested) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.getStringExtra(Notifier.EXTRA_CONV)?.let { requested.value = it }
    }

    override fun onStart() {
        super.onStart()
        connect()
        (application as App).updater.checkAutomatically()
    }

    fun connect() {
        val app = application as App
        app.refreshBluetooth()
        val session = app.session ?: return
        ChatService.start(this)
        session.bt.retryNow()
    }
}
