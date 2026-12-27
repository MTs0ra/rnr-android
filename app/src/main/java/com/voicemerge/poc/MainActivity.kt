// Copyright 2026 MTs0ra, GPL-3.0-or-later
package com.voicemerge.poc

import android.Manifest
import android.animation.ValueAnimator
import android.app.Activity
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import kotlin.math.max
import kotlin.math.roundToInt

private const val TAG = "VoiceMergePoc"
private const val SEMI = .5f // Settings opacity while the theme transition runs behind it
private var bootedThisProcess = false // static: false at process start, so only a new process plays the boot
// Step 3, static so a rotation keeps them: the very first launch (the app had never booted) is this process.
private var firstRunProcess = false // no "Start here" pill for the whole of this process
private var firstInfoPending = false // until the info window has opened once, any touch opens it
private var guideStarted = false // the firefly has flown in (a recreated activity shows it hovering)
private var guideSaid = 0 // times it has said its line (4 in all, in two pairs)
private var guideDueAt = 0L // elapsedRealtime the next line is due, 0 = not known yet (the second line is still being said)
private const val GUIDE_LINE = "Hey, over here!"
private const val GUIDE_ARRIVE_MS = 3200L // fly in + one circle + settle (SceneView.GUIDE_*)
private const val GUIDE_PAIR_MS = 4_000L // start of a pair's first line to start of its second
private const val GUIDE_QUIET_MS = 20_000L // end of the second line to the third

