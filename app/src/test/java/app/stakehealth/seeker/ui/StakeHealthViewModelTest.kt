package app.stakehealth.seeker.ui

import app.stakehealth.seeker.core.Health
import app.stakehealth.seeker.core.MAX_WATCHED
import app.stakehealth.seeker.core.Streak
import app.stakehealth.seeker.core.WatchEntry
import app.stakehealth.seeker.core.WatchKind
import app.stakehealth.seeker.core.WatchState
import app.stakehealth.seeker.data.MemoryWatchStore
import app.stakehealth.seeker.core.CommissionAnalyzer
import app.stakehealth.seeker.core.CommissionPattern
import app.stakehealth.seeker.core.StakeAccount
import app.stakehealth.seeker.core.U64_MAX
import app.stakehealth.seeker.data.CheckResult
import app.stakehealth.seeker.data.ClusterStats
import app.stakehealth.seeker.data.DEFAULT_RPC_URL
import app.stakehealth.seeker.data.Report
import app.stakehealth.seeker.data.ReportError
import app.stakehealth.seeker.data.ReportSource
import app.stakehealth.seeker.data.ReportStage
import app.stakehealth.seeker.data.SavedCheck
import app.stakehealth.seeker.data.MAINNET_GENESIS_HASH
import app.stakehealth.seeker.data.RpcError
import app.stakehealth.seeker.data.StakeEntry
import app.stakehealth.seeker.data.Step
import app.stakehealth.seeker.data.ValidatorEntry
import app.stakehealth.seeker.data.ValidatorReport
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.math.BigDecimal

@OptIn(ExperimentalCoroutinesApi::class)
class StakeHealthViewModelTest {
    private val dispatcher = StandardTestDispatcher()

    private class FakeStore(override var recent: List<String> = emptyList(), override var rpcUrl: String = DEFAULT_RPC_URL) : SettingsStore

    /** Answers each check with the next queued behaviour; records calls and the RPC URL used. */
    private class FakeSource : ReportSource {
        val queue = ArrayDeque<suspend (String, (Step) -> Unit) -> CheckResult>()
        val calls = mutableListOf<String>()
        var saved: SavedCheck? = null
        var partial: (CheckResult) -> Unit = {}
        override suspend fun check(address: String, onProgress: (Step) -> Unit, onPartial: (CheckResult) -> Unit): CheckResult {
            calls += address
            partial = onPartial
            return queue.removeFirst()(address, onProgress)
        }
        override suspend fun saved(address: String): SavedCheck? = saved
    }

    private val store = FakeStore()
    private val source = FakeSource()
    private val urls = mutableListOf<String>()
    private lateinit var vm: StakeHealthViewModel

    @Before fun setUp() {
        Dispatchers.setMain(dispatcher)
        vm = StakeHealthViewModel(sourceFor = { urls += it; source }, store = store, work = dispatcher)
    }

    @After fun tearDown() = Dispatchers.resetMain()

    private val st get() = vm.state.value

    @Test fun invalidAddressStaysOnHomeWithError() = runTest(dispatcher) {
        vm.onAddressChange("  not-an-address ")
        vm.check()
        assertTrue(st.addressInvalid)
        assertEquals(listOf(Screen.Home), st.stack)
        assertEquals(ReportState.Idle, st.report)
        assertTrue(source.calls.isEmpty())
        vm.onAddressChange(WALLET)
        assertFalse(st.addressInvalid)
    }

    @Test fun walletCheckShowsProgressThenReport() = runTest(dispatcher) {
        val gate = CompletableDeferred<Unit>()
        source.queue += { a, p ->
            p(Step.EpochAndValidators); p(Step.StakeAccounts(2)); p(Step.ValidatorHistory(1, 2))
            gate.await()
            CheckResult.Wallet(report(a))
        }
        vm.onAddressChange(WALLET)
        vm.check()
        assertEquals(listOf(Screen.Home, Screen.Report), st.stack)
        assertEquals(listOf(WALLET), st.recent)
        assertEquals(listOf(WALLET), store.recent)
        runCurrent()
        val loading = st.report as ReportState.Loading
        assertEquals(WALLET, loading.wallet)
        assertEquals(listOf(Step.EpochAndValidators, Step.StakeAccounts(2), Step.ValidatorHistory(1, 2)), loading.progress.steps)
        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(WALLET, (st.report as ReportState.Ready).report.wallet)
        assertEquals(listOf(DEFAULT_RPC_URL), urls)
    }

