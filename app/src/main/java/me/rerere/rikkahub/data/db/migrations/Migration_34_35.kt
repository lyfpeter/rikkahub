package me.rerere.rikkahub.data.db.migrations

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/** v35：发件箱表（persistent outbox）——发送掉线/进程被杀不再丢轮 */
val Migration_34_35 = object : Migration(34, 35) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS `outbox_message` (
                `id` TEXT NOT NULL,
                `conversation_id` TEXT NOT NULL,
                `created_at` INTEGER NOT NULL,
                `status` TEXT NOT NULL,
                `error` TEXT,
                `text` TEXT NOT NULL,
                `answer` INTEGER NOT NULL,
                PRIMARY KEY(`id`)
            )
            """.trimIndent(),
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_outbox_message_conversation_id` ON `outbox_message` (`conversation_id`)",
        )
    }
}
