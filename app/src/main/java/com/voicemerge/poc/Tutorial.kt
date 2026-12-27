// Copyright 2026 MTs0ra, GPL-3.0-or-later
package com.voicemerge.poc

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.app.Activity
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.RippleDrawable
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.view.MotionEvent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.Spannable
import android.text.SpannableString
import android.text.Spanned
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.WindowInsets
import android.view.accessibility.AccessibilityNodeInfo
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

private const val TAG = "VoiceMergePoc"
private const val GUIDE_SPEED = .85f // the guide voice, a little slower than normal so it is easy to follow
private val CAPTION_SIZES = floatArrayOf(24f, 22f, 20f, 18f) // sp; a long line shrinks to fit above (or below) its highlight
private const val CAPTION_MIN_SIZE = 16f
private const val WORD_BG = 0xFFD0E286.toInt() // the spoken word, as in Settings' voice sample strip
private const val WORD_INK = 0xFF282818.toInt()

// The tap pointer: a hand that travels to a spot and taps it. Times in ms.
private const val POINT_TRAVEL_MS = 1400L // a calm glide
private const val POINT_PRESS_MS = 180L
private const val POINT_RING_MS = 450L
private const val POINT_AGAIN_MS = 1100L // the second tap of an in-step pointer
private const val POINT_LOOP_MS = 1600L // a hand that waits for the user's tap repeats its own tap this often, calmly
private const val POINT_POKE_SCALE = 1.3f // a tap in the wrong place: the hand taps again at once, this much bigger
private const val POINT_TARGET_WAIT_MS = 2500L // the target never showed up: tap anyway, the tutorial must go on
private val HAND = arrayOf(
    ".....XX.........",
    "....XooX........",
    "....XooX........",
    "....XooX........",
    "....XooXXX......",
    "....XooXooXXX...",
    "....XooXooXooXX.",
    ".XX.XooXooXooXoX",
    "XooXXooooooooooX",
    "XoooXooooooooooX",
    ".XooXooooooooooX",
    "..XooooooooooooX",
    "..XoooooooooooX.",
    "...XooooooooooX.",
    "....XooooooooX..",
    "....XooooooooX..",
    "....XXXXXXXXXX..",
)
private const val STRIP_TOP = 1450f // scene units: the button strip, below the props
private const val STRIP_BOTTOM = 1545f
private const val TYPE_START_MS = 300L
private const val TAP_GUARD_MS = 350L // a tap (or Back) right after a step's caption appears is ignored
private const val BEEP_AMP = 6553 // 20 % of full scale

// The small line under the caption that says how to go on. It is spoken too.
private const val HINT_ANYWHERE = "Tap anywhere to continue"
private const val HINT_OUTSIDE = "Tap outside to continue"
private const val HINT_LIST = "Tap outside the list to continue"

// What the guide says after the user has done something in a step (prepared in advance like every line).
private const val LINE_READ_DONE = "Let's continue"
private const val LINE_LOCKED = "All right, you locked it in. Let's move to the next one."
private const val LINE_CONFIRM = "Do you want to continue with this voice?" // voice step, a tap outside the list
private const val CONFIRM_ANSWERS = "Yes, or no?" // said after it; on screen these are the two buttons
private const val NEXT_STEPS = 3 // the guide lines of this many steps are prepared before the story's starts
private const val LINE_LOCK_HINT ="Your newest ${MenuWindow.FREE_ENTRIES} stay open. Older ones lock automatically, and open with your phone's own lock. Nothing to set up."

private const val HAND_AFTER_VOICE_MS = 500L // the hand comes this long after the voice has finished
private const val VOICE_WAIT_MS = 15000L // the voice never finished: go on anyway
private const val CREDITS_TOP = 235f // scene units: the ending's slides, just below "Reading and writing for dyslexia"
private const val HOP_MS = 160L // the ending's bar, from one word to the next

/** Time to read [t] when no voice says it. */
private fun readingMs(t: String): Long = max(1500L, 350L * t.split(Regex("\\s+")).size)

/** What the guide says for a caption: the line, then the small note under it. Also the caption box's text. */
private fun spoken(line: String, note: String?) = if (note == null) line else "$line\n$note"

// Step 1: the old lady's framed page (the old TutorialWindow's look), over a dimmed screen.
private const val CAVE_LEAD_MS = 400L // the page fades in before her line starts
private const val CAVE_FADE_MS = 350L
private const val CAVE_SHADE = 0x99000000.toInt() // the rest of the screen, dimmed
private const val CAVE_WIN_H = 720f // scene units: title, art, her box and margins (no tips)
private const val CAVE_DIM = .82f // the art dims as the cassette leaves her hand: the one painted there no longer reads as a second one

// Home tour arrow: sizes in scene units, times in ms.
private const val ARROW_GAP = 14f // tip above the prop's top edge
private const val ARROW_HEAD_W = 34f // half width of the head
private const val ARROW_HEAD_H = 32f
private const val ARROW_SHAFT_W = 12f // half width of the shaft
private const val ARROW_SHAFT_H = 36f
private const val ARROW_BOB = 8f // bob height
private const val ARROW_BOB_MS = 1400.0 // one gentle bob, up and back
private const val ARROW_IN_MS = 280L // ease-out fade and slide down
private const val ARROW_OUT_MS = 150L // quicker fade out

// Settings tour: the highlight around the row being explained.
private const val SETTINGS_LEAD_MS = 320L // the window, slide and scroll settle before the line starts
private const val HIGHLIGHT_IN_MS = 200L
private const val HIGHLIGHT_DIM = 0x73000000 // about 45 % black outside the hole

// Book tour: the tutorial's own book (in the user's light or dark mode) stays open from the Paste step to the Close step.
private const val BOOK_LEAD_MS = 300L // the book opens before the line starts (only when it had to open)
private const val BOOK_CLOSE_LEAD_MS = 950L // the next line waits for the book's close and its paper plane / shooting star
private const val BOOK_TEXT_DROP = 320f // scene units: the tour book's text starts this much lower, so the caption fits above the rows
private const val TOUR_TEXT = "Welcome to your reading book. This is a short story, made just for this tour. Take your time. There is no rush at all.\n\n" +
    "Once upon a time, a small fox lived at the edge of a quiet wood. Every morning, she walked down to the river. She liked to sit on a flat gray stone and watch the water move. The river was never in a hurry, and neither was she.\n\n" +
    "One day, a heron landed next to her. He was tall and thin, with long legs like sticks. \"What are you doing?\" he asked. \"I am listening,\" said the fox. \"To what?\" asked the heron. \"To everything,\" she said. \"The water, the wind, the leaves. If you sit still, the whole wood starts to talk.\"\n\n" +
    "The heron was not sure about this. But he folded his long legs and sat down beside her. At first, he heard nothing. Then he heard a bird far away. Then he heard a fish jump. Then he heard the soft sound of rain on the hills.\n\n" +
    "\"You are right,\" he said with a smile. \"I never stopped long enough to hear it.\"\n\n" +
    "From that day on, the two friends met at the river each morning. Some days they talked. Some days they just listened. Both kinds of days were good ones.\n\n" +
    "Reading can be like that, too. You do not have to rush. You can listen, follow along, and stop whenever you like. Tap any row to hear it again. Your book will always wait for you."

// History tour: extra lead only when the window had to open (MainActivity's .8 s grow) or close (its 160 ms fade) first.
private const val HISTORY_OPEN_LEAD_MS = 850L
private const val HISTORY_CLOSE_LEAD_MS = 200L

// The History tour's made-up entries, newest first (minutes ago to text). Shown only; never stored.
private val SAMPLE_HISTORY = listOf(
    4L to "Once upon a time, a small fox lived at the edge of a quiet wood. Every morning, she walked down to the river.",
    22L to "Reminder: the library books are due on Friday. Take the blue bag by the door and return all three.",
    51L to "Hi! Practice moved to five o'clock today. Bring water and your running shoes, and tell Dana too.",
    95L to "Chapter two. The lighthouse keeper woke early, because the storm had left something on the beach.",
    140L to "Mix two cups of flour with one egg and a little milk. Let the dough rest for half an hour before you roll it.",
    210L to "Your parcel is on its way. You can pick it up from the shop on Main Street after ten tomorrow morning.",
    290L to "Science homework: read pages 34 to 39 and write three things you learned about the water cycle.",
    380L to "Dear neighbours, the water will be off on Tuesday between nine and twelve while we fix a pipe.",
    500L to "The museum opens at ten. Children get in free on Sundays, and the dinosaur hall is on the second floor.",
    640L to "Grandma's soup: onions first, then carrots, then everything else. Never rush the onions.",
    820L to "A short poem about rain, and the sound it makes on an old tin roof at night.",
)

private enum class BookPart { PASTE, DEMO, TAP, CLOSE }

/** How a step moves on. TARGET: a tap on the pointed thing ([TutorialStep.area]); elsewhere the hand only taps again, bigger.
 * ANYWHERE: any tap. OUTSIDE: the pass area works for real, a tap outside it moves on. CLOSE: the X or any tap outside the rows
 * ([TutorialStep.area]); a tap in the rows only makes the hand on the X tap again. CAVE: step 1's own two cassette taps.
 * LOCKIN: only locking a voice in moves on; a tap outside the list asks whether to go on with this voice.
 * ANYWHERE ignores a tap on its [TutorialStep.area]; a tap in a pass area works for real and does not move on. */
enum class Move { TARGET, ANYWHERE, OUTSIDE, CLOSE, CAVE, LOCKIN }

/** The screen a step plays on. Entering a step closes whatever does not belong to its scene, so Back works like moving on. */
enum class Scene { HOME, SETTINGS, BOOK, HISTORY }

/** Caption style in the normal app font (upper and lower case): large, left-aligned, roomy lines, good contrast in light and dark. */
internal fun captionText(ctx: Context, v: TextView = TextView(ctx)): TextView = v.apply {
    val night = Theme.isNight(ctx)
    val d = ctx.resources.displayMetrics.density
    setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f)
    setTextColor(if (night) 0xFFECF0F8.toInt() else 0xFF322016.toInt())
    gravity = Gravity.START
    setLineSpacing(0f, 1.35f)
    background = Loz(if (night) 0xF2262B39.toInt() else 0xF5FAEEDA.toInt(), if (night) 0xFF72C7BA.toInt() else 0xFFB06C42.toInt(), 14f * d, 2f * d)
    setPadding((18 * d).roundToInt(), (12 * d).roundToInt(), (18 * d).roundToInt(), (12 * d).roundToInt())
}

/** An ending slide's text. The letters are left alone (nothing is drawn over or behind them); a small bar underneath hops
 * from word to word as they are said. */
private class HopText(ctx: Context) : TextView(ctx) {
    private val d = resources.displayMetrics.density
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = WORD_BG }
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = d; color = WORD_INK }
    private var at = 0f // the bar's middle, as last drawn
    private var from = 0f
    private var fromLine = -1
    private var drawnLine = -1
    private var hopAt = 0L

    /** The word being said (its chars in the text); null = no bar. */
    var word: IntRange? = null
        set(v) {
            if (v == field) return
            field = v
            from = at
            fromLine = if (v == null) -1 else drawnLine
            if (v == null) drawnLine = -1
            hopAt = SystemClock.uptimeMillis()
            invalidate()
        }

    override fun onDraw(c: Canvas) {
        super.onDraw(c)
        val w = word ?: return
        val l = layout ?: return
        val line = l.getLineForOffset(w.first)
        val left = l.getPrimaryHorizontal(w.first)
        val right = if (l.getLineForOffset(w.last + 1) == line) l.getPrimaryHorizontal(w.last + 1) else l.getLineRight(line)
        val to = totalPaddingLeft + (left + right) / 2f
        // A hop only along a line: crossing to the next line would pass over its letters.
        val t = if (fromLine == line && ValueAnimator.areAnimatorsEnabled()) min(1f, (SystemClock.uptimeMillis() - hopAt) / HOP_MS.toFloat()) else 1f
        at = from + (to - from) * t
        drawnLine = line
        val half = min(right - left, 28f * d) / 2f
        val top = totalPaddingTop + l.getLineBaseline(line) + paint.fontMetrics.descent + 2f * d - 2f * d * sin(Math.PI * t).toFloat()
        for (p in arrayOf(fill, rim)) c.drawRoundRect(at - half, top, at + half, top + 4f * d, 2f * d, 2f * d, p)
        if (t < 1f) postInvalidateOnAnimation()
    }
}

