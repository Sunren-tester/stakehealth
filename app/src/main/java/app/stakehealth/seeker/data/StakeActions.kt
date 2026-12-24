package app.stakehealth.seeker.data

import app.stakehealth.seeker.core.CLOCK_SYSVAR
import app.stakehealth.seeker.core.DEFAULT_SLOT_MS
import app.stakehealth.seeker.core.DeactivateTx
import app.stakehealth.seeker.core.STAKE_PROGRAM
import app.stakehealth.seeker.core.UnstakeGate
import app.stakehealth.seeker.core.parseStake
import kotlinx.coroutines.delay

/** Everything shown on the review screen before the wallet is asked to sign, plus the exact bytes. */
data class DeactivatePlan(
    val wallet: String,
    val stakeAccount: String,
    /** Delegated stake being deactivated (lamports). */
    val stakeLamports: ULong,
    /** Total balance of the stake account (lamports). */
    val balanceLamports: ULong,
    val voter: String?,
    val epoch: Long,
    /** Hours until the current epoch ends (when the stake becomes withdrawable), rounded up; null if unknown. */
    val hoursLeft: Long?,
    val feeLamports: Long,
    val blockhash: String,
    val lastValidBlockHeight: Long,
    /** Serialized legacy message (what the wallet signs). */
    val message: ByteArray,
    /** Wire transaction with an empty signature slot (what is simulated and sent to the wallet). */
    val transaction: ByteArray,
    val simulation: SimulationResult,
    val createdAtMs: Long,
) {
    val canSign: Boolean get() = simulation.ok

    /** The instruction in plain terms, for the "what will be signed" list. */
    val accounts: List<Pair<String, String>>
        get() = listOf(
            "Stake account (writable)" to stakeAccount,
            "Clock sysvar (read-only)" to CLOCK_SYSVAR,
            "Stake authority, fee payer (signer)" to wallet,
        )
    val programId: String get() = STAKE_PROGRAM
}

class DeactivateRefused(message: String) : Exception(message)

sealed interface Confirmation {
    data object Confirmed : Confirmation
    data class Failed(val err: String) : Confirmation
    data object TimedOut : Confirmation

    /** The blockhash expired before the transaction got into a block: it can no longer be executed. */
    data object Expired : Confirmation
}

/** Anything that prepares and tracks the deactivate transaction (the real [StakeActions] or a test fake). */
interface StakeTxSource {
    suspend fun prepareDeactivate(wallet: String, stakeAccount: String): DeactivatePlan

    /** [plan] with the newest blockhash, everything else unchanged. Called while the wallet is already open. */
    suspend fun withFreshBlockhash(plan: DeactivatePlan): DeactivatePlan

    suspend fun awaitConfirmation(
        signature: String, lastValidBlockHeight: Long, timeoutMs: Long = 60_000, intervalMs: Long = 2_000,
    ): Confirmation
}

/** Builds, simulates and tracks the "Unstake (deactivate)" transaction. Never signs: the wallet does. */
class StakeActions(private val rpc: SolanaRpc, private val now: () -> Long = System::currentTimeMillis) : StakeTxSource {

    /**
     * Re-reads [stakeAccount] from chain, checks [wallet] is its stake authority and the stake is delegated and
     * not deactivating, then builds the transaction with a fresh blockhash and simulates it.
     */
    override suspend fun prepareDeactivate(wallet: String, stakeAccount: String): DeactivatePlan {
        val raw = rpc.getAccount(stakeAccount) ?: throw DeactivateRefused("Stake account not found")
        if (raw.owner != STAKE_PROGRAM) throw DeactivateRefused("Not a stake account")
        val acct = parseStake(stakeAccount, raw.data) ?: throw DeactivateRefused("Stake account could not be decoded")
        if (!UnstakeGate.canDeactivate(acct, wallet)) {
            throw DeactivateRefused(
                if (acct.staker != wallet) "The connected wallet is not the stake authority of this account" else "This stake is not active",
            )
        }
        val balance = raw.lamports
        val ei = rpc.getEpochInfo()
        val slotMs = measuredSlotMs() ?: DEFAULT_SLOT_MS
        val bh = rpc.getLatestBlockhash()
        val message = DeactivateTx.message(wallet, stakeAccount, bh.blockhash)
        val tx = DeactivateTx.unsignedTransaction(message)
        val sim = rpc.simulateTransaction(tx)
        val msLeft = (ei.slotsInEpoch - ei.slotIndex).coerceAtLeast(0) * slotMs
        return DeactivatePlan(
            wallet = wallet, stakeAccount = stakeAccount, stakeLamports = acct.stakeLamports, balanceLamports = balance,
            voter = acct.voter, epoch = ei.epoch, hoursLeft = (msLeft + 3_599_999) / 3_600_000,
            feeLamports = DeactivateTx.fee(message), blockhash = bh.blockhash, lastValidBlockHeight = bh.lastValidBlockHeight,
            message = message, transaction = tx, simulation = sim, createdAtMs = now(),
        )
    }

    private suspend fun measuredSlotMs(): Long? =
        try {
            averageSlotMillis(rpc.getRecentPerformanceSamples(5))
        } catch (e: RpcError) {
            null
        }

    override suspend fun withFreshBlockhash(plan: DeactivatePlan): DeactivatePlan {
        val bh = rpc.getLatestBlockhash()
        val message = DeactivateTx.message(plan.wallet, plan.stakeAccount, bh.blockhash)
        return plan.copy(
            blockhash = bh.blockhash, lastValidBlockHeight = bh.lastValidBlockHeight,
            message = message, transaction = DeactivateTx.unsignedTransaction(message),
        )
    }

    /**
     * Polls `getSignatureStatuses` every [intervalMs] until confirmed or failed, [timeoutMs] passes, or the block
     * height is past [lastValidBlockHeight] (with one more status check after that, so a late success is not missed).
     */
    override suspend fun awaitConfirmation(signature: String, lastValidBlockHeight: Long, timeoutMs: Long, intervalMs: Long): Confirmation {
        val end = now() + timeoutMs
        while (true) {
            // Read before the status: a transaction in the last valid block is then still seen by the status check.
            val height = try {
                rpc.getBlockHeight()
            } catch (e: RpcError) {
                null
            }
            var answered = true
            val s = try {
                rpc.getSignatureStatus(signature)
            } catch (e: RpcError) {
                answered = false
                null
            }
            if (s?.err != null) return Confirmation.Failed(s.err)
            if (s?.confirmed == true) return Confirmation.Confirmed
            if (answered && s == null && height != null && height > lastValidBlockHeight) return Confirmation.Expired
            if (now() >= end) return Confirmation.TimedOut
            delay(intervalMs)
        }
    }
}
