package app.stakehealth.seeker.ui

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.stakehealth.seeker.core.AlertSettings
import app.stakehealth.seeker.core.Base58
import app.stakehealth.seeker.core.StakeAccount
import app.stakehealth.seeker.core.UnstakeGate
import app.stakehealth.seeker.core.WalletProof
import app.stakehealth.seeker.core.WatchEntry
import app.stakehealth.seeker.core.WatchKind
import app.stakehealth.seeker.core.WatchLogic
import app.stakehealth.seeker.core.WatchState
import app.stakehealth.seeker.data.CheckResult
import app.stakehealth.seeker.data.Confirmation
import app.stakehealth.seeker.data.DeactivatePlan
import app.stakehealth.seeker.data.Directory
import app.stakehealth.seeker.data.DirectorySource
import app.stakehealth.seeker.data.StakeTxSource
import app.stakehealth.seeker.data.MemoryWatchStore
import app.stakehealth.seeker.data.WatchSeed
import app.stakehealth.seeker.data.WatchStore
import app.stakehealth.seeker.data.DEFAULT_RPC_URL
import app.stakehealth.seeker.data.MAINNET_GENESIS_HASH
import app.stakehealth.seeker.data.Report
import app.stakehealth.seeker.data.ReportSource
import app.stakehealth.seeker.data.Step
import app.stakehealth.seeker.data.ValidatorReport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicInteger

/** Persistent settings: recent addresses and the RPC URL. */
interface SettingsStore {
    var recent: List<String>
    var rpcUrl: String

    /** The wallet shown on Home, or null. An empty string means that the user removed it. */
    var mainWallet: String?
        get() = null
        set(_) = Unit

    /** Amounts and wallet addresses are masked on screen and in notifications. */
    var hidden: Boolean
        get() = false
        set(_) = Unit

    /** The unstake transaction in progress, kept so that its result is found after the app was stopped. */
    var pendingTx: PendingTx?
        get() = null
        set(_) = Unit
}

/** Public data only. [signature] is null until the wallet has answered. */
data class PendingTx(val wallet: String, val stakeAccount: String, val signature: String?, val lastValidBlockHeight: Long)

class PrefsSettingsStore(context: Context) : SettingsStore {
    private val p = context.applicationContext.getSharedPreferences("stakehealth", Context.MODE_PRIVATE)
    override var recent: List<String>
        get() = p.getString(KEY_RECENT, "").orEmpty().split('\n').filter { it.isNotBlank() }
        set(v) = p.edit().putString(KEY_RECENT, v.joinToString("\n")).apply()
    override var rpcUrl: String
        get() = p.getString(KEY_RPC, null) ?: DEFAULT_RPC_URL
        set(v) = p.edit().putString(KEY_RPC, v).apply()

    override var mainWallet: String?
        get() = p.getString(KEY_MAIN, null)
        set(v) = p.edit().putString(KEY_MAIN, v).apply()
    override var hidden: Boolean
        get() = p.getBoolean(KEY_HIDDEN, false)
        set(v) = p.edit().putBoolean(KEY_HIDDEN, v).apply()

    // commit(): the process may be stopped as soon as the wallet app opens.
    override var pendingTx: PendingTx?
        get() = p.getString(KEY_PENDING, null)?.split('\n')?.takeIf { it.size == 4 }?.let { (w, s, sig, h) ->
            h.toLongOrNull()?.let { PendingTx(w, s, sig.ifEmpty { null }, it) }
        }
        set(v) {
            val text = v?.let { listOf(it.wallet, it.stakeAccount, it.signature.orEmpty(), it.lastValidBlockHeight).joinToString("\n") }
            p.edit().putString(KEY_PENDING, text).commit()
        }

    private companion object {
        const val KEY_RECENT = "recent"
        const val KEY_RPC = "rpc_url"
        const val KEY_MAIN = "main_wallet"
        const val KEY_HIDDEN = "hidden"
        const val KEY_PENDING = "pending_tx"
    }
}

sealed interface Screen {
    data object Home : Screen
    data object Report : Screen
    data class Validator(val vote: String) : Screen
    data object Settings : Screen
    data object Validators : Screen
    data object Rewards : Screen

    /** Background check, alert settings and the list of alerts. */
    data object Alerts : Screen

    /** Review / sign / track the "Unstake (deactivate)" transaction for [stakeAccount]. */
    data class Unstake(val stakeAccount: String) : Screen
}

