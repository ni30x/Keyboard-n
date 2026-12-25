package org.fossify.keyboard.interfaces

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow
import org.fossify.keyboard.models.InputHistorySession
import org.fossify.keyboard.models.SessionWithDeletions

@Dao
interface InputHistoryDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun insertSession(session: InputHistorySession): Long

    @Query("SELECT * FROM input_history ORDER BY id DESC")
    fun getAllSessions(): Flow<List<InputHistorySession>>

    @Query("SELECT * FROM input_history ORDER BY id DESC")
    fun getAllSessionsList(): List<InputHistorySession>

    @Transaction
    @Query("SELECT * FROM input_history ORDER BY id DESC")
    fun getAllSessionsWithDeletions(): Flow<List<SessionWithDeletions>>

    @Transaction
    @Query("SELECT * FROM input_history WHERE status = :status ORDER BY id DESC")
    fun getSessionsWithDeletionsByStatus(status: String): Flow<List<SessionWithDeletions>>

    @Query("SELECT * FROM input_history WHERE status = :status ORDER BY id DESC")
    fun getSessionsByStatus(status: String): List<InputHistorySession>

    @Query("DELETE FROM input_history WHERE id = :id")
    fun deleteById(id: Long)

    @Query("DELETE FROM input_history")
    fun clearAll()

    @Query("SELECT end_timestamp FROM input_history")
    fun getAllSessionTimestamps(): Flow<List<Long>>

    @Query("SELECT DISTINCT COALESCE(effective_package_name, app_package) FROM input_history")
    fun getDistinctPackages(): List<String>

    @Transaction
    @Query("SELECT * FROM input_history WHERE ((end_timestamp >= :startTime AND end_timestamp <= :endTime) OR (start_timestamp >= :startTime AND start_timestamp <= :endTime)) AND record_kind != 'CHECKPOINT' ORDER BY end_timestamp DESC, id DESC")
    fun getSessionsWithDeletionsInRange(startTime: Long, endTime: Long): Flow<List<SessionWithDeletions>>

    @Transaction
    @Query("SELECT * FROM input_history WHERE ((end_timestamp >= :startTime AND end_timestamp <= :endTime) OR (start_timestamp >= :startTime AND start_timestamp <= :endTime)) AND status = :status AND record_kind != 'CHECKPOINT' ORDER BY end_timestamp DESC, id DESC")
    fun getSessionsWithDeletionsInRangeAndStatus(startTime: Long, endTime: Long, status: String): Flow<List<SessionWithDeletions>>

    @Transaction
    @Query("SELECT * FROM input_history WHERE ((end_timestamp >= :startTime AND end_timestamp <= :endTime) OR (start_timestamp >= :startTime AND start_timestamp <= :endTime)) AND status IN (:statuses) AND record_kind != 'CHECKPOINT' ORDER BY end_timestamp DESC, id DESC")
    fun getSessionsWithDeletionsInRangeAndStatuses(startTime: Long, endTime: Long, statuses: List<String>): Flow<List<SessionWithDeletions>>

    @Transaction
    @Query("SELECT * FROM input_history WHERE ((end_timestamp >= :startTime AND end_timestamp <= :endTime) OR (start_timestamp >= :startTime AND start_timestamp <= :endTime)) AND (record_kind = 'CHECKPOINT' OR status = 'RECOVERED') ORDER BY end_timestamp DESC, id DESC")
    fun getRecoverSessionsInRange(startTime: Long, endTime: Long): Flow<List<SessionWithDeletions>>

    @Transaction
    @Query("SELECT * FROM input_history WHERE ((end_timestamp >= :startTime AND end_timestamp <= :endTime) OR (start_timestamp >= :startTime AND start_timestamp <= :endTime)) AND (retry_of IS NOT NULL OR status = 'RETRY_SUSPECTED') ORDER BY end_timestamp DESC, id DESC")
    fun getRetrySessionsInRange(startTime: Long, endTime: Long): Flow<List<SessionWithDeletions>>

    @Transaction
    @Query("SELECT * FROM input_history WHERE ((end_timestamp >= :startTime AND end_timestamp <= :endTime) OR (start_timestamp >= :startTime AND start_timestamp <= :endTime)) AND duplicate_group_id IS NOT NULL ORDER BY end_timestamp DESC, id DESC")
    fun getDuplicateSessionsInRange(startTime: Long, endTime: Long): Flow<List<SessionWithDeletions>>

    @Query("SELECT * FROM input_history WHERE COALESCE(effective_package_name, app_package) = :appPackage AND ((:userId IS NULL AND COALESCE(effective_user_id, user_id) IS NULL) OR COALESCE(effective_user_id, user_id) = :userId) AND lifecycle_id != :lifecycleId AND start_timestamp >= :minTimestamp AND record_kind IN ('VERSION', 'SNAPSHOT', 'TERMINAL')")
    fun findPotentialDuplicates(appPackage: String, userId: Int?, lifecycleId: String, minTimestamp: Long): List<InputHistorySession>

    @Query("SELECT * FROM input_history WHERE lifecycle_id != :lifecycleId AND is_password_entry = 0 AND record_kind IN ('VERSION', 'SNAPSHOT', 'TERMINAL') AND ((start_timestamp >= :minTimestamp AND start_timestamp <= :maxTimestamp) OR (end_timestamp >= :minTimestamp AND end_timestamp <= :maxTimestamp))")
    fun findRapidDuplicatesAnywhere(lifecycleId: String, minTimestamp: Long, maxTimestamp: Long): List<InputHistorySession>

    @Query("SELECT * FROM input_history WHERE lifecycle_id = :lifecycleId ORDER BY end_timestamp DESC, id DESC")
    fun getSessionsByLifecycleId(lifecycleId: String): List<InputHistorySession>

    @Query("SELECT DISTINCT lifecycle_id FROM input_history WHERE lifecycle_id != 'legacy' GROUP BY lifecycle_id HAVING COUNT(*) > 1")
    fun getLifecycleIdsWithDuplicates(): List<String>

    @Query("SELECT * FROM input_history WHERE COALESCE(effective_package_name, app_package) = :appPackage AND ((:userId IS NULL AND COALESCE(effective_user_id, user_id) IS NULL) OR COALESCE(effective_user_id, user_id) = :userId) AND field_fingerprint = :fieldFingerprint AND lifecycle_id != 'legacy' ORDER BY end_timestamp DESC, id DESC LIMIT 1")
    fun findLatestSessionForField(appPackage: String, userId: Int?, fieldFingerprint: String): InputHistorySession?

    @Query("DELETE FROM input_history WHERE id IN (:ids)")
    fun deleteByIds(ids: List<Long>): Int

    @Query("DELETE FROM input_history WHERE lifecycle_id != 'legacy' AND EXISTS (SELECT 1 FROM input_history AS newer WHERE newer.lifecycle_id = input_history.lifecycle_id AND (newer.end_timestamp > input_history.end_timestamp OR (newer.end_timestamp = input_history.end_timestamp AND newer.id > input_history.id)))")
    fun compactDuplicateLifecycles(): Int

    @Query("UPDATE input_history SET duplicate_group_id = :groupId WHERE id IN (:ids)")
    fun updateDuplicateGroupId(ids: List<Long>, groupId: String)

    @Query("UPDATE input_history SET effective_user_id = :effectiveUserId, effective_package_name = :effectivePackageName, corrected_at = :correctedAt WHERE id = :id")
    fun updateEffectiveAttribution(id: Long, effectiveUserId: Int?, effectivePackageName: String, correctedAt: Long)

    @Query("UPDATE input_history SET effective_user_id = :effectiveUserId, effective_package_name = :effectivePackageName, corrected_at = :correctedAt WHERE id IN (:ids)")
    fun updateEffectiveAttributionForIds(ids: List<Long>, effectiveUserId: Int?, effectivePackageName: String, correctedAt: Long)

    @androidx.room.Update
    fun updateSession(session: InputHistorySession)

    @Query("UPDATE input_history SET status = 'RECOVERED' WHERE status = 'DRAFT' AND id != :activeRowId AND start_timestamp < :processStartTime")
    fun markOldDraftsAsRecovered(activeRowId: Long, processStartTime: Long): Int

    @Query("DELETE FROM input_history WHERE start_timestamp < :cutoffTimestamp")
    fun deleteOlderThan(cutoffTimestamp: Long): Int

    @Query("SELECT * FROM input_history WHERE id = :id")
    fun getSessionById(id: Long): InputHistorySession?

    @Query("UPDATE input_history SET final_text = :finalText, end_timestamp = :endTimestamp, status = :status WHERE id = :id")
    fun updateSessionContent(id: Long, finalText: String, endTimestamp: Long, status: String)

    @Query("DELETE FROM input_history WHERE is_password_entry = 1")
    fun deleteAllPasswordEntries(): Int

    @Query("SELECT COUNT(*) FROM input_history WHERE is_password_entry = 1")
    fun getPasswordSessionsCount(): Int
}
