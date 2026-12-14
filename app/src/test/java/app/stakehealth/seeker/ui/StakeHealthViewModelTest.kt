package app.stakehealth.seeker.ui

import app.stakehealth.seeker.core.Health
import app.stakehealth.seeker.core.MAX_WATCHED
import app.stakehealth.seeker.core.Streak
import app.stakehealth.seeker.core.WatchEntry
import app.stakehealth.seeker.core.WatchKind
import app.stakehealth.seeker.core.WatchState
import app.stakehealth.seeker.data.MemoryWatchStore
import app.stakehealth.seeker.core.RugReport
import app.stakehealth.seeker.core.RugVerdict
import app.stakehealth.seeker.core.StakeAccount
import app.stakehealth.seeker.core.U64_MAX
import app.stakehealth.seeker.data.CheckResult
import app.stakehealth.seeker.data.ClusterStats
import app.stakehealth.seeker.data.DEFAULT_RPC_URL
import app.stakehealth.seeker.data.Report
import app.stakehealth.seeker.data.ReportError
import app.stakehealth.seeker.data.ReportSource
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
        override suspend fun report(wallet: String, onProgress: (Step) -> Unit): Report = error("unused")
        override suspend fun validator(vote: String, onProgress: (Step) -> Unit): ValidatorReport = error("unused")
        override suspend fun check(address: String, onProgress: (Step) -> Unit): CheckResult {
            calls += address
            return queue.removeFirst()(address, onProgress)
        }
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
        assertEquals(RugVerdict.SYSTEMATIC, r.validator.validator.rug!!.verdict)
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
        vm.openSettings()
        assertEquals(Screen.Settings, st.screen)
        vm.onRpcInputChange("http://insecure.example.com")
        vm.saveRpc()
        assertTrue(st.rpcInvalid)
        assertEquals(DEFAULT_RPC_URL, store.rpcUrl)

        vm.onRpcInputChange("https://rpc.example.com/?api-key=k")
        vm.saveRpc()
        assertFalse(st.rpcInvalid)
        assertTrue(st.rpcSaved)
        assertEquals("https://rpc.example.com/?api-key=k", store.rpcUrl)
        vm.back()

        source.queue += { a, _ -> CheckResult.Wallet(report(a)) }
        vm.check(WALLET)
        advanceUntilIdle()
        assertEquals(listOf("https://rpc.example.com/?api-key=k"), urls)

        vm.openSettings()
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
        val vm = StakeHealthViewModel({ source }, store, dispatcher, watch) { scheduled += it }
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
        assertEquals(RugVerdict.SYSTEMATIC, e.validators.getValue(VOTE).verdict)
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

    private companion object {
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
                    Health(10, emptyList()), 0, RugReport(emptyList(), RugVerdict.SYSTEMATIC),
                ),
            ),
            validators = emptyList(), lsts = emptyList(), warnings = emptyList(),
        )

        fun validatorReport(vote: String) = ValidatorReport(
            epoch = 1108, slotIndex = 100, slotsInEpoch = 432_000, absoluteSlot = 478_656_100, slotTimeMs = 400,
            validator = ValidatorEntry(vote, null, null, emptyList(), RugReport(emptyList(), RugVerdict.SYSTEMATIC)),
            warnings = emptyList(),
        )
    }
}
