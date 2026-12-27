// Copyright 2026 MTs0ra, GPL-3.0-or-later
package com.voicemerge.poc

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.util.Log

// No UI: receives the selected text from the selection menu, hands it to TtsService, closes.
class SpeakActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val text = intent?.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString().orEmpty()
        Log.i("VoiceMergePoc", "SpeakActivity text ${text.length} chars")
        if (text.isNotBlank()) TtsService.speak(this, text)
        finish()
    }
}
