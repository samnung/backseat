package app.backseat.remote.net

/**
 * The development host override (on iOS the `BACKSEAT_HOST` environment variable; on Android an intent
 * extra): honoured only in a [debuggable] build, so nobody can point a release build elsewhere. Blank is
 * none.
 */
fun developmentHost(requested: String?, debuggable: Boolean): String? =
    requested?.trim()?.takeIf { debuggable && it.isNotEmpty() }

/** How the remote looks for the player: the hosts to sweep, and whether Bonjour and Bluetooth run. */
class SearchPlan(val hosts: () -> List<String>, val browse: Boolean, val bluetooth: Boolean)

/**
 * With a development [override] (an emulator reached through the Mac) it is the only host, and
 * neither Bonjour nor Bluetooth runs. Otherwise [sweep] is read at every search, so a network joined
 * while the app is open is swept at the next attempt, and everything runs.
 */
fun searchPlan(override: String?, sweep: () -> List<String>): SearchPlan =
    if (override == null) {
        SearchPlan(sweep, browse = true, bluetooth = true)
    } else {
        val only = listOf(override)
        SearchPlan({ only }, browse = false, bluetooth = false)
    }
