package app.backseat.remote

import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/** Why the car cannot be heard on this phone, although its sound is on. */
internal enum class SoundNotice {
    VolumeOff,
    NothingHeard,

    /** The app itself does not run any more. */
    Stopped,
}

/** The system's notifications. Without the permission for them it does nothing. */
internal interface SoundNotifier {
    /** Asks for the permission; the system does so only the first time. */
    fun ask()

    /** Shows [notice] now, in place of the one shown before; null takes back whatever is shown. */
    fun show(notice: SoundNotice?)

    /** Has the system show [notice] in [seconds], whatever becomes of this app, in place of the one planned before. */
    fun plan(notice: SoundNotice, seconds: Int)

    fun cancelPlan()
}

/**
 * Says with a notification that the car cannot be heard, for a phone that is locked or shows another
 * app ([away]): in front the screen says it. The volume, or a lost player, counts after [settleMs], not
 * in passing.
 *
 * An app that was suspended or ended can say nothing. So while the sound is on, a notice that it stopped
 * is always planned [STOPPED_S] ahead, and put off again every [putOffMs]: it shows only once nobody is
 * left to do that. Never returns.
 */
internal suspend fun tellAboutSound(
    sound: Flow<SoundStatus?>,
    away: Flow<Boolean>,
    notifier: SoundNotifier,
    settleMs: Long = 3_000,
    putOffMs: Long = 20_000,
) {
    var on = false
    combine(sound, away, ::Pair).distinctUntilChanged().collectLatest { (status, isAway) ->
        notifier.show(null)
        val wasOn = on
        on = status != null && status != SoundStatus.Off
        if (!on) return@collectLatest notifier.cancelPlan()
        if (!wasOn) notifier.ask()
        val notice = when (status) {
            SoundStatus.Muted -> SoundNotice.VolumeOff
            SoundStatus.Lost -> SoundNotice.NothingHeard
            else -> null
        }
        coroutineScope {
            if (isAway && notice != null) launch {
                delay(settleMs)
                notifier.show(notice)
            }
            while (true) {
                notifier.plan(SoundNotice.Stopped, STOPPED_S)
                delay(putOffMs)
            }
        }
    }
}

private const val STOPPED_S = 60
