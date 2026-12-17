package me.rerere.rikkahub.ui.pages.home

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Add01
import me.rerere.hugeicons.stroke.BubbleChat
import me.rerere.hugeicons.stroke.Compass01
import me.rerere.hugeicons.stroke.Delete01
import me.rerere.hugeicons.stroke.PencilEdit01
import me.rerere.hugeicons.stroke.Settings03
import me.rerere.hugeicons.stroke.UserMultiple
import me.rerere.rikkahub.R
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.model.Avatar
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.service.LyfclawAccessService
import me.rerere.rikkahub.service.LyfclawBot
import me.rerere.rikkahub.service.isTenantAdminRole
import me.rerere.rikkahub.ui.components.ui.UIAvatar
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.context.LocalSettings
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.rikkahub.ui.hooks.getOrCreateLyfclawBotConversationId
import me.rerere.rikkahub.ui.pages.assistant.BotEditSheet
import me.rerere.rikkahub.ui.pages.assistant.GroupCreateSheet
import me.rerere.rikkahub.ui.pages.chat.groupConversationTitle
import me.rerere.rikkahub.ui.pages.setting.SettingPage
import me.rerere.ui.toast.ToastType
import org.koin.androidx.compose.koinViewModel
import org.koin.compose.koinInject
import kotlin.uuid.Uuid

private enum class HomeTab(val labelRes: Int, val icon: ImageVector) {
    Chats(R.string.home_tab_chats, HugeIcons.BubbleChat),
    Contacts(R.string.home_tab_contacts, HugeIcons.UserMultiple),
    Discover(R.string.home_tab_discover, HugeIcons.Compass01),
    Me(R.string.home_tab_me, HugeIcons.Settings03),
}

/**
 * 微信式主页面：底栏「会话 / 通讯录 / 发现 / 我的」四 tab。
 * 聊天页改为压栈进入（无抽屉），从聊天页返回回到这里并保持 tab 状态。
 */
@Composable
fun HomePage(vm: HomeVM = koinViewModel()) {
    var selectedTab by rememberSaveable { mutableStateOf(0) }
    val navController = LocalNavController.current

    Scaffold(
        bottomBar = {
            NavigationBar {
                HomeTab.entries.forEachIndexed { index, tab ->
                    NavigationBarItem(
                        selected = selectedTab == index,
                        onClick = { selectedTab = index },
                        icon = { Icon(tab.icon, contentDescription = stringResource(tab.labelRes)) },
                        label = { Text(stringResource(tab.labelRes)) },
                        colors = NavigationBarItemDefaults.colors(
                            indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                        ),
                    )
                }
            }
        },
        containerColor = MaterialTheme.colorScheme.background,
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            val currentTab = HomeTab.entries.getOrNull(selectedTab) ?: HomeTab.Chats
            AnimatedContent(
                targetState = currentTab,
                transitionSpec = {
                    // 与主导航一致的轻量淡入淡出
                    fadeIn(tween(150)) togetherWith fadeOut(tween(150))
                },
                label = "homeTab",
            ) { tab ->
                when (tab) {
                    HomeTab.Chats -> ChatsTab(
                        vm,
                        onSelectChat = { navController.navigate(it) { launchSingleTop = true } },
                    )
                    HomeTab.Contacts -> ContactsTab(vm)
                    HomeTab.Discover -> DiscoverTab()
                    HomeTab.Me -> SettingPage()
                }
            }
        }
    }
}

// ---------------- 会话 tab：单聊固定窗口 + 群聊 ----------------

