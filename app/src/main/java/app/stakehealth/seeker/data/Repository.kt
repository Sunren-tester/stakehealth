package app.stakehealth.seeker.data

import app.stakehealth.seeker.core.Base58
import app.stakehealth.seeker.core.ChargedGap
import app.stakehealth.seeker.core.CommissionAnalyzer
import app.stakehealth.seeker.core.CommissionAssessment
import app.stakehealth.seeker.core.CommissionHistory
import app.stakehealth.seeker.core.EpochPayout
import app.stakehealth.seeker.core.FIRST_LAMPORT_CREDITS_EPOCH
import app.stakehealth.seeker.core.Health
import app.stakehealth.seeker.core.Rewards
import app.stakehealth.seeker.core.StakeRewards
import app.stakehealth.seeker.core.applyCommission
import app.stakehealth.seeker.core.epochOf
import app.stakehealth.seeker.core.LastReward
import app.stakehealth.seeker.core.StakeAccount
import app.stakehealth.seeker.core.VOTE_PROGRAM_ID
import app.stakehealth.seeker.core.Validator
import app.stakehealth.seeker.core.VoteAccount
import app.stakehealth.seeker.core.assess
import app.stakehealth.seeker.core.medianPerf
import app.stakehealth.seeker.core.parseCommissionHistory
import app.stakehealth.seeker.core.parseVoteAccount
import app.stakehealth.seeker.core.superminority
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import java.util.concurrent.atomic.AtomicInteger

/** Wallets with more stake accounts than this are stake pools or custodians, not people. */
const val MAX_STAKE_ACCOUNTS = 200

/** Withdraw-authority signatures read per validator for the commission history. */
const val HISTORY_SIGNATURE_LIMIT = 25

/** To date an account that was paid nothing: transactions read per account, and accounts per report. */
const val AGE_SIGNATURE_LIMIT = 100
const val AGE_ACCOUNT_LIMIT = 10

/** Closed epochs whose payouts are read (`getVoteAccounts` returns credits for the last five epochs). */
const val PAYOUT_EPOCHS = 4

/** With more addresses than this, payouts of the older epochs are read for validators only. */
const val PAYOUT_FULL_LIMIT = 2 * INFLATION_REWARD_BATCH

/** Reasons [Repository.report] refuses a wallet. */
sealed class ReportError(message: String) : Exception(message) {
    class InvalidAddress(val address: String) : ReportError("Not a Solana address: $address")
    class TooManyStakeAccounts(val count: Int) : ReportError(
        "This wallet controls $count stake accounts (limit $MAX_STAKE_ACCOUNTS). " +
            "It looks like a stake pool or custodian, not a personal wallet; Stake Health does not scan those.",
    )
}

/** Progress of [Repository.report], reported as each phase starts or advances (from any thread). */
sealed class Step {
    /** Epoch info, vote accounts, cluster stats. */
    data object EpochAndValidators : Step()

    /** Stake accounts found for the wallet ([count] is known before their data is downloaded). */
    data class StakeAccounts(val count: Int) : Step()

    /** Last epoch's rewards (slow on public RPC: 8–30 s). */
    data object Rewards : Step()

    /** Commission history read for [done] of [total] validators. */
    data class ValidatorHistory(val done: Int, val total: Int) : Step()

    /** CoinGecko / GeckoTerminal prices for SOL and the wallet's tokens. */
    data object TokenPrices : Step()
}

/** How much of a report has been read. Later stages only add to earlier ones. */
enum class ReportStage {
    /** Accounts, displayed commission and voting state; commission not checked yet. */
    BASIC,

    /** Plus payouts: rewards received and the commission actually charged. */
    PAYOUTS,

    /** Plus commission transactions. */
    FULL,
}

/** A validator checked directly by its vote account (no wallet involved). */
data class ValidatorReport(
    val epoch: Long,
    val slotIndex: Long,
    val slotsInEpoch: Long,
    val absoluteSlot: Long,
    val slotTimeMs: Long?,
    val validator: ValidatorEntry,
    val warnings: List<String>,
    val stage: ReportStage = ReportStage.FULL,
)

/** What an address entered on Home turned out to be. */
sealed interface CheckResult {
    data class Wallet(val report: Report) : CheckResult
    data class Vote(val validator: ValidatorReport) : CheckResult
}