/** Ordered progress lines; a later step of the same kind replaces the earlier one in place. */
data class Progress(val steps: List<Step> = emptyList()) {
    operator fun plus(s: Step): Progress {
        val i = steps.indexOfFirst { it::class == s::class }
        if (i < 0) return Progress(steps + s)
        val old = steps[i]
        // History updates arrive from parallel coroutines; never move backwards.
        if (old is Step.ValidatorHistory && s is Step.ValidatorHistory && s.done < old.done) return this
        return Progress(steps.toMutableList().also { it[i] = s })
    }

    /** 0..1 when the validator history phase is under way, else null (indeterminate). */
    val fraction: Float?
        get() = steps.filterIsInstance<Step.ValidatorHistory>().firstOrNull()
            ?.takeIf { it.total > 0 }?.let { it.done.toFloat() / it.total }
}

sealed interface ReportState {
    data object Idle : ReportState
    data class Loading(val wallet: String, val progress: Progress = Progress()) : ReportState
    data class Ready(
        val report: Report,
        /** Non-null while a check runs: the last report stays on screen, or an unfinished one fills up. */
        val refreshing: Progress? = null,
        val refreshError: Failure? = null,
        /** When the report was completed; null while the first check is still running. */
        val updatedAtMs: Long? = null,
    ) : ReportState
    data class Failed(val wallet: String, val failure: Failure) : ReportState

    /** The address entered was a vote account: a validator report, shown on [Screen.Validator]. */
    data class ValidatorReady(
        val validator: ValidatorReport,
        val refreshing: Progress? = null,
        val refreshError: Failure? = null,
        val updatedAtMs: Long? = null,
    ) : ReportState
}

data class UiState(
    val stack: List<Screen> = listOf(Screen.Home),
    val addressInput: String = "",
    val addressInvalid: Boolean = false,
    val recent: List<String> = emptyList(),
    val rpcUrl: String = DEFAULT_RPC_URL,
    val rpcInput: String = DEFAULT_RPC_URL,
    val rpcProblem: RpcProblem? = null,
    val rpcChecking: Boolean = false,
    val rpcSaved: Boolean = false,
    val report: ReportState = ReportState.Idle,
    /** The user's own wallet, shown on Home, Validators and Rewards. */
    val mainWallet: String? = null,
    /** Its last report while [report] holds another address. */
    val mainKept: ReportState = ReportState.Idle,
    val hidden: Boolean = false,
    /** All validators with their names; null until read. */
    val directory: Directory? = null,
    val directoryLoading: Boolean = false,
    val directoryFailed: Boolean = false,
    val search: String = "",
    val watch: WatchState = WatchState(),
    /** Set when the user tried to watch a sixth address. */
    val watchLimitHit: Boolean = false,
    val walletError: WalletError? = null,
    /** Public key returned by MWA authorize; null until the user connects a wallet. */
    val connectedWallet: String? = null,
    val proof: ProofState = ProofState.None,
    val unstake: UnstakeState = UnstakeState.Idle,
    /** The app was stopped while the wallet was open: the result of this transaction is not known. */
    val interrupted: PendingTx? = null,
) {
    val screen: Screen get() = stack.last()

    /** Report of [mainWallet]. */
    val main: ReportState get() = if (mainWallet != null && report.address == mainWallet) report else mainKept
}

/** The bottom tabs. */
val TABS = listOf(Screen.Home, Screen.Validators, Screen.Rewards, Screen.Alerts, Screen.Settings)

/** The address a report belongs to. */
val ReportState.address: String?
    get() = when (this) {
        is ReportState.Loading -> wallet
        is ReportState.Ready -> report.wallet
        is ReportState.Failed -> wallet
        is ReportState.ValidatorReady -> validator.validator.vote
        ReportState.Idle -> null
    }

/** A report older than this is read again when its tab is opened. */
private const val MAIN_MAX_AGE_MS = 10 * 60_000L

enum class WalletError { NO_WALLET, FAILED }

/** Why an RPC URL was not saved. */
enum class RpcProblem { INVALID_URL, UNREACHABLE, NOT_MAINNET }

/** The wallet app, reached over Mobile Wallet Adapter. Only these two signing requests exist in the app. */
interface WalletSigner {
    /** `signMessagesDetached` of [message] by [wallet]; returns the 64-byte signature. */
    suspend fun signMessage(wallet: String, message: ByteArray): ByteArray

    /**
     * `signAndSendTransactions` of one transaction by [wallet]; returns the Base58 transaction signature.
     * [transaction] is called once, when the wallet is open and authorized, so its blockhash is as new as possible.
     */
    suspend fun signAndSend(wallet: String, transaction: suspend () -> ByteArray): String
}

