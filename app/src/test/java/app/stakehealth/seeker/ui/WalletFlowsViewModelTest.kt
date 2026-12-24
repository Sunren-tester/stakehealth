package app.stakehealth.seeker.ui

import app.stakehealth.seeker.core.DeactivateTx
import app.stakehealth.seeker.core.Health
import app.stakehealth.seeker.core.StakeAccount
import app.stakehealth.seeker.core.TestKey
import app.stakehealth.seeker.core.U64_MAX
import app.stakehealth.seeker.data.CheckResult
import app.stakehealth.seeker.data.ClusterStats
import app.stakehealth.seeker.data.Confirmation
import app.stakehealth.seeker.data.DEFAULT_RPC_URL
import app.stakehealth.seeker.data.DeactivatePlan
import app.stakehealth.seeker.data.MemoryWatchStore
import app.stakehealth.seeker.data.Report
import app.stakehealth.seeker.data.ReportSource
import app.stakehealth.seeker.data.SimulationResult
import app.stakehealth.seeker.data.StakeEntry
import app.stakehealth.seeker.data.StakeTxSource
import app.stakehealth.seeker.data.Step
import app.stakehealth.seeker.data.ValidatorReport
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.math.BigDecimal

@OptIn(ExperimentalCoroutinesApi::class)
class WalletFlowsViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val key = TestKey(ByteArray(32) { (it * 3).toByte() })
    private val wallet = key.address
    private val stake = "CogentC52e7kktFfWHwsqSmr8LiS1yAtfqhHcftCPcBJ"
    private val vote = "5AC692spnjbegP7ttCXJEzUe8S81sLYsqJd8Ae6Zv1xU"

    private class FakeStore(override var recent: List<String> = emptyList(), override var rpcUrl: String = DEFAULT_RPC_URL) : SettingsStore {
        val saved = mutableListOf<PendingTx?>()
        override var pendingTx: PendingTx? = null
            set(v) {
                field = v
                saved += v
            }
    }

    private inner class FakeSource : ReportSource {
        override suspend fun check(address: String, onProgress: (Step) -> Unit, onPartial: (CheckResult) -> Unit): CheckResult =
            CheckResult.Wallet(makeReport(address))
    }

    private inner class FakeTx : StakeTxSource {
        var simOk = true
        var prepared = 0
        override suspend fun prepareDeactivate(wallet: String, stakeAccount: String): DeactivatePlan {
            prepared++
            val msg = DeactivateTx.message(wallet, stakeAccount, "11111111111111111111111111111111")
            return DeactivatePlan(
                wallet, stakeAccount, 5_000_000_000uL, 5_002_282_880uL, vote, 1108, 4, 5_000, "11111111111111111111111111111111", 1,
                msg, DeactivateTx.unsignedTransaction(msg),
                SimulationResult(if (simOk) null else "{\"InstructionError\":[0,\"Custom\"]}", emptyList(), 1500),
                createdAtMs = now,
            )
        }
        override suspend fun withFreshBlockhash(plan: DeactivatePlan): DeactivatePlan {
            val msg = DeactivateTx.message(plan.wallet, plan.stakeAccount, vote) // any other 32 bytes
            return plan.copy(blockhash = vote, lastValidBlockHeight = 777, message = msg, transaction = DeactivateTx.unsignedTransaction(msg))
        }
        var waitedFor = 0L
        var outcome: Confirmation = Confirmation.Confirmed
        override suspend fun awaitConfirmation(signature: String, lastValidBlockHeight: Long, timeoutMs: Long, intervalMs: Long): Confirmation {
            waitedFor = lastValidBlockHeight
            return outcome
        }
    }

    private inner class FakeSigner(val forge: Boolean = false, val failure: String? = null) : WalletSigner {
        val messages = mutableListOf<String>()
        val txs = mutableListOf<ByteArray>()
        override suspend fun signMessage(wallet: String, message: ByteArray): ByteArray {
            messages += String(message, Charsets.UTF_8)
            return key.sign(if (forge) message + 1 else message)
        }
        override suspend fun signAndSend(wallet: String, transaction: suspend () -> ByteArray): String {
            txs += transaction()
            failure?.let { throw IllegalStateException(it) }
            return "5igSig"
        }
    }

    private var now = 1_000_000L
    private val watch = MemoryWatchStore()
    private val tx = FakeTx()
    private val store = FakeStore()
    private lateinit var vm: StakeHealthViewModel
    private val st get() = vm.state.value

    @Before fun setUp() {
        Dispatchers.setMain(dispatcher)
        vm = StakeHealthViewModel(
            sourceFor = { FakeSource() }, store = store, work = dispatcher, watch = watch,
            txFor = { tx }, nonce = { "00112233aabbccdd" }, clock = { now },
        )
    }

    @After fun tearDown() = Dispatchers.resetMain()

    private fun makeReport(w: String) = Report(
        wallet = w, epoch = 1108, slotIndex = 100, slotsInEpoch = 432_000, absoluteSlot = 478_656_100,
        slotTimeMs = 400, cluster = ClusterStats(1, 0, 1, 1uL), solUsd = BigDecimal("150"), rewardsKnown = true,
        stakeAccounts = listOf(
            StakeEntry(StakeAccount(stake, vote, 5_000_000_000uL, 1uL, U64_MAX, staker = wallet, withdrawer = wallet), 5_002_282_880uL, Health(90, emptyList()), 500),
        ),
        validators = emptyList(), lsts = emptyList(), warnings = emptyList(),
    )

    @Test fun noProofOrUnstakeWithoutAConnectedWallet() = runTest(dispatcher) {
        vm.check(wallet)
        advanceUntilIdle()
        assertEquals(ProofState.None, st.proof)
        val acct = (st.report as ReportState.Ready).report.stakeAccounts.single().account
        assertFalse(vm.canUnstake(acct))
        vm.openUnstake(stake)
        assertEquals(UnstakeState.Idle, st.unstake)
    }

    @Test fun verifyWalletSignsTheShownMessageAndVerifiesIt() = runTest(dispatcher) {
        vm.onWalletConnected(wallet)
        advanceUntilIdle()
        val ready = st.proof as ProofState.Ready
        assertEquals("Stake Health: I own $wallet. Enable stake alerts. Epoch 1108. Nonce 00112233aabbccdd", ready.message)

        val signer = FakeSigner()
        vm.verifyWallet(signer)
        advanceUntilIdle()
        assertEquals(listOf(ready.message), signer.messages)
        val v = st.proof as ProofState.Verified
        assertTrue(v.shortSignature.contains("…"))
        // Added to stake alerts, marked verified.
        assertTrue(watch.state.entry(wallet)!!.verified)
        assertTrue(st.watch.entry(wallet)!!.verified)
    }

    @Test fun badSignatureIsRejected() = runTest(dispatcher) {
        vm.onWalletConnected(wallet)
        advanceUntilIdle()
        vm.verifyWallet(FakeSigner(forge = true))
        advanceUntilIdle()
        assertTrue(st.proof is ProofState.Failed)
        assertEquals(null, watch.state.entry(wallet))
    }

    @Test fun unstakeReviewThenSignAndConfirm() = runTest(dispatcher) {
        vm.onWalletConnected(wallet)
        advanceUntilIdle()
        val acct = (st.report as ReportState.Ready).report.stakeAccounts.single().account
        assertTrue(vm.canUnstake(acct))
        assertFalse(vm.canUnstake(acct.copy(staker = vote)))

        vm.openUnstake(stake)
        assertEquals(Screen.Unstake(stake), st.screen)
        advanceUntilIdle()
        val review = st.unstake as UnstakeState.Review
        val signer = FakeSigner()
        vm.confirmUnstake(signer)
        advanceUntilIdle()
        assertEquals(1, signer.txs.size)
        // The reviewed transaction with the newest blockhash, fetched when the wallet was open.
        val done = st.unstake as UnstakeState.Done
        assertTrue(signer.txs.single().contentEquals(done.plan!!.transaction))
        assertFalse(signer.txs.single().contentEquals(review.plan.transaction))
        assertEquals(DeactivateTx.message(wallet, stake, vote).toList(), done.plan!!.message.toList())
        assertEquals(777L, tx.waitedFor)
        assertEquals("5igSig", done.signature)
        assertEquals(Confirmation.Confirmed, done.outcome)
        assertEquals(1, tx.prepared)
    }

    @Test fun failedSimulationNeverReachesTheWallet() = runTest(dispatcher) {
        tx.simOk = false
        vm.onWalletConnected(wallet)
        advanceUntilIdle()
        vm.openUnstake(stake)
        advanceUntilIdle()
        val signer = FakeSigner()
        vm.confirmUnstake(signer)
        advanceUntilIdle()
        assertTrue(signer.txs.isEmpty())
        assertTrue(st.unstake is UnstakeState.Review)
    }

    @Test fun staleReviewIsRebuiltBeforeSigning() = runTest(dispatcher) {
        vm.onWalletConnected(wallet)
        advanceUntilIdle()
        vm.openUnstake(stake)
        advanceUntilIdle()
        now += 60_000
        tx.simOk = false // the fresh simulation now fails: back to review, nothing signed
        val signer = FakeSigner()
        vm.confirmUnstake(signer)
        advanceUntilIdle()
        assertEquals(2, tx.prepared)
        assertTrue(signer.txs.isEmpty())
        assertFalse((st.unstake as UnstakeState.Review).plan.canSign)
    }

    @Test fun expiredBlockhashIsExplained() = runTest(dispatcher) {
        vm.onWalletConnected(wallet)
        advanceUntilIdle()
        for ((message, expired) in listOf("Transaction simulation failed: Blockhash not found" to true, "User declined" to false)) {
            vm.openUnstake(stake)
            advanceUntilIdle()
            vm.confirmUnstake(FakeSigner(failure = message))
            advanceUntilIdle()
            assertEquals(UnstakeState.Failed(stake, message, expired), st.unstake)
        }
    }

    private fun restarted() = StakeHealthViewModel(
        sourceFor = { FakeSource() }, store = store, work = dispatcher, watch = watch, txFor = { tx }, clock = { now },
    )

    @Test fun pendingTransactionIsSavedBeforeTheWalletOpensAndClearedAtTheEnd() = runTest(dispatcher) {
        vm.onWalletConnected(wallet)
        advanceUntilIdle()
        vm.openUnstake(stake)
        advanceUntilIdle()
        vm.confirmUnstake(FakeSigner())
        advanceUntilIdle()
        assertEquals(listOf(null, "5igSig"), store.saved.take(2).map { it!!.signature })
        assertEquals(777L, store.saved[1]!!.lastValidBlockHeight)
        assertEquals(null, store.pendingTx)
    }

    @Test fun sentTransactionIsFollowedAfterARestart() = runTest(dispatcher) {
        store.pendingTx = PendingTx(wallet, stake, "5igSig", 555)
        val again = restarted()
        assertEquals(Screen.Unstake(stake), again.state.value.screen)
        advanceUntilIdle()
        assertEquals(555L, tx.waitedFor)
        assertEquals(UnstakeState.Done(null, "5igSig", Confirmation.Confirmed), again.state.value.unstake)
        assertEquals(null, store.pendingTx)
    }

    @Test fun afterARestartNotFoundIsNotCalledNotExecuted() = runTest(dispatcher) {
        store.pendingTx = PendingTx(wallet, stake, "5igSig", 555)
        tx.outcome = Confirmation.Expired
        val again = restarted()
        advanceUntilIdle()
        assertEquals(Confirmation.TimedOut, (again.state.value.unstake as UnstakeState.Done).outcome)
    }

    @Test fun lostWalletAnswerIsReported() = runTest(dispatcher) {
        store.pendingTx = PendingTx(wallet, stake, null, 1)
        val again = restarted()
        assertEquals(stake, again.state.value.interrupted!!.stakeAccount)
        again.checkInterrupted()
        advanceUntilIdle()
        assertEquals(null, again.state.value.interrupted)
        assertEquals(wallet, (again.state.value.report as ReportState.Ready).report.wallet)
    }

    @Test fun aSecondUnstakeDoesNotReplaceARunningOne() = runTest(dispatcher) {
        vm.onWalletConnected(wallet)
        advanceUntilIdle()
        vm.openUnstake(stake)
        advanceUntilIdle()
        vm.confirmUnstake(object : WalletSigner {
            override suspend fun signMessage(wallet: String, message: ByteArray) = ByteArray(64)
            override suspend fun signAndSend(wallet: String, transaction: suspend () -> ByteArray): String = kotlinx.coroutines.awaitCancellation()
        })
        advanceUntilIdle()
        vm.back()
        vm.openUnstake(vote)
        advanceUntilIdle()
        assertEquals(Screen.Unstake(stake), st.screen)
        assertTrue(st.unstake is UnstakeState.Signing)
        assertEquals(1, tx.prepared)
        vm.viewModelScope.cancel()
    }

    @Test fun reopensTheAddressAfterTheAppWasStopped() = runTest(dispatcher) {
        vm.onWalletConnected(wallet)
        advanceUntilIdle()
        val again = restarted()
        again.restore(vm.openAddress, st.connectedWallet)
        advanceUntilIdle()
        assertEquals(Screen.Report, again.state.value.screen)
        assertEquals(wallet, again.state.value.connectedWallet)
    }
}