/** A report rebuilt from answers saved on the phone at [savedAtMs]. */
data class SavedCheck(val result: CheckResult, val savedAtMs: Long)

/** Anything that builds reports (the real [Repository] or a fake in tests). */
interface ReportSource {
    /**
     * Wallet or vote account? A vote account (owned by the vote program) gets a [CheckResult.Vote]; anything else
     * (including an account that does not exist yet) is treated as a wallet. [onPartial] receives earlier stages of the
     * same report. Both callbacks may come from any thread.
     */
    suspend fun check(address: String, onProgress: (Step) -> Unit = {}, onPartial: (CheckResult) -> Unit = {}): CheckResult

    /** The last completed check of [address], without any network request; null if there is none. */
    suspend fun saved(address: String): SavedCheck? = null
}

data class ClusterStats(
    val validators: Int,
    val delinquent: Int,
    val superminoritySize: Int,
    /** Median credits per staked SOL (see core `medianPerf`). */
    val medianPerf: ULong,
)

/** One of the user's stake accounts with its score and its validator's state. */
data class StakeEntry(
    val account: StakeAccount,
    /** Total balance of the stake account (delegation + rent reserve + undelegated rewards). */
    val lamports: ULong,
    val health: Health,
    /** Commission the validator displays now, basis points; null if unknown or not delegated. */
    val displayedBps: Int?,
    /** Commission check of the validator; null if not delegated or not read yet. */
    val commission: CommissionAssessment? = null,
    /** Rewards of the last closed epochs; null if the account was not active in them or they are not read yet. */
    val rewards: StakeRewards? = null,
)

/** One distinct validator the wallet delegates to. */
data class ValidatorEntry(
    val vote: String,
    /** From `getVoteAccounts`; null if the vote account is not listed (closed or unknown). */
    val info: VoteAccountInfo?,
    /** Decoded on-chain vote account; null if missing or undecodable. */
    val voteAccount: VoteAccount?,
    /** What is known about its commission; null while not read yet. */
    val commission: CommissionAssessment? = null,
    /** Commission transactions found in the withdraw authority's last [HISTORY_SIGNATURE_LIMIT] signatures. */
    val history: CommissionHistory? = null,
    /** Why the history is missing or incomplete, if it is. */
    val error: String? = null,
)

/**
 * A token holding that trades as a liquid staking token, with an exit check.
 *
 * [estimatedPriceImpact] is an **estimate**: it models the top SOL pool as a constant-product (x·y=k)
 * pool whose SOL side is half of [topPoolReserveUsd], ignoring fees, concentrated liquidity, other pools
 * and routers. Real impact can be lower (aggregators split routes) or higher (CLMM ranges).
 */
data class LstHolding(
    val mint: String,
    val symbol: String?,
    val name: String?,
    val amount: BigDecimal,
    val priceInSol: BigDecimal,
    val priceUsd: BigDecimal?,
    val valueUsd: BigDecimal?,
    val topPoolName: String?,
    val topPoolReserveUsd: BigDecimal?,
    /** Fraction (0.01 = 1%); null when value or reserve is unknown. */
    val estimatedPriceImpact: BigDecimal?,
    /** True when [estimatedPriceImpact] exceeds [ExitCheck.IMPACT_FLAG] or no reserve is known. */
    val exitRisk: Boolean,
)

data class Report(
    val wallet: String,
    val epoch: Long,
    val slotIndex: Long,
    val slotsInEpoch: Long,
    val absoluteSlot: Long,
    /** Measured average slot time (ms) from recent performance samples; null if unavailable. */
    val slotTimeMs: Long?,
    val cluster: ClusterStats,
    val solUsd: BigDecimal?,
    /** False when last epoch's rewards could not be read (rewards period active / pruned). */
    val rewardsKnown: Boolean,
    val stakeAccounts: List<StakeEntry>,
    val validators: List<ValidatorEntry>,
    val lsts: List<LstHolding>,
    /** Non-fatal problems (a price feed down, a history not readable), human-readable. */
    val warnings: List<String>,
    /** SKR balance and Seeker Genesis Token; null when the wallet holds neither. */
    val seeker: SeekerHoldings? = null,
    val stage: ReportStage = ReportStage.FULL,
)

