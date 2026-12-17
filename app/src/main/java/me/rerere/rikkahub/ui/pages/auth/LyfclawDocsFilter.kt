package me.rerere.rikkahub.ui.pages.auth

import me.rerere.rikkahub.service.LyfclawChatService

/** Case-insensitive title/path filter; blank query keeps the original order. */
fun filterDocs(
    docs: List<LyfclawChatService.LyfclawDocInfo>,
    query: String,
): List<LyfclawChatService.LyfclawDocInfo> {
    val keyword = query.trim()
    if (keyword.isEmpty()) return docs
    return docs.filter { doc ->
        doc.title.contains(keyword, ignoreCase = true) ||
            doc.name.contains(keyword, ignoreCase = true)
    }
}
