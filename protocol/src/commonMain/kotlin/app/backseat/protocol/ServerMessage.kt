package app.backseat.protocol

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Child -> remote. The JSON "type" is the simple name of each case. */
@Serializable
sealed interface ServerMessage {
    @Serializable @SerialName("State") data class State(val state: PlayerState) : ServerMessage

    /** [code] is a short machine-readable reason, e.g. "bad_message". */
    @Serializable @SerialName("Error") data class Error(val code: String) : ServerMessage
}
