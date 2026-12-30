package mixcarver

import android.app.*
import android.content.*
import android.content.pm.ServiceInfo
import android.media.MediaScannerConnection
import android.os.*
import androidx.compose.runtime.*
import io.github.fossabu.mixcarver.R
import java.nio.file.*
import java.util.concurrent.CompletableFuture

/** A finished run: what to tell the user, and the folder it is about. */
internal class Done(val text: String, val folder: Path?, val failed: Boolean)

/** A question asked in the middle of a run. */
internal class Question(val title: String, val text: String, val answers: List<String>, val reply: CompletableFuture<Int>)

/** The one job that runs at a time. It goes on when the app is left, for which Android wants a notification. */
internal object Work {
    var busy by mutableStateOf(false); private set
    var label by mutableStateOf("")
    var part by mutableFloatStateOf(-1f)
    /** Why it is waiting, or null. */
    var waiting by mutableStateOf<String?>(null); private set
    var userPause by mutableStateOf(false)
    var stems by mutableStateOf(false); private set
    var canPause by mutableStateOf(false)
    var done by mutableStateOf<Done?>(null)
    var question by mutableStateOf<Question?>(null)
    val log = mutableStateListOf<String>()
    @Volatile var cancel = false; private set
    private var stopped: String? = null
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var service: WorkService? = null

    fun log(s: String) { main.post { log.add(s); if (log.size > 2000) log.removeRange(0, 500) } }

    fun status(text: String, f: Double) { main.post { if (!cancel && busy) { label = text; part = f.toFloat(); service?.show() } } }

    fun stop(why: String? = null) { if (!busy) return; stopped = why; cancel = true; label = "Stopping…"; part = -1f; question?.reply?.complete(-1); question = null }

    /** Runs on a thread of its own. job returns what to say at the end. */
    fun run(c: Context, withStems: Boolean, name: String, then: (() -> Unit)? = null, job: () -> Done?) {
        if (busy) return
        busy = true; cancel = false; stopped = null; label = "Starting…"; part = -1f; userPause = false; waiting = null; stems = withStems; canPause = false
        val app = c.applicationContext
        try { app.startForegroundService(Intent(app, WorkService::class.java)) } catch (e: RuntimeException) { log("Android didn't allow work in the background: ${e.message}") }
        val lock = app.getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "mixcarver:work")
        Thread({
            lock.acquire(12 * 3600_000L)
            var end: Done?
            try { end = job() }
            catch (e: InterruptedException) { end = null; cancel = true }
            catch (e: Throwable) { log("Failed: $e"); end = Done("$name failed: " + (e.message ?: e.toString()), null, true) }
            lock.release()
            main.post {
                val why = stopped
                busy = false; waiting = null; canPause = false; question = null
                if (cancel) { log(why ?: "Cancelled."); if (why != null) done = Done(why, null, true) } else { if (end != null) log(end.text); done = end }
                service?.finish(done)
                State.touch()
                then?.invoke()
            }
        }, "work").start()
    }

    /** Shows a question and waits for the number of the answer, or -1 if there was none. */
    fun ask(title: String, text: String, vararg answers: String): Int {
        val q = Question(title, text, answers.toList(), CompletableFuture())
        main.post { question = q; service?.show() }
        val r = q.reply.get()
        main.post { question = null; service?.show() }
        if (cancel) throw InterruptedException()
        return r
    }

    // ------------------------------------------------------------------ waiting while the phone is too hot or the battery is low

    fun gate(c: Context): Stems.Gate {
        val power = c.getSystemService(PowerManager::class.java)
        val battery = c.getSystemService(BatteryManager::class.java)
        var hot = false
        main.post { canPause = true }
        return Stems.Gate {
            while (true) {
                if (cancel) throw InterruptedException("Cancelled")
                val heat = power.currentThermalStatus
                hot = if (hot) heat > PowerManager.THERMAL_STATUS_LIGHT else heat >= PowerManager.THERMAL_STATUS_SEVERE
                val level = battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
                val why = when {
                    userPause -> "Paused"
                    hot -> "The phone is too hot. It goes on by itself once it has cooled down."
                    Prefs.onlyCharging && !battery.isCharging -> "Waiting for the charger."
                    Prefs.pauseLow && !battery.isCharging && level in 0..20 -> "The battery is at $level%. It goes on once you plug the phone in."
                    else -> null
                }
                if (why != waiting) main.post { waiting = why; service?.show() }
                if (why == null) return@Gate
                Thread.sleep(700)
            }
        }
    }

    /** Tells music players about the new files. */
    fun scan(c: Context, folders: Collection<Path>, since: Long) {
        val new = ArrayList<String>()
        for (d in folders.toSet()) try { Files.walk(d, 5).use { s -> s.filter { Files.isRegularFile(it) && Files.getLastModifiedTime(it).toMillis() >= since - 2000 }.limit(3000).forEach { new.add(it.toString()) } } } catch (e: Exception) { }
        if (new.isNotEmpty()) MediaScannerConnection.scanFile(c.applicationContext, new.toTypedArray(), null, null)
    }

    fun attach(s: WorkService?) { service = s }
}