/** A step's caption box, the one place that decides how a line looks and appears. [pixel] (the old lady's page) is the
 * all-caps pixel box, typed with beeps; every other step uses [captionText], shown whole. [note] = the small line under it
 * ("Tap anywhere to continue"), a smaller span after the line; it is spoken and highlighted too. [credits] = the ending's
 * slides: no bubble, centred light text. */
private class CaptionBox(ctx: Context, private val line: String, note: String?, val pixel: Boolean, k: Float, val width: Int, val credits: Boolean = false) {
    private val cell = max(2, (3f * k).toInt())
    private val pix = if (pixel) TypeView(ctx, k, cell).apply { setText(line, (this@CaptionBox.width / cell + 1) / 6) } else null // qualified: a bare "width" here is the still unmeasured TypeView's (0)
    private val plain = if (pixel) null else captionText(ctx, if (credits) HopText(ctx) else TextView(ctx)).apply {
        val t = SpannableString(if (note == null) line else "$line\n$note")
        if (note != null) t.setSpan(RelativeSizeSpan(.7f), line.length + 1, t.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        setText(t, TextView.BufferType.SPANNABLE)
        if (credits) {
            background = null
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            typeface = Typeface.DEFAULT_BOLD
            setShadowLayer(8f, 0f, 2f, 0xF0000000.toInt()) // readable on the day sky too
        }
    }
    private val hide = ForegroundColorSpan(Color.TRANSPARENT) // untyped letters keep their place, so words never jump lines
    val view: View = pix ?: plain!!
    /** The characters to type, in order. */
    val letters: String = pix?.letters ?: line
    var shown = 0
        set(v) {
            field = v
            pix?.let { it.shown = v; it.invalidate() }
            (plain?.text as? Spannable)?.let { if (v < line.length) it.setSpan(hide, v, line.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) else it.removeSpan(hide) }
        }

    private val words = Regex("\\S+").findAll(spoken(line, note)).map { it.range }.toList()
    private val mark = BackgroundColorSpan(WORD_BG)
    private val ink = ForegroundColorSpan(WORD_INK)
    private var lit = -1 // the highlighted word, -1 = none
        set(v) {
            if (v == field) return
            field = v
            pix?.let { it.lit = v; it.invalidate() }
            if (plain is HopText) { plain.word = words.getOrNull(v); return }
            (plain?.text as? Spannable)?.let { s ->
                s.removeSpan(mark); s.removeSpan(ink)
                words.getOrNull(v)?.let {
                    s.setSpan(mark, it.first, it.last + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    s.setSpan(ink, it.first, it.last + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
            }
        }

    init {
        view.contentDescription = if (note == null) line else "$line. $note"
        shown = 0
    }

    fun unmark() { lit = -1 }

    /** Text size of the normal-font box (the pixel box keeps its own). */
    fun size(sp: Float) { plain?.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp) }

    /** Highlights the word [s] is speaking now, by speech time (the Notebook's word timing); the highlight only moves forward. */
    fun follow(s: ReadSession) {
        if (s.done) { lit = -1; return }
        val head = try { s.head?.invoke() } catch (_: Throwable) { null } ?: return
        val at = head - ReadingRenderer.OUT_LAG_MS * 24 // 24 kHz
        var c = s.chunks.firstOrNull() ?: return
        for (x in s.chunks) { if (at >= x.frameStart) c = x else break }
        val inside = words.indices.filter { words[it].first >= c.charStart && words[it].first < c.charEnd }
        if (inside.isEmpty()) return
        fun weight(i: Int) = wordWeight(s.text.substring(words[i].first, min(words[i].last + 1, s.text.length)))
        val frac = (c.speechAt(at).toDouble() / max(1L, c.speech)).coerceIn(0.0, 1.0)
        val total = inside.sumOf { weight(it) }
        var acc = 0
        val word = inside.firstOrNull { acc += weight(it); weight(it) > 0 && acc >= frac * total } ?: inside.last()
        lit = max(lit, word)
    }

    /** Pixel height of the box with the whole line in it. */
    fun height(): Int = pix?.boxHeight() ?: view.run {
        measure(View.MeasureSpec.makeMeasureSpec(this@CaptionBox.width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        measuredHeight
    }
}

/** Soft generated chime:a short sine (E6) with an exponential decay. Silent / vibrate ringer mode = nothing. */
internal class Chime(ctx: Context) {
    private val audio = ctx.getSystemService(AudioManager::class.java)
    private var track: AudioTrack? = null

    fun play() {
        if (audio?.ringerMode != AudioManager.RINGER_MODE_NORMAL) return
        try {
            val rate = 22050; val n = rate * 450 / 1000
            val buf = ShortArray(n) { i -> (sin(2.0 * Math.PI * 1318.5 * i / rate) * 5000 * exp(-i * 9.0 / n) * min(1.0, i / 110.0)).toInt().toShort() }
            release()
            val t = AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
                .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setBufferSizeInBytes(n * 2).setTransferMode(AudioTrack.MODE_STATIC).build()
            track = t
            t.write(buf, 0, n)
            t.play()
        } catch (e: Exception) { Log.w(TAG, "chime unavailable: ${e.javaClass.simpleName}"); release() }
    }

    fun release() { track?.release(); track = null }
}

/** One tutorial step on screen [scene]. [enter] sets the screen up (from any state of that scene, so Back works); [exit] undoes
 * what [enter] changed. [move] = how it moves on (never by itself). [note] = the small line under the caption. [lead] = ms after
 * [enter] before the line starts (skipped with "Remove animations"). [point] = where the hand taps, in overlay coordinates
 * (TARGET / CLOSE: it stays and repeats its tap; otherwise two taps, show only). [area] = TARGET: the hit area (the whole prop,
 * row or button); CLOSE: the rows. [a11y] = what TalkBack says on the transparent target over it (TARGET / CLOSE). */
class TutorialStep(
    val line: String,
    val scene: Scene = Scene.HOME,
    val move: Move = Move.ANYWHERE,
    val note: String? = null,
    val lead: Long = 0L,
    val pixel: Boolean = false, // the old lady's all-caps pixel caption
    val point: (() -> RectF?)? = null,
    val area: (() -> RectF?)? = null,
    val a11y: String? = null,
    val credits: Boolean = false, // an ending slide
    val later: List<String> = emptyList(), // what the guide may say after the user's action here (prepared with the line)
    val enter: () -> Unit = {},
    val exit: () -> Unit = {},
)

private enum class CavePhase { FADE_IN, TAKE, JUMP, WAIT, REWIND, OUT }

/** The interactive tutorial: an overlay on top of the real screens plus the step controller. All calls on the main thread. */
class Tutorial(
    private val act: Activity,
    private val root: FrameLayout,
    private val openSettings: () -> MenuWindow?, // opens Settings on tab 1 unless it already is; returns the window
    private val closeWindows: () -> Unit,
    private val propRect: (Int) -> RectF, // SceneView.propRect: a prop's box in scene units, empty while it is not on screen
    private val openBook: () -> NotebookWindow?, // opens the tutorial's own book (built on demand) unless it already is; returns it
    private val closeBook: (fx: Boolean) -> Unit, // closes it (it leaves the view tree after its close animation); ends its read
    private val openHistory: () -> MenuWindow?, // opens History (tab 0, growing out of the cassette) unless it already is; returns the window
) {
    companion object { // static: survives an activity recreation (rotation)
        private var index = -1 // current step, -1 = not running
        private var muted = false // the Mute button: no guide voice and no beeps (the captions stay)
        private var guideSid = Voices.DEFAULT_SID // the guide's voice: the default until the user locks one in
    }

    private val steps = listOf(
        TutorialStep("It's dangerous to go alone!\nHere, take this.", move = Move.CAVE, lead = CAVE_LEAD_MS, pixel = true, enter = { showCave() }, exit = { hideCave() }),
        // Home tour, right to left: one arrow per prop, shown by enter and removed by exit; a tap on the prop moves on.
        TutorialStep("These are your settings controls.", move = Move.TARGET, point = { propOnScreen(SceneView.BOOMBOX) }, area = { propOnScreen(SceneView.BOOMBOX) },
            a11y = "Settings controls. Double tap to continue", enter = { showArrow(SceneView.BOOMBOX) }, exit = { hideArrow() }),
        TutorialStep("This is your library. Paste anything here, and listen along.", move = Move.TARGET, point = { propOnScreen(SceneView.NOTEBOOK) },
            area = { propOnScreen(SceneView.NOTEBOOK) }, a11y = "Library. Double tap to continue", enter = { showArrow(SceneView.NOTEBOOK) }, exit = { hideArrow() }),
        TutorialStep("This is your history tab.", move = Move.TARGET, point = { propOnScreen(SceneView.CASSETTE) }, area = { propOnScreen(SceneView.CASSETTE) },
            a11y = "History tab. Double tap to continue", enter = { showArrow(SceneView.CASSETTE) }, exit = { hideArrow() }),
        TutorialStep("Let's go ahead and start with the settings.", move = Move.TARGET, point = { propOnScreen(SceneView.BOOMBOX) }, area = { propOnScreen(SceneView.BOOMBOX) },
            a11y = "Settings controls. Double tap to open", enter = { showArrow(SceneView.BOOMBOX) }, exit = { hideArrow() }),
        // Settings tour: the window stays open from here to the History tab step; each enter sets its sections and highlight.
        TutorialStep("You can switch between light and dark mode after the tutorial, on the home screen and here in Settings.", Scene.SETTINGS, Move.ANYWHERE, HINT_ANYWHERE,
            lead = SETTINGS_LEAD_MS, enter = { showPart(MenuWindow.Part.THEME) }, exit = { leavePart() }),
        // The two button rows: the real toggle works (the user's choice stays), but nothing has to be tapped.
        TutorialStep("You can show or hide the light mode and dark mode button on your home screen here.", Scene.SETTINGS, Move.ANYWHERE, HINT_ANYWHERE,
            lead = SETTINGS_LEAD_MS, enter = { showPart(MenuWindow.Part.SHOW_TOGGLE, pass = true) }, exit = { leavePart() }),
        TutorialStep("The info button can stay on your screen, or you can hide it.", Scene.SETTINGS, Move.ANYWHERE, HINT_ANYWHERE,
            lead = SETTINGS_LEAD_MS, enter = { showPart(MenuWindow.Part.SHOW_INFO, pass = true) }, exit = { leavePart() }),
        TutorialStep("If you ever need this again, you'll find it here.", Scene.SETTINGS, Move.ANYWHERE, HINT_ANYWHERE,
            lead = SETTINGS_LEAD_MS, enter = { showPart(MenuWindow.Part.TUTORIAL) }, exit = { leavePart() }),
        TutorialStep("Go ahead and try a few voices, and lock in the one that fits you. You can change it here anytime.", Scene.SETTINGS, Move.LOCKIN,
            lead = SETTINGS_LEAD_MS, later = listOf(spoken(LINE_CONFIRM, CONFIRM_ANSWERS), LINE_LOCKED), enter = { showVoices() }, exit = { leavePart() }),
        TutorialStep("This is your speed. You can pick the one you like after the tutorial.", Scene.SETTINGS, Move.ANYWHERE, HINT_ANYWHERE,
            lead = SETTINGS_LEAD_MS, enter = { showPart(MenuWindow.Part.SPEED) }, exit = { leavePart() }),
        TutorialStep("This is your language section. For now we only support English. More languages will come in due time.", Scene.SETTINGS, Move.ANYWHERE, HINT_ANYWHERE,
            lead = SETTINGS_LEAD_MS, enter = { showPart(MenuWindow.Part.LANGUAGES) }, exit = { leavePart() }),
        // The History tab is only mentioned: its highlight is there to place the caption and to ignore taps on the tab, never drawn.
        TutorialStep("You can also tap here to go to your History. We'll see this tab later.", Scene.SETTINGS, Move.ANYWHERE, HINT_ANYWHERE, lead = SETTINGS_LEAD_MS,
            area = { highlightArea() }, enter = { showPart(MenuWindow.Part.HISTORY_TAB); highlight?.visibility = View.INVISIBLE }, exit = { leavePart() }),
        // Book tour: each enter (re)opens the tutorial's own book and rebuilds the text and highlight it needs (also after a rotation).
        TutorialStep("Now let's open your book. Tap it.", move = Move.TARGET, point = { propOnScreen(SceneView.NOTEBOOK) }, area = { propOnScreen(SceneView.NOTEBOOK) },
            a11y = "Paste section. Double tap to open", enter = { showArrow(SceneView.NOTEBOOK) }, exit = { hideArrow() }),
        TutorialStep("Paste anything you want here.", Scene.BOOK, Move.TARGET,
            point = { onBook { it.pasteRect() } }, area = { onBook { it.pasteRect() } }, a11y = "Paste button. Double tap to continue",
            enter = { showBook(BookPart.PASTE) }, exit = { leaveBook() }),
        TutorialStep("You have two highlights. One shows the word being read. The other shows the row, so it's easier to follow.", Scene.BOOK, Move.ANYWHERE, HINT_ANYWHERE,
            enter = { showBook(BookPart.DEMO) }, exit = { leaveBook() }),
        TutorialStep("Tap any row to start listening from there.", Scene.BOOK, Move.OUTSIDE, HINT_OUTSIDE,
            point = { onBook { val r = it.textRect(); val y = r.top + r.height() * .35f; RectF(r.centerX(), y, r.centerX(), y) } },
            later = listOf(spoken(LINE_READ_DONE, HINT_ANYWHERE)), enter = { showBook(BookPart.TAP) }, exit = { leaveBook() }),
        TutorialStep("To close, press the X, or tap anywhere outside the rows.", Scene.BOOK, Move.CLOSE,
            point = { onBook { it.closeRect() } }, area = { onBook { it.textRect() } }, a11y = "Close the book. Double tap to continue",
            enter = { showBook(BookPart.CLOSE) }, exit = { leaveBook() }),
        // Entering this closes the book with its normal animation, and the line waits for it.
        TutorialStep("Now let's see your History. Tap the cassette.", Scene.HOME, Move.TARGET, point = { propOnScreen(SceneView.CASSETTE) },
            area = { propOnScreen(SceneView.CASSETTE) }, a11y = "History tab. Double tap to open", enter = { showArrow(SceneView.CASSETTE) }, exit = { hideArrow() }),
        // History tour: History grows out of the cassette with made-up entries; each enter (re)opens it if needed (also after a
        // rotation) on the Reading sub-tab. Only the list takes touches, to scroll; with samples it never copies or unlocks.
        TutorialStep("These are your past captions.", Scene.HISTORY, Move.OUTSIDE, HINT_LIST,
            enter = { showHistory(MenuWindow.HistPart.TOP, pass = true) }, exit = { leaveHistory() }),
        TutorialStep(LINE_LOCK_HINT, Scene.HISTORY, Move.OUTSIDE, HINT_LIST,
            enter = { showHistory(MenuWindow.HistPart.LOCK, pass = true) }, exit = { leaveHistory() }),
        TutorialStep("Everything in History is deleted after 24 hours, and it stays on your phone at all times.", Scene.HISTORY, Move.ANYWHERE, HINT_ANYWHERE,
            enter = { showHistory(MenuWindow.HistPart.TOP, mark = false) }, exit = { leaveHistory() }),
        TutorialStep("You can switch between reading and dictation. Dictation is coming soon.", Scene.HISTORY, Move.ANYWHERE, HINT_ANYWHERE,
            enter = { showHistory(MenuWindow.HistPart.SUB_TABS) }, exit = { leaveHistory() }),
        // The ending, credits style on the home screen.
        TutorialStep("Your own library, on your own device.", Scene.HOME, Move.ANYWHERE, credits = true),
        TutorialStep("Keep your data yours.", Scene.HOME, Move.ANYWHERE, credits = true),
        TutorialStep("Thank you for using my app.", Scene.HOME, Move.ANYWHERE, credits = true),
    )

    private val ui = Handler(Looper.getMainLooper())
    private var overlay: Overlay? = null
    private var backCb: OnBackInvokedCallback? = null
    private var visible = false // between onStart and onStop
    private var entered = false // the current step's enter has run and its exit has not
    private var enteredAt = 0L
    private var blip: Blip? = null
    private var req = 0 // speech request of the current line, 0 = none
    private var session: ReadSession? = null
    private var shownAt = 0L // when the current step's caption appeared, 0 = not yet (taps are ignored until TAP_GUARD_MS after it)
    private var cave: Cave? = null // step 1's framed page with the old lady, inside the overlay
    private var arrow: Arrow? = null // the home tour step's arrow, inside the overlay
    private var menu: MenuWindow? = null // the Settings window during the Settings tour
    private var highlight: Highlight? = null // the Settings tour's dim-with-a-hole, inside the overlay
    private var highlightGoneAt = 0L // a highlight replaced by the next step's does not fade in again
    /** Per step: the area (overlay coordinates) where a touch down goes through to the screen underneath; null = none. */
    private var passArea: (() -> List<RectF>)? = null
    private var hushed = false // a voice preview started during this step: the guide's voice stays quiet until Unmute is pressed
    private var after: Pair<String, String?>? = null // the line and note that replaced the step's after the user's action
    private var locked = false // the voice was locked in: move on when the guide has said so
    private var asking = false // voice step: "continue with this voice?" is up, with Yes and No
    private var gapFrom = 0L // when the old voice stopped, until the new voice is first heard (logged)
    private var book: NotebookWindow? = null // the tutorial's own book during the book tour
    private var bookLead = 0L // extra lead of the current step: the book had to open first
    private var bookGen = 0 // bumps on every book step enter / exit, so a late text layout does not act on another step
    private var windowLead = 0L // extra lead of the current step: History had to open (or close) first
    private var pointer: Pointer? = null // the tapping hand, inside the overlay
    private var pointed = false // the current step's hand has been shown (a replay does not repeat it)
    private var begun = false // the current line's speech / typing has started

    val running: Boolean get() = overlay != null

    fun start() {
        if (running) return
        index = 0
        guideSid = Voices.DEFAULT_SID
        gapFrom = 0L
        attach()
        startPreparing()
    }

    /** The guide voice renders every spoken line in the background (also when muted), so a line plays whole and without gaps.
     * The order is the order the user reaches them: from step [from] on, each step's line, then what may be said after an action
     * there. The book's prepared starts go after the first NEXT_STEPS steps' lines, but before any line that comes after the
     * row-tap step (a row is heard first). [rowsFirst] false = a row was tapped: the lines go first again.
     * The old lady's line is never spoken. */
    private fun startPreparing(from: Int = index, rowsFirst: Boolean = true) {
        if (!running || index !in steps.indices) return
        fun linesOf(l: List<TutorialStep>) = l.filter { !it.pixel }.flatMap { listOf(spoken(it.line, it.note)) + it.later }.distinct()
        val ahead = steps.drop(from) + steps.take(from)
        val tap = steps.indexOfFirst { it.scene == Scene.BOOK && it.move == Move.OUTSIDE }
        val first = if (rowsFirst && tap >= from) minOf(NEXT_STEPS, tap - from + 1) else NEXT_STEPS
        try {
            TtsService.prepareGuide(act, linesOf(ahead), guideSid, GUIDE_SPEED, next = linesOf(ahead.take(first)).size)
        } catch (e: Exception) {
            Log.w(TAG, "tutorial prepare unavailable: ${e.javaClass.simpleName}")
        }
    }

    /** Call once from onCreate: a recreated activity resumes at the same step, a fresh one forgets it. */
    fun restore(recreated: Boolean) {
        if (!recreated) index = -1
        else if (index in steps.indices) attach()
    }

    fun onStart() {
        visible = true
        if (!running) return
        startPreparing() // skips the lines that are ready
        if (entered) playLine()
    }

    fun onStop() {
        visible = false
        TtsService.stopPreparing() // the clips already made stay for onStart
        stopLine()
        menu?.stopPreview() // a voice sample the user started stops too
        book?.endTourRead() // so does the book tour's sample read, also one still being prepared
        cave?.settle() // a half-run cave transition restarts at its rest phase when the app comes back
    }

    /** The activity is going away; the step index is kept for [restore]. The prepared guide audio is freed only when the
     * activity is finishing (not on a rotation). */
    fun destroy() {
        stopLine()
        leaveStep()
        menu = null
        book = null // dies with this activity's view tree; a recreated activity's step enter builds a new one
        removeOverlay()
        if (act.isFinishing) TtsService.freeGuide()
    }

    /** Skip button and Back: stop everything and leave a normal home screen. */
    fun skip() {
        if (!running) return
        TtsService.freeGuide()
        stopLine()
        menu?.resetParts() // only what the tutorial opened or scrolled; a voice or speed the user picked stays
        leaveStep()
        menu = null
        book = null
        closeWindows() // also closes the tutorial's book (and ends its read)
        removeOverlay()
        index = -1
    }

    private fun next() {
        if (!entered) return
        stopLine()
        leaveStep()
        if (index + 1 < steps.size) {
            index++
            enterStep()
        } else {
            TtsService.freeGuide()
            removeOverlay()
            index = -1
        }
    }

    private fun back() {
        if (!entered || index == 0) return
        stopLine()
        leaveStep()
        gapFrom = 0L
        index--
        enterStep()
    }

    /** Mute: the voice stops at once, the caption stays, beeps stop. Unmute: the line plays again (the old lady's is never spoken). */
    private fun toggleMute() {
        muted = !muted
        overlay?.paintButtons()
        if (!entered) return
        if (muted) {
            overlay?.caption?.unmark()
            if (req != 0) TtsService.cancelSample(req)
            req = 0
            session = null
            blip?.release()
            blip = null
            if (begun && !steps[index].pixel) lineOverIn(readingMs(said()) + HAND_AFTER_VOICE_MS)
        } else {
            hushed = false
            if (steps[index].pixel || !begun) return // not begun: begin speaks it
            menu?.stopPreview() // the replayed line never talks over a voice preview
            book?.endTourRead() // nor over the book tour's sample read
            speakLine()
        }
    }

    /** A tap (down and up within touch slop, not on the button strip) at overlay point ([x], [y]). */
    private fun tapAt(x: Float, y: Float) {
        if (!canTap()) return
        val step = steps[index]
        when (step.move) {
            Move.CAVE -> cave?.tap(x, y)
            Move.TARGET -> { val a = step.area?.invoke(); if (a == null || a.contains(x, y)) next() else pointer?.poke() }
            Move.CLOSE -> { val rows = step.area?.invoke(); if (rows != null && rows.contains(x, y)) pointer?.poke() else next() }
            Move.ANYWHERE -> if (step.area?.invoke()?.contains(x, y) != true) next()
            // A tap inside the pass area never gets here (the caption does). The box's drawn border still counts as the box.
            Move.OUTSIDE -> if (highlightArea()?.contains(x, y) != true || highlight?.hole()?.contains(x, y) == true) next()
            Move.LOCKIN -> if (highlightArea()?.contains(x, y) != true) ask()
        }
    }

    /** Voice step, a tap outside the list: the guide asks before anything moves. */
    private fun ask() {
        if (asking || locked) return
        asking = true
        menu?.stopPreview() // the question never talks over a sample; the tried voice stays offered
        say(LINE_CONFIRM)
    }

    /** Yes: the voice just tried is locked in (else the one in use is kept) and the tutorial moves on. No: back to picking. */
    private fun answer(yes: Boolean) {
        if (!asking || !canTap()) return
        asking = false
        if (yes) { menu?.lockOffered(); return }
        after = null
        hushed = true // the step's line is shown again, not said again
        playLine()
    }

    /** Taps count once the step is open, its caption is shown, and TAP_GUARD_MS has passed since. */
    private fun canTap(): Boolean = entered && shownAt != 0L && SystemClock.uptimeMillis() - shownAt >= TAP_GUARD_MS

    /** TalkBack's double tap on the transparent target or on a clickable caption. */
    private fun a11yMoveOn() {
        if (entered && shownAt != 0L) { if (steps[index].move == Move.LOCKIN) ask() else next() }
    }

    /** TARGET: the hit area; CLOSE: the X. Where the transparent TalkBack target goes; null = none. */
    private fun tapRect(step: TutorialStep): RectF? = when (step.move) {
        Move.TARGET -> step.area?.invoke()
        Move.CLOSE -> step.point?.invoke()
        else -> null
    }?.takeIf { !it.isEmpty }

    /** The caption is TalkBack's way on: ANYWHERE and OUTSIDE, or a TARGET / CLOSE whose target cannot be found. */
    private fun captionMoves(): Boolean {
        val step = steps.getOrNull(index) ?: return false
        if (!entered) return false
        return when (step.move) {
            Move.ANYWHERE, Move.OUTSIDE -> true
            Move.TARGET, Move.CLOSE -> tapRect(step) == null
            Move.LOCKIN -> !asking && !locked
            Move.CAVE -> false
        }
    }

    /** Adds a TalkBack click to [v] (it stays unclickable for touch, so touches still reach the overlay). */
    private fun a11yClick(v: View, can: () -> Boolean, run: () -> Unit) {
        v.accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                if (can()) {
                    info.isClickable = true
                    info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK)
                }
            }

            override fun performAccessibilityAction(host: View, action: Int, args: Bundle?): Boolean {
                if (action == AccessibilityNodeInfo.ACTION_CLICK && can()) { run(); return true }
                return super.performAccessibilityAction(host, action, args)
            }
        }
    }

    /** The highlight's hole with its drawn inset: the whole highlighted row. */
    private fun highlightArea(): RectF? = highlight?.hole()?.let { h ->
        val m = 6f * act.resources.displayMetrics.density
        RectF(h.left - m, h.top - m, h.right + m, h.bottom + m)
    }

    private fun attach() {
        val o = Overlay()
        overlay = o
        o.translationZ = 100f * act.resources.displayMetrics.density // above every window added or rebuilt later
        root.addView(o, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)) // no fade: Back / Mute / Skip are there from the first screen
        if (Build.VERSION.SDK_INT >= 33) { // overlay priority: a window opened by a step must not take Back over
            val cb = OnBackInvokedCallback { skip() }
            backCb = cb
            act.onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_OVERLAY, cb)
        }
    }

