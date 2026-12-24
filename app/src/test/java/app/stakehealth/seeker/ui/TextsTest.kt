package app.stakehealth.seeker.ui

import app.stakehealth.seeker.R
import app.stakehealth.seeker.core.Alert
import app.stakehealth.seeker.core.ChargedGap
import app.stakehealth.seeker.core.CommissionAnalyzer
import app.stakehealth.seeker.core.CommissionPattern
import app.stakehealth.seeker.core.Confidence
import app.stakehealth.seeker.core.EpochPayout
import app.stakehealth.seeker.core.Evidence
import app.stakehealth.seeker.core.EvidenceKind
import app.stakehealth.seeker.core.EvidenceSource
import app.stakehealth.seeker.core.Flag
import app.stakehealth.seeker.core.PendingIncrease
import app.stakehealth.seeker.data.ReportError
import app.stakehealth.seeker.data.RpcError
import app.stakehealth.seeker.data.Step
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory

/** Resolves [UiText] against the real strings.xml, the way Android would, without Robolectric. */
object Strings {
    private val byName: Map<String, String> by lazy {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File("src/main/res/values/strings.xml"))
        val nodes = doc.getElementsByTagName("string")
        (0 until nodes.length).associate { i ->
            val n = nodes.item(i)
            n.attributes.getNamedItem("name").nodeValue to n.textContent.replace("\\'", "'").replace("\\\"", "\"")
        }
    }
    private val nameById: Map<Int, String> by lazy {
        R.string::class.java.fields.associate { it.getInt(null) to it.name }
    }

    fun resolve(t: UiText): String {
        val raw = byName.getValue(nameById.getValue(t.id))
        return if (t.args.isEmpty()) raw else String.format(Locale.US, raw, *t.args.toTypedArray())
    }
}

class TextsTest {
    private fun s(t: UiText) = Strings.resolve(t)

    @Test fun everyFlagHasAPlainEnglishExplanation() {
        val ahead = PendingIncrease(500, 1_000, 1125, exact = true)
        val flags = listOf(
            Flag.NotDelegated, Flag.Deactivated, Flag.Deactivating, Flag.Activating, Flag.UnknownValidator,
            Flag.Delinquent, Flag.LowCredits(72uL), Flag.HighCommission(10_000, true), Flag.HighCommission(5_550, false),
            Flag.NoRewardLastEpoch, Flag.Superminority, Flag.CommissionIncrease(ahead), Flag.CommissionIncrease(ahead.copy(fromEpoch = 1123)),
            Flag.CommissionIncrease(ahead.copy(exact = false)), Flag.CommissionPattern(6, 10_000, 0), Flag.CommissionUnverified,
        )
        val texts = flags.map { s(Texts.flag(it, 1123)) }
        assertEquals(texts.size, texts.toSet().size)
        texts.forEach { text ->
            assertTrue(text, text.length > 20 && text.endsWith("."))
            assertFalse(text, text.contains('%') && !Regex("\\d%").containsMatchIn(text))
        }
        assertEquals(
            "Commission goes up from 5% to 10%, for rewards from epoch 1125 on. Unstaking before the end of epoch 1124 avoids it.",
            s(Texts.flag(Flag.CommissionIncrease(ahead), 1123)),
        )
        assertEquals("High commission: the validator keeps 100% of your rewards.", s(Texts.flag(Flag.HighCommission(10_000, true), 1123)))
        assertTrue(s(Texts.flag(Flag.LowCredits(72uL), 1123)).contains("72% of the typical result"))
    }

    @Test fun severity() {
        assertTrue(Texts.isSevere(Flag.CommissionPattern(3, 10_000, 0)))
        assertFalse(Texts.isSevere(Flag.CommissionIncrease(PendingIncrease(0, 500, 1125, true))))
        assertTrue(Texts.isSevere(Flag.Delinquent))
        assertFalse(Texts.isSevere(Flag.Superminority))
    }

    private fun assess(shown: Int, charged: Int?) = CommissionAnalyzer.assess(
        1123, shown, listOfNotNull(charged?.let { EpochPayout(1122, 1_000_000_000, 100_000L * it) }), null, null,
    )

    @Test fun commissionLineSeparatesShownFromCharged() {
        assertEquals("Commission: 5% (confirmed by the payout of epoch 1122)", s(Texts.commission(500, assess(500, 500))))
        assertEquals("Commission shown: 0%. Charged for epoch 1122: 100%", s(Texts.commission(0, assess(0, 10_000))))
        assertEquals("Commission shown: 5% (charged rate not available)", s(Texts.commission(500, assess(500, null))))
        assertEquals("Commission shown: 5% (checking what is charged…)", s(Texts.commission(500, null)))
        assertEquals("Commission not available", s(Texts.commission(null, null)))
    }

