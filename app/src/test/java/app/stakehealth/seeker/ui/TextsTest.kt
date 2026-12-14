package app.stakehealth.seeker.ui

import app.stakehealth.seeker.R
import app.stakehealth.seeker.core.Flag
import app.stakehealth.seeker.core.RugReport
import app.stakehealth.seeker.core.RugVerdict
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
        val flags = listOf(
            Flag.NotDelegated, Flag.Deactivated, Flag.Deactivating, Flag.Activating, Flag.UnknownValidator,
            Flag.Delinquent, Flag.LowCredits(72uL), Flag.CommissionRaised(5, 10), Flag.HighCommission(100),
            Flag.NoRewardLastEpoch, Flag.Superminority, Flag.CommissionRug(3, RugVerdict.SYSTEMATIC),
            Flag.CommissionRug(0, RugVerdict.ACTIVE), Flag.CommissionRug(1, RugVerdict.WARNING),
        )
        flags.forEach { f ->
            val text = s(Texts.flag(f))
            assertTrue("$f -> $text", text.length > 20 && text.endsWith("."))
            assertFalse("$f -> $text", text.contains('%') && !Regex("\\d%").containsMatchIn(text))
        }
        assertEquals("Commission went up from 5% to 10% since your last reward.", s(Texts.flag(Flag.CommissionRaised(5, 10))))
        assertEquals("High commission: the validator keeps 100% of your rewards.", s(Texts.flag(Flag.HighCommission(100))))
        assertTrue(s(Texts.flag(Flag.LowCredits(72uL))).contains("72% of the typical result"))
        assertTrue(s(Texts.flag(Flag.CommissionRug(3, RugVerdict.SYSTEMATIC))).contains("3 times"))
    }

    @Test fun severity() {
        assertTrue(Texts.isSevere(Flag.CommissionRug(2, RugVerdict.SYSTEMATIC)))
        assertFalse(Texts.isSevere(Flag.CommissionRug(1, RugVerdict.WARNING)))
        assertTrue(Texts.isSevere(Flag.Delinquent))
        assertFalse(Texts.isSevere(Flag.Superminority))
    }

    @Test fun rugBannerAndVerdict() {
        val r = RugReport(emptyList(), RugVerdict.SYSTEMATIC)
        assertEquals(
            "Validator 5AC6…v1xU takes 100% of your rewards around every epoch boundary — 0 times in recent history.",
            s(Texts.rugBanner("5AC692spnjbegP7ttCXJEzUe8S81sLYsqJd8Ae6Zv1xU", r, 100)),
        )
        assertEquals("No commission rug pattern found in the recent history.", s(Texts.rugVerdict(RugReport(emptyList(), RugVerdict.NONE), 0)))
        assertTrue(s(Texts.rugVerdict(null, 0)).contains("skipped"))
        assertTrue(s(Texts.rugVerdict(RugReport(emptyList(), RugVerdict.ACTIVE), 100)).contains("100%"))
    }

    @Test fun steps() {
        assertEquals("Validator commission history 2/5", s(Texts.step(Step.ValidatorHistory(2, 5))))
        assertEquals("Stake accounts found: 3", s(Texts.step(Step.StakeAccounts(3))))
        assertEquals("Reading last epoch's rewards", s(Texts.step(Step.Rewards)))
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

    @Test fun lateRaiseMentionsRugPatternAndHours() {
        val late = app.stakehealth.seeker.core.Alert.CommissionRaised(wallet, vote, 0, 100, 1108, lateInEpoch = true, hoursLeft = 13)
        assertEquals("Validator 5AC6…v1xU raised commission to 100%", s(Texts.alertTitle(late)))
        val body = s(Texts.alertBody(late))
        assertTrue(body, body.contains("this looks like the rug pattern", ignoreCase = true))
        assertTrue(body, body.contains("~13 h"))
        assertTrue(body, body.contains("from 0% to 100%"))

        val early = s(Texts.alertBody(late.copy(lateInEpoch = false, from = null)))
        assertFalse(early, early.contains("rug pattern"))
        assertTrue(early, early.contains("from ? to 100%"))
    }

    @Test fun delinquentAndRugTexts() {
        assertTrue(s(Texts.alertTitle(app.stakehealth.seeker.core.Alert.Delinquent(wallet, vote, 1))).contains("offline"))
        assertTrue(s(Texts.alertBody(app.stakehealth.seeker.core.Alert.Delinquent(wallet, vote, 1))).contains("DFqM…NryG"))
        val rug = app.stakehealth.seeker.core.Alert.RugActive(wallet, vote, 100, 11, 1108, lateInEpoch = true, hoursLeft = 4)
        val b = s(Texts.alertBody(rug))
        assertTrue(b, b.contains("~4 h") && b.contains("11") && b.contains("rug pattern"))
        assertFalse(s(Texts.alertBody(rug.copy(lateInEpoch = false))).contains("rug pattern"))
    }
}