    private fun removeOverlay() {
        if (Build.VERSION.SDK_INT >= 33) backCb?.let { act.onBackInvokedDispatcher.unregisterOnBackInvokedCallback(it) }
        backCb = null
        overlay?.let { it.animate().cancel(); root.removeView(it) }
        overlay = null
    }

    private fun enterStep() {
        if (overlay == null || entered) return
        entered = true
        enteredAt = SystemClock.uptimeMillis()
        hushed = false
        pointed = false
        shownAt = 0L
        bookLead = 0L
        windowLead = 0L
        after = null
        locked = false
        asking = false
        val scene = steps[index].scene
        // Close what belongs to another scene, whichever way the user came (a tap or Back).
        if (scene != Scene.BOOK && book != null) {
            shutBook()
            if (scene == Scene.HOME) windowLead = BOOK_CLOSE_LEAD_MS // the caption waits for the book's close animation
        }
        if (menu != null && (scene == Scene.HOME || scene == Scene.BOOK)) {
            if (historyShown()) windowLead = HISTORY_CLOSE_LEAD_MS // the line waits for History's fade
            menu?.resetParts()
            menu = null
            closeWindows()
        }
        overlay?.paintButtons()
        steps[index].enter() // the screen is already open unless the user came with Back: the user opens it, on the step before
        startPreparing() // the lines from here on go first
        playLine()
    }

