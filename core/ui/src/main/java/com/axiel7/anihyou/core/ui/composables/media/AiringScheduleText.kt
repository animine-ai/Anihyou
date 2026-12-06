package com.axiel7.anihyou.core.ui.composables.media

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import com.axiel7.anihyou.core.model.media.episodesBehind
import com.axiel7.anihyou.core.model.media.isBehind
import com.axiel7.anihyou.core.network.fragment.CommonMediaListEntry
import com.axiel7.anihyou.core.resources.R
import com.axiel7.anihyou.core.ui.utils.ComposeDateUtils.secondsToLegibleText
import kotlinx.coroutines.delay
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes

@Composable
fun AiringScheduleText(
    item: CommonMediaListEntry,
    modifier: Modifier = Modifier,
    textAlign: TextAlign? = null,
    showBehind: Boolean = true,
) {
    item.media?.nextAiringEpisode?.let { nextAiringEpisode ->
        // Where the caller hides the behind count (the source decides it there), the countdown stays a countdown.
        val isBehind = showBehind && item.isBehind()
        var timeUntilAiring by remember {
            mutableLongStateOf(
                if (!isBehind) {
                    nextAiringEpisode.airingAt - Clock.System.now().epochSeconds
                } else 0
            )
        }

        LaunchedEffect(timeUntilAiring) {
            while (timeUntilAiring > 0) {
                delay(1.minutes)
                timeUntilAiring = nextAiringEpisode.airingAt - Clock.System.now().epochSeconds
            }
        }

        Text(
            text =
                if (isBehind || (showBehind && timeUntilAiring <= 0)) {
                    val episodes = item.episodesBehind()
                    if (item.media?.basicMediaDetails?.episodes != 1) {
                        pluralStringResource(
                            id = R.plurals.num_episodes_behind,
                            count = episodes,
                            episodes
                        )
                    } else ""
                } else {
                    if (item.media?.basicMediaDetails?.episodes == 1) {
                        stringResource(
                            R.string.airing_in,
                            timeUntilAiring.coerceAtLeast(0).secondsToLegibleText()
                        )
                    } else {
                        stringResource(
                            R.string.episode_in_time,
                            nextAiringEpisode.episode,
                            timeUntilAiring.coerceAtLeast(0).secondsToLegibleText()
                        )
                    }
                },
            modifier = modifier,
            color = if (isBehind) MaterialTheme.colorScheme.primary
            else MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.labelLarge,
            textAlign = textAlign,
        )
    }
}
