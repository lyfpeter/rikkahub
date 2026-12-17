package me.rerere.rikkahub.data.remote

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

@Serializable
data class LyfclawLoginRequest(
    val username: String,
    val password: String,
)

/**
 * native 登录响应（`POST /api/app/native/login`）。
 *
 * `session_id` 是 access token（Bearer），`refresh_token` 用于 access 过期时静默续期。
 */
@Serializable
data class LyfclawLoginResponse(
    val session_id: String,
    val token_type: String = "bearer",
    val tenant_id: String? = null,
    val expires_in: Int = 0,
    val refresh_expires_in: Int = 0,
    val refresh_token: String? = null,
    val client_type: String? = null,
    /** 注册时后端自动创建的 direct bot 标签（仅注册接口返回）。 */
    val bot_label: String? = null,
)

@Serializable
data class LyfclawUserInfo(
    val principal_id: String? = null,
    val scope: String = "",
    val authenticated: Boolean = false,
    val tenant_id: String? = null,
    val role: String = "",
)

@Serializable
data class LyfclawRegisterRequest(
    val code: String,
    val username: String,
    val password: String,
    val display_name: String = "",
)

@Serializable
data class LyfclawPasswordRequest(
    val old_password: String,
    val new_password: String,
)

@Serializable
data class LyfclawForgotPasswordRequest(
    val username: String,
)

@Serializable
data class LyfclawForgotPasswordResponse(
    val ok: Boolean,
    val reset_code: String? = null,
)

@Serializable
data class LyfclawResetPasswordRequest(
    val username: String,
    val reset_code: String,
    val new_password: String,
)

/**
 * 规整 lyfclaw 服务地址：去首尾空白、缺协议时补 `http://`、去掉结尾的 `/`。
 * 这样用户只填 `192.168.1.7:8000` 也能正常解析，不用担心漏写 scheme。
 */
fun normalizeLyfclawBaseUrl(raw: String): String {
    val trimmed = raw.trim()
    if (trimmed.isBlank()) return ""
    val withScheme = if (trimmed.contains("://")) trimmed else "http://$trimmed"
    return withScheme.trimEnd('/')
}

/**
 * lyfclaw 认证面客户端（登录 / 注册 / token 刷新 / 设备 FCM 注册）。
 *
 * **单协议栈**（2026-12-15 迁移）：从 Ktor 独立 HttpClient 迁到 app 共享
 * OkHttpClient 派生实例——继承代理、UA、Accept-Language 等网络配置，消除
 * 「Ktor 请求绕过全局网络设置」的双栈漂移。
 *
 * **关键设计——刷新短路**：派生实例经 [ derivingClient] **剥掉 AuthInterceptor**。
 * 若保留拦截器，refresh 请求（refresh token 已过期返回 401）会被拦截器再次
 * 触发 `refreshAccessToken()`——同线程 `synchronized(refreshLock)` 可重入死锁/
 * 无限递归。剥离后认证面的 401 语义全部由本类调用方显式处理（AuthInterceptor
 * 刷新失败返回 null → 原样透传 401；登录页据此提示重登）。
 */
