package com.safestitch.app.demo

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.safestitch.app.AppContainer

/**
 * Release builds have no demo accounts: no usernames, no passwords, no way to create them, nothing shown.
 * The debug-only version is in src/debug.
 */
object DemoAccounts {
    @Suppress("UNUSED_PARAMETER")
    @Composable
    fun SetupCard(container: AppContainer, modifier: Modifier = Modifier) = Unit
}
