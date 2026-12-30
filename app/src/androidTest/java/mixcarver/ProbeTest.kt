package mixcarver
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.*

/** Where the time goes when yt-dlp runs on the phone. */
class ProbeTest {
    private val c = InstrumentationRegistry.getInstrumentation().targetContext
    private fun time(name: String, show: Boolean, vararg a: String) {
        val t = System.nanoTime(); val at = { "%5.1f".format((System.nanoTime() - t) / 1e9) }
        val line = { l: String -> if (show) Log.i("MixTest", "$name ${at()} ${l.take(170)}"); Unit }
        try { Tools.run(listOf(Tools.need("yt-dlp").toString()) + a, mapOf(), line, line) { false } } catch (e: Exception) { Log.i("MixTest", "$name ${e.message?.take(200)}") }
        Log.i("MixTest", "$name took ${at()} s")
    }
    @Test fun probe() {
        Tools.prepare(c)
        time("version", false, "--version"); time("version again", false, "--version")
        for (n in 1..2) time("video $n", n == 1, "-v", "--js-runtimes", "quickjs:" + Tools.need("qjs"), "-f", "bestaudio", "--no-playlist", "-o", Tools.TMP.toString() + "/probe.%(ext)s", "--force-overwrites", "https://www.youtube.com/watch?v=jNQXAC9IVRw")
    }
}
