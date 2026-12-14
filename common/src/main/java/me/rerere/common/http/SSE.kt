package me.rerere.common.http

import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import me.rerere.common.http.sse.newEventSource
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.sse.EventSource
import okhttp3.sse.EventSourceListener
import java.io.IOException

/**
 * 代表 SSE 连接中的各种事件
 */
sealed class SseEvent {
    /**
     * 连接成功打开
     */
    data object Open : SseEvent()

    /**
     * 收到一个具体事件
     * @param id 事件ID
     * @param type 事件类型
     * @param data 事件数据
     */
    data class Event(val id: String?, val type: String?, val data: String) : SseEvent()

    /**
     * 收到 SSE comment 行（服务端 `: keepalive` 等活性信号）。
     * OkHttp EventSource 不回调 comment——本库层手动解析行流时才会发出；
     * 上层用「收到即链路通畅」判断弱网假挂断。
     */
    data class Comment(val text: String) : SseEvent()

    /**
     * 连接被关闭
     */
    data object Closed : SseEvent()

    /**
     * 发生错误
     * @param throwable 异常信息
     * @param response 错误时的响应（可能为null）
     */
    data class Failure(val throwable: Throwable?, val response: Response?) : SseEvent()
}

/**
 * SSE 建连失败（非 2xx 响应 / 网络错误）。携带 HTTP 状态码（0 = 连接层失败），
 * 订阅侧据此做结构化判定（如 401/403 停止重连），不靠错误文本匹配。
 */
class SseConnectException(
    val httpCode: Int,
    message: String,
) : IOException(message)

/**
 * 为 OkHttpClient 创建 SSE (Server-Sent Events) 连接的扩展函数
 *
 * 将 OkHttp 的 EventSource 封装成 Kotlin Flow，提供响应式的 SSE 事件流
 *
 * @param request HTTP 请求，用于建立 SSE 连接
 * @return Flow<SseEvent> 包含 SSE 事件的响应式流
 */
fun OkHttpClient.sseFlow(request: Request): Flow<SseEvent> {
    return callbackFlow {
        // 1. 创建 EventSourceListener
        // 监听 SSE 连接的各种事件并转换为 Flow 事件
        val listener = object : EventSourceListener() {
            override fun onOpen(eventSource: EventSource, response: Response) {
                // 从回调中安全地发送事件到 Flow
                // 连接成功建立时触发
                trySend(SseEvent.Open)
            }

            override fun onEvent(eventSource: EventSource, id: String?, type: String?, data: String) {
                // 收到服务器发送的数据事件时触发
                // 将事件数据封装后发送到 Flow
                trySend(SseEvent.Event(id, type, data))
            }

            override fun onClosed(eventSource: EventSource) {
                // 连接正常关闭时触发
                trySend(SseEvent.Closed)
                channel.close() // 关闭 Flow 通道
            }

            override fun onFailure(eventSource: EventSource, t: Throwable?, response: Response?) {
                // 连接发生错误时触发
                trySend(SseEvent.Failure(t, response))
                // 关键：非 2xx 响应（如 401/403）OkHttp 回调 t=null——若 close(null)
                // 流会**正常完成**，上层 retryWhen 看不到任何异常（认证失败判定沦为死码，
                // 无限重连）。统一包成携带 HTTP code 的 [SseConnectException] 穿透出去。
                val cause = t ?: SseConnectException(
                    httpCode = response?.code ?: 0,
                    message = "SSE connect failed: HTTP ${response?.code ?: 0} ${response?.message ?: ""}",
                )
                channel.close(cause) // 以异常关闭 Flow 通道
            }
        }

        // 2. 创建 EventSource
        // 使用当前 OkHttpClient 创建 EventSource 工厂
        val eventSource = this@sseFlow.newEventSource(request, listener)
        // comment 行（keepalive 心跳）OkHttp 不回调：openEventSource 里无钩子，
        // 由 app 侧手动行解析循环（streamSse）或 [sseCommentOnlyFlow] 补齐。

        // 3. awaitClose 用于在 Flow 被取消时执行清理操作
        // 当收集 Flow 的协程被取消时，这个块会被调用
        awaitClose {
            // 关闭 SSE 连接，释放资源
            eventSource.cancel()
        }
    }
}

/**
 * 仅供活性监测的 SSE comment 流（M2）：手动逐行读响应体，只上报 comment 行
 * （`: keepalive` 等服务端活性信号）作为 [SseEvent.Comment]，不解析业务事件
 * ——业务事件仍由 [sseFlow]（OkHttp EventSource）负责，避免双实现漂移。
 *
 * 用法：与 [sseFlow] 建同一条 URL 的两个连接之一只为了活性会翻倍连接数——
 * 更合适的是直接挂到既有手动解析循环（见 app 侧 streamSse 的 Keepalive 上报）；
 * 本函数留给无法改行解析、又需要活性的调用方（临时诊断/独立探活）。
 */
fun OkHttpClient.sseCommentOnlyFlow(request: Request): Flow<SseEvent> = callbackFlow {
    val call = this@sseCommentOnlyFlow.newCall(request)
    call.enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            trySend(SseEvent.Failure(e, null))
            close(e)
        }

        override fun onResponse(call: Call, response: Response) {
            try {
                if (!response.isSuccessful) {
                    trySend(SseEvent.Failure(null, response))
                    response.close()
                    close()
                    return
                }
                val source = response.body?.source()
                if (source == null) {
                    trySend(SseEvent.Failure(IllegalStateException("Empty body"), null))
                    response.close()
                    close()
                    return
                }
                trySend(SseEvent.Open)
                while (!source.exhausted()) {
                    val line = source.readUtf8Line() ?: break
                    if (line.startsWith(":")) {
                        trySend(SseEvent.Comment(line.removePrefix(":").trim()))
                    }
                }
                trySend(SseEvent.Closed)
                close()
            } catch (e: Exception) {
                trySend(SseEvent.Failure(e, null))
                close(e)
            } finally {
                response.close()
            }
        }
    })
    awaitClose { call.cancel() }
}
