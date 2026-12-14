package me.rerere.rikkahub.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import me.rerere.rikkahub.data.db.dao.LyfclawSnapshotCacheDAO
import me.rerere.rikkahub.data.db.entity.LyfclawSnapshotCacheEntity

/**
 * lyfclaw **服务端投影缓存**库（gateway-cache 模式，openclaw 对齐 2026-12-15）。
 *
 * 与主库 [AppDatabase]（用户数据，fail-closed：schema 变更必须显式 Migration）分开：
 * 本库内容全部是服务端快照的本地加速副本，**可随时抛弃整库重建**——
 * schema 失配即 `fallbackToDestructiveMigration` 丢弃，下次进会话自动全量回拉，
 * 不进 BackupManager 备份范围。
 *
 * cache / state 分库的收益：主库 36→37 的迁移链不再被纯缓存表绑架；缓存表
 * 结构调整（如未来按 conversation 分表）可以随意 bump 这里的 version 而不动
 * 用户数据的迁移链。
 */
@Database(
    entities = [LyfclawSnapshotCacheEntity::class],
    version = 1,
    exportSchema = true,
)
abstract class LyfclawCacheDatabase : RoomDatabase() {
    abstract fun lyfclawSnapshotCacheDao(): LyfclawSnapshotCacheDAO

    companion object {
        const val DATABASE_NAME = "lyfclaw_cache"

        fun create(context: Context): LyfclawCacheDatabase =
            Room.databaseBuilder(context, LyfclawCacheDatabase::class.java, DATABASE_NAME)
                .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
                // 缓存库语义：结构失配/损坏 → 丢弃重建（内容可由服务端全量恢复）
                .fallbackToDestructiveMigration(dropAllTables = true)
                .build()
    }
}