@Composable
private fun ChatsTab(vm: HomeVM, onSelectChat: (Screen.Chat) -> Unit) {
    val context = LocalContext.current
    val settings by settingsState()
    val bots by vm.bots.collectAsStateWithLifecycle()
    val currentBotLabel by vm.currentBotLabel.collectAsStateWithLifecycle()
    val groups by vm.groupConversations.collectAsStateWithLifecycle()
    val loading by vm.loading.collectAsStateWithLifecycle()
    val toaster = LocalToaster.current

    // bot.label → displayName（群标题用）
    val botNameByLabel = remember(bots) {
        bots.associate { it.label to (it.displayName ?: "").ifBlank { it.label } }
    }
    // bot.label → 固定单聊窗口 id（SharedPreferences，首次访问生成并记住）
    val windowIdByLabel = remember(bots) {
        bots.associate { it.label to context.getOrCreateLyfclawBotConversationId(it.label) }
    }

    // 微信式预览：各固定窗口/群聊的最后一条消息 + 更新时间（响应式，落库即刷新）
    val previewIds = remember(windowIdByLabel, groups) {
        (windowIdByLabel.values.map { Uuid.parse(it) } + groups.map { it.id }).distinct()
    }
    val previews by produceState<Map<Uuid, ChatPreview>>(emptyMap(), previewIds) {
        vm.observeChatPreviews(previewIds).collect { value = it }
    }
    // 按最近消息时间倒序（微信式）；无消息的窗口保持原序沉底
    val sortedBots = remember(bots, windowIdByLabel, previews) {
        bots.sortedByDescending { bot ->
            windowIdByLabel[bot.label]?.let { previews[Uuid.parse(it)]?.timeMillis } ?: 0L
        }
    }
    val sortedGroups = remember(groups, previews) {
        groups.sortedByDescending { previews[it.id]?.timeMillis ?: 0L }
    }

    fun openBotConversation(bot: LyfclawBot) {
        val id = windowIdByLabel[bot.label]
            ?: context.getOrCreateLyfclawBotConversationId(bot.label)
        if (bot.label != settings.lyfclawBotLabel) {
            vm.selectBot(bot)
        }
        // 固定窗口若是群（曾被就地转群），直接打开，会话页内可清空成员退回单聊
        onSelectChat(Screen.Chat(id))
    }

    var groupToRename by remember { mutableStateOf<Conversation?>(null) }
    var groupToDelete by remember { mutableStateOf<Conversation?>(null) }
    var renameValue by remember { mutableStateOf("") }

    Column(modifier = Modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text(stringResource(R.string.home_tab_chats)) },
            colors = TopAppBarDefaults.topAppBarColors(
                containerColor = Color.Transparent,
            ),
        )
        when {
            loading && bots.isEmpty() -> {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            }
            else -> {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    // 单聊：每个 bot 一个固定窗口，微信式显示最后一条消息与时间
                    items(sortedBots, key = { "bot:${it.label}" }) { bot ->
                        val windowId = windowIdByLabel.getValue(bot.label)
                        val preview = previews[Uuid.parse(windowId)]
                        ConversationRow(
                            title = (bot.displayName ?: "").ifBlank { bot.label },
                            subtitle = preview?.text,
                            timeText = preview?.timeMillis?.let { formatChatTime(it) },
                            selected = bot.label == currentBotLabel && groups.none {
                                it.id.toString() == windowId
                            },
                            onClick = { openBotConversation(bot) },
                        )
                    }
                    // 群聊
                    if (groups.isNotEmpty()) {
                        item(key = "group-header") { SectionHeader(stringResource(R.string.lyfclaw_drawer_groups)) }
                    }
                    items(sortedGroups, key = { "group:${it.id}" }) { group ->
                        val preview = previews[group.id]
                        GroupRow(
                            title = groupConversationTitle(group, botNameByLabel),
                            subtitle = preview?.text,
                            timeText = preview?.timeMillis?.let { formatChatTime(it) },
                            onClick = { onSelectChat(Screen.Chat(group.id.toString())) },
                            onRename = {
                                groupToRename = group
                                renameValue = groupConversationTitle(group, botNameByLabel)
                            },
                            onDelete = { groupToDelete = group },
                        )
                    }
                }
            }
        }
    }

    // 群重命名
    groupToRename?.let { group ->
        AlertDialog(
            onDismissRequest = { groupToRename = null },
            title = { Text(stringResource(R.string.chat_page_edit_title)) },
            text = {
                OutlinedTextField(
                    value = renameValue,
                    onValueChange = { renameValue = it },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    // 走会话页服务更新标题；这里先落库
                    vm.renameGroup(group) { renameValue }
                    groupToRename = null
                }) { Text(stringResource(R.string.chat_page_save)) }
            },
            dismissButton = {
                TextButton(onClick = { groupToRename = null }) {
                    Text(stringResource(R.string.chat_page_cancel))
                }
            },
        )
    }

    // 群删除确认
    groupToDelete?.let { group ->
        AlertDialog(
            onDismissRequest = { groupToDelete = null },
            title = { Text(stringResource(R.string.chat_page_delete)) },
            text = { Text(stringResource(R.string.lyfclaw_group_delete_confirm, groupConversationTitle(group, botNameByLabel))) },
            confirmButton = {
                TextButton(onClick = {
                    // 删除的群若占用了当前 bot 的固定窗口，由 VM 回传 botLabel，
                    // 这里换算回固定单聊窗口 id 导航
                    vm.deleteGroup(group.id) { botLabel ->
                        if (botLabel != null && group.id.toString() ==
                            context.getOrCreateLyfclawBotConversationId(botLabel)
                        ) {
                            onSelectChat(Screen.Chat(context.getOrCreateLyfclawBotConversationId(botLabel)))
                        }
                    }
                    groupToDelete = null
                }) { Text(stringResource(R.string.chat_page_delete)) }
            },
            dismissButton = {
                TextButton(onClick = { groupToDelete = null }) {
                    Text(stringResource(R.string.chat_page_cancel))
                }
            },
        )
    }
}

