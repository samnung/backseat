package app.carapp.child.ui

import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Space kept clear at the left and right ends of the screen, on top of the system insets: the
 * car mount's zip ties cross the display there. Everything a person must see or touch stays inside it.
 */
val DefaultSideInset: Dp = 96.dp

/**
 * The side inset in effect. Screens read it from here; it is provided at the root, so it can come
 * from a setting later.
 */
val LocalSideInset = staticCompositionLocalOf { DefaultSideInset }
