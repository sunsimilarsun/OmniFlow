package dev.omniflow.media

import android.content.Context
import android.content.Intent
import dev.omniflow.omniflow.MediaExternalPlayer

/** Compatibility adapter; all external-player routing uses the canonical Media policy. */
internal object MediaTrialExternalPlayer {
    fun chooser(context: Context, candidate: MediaTrialPlaybackContract.Candidate): Intent? =
        MediaExternalPlayer.chooser(context, candidate.uri, candidate.mimeType)
}
