package app.stakehealth.seeker.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.background
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

object Palette {
    val Good = Color(0xFF3DDC84)
    val Fair = Color(0xFFFFB020)
    val Bad = Color(0xFFFF5A5F)
    val Muted = Color(0xFF8A93A6)
    val BannerBg = Color(0xFF5C1518)
}

private val Scheme = darkColorScheme(
    primary = Color(0xFF14F195),
    onPrimary = Color(0xFF00281A),
    secondary = Color(0xFF9945FF),
    background = Color(0xFF0E1014),
    surface = Color(0xFF0E1014),
    surfaceVariant = Color(0xFF1B1F27),
    surfaceContainer = Color(0xFF171A21),
    surfaceContainerHigh = Color(0xFF1E222B),
    error = Palette.Bad,
)

@Composable
fun StakeHealthTheme(content: @Composable () -> Unit) = MaterialTheme(colorScheme = Scheme, content = content)

fun ScoreBand.color(): Color = when (this) {
    ScoreBand.GOOD -> Palette.Good
    ScoreBand.FAIR -> Palette.Fair
    ScoreBand.BAD -> Palette.Bad
    ScoreBand.NOT_EARNING -> Palette.Muted
}

@Composable
fun UiText.resolve(): String = stringResource(id, *args.toTypedArray())

@Composable
fun ScoreBadge(score: Int?, modifier: Modifier = Modifier) {
    val band = Format.scoreBand(score)
    Box(
        modifier
            .clip(RoundedCornerShape(12.dp))
            .background(band.color())
            .padding(horizontal = 12.dp, vertical = 6.dp),
    ) {
        Text(
            text = score?.toString() ?: stringResource(app.stakehealth.seeker.R.string.report_not_earning),
            color = Color(0xFF0E1014),
            fontWeight = FontWeight.Bold,
            style = if (score != null) MaterialTheme.typography.titleLarge else MaterialTheme.typography.labelLarge,
        )
    }
}
