package com.safestitch.app.ui.hazard

import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.UseCase
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.safestitch.app.AppContainer
import com.safestitch.app.data.db.HazardReportEntity
import com.safestitch.app.data.db.UserEntity
import com.safestitch.app.domain.FindingDefaults
import com.safestitch.app.domain.HazardCategory
import com.safestitch.app.domain.HazardStatus
import com.safestitch.app.domain.Priority
import com.safestitch.app.domain.QrPayload
import com.safestitch.app.ui.camera.CameraPreview
import com.safestitch.app.ui.components.BackButton
import com.safestitch.app.ui.components.CameraPermissionGate
import com.safestitch.app.ui.components.DueDateButton
import com.safestitch.app.ui.components.LocationSelection
import com.safestitch.app.ui.components.LocationSelector
import com.safestitch.app.ui.components.PhotoThumbnail
import com.safestitch.app.ui.components.PrioritySelector
import com.safestitch.app.ui.components.SelectField
import com.safestitch.app.ui.components.SelectOption
import com.safestitch.app.ui.components.StatusChip
import com.safestitch.app.ui.components.formatDate
import com.safestitch.app.ui.components.formatDateTime
import com.safestitch.app.ui.components.priorityColor
import com.safestitch.app.ui.theme.LocalStatusColors
import com.safestitch.app.util.ImageUtils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

// =============================================================================================
//  Report a hazard (anyone)
// =============================================================================================

