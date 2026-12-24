package app.stakehealth.seeker.data

import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ResponseCacheTest {
    @get:Rule val tmp = TemporaryFolder()
    private val chain = MockChain().also(World::install)

    @After fun tearDown() = chain.close()

    @Test fun storesPerScopeAndSurvivesDamage() {
        val c = FileResponseCache(tmp.root)
        c.put("a", "k", "one")
        c.put("b", "k", "two")
        assertEquals("one", c.get("a", "k"))
        assertEquals("two", FileResponseCache(tmp.root).get("b", "k"))
        assertNull(c.get("a", "other"))
        tmp.root.walkTopDown().filter { it.isFile }.forEach { it.writeText("not gzip") }
        assertNull(c.get("a", "k"))
        assertNull(c.get("a", "k"))
    }

    @Test fun oldestFilesAreDroppedFirst() {
        val c = FileResponseCache(tmp.root, maxBytes = 3_000)
        val noise = { seed: Int -> kotlin.random.Random(seed).let { r -> (1..900).joinToString("") { r.nextInt(33, 127).toChar().toString() } } }
        repeat(12) { i ->
            c.put("s", "k$i", noise(i + 1))
            tmp.root.walkTopDown().filter { it.isFile }.forEach { f -> if (f.lastModified() > 1_000_000) f.setLastModified(1_000L * (i + 1)) }
        }
        assertTrue(tmp.root.walkTopDown().filter { it.isFile }.sumOf { it.length() } <= 3_000 + 1_500)
        assertNull(c.get("s", "k0"))
        assertNotNull(c.get("s", "k11"))
    }

    @Test fun savedReportNeedsNoNetworkAndKeepsItsTime() = runBlocking {
        val repo = Repository(chain.solanaRpc(), chain.gecko(), FileResponseCache(tmp.root), now = { 5_000 })
        assertNull(repo.saved(World.wallet))
        val online = repo.check(World.wallet) as CheckResult.Wallet
        chain.close() // offline from here on
        val before = chain.rpcMethods.size
        val s = repo.saved(World.wallet)!!
        assertEquals(5_000L, s.savedAtMs)
        val offline = (s.result as CheckResult.Wallet).report
        assertEquals(online.report.stakeAccounts, offline.stakeAccounts)
        assertEquals(online.report.solUsd, offline.solUsd)
        assertEquals(online.report.lsts, offline.lsts)
        assertEquals(emptyList<String>(), offline.warnings)
        assertEquals(before, chain.rpcMethods.size)
        assertNull(repo.saved(World.RUGGER)) // never checked
    }

    @Test fun finalAnswersAreNotRequestedAgain() = runBlocking {
        val repo = Repository(chain.solanaRpc(), chain.gecko(), FileResponseCache(tmp.root))
        repo.check(World.wallet)
        val txs = chain.rpcMethods.count { it == "getTransaction" }
        val payouts = chain.rpcMethods.count { it == "getInflationReward" }
        repo.check(World.wallet)
        assertEquals(txs, chain.rpcMethods.count { it == "getTransaction" })
        assertEquals(payouts, chain.rpcMethods.count { it == "getInflationReward" })
        assertEquals(2, chain.rpcMethods.count { it == "getEpochInfo" })
    }

    @Test fun nothingReadableIsWritten() = runBlocking {
        Repository(SolanaRpc(chain.url("/rpc") + "?api-key=SECRET123", testClient(), retry = FAST_RETRY), chain.gecko(), FileResponseCache(tmp.root))
            .check(World.wallet)
        assertFalse(tmp.root.walkTopDown().any { World.wallet in it.path || "SECRET123" in it.path })
    }
}
