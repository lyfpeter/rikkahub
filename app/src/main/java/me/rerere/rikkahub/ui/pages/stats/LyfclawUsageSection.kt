package me.rerere.rikkahub.ui.pages.stats

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import java.util.Locale
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import me.rerere.rikkahub.R
import me.rerere.rikkahub.service.LyfclawUsageSummary
import me.rerere.rikkahub.ui.components.lyfclaw.LyfclawCapabilityError
import me.rerere.rikkahub.ui.components.ui.ConnectedChoiceButtons
import me.rerere.rikkahub.ui.components.ui.ConnectedChoiceLabel
import me.rerere.rikkahub.ui.components.ui.Tag
import me.rerere.rikkahub.ui.theme.CustomColors

/** Lyfclaw-only blocks above the range selector; local mode never calls this. */
fun LazyListScope.lyfclawUsageSection(
    summary: LyfclawUsageSummary?,
    usage: UsageStats?,
    dimension: LyfclawUsageDimension,
    error: String?,
    loading: Boolean,
    onDimensionChange: (LyfclawUsageDimension) -> Unit,
    onRetry: () -> Unit,
) {
    summary?.let { plan ->
        item(key = "lyfclaw_plan_summary") {
            LyfclawPlanSummaryCard(
                summary = plan,
                modifier = Modifier.padding(horizontal = 8.dp),
            )
        }
    }
    error?.let { message ->
        item(key = "lyfclaw_usage_error") {
            LyfclawUsageErrorCard(
                message = message,
                onRetry = onRetry,
                modifier = Modifier.padding(horizontal = 8.dp),
            )
        }
    }
    item(key = "lyfclaw_usage_dimension") {
        LyfclawUsageDimensionChips(
            selected = dimension,
            onSelect = onDimensionChange,
            modifier = Modifier.padding(horizontal = 8.dp),
        )
    }
    usage?.quality?.let { quality ->
        item(key = "lyfclaw_usage_quality") {
            LyfclawUsageQualityCard(
                quality = quality,
                dimension = dimension,
                modifier = Modifier.padding(horizontal = 8.dp),
            )
        }
    }
    if (loading && usage == null) {
        item(key = "lyfclaw_usage_loading") {
            Box(
                modifier = Modifier.fillMaxWidth().padding(24.dp),
                contentAlignment = Alignment.Center,
            ) {
                CircularProgressIndicator(modifier = Modifier.size(24.dp))
            }
        }
    }
}

@Composable
fun LyfclawPlanSummaryCard(summary: LyfclawUsageSummary, modifier: Modifier = Modifier) {
    val budget = summary.budget
    val budgetConfigured = budget.boolean("configured") == true
    val tokenDim = budget.obj("token")
    val costDim = budget.obj("cost")
    val tokenBudget = tokenDim.long("budget") ?: 0L
    val tokenUsed = tokenDim.long("used") ?: 0L
    val costBudget = costDim.double("budget") ?: 0.0
    val costUsed = costDim.double("used") ?: 0.0

    Card(modifier = modifier.fillMaxWidth(), colors = CustomColors.cardColorsOnSurfaceContainer) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(stringResource(R.string.stats_page_plan_title), style = MaterialTheme.typography.titleMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Tag { Text(summary.planCode.ifBlank { "-" }) }
                if (summary.role.isNotBlank()) {
                    Tag { Text(summary.role) }
                }
            }
            if (budgetConfigured && (tokenBudget > 0 || costBudget > 0)) {
                if (tokenBudget > 0) {
                    BudgetRow(
                        label = stringResource(R.string.stats_page_plan_monthly_tokens),
                        used = formatTokens(tokenUsed),
                        budget = formatTokens(tokenBudget),
                        fraction = (tokenUsed.toFloat() / tokenBudget).coerceIn(0f, 1f),
                    )
                }
                if (costBudget > 0) {
                    BudgetRow(
                        label = stringResource(R.string.stats_page_plan_monthly_cost),
                        used = String.format(Locale.US, "$%.2f", costUsed),
                        budget = String.format(Locale.US, "$%.2f", costBudget),
                        fraction = (costUsed / costBudget).toFloat().coerceIn(0f, 1f),
                    )
                    Text(
                        text = stringResource(R.string.lyfclaw_usage_internal_cost_hint),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                Text(
                    text = stringResource(R.string.stats_page_plan_no_budget),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
fun LyfclawUsageDimensionChips(
    selected: LyfclawUsageDimension,
    onSelect: (LyfclawUsageDimension) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = stringResource(R.string.lyfclaw_usage_group_by),
            style = MaterialTheme.typography.labelLarge,
        )
        ConnectedChoiceButtons(
            options = LyfclawUsageDimension.entries,
            selected = selected,
            onSelect = onSelect,
        ) { option, selectedOption ->
            ConnectedChoiceLabel(
                text = stringResource(option.titleRes),
                selected = selectedOption,
            )
        }
    }
}

@Composable
fun LyfclawUsageQualityCard(
    quality: LyfclawUsageQuality,
    dimension: LyfclawUsageDimension,
    modifier: Modifier = Modifier,
) {
    Card(modifier = modifier.fillMaxWidth(), colors = CustomColors.cardColorsOnSurfaceContainer) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = stringResource(R.string.lyfclaw_usage_quality_title),
                style = MaterialTheme.typography.titleMedium,
            )
            QualityRow(
                label = stringResource(R.string.stats_page_cache_hit_rate),
                value = formatCacheHitRatio(quality.cacheHitRatio)
                    ?: stringResource(R.string.lyfclaw_usage_cache_unavailable),
            )
            QualityRow(
                label = stringResource(R.string.lyfclaw_usage_estimated_cost),
                value = String.format(Locale.US, "$%.2f", quality.estimatedCostUsd),
                hint = stringResource(R.string.lyfclaw_usage_internal_cost_hint),
            )
            QualityRow(
                label = stringResource(R.string.lyfclaw_usage_unique_keys, stringResource(dimension.unitRes)),
                value = quality.uniqueKeys.toString(),
            )
        }
    }
}

@Composable
fun LyfclawUsageErrorCard(
    message: String,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Card(modifier = modifier.fillMaxWidth(), colors = CustomColors.cardColorsOnSurfaceContainer) {
        LyfclawCapabilityError(
            message = message,
            onRetry = onRetry,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun QualityRow(label: String, value: String, hint: String? = null) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f),
            )
            Text(text = value, style = MaterialTheme.typography.titleMedium)
        }
        if (hint != null) {
            Text(
                text = hint,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun BudgetRow(label: String, used: String, budget: String, fraction: Float) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(text = label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            Text(
                text = "$used / $budget",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        LinearProgressIndicator(
            progress = { fraction },
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

private fun JsonObject?.obj(key: String): JsonObject? = this?.get(key) as? JsonObject
private fun JsonObject?.long(key: String): Long? = (this?.get(key) as? JsonPrimitive)?.longOrNull
private fun JsonObject?.double(key: String): Double? = (this?.get(key) as? JsonPrimitive)?.doubleOrNull
private fun JsonObject?.boolean(key: String): Boolean? = (this?.get(key) as? JsonPrimitive)?.booleanOrNull
