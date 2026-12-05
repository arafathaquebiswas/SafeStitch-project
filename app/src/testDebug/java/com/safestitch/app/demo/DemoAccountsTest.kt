package com.safestitch.app.demo

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.safestitch.app.data.AuthRepository
import com.safestitch.app.data.AuthState
import com.safestitch.app.data.db.SafeStitchDatabase
import com.safestitch.app.domain.UserRole
import com.safestitch.app.ui.navigation.AdminRoute
import com.safestitch.app.ui.navigation.RouteAccess
import com.safestitch.app.ui.navigation.SqlDatabaseRoute
import com.safestitch.app.ui.navigation.UsersRoute
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The debug-only demo accounts: they are ordinary local accounts (hashed passwords, normal sign-in, normal role
 * rules), they never change an existing account, and each one gets exactly its own role's permissions.
 * The passwords here are test values, not the ones from demo-accounts.local.properties.
 */
@RunWith(AndroidJUnit4::class)
class DemoAccountsTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var db: SafeStitchDatabase
    private lateinit var auth: AuthRepository

    private val accounts = listOf(
        DemoAccounts.Account("demo.admin", "Demo Admin", UserRole.ADMIN, "test-admin-1"),
        DemoAccounts.Account("demo.inspector", "Demo Inspector", UserRole.INSPECTOR, "test-inspector-2"),
        DemoAccounts.Account("demo.security", "Demo Security Officer", UserRole.SECURITY, "test-security-3"),
        DemoAccounts.Account("demo.employee", "Demo Garment Employee", UserRole.EMPLOYEE, "test-employee-4"),
    )

    @Before
    fun setUp() {
        db = SafeStitchDatabase.inMemory(context)
        auth = AuthRepository(context, db, CoroutineScope(Dispatchers.Unconfined), prefsName = PREFS)
    }

    @After
    fun tearDown() {
        db.close()
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().commit()
    }

    private suspend fun user(username: String) = checkNotNull(db.userDao().findByUsername(username))

    @Test
    fun eachDemoAccountSignsInWithItsOwnRoleAndOnlyItsOwnPassword() = runBlocking {
        auth.refresh()
        assertEquals(AuthState.NeedsSetup, auth.state.value)
        val outcomes = DemoAccounts.addMissing(db.userDao(), accounts)
        assertEquals(accounts.map { DemoAccounts.Outcome.Added(it.username, it.role) }, outcomes)
        auth.refresh()
        assertEquals("With accounts on the phone the app asks for a sign-in", AuthState.SignedOut, auth.state.value)

        for (account in accounts) {
            assertNull(auth.signIn(account.username, account.password))
            val signedIn = (auth.state.value as AuthState.SignedIn).user
            assertEquals(account.role, signedIn.role)
            assertTrue(signedIn.passwordHash.startsWith("pbkdf2-sha256$"))
            assertFalse("The password itself is never stored", signedIn.passwordHash.contains(account.password))
            auth.signOut()
            assertEquals(AuthState.SignedOut, auth.state.value)
        }
        assertEquals("Wrong username or password.", auth.signIn("demo.employee", "test-admin-1"))
        assertEquals("Wrong username or password.", auth.signIn("demo.admin", "TEST-ADMIN-1"))
        assertEquals("Usernames are not case-sensitive", null, auth.signIn("Demo.Admin", "test-admin-1"))
    }

    @Test
    fun anExistingAccountWithTheSameNameIsNeverChanged() = runBlocking {
        auth.refresh()
        assertNull(auth.createFirstAdmin("Real Admin", "boss", "real-admin-pass"))
        val boss = checkNotNull(auth.currentUser)
        // A real person already has the username demo.admin, as an inspector with their own password.
        assertNull(auth.createUser(boss, "Real Person", "demo.admin", UserRole.INSPECTOR, "their-own-pass"))
        val before = user("demo.admin")

        val outcomes = DemoAccounts.addMissing(db.userDao(), accounts)
        assertEquals(DemoAccounts.Outcome.AlreadyExists("demo.admin"), outcomes.first())
        assertEquals(3, outcomes.count { it is DemoAccounts.Outcome.Added })
        assertEquals(before, user("demo.admin"))
        auth.signOut()
        assertEquals("Wrong username or password.", auth.signIn("demo.admin", "test-admin-1"))
        assertNull(auth.signIn("demo.admin", "their-own-pass"))
        assertEquals(UserRole.INSPECTOR, auth.currentUser?.role)

        // Running it again adds nothing and changes nothing.
        val usersBefore = db.userDao().count()
        assertTrue(DemoAccounts.addMissing(db.userDao(), accounts).all { it is DemoAccounts.Outcome.AlreadyExists })
        assertEquals(usersBefore, db.userDao().count())
    }

    @Test
    fun onlyTheDemoAdminManagesAccounts() = runBlocking {
        DemoAccounts.addMissing(db.userDao(), accounts)
        val admin = user("demo.admin")
        val employee = user("demo.employee")
        for (name in listOf("demo.inspector", "demo.security", "demo.employee")) {
            val other = user(name)
            assertEquals("Only an admin can add users.", auth.createUser(other, "Sneaky", "sneaky.admin", UserRole.ADMIN, "password-123"))
            assertEquals("Only an admin can reset passwords.", auth.resetPassword(other, admin.id, "password-123"))
            assertEquals("Only an admin can change roles.", auth.setRole(other, other.id, UserRole.ADMIN))
            assertEquals("Only an admin can change accounts.", auth.setActive(other, admin.id, false))
        }
        assertNull(db.userDao().findByUsername("sneaky.admin"))
        assertEquals(UserRole.ADMIN, user("demo.admin").role)
        // The admin can.
        assertNull(auth.setRole(admin, employee.id, UserRole.SECURITY))
        assertEquals(UserRole.SECURITY, user("demo.employee").role)
    }

    @Test
    fun aDeactivatedAccountCannotSignIn() = runBlocking {
        DemoAccounts.addMissing(db.userDao(), accounts)
        assertNull(auth.setActive(user("demo.admin"), user("demo.security").id, false))
        assertEquals("This account is deactivated. Ask an admin.", auth.signIn("demo.security", "test-security-3"))
        assertTrue(auth.state.value !is AuthState.SignedIn)
    }

    @Test
    fun fiveWrongPasswordsLockSignInForAWhile() = runBlocking {
        DemoAccounts.addMissing(db.userDao(), accounts)
        repeat(5) { assertEquals("Wrong username or password.", auth.signIn("demo.inspector", "wrong-password")) }
        val locked = checkNotNull(auth.signIn("demo.inspector", "test-inspector-2"))
        assertTrue(locked, locked.startsWith("Too many wrong attempts"))
    }

    @Test
    fun restrictedScreensFollowEachDemoAccountsRole() {
        for (account in accounts) {
            val isAdmin = account.role == UserRole.ADMIN
            assertEquals(account.username, isAdmin, RouteAccess.allows(account.role, AdminRoute))
            assertEquals(account.username, isAdmin, RouteAccess.allows(account.role, UsersRoute))
            assertEquals(account.username, isAdmin, RouteAccess.allows(account.role, SqlDatabaseRoute))
        }
    }

    @Test
    fun withoutPasswordsNothingIsAdded() = runBlocking {
        val empty = accounts.map { it.copy(password = "") }
        assertFalse(DemoAccounts.isConfigured(empty))
        assertThrows(IllegalArgumentException::class.java) { runBlocking { DemoAccounts.addMissing(db.userDao(), empty) } }
        assertEquals(0, db.userDao().count())
    }

    @Test
    fun thisBuildsDemoAccountsCoverTheFourRolesWithDifferentPasswords() {
        assumeTrue("No demo-accounts.local.properties on this computer", DemoAccounts.isConfigured())
        assertEquals(listOf(UserRole.ADMIN, UserRole.INSPECTOR, UserRole.SECURITY, UserRole.EMPLOYEE), DemoAccounts.configured.map { it.role })
        assertEquals(4, DemoAccounts.configured.map { it.password }.toSet().size)
        assertEquals(listOf("demo.admin", "demo.inspector", "demo.security", "demo.employee"), DemoAccounts.configured.map { it.username })
    }

    private companion object {
        const val PREFS = "demo-accounts-test-session"
    }
}