/**
 * A worker reports a danger in under a minute: photo, what is wrong, where, how urgent. It becomes a tracked task
 * (unlike a chat message): the safety team assigns it, someone fixes it with proof and an admin checks it.
 * [checkpointCode] pre-selects the equipment when the report starts from a scanned QR label.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HazardReportScreen(container: AppContainer, user: UserEntity, checkpointCode: String, onBack: () -> Unit, onReported: (Long) -> Unit) {
    val checkpoints by remember { container.repository.observeCheckpoints() }.collectAsStateWithLifecycle(emptyList())
    val paths by remember { container.catalog.observeAreaPaths() }.collectAsStateWithLifecycle(emptyList())
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }

    var photo by rememberSaveable { mutableStateOf<String?>(null) }
    var category by rememberSaveable { mutableStateOf<HazardCategory?>(null) }
    var urgency by rememberSaveable { mutableStateOf(Priority.MEDIUM) }
    var description by rememberSaveable { mutableStateOf("") }
    var checkpointId by rememberSaveable { mutableStateOf<Long?>(null) }
    var selection by remember { mutableStateOf(LocationSelection()) }
    var spot by rememberSaveable { mutableStateOf("") }
    var anonymous by rememberSaveable { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    // Started from a scanned label: pre-select that equipment and its area.
    LaunchedEffect(checkpointCode, checkpoints) {
        if (checkpointId == null && checkpointCode.isNotBlank()) {
            val code = QrPayload.parseCheckpointCode(checkpointCode)
            checkpoints.firstOrNull { it.code == code }?.let { cp ->
                checkpointId = cp.id
                selection = LocationSelection.of(paths.firstOrNull { it.areaId == cp.areaId })
            }
        }
    }
    val equipment = checkpoints.firstOrNull { it.id == checkpointId }

    Scaffold(
        topBar = { TopAppBar(title = { Text("Report a hazard") }, navigationIcon = { BackButton(onBack) }) },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(
            Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()).imePadding().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(
                "Saw something dangerous? Take a photo and say where it is. The safety team must act on it, and you can follow it in My reports.",
                style = MaterialTheme.typography.bodyMedium,
            )
            SectionLabel("1. Photo")
            PhotoCaptureBox(
                container = container,
                fileName = photo,
                onCaptured = { photo = it },
                onRetake = { photo?.let { container.photoStorage.file(it).delete() }; photo = null },
                onError = { scope.launch { snackbar.showSnackbar(it) } },
                tag = "hazard-photo",
            )

            SectionLabel("2. What is wrong?")
            Column {
                HazardCategory.entries.forEach { option ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .selectable(category == option, onClick = { category = option; urgency = option.urgency })
                            .testTag("hazard-cat-${option.name}")
                            .padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = category == option, onClick = null)
                        Text(option.label, modifier = Modifier.padding(start = 8.dp))
                    }
                }
            }
            OutlinedTextField(
                value = description,
                onValueChange = { description = it.take(500) },
                label = { Text("What did you see? (optional with a photo)") },
                minLines = 2,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                modifier = Modifier.fillMaxWidth().testTag("hazard-description"),
            )

            SectionLabel("3. Where is it?")
            SelectField(
                label = "Equipment (if it is about one)",
                selectedLabel = equipment?.let { "${it.name} (${it.code})" } ?: "None",
                options = listOf(SelectOption<Long?>(null, "None")) + checkpoints.map { SelectOption<Long?>(it.id, "${it.name} (${it.code})") },
                onSelect = { id ->
                    checkpointId = id
                    val cp = checkpoints.firstOrNull { it.id == id }
                    if (cp?.areaId != null) selection = LocationSelection.of(paths.firstOrNull { it.areaId == cp.areaId })
                },
                testTag = "hazard-equipment",
            )
            LocationSelector(paths = paths, selection = selection, onChange = { selection = it }, noneLabel = "Not set", tagPrefix = "hazard-loc")
            OutlinedTextField(
                value = spot,
                onValueChange = { spot = it.take(120) },
                label = { Text("Exact spot (e.g. near line 5, stair B)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().testTag("hazard-spot"),
            )

            SectionLabel("4. How urgent?")
            PrioritySelector(selected = urgency, onSelect = { urgency = it }, tagPrefix = "hazard-urgency")

            Row(
                Modifier.fillMaxWidth().selectable(anonymous, onClick = { anonymous = !anonymous }).testTag("hazard-anonymous"),
                verticalAlignment = Alignment.Top,
            ) {
                Checkbox(checked = anonymous, onCheckedChange = null, modifier = Modifier.padding(top = 2.dp))
                Column(Modifier.padding(start = 8.dp)) {
                    Text("Report anonymously", style = MaterialTheme.typography.bodyLarge)
                    Text(
                        "Your name is not saved with the report, so nobody can see who sent it. You won't be able to follow it in My reports.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("hazard-error")) }
            Button(
                onClick = {
                    val chosen = category
                    if (chosen == null) {
                        error = "Choose what is wrong."
                        return@Button
                    }
                    val path = paths.firstOrNull { it.areaId == selection.areaId }
                    val where = listOfNotNull(
                        equipment?.let { "${it.name} (${it.code})" },
                        path?.label,
                        spot.trim().ifBlank { null },
                    ).joinToString(" · ")
                    busy = true
                    error = null
                    scope.launch {
                        try {
                            val id = container.hazards.report(
                                user = user,
                                category = chosen,
                                description = description,
                                urgency = urgency,
                                photoFileName = photo,
                                checkpointId = checkpointId,
                                areaId = selection.areaId,
                                locationText = where,
                                anonymous = anonymous,
                            )
                            onReported(id)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            error = e.message ?: "Could not send the report."
                        } finally {
                            busy = false
                        }
                    }
                },
                enabled = !busy,
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                modifier = Modifier.fillMaxWidth().testTag("hazard-send"),
            ) { Text("Send report") }
        }
    }
}

// =============================================================================================
//  Hazard reports list
// =============================================================================================

private enum class HazardFilter(val label: String, val safetyTeamOnly: Boolean) {
    TO_ASSIGN("To assign", true),
    OPEN("Open", true),
    ASSIGNED_TO_ME("Assigned to me", false),
    MINE("My reports", false),
    WAITING_CHECK("Waiting for check", true),
    CLOSED("Closed", true),
    ;

    fun matches(r: HazardReportEntity, user: UserEntity): Boolean = when (this) {
        TO_ASSIGN -> r.status == HazardStatus.REPORTED
        OPEN -> r.status.isOpen
        ASSIGNED_TO_ME -> r.responsibleUserId == user.id && r.status.isOpen
        MINE -> r.reporterUserId == user.id
        WAITING_CHECK -> r.status == HazardStatus.FIXED
        CLOSED -> !r.status.isOpen
    }
}

/** Everyone sees their own reports and the hazards they must fix; admins and inspectors see and manage all of them. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HazardListScreen(container: AppContainer, user: UserEntity, onBack: () -> Unit, onOpen: (Long) -> Unit, onReport: () -> Unit) {
    val all by remember { container.hazards.observeAll() }.collectAsStateWithLifecycle(null)
    val filters = HazardFilter.entries.filter { user.role.canTriageHazards || !it.safetyTeamOnly }
    var filter by rememberSaveable { mutableStateOf<HazardFilter?>(null) }
    val reports = all.orEmpty()
    val active = filter ?: when {
        user.role.canTriageHazards && reports.any { it.status == HazardStatus.REPORTED } -> HazardFilter.TO_ASSIGN
        user.role.canTriageHazards -> HazardFilter.OPEN
        reports.any { HazardFilter.ASSIGNED_TO_ME.matches(it, user) } -> HazardFilter.ASSIGNED_TO_ME
        else -> HazardFilter.MINE
    }
    val now = System.currentTimeMillis()
    val shown = reports.filter { active.matches(it, user) }

    Scaffold(
        topBar = { TopAppBar(title = { Text("Hazard reports") }, navigationIcon = { BackButton(onBack) }) },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = onReport,
                containerColor = MaterialTheme.colorScheme.errorContainer,
                text = { Text("Report a hazard") },
                icon = {},
                modifier = Modifier.testTag("hazards-report"),
            )
        },
    ) { padding ->
        LazyColumn(
            Modifier.fillMaxSize().testTag("hazards-list"),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = padding.calculateTopPadding() + 8.dp, bottom = 96.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(filters) { f ->
                        FilterChip(
                            selected = active == f,
                            onClick = { filter = f },
                            label = { Text("${f.label} (${reports.count { f.matches(it, user) }})") },
                            modifier = Modifier.testTag("hazard-filter-${f.name}"),
                        )
                    }
                }
            }
            if (all != null && shown.isEmpty()) {
                item {
                    Card(Modifier.fillMaxWidth()) {
                        Text(
                            when (active) {
                                HazardFilter.MINE -> "You haven't reported anything yet. Tap \"Report a hazard\" when you see a danger."
                                HazardFilter.ASSIGNED_TO_ME -> "Nothing to fix for you right now."
                                else -> "No hazard reports here."
                            },
                            modifier = Modifier.padding(20.dp).testTag("hazards-empty"),
                        )
                    }
                }
            }
            items(shown, key = { it.id }) { r -> HazardCard(container, r, now, onClick = { onOpen(r.id) }) }
        }
    }
}

@Composable
private fun HazardCard(container: AppContainer, r: HazardReportEntity, now: Long, onClick: () -> Unit) {
    Card(onClick = onClick, modifier = Modifier.fillMaxWidth().testTag("hazard-${r.id}")) {
        Row(Modifier.padding(14.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            r.photoFileName?.let { PhotoThumbnail(container.photoStorage.file(it), onClick = onClick) }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    StatusChip(r.urgency.label, priorityColor(r.urgency))
                    StatusChip(shortStatus(r.status), hazardStatusColor(r.status))
                    if (isOverdue(r, now)) StatusChip("Overdue", LocalStatusColors.current.fail)
                }
                Text(r.category.label, style = MaterialTheme.typography.titleSmall)
                if (r.locationText.isNotBlank()) Text(r.locationText, style = MaterialTheme.typography.bodySmall)
                Text(
                    "Reported by ${r.reporterName} · ${formatDateTime(r.reportedAt)}" +
                        (r.responsibleName?.let { "\nResponsible: $it" + (r.dueAt?.let { d -> " · due ${formatDate(d)}" } ?: "") } ?: ""),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

// =============================================================================================
//  Hazard detail: assign, fix, verify
// =============================================================================================

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HazardDetailScreen(container: AppContainer, user: UserEntity, hazardId: Long, onBack: () -> Unit) {
    val report by remember(hazardId) { container.hazards.observe(hazardId) }.collectAsStateWithLifecycle(null)
    val events by remember(hazardId) { container.hazards.observeEvents(hazardId) }.collectAsStateWithLifecycle(emptyList())
    val users by remember { container.auth.observeUsers() }.collectAsStateWithLifecycle(emptyList())
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    var busy by remember { mutableStateOf(false) }
    var closing by remember { mutableStateOf(false) }
    var sendingBack by remember { mutableStateOf(false) }

    fun run(done: String, action: suspend () -> Boolean) {
        if (busy) return
        busy = true
        scope.launch {
            val message = try {
                if (action()) done else "This report changed meanwhile. Check its status."
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                e.message ?: "Something went wrong."
            }
            busy = false
            snackbar.showSnackbar(message)
        }
    }

    Scaffold(
        topBar = { TopAppBar(title = { Text("Hazard H$hazardId") }, navigationIcon = { BackButton(onBack) }) },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        val r = report ?: return@Scaffold
        val now = System.currentTimeMillis()
        Column(
            Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()).imePadding().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                StatusChip(r.urgency.label, priorityColor(r.urgency))
                StatusChip(shortStatus(r.status), hazardStatusColor(r.status), Modifier.testTag("hazard-status"))
                if (isOverdue(r, now)) StatusChip("Overdue", LocalStatusColors.current.fail)
            }
            Text(r.category.label, style = MaterialTheme.typography.titleLarge)
            Text(r.status.label, style = MaterialTheme.typography.bodyMedium, color = hazardStatusColor(r.status))
            r.photoFileName?.let { LargePhoto(container.photoStorage.file(it)) }
            if (r.description.isNotBlank()) Text(r.description, style = MaterialTheme.typography.bodyLarge)
            InfoLine("Where", r.locationText.ifBlank { "—" })
            InfoLine("Reported", "${r.reporterName} · ${formatDateTime(r.reportedAt)}")
            r.responsibleName?.let { InfoLine("Responsible", it + (r.dueAt?.let { d -> " · due ${formatDate(d)}" } ?: "")) }
            r.fixNote?.let { InfoLine("Fix", it) }
            r.fixPhotoFileName?.let { Text("After-fix photo", style = MaterialTheme.typography.labelLarge); LargePhoto(container.photoStorage.file(it)) }
            r.closeNote?.takeIf { it.isNotBlank() }?.let {
                InfoLine(if (r.status == HazardStatus.DISMISSED) "Closed because" else "Admin's note", it)
            }
            HorizontalDivider()

            // --- what this person can do now ---------------------------------------------------------
            val triage = user.role.canTriageHazards
            val mayWork = container.hazards.mayWorkOn(user, r)
            if (triage && (r.status == HazardStatus.REPORTED || r.status == HazardStatus.ASSIGNED)) {
                AssignSection(r, users.filter { it.active }, busy) { person, priority, due ->
                    run("Assigned to ${person.displayName}.") { container.hazards.assign(user, r.id, person, priority, due) }
                }
            }
            if (mayWork && r.status == HazardStatus.ASSIGNED) {
                Button(onClick = { run("Work started.") { container.hazards.start(user, r.id) } }, enabled = !busy, modifier = Modifier.fillMaxWidth().testTag("hazard-start")) {
                    Text("Start work")
                }
            }
            if (mayWork && (r.status == HazardStatus.ASSIGNED || r.status == HazardStatus.IN_PROGRESS)) {
                FixSection(container, busy, onError = { scope.launch { snackbar.showSnackbar(it) } }) { note, fixPhoto ->
                    run("Marked as fixed. An admin will check it.") { container.hazards.markFixed(user, r.id, note, fixPhoto) }
                }
            }
            if (user.role.canVerifyActions && r.status == HazardStatus.FIXED) {
                Button(onClick = { run("Verified and closed.") { container.hazards.verify(user, r.id) } }, enabled = !busy, modifier = Modifier.fillMaxWidth().testTag("hazard-verify")) {
                    Text("Verify & close")
                }
                OutlinedButton(onClick = { sendingBack = true }, enabled = !busy, modifier = Modifier.fillMaxWidth().testTag("hazard-send-back")) { Text("Not fixed: send back") }
            }
            if (triage && r.status.isOpen && r.status != HazardStatus.FIXED) {
                TextButton(onClick = { closing = true }, modifier = Modifier.testTag("hazard-dismiss")) { Text("Not a hazard – close it") }
            }
            val waiting = when {
                r.status == HazardStatus.REPORTED && !triage -> "Waiting for the safety team to make someone responsible."
                r.status == HazardStatus.FIXED && !user.role.canVerifyActions -> "Fixed. Waiting for an admin to check it."
                (r.status == HazardStatus.ASSIGNED || r.status == HazardStatus.IN_PROGRESS) && !mayWork -> "${r.responsibleName ?: "Someone"} is responsible for fixing this."
                else -> null
            }
            waiting?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.testTag("hazard-waiting")) }

            HorizontalDivider()
            Text("History", style = MaterialTheme.typography.titleSmall)
            events.forEach { e ->
                Text(
                    "${formatDateTime(e.at)} · ${e.byName}: ${e.fromStatus?.let { shortStatus(it) + " → " } ?: ""}${shortStatus(e.toStatus)}" +
                        if (e.note.isNotBlank()) "\n${e.note}" else "",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }

    if (closing) {
        ReasonDialog("Close as not a hazard", "Why is this not a hazard?", "hazard-dismiss-reason", onDismiss = { closing = false }) { reason ->
            closing = false
            run("Closed.") { container.hazards.dismiss(user, hazardId, reason) }
        }
    }
    if (sendingBack) {
        ReasonDialog("Send back", "What still needs to be done?", "hazard-send-back-reason", onDismiss = { sendingBack = false }) { reason ->
            sendingBack = false
            run("Sent back to ${report?.responsibleName ?: "the responsible person"}.") { container.hazards.sendBack(user, hazardId, reason) }
        }
    }
}

@Composable
private fun AssignSection(r: HazardReportEntity, people: List<UserEntity>, busy: Boolean, onAssign: (UserEntity, Priority, Long) -> Unit) {
    var person by remember(r.id) { mutableStateOf(people.firstOrNull { it.id == r.responsibleUserId }) }
    var priority by remember(r.id) { mutableStateOf(r.urgency) }
    var due by remember(r.id) { mutableStateOf(r.dueAt ?: FindingDefaults.dueAt(r.urgency, System.currentTimeMillis())) }
    Text(if (r.status == HazardStatus.REPORTED) "Make someone responsible" else "Change who is responsible", style = MaterialTheme.typography.titleSmall)
    SelectField(
        label = "Responsible for the fix",
        selectedLabel = person?.let { "${it.displayName} (${it.role.label})" } ?: "Choose…",
        options = people.map { SelectOption(it, "${it.displayName} (${it.role.label})") },
        onSelect = { person = it },
        testTag = "hazard-assign-person",
    )
    PrioritySelector(selected = priority, onSelect = { priority = it; due = FindingDefaults.dueAt(it, System.currentTimeMillis()) }, tagPrefix = "hazard-assign-priority")
    DueDateButton(dueAt = due, onPick = { due = it }, testTag = "hazard-assign-due")
    Button(
        onClick = { person?.let { onAssign(it, priority, due) } },
        enabled = !busy && person != null,
        modifier = Modifier.fillMaxWidth().testTag("hazard-assign"),
    ) { Text("Assign") }
}

@Composable
private fun FixSection(container: AppContainer, busy: Boolean, onError: (String) -> Unit, onFixed: (String, String?) -> Unit) {
    var note by rememberSaveable { mutableStateOf("") }
    var fixPhoto by rememberSaveable { mutableStateOf<String?>(null) }
    Text("Report the fix", style = MaterialTheme.typography.titleSmall)
    OutlinedTextField(
        value = note,
        onValueChange = { note = it.take(500) },
        label = { Text("What was done to fix it?") },
        minLines = 2,
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
        modifier = Modifier.fillMaxWidth().testTag("hazard-fix-note"),
    )
    Text("After-fix photo (recommended)", style = MaterialTheme.typography.labelLarge)
    PhotoCaptureBox(
        container = container,
        fileName = fixPhoto,
        onCaptured = { fixPhoto = it },
        onRetake = { fixPhoto?.let { container.photoStorage.file(it).delete() }; fixPhoto = null },
        onError = onError,
        tag = "hazard-fix-photo",
    )
    Button(
        onClick = { onFixed(note, fixPhoto) },
        enabled = !busy && note.isNotBlank(),
        modifier = Modifier.fillMaxWidth().testTag("hazard-mark-fixed"),
    ) { Text("Mark as fixed") }
}

// =============================================================================================
//  Small building blocks
// =============================================================================================

/** In-app camera with a shutter button; the photo is shrunk for storage. Shows the photo with "Retake" once taken. */
@Composable
private fun PhotoCaptureBox(
    container: AppContainer,
    fileName: String?,
    onCaptured: (String) -> Unit,
    onRetake: () -> Unit,
    onError: (String) -> Unit,
    tag: String,
) {
    if (fileName != null) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            LargePhoto(container.photoStorage.file(fileName))
            OutlinedButton(onClick = onRetake, modifier = Modifier.testTag("$tag-retake")) { Text("Retake photo") }
        }
        return
    }
    val context = LocalContext.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    var capturing by remember { mutableStateOf(false) }
    val imageCapture = remember { ImageCapture.Builder().setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY).setJpegQuality(85).build() }
    val useCases = remember { listOf<UseCase>(imageCapture) }
    CameraPermissionGate(explanation = "Allow the camera to take a photo of the danger.", modifier = Modifier.fillMaxWidth()) {
        Box(Modifier.fillMaxWidth().aspectRatio(4f / 3f).clip(RoundedCornerShape(12.dp)).testTag(tag)) {
            CameraPreview(
                useCases = useCases,
                modifier = Modifier.fillMaxSize(),
                isCapturing = capturing,
                onCaptureClick = {
                    if (capturing) return@CameraPreview
                    capturing = true
                    val file = container.photoStorage.newPhotoFile()
                    view.display?.let { imageCapture.targetRotation = it.rotation }
                    imageCapture.takePicture(
                        ImageCapture.OutputFileOptions.Builder(file).build(),
                        ContextCompat.getMainExecutor(context),
                        object : ImageCapture.OnImageSavedCallback {
                            override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                                scope.launch {
                                    withContext(Dispatchers.IO) { ImageUtils.compressForStorage(file) }
                                    capturing = false
                                    onCaptured(file.name)
                                }
                            }

                            override fun onError(exception: ImageCaptureException) {
                                capturing = false
                                file.delete()
                                onError("Could not take the photo: ${exception.message}")
                            }
                        },
                    )
                },
                onError = { onError("Camera unavailable: ${it.message}") },
            )
        }
    }
}

