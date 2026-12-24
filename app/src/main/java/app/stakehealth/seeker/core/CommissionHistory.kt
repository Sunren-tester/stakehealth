package app.stakehealth.seeker.core

import org.json.JSONArray
import org.json.JSONObject

const val VOTE_PROGRAM_ID = "Vote111111111111111111111111111111111111111"

/** One commission change of a vote account, taken from a confirmed transaction. */
data class CommissionChange(
    val slot: Long,
    /** Unix seconds; null when the RPC did not return it. */
    val blockTime: Long?,
    /** New inflation-rewards commission in basis points. */
    val newBps: Int,
    val signature: String? = null,
)

/**
 * Extracts inflation-commission changes from one `getTransaction` result (encoding `jsonParsed`), in execution order.
 *
 * Accepts vote-program instructions (top-level and CPI) whose parsed `type` starts with `updateCommission`:
 * `info.commission` is a percent, `info.commissionBps` basis points. Updates of another commission kind (block revenue,
 * SIMD-0123/0291) are ignored. Failed transactions (`meta.err` non-null) yield nothing. If [voteAccount] is given, only
 * instructions for it are kept.
 */
fun parseCommissionChanges(tx: JSONObject, voteAccount: String? = null): List<CommissionChange> {
    val meta = tx.optJSONObject("meta")
    if (meta != null && !meta.isNull("err")) return emptyList()
    val slot = tx.optLong("slot", -1L).takeIf { it >= 0 } ?: return emptyList()
    val blockTime = if (tx.has("blockTime") && !tx.isNull("blockTime")) tx.getLong("blockTime") else null
    val transaction = tx.optJSONObject("transaction") ?: return emptyList()
    val signature = transaction.optJSONArray("signatures")?.optString(0)?.takeIf { it.isNotEmpty() }

    val inner = meta?.optJSONArray("innerInstructions")?.objects().orEmpty().groupBy { it.optInt("index", -1) }
    val top = transaction.optJSONObject("message")?.optJSONArray("instructions")?.objects().orEmpty()
    fun innerOf(i: Int) = inner[i].orEmpty().flatMap { it.optJSONArray("instructions")?.objects().orEmpty() }
    // CPI instructions run inside their top-level instruction; any with an unknown index go last.
    val instructions = top.flatMapIndexed { i, ix -> listOf(ix) + innerOf(i) } +
        inner.keys.filter { it !in top.indices }.sorted().flatMap(::innerOf)

    return instructions.mapNotNull { ix ->
        val isVote = ix.optString("programId") == VOTE_PROGRAM_ID || ix.optString("program") == "vote"
        if (!isVote) return@mapNotNull null
        val parsed = ix.optJSONObject("parsed") ?: return@mapNotNull null
        if (!parsed.optString("type").startsWith("updateCommission")) return@mapNotNull null
        val info = parsed.optJSONObject("info") ?: return@mapNotNull null
        if (voteAccount != null && info.optString("voteAccount") != voteAccount) return@mapNotNull null
        val kind = info.optString("commissionKind")
        if (kind.isNotEmpty() && !kind.startsWith("inflation", ignoreCase = true)) return@mapNotNull null
        val bps = when {
            info.has("commissionBps") -> info.optInt("commissionBps", -1)
            info.has("commission") -> info.optInt("commission", -1).let { if (it < 0) -1 else it * 100 }
            else -> -1
        }
        if (bps !in 0..10_000) return@mapNotNull null
        CommissionChange(slot, blockTime, bps, signature)
    }
}

/**
 * [parseCommissionChanges] over results given newest first (as `getSignaturesForAddress` lists them), returned oldest
 * first. The sort is stable, so changes in one slot keep their order.
 */
fun parseCommissionHistory(newestFirst: List<JSONObject>, voteAccount: String? = null): List<CommissionChange> =
    newestFirst.asReversed().flatMap { parseCommissionChanges(it, voteAccount) }.sortedBy { it.slot }

private fun JSONArray.objects(): List<JSONObject> = (0 until length()).mapNotNull { optJSONObject(it) }
