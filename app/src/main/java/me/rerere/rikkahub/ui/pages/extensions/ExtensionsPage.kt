package me.rerere.rikkahub.ui.pages.extensions

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import me.rerere.hugeicons.HugeIcons
import me.rerere.rikkahub.R
import me.rerere.hugeicons.stroke.Book03
import me.rerere.hugeicons.stroke.File02
import me.rerere.hugeicons.stroke.Folder01
import me.rerere.hugeicons.stroke.Puzzle
import me.rerere.hugeicons.stroke.Zap
import me.rerere.hugeicons.stroke.McpServer
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.service.LyfclawAccessService
import me.rerere.rikkahub.service.isTenantAdminRole
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.components.ui.CardGroupIcon
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.context.LocalSettings
import me.rerere.rikkahub.ui.theme.CustomColors
import me.rerere.rikkahub.utils.plus
import org.koin.compose.koinInject

@Composable
fun ExtensionsPage() {
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val navController = LocalNavController.current
    // lyfclaw 模式：快捷消息 / 提示词注入是本地概念，后端无对应，隐藏；插件改为走后端。
    val settings = LocalSettings.current
    val isLyfclawLoggedIn = settings.isLyfclawLoggedIn
    val accessService = koinInject<LyfclawAccessService>()
    val canManageLyfclawMcp by produceState(
        initialValue = !isLyfclawLoggedIn,
        key1 = settings.lyfclawBaseUrl,
        key2 = settings.lyfclawToken,
    ) {
        value = if (isLyfclawLoggedIn) {
            isTenantAdminRole(accessService.currentRole())
        } else {
            true
        }
    }

    Scaffold(
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text(stringResource(R.string.extensions_page_title)) },
                navigationIcon = { BackButton() },
                scrollBehavior = scrollBehavior,
                colors = CustomColors.topBarColors
            )
        },
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = CustomColors.topBarColors.containerColor
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = innerPadding + PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item {
                val containerColor = MaterialTheme.colorScheme.primaryContainer
                val contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                CardGroup(
                    title = { Text(stringResource(R.string.extensions_page_section_extensions)) },
                ) {
                    if (!isLyfclawLoggedIn) {
                        item(
                            onClick = { navController.navigate(Screen.QuickMessages) },
                            leadingContent = { CardGroupIcon(HugeIcons.Zap, containerColor = containerColor, contentColor = contentColor) },
                            headlineContent = { Text(stringResource(R.string.assistant_page_quick_messages)) },
                            supportingContent = { Text(stringResource(R.string.extensions_page_quick_messages_desc)) },
                        )
                        item(
                            onClick = { navController.navigate(Screen.Prompts) },
                            leadingContent = { CardGroupIcon(HugeIcons.Book03, containerColor = containerColor, contentColor = contentColor) },
                            headlineContent = { Text(stringResource(R.string.extensions_page_prompts)) },
                            supportingContent = { Text(stringResource(R.string.extensions_page_prompts_desc)) },
                        )
                    }
                    item(
                        onClick = { navController.navigate(Screen.Skills) },
                        leadingContent = { CardGroupIcon(HugeIcons.Puzzle, containerColor = containerColor, contentColor = contentColor) },
                        headlineContent = { Text(stringResource(R.string.extensions_page_agent_skills)) },
                        supportingContent = { Text(stringResource(R.string.extensions_page_agent_skills_desc)) },
                    )
                    // lyfclaw 模式：MCP 由后端托管，仅 owner/admin 可管理；本地模式照旧。
                    if (!isLyfclawLoggedIn || canManageLyfclawMcp) {
                        item(
                            onClick = { navController.navigate(Screen.McpServices) },
                            leadingContent = { CardGroupIcon(HugeIcons.McpServer, containerColor = containerColor, contentColor = contentColor) },
                            headlineContent = { Text(stringResource(R.string.extensions_page_mcp_services)) },
                            supportingContent = { Text(stringResource(R.string.extensions_page_mcp_services_desc)) },
                        )
                    }
                    // lyfclaw 模式：插件由后端管理
                    if (isLyfclawLoggedIn) {
                        item(
                            onClick = { navController.navigate(Screen.Plugins) },
                            leadingContent = { CardGroupIcon(HugeIcons.Puzzle, containerColor = containerColor, contentColor = contentColor) },
                            headlineContent = { Text(stringResource(R.string.extensions_page_plugins)) },
                            supportingContent = { Text(stringResource(R.string.extensions_page_plugins_desc)) },
                        )
                    }
                }
            }
        }
    }
}
