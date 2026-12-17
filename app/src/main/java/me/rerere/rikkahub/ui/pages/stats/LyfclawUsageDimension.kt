package me.rerere.rikkahub.ui.pages.stats

import androidx.annotation.StringRes
import me.rerere.rikkahub.R
import java.util.Locale

/** Dimensions accepted by `GET /api/tenant/usage/metrics`. */
enum class LyfclawUsageDimension(
    val wireValue: String,
    @StringRes val titleRes: Int,
    @StringRes val unitRes: Int,
) {
    MODEL(
        wireValue = "model",
        titleRes = R.string.stats_page_by_model,
        unitRes = R.string.lyfclaw_usage_unit_models,
    ),
    BOT(
        wireValue = "bot",
        titleRes = R.string.lyfclaw_usage_by_bot,
        unitRes = R.string.lyfclaw_usage_unit_bots,
    ),
    SENDER(
        wireValue = "sender",
        titleRes = R.string.lyfclaw_usage_by_sender,
        unitRes = R.string.lyfclaw_usage_unit_senders,
    ),
    RUNTIME(
        wireValue = "runtime",
        titleRes = R.string.lyfclaw_usage_by_runtime,
        unitRes = R.string.lyfclaw_usage_unit_runtimes,
    ),
}

/** `null` means the backend could not compute a ratio; it must not render as 0%. */
fun formatCacheHitRatio(ratio: Double?): String? =
    ratio?.let { String.format(Locale.US, "%.1f%%", it * 100) }
