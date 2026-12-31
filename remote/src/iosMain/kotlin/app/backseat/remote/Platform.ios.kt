package app.backseat.remote

import platform.Foundation.NSUserDefaults
import platform.UIKit.UIApplication
import platform.UIKit.UIImpactFeedbackGenerator
import platform.UIKit.UIImpactFeedbackStyle
import platform.Foundation.NSLog

private const val LAST_HOST_KEY = "lastHost"

/** Where Bluetooth version 1 kept the system-paired player; pairing by code replaced it. */
private const val OLD_PAIRED_PLAYER_KEY = "pairedPlayer"

internal class UserDefaultsHostStore : HostStore {
    private val defaults = NSUserDefaults.standardUserDefaults

    init {
        if (defaults.objectForKey(OLD_PAIRED_PLAYER_KEY) != null) defaults.removeObjectForKey(OLD_PAIRED_PLAYER_KEY)
    }

    override var lastHost: String?
        get() = defaults.stringForKey(LAST_HOST_KEY)
        set(value) = put(LAST_HOST_KEY, value)

    private fun put(key: String, value: String?) {
        if (value == null) defaults.removeObjectForKey(key)
        else defaults.setObject(value, forKey = key)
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

/**
 * Logs [text] to the device console. The text is passed as NSLog's format with every `%` escaped:
 * NSLog's variadic arguments take no Kotlin String (passing one for `%@` crashes the app).
 */
internal fun iosLog(text: String) {
    NSLog(text.replace("%", "%%"))
}
