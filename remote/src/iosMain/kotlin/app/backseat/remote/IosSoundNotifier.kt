package app.backseat.remote

import platform.UserNotifications.UNAuthorizationOptionAlert
import platform.UserNotifications.UNAuthorizationOptionSound
import platform.UserNotifications.UNMutableNotificationContent
import platform.UserNotifications.UNNotificationRequest
import platform.UserNotifications.UNNotificationSound
import platform.UserNotifications.UNTimeIntervalNotificationTrigger
import platform.UserNotifications.UNUserNotificationCenter

/**
 * Notifications on the lock screen, with the phone's own notification sound: that one follows the
 * ringer, not the media volume that the car and the beep follow. A Focus may hold them back.
 */
internal class IosSoundNotifier : SoundNotifier {
    private val center = UNUserNotificationCenter.currentNotificationCenter()

    override fun ask() = center.requestAuthorizationWithOptions(UNAuthorizationOptionAlert or UNAuthorizationOptionSound) { allowed, _ ->
        iosLog("backseat: sound, notifications allowed: $allowed")
    }

    override fun show(notice: SoundNotice?) {
        if (notice == null) center.removeDeliveredNotificationsWithIdentifiers(listOf(NOW, PLANNED)) else add(NOW, notice, null)
    }

    override fun plan(notice: SoundNotice, seconds: Int) =
        add(PLANNED, notice, UNTimeIntervalNotificationTrigger.triggerWithTimeInterval(seconds.toDouble(), repeats = false))

    override fun cancelPlan() = center.removePendingNotificationRequestsWithIdentifiers(listOf(PLANNED))

    private fun add(id: String, notice: SoundNotice, trigger: UNTimeIntervalNotificationTrigger?) {
        val content = UNMutableNotificationContent()
        content.setTitle(
            when (notice) {
                SoundNotice.VolumeOff -> "This phone's volume is off"
                SoundNotice.NothingHeard -> "No sound from the car"
                SoundNotice.Stopped -> "Not listening to the car any more"
            },
        )
        content.setBody(
            when (notice) {
                SoundNotice.VolumeOff -> "You can hear neither the car nor the alarm. Turn the volume up."
                SoundNotice.NothingHeard -> "Backseat Remote keeps trying. Open it to see more."
                SoundNotice.Stopped -> "Open Backseat Remote and turn Sound on again."
            },
        )
        content.setSound(UNNotificationSound.defaultSound)
        center.addNotificationRequest(UNNotificationRequest.requestWithIdentifier(id, content, trigger)) { error ->
            if (error != null) iosLog("backseat: sound, no notification: ${error.localizedDescription}")
        }
    }

    private companion object {
        const val NOW = "sound"
        const val PLANNED = "sound-stopped"
    }
}
