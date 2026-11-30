package com.safestitch.app.domain

/** What kind of danger a worker saw. [urgency] is the suggested priority; the safety team can change it. */
enum class HazardCategory(val label: String, val urgency: Priority) {
    EXIT_BLOCKED("Exit locked or blocked", Priority.CRITICAL),
    FIRE_OR_SMOKE("Fire, smoke or burning smell", Priority.CRITICAL),
    ELECTRICAL("Electrical danger (sparks, open wires, hot socket)", Priority.HIGH),
    FIRE_EQUIPMENT("Fire equipment missing or broken", Priority.HIGH),
    EMERGENCY_LIGHT("Emergency light or exit sign not working", Priority.HIGH),
    CHEMICAL("Chemical spill or leak", Priority.HIGH),
    PATH_BLOCKED("Walkway or stairs blocked", Priority.MEDIUM),
    OTHER("Other danger", Priority.MEDIUM),
}

/**
 * Life of a hazard report. Every report is a tracked task: someone is made responsible, fixes it with proof,
 * and an admin checks it, so nothing is lost the way a message in a chat group is.
 */
enum class HazardStatus(val label: String) {
    REPORTED("Reported – waiting for the safety team"),
    ASSIGNED("Assigned"),
    IN_PROGRESS("Being fixed"),
    FIXED("Fixed – waiting for check"),
    VERIFIED("Verified – closed"),
    DISMISSED("Closed – not a hazard"),
    ;

    val isOpen: Boolean get() = this != VERIFIED && this != DISMISSED
}
