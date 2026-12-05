package com.safestitch.app.demo

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.safestitch.app.AppContainer
import com.safestitch.app.BuildConfig
import com.safestitch.app.data.db.UserDao
import com.safestitch.app.data.db.UserEntity
import com.safestitch.app.domain.PasswordHasher
import com.safestitch.app.domain.UserRole
import com.safestitch.app.domain.Usernames
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * DEBUG BUILDS ONLY. This file is in src/debug; release builds use the empty DemoAccounts in src/release,
 * so a release app contains neither these accounts nor their passwords.
 *
 * Four test accounts, one per role, for trying the app on a phone. Their passwords are random and come from
 * demo-accounts.local.properties on the computer that built the app (scripts/make-demo-accounts.sh); that file
 * is ignored by Git. The accounts are ordinary local accounts: same password hashing, same sign-in, same role
 * rules as accounts an admin creates. Adding them never changes an account that already exists.
 */
object DemoAccounts {
    data class Account(val username: String, val displayName: String, val role: UserRole, val password: String)

    val configured: List<Account> = listOf(
        Account("demo.admin", "Demo Admin", UserRole.ADMIN, BuildConfig.DEMO_PASSWORD_ADMIN),
        Account("demo.inspector", "Demo Inspector", UserRole.INSPECTOR, BuildConfig.DEMO_PASSWORD_INSPECTOR),
        Account("demo.security", "Demo Security Officer", UserRole.SECURITY, BuildConfig.DEMO_PASSWORD_SECURITY),
        Account("demo.employee", "Demo Garment Employee", UserRole.EMPLOYEE, BuildConfig.DEMO_PASSWORD_EMPLOYEE),
    )

    /** False when this debug build was made without the local passwords file. */
    fun isConfigured(accounts: List<Account> = configured): Boolean =
        accounts.isNotEmpty() && accounts.all { PasswordHasher.problem(it.password) == null && Usernames.problem(it.username) == null }

    sealed interface Outcome {
        val username: String

        data class Added(override val username: String, val role: UserRole) : Outcome
        data class AlreadyExists(override val username: String) : Outcome
    }

    /** Adds the accounts that don't exist yet. An existing account with the same username keeps its role and password. */
    suspend fun addMissing(users: UserDao, accounts: List<Account> = configured, now: Long = System.currentTimeMillis()): List<Outcome> {
        require(isConfigured(accounts)) { "This debug build has no demo account passwords." }
        return accounts.map { account ->
            val username = Usernames.normalize(account.username)
            if (users.findByUsername(username) != null) {
                Outcome.AlreadyExists(username)
            } else {
                val hash = withContext(Dispatchers.Default) { PasswordHasher.hash(account.password) }
                users.insert(
                    UserEntity(username = username, displayName = account.displayName, role = account.role, passwordHash = hash, createdAt = now),
                )
                Outcome.Added(username, account.role)
            }
        }
    }

    /** Shown under the sign-in and first-admin forms of a debug build. */
    @Composable
    fun SetupCard(container: AppContainer, modifier: Modifier = Modifier) {
        val users = remember(container) { container.database.userDao() }
        val scope = rememberCoroutineScope()
        var onPhone by remember { mutableStateOf<Set<String>>(emptySet()) }
        var refreshKey by remember { mutableIntStateOf(0) }
        var busy by remember { mutableStateOf(false) }
        var message by remember { mutableStateOf<String?>(null) }
        val ready = isConfigured()

        LaunchedEffect(refreshKey) {
            onPhone = configured.mapNotNull { a -> a.username.takeIf { users.findByUsername(it) != null } }.toSet()
        }

        OutlinedCard(modifier.fillMaxWidth().testTag("demo-accounts-card")) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Debug build only: demo accounts", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                if (!ready) {
                    Text(
                        "This debug build has no demo passwords. On the computer that builds the app, run " +
                            "./scripts/make-demo-accounts.sh and build the debug app again.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                } else {
                    Text(
                        "One test account for each role. Their passwords are in demo-accounts.local.properties on the " +
                            "computer that built this app. Adding them never changes an account that already exists.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    configured.forEach { a ->
                        val state = if (a.username in onPhone) "on this phone" else "not added yet"
                        Text(
                            "${a.username} · ${a.role.label} · $state",
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.testTag("demo-account-${a.username}"),
                        )
                    }
                    Button(
                        onClick = {
                            busy = true
                            scope.launch {
                                message = try {
                                    val outcomes = addMissing(users)
                                    container.auth.refresh()   // the first-admin form gives way to sign-in
                                    val added = outcomes.count { it is Outcome.Added }
                                    val kept = outcomes.filterIsInstance<Outcome.AlreadyExists>().map { it.username }
                                    buildString {
                                        append("Added $added account(s).")
                                        if (kept.isNotEmpty()) append(" Already on this phone, not changed: ${kept.joinToString()}.")
                                    }
                                } catch (e: Exception) {
                                    "Could not add the demo accounts: ${e.message}"
                                }
                                refreshKey++
                                busy = false
                            }
                        },
                        enabled = !busy && configured.any { it.username !in onPhone },
                        modifier = Modifier.fillMaxWidth().testTag("demo-accounts-add"),
                    ) { Text(if (busy) "Adding…" else "Add demo accounts") }
                    message?.let { Text(it, style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("demo-accounts-message")) }
                }
            }
        }
    }
}
