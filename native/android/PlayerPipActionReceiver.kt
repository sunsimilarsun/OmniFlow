package dev.omniflow.omniflow

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import java.lang.ref.WeakReference

/** Private receiver for immutable PiP PendingIntents. No exported control endpoint. */
class PlayerPipActionReceiver : BroadcastReceiver() {
    companion object {
        const val TOKEN = "omniflow.player.controlToken"
        private val sessions = HashMap<String, WeakReference<PlaybackSessionClient>>()
        internal fun register(token: String, owner: PlaybackSessionClient) { synchronized(sessions) { sessions.entries.removeAll { it.value.get()==null }; sessions[token]=WeakReference(owner) } }
        internal fun unregister(token: String) { synchronized(sessions) { sessions.remove(token) } }
    }
    override fun onReceive(context: Context, intent: Intent) {
        if(intent.action!="dev.omniflow.omniflow.PLAYER_TOGGLE")return
        val token=intent.getStringExtra(TOKEN)?:return
        if(intent.data?.toString()!="omniflow-player://control/$token")return
        val owner=synchronized(sessions){sessions[token]?.get()}?:return
        owner.toggleFromPip()
    }
}
