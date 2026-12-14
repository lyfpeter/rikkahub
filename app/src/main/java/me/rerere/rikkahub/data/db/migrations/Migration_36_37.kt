package me.rerere.rikkahub.data.db.migrations

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * v37：lyfclaw 快照缓存拆到独立缓存库 [me.rerere.rikkahub.data.db.LyfclawCacheDatabase]
 * （gateway-cache 模式：可 destructive 重建、不进备份）。主库删除该表——
 * 表内容是服务端投影的加速副本，无需搬迁：拆库后进入会话按指纹规则自然回填。
 */
val Migration_36_37 = object : Migration(36, 37) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("DROP TABLE IF EXISTS `lyfclaw_snapshot_cache`")
        db.execSQL("DROP INDEX IF EXISTS `index_lyfclaw_snapshot_cache_bot_id`")
    }
}
