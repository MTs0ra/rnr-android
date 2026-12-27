// Copyright 2026 MTs0ra, GPL-3.0-or-later
package com.voicemerge.poc

import android.content.Context

/** One Kokoro voice: sid is the speaker id from the model's speaker2id metadata. */
class Voice(val sid: Int, val id: String) {
    val name: String = id.substring(3).replaceFirstChar { it.uppercase() }
    val region: String = if (id.startsWith("b")) "UK" else "US"
    val sub: String = "$id · $region"
}

object Voices {
    private const val ORDER =
        "af_alloy af_aoede af_bella af_heart af_jessica af_kore af_nicole af_nova af_river af_sarah af_sky " +
            "am_adam am_echo am_eric am_fenrir am_liam am_michael am_onyx am_puck am_santa " +
            "bf_alice bf_emma bf_isabella bf_lily bm_daniel bm_fable bm_george bm_lewis"
    const val DEFAULT_SID = 3 // af_heart

    // Ids 0-27 in the model's speaker2id order (checked against the model metadata).
    val all: List<Voice> = ORDER.split(' ').mapIndexed { i, id -> Voice(i, id) }
    fun bySid(sid: Int): Voice = all.getOrNull(sid) ?: all[DEFAULT_SID]
}

object Prefs {
    const val SPEED_MIN = 0.8f
    const val SPEED_STEP = 0.1f
    const val SPEED_STEPS = 12 // 0.8 .. 2.0 in 13 positions
    private fun sp(c: Context) = c.getSharedPreferences("rr", Context.MODE_PRIVATE)

    fun voiceSid(c: Context): Int = sp(c).getInt("voice", Voices.DEFAULT_SID).coerceIn(0, Voices.all.size - 1)
    fun setVoiceSid(c: Context, sid: Int) { TtsService.dropHeads(); sp(c).edit().putInt("voice", sid).apply() }

    /** Build 49: saved theme override, -1 = follow the phone, 0 = light, 1 = dark. Beats the phone setting. */
    fun themeOverride(c: Context): Int = sp(c).getInt("theme", -1)
    fun setThemeOverride(c: Context, v: Int) = sp(c).edit().putInt("theme", v).apply()

    /** Build 51: true once the full boot has started on this install (later cold starts get a Skip button). */
    fun bootSeen(c: Context): Boolean = sp(c).getBoolean("bootSeen", false)
    fun setBootSeen(c: Context) = sp(c).edit().putBoolean("bootSeen", true).apply()

    /** Build 55: true once the tutorial page has been opened (Step 5 uses it to retire the home-screen hint). */
    fun tutorialSeen(c: Context): Boolean = sp(c).getBoolean("tutorialSeen", false)
    fun setTutorialSeen(c: Context) = sp(c).edit().putBoolean("tutorialSeen", true).apply()

    /** Build 49: show the on-screen theme toggle on the home screen. */
    fun showToggle(c: Context): Boolean = sp(c).getBoolean("showToggle", true)
    fun setShowToggle(c: Context, v: Boolean) = sp(c).edit().putBoolean("showToggle", v).apply()

    /** Build 55 step 5: show the (i) info hexagon (and, until the tutorial has been opened, the hint beside it) on the home screen. Default on. */
    fun showInfo(c: Context): Boolean = sp(c).getBoolean("showInfo", true)
    fun setShowInfo(c: Context, v: Boolean) = sp(c).edit().putBoolean("showInfo", v).apply()

    /** Reading speed 0.8 .. 2.0, always a multiple of 0.1 (stored as tenths so 1.0 stays exactly 1.0f). */
    fun speed(c: Context): Float = sp(c).getInt("speed10", 10).coerceIn(8, 20) / 10f
    fun setSpeedPos(c: Context, pos: Int) { TtsService.dropHeads(); sp(c).edit().putInt("speed10", 8 + pos.coerceIn(0, SPEED_STEPS)).apply() }
    fun speedPos(c: Context): Int = (sp(c).getInt("speed10", 10).coerceIn(8, 20) - 8)
}
