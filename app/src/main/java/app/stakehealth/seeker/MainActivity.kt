package app.stakehealth.seeker

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.stakehealth.seeker.core.Base58
import app.stakehealth.seeker.data.CoinGecko
import app.stakehealth.seeker.data.FileResponseCache
import app.stakehealth.seeker.data.RetryPolicy
import app.stakehealth.seeker.data.Repository
import app.stakehealth.seeker.data.SolanaRpc
import app.stakehealth.seeker.data.StakeActions
import app.stakehealth.seeker.data.ValidatorDirectory
import app.stakehealth.seeker.data.recommendedClient
import app.stakehealth.seeker.ui.PrefsSettingsStore
import app.stakehealth.seeker.ui.StakeHealthApp
import app.stakehealth.seeker.ui.StakeHealthTheme
import app.stakehealth.seeker.ui.StakeHealthViewModel
import app.stakehealth.seeker.ui.WalletError
import app.stakehealth.seeker.ui.WalletSigner
import app.stakehealth.seeker.watch.Notifier
import app.stakehealth.seeker.watch.PrefsWatchStore
import app.stakehealth.seeker.watch.WatchScheduler
import com.solana.mobilewalletadapter.clientlib.ActivityResultSender
import com.solana.mobilewalletadapter.clientlib.ConnectionIdentity
import com.solana.mobilewalletadapter.clientlib.MobileWalletAdapter
import com.solana.mobilewalletadapter.clientlib.Solana
import com.solana.mobilewalletadapter.clientlib.TransactionParams
import com.solana.mobilewalletadapter.clientlib.TransactionResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.io.File

class MainActivity : ComponentActivity(), WalletSigner {
    private val vm: StakeHealthViewModel by viewModels {
        viewModelFactory {
            initializer {
                val client = recommendedClient()
                // CoinGecko client is shared across checks so its rate-limit accounting persists.
                val gecko = CoinGecko(client)
                val cache = FileResponseCache(File(filesDir, "answers"))
                val store = PrefsSettingsStore(applicationContext)
                StakeHealthViewModel(
                    sourceFor = { url -> Repository(SolanaRpc(url, client), gecko, cache) },
                    store = store,
                    watch = PrefsWatchStore(applicationContext),
                    onWatchChanged = { any -> WatchScheduler.sync(applicationContext, any) },
                    txFor = { url -> StakeActions(SolanaRpc(url, client)) },
                    directoryFor = { url -> ValidatorDirectory(SolanaRpc(url, client), cache) },
                    genesisOf = { url -> SolanaRpc(url, client, retry = RetryPolicy(maxRetries = 1)).getGenesisHash() },
                )
            }
        }
    }

    // Must be created before the activity is STARTED (it registers an activity-result launcher).
    private lateinit var walletSender: ActivityResultSender

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        walletSender = ActivityResultSender(this)
        Notifier.ensureChannel(this)
        WatchScheduler.sync(this, vm.state.value.watch.entries.isNotEmpty())
        if (savedInstanceState == null) {
            openFromNotification(intent)
        } else {
            vm.restore(savedInstanceState.getString(STATE_ADDRESS), savedInstanceState.getString(STATE_WALLET))
        }
        setContent { StakeHealthTheme { StakeHealthApp(vm, onConnectWallet = ::connectWallet, signer = this) } }
    }

    override fun onResume() {
        super.onResume()
        vm.onResume()
    }

    /** Only public addresses: enough to reopen the same report if Android stops the app in the background. */
    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_ADDRESS, vm.openAddress)
        outState.putString(STATE_WALLET, vm.state.value.connectedWallet)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        openFromNotification(intent)
    }

    /** A tapped alert carries the watched address: open its report. */
    private fun openFromNotification(intent: Intent?) {
        val address = intent?.getStringExtra(Notifier.EXTRA_ADDRESS) ?: return
        intent.removeExtra(Notifier.EXTRA_ADDRESS)
        vm.check(address)
    }

    /** One adapter per activity so the auth token from Connect is reused (no second approval prompt). */
    private val adapter by lazy {
        MobileWalletAdapter(
            connectionIdentity = ConnectionIdentity(
                identityUri = Uri.parse(IDENTITY_URI),
                iconUri = Uri.parse("favicon.svg"),
                identityName = IDENTITY_NAME,
            ),
        ).also { it.blockchain = Solana.Mainnet }
    }

    /**
     * MWA `authorize` (via [MobileWalletAdapter.connect]) on solana:mainnet to learn the wallet's public key,
     * then a normal check of that address. Connecting signs nothing.
     */
    private fun connectWallet() {
        lifecycleScope.launch {
            val result = try {
                adapter.connect(walletSender)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                vm.onWalletError(WalletError.FAILED)
                return@launch
            }
            when (result) {
                is TransactionResult.Success -> {
                    val auth = result.authResult
                    val key = auth.accounts.firstOrNull()?.publicKey ?: auth.publicKey
                    if (key != null && key.size == 32) vm.onWalletConnected(Base58.encode(key)) else vm.onWalletError(WalletError.FAILED)
                }
                is TransactionResult.NoWalletFound -> vm.onWalletError(WalletError.NO_WALLET)
                is TransactionResult.Failure -> vm.onWalletError(WalletError.FAILED)
            }
        }
    }

    /**
     * Signing request 1 of 2: "verify wallet" message, shown in full on the report before this is called.
     * Refuses if the wallet authorizes a different account than the one shown.
     */
    override suspend fun signMessage(wallet: String, message: ByteArray): ByteArray {
        val result = adapter.transact(walletSender) { auth ->
            requireSameAccount(auth.accounts.firstOrNull()?.publicKey ?: auth.publicKey, wallet)
            val signed = signMessagesDetached(arrayOf(message), arrayOf(Base58.decode(wallet)))
            signed.messages.firstOrNull()?.signatures?.firstOrNull() ?: error("The wallet returned no signature")
        }
        return unwrap(result)
    }

    /**
     * Signing request 2 of 2: the simulated Stake `Deactivate` transaction shown on the review screen, with its
     * blockhash renewed once the wallet has answered `authorize`.
     * Returns the Base58 transaction signature.
     */
    override suspend fun signAndSend(wallet: String, transaction: suspend () -> ByteArray): String {
        val result = adapter.transact(walletSender) { auth ->
            requireSameAccount(auth.accounts.firstOrNull()?.publicKey ?: auth.publicKey, wallet)
            val sent = signAndSendTransactions(arrayOf(transaction()), TransactionParams(null, "confirmed", null, null, null))
            val sig = sent.signatures.firstOrNull() ?: error("The wallet returned no transaction signature")
            Base58.encode(sig)
        }
        return unwrap(result)
    }

    private fun requireSameAccount(key: ByteArray?, wallet: String) {
        if (key == null || Base58.encode(key) != wallet) {
            throw IllegalStateException("The wallet is connected to a different account than $wallet")
        }
    }

    private fun <T> unwrap(r: TransactionResult<T>): T = when (r) {
        is TransactionResult.Success -> r.payload
        is TransactionResult.NoWalletFound -> throw IllegalStateException(getString(R.string.wallet_none))
        is TransactionResult.Failure -> throw IllegalStateException(r.e.message ?: r.message, r.e)
    }

    private companion object {
        const val STATE_ADDRESS = "address"
        const val STATE_WALLET = "wallet"
        const val IDENTITY_NAME = "Stake Health"
        const val IDENTITY_URI = "https://sunren.network"
    }
}
