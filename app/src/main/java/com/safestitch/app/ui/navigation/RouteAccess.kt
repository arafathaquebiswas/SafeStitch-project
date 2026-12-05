package com.safestitch.app.ui.navigation

import com.safestitch.app.domain.UserRole

/**
 * Which screens a role may open, using the rules in [UserRole]. The buttons that lead to restricted screens are
 * already hidden from other roles; this second check stops such a screen from opening if it is ever reached
 * another way (an old back-stack entry, a future link, a coding mistake).
 */
object RouteAccess {
    fun allows(role: UserRole, route: Any): Boolean = when (route) {
        AdminRoute, UsersRoute, ChecklistEditorRoute, SyncRoute, SqlDatabaseRoute, ReportBrandingRoute, is LocationsRoute ->
            role.canManageSetup
        // Editing existing equipment is admin work; registering a newly scanned code is also open to inspectors.
        is CheckpointFormRoute -> if (route.checkpointId > 0) role.canManageSetup else role.canRegisterEquipment
        else -> true
    }
}
