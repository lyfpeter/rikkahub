package me.rerere.rikkahub.ui.components.ai

/**
 * 输入区右侧主按钮（对齐 openclaw 的 composer primary action 状态机）。
 */
enum class ChatComposerPrimaryAction {
    /** 隐藏（语音消息录制中，录音条自带发送/删除） */
    None,

    /** 中断：生成中无文本 → 停生成；通话中 → 挂断 */
    Stop,

    /** 发送（生成中则入队，沿用现有语义） */
    Send,

    /** 实时通话（GPT-Live 全双工） */
    Talk,
}

fun resolveChatComposerPrimaryAction(
    talkActive: Boolean,
    runActive: Boolean,
    hasContent: Boolean,
    voiceNoteActive: Boolean,
): ChatComposerPrimaryAction = when {
    voiceNoteActive -> ChatComposerPrimaryAction.None
    talkActive -> ChatComposerPrimaryAction.Stop
    hasContent -> ChatComposerPrimaryAction.Send
    runActive -> ChatComposerPrimaryAction.Stop
    else -> ChatComposerPrimaryAction.Talk
}