    private fun leaveStep() {
        if (!entered) return
        entered = false
        hidePointer()
        steps[index].exit()
    }

    /** What the guide says now: the step's line and note, or what replaced them after the user's action. */
    private fun said(): String {
        if (asking) return spoken(LINE_CONFIRM, CONFIRM_ANSWERS)
        val step = steps[index]
        return after?.let { spoken(it.first, it.second) } ?: spoken(step.line, step.note)
    }

    /** The caption changes after the user's action in this step, and is spoken. No hand for it. */
    private fun say(line: String, note: String? = null) {
        if (!entered || after?.first == line) return
        after = line to note
        hushed = false
        pointed = true
        hidePointer()
        enteredAt = 0L // no lead: the line starts now
        bookLead = 0L
        windowLead = 0L
        playLine()
    }

    private fun showPointer(v: Pointer) {
        val o = overlay ?: return
        hidePointer()
        pointer = v
        o.addView(v) // on top; it takes no touches
    }

    private fun hidePointer() {
        val v = pointer ?: return
        pointer = null
        (v.parent as? ViewGroup)?.removeView(v)
    }

    /** A prop's box in overlay coordinates (the same mapping as the arrow), null while it is not on screen. */
    private fun propOnScreen(which: Int): RectF? {
        val o = overlay ?: return null
        val r = propRect(which)
        if (r.isEmpty || o.width == 0) return null
        val k = max(o.width / SceneView.W, o.height / SceneView.H)
        val ox = (o.width - SceneView.W * k) / 2f
        val oy = o.height - SceneView.H * k
        return RectF(ox + r.left * k, oy + r.top * k, ox + r.right * k, oy + r.bottom * k)
    }

    /** A spot [fx] of the way across the highlighted item, at its middle height. */
    private fun onHighlight(fx: Float): RectF? = highlight?.hole()?.let { val x = it.left + fx * it.width(); RectF(x, it.centerY(), x, it.centerY()) }

    private fun onBook(r: (NotebookWindow) -> RectF): RectF? = book?.takeIf { it.ready() }?.let { inOverlay(it, r(it)) }

    private fun windowShown(tab: Int): Boolean = menu?.let { it.isAttachedToWindow && it.visibility == View.VISIBLE && it.tab() == tab } == true

    // Step 1: the framed page goes in under the caption and the button strip (so Back / Mute / Skip stay on top and working).
    private fun showCave() {
        val o = overlay ?: return
        hideCave()
        val v = Cave()
        cave = v
        o.addView(v, 0)
        v.start()
    }

    /** Cancels the page's animators and removes it: no dim cover is left behind, whatever phase it was in. */
    private fun hideCave() {
        val v = cave ?: return
        cave = null
        v.release()
        overlay?.caption?.view?.alpha = 1f // the page's fade-out may have been cut off (Skip, close)
        (v.parent as? ViewGroup)?.removeView(v)
    }

    // Settings tour: opens Settings (only if it is not already open on tab 1), sets the part's sections and scroll, and puts the
    // highlight in under the caption and the button strip. [pass] = touches inside the hole (and [extra], a second hole that
    // can appear later) reach the window.
    private fun showPart(part: MenuWindow.Part, pass: Boolean = false, extra: () -> RectF? = { null }) {
        val o = overlay ?: return
        val w = openSettings() ?: return
        menu = w
        w.onPreview = { hushGuide() } // the voice step sets its own
        val targets = w.showPart(part)
        val v = putHighlight(o, Highlight(targets, extra = extra))
        passArea = if (pass) ({ listOfNotNull(v.hole(), extra()) }) else null
    }

    // Voices: the user samples and locks one in, which moves the tutorial on. The bottom Lock in strip is a second hole.
    private fun showVoices() {
        showPart(MenuWindow.Part.VOICES, pass = true) {
            menu?.lockOffer()?.takeIf { it.isShown }?.let { inOverlay(it, RectF(0f, 0f, it.width.toFloat(), it.height.toFloat())) }
        }
        val pick = passArea
        passArea = { if (asking) emptyList() else pick?.invoke().orEmpty() } // while the question is up only Yes and No answer
        menu?.offerCurrent = true // the voice already in use can be locked in too
        menu?.onLockIn = { sid -> lockedIn(sid) }
        // Lock in follows a preview within seconds, and the next line is needed right after it: it is started in the voice
        // being tried. Only that one line, so trying another voice never waits long.
        menu?.onPreview = { sid ->
            hushGuide()
            val next = steps[index + 1]
            TtsService.prepareGuide(act, listOf(spoken(next.line, next.note)), sid, GUIDE_SPEED)
        }
    }

    /** The guide says so in the old voice (prepared already) while the next lines are prepared in the new one. */
    private fun lockedIn(sid: Int) {
        if (!entered || locked) return
        locked = true
        passArea = null
        menu?.stopPreview() // the sample stops; the lock-in animation stays
        ui.removeCallbacks(lineOver)
        say(LINE_LOCKED) // starts now, with the old voice
        guideSid = sid
        startPreparing(index + 1)
        TtsService.prepareStart(act, TOUR_TEXT, chars = 250) // the story's first sentences, long before the book opens: the rows reuse them
    }

    /** Replaces the highlight with [v], under the caption and the button strip; fades in unless it follows the previous step's. */
    private fun putHighlight(o: Overlay, v: Highlight): Highlight {
        hideHighlight()
        highlight = v
        o.addView(v, 0)
        if (ValueAnimator.areAnimatorsEnabled() && SystemClock.uptimeMillis() - highlightGoneAt > 100L) { // not when it follows the previous step's
            v.alpha = 0f
            v.animate().alpha(1f).setDuration(HIGHLIGHT_IN_MS).start()
        }
        return v
    }

    // Book tour: opens the tutorial's own book (never the user's) if needed, sets its text (empty for Paste, the built-in sample
    // after), the silent timer highlights (DEMO) or a still page, the highlight, and for TAP the pass-through to the rows only.
    private fun showBook(part: BookPart) {
        val o = overlay ?: return
        val had = book?.let { it.shown() && it.isAttachedToWindow } == true
        val b = openBook() ?: return
        book = b
        b.rowsOnly = true // the X, Paste and Play never react, even inside the rows' pass-through area
        b.textDrop = BOOK_TEXT_DROP
        if (!had) bookLead = BOOK_LEAD_MS // the line waits for the book to open
        val g = ++bookGen
        b.tourText(if (part == BookPart.PASTE) "" else TOUR_TEXT) {
            if (g == bookGen && book === b && part != BookPart.PASTE) {
                b.tourMark() // the story still, one row and word marked
                if (part == BookPart.DEMO || part == BookPart.TAP) {
                    startPreparing() // this step's and the next steps' lines first,
                    b.prepareRows() // then, while the guide talks, the start of every row the user may tap
                }
            }
        }
        // TAP: the rows, and Pause / Play while the read is on.
        val rowsAndPause: () -> List<RectF> = {
            listOfNotNull(inOverlay(b, b.textRect()), if (b.busy()) inOverlay(b, b.playRect()) else null)
        }
        val rects: () -> List<RectF> = when (part) {
            BookPart.PASTE -> ({ listOf(inOverlay(b, b.pasteRect())) })
            BookPart.DEMO -> ({ listOf(inOverlay(b, b.textRect())) })
            BookPart.TAP -> rowsAndPause
            BookPart.CLOSE -> ({ listOfNotNull(inOverlay(b, b.closeRect()), belowRows(b)) })
        }
        putHighlight(o, Highlight(emptyList(), rects, anchorLast = part == BookPart.CLOSE))
        if (part == BookPart.TAP) {
            b.onRead = {
                hushGuide() // a tap on a word: the guide stops first
                startPreparing(rowsFirst = false)
                pointed = true
                hidePointer()
                ui.removeCallbacks(readWatch)
                ui.postDelayed(readWatch, 100L)
            }
            passArea = { if (b.ready()) rowsAndPause() else emptyList() } // the X and Paste stay blocked
        }
    }

