package pl.family.airchat

import android.app.Application
import com.sun.net.httpserver.HttpServer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import pl.family.airchat.Updater.State
import pl.family.airchat.core.Crypto
import java.io.IOException
import java.net.InetSocketAddress
import kotlin.random.Random

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26, 34], application = Application::class)
class UpdaterTest {
    private val context = RuntimeEnvironment.getApplication()
    private val apk = Random.nextBytes(300_000)
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply { start() }
    private val base = "http://127.0.0.1:${server.address.port}"

    @After fun stop() = server.stop(0)

    private fun release(tag: String, sha: String = Crypto.hex(Crypto.sha256(apk))) {
        val json = """{"tag_name":"$tag","assets":[{"name":"RodzinnyCzat.apk","size":${apk.size},"digest":"sha256:$sha","browser_download_url":"$base/apk"}]}"""
        mapOf("/latest" to json.toByteArray(), "/apk" to apk).forEach { (path, data) ->
            server.createContext(path) { it.sendResponseHeaders(200, data.size.toLong()); it.responseBody.use { out -> out.write(data) } }
        }
    }

    private fun updater(current: String, ours: Boolean = true) = Updater(context, current, "$base/latest") { ours }

    @Test
    fun comparesVersions() {
        assertTrue(Updater.isNewer("1.10", "1.9"))
        assertTrue(Updater.isNewer("2.0", "1.9.9"))
        assertTrue(Updater.isNewer("1.2.1", "1.2"))
        assertFalse(Updater.isNewer("1.2", "1.2"))
        assertFalse(Updater.isNewer("1.2.0", "1.2"))
        assertFalse(Updater.isNewer("1.1", "1.2"))
        assertFalse(Updater.isNewer("beta", "1.2"))
    }

    @Test
    fun downloadsAndKeepsReadyAfterRestart() {
        release("v1.3")
        val u = updater("1.2")
        u.check(download = true)
        val ready = u.state.value as State.Ready
        assertEquals("1.3", ready.version)
        assertArrayEquals(apk, ready.file.readBytes())
        assertEquals("1.3", (updater("1.2").state.value as State.Ready).version)
        // Po instalacji stary plik znika.
        assertEquals(State.Idle, updater("1.3").state.value)
        assertFalse(ready.file.exists())
    }

    @Test
    fun meteredNetworkOnlyAnnounces() {
        release("v1.3")
        val u = updater("1.2")
        u.check(download = false)
        assertEquals("1.3", (u.state.value as State.Available).release.version)
    }

    @Test
    fun sameVersionIsUpToDate() {
        release("v1.2")
        val u = updater("1.2")
        u.check(download = true)
        assertEquals(State.UpToDate, u.state.value)
    }

    @Test
    fun rejectsDamagedOrForeignFile() {
        release("v1.3", sha = "00".repeat(32))
        assertTrue(runCatching { updater("1.2").check(true) }.exceptionOrNull() is IOException)
        assertEquals(State.Idle, updater("1.2").state.value)
    }

    @Test
    fun rejectsOtherApplication() {
        release("v1.3")
        assertTrue(runCatching { updater("1.2", ours = false).check(true) }.exceptionOrNull() is IOException)
        assertEquals(State.Idle, updater("1.2").state.value)
    }

    /** Prawdziwy GitHub; tylko na żądanie: LIVE_UPDATE=1. */
    @Test
    fun realRelease() {
        assumeTrue(System.getenv("LIVE_UPDATE") == "1")
        val u = Updater(context, "1.0", isOurApk = { true })
        u.check(download = true)
        val ready = u.state.value as State.Ready
        println("Pobrano ${ready.version}: ${ready.file.length()} B, ${Crypto.hex(Crypto.sha256(ready.file.readBytes()))}")
        assertTrue(ready.file.length() > 1_000_000)
    }
}
