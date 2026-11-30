package com.safestitch.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.safestitch.app.data.AuthRepository
import com.safestitch.app.data.InspectionRepository
import com.safestitch.app.data.NotAllowedException
import com.safestitch.app.data.PhotoStorage
import com.safestitch.app.data.db.SafeStitchDatabase
import com.safestitch.app.data.db.UserEntity
import com.safestitch.app.domain.ActionStatus
import com.safestitch.app.domain.CheckpointType
import com.safestitch.app.domain.ItemResult
import com.safestitch.app.domain.UserRole
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The four roles enforced by the repository (not only by hidden buttons).
 * Runs on a throwaway in-memory database; the app's real data is never touched.
 */
@RunWith(AndroidJUnit4::class)
class RolePermissionsTest {
    private lateinit var context: Context
    private lateinit var db: SafeStitchDatabase
    private lateinit var repo: InspectionRepository

    private fun user(id: Long, name: String, role: UserRole) =
        UserEntity(id = id, username = name.lowercase().replace(' ', '.'), displayName = name, role = role, passwordHash = "x", createdAt = 0)

    private val inspector = user(2, "Rina Akter", UserRole.INSPECTOR)
    private val security = user(3, "Kamal Hossain", UserRole.SECURITY)
    private val employee = user(4, "Mitu Begum", UserRole.EMPLOYEE)
    private val otherEmployee = user(5, "Sumi Das", UserRole.EMPLOYEE)

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = SafeStitchDatabase.inMemory(context)
        repo = InspectionRepository(db, PhotoStorage(context))
    }

    @After
    fun tearDown() {
        db.close()
        context.deleteSharedPreferences(PREFS)
    }

    @Test
    fun securityOfficerInspectsFireEquipmentButNotABoiler() = runBlocking {
        val extinguisher = repo.createCheckpoint("FE-12", "Extinguisher 12", "", CheckpointType.FIRE_EXTINGUISHER)
        val exit = repo.createCheckpoint("EX-3", "Exit 3", "", CheckpointType.EMERGENCY_EXIT)
        val boiler = repo.createCheckpoint("BL-1", "Boiler 1", "", CheckpointType.BOILER)

        val inspectionId = repo.startOrResumeInspectionAs(security, extinguisher)
        assertEquals(security.id, repo.getInspection(inspectionId)!!.inspection.inspectorUserId)
        assertTrue(repo.startOrResumeInspectionAs(security, exit) > 0)
        val refused = assertThrows(NotAllowedException::class.java) { runBlocking { repo.startOrResumeInspectionAs(security, boiler) } }
        assertTrue(refused.message!!.contains("fire extinguishers"))
        // An inspector still inspects the boiler.
        assertTrue(repo.startOrResumeInspectionAs(inspector, boiler) > 0)
    }

    @Test
    fun garmentEmployeeCannotStartAnyInspection() = runBlocking {
        val extinguisher = repo.createCheckpoint("FE-13", "Extinguisher 13", "", CheckpointType.FIRE_EXTINGUISHER)
        assertThrows(NotAllowedException::class.java) { runBlocking { repo.startOrResumeInspectionAs(employee, extinguisher) } }
        Unit
    }

    @Test
    fun garmentEmployeeWorksOnlyOnFixesAssignedToThem() = runBlocking {
        val cp = repo.createCheckpoint("FE-14", "Extinguisher 14", "", CheckpointType.FIRE_EXTINGUISHER)
        val id = repo.startOrResumeInspectionAs(inspector, cp)
        val items = repo.getInspection(id)!!.sortedItems
        items.drop(1).forEach { repo.setItemResult(it, ItemResult.PASS) }
        repo.setItemResult(items[0], ItemResult.FAIL)
        repo.setItemNote(items[0].id, "Seal broken")
        repo.setResponsible(items[0].id, employee.displayName, employee.id)
        repo.submitInspection(id, System.currentTimeMillis(), "report.pdf")
        val actionId = repo.getInspection(id)!!.actions.single().id

        assertThrows(NotAllowedException::class.java) { runBlocking { repo.startAction(actionId, otherEmployee) } }
        assertTrue(repo.startAction(actionId, employee))
        assertThrows(NotAllowedException::class.java) { runBlocking { repo.resolveAction(actionId, "New seal", otherEmployee) } }
        assertTrue(repo.resolveAction(actionId, "New seal fitted", employee))
        assertEquals(ActionStatus.RESOLVED, repo.getInspection(id)!!.actions.single().status)
        // Only an admin verifies.
        assertThrows(IllegalArgumentException::class.java) { runBlocking { repo.verifyAction(actionId, employee) } }
        Unit
    }

    @Test
    fun adminChangesRolesButAlwaysKeepsAnActiveAdmin() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val auth = AuthRepository(context, db, scope, prefsName = PREFS)
            assertNull(auth.createFirstAdmin("Admin Rahman", "admin", "Correct-Horse-9"))
            val admin = auth.currentUser!!
            assertNull(auth.createUser(admin, "Kamal Hossain", "kamal", UserRole.SECURITY, "Correct-Horse-9"))
            val kamal = db.userDao().findByUsername("kamal")!!
            assertEquals(UserRole.SECURITY, kamal.role)

            assertNull(auth.setRole(admin, kamal.id, UserRole.EMPLOYEE))
            assertEquals(UserRole.EMPLOYEE, db.userDao().getById(kamal.id)!!.role)
            assertEquals("Only an admin can change roles.", auth.setRole(kamal.copy(role = UserRole.EMPLOYEE), admin.id, UserRole.EMPLOYEE))
            assertEquals("You cannot change your own role. Ask another admin.", auth.setRole(admin, admin.id, UserRole.INSPECTOR))

            // A second admin may demote the first only while another active admin remains.
            assertNull(auth.setRole(admin, kamal.id, UserRole.ADMIN))
            val kamalAdmin = db.userDao().getById(kamal.id)!!
            assertNull(auth.setRole(kamalAdmin, admin.id, UserRole.INSPECTOR))
            assertEquals(UserRole.INSPECTOR, db.userDao().getById(admin.id)!!.role)
        } finally {
            scope.cancel()
        }
    }

    private companion object {
        const val PREFS = "disposable_roles_session"
    }
}
