package me.rerere.rikkahub.data.db.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import me.rerere.rikkahub.data.db.entity.LyfclawSnapshotCacheEntity

@Dao
interface LyfclawSnapshotCacheDAO {
    @Query("SELECT * FROM lyfclaw_snapshot_cache WHERE session_id = :sessionId")
    suspend fun get(sessionId: String): LyfclawSnapshotCacheEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: LyfclawSnapshotCacheEntity)

    @Query("DELETE FROM lyfclaw_snapshot_cache WHERE session_id = :sessionId")
    suspend fun delete(sessionId: String)

    @Query("DELETE FROM lyfclaw_snapshot_cache WHERE bot_id = :botId")
    suspend fun deleteByBot(botId: String)
}
