package me.rerere.rikkahub.utils

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.Toast
import androidx.core.content.FileProvider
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
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import me.rerere.common.http.await
import me.rerere.rikkahub.AppScope
import me.rerere.rikkahub.BuildConfig
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.service.LyfclawCapabilitiesClient
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

private const val API_URL = "https://updates.rikka-ai.com/"

/** 客户端「立即更新」的下载 / 安装状态（UpdateCard 据此展示进度并禁用重复点击）。 */
sealed interface UpdateDownloadState {
    data object Idle : UpdateDownloadState
    data class Downloading(val fileName: String, val progress: Int) : UpdateDownloadState
    data object Installing : UpdateDownloadState
    data class Failed(val message: String) : UpdateDownloadState
}

class UpdateChecker(
    private val client: OkHttpClient,
    private val appScope: AppScope,
    private val settingsStore: SettingsStore,
    private val capabilitiesClient: LyfclawCapabilitiesClient,
) {
    private val json = Json { ignoreUnknownKeys = true }

    /** 手动刷新触发器：计数器自增即重查（「关于」页「检查更新」按钮用）。 */
    private val refreshTrigger = MutableStateFlow(0)

    /** 安装包下载 / 拉起安装器的进度状态。 */
    private val _downloadState = MutableStateFlow<UpdateDownloadState>(UpdateDownloadState.Idle)
    val downloadState: StateFlow<UpdateDownloadState> = _downloadState

    private val downloadInFlight = AtomicBoolean(false)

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

    /**
     * 一键更新：应用内下载安装包（带进度）→ 拉起系统安装器。
     *
     * 不走系统 DownloadManager：那条路要求用户再去点通知栏才能安装，做不到「点更新按钮就更新」。
     * 下载走应用内 OkHttp（带 Bearer 兜底；自托管直链本身是时效签名），落到应用缓存目录后用
     * [FileProvider] 交给系统包安装器；未授予「安装未知应用」权限时先引导到系统设置页。
     */
    fun downloadUpdate(context: Context, download: UpdateDownload) {
        val appContext = context.applicationContext
        if (!ensureInstallPermission(appContext)) return
        if (!downloadInFlight.compareAndSet(false, true)) return
        _downloadState.value = UpdateDownloadState.Downloading(download.name, 0)
        appScope.launch(Dispatchers.IO) {
            var file: File? = null
            try {
                val builder = Request.Builder().url(download.url)
                val token = runCatching { settingsStore.settingsFlow.value.lyfclawToken }.getOrNull()
                if (!token.isNullOrBlank()) {
                    builder.addHeader("Authorization", "Bearer $token")
                }
                client.newCall(builder.build()).execute().use { response ->
                    if (!response.isSuccessful) {
                        throw IllegalStateException("HTTP ${response.code}")
                    }
                    val body = response.body ?: throw IllegalStateException("empty body")
                    val dir = File(appContext.cacheDir, "updates").apply { mkdirs() }
                    val safeName = File(download.name).name.ifBlank { "update.apk" }
                    val target = File(dir, safeName)
                    file = target
                    val total = body.contentLength()
                    var copied = 0L
                    body.byteStream().use { input ->
                        target.outputStream().use { output ->
                            val buffer = ByteArray(64 * 1024)
                            while (true) {
                                val read = input.read(buffer)
                                if (read < 0) break
                                output.write(buffer, 0, read)
                                copied += read
                                val progress = if (total > 0) {
                                    ((copied * 100) / total).toInt().coerceIn(0, 100)
                                } else {
                                    -1
                                }
                                _downloadState.value =
                                    UpdateDownloadState.Downloading(download.name, progress)
                            }
                        }
                    }
                    if (copied <= 0L) throw IllegalStateException("empty download")
                }
                _downloadState.value = UpdateDownloadState.Installing
                installApk(appContext, requireNotNull(file) { "download file missing" })
                if (_downloadState.value is UpdateDownloadState.Installing) {
                    _downloadState.value = UpdateDownloadState.Idle
                }
            } catch (e: Exception) {
                _downloadState.value = UpdateDownloadState.Failed(e.message ?: "download failed")
                runOnMain {
                    Toast.makeText(appContext, "Failed to update", Toast.LENGTH_SHORT).show()
                }
            } finally {
                downloadInFlight.set(false)
            }
        }
    }

    private fun ensureInstallPermission(appContext: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return true
        if (appContext.packageManager.canRequestPackageInstalls()) return true
        runOnMain {
            val intent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.fromParts("package", appContext.packageName, null),
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { appContext.startActivity(intent) }
            Toast.makeText(
                appContext,
                appContext.getString(R.string.update_card_install_permission),
                Toast.LENGTH_LONG,
            ).show()
        }
        return false
    }

    private fun installApk(appContext: Context, file: File) {
        val uri = FileProvider.getUriForFile(
            appContext,
            "${appContext.packageName}.fileprovider",
            file,
        )
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runOnMain {
            runCatching { appContext.startActivity(intent) }.onFailure {
                _downloadState.value = UpdateDownloadState.Failed(it.message ?: "install failed")
                Toast.makeText(appContext, "Failed to install update", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            Handler(Looper.getMainLooper()).post(block)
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
