package me.rerere.rikkahub.data.db.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow
import me.rerere.rikkahub.data.db.entity.OutboxMessageEntity

/** 发件箱 DAO：掉线/被杀后冷启动恢复 PENDING；FAILED 留给 UI 手动重试。 */
@Dao
interface OutboxMessageDAO {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(message: OutboxMessageEntity)

    @Query("SELECT * FROM outbox_message WHERE conversation_id = :conversationId ORDER BY created_at ASC")
    fun listByConversation(conversationId: String): Flow<List<OutboxMessageEntity>>

    @Query("SELECT * FROM outbox_message WHERE status = 'PENDING' ORDER BY created_at ASC")
    suspend fun listPending(): List<OutboxMessageEntity>

    @Query("SELECT * FROM outbox_message WHERE status = 'FAILED' ORDER BY created_at ASC")
    suspend fun listFailed(): List<OutboxMessageEntity>

    @Query("DELETE FROM outbox_message WHERE id = :id")
    suspend fun deleteById(id: String): Int

    @Query("UPDATE outbox_message SET status = 'FAILED', error = :error WHERE id = :id")
    suspend fun markFailed(id: String, error: String?)

    @Query("DELETE FROM outbox_message WHERE conversation_id = :conversationId")
    suspend fun deleteByConversation(conversationId: String): Int
}
