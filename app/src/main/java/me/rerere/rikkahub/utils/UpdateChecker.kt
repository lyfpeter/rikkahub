package me.rerere.rikkahub.utils

import android.app.DownloadManager
import android.content.Context
import android.os.Environment
import android.widget.Toast
import androidx.core.net.toUri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import me.rerere.common.http.await
import me.rerere.rikkahub.AppScope
import me.rerere.rikkahub.BuildConfig
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.service.LyfclawCapabilitiesClient
import okhttp3.OkHttpClient
import okhttp3.Request

private const val API_URL = "https://updates.rikka-ai.com/"

class UpdateChecker(
    private val client: OkHttpClient,
    appScope: AppScope,
    private val settingsStore: SettingsStore,
    private val capabilitiesClient: LyfclawCapabilitiesClient,
) {
    private val json = Json { ignoreUnknownKeys = true }

    /** 手动刷新触发器：计数器自增即重查（「关于」页「检查更新」按钮用）。 */
    private val refreshTrigger = MutableStateFlow(0)

    /**
     * 更新检查源指纹：只在 lyfclaw 开关 / 地址 / token 或手动刷新变化时才改变，
     * 避免每次设置写入都触发重查。
     */
    private data class SourceKey(
        val lyfclaw: Boolean,
        val baseUrl: String,
        val token: String?,
        val refresh: Int,
    )

    val updateState: StateFlow<UiState<UpdateInfo>> = combine(
        settingsStore.settingsFlow,
        refreshTrigger,
    ) { settings, refresh ->
        SourceKey(
            lyfclaw = settings.isLyfclawLoggedIn,
            baseUrl = settings.lyfclawBaseUrl,
            token = settings.lyfclawToken,
            refresh = refresh,
        )
    }.distinctUntilChanged()
        .flatMapLatest { key -> checkUpdate(key.lyfclaw) }
        .stateIn(
            scope = appScope,
            started = SharingStarted.Lazily,
            initialValue = UiState.Loading,
        )

    /** 手动触发一次重新检查（不受 ChatVM 的 snooze 门控影响）。 */
    fun refresh() {
        refreshTrigger.value++
    }

    private fun checkUpdate(lyfclaw: Boolean): Flow<UiState<UpdateInfo>> = flow {
        emit(UiState.Loading)
        emit(
            UiState.Success(
                data = try {
                    if (lyfclaw) fetchFromLyfclaw() else fetchFromUpstream()
                } catch (e: Exception) {
                    throw Exception("Failed to fetch update info", e)
                }
            )
        )
    }.catch {
        emit(UiState.Error(it))
    }.flowOn(Dispatchers.IO)

    /**
     * lyfclaw 模式：查自托管更新源。后端未投放 manifest → null，视作「无更新」，
     * 返回空版本号（[UpdateCard] 会因 `latest <= current` 而不显示卡片）。
     */
    private suspend fun fetchFromLyfclaw(): UpdateInfo =
        capabilitiesClient.fetchAppUpdate() ?: UpdateInfo(
            version = "",
            publishedAt = "",
            changelog = "",
            downloads = emptyList(),
        )

    /** 本地模式：保持查上游 RikkaHub feed 不变。 */
    private suspend fun fetchFromUpstream(): UpdateInfo {
        val response = client.newCall(
            Request.Builder()
                .url(API_URL)
                .get()
                .addHeader(
                    "User-Agent",
                    "RikkaHub ${BuildConfig.VERSION_NAME} #${BuildConfig.VERSION_CODE}"
                )
                .build()
        ).await()
        if (!response.isSuccessful) {
            throw Exception("Failed to fetch update info")
        }
        return json.decodeFromString<UpdateInfo>(response.body.string())
    }

    fun downloadUpdate(context: Context, download: UpdateDownload) {
        runCatching {
            // lyfclaw 自托管下载端点走 require_user；DownloadManager 是独立系统进程，
            // 不会带上 app 的 cookie/session，必须显式注入 Bearer，否则 401 → 「下载失败」。
            val token = runCatching { settingsStore.settingsFlow.value.lyfclawToken }.getOrNull()
            val request = DownloadManager.Request(download.url.toUri()).apply {
                if (!token.isNullOrBlank()) {
                    addRequestHeader("Authorization", "Bearer $token")
                }
                // 设置下载时通知栏的标题和描述
                setTitle(download.name)
                setDescription("正在下载更新包...")
                // 下载完成后通知栏可见
                setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                // 允许在移动网络和WiFi下下载
                setAllowedNetworkTypes(DownloadManager.Request.NETWORK_WIFI or DownloadManager.Request.NETWORK_MOBILE)
                // 设置文件保存路径
                setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, download.name)
                // 允许下载的文件类型
                setMimeType("application/vnd.android.package-archive")
            }
            // 获取系统的DownloadManager
            val dm = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
            dm.enqueue(request)
            // 你可以保存返回的downloadId到本地，以便后续查询下载进度或状态
        }.onFailure {
            Toast.makeText(context, "Failed to update", Toast.LENGTH_SHORT).show()
            context.openUrl(download.url) // 跳转到下载页面
        }
    }
}

