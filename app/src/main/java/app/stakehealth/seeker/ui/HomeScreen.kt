package app.stakehealth.seeker.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.stakehealth.seeker.BuildConfig
import app.stakehealth.seeker.R

@Composable
fun HomeScreen(state: UiState, vm: StakeHealthViewModel, modifier: Modifier = Modifier, onConnectWallet: () -> Unit = {}) {
    val clipboard = LocalClipboardManager.current
    LazyColumn(modifier.fillMaxSize(), contentPadding = ScreenPadding, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        state.interrupted?.let { p ->
            item {
                SectionCard {
                    Text(stringResource(R.string.interrupted_title), style = MaterialTheme.typography.titleMedium, color = Palette.Fair)
                    Text(stringResource(R.string.interrupted_body, Format.shortAddress(p.stakeAccount)), style = MaterialTheme.typography.bodyMedium)
                    Button(onClick = vm::checkInterrupted, modifier = Modifier.fillMaxWidth().heightIn(min = TouchTarget)) {
                        Text(stringResource(R.string.interrupted_check))
                    }
                    TextButton(onClick = vm::dismissInterrupted) { Text(stringResource(R.string.interrupted_dismiss)) }
                }
            }
        }
        item { Text(stringResource(R.string.home_tagline), style = MaterialTheme.typography.headlineSmall) }
        item {
            OutlinedTextField(
                value = state.addressInput,
                onValueChange = vm::onAddressChange,
                modifier = Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.home_address_label)) },
                placeholder = { Text(stringResource(R.string.home_address_hint)) },
                singleLine = true,
                isError = state.addressInvalid,
                supportingText = if (state.addressInvalid) {
                    { Text(stringResource(R.string.home_invalid_address)) }
                } else {
                    null
                },
                textStyle = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace),
                trailingIcon = {
                    TextButton(onClick = { clipboard.getText()?.text?.let(vm::onAddressChange) }) {
                        Text(stringResource(R.string.home_paste))
                    }
                },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii, imeAction = ImeAction.Go, autoCorrectEnabled = false),
                keyboardActions = KeyboardActions(onGo = { vm.check() }),
            )
        }
        item {
            Button(onClick = { vm.check() }, modifier = Modifier.fillMaxWidth().heightIn(min = TouchTarget)) {
                Text(stringResource(R.string.home_check), style = MaterialTheme.typography.titleMedium)
            }
        }
        item {
            // Mobile Wallet Adapter: authorize to learn the public key, then check it (connecting signs nothing).
            OutlinedButton(onClick = onConnectWallet, modifier = Modifier.fillMaxWidth().heightIn(min = TouchTarget)) {
                Text(stringResource(R.string.home_connect_wallet))
            }
        }
        item {
            Text(
                when (state.walletError) {
                    WalletError.NO_WALLET -> stringResource(R.string.wallet_none)
                    WalletError.FAILED -> stringResource(R.string.wallet_failed)
                    null -> stringResource(R.string.home_connect_note)
                },
                style = MaterialTheme.typography.bodySmall,
                color = if (state.walletError != null) Palette.Fair else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (state.recent.isNotEmpty()) {
            item { SectionTitle(stringResource(R.string.home_recent)) }
            items(state.recent, key = { it }) { a ->
                SectionCard(onClick = { vm.check(a) }) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            a, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
            }
        }
        item { SectionTitle(stringResource(R.string.home_how_title)) }
        item {
            Text(
                stringResource(R.string.home_how_body),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
fun SettingsScreen(state: UiState, vm: StakeHealthViewModel, modifier: Modifier = Modifier) {
    LazyColumn(modifier.fillMaxSize(), contentPadding = ScreenPadding, verticalArrangement = Arrangement.spacedBy(12.dp)) {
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
        item { SectionTitle(stringResource(R.string.settings_about_title)) }
        item { Text(stringResource(R.string.settings_about_body, BuildConfig.VERSION_NAME), style = MaterialTheme.typography.bodyMedium) }
        item { Text(stringResource(R.string.settings_disclosure), style = MaterialTheme.typography.bodyMedium) }
        item { Text(stringResource(R.string.settings_credits), style = MaterialTheme.typography.bodyMedium) }
    }
}
