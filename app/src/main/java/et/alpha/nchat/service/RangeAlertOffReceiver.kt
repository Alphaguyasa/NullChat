package et.alpha.nchat.service

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import dagger.hilt.android.AndroidEntryPoint
import et.alpha.nchat.data.settings.RangeWatchStore
import javax.inject.Inject

/**
 * The "Turn off" button of an in-range notification (roadmap #88): stops that
 * contact's alerts and takes the notification down, without opening the app.
 *
 * A receiver rather than an action on the mesh service: the notification can
 * outlive the service, and turning an alert off must not start the mesh again.
 * Not exported, so only this app's own notification can reach it.
 */
@AndroidEntryPoint
class RangeAlertOffReceiver : BroadcastReceiver() {

    @Inject lateinit var rangeWatch: RangeWatchStore

    @Inject lateinit var messageNotifier: MessageNotifier

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_TURN_OFF) return
        val peerId = intent.getStringExtra(EXTRA_PEER_ID) ?: return
        rangeWatch.setWatched(peerId, watched = false)
        messageNotifier.cancelInRange(peerId)
    }

    companion object {
        private const val ACTION_TURN_OFF = "et.alpha.nchat.action.TURN_OFF_RANGE_ALERT"
        private const val EXTRA_PEER_ID = "peer_id"

        internal fun intent(context: Context, peerId: String): Intent =
            Intent(context, RangeAlertOffReceiver::class.java)
                .setAction(ACTION_TURN_OFF)
                .putExtra(EXTRA_PEER_ID, peerId)

        /** One per contact: with a shared request code every button would turn off the latest one. */
        fun pendingIntent(context: Context, peerId: String): PendingIntent = PendingIntent.getBroadcast(
            context,
            peerId.hashCode(),
            intent(context, peerId),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }
}
