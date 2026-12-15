package app.stakehealth.seeker.data

import app.stakehealth.seeker.core.Base58
import app.stakehealth.seeker.core.CommissionChange
import app.stakehealth.seeker.core.Health
import app.stakehealth.seeker.core.DEFAULT_SLOT_MS
import app.stakehealth.seeker.core.LastReward
import app.stakehealth.seeker.core.LostRewards
import app.stakehealth.seeker.core.RewardModel
import app.stakehealth.seeker.core.RewardsLost
import app.stakehealth.seeker.core.RugDetector
import app.stakehealth.seeker.core.RugReport
import app.stakehealth.seeker.core.StakeAccount
import app.stakehealth.seeker.core.VOTE_PROGRAM_ID
import app.stakehealth.seeker.core.Validator
import app.stakehealth.seeker.core.applyRug
import app.stakehealth.seeker.core.VoteAccount
import app.stakehealth.seeker.core.assess
import app.stakehealth.seeker.core.medianPerf
import app.stakehealth.seeker.core.parseCommissionHistory
import app.stakehealth.seeker.core.parseVoteAccount
import app.stakehealth.seeker.core.superminority
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import org.json.JSONArray
import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import java.util.concurrent.atomic.AtomicInteger

/** Wallets with more stake accounts than this are stake pools or custodians, not people. */
const val MAX_STAKE_ACCOUNTS = 200

/** Withdrawer signatures read per validator for the commission history. */
const val RUG_SIGNATURE_LIMIT = 25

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

/** A validator checked directly by its vote account (no wallet involved). */
data class ValidatorReport(
    val epoch: Long,
    val slotIndex: Long,
    val slotsInEpoch: Long,
    val absoluteSlot: Long,
    val slotTimeMs: Long?,
    val validator: ValidatorEntry,
    val warnings: List<String>,
)

/** What an address entered on Home turned out to be. */
sealed interface CheckResult {
    data class Wallet(val report: Report) : CheckResult
    data class Vote(val validator: ValidatorReport) : CheckResult
}

/** Anything that builds reports (the real [Repository] or a fake in tests). */
interface ReportSource {
    suspend fun report(wallet: String, onProgress: (Step) -> Unit = {}): Report

    /** Validator report for a vote account. */
    suspend fun validator(vote: String, onProgress: (Step) -> Unit = {}): ValidatorReport

    /**
     * Wallet or vote account? A vote account (owned by the vote program) gets a [CheckResult.Vote];
     * anything else (including an account that does not exist yet) is treated as a wallet.
     */
    suspend fun check(address: String, onProgress: (Step) -> Unit = {}): CheckResult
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
    /** Validator inflation commission, percent, from `getVoteAccounts`; null if unknown/undelegated. */
    val commission: Int?,
    /** Rug analysis of the validator; null if not delegated or the history could not be read. */
    val rug: RugReport?,
    /** Estimated rewards lost to a commission rug / missing reward (CoinGecko price for USD); null if none. */
    val lost: LostRewards? = null,
)