@Composable
private fun ConversationRow(
    title: String,
    selected: Boolean,
    onClick: () -> Unit,
    subtitle: String? = null,
    timeText: String? = null,
) {
    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = if (selected) MaterialTheme.colorScheme.surfaceContainerHigh else Color.Transparent,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            UIAvatar(
                name = title,
                value = Avatar.Dummy,
                modifier = Modifier.size(44.dp),
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!subtitle.isNullOrBlank()) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (timeText != null) {
                Text(
                    text = timeText,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun GroupRow(
    title: String,
    onClick: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
    subtitle: String? = null,
    timeText: String? = null,
) {
    var showMenu by remember { mutableStateOf(false) }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .combinedClickable(
                onClick = onClick,
                onLongClick = { showMenu = true },
            ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(
                imageVector = HugeIcons.UserMultiple,
                contentDescription = null,
                modifier = Modifier.size(24.dp),
                tint = MaterialTheme.colorScheme.primary,
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!subtitle.isNullOrBlank()) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (timeText != null) {
                Text(
                    text = timeText,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        DropdownMenu(
            expanded = showMenu,
            onDismissRequest = { showMenu = false },
        ) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.chat_page_rename)) },
                leadingIcon = { Icon(HugeIcons.PencilEdit01, null) },
                onClick = { showMenu = false; onRename() },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.chat_page_delete)) },
                leadingIcon = { Icon(HugeIcons.Delete01, null) },
                onClick = { showMenu = false; onDelete() },
            )
        }
    }
}

@Composable
private fun SectionHeader(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 28.dp, top = 12.dp, bottom = 4.dp),
    )
}

// ---------------- 通讯录 tab：bot 列表 + 新建群 ----------------

@Composable
private fun ContactsTab(vm: HomeVM) {
    val navController = LocalNavController.current
    val context = LocalContext.current
    val bots by vm.bots.collectAsStateWithLifecycle()
    val runtimes by vm.runtimes.collectAsStateWithLifecycle()
    val settings by settingsState()
    val toaster = LocalToaster.current
    var showAddMenu by remember { mutableStateOf(false) }
    var showCreateBotSheet by remember { mutableStateOf(false) }
    var showCreateGroupSheet by remember { mutableStateOf(false) }
    val botNameByLabel = remember(bots) {
        bots.associate { it.label to (it.displayName ?: "").ifBlank { it.label } }
    }

    fun openBotConversation(bot: LyfclawBot) {
        vm.selectBot(bot)
        navController.navigate(Screen.Chat(context.getOrCreateLyfclawBotConversationId(bot.label))) {
            launchSingleTop = true
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text(stringResource(R.string.home_tab_contacts)) },
            actions = {
                Box {
                    IconButton(onClick = { showAddMenu = true }) {
                        Icon(
                            HugeIcons.Add01,
                            contentDescription = stringResource(R.string.home_contacts_add),
                        )
                    }
                    DropdownMenu(
                        expanded = showAddMenu,
                        onDismissRequest = { showAddMenu = false },
                    ) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.group_chat_new)) },
                            leadingIcon = { Icon(HugeIcons.UserMultiple, null) },
                            enabled = bots.size >= 2,
                            onClick = {
                                showAddMenu = false
                                showCreateGroupSheet = true
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.home_contacts_add_bot)) },
                            leadingIcon = { Icon(HugeIcons.Add01, null) },
                            onClick = {
                                showAddMenu = false
                                showCreateBotSheet = true
                            },
                        )
                    }
                }
            },
            colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
        )
        if (bots.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    stringResource(R.string.lyfclaw_no_available_bot),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            LazyColumn(modifier = Modifier.fillMaxSize()) {
                items(bots, key = { it.label }) { bot ->
                    ConversationRow(
                        title = (bot.displayName ?: "").ifBlank { bot.label },
                        selected = bot.label == settings.lyfclawBotLabel,
                        onClick = { openBotConversation(bot) },
                    )
                }
            }
        }
    }

    if (showCreateGroupSheet) {
        GroupCreateSheet(
            bots = bots,
            onDismiss = { showCreateGroupSheet = false },
            onConfirm = { labels ->
                showCreateGroupSheet = false
                val members = labels.map { it to (botNameByLabel[it] ?: it) }
                vm.createGroupConversation(
                    members = members,
                    onCreated = { id ->
                        navController.navigate(Screen.Chat(id.toString())) { launchSingleTop = true }
                    },
                    onError = { message -> toaster.show(message, type = ToastType.Error) },
                )
            },
        )
    }

    if (showCreateBotSheet) {
        BotEditSheet(
            title = stringResource(R.string.assistant_page_bot_new_title),
            initialDisplayName = "",
            initialSystemPrompt = "",
            initialRuntime = "auto",
            availableRuntimes = runtimes,
            isCreate = true,
            onDismiss = { showCreateBotSheet = false },
            onSave = { displayName, systemPrompt, runtime, channelTypes ->
                showCreateBotSheet = false
                vm.createBot(displayName, systemPrompt, runtime, channelTypes) { message ->
                    toaster.show(message, type = ToastType.Error)
                }
            },
        )
    }
}