/** "Verify wallet" (sign-message) flow. */
sealed interface ProofState {
    data object None : ProofState

    /** [message] is exactly what will be signed (shown before the wallet opens). */
    data class Ready(val wallet: String, val message: String) : ProofState
    data class Signing(val wallet: String, val message: String) : ProofState
    data class Verified(val wallet: String, val message: String, val signature: String, val shortSignature: String) : ProofState
    data class Failed(val wallet: String, val message: String, val reason: String) : ProofState
}

/** "Unstake (deactivate)" transaction flow. */
sealed interface UnstakeState {
    data object Idle : UnstakeState
    data class Preparing(val stakeAccount: String) : UnstakeState

    /** Simulated; [plan] holds exactly what the wallet will be asked to sign. Signing only if simulation passed. */
    data class Review(val plan: DeactivatePlan) : UnstakeState
    data class Signing(val plan: DeactivatePlan) : UnstakeState
    /** [plan] is null when the app was restarted meanwhile. */
    data class Confirming(val plan: DeactivatePlan?, val signature: String) : UnstakeState
    data class Done(val plan: DeactivatePlan?, val signature: String, val outcome: Confirmation) : UnstakeState

    /** [expired]: the wallet reported that the transaction was too old; nothing was executed. */
    data class Failed(val stakeAccount: String, val reason: String, val expired: Boolean = false) : UnstakeState
}

/**
 * Holds all screen state (survives rotation). [sourceFor] builds a [ReportSource] for an RPC URL;
 * report building runs on [work] so large JSON parsing stays off the main thread.
 */
