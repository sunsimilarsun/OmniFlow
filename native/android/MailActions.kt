package dev.omniflow.omniflow

import android.content.Intent
import android.net.Uri

/**
 * Delegates mailbox access to the user's installed mail client.
 * No account access, hidden synchronization, email reading or automatic sending.
 */
internal object MailActions {
    fun inboxIntent(): Intent =
        Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_EMAIL)

    fun composeIntent(): Intent =
        Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:"))
}
