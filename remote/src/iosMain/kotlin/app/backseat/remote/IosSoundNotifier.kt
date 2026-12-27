package app.backseat.remote

import app.backseat.remote.resources.Res
import app.backseat.remote.resources.notice_nothing_heard
import app.backseat.remote.resources.notice_nothing_heard_detail
import app.backseat.remote.resources.notice_stopped
import app.backseat.remote.resources.notice_stopped_detail
import app.backseat.remote.resources.notice_volume_off
import app.backseat.remote.resources.notice_volume_off_detail
import org.jetbrains.compose.resources.getString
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
 *
 * [texts] are loaded beforehand ([noticeTexts]): loading suspends, and a notice that came to its words only
 * after it was cancelled would be shown all the same.
 */
internal class IosSoundNotifier(private val texts: Map<SoundNotice, NoticeText>) : SoundNotifier {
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
        val words = texts.getValue(notice)
        content.setTitle(words.title)
        content.setBody(words.body)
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

internal class NoticeText(val title: String, val body: String)

/** The words of every notice, in the phone's language; iOS starts the app anew when that changes. */
internal suspend fun noticeTexts(): Map<SoundNotice, NoticeText> = SoundNotice.entries.associateWith {
    when (it) {
        SoundNotice.VolumeOff -> NoticeText(getString(Res.string.notice_volume_off), getString(Res.string.notice_volume_off_detail))
        SoundNotice.NothingHeard -> NoticeText(getString(Res.string.notice_nothing_heard), getString(Res.string.notice_nothing_heard_detail))
        SoundNotice.Stopped -> NoticeText(getString(Res.string.notice_stopped), getString(Res.string.notice_stopped_detail))
    }
}
