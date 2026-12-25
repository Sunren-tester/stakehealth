package app.stakehealth.seeker.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.stakehealth.seeker.BuildConfig
import app.stakehealth.seeker.R

@Composable
fun SettingsScreen(state: UiState, vm: StakeHealthViewModel, modifier: Modifier = Modifier) {
    LazyColumn(modifier.fillMaxSize(), contentPadding = ScreenPadding, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            SectionCard {
                Text(stringResource(R.string.settings_wallet), style = MaterialTheme.typography.titleMedium)
                val wallet = state.mainWallet
                if (wallet == null) {
                    Text(stringResource(R.string.settings_wallet_none), style = MaterialTheme.typography.bodyMedium)
                } else {
                    Text(personal(wallet), style = MaterialTheme.typography.bodyMedium, fontFamily = FontFamily.Monospace)
                    OutlinedButton(onClick = { vm.setMainWallet(null) }, modifier = Modifier.fillMaxWidth().heightIn(min = TouchTarget)) {
                        Text(stringResource(R.string.settings_wallet_remove))
                    }
                }
            }
        }
        item {
            SectionCard {
                SwitchRow(stringResource(R.string.settings_hide), state.hidden) { vm.toggleHidden() }
                Text(stringResource(R.string.settings_hide_note), style = MaterialTheme.typography.bodySmall, color = Palette.Muted)
            }
        }
        item {
            OutlinedTextField(
                value = state.rpcInput,
                onValueChange = vm::onRpcInputChange,
                modifier = Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.settings_rpc_label)) },
                singleLine = true,
                isError = state.rpcProblem != null,
                supportingText = when {
                    state.rpcChecking -> R.string.settings_rpc_checking
                    state.rpcProblem == RpcProblem.INVALID_URL -> R.string.settings_rpc_invalid
                    state.rpcProblem == RpcProblem.UNREACHABLE -> R.string.settings_rpc_unreachable
                    state.rpcProblem == RpcProblem.NOT_MAINNET -> R.string.settings_rpc_not_mainnet
                    state.rpcSaved -> R.string.settings_saved
                    else -> null
                }?.let { id -> { Text(stringResource(id)) } },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done, autoCorrectEnabled = false),
                keyboardActions = KeyboardActions(onDone = { vm.saveRpc() }),
            )
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(onClick = vm::saveRpc, enabled = !state.rpcChecking, modifier = Modifier.weight(1f).heightIn(min = TouchTarget)) {
                    Text(stringResource(R.string.settings_save))
                }
                OutlinedButton(onClick = vm::resetRpc, modifier = Modifier.weight(1f).heightIn(min = TouchTarget)) {
                    Text(stringResource(R.string.settings_reset))
                }
            }
        }
        item {
            Text(
                stringResource(R.string.settings_rpc_note),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        item { SectionTitle(stringResource(R.string.settings_score_title)) }
        item { Text(stringResource(R.string.settings_score_body), style = MaterialTheme.typography.bodyMedium) }
        item { SectionTitle(stringResource(R.string.settings_privacy_title)) }
        item { Text(stringResource(R.string.settings_privacy_body), style = MaterialTheme.typography.bodyMedium) }
        item { SectionTitle(stringResource(R.string.settings_about_title)) }
        item { Text(stringResource(R.string.settings_about_body, BuildConfig.VERSION_NAME), style = MaterialTheme.typography.bodyMedium) }
        item { Text(stringResource(R.string.settings_disclosure), style = MaterialTheme.typography.bodyMedium) }
        item { Text(stringResource(R.string.settings_credits), style = MaterialTheme.typography.bodyMedium) }
        item { AttributionLink(stringResource(R.string.settings_source), stringResource(R.string.settings_source_url)) }
    }
}
