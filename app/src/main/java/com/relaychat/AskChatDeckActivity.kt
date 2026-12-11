package com.relaychat

import android.app.Activity
import android.content.Intent
import android.os.Bundle

class AskChatDeckActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) {
            runCatching { parseSelectedText(intent) }.getOrNull()?.let { text ->
                // Text selection starts this activity from the source app's task.
                // Review in ChatDeck's own task so it can reuse the current composer.
                startActivity(Intent(this, MainActivity::class.java)
                    .setAction(Intent.ACTION_PROCESS_TEXT)
                    .putExtra(Intent.EXTRA_PROCESS_TEXT, text)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
            }
        }
        finish()
    }
}