    @Test fun voteAccountOpensValidatorScreenDirectly() = runTest(dispatcher) {
        source.queue += { a, _ -> CheckResult.Vote(validatorReport(a)) }
        vm.check(VOTE)
        advanceUntilIdle()
        assertEquals(listOf(Screen.Home, Screen.Validator(VOTE)), st.stack)
        val r = st.report as ReportState.ValidatorReady
        assertEquals(PATTERN, r.validator.validator.commission!!.pattern)
        // Refresh keeps the validator on screen and re-checks the same address.
        source.queue += { a, _ -> CheckResult.Vote(validatorReport(a)) }
        vm.refresh()
        assertTrue((st.report as ReportState.ValidatorReady).refreshing != null)
        advanceUntilIdle()
        assertEquals(listOf(VOTE, VOTE), source.calls)
        assertNull((st.report as ReportState.ValidatorReady).refreshing)
        assertEquals(listOf(Screen.Home, Screen.Validator(VOTE)), st.stack)
        assertTrue(vm.back())
        assertEquals(listOf(Screen.Home), st.stack)
    }

    @Test fun errorsBecomeFailuresAndRetryRecovers() = runTest(dispatcher) {
        source.queue += { _, _ -> throw ReportError.TooManyStakeAccounts(512) }
        vm.check(WALLET)
        advanceUntilIdle()
        assertEquals(ReportState.Failed(WALLET, Failure.TooManyStakeAccounts(512)), st.report)

        source.queue += { _, _ -> throw RpcError.RateLimited(null) }
        vm.retry()
        advanceUntilIdle()
        assertEquals(ReportState.Failed(WALLET, Failure.RateLimited), st.report)

        source.queue += { _, _ -> throw RpcError.Network("getEpochInfo: HTTP 503") }
        vm.retry()
        advanceUntilIdle()
        assertEquals(ReportState.Failed(WALLET, Failure.Network("getEpochInfo: HTTP 503")), st.report)

        source.queue += { a, _ -> CheckResult.Wallet(report(a)) }
        vm.retry()
        advanceUntilIdle()
        assertTrue(st.report is ReportState.Ready)
    }

    @Test fun failedRefreshKeepsTheOldReport() = runTest(dispatcher) {
        source.queue += { a, _ -> CheckResult.Wallet(report(a)) }
        vm.check(WALLET)
        advanceUntilIdle()
        source.queue += { _, p -> p(Step.TokenPrices); throw RpcError.Network("offline") }
        vm.refresh()
        runCurrent()
        val r = st.report as ReportState.Ready
        assertNull(r.refreshing)
        assertEquals(Failure.Network("offline"), r.refreshError)
        assertEquals(WALLET, r.report.wallet)
    }

    @Test fun backWhileLoadingCancelsAndIgnoresLateResults() = runTest(dispatcher) {
        val gate = CompletableDeferred<Unit>()
        var progress: ((Step) -> Unit)? = null
        source.queue += { a, p -> progress = p; gate.await(); CheckResult.Wallet(report(a)) }
        vm.check(WALLET)
        runCurrent()
        assertTrue(vm.back())
        assertEquals(listOf(Screen.Home), st.stack)
        assertEquals(ReportState.Idle, st.report)
        progress!!(Step.TokenPrices) // late callback from the cancelled run
        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(ReportState.Idle, st.report)
        assertFalse(vm.back())
    }

    @Test fun validatorNavigationFromAReport() = runTest(dispatcher) {
        source.queue += { a, _ -> CheckResult.Wallet(report(a)) }
        vm.check(WALLET)
        advanceUntilIdle()
        vm.openValidator(VOTE)
        assertEquals(Screen.Validator(VOTE), st.screen)
        assertTrue(vm.back())
        assertEquals(Screen.Report, st.screen)
        assertTrue(st.report is ReportState.Ready) // going back to the report does not drop it
    }

    @Test fun recentAddressesAreCappedAtFive() = runTest(dispatcher) {
        val addrs = listOf(WALLET, VOTE, A3, A4, A5, A6)
        addrs.forEach { a ->
            source.queue += { x, _ -> CheckResult.Wallet(report(x)) }
            vm.check(a)
            advanceUntilIdle()
        }
        assertEquals(addrs.reversed().take(5), st.recent)
        assertEquals(st.recent, store.recent)
    }

