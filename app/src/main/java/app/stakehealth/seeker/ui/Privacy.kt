package app.stakehealth.seeker.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import app.stakehealth.seeker.core.Alert

/** Shown instead of a personal value while amounts are hidden. */
const val MASK = "•••"

/** True while the user hides amounts and wallet addresses. Signing screens ignore it: there everything must be readable. */
val LocalHidden = compositionLocalOf { false }

/** Self-declared validator names by vote account. */
val LocalNames = compositionLocalOf { emptyMap<String, String>() }

/** [value], or [MASK] while amounts are hidden. For balances, rewards and the user's own addresses. */
@Composable
fun personal(value: String): String = if (LocalHidden.current) MASK else value

/** "Name (5AC6…v1xU)" or only the address; a name alone proves nothing. */
@Composable
fun validatorLabel(vote: String): String = LocalNames.current[vote]?.let { "$it (${Format.shortAddress(vote)})" } ?: Format.shortAddress(vote)

/** The same alert without the watched wallet's address, for the list and for notifications while amounts are hidden. */
fun Alert.withoutAddress(): Alert = if (address == vote) this else when (this) {
    is Alert.Delinquent -> copy(address = MASK)
    is Alert.CommissionRaised -> copy(address = MASK)
}
