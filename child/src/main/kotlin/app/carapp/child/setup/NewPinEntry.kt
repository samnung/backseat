package app.carapp.child.setup

import app.carapp.child.core.CarController

/**
 * A new PIN is typed twice: [Step.Enter], then [Step.Repeat]. A PIN the controller would refuse
 * ([CarController.isAcceptablePin]) is refused at once; a repeat that differs starts again.
 */
class NewPinEntry {
    enum class Step { Enter, Repeat }

    sealed interface Outcome {
        /** Not an acceptable PIN; still at [Step.Enter]. */
        data object Refused : Outcome

        /** Accepted; now type it again. */
        data object Repeat : Outcome

        /** The repeat differed; back to [Step.Enter]. */
        data object Mismatch : Outcome

        /** Typed the same twice: save [pin]. */
        data class Done(val pin: String) : Outcome
    }

    var step: Step = Step.Enter
        private set

    private var first: String? = null

    fun entered(pin: String): Outcome {
        val firstPin = first
        if (firstPin == null) {
            if (!CarController.isAcceptablePin(pin)) return Outcome.Refused
            first = pin
            step = Step.Repeat
            return Outcome.Repeat
        }
        first = null
        step = Step.Enter
        return if (pin == firstPin) Outcome.Done(pin) else Outcome.Mismatch
    }
}
