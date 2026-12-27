// Copyright 2026 MTs0ra, GPL-3.0-or-later
package com.voicemerge.poc

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.util.Log
import com.k2fsa.sherpa.onnx.GenerationConfig
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.getOfflineTtsConfig
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

private const val TAG = "VoiceMergePoc"
private const val MODEL_DIR = "kokoro-multi-lang-v1_0"
private const val SPEAKER_ID_AF_HEART = 3 // af_heart, from the model's speaker2id metadata
private const val SPEED = 1.0f // desktop UI value (was 0.85 up to Build 24)
// 1.0 = sherpa leaves silence alone. Its default 0.2 shrank every pause >= 0.2 s to 20% (the "and we'll hear it" rush).
private const val SILENCE_SCALE = 1.0f
// Desktop pauses (tts/speech.py), inserted before the next chunk when a chunk ends in that punctuation. Seconds.
private const val SENTENCE_PAUSE = 0.5 // . !
private const val EMOJI_PAUSE = 0.2 // Build 53: one emoji run (any length) = one pause of this TOTAL gap, edge margins included
// Silence actually inserted: the gap minus the speech-edge margins kept on both sides (so Kokoro's own edge silence doesn't stretch it).
private const val EMOJI_SILENCE = EMOJI_PAUSE - 0.08 - 0.05 // LEAD_MARGIN + MID_CUT_TAIL_MARGIN (declared below)
private const val CLAUSE_PAUSE = 0.2 // , ; :
private const val QUESTION_PAUSE = 1.0 // ?
// Quiet audio kept before the first sound of every chunk, and after the last sound at mid-sentence cuts, seconds.
private const val LEAD_MARGIN = 0.08
private const val MID_CUT_TAIL_MARGIN = 0.05
private const val TAIL_MARGIN_END = 0.08 // Build 29: tail kept after the last sound of a chunk that ends in . ! ? , ; :
// Build 29 debug: write chunkN_raw.wav / chunkN_final.wav to getExternalFilesDir and log lexicon phonemes. Default ON.
private const val DEBUG_DUMP = false
private const val CHANNEL_ID = "rr_reading"
private const val NOTIFICATION_ID = 1
private const val FIRST_CHUNK = 40 // chunk 1 hard cap: gen ~38 ms/char, so ~1-1.2 s to first sound
private const val MIN_CUT = 10 // no cut earlier than this (avoids tiny chunks); also floors the later-chunk cap at 2x
private const val LATER_MIN = 60 // Build 32: min chars of a chunk after chunk 1, unless the sentence ends
private const val BUFFER_MARGIN = 0.8 // a chunk may take at most this share of the buffered audio time to generate
private val PAUSES = charArrayOf(',', ';', ':')
// Build 27 cut vocabulary. NO_START words must never begin a chunk (Kokoro swallows them there).
private val DETERMINERS = setOf(
    "the", "a", "an", "this", "that", "these", "those", "my", "your", "his", "her", "its", "our", "their",
    "some", "any", "each", "every", "no",
)
private val WEAK_PREPS = setOf("of", "to", "in", "on", "at", "for", "with", "from", "by")
private val NO_START = DETERMINERS + WEAK_PREPS
private val CLAUSE_WORDS = setOf("and", "but", "or", "so", "because", "which", "who", "when", "while", "if", "although")
private val PREP_OK = setOf(
    "within", "into", "onto", "through", "over", "under", "about", "after", "before", "between", "during",
    "without", "across", "against", "around", "near", "among", "upon", "since", "until", "via", "toward",
    "towards", "beyond", "behind", "below", "above", "along", "inside", "outside",
)
// A chunk must not end with one of these (Kokoro reads a dangling function word badly); cuts go before them.
private val DANGLING = NO_START + CLAUSE_WORDS + PREP_OK + setOf("as", "than")
private const val KEEP_WARM_MS = 600_000L // keep service + model alive this long after a read
private const val LONG_SENTENCE = 250 // longest chunk; a sentence over this is always cut (at a comma if possible)
private const val MS_PER_CHAR = 38L // measured generation speed, used to predict gaps
private val END = FloatArray(0) // queue marker: no more sentences (compared by identity)
private const val SPEECH_LEVEL = 0.03 // a 10 ms frame is speech above this share of the loudest one (Build 38)
private const val PAUSE_KEEP = 12 // 10 ms frames: the longest quiet left between words, voices other than Heart
private const val COMMA_KEEP = 25 // the same, for as many of the longest quiets as the chunk has commas
private const val END_KEEP = 30 // 10 ms frames: the longest tail left after the last speech at a sentence end
private val COMMAS = Regex("[,;:]\\s")
private const val AHEAD_SECONDS = 30 // audio generated ahead of the player during a read
private const val HEAD_SECONDS = 30 // most audio prepared before Play
private const val HEAD_FIRST = 120 // longest first prepared sentence (a longer one is cut)
private const val HEAD_MIN = 60 // a prepared piece holds whole sentences up to at least this many chars

// The start of a read, rendered before Play is pressed. Only the worker changes it (under its lock: Play may copy it at
// any moment). `end` = the text is rendered up to here,
// `pause` = seconds owed before what follows, `target` = stop once this many chars are done.
private class Head(val text: String, val start: Int, val sid: Int, val speed: Float, val target: Int) {
    val audio = ArrayList<FloatArray>()
    val chunks = ArrayList<Chunk>()
    var end = start
    var frames = 0L
    var pause = 0.0
    val key = headKey(text, start, sid, speed)
}

private fun headKey(text: String, start: Int, sid: Int, speed: Float) = "$sid|$speed|$start|$text"

// A prepared start that plays before the worker gets to the rest: the first [pieces] audio and [chunks] of [head] are queued.
private class Early(val queue: LinkedBlockingQueue<FloatArray>, val head: Head, val pieces: Int, val chunks: Int, val at: Long)

// Build 30: sherpa-onnx 1.13.6 (last 1.x) phonemizes English with its built-in espeak-ng (lexicon = ""). The espeak
// data is a real folder in filesDir (espeak cannot read assets), copied from assets once and marked with a version file.
private const val SHERPA_VERSION = "1.13.6"
private const val ESPEAK_DIR = "espeak-ng-data"
private const val ESPEAK_DATA_VERSION = "1.13.6-en-subset-1" // bump to force a re-copy
private const val ESPEAK_MARKER = ".data-version"

// Foreground service that owns the Kokoro model (loaded once) and plays queued text.
class TtsService : Service() {
    // Single worker: model load, generation and playback run in order.
    private val worker: ExecutorService = Executors.newSingleThreadExecutor()

    @Volatile
    private var tts: OfflineTts? = null

    // Finished voice samples, so a repeat plays at once. Lives and dies with the service.
    private class Clip(val rate: Int, val audio: List<FloatArray>, val chunks: List<Chunk>)
    private val clips = ConcurrentHashMap<String, Clip>()

    private fun clipKey(text: String, sid: Int, speed: Float) = "$sid|$speed|$text"