class LyfclawAuthClient(
    derivingClient: OkHttpClient,
) {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    /**
     * 派生客户端：共享 dispatcher/连接池，但**不带任何拦截器**——OkHttp 5 的
     * Builder.interceptors 已 internal，无法 clear，所以从裸 Builder 重建，
     * 显式复制可配置项（代理/超时）。认证端点凭据全部显式传参
     * （Authorization / X-Refresh-Token），不依赖自动注入。
     */
    private val client: OkHttpClient = derivingClient.newBuilder().apply {
        // 登录/刷新是关键路径但也无需 10 分钟读超时：收紧到 30s 快速失败
        readTimeout(30, TimeUnit.SECONDS)
        callTimeout(60, TimeUnit.SECONDS)
    }.build().let { withStrippedInterceptors(it) }

    /**
     * 剥离全部应用/网络拦截器：以 [client] 的配置为蓝本重建一个零拦截器实例。
     * 必要性：走共享 OkHttpClient 的 AuthInterceptor 时，refresh 请求
     * （refresh token 已过期 → 401）会被拦截器再次触发 refresh——
     * `synchronized(refreshLock)` 可重入死锁/无限递归。
     */
    private fun withStrippedInterceptors(source: OkHttpClient): OkHttpClient =
        OkHttpClient.Builder()
            .dispatcher(source.dispatcher)
            .connectionPool(source.connectionPool)
            .proxySelector(source.proxySelector)
            .proxyAuthenticator(source.proxyAuthenticator)
            .connectTimeout(source.connectTimeoutMillis.toLong(), TimeUnit.MILLISECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(source.writeTimeoutMillis.toLong(), TimeUnit.MILLISECONDS)
            .callTimeout(60, TimeUnit.SECONDS)
            .retryOnConnectionFailure(source.retryOnConnectionFailure)
            .followSslRedirects(source.followSslRedirects)
            .followRedirects(source.followRedirects)
            .build()

    private suspend fun <T> execute(
        operation: String,
        requestBuilder: Request.Builder.() -> Unit,
        transform: (String) -> T,
    ): T = withContext(Dispatchers.IO) {
        val request = Request.Builder().apply(requestBuilder).build()
        client.newCall(request).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw LyfclawApiError(resp.code, operation, body)
            }
            transform(body)
        }
    }

    /**
     * native 登录（`POST /api/app/native/login`）。
     *
     * 与旧的 `/api/app/login`（Cookie 模式）不同，native 模式在响应体中同时返回
     * access token (`session_id`) 和 `refresh_token`，不写任何 Cookie。
     */
    suspend fun login(baseUrl: String, username: String, password: String): LyfclawLoginResponse {
        val base = normalizeLyfclawBaseUrl(baseUrl)
        val payload = json.encodeToString(
            LyfclawLoginRequest.serializer(),
            LyfclawLoginRequest(username, password),
        )
        return execute("Login", {
            url("$base/api/app/native/login")
            post(payload.toRequestBody("application/json".toMediaType()))
        }) { json.decodeFromString(LyfclawLoginResponse.serializer(), it) }
    }

    /**
     * 注册（`POST /api/app/register`）。
     *
     * 注册端点仍走 Cookie 模式（不传 transport=header），但响应体同样包含 `session_id`。
     * 注册后需再调 [login] 获取 refresh_token，或直接使用返回的 session_id（无静默续期）。
     */
    suspend fun register(baseUrl: String, req: LyfclawRegisterRequest): LyfclawLoginResponse {
        val base = normalizeLyfclawBaseUrl(baseUrl)
        val payload = json.encodeToString(LyfclawRegisterRequest.serializer(), req)
        return execute("Register", {
            url("$base/api/app/register")
            post(payload.toRequestBody("application/json".toMediaType()))
        }) { json.decodeFromString(LyfclawLoginResponse.serializer(), it) }
    }

    /**
     * 修改密码（`POST /api/tenant/password`，需 Bearer access token）。
     * 改密后后端撤销全部会话，客户端需清除 token 并重新登录。
     */
    suspend fun changePassword(baseUrl: String, token: String, oldPassword: String, newPassword: String) {
        val base = normalizeLyfclawBaseUrl(baseUrl)
        val payload = json.encodeToString(
            LyfclawPasswordRequest.serializer(),
            LyfclawPasswordRequest(oldPassword, newPassword),
        )
        execute("Change password", {
            url("$base/api/tenant/password")
            post(payload.toRequestBody("application/json".toMediaType()))
            header("Authorization", "Bearer $token")
        }) { }
    }

    /**
     * 当前用户自省（`GET /api/tenant/me`，需 Bearer access token）。
     */
    suspend fun me(baseUrl: String, token: String): LyfclawUserInfo {
        val base = normalizeLyfclawBaseUrl(baseUrl)
        return execute("Auth check", {
            url("$base/api/tenant/me")
            get()
            header("Authorization", "Bearer $token")
        }) { json.decodeFromString(LyfclawUserInfo.serializer(), it) }
    }

    /**
     * native token 刷新（`POST /api/app/native/refresh`）。
     *
     * 通过 `X-Refresh-Token` header 传递 refresh_token，返回新的 access token
     * (`session_id`) 和可能轮换的新 `refresh_token`。刷新失败抛
     * [LyfclawApiError]（401 = refresh token 过期，须重新登录）。
     */
    suspend fun refresh(baseUrl: String, refreshToken: String): LyfclawLoginResponse {
        val base = normalizeLyfclawBaseUrl(baseUrl)
        return execute("Token refresh", {
            url("$base/api/app/native/refresh")
            post(byteArrayOf().toRequestBody("application/json".toMediaType()))
            header("X-Refresh-Token", refreshToken)
        }) { json.decodeFromString(LyfclawLoginResponse.serializer(), it) }
    }

    suspend fun forgotPassword(baseUrl: String, username: String): LyfclawForgotPasswordResponse {
        val base = normalizeLyfclawBaseUrl(baseUrl)
        val payload = json.encodeToString(
            LyfclawForgotPasswordRequest.serializer(),
            LyfclawForgotPasswordRequest(username),
        )
        return execute("Forgot password", {
            url("$base/api/app/forgot_password")
            post(payload.toRequestBody("application/json".toMediaType()))
        }) { json.decodeFromString(LyfclawForgotPasswordResponse.serializer(), it) }
    }

    suspend fun resetPassword(baseUrl: String, username: String, resetCode: String, newPassword: String) {
        val base = normalizeLyfclawBaseUrl(baseUrl)
        val payload = json.encodeToString(
            LyfclawResetPasswordRequest.serializer(),
            LyfclawResetPasswordRequest(username, resetCode, newPassword),
        )
        execute("Reset password", {
            url("$base/api/app/reset_password")
            post(payload.toRequestBody("application/json".toMediaType()))
        }) { }
    }

    /**
     * 注册设备 FCM token（`POST /api/tenant/devices/register`，需 Bearer access token）。
     */
    suspend fun registerDevice(baseUrl: String, token: String, fcmToken: String) {
        val base = normalizeLyfclawBaseUrl(baseUrl)
        val payload = json.encodeToString(
            DeviceRegisterRequest.serializer(),
            DeviceRegisterRequest(fcmToken, "android"),
        )
        execute("Device register", {
            url("$base/api/tenant/devices/register")
            post(payload.toRequestBody("application/json".toMediaType()))
            header("Authorization", "Bearer $token")
        }) { }
    }

    /**
     * 注销设备 FCM token（`POST /api/tenant/devices/unregister`，需 Bearer access token）。
     */
    suspend fun unregisterDevice(baseUrl: String, token: String, fcmToken: String) {
        val base = normalizeLyfclawBaseUrl(baseUrl)
        val payload = json.encodeToString(
            DeviceUnregisterRequest.serializer(),
            DeviceUnregisterRequest(fcmToken),
        )
        execute("Device unregister", {
            url("$base/api/tenant/devices/unregister")
            post(payload.toRequestBody("application/json".toMediaType()))
            header("Authorization", "Bearer $token")
        }) { }
    }
}

@Serializable
data class DeviceRegisterRequest(
    val token: String,
    val platform: String = "android",
)

@Serializable
data class DeviceUnregisterRequest(
    val token: String,
)
