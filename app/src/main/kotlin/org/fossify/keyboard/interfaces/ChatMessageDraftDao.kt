package org.fossify.keyboard.interfaces

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import org.fossify.keyboard.models.ChatMessageDraftEntity

@Dao
interface ChatMessageDraftDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun insert(draft: ChatMessageDraftEntity)

    @Query("SELECT * FROM chat_message_drafts WHERE deleted_at_millis IS NULL ORDER BY created_at_millis DESC")
    fun getActiveDrafts(): List<ChatMessageDraftEntity>

    @Query("DELETE FROM chat_message_drafts")
    fun clearAll()
}