    @Test fun banners() {
        val vote = "5AC692spnjbegP7ttCXJEzUe8S81sLYsqJd8Ae6Zv1xU"
        val p = CommissionPattern(listOf(1120, 1121, 1122), 10_000, 0, confirmedByPayout = true)
        assertEquals(
            "Validator 5AC6…v1xU: rewards were charged at 100% although it showed 0% for part of the time. Seen in 3 epochs.",
            s(Texts.banner(vote, assess(0, 10_000).copy(pattern = p))!!),
        )
        assertTrue(s(Texts.banner(vote, assess(0, 10_000).copy(pattern = p.copy(confirmedByPayout = false)))!!).contains("repeatedly changes"))
        assertTrue(s(Texts.banner(vote, assess(9_000, 0))!!).contains("raised its commission from 0% to 90%"))
        // An ordinary raise and a matching commission get no banner.
        assertEquals(null, Texts.banner(vote, assess(500, 0)))
        assertEquals(null, Texts.banner(vote, assess(10_000, 10_000)))
    }

    @Test fun everyEvidenceHasATitleABodyAndASource() {
        EvidenceKind.values().forEach { k ->
            Confidence.values().forEach { c ->
                val e = Evidence(k, EvidenceSource.PAYOUTS, c, 500, 1_000, 1122, 4, ChargedGap.CUSTOM_COLLECTOR)
                assertTrue(s(Texts.evidenceTitle(e)).isNotBlank())
                assertTrue(s(Texts.evidenceBody(e)).endsWith("."))
            }
        }
        EvidenceSource.values().forEach { assertTrue(s(Texts.source(it)).isNotBlank()) }
        ChargedGap.values().forEach { assertTrue(s(Texts.gap(it)).endsWith(".")) }
    }

    @Test fun noTextAccusesOrRepeatsTheOldTimingError() {
        val xml = File("src/main/res/values/strings.xml").readText()
        listOf("rug", "fraud", "scam", "steal", "secretly", "takes your rewards", "rewards are paid at epoch end", "right before").forEach {
            assertFalse(it, Regex("\\b$it\\b", RegexOption.IGNORE_CASE).containsMatchIn(xml.replace(Regex("name=\"[^\"]*\""), "")))
        }
    }

    @Test fun steps() {
        assertEquals("Validator commission history 2/5", s(Texts.step(Step.ValidatorHistory(2, 5))))
        assertEquals("Stake accounts found: 3", s(Texts.step(Step.StakeAccounts(3))))
        assertEquals("Reading payouts of the last epochs", s(Texts.step(Step.Rewards)))
    }

    @Test fun errorsMapToFriendlyMessages() {
        assertEquals(Failure.InvalidAddress, Texts.failureOf(ReportError.InvalidAddress("x")))
        assertEquals(Failure.TooManyStakeAccounts(512), Texts.failureOf(ReportError.TooManyStakeAccounts(512)))
        assertEquals(Failure.RateLimited, Texts.failureOf(RpcError.RateLimited(null)))
        assertEquals(Failure.Network("getEpochInfo: HTTP 503"), Texts.failureOf(RpcError.Network("getEpochInfo: HTTP 503")))
        assertTrue(s(Texts.failure(Failure.TooManyStakeAccounts(512))).contains("512 stake accounts"))
        assertTrue(s(Texts.failure(Failure.RateLimited)).contains("private RPC"))
        assertEquals("Could not reach the network. Check your connection and retry.", s(Texts.failure(Failure.Network(null))))
        assertTrue(s(Texts.failure(Failure.Network("timeout"))).contains("(timeout)"))
    }
}

class AlertTextsTest {
    private fun s(t: UiText) = Strings.resolve(t)
    private val vote = "5AC692spnjbegP7ttCXJEzUe8S81sLYsqJd8Ae6Zv1xU"
    private val wallet = "DFqMwGUvGdeAhDdXFntvWKAk7eaupDrKdXimNUeCNryG"

    private fun raise(fromEpoch: Long, exact: Boolean) = Alert.CommissionRaised(wallet, vote, 0, 10_000, 1123, fromEpoch, exact, hoursToAct = 34)

    @Test fun raiseSaysWhenItCountsAndUntilWhenToAct() {
        assertEquals("Validator 5AC6…v1xU raised commission to 100%", s(Texts.alertTitle(raise(1125, true))))
        assertEquals(
            "From 0% to 100%. It applies to rewards from epoch 1125 on. Unstaking before the end of epoch 1124 (in ~34 h) avoids the new rate.",
            s(Texts.alertBody(raise(1125, true))),
        )
        assertTrue(s(Texts.alertBody(raise(1124, false))).contains("It can apply to rewards from epoch 1124 on"))
        assertTrue(s(Texts.alertBody(raise(1123, false))).contains("can already apply to rewards of epoch 1123"))
    }

    @Test fun delinquentTexts() {
        assertTrue(s(Texts.alertTitle(Alert.Delinquent(wallet, vote, 1))).contains("offline"))
        assertTrue(s(Texts.alertBody(Alert.Delinquent(wallet, vote, 1))).contains("DFqM…NryG"))
    }
}
