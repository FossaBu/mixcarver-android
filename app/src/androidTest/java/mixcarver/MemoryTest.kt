package mixcarver
import ai.onnxruntime.*
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.*
import java.nio.*
import java.nio.file.*

/** Memory and time for one piece of Demucs with different settings. Options come from the command line. */
class MemoryTest {
    @Test fun one() {
        val c = InstrumentationRegistry.getInstrumentation().targetContext; Tools.home(c)
        val a = InstrumentationRegistry.getArguments()
        val arena = a.getString("arena") == "1"; val pattern = a.getString("pattern") == "1"; val opt = OrtSession.SessionOptions.OptLevel.valueOf(a.getString("opt", "ALL_OPT")); val threads = a.getString("threads", "4").toInt()
        val rss = { Files.readAllLines(Paths.get("/proc/self/status")).first { it.startsWith("VmRSS") }.filter { it.isDigit() }.toLong() / 1000 }
        var peak = 0L; var on = true
        val base = rss(); val watch = Thread { while (on) { peak = maxOf(peak, rss()); Thread.sleep(40) } }.apply { start() }
        val env = OrtEnvironment.getEnvironment()
        val o = OrtSession.SessionOptions(); o.setOptimizationLevel(opt); o.setIntraOpNumThreads(threads); o.setMemoryPatternOptimization(pattern); o.setCPUArenaAllocator(arena)
        a.getString("set")?.split(",")?.forEach { val (k, v) = it.split("="); o.addConfigEntry(k, v) }
        if (a.getString("profile") == "1") o.enableProfiling(Tools.TMP.toString() + "/prof")
        var t = System.nanoTime()
        var model = Stems.models(Stems.Recipe.all(Stems.Engine.DEMUCS, Stems.Kind.FOUR, Stems.Quality.NORMAL, Stems.Format.FLAC))[0].path()
        if (a.getString("wide") == "1") { val w = Tools.TMP.resolve("wide.onnx"); if (!Files.exists(w)) { val n = Weights.unpack(model, w); Log.i("MixTest", "unpacked $n weights, ${Files.size(w) / 1000000} MB in %.1f s".format((System.nanoTime() - t) / 1e9)); t = System.nanoTime() }; model = w }
        if (a.getString("xnn") == "1") o.addXnnpack(mapOf("intra_op_num_threads" to "4"))
        val s = env.createSession(model.toString(), o)
        val load = (System.nanoTime() - t) / 1e9; val loaded = rss(); val loadPeak = peak; peak = 0
        val inputs = s.inputInfo.mapValues { (_, n) -> val i = n.info as TensorInfo; val size = i.shape.fold(1L) { x, y -> x * y }.toInt()
            val b = ByteBuffer.allocateDirect(size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer(); val r = java.util.Random(1); for (k in 0 until size) b.put(k, r.nextFloat() * 0.2f - 0.1f); OnnxTensor.createTensor(env, b, i.shape) }
        val times = ArrayList<Double>()
        repeat(2) { t = System.nanoTime(); s.run(inputs).close(); times.add((System.nanoTime() - t) / 1e9) }
        on = false; watch.join(); if (a.getString("profile") == "1") s.endProfiling()
        Log.i("MixTest", "arena=$arena pattern=$pattern $opt threads=$threads wide=${a.getString("wide")} xnn=${a.getString("xnn")} ${a.getString("set", "")}: load %.1f s, pieces ${times.map { "%.1f".format(it) }} s, base $base, load peak $loadPeak, loaded $loaded, run peak $peak MB, after ${rss()}".format(load))
    }
}
