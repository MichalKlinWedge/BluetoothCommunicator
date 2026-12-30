package pl.family.airchat

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.core.content.FileProvider
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject
import pl.family.airchat.core.Crypto
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlin.concurrent.thread

/**
 * Pobiera nowe wydania z GitHuba. To jedyne miejsce, w którym aplikacja używa internetu.
 * Instalację zawsze potwierdza użytkownik, a Android odrzuci plik podpisany innym kluczem.
 */
class Updater(
    private val context: Context,
    private val current: String = context.packageManager.getPackageInfo(context.packageName, 0).versionName!!,
    private val releaseUrl: String = "https://api.github.com/repos/MichalKlinWedge/BluetoothCommunicator/releases/latest",
    private val isOurApk: (File) -> Boolean = { file ->
        context.packageManager.getPackageArchiveInfo(file.path, 0)?.packageName == context.packageName
    },
) {
    sealed interface State {
        data object Idle : State
        data object Checking : State
        data object UpToDate : State
        class Available(val release: Release) : State
        class Downloading(val version: String, val percent: Int) : State
        class Ready(val version: String, val file: File) : State
        class Failed(val reason: String) : State
    }

    class Release(val version: String, val url: String, val size: Long, val sha256: String)

    val currentVersion get() = current
    val state = MutableStateFlow<State>(State.Idle)

    private val dir = File(context.cacheDir, "updates")
    private val prefs = context.getSharedPreferences("updates", Context.MODE_PRIVATE)

    var automatic: Boolean
        get() = prefs.getBoolean("automatic", true)
        set(value) = prefs.edit().putBoolean("automatic", value).apply()

    init {
        // Aktualizacja pobrana wcześniej jest gotowa także bez sieci.
        dir.listFiles().orEmpty().forEach { file ->
            val version = file.name.removeSuffix(".apk")
            if (file.name.endsWith(".apk") && isNewer(version, current)) state.value = State.Ready(version, file) else file.delete()
        }
    }

    /** Wywoływane przy otwarciu aplikacji; pyta GitHuba najwyżej raz na kilka godzin. */
    fun checkAutomatically() {
        val now = System.currentTimeMillis()
        if (!automatic || !hasInternet() || now - prefs.getLong("checked", 0) in 0 until INTERVAL_MS) return
        start { check(download = !isMetered()) }
    }

    fun checkNow() = start { check(download = !isMetered()) }

    fun download(release: Release) = start { fetch(release) }

    fun install(ready: State.Ready) {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", ready.file)
        context.startActivity(
            Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }

    @Synchronized
    private fun start(work: () -> Unit) {
        val before = state.value
        if (before is State.Checking || before is State.Downloading) return
        state.value = State.Checking
        thread(name = "updater", isDaemon = true) {
            try {
                work()
            } catch (e: Exception) {
                // Pobrana już wersja nadal nadaje się do instalacji.
                state.value = before as? State.Ready ?: State.Failed(if (hasInternet()) e.message ?: "$e" else "brak internetu")
            }
        }
    }

    internal fun check(download: Boolean) {
        val json = JSONObject(open(releaseUrl).use { it.inputStream.readBytes().decodeToString() })
        prefs.edit().putLong("checked", System.currentTimeMillis()).apply()
        val version = json.getString("tag_name").removePrefix("v")
        if (!isNewer(version, current)) {
            state.value = State.UpToDate
            return
        }
        val ready = File(dir, "$version.apk")
        if (ready.exists()) {
            state.value = State.Ready(version, ready)
            return
        }
        val assets = json.getJSONArray("assets")
        val apk = (0 until assets.length()).map(assets::getJSONObject).firstOrNull { it.getString("name").endsWith(".apk") }
            ?: throw IOException("wydanie $version nie ma pliku APK")
        val sha256 = apk.optString("digest").removePrefix("sha256:")
        val release = Release(version, apk.getString("browser_download_url"), apk.getLong("size"), sha256)
        if (download) fetch(release) else state.value = State.Available(release)
    }

    private fun fetch(release: Release) {
        state.value = State.Downloading(release.version, 0)
        dir.mkdirs()
        dir.listFiles().orEmpty().forEach { it.delete() }
        val part = File(dir, "download.apk")
        val digest = MessageDigest.getInstance("SHA-256")
        open(release.url).use { connection ->
            part.outputStream().use { out ->
                val input = connection.inputStream
                val buffer = ByteArray(64 * 1024)
                var total = 0L
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    out.write(buffer, 0, n)
                    digest.update(buffer, 0, n)
                    total += n
                    if (total > release.size) break
                    val percent = (total * 100 / release.size).toInt()
                    if ((state.value as? State.Downloading)?.percent != percent) state.value = State.Downloading(release.version, percent)
                }
            }
        }
        val intact = part.length() == release.size && Crypto.hex(digest.digest()) == release.sha256
        if (!intact || !isOurApk(part)) {
            part.delete()
            throw IOException("pobrany plik jest uszkodzony")
        }
        val file = File(dir, "${release.version}.apk")
        if (!part.renameTo(file)) throw IOException("nie udało się zapisać pliku")
        state.value = State.Ready(release.version, file)
    }

    private fun open(url: String): HttpURLConnection = (URL(url).openConnection() as HttpURLConnection).apply {
        connectTimeout = 15_000
        readTimeout = 30_000
        setRequestProperty("User-Agent", "RodzinnyCzat")
        if (responseCode != 200) {
            disconnect()
            throw IOException("serwer odpowiedział kodem $responseCode")
        }
    }

    private inline fun <T> HttpURLConnection.use(block: (HttpURLConnection) -> T): T = try { block(this) } finally { disconnect() }

    private fun capabilities(): NetworkCapabilities? =
        context.getSystemService(ConnectivityManager::class.java).run { getNetworkCapabilities(activeNetwork) }

    private fun hasInternet() = capabilities()?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
    private fun isMetered() = capabilities()?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) != true

    companion object {
        private const val INTERVAL_MS = 6 * 3600 * 1000L

        /** Porównuje numery typu 1.10 i 1.9; nieczytelny numer nigdy nie jest nowszy. */
        fun isNewer(candidate: String, current: String): Boolean {
            fun parts(v: String): List<Int>? = v.split('.').map { it.toIntOrNull() ?: return null }
            val a = parts(candidate) ?: return false
            val b = parts(current) ?: return false
            for (i in 0 until maxOf(a.size, b.size)) {
                val diff = (a.getOrElse(i) { 0 }).compareTo(b.getOrElse(i) { 0 })
                if (diff != 0) return diff > 0
            }
            return false
        }
    }
}
