package app.stakehealth.seeker.data

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DirectoryTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun info(identity: String, name: String, type: String = "validatorInfo") = JSONObject().put(
        "account",
        JSONObject().put(
            "data",
            JSONObject().put(
                "parsed",
                JSONObject().put("type", type).put(
                    "info",
                    JSONObject().put("configData", JSONObject().put("name", name)).put(
                        "keys",
                        JSONArray().put(JSONObject().put("pubkey", "Va1idator1nfo").put("signer", false)).put(JSONObject().put("pubkey", identity).put("signer", true)),
                    ),
                ),
            ),
        ),
    )

    @Test fun namesAreCleaned() {
        assertEquals("Safe name", ValidatorDirectory.cleanName(" Safe\u202E \n name\u0000 "))
        assertEquals(32, ValidatorDirectory.cleanName("x".repeat(80))!!.length)
        assertNull(ValidatorDirectory.cleanName(" \u200B "))
        assertNull(ValidatorDirectory.cleanName(null))
    }

    @Test fun loadsSearchesAndRemembers() = runBlocking {
        MockChain().use { c ->
            World.install(c)
            c.rpc["getProgramAccounts"] = {
                rpcResult(JSONArray().put(info("Node" + World.HELIUS, "Helius")).put(info("Node" + World.BIG, "The big helium one")).put(info("X", "Stakes", "stakeConfig")).put(JSONObject()))
            }
            var now = 1_000L
            val dir = ValidatorDirectory(c.solanaRpc(), FileResponseCache(tmp.root)) { now }
            assertNull(dir.saved())
            val d = dir.load()
            assertEquals(5, d.entries.size)
            assertEquals("Helius", d.names[World.HELIUS])
            // A name that starts with the query is first, although the other has more stake.
            assertEquals(listOf(World.HELIUS, World.BIG), d.search("heli").map { it.vote })
            assertEquals(listOf(World.COGENT), d.search(World.COGENT.take(6)).map { it.vote })
            assertEquals(emptyList<DirectoryEntry>(), d.search("h"))
            assertEquals(d, dir.saved())

            // Names are read again only after a week, and a failure keeps the old ones.
            dir.load()
            assertEquals(1, c.rpcMethods.count { it == "getProgramAccounts" })
            now += NAMES_MAX_AGE_MS + 1
            c.rpc["getProgramAccounts"] = { rpcError(-32000, "not available") }
            assertEquals("Helius", dir.load().names[World.HELIUS])
        }
    }
}
