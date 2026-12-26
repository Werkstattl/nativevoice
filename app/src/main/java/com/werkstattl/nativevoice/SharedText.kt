package com.werkstattl.nativevoice

import android.app.Activity
import android.content.Intent
import android.os.BadParcelableException
import android.os.Bundle
import android.text.Html

internal fun Intent.sharedText(): String? {
    if (flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return null
    val mime = type?.substringBefore(';')?.trim()?.lowercase()
    if (mime != "text/plain" && mime != "text/html") return null

    return try {
        // Only literal text, never a file, content URI, web page or remote image.
        if (action == Intent.ACTION_PROCESS_TEXT) {
            return getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString()?.takeIf { it.isNotBlank() }
        }
        if (action != Intent.ACTION_SEND) return null
        val clip = clipData?.takeIf { it.itemCount == 1 }?.getItemAt(0)
        val plain = getCharSequenceExtra(Intent.EXTRA_TEXT) ?: clip?.text
        val html = getStringExtra(Intent.EXTRA_HTML_TEXT) ?: clip?.htmlText
        val raw = if (!plain.isNullOrBlank() && (mime == "text/plain" || !html.isNullOrBlank())) {
            plain.toString()
        } else {
            val markup = html ?: plain?.toString() ?: return null
            Html.fromHtml(markup, Html.FROM_HTML_MODE_COMPACT).toString().replace("\uFFFC", "").trim()
        }
        browserText(raw, getStringExtra(Intent.EXTRA_SUBJECT) ?: getCharSequenceExtra(Intent.EXTRA_TITLE)?.toString())
    } catch (_: BadParcelableException) {
        null
    }
}

// Android expects an immediate result for a selection action. Never replace the selection
// in the source app. NativeVoice handles consent, settings and playback in its own task.
class ReadSelectionActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setResult(RESULT_CANCELED)
        if (intent.action == Intent.ACTION_PROCESS_TEXT) {
            intent.sharedText()?.let { selection ->
                startActivity(Intent(this, MainActivity::class.java).apply {
                    action = Intent.ACTION_PROCESS_TEXT
                    type = "text/plain"
                    putExtra(Intent.EXTRA_PROCESS_TEXT, selection)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                })
            }
        }
        finish()
    }
}
