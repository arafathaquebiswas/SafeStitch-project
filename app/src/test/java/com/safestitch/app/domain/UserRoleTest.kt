package com.safestitch.app.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The permission rules for the four roles (the screens and the repository both use these). */
class UserRoleTest {
    @Test
    fun adminAndInspectorInspectEveryEquipmentType() {
        CheckpointType.entries.forEach { type ->
            assertTrue("admin $type", UserRole.ADMIN.canInspect(type))
            assertTrue("inspector $type", UserRole.INSPECTOR.canInspect(type))
        }
    }

    @Test
    fun securityOfficerInspectsFireSafetyEquipmentOnly() {
        val allowed = CheckpointType.entries.filter { UserRole.SECURITY.canInspect(it) }.toSet()
        assertEquals(
            setOf(
                CheckpointType.FIRE_EXTINGUISHER, CheckpointType.FIRE_ALARM, CheckpointType.EMERGENCY_EXIT,
                CheckpointType.SMOKE_DETECTOR, CheckpointType.CALL_POINT, CheckpointType.ALARM_SOUNDER,
                CheckpointType.EMERGENCY_LIGHT, CheckpointType.FIRE_WATER, CheckpointType.FIRE_SAFETY,
            ),
            allowed,
        )
        assertFalse(UserRole.SECURITY.canInspect(CheckpointType.BOILER))
        assertFalse(UserRole.SECURITY.canInspect(CheckpointType.ELECTRICAL))
        assertTrue(UserRole.SECURITY.canInspect)
    }

    @Test
    fun garmentEmployeeInspectsNothingAndSeesOnlyOwnActions() {
        assertFalse(UserRole.EMPLOYEE.canInspect)
        CheckpointType.entries.forEach { assertFalse("employee $it", UserRole.EMPLOYEE.canInspect(it)) }
        assertFalse(UserRole.EMPLOYEE.seesAllActions)
        assertFalse(UserRole.EMPLOYEE.canRegisterEquipment)
    }

    @Test
    fun onlyAdminsManageSetupAndVerifyFixes() {
        UserRole.entries.forEach { role ->
            assertEquals(role == UserRole.ADMIN, role.canManageSetup)
            assertEquals(role == UserRole.ADMIN, role.canVerifyActions)
            assertEquals(role == UserRole.ADMIN, role.isAdmin)
        }
    }

    @Test
    fun adminsAndInspectorsAssignHazardReportsAndOpenStatusesAreRight() {
        assertEquals(setOf(UserRole.ADMIN, UserRole.INSPECTOR), UserRole.entries.filter { it.canTriageHazards }.toSet())
        assertEquals(
            setOf(HazardStatus.VERIFIED, HazardStatus.DISMISSED),
            HazardStatus.entries.filterNot { it.isOpen }.toSet(),
        )
        assertEquals(Priority.CRITICAL, HazardCategory.EXIT_BLOCKED.urgency)
        assertEquals(Priority.CRITICAL, HazardCategory.FIRE_OR_SMOKE.urgency)
    }

    @Test
    fun onlyAdminsAndInspectorsRegisterNewEquipment() {
        assertEquals(setOf(UserRole.ADMIN, UserRole.INSPECTOR), UserRole.entries.filter { it.canRegisterEquipment }.toSet())
    }

    @Test
    fun existingAccountsKeepTheirStoredRoleNames() {
        // users.role stores the enum name; accounts created before the new roles must still load.
        assertEquals(UserRole.ADMIN, UserRole.valueOf("ADMIN"))
        assertEquals(UserRole.INSPECTOR, UserRole.valueOf("INSPECTOR"))
        UserRole.entries.forEach { assertTrue(it.label.isNotBlank() && it.summary.isNotBlank()) }
    }
}
