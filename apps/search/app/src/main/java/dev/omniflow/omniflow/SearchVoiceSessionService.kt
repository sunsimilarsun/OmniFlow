package dev.omniflow.omniflow

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService
import android.view.View
import android.widget.Button

class SearchVoiceSessionService : VoiceInteractionSessionService() {
    override fun onNewSession(args: Bundle?): VoiceInteractionSession = SearchVoiceSession(this)
}

/** A system assistant gesture opens Search, but never submits a query or reads a screen. */
private class SearchVoiceSession(private val owner: Context) : VoiceInteractionSession(owner) {
    override fun onPrepareShow(args: Bundle?, showFlags: Int) {
        super.onPrepareShow(args, showFlags)
        setDisabledShowContext(SHOW_WITH_ASSIST or SHOW_WITH_SCREENSHOT)
        if (Build.VERSION.SDK_INT >= 26) setUiEnabled(false)
    }

    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
        openSearch()
    }

    private fun openSearch() {
        val intent = Intent(owner, SearchMainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or
                Intent.FLAG_ACTIVITY_SINGLE_TOP)
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                // UI is already disabled. Keep the session alive for the assistant task.
                startAssistantActivity(intent)
            } else {
                owner.startActivity(intent)
                hide()
            }
        } catch (_: RuntimeException) {
            // Keep a visible retry/cancel surface rather than a silent failed gesture.
            // Before API 26 the session UI is already visible after a failed handoff.
            if (Build.VERSION.SDK_INT >= 26) setUiEnabled(true)
        }
    }

    override fun onCreateContentView(): View = Button(owner).apply {
        text = "打开 OmniFlow Search"
        setOnClickListener { openSearch() }
    }

    override fun onTaskFinished(intent: Intent?, taskId: Int) { finish() }
}