/** Seeker mint of the SKR token (SPL Token, 6 decimals). */
const val SKR_MINT = "SKRbvo6Gf7GondiT3BbTfuRDPqLWei4j2Qy2NPGZhW3"

/** Token-2022 group every Seeker Genesis Token mint is a member of ("Seeker Genesis Token", SeekerGT). */
const val SEEKER_GENESIS_GROUP = "GT22s89nU4iWFkNXj1Bw6uYhJJWDRPpShHt4Bk8f99Te"

/** Seeker-specific holdings of a wallet. [skrUsd] / [skrPriceUsd] are null if the price is unavailable. */
data class SeekerHoldings(
    /** SKR in the wallet plus SKR staked to Guardians. */
    val skr: BigDecimal,
    val skrPriceUsd: BigDecimal?,
    val skrUsd: BigDecimal?,
    val genesisToken: Boolean,
    /** Part of [skr] staked in the SKR staking program. */
    val skrStaked: BigDecimal = BigDecimal.ZERO,
)

/** LST classification and exit-impact math (pure). */
object ExitCheck {
    val LST_MIN_SOL = BigDecimal("1.0")
    val LST_MAX_SOL = BigDecimal("2.5")
    val IMPACT_FLAG = BigDecimal("0.01")
    private val MC = MathContext.DECIMAL64

    /** An LST trades in a SOL pool at 1.0–2.5 SOL (staked SOL plus accrued rewards). */
    fun isLst(info: LstInfo): Boolean {
        val p = info.priceInSol ?: return false
        return p >= LST_MIN_SOL && p <= LST_MAX_SOL
    }

    /**
     * Estimated price impact of selling [valueUsd] into a constant-product pool with total reserve
     * [reserveUsd]: value / (reserve/2 + value). An estimate, not a quote. Null if either input is
     * missing or the reserve is not positive.
     */
    fun estimatedImpact(valueUsd: BigDecimal?, reserveUsd: BigDecimal?): BigDecimal? {
        if (valueUsd == null || reserveUsd == null || reserveUsd.signum() <= 0 || valueUsd.signum() < 0) return null
        val denom = reserveUsd.divide(BigDecimal(2), MC) + valueUsd
        return valueUsd.divide(denom, MC)
    }

    fun holding(info: LstInfo, amount: BigDecimal, solUsd: BigDecimal?): LstHolding {
        val priceInSol = requireNotNull(info.priceInSol)
        val priceUsd = info.priceUsd ?: solUsd?.multiply(priceInSol, MC)
        val value = priceUsd?.multiply(amount, MC)?.setScale(2, RoundingMode.HALF_UP)
        val impact = estimatedImpact(value, info.topPoolReserveUsd)
        return LstHolding(
            mint = info.mint, symbol = info.symbol, name = info.name, amount = amount,
            priceInSol = priceInSol, priceUsd = priceUsd, valueUsd = value,
            topPoolName = info.topPoolName, topPoolReserveUsd = info.topPoolReserveUsd,
            estimatedPriceImpact = impact,
            exitRisk = impact == null || impact > IMPACT_FLAG,
        )
    }
}

/**
 * Builds reports from Solana RPC and CoinGecko/GeckoTerminal. No logging. With a [cache], answers are saved on the phone,
 * final ones (closed epochs, confirmed transactions) are reused, and [saved] rebuilds the last report offline.
 */