class StakeHealthViewModel(
    private val sourceFor: (rpcUrl: String) -> ReportSource,
    private val store: SettingsStore,
    private val work: CoroutineDispatcher = Dispatchers.Default,
    private val watch: WatchStore = MemoryWatchStore(),
    /** Builds/simulates/tracks the deactivate transaction for an RPC URL (null: flow unavailable). */
    private val txFor: ((rpcUrl: String) -> StakeTxSource)? = null,
    private val nonce: () -> String = { WalletProof.newNonce() },
    /** A review older than this gets a fresh blockhash and simulation before the wallet opens. */
    private val planMaxAgeMs: Long = 30_000,
    private val clock: () -> Long = System::currentTimeMillis,
    /** Called with "is anything watched" after the watch list changes (schedules the worker). */
    private val onWatchChanged: (Boolean) -> Unit = {},
    /** `getGenesisHash` of an RPC URL, asked before a custom URL is saved (null: not checked). */
    private val genesisOf: (suspend (rpcUrl: String) -> String)? = null,
    /** Validator names and search (null: not available). */
    private val directoryFor: ((rpcUrl: String) -> DirectorySource)? = null,
) : ViewModel() {

    private val _state = MutableStateFlow(
        store.rpcUrl.let { url ->
            val w = watch.state
            UiState(
                recent = store.recent, rpcUrl = url, rpcInput = url, watch = w, hidden = store.hidden,
                // Before there was a wallet on Home, the first watched wallet is the best guess.
                mainWallet = (store.mainWallet ?: w.entries.firstOrNull { it.kind == WatchKind.WALLET }?.address)?.ifEmpty { null },
            )
        },
    )
    val state: StateFlow<UiState> = _state.asStateFlow()

    private var job: Job? = null
    private val generation = AtomicInteger()

    init {
        store.pendingTx?.let(::resume)
        if (_state.value.stack.size == 1) ensureMain()
        directoryFor?.let { f ->
            viewModelScope.launch {
                val d = withContext(work) { f(_state.value.rpcUrl).saved() }
                if (d != null) _state.update { if (it.directory == null) it.copy(directory = d) else it }
            }
        }
    }

    /** Reads the wallet on Home unless its report is recent or being read. */
    private fun ensureMain() {
        val st = _state.value
        val wallet = st.mainWallet ?: return
        when (val m = st.main) {
            is ReportState.Loading -> return
            is ReportState.Ready -> if (m.refreshing != null || m.updatedAtMs.let { it != null && clock() - it < MAIN_MAX_AGE_MS && m.refreshError == null }) return
            else -> Unit
        }
        refreshMain(wallet)
    }

    /** Reads the wallet on Home again; what is shown stays until the answer is there. */
    fun refreshMain() {
        refreshMain(_state.value.mainWallet ?: return)
    }

    private fun refreshMain(wallet: String) {
        useMain()
        load(wallet, refresh = (_state.value.report as? ReportState.Ready)?.updatedAtMs != null)
    }

    /** Makes the wallet on Home the current report, so that its validators can be opened. */
    private fun useMain() = _state.update { it.copy(report = it.main) }

    fun openMainReport() {
        useMain()
        push(Screen.Report)
    }

    fun openMainValidator(vote: String) {
        useMain()
        push(Screen.Validator(vote))
    }

    fun toggleWatchMain() {
        useMain()
        toggleWatchWallet()
    }

    /** Puts [address] on Home; null removes the wallet from there. */
    fun setMainWallet(address: String?) {
        store.mainWallet = address.orEmpty()
        _state.update { it.copy(mainWallet = address, mainKept = ReportState.Idle) }
        if (_state.value.stack.size == 1) ensureMain()
    }

    fun toggleHidden() {
        store.hidden = !_state.value.hidden
        _state.update { it.copy(hidden = !it.hidden) }
    }

    fun selectTab(tab: Screen) {
        val st = _state.value
        // Work for another address ends when its screen is left.
        if (st.stack.size > 1 && st.report.address != st.mainWallet) cancelLoad()
        _state.update {
            it.copy(stack = listOf(tab), watch = watch.state, rpcInput = it.rpcUrl, rpcProblem = null, rpcSaved = false)
        }
        if (tab == Screen.Home || tab == Screen.Validators || tab == Screen.Rewards) ensureMain()
        if (tab == Screen.Validators) loadDirectory()
    }

    fun onSearchChange(s: String) = _state.update { it.copy(search = s) }

    fun loadDirectory() {
        val source = directoryFor?.invoke(_state.value.rpcUrl) ?: return
        val st = _state.value
        if (st.directoryLoading || (st.directory != null && clock() - st.directory.atMs < MAIN_MAX_AGE_MS)) return
        _state.update { it.copy(directoryLoading = true, directoryFailed = false) }
        viewModelScope.launch {
            val d = try {
                withContext(work) { source.load() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
            _state.update { it.copy(directoryLoading = false, directoryFailed = d == null, directory = d ?: it.directory) }
        }
    }

    /** After a restart: follows a sent transaction to its end, or tells the user that the wallet's answer was lost. */
    private fun resume(p: PendingTx) {
        val sig = p.signature
        val tx = txFor?.invoke(_state.value.rpcUrl)
        if (sig == null || tx == null) {
            store.pendingTx = null
            _state.update { it.copy(interrupted = p) }
            return
        }
        _state.update { it.copy(unstake = UnstakeState.Confirming(null, sig), stack = listOf(Screen.Home, Screen.Unstake(p.stakeAccount))) }
        viewModelScope.launch {
            val outcome = try {
                withContext(work) { tx.awaitConfirmation(sig, p.lastValidBlockHeight) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Confirmation.TimedOut
            }
            store.pendingTx = null
            // Time has passed: "not found" may only mean that this RPC node keeps a short history.
            val shown = if (outcome == Confirmation.Expired) Confirmation.TimedOut else outcome
            _state.update { it.copy(unstake = UnstakeState.Done(null, sig, shown)) }
        }
    }

    /** Shows the wallet of an interrupted transaction, whose stake account tells what happened. */
    fun checkInterrupted() {
        val p = _state.value.interrupted ?: return
        _state.update { it.copy(interrupted = null) }
        check(p.wallet)
    }

    fun dismissInterrupted() = _state.update { it.copy(interrupted = null) }

    /** Address on screen, to reopen after Android stopped the app; null on the first screen. */
    val openAddress: String?
        get() = _state.value.takeIf { it.stack.size > 1 }?.report?.address

    /** Reopens what was on screen; does nothing when this view model still has its state. */
    fun restore(address: String?, wallet: String?) {
        val st = _state.value
        if (st.stack.size > 1 && st.unstake == UnstakeState.Idle || st.connectedWallet != null) return
        if (wallet != null) _state.update { it.copy(connectedWallet = wallet) }
        if (address != null && st.unstake == UnstakeState.Idle) check(address)
    }

    /** The background check may have changed the watch list while the app was open. */
    fun onResume() {
        _state.update { it.copy(watch = watch.state) }
        if (_state.value.stack.size == 1) ensureMain()
    }

    fun setAlertSettings(s: AlertSettings) {
        val next = watch.update { it.copy(settings = s) }
        _state.update { it.copy(watch = next) }
    }

    fun onAddressChange(s: String) = _state.update { it.copy(addressInput = s.trim(), addressInvalid = false) }

    /** Validates [address] (default: the input field); on success opens the report and starts loading. */
    fun check(address: String = _state.value.addressInput) {
        val a = address.trim()
        if (!Format.isValidAddress(a)) {
            _state.update { it.copy(addressInput = a, addressInvalid = true) }
            return
        }
        val recent = Format.addRecent(store.recent, a)
        store.recent = recent
        _state.update {
            it.copy(
                addressInput = a, addressInvalid = false, recent = recent,
                stack = listOf(it.stack.first(), Screen.Report),
            )
        }
        load(a, refresh = false)
    }

    /** Re-runs the current address; keeps the shown report while refreshing. */
    fun refresh() {
        when (val r = _state.value.report) {
            is ReportState.Ready -> load(r.report.wallet, refresh = true)
            is ReportState.ValidatorReady -> load(r.validator.validator.vote, refresh = true)
            is ReportState.Failed -> load(r.wallet, refresh = false)
            else -> Unit
        }
    }

    fun retry() = refresh()

    /** Mobile Wallet Adapter returned [address] (Base58): check it like a typed address. */
    fun onWalletConnected(address: String) {
        if (_state.value.mainWallet == null) setMainWallet(address)
        _state.update {
            it.copy(
                walletError = null,
                connectedWallet = address,
                proof = if ((it.proof as? ProofState.Verified)?.wallet == address) it.proof else ProofState.None,
            )
        }
        check(address)
    }

    /** True when the connected wallet may deactivate [stake] (it is the stake authority and the stake is active). */
    fun canUnstake(stake: StakeAccount): Boolean =
        txFor != null && UnstakeGate.canDeactivate(stake, _state.value.connectedWallet)

    /** Sign the shown proof message with the wallet and verify the Ed25519 signature on the device. */
    fun verifyWallet(signer: WalletSigner) {
        val p = _state.value.proof
        val (wallet, message) = when (p) {
            is ProofState.Ready -> p.wallet to p.message
            is ProofState.Failed -> p.wallet to p.message
            else -> return
        }
        if (wallet != _state.value.connectedWallet) return
        _state.update { it.copy(proof = ProofState.Signing(wallet, message)) }
        viewModelScope.launch {
            val next = try {
                val sig = signer.signMessage(wallet, message.toByteArray(Charsets.UTF_8))
                if (WalletProof.verify(wallet, message, sig)) {
                    ProofState.Verified(wallet, message, Base58.encode(sig), WalletProof.shortSignature(sig))
                } else {
                    ProofState.Failed(wallet, message, "The signature does not match this wallet's public key.")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ProofState.Failed(wallet, message, e.message ?: e.javaClass.simpleName)
            }
            _state.update { it.copy(proof = next) }
            if (next is ProofState.Verified) markVerified(wallet)
        }
    }

    /** A verified wallet is added to the watch list (stake alerts) and marked verified. */
    private fun markVerified(wallet: String) {
        val report = (_state.value.report as? ReportState.Ready)?.report?.takeIf { it.wallet == wallet }
        var full = false
        val next = watch.update { cur ->
            val e = cur.entry(wallet)
            when {
                e != null -> cur.copy(entries = cur.entries.map { if (it.address == wallet) it.copy(verified = true) else it })
                report != null -> WatchLogic.add(cur, WatchSeed.newWallet(report).copy(verified = true)) ?: cur.also { full = true }
                else -> cur
            }
        }
        _state.update { it.copy(watch = next, watchLimitHit = full) }
        if (!full) onWatchChanged(next.entries.isNotEmpty())
    }

    /** Opens the unstake review for [stakeAccount]: re-reads it, builds the transaction and simulates it. */
    fun openUnstake(stakeAccount: String) {
        val wallet = _state.value.connectedWallet ?: return
        val tx = txFor?.invoke(_state.value.rpcUrl) ?: return
        // One transaction at a time: while one is open in the wallet or being confirmed, show that one.
        val running = when (val u = _state.value.unstake) {
            is UnstakeState.Signing -> u.plan.stakeAccount
            is UnstakeState.Confirming -> store.pendingTx?.stakeAccount ?: u.plan?.stakeAccount ?: stakeAccount
            else -> null
        }
        if (running != null) return push(Screen.Unstake(running))
        _state.update { it.copy(unstake = UnstakeState.Preparing(stakeAccount), stack = it.stack + Screen.Unstake(stakeAccount)) }
        viewModelScope.launch {
            val next = try {
                UnstakeState.Review(withContext(work) { tx.prepareDeactivate(wallet, stakeAccount) })
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                UnstakeState.Failed(stakeAccount, e.message ?: e.javaClass.simpleName)
            }
            _state.update { if ((it.unstake as? UnstakeState.Preparing)?.stakeAccount == stakeAccount) it.copy(unstake = next) else it }
        }
    }

    /**
     * User confirmed the review: refresh the blockhash and simulation if the review is stale, then ask the
     * wallet to sign and send, then poll for confirmation. Refuses when the simulation failed.
     */
    fun confirmUnstake(signer: WalletSigner) {
        val review = _state.value.unstake as? UnstakeState.Review ?: return
        if (!review.plan.canSign) return
        val tx = txFor?.invoke(_state.value.rpcUrl) ?: return
        _state.update { it.copy(unstake = UnstakeState.Signing(review.plan)) }
        viewModelScope.launch {
            try {
                var plan = review.plan
                if (clock() - plan.createdAtMs > planMaxAgeMs) {
                    plan = withContext(work) { tx.prepareDeactivate(plan.wallet, plan.stakeAccount) }
                    if (!plan.canSign) {
                        _state.update { it.copy(unstake = UnstakeState.Review(plan)) }
                        return@launch
                    }
                    _state.update { it.copy(unstake = UnstakeState.Signing(plan)) }
                }
                val reviewed = plan
                store.pendingTx = PendingTx(plan.wallet, plan.stakeAccount, null, plan.lastValidBlockHeight)
                val sig = signer.signAndSend(plan.wallet) {
                    // Same transaction as reviewed, only the blockhash is newer: it is valid for about 30 seconds.
                    withContext(work) { tx.withFreshBlockhash(reviewed) }.also { plan = it }.transaction
                }
                store.pendingTx = PendingTx(plan.wallet, plan.stakeAccount, sig, plan.lastValidBlockHeight)
                _state.update { it.copy(unstake = UnstakeState.Confirming(plan, sig)) }
                val outcome = withContext(work) { tx.awaitConfirmation(sig, plan.lastValidBlockHeight) }
                store.pendingTx = null
                _state.update { it.copy(unstake = UnstakeState.Done(plan, sig, outcome)) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                store.pendingTx = null
                val reason = e.message ?: e.javaClass.simpleName
                val expired = reason.contains("blockhash", ignoreCase = true) || reason.contains("block height exceeded", ignoreCase = true)
                _state.update { it.copy(unstake = UnstakeState.Failed(review.plan.stakeAccount, reason, expired)) }
            }
        }
    }

    fun onWalletError(e: WalletError) = _state.update { it.copy(walletError = e) }

    fun isWatched(address: String): Boolean = _state.value.watch.entry(address) != null

    /** Watch / stop watching the wallet of the shown report. */
    fun toggleWatchWallet() {
        val r = (_state.value.report as? ReportState.Ready)?.report ?: return
        toggleWatch(r.wallet) { WatchSeed.newWallet(r) }
    }

    /** Watch / stop watching validator [vote] (from a wallet report or a direct validator check). */
    fun toggleWatchValidator(vote: String) {
        val (entry, epoch) = when (val r = _state.value.report) {
            is ReportState.Ready -> r.report.validators.firstOrNull { it.vote == vote } to r.report.epoch
            is ReportState.ValidatorReady -> r.validator.validator.takeIf { it.vote == vote } to r.validator.epoch
            else -> null to 0L
        }
        if (entry == null) return
        toggleWatch(vote) { WatchSeed.newValidator(entry, epoch) }
    }

    fun dismissWatchLimit() = _state.update { it.copy(watchLimitHit = false) }

    private fun toggleWatch(address: String, seed: () -> WatchEntry) {
        var full = false
        val next = watch.update { cur ->
            if (cur.entry(address) != null) {
                WatchLogic.remove(cur, address)
            } else {
                WatchLogic.add(cur, seed()) ?: cur.also { full = true }
            }
        }
        _state.update { it.copy(watch = next, watchLimitHit = full) }
        if (!full) onWatchChanged(next.entries.isNotEmpty())
    }

    /** A fresh report for a watched address re-seeds its baseline (and counts the streak for wallets). */
    private fun refreshWatch(res: CheckResult) {
        val next = watch.update { cur ->
            when (res) {
                is CheckResult.Wallet -> {
                    val e = cur.entry(res.report.wallet)?.takeIf { it.kind == WatchKind.WALLET } ?: return@update cur
                    val n = WatchSeed.refresh(e, res.report)
                    cur.copy(entries = cur.entries.map { if (it.address == n.address) n else it })
                }
                is CheckResult.Vote -> {
                    val v = res.validator
                    val e = cur.entry(v.validator.vote) ?: return@update cur
                    val n = e.copy(validators = mapOf(v.validator.vote to WatchSeed.validator(v.validator, v.epoch, e.validators[v.validator.vote])))
                    cur.copy(entries = cur.entries.map { if (it.address == n.address) n else it })
                }
            }
        }
        _state.update { it.copy(watch = next) }
    }

    fun openValidator(vote: String) = push(Screen.Validator(vote))

    /** Pops one screen, then goes to Home; returns false when already there (let the system handle back). */
    fun back(): Boolean {
        val s = _state.value
        if (s.stack.size <= 1) {
            if (s.screen == Screen.Home) return false
            selectTab(Screen.Home)
            return true
        }
        // Leaving the loaded/loading address for Home stops any work for it.
        if (s.stack.size == 2 && (s.mainWallet == null || s.report.address != s.mainWallet)) cancelLoad()
        val leaving = s.screen
        _state.update { it.copy(stack = it.stack.dropLast(1)) }
        if (leaving is Screen.Unstake) {
            val done = s.unstake as? UnstakeState.Done
            // Signing / confirming keep running (their result stays visible if reopened); other states reset.
            if (s.unstake !is UnstakeState.Signing && s.unstake !is UnstakeState.Confirming) {
                _state.update { it.copy(unstake = UnstakeState.Idle) }
            }
            if (done?.outcome == Confirmation.Confirmed) refresh()
        }
        if (_state.value.stack.size == 1) ensureMain()
        return true
    }

    fun onRpcInputChange(s: String) = _state.update { it.copy(rpcInput = s, rpcProblem = null, rpcSaved = false) }

    /** Saves the entered URL after checking that it answers and serves Solana mainnet. */
    fun saveRpc() {
        val url = _state.value.rpcInput.trim()
        if (!Format.isValidRpcUrl(url)) {
            _state.update { it.copy(rpcProblem = RpcProblem.INVALID_URL, rpcSaved = false) }
            return
        }
        val ask = genesisOf
        if (ask == null || url == DEFAULT_RPC_URL) return applyRpc(url)
        if (_state.value.rpcChecking) return
        _state.update { it.copy(rpcChecking = true, rpcProblem = null, rpcSaved = false) }
        viewModelScope.launch {
            val problem = try {
                if (withContext(work) { ask(url) } == MAINNET_GENESIS_HASH) null else RpcProblem.NOT_MAINNET
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                RpcProblem.UNREACHABLE
            }
            val current = _state.value.rpcInput.trim() == url
            _state.update { it.copy(rpcChecking = false, rpcProblem = if (current) problem else null) }
            if (problem == null && current) applyRpc(url)
        }
    }

    private fun applyRpc(url: String) {
        store.rpcUrl = url
        _state.update { it.copy(rpcUrl = url, rpcInput = url, rpcProblem = null, rpcSaved = true) }
    }

    fun resetRpc() {
        _state.update { it.copy(rpcInput = DEFAULT_RPC_URL) }
        saveRpc()
    }

    private fun push(s: Screen) = _state.update { it.copy(stack = it.stack + s) }

    private fun cancelLoad() {
        generation.incrementAndGet()
        job?.cancel()
        job = null
        _state.update { st ->
            when (val r = st.report) {
                is ReportState.Loading -> st.copy(report = ReportState.Idle)
                is ReportState.Ready -> st.copy(report = r.copy(refreshing = null))
                is ReportState.ValidatorReady -> st.copy(report = r.copy(refreshing = null))
                else -> st
            }
        }
    }

    private fun load(wallet: String, refresh: Boolean) {
        job?.cancel()
        val gen = generation.incrementAndGet()
        _state.update { st ->
            val cur = st.report
            // Another address takes the place of the wallet on Home: keep what is known about that one.
            val kept = if (st.mainWallet != null && cur.address == st.mainWallet && wallet != st.mainWallet) {
                (cur as? ReportState.Ready)?.copy(refreshing = null)?.takeIf { it.updatedAtMs != null } ?: ReportState.Idle
            } else {
                st.mainKept
            }
            st.copy(
                mainKept = kept,
                report = when {
                    refresh && cur is ReportState.Ready -> cur.copy(refreshing = Progress(), refreshError = null)
                    refresh && cur is ReportState.ValidatorReady -> cur.copy(refreshing = Progress(), refreshError = null)
                    else -> ReportState.Loading(wallet)
                },
            )
        }
        val source = sourceFor(_state.value.rpcUrl)
        job = viewModelScope.launch {
            fun live(f: (UiState) -> UiState) = _state.update { st -> if (generation.get() == gen) f(st) else st }
            val result = try {
                if (!refresh) {
                    // The last completed report of this address, if any, is there at once and works offline.
                    withContext(work) { source.saved(wallet) }?.let { s -> live { it.show(s.result, running = true, updatedAtMs = s.savedAtMs) } }
                }
                Result.success(
                    withContext(work) {
                        source.check(
                            wallet,
                            onProgress = { step -> live { it.withStep(step) } },
                            // Fills an empty screen; a complete older report is replaced only by a complete new one.
                            onPartial = { part -> live { if (it.completed()) it else it.show(part, running = true, updatedAtMs = null) } },
                        )
                    },
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
            if (generation.get() != gen) return@launch
            result.getOrNull()?.let(::refreshWatch)
            if (result.isSuccess && _state.value.directory == null) loadDirectory()
            _state.update { st ->
                result.fold(
                    onSuccess = { res -> st.show(res, running = false, updatedAtMs = clock()) },
                    onFailure = { e ->
                        val f = Texts.failureOf(e)
                        when (val cur = st.report) {
                            is ReportState.Ready -> st.copy(report = cur.copy(refreshing = null, refreshError = f))
                            is ReportState.ValidatorReady -> st.copy(report = cur.copy(refreshing = null, refreshError = f))
                            else -> st.copy(report = ReportState.Failed(wallet, f))
                        }
                    },
                )
            }
        }
    }

    private fun UiState.completed(): Boolean = when (val r = report) {
        is ReportState.Ready -> r.updatedAtMs != null
        is ReportState.ValidatorReady -> r.updatedAtMs != null
        else -> false
    }

    /** Puts [res] on screen. */
    private fun UiState.show(res: CheckResult, running: Boolean, updatedAtMs: Long?): UiState {
        val progress = when (val r = report) {
            is ReportState.Loading -> r.progress
            is ReportState.Ready -> r.refreshing
            is ReportState.ValidatorReady -> r.refreshing
            else -> null
        }.let { if (running) it ?: Progress() else null }
        val first = report is ReportState.Loading
        return when (res) {
            is CheckResult.Wallet -> copy(
                report = ReportState.Ready(res.report, progress, updatedAtMs = updatedAtMs),
                proof = proofFor(this, res.report),
            )
            // A vote account opens the validator screen directly.
            is CheckResult.Vote -> copy(
                report = ReportState.ValidatorReady(res.validator, progress, updatedAtMs = updatedAtMs),
                stack = if (first) stack.map { if (it == Screen.Report) Screen.Validator(res.validator.validator.vote) else it } else stack,
            )
        }
    }

    /** A fresh proof message once the connected wallet's report (and so the epoch) is known. */
    private fun proofFor(st: UiState, r: Report): ProofState {
        val w = st.connectedWallet ?: return st.proof
        if (r.wallet != w) return st.proof
        return when (val p = st.proof) {
            is ProofState.Verified, is ProofState.Signing -> if (p.walletOf() == w) p else ready(w, r.epoch)
            is ProofState.Ready -> if (p.wallet == w) p else ready(w, r.epoch)
            else -> ready(w, r.epoch)
        }
    }

    private fun ready(wallet: String, epoch: Long) = ProofState.Ready(wallet, WalletProof.message(wallet, epoch, nonce()))

    private fun ProofState.walletOf(): String? = when (this) {
        is ProofState.Ready -> wallet
        is ProofState.Signing -> wallet
        is ProofState.Verified -> wallet
        is ProofState.Failed -> wallet
        ProofState.None -> null
    }

    private fun UiState.withStep(step: Step): UiState = when (val r = report) {
        is ReportState.Loading -> copy(report = r.copy(progress = r.progress + step))
        is ReportState.Ready -> if (r.refreshing != null) copy(report = r.copy(refreshing = r.refreshing + step)) else this
        is ReportState.ValidatorReady -> if (r.refreshing != null) copy(report = r.copy(refreshing = r.refreshing + step)) else this
        else -> this
    }
}
