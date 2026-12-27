// Copyright 2026 MTs0ra, GPL-3.0-or-later
package com.voicemerge.poc

import android.app.Activity
import android.content.Intent
import android.os.Bundle

// Share-sheet entry (Build 35): share plain text to "R&R" from any app; reads it without opening a screen.
class ShareActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()?.trim().orEmpty()
        if (text.isNotEmpty()) TtsService.speak(this, text)
        finish()
    }
}