    // The user's read has been said to its end: "Let's continue".
    private val readWatch = object : Runnable {
        override fun run() {
            val b = book ?: return
            if (!b.readFinished()) { ui.postDelayed(this, 100L); return }
            passArea = null
            say(LINE_READ_DONE, HINT_ANYWHERE)
        }
    }

    /** Book step exit: highlight and pass-through gone, the sample read (also one still being prepared) ended. The book stays open. */
    private fun leaveBook() {
        bookGen++
        ui.removeCallbacks(readWatch)
        passArea = null
        hideHighlight()
        book?.let { it.onRead = null; it.endTourRead() }
    }

    /** Leaving the book tour: the book closes and leaves the view tree after its close animation. */
    private fun shutBook() {
        book = null
        closeBook(true) // with the paper plane / shooting star
    }

    /** [r] in the book's coordinates -> the overlay's (both fill the root, so normally unchanged). */
    private fun inOverlay(v: View, r: RectF): RectF {
        val o = overlay ?: return r
        val a = IntArray(2); val c = IntArray(2)
        v.getLocationInWindow(a); o.getLocationInWindow(c)
        r.offset((a[0] - c[0]).toFloat(), (a[1] - c[1]).toFloat())
        return r
    }

    /** The area below the rows, down to the button strip (a tap there closes a normal book), in overlay coordinates. */
    private fun belowRows(b: NotebookWindow): RectF? {
        val o = overlay ?: return null
        val m = 10f * act.resources.displayMetrics.density
        val top = inOverlay(b, RectF(0f, b.rowsBottom(), 0f, b.rowsBottom())).top + m
        val bottom = o.stripY - m
        return if (bottom > top + m) RectF(m, top, o.width - m, bottom) else null
    }

    // History tour: opens History out of the cassette (only if it is not already open on tab 0), Reading sub-tab, the list scroll and
    // the highlight. It shows sample entries, so there is no unlock() and no copy: no fingerprint / PIN prompt, and the user's
    // History is not added to, changed or cleared. [pass] = the list scrolls under the finger. [mark] = highlight.
    private fun showHistory(part: MenuWindow.HistPart, pass: Boolean = false, mark: Boolean = true) {
        val o = overlay ?: return
        val had = historyShown()
        val w = openHistory() ?: return
        menu = w
        if (!had) windowLead = HISTORY_OPEN_LEAD_MS // the line starts once the grow has finished
        val now = System.currentTimeMillis()
        w.showSamples(SAMPLE_HISTORY.mapIndexed { i, (ago, text) -> HistoryStore.Entry(-1L - i, HistoryStore.READING, now - ago * 60_000L, text) })
        passArea = if (pass) ({ listOf(inOverlay(w.histView(), RectF(0f, 0f, w.histView().width.toFloat(), w.histView().height.toFloat()))) }) else null
        val targets = w.showHistPart(part)
        if (targets.isEmpty() || !mark) hideHighlight() else putHighlight(o, Highlight(targets))
    }

    /** History tour step exit: highlight gone. The window stays open for the next History step. */
    private fun leaveHistory() {
        passArea = null
        hideHighlight()
    }

    private fun historyShown(): Boolean = windowShown(0)

    /** Step exit in the Settings tour: highlight and pass-through gone, a playing voice sample stopped. */
    private fun leavePart() {
        passArea = null
        hideHighlight()
        menu?.let { it.onPreview = null; it.onLockIn = null; it.offerCurrent = false; it.stopPreview(); it.dropOffer() }
    }

    private fun hideHighlight() {
        val v = highlight ?: return
        highlight = null
        highlightGoneAt = SystemClock.uptimeMillis()
        v.animate().cancel()
        (v.parent as? ViewGroup)?.removeView(v)
    }

    /** A voice preview is starting: the guide stops talking and does not start later in this step (the caption stays). */
    private fun hushGuide() {
        if (!entered) return
        hushed = true
        ui.removeCallbacks(lineOver)
        overlay?.caption?.unmark()
        if (req != 0) TtsService.cancelSample(req)
        req = 0
        session = null
    }

    // Home tour: the arrow goes in under the caption and the button strip; it takes no touches.
    private fun showArrow(which: Int) {
        val o = overlay ?: return
        hideArrow()
        val v = Arrow(which)
        arrow = v
        o.addView(v, 0)
        if (ValueAnimator.areAnimatorsEnabled()) { // "Remove animations": just there, no fade
            v.alpha = 0f
            v.translationY = -16f * act.resources.displayMetrics.density
            v.animate().alpha(1f).translationY(0f).setDuration(ARROW_IN_MS).setInterpolator(DecelerateInterpolator(2f)).start()
        }
    }

    /** Quick fade out, then removed (at once with "Remove animations" or when the overlay is already gone). The Mute
     * button never calls this or [showArrow] (it only replays the voice), so there is never a second arrow. */
    private fun hideArrow() {
        val v = arrow ?: return
        arrow = null
        v.animate().cancel()
        if (ValueAnimator.areAnimatorsEnabled() && v.isAttachedToWindow) {
            v.animate().alpha(0f).translationY(0f).setDuration(ARROW_OUT_MS).setInterpolator(AccelerateInterpolator())
                .withEndAction { (v.parent as? ViewGroup)?.removeView(v) }.start()
        } else (v.parent as? ViewGroup)?.removeView(v)
    }

    /** (Re)starts the current line. Does not run the step's enter. */
    private fun playLine() {
        stopLine()
        val o = overlay ?: return
        val step = steps[index]
        val caption = o.showCaption(step)
        if (!visible) return // onStart plays it
        val wait = if (ValueAnimator.areAnimatorsEnabled()) enteredAt + step.lead + bookLead + windowLead - SystemClock.uptimeMillis() else 0L
        if (wait > 0L) { // the step's own entrance first; the caption box appears with the line
            caption.view.visibility = View.INVISIBLE
            ui.postDelayed(begin, wait)
        } else begin.run()
    }

    // The caption appears and the voice speaks (or the old lady's line is typed); the hand comes after the voice. Only a
    // locked-in voice moves on by itself.
    private val begin = Runnable {
        val caption = overlay?.caption ?: return@Runnable
        caption.view.visibility = View.VISIBLE
        if (caption.credits && ValueAnimator.areAnimatorsEnabled()) {
            caption.view.alpha = 0f
            caption.view.animate().alpha(1f).setDuration(900L).start()
        }
        begun = true
        shownAt = SystemClock.uptimeMillis()
        overlay?.placeTap()
        speakLine()
        // The old lady types, unless "Remove animations" is on or her line was already typed (the app came back). Everything else: whole.
        if (caption.pixel && ValueAnimator.areAnimatorsEnabled() && cave?.typedDone != true) ui.postDelayed(type, TYPE_START_MS)
        else {
            caption.shown = caption.letters.length
            if (caption.pixel) cave?.typed()
        }
    }

    /** Speaks the current line with the guide voice (whole, from the prepared clips), unless muted or hushed. Never the old lady. */
    private fun speakLine() {
        val step = steps.getOrNull(index) ?: return
        if (req != 0) TtsService.cancelSample(req)
        req = 0
        session = null
        overlay?.caption?.unmark()
        if (step.pixel || !visible) return
        val text = said()
        req = if (muted || hushed) 0 else try {
            TtsService.speakGuide(act, text, guideSid, GUIDE_SPEED)
        } catch (e: Exception) {
            Log.w(TAG, "tutorial speech unavailable: ${e.javaClass.simpleName}"); 0
        }
        ui.removeCallbacks(tick)
        if (req != 0) ui.postDelayed(tick, 50L)
        lineOverIn(if (req != 0) VOICE_WAIT_MS else readingMs(text) + HAND_AFTER_VOICE_MS)
    }

    private fun lineOverIn(ms: Long) {
        ui.removeCallbacks(lineOver)
        ui.postDelayed(lineOver, ms)
    }

    // The line is over (the voice finished, or there was time to read it): a locked-in voice moves on; else the hand comes.
    private val lineOver = Runnable {
        val step = steps.getOrNull(index) ?: return@Runnable
        if (!entered) return@Runnable
        if (locked) {
            gapFrom = SystemClock.uptimeMillis()
            next()
            return@Runnable
        }
        val point = step.point ?: return@Runnable
        if (pointed) return@Runnable
        pointed = true
        val stay = step.move == Move.TARGET || step.move == Move.CLOSE // waits for the user's tap: the hand stays and repeats
        showPointer(Pointer(point, taps = if (stay) 0 else 2, wait = 0L, loop = stay, onTap = null))
    }

    /** Stops typing, timers and speech, including speech that was asked for and has not started. */
    private fun stopLine() {
        ui.removeCallbacks(begin)
        ui.removeCallbacks(type)
        ui.removeCallbacks(tick)
        ui.removeCallbacks(lineOver)
        if (req != 0) TtsService.cancelSample(req)
        req = 0
        session = null
        begun = false
        shownAt = 0L
        blip?.release()
        blip = null
    }

    /** The old lady's line is typed now, whole (her cassette was taken during the typing). */
    private fun finishTyping() {
        ui.removeCallbacks(type)
        overlay?.caption?.let { it.shown = it.letters.length }
        blip?.release()
        blip = null
        cave?.typed()
    }

    private val type = object : Runnable {
        override fun run() {
            val c = overlay?.caption ?: return
            if (c.shown >= c.letters.length) {
                blip?.release()
                blip = null
                cave?.typed()
                return
            }
            val ch = c.letters[c.shown++]
            if (ch != ' ' && !muted) (blip ?: Blip(act, BEEP_AMP).also { blip = it }).play()
            ui.postDelayed(this, if (ch == ',' || ch == '!') 280L else 55L)
        }
    }

    // Follows the spoken word; stops once the line is done.
    private val tick = object : Runnable {
        override fun run() {
            if (req == 0) return
            if (session == null) session = TtsService.sample?.takeIf { it.req == req }
            val s = session
            if (s != null && (s.started || s.done)) overlay?.caption?.follow(s)
            if (s != null && s.done) {
                lineOverIn(if (!s.started) readingMs(said()) else if (locked) 0L else HAND_AFTER_VOICE_MS)
                return
            }
            if (s != null && s.started) {
                ui.removeCallbacks(lineOver) // the voice is talking: nothing comes before it has finished
                if (gapFrom != 0L && !locked) {
                    Log.i(TAG, "tutorial voice switch gap ms=${SystemClock.uptimeMillis() - gapFrom} sid=$guideSid")
                    gapFrom = 0L
                }
            }
            ui.postDelayed(this, 50L)
        }
    }

    // Swallows every touch that is not on one of its own buttons.
    private inner class Overlay : FrameLayout(act) {
        private val d = resources.displayMetrics.density
        private var insetL = 0
        private var insetT = 0
        private var insetR = 0
        private var insetB = 0
        var caption: CaptionBox? = null
            private set
        var stripY = 0 // top of the button strip, px (set by onLayout)
            private set
        private var answers: LinearLayout? = null // Yes and No under the voice step's question
        private val strip = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL }
        private val muteButton: TextView = button("") { toggleMute() }
        private val backButton: TextView = button("Back") { if (SystemClock.uptimeMillis() - enteredAt >= TAP_GUARD_MS) back() }
        /** TalkBack's target over the pointed thing (TARGET) or the X (CLOSE): focusable, clickable for TalkBack only, invisible. */
        private val tap: View = View(act).apply {
            isClickable = false // touches go on to the overlay's own tap rules
            isFocusable = true
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            visibility = View.GONE
        }
        private val slop = ViewConfiguration.get(act).scaledTouchSlop
        private var downX = 0f
        private var downY = 0f
        private var downOk = false // the current gesture can still be a tap
        // Where the caption was last put, and for what: the size is worked out again only when one of these changes.
        private var placedFor: CaptionBox? = null
        private val placedAnchor = RectF()
        private var captionY = 0
        private var captionH = 0
        private val follow = ViewTreeObserver.OnPreDrawListener { if (caption?.pixel == false) placeCaption(); placeTap(); true } // follows a sliding or scrolling highlight

