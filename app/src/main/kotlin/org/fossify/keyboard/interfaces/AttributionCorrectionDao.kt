package org.fossify.keyboard.interfaces

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import org.fossify.keyboard.models.AttributionCorrection

@Dao
interface AttributionCorrectionDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun insertCorrection(correction: AttributionCorrection): Long

    @Query("SELECT * FROM attribution_corrections WHERE record_id = :recordId ORDER BY id DESC")
    fun getCorrectionsForRecord(recordId: Long): List<AttributionCorrection>

    @Query("UPDATE attribution_corrections SET record_id = :targetRecordId WHERE record_id IN (:oldRecordIds)")
    fun reparentCorrections(oldRecordIds: List<Long>, targetRecordId: Long)

    @Query("SELECT * FROM attribution_corrections ORDER BY id DESC")
    fun getAllCorrections(): List<AttributionCorrection>
}
