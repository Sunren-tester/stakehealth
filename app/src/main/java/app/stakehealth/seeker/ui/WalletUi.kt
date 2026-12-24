package app.stakehealth.seeker.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import app.stakehealth.seeker.R
import app.stakehealth.seeker.core.Base58
import app.stakehealth.seeker.data.Confirmation
import app.stakehealth.seeker.data.DeactivatePlan
import java.math.BigDecimal
import java.security.MessageDigest

/** Tappable attribution line (CoinGecko attribution guide: credit with a link to coingecko.com). */
@Composable
fun AttributionLink(text: String, url: String, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    Text(
        text,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.primary,
        textDecoration = TextDecoration.Underline,
        modifier = modifier.clickable { openUrl(ctx, url) }.padding(vertical = 6.dp),
    )
}

@Composable
fun CoinGeckoAttribution(modifier: Modifier = Modifier) =
    AttributionLink(stringResource(R.string.attribution_coingecko), stringResource(R.string.coingecko_url), modifier)

@Composable
fun GeckoTerminalAttribution(modifier: Modifier = Modifier) =
    AttributionLink(stringResource(R.string.attribution_geckoterminal), stringResource(R.string.geckoterminal_url), modifier)

/** "Verify this wallet": shows the exact message, then the on-device verification result. */
@Composable
fun ProofCard(proof: ProofState, onSign: () -> Unit) {
    val message = when (proof) {
        is ProofState.Ready -> proof.message
        is ProofState.Signing -> proof.message
        is ProofState.Verified -> proof.message
        is ProofState.Failed -> proof.message
        ProofState.None -> return
    }
    SectionCard {
        Text(stringResource(R.string.proof_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        if (proof !is ProofState.Verified) {
            Text(stringResource(R.string.proof_body), style = MaterialTheme.typography.bodySmall, color = Palette.Muted)
        }
        Text(message, style = MaterialTheme.typography.bodyMedium, fontFamily = FontFamily.Monospace)
        when (proof) {
            is ProofState.Ready -> Button(onClick = onSign, modifier = Modifier.fillMaxWidth().heightIn(min = TouchTarget)) {
                Text(stringResource(R.string.proof_sign))
            }
            is ProofState.Signing -> Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                CircularProgressIndicator(Modifier.heightIn(max = 20.dp))
                Text(stringResource(R.string.proof_signing), style = MaterialTheme.typography.bodyMedium)
            }
            is ProofState.Verified -> {
                Text(stringResource(R.string.proof_verified), style = MaterialTheme.typography.titleLarge, color = Palette.Good, fontWeight = FontWeight.Bold)
                Text(stringResource(R.string.proof_signature, proof.shortSignature), style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
            }
            is ProofState.Failed -> {
                Text(stringResource(R.string.proof_failed, proof.reason), style = MaterialTheme.typography.bodyMedium, color = Palette.Fair)
                OutlinedButton(onClick = onSign, modifier = Modifier.fillMaxWidth().heightIn(min = TouchTarget)) {
                    Text(stringResource(R.string.proof_retry))
                }
            }
            ProofState.None -> Unit
        }
    }
}

/** Review -> sign -> confirm screen of the "Unstake (deactivate)" transaction. */
@Composable
fun UnstakeScreen(state: UnstakeState, onConfirm: () -> Unit, onClose: () -> Unit, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    LazyColumn(modifier.fillMaxSize(), contentPadding = ScreenPadding, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { Text(stringResource(R.string.unstake_title), style = MaterialTheme.typography.headlineSmall) }
        when (state) {
            UnstakeState.Idle -> Unit
            is UnstakeState.Preparing -> item {
                Text(stringResource(R.string.unstake_preparing), style = MaterialTheme.typography.bodyLarge)
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            is UnstakeState.Review -> {
                item { PlanCard(state.plan) }
                item {
                    if (state.plan.canSign) {
                        Button(onClick = onConfirm, modifier = Modifier.fillMaxWidth().heightIn(min = TouchTarget)) {
                            Text(stringResource(R.string.unstake_sign), style = MaterialTheme.typography.titleMedium)
                        }
                    } else {
                        Text(stringResource(R.string.unstake_sim_blocked), color = Palette.Bad, style = MaterialTheme.typography.bodyLarge)
                    }
                }
                item {
                    OutlinedButton(onClick = onClose, modifier = Modifier.fillMaxWidth().heightIn(min = TouchTarget)) {
                        Text(stringResource(R.string.unstake_cancel))
                    }
                }
            }
            is UnstakeState.Signing -> {
                item { PlanCard(state.plan) }
                item { Text(stringResource(R.string.unstake_signing), style = MaterialTheme.typography.bodyLarge) }
                item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            }
            is UnstakeState.Confirming -> {
                item { Text(stringResource(R.string.unstake_confirming), style = MaterialTheme.typography.bodyLarge) }
                item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                item { SignatureLink(state.signature) { openUrl(ctx, Format.solscanTx(state.signature)) } }
            }
            is UnstakeState.Done -> {
                item {
                    val (text, color) = when (val o = state.outcome) {
                        Confirmation.Confirmed -> stringResource(R.string.unstake_confirmed) to Palette.Good
                        is Confirmation.Failed -> stringResource(R.string.unstake_tx_failed, o.err) to Palette.Bad
                        Confirmation.Expired -> stringResource(R.string.unstake_expired) to Palette.Fair
                        Confirmation.TimedOut -> stringResource(R.string.unstake_timeout) to Palette.Fair
                    }
                    Text(text, color = color, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                }
                item { SignatureLink(state.signature) { openUrl(ctx, Format.solscanTx(state.signature)) } }
                item {
                    Button(onClick = onClose, modifier = Modifier.fillMaxWidth().heightIn(min = TouchTarget)) {
                        Text(stringResource(R.string.unstake_done))
                    }
                }
            }
            is UnstakeState.Failed -> {
                val text = if (state.expired) R.string.unstake_failed_expired else R.string.unstake_error
                item { Text(stringResource(text, state.reason), color = Palette.Bad, style = MaterialTheme.typography.bodyLarge) }
                item {
                    OutlinedButton(onClick = onClose, modifier = Modifier.fillMaxWidth().heightIn(min = TouchTarget)) {
                        Text(stringResource(R.string.action_back))
                    }
                }
            }
        }
    }
}

@Composable
private fun SignatureLink(signature: String, onOpen: () -> Unit) {
    SectionCard {
        Text(stringResource(R.string.unstake_signature, Format.shortAddress(signature)), fontFamily = FontFamily.Monospace)
        OutlinedButton(onClick = onOpen, modifier = Modifier.fillMaxWidth().heightIn(min = TouchTarget)) {
            Text(stringResource(R.string.unstake_open_solscan))
        }
    }
}

@Composable
private fun PlanCard(p: DeactivatePlan) {
    SectionCard {
        Text(
            stringResource(
                R.string.unstake_explain,
                Format.sol(p.stakeLamports, 4),
                Format.shortAddress(p.stakeAccount),
                p.hoursLeft ?: 0L,
                BigDecimal.valueOf(p.feeLamports).movePointLeft(9).toPlainString(),
            ),
            style = MaterialTheme.typography.bodyLarge,
        )
        if (p.simulation.ok) {
            Text(stringResource(R.string.unstake_sim_ok), color = Palette.Good, style = MaterialTheme.typography.titleMedium)
        } else {
            Text(stringResource(R.string.unstake_sim_failed, p.simulation.reason.orEmpty()), color = Palette.Bad, style = MaterialTheme.typography.titleMedium)
        }
    }
    SectionCard {
        Text(stringResource(R.string.unstake_what_title), style = MaterialTheme.typography.titleSmall)
        val mono = MaterialTheme.typography.bodySmall
        Text(stringResource(R.string.unstake_what_program, Format.shortAddress(p.programId)), style = mono, fontFamily = FontFamily.Monospace)
        Text(stringResource(R.string.unstake_what_ix), style = mono, fontFamily = FontFamily.Monospace)
        p.accounts.forEach { (role, key) -> Text("$role: $key", style = mono, fontFamily = FontFamily.Monospace) }
        Text(stringResource(R.string.unstake_what_fee_payer, p.wallet), style = mono, fontFamily = FontFamily.Monospace)
        Text(stringResource(R.string.unstake_what_blockhash, p.blockhash), style = mono, fontFamily = FontFamily.Monospace)
        Text(stringResource(R.string.unstake_what_bytes, p.message.size, sha256Short(p.message)), style = mono, fontFamily = FontFamily.Monospace)
    }
}

private fun sha256Short(b: ByteArray): String =
    Base58.encode(MessageDigest.getInstance("SHA-256").digest(b)).take(12)
