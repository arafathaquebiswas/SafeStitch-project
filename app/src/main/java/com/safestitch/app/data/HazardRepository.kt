package com.safestitch.app.data

import androidx.room.withTransaction
import com.safestitch.app.data.db.HazardEventEntity
import com.safestitch.app.data.db.HazardReportEntity
import com.safestitch.app.data.db.SafeStitchDatabase
import com.safestitch.app.data.db.UserEntity
import com.safestitch.app.domain.HazardCategory
import com.safestitch.app.domain.HazardStatus
import com.safestitch.app.domain.Priority
import kotlinx.coroutines.flow.Flow

/**
 * Hazard reports: anyone reports a danger (photo, what, where, how urgent); the safety team (admin or inspector)
 * makes one person responsible with a priority and due date; that person fixes it and adds proof; an admin
 * verifies it. Every step is recorded in hazard_events (who, what, when). The rules are checked here, not only
 * by hiding buttons.
 */
class HazardRepository(
    private val database: SafeStitchDatabase,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val hazards = database.hazardDao()

    fun observeAll(): Flow<List<HazardReportEntity>> = hazards.observeAll()
    fun observe(id: Long): Flow<HazardReportEntity?> = hazards.observe(id)
    fun observeEvents(id: Long): Flow<List<HazardEventEntity>> = hazards.observeEvents(id)
    suspend fun get(id: Long): HazardReportEntity? = hazards.get(id)
    suspend fun events(id: Long): List<HazardEventEntity> = hazards.events(id)

    /**
     * Anyone signed in may report. With [anonymous] the report stores neither the name nor the account, so nobody
     * can see who sent it (and it does not appear in the reporter's "My reports").
     */
    suspend fun report(
        user: UserEntity,
        category: HazardCategory,
        description: String,
        urgency: Priority,
        photoFileName: String?,
        checkpointId: Long?,
        areaId: Long?,
        locationText: String,
        anonymous: Boolean,
    ): Long {
        if (!user.active) throw NotAllowedException("This account is deactivated.")
        require(checkpointId != null || areaId != null || locationText.isNotBlank()) {
            "Say where it is: choose the equipment or the floor and area, or describe the spot."
        }
        require(photoFileName != null || description.isNotBlank()) { "Add a photo or describe what you saw." }
        val now = clock()
        val name = if (anonymous) ANONYMOUS else user.displayName
        val reporterId = if (anonymous) null else user.id
        return database.withTransaction {
            val id = hazards.insert(
                HazardReportEntity(
                    category = category,
                    description = description.trim(),
                    urgency = urgency,
                    photoFileName = photoFileName,
                    checkpointId = checkpointId,
                    areaId = areaId,
                    locationText = locationText.trim(),
                    reporterUserId = reporterId,
                    reporterName = name,
                    reportedAt = now,
                    updatedAt = now,
                ),
            )
            hazards.insertEvent(HazardEventEntity(hazardId = id, fromStatus = null, toStatus = HazardStatus.REPORTED, byName = name, byUserId = reporterId, at = now, note = category.label))
            id
        }
    }

    /** Safety team: makes [responsible] fix it, with a priority and due date (can be changed until work starts). */
    suspend fun assign(user: UserEntity, id: Long, responsible: UserEntity, urgency: Priority, dueAt: Long): Boolean {
        requireTriage(user)
        require(responsible.active) { "${responsible.displayName}'s account is deactivated." }
        return transition(id, user, setOf(HazardStatus.REPORTED, HazardStatus.ASSIGNED), HazardStatus.ASSIGNED, "Responsible: ${responsible.displayName} · ${urgency.label}") {
            it.copy(responsibleUserId = responsible.id, responsibleName = responsible.displayName, urgency = urgency, dueAt = dueAt)
        }
    }

    /** Safety team: closes a report that is not a real hazard (a reason is required and kept). */
    suspend fun dismiss(user: UserEntity, id: Long, reason: String): Boolean {
        requireTriage(user)
        require(reason.isNotBlank()) { "Say why this is not a hazard." }
        val from = HazardStatus.entries.filter { it.isOpen }.toSet()
        return transition(id, user, from, HazardStatus.DISMISSED, reason.trim()) { it.copy(closeNote = reason.trim()) }
    }

    /** The responsible person (or the safety team) starts work. */
    suspend fun start(user: UserEntity, id: Long): Boolean {
        requireMayWorkOn(user, id)
        return transition(id, user, setOf(HazardStatus.ASSIGNED), HazardStatus.IN_PROGRESS)
    }

    /** The responsible person reports the fix: what was done, and optionally an after-fix photo. */
    suspend fun markFixed(user: UserEntity, id: Long, note: String, fixPhotoFileName: String?): Boolean {
        require(note.isNotBlank()) { "Describe what was done to fix it." }
        requireMayWorkOn(user, id)
        return transition(id, user, setOf(HazardStatus.ASSIGNED, HazardStatus.IN_PROGRESS), HazardStatus.FIXED, note.trim()) {
            it.copy(fixNote = note.trim(), fixPhotoFileName = fixPhotoFileName ?: it.fixPhotoFileName)
        }
    }

    /** Admin: the fix is checked and the report is closed. */
    suspend fun verify(user: UserEntity, id: Long): Boolean {
        requireAdmin(user)
        return transition(id, user, setOf(HazardStatus.FIXED), HazardStatus.VERIFIED)
    }

    /** Admin: not fixed properly; back to the responsible person with the reason. */
    suspend fun sendBack(user: UserEntity, id: Long, comment: String): Boolean {
        requireAdmin(user)
        require(comment.isNotBlank()) { "Say why the fix was not accepted." }
        return transition(id, user, setOf(HazardStatus.FIXED), HazardStatus.IN_PROGRESS, comment.trim()) { it.copy(closeNote = comment.trim()) }
    }

    /** Whether [user] may start and mark fixed this report (for showing the buttons). */
    fun mayWorkOn(user: UserEntity, report: HazardReportEntity): Boolean =
        user.active && (user.role.canTriageHazards || report.responsibleUserId == user.id)

    private suspend fun transition(
        id: Long,
        user: UserEntity,
        from: Set<HazardStatus>,
        to: HazardStatus,
        note: String = "",
        change: (HazardReportEntity) -> HazardReportEntity = { it },
    ): Boolean = database.withTransaction {
        val current = hazards.get(id) ?: return@withTransaction false
        if (current.status !in from) return@withTransaction false
        val now = clock()
        hazards.update(change(current).copy(status = to, updatedAt = now))
        hazards.insertEvent(HazardEventEntity(hazardId = id, fromStatus = current.status, toStatus = to, byName = user.displayName, byUserId = user.id, at = now, note = note))
        true
    }

    private fun requireTriage(user: UserEntity) {
        if (!user.active || !user.role.canTriageHazards) throw NotAllowedException("Only an admin or inspector can assign or close hazard reports.")
    }

    private fun requireAdmin(user: UserEntity) {
        if (!user.active || !user.role.canVerifyActions) throw NotAllowedException("Only an admin can check and close a fixed hazard.")
    }

    private suspend fun requireMayWorkOn(user: UserEntity, id: Long) {
        val report = hazards.get(id) ?: return
        if (!mayWorkOn(user, report)) throw NotAllowedException("Only the person responsible for this hazard can update it.")
    }

    companion object {
        const val ANONYMOUS = "Anonymous"
    }
}
