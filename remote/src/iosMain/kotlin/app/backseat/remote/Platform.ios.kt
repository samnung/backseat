package app.backseat.remote

import platform.Foundation.NSUserDefaults
import platform.UIKit.UIApplication
import platform.UIKit.UIImpactFeedbackGenerator
import platform.UIKit.UIImpactFeedbackStyle

private const val LAST_HOST_KEY = "lastHost"

internal class UserDefaultsHostStore : HostStore {
    private val defaults = NSUserDefaults.standardUserDefaults

    override var lastHost: String?
        get() = defaults.stringForKey(LAST_HOST_KEY)
        set(value) {
            if (value == null) defaults.removeObjectForKey(LAST_HOST_KEY)
            else defaults.setObject(value, forKey = LAST_HOST_KEY)
        }
}

internal class MediumHaptics : Haptics {
    private val generator = UIImpactFeedbackGenerator(UIImpactFeedbackStyle.UIImpactFeedbackStyleMedium)

    init {
        generator.prepare()
    }

    override fun tick() {
        generator.impactOccurred()
        generator.prepare() // keep the engine warm so the next tick is immediate
    }
}

internal class IdleTimerKeepAwake : KeepAwake {
    override fun set(on: Boolean) {
        UIApplication.sharedApplication.idleTimerDisabled = on
    }
}

/** The hotspot range, unless a development host override is given (simulator against an emulator). */
internal fun discoveryHosts(override: String?): List<String> =
    if (override.isNullOrBlank()) (2..14).map { "172.20.10.$it" } else listOf(override.trim())
