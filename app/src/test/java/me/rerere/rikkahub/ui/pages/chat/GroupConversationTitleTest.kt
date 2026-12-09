package me.rerere.rikkahub.ui.pages.chat

import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.ConversationConfig
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.uuid.Uuid

class GroupConversationTitleTest {

    private val names = mapOf(
        "lb_xiaofan" to "小凡",
        "lb_ada" to "Ada",
    )

    private fun groupConversation(title: String, labels: List<String>) = Conversation.ofId(
        id = Uuid.random(),
    ).copy(
        title = title,
        config = ConversationConfig(groupMemberBotLabels = labels),
    )

    @Test
    fun `custom title wins over member names`() {
        val conversation = groupConversation("周末计划", listOf("lb_xiaofan", "lb_ada"))
        assertEquals("周末计划", groupConversationTitle(conversation, names))
    }

    @Test
    fun `blank title falls back to member display names`() {
        val conversation = groupConversation("", listOf("lb_xiaofan", "lb_ada"))
        assertEquals("小凡、Ada", groupConversationTitle(conversation, names))
    }

    @Test
    fun `legacy label-joined title falls back to member display names`() {
        // 历史 AssistantVM 建群时直接拿 label 拼标题，展示时应换成显示名
        val conversation = groupConversation("lb_xiaofan、lb_ada", listOf("lb_xiaofan", "lb_ada"))
        assertEquals("小凡、Ada", groupConversationTitle(conversation, names))
    }

    @Test
    fun `unknown label falls back to the raw label`() {
        val conversation = groupConversation("", listOf("lb_xiaofan", "lb_missing"))
        assertEquals("小凡、lb_missing", groupConversationTitle(conversation, names))
    }
}
