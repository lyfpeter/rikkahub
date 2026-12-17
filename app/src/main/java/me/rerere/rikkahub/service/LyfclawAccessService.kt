package me.rerere.rikkahub.service

import kotlinx.coroutines.CancellationException
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.remote.LyfclawAuthClient
import me.rerere.rikkahub.data.remote.normalizeLyfclawBaseUrl

/**
 * 租户角色单一来源。
 *
 * 角色只从后端 `GET /api/tenant/me` 的 `role` 读取，并按 `(baseUrl, token)` 缓存；
 * 登录、刷新或登出导致 key 变化时自动重取。[force] 为 true 时绕过缓存，供 MCP 页
 * 每次打开时重新确认权限。读取失败或未登录一律返回空角色（fail-closed）。
 */
class LyfclawAccessService(
    private val settingsStore: SettingsStore,
    private val authClient: LyfclawAuthClient,
) {
    private data class CachedRole(
        val baseUrl: String,
        val token: String,
        val role: String,
    )

    @Volatile
    private var cached: CachedRole? = null

    suspend fun currentRole(force: Boolean = false): String {
        val settings = settingsStore.settingsFlow.value
        val baseUrl = normalizeLyfclawBaseUrl(settings.lyfclawBaseUrl)
        val token = settings.lyfclawToken
        if (!settings.isLyfclawLoggedIn || baseUrl.isBlank() || token.isNullOrBlank()) {
            cached = null
            return ""
        }

        val snapshot = cached
        if (!force && snapshot != null && snapshot.baseUrl == baseUrl && snapshot.token == token) {
            return snapshot.role
        }

        val role = try {
            authClient.me(baseUrl, token).role
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
        if (role == null) {
            // 失败不保留旧角色，确保后续读取重新请求并继续 fail-closed。
            cached = null
            return ""
        }
        cached = CachedRole(baseUrl, token, role)
        return role
    }
}
