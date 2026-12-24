package app.stakehealth.seeker.data

import app.stakehealth.seeker.core.Base58
import app.stakehealth.seeker.core.DeactivateTx
import app.stakehealth.seeker.core.STAKE_PROGRAM
import app.stakehealth.seeker.core.U64_MAX
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64

class StakeActionsTest {
    private val chain = MockChain()

    @After fun tearDown() = chain.close()

    private val wallet = "DFqMwGUvGdeAhDdXFntvWKAk7eaupDrKdXimNUeCNryG"
    private val stake = "CogentC52e7kktFfWHwsqSmr8LiS1yAtfqhHcftCPcBJ"
    private val voter = "5AC692spnjbegP7ttCXJEzUe8S81sLYsqJd8Ae6Zv1xU"
    private val blockhash = "EkSnNWid2cvwEVnVx9aBqawnmiCNiDgp3gUdkDPTKN1N"

    private fun stakeData(staker: String, deactivation: ULong = U64_MAX): ByteArray {
        val b = ByteBuffer.allocate(200).order(ByteOrder.LITTLE_ENDIAN)
        b.putInt(0, 2)
        b.putLong(4, 2_282_880)
        Base58.decode(staker).forEachIndexed { i, x -> b.put(12 + i, x) }
        Base58.decode(staker).forEachIndexed { i, x -> b.put(44 + i, x) }
        Base58.decode(voter).forEachIndexed { i, x -> b.put(124 + i, x) }
        b.putLong(156, 5_000_000_000)
        b.putLong(164, 900)
        b.putLong(172, deactivation.toLong())
        return b.array()
    }

    private fun install(data: ByteArray, simErr: Any? = null) {
        chain.rpc["getAccountInfo"] = {
            rpcResult(
                JSONObject().put("context", JSONObject().put("slot", 1)).put(
                    "value",
                    JSONObject().put("data", JSONArray().put(Base64.getEncoder().encodeToString(data)).put("base64"))
                        .put("lamports", 5_002_282_880L).put("owner", STAKE_PROGRAM),
                ),
            )
        }
        chain.rpc["getEpochInfo"] = {
            rpcResult(JSONObject().put("epoch", 1108).put("slotIndex", 400_000).put("slotsInEpoch", 432_000).put("absoluteSlot", 478_656_000L + 400_000))
        }
        chain.rpc["getRecentPerformanceSamples"] = {
            rpcResult(JSONArray().put(JSONObject().put("slot", 1).put("numSlots", 150).put("numTransactions", 1).put("samplePeriodSecs", 60)))
        }
        chain.rpc["getLatestBlockhash"] = {
            rpcResult(JSONObject().put("context", JSONObject().put("slot", 1)).put("value", JSONObject().put("blockhash", blockhash).put("lastValidBlockHeight", 123)))
        }
        chain.rpc["simulateTransaction"] = {
            rpcResult(
                JSONObject().put("context", JSONObject().put("slot", 1)).put(
                    "value",
                    JSONObject().put("err", simErr ?: JSONObject.NULL)
                        .put("logs", JSONArray().put("Program Stake11111111111111111111111111111111111111 invoke [1]").put("Program log: boom"))
                        .put("unitsConsumed", 1500),
                ),
            )
        }
    }

    @Test fun preparesSimulatesAndExplains() = runBlocking {
        install(stakeData(wallet))
        val p = StakeActions(chain.solanaRpc()).prepareDeactivate(wallet, stake)
        assertTrue(p.canSign)
        assertEquals(5_000_000_000uL, p.stakeLamports)
        assertEquals(5_002_282_880uL, p.balanceLamports)
        assertEquals(5_000L, p.feeLamports)
        // 32,000 slots left × 400 ms = 3.56 h -> ~4 h (rounded up).
        assertEquals(4L, p.hoursLeft)
        assertArrayEquals(DeactivateTx.message(wallet, stake, blockhash), p.message)
        assertArrayEquals(DeactivateTx.unsignedTransaction(p.message), p.transaction)

        val sim = chain.rpcBodies.single { it.getString("method") == "simulateTransaction" }.getJSONArray("params")
        assertArrayEquals(p.transaction, Base64.getDecoder().decode(sim.getString(0)))
        val cfg = sim.getJSONObject(1)
        assertEquals("base64", cfg.getString("encoding"))
        assertFalse(cfg.getBoolean("sigVerify"))
        assertTrue(cfg.getBoolean("replaceRecentBlockhash"))
    }

