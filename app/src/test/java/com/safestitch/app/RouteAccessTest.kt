package com.safestitch.app

import com.safestitch.app.domain.UserRole
import com.safestitch.app.ui.navigation.ActionsRoute
import com.safestitch.app.ui.navigation.AdminRoute
import com.safestitch.app.ui.navigation.CheckpointFormRoute
import com.safestitch.app.ui.navigation.ChecklistEditorRoute
import com.safestitch.app.ui.navigation.DashboardRoute
import com.safestitch.app.ui.navigation.HazardListRoute
import com.safestitch.app.ui.navigation.HazardReportRoute
import com.safestitch.app.ui.navigation.HistoryRoute
import com.safestitch.app.ui.navigation.LocationsRoute
import com.safestitch.app.ui.navigation.ReportBrandingRoute
import com.safestitch.app.ui.navigation.RouteAccess
import com.safestitch.app.ui.navigation.SettingsRoute
import com.safestitch.app.ui.navigation.SqlDatabaseRoute
import com.safestitch.app.ui.navigation.SyncRoute
import com.safestitch.app.ui.navigation.UsersRoute
import org.junit.Assert.assertEquals
import org.junit.Test

/** Restricted screens per role, as the navigation guard applies them. */
class RouteAccessTest {
    private val adminScreens = listOf(
        AdminRoute, UsersRoute, LocationsRoute(), LocationsRoute(level = 3, parentId = 7, title = "Cutting"),
        ChecklistEditorRoute, SyncRoute, SqlDatabaseRoute, ReportBrandingRoute, CheckpointFormRoute(checkpointId = 5),
    )
    private val everyoneScreens = listOf(
        DashboardRoute, ActionsRoute, HistoryRoute(), SettingsRoute, HazardReportRoute(), HazardListRoute,
    )

    @Test
    fun onlyTheAdminOpensSetupScreensAndEditsEquipment() {
        for (role in UserRole.entries) {
            for (route in adminScreens) {
                assertEquals("$role -> $route", role == UserRole.ADMIN, RouteAccess.allows(role, route))
            }
        }
    }

    @Test
    fun adminsAndInspectorsRegisterNewlyScannedEquipment() {
        val register = CheckpointFormRoute(code = "FE-200")
        assertEquals(
            mapOf(UserRole.ADMIN to true, UserRole.INSPECTOR to true, UserRole.SECURITY to false, UserRole.EMPLOYEE to false),
            UserRole.entries.associateWith { RouteAccess.allows(it, register) },
        )
    }

    @Test
    fun everyRoleReachesHomeActionsHistorySettingsAndHazardReporting() {
        for (role in UserRole.entries) for (route in everyoneScreens) {
            assertEquals("$role -> $route", true, RouteAccess.allows(role, route))
        }
    }
}