// Build 36 home screen: the scene (SceneView), the Settings / History window (MenuWindow), the build label.
// The model, generation and playback live in TtsService.
class MainActivity : Activity() {
    private lateinit var root: FrameLayout
    private var window: MenuWindow? = null
    private var nb: NotebookWindow? = null
    private var tourNb: NotebookWindow? = null // the tutorial's own book (sample text, never saved); never `nb`
    private var tourOpen = false // tourNb is (being) shown
    private lateinit var scene: SceneView
    private var menuOpen = false // Settings / History window is (being) shown
    private var nbOpen = false // Notebook window is (being) shown
    private var backCb: OnBackInvokedCallback? = null
    private var boot: BootView? = null
    private var casPending = false // cassette rattle running; the History window opens when it reaches PAN0
    private var pop: PopWindow? = null // Build 55: the info window (never with Settings / Notebook)
    private lateinit var tutorial: Tutorial // the interactive tutorial overlay
    private var catcher: View? = null // first launch: takes every touch and opens the info window
    private var guideCaption: TextView? = null // the firefly's caption
    private var guideReq = 0 // its speech request, 0 = none
    private var chime: Chime? = null
    private val guideSay = Runnable { sayGuide() }
    private val guideWatch = object : Runnable { // waits for the second line to end, then starts the quiet time
        override fun run() {
            if (TtsService.sample?.let { it.req == guideReq && it.done } == true) guideNext(GUIDE_QUIET_MS) else root.postDelayed(this, 100L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pkg = readPackageInfo()
        val label = "Build ${readBuildNumber(pkg)}  ${BuildConfig.BUILD_TIME}"
        Log.i(TAG, "onCreate: $label version=${pkg?.versionName} SDK_INT=${Build.VERSION.SDK_INT}")

        Theme.init(this)
        // Cold start = this process is new (static flag below), NOT savedInstanceState and NOT first install. Rotation / warm open skip the boot.
        val cold = !bootedThisProcess
        bootedThisProcess = true
        val dbgSkip = BuildConfig.DEBUG && intent?.hasExtra("text") == true && intent?.getBooleanExtra("boot", false) != true
        val doBoot = cold && !dbgSkip
        Log.i(TAG, "boot=${if (doBoot) "cold" else "warm"} reason=" + when {
            doBoot -> "new process (savedInstanceState=${savedInstanceState != null})"
            cold -> "new process but debug-hook intent skips the boot (add --ez boot true to force)"
            else -> "process already alive (savedInstanceState=${savedInstanceState != null}, recreate/rotation/warm open)"
        })

        root = FrameLayout(this)
        // A tap on a prop opens its window, or closes it when that window is already open; a tap on empty scene closes any window.
        scene = SceneView(this, label, { which ->
            closePop()
            if (which == SceneView.NOTEBOOK) { if (nbOpen) closeNotebook(true, elsewhereFull()) else { closeWindow(); openNotebook() } }
            else if (which == SceneView.CASSETTE && !menuOpen) {
                // Build 50: the cassette rattles first; the History window grows out of it at PAN0 (taps during the rattle are ignored)
                if (!casPending) {
                    casPending = true
                    root.postDelayed({ casPending = false; closeNotebook(); openWindow(0, false, true) }, (SceneView.PAN0 * 1000).toLong())
                }
            } else if (casPending) { /* opening already under way */ }
            else {
                val tab = if (which == SceneView.CASSETTE) 0 else 1
                if (menuOpen && window?.tab() == tab) closeWindow(true) else { closeNotebook(); openWindow(tab, which == SceneView.BOOMBOX, slide = which == SceneView.BOOMBOX) } // Voice list expands (sliding) only for the boombox tap
            }
        }, { closePop(true); closeWindow(true); closeNotebook(true, nbOpen && elsewhereFull()) }, { light, ms -> applyTheme(!light, ms) }, { if (pop == null) openInfo() })
        scene.canRattle = { !menuOpen && !casPending }
        root.addView(scene, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        root.addView(scene.fx, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)) // fireflies + theme tile
        setContentView(root, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        // Step 3: first launch = never booted, read BEFORE startBoot() marks the boot as seen. Theme.resolve() is light without an override, so this boot is light.
        if (doBoot && !Prefs.bootSeen(this)) { firstRunProcess = true; firstInfoPending = true }
        scene.noPill = firstRunProcess
        if (doBoot) startBoot() else scene.toggleOn = true
        tutorial = Tutorial(this, root, { if (!menuOpen || window?.tab() != 1) openWindow(1); window }, { closePop(); closeWindow(); closeNotebook(); closeTourBook() },
            { scene.propRect(it) }, { openTourBook() }, { closeTourBook(it) },
            { if (!menuOpen || window?.tab() != 0) openWindow(0, grow = true); window }) // History tour: grows out of the cassette unless already open
        tutorial.restore(savedInstanceState != null)
        if (!doBoot) armFirstInfo() // a recreated first-launch activity (rotation): no boot to wait for
        handleDebug(intent)
        Thread { HistoryStore.purge(this); HistoryPurgeJob.schedule(this) }.start() // Build 50: drop rows older than 24 h, make sure the periodic job exists

        // Android 13+: the foreground-service notification needs this; asked only while not granted, never in the first-launch process.
        if (Build.VERSION.SDK_INT >= 33 && !firstRunProcess &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
    }

    // Boot: always the sun boot first (even in dark mode); the scene underneath waits, the TTS model warms silently, the boot length never depends on it.
    private fun startBoot() {
        SceneView.holdIntro(); scene.headFade = 1f; scene.toggleOn = false
        val dark = Theme.resolve(this)
        // Light: the scene shows the fixed dawn background (sun below the horizon) until BootView raises the sun.
        // Build 51, dark: no sun at all; the scene is the starry night from the start and BootView only arcs the moon in.
        SceneView.dawn = if (dark) 1f else 0f
        SceneView.moonIn = if (dark) 0f else 1f
        SceneView.darkIntro = dark; SceneView.moonLandMs = 0L
        Theme.animateTo(dark, 0L)
        TtsService.warm(this)
        val skippable = Prefs.bootSeen(this) // Build 51: never on the very first launch
        Prefs.setBootSeen(this)
        val b = BootView(this, skippable, dark, {
            SceneView.startIntro(); scene.toggleOn = true
            ValueAnimator.ofFloat(1f, 0f).apply { duration = 600; addUpdateListener { scene.headFade = it.animatedValue as Float; scene.invalidate() } }.start()
        }, { boot?.let { root.removeView(it) }; boot = null; armFirstInfo() }) // no theme change at the end: dark was already the scene's theme (no window rebuild, no flicker)
        boot = b
        root.addView(b, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    // In-app theme change: save the override (beats the phone setting), animate the shared Theme progress (no recreate, no flash), then rebuild the windows.
    // The override is saved only once the transition has settled at its end (item 11).
    private fun applyTheme(night: Boolean, ms: Long, decel: Boolean = false) {
        Log.i(TAG, "theme: -> ${if (night) "dark" else "light"} (${ms} ms)")
        Theme.animateTo(night, ms, decel, flat = true) { Prefs.setThemeOverride(this, if (night) 1 else 0); rebuildWindows() }
    }

    // Windows read the theme once at construction, so they are dropped and rebuilt after a change (Settings comes back; a running Notebook is left alone).
    private fun rebuildWindows() {
        val tab = window?.tab() ?: 0
        val voices = window?.voicesOpen() == true
        val reopen = menuOpen
        window?.let { root.removeView(it) }; window = null; menuOpen = false; scene.windowOpen = false
        if (!nbOpen) { nb?.let { root.removeView(it) }; nb = null }
        if (reopen) {
            openWindow(tab, voices)
            window?.let { w -> // replaces the open pop-in: starts at SEMI at full size (no flash), fades back to full opacity
                w.animate().cancel(); w.alpha = SEMI; w.scaleX = 1f; w.scaleY = 1f
                w.animate().alpha(1f).setDuration(300).start()
            }
        } else updateBack()
        pop?.let { root.removeView(it); pop = null; openInfo(); pop?.animate()?.cancel(); pop?.apply { alpha = 1f; scaleX = 1f; scaleY = 1f } } // the info window comes back in the new palette
    }

    // Build 51: no auto-follow of the phone's dark mode any more (the override added in Build 49 is the user's own toggle choice only).
    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) { super.onConfigurationChanged(newConfig) }

    // Both windows sit on the scene's 720x1560 grid: left 60, top 250, 600 x 1020 units.
    private fun k() = max(root.width / SceneView.W, root.height / SceneView.H)
    private fun ox() = (root.width - SceneView.W * k()) / 2
    private fun oy() = root.height - SceneView.H * k()
    private fun lp() = FrameLayout.LayoutParams((600 * k()).roundToInt(), (1020 * k()).roundToInt(), Gravity.TOP or Gravity.START).apply {
        leftMargin = (ox() + 60 * k()).roundToInt(); topMargin = (oy() + 250 * k()).roundToInt()
    }

    private fun openWindow(tab: Int, expandVoices: Boolean = false, grow: Boolean = false, slide: Boolean = false) {
        val w = window ?: MenuWindow(this, k(), { closeWindow(true) },{ night ->
            // Item 14: Settings stays but goes semi-transparent so the transition is visible behind it; it is rebuilt in the new palette
            // (same tab, same voice list state, at the same translucency) and fades back to full opacity.
            window?.let { s -> s.animate().cancel(); s.animate().alpha(SEMI).setDuration(250).start() }
            applyTheme(night, 1800L)
        }, { v -> Prefs.setShowToggle(this, v); scene.invalidate() }, { v -> Prefs.setShowInfo(this, v); scene.invalidate() }, { startTutorial() }).also { root.addView(it, lp()); window = it }
        w.open(tab, expandVoices, slide)
        scene.windowOpen = true // the theme tile is hidden while Settings / History is open
        if (!menuOpen) {
            menuOpen = true
            w.animate().cancel()
            w.visibility = View.VISIBLE
            if (grow) { // Build 50: grows out of the cassette's tape area (a 44-unit-wide spot) into the window, out-cubic over .8 s
                val l = ox() + 60 * k(); val tp = oy() + 250 * k()
                w.pivotX = ox() + scene.casCx() * k() - l; w.pivotY = oy() + scene.stripY() * k() - tp
                w.alpha = 0f; w.scaleX = 44f / 600f; w.scaleY = .02f
                w.animate().alpha(1f).setDuration(450).start()
                w.animate().scaleX(1f).scaleY(1f).setDuration(800).setInterpolator(android.view.animation.DecelerateInterpolator(1.5f)).start()
            } else {
                w.pivotX = w.width / 2f; w.pivotY = w.height / 2f
                w.alpha = 0f; w.scaleX = .92f; w.scaleY = .92f
                w.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(220).start()
            }
        }
        updateBack()
    }

    // Settings "Open tutorial": close everything, then the overlay starts on the home screen.
    private fun startTutorial() {
        Prefs.setTutorialSeen(this)
        closePop(); closeWindow(); closeNotebook()
        tutorial.start()
    }

    // Build 55: the info window (a 600 x 462 slot at left 60, top 206) grows out of the (i) hexagon. Step 3: its button starts the tutorial.
    private fun openInfo() {
        closeWindow(); closeNotebook()
        pop?.let { root.removeView(it) }
        val w: PopWindow = InfoWindow(this, k(), { closePop(true) }) { startTutorial() }
        val lpw = FrameLayout.LayoutParams((600 * k()).roundToInt(), (462 * k()).roundToInt(), Gravity.TOP or Gravity.START).apply {
            leftMargin = (ox() + 60 * k()).roundToInt(); topMargin = (oy() + 206 * k()).roundToInt()
        }
        root.addView(w, lpw)
        pop = w
        scene.windowOpen = true // hides the theme tile and the (i) hexagon
        w.pivotX = ox() + 70 * k() - lpw.leftMargin; w.pivotY = oy() + 128 * k() - lpw.topMargin
        w.alpha = 0f; w.scaleX = .1f; w.scaleY = .1f
        w.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(420L).start()
        Log.i(TAG, "pop: info opened")
        updateBack()
    }

    // Step 3, first launch only: once the boot is gone the (i) hexagon blinks and a touch anywhere opens the info window (that touch does nothing else).
    private fun armFirstInfo() {
        if (!firstInfoPending || catcher != null) return
        scene.infoBlink = true
        val v = object : View(this) {
            override fun onTouchEvent(e: android.view.MotionEvent): Boolean {
                if (e.actionMasked == android.view.MotionEvent.ACTION_UP) performClick()
                return true
            }
            override fun performClick(): Boolean { super.performClick(); openFirstInfo(); return true }
        }
        v.contentDescription = "Open the info window"
        root.addView(v, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        catcher = v
        maybeStartGuide()
    }

    private fun openFirstInfo() {
        if (!firstInfoPending) return
        firstInfoPending = false
        root.post { // after this touch is done, so it lands on nothing else
            catcher?.let { root.removeView(it) }; catcher = null
            scene.infoBlink = false
            endGuide()
            openInfo()
        }
    }

    // The firefly guide: after the boot, with the window focused, it flies in, circles the (i) once and hovers next to it.
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) maybeStartGuide()
    }

    private fun maybeStartGuide() {
        if (!firstInfoPending || boot != null || catcher == null || guideCaption != null || !hasWindowFocus()) return
        val fresh = !guideStarted
        guideStarted = true
        val anim = ValueAnimator.areAnimatorsEnabled()
        scene.guideStart(fresh && anim)
        val c = captionText(this).apply { text = GUIDE_LINE; visibility = if (guideSaid > 0) View.VISIBLE else View.INVISIBLE }
        root.addView(c, root.indexOfChild(catcher!!), FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.START).apply {
            leftMargin = max(ox() + 40 * k(), 16 * resources.displayMetrics.density).roundToInt(); topMargin = (oy() + 262 * k()).roundToInt() // just under the hovering firefly
        })
        guideCaption = c
        when {
            guideSaid == 0 -> root.postDelayed(guideSay, if (fresh && anim) GUIDE_ARRIVE_MS else 0L)
            guideSaid < 4 -> root.postDelayed(guideSay, max(0L, guideDueAt - SystemClock.elapsedRealtime())) // came back (onStop / rotation): the count goes on
        }
    }

    // Says the line (or, with no voice yet, a soft chime); ringer silent or vibrate = caption only. Four times in two pairs, then it only glows.
    private fun sayGuide() {
        val c = guideCaption ?: return
        guideSaid++
        guideDueAt = 0L
        c.visibility = View.VISIBLE
        val am = getSystemService(AUDIO_SERVICE) as android.media.AudioManager
        var speaking = false
        if (am.ringerMode == android.media.AudioManager.RINGER_MODE_NORMAL) {
            if (TtsService.modelReady) { if (guideReq != 0) TtsService.cancelSample(guideReq); guideReq = TtsService.speakSample(this, GUIDE_LINE, Voices.DEFAULT_SID, 1.0f); speaking = true }
            else (chime ?: Chime(this).also { chime = it }).play()
        }
        Log.i(TAG, "firefly: line $guideSaid of 4")
        when (guideSaid) {
            1, 3 -> guideNext(GUIDE_PAIR_MS)
            2 -> if (speaking) root.postDelayed(guideWatch, 100L) else guideNext(GUIDE_QUIET_MS)
        }
    }

    private fun guideNext(ms: Long) {
        guideDueAt = SystemClock.elapsedRealtime() + ms
        root.postDelayed(guideSay, ms)
    }

    private fun stopGuideSound() {
        root.removeCallbacks(guideSay)
        root.removeCallbacks(guideWatch)
        if (guideReq != 0) { TtsService.cancelSample(guideReq); guideReq = 0 }
        chime?.release(); chime = null
    }

    // Leaving the screen: sound stops and the caption goes; it comes back (hovering, no fly-in) when the window has focus again.
    private fun pauseGuide() {
        if (guideSaid == 2 && guideDueAt == 0L) guideDueAt = SystemClock.elapsedRealtime() + GUIDE_QUIET_MS // cut off: the second line ends now
        stopGuideSound()
        guideCaption?.let { root.removeView(it) }; guideCaption = null
    }

    private fun endGuide() {
        pauseGuide()
        scene.guideOff()
    }

    private fun closePop(fx: Boolean = false) {
        val w = pop ?: return
        if (fx) playCloseFx(w.closeCenterOnScreen(), false)
        pop = null
        scene.windowOpen = menuOpen
        w.animate().cancel()
        w.animate().alpha(0f).scaleX(.92f).scaleY(.92f).setDuration(160).withEndAction { root.removeView(w) }.start()
        updateBack()
    }

    // Build 52 step 3: closes by tapping elsewhere play the small twinkle/glint; every 4th-10th (random gap, Notebook only) plays the full effect instead; History and Settings always get the small one.
    private var elsewhereN = 0; private var elsewhereAt = (4..10).random()
    private fun elsewhereFull(): Boolean { if (++elsewhereN < elsewhereAt) return false; elsewhereN = 0; elsewhereAt = (4..10).random(); return true }

    // Close animation: plays on top of the close, never blocks touches.
    private fun playCloseFx(at: FloatArray?, travel: Boolean, rare: Boolean = true) {
        at ?: return
        val l = IntArray(2); root.getLocationOnScreen(l)
        val v = CloseFxView(this, at[0] - l[0], at[1] - l[1], Theme.isNight(this), travel, rare)
        v.translationZ = 200f * resources.displayMetrics.density // also above the tutorial's overlay (100 dp)
        root.addView(v, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    private fun closeWindow(fx: Boolean = false, full: Boolean = false) {
        val w = window ?: return
        if (!menuOpen) return
        if (fx) playCloseFx(w.closeCenterOnScreen(), full)
        menuOpen = false
        scene.windowOpen = false
        w.animate().cancel()
        w.animate().alpha(0f).scaleX(.92f).scaleY(.92f).setDuration(160).withEndAction { if (!menuOpen) { w.visibility = View.GONE; w.clearHistory() } }.start()
        updateBack()
    }

    // The Notebook window grows out of the Notebook hexagon on the hill and shrinks back into it.
    private fun openNotebook() {
        if (nbOpen) return
        val w = nb ?: NotebookWindow(this, k(), scene.hexCx(), scene.hexCy(), floatArrayOf(scene.casCx(), scene.bbxCx(), minOf(scene.casTop(), scene.bbxTop())), onProgress = { scene.headFade = (it / .5f).coerceIn(0f, 1f); scene.hexAway = nb?.hexAway() ?: 0f; scene.invalidate() }) { closeNotebook(true, elsewhereFull()) }
            .also { root.addView(it, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)); nb = it }
        nbOpen = true
        TtsService.notebookOpen = true
        w.open()
        updateBack()
    }

    private fun closeNotebook(fx: Boolean = false, full: Boolean = false) {
        val w = nb ?: return
        if (!nbOpen) return
        if (fx) playCloseFx(w.closeCenterOnScreen(), full)
        nbOpen = false
        TtsService.notebookOpen = false
        if (w.busy()) TtsService.end(this) // closing the Notebook ends a running or paused read
        w.close()
        updateBack()
    }

    // Tutorial book tour: a separate Notebook instance (reads never saved, a tap on empty space does not close it),
    // built on demand and removed from the view tree once its close has played. The user's own `nb` and its text are never touched.
    private fun openTourBook(): NotebookWindow {
        val w = tourNb ?: NotebookWindow(this, k(), scene.hexCx(), scene.hexCy(), floatArrayOf(scene.casCx(), scene.bbxCx(), minOf(scene.casTop(), scene.bbxTop())),
            save = false,
            onProgress = { scene.headFade = (it / .5f).coerceIn(0f, 1f); scene.hexAway = tourNb?.hexAway() ?: 0f; scene.invalidate() },
            onClose = {})
            .also { b ->
                b.onGone = { root.post { if (!tourOpen && tourNb === b) { root.removeView(b); tourNb = null } } }
                root.addView(b, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                tourNb = b
            }
        if (!tourOpen) {
            tourOpen = true
            TtsService.notebookOpen = true // no floating widget for the sample read
            w.open(!ValueAnimator.areAnimatorsEnabled())
        }
        return w
    }

    private fun closeTourBook(fx: Boolean = false) { // fx = the book's own close effect (paper plane / shooting star)
        val w = tourNb ?: return
        if (!tourOpen) return
        if (fx && ValueAnimator.areAnimatorsEnabled()) playCloseFx(w.closeCenterOnScreen(), true, rare = false)
        tourOpen = false
        TtsService.notebookOpen = nbOpen
        w.onRead = null
        w.endTourRead()
        w.close(!ValueAnimator.areAnimatorsEnabled())
    }

    private fun updateBack() {
        if (Build.VERSION.SDK_INT < 33) return
        val any = menuOpen || nbOpen || pop != null
        if (any && backCb == null) {
            val cb = OnBackInvokedCallback { handleBack() }
            backCb = cb
            onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, cb)
        } else if (!any) {
            backCb?.let { onBackInvokedDispatcher.unregisterOnBackInvokedCallback(it) }
            backCb = null
        }
    }

    // Debug hook (adb): --es text '...' [--ez autostart true] opens the Notebook with that text.
    private fun handleDebug(i: android.content.Intent?) {
        if (!BuildConfig.DEBUG) return
        // Build 50 history test hook (synthetic text only): --ei hist_seed N [--ei hist_age_h H] [--ei hist_kind 0|1], --ez hist_purge true, --ez hist_counts true
        val n = i?.getIntExtra("hist_seed", 0) ?: 0
        if (n > 0) {
            val age = i!!.getIntExtra("hist_age_h", 0) * 3_600_000L
            for (x in 1..n) HistoryStore.add(this, "Synthetic history entry $x " + "lorem ipsum ".repeat(8), i.getIntExtra("hist_kind", 0), System.currentTimeMillis() - age - x * 60_000L, purgeAfter = false)
        }
        if (i?.getBooleanExtra("hist_purge", false) == true) HistoryStore.afterWrites { HistoryStore.purge(this) }
        if (n > 0 || i?.getBooleanExtra("hist_counts", false) == true) HistoryStore.afterWrites { HistoryStore.logCounts(this, "hook") }
        if (i?.getBooleanExtra("emoji_selfcheck", false) == true) emojiSelfCheck().forEachIndexed { k, ok -> Log.i("VoiceMergePoc", "emoji selfcheck case ${k + 1}: ${if (ok) "PASS" else "FAIL"}") }
        val t = i?.getStringExtra("text") ?: return
        val auto = i.getBooleanExtra("autostart", false)
        root.post { closeWindow(); openNotebook(); nb?.load(t, auto) }
    }

    @Deprecated("Used only for the pre-Android-11 screen-lock check behind older History entries.")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: android.content.Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        window?.credentialResult(requestCode, resultCode)
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        handleDebug(intent)
    }

    override fun onStart() {
        super.onStart()
        TtsService.notebookOpen = nbOpen || tourOpen
        tutorial.onStart()
    }

    // Leaving the app: the Notebook is no longer on screen (a floating widget takes over a running read); a paused read ends.
    override fun onStop() {
        super.onStop()
        tutorial.onStop()
        pauseGuide()
        if (nbOpen && TtsService.paused) TtsService.end(this)
        TtsService.notebookOpen = false
    }

    override fun onDestroy() {
        tutorial.destroy()
        stopGuideSound()
        if (Build.VERSION.SDK_INT >= 33) backCb?.let { onBackInvokedDispatcher.unregisterOnBackInvokedCallback(it) }
        backCb = null
        super.onDestroy()
    }

    // The overlay permission is granted in system settings, so re-check every time the screen comes back.
    override fun onResume() {
        super.onResume()
        window?.refresh()
    }

    // Only called below API 33; on 33+ the OnBackInvokedCallback above handles Back, so lint's warning does not apply.
    @Suppress("GestureBackNavigation")
    @Deprecated("Pre-33 back handling; on 33+ the dispatcher callback above is used.")
    override fun onBackPressed() {
        if (!handleBack()) super.onBackPressed()
    }

    // One Back behaviour for both paths; false = nothing open, let the system leave the app.
    private fun handleBack(): Boolean {
        if (tutorial.running) { tutorial.skip(); return true }
        if (!(menuOpen || nbOpen || pop != null)) return false
        closePop(true); closeWindow(true); closeNotebook(true, nbOpen && elsewhereFull())
        return true
    }

    // Read from the installed package so the screen proves which APK is running.
    private fun readPackageInfo(): PackageInfo? = try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            packageManager.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            packageManager.getPackageInfo(packageName, 0)
        }
    } catch (e: Exception) {
        null
    }

    // Build number = versionCode from the installed package.
    private fun readBuildNumber(info: PackageInfo?): String {
        if (info == null) return "?"
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            info.longVersionCode.toString()
        } else {
            @Suppress("DEPRECATION")
            info.versionCode.toString()
        }
    }
}
