package app.stakehealth.seeker.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import app.stakehealth.seeker.core.Alert
import app.stakehealth.seeker.core.AlertRecord
import app.stakehealth.seeker.core.CheckStatus
import app.stakehealth.seeker.core.CommissionAnalyzer
import app.stakehealth.seeker.core.CommissionPattern
import app.stakehealth.seeker.core.Delivery
import app.stakehealth.seeker.core.EpochPayout
import app.stakehealth.seeker.core.Flag
import app.stakehealth.seeker.core.Health
import app.stakehealth.seeker.core.RewardsAtRisk
import app.stakehealth.seeker.core.StakeAccount
import app.stakehealth.seeker.core.StakeEpochReward
import app.stakehealth.seeker.core.StakeRewards
import app.stakehealth.seeker.core.Streak
import app.stakehealth.seeker.core.U64_MAX
import app.stakehealth.seeker.core.WatchEntry
import app.stakehealth.seeker.core.WatchKind
import app.stakehealth.seeker.core.WatchState
import app.stakehealth.seeker.data.ClusterStats
import app.stakehealth.seeker.data.CheckResult
import app.stakehealth.seeker.data.DEFAULT_RPC_URL
import app.stakehealth.seeker.data.Directory
import app.stakehealth.seeker.data.DirectoryEntry
import app.stakehealth.seeker.data.Report
import app.stakehealth.seeker.data.ReportSource
import app.stakehealth.seeker.data.SeekerHoldings
import app.stakehealth.seeker.data.StakeEntry
import app.stakehealth.seeker.data.Step
import app.stakehealth.seeker.data.ValidatorEntry
import app.stakehealth.seeker.data.VoteAccountInfo
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.math.BigDecimal

