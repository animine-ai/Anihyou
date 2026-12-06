package com.axiel7.anihyou.ui.screens.main.composables

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.graphics.res.animatedVectorResource
import androidx.compose.animation.graphics.res.rememberAnimatedVectorPainter
import androidx.compose.animation.graphics.vector.AnimatedImageVector
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.painterResource
import androidx.compose.runtime.key
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.style.TextAlign
import com.axiel7.anihyou.core.ui.common.BottomDestination
import com.axiel7.anihyou.core.ui.common.BottomDestination.Companion.testTag
import com.axiel7.anihyou.core.ui.common.LocalNavActionManager
import com.axiel7.anihyou.core.ui.common.navigation.Route

@Composable
fun MainBottomNavBar(
    currentTopRoute: Route,
    isVisible: Boolean,
    onItemSelected: (Int) -> Unit,
    destinations: List<BottomDestination> = BottomDestination.values,
) {
    val navActionManager = LocalNavActionManager.current
    AnimatedVisibility(
        visible = isVisible,
        enter = slideInVertically(initialOffsetY = { it }),
        exit = slideOutVertically(targetOffsetY = { it })
    ) {
        // A promoted chart carries its media type in the label ("Anime · Top 100") and wraps to two lines on a phone. When one
        // is in the bar, every label reserves two lines so the five icons stay on one line instead of one sitting higher.
        val reserveTwoLines = destinations.any { it.route is Route.ChartMain }
        NavigationBar {
            destinations.forEach { dest ->
                key(dest.stableId) {
                val isSelected = dest.route == currentTopRoute

                val image = if (dest.animatedIcon) AnimatedImageVector.animatedVectorResource(dest.icon) else null
                var atEnd by rememberSaveable { mutableStateOf(isSelected) }

                LaunchedEffect(isSelected) {
                    atEnd = isSelected
                }

                NavigationBarItem(
                    icon = {
                        Icon(
                            painter = if (image != null) rememberAnimatedVectorPainter(image, atEnd) else painterResource(dest.icon),
                            contentDescription = dest.displayTitle(),
                        )
                    },
                    modifier = Modifier.semantics {
                        testTagsAsResourceId = true
                        testTag = dest.testTag
                    },
                    label = {
                        Text(
                            text = dest.displayTitle(),
                            textAlign = TextAlign.Center,
                            minLines = if (reserveTwoLines) 2 else 1,
                        )
                    },
                    selected = isSelected,
                    onClick = {
                        if (isSelected) {
                            when (dest) {
                                BottomDestination.Home -> navActionManager.toNotifications()

                                BottomDestination.Profile -> navActionManager.toSettings()

                                BottomDestination.Explore -> navActionManager.toSearch()

                                else -> {}
                            }
                        } else {
                            atEnd = !atEnd
                            onItemSelected(dest.index)
                            navActionManager.navigate(dest.route)
                        }
                    }
                )
                }
            }
        }
    }
}
