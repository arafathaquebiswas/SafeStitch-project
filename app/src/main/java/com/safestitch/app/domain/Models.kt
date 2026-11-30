package com.safestitch.app.domain

/**
 * What kind of equipment a QR-tagged checkpoint is. Decides which (editable) checklist is used.
 * The five current types come from the SafeStitch brief. Legacy types are kept so equipment created
 * before them keeps its label, QR code and history; an admin can reclassify it at any time.
 * Values are stored by name in the database: never rename a constant.
 */
enum class CheckpointType(val label: String, val legacy: Boolean = false) {
    FIRE_EXTINGUISHER("Fire extinguisher"),
    ELECTRICAL("Electrical panel"),
    FIRE_ALARM("Fire alarm panel"),
    SMOKE_DETECTOR("Smoke / heat detector"),
    CALL_POINT("Manual call point"),
    ALARM_SOUNDER("Alarm sounder / strobe / bell"),
    EMERGENCY_EXIT("Emergency exit"),
    BOILER("Boiler"),
    EMERGENCY_LIGHT("Emergency light"),
    FIRE_WATER("Fire water (hydrant / hose reel)"),
    SEWING_LINE("Sewing line", legacy = true),
    FIRE_SAFETY("Fire safety point", legacy = true),
    GENERAL_AREA("General work area", legacy = true),
    ;

    companion object {
        /** Types offered for new equipment. */
        val current: List<CheckpointType> = entries.filterNot { it.legacy }
    }
}

/**
 * What a person does in the factory, and therefore what SafeStitch lets them do.
 * Stored by name in `users.role`, so adding a role needs no database change.
 * Every rule lives here; screens and the repository both ask these properties.
 */
enum class UserRole(val label: String, val summary: String) {
    ADMIN("Admin", "Manages users, locations, equipment and checklists; inspects everything; verifies fixes."),
    INSPECTOR("Inspector", "Inspects all equipment, records findings, and starts and resolves corrective actions."),
    SECURITY(
        "Security officer",
        "Patrol: inspects fire safety equipment only (extinguishers, alarms, exits, emergency lights, fire water) and reports hazards with photos.",
    ),
    EMPLOYEE("Garment employee", "Reports hazards with a photo and fixes the corrective actions assigned to them."),
    ;

    val isAdmin: Boolean get() = this == ADMIN

    /** Admin tools: users, locations, checklists, sync, SQL inspector, adding and editing equipment. */
    val canManageSetup: Boolean get() = this == ADMIN

    /** Whether this role runs inspections at all (the Inspect tab and "Start inspection"). */
    val canInspect: Boolean get() = this != EMPLOYEE

    /** Whether this role may inspect equipment of [type]. */
    fun canInspect(type: CheckpointType): Boolean = when (this) {
        ADMIN, INSPECTOR -> true
        SECURITY -> type in FIRE_SAFETY_TYPES
        EMPLOYEE -> false
    }

    /** Registering a scanned code that is not on file yet as new equipment. */
    val canRegisterEquipment: Boolean get() = this == ADMIN || this == INSPECTOR

    /** Admins, inspectors and security see every corrective action; employees see only those assigned to them. */
    val seesAllActions: Boolean get() = this != EMPLOYEE

    /** Hazard reports: decide who fixes it (priority, due date) or close it as "not a hazard". */
    val canTriageHazards: Boolean get() = this == ADMIN || this == INSPECTOR

    /** Resolved -> Verified, send back, reschedule and reassign. */
    val canVerifyActions: Boolean get() = this == ADMIN

    companion object {
        /** Equipment a security patrol checks. FIRE_SAFETY is the older, general "fire safety point" type. */
        val FIRE_SAFETY_TYPES: Set<CheckpointType> = setOf(
            CheckpointType.FIRE_EXTINGUISHER,
            CheckpointType.FIRE_ALARM,
            CheckpointType.SMOKE_DETECTOR,
            CheckpointType.CALL_POINT,
            CheckpointType.ALARM_SOUNDER,
            CheckpointType.EMERGENCY_EXIT,
            CheckpointType.EMERGENCY_LIGHT,
            CheckpointType.FIRE_WATER,
            CheckpointType.FIRE_SAFETY,
        )
    }
}

/** Priority of a finding / corrective action, with the default number of days to fix it. */
enum class Priority(val label: String, val defaultDueDays: Int) {
    CRITICAL("Critical", 1),
    HIGH("High", 3),
    MEDIUM("Medium", 7),
    LOW("Low", 14),
}

/**
 * Corrective action lifecycle: OPEN -> IN_PROGRESS -> RESOLVED -> VERIFIED.
 * Anyone signed in may start work and report the fix; only an admin may verify,
 * or send a resolution back to IN_PROGRESS.
 */
enum class ActionStatus(val label: String) {
    OPEN("Open"),
    IN_PROGRESS("In progress"),
    RESOLVED("Resolved – awaiting verification"),
    VERIFIED("Verified"),
    ;

    val isActive: Boolean get() = this == OPEN || this == IN_PROGRESS
}

/** Answer recorded for one checklist item. */
enum class ItemResult(val label: String, val shortLabel: String) {
    UNANSWERED("Not answered", "—"),
    PASS("Pass", "PASS"),
    FAIL("Fail", "FAIL"),
    NOT_APPLICABLE("N/A", "N/A"),
}
