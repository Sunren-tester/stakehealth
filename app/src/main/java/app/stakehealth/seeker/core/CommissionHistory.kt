package app.stakehealth.seeker.core

import org.json.JSONArray
import org.json.JSONObject

const val VOTE_PROGRAM_ID = "Vote111111111111111111111111111111111111111"

/** One commission change of a vote account, taken from a confirmed transaction. */
data class CommissionChange(
    val slot: Long,
    /** Unix seconds; null when the RPC did not return it. */
    val blockTime: Long?,
    /** New inflation commission, whole percent. */
    val newPercent: Int,
    val signature: String? = null,
)

/**
 * Extracts commission changes from one `getTransaction` result (encoding `jsonParsed`).
 *
 * Accepts vote-program instructions (top-level and inner/CPI) whose parsed `type` starts with
 * `updateCommission`: `info.commission` is a percent; `info.commissionBps` is basis points and is
 * converted with integer division by 100. Failed transactions (`meta.err` non-null) yield nothing.
 * If [voteAccount] is given, only instructions whose `info.voteAccount` matches are kept.
 */
fun parseCommissionChanges(tx: JSONObject, voteAccount: String? = null): List<CommissionChange> {
    val meta = tx.optJSONObject("meta")
    if (meta != null && !meta.isNull("err")) return emptyList()
    val slot = tx.optLong("slot", -1L).takeIf { it >= 0 } ?: return emptyList()
    val blockTime = if (tx.has("blockTime") && !tx.isNull("blockTime")) tx.getLong("blockTime") else null
    val transaction = tx.optJSONObject("transaction") ?: return emptyList()
    val signature = transaction.optJSONArray("signatures")?.optString(0)?.takeIf { it.isNotEmpty() }

    val instructions = mutableListOf<JSONObject>()
    transaction.optJSONObject("message")?.optJSONArray("instructions")?.objects()?.let(instructions::addAll)
    meta?.optJSONArray("innerInstructions")?.objects()?.forEach { inner ->
        inner.optJSONArray("instructions")?.objects()?.let(instructions::addAll)
    }

    return instructions.mapNotNull { ix ->
        val isVote = ix.optString("programId") == VOTE_PROGRAM_ID || ix.optString("program") == "vote"
        if (!isVote) return@mapNotNull null
        val parsed = ix.optJSONObject("parsed") ?: return@mapNotNull null
        if (!parsed.optString("type").startsWith("updateCommission")) return@mapNotNull null
        val info = parsed.optJSONObject("info") ?: return@mapNotNull null
        if (voteAccount != null && info.optString("voteAccount") != voteAccount) return@mapNotNull null
        val percent = when {
            info.has("commission") -> info.optInt("commission", -1)
            info.has("commissionBps") -> info.optInt("commissionBps", -1).let { if (it < 0) -1 else it / 100 }
            else -> -1
        }
        if (percent < 0) return@mapNotNull null
        CommissionChange(slot, blockTime, percent, signature)
    }
}

/** [parseCommissionChanges] over many results (nulls skipped), sorted by slot ascending. */
fun parseCommissionHistory(txs: JSONArray, voteAccount: String? = null): List<CommissionChange> =
    txs.objects().flatMap { parseCommissionChanges(it, voteAccount) }.sortedBy { it.slot }

private fun JSONArray.objects(): List<JSONObject> = (0 until length()).mapNotNull { optJSONObject(it) }
