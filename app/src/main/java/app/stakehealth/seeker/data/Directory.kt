package app.stakehealth.seeker.data

import org.json.JSONArray
import org.json.JSONObject

/** One validator of the network, as listed by `getVoteAccounts`, with the name it published itself. */
data class DirectoryEntry(
    val vote: String,
    val identity: String,
    /** Self-declared and not checked by anyone: always show it together with the address. */
    val name: String?,
    val displayedBps: Int,
    val delinquent: Boolean,
    val stakeLamports: ULong,
)

data class Directory(val entries: List<DirectoryEntry>, val atMs: Long) {
    val names: Map<String, String> by lazy { entries.mapNotNull { e -> e.name?.let { e.vote to it } }.toMap() }

    /**
     * Validators whose name contains [query] or whose vote or identity address starts with it. Names that start with
     * the query come first, then the larger stake. No validator is treated differently.
     */
    fun search(query: String, limit: Int = 20): List<DirectoryEntry> {
        val q = query.trim()
        if (q.length < 2) return emptyList()
        return entries.filter { it.name?.contains(q, ignoreCase = true) == true || it.vote.startsWith(q) || it.identity.startsWith(q) }
            .sortedWith(compareByDescending<DirectoryEntry> { it.name?.startsWith(q, ignoreCase = true) == true }.thenByDescending { it.stakeLamports })
            .take(limit)
    }
}

interface DirectorySource {
    /** The list saved on the phone, if any. */
    fun saved(): Directory?

    /** Reads the network. Names are read again only when the saved ones are older than [NAMES_MAX_AGE_MS]. */
    suspend fun load(): Directory
}

/** Validators rarely change their name, and the list is about 0.6 MB. */
const val NAMES_MAX_AGE_MS = 7 * 24 * 3_600_000L

private const val CONFIG_PROGRAM = "Config1111111111111111111111111111111111111"
private const val SCOPE_DIRECTORY = "directory"
private const val MAX_NAME = 32

class ValidatorDirectory(
    private val rpc: SolanaRpc,
    private val cache: ResponseCache?,
    private val now: () -> Long = System::currentTimeMillis,
) : DirectorySource {

    override fun saved(): Directory? = cache?.get(SCOPE_DIRECTORY, "entries")?.let { text ->
        runCatching {
            val o = JSONObject(text)
            val a = o.getJSONArray("entries")
            Directory(
                (0 until a.length()).map { i ->
                    val e = a.getJSONArray(i)
                    DirectoryEntry(e.getString(0), e.getString(1), e.optString(2).ifEmpty { null }, e.getInt(3), e.getBoolean(4), e.getString(5).toULong())
                },
                o.getLong("at"),
            )
        }.getOrNull()
    }

    override suspend fun load(): Directory {
        val names = names()
        val d = Directory(
            rpc.getVoteAccounts().map { DirectoryEntry(it.votePubkey, it.nodePubkey, names[it.nodePubkey], it.commissionBps, it.delinquent, it.activatedStake) },
            now(),
        )
        val rows = JSONArray()
        d.entries.forEach { rows.put(JSONArray(listOf(it.vote, it.identity, it.name.orEmpty(), it.displayedBps, it.delinquent, it.stakeLamports.toString()))) }
        cache?.put(SCOPE_DIRECTORY, "entries", JSONObject().put("at", d.atMs).put("entries", rows).toString())
        return d
    }

    /** Identity address -> name. Without an answer the older names are kept; a missing name is no error. */
    private suspend fun names(): Map<String, String> {
        val old = cache?.get(SCOPE_DIRECTORY, "names")?.let { runCatching { JSONObject(it) }.getOrNull() }
        val known = old?.optJSONObject("names")?.let { n -> n.keys().asSequence().associateWith { n.getString(it) } }.orEmpty()
        if (old != null && now() - old.optLong("at") < NAMES_MAX_AGE_MS) return known
        val read = runCatchingRpc {
            val cfg = JSONObject().put("encoding", "jsonParsed")
            parseNames(rpc.call("getProgramAccounts", JSONArray().put(CONFIG_PROGRAM).put(cfg)) as JSONArray)
        }.getOrNull()?.takeIf { it.isNotEmpty() } ?: return known
        cache?.put(SCOPE_DIRECTORY, "names", JSONObject().put("at", now()).put("names", JSONObject(read)).toString())
        return read
    }

    companion object {
        /** Names from the config program's `validatorInfo` accounts, each signed by the validator's identity. */
        fun parseNames(accounts: JSONArray): Map<String, String> {
            val out = HashMap<String, String>()
            for (i in 0 until accounts.length()) {
                val parsed = accounts.optJSONObject(i)?.optJSONObject("account")?.optJSONObject("data")?.optJSONObject("parsed") ?: continue
                if (parsed.optString("type") != "validatorInfo") continue
                val info = parsed.optJSONObject("info") ?: continue
                val keys = info.optJSONArray("keys") ?: continue
                val signer = (0 until keys.length()).mapNotNull { keys.optJSONObject(it) }.firstOrNull { it.optBoolean("signer") }?.optString("pubkey") ?: continue
                cleanName(info.optJSONObject("configData")?.optString("name"))?.let { out[signer] = it }
            }
            return out
        }

        /** Drops control and direction characters, which could make a name look like something else. */
        fun cleanName(s: String?): String? = s?.filterNot { it.isISOControl() || it.category == CharCategory.FORMAT }
            ?.replace(Regex("\\s+"), " ")?.trim()?.let { if (it.length > MAX_NAME) it.take(MAX_NAME - 1).trimEnd { c -> c.isSurrogate() } + "…" else it }
            ?.ifEmpty { null }
    }
}
