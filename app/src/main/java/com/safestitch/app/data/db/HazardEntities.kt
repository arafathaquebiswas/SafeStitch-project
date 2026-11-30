package com.safestitch.app.data.db

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import com.safestitch.app.domain.HazardCategory
import com.safestitch.app.domain.HazardStatus
import com.safestitch.app.domain.Priority

/**
 * A danger reported by anyone (often a garment worker): photo, what is wrong, where, how urgent.
 * It is a tracked task: the safety team makes someone responsible with a due date, they fix it with proof,
 * an admin verifies it. [reporterUserId] is null when the report was made anonymously (no name is stored).
 */
@Entity(
    tableName = "hazard_reports",
    foreignKeys = [
        ForeignKey(entity = CheckpointEntity::class, parentColumns = ["id"], childColumns = ["checkpointId"], onDelete = ForeignKey.SET_NULL),
        ForeignKey(entity = AreaEntity::class, parentColumns = ["id"], childColumns = ["areaId"], onDelete = ForeignKey.SET_NULL),
    ],
    indices = [Index("checkpointId"), Index("areaId"), Index("status"), Index("reporterUserId"), Index("responsibleUserId")],
)
data class HazardReportEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val category: HazardCategory,
    val description: String,
    val urgency: Priority,
    val status: HazardStatus = HazardStatus.REPORTED,
    /** Photo of the danger (in the app's photo folder), and of the fix. */
    val photoFileName: String? = null,
    val checkpointId: Long? = null,
    val areaId: Long? = null,
    /** Where it is, as text at the time of reporting (equipment and/or Factory › Building › Floor › Area, exact spot). */
    val locationText: String = "",
    val reporterUserId: Long? = null,
    val reporterName: String,
    val reportedAt: Long,
    val responsibleUserId: Long? = null,
    val responsibleName: String? = null,
    val dueAt: Long? = null,
    val fixNote: String? = null,
    val fixPhotoFileName: String? = null,
    /** Why it was closed as "not a hazard", or why the fix was sent back. */
    val closeNote: String? = null,
    val updatedAt: Long,
) {
    val anonymous: Boolean get() = reporterUserId == null
}

/** Audit trail of a hazard report: every status change, who made it and when. */
@Entity(
    tableName = "hazard_events",
    foreignKeys = [ForeignKey(entity = HazardReportEntity::class, parentColumns = ["id"], childColumns = ["hazardId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("hazardId")],
)
data class HazardEventEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val hazardId: Long,
    val fromStatus: HazardStatus?,
    val toStatus: HazardStatus,
    val byName: String,
    val byUserId: Long?,
    val at: Long,
    val note: String = "",
)
