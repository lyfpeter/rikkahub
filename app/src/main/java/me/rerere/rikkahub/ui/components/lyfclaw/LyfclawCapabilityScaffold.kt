package me.rerere.rikkahub.ui.components.lyfclaw

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.TopAppBarScrollBehavior
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.text.style.TextOverflow
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.theme.CustomColors

/**
 * Shared shell for lyfclaw-only capability pages.
 *
 * Keeps the [LargeFlexibleTopAppBar], back navigation, scroll behavior and colors in one place so
 * capability pages only own their title/subtitle and content.
 */
@Composable
fun LyfclawCapabilityScaffold(
    title: String,
    subtitle: String? = null,
    onBack: (() -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
    floatingActionButton: @Composable () -> Unit = {},
    snackbarHost: @Composable () -> Unit = {},
    content: @Composable (PaddingValues) -> Unit,
) {
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            LyfclawCapabilityTopBar(
                title = title,
                subtitle = subtitle,
                onBack = onBack,
                actions = actions,
                scrollBehavior = scrollBehavior,
            )
        },
        floatingActionButton = floatingActionButton,
        snackbarHost = snackbarHost,
        containerColor = CustomColors.topBarColors.containerColor,
        content = content,
    )
}

/**
 * Same top bar as [LyfclawCapabilityScaffold], for dual-mode pages (e.g. Stats) that keep their
 * own [Scaffold] in non-lyfclaw mode.
 */
@Composable
fun LyfclawCapabilityTopBar(
    title: String,
    subtitle: String? = null,
    onBack: (() -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
    scrollBehavior: TopAppBarScrollBehavior? = null,
) {
    LargeFlexibleTopAppBar(
        title = {
            Text(
                text = title,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        subtitle = if (subtitle == null) {
            null
        } else {
            {
                Text(
                    text = subtitle,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        },
        navigationIcon = { BackButton(onClick = onBack) },
        actions = actions,
        scrollBehavior = scrollBehavior,
        colors = CustomColors.topBarColors,
    )
}
