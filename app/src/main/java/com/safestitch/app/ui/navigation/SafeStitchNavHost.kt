package com.safestitch.app.ui.navigation

import com.safestitch.app.ui.admin.ReportBrandingScreen
import com.safestitch.app.ui.hazard.HazardDetailScreen
import com.safestitch.app.ui.hazard.HazardListScreen
import com.safestitch.app.ui.hazard.HazardReportScreen
import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import com.safestitch.app.AppContainer
import com.safestitch.app.R
import com.safestitch.app.data.LocationLevel
import com.safestitch.app.data.db.UserEntity
import com.safestitch.app.ui.actions.ActionDetailScreen
import com.safestitch.app.ui.actions.ActionsScreen
import com.safestitch.app.ui.admin.AdminScreen
import com.safestitch.app.ui.admin.ChecklistEditorScreen
import com.safestitch.app.ui.admin.LocationsScreen
import com.safestitch.app.ui.admin.SqlDatabaseScreen
import com.safestitch.app.ui.admin.SyncScreen
import com.safestitch.app.ui.admin.UsersScreen
import com.safestitch.app.ui.camera.PhotoCaptureScreen
import com.safestitch.app.ui.checkpoint.CheckpointFormScreen
import com.safestitch.app.ui.dashboard.DashboardScreen
import com.safestitch.app.ui.history.CapturedInspectionsScreen
import com.safestitch.app.ui.history.HistoryScreen
import com.safestitch.app.ui.history.InspectionDetailsScreen
import com.safestitch.app.ui.inspect.FindEquipmentScreen
import com.safestitch.app.ui.inspection.InspectionScreen
import com.safestitch.app.ui.report.PdfViewerScreen
import com.safestitch.app.ui.report.ReportScreen
import com.safestitch.app.ui.scan.ScanScreen
import com.safestitch.app.ui.settings.SettingsScreen

private data class Tab(val route: Any, val label: String, @param:DrawableRes val icon: Int, val tag: String)

private val tabs = listOf(
    Tab(DashboardRoute, "Home", R.drawable.ic_home, "tab-home"),
    Tab(InspectRoute, "Inspect", R.drawable.ic_qr_scan, "tab-inspect"),
    Tab(ActionsRoute, "Actions", R.drawable.ic_assignment, "tab-actions"),
    Tab(HistoryRoute(), "History", R.drawable.ic_history, "tab-history"),
)

