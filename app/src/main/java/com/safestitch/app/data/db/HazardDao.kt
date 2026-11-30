package com.safestitch.app.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface HazardDao {
    @Insert suspend fun insert(report: HazardReportEntity): Long

    @Update suspend fun update(report: HazardReportEntity)

    @Query("SELECT * FROM hazard_reports WHERE id = :id")
    suspend fun get(id: Long): HazardReportEntity?

    @Query("SELECT * FROM hazard_reports WHERE id = :id")
    fun observe(id: Long): Flow<HazardReportEntity?>

    /** Newest first; open reports are filtered in the screen so counts per filter stay consistent. */
    @Query("SELECT * FROM hazard_reports ORDER BY reportedAt DESC, id DESC")
    fun observeAll(): Flow<List<HazardReportEntity>>

    @Insert suspend fun insertEvent(event: HazardEventEntity): Long

    @Query("SELECT * FROM hazard_events WHERE hazardId = :hazardId ORDER BY at, id")
    fun observeEvents(hazardId: Long): Flow<List<HazardEventEntity>>

    @Query("SELECT * FROM hazard_events WHERE hazardId = :hazardId ORDER BY at, id")
    suspend fun events(hazardId: Long): List<HazardEventEntity>
}