    @Test fun failedSimulationBlocksSigning() = runBlocking {
        install(stakeData(wallet), simErr = JSONObject().put("InstructionError", JSONArray().put(0).put("MissingRequiredSignature")))
        val p = StakeActions(chain.solanaRpc()).prepareDeactivate(wallet, stake)
        assertFalse(p.canSign)
        assertEquals("{\"InstructionError\":[0,\"MissingRequiredSignature\"]} (Program log: boom)", p.simulation.reason)
    }

    @Test fun refusesWhenNotStakerOrNotActive() = runBlocking {
        install(stakeData(stake))
        val e1 = runCatching { StakeActions(chain.solanaRpc()).prepareDeactivate(wallet, stake) }.exceptionOrNull()
        assertTrue("$e1", e1 is DeactivateRefused)
        install(stakeData(wallet, deactivation = 1100uL))
        val e2 = runCatching { StakeActions(chain.solanaRpc()).prepareDeactivate(wallet, stake) }.exceptionOrNull()
        assertTrue("$e2", e2 is DeactivateRefused)
        // Nothing was simulated for a refused account.
        assertFalse(chain.rpcMethods.contains("simulateTransaction"))
    }

    @Test fun expiredBlockhashEndsTheWaitEarly() = runBlocking {
        chain.rpc["getBlockHeight"] = { rpcResult(501) }
        chain.rpc["getSignatureStatuses"] = { rpcResult(JSONObject().put("value", JSONArray().put(JSONObject.NULL))) }
        val a = StakeActions(chain.solanaRpc())
        assertEquals(Confirmation.Expired, a.awaitConfirmation("sig", 500, timeoutMs = 5_000, intervalMs = 1))
        // Status unreadable: not known to be expired.
        chain.rpc["getSignatureStatuses"] = { rpcError(-32005, "Node is behind") }
        assertEquals(Confirmation.TimedOut, a.awaitConfirmation("sig", 500, timeoutMs = 50, intervalMs = 5))
    }

    @Test fun freshBlockhashChangesNothingElse() = runBlocking {
        install(stakeData(wallet))
        val a = StakeActions(chain.solanaRpc())
        val p = a.prepareDeactivate(wallet, stake)
        val newer = "11111111111111111111111111111111"
        chain.rpc["getLatestBlockhash"] = { rpcResult(JSONObject().put("value", JSONObject().put("blockhash", newer).put("lastValidBlockHeight", 456))) }
        val f = a.withFreshBlockhash(p)
        assertEquals(456L, f.lastValidBlockHeight)
        assertArrayEquals(DeactivateTx.message(wallet, stake, newer), f.message)
        assertArrayEquals(DeactivateTx.unsignedTransaction(f.message), f.transaction)
        val differing = p.message.indices.filter { p.message[it] != f.message[it] }
        assertTrue(differing.isNotEmpty() && differing.last() - differing.first() < 32) // only the blockhash field
        assertEquals(p.copy(blockhash = newer, lastValidBlockHeight = 456, message = f.message, transaction = f.transaction), f)
    }

    @Test fun confirmationPolling() = runBlocking {
        chain.rpc["getBlockHeight"] = { rpcResult(499) }
        var n = 0
        chain.rpc["getSignatureStatuses"] = {
            n++
            val v = if (n < 3) JSONObject.NULL else JSONObject().put("slot", 1).put("confirmations", 0).put("err", JSONObject.NULL).put("confirmationStatus", "confirmed")
            rpcResult(JSONObject().put("context", JSONObject().put("slot", 1)).put("value", JSONArray().put(v)))
        }
        val a = StakeActions(chain.solanaRpc())
        assertEquals(Confirmation.Confirmed, a.awaitConfirmation("sig", 500, timeoutMs = 5_000, intervalMs = 1))
        assertEquals(3, n)

        chain.rpc["getSignatureStatuses"] = {
            rpcResult(JSONObject().put("value", JSONArray().put(JSONObject().put("err", JSONObject().put("InstructionError", JSONArray().put(0).put("Custom"))).put("confirmationStatus", "processed"))))
        }
        assertTrue(a.awaitConfirmation("sig", 500, timeoutMs = 5_000, intervalMs = 1) is Confirmation.Failed)

        chain.rpc["getSignatureStatuses"] = { rpcResult(JSONObject().put("value", JSONArray().put(JSONObject.NULL))) }
        assertEquals(Confirmation.TimedOut, a.awaitConfirmation("sig", 500, timeoutMs = 50, intervalMs = 5))
    }
}