class Repository(
    private val rpc: SolanaRpc,
    private val gecko: CoinGecko,
    private val cache: ResponseCache? = null,
    private val now: () -> Long = System::currentTimeMillis,
) : ReportSource {

    override suspend fun check(address: String, onProgress: (Step) -> Unit, onPartial: (CheckResult) -> Unit): CheckResult {
        requireAddress(address)
        val c = cache ?: return load(address, onProgress, onPartial)
        val result = using(CacheUse(c, address, offline = false)).load(address, onProgress, onPartial)
        c.put(address, savedAtKey, now().toString())
        return result
    }

    override suspend fun saved(address: String): SavedCheck? {
        val c = cache ?: return null
        val at = c.get(address, savedAtKey)?.toLongOrNull() ?: return null
        return try {
            SavedCheck(using(CacheUse(c, address, offline = true)).load(address, {}, {}), at)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null // an essential answer was evicted
        }
    }

    private val savedAtKey get() = "savedAt|${rpc.cacheId}"

    private fun using(use: CacheUse) = Repository(rpc.withCache(use), gecko.withCache(use))

    private fun requireAddress(a: String) {
        if (Base58.decodeOrNull(a)?.size != 32) throw ReportError.InvalidAddress(a)
    }

    private suspend fun load(address: String, onProgress: (Step) -> Unit, onPartial: (CheckResult) -> Unit): CheckResult =
        if (rpc.getAccount(address)?.owner == VOTE_PROGRAM_ID) {
            CheckResult.Vote(validator(address, onProgress) { onPartial(CheckResult.Vote(it)) })
        } else {
            CheckResult.Wallet(report(address, onProgress) { onPartial(CheckResult.Wallet(it)) })
        }

    /** Validator report for a vote account. */
    suspend fun validator(vote: String, onProgress: (Step) -> Unit = {}, onPartial: (ValidatorReport) -> Unit = {}): ValidatorReport = coroutineScope {
        requireAddress(vote)
        val warnings = Warnings()
        onProgress(Step.EpochAndValidators)
        val epochD = async { rpc.getEpochInfo() }
        val votesD = async { rpc.getVoteAccounts() }
        val slotMsD = async { soft(warnings, "Slot time") { averageSlotMillis(rpc.getRecentPerformanceSamples(10)) } }
        val voteDataD = async { voteAccounts(listOf(vote)) }
        val ei = epochD.await()
        val byVote = votesD.await().associateBy { it.votePubkey }
        val slotMs = slotMsD.await()

        fun build(stage: ReportStage, entry: ValidatorEntry) = ValidatorReport(
            epoch = ei.epoch, slotIndex = ei.slotIndex, slotsInEpoch = ei.slotsInEpoch, absoluteSlot = ei.absoluteSlot,
            slotTimeMs = slotMs, validator = entry, warnings = warnings.list(), stage = stage,
        )
        onPartial(build(ReportStage.BASIC, ValidatorEntry(vote, byVote[vote], null)))

        onProgress(Step.Rewards)
        val payoutsD = payoutsAsync(listOf(vote), emptyList(), ei.epoch, warnings)
        val historyD = async { histories(voteDataD.await(), byVote, onProgress) }
        val voteData = voteDataD.await()
        payoutsD.latest.await()
        onPartial(build(ReportStage.PAYOUTS, entry(vote, ei.epoch, byVote, voteData, payoutsD.ready()!!, null)))
        payoutsD.older.await()
        val payouts = payoutsD.ready()!!
        onPartial(build(ReportStage.PAYOUTS, entry(vote, ei.epoch, byVote, voteData, payouts, null)))
        val full = entry(vote, ei.epoch, byVote, voteData, payouts, historyD.await())
        full.error?.let { warnings.add("Validator ${full.vote}: $it") }
        build(ReportStage.FULL, full)
    }

    /**
     * Report for a wallet. Account scores are [assess] followed by [applyCommission].
     * [onProgress] and [onPartial] may be called from several coroutines; keep them cheap and thread-safe.
     */
    suspend fun report(wallet: String, onProgress: (Step) -> Unit = {}, onPartial: (Report) -> Unit = {}): Report = coroutineScope {
        requireAddress(wallet)
        val warnings = Warnings()

        onProgress(Step.EpochAndValidators)
        val epochD = async { rpc.getEpochInfo() }
        val slotMsD = async { soft(warnings, "Slot time") { averageSlotMillis(rpc.getRecentPerformanceSamples(10)) } }
        val votesD = async { rpc.getVoteAccounts() }
        val stakesD = async {
            // Count first (no data) so a pool with thousands of accounts is rejected without downloading them.
            val n = rpc.countStakeAccounts(wallet)
            if (n > MAX_STAKE_ACCOUNTS) throw ReportError.TooManyStakeAccounts(n)
            onProgress(Step.StakeAccounts(n))
            if (n == 0) emptyList() else rpc.getStakeAccounts(wallet)
        }
        val solUsdD = async { soft(warnings, "SOL price") { gecko.solUsd() } }
        val tokensD = async {
            listOf(TOKEN_PROGRAM_ID, TOKEN_2022_PROGRAM_ID).map { p ->
                async { soft(warnings, "Token accounts") { rpc.getTokenAccountsByOwner(wallet, p) } ?: emptyList() }
            }.awaitAll().flatten()
        }
        val lstsD = async { lsts(tokensD.await(), solUsdD.await(), warnings) }
        val seekerD = async { seeker(wallet, tokensD.await(), warnings) }

        val stakes = stakesD.await()
        if (stakes.size > MAX_STAKE_ACCOUNTS) throw ReportError.TooManyStakeAccounts(stakes.size)
        val ei = epochD.await()
        val voteInfos = votesD.await()
        val byVote = voteInfos.associateBy { it.votePubkey }
        val validators: List<Validator> = voteInfos.map { it.toValidator(ei.epoch) }
        val validatorByVote = validators.associateBy { it.vote }
        val supermin = superminority(validators)
        val median = medianPerf(validators)

        // A deactivated account keeps its last validator on chain; that validator no longer concerns the user.
        val delegated = stakes.map { it.account }.filter { it.voter != null && it.deactivationEpoch >= ei.epoch.toULong() }
        val votes = delegated.mapNotNull { it.voter }.distinct()
        val epochs = payoutEpochs(ei.epoch)

        if (votes.isNotEmpty()) onProgress(Step.Rewards)
        val stakeKeys = delegated.map { it.pubkey }
        val payoutsD = payoutsAsync(votes, stakeKeys, ei.epoch, warnings)
        val voteDataD = async { voteAccounts(votes) }
        val historyD = async {
            histories(voteDataD.await(), byVote, onProgress).also { h ->
                votes.forEach { v -> h[v]?.error?.let { warnings.add("Validator $v: $it") } }
            }
        }
        val agesD = async {
            val p = Payouts(payoutsD.latest.await() + payoutsD.older.await())
            accountAges(delegated.filter { a -> p.paidTo(a.pubkey).any { (e, paid) -> paid == 0L && Rewards.wasActive(a, e) } }.map { it.pubkey })
        }
        onProgress(Step.TokenPrices)

        /** The report from everything read so far. */
        fun build(): Report {
            val payouts = payoutsD.ready().takeIf { voteDataD.ready() != null }
            val older = payoutsD.older.isCompleted
            val voteData = voteDataD.ready().orEmpty()
            val history = historyD.ready()
            val ages = agesD.ready()
            val stage = when {
                payouts == null -> ReportStage.BASIC
                history == null || !older || ages == null || !lstsD.isCompleted || !seekerD.isCompleted || !slotMsD.isCompleted -> ReportStage.PAYOUTS
                else -> ReportStage.FULL
            }
            val entries = votes.map { v ->
                if (payouts == null) ValidatorEntry(v, byVote[v], null) else entry(v, ei.epoch, byVote, voteData, payouts, history)
            }
            val entryByVote = entries.associateBy { it.vote }
            val rewardsKnown = payouts?.byEpoch?.containsKey(ei.epoch - 1) == true
            return Report(
                wallet = wallet, epoch = ei.epoch, slotIndex = ei.slotIndex, slotsInEpoch = ei.slotsInEpoch,
                absoluteSlot = ei.absoluteSlot, slotTimeMs = slotMsD.ready(),
                cluster = ClusterStats(validators.size, validators.count { it.delinquent }, supermin.size, median),
                solUsd = solUsdD.ready(), rewardsKnown = rewardsKnown,
                stakeAccounts = stakes.map { s ->
                    val v = s.account.voter
                    val paid = payouts?.paidTo(s.account.pubkey).orEmpty()
                    val acct = s.account.copy(lastReward = paid[ei.epoch - 1]?.let { LastReward(it.toULong()) }, createdEpoch = ages?.get(s.account.pubkey)?.createdEpoch)
                    // Nothing paid: before saying so, find out whether the account existed at that time.
                    val ageOpen = paid.any { (_, l) -> l == 0L } && (if (ages == null) true else ages[s.account.pubkey]?.failed == true)
                    val e = v?.let { entryByVote[it] }
                    val base = assess(acct, v?.let { validatorByVote[it] }, median, supermin, ei.epoch.toULong(), rewardsKnown && !ageOpen)
                    StakeEntry(
                        account = acct,
                        lamports = s.lamports,
                        health = if (payouts == null) base else applyCommission(base, e?.commission),
                        displayedBps = v?.let { byVote[it]?.commissionBps },
                        commission = e?.commission,
                        rewards = payouts?.let {
                            Rewards.forStake(acct, epochs, paid, e?.commission, e?.history, v?.let { x -> byVote[x]?.activatedStake })
                        },
                    )
                },
                validators = entries, lsts = lstsD.ready().orEmpty(), seeker = seekerD.ready(),
                warnings = warnings.list(), stage = stage,
            )
        }
        // Show each part as soon as it is there; the history can take much longer on a rate-limited endpoint.
        val order = Any()
        fun publish() = synchronized(order) { onPartial(build()) }
        coroutineScope {
            publish()
            launch {
                payoutsD.latest.await()
                voteDataD.await()
                publish()
                payoutsD.older.await()
                publish()
                agesD.await()
                publish()
            }
            launch {
                lstsD.await()
                seekerD.await()
                publish()
            }
        }
        historyD.await()
        agesD.await()
        slotMsD.await()
        build()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun <T> Deferred<T>.ready(): T? = if (isCompleted && !isCancelled) getCompleted() else null

    /** When an account appeared; [failed]: it could not be read. Both unset: older than its last [AGE_SIGNATURE_LIMIT] transactions. */
    private data class Age(val createdEpoch: Long? = null, val failed: Boolean = false)

    /** One request per account. Only for accounts that were paid nothing, so usually for none. */
    private suspend fun accountAges(accounts: List<String>): Map<String, Age> = coroutineScope {
        accounts.mapIndexed { i, a ->
            async {
                a to if (i >= AGE_ACCOUNT_LIMIT) Age(failed = true) else {
                    runCatchingRpc { rpc.getSignaturesForAddress(a, AGE_SIGNATURE_LIMIT) }.fold(
                        // A shorter list than asked for reaches back to the first transaction.
                        onSuccess = { l -> Age(createdEpoch = l.takeIf { it.isNotEmpty() && it.size < AGE_SIGNATURE_LIMIT }?.minOf { epochOf(it.slot) }) },
                        onFailure = { Age(failed = true) },
                    )
                }
            }
        }.awaitAll().toMap()
    }

    private fun payoutEpochs(current: Long): List<Long> =
        (1..PAYOUT_EPOCHS).map { current - it }.filter { it >= FIRST_LAMPORT_CREDITS_EPOCH }

    /** Rewards read per closed epoch: address -> lamports paid. An epoch that could not be read is absent. */
    private class Payouts(val byEpoch: Map<Long, Map<String, Long>>) {
        fun paidTo(address: String): Map<Long, Long> =
            byEpoch.mapNotNull { (e, m) -> m[address]?.let { e to it } }.toMap()
    }

    /** The newest closed epoch and, separately, the older ones: the newest answers the main question first. */
    private inner class PayoutsRead(val latest: Deferred<Map<Long, Map<String, Long>>>, val older: Deferred<Map<Long, Map<String, Long>>>) {
        fun ready(): Payouts? = latest.ready()?.let { Payouts(it + older.ready().orEmpty()) }
    }

    /** Payouts of the last [PAYOUT_EPOCHS] closed epochs, one request per epoch and 32 addresses, in parallel. */
    private fun CoroutineScope.payoutsAsync(votes: List<String>, stakes: List<String>, epoch: Long, warnings: Warnings): PayoutsRead {
        val all = votes + stakes
        val epochs = if (votes.isEmpty()) emptyList() else payoutEpochs(epoch)
        suspend fun read(e: Long, addresses: List<String>) = runCatchingRpc {
            addresses.zip(rpc.getInflationReward(addresses, e)).associate { (a, r) -> a to (r?.amount?.toLong() ?: 0L) }
        }
        // UNDISPATCHED: its request takes its place in the rate limit before those for the older epochs.
        val latest = async(start = CoroutineStart.UNDISPATCHED) {
            val e = epochs.firstOrNull() ?: return@async emptyMap()
            val r = read(e, all)
            r.exceptionOrNull()?.let { x ->
                warnings.add(
                    when (x) {
                        is RpcError.RewardsPeriodActive -> "Rewards for epoch $e are still being paid; checked without them."
                        is RpcError.Pruned -> "The RPC no longer has rewards for epoch $e; checked without them."
                        else -> "Rewards for epoch $e unavailable (${x.message}); checked without them."
                    },
                )
            }
            r.getOrNull()?.let { mapOf(e to it) }.orEmpty()
        }
        val older = async {
            val results = epochs.drop(1).map { e -> async { e to read(e, if (all.size <= PAYOUT_FULL_LIMIT) all else votes) } }.awaitAll()
            results.filter { it.second.isFailure }.takeIf { it.isNotEmpty() }?.let { f ->
                warnings.add("Rewards for epochs ${f.map { it.first }.sorted().joinToString()} could not be read.")
            }
            results.mapNotNull { (e, r) -> r.getOrNull()?.let { e to it } }.toMap()
        }
        return PayoutsRead(latest, older)
    }

    private suspend fun voteAccounts(votes: List<String>): Map<String, Result<VoteAccount>> {
        if (votes.isEmpty()) return emptyMap()
        val data = runCatchingRpc { rpc.getAccountsData(votes) }
        return votes.associateWith { v ->
            data.mapCatching { m ->
                m[v]?.let(::parseVoteAccount) ?: throw RpcError.Network("vote account missing or undecodable")
            }
        }
    }

    private class HistoryRead(val history: CommissionHistory?, val error: String?)

    /**
     * Commission history per validator: the withdraw authority's last [HISTORY_SIGNATURE_LIMIT] signatures, each
     * successful transaction read. If some cannot be read, the part newer than the first gap is kept.
     * Validators sharing a withdraw authority share the requests.
     */
    private suspend fun histories(
        voteData: Map<String, Result<VoteAccount>>,
        byVote: Map<String, VoteAccountInfo>,
        onProgress: (Step) -> Unit,
    ): Map<String, HistoryRead> = coroutineScope {
        if (voteData.isEmpty()) return@coroutineScope emptyMap()
        val done = AtomicInteger()
        onProgress(Step.ValidatorHistory(0, voteData.size))
        val byAuthority = voteData.entries.groupBy({ it.value.getOrNull()?.authorizedWithdrawer }, { it.key })
        byAuthority.map { (authority, votes) ->
            async {
                val read = if (authority == null) null else runCatchingRpc { transactions(authority) }
                val out = votes.map { vote ->
                    val account = voteData.getValue(vote)
                    val txs = read?.getOrNull()
                    val history = txs?.let {
                        CommissionHistory(parseCommissionHistory(it.newestFirst, vote), it.coveredFromSlot, account.getOrNull()?.inflationRewardsCommissionBps ?: byVote[vote]?.commissionBps)
                    }
                    vote to HistoryRead(history, account.exceptionOrNull()?.message ?: read?.exceptionOrNull()?.message ?: txs?.error)
                }
                onProgress(Step.ValidatorHistory(done.addAndGet(votes.size), voteData.size))
                out
            }
        }.awaitAll().flatten().toMap()
    }

    private class Transactions(val newestFirst: List<JSONObject>, val coveredFromSlot: Long?, val error: String?)

    private suspend fun transactions(authority: String): Transactions = coroutineScope {
        val all = rpc.getSignaturesForAddress(authority, HISTORY_SIGNATURE_LIMIT)
        val wanted = all.filterNot { it.failed }
        val read = wanted.map { s -> async { runCatchingRpc { rpc.getTransactionParsed(s.signature) } } }.awaitAll()
        val usable = read.takeWhile { it.getOrNull() != null }.map { it.getOrThrow()!! }
        if (usable.size == wanted.size) return@coroutineScope Transactions(usable, all.lastOrNull()?.slot, null)
        val reason = read[usable.size].exceptionOrNull()?.message ?: "transaction not found"
        Transactions(
            usable, wanted.getOrNull(usable.size - 1)?.slot,
            "commission history incomplete, ${usable.size} of ${wanted.size} transactions read ($reason)",
        )
    }

    /** One validator from the parts read so far ([history] null: not read yet). */
    private fun entry(
        vote: String, epoch: Long, byVote: Map<String, VoteAccountInfo>, voteData: Map<String, Result<VoteAccount>>,
        payouts: Payouts, history: Map<String, HistoryRead>?,
    ): ValidatorEntry {
        val info = byVote[vote]
        val account = voteData[vote]?.getOrNull()
        val read = history?.get(vote)
        val customCollector = account?.inflationRewardsCollector?.let { it != vote } == true
        val paid = payouts.paidTo(vote)
        // Without the decoded account it is unknown who collects the commission, so a payout proves nothing.
        val epochPayouts = if (account == null || customCollector) emptyList() else {
            paid.mapNotNull { (e, lamports) -> info?.grossLamports(e)?.let { EpochPayout(e, it, lamports) } }
        }
        val gap = when {
            customCollector -> ChargedGap.CUSTOM_COLLECTOR
            account == null || paid.isEmpty() -> ChargedGap.NO_PAYOUT_DATA
            else -> null
        }
        return ValidatorEntry(
            vote = vote, info = info, voteAccount = account,
            commission = CommissionAnalyzer.assess(
                epoch, account?.inflationRewardsCommissionBps ?: info?.commissionBps, epochPayouts, gap, read?.history,
            ),
            history = read?.history, error = read?.error,
        )
    }

    private suspend fun lsts(tokens: List<TokenBalance>, solUsd: BigDecimal?, warnings: Warnings): List<LstHolding> {
        val amounts = tokens.filter { it.rawAmount.signum() > 0 }
            .groupBy { it.mint }
            .mapValues { (_, v) -> v.fold(BigDecimal.ZERO) { s, t -> s + t.uiAmount } }
        if (amounts.isEmpty()) return emptyList()
        val info = soft(warnings, "LST prices") { gecko.lstInfo(amounts.keys.toList(), solUsd) } ?: return emptyList()
        return amounts.mapNotNull { (mint, amount) ->
            info[mint]?.takeIf(ExitCheck::isLst)?.let { ExitCheck.holding(it, amount, solUsd) }
        }.sortedByDescending { it.valueUsd ?: BigDecimal.ZERO }
    }

    /** SKR balance (priced by CoinGecko) and whether a Seeker Genesis Token (Token-2022 group member) is held. */
    private suspend fun seeker(wallet: String, tokens: List<TokenBalance>, warnings: Warnings): SeekerHoldings? = coroutineScope {
        val staked = soft(warnings, "Staked SKR") { rpc.getSkrStaked(wallet) } ?: BigDecimal.ZERO
        val skr = tokens.filter { it.mint == SKR_MINT }.fold(BigDecimal.ZERO) { a, t -> a + t.uiAmount } + staked
        val nftMints = tokens
            .filter { it.programId == TOKEN_2022_PROGRAM_ID && it.decimals == 0 && it.rawAmount.compareTo(BigDecimal.ONE) == 0 }
            .map { it.mint }.distinct().take(MAX_GENESIS_CANDIDATES)
        val priceD = async { if (skr.signum() > 0) soft(warnings, "SKR price") { gecko.tokenUsd(SKR_MINT) } else null }
        val genesis = nftMints.isNotEmpty() &&
            soft(warnings, "Seeker Genesis Token check") { rpc.getTokenGroups(nftMints) }?.values?.any { it == SEEKER_GENESIS_GROUP } == true
        val price = priceD.await()
        if (skr.signum() == 0 && !genesis) null else SeekerHoldings(skr, price, price?.let { skr.multiply(it) }, genesis, staked)
    }

    private suspend fun <T> soft(warnings: Warnings, what: String, f: suspend () -> T): T? =
        try {
            f()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            warnings.add("$what unavailable: ${e.message}")
            null
        }

    /** Non-fatal problems collected from parallel coroutines. */
    private class Warnings {
        private val items = mutableListOf<String>()
        fun add(s: String) = synchronized(items) { items += s }
        fun list(): List<String> = synchronized(items) { items.toList() }
    }
}

/** Token-2022 NFTs checked for Seeker Genesis Token membership (getMultipleAccounts batches of 100). */
private const val MAX_GENESIS_CANDIDATES = 300

/** An RPC failure or a malformed answer as a [Result]; cancellation passes through. */
internal suspend fun <T> runCatchingRpc(f: suspend () -> T): Result<T> =
    try {
        Result.success(f())
    } catch (e: CancellationException) {
        throw e
    } catch (e: RpcError) {
        Result.failure(e)
    } catch (e: RuntimeException) {
        // JSONException, ClassCastException, bad Base64: the server sent something else than documented.
        Result.failure(RpcError.Network("unexpected answer from the RPC", e))
    }