/** One distinct validator the wallet delegates to. */
data class ValidatorEntry(
    val vote: String,
    /** From `getVoteAccounts`; null if the vote account is not listed (closed or unknown). */
    val info: VoteAccountInfo?,
    /** Decoded on-chain vote account; null if missing or undecodable. */
    val voteAccount: VoteAccount?,
    /** Commission changes found in the withdrawer's last [RUG_SIGNATURE_LIMIT] signatures, oldest first. */
    val commissionHistory: List<CommissionChange>,
    val rug: RugReport?,
    /** Why the history could not be read, if it could not. */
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
    /** Inputs of the per-epoch reward estimate (inflation, staked fraction, epoch length); null if unavailable. */
    val rewardModel: RewardModel? = null,
    /** SKR balance and Seeker Genesis Token; null when the wallet holds neither. */
    val seeker: SeekerHoldings? = null,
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

/** Builds a [Report] for one wallet from public RPC + CoinGecko/GeckoTerminal. No state, no logging. */
class Repository(private val rpc: SolanaRpc, private val gecko: CoinGecko) : ReportSource {

    override suspend fun check(address: String, onProgress: (Step) -> Unit): CheckResult {
        if (Base58.decodeOrNull(address)?.size != 32) throw ReportError.InvalidAddress(address)
        val owner = rpc.getAccount(address)?.owner
        return if (owner == VOTE_PROGRAM_ID) {
            CheckResult.Vote(validator(address, onProgress))
        } else {
            CheckResult.Wallet(report(address, onProgress))
        }
    }

    override suspend fun validator(vote: String, onProgress: (Step) -> Unit): ValidatorReport = coroutineScope {
        if (Base58.decodeOrNull(vote)?.size != 32) throw ReportError.InvalidAddress(vote)
        val warnings = mutableListOf<String>()
        onProgress(Step.EpochAndValidators)
        val epochD = async { rpc.getEpochInfo() }
        val votesD = async { rpc.getVoteAccounts() }
        val slotMsD = async { soft(warnings, "Slot time") { averageSlotMillis(rpc.getRecentPerformanceSamples(10)) } }
        val ei = epochD.await()
        val byVote = votesD.await().associateBy { it.votePubkey }
        val entry = validatorEntries(listOf(vote), byVote, ei.absoluteSlot, onProgress).single()
        entry.error?.let { synchronized(warnings) { warnings += "Validator ${entry.vote}: $it" } }
        ValidatorReport(
            epoch = ei.epoch, slotIndex = ei.slotIndex, slotsInEpoch = ei.slotsInEpoch, absoluteSlot = ei.absoluteSlot,
            slotTimeMs = slotMsD.await(), validator = entry,
            warnings = synchronized(warnings) { warnings.toList() },
        )
    }

    /**
     * Account scores are [assess] followed by [applyRug] with the validator's rug analysis.
     * [onProgress] may be called from several coroutines concurrently; keep it cheap and thread-safe.
     */
    override suspend fun report(wallet: String, onProgress: (Step) -> Unit): Report = coroutineScope {
        if (Base58.decodeOrNull(wallet)?.size != 32) throw ReportError.InvalidAddress(wallet)
        val warnings = mutableListOf<String>()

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
        val inflationD = async { soft(warnings, "Inflation rate") { rpc.getInflationValidatorRate() } }
        val supplyD = async { soft(warnings, "Total supply") { rpc.getTotalSupply() } }
        val tokensD = async {
            listOf(TOKEN_PROGRAM_ID, TOKEN_2022_PROGRAM_ID).map { p ->
                async { soft(warnings, "token accounts") { rpc.getTokenAccountsByOwner(wallet, p) } ?: emptyList() }
            }.awaitAll().flatten()
        }

        val stakes = stakesD.await()
        if (stakes.size > MAX_STAKE_ACCOUNTS) throw ReportError.TooManyStakeAccounts(stakes.size)
        val ei = epochD.await()
        val voteInfos = votesD.await()
        val byVote = voteInfos.associateBy { it.votePubkey }
        val validators: List<Validator> = voteInfos.map { it.toValidator(ei.epoch) }
        val validatorByVote = validators.associateBy { it.vote }
        val supermin = superminority(validators)
        val median = medianPerf(validators)

        // Rewards for the last full epoch; unknown (not zero) while being paid or when pruned.
        val delegated = stakes.filter { it.account.voter != null }
        val rewardsD = async {
            if (delegated.isEmpty()) return@async emptyMap<String, InflationReward?>() to true
            onProgress(Step.Rewards)
            try {
                val r = rpc.getInflationReward(delegated.map { it.account.pubkey }, ei.epoch - 1)
                delegated.map { it.account.pubkey }.zip(r).toMap() to true
            } catch (e: RpcError.RewardsPeriodActive) {
                synchronized(warnings) { warnings += "Rewards for epoch ${ei.epoch - 1} are still being paid; reward check skipped." }
                emptyMap<String, InflationReward?>() to false
            } catch (e: RpcError.Pruned) {
                synchronized(warnings) { warnings += "RPC no longer has rewards for epoch ${ei.epoch - 1}; reward check skipped." }
                emptyMap<String, InflationReward?>() to false
            } catch (e: RpcError) {
                // getInflationReward is slow on public RPC (8-30 s); a timeout must not sink the whole report.
                synchronized(warnings) { warnings += "Rewards for epoch ${ei.epoch - 1} unavailable (${e.message}); reward check skipped." }
                emptyMap<String, InflationReward?>() to false
            }
        }

        val votes = delegated.mapNotNull { it.account.voter }.distinct()
        val validatorEntriesD = async { validatorEntries(votes, byVote, ei.absoluteSlot, onProgress) }

        onProgress(Step.TokenPrices)
        val solUsd = solUsdD.await()
        val lstsD = async { lsts(tokensD.await(), solUsd, warnings) }
        val seekerD = async { seeker(wallet, tokensD.await(), warnings) }

        val (rewards, rewardsKnown) = rewardsD.await()
        val vEntries = validatorEntriesD.await()
        val rugByVote = vEntries.associate { it.vote to it.rug }
        vEntries.filter { it.error != null }.forEach { synchronized(warnings) { warnings += "Validator ${it.vote}: ${it.error}" } }

        val slotMs = slotMsD.await()
        val rate = inflationD.await()
        val supply = supplyD.await()
        val rewardModel = if (rate != null && supply != null) {
            RewardModel(
                validatorRate = rate,
                totalActivatedStake = voteInfos.fold(BigDecimal.ZERO) { a, v -> a + BigDecimal(v.activatedStake.toString()) },
                totalSupply = supply,
                slotsInEpoch = ei.slotsInEpoch,
                // Inflation is scheduled per nominal 400 ms slot (slots_per_year), not wall-clock time.
                slotTimeMs = NOMINAL_INFLATION_SLOT_MS,
            ).takeIf { it.valid }
        } else {
            null
        }

        val entries = stakes.map { s ->
            val reward = rewards[s.account.pubkey]
            val acct = s.account.copy(lastReward = reward?.let { LastReward(it.amount, it.commission) })
            val v = s.account.voter?.let { validatorByVote[it] }
            val rug = s.account.voter?.let { rugByVote[it] }
            val health = applyRug(assess(acct, v, median, supermin, ei.epoch.toULong(), rewardsKnown), rug)
            StakeEntry(
                account = acct,
                lamports = s.lamports,
                health = health,
                commission = v?.commission,
                rug = rug,
                lost = RewardsLost.estimate(acct.stakeLamports, RewardsLost.epochsLost(health, rug), rewardModel, solUsd),
            )
        }

        Report(
            wallet = wallet,
            epoch = ei.epoch,
            slotIndex = ei.slotIndex,
            slotsInEpoch = ei.slotsInEpoch,
            absoluteSlot = ei.absoluteSlot,
            slotTimeMs = slotMs,
            cluster = ClusterStats(validators.size, validators.count { it.delinquent }, supermin.size, median),
            solUsd = solUsd,
            rewardsKnown = rewardsKnown,
            stakeAccounts = entries,
            validators = vEntries,
            lsts = lstsD.await(),
            seeker = seekerD.await(),
            warnings = synchronized(warnings) { warnings.toList() },
            rewardModel = rewardModel,
        )
    }

    /**
     * Per validator: decode the vote account for its withdraw authority, read that authority's last
     * [RUG_SIGNATURE_LIMIT] signatures, fetch each successful transaction and keep the commission changes
     * of this vote account. Validators sharing a withdrawer share the fetch.
     */
    private suspend fun validatorEntries(
        votes: List<String>,
        byVote: Map<String, VoteAccountInfo>,
        currentSlot: Long,
        onProgress: (Step) -> Unit,
    ): List<ValidatorEntry> = coroutineScope {
        if (votes.isEmpty()) return@coroutineScope emptyList()
        val done = AtomicInteger()
        fun advance(n: Int) {
            if (n > 0) onProgress(Step.ValidatorHistory(done.addAndGet(n), votes.size))
        }
        onProgress(Step.ValidatorHistory(0, votes.size))
        val decoded = votes.map { v ->
            async { v to runCatchingRpc { rpc.getAccountData(v)?.let(::parseVoteAccount) } }
        }.awaitAll()
        // Validators whose vote account could not be read are finished already.
        advance(decoded.count { it.second.getOrNull() == null })

        val votesPerWithdrawer = decoded.mapNotNull { it.second.getOrNull()?.authorizedWithdrawer }.groupingBy { it }.eachCount()
        val txsByWithdrawer = votesPerWithdrawer.keys.map { w ->
            async {
                val r = runCatchingRpc {
                    val sigs = rpc.getSignaturesForAddress(w, RUG_SIGNATURE_LIMIT).filterNot { it.failed }
                    // Own scope: a failed fetch must fail only this history, not cancel the whole report.
                    val txs = coroutineScope { sigs.map { s -> async { rpc.getTransactionParsed(s.signature) } }.awaitAll() }
                    JSONArray().also { arr -> txs.filterNotNull().forEach { arr.put(it) } }
                }
                advance(votesPerWithdrawer.getValue(w))
                w to r
            }
        }.awaitAll().toMap()

        decoded.map { (vote, va) ->
            val voteAccount = va.getOrNull()
            val txs = voteAccount?.let { txsByWithdrawer[it.authorizedWithdrawer] }
            val error = va.exceptionOrNull()?.message
                ?: (if (va.isSuccess && voteAccount == null) "vote account missing or undecodable" else null)
                ?: txs?.exceptionOrNull()?.message
            val history = txs?.getOrNull()?.let { parseCommissionHistory(it, vote) }
            ValidatorEntry(
                vote = vote,
                info = byVote[vote],
                voteAccount = voteAccount,
                commissionHistory = history.orEmpty(),
                rug = history?.let { RugDetector.analyze(it, currentSlot) },
                error = error,
            )
        }
    }

    private suspend fun lsts(tokens: List<TokenBalance>, solUsd: BigDecimal?, warnings: MutableList<String>): List<LstHolding> {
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
    private suspend fun seeker(wallet: String, tokens: List<TokenBalance>, warnings: MutableList<String>): SeekerHoldings? = coroutineScope {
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

    private suspend fun <T> soft(warnings: MutableList<String>, what: String, f: suspend () -> T): T? =
        try {
            f()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            synchronized(warnings) { warnings += "$what unavailable: ${e.message}" }
            null
        }

    private suspend fun <T> runCatchingRpc(f: suspend () -> T): Result<T> =
        try {
            Result.success(f())
        } catch (e: CancellationException) {
            throw e
        } catch (e: RpcError) {
            Result.failure(e)
        }
}

/** Token-2022 NFTs checked for Seeker Genesis Token membership (getMultipleAccounts batches of 100). */
private const val MAX_GENESIS_CANDIDATES = 300

/** Solana's inflation schedule counts a year as slots at a nominal 400 ms. */
private const val NOMINAL_INFLATION_SLOT_MS = 400L