@Serializable
data class UpdateDownload(
    val name: String,
    val url: String,
    val size: String
)

@Serializable
data class UpdateInfo(
    val version: String,
    val publishedAt: String,
    val changelog: String,
    val downloads: List<UpdateDownload>
)

/**
 * 版本号值类，封装版本号字符串并提供比较功能
 *
 * 支持完整的 SemVer 规范：MAJOR.MINOR.PATCH[-prerelease][+build]
 * - 预发布版本优先级低于正式版：1.0.0-alpha < 1.0.0
 * - 预发布标识符按段逐个比较：数字按数值比较，字符串按字典序比较
 * - 预发布标识符优先级：alpha < beta < rc（通过字典序自然满足）
 * - build metadata（+号后面的部分）不影响优先级比较
 */
@JvmInline
value class Version(val value: String) : Comparable<Version> {

    private fun parse(): ParsedVersion {
        // 去掉 build metadata（+号后面的部分）
        val withoutBuild = value.split("+").first()
        // 分离主版本号和预发布标识符
        val hyphenIndex = withoutBuild.indexOf('-')
        val (coreStr, prereleaseStr) = if (hyphenIndex >= 0) {
            withoutBuild.substring(0, hyphenIndex) to withoutBuild.substring(hyphenIndex + 1)
        } else {
            withoutBuild to null
        }
        val core = coreStr.split(".").map { it.toIntOrNull() ?: 0 }
        val prerelease = prereleaseStr?.split(".")
        return ParsedVersion(core, prerelease)
    }

    override fun compareTo(other: Version): Int {
        val a = this.parse()
        val b = other.parse()

        // 先比较主版本号
        val maxLen = maxOf(a.core.size, b.core.size)
        for (i in 0 until maxLen) {
            val ap = if (i < a.core.size) a.core[i] else 0
            val bp = if (i < b.core.size) b.core[i] else 0
            if (ap != bp) return ap.compareTo(bp)
        }

        // 主版本号相同时比较预发布标识符
        // 有预发布标识符的版本优先级低于没有的：1.0.0-alpha < 1.0.0
        return when {
            a.prerelease == null && b.prerelease == null -> 0
            a.prerelease != null && b.prerelease == null -> -1
            a.prerelease == null && b.prerelease != null -> 1
            else -> comparePrerelease(a.prerelease!!, b.prerelease!!)
        }
    }

    companion object {
        fun compare(version1: String, version2: String): Int {
            return Version(version1).compareTo(Version(version2))
        }

        private fun comparePrerelease(a: List<String>, b: List<String>): Int {
            val maxLen = maxOf(a.size, b.size)
            for (i in 0 until maxLen) {
                // 字段少的优先级更低：1.0.0-alpha < 1.0.0-alpha.1
                if (i >= a.size) return -1
                if (i >= b.size) return 1

                val aNum = a[i].toIntOrNull()
                val bNum = b[i].toIntOrNull()

                val cmp = when {
                    // 都是字：按数值比较
                    aNum != null && bNum != null -> aNum.compareTo(bNum)
                    // 数字优先级低于字符串
                    aNum != null -> -1
                    bNum != null -> 1
                    // 都是字符串：按字典序比较
                    else -> a[i].compareTo(b[i])
                }
                if (cmp != 0) return cmp
            }
            return 0
        }
    }
}

private data class ParsedVersion(
    val core: List<Int>,
    val prerelease: List<String>?,
)

// 扩展操作符函数，使比较更直观
operator fun String.compareTo(other: Version): Int = Version(this).compareTo(other)
operator fun Version.compareTo(other: String): Int = this.compareTo(Version(other))