// ---------------- 发现 tab：扩展管理入口 ----------------

@Composable
private fun DiscoverTab() {
    val navController = LocalNavController.current
    val settings by settingsState()
    val accessService = koinInject<LyfclawAccessService>()
    val canManageLyfclawMcp by produceState(
        initialValue = !settings.isLyfclawLoggedIn,
        key1 = settings.lyfclawBaseUrl,
        key2 = settings.lyfclawToken,
    ) {
        value = if (settings.isLyfclawLoggedIn) {
            isTenantAdminRole(accessService.currentRole())
        } else {
            true
        }
    }
    val entries = buildList {
        if (settings.isLyfclawLoggedIn) {
            add(DiscoverEntry(stringResource(R.string.home_discover_skills), Screen.Skills))
            // MCP 由后端托管，仅租户 owner/admin 可管理；member 隐藏入口。
            if (canManageLyfclawMcp) {
                add(DiscoverEntry(stringResource(R.string.home_discover_mcp), Screen.McpServices))
            }
            add(DiscoverEntry(stringResource(R.string.home_discover_plugins), Screen.Plugins))
            add(DiscoverEntry(stringResource(R.string.home_discover_automations), Screen.LyfclawSchedule))
            add(DiscoverEntry(stringResource(R.string.home_discover_usage), Screen.Stats))
            // Docs = 代码仓 docs/ 文档查看（/api/tenant/docs*，Markdown 渲染）
            add(DiscoverEntry(stringResource(R.string.home_discover_docs), Screen.LyfclawDocs))
        } else {
            add(DiscoverEntry(stringResource(R.string.setting_page_extensions), Screen.Extensions))
            add(DiscoverEntry(stringResource(R.string.home_discover_usage), Screen.Stats))
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text(stringResource(R.string.home_tab_discover)) },
            colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
        )
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            items(entries) { entry ->
                Surface(
                    onClick = { navController.navigate(entry.screen) },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    color = Color.Transparent,
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = entry.title,
                            style = MaterialTheme.typography.titleSmall,
                        )
                        Spacer(Modifier.weight(1f))
                        Text(
                            text = "›",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

private data class DiscoverEntry(val title: String, val screen: Screen)

/** 微信式会话时间：今天 HH:mm，昨天「昨天」，今年 M月d日，更早 yyyy年M月d日。 */
private fun formatChatTime(millis: Long): String {
    val zone = java.time.ZoneId.systemDefault()
    val dateTime = java.time.Instant.ofEpochMilli(millis).atZone(zone)
    val today = java.time.LocalDate.now(zone)
    val date = dateTime.toLocalDate()
    return when {
        date == today -> String.format("%02d:%02d", dateTime.hour, dateTime.minute)
        date == today.minusDays(1) -> "昨天"
        date.year == today.year -> "${date.monthValue}月${date.dayOfMonth}日"
        else -> "${date.year}年${date.monthValue}月${date.dayOfMonth}日"
    }
}

/** LocalSettings 的便捷读取（RouteActivity 顶层提供）。 */
@Composable
private fun settingsState() = androidx.compose.runtime.rememberUpdatedState(LocalSettings.current)