class WorkService : Service() {
    override fun onBind(i: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val m = getSystemService(NotificationManager::class.java)
        m.createNotificationChannel(NotificationChannel("work", "Progress", NotificationManager.IMPORTANCE_LOW).apply { description = "Shown while songs are being saved or split"; setShowBadge(false) })
        m.createNotificationChannel(NotificationChannel("done", "Finished", NotificationManager.IMPORTANCE_DEFAULT).apply { description = "When a job ends while the app isn't open" })
        Work.attach(this)
    }

    override fun onStartCommand(i: Intent?, flags: Int, id: Int): Int {
        when (i?.action) {
            "stop" -> Work.stop()
            "pause" -> { Work.userPause = !Work.userPause; show() }
        }
        val type = if (Work.stems && Build.VERSION.SDK_INT >= 35) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING else ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        try { startForeground(1, note(), type) } catch (e: RuntimeException) { Work.log("Android didn't allow work in the background: ${e.message}") }
        if (!Work.busy) end()
        return START_NOT_STICKY
    }

    private fun open() = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
    private fun action(name: String, a: String) = Notification.Action.Builder(null, name, PendingIntent.getService(this, a.hashCode(), Intent(this, WorkService::class.java).setAction(a), PendingIntent.FLAG_IMMUTABLE)).build()

    private fun note(): Notification {
        val why = if (Work.question != null) "Waiting for your choice. Tap to open." else Work.waiting
        val b = Notification.Builder(this, "work").setSmallIcon(R.drawable.ic_small).setContentTitle(why ?: "Mixcarver is working").setContentText(Work.label)
            .setOngoing(true).setOnlyAlertOnce(true).setContentIntent(open()).setForegroundServiceBehavior2()
        if (Work.part >= 0) b.setProgress(1000, (Work.part * 1000).toInt(), false) else b.setProgress(0, 0, true)
        if (Work.canPause) b.addAction(action(if (Work.userPause) "Go on" else "Pause", "pause"))
        b.addAction(action("Cancel", "stop"))
        return b.build()
    }
    private fun Notification.Builder.setForegroundServiceBehavior2(): Notification.Builder { if (Build.VERSION.SDK_INT >= 31) setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE); return this }

    private var last = 0L
    private val main = Handler(Looper.getMainLooper())
    private val later = Runnable { last = SystemClock.uptimeMillis(); if (Work.busy) getSystemService(NotificationManager::class.java).notify(1, note()) }
    /** At most twice a second, or Android drops them. */
    fun show() { main.removeCallbacks(later); main.postDelayed(later, maxOf(0, last + 500 - SystemClock.uptimeMillis())) }

    internal fun finish(d: Done?) {
        main.removeCallbacks(later)
        if (d != null && !State.visible) getSystemService(NotificationManager::class.java).notify(2, Notification.Builder(this, "done").setSmallIcon(R.drawable.ic_small).setContentTitle(if (d.failed) "Mixcarver stopped" else "Finished").setContentText(d.text)
            .setStyle(Notification.BigTextStyle().bigText(d.text)).setAutoCancel(true).setContentIntent(open()).build())
        end()
    }
    private fun end() { stopForeground(STOP_FOREGROUND_REMOVE); stopSelf() }

    /** Android 15 and later stop this kind of work after 6 hours a day. */
    override fun onTimeout(startId: Int, type: Int) { Work.stop("Android only lets this work run for 6 hours a day, so it stopped here. What is finished is saved. Start it again tomorrow, or keep the app open."); end() }

    override fun onDestroy() { Work.attach(null); super.onDestroy() }
}