@Composable
fun SafeStitchNavHost(container: AppContainer, user: UserEntity, modifier: Modifier = Modifier) {
    val nav = rememberNavController()
    val backStack by nav.currentBackStackEntryAsState()
    val destination = backStack?.destination
    // Garment employees don't inspect, so they get no Inspect tab.
    val visibleTabs = remember(user.role) { tabs.filter { it.route != InspectRoute || user.role.canInspect } }
    val showBar = visibleTabs.any { destination?.hasRoute(it.route::class) == true }

    fun openInspection(id: Long, completed: Boolean) = nav.navigate(if (completed) ReportRoute(id) else InspectionRoute(id))

    /**
     * Goes to a bottom-bar tab exactly as tapping it does. Opening a tab screen from inside Home with a plain
     * navigate() stacked it on Home, and the Home tab then kept reopening that screen instead of the dashboard.
     */
    fun switchTab(route: Any, restore: Boolean = true) = nav.navigate(route) {
        popUpTo(nav.graph.findStartDestination().id) { saveState = true }
        launchSingleTop = true
        restoreState = restore
    }

    Scaffold(
        modifier = modifier,
        contentWindowInsets = WindowInsets(0),
        bottomBar = {
            if (showBar) {
                NavigationBar {
                    visibleTabs.forEach { tab ->
                        NavigationBarItem(
                            selected = destination?.hasRoute(tab.route::class) == true,
                            onClick = { switchTab(tab.route) },
                            icon = { Icon(painterResource(tab.icon), contentDescription = null) },
                            label = { Text(tab.label) },
                            modifier = Modifier.testTag(tab.tag),
                        )
                    }
                }
            }
        },
    ) { padding ->
        NavHost(navController = nav, startDestination = DashboardRoute, modifier = Modifier.padding(bottom = padding.calculateBottomPadding())) {
            composable<DashboardRoute> {
                DashboardScreen(
                    container = container,
                    user = user,
                    onScan = { nav.navigate(ScanRoute) },
                    onFindEquipment = { switchTab(InspectRoute) },
                    onOpenActions = { switchTab(ActionsRoute) },
                    onOpenCapturedInspections = { nav.navigate(CapturedInspectionsRoute) },
                    onOpenChecklistInspection = ::openInspection,
                    onOpenCapturedInspectionDetail = { id -> nav.navigate(CapturedInspectionDetailRoute(id)) },
                    // A fresh History screen filtered to this code (not the History tab's last state).
                    onNavigateToEquipmentHistory = { code -> switchTab(HistoryRoute(equipmentCode = code), restore = false) },
                    onRegisterEquipment = { code -> nav.navigate(CheckpointFormRoute(code = code)) },
                    onReportHazard = { code -> nav.navigate(HazardReportRoute(checkpointCode = code)) },
                    onOpenHazards = { nav.navigate(HazardListRoute) },
                    onAdmin = { nav.navigate(AdminRoute) },
                    onSettings = { nav.navigate(SettingsRoute) },
                )
            }
            composable<InspectRoute> {
                FindEquipmentScreen(
                    container = container,
                    user = user,
                    onScan = { nav.navigate(ScanRoute) },
                    onInspectionReady = { nav.navigate(InspectionRoute(it)) },
                    onAddEquipment = { nav.navigate(CheckpointFormRoute()) },
                    onEditEquipment = { nav.navigate(CheckpointFormRoute(checkpointId = it)) },
                )
            }
            composable<ActionsRoute> {
                ActionsScreen(
                    container = container,
                    user = user,
                    onOpen = { nav.navigate(ActionDetailRoute(it)) },
                    onOpenHazards = { nav.navigate(HazardListRoute) },
                )
            }
            composable<HistoryRoute> { entry ->
                val route = entry.toRoute<HistoryRoute>()
                HistoryScreen(
                    container = container,
                    onOpen = ::openInspection,
                    onOpenCapturedInspections = { nav.navigate(CapturedInspectionsRoute) },
                    onOpenCapturedInspectionDetail = { id -> nav.navigate(CapturedInspectionDetailRoute(id)) },
                    initialEquipmentCode = route.equipmentCode,
                )
            }
            composable<CapturedInspectionsRoute> {
                CapturedInspectionsScreen(
                    container = container,
                    onBack = { nav.popBackStack() },
                    onOpenInspection = { id -> nav.navigate(CapturedInspectionDetailRoute(id)) },
                )
            }
            composable<CapturedInspectionDetailRoute> { entry ->
                val route = entry.toRoute<CapturedInspectionDetailRoute>()
                InspectionDetailsScreen(
                    container = container,
                    inspectionId = route.inspectionId,
                    onBack = { nav.popBackStack() },
                )
            }
            composable<ScanRoute> {
                ScanScreen(
                    container = container,
                    user = user,
                    onBack = { nav.popBackStack() },
                    onInspectionReady = { id -> nav.navigate(InspectionRoute(id)) { popUpTo<ScanRoute> { inclusive = true } } },
                    onNewCheckpoint = { code -> nav.navigate(CheckpointFormRoute(code = code)) { popUpTo<ScanRoute> { inclusive = true } } },
                )
            }
            composable<CheckpointFormRoute> { entry ->
                val route = entry.toRoute<CheckpointFormRoute>()
                Restricted(user, route, onBack = { nav.popBackStack() }) { CheckpointFormScreen(
                    container = container,
                    user = user,
                    scannedCode = route.code,
                    checkpointId = route.checkpointId.takeIf { it > 0 },
                    onBack = { nav.popBackStack() },
                    onSaved = { nav.popBackStack() },
                    onInspectionReady = { id -> nav.navigate(InspectionRoute(id)) { popUpTo<CheckpointFormRoute> { inclusive = true } } },
                ) }
            }
            composable<InspectionRoute> { entry ->
                val route = entry.toRoute<InspectionRoute>()
                InspectionScreen(
                    container = container,
                    inspectionId = route.inspectionId,
                    onBack = { nav.popBackStack() },
                    onTakePhoto = { itemId -> nav.navigate(PhotoCaptureRoute(route.inspectionId, itemId ?: -1L)) },
                    onCompleted = { nav.navigate(ReportRoute(route.inspectionId)) { popUpTo<InspectionRoute> { inclusive = true } } },
                    onDeleted = { nav.popBackStack() },
                )
            }
            composable<PhotoCaptureRoute> { entry ->
                val route = entry.toRoute<PhotoCaptureRoute>()
                PhotoCaptureScreen(
                    container = container,
                    inspectionId = route.inspectionId,
                    itemId = route.itemId.takeIf { it > 0 },
                    actionId = route.actionId.takeIf { it > 0 },
                    onDone = { nav.popBackStack() },
                )
            }
            composable<ReportRoute> { entry ->
                val route = entry.toRoute<ReportRoute>()
                ReportScreen(
                    container = container,
                    inspectionId = route.inspectionId,
                    onBack = { nav.popBackStack() },
                    onViewPdf = { nav.navigate(PdfViewerRoute(route.inspectionId)) },
                    onOpenAction = { nav.navigate(ActionDetailRoute(it)) },
                )
            }
            composable<PdfViewerRoute> { entry ->
                PdfViewerScreen(container = container, inspectionId = entry.toRoute<PdfViewerRoute>().inspectionId, onBack = { nav.popBackStack() })
            }
            composable<ActionDetailRoute> { entry ->
                ActionDetailScreen(
                    container = container,
                    user = user,
                    actionId = entry.toRoute<ActionDetailRoute>().actionId,
                    onBack = { nav.popBackStack() },
                    onOpenInspection = { nav.navigate(ReportRoute(it)) },
                    onAddAfterFixPhoto = { inspectionId, actionId -> nav.navigate(PhotoCaptureRoute(inspectionId, actionId = actionId)) },
                )
            }
            composable<SettingsRoute> {
                SettingsScreen(container = container, user = user, onBack = { nav.popBackStack() })
            }
            composable<AdminRoute> {
                Restricted(user, AdminRoute, onBack = { nav.popBackStack() }) { AdminScreen(
                    onBack = { nav.popBackStack() },
                    onUsers = { nav.navigate(UsersRoute) },
                    onLocations = { nav.navigate(LocationsRoute()) },
                    onChecklists = { nav.navigate(ChecklistEditorRoute) },
                    onSync = { nav.navigate(SyncRoute) },
                    onEquipment = { switchTab(InspectRoute) },
                    onSqlDatabase = { nav.navigate(SqlDatabaseRoute) },
                    onBranding = { nav.navigate(ReportBrandingRoute) },
                ) }
            }
            composable<UsersRoute> {
                Restricted(user, UsersRoute, onBack = { nav.popBackStack() }) { UsersScreen(container = container, admin = user, onBack = { nav.popBackStack() }) }
            }
            composable<LocationsRoute> { entry ->
                val route = entry.toRoute<LocationsRoute>()
                val level = LocationLevel.entries[route.level.coerceIn(0, LocationLevel.entries.lastIndex)]
                Restricted(user, route, onBack = { nav.popBackStack() }) { LocationsScreen(
                    container = container,
                    level = level,
                    parentId = route.parentId,
                    title = route.title,
                    onBack = { nav.popBackStack() },
                    onOpenChild = { childLevel, nodeId, nodeName -> nav.navigate(LocationsRoute(childLevel.ordinal, nodeId, nodeName)) },
                ) }
            }
            composable<ChecklistEditorRoute> {
                Restricted(user, ChecklistEditorRoute, onBack = { nav.popBackStack() }) { ChecklistEditorScreen(container = container, onBack = { nav.popBackStack() }) }
            }
            composable<SyncRoute> {
                Restricted(user, SyncRoute, onBack = { nav.popBackStack() }) { SyncScreen(container = container, onBack = { nav.popBackStack() }) }
            }
            composable<SqlDatabaseRoute> {
                Restricted(user, SqlDatabaseRoute, onBack = { nav.popBackStack() }) { SqlDatabaseScreen(container = container, onBack = { nav.popBackStack() }) }
            }
            composable<ReportBrandingRoute> {
                Restricted(user, ReportBrandingRoute, onBack = { nav.popBackStack() }) { ReportBrandingScreen(container = container, onBack = { nav.popBackStack() }) }
            }
            composable<HazardReportRoute> { entry ->
                HazardReportScreen(
                    container = container,
                    user = user,
                    checkpointCode = entry.toRoute<HazardReportRoute>().checkpointCode,
                    onBack = { nav.popBackStack() },
                    onReported = { id -> nav.navigate(HazardDetailRoute(id)) { popUpTo<HazardReportRoute> { inclusive = true } } },
                )
            }
            composable<HazardListRoute> {
                HazardListScreen(
                    container = container,
                    user = user,
                    onBack = { nav.popBackStack() },
                    onOpen = { nav.navigate(HazardDetailRoute(it)) },
                    onReport = { nav.navigate(HazardReportRoute()) },
                )
            }
            composable<HazardDetailRoute> { entry ->
                HazardDetailScreen(container = container, user = user, hazardId = entry.toRoute<HazardDetailRoute>().hazardId, onBack = { nav.popBackStack() })
            }
        }
    }
}

/** Shows [content] only if [user]'s role may open [route] (see [RouteAccess]); otherwise says so. */
@Composable
private fun Restricted(user: UserEntity, route: Any, onBack: () -> Unit, content: @Composable () -> Unit) {
    if (RouteAccess.allows(user.role, route)) {
        content()
    } else {
        Column(
            Modifier.fillMaxSize().safeDrawingPadding().padding(24.dp).testTag("not-allowed"),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("Not available for your role", style = MaterialTheme.typography.titleLarge)
            Text(
                "You are signed in as ${user.role.label}, and this screen is not part of that role. Ask an admin if you need it.",
                style = MaterialTheme.typography.bodyMedium,
            )
            Button(onClick = onBack) { Text("Back") }
        }
    }
}