        init {
            isClickable = true
            val buttons = listOf(backButton, muteButton, button("Skip") { skip() })
            for ((i, b) in buttons.withIndex()) strip.addView(b, // three equal buttons, evenly spaced
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply { if (i > 0) leftMargin = (8 * d).roundToInt() })
            paintButtons()
            a11yClick(tap, { val s = steps.getOrNull(index); s != null && entered && tapRect(s) != null }, { a11yMoveOn() })
            addView(tap)
            addView(strip)
        }

        /** Each label says what a tap will do. */
        fun paintButtons() {
            backButton.isEnabled = index > 0
            backButton.alpha = if (index > 0) 1f else .4f
            muteButton.text = if (muted) "Unmute" else "Mute"
            muteButton.contentDescription = if (muted) "Unmute the guide" else "Mute the guide"
        }

        /** Puts TalkBack's transparent target over the current TARGET's hit area or CLOSE's X (it follows it); hidden otherwise. */
        fun placeTap() {
            val step = steps.getOrNull(index)
            val r = if (step == null || !entered || shownAt == 0L) null else tapRect(step)
            if (r == null) {
                if (tap.visibility != View.GONE) tap.visibility = View.GONE
                return
            }
            tap.contentDescription = step?.a11y ?: "Double tap to continue"
            if (tap.visibility != View.VISIBLE) tap.visibility = View.VISIBLE
            val l = r.left.roundToInt(); val t = r.top.roundToInt()
            val w = max(1, r.width().roundToInt()); val h = max(1, r.height().roundToInt())
            if (tap.left != l || tap.top != t || tap.width != w || tap.height != h) place(tap, l, t, w, h)
        }

