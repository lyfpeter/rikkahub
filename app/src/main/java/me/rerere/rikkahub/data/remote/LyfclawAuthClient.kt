package me.rerere.rikkahub.data.remote

import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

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

class LyfclawAuthClient(
    private val httpClient: HttpClient,
) {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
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
        return httpClient.post("$base/api/app/native/login") {
            contentType(ContentType.Application.Json)
            setBody(payload)
        }.let { resp ->
            if (resp.status.value !in 200..299) {
                throw Exception("Login failed: ${resp.status.value} ${resp.bodyAsText()}")
            }
            json.decodeFromString(resp.bodyAsText())
        }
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
        return httpClient.post("$base/api/app/register") {
            contentType(ContentType.Application.Json)
            setBody(payload)
        }.let { resp ->
            if (resp.status.value !in 200..299) {
                throw Exception("Register failed: ${resp.status.value} ${resp.bodyAsText()}")
            }
            json.decodeFromString(resp.bodyAsText())
        }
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
        httpClient.post("$base/api/tenant/password") {
            contentType(ContentType.Application.Json)
            header("Authorization", "Bearer $token")
            setBody(payload)
        }.let { resp ->
            if (resp.status.value !in 200..299) {
                throw Exception("Change password failed: ${resp.status.value} ${resp.bodyAsText()}")
            }
        }
    }

    /**
     * 当前用户自省（`GET /api/tenant/me`，需 Bearer access token）。
     */
    suspend fun me(baseUrl: String, token: String): LyfclawUserInfo {
        val base = normalizeLyfclawBaseUrl(baseUrl)
        return httpClient.get("$base/api/tenant/me") {
            header("Authorization", "Bearer $token")
        }.let { resp ->
            if (resp.status.value !in 200..299) {
                throw Exception("Auth check failed: ${resp.status.value}")
            }
            json.decodeFromString(resp.bodyAsText())
        }
    }

    /**
     * native token 刷新（`POST /api/app/native/refresh`）。
     *
     * 通过 `X-Refresh-Token` header 传递 refresh_token，返回新的 access token
     * (`session_id`) 和可能轮换的新 `refresh_token`。
     */
    suspend fun refresh(baseUrl: String, refreshToken: String): LyfclawLoginResponse {
        val base = normalizeLyfclawBaseUrl(baseUrl)
        return httpClient.post("$base/api/app/native/refresh") {
            contentType(ContentType.Application.Json)
            header("X-Refresh-Token", refreshToken)
        }.let { resp ->
            if (resp.status.value !in 200..299) {
                throw Exception("Token refresh failed: ${resp.status.value}")
            }
            json.decodeFromString(resp.bodyAsText())
        }
    }

    suspend fun forgotPassword(baseUrl: String, username: String): LyfclawForgotPasswordResponse {
        val base = normalizeLyfclawBaseUrl(baseUrl)
        val payload = json.encodeToString(
            LyfclawForgotPasswordRequest.serializer(),
            LyfclawForgotPasswordRequest(username),
        )
        return httpClient.post("$base/api/app/forgot_password") {
            contentType(ContentType.Application.Json)
            setBody(payload)
        }.let { resp ->
            if (resp.status.value !in 200..299) {
                throw Exception("Forgot password failed: ${resp.status.value} ${resp.bodyAsText()}")
            }
            json.decodeFromString(resp.bodyAsText())
        }
    }

    suspend fun resetPassword(baseUrl: String, username: String, resetCode: String, newPassword: String) {
        val base = normalizeLyfclawBaseUrl(baseUrl)
        val payload = json.encodeToString(
            LyfclawResetPasswordRequest.serializer(),
            LyfclawResetPasswordRequest(username, resetCode, newPassword),
        )
        httpClient.post("$base/api/app/reset_password") {
            contentType(ContentType.Application.Json)
            setBody(payload)
        }.let { resp ->
            if (resp.status.value !in 200..299) {
                throw Exception("Reset password failed: ${resp.status.value} ${resp.bodyAsText()}")
            }
        }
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
        httpClient.post("$base/api/tenant/devices/register") {
            contentType(ContentType.Application.Json)
            header("Authorization", "Bearer $token")
            setBody(payload)
        }.let { resp ->
            if (resp.status.value !in 200..299) {
                throw Exception("Device register failed: ${resp.status.value}")
            }
        }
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
        httpClient.post("$base/api/tenant/devices/unregister") {
            contentType(ContentType.Application.Json)
            header("Authorization", "Bearer $token")
            setBody(payload)
        }.let { resp ->
            if (resp.status.value !in 200..299) {
                throw Exception("Device unregister failed: ${resp.status.value}")
            }
        }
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
