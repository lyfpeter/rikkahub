package me.rerere.rikkahub.data.db.migrations

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/** v36：lyfclaw 快照缓存表——历史回拉按指纹按需拉取，会话没变不重拉全量 */
val Migration_35_36 = object : Migration(35, 36) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS `lyfclaw_snapshot_cache` (
                `session_id` TEXT NOT NULL,
                `bot_id` TEXT NOT NULL,
                `updated_at` REAL NOT NULL,
                `message_count` INTEGER NOT NULL,
                `turn_count` INTEGER NOT NULL,
                `filter_version` INTEGER NOT NULL,
                `snapshot_json` TEXT NOT NULL,
                `cached_at` INTEGER NOT NULL,
                PRIMARY KEY(`session_id`)
            )
            """.trimIndent(),
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_lyfclaw_snapshot_cache_bot_id` ON `lyfclaw_snapshot_cache` (`bot_id`)",
        )
    }
}