        /** A tap is a down and an up within touch slop; a drag never counts, nor a touch that starts on the button strip. */
        override fun onTouchEvent(e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { downX = e.x; downY = e.y; downOk = !on(strip, e) && e.y < stripY }
                MotionEvent.ACTION_MOVE -> if (hypot(e.x - downX, e.y - downY) > slop) downOk = false
                MotionEvent.ACTION_UP -> {
                    val ok = downOk && hypot(e.x - downX, e.y - downY) <= slop
                    downOk = false
                    if (ok) tapAt(e.x, e.y)
                }
                MotionEvent.ACTION_CANCEL -> downOk = false
            }
            return true // every touch that reaches the overlay is its own: nothing underneath reacts
        }

        private fun button(label: String, onTap: () -> Unit): TextView = TextView(act).apply {
            text = label
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
            setAutoSizeTextTypeUniformWithConfiguration(10, 18, 1, TypedValue.COMPLEX_UNIT_SP)
            background = RippleDrawable(ColorStateList.valueOf(0x55FFFFFF), Loz(0xFF08080C.toInt(), Color.WHITE, 12f * d, 2f * d), null)
            setOnClickListener { onTap() }
        }

        /** Step 1's page scale: the scene's k, made smaller when the page would not fit (landscape). */
        fun caveK(): Float {
            val k = max(width / SceneView.W, height / SceneView.H)
            val gap = 8 * d
            val availW = width - insetL - insetR - 2 * gap
            val availH = (if (stripY > 0) stripY else height - insetB) - insetT - 2 * gap
            return max(.1f, minOf(k, availW / 600f, availH / CAVE_WIN_H))
        }

        /** A fresh, empty caption box for [step]; the caller types it. The old lady's box is the width of her art. */
        fun showCaption(step: TutorialStep): CaptionBox {
            caption?.let { removeView(it.view) }
            val c = if (step.pixel) {
                val kk = caveK()
                CaptionBox(act, step.line, null, true, kk, 56 * max(1, (504f * kk / 56f).toInt()))
            } else {
                val k = max(root.width / SceneView.W, root.height / SceneView.H)
                val width = min((600 * k).roundToInt(), root.width - insetL - insetR - (16 * d).roundToInt())
                val (line, note) = after ?: (step.line to step.note)
                CaptionBox(act, line, note, false, k, width, step.credits).also { b -> a11yClick(b.view, { captionMoves() }, { a11yMoveOn() }) }
            }
            addView(c.view)
            caption = c
            answers?.let { removeView(it) }
            answers = if (!asking) null else LinearLayout(act).apply {
                orientation = LinearLayout.HORIZONTAL
                for ((i, b) in listOf(button("Yes") { answer(true) }, button("No") { answer(false) }).withIndex()) addView(b,
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply { if (i > 0) leftMargin = (8 * d).roundToInt() })
            }.also { addView(it) }
            pointer?.bringToFront() // the hand stays above the caption
            return c
        }

        /** The thing the caption must not cover: the highlight (CLOSE: its lower hole), else the arrow and its prop. */
        private fun anchor(): RectF? {
            this@Tutorial.highlight?.let { return it.anchor() }
            val a = arrow ?: return null
            val r = propOnScreen(a.which) ?: return null
            r.top -= (ARROW_GAP + ARROW_HEAD_H + ARROW_SHAFT_H + ARROW_BOB) * max(width / SceneView.W, height / SceneView.H)
            return r
        }

        /** Normal-font caption: just above the anchor (else just below), in the middle of the screen without one. A line that does
         * not fit at full size shrinks, so every word is on screen. */
        private fun placeCaption() {
            val c = caption ?: return
            if (width == 0) return
            val gap = 8 * d
            val top = insetT + gap
            val bottom = stripY - gap
            val a = anchor()
            val key = a ?: RectF()
            val answersH = if (answers == null) 0 else (52 * d).roundToInt()
            val under = if (answersH == 0) 0 else answersH + gap.roundToInt() // the Yes / No row belongs to the caption
            if (c !== placedFor || key != placedAnchor) {
                placedFor = c
                placedAnchor.set(key)
                val pad = 6 * d + gap // the highlight's own inset, then the gap
                val above = if (a == null) bottom - top else a.top - pad - top
                val below = if (a == null) 0f else bottom - (a.bottom + pad)
                fun fits(room: Float): Boolean = CAPTION_SIZES.any { c.size(it); c.height() + under <= room }
                val up = fits(above)
                val down = !up && fits(below)
                if (!up && !down) c.size(CAPTION_MIN_SIZE)
                captionH = c.height()
                val all = captionH + under
                captionY = when {
                    c.credits -> height - SceneView.H * max(width / SceneView.W, height / SceneView.H) * (1f - CREDITS_TOP / SceneView.H)
                    a == null -> (height - all) / 2f
                    up -> a.top - pad - all
                    down -> a.bottom + pad
                    above >= below -> top
                    else -> bottom - all
                }.coerceIn(top, max(top, bottom - all)).roundToInt()
            }
            place(c.view, (width - c.width) / 2, captionY, c.width, captionH)
            answers?.let { place(it, (width - c.width) / 2, captionY + captionH + gap.roundToInt(), c.width, answersH) }
        }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            viewTreeObserver.addOnPreDrawListener(follow)
            requestApplyInsets()
        }

        override fun onDetachedFromWindow() {
            viewTreeObserver.removeOnPreDrawListener(follow)
            super.onDetachedFromWindow()
        }

        /** A touch down inside the step's pass area (and not on the caption or the strip) is not ours: the window underneath
         * gets the whole gesture. Every other touch is swallowed as before. */
        override fun dispatchTouchEvent(e: MotionEvent): Boolean {
            if (e.actionMasked == MotionEvent.ACTION_DOWN) {
                val areas = passArea?.invoke()
                if (areas != null && areas.any { it.contains(e.x, e.y) } && !on(strip, e) && caption?.let { on(it.view, e) } != true) return false
            }
            return super.dispatchTouchEvent(e)
        }

        private fun on(v: View, e: MotionEvent): Boolean =
            v.visibility == View.VISIBLE && e.x >= v.left && e.x < v.right && e.y >= v.top && e.y < v.bottom

        override fun onApplyWindowInsets(insets: WindowInsets): WindowInsets {
            if (Build.VERSION.SDK_INT >= 30) {
                val i = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                insetL = i.left; insetT = i.top; insetR = i.right; insetB = i.bottom
            } else {
                @Suppress("DEPRECATION")
                run {
                    insetL = insets.systemWindowInsetLeft; insetT = insets.systemWindowInsetTop
                    insetR = insets.systemWindowInsetRight; insetB = insets.systemWindowInsetBottom
                }
            }
            placedFor = null
            requestLayout()
            return insets
        }

        // The first step starts once there is a size to build windows and the caption from.
        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            // Qualified: a bare "overlay" here is View.getOverlay().
            if (!entered) post { if (this@Tutorial.overlay === this@Overlay) enterStep() }
        }

        // Same scene mapping as MainActivity (bottom-anchored), then kept clear of the system bars.
        override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
            val w = right - left
            val h = bottom - top
            val k = max(w / SceneView.W, h / SceneView.H)
            val oy = h - SceneView.H * k
            val gap = (8 * d).roundToInt()
            val stripBottom = min((oy + STRIP_BOTTOM * k).roundToInt(), h - insetB - gap)
            val stripTop = min((oy + STRIP_TOP * k).roundToInt(), stripBottom - (48 * d).roundToInt())
            place(strip, insetL + gap, stripTop, w - insetL - insetR - 2 * gap, stripBottom - stripTop)
            stripY = stripTop
            // Step 1: the dim fills the screen; the page sits where the old TutorialWindow did (600 units wide, 250 down), kept on
            // screen above the strip. Her pixel box goes under the art, the art's width.
            val cv = this@Tutorial.cave
            val c = caption
            if (cv != null && c != null && c.pixel) {
                val kk = caveK()
                val px = max(1, (504f * kk / 56f).toInt())
                val boxH = c.height()
                val winW = (600 * kk).roundToInt()
                val winH = (100 * kk + 48 * px + 16 * kk + boxH + 40 * kk).roundToInt()
                val winTop = (oy + 250 * k).roundToInt().coerceIn(insetT + gap, max(insetT + gap, stripTop - gap - winH))
                place(cv, 0, 0, w, h)
                cv.setWindow((w - winW) / 2, winTop, winW, winH, kk, px)
                place(c.view, (w - c.width) / 2, cv.boxTop, c.width, boxH)
            } else placeCaption()
            placeTap()
            // Arrows (the current one and one still fading out) and the hand fill the screen and map it themselves.
            for (i in 0 until childCount) getChildAt(i).let { if (it is Arrow || it is Pointer) place(it, 0, 0, w, h) }
            this@Tutorial.highlight?.let { place(it, 0, 0, w, h) } // reads its targets itself on every draw
        }

        private fun place(v: View, x: Int, y: Int, w: Int, h: Int) {
            v.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY))
            v.layout(x, y, x + w, y + h)
        }
    }

    /**
     * Home tour: a chunky arrow pointing down at one prop ([which] = SceneView.BOOMBOX / NOTEBOOK / CASSETTE), tip a little
     * above it. The prop's box is read on every draw (nothing is drawn while it is empty) and mapped like the scene:
     * k = max(w / 720, h / 1560), bottom-anchored, centred across. Accent fill with a contrasting outline, light and dark sky.
     * A gentle bob after the entrance; static with "Remove animations". Not clickable: touches go to the overlay.
     */
    private inner class Arrow(val which: Int) : View(act) {
        private val d = resources.displayMetrics.density
        private val bornAt = SystemClock.uptimeMillis() + ARROW_IN_MS // the bob starts once the entrance is done
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeJoin = Paint.Join.ROUND }
        private val path = Path()

        init {
            isClickable = false
            isFocusable = false
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO // the caption already says it
        }

        override fun onDraw(c: Canvas) {
            val moving = ValueAnimator.areAnimatorsEnabled()
            val r = propRect(which)
            if (!r.isEmpty && width > 0 && height > 0) {
                val k = max(width / SceneView.W, height / SceneView.H)
                val ox = (width - SceneView.W * k) / 2f
                val oy = height - SceneView.H * k
                val t = SystemClock.uptimeMillis() - bornAt
                val bob = if (moving && t > 0) -ARROW_BOB * (1f - cos(2.0 * Math.PI * t / ARROW_BOB_MS).toFloat()) / 2f else 0f
                val x = ox + r.centerX() * k
                val tip = oy + (r.top - ARROW_GAP + bob) * k
                val hw = ARROW_HEAD_W * k; val hh = ARROW_HEAD_H * k
                val sw = ARROW_SHAFT_W * k; val sh = ARROW_SHAFT_H * k
                path.rewind()
                path.moveTo(x, tip)
                path.lineTo(x - hw, tip - hh)
                path.lineTo(x - sw, tip - hh)
                path.lineTo(x - sw, tip - hh - sh)
                path.lineTo(x + sw, tip - hh - sh)
                path.lineTo(x + sw, tip - hh)
                path.lineTo(x + hw, tip - hh)
                path.close()
                val night = Theme.isNight(act)
                fill.color = if (night) 0xFF72C7BA.toInt() else 0xFFB06C42.toInt() // the caption box's accent
                edge.color = if (night) 0xFFECF0F8.toInt() else 0xFF322016.toInt() // light edge on the dark sky, dark on the light one
                edge.strokeWidth = max(3f * d, 5f * k)
                c.drawPath(path, fill)
                c.drawPath(path, edge)
            }
            // Keeps following the prop (it can still be landing) and bobbing; stops by itself once the view is removed.
            if (moving) postInvalidateOnAnimation() else postInvalidateDelayed(250L)
        }
    }

    /**
     * Settings tour: dims the screen about 45 % except a rounded hole around the union of [targets]' visible rects, with an
     * accent outline. The rects are read on every draw, so the hole follows the page scroll and the voice list slide.
     * Book tour: [rects] (overlay coordinates, read on every draw) add one hole each (e.g. the X and the area below the rows).
     * [extra] is drawn as a hole too but the caption does not move for it (the voice step's Lock in strip).
     * Not clickable: touches go to the overlay (which lets the step's pass area through).
     */
    private inner class Highlight(private val targets: List<View>, private val rects: () -> List<RectF> = { emptyList() }, private val anchorLast: Boolean = false,
        private val extra: () -> RectF? = { null }) : View(act) {
        private val d = resources.displayMetrics.density
        private val dim = Paint().apply { style = Paint.Style.FILL; color = HIGHLIGHT_DIM }
        private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val path = Path()
        private val me = Rect()
        private val r = Rect()
        private val box = RectF()

        init {
            isClickable = false
            isFocusable = false
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO // the caption already says it
        }

        /** Every hole in this view's (= the overlay's) coordinates, unpadded: the targets' union first, then each of [rects]. */
        private fun holes(): List<RectF> {
            val all = ArrayList<RectF>()
            if (!getGlobalVisibleRect(me)) return all
            val out = RectF()
            for (t in targets) if (t.isShown && t.getGlobalVisibleRect(r))
                out.union((r.left - me.left).toFloat(), (r.top - me.top).toFloat(), (r.right - me.left).toFloat(), (r.bottom - me.top).toFloat())
            if (!out.isEmpty) all.add(out)
            for (x in rects()) if (!x.isEmpty) all.add(x)
            return all
        }

        /** The union of every hole; null while none is on screen. */
        fun hole(): RectF? {
            val all = holes()
            if (all.isEmpty()) return null
            val u = RectF(all[0])
            for (i in 1 until all.size) u.union(all[i])
            return u
        }

        /** What the caption sits next to: every hole together, or ([anchorLast]) the last one, leaving the others (the X) free. */
        fun anchor(): RectF? = if (anchorLast) holes().lastOrNull() else hole()

        override fun onDraw(c: Canvas) {
            val hs = holes() + listOfNotNull(extra())
            val rad = 14f * d
            path.rewind()
            path.addRect(0f, 0f, width.toFloat(), height.toFloat(), Path.Direction.CW)
            for (h in hs) {
                box.set(h)
                box.inset(-6f * d, -6f * d)
                path.addRoundRect(box, rad, rad, Path.Direction.CCW) // opposite winding: the hole stays clear
            }
            c.drawPath(path, dim)
            edge.color = if (Theme.isNight(act)) 0xFF72C7BA.toInt() else 0xFFB06C42.toInt() // the caption box's accent, as the arrow
            edge.strokeWidth = 3f * d
            for (h in hs) {
                box.set(h)
                box.inset(-6f * d, -6f * d)
                c.drawRoundRect(box, rad, rad, edge)
            }
            // Keeps following the scroll and the slide; stops by itself once the view is removed.
            if (ValueAnimator.areAnimatorsEnabled()) postInvalidateOnAnimation() else postInvalidateDelayed(100L)
        }
    }

    /**
     * The hand: after [wait] ms it travels to [target] (read on every frame) and taps it, [taps] times. [onTap] runs at the first
     * tap (it opens what was tapped). [loop] = it waits for the user: it stays on the spot and repeats its tap calmly every
     * POINT_LOOP_MS; [poke] makes it tap again at once, bigger (a tap in the wrong place). [label] = a short line beside it in the
     * normal app font ("Tap here"). It takes no touches and its clock runs only while the app is visible. With "Remove
     * animations" it just appears on the spot with a ring, for the same time.
     */
    private inner class Pointer(
        val target: () -> RectF?,
        private val taps: Int,
        private val wait: Long,
        private val loop: Boolean = false,
        private val label: String? = null,
        private val onTap: (() -> Unit)?,
    ) : View(act) {
        private val d = resources.displayMetrics.density
        private val fill = Paint()
        private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 3f * d }
        private val night = Theme.isNight(act)
        private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 18f, resources.displayMetrics)
            color = if (night) 0xFFECF0F8.toInt() else 0xFF322016.toInt() // the caption's ink
        }
        private val box = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = if (night) 0xF2262B39.toInt() else 0xF5FAEEDA.toInt() }
        private val boxEdge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2f * d; color = if (night) 0xFF72C7BA.toInt() else 0xFFB06C42.toInt() }
        private val labelR = RectF()
        private var t = -wait // the hand's own clock: it only runs while the app is visible
        private var lastAt = 0L
        private var missing = 0L // how long the target has not been on screen
        private var tapped = false
        private var pokeAt = -1L // the clock time of the last poke tap, -1 = none
        private val firstTap = POINT_TRAVEL_MS + POINT_PRESS_MS
        private val end = if (loop) Long.MAX_VALUE else firstTap + (taps - 1) * POINT_AGAIN_MS + POINT_RING_MS + 250L

        /** A tap in the wrong place: the hand taps again at once (on arrival if it is still travelling), a little bigger. */
        fun poke() {
            if (t < 0L) t = 0L
            pokeAt = max(t, POINT_TRAVEL_MS)
            invalidate()
        }

        private val frame = object : Runnable {
            override fun run() {
                if (pointer !== this@Pointer) return
                val now = SystemClock.uptimeMillis()
                val dt = min(50L, now - lastAt)
                lastAt = now
                if (visible) {
                    if (t < 0L || target() != null) t += dt else missing += dt
                }
                if (!tapped && (t >= firstTap || missing >= POINT_TARGET_WAIT_MS)) {
                    tapped = true
                    onTap?.invoke() // may replace or remove this hand
                }
                if (pointer !== this@Pointer) return
                invalidate()
                if (t >= end || (onTap != null && missing >= POINT_TARGET_WAIT_MS)) hidePointer() else postOnAnimation(this)
            }
        }

        init {
            isClickable = false
            isFocusable = false
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO // the caption already says where
        }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            lastAt = SystemClock.uptimeMillis()
            postOnAnimation(frame)
        }

        override fun onDraw(c: Canvas) {
            if (t < 0L) return
            val r = target() ?: return
            val moving = ValueAnimator.areAnimatorsEnabled()
            val x = r.centerX(); val y = r.centerY() // the fingertip goes here
            val u = if (moving) (t.toFloat() / POINT_TRAVEL_MS).coerceIn(0f, 1f) else 1f
            val away = 1f - u * u * (3f - 2f * u)
            var press = 0f
            var scale = 1f
            // One tap at clock time [at]: the press dip and the ring after it. [big] = a poke.
            fun drawTap(at: Long, big: Float) {
                if (moving && t >= at && t < at + 2 * POINT_PRESS_MS) { press = sin(Math.PI * (t - at) / (2 * POINT_PRESS_MS)).toFloat(); scale = big }
                val since = t - at - POINT_PRESS_MS
                if (since >= 0L && since < POINT_RING_MS) {
                    val f = if (moving) since.toFloat() / POINT_RING_MS else .4f
                    ring.color = Color.WHITE; ring.alpha = ((1f - f) * 255).toInt()
                    c.drawCircle(x, y, (8f + 26f * f) * d * big, ring)
                    ring.color = 0xFF08080C.toInt(); ring.alpha = ((1f - f) * 170).toInt() // readable on light screens too
                    c.drawCircle(x, y, (8f + 26f * f) * d * big + 3f * d, ring)
                }
                if (big > 1f && t >= at && t < at + 2 * POINT_PRESS_MS + POINT_RING_MS) scale = big // stays bigger through the poke
            }
            if (loop) {
                if (t >= POINT_TRAVEL_MS) drawTap(POINT_TRAVEL_MS + (t - POINT_TRAVEL_MS) / POINT_LOOP_MS * POINT_LOOP_MS, 1f)
            } else for (i in 0 until taps) drawTap(POINT_TRAVEL_MS + i * POINT_AGAIN_MS, 1f)
            if (pokeAt >= 0L) drawTap(pokeAt, POINT_POKE_SCALE)
            val cell = 2.8f * d * scale * (1f - .14f * press)
            val fade = if (!moving) 1f else min(1f, min(t / 150f, (end - t) / 200f)).coerceIn(0f, 1f)
            val left = x + away * 70f * d - 6f * cell // column 6 of the art is the fingertip
            val top = y + away * 110f * d
            for ((row, line) in HAND.withIndex()) for ((col, ch) in line.withIndex()) {
                if (ch == '.') continue
                fill.color = if (ch == 'X') 0xFF08080C.toInt() else Color.WHITE
                fill.alpha = (fade * 255).toInt()
                c.drawRect(left + col * cell, top + row * cell, left + (col + 1) * cell + .5f, top + (row + 1) * cell + .5f, fill)
            }
            val l = label
            if (l != null && u >= 1f) drawLabel(c, l, left, top, cell, x, fade)
        }

        /** [l] in a small caption-style box beside the hand: to its right, or to the left of the fingertip when it would not fit. */
        private fun drawLabel(c: Canvas, l: String, handL: Float, handT: Float, cell: Float, tipX: Float, fade: Float) {
            val padX = 12f * d; val padY = 8f * d; val gap = 6f * d
            val tw = text.measureText(l)
            val fm = text.fontMetrics
            val bw = tw + 2 * padX
            val bh = fm.descent - fm.ascent + 2 * padY
            var bx = handL + 16f * cell + gap
            if (bx + bw > width - gap) bx = tipX - 6f * cell - gap - bw
            bx = bx.coerceIn(gap, max(gap, width - gap - bw))
            val by = (handT + 8f * cell - bh / 2f).coerceIn(gap, max(gap, height - gap - bh))
            labelR.set(bx, by, bx + bw, by + bh)
            val a = (fade * 255).toInt()
            box.alpha = (fade * (if (night) 0xF2 else 0xF5)).toInt() // the box's own alpha, never compounded
            boxEdge.alpha = a
            text.alpha = a
            c.drawRoundRect(labelR, 10f * d, 10f * d, box)
            c.drawRoundRect(labelR, 10f * d, 10f * d, boxEdge)
            c.drawText(l, bx + padX, by + padY - fm.ascent, text)
        }
    }

    /**
     * Step 1: the old lady's framed page (the old TutorialWindow: the info window's look and palette, title "Tutorial", the 56x48
     * art at whole pixels with an edge border, her pixel box under it; no tips, no X) over a dimmed screen. It fades in.
     * Phase 1: a tap on the cassette in her hand (a generous pad; also during the typing) -> the art dims, the highlighted cassette
     * jumps from her hand to the middle of the art, growing. Phase 2: a tap on the cassette -> its reels wind back (SceneView's
     * rewind), the page fades out, the tutorial goes on. A tap elsewhere only makes the hand tap again, bigger. Every move is a
     * ValueAnimator ("Remove animations" lands on the end state); taps during a move are ignored. Touches go to the overlay's tap
     * rules, which call [tap]; TalkBack's double tap calls [performClick] (no touch point: it counts as a tap on the cassette).
     */
    private inner class Cave : View(act) {
        private val d = resources.displayMetrics.density
        private val night = Theme.isNight(act)
        private val art = loadPix(act, if (night) R.drawable.tutorial_night else R.drawable.tutorial_day)
        private val pal = if (night) Sprites.CAS_NIGHT else Sprites.CAS_DAY
        private val cas = sprite(Sprites.CAS_IDLE, pal) // the home screen's cassette, reels included
        private val cb = opaqueBox(cas)
        private val crisp = Paint().apply { isFilterBitmap = false } // nearest neighbour (filtering is on by default since Android 10)
        private val black = Paint().apply { color = Color.BLACK }
        // The info window's palette (PopWindow)
        private val inkC = if (night) 0xFFECF0F8.toInt() else 0xFF322016.toInt()
        private val edgeC = if (night) 0xFF72C7BA.toInt() else 0xFFB06C42.toInt()
        private val panelC = if (night) 0xFF262B39.toInt() else 0xFFFAEEDA.toInt()
        private var frame: Loz? = null
        private val title = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = inkC; typeface = Typeface.DEFAULT_BOLD; textAlign = Paint.Align.CENTER }
        private val border = Paint().apply { style = Paint.Style.STROKE; color = edgeC }
        private val winR = Rect()
        private var kk = 0f // the page's scale (units -> px)
        /** Top of her pixel box, under the art (set by [setWindow]). */
        var boxTop = 0
            private set
        /** Her line has been typed (or shown whole): the hand may come. */
        var typedDone = false
            private set
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
        private val glow = Paint(Paint.ANTI_ALIAS_FLAG)
        private val outline = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = 0xFFFFF2C4.toInt() }
        private val region = Rect()
        private val artR = Rect()
        private val dst = RectF()
        private val casR = RectF() // the cassette's opaque bounds on screen, for the phase 2 tap
        private var s = 1 // screen pixels per art pixel
        private var phase = CavePhase.FADE_IN
        private var dimA = 0f
        private var jump = -1f // 0 = in her hand .. 1 = in the middle; < 0 = not out yet
        private var reel = 0f // reel angle, degrees wound back
        private var anim: ValueAnimator? = null
        private var gen = 0 // bumps on every new move / cancel, so a cancelled animator's end does nothing
        private var tapX = Float.NaN
        private var tapY = Float.NaN

        init {
            isClickable = false // touches go to the overlay's tap rules
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
            a11yClick(this, { (phase == CavePhase.TAKE || phase == CavePhase.WAIT) && shownAt != 0L }, { performClick() })
        }

        /** The page at ([l], [t]) size [w] x [h] px, scale [k], art at [px] screen pixels per art pixel. */
        fun setWindow(l: Int, t: Int, w: Int, h: Int, k: Float, px: Int) {
            winR.set(l, t, l + w, t + h)
            if (k != kk || frame == null) {
                kk = k
                frame = Loz((panelC and 0x00FFFFFF) or 0xE8000000.toInt(), edgeC, 40f * k, 3f * k, true)
                title.textSize = 40f * k
                border.strokeWidth = 3f * k
            }
            s = px
            val aw = 56 * s; val ah = 48 * s
            val al = l + (w - aw) / 2; val at = t + (100 * k).roundToInt()
            artR.set(al, at, al + aw, at + ah)
            region.set(artR) // the cassette jumps to the middle of the art
            boxTop = artR.bottom + (16 * k).roundToInt()
            invalidate()
        }

        /** The cassette in her hand (art 12,23, 12x8), on screen. */
        private fun palm(): RectF = RectF(artR.left + 12f * s, artR.top + 23f * s, artR.left + 24f * s, artR.top + 31f * s)

        private fun handOn(target: () -> RectF?, label: String) {
            if (cave !== this) return
            showPointer(Pointer(target, taps = 0, wait = 0L, loop = true, label = label, onTap = null))
        }

        /** Her line is typed: the hand goes on the cassette in her hand (if it is still there). */
        fun typed() {
            typedDone = true
            if (phase == CavePhase.TAKE && pointer == null) handOn({ palm() }, "Tap here")
        }

        /** A tap from the overlay at ([x], [y]). */
        fun tap(x: Float, y: Float) {
            tapX = x; tapY = y
            performClick()
        }

        private fun move(ms: Long, delay: Long = 0L, step: (Float) -> Unit, done: () -> Unit) {
            val g = ++gen
            anim?.cancel()
            anim = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = ms; startDelay = delay
                addUpdateListener { if (g == gen) { step(it.animatedValue as Float); invalidate() } }
                addListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(a: Animator) { if (g == gen) { anim = null; step(1f); done(); invalidate() } }
                })
                start()
            }
        }

        fun release() {
            gen++
            anim?.cancel()
            anim = null
        }

        fun start() {
            phase = CavePhase.FADE_IN
            dimA = 0f; jump = -1f; reel = 0f; typedDone = false; alpha = 0f
            move(CAVE_FADE_MS, step = { alpha = it }) { settleTake() }
        }

        // Phase 1 at rest: the page fully in, the cassette still in her hand; the hand on it once her line is typed.
        private fun settleTake() {
            release()
            phase = CavePhase.TAKE
            dimA = 0f; jump = -1f; reel = 0f; alpha = 1f
            this@Tutorial.overlay?.caption?.view?.alpha = 1f // bare "overlay" here is View.getOverlay()
            contentDescription = "Tutorial. An old lady holds out a cassette. Double tap to take it."
            if (typedDone) handOn({ palm() }, "Tap here") else if (cave === this) hidePointer()
            invalidate()
        }

        /** onStop: a half-run move restarts at phase 1; a phase at rest stays as it is. */
        fun settle() {
            if (phase != CavePhase.TAKE && phase != CavePhase.WAIT) settleTake()
        }

        private fun take() {
            phase = CavePhase.JUMP // first, so finishTyping's typed() does not bring the palm hand back
            finishTyping()
            hidePointer()
            jump = 0f
            move(800L, step = { jump = it; dimA = CAVE_DIM * min(1f, it / .45f) }) {
                phase = CavePhase.WAIT
                contentDescription = "The cassette. Double tap to rewind it."
                handOn({ RectF(casR) }, "Tap the cassette")
            }
        }

        private fun rewind() {
            hidePointer()
            phase = CavePhase.REWIND
            val span = SceneView.SPIN_END - SceneView.SPIN0
            move((span * 1000).toLong(), step = { reel = SceneView.reelAngle(SceneView.SPIN0 + span * it) }) {
                phase = CavePhase.OUT
                move(450L, delay = 150L, step = { alpha = 1f - it; this@Tutorial.overlay?.caption?.view?.alpha = 1f - it }) { if (cave === this) next() } // next() removes the cave (exit)
            }
        }

        // Also the TalkBack activation: no touch point, so it counts as a tap on the cassette.
        override fun performClick(): Boolean {
            super.performClick()
            val x = tapX; val y = tapY
            tapX = Float.NaN; tapY = Float.NaN
            fun near(r: RectF, pad: Float) = x.isNaN() || (x >= r.left - pad && x <= r.right + pad && y >= r.top - pad && y <= r.bottom + pad)
            when (phase) {
                CavePhase.TAKE -> if (near(palm(), 40f * d)) take() else pointer?.poke()
                CavePhase.WAIT -> if (near(casR, 24f * d)) rewind() else pointer?.poke()
                else -> {} // a move is running: ignored
            }
            return true
        }

        override fun onDraw(c: Canvas) {
            c.drawColor(CAVE_SHADE) // the rest of the screen, dimmed
            frame?.let { it.setBounds(winR); it.draw(c) }
            c.drawText("Tutorial", winR.exactCenterX(), winR.top + 34f * kk - title.ascent(), title)
            c.drawBitmap(art, null, artR, crisp)
            val bw = border.strokeWidth / 2f
            c.drawRect(artR.left - bw, artR.top - bw, artR.right + bw, artR.bottom + bw, border)
            if (dimA > 0f) { black.alpha = (dimA * 255).toInt(); c.drawRect(artR, black) }
            if (jump >= 0f) drawCassette(c)
        }

        private fun drawCassette(c: Canvas) {
            val bw = (cb[2] - cb[0]).toFloat(); val bh = (cb[3] - cb[1]).toFloat()
            // From her palm (the CASSETTE alpha_composite in round54c.py: 12x8 at art (12, 23)) to the middle, on an arc, growing
            val f0 = 12f * s / bw
            val fc = max(1, min(region.width() * .7f / bw, region.height() * .45f / bh).toInt()).toFloat()
            val x0 = artR.left + 18f * s; val y0 = artR.top + 27f * s
            val x1 = region.exactCenterX(); val y1 = region.exactCenterY()
            val u = jump
            val e = u * u * (3 - 2 * u)
            val f = f0 + (fc - f0) * e
            val cx = x0 + (x1 - x0) * e
            val cy = y0 + (y1 - y0) * e - region.height() * .18f * 4f * u * (1 - u)
            var cl = cx - f * (cb[0] + cb[2]) / 2f
            var ct = cy - f * (cb[1] + cb[3]) / 2f
            if (u >= 1f) { cl = Math.round(cl).toFloat(); ct = Math.round(ct).toFloat() } // at rest: whole device pixels
            casR.set(cl + f * cb[0], ct + f * cb[1], cl + f * cb[2], ct + f * cb[3])
            // Highlight: a warm glow behind it and a light outline, both growing in as it leaves her hand; a slow breath while it waits
            val breathe = phase == CavePhase.WAIT && ValueAnimator.areAnimatorsEnabled()
            val hl = min(1f, u * 2f) * (if (breathe) .8f + .2f * sin(SystemClock.uptimeMillis() / 1000f * 3f) else 1f)
            val gr = max(casR.width(), casR.height()) * .85f
            glow.shader = RadialGradient(casR.centerX(), casR.centerY(), gr, intArrayOf(0x88FFE6A0.toInt(), 0x33FFD070, 0x00FFD070), floatArrayOf(0f, .55f, 1f), Shader.TileMode.CLAMP)
            glow.alpha = (hl * 255).toInt()
            c.drawCircle(casR.centerX(), casR.centerY(), gr, glow)
            dst.set(cl, ct, cl + cas.width * f, ct + cas.height * f)
            c.drawBitmap(cas, null, dst, crisp)
            if (phase == CavePhase.REWIND || phase == CavePhase.OUT) SceneView.drawReels(c, pal, reel, cl, ct, f, fill, line)
            val o = 1.5f * f
            outline.strokeWidth = max(2f * d, f)
            outline.alpha = (hl * 230).toInt()
            c.drawRoundRect(casR.left - o, casR.top - o, casR.right + o, casR.bottom + o, 3f * f, 3f * f, outline)
            if (breathe) postInvalidateDelayed(50L)
        }
    }
}
