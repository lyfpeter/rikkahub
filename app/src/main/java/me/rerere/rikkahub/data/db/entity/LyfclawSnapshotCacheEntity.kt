package me.rerere.rikkahub.data.db.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * lyfclaw 服务端会话快照缓存（按需拉取，2026-12-14；2026-12-15 起归属独立缓存库
 * `LyfclawCacheDatabase`——gateway-cache 模式，可抛弃重建、不进备份范围）：
 * 进页历史回拉（syncLyfclawBotHistory）不再每次逐会话拉全量快照——
 * `listSessions` 摘要指纹（updated_at + message_count + turn_count）没变时直接用
 * 上次快照原文，变了的会话才重新拉。缓存的是**服务端响应副本**，重建路径
 * （collectSnapshotMessages → node 聚合）不变，两层幂等不受影响。
 *
 * 指纹会漏「分支切换」（只 bump rev、不动 message_count/updated_at）：
 * 切换分支后的显式全量回拉以 [force] 绕过缓存，其他入口不受影响。
 * [filterVersion] 是服务端 user-visible 过滤规则的客户端标识（版本不匹配强制重拉）。
 */
@Entity(
    tableName = "lyfclaw_snapshot_cache",
    indices = [Index("bot_id")],
)
data class LyfclawSnapshotCacheEntity(
    /** scoped 会话键（`bot:<botId>:conv:<cid>` 或裸键孤儿） */
    @PrimaryKey @ColumnInfo(name = "session_id") val sessionId: String,
    @ColumnInfo(name = "bot_id") val botId: String,
    /** listSessions 摘要里的指纹：updated_at（Unix 秒） */
    @ColumnInfo(name = "updated_at") val updatedAt: Double,
    @ColumnInfo(name = "message_count") val messageCount: Int,
    @ColumnInfo(name = "turn_count") val turnCount: Int,
    /** 写入缓存时的过滤规则版本；与服务端版本不一致 → 缓存失效 */
    @ColumnInfo(name = "filter_version") val filterVersion: Int,
    /** 快照 JSON 原文（`conversation` payload，含 messageNodes） */
    @ColumnInfo(name = "snapshot_json") val snapshotJson: String,
    @ColumnInfo(name = "cached_at") val cachedAt: Long = System.currentTimeMillis(),
)