    // Tutorial guide lines, rendered whole (never cut inside a sentence) before they play. Separate from `clips`; freed by freeGuide().
    private val prepared = ConcurrentHashMap<String, Clip>()
    private val prepFailed = java.util.Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>()) // never retried by the background
    private val realQueued = AtomicInteger(0) // real requests (voice preview, tapped row, normal read) waiting for the worker
    @Volatile private var wanted: String? = null // key of the guide line the tutorial is waiting for (the background never aborts that one)
    @Volatile private var wantedHead: String? = null // the prepared start the queued read would take
    private val prepChain = java.util.concurrent.atomic.AtomicBoolean(false) // a background prepare job is queued or running

    // Bumped by every new text and by Stop; playback and queued jobs compare against it.
    @Volatile
    private var generation = 0

    // Request number of the sample that owns `generation`, 0 = a normal read. Main thread.
    private var ownerReq = 0

    // Keep-warm: reads in flight (accepted text whose playback has not ended); the timer runs only at 0.
    private val ui = Handler(Looper.getMainLooper())
    private val activeReads = AtomicInteger(0)
    private val expire = Runnable {
        if (activeReads.get() == 0) {
            Log.i(TAG, "keep-warm expired, released")
            stopRequested = true
            stopSelf() // onDestroy frees the model
        }
    }

    @Volatile
    private var stopRequested = false // Stop, timeout or load failure: lets onDestroy tell a system kill apart

    @Volatile
    private var destroyed = false

    // Widget stop = end this read only (generation++, the service and the model stay warm); X = stopAll().
    private val widget by lazy { ReadingWidget(this, onStop = { generation++ }, onPlay = { accept(it) }, onClose = { stopAll() }) }

    override fun onCreate() {
        super.onCreate()
        instance = this
        Log.i(TAG, "TtsService created (cold start)")
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "R&R reading", NotificationManager.IMPORTANCE_LOW)
        )
        // Must run within 5 s of startForegroundService(), so before the model load.
        startFg("R&R reading")
        worker.execute { loadModel() }
    }

    private fun startFg(title: String) {
        val notification = buildNotification(title)
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopAll()
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_END) { // Notebook stop: end this read only, model and service stay warm
            paused = false
            generation++
            Log.i(TAG, "ACTION_END: read ended from the Notebook (generation=$generation)")
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_PAUSE || intent?.action == ACTION_RESUME) { // Build 43: Notebook pause / resume
            paused = intent?.action == ACTION_PAUSE
            Log.i(TAG, "${intent?.action}: paused=$paused")
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_WARM) { // Build 49: keep-warm timer starts now (the load runs from onCreate); the notification is removed when the warm-up ends (loadModel)
            if (activeReads.get() == 0) { ui.removeCallbacks(expire); ui.postDelayed(expire, KEEP_WARM_MS) }
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_PREPARE) { // tutorial: came through startForegroundService, so startForeground() is owed (as dropCancelled)
            val idle = activeReads.get() == 0
            startFg(if (idle) "R&R ready" else "R&R reading") // owed by startForegroundService
            if (idle) goIdle()
            kickPrepare()
            return START_NOT_STICKY
        }
        val text = intent?.getStringExtra(EXTRA_TEXT)?.trim().orEmpty()
        val req = intent?.getIntExtra(EXTRA_SAMPLE_REQ, 0) ?: 0
        if (req > 0 && cancelledReqs.remove(req)) { // cancelled before it got here
            dropCancelled()
            return START_NOT_STICKY
        }
        val seq = intent?.getIntExtra(EXTRA_READ_SEQ, 0) ?: 0
        if (seq in 1..endedSeq) { // a normal read ended by endNow() before it got here
            dropCancelled()
            return START_NOT_STICKY
        }
        if (text.isNotEmpty()) accept(text, intent?.getIntExtra(EXTRA_SAMPLE_SID, -1) ?: -1, intent?.getIntExtra(EXTRA_START, 0) ?: 0, req, intent?.getFloatExtra(EXTRA_SAMPLE_SPEED, 0f) ?: 0f,
            intent?.getBooleanExtra(EXTRA_GUIDE, false) == true)
        return START_NOT_STICKY
    }

    // The request came through startForegroundService, so startForeground() is still owed. Any read in progress is left alone;
    // an idle service goes back to keep-warm.
    private fun dropCancelled() {
        val idle = activeReads.get() == 0
        startFg(if (idle) "R&R ready" else "R&R reading")
        if (idle) goIdle()
        Log.i(TAG, "request dropped (cancelled before start)")
    }

    // Stop button in the notification and X on the widget: stop reading, close the widget, release the service.
    private fun stopAll() {
        paused = false
        stopRequested = true
        generation++
        ui.removeCallbacks(expire)
        widget.hide()
        stopSelf()
    }

    // Main thread. Build 35: the widget's play button calls this too (replay).
    // Build 36: voice and speed come from Prefs (read once per read). sampleSid >= 0 = a voice sample from Settings:
    // that voice, no widget, exposed through `sample` for the word highlight.
    // guide = a tutorial line (always a sample): played from `prepared` at once, else rendered whole and then played.
    private fun accept(text: String, sampleSid: Int = -1, start: Int = 0, sampleReq: Int = 0, speedOverride: Float = 0f, guide: Boolean = false) {
        ownerReq = sampleReq
        paused = false // a new read (also a tap on a word while paused) drops the paused one
        val tapMs = SystemClock.elapsedRealtime() // service receives the text; the activity hop before it is not counted
        ui.removeCallbacks(expire) // a new read restarts the keep-warm timer (set again when it ends)
        if (activeReads.getAndIncrement() == 0) try { startFg("R&R reading") } catch (e: Exception) { Log.w(TAG, "startForeground refused: ${e.javaClass.simpleName}") } // also re-enters the foreground after the warm-up dropped it
        reading = true
        if (tts != null) Log.i(TAG, "warm: reusing model")
        val gen = ++generation // stops the current clip and invalidates older queued jobs
        val ses = ReadSession(text)
        val sid = if (sampleSid >= 0) sampleSid else Prefs.voiceSid(this)
        val speed = if (speedOverride > 0f) speedOverride else Prefs.speed(this)
        Log.i(TAG, "read: sid=$sid speed=$speed sample=${sampleSid >= 0}")
        sample?.let { if (!it.started) it.done = true } // a sample still loading is cancelled by this read
        ses.req = sampleReq
        if (sampleSid >= 0) sample = ses else { current = ses; if (!notebookOpen) widget.show(ses) } // Build 41: the Notebook shows its own // widget: no-op without the "Display over other apps" permission
        val ready = if (guide && sampleSid >= 0) prepared[clipKey(text, sid, speed)] else null
        if (ready != null) Log.i(TAG, "guide line wait ms=0 (prepared) sid=$sid")
        if (guide && sampleSid >= 0 && ready == null) {
            val key = clipKey(text, sid, speed)
            wanted = key // the background job finishes this line if it is on it, or yields if it is on another one
            worker.execute { guideJob(text, gen, tapMs, ses, sid, speed, key) }
            return
        }
        val clip = ready ?: if (sampleSid >= 0 && !guide) clips[clipKey(text, sid, speed)] else null
        if (clip == null) {
            val from = start.coerceIn(0, text.length)
            val key = headKey(text, from, sid, speed)
            wantedHead = key
            val early = if (sampleSid < 0) playPrepared(key, gen, tapMs, ses) else null
            realQueued.incrementAndGet() // the background guide prepare yields to this
            worker.execute { realQueued.decrementAndGet(); speak(text, gen, tapMs, ses, sid, speed, from, early) }
            return
        }
        Log.i(TAG, "sample from memory: sid=$sid speed=$speed") // not through the worker: it may still be generating a cancelled voice
        ses.chunks.addAll(clip.chunks)
        val queue = LinkedBlockingQueue<FloatArray>().apply { addAll(clip.audio); add(END) }
        Thread { try { play(queue, clip.rate, gen, tapMs, ses) } finally { ses.done = true; readDone() } }.start()
    }

    // Main thread. A start that is already prepared plays at once, even while the worker is inside another row's sentence;
    // speak() follows on the worker and adds the rest. Null = nothing ready yet.
    private fun playPrepared(key: String, gen: Int, tapMs: Long, ses: ReadSession): Early? {
        val engine = tts ?: return null
        val h = heads[key] ?: return null
        val early = synchronized(h) {
            if (h.audio.isEmpty()) return null
            ses.chunks.addAll(h.chunks)
            Early(LinkedBlockingQueue(h.audio), h, h.audio.size, h.chunks.size, SystemClock.elapsedRealtime())
        }
        heads.remove(key)
        Log.i(TAG, "story wait ms=${early.at - tapMs} (prepared, played at once)")
        val sr = engine.sampleRate()
        Thread { try { play(early.queue, sr, gen, tapMs, ses) } finally { ses.done = true; readDone() } }.start()
        return early
    }

    // Called once per accepted text when its playback ends (or it was dropped); at 0 the service goes idle-warm.
    private fun readDone() {
        if (activeReads.decrementAndGet() == 0) {
            reading = false
            ui.post {
                if (!destroyed && activeReads.get() == 0) goIdle()
            }
        }
    }

    // Main thread, nothing playing or queued: leave the foreground and drop the notification; the service and model stay warm until
    // keep-warm expires. The next accept() calls startFg() again before any audio. Also used where an intent owed startForeground().
    private fun goIdle() {
        stopForeground(STOP_FOREGROUND_REMOVE)
        val nm = getSystemService(NotificationManager::class.java)
        nm.cancel(NOTIFICATION_ID)
        ui.postDelayed({ if (!destroyed && activeReads.get() == 0) nm.cancel(NOTIFICATION_ID) }, 12_000L) // a deferred foreground post can undo the removal
        ui.removeCallbacks(expire)
        ui.postDelayed(expire, KEEP_WARM_MS)
    }

    // Android 15+ calls this when a foreground-service type times out (documented only for dataSync / mediaProcessing).
    override fun onTimeout(startId: Int, fgsType: Int) {
        Log.w(TAG, "TtsService onTimeout fgsType=$fgsType, stopping")
        stopRequested = true
        stopSelf()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        destroyed = true
        if (instance === this) instance = null
        ui.removeCallbacks(expire)
        widget.hide()
        if (!stopRequested) Log.w(TAG, "TtsService destroyed without Stop/timeout/load failure (system or app stop)")
        generation++
        clips.clear()
        dropHeads()
        prepared.clear()
        prepFailed.clear()
        // Free on the worker, after any running generate(), never while it is in use.
        modelReady = false
        worker.execute {
            tts?.free()
            tts = null
        }
        worker.shutdown()
        super.onDestroy()
    }

    private fun buildNotification(title: String): Notification {
        val stop = PendingIntent.getService(
            this, 0,
            Intent(this, TtsService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setContentTitle(title)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setOngoing(true)
            .addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(this, android.R.drawable.ic_media_pause), "Stop", stop
                ).build()
            )
            .build()
    }

    // Build 49: silent warm-up during the boot: load below render priority, run one silent generate (no audio), then give every
    // thread this process lowered back its normal priority (ORT's pool threads inherit the worker's priority when they are created).
    private fun restorePriorities() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_DEFAULT)
        var fixed = 0
        java.io.File("/proc/self/task").list()?.forEach { id ->
            val tid = id.toIntOrNull() ?: return@forEach
            if (Process.getThreadPriority(tid) == Process.THREAD_PRIORITY_BACKGROUND) { Process.setThreadPriority(tid, Process.THREAD_PRIORITY_DEFAULT); fixed++ }
        }
        Log.i(TAG, "warm-up: priorities restored (threads raised back from background: $fixed)")
    }

    private fun loadModel() {
        val low = warmUp
        warmUp = false
        if (low) Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
        try {
            loadModelInner(low)
        } finally {
            if (low) {
                restorePriorities()
                ui.post { // warm-up over: no notification unless a read is active (the service itself stays alive until keep-warm expires)
                    if (!destroyed && activeReads.get() == 0) {
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        val nm = getSystemService(NotificationManager::class.java)
                        nm.cancel(NOTIFICATION_ID)
                        // Android defers the foreground notification ~10 s, so a removal right after the start can be undone by the late post: cancel again after that.
                        ui.postDelayed({ if (!destroyed && activeReads.get() == 0) nm.cancel(NOTIFICATION_ID) }, 12_000L)
                        Log.i(TAG, "warm-up: notification removed (stopForeground REMOVE + cancel), service stays warm")
                    }
                }
            }
        }
    }

    private fun loadModelInner(low: Boolean) {
        try {
            val dataDir = ensureEspeakData()
            val config = getOfflineTtsConfig(
                modelDir = MODEL_DIR,
                modelName = "model.onnx",
                acousticModelName = "",
                vocoder = "",
                voices = "voices.bin",
                lexicon = "", // empty = sherpa 1.x phonemizes English with espeak-ng
                dataDir = dataDir,
                dictDir = "",
                ruleFsts = "",
                ruleFars = "",
                numThreads = 4,
            )
            config.model.kokoro.lang = "en-us"
            // Must stay false in every build: native debug logs (logcat tag sherpa-onnx) include the token ids of the user's text.
            config.model.debug = false
            config.silenceScale = SILENCE_SCALE
            Log.i(TAG, "sherpa-onnx version=$SHERPA_VERSION model=$MODEL_DIR dataDir=$dataDir lang=${config.model.kokoro.lang} " +
                "lexicon=\"${config.model.kokoro.lexicon}\" silenceScale=${config.silenceScale} generation silenceScale=$SILENCE_SCALE speed=$SPEED")
            val start = SystemClock.elapsedRealtime()
            tts = OfflineTts(assetManager = assets, config = config)
            Log.i(TAG, "cold model loadMs=${SystemClock.elapsedRealtime() - start}")
            if (low) { // silent: the samples are dropped, nothing is played
                val w0 = SystemClock.elapsedRealtime()
                tts?.generateWithConfig("Hello there.", GenerationConfig(silenceScale = SILENCE_SCALE, speed = SPEED, sid = Prefs.voiceSid(this)))
                Log.i(TAG, "warm-up: silent generate ms=${SystemClock.elapsedRealtime() - w0} (low priority)")
            }
            modelReady = true // after the warm-up, so "ready" means a sample does not queue behind it
            if (DEBUG_DUMP) { // md5 of the 325 MB model costs ~0.6 s, debug only
                val hashStart = SystemClock.elapsedRealtime()
                val md = java.security.MessageDigest.getInstance("MD5")
                assets.open("$MODEL_DIR/model.onnx").use { s ->
                    val buf = ByteArray(1 shl 20)
                    while (true) { val n = s.read(buf); if (n < 0) break; md.update(buf, 0, n) }
                }
                Log.i(TAG, "model md5=${md.digest().joinToString("") { "%02x".format(it) }} hashMs=${SystemClock.elapsedRealtime() - hashStart}")
            }
        } catch (e: Throwable) {
            Log.e(TAG, "TtsService model failed to load: ${e.javaClass.simpleName}") // class only, never the message
            stopRequested = true
            stopSelf()
        }
    }

    // Copies assets/espeak-ng-data to filesDir once. The marker file is written last, so a missing or different
    // marker (first run, interrupted copy, new ESPEAK_DATA_VERSION) wipes the folder and copies again. Returns its path.
    private fun ensureEspeakData(): String {
        val dir = java.io.File(filesDir, ESPEAK_DIR)
        val marker = java.io.File(dir, ESPEAK_MARKER)
        if (marker.isFile && marker.readText() == ESPEAK_DATA_VERSION) {
            Log.i(TAG, "espeak data up to date ($ESPEAK_DATA_VERSION), no copy: ${dir.absolutePath}")
            return dir.absolutePath
        }
        val t0 = SystemClock.elapsedRealtime()
        dir.deleteRecursively()
        var files = 0
        fun copy(assetPath: String, dest: java.io.File) {
            val kids = assets.list(assetPath) ?: emptyArray()
            if (kids.isEmpty()) { // a file
                assets.open(assetPath).use { i -> dest.outputStream().use { o -> i.copyTo(o) } }
                files++
            } else {
                dest.mkdirs()
                for (k in kids) copy("$assetPath/$k", java.io.File(dest, k))
            }
        }
        copy(ESPEAK_DIR, dir)
        marker.writeText(ESPEAK_DATA_VERSION)
        Log.i(TAG, "espeak data copied files=$files copyMs=${SystemClock.elapsedRealtime() - t0} -> ${dir.absolutePath}")
        return dir.absolutePath
    }

    // Same as kokoro-onnx's trim() (librosa: top_db 60 below the peak frame RMS, frame 2048, hop 512, centred):
    // removes leading/trailing silence only, never pauses inside the clip.
    // leadMargin/tailMargin (samples) keep some quiet audio before the first / after the last sound.
    // Returns the kept sample range [start, end) of x, or null if x is empty or silent.
    private fun trimRange(x: FloatArray, leadMargin: Int = 0, tailMargin: Int = 0): Pair<Int, Int>? {
        if (x.isEmpty()) return null
        val frame = 2048
        val hop = 512
        val half = frame / 2
        val ps = DoubleArray(x.size + 1)
        for (i in x.indices) ps[i + 1] = ps[i] + x[i].toDouble() * x[i]
        val rms = DoubleArray(1 + x.size / hop) { f ->
            val c = f * hop
            Math.sqrt((ps[minOf(x.size, c + half)] - ps[maxOf(0, c - half)]) / frame) // padding counts as zeros
        }
        var peak = 0.0
        for (r in rms) if (r > peak) peak = r
        val thr = peak * 0.001 // -60 dB
        val first = rms.indexOfFirst { it > thr }
        if (first < 0) return null
        val last = rms.indexOfLast { it > thr }
        return Pair(maxOf(0, first * hop - leadMargin), minOf(x.size, (last + 1) * hop + tailMargin))
    }

    // 16-bit PCM mono WAV at the model sample rate (debug dump).
    private fun writeWav(f: java.io.File, x: FloatArray, sr: Int) {
        val b = java.nio.ByteBuffer.allocate(44 + x.size * 2).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()).putInt(36 + x.size * 2).put("WAVEfmt ".toByteArray())
        b.putInt(16).putShort(1).putShort(1).putInt(sr).putInt(sr * 2).putShort(2).putShort(16)
        b.put("data".toByteArray()).putInt(x.size * 2)
        for (v in x) b.putShort((v.coerceIn(-1f, 1f) * 32767f).toInt().toShort())
        f.writeBytes(b.array())
    }

    // Pause (seconds) the desktop puts after a chunk, from its last real character (closing quotes/brackets ignored).
    private fun pauseAfter(chunk: String): Double =
        when (chunk.trimEnd { it in "\"')]”’" }.lastOrNull()) {
            '.', '!' -> SENTENCE_PAUSE
            ',', ';', ':' -> CLAUSE_PAUSE
            '?' -> QUESTION_PAUSE
            else -> 0.0
        }

    // Build 38: where speech actually is in a chunk. 10 ms frames; a frame is speech above 3% of the peak frame RMS;
    // quiet runs shorter than 120 ms stay inside speech (word gaps), longer ones (clause pauses, padding) are cut out.
    // Returns absolute frames (offset + index) as start,end pairs, plus in [lastWord] the start of the last word burst
    // (the last >= 20 ms dip below 8% of peak inside the final segment), for the drift log.
    private fun speechSegments(x: FloatArray, offset: Long, sr: Int, lastWord: LongArray): LongArray {
        val win = sr / 100
        val rms = frameRms(x, win)
        val n = rms.size
        if (n == 0) return longArrayOf(offset, offset + x.size)
        val peak = rms.max()
        val on = BooleanArray(n) { rms[it] > peak * SPEECH_LEVEL }
        val out = ArrayList<Long>()
        var i = 0
        while (i < n) {
            if (!on[i]) { i++; continue }
            var j = i
            var k = i // last active frame of this segment
            while (j < n && j - k <= 12) { if (on[j]) k = j; j++ }
            out.add(offset + i.toLong() * win)
            out.add(offset + (k + 1).toLong() * win)
            i = k + 1
        }
        if (out.isEmpty()) return longArrayOf(offset, offset + x.size)
        val a = ((out[out.size - 2] - offset) / win).toInt()
        val b = ((out[out.size - 1] - offset) / win).toInt()
        var lw = a
        var q = a
        while (q < b) {
            if (rms[q] < peak * 0.08) { var r = q; while (r < b && rms[r] < peak * 0.08) r++; if (r - q >= 2 && r < b) lw = r; q = r } else q++
        }
        lastWord[0] = offset + lw.toLong() * win
        return out.toLongArray()
    }

    // Level of each 10 ms frame (win samples).
    private fun frameRms(x: FloatArray, win: Int) = DoubleArray(x.size / win) { f ->
        var s = 0.0
        for (i in f * win until (f + 1) * win) s += x[i].toDouble() * x[i]
        Math.sqrt(s / win)
    }

    // Quiet (ms) before the first and after the last speech in x, for the sentence-end log.
    private fun quietEdges(x: FloatArray, sr: Int): Pair<Long, Long> {
        val win = sr / 100
        val rms = frameRms(x, win)
        if (rms.isEmpty()) return Pair(0L, 0L)
        val thr = rms.max() * SPEECH_LEVEL
        val first = rms.indexOfFirst { it > thr }
        if (first < 0) return Pair(x.size * 1000L / sr, 0L)
        return Pair(first * 10L, (x.size - (rms.indexOfLast { it > thr } + 1) * win) * 1000L / sr)
    }

    private fun logSentenceEnd(sid: Int, tailBefore: Long, pauseMs: Long, x: FloatArray, sr: Int) =
        quietEdges(x, sr).first.let { lead -> Log.i(TAG, "sentence end silence ms=${tailBefore + pauseMs + lead} (tail=$tailBefore pause=$pauseMs lead=$lead) sid=$sid") }

    // Voices other than Heart (Fable most) hold 0.2-0.4 s of near-silence between words, heard as stops. Shortens every such
    // quiet to PAUSE_KEEP (the `commas` longest to COMMA_KEEP) by cutting its quietest stretch, so the soft consonants on both
    // sides stay. headCut / tailCut: that edge is a cut inside a sentence, so its quiet is capped too. Heart is returned as is.
    private fun tighten(x: FloatArray, sr: Int, sid: Int, commas: Int, headCut: Boolean, tailCut: Boolean): FloatArray {
        if (sid == SPEAKER_ID_AF_HEART) return x
        val win = sr / 100
        val rms = frameRms(x, win)
        if (rms.isEmpty()) return x
        val thr = rms.max() * SPEECH_LEVEL
        val first = rms.indexOfFirst { it > thr }
        if (first < 0) return x
        val last = rms.indexOfLast { it > thr }
        val runs = ArrayList<IntArray>() // quiet runs [from, to) between speech, longer than what may stay
        var i = first
        while (i <= last) {
            if (rms[i] > thr) { i++; continue }
            var j = i
            while (rms[j] <= thr) j++ // stops at `last` at the latest
            if (j - i > PAUSE_KEEP) runs.add(intArrayOf(i, j))
            i = j
        }
        val longest = runs.sortedByDescending { it[1] - it[0] }.take(commas)
        val out = FloatArray(x.size)
        var n = 0
        var from = if (headCut) maxOf(0, first - 8) * win else 0
        val end = minOf(x.size, (last + 1 + (if (tailCut) 6 else END_KEEP)) * win) // faint noise after speech is a stop too
        for (run in runs) {
            val cut = run[1] - run[0] - (if (longest.any { it === run }) COMMA_KEEP else PAUSE_KEEP)
            if (cut <= 0) continue
            var best = run[0] + 4 // at least 40 ms stay next to the speech on each side
            var low = Double.MAX_VALUE
            for (s in run[0] + 4..run[1] - 4 - cut) {
                var e = 0.0
                for (k in s until s + cut) e += rms[k] * rms[k]
                if (e < low) { low = e; best = s }
            }
            x.copyInto(out, n, from, best * win)
            n += best * win - from
            from = (best + cut) * win
            for (k in 0 until win) { // 10 ms crossfade over the join
                val w = (k + 1f) / (win + 1)
                out[n - win + k] = out[n - win + k] * (1 - w) + x[from - win + k] * w
            }
        }
        x.copyInto(out, n, from, end)
        n += end - from
        if (n < x.size) Log.i(TAG, "pauses shortened: sid=$sid ms=${(x.size - n) * 1000L / sr}")
        return out.copyOf(n)
    }

    // Where to cut `s` (longer than `cap`). The chunk stays within cap, except rule f. Returns (cut index, rule). Build 27:
    // Kokoro swallows a weak word at a chunk start, so a chunk never starts with an article/determiner/weak preposition
    // (NO_START) and never ends dangling on a function word. Rules in order of preference:
    // a = last , ; : at index >= MIN_CUT; b = before a clause word (and, but, ...); c = before a preposition that is
    // not weak (within, into, ...); d = any other allowed space that does not split a noun phrase (no determiner in
    // the 3 words before it); e = same without the noun-phrase test; f = nothing fits under cap: first allowed space
    // after cap (chunk slightly over cap), else the whole remainder. Never a cut before the/a/of, never mid-word.
    private fun cutPoint(s: String, cap: Int, minLen: Int): Pair<Int, Char> {
        val a = s.substring(0, cap).lastIndexOfAny(PAUSES)
        if (a >= minLen) return Pair(a + 1, 'a')
        fun isWordChar(c: Char) = c.isLetter() || c == '\''
        fun before(i: Int) = s.substring(0, i).takeLastWhile(::isWordChar).lowercase()
        fun after(i: Int) = s.substring(i + 1).takeWhile(::isWordChar).lowercase()
        fun splitsNounPhrase(i: Int): Boolean {
            for (tok in s.substring(0, i).split(' ').takeLast(3).asReversed()) {
                if (tok.lastOrNull()?.let { it in ".,;:!?" } == true) return false
                if (tok.filter(::isWordChar).lowercase() in DETERMINERS) return true
            }
            return false
        }
        fun allowed(i: Int) = s[i] == ' ' && after(i).isNotEmpty() && after(i) !in NO_START && before(i) !in DANGLING
        var clause = -1; var prep = -1; var plain = -1; var plainNp = -1
        for (i in cap downTo minLen) { // s[cap] exists (s is longer than cap): chunk s[0, i) has at most cap chars
            if (!allowed(i)) continue
            val w = after(i)
            if (w in CLAUSE_WORDS) { clause = i; break }
            if (w in PREP_OK) { if (prep < 0) prep = i }
            else if (splitsNounPhrase(i)) { if (plainNp < 0) plainNp = i }
            else if (plain < 0) plain = i
        }
        if (clause > 0) return Pair(clause, 'b')
        if (prep > 0) return Pair(prep, 'c')
        if (plain > 0) return Pair(plain, 'd')
        if (plainNp > 0) return Pair(plainNp, 'e')
        for (i in cap + 1 until s.length) if (allowed(i)) return Pair(i, 'f')
        return Pair(s.length, 'f')
    }

    // Producer (worker thread): generates chunk by chunk into a small queue while a player thread plays the
    // previous one. Chunk 1 is capped at FIRST_CHUNK (fast start). Every later chunk is capped by the audio
    // buffered when it starts: max chars = buffered ms / MS_PER_CHAR x BUFFER_MARGIN (hard limit, so generation
    // finishes before playback runs dry), at most LONG_SENTENCE. A sentence that fits is one whole chunk
    // (Kokoro resets pitch at every chunk start, so fewer cuts = fewer jumps); otherwise cutPoint cuts it.
    // A newer text or Stop bumps `generation`, which
    // ends both sides; a generate() already running finishes first and its output is dropped.
    private fun speak(text: String, gen: Int, tapMs: Long, ses: ReadSession, sid: Int, speed: Float, start: Int = 0, early: Early? = null) {
        val engine = tts
        if (engine == null || gen != generation) { // no model, or a newer selection arrived while this one waited
            if (early == null) { ses.done = true; readDone() } else early.queue.add(END) // an early player ends itself
            return
        }
        if (ses.req == 0) Log.i(TAG, "${if (early == null) "story wait for worker" else "story worker joined after"} ms=${SystemClock.elapsedRealtime() - tapMs}")
        val queue = early?.queue ?: LinkedBlockingQueue<FloatArray>() // unbounded; the loop below waits at AHEAD_SECONDS of audio
        if (early == null) Thread { try { play(queue, engine.sampleRate(), gen, tapMs, ses) } finally { ses.done = true; readDone() } }.start()
        var cursor = start // where the next chunk starts in `text` (Build 43: a tap on a word reads from `start`; offsets stay against the full text)
        var framesQueued = 0L // frames handed to the player so far = the AudioTrack position where the next chunk starts
        var emojiRuns = 0 // Build 53: emoji pauses placed (inner + chunk edges), for the total-pause log
        var emojiSilenceMs = 0L // silence samples inserted for inner runs
        val keep = if (ses.req > 0) ArrayList<FloatArray>() else null // a sample's audio, to cache
        try {
            var n = 0 // chunks generated so far
            var queuedMs = 0L // audio handed to the player so far
            var playStart = 0L // when the first audio was queued
            // Build 29: fresh dump folder content per run (old chunk files removed first so none are stale).
            val dumpDir = if (DEBUG_DUMP) getExternalFilesDir(null) else null
            if (dumpDir != null) {
                dumpDir.listFiles { f -> f.name.matches(Regex("chunk\\d+_(raw|final)\\.wav")) }?.forEach { it.delete() }
                Log.i(TAG, "dump dir=${dumpDir.absolutePath} (chunkN_raw.wav, chunkN_final.wav)")
            }
            var pendingPause = 0.0 // seconds of silence owed before the next chunk (set by the previous chunk's ending)
            var midCut = false // the previous chunk ended inside a sentence
            var tailMs = -1L // quiet at the end of the previous chunk
            var from = start
            // A prepared start plays at once; generation goes on from where it ends.
            val head = early?.head
                ?: if (ses.req == 0) heads.remove(headKey(text, start, sid, speed))?.takeIf { it.audio.isNotEmpty() } else null
            if (head != null) {
                // An early player already has the first pieces; the worker may have finished one more since.
                ses.chunks.addAll(head.chunks.drop(early?.chunks ?: 0))
                queue.addAll(head.audio.drop(early?.pieces ?: 0))
                framesQueued = head.frames
                queuedMs = head.frames * 1000L / engine.sampleRate()
                playStart = early?.at ?: SystemClock.elapsedRealtime()
                n = head.audio.size
                pendingPause = head.pause
                midCut = head.pause == 0.0
                from = head.end
                cursor = head.end
                Log.i(TAG, "start was prepared: ms=$queuedMs chars=${head.end - start}")
            }
            // Cuts are chosen on the ORIGINAL text; since Build 30 each chunk goes to sherpa unchanged (espeak-ng phonemizes it).
            for (part in text.substring(from).split(Regex("(?<=[.!?])\\s+|\\n+"))) {
                var s = part.trim()
                while (s.isNotEmpty()) {
                    while (gen == generation && queue.sumOf { it.size } > AHEAD_SECONDS * engine.sampleRate()) Thread.sleep(100)
                    if (gen != generation) return
                    val buffered = if (playStart == 0L) 0L
                        else maxOf(0L, queuedMs - (SystemClock.elapsedRealtime() - playStart))
                    // Build 32: chunks after the first are never cut shorter than LATER_MIN (short fragments render dark);
                    // if the buffer is too small for that, the chunk is still LATER_MIN and a gap is logged, not avoided.
                    val minLen = if (n == 0) MIN_CUT else LATER_MIN
                    val cap = if (n == 0) FIRST_CHUNK
                        else minOf(LONG_SENTENCE, maxOf(LATER_MIN, (buffered * BUFFER_MARGIN / MS_PER_CHAR).toInt()))
                    var rule = "end" // no cut needed
                    val sentence: String
                    if (s.length > cap) {
                        val (cut, r) = cutPoint(s, cap, minLen)
                        rule = r.toString()
                        sentence = s.substring(0, cut).trim()
                        s = s.substring(cut).trim()
                    } else {
                        sentence = s
                        s = ""
                    }
                    // Build 41/53: emoji are never spoken. Cuts and widget offsets use the display text (`sentence`); only the engine
                    // and the pause rule see `spoken`. Build 53: each emoji run (anywhere) is one EMOJI_PAUSE; max with the owed pause, never added.
                    val parts = emojiSegments(sentence)
                    val spoken = parts.filterNotNull().joinToString(" ")
                    if (n > 0 && parts.first() == null) { pendingPause = maxOf(pendingPause, EMOJI_SILENCE); emojiRuns++ }
                    if (spoken.isEmpty()) { // emoji-only piece: no audio, but it still owes the pause
                        val at = text.indexOf(sentence, cursor)
                        if (at >= 0) cursor = at + sentence.length
                        continue
                    }
                    Log.i(TAG, "chunk ${n + 1} cutrule=$rule chars=${sentence.length} buffered=$buffered cap=$cap") // Build 50: never log read text
                    n++
                    val start = SystemClock.elapsedRealtime()
                    Log.i(TAG, "chunk $n phonemes mode=espeak (sherpa $SHERPA_VERSION, lang=en-us; token ids in logcat tag sherpa-onnx)")
                    val cfg = GenerationConfig(silenceScale = SILENCE_SCALE, speed = speed, sid = sid)
                    // Inner emoji run = EMOJI_SILENCE between the generated pieces; each piece is edge-trimmed first (lead/tail margins only)
                    // so Kokoro's own trailing/leading silence doesn't stretch the gap. Total gap ~ EMOJI_PAUSE (>= 120 ms, so the highlight holds).
                    val inner = parts.dropWhile { it == null }.dropLastWhile { it == null }
                    val srE = engine.sampleRate()
                    val raw = inner.map { p ->
                        if (p == null) { emojiRuns++; emojiSilenceMs += (EMOJI_SILENCE * 1000).toLong(); FloatArray((EMOJI_SILENCE * srE).toInt()) }
                        else {
                            val g = engine.generateWithConfig(p, cfg).samples
                            if (inner.size == 1) g
                            else trimRange(g, (LEAD_MARGIN * srE).toInt(), (MID_CUT_TAIL_MARGIN * srE).toInt())?.let { g.copyOfRange(it.first, it.second) } ?: FloatArray(0)
                        }
                    }.reduce { a, b -> a + b }
                    val genMs = SystemClock.elapsedRealtime() - start
                    Log.i(TAG, "TtsService gen ms=$genMs chars=${sentence.length}")
                    if (n > 1) Log.i(TAG, "chunk $n buffered at start=$buffered ms vs gen=$genMs ms -> ${if (genMs > buffered) "GAP of ~${genMs - buffered} ms" else "ok, ${buffered - genMs} ms spare"}")
                    val sr = engine.sampleRate()
                    // Every chunk keeps LEAD_MARGIN before its first sound (a full trim clipped the soft "th" after a
                    // sentence end); the pause before it is added on top. Tail margin only at mid-sentence cuts.
                    val leadM = (LEAD_MARGIN * sr).toInt()
                    val tailM = ((if (pauseAfter(spoken) == 0.0) MID_CUT_TAIL_MARGIN else TAIL_MARGIN_END) * sr).toInt()
                    if (dumpDir != null) writeWav(java.io.File(dumpDir, "chunk${n}_raw.wav"), raw, sr)
                    val range = trimRange(raw, leadM, tailM)
                    if (range == null) continue
                    val tailCut = s.isNotEmpty() && pauseAfter(spoken) == 0.0
                    val trimmed = tighten(raw.copyOfRange(range.first, range.second), sr, sid,
                        COMMAS.findAll(spoken).count() + inner.count { it == null }, midCut, tailCut)
                    midCut = tailCut
                    if (tailMs >= 0 && pendingPause > 0.0) logSentenceEnd(sid, tailMs, (pendingPause * 1000).toLong(), trimmed, sr)
                    tailMs = quietEdges(trimmed, sr).second
                    if (dumpDir != null) writeWav(java.io.File(dumpDir, "chunk${n}_final.wav"), trimmed, sr)
                    Log.i(TAG, "chunk $n trim range start=${range.first} end=${range.second} of ${raw.size} samples")
                    val pauseN = (pendingPause * sr).toInt()
                    val samples = FloatArray(pauseN + trimmed.size)
                    trimmed.copyInto(samples, pauseN)
                    Log.i(TAG, "chunk $n silenceScale=$SILENCE_SCALE trim ${raw.size}->${trimmed.size} samples (${(raw.size - trimmed.size) * 1000L / sr} ms removed) margin ms lead=${leadM * 1000L / sr} tail=${tailM * 1000L / sr} pause before=${pauseN * 1000L / sr} ms")
                    pendingPause = if (parts.last() == null) { emojiRuns++; maxOf(pauseAfter(spoken), EMOJI_SILENCE) } else pauseAfter(spoken)
                    if (playStart == 0L) playStart = SystemClock.elapsedRealtime()
                    queuedMs += samples.size * 1000L / engine.sampleRate()
                    // Widget table: the chunk's speech starts after its leading pause. Chunks are exact substrings of `text`.
                    val cs = text.indexOf(sentence, cursor).let { if (it < 0) cursor else it }
                    if (text.indexOf(sentence, cursor) < 0) Log.w(TAG, "widget offset: chunk $n not found in text at $cursor") // Build 40
                    cursor = cs + sentence.length
                    val lastW = LongArray(1)
                    val segs = speechSegments(trimmed, framesQueued + pauseN, sr, lastW)
                    val ch = Chunk(cs, cursor, framesQueued + pauseN, trimmed.size, segs)
                    ses.chunks.add(ch)
                    // Drift log: estimated word start (new model, and the Build 37 one) vs the audio. Frames are chunk-relative ms.
                    val ws = Regex("\\S+").findAll(sentence).map { wordWeight(it.value) }.toList()
                    val before = ws.dropLast(1).sum().toDouble() / maxOf(1, ws.sum())
                    val estLast = ch.frameAt((before * ch.speech).toLong())
                    val oldLast = ch.frameStart + (before * ch.frames).toLong()
                    fun ms(f: Long) = (f - ch.frameStart) * 1000L / sr
                    Log.i(TAG, "sync chunk $n words=${ws.size} speech=${ch.speech * 1000L / sr}ms of ${ch.frames * 1000L / sr}ms segs=${segs.size / 2} " +
                        "firstWord(audio=${ms(segs[0])} est=${ms(ch.frameAt(0))} old=0) " +
                        "lastWord(audio=${ms(lastW[0])} est=${ms(estLast)} old=${ms(oldLast)}) ms from chunk start")
                    framesQueued += samples.size
                    keep?.add(samples)
                    while (gen == generation && !queue.offer(samples, 100, TimeUnit.MILLISECONDS)) { /* queue full */ }
                }
            }
            // Only reached when every chunk was generated (a cancel returns out of the loop above).
            if (!keep.isNullOrEmpty()) clips[clipKey(text, sid, speed)] = Clip(engine.sampleRate(), keep, ses.chunks.toList())
        } catch (e: Throwable) {
            Log.e(TAG, "TtsService speak failed: ${e.javaClass.simpleName}")
        } finally {
            // Build 53: nominal total = runs x EMOJI_PAUSE (edge runs next to a . ! ? pause are absorbed by it, so the real total can be lower).
            Log.i(TAG, "emoji pauses: runs=$emojiRuns nominal total=${(emojiRuns * EMOJI_PAUSE * 1000).toLong()} ms (each ${(EMOJI_PAUSE * 1000).toLong()} ms incl. margins), inner silence inserted=$emojiSilenceMs ms")
            while (gen == generation && !queue.offer(END, 100, TimeUnit.MILLISECONDS)) { /* queue full */ }
        }
    }

    // Worker thread. Tutorial guide line: rendered whole, one chunk per sentence (never FIRST_CHUNK, never a cutPoint inside a
    // sentence), with the same emoji, trim, pause and word-timing rules as speak(). `abort` is checked between sentences.
    // Returns null when aborted (aborted[0] = true), when there is no model, or when nothing audible came out.
    // [keep]: the model's output is kept per sentence, so prepared starts that share sentences render each one once.
    private fun renderWhole(text: String, sid: Int, speed: Float, abort: () -> Boolean, aborted: BooleanArray, headCut: Boolean = false, keep: Boolean = false): Clip? {
        val engine = tts ?: return null
        val sr = engine.sampleRate()
        val audio = ArrayList<FloatArray>()
        val chunks = ArrayList<Chunk>()
        var cursor = 0
        var framesQueued = 0L
        var pendingPause = 0.0
        var n = 0
        var tailMs = -1L
        val cfg = GenerationConfig(silenceScale = SILENCE_SCALE, speed = speed, sid = sid)
        for (part in text.split(Regex("(?<=[.!?])\\s+|\\n+"))) {
            val sentence = part.trim()
            if (sentence.isEmpty()) continue
            if (abort()) { aborted[0] = true; return null }
            val parts = emojiSegments(sentence)
            val spoken = parts.filterNotNull().joinToString(" ")
            if (n > 0 && parts.first() == null) pendingPause = maxOf(pendingPause, EMOJI_SILENCE)
            if (spoken.isEmpty()) {
                val at = text.indexOf(sentence, cursor)
                if (at >= 0) cursor = at + sentence.length
                continue
            }
            n++
            val inner = parts.dropWhile { it == null }.dropLastWhile { it == null }
            val raw = inner.map { p ->
                if (p == null) FloatArray((EMOJI_SILENCE * sr).toInt())
                else {
                    // never changed after this: every use below works on a copy
                    val g = if (!keep) engine.generateWithConfig(p, cfg).samples
                        else rawKept.getOrPut("$sid|$speed|$p") { engine.generateWithConfig(p, cfg).samples }
                    if (inner.size == 1) g
                    else trimRange(g, (LEAD_MARGIN * sr).toInt(), (MID_CUT_TAIL_MARGIN * sr).toInt())?.let { g.copyOfRange(it.first, it.second) } ?: FloatArray(0)
                }
            }.reduce { a, b -> a + b }
            val leadM = (LEAD_MARGIN * sr).toInt()
            val tailM = ((if (pauseAfter(spoken) == 0.0) MID_CUT_TAIL_MARGIN else TAIL_MARGIN_END) * sr).toInt()
            val range = trimRange(raw, leadM, tailM) ?: continue
            val trimmed = tighten(raw.copyOfRange(range.first, range.second), sr, sid,
                COMMAS.findAll(spoken).count() + inner.count { it == null }, headCut && audio.isEmpty(), pauseAfter(spoken) == 0.0)
            if (tailMs >= 0 && pendingPause > 0.0) logSentenceEnd(sid, tailMs, (pendingPause * 1000).toLong(), trimmed, sr)
            tailMs = quietEdges(trimmed, sr).second
            val pauseN = (pendingPause * sr).toInt()
            val samples = FloatArray(pauseN + trimmed.size)
            trimmed.copyInto(samples, pauseN)
            pendingPause = if (parts.last() == null) maxOf(pauseAfter(spoken), EMOJI_SILENCE) else pauseAfter(spoken)
            val cs = text.indexOf(sentence, cursor).let { if (it < 0) cursor else it }
            cursor = cs + sentence.length
            val segs = speechSegments(trimmed, framesQueued + pauseN, sr, LongArray(1))
            chunks.add(Chunk(cs, cursor, framesQueued + pauseN, trimmed.size, segs))
            framesQueued += samples.size
            audio.add(samples)
        }
        if (audio.isEmpty()) return null
        Log.i(TAG, "rendered whole: sentences=$n ms=${framesQueued * 1000L / sr} sid=$sid") // never log the text
        return Clip(sr, audio, chunks)
    }

    // End offset of the next piece to prepare: whole sentences up to HEAD_MIN chars; a sentence over `cap` is cut as speak() cuts it.
    private fun pieceEnd(text: String, from: Int, cap: Int): Int {
        val gap = Regex("(?<=[.!?])\\s+|\\n+")
        var at = from
        while (at < text.length) {
            val m = gap.find(text, at)
            val s = text.substring(at, m?.range?.first ?: text.length).trim()
            if (s.length > cap) return if (at > from) at else text.indexOf(s, at) + cutPoint(s, cap, MIN_CUT).first
            at = m?.let { it.range.last + 1 } ?: text.length
            if (at - from >= HEAD_MIN) break
        }
        return at
    }

    // Worker thread: renders the next piece of a prepared start. False = it is complete.
    private fun headPiece(h: Head): Boolean {
        val engine = tts ?: return false
        val end = pieceEnd(h.text, h.end, if (h.audio.isEmpty()) HEAD_FIRST else LONG_SENTENCE)
        val piece = h.text.substring(h.end, end)
        val aborted = BooleanArray(1)
        // Also yields to a real read, unless that read wants this start and it has nothing to play yet.
        val clip = renderWhole(piece, h.sid, h.speed, {
            destroyed || wanted != null || (realQueued.get() > 0 && (h.audio.isNotEmpty() || h.key != wantedHead))
        }, aborted, headCut = h.audio.isNotEmpty() && h.pause == 0.0, keep = true)
        if (aborted[0]) return true // that goes first, this piece again later
        synchronized(h) { // playPrepared() may be copying it
            if (clip != null) {
                val pauseN = (h.pause * clip.rate).toInt()
                val base = h.frames + pauseN
                for (c in clip.chunks) h.chunks.add(Chunk(c.charStart + h.end, c.charEnd + h.end, c.frameStart + base, c.frames, LongArray(c.segs.size) { c.segs[it] + base }))
                clip.audio.forEachIndexed { i, a -> h.audio.add(if (i == 0) FloatArray(pauseN) + a else a) }
                h.frames = base + clip.audio.sumOf { it.size }
                h.pause = pauseAfter(emojiSegments(piece.trim()).filterNotNull().joinToString(" "))
            }
            h.end = end
        }
        return end < h.text.length && end - h.start < h.target && h.frames < HEAD_SECONDS.toLong() * engine.sampleRate()
    }

    // Worker thread: one guide line or one piece of a prepared start per job, so a real request never waits behind more than
    // one of them. The job resubmits itself. Order: the guide's next lines, then prepared starts, then the guide's later lines.
    // A line yields (and is redone later) when a real request is queued, when the tutorial waits for a different line, or when
    // preparing was stopped. A line that fails is never retried by the background.
    private fun prepareOne() {
        val head = if (prepTodo.size <= prepLater) headTodo.peekFirst() else null
        if (head != null) {
            var more = false
            try {
                if (!destroyed && heads[head.key] === head) more = headPiece(head) // not dropped or already played
            } catch (e: Throwable) {
                Log.e(TAG, "start prepare failed: ${e.javaClass.simpleName}")
                heads.remove(head.key)
            }
            if (!more) headTodo.remove(head)
            try { worker.execute { prepareOne() } } catch (e: Throwable) { prepChain.set(false) }
            return
        }
        val line = prepTodo.pollFirst()
        if (line == null) {
            prepChain.set(false)
            if (prepTodo.isNotEmpty() || headTodo.isNotEmpty()) kickPrepare() // added while this job was finishing
            return
        }
        val myGen = prepGen
        val sid = prepSid
        val speed = prepSpeed
        val key = clipKey(line, sid, speed)
        if (!destroyed && !prepared.containsKey(key) && key !in prepFailed) {
            val aborted = BooleanArray(1)
            try {
                val clip = renderWhole(line, sid, speed, {
                    // A new order that starts with this same line (and voice) lets it finish: nothing is rendered twice.
                    destroyed || (prepGen != myGen && (prepTodo.peekFirst() != line || prepSid != sid || prepSpeed != speed)) ||
                        realQueued.get() > 0 || wanted.let { it != null && it != key }
                }, aborted)
                if (clip != null) prepared[key] = clip
                else if (aborted[0]) { if (prepGen == myGen && !destroyed) prepTodo.addFirst(line) } // redo later
                else if (tts != null) prepFailed.add(key) // nothing audible: never again
            } catch (e: Throwable) {
                Log.e(TAG, "guide prepare failed: ${e.javaClass.simpleName}")
                prepFailed.add(key)
            }
        }
        try { worker.execute { prepareOne() } } catch (e: Throwable) { prepChain.set(false) } // shut down
    }

    // Any thread. Starts the background prepare chain if it is not running.
    private fun kickPrepare() {
        if (destroyed || (prepTodo.isEmpty() && headTodo.isEmpty())) return
        if (!prepChain.compareAndSet(false, true)) return
        try { worker.execute { prepareOne() } } catch (e: Throwable) { prepChain.set(false) }
    }

    // Worker thread: a guide line that was not prepared yet. Rendered whole first, then played (never streamed).
    // Cancelled (generation changed) while rendering: it does not play.
    private fun guideJob(text: String, gen: Int, tapMs: Long, ses: ReadSession, sid: Int, speed: Float, key: String) {
        var clip = prepared[key]
        val t0 = SystemClock.elapsedRealtime()
        try {
            if (clip == null && gen == generation && tts != null) {
                clip = renderWhole(text, sid, speed, { gen != generation || destroyed }, BooleanArray(1))
                if (clip != null) prepared[key] = clip
            }
            val now = SystemClock.elapsedRealtime()
            Log.i(TAG, "guide line wait ms=${now - tapMs} (was not ready: worker busy ms=${t0 - tapMs}, render ms=${now - t0}) sid=$sid")
        } catch (e: Throwable) {
            Log.e(TAG, "guide line failed: ${e.javaClass.simpleName}")
            clip = null
        } finally {
            if (wanted == key) wanted = null
        }
        val c = clip
        if (c == null || gen != generation) {
            ses.done = true
            readDone()
            kickPrepare()
            return
        }
        ses.chunks.addAll(c.chunks)
        val queue = LinkedBlockingQueue<FloatArray>().apply { addAll(c.audio); add(END) }
        Thread { try { play(queue, c.rate, gen, tapMs, ses) } finally { ses.done = true; readDone() } }.start()
        kickPrepare()
    }

    // Player thread: one AudioTrack for the whole selection; ends on END or when `generation` changes.
    private fun play(queue: LinkedBlockingQueue<FloatArray>, sampleRate: Int, gen: Int, tapMs: Long, ses: ReadSession) {
        val track = try { buildTrack(sampleRate) } catch (e: Throwable) {
            Log.e(TAG, "AudioTrack failed: ${e.javaClass.simpleName}") // class only; callers' finally ends the read (done + readDone)
            return
        }
        playOn(track, queue, sampleRate, gen, tapMs, ses)
    }

    private fun buildTrack(sampleRate: Int): AudioTrack {
        val minBuf = AudioTrack.getMinBufferSize(
            sampleRate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT
        )
        return AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .setSampleRate(sampleRate)
                    .build()
            )
            // getMinBufferSize can return a negative error code; floor at ~1 s of mono float.
            .setBufferSizeInBytes(maxOf(minBuf, sampleRate * 4))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
    }

    private fun playOn(track: AudioTrack, queue: LinkedBlockingQueue<FloatArray>, sampleRate: Int, gen: Int, tapMs: Long, ses: ReadSession) {
        var myCheck: (() -> Boolean)? = null
        try {
            Log.i(TAG, "TtsService play start")
            track.play()
            // Build 39: the widget follows the frame that is leaving the speaker. getTimestamp() gives the frame position at
            // a nanoTime that already includes the output latency; playbackHeadPosition is only what the mixer has consumed.
            val ts = android.media.AudioTimestamp()
            val writtenF = java.util.concurrent.atomic.AtomicLong()
            val frozen = java.util.concurrent.atomic.AtomicLong(-1L) // Build 43: the head while paused (the word and band hold on it)
            var resumeNs = 0L // timestamps older than the last resume are stale (their extrapolation would jump over the pause)
            val presented = {
                val head = track.playbackHeadPosition.toLong()
                if (frozen.get() >= 0) frozen.get()
                else if (track.getTimestamp(ts) && ts.nanoTime > resumeNs) {
                    val ext = ts.framePosition + (System.nanoTime() - ts.nanoTime) * sampleRate / 1_000_000_000L
                    minOf(ext, writtenF.get()) // never past what was written (underrun)
                } else head
            }
            ses.head = presented
            var lastClockLog = 0L
            var queued = 0L // frames written so far
            // Frame ranges that hold speech (not the exact-zero pause padding); the boombox animates only inside them.
            val ranges = java.util.concurrent.ConcurrentLinkedQueue<LongArray>()
            // Build 43: hold at the current frame while paused (checked between writes), continue from it on resume.
            var heldMs = 0L // total time spent paused (the drain deadline below is extended by it)
            val holdIfPaused = {
                if (paused && gen == generation) {
                    frozen.set(presented())
                    track.pause()
                    Log.i(TAG, "TtsService paused at ${frozen.get() * 1000L / sampleRate} ms")
                    val t0 = SystemClock.elapsedRealtime()
                    while (paused && gen == generation) Thread.sleep(30)
                    heldMs += SystemClock.elapsedRealtime() - t0
                    if (gen == generation) {
                        resumeNs = System.nanoTime()
                        track.play()
                        Log.i(TAG, "TtsService resumed")
                    }
                    frozen.set(-1L)
                }
            }
            myCheck = {
                val h = try { presented() } catch (e: Throwable) { -1L } // Build 51: the frame leaving the speaker (rays follow audible speech, not the mixer head)
                while (ranges.peek()?.let { it[1] <= h } == true) ranges.poll()
                !paused && ranges.peek()?.let { h >= it[0] && h < it[1] } == true
            }
            playCheck = myCheck
            var first = true
            var writeEndMs = 0L // when the previous chunk's write() returned
            var bufferedMs = 0L // audio still buffered at that moment
            var waited = false // the queue was empty after the first chunk
            while (gen == generation) {
                holdIfPaused()
                val samples = queue.poll(50, TimeUnit.MILLISECONDS)
                if (samples == null) {
                    if (!first) waited = true
                    continue
                }
                if (samples === END) break
                if (waited) {
                    // Audible silence = time waited minus the audio that was still buffered.
                    val waitMs = SystemClock.elapsedRealtime() - writeEndMs
                    Log.i(TAG, "TtsService gap ms=${maxOf(0L, waitMs - bufferedMs)} (waited $waitMs, buffered $bufferedMs)")
                    waited = false
                }
                var lead = 0
                while (lead < samples.size && samples[lead] == 0f) lead++
                ranges.add(longArrayOf(queued + lead, queued + samples.size))
                val chunk = 4096
                var offset = 0
                while (offset < samples.size && gen == generation) {
                    holdIfPaused()
                    if (gen != generation) break
                    val n = minOf(chunk, samples.size - offset)
                    val written = track.write(samples, offset, n, AudioTrack.WRITE_BLOCKING)
                    if (written <= 0) break
                    offset += written
                    writtenF.set(queued + offset)
                    val nowMs = SystemClock.elapsedRealtime()
                    if (nowMs - lastClockLog >= 2000) { // how far the mixer head is ahead of what is audible
                        lastClockLog = nowMs
                        val hd = track.playbackHeadPosition.toLong()
                        val ok = track.getTimestamp(ts)
                        Log.i(TAG, "clock head=${hd * 1000L / sampleRate}ms presented=${presented() * 1000L / sampleRate}ms ts=$ok written=${(queued + offset) * 1000L / sampleRate}ms")
                    }
                    if (first) {
                        first = false
                        ses.started = true
                        Log.i(TAG, "TtsService tap->first audio ms=${SystemClock.elapsedRealtime() - tapMs}")
                    }
                }
                queued += offset
                writeEndMs = SystemClock.elapsedRealtime()
                bufferedMs = maxOf(0L, queued - track.playbackHeadPosition) * 1000 / sampleRate
            }
            Log.i(TAG, "TtsService underruns=${track.underrunCount}") // counted before the drain, which always ends dry
            // The last write() returns once queued; wait for it to drain.
            val deadline = SystemClock.elapsedRealtime() + 2000L + 1000L * (queued - track.playbackHeadPosition) / sampleRate
            while (gen == generation &&
                track.playbackHeadPosition < queued &&
                SystemClock.elapsedRealtime() < deadline + heldMs
            ) {
                holdIfPaused()
                Thread.sleep(20)
            }
            if (gen != generation) {
                track.pause()
                track.flush()
            } else {
                track.stop()
            }
            Log.i(TAG, "TtsService play end${if (gen != generation) " (cut short)" else ""}")
        } catch (e: Throwable) {
            Log.e(TAG, "TtsService play failed: ${e.javaClass.simpleName}")
        } finally {
            ses.head = null
            if (playCheck === myCheck) playCheck = null
            track.release()
        }
    }

    companion object {
        private const val ACTION_STOP = "com.voicemerge.poc.STOP"
        private const val ACTION_END = "com.voicemerge.poc.END"
        private const val ACTION_PAUSE = "com.voicemerge.poc.PAUSE"
        private const val ACTION_RESUME = "com.voicemerge.poc.RESUME"
        private const val ACTION_WARM = "com.voicemerge.poc.WARM"
        @Volatile private var warmUp = false // set by warm() before the service starts; the first loadModel() consumes it
        /** Read-only for callers: the Kokoro model is loaded in a live service, so a sample can speak without a cold load. */
        @Volatile var modelReady = false
            private set

        /** Build 49: load the model silently while the boot plays (no audio). Does nothing to a service that is already running. */
        fun warm(ctx: Context) {
            warmUp = true
            ctx.startForegroundService(Intent(ctx, TtsService::class.java).setAction(ACTION_WARM))
        }
        private const val EXTRA_START = "start" // char offset in the text to start reading from (Notebook tap on a word)
        private const val EXTRA_TEXT = "text"
        private const val EXTRA_SAMPLE_SID = "sample_sid"
        private const val EXTRA_SAMPLE_REQ = "sample_req"
        private const val EXTRA_SAMPLE_SPEED = "sample_speed"
        private const val EXTRA_READ_SEQ = "read_seq" // number of a normal read ([speak]), for endNow()
        private var sampleReq = 0
        private var readSeq = 0 // last normal read asked for. Main thread.
        private var endedSeq = 0 // normal reads up to this number were ended by endNow(); one arriving later is dropped. Main thread.
        private var instance: TtsService? = null // the live service, same process. Main thread.
        private val cancelledReqs = HashSet<Int>() // samples cancelled before the service received them. Main thread.

        /** Cancels one [speakSample] request, whether or not it has reached the service yet. Sends no intent, and leaves any other read alone. Main thread. */
        fun cancelSample(req: Int) {
            val s = instance
            if (s != null && s.ownerReq == req) {
                s.ownerReq = 0
                paused = false
                s.generation++
            } else cancelledReqs.add(req)
        }

        /** The home screen sets this to wake its draw loop: it goes idle while the Notebook is open, and nothing else restarts it when a read begins. */
        @Volatile var onReadingChanged: (() -> Unit)? = null
        @Volatile var reading = false // a read is in progress (generating or playing); keeps the home screen redrawing
            set(v) { field = v; onReadingChanged?.invoke() }
        @Volatile private var playCheck: (() -> Boolean)? = null
        /** True only while speech audio is actually coming out (not during generation waits or pause padding). */
        fun playing(): Boolean = reading && playCheck?.invoke() == true
        @Volatile var sample: ReadSession? = null // latest voice sample from Settings (word highlight)

        @Volatile var current: ReadSession? = null // latest normal read (the Notebook picks its session up here)
        @Volatile var notebookOpen = false // the Notebook is on screen: no floating widget for reads

        /** Ends the current read only (like the widget's stop button). */
        fun end(ctx: Context) {
            if (reading) ctx.startForegroundService(Intent(ctx, TtsService::class.java).setAction(ACTION_END))
        }

        @Volatile var paused = false // Build 43: the current read is held at its frame (Notebook only)

        /** Pause (true) or resume (false) the current read. The flag is set here too so the Notebook reacts at once. */
        fun pause(ctx: Context, on: Boolean) {
            if (!reading) return
            paused = on
            ctx.startForegroundService(Intent(ctx, TtsService::class.java).setAction(if (on) ACTION_PAUSE else ACTION_RESUME))
        }

        /** [save] = false: not saved to History (only the tutorial's own book passes it; every real read is saved). */
        fun speak(ctx: Context, text: String, start: Int = 0, save: Boolean = true) {
            if (save) HistoryStore.add(ctx, text) // Build 50: every real read is saved (encrypted, 24 h); samples (speakSample) are not
            ctx.startForegroundService(Intent(ctx, TtsService::class.java).putExtra(EXTRA_TEXT, text).putExtra(EXTRA_START, start).putExtra(EXTRA_READ_SEQ, ++readSeq))
        }

        /** Ends the current normal read at once, also one asked for that the service has not received yet (dropped on arrival).
         * Sends no intent (safe from onStop) and leaves a voice sample that owns playback alone. Main thread. */
        fun endNow() {
            endedSeq = readSeq
            val s = instance ?: return
            if (s.ownerReq == 0) {
                paused = false
                s.generation++
            }
        }

        /** Returns the request number; the matching `sample` carries it in `req`. [speed] > 0 overrides the user's speed. Main thread. */
        fun speakSample(ctx: Context, text: String, sid: Int, speed: Float = 0f): Int {
            val req = ++sampleReq
            ctx.startForegroundService(Intent(ctx, TtsService::class.java).putExtra(EXTRA_TEXT, text).putExtra(EXTRA_SAMPLE_SID, sid).putExtra(EXTRA_SAMPLE_REQ, req).putExtra(EXTRA_SAMPLE_SPEED, speed))
            return req
        }

        private const val ACTION_PREPARE = "com.voicemerge.poc.PREPARE"
        private const val EXTRA_GUIDE = "guide"
        private val prepTodo = java.util.concurrent.ConcurrentLinkedDeque<String>() // guide lines still to prepare, in order
        @Volatile private var prepSid = 0
        @Volatile private var prepSpeed = 1f
        @Volatile private var prepGen = 0 // bumped by stopPreparing(): the running line yields and is not put back

        /** Tutorial line, like [speakSample] (returns req, sets `sample`, works with [cancelSample]), but never streamed: it plays the
         * prepared clip at once, else renders the whole line first and then plays it. Main thread. */
        fun speakGuide(ctx: Context, text: String, sid: Int, speed: Float): Int {
            val req = ++sampleReq
            ctx.startForegroundService(Intent(ctx, TtsService::class.java).putExtra(EXTRA_TEXT, text).putExtra(EXTRA_SAMPLE_SID, sid)
                .putExtra(EXTRA_SAMPLE_REQ, req).putExtra(EXTRA_SAMPLE_SPEED, speed).putExtra(EXTRA_GUIDE, true))
            return req
        }

        private val headTodo = java.util.concurrent.ConcurrentLinkedDeque<Head>() // prepared starts still to render, in order
        private val heads = ConcurrentHashMap<String, Head>() // prepared starts a read can take
        @Volatile private var prepLater = 0 // this many guide lines at the end of prepTodo wait for the prepared starts
        private val rawKept = ConcurrentHashMap<String, FloatArray>() // sentences already generated for prepared starts

        /** Prepares the start of a read (of [text] from [start], with the user's voice and speed) in the background, so Play starts
         * at once: whole sentences up to [chars] (a quarter of the text; 1 = only the first sentence or two), at most
         * HEAD_SECONDS of audio. Never writes to History. Main thread. */
        fun prepareStart(ctx: Context, text: String, start: Int = 0, chars: Int = (text.length - start) / 4) {
            val h = Head(text, start, Prefs.voiceSid(ctx), Prefs.speed(ctx), chars)
            if (text.length <= start || heads.putIfAbsent(h.key, h) != null) return
            headTodo.add(h)
            wake(ctx)
        }

        /** Drops every prepared start (new paste, book closed, voice or speed changed). */
        fun dropHeads() {
            headTodo.clear()
            heads.clear()
            rawKept.clear()
        }

        /** Prepares the tutorial's spoken lines in the background, in the given order, one line per worker job. Lines already
         * prepared are skipped. Prepared starts go after the first [next] lines. Main thread. */
        fun prepareGuide(ctx: Context, lines: List<String>, sid: Int, speed: Float, next: Int = lines.size) {
            prepTodo.clear()
            prepGen++
            prepSid = sid
            prepSpeed = speed
            // Ready lines are left out, so the line being rendered goes on when it is the first one still missing.
            val s = instance
            var later = 0
            lines.forEachIndexed { i, l ->
                val t = l.trim()
                if (t.isNotEmpty() && (s == null || !s.prepared.containsKey(s.clipKey(t, sid, speed)))) {
                    prepTodo.add(t)
                    if (i >= next) later++
                }
            }
            prepLater = later
            if (prepTodo.isEmpty()) return
            wake(ctx)
        }

        private fun wake(ctx: Context) {
            val s = instance
            if (s != null && !s.destroyed) s.kickPrepare() // alive: no intent, so no startForeground() is owed
            else ctx.startForegroundService(Intent(ctx, TtsService::class.java).setAction(ACTION_PREPARE)) // answered by startFg in onStartCommand
        }

        /** Stops the background prepare (the line being rendered yields at its next sentence). Ready clips are kept. Main thread. */
        fun stopPreparing() {
            prepTodo.clear()
            prepGen++
        }

        /** Tutorial over or skipped (or the activity is finishing): stop preparing and free the prepared audio. Main thread. */
        fun freeGuide() {
            stopPreparing()
            dropHeads()
            instance?.let { it.prepared.clear(); it.prepFailed.clear(); it.wanted = null }
        }
    }
}