/** Draws every tab with made-up data into app/build/screens, and checks that hiding amounts leaves none on screen. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w400dp-h890dp-xhdpi")
class ScreensTest {
    @get:Rule val rule = createAndroidComposeRule<androidx.activity.ComponentActivity>()

    private val good = "CogentC52e7kktFfWHwsqSmr8LiS1yAtfqhHcftCPcBJ"
    private val toggler = "5AC692spnjbegP7ttCXJEzUe8S81sLYsqJd8Ae6Zv1xU"
    private val wallet = "DFqMwGUvGdeAhDdXFntvWKAk7eaupDrKdXimNUeCNryG"
    private val e = 1123L

    private fun payouts(bps: Int) = (e - 4 until e).reversed().map { EpochPayout(it, 10_000_000, 1_000L * bps) }

    private fun report(withRisk: Boolean): Report {
        val a = CommissionAnalyzer.assess(e, 500, payouts(500), null, null)
        val b = CommissionAnalyzer.assess(e, 0, payouts(10_000), null, null, CommissionPattern(listOf(1120, 1121, 1122), 10_000, 0, true))
        fun info(v: String, bps: Int) = VoteAccountInfo(v, "I$v", bps, 90_000_000_000_000uL, emptyList(), false)
        fun stake(n: Int, v: String, sol: Long, h: Health, c: app.stakehealth.seeker.core.CommissionAssessment, w: StakeRewards) = StakeEntry(
            StakeAccount("Stake$n", v, (sol * 1_000_000_000).toULong(), 1000uL, U64_MAX), (sol * 1_000_000_000 + 2_282_880).toULong(), h, c.displayedBps, c, w,
        )
        val rows = listOf(17_950_000L, 18_210_000L, 17_020_000L, 18_330_000L).mapIndexed { i, x -> StakeEpochReward(e - 1 - i, x, 500, null, null) }
        val none = (1L..4L).map { StakeEpochReward(e - it, 0, 10_000, 2_900_000, 0) }
        val stakes = listOf(stake(1, good, 125, Health(100, emptyList()), a, StakeRewards(rows, null))) +
            if (withRisk) {
                listOf(
                    stake(
                        2, toggler, 20, Health(10, listOf(Flag.NoRewardLastEpoch, Flag.CommissionPattern(11, 10_000, 0), Flag.HighCommission(10_000, true))), b,
                        StakeRewards(none, RewardsAtRisk(2_900_000, 10_000, null)),
                    ),
                )
            } else {
                emptyList()
            }
        return Report(
            wallet, e, 351_000, 432_000, e * 432_000 + 351_000, 214, ClusterStats(700, 10, 20, 1uL), BigDecimal("61.20"), true, stakes,
            listOf(ValidatorEntry(good, info(good, 500), null, a)) + if (withRisk) listOf(ValidatorEntry(toggler, info(toggler, 0), null, b)) else emptyList(),
            emptyList(), emptyList(), SeekerHoldings(BigDecimal(12_345), BigDecimal("0.021"), BigDecimal("259.25"), true, BigDecimal(12_000)),
        )
    }

    private fun state(tab: Screen, withRisk: Boolean = true, hidden: Boolean = false): UiState {
        val now = System.currentTimeMillis()
        val r = report(withRisk)
        return UiState(
            stack = if (tab in TABS) listOf(tab) else listOf(Screen.Home, tab), mainWallet = wallet, hidden = hidden, report = ReportState.Ready(r, updatedAtMs = now - 720_000),
            directory = Directory(
                listOf(DirectoryEntry(good, "I1", "Cogent ⚙️ by SOL Strategies", 500, false, 90_000_000_000_000uL), DirectoryEntry(toggler, "I2", null, 0, false, 9_000_000_000_000uL)), now,
            ),
            watch = WatchState(
                listOf(WatchEntry(wallet, WatchKind.WALLET, streak = Streak(3, e))), check = CheckStatus(now, now - 720_000),
                alerts = listOf(
                    AlertRecord(Alert.Delinquent(wallet, toggler, e - 2), now - 2 * 86_400_000L, Delivery.POSTED),
                    AlertRecord(Alert.CommissionRaised(wallet, good, 500, 1_000, e, e + 2, true, 31), now - 600_000),
                ),
            ),
        )
    }

    private val vm = StakeHealthViewModel(
        sourceFor = {
            object : ReportSource {
                override suspend fun check(address: String, onProgress: (Step) -> Unit, onPartial: (CheckResult) -> Unit) = throw IllegalStateException()
            }
        },
        store = object : SettingsStore {
            override var recent = emptyList<String>()
            override var rpcUrl = DEFAULT_RPC_URL
        },
    )

    private fun draw(name: String, s: UiState) {
        rule.setContent {
            StakeHealthTheme {
                CompositionLocalProvider(LocalHidden provides s.hidden, LocalNames provides s.directory?.names.orEmpty()) {
                    AppScaffold(s, vm, {}, null)
                }
            }
        }
        rule.waitForIdle()
        val v = rule.activity.window.decorView
        val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(b))
        val f = File("build/screens/$name.png").apply { parentFile!!.mkdirs() }
        f.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun homeHealthy() {
        draw("home", state(Screen.Home, withRisk = false))
        rule.onNodeWithText("Healthy").assertIsDisplayed()
    }

    @Test fun homeWithRisk() {
        draw("home_risk", state(Screen.Home))
        rule.onNodeWithText("1 validator to look at").assertIsDisplayed()
        // The average is 88, but one validator takes everything.
        rule.onNodeWithText("At risk").assertIsDisplayed()
    }

    @Test fun homeWithoutWallet() = draw("home_first", UiState())

    @Test fun validators() = draw("validators", state(Screen.Validators))

    @Test fun validatorSearch() = draw("search", state(Screen.Validators).copy(search = "cog"))

    @Test fun rewards() = draw("rewards", state(Screen.Rewards))

    @Test fun alerts() = draw("alerts", state(Screen.Alerts))

    @Test fun settings() = draw("settings", state(Screen.Settings))

    @Test fun fullReport() = draw("report", state(Screen.Report))

    @Test fun validatorDetail() = draw("validator", state(Screen.Validator(toggler)))

    private fun assertNothingPersonal() {
        for (t in listOf("127", "145", "$", "DFqM", "0.0", "12,0", "12,3")) {
            val n = rule.onAllNodesWithText(t, substring = true).fetchSemanticsNodes().map { it.config.toString() }
                .filterNot { "1 SKR = " in it } // a market price, not an amount of the user
            assertEquals("\"$t\" is visible", emptyList<String>(), n)
        }
    }

    @Test fun hiddenHome() {
        draw("home_hidden", state(Screen.Home, hidden = true))
        assertNothingPersonal()
    }

    @Test fun hiddenRewards() {
        draw("rewards_hidden", state(Screen.Rewards, hidden = true))
        assertNothingPersonal()
    }

    @Test fun hiddenReport() {
        draw("report_hidden", state(Screen.Report, hidden = true))
        assertNothingPersonal()
    }

    @Test fun hiddenAlerts() {
        draw("alerts_hidden", state(Screen.Alerts, hidden = true))
        assertNothingPersonal()
    }
}
