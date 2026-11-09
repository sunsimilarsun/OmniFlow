package dev.omniflow.omniflow

import android.service.voice.VoiceInteractionService
import android.service.voice.VoiceInteractionSession

/** Text-only assistant. No microphone, hotword engine, assist contents or screenshot. */
class SearchVoiceInteractionService : VoiceInteractionService() {
    override fun onReady() {
        super.onReady()
        setDisabledShowContext(VoiceInteractionSession.SHOW_WITH_ASSIST or
            VoiceInteractionSession.SHOW_WITH_SCREENSHOT)
        SearchPermissionStateMonitor.announceAssistantChange(this)
    }

    override fun onShutdown() {
        SearchPermissionStateMonitor.announceAssistantChange(this)
        super.onShutdown()
    }
}