@Composable
private fun LargePhoto(file: File) {
    val bitmap by produceState<ImageBitmap?>(initialValue = null, file) {
        value = withContext(Dispatchers.IO) { ImageUtils.decodeSampled(file, 1200)?.asImageBitmap() }
    }
    bitmap?.let {
        Image(
            it,
            contentDescription = "Photo",
            contentScale = ContentScale.Fit,
            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)),
        )
    }
}

@Composable
private fun ReasonDialog(title: String, label: String, tag: String, onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    var text by rememberSaveable { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it.take(300) },
                label = { Text(label) },
                minLines = 2,
                modifier = Modifier.fillMaxWidth().testTag(tag),
            )
        },
        confirmButton = { TextButton(onClick = { onConfirm(text) }, enabled = text.isNotBlank()) { Text("OK") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun SectionLabel(text: String) = Text(text, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)

@Composable
private fun InfoLine(label: String, value: String) {
    Column {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyMedium)
    }
}

private fun shortStatus(status: HazardStatus): String = when (status) {
    HazardStatus.REPORTED -> "Reported"
    HazardStatus.ASSIGNED -> "Assigned"
    HazardStatus.IN_PROGRESS -> "Being fixed"
    HazardStatus.FIXED -> "Fixed – check"
    HazardStatus.VERIFIED -> "Verified"
    HazardStatus.DISMISSED -> "Not a hazard"
}

private fun isOverdue(r: HazardReportEntity, now: Long): Boolean =
    r.dueAt != null && r.dueAt < now && r.status.isOpen && r.status != HazardStatus.FIXED

@Composable
fun hazardStatusColor(status: HazardStatus): Color = when (status) {
    HazardStatus.REPORTED -> LocalStatusColors.current.fail
    HazardStatus.ASSIGNED, HazardStatus.FIXED -> LocalStatusColors.current.draft
    HazardStatus.IN_PROGRESS -> MaterialTheme.colorScheme.primary
    HazardStatus.VERIFIED -> LocalStatusColors.current.pass
    HazardStatus.DISMISSED -> LocalStatusColors.current.neutral
}
