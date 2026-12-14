package me.rerere.rikkahub.data.remote

/**
 * lyfclaw 后端 API 调用失败的类型化错误（替代裸 `Exception("<op> failed: <code> <body>")`）。
 *
 * 语义判定（是否认证失败、是否可重试）一律走 [code]，**禁止**再对 message 做
 * `contains("401")` 这类文本匹配——文本匹配会随网关/代理改写错误体而失效，
 * 且订阅流路径上错误体常为空，从文本根本判不出来（2026-12-14 借鉴 openclaw
 * 设备错误模型修复：错误必须携带结构化状态码）。参考实现里的对等物是
 * gateway 帧 `res` 的 code 字段 + `operator.*` scope 体系。
 *
 * @param code HTTP 状态码（0 = 无响应体的连接层失败）
 * @param operation 出错的操作名（如 "Create bot"），仅用于日志与展示
 * @param body 服务端返回的错误体（可为空）
 */
class LyfclawApiError(
    val code: Int,
    val operation: String,
    val body: String = "",
) : Exception("$operation failed: $code ${body.take(300)}".trim()) {

    /** 认证/授权失败：access token 过期、session 被 revoke、scope 不足——重试无意义。 */
    val isAuthFailure: Boolean
        get() = code == 401 || code == 403
}

/** 连接层失败（IOException 等，无 HTTP 状态码）——通常可重试。 */
class LyfclawNetworkError(
    val operation: String,
    cause: Throwable,
) : Exception("$operation network error: ${cause.message}", cause)

/**
 * SSE 订阅流认证失败（401/403）：由统一重连策略（`lyfclawSseRetry`）穿透抛出，
 * 调用方 catch 后停止订阅——重试无意义，等 token 刷新或用户重登。
 */
class LyfclawSseAuthException(message: String) : Exception(message)

/** 认证失败的结构化判定：覆盖 API 异常与 SSE 建连异常两条路径，不走文本匹配。 */
fun Throwable.isLyfclawAuthFailure(): Boolean = when (this) {
    is LyfclawApiError -> isAuthFailure
    is me.rerere.common.http.SseConnectException -> httpCode == 401 || httpCode == 403
    else -> false
}