    @Test fun rpcSettingsValidateAndPersistAndAreUsedForTheNextCheck() = runTest(dispatcher) {
        vm.selectTab(Screen.Settings)
        assertEquals(Screen.Settings, st.screen)
        vm.onRpcInputChange("http://insecure.example.com")
        vm.saveRpc()
        assertEquals(RpcProblem.INVALID_URL, st.rpcProblem)
        assertEquals(DEFAULT_RPC_URL, store.rpcUrl)

        vm.onRpcInputChange("https://rpc.example.com/?api-key=k")
        vm.saveRpc()
        assertNull(st.rpcProblem)
        assertTrue(st.rpcSaved)
        assertEquals("https://rpc.example.com/?api-key=k", store.rpcUrl)
        vm.back()

        source.queue += { a, _ -> CheckResult.Wallet(report(a)) }
        vm.check(WALLET)
        advanceUntilIdle()
        assertEquals(listOf("https://rpc.example.com/?api-key=k"), urls)

        vm.selectTab(Screen.Settings)
        vm.resetRpc()
        assertEquals(DEFAULT_RPC_URL, store.rpcUrl)
    }

    @Test fun stateIsRestoredFromTheStore() {
        val vm2 = StakeHealthViewModel({ source }, FakeStore(listOf(WALLET), "https://x.example"), dispatcher)
        assertEquals(listOf(WALLET), vm2.state.value.recent)
        assertEquals("https://x.example", vm2.state.value.rpcUrl)
        assertEquals("https://x.example", vm2.state.value.rpcInput)
    }

    @Test fun watchToggleSeedsPersistsAndSchedules() = runTest(dispatcher) {
        val watch = MemoryWatchStore()
        val scheduled = mutableListOf<Boolean>()
        val vm = StakeHealthViewModel({ source }, store, dispatcher, watch, onWatchChanged = { scheduled += it })
        source.queue += { a, _ -> CheckResult.Wallet(report(a)) }
        vm.check(WALLET)
        advanceUntilIdle()

        vm.toggleWatchWallet()
        val e = vm.state.value.watch.entry(WALLET)!!
        assertEquals(WatchKind.WALLET, e.kind)
        // The only account scores 10: not healthy, streak 0 for this epoch.
        assertEquals(Streak(0, 1108), e.streak)
        assertEquals(e, watch.state.entry(WALLET))
        assertEquals(listOf(true), scheduled)

        vm.toggleWatchWallet()
        assertNull(vm.state.value.watch.entry(WALLET))
        assertEquals(listOf(true, false), scheduled)
    }

    @Test fun watchListIsLimitedToFive() = runTest(dispatcher) {
        val full = WatchState((1..MAX_WATCHED).map { WatchEntry("X$it", WatchKind.WALLET) })
        val vm = StakeHealthViewModel({ source }, store, dispatcher, MemoryWatchStore(full))
        source.queue += { a, _ -> CheckResult.Wallet(report(a)) }
        vm.check(WALLET)
        advanceUntilIdle()
        vm.toggleWatchWallet()
        assertTrue(vm.state.value.watchLimitHit)
        assertNull(vm.state.value.watch.entry(WALLET))
        vm.dismissWatchLimit()
        assertFalse(vm.state.value.watchLimitHit)
    }

    @Test fun recheckOfWatchedWalletUpdatesStreak() = runTest(dispatcher) {
        val watch = MemoryWatchStore(WatchState(listOf(WatchEntry(WALLET, WatchKind.WALLET, streak = Streak(3, 1107)))))
        val vm = StakeHealthViewModel({ source }, store, dispatcher, watch)
        source.queue += { a, _ -> CheckResult.Wallet(report(a)) }
        vm.check(WALLET)
        advanceUntilIdle()
        // Score 10 < 80: reset.
        assertEquals(Streak(0, 1108), watch.state.entry(WALLET)!!.streak)
        assertEquals(Streak(0, 1108), vm.state.value.watch.entry(WALLET)!!.streak)
    }

    @Test fun validatorCanBeWatched() = runTest(dispatcher) {
        val vm = StakeHealthViewModel({ source }, store, dispatcher, MemoryWatchStore())
        source.queue += { a, _ -> CheckResult.Vote(validatorReport(a)) }
        vm.check(VOTE)
        advanceUntilIdle()
        vm.toggleWatchValidator(VOTE)
        val e = vm.state.value.watch.entry(VOTE)!!
        assertEquals(WatchKind.VALIDATOR, e.kind)
        assertEquals(PATTERN, e.validators.getValue(VOTE).pattern)
    }

    @Test fun walletConnectChecksTheAddressAndErrorsAreShown() = runTest(dispatcher) {
        vm.onWalletError(WalletError.NO_WALLET)
        assertEquals(WalletError.NO_WALLET, st.walletError)
        source.queue += { a, _ -> CheckResult.Wallet(report(a)) }
        vm.onWalletConnected(WALLET)
        advanceUntilIdle()
        assertNull(st.walletError)
        assertEquals(listOf(WALLET), source.calls)
        assertEquals(listOf(Screen.Home, Screen.Report), st.stack)
    }

    @Test fun savedReportShowsAtOnceAndIsReplacedByTheNewOne() = runTest(dispatcher) {
        val gate = CompletableDeferred<Unit>()
        source.saved = SavedCheck(CheckResult.Wallet(report(WALLET).copy(epoch = 1107)), 42)
        source.queue += { a, _ -> gate.await(); CheckResult.Wallet(report(a)) }
        vm.check(WALLET)
        runCurrent()
        val shown = st.report as ReportState.Ready
        assertEquals(1107L, shown.report.epoch)
        assertEquals(42L, shown.updatedAtMs)
        assertTrue(shown.refreshing != null)
        // An unfinished report does not replace a complete one.
        source.partial(CheckResult.Wallet(report(WALLET).copy(stage = ReportStage.BASIC)))
        assertEquals(1107L, (st.report as ReportState.Ready).report.epoch)
        gate.complete(Unit)
        advanceUntilIdle()
        val done = st.report as ReportState.Ready
        assertEquals(1108L, done.report.epoch)
        assertNull(done.refreshing)
    }

    @Test fun offlineKeepsTheSavedReport() = runTest(dispatcher) {
        source.saved = SavedCheck(CheckResult.Wallet(report(WALLET)), 42)
        source.queue += { _, _ -> throw RpcError.Network("no network") }
        vm.check(WALLET)
        advanceUntilIdle()
        val r = st.report as ReportState.Ready
        assertEquals(42L, r.updatedAtMs)
        assertEquals(Failure.Network("no network"), r.refreshError)
    }

    @Test fun partialReportFillsUpWithoutMovingTheUser() = runTest(dispatcher) {
        val gate = CompletableDeferred<Unit>()
        source.queue += { a, p -> p(Step.Rewards); gate.await(); CheckResult.Wallet(report(a)) }
        vm.check(WALLET)
        runCurrent()
        source.partial(CheckResult.Wallet(report(WALLET).copy(stage = ReportStage.BASIC)))
        val part = st.report as ReportState.Ready
        assertNull(part.updatedAtMs)
        assertEquals(listOf(Step.Rewards), part.refreshing!!.steps)
        vm.openValidator(VOTE)
        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(Screen.Validator(VOTE), st.screen)
        assertEquals(ReportStage.FULL, (st.report as ReportState.Ready).report.stage)
        assertTrue((st.report as ReportState.Ready).updatedAtMs != null)
    }

    @Test fun customRpcMustServeMainnet() = runTest(dispatcher) {
        var answer: () -> String = { "EtWTRABZaYq6iMfeYKouRu166VU2xqa1wcaWoxPkrZBG" } // devnet
        val vm = StakeHealthViewModel({ source }, store, dispatcher, genesisOf = { answer() })
        fun save() { vm.onRpcInputChange("https://rpc.example.com"); vm.saveRpc(); dispatcher.scheduler.advanceUntilIdle() }
        save()
        assertEquals(RpcProblem.NOT_MAINNET, vm.state.value.rpcProblem)
        assertEquals(DEFAULT_RPC_URL, store.rpcUrl)
        answer = { throw RpcError.Network("HTTP 404") }
        save()
        assertEquals(RpcProblem.UNREACHABLE, vm.state.value.rpcProblem)
        answer = { MAINNET_GENESIS_HASH }
        save()
        assertTrue(vm.state.value.rpcSaved)
        assertEquals("https://rpc.example.com", store.rpcUrl)
    }

    private companion object {
        val PATTERN = CommissionPattern(listOf(1105, 1106, 1107), 10_000, 0, confirmedByPayout = true)
        const val WALLET = "DFqMwGUvGdeAhDdXFntvWKAk7eaupDrKdXimNUeCNryG"
        const val VOTE = "5AC692spnjbegP7ttCXJEzUe8S81sLYsqJd8Ae6Zv1xU"
        const val A3 = "he1iusunGwqrNtafDtLdhsUQDFvo13z9sUa36PauBtk"
        const val A4 = "CogentC52e7kktFfWHwsqSmr8LiS1yAtfqhHcftCPcBJ"
        const val A5 = "49DJjUX3cwFvaZD5rCAwubiz7qdRWDez9xmB381XdHru"
        const val A6 = "11111111111111111111111111111111"

        fun report(wallet: String) = Report(
            wallet = wallet, epoch = 1108, slotIndex = 100, slotsInEpoch = 432_000, absoluteSlot = 478_656_100,
            slotTimeMs = 400, cluster = ClusterStats(1, 0, 1, 1uL), solUsd = BigDecimal("150"), rewardsKnown = true,
            stakeAccounts = listOf(
                StakeEntry(
                    StakeAccount("S1", VOTE, 1_000_000_000uL, 1uL, U64_MAX), 1_002_282_880uL,
                    Health(10, emptyList()), 0,
                ),
            ),
            validators = emptyList(), lsts = emptyList(), warnings = emptyList(),
        )

        fun validatorReport(vote: String) = ValidatorReport(
            epoch = 1108, slotIndex = 100, slotsInEpoch = 432_000, absoluteSlot = 478_656_100, slotTimeMs = 400,
            validator = ValidatorEntry(
                vote, null, null, CommissionAnalyzer.assess(1108, 0, emptyList(), null, null, PATTERN),
            ),
            warnings = emptyList(),
        )
    }

    /** A store with a wallet on Home. */
    private class HomeStore(override var mainWallet: String?) : SettingsStore {
        override var recent = emptyList<String>()
        override var rpcUrl = DEFAULT_RPC_URL
        override var hidden = false
    }

    private var now = 1_000_000_000L
    private fun homeVm(home: HomeStore) = StakeHealthViewModel(sourceFor = { source }, store = home, work = dispatcher, clock = { now })
    private val UiState.homeWallet get() = (main as ReportState.Ready).report.wallet

    @Test fun walletOnHomeLoadsAtStartWithoutLeavingHome() = runTest(dispatcher) {
        source.queue += { a, _ -> CheckResult.Wallet(report(a)) }
        val v = homeVm(HomeStore(WALLET))
        advanceUntilIdle()
        assertEquals(WALLET, v.state.value.homeWallet)
        assertEquals(listOf(Screen.Home), v.state.value.stack)
        // Recent enough: changing tabs reads nothing again; later it does.
        v.selectTab(Screen.Rewards)
        advanceUntilIdle()
        assertEquals(1, source.calls.size)
        now += 11 * 60_000
        source.queue += { a, _ -> CheckResult.Wallet(report(a)) }
        v.selectTab(Screen.Home)
        advanceUntilIdle()
        assertEquals(2, source.calls.size)
    }

    @Test fun anotherAddressDoesNotReplaceTheWalletOnHome() = runTest(dispatcher) {
        source.queue += { a, _ -> CheckResult.Wallet(report(a)) }
        val v = homeVm(HomeStore(WALLET))
        advanceUntilIdle()
        source.queue += { a, _ -> CheckResult.Vote(validatorReport(a)) }
        v.selectTab(Screen.Validators)
        v.check(VOTE)
        advanceUntilIdle()
        assertEquals(listOf(Screen.Validators, Screen.Validator(VOTE)), v.state.value.stack)
        assertEquals(WALLET, v.state.value.homeWallet)
        assertTrue(v.back())
        assertEquals(Screen.Validators, v.state.value.screen)
        v.openMainReport()
        assertEquals(WALLET, (v.state.value.report as ReportState.Ready).report.wallet)
        assertEquals(2, source.calls.size)
    }

    @Test fun backFromATabLeadsToHomeFirst() = runTest(dispatcher) {
        vm.selectTab(Screen.Rewards)
        assertTrue(vm.back())
        assertEquals(Screen.Home, st.screen)
        assertFalse(vm.back())
    }

    @Test fun walletOnHomeCanBeRemovedAndStaysRemoved() = runTest(dispatcher) {
        source.queue += { a, _ -> CheckResult.Wallet(report(a)) }
        val home = HomeStore(WALLET)
        val v = homeVm(home)
        advanceUntilIdle()
        v.selectTab(Screen.Settings)
        v.setMainWallet(null)
        assertEquals("", home.mainWallet)
        assertNull(homeVm(home).state.value.mainWallet)
        assertEquals(ReportState.Idle, v.state.value.main)
    }

    @Test fun hidingAmountsIsRemembered() = runTest(dispatcher) {
        val home = HomeStore(null)
        homeVm(home).toggleHidden()
        assertTrue(home.hidden && homeVm(home).state.value.hidden)
    }
}
