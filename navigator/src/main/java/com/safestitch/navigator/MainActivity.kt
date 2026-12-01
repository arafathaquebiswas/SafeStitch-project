package com.safestitch.navigator

import android.Manifest
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment as UiAlignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.net.toUri
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            MaterialTheme(colorScheme = lightColorScheme(
                primary = forest, onPrimary = Color.White, secondary = Color(0xff53655d),
                primaryContainer = Color(0xffd5ecdf), background = Color(0xfff7f9f5),
                surface = Color(0xfff7f9f5), outline = Color(0xff7a8b82),
            )) { NavigatorApp() }
        }
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun NavigatorApp(model: NavigatorModel = viewModel()) {
    val context = LocalContext.current
    var pending by rememberSaveable { mutableStateOf<String?>(null) }
    var displayName by rememberSaveable { mutableStateOf("") }
    var isPdf by rememberSaveable { mutableStateOf(false) }
    var ready by rememberSaveable { mutableStateOf(false) }
    val desk = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val base = result.data?.getStringExtra("origin")
        val revision = result.data?.getStringExtra("revision")
        if (result.resultCode == android.app.Activity.RESULT_OK && base != null && revision != null) {
            model.download(base, revision)
        }
    }
    fun openDesk(base: String? = null, asset: String? = null) {
        desk.launch(Intent(context, CampusDeskActivity::class.java).putExtra("origin",base).putExtra("asset",asset))
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) { ready = false; pending = uri.toString() }
    }
    LaunchedEffect(pending) {
        val uri = pending?.let(Uri::parse) ?: return@LaunchedEffect
        val result = withContext(Dispatchers.IO) {
            runCatching {
                val resolver = context.contentResolver
                val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                    if (it.moveToFirst()) it.getString(0) else null
                } ?: "Floor plan"
                name to (resolver.getType(uri) == "application/pdf" || name.endsWith(".pdf", true))
            }
        }
        result.onSuccess { (name, pdf) ->
            displayName = name.substringBeforeLast('.').take(80)
            isPdf = pdf
            ready = true
        }.onFailure { model.message = "Could not open that document. Choose it again."; pending = null }
    }
    val importFile = { picker.launch(arrayOf("image/*", "application/pdf")) }
    Scaffold(modifier = Modifier.semantics { testTagsAsResourceId = true }) { padding ->
        Column(Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = UiAlignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Campus Navigator", Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Button(onClick = importFile, enabled = model.atlas != null && !model.busy, modifier = Modifier.testTag("import-plan")) { Text("Import plan") }
            }
            if (model.busy) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            OutlinedButton(onClick = { openDesk() }, enabled = !model.busy) { Text("Campus safety and approved maps") }
            val atlas = model.atlas
            val bitmap = model.bitmap
            if (atlas != null && bitmap != null) {
                val buildings = atlas.buildings
                val building = atlas.active.buildingLabel
                val floorsHere = atlas.floorsIn(building)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Choice("Building", building, buildings, { i ->
                        val first = atlas.floorsIn(buildings[i]).firstOrNull()
                        if (!model.busy && first != null && buildings[i] != building) model.select(first.id)
                    }, Modifier.weight(1f).testTag("building-choice"))
                    Choice("Floor", atlas.active.floorLabel, floorsHere.map { it.floorLabel }, { i ->
                        if (!model.busy) model.select(floorsHere[i].id)
                    }, Modifier.weight(1f).testTag("floor-choice"))
                }
                key(atlas.selected) { FloorWorkspace(atlas.active, bitmap, model) { asset -> openDesk(atlas.active.serviceOrigin, asset) } }
            } else if (!model.busy) {
                Text("The floor plans could not be loaded.")
                OutlinedButton(onClick = model::reload) { Text("Retry") }
            }
        }
    }
    if (ready && pending != null) {
        // Suggest the building of the floor on screen when it is one of this phone's own plans.
        val building = model.atlas?.active?.takeIf { it.publicationKey == null }?.building.orEmpty()
        ImportDialog(isPdf, displayName, building, model.busy, { pending = null; ready = false }) { name, place, page ->
            val title = if (isPdf && name == displayName) name + " · p. " + page else name
            model.import(checkNotNull(pending).toUri(), title, place, page, isPdf) { pending = null; ready = false }
        }
    }
    model.message?.let { message ->
        AlertDialog(onDismissRequest = { model.message = null }, title = { Text("Campus Navigator") }, text = { Text(message) },
            confirmButton = { TextButton(onClick = { model.message = null }) { Text("Close") } })
    }
}

@Composable
private fun FloorWorkspace(floor: FloorPlan, image: Bitmap, model: NavigatorModel, openAsset: (String) -> Unit) {
    val context = LocalContext.current
    val official = floor.publicationKey != null
    var editing by rememberSaveable { mutableStateOf(!official && floor.places.isEmpty()) }
    var linking by rememberSaveable { mutableStateOf(false) }
    var firstLink by rememberSaveable { mutableStateOf<Int?>(null) }
    var editPlace by remember { mutableStateOf<Place?>(null) }
    var selected by rememberSaveable { mutableStateOf<Int?>(null) }
    val landmarks = floor.landmarks
    var fromId by rememberSaveable { mutableStateOf<Int?>(null) }
    var toId by rememberSaveable { mutableStateOf<Int?>(null) }
    // Destinations include fire exits, assembly points and shelters, not only landmarks.
    val destinations = landmarks + floor.safetyDestinations
    val from = landmarks.find { it.id == fromId } ?: landmarks.firstOrNull()
    val to = destinations.find { it.id == toId } ?: landmarks.lastOrNull()
    val route = remember(floor, from, to) { floor.routeTo(from?.id, to?.id) }
    val nearestExit = remember(floor, from) { floor.nearestSafety(from?.id) }
    var aligning by rememberSaveable { mutableStateOf(false) }
    var gps by rememberSaveable { mutableStateOf(false) }
    var fix by remember { mutableStateOf<PhoneFix?>(null) }
    var gpsStatus by remember { mutableStateOf("Waiting for a fresh location") }
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(gps) { while (gps) { now = SystemClock.elapsedRealtime(); delay(1000) } }
    val fresh = fix?.takeIf { it.fresh(maxOf(now, SystemClock.elapsedRealtime())) && gps }
    DeviceLocation(gps, { fix = it }, { gpsStatus = it })
    var anchored by remember(floor.alignment) { mutableStateOf<PlanPoint?>(null) }
    var anchorName by remember { mutableStateOf("") }
    var anchorTime by remember { mutableStateOf("") }
    var walking by remember { mutableStateOf(false) }
    var stepLength by rememberSaveable { mutableStateOf("0.72") }
    var stepCount by remember { mutableIntStateOf(0) }
    var walkStatus by remember { mutableStateOf("") }
    var needsAnchor by remember { mutableStateOf(false) }
    val gpsPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        gps = context.canLocate()
        if (!gps) model.message = "Location access is off. You can still choose a known landmark on the floor plan."
    }
    val motionPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        // Without the permission the walk still runs: steps are counted from the accelerometer instead.
        walking = anchored != null && !needsAnchor
        if (!granted) walkStatus = "Counting steps with the motion sensor because physical activity access is off."
    }
    // A screen time-out pauses the app and would stop the walk or live location halfway, so keep it on meanwhile.
    val view = LocalView.current
    DisposableEffect(view, gps, walking) {
        view.keepScreenOn = gps || walking
        onDispose { view.keepScreenOn = false }
    }
    WalkingSensors(walking, floor.alignment, { bearing ->
        val p = anchored
        val calibration = floor.alignment
        if (walking && p != null && calibration != null) {
            val stepped = calibration.step(p, bearing, stepLength.toDoubleOrNull() ?: 0.72)
            val next = floor.matchStep(p, stepped, CORRIDOR_MATCH_METRES * calibration.pixelsPerMetre)
            if (floor.contains(next)) {
                anchored = next
                stepCount++
                anchorTime = timeNow()
            } else {
                walking = false
                needsAnchor = true
                walkStatus = "Estimate moved outside the drawing. Confirm your location at a landmark."
            }
        }
    }, { reason ->
        if (walking) {
            walking = false
            needsAnchor = true
            walkStatus = reason
        }
    })
    val projected = fresh?.let { floor.alignment?.project(it.coordinates) }
    val mapScale = floor.alignment?.pixelsPerMetre
    val preciseEnough = mapScale != null && fresh != null &&
        fresh.accuracy <= minOf(25.0, minOf(floor.width, floor.height) / (2 * mapScale))
    val position = if (gps) projected?.takeIf { preciseEnough } else anchored
    val uncertainty = if (gps && fresh != null) floor.alignment?.let { fresh.accuracy * it.pixelsPerMetre } else null
    // Emergency mode: the way from where the person is now to the nearest fire exit.
    var emergency by rememberSaveable { mutableStateOf(false) }
    // With a live position the route always starts where the person is, so a missed turn simply gives a
    // new way from there, the way a car navigator reroutes.
    val liveRoute = remember(floor, position, emergency, to) {
        when {
            position == null -> emptyList()
            emergency -> floor.nearestSafetyFrom(position)
            else -> floor.routeFrom(position, to?.id)
        }
    }
    val liveExitRoute = if (emergency) liveRoute else emptyList()
    val shownRoute = when {
        liveRoute.isNotEmpty() -> liveRoute
        emergency && nearestExit != null -> floor.routeTo(from?.id, nearestExit.id)
        else -> route
    }
    var compass by remember { mutableStateOf<Double?>(null) }
    DeviceHeading(gps || anchored != null, floor.alignment) { compass = it }
    val headingOnMap = compass?.let { c -> floor.alignment?.let { Math.toDegrees(it.northAngle) + c } }
    var lastWay by remember(floor) { mutableStateOf<List<Int>>(emptyList()) }
    var reroutedAt by remember { mutableLongStateOf(0L) }
    val way = shownRoute.map { it.id }.filter { it != YOUR_POSITION_ID }
    LaunchedEffect(way) {
        // Passing waypoints only drops them from the front. Any other change of the way to the same
        // destination means the person left the route and a new way was chosen.
        val before = lastWay
        if (position != null && before.isNotEmpty() && way.isNotEmpty() && way.last() == before.last() &&
            (0..before.size).none { before.drop(it) == way }) reroutedAt = SystemClock.elapsedRealtime()
        lastWay = way
    }
    val rerouted = reroutedAt > 0 && SystemClock.elapsedRealtime() - reroutedAt < 10_000

    if (!editing && floor.places.any { it.kind == PlaceKind.FireExit }) {
        Button(onClick = {
            emergency = true
            if (!gps && anchored == null) {
                if (context.canLocate()) gps = true
                else gpsPermission.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
            }
        }, colors = ButtonDefaults.buttonColors(containerColor = emergencyRed),
            modifier = Modifier.fillMaxWidth().testTag("emergency-exit")) {
            Text(if (emergency) "Showing the way to the nearest fire exit" else "Emergency: show my nearest fire exit",
                fontWeight = FontWeight.Bold)
        }
        if (emergency) {
            val exit = shownRoute.lastOrNull()
            val metres = floor.alignment?.let { a -> (routeLength(shownRoute) / a.pixelsPerMetre).roundToInt() }
            Text(when {
                exit == null -> "No fire exit can be reached along the marked corridors on this floor."
                liveExitRoute.isNotEmpty() -> "Nearest fire exit: " + exit.name + (metres?.let { " · about $it m" }.orEmpty()) +
                    ". Follow the red line from your position."
                gps -> "Finding your position… Until it appears, the red line starts at " + (from?.name ?: "the first landmark") +
                    ". Indoors, tap “I’m at …” below to set your position yourself."
                else -> "Red line from " + (from?.name ?: "the first landmark") + " to " + exit.name +
                    ". Use phone location or tap “I’m at …” to start from where you are."
            }, color = emergencyRed, fontWeight = FontWeight.SemiBold, modifier = Modifier.testTag("emergency-status"))
            TextButton(onClick = { emergency = false }) { Text("Leave emergency route") }
        }
    }
    if (!editing && position != null && mapScale != null && shownRoute.size >= 2) {
        val rough = gps && (fresh?.accuracy ?: 0f) > 10f
        val arrive = if (gps) 3.0 else 2.0   // metres from the destination that count as arrived
        val g = if (rough) null else guidance(shownRoute, position, mapScale, arrive)
        if (rough) GuidanceCard(null, null, "Your location is ±" + (fresh?.accuracy?.roundToInt() ?: 0) +
            " m, too rough for turn-by-turn directions. Tap “I’m at …” at a nearby landmark.")
        else if (g != null) {
            val ahead = shownRoute.drop(1).firstOrNull { it.point.distance(position) > mapScale } ?: shownRoute.last()
            val pointer = headingOnMap?.let { turnAngle(it, legAngle(position, ahead.point)) }
            val behind = pointer != null && kotlin.math.abs(pointer) > 135
            val note = when {
                g.arrived && emergency -> floor.places.firstOrNull { it.kind == PlaceKind.FireAssembly }
                    ?.let { "Leave the building and go to " + it.name + "." } ?: "Leave the building and go to your assembly point."
                rerouted && behind -> "You left the route. Turn around: this is the new way from where you are."
                rerouted -> "You left the route. This is the new way from where you are."
                behind -> "Turn around: the way is behind you."
                else -> null
            }
            GuidanceCard(g, pointer, note)
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(!editing, { editing = false; firstLink = null; model.dismissSuggestions() }, { Text("Navigate") })
        if (!official) FilterChip(editing, { editing = true }, { Text("Edit paths") })
        else Text("Approved floor · saved offline", modifier = Modifier.align(UiAlignment.CenterVertically))
    }
    FloorCanvas(floor, image, shownRoute, model.suggestions, editing, firstLink ?: selected, position, uncertainty,
        !gps && stepCount > 0, if (emergency) emergencyRed else forest, headingOnMap) { point, pin ->
        if (model.busy) return@FloorCanvas
        if (!editing) { selected = pin?.id; return@FloorCanvas }
        if (!linking) {
            if (pin == null && floor.places.size >= 100) { model.message = "This floor already has 100 places."; return@FloorCanvas }
            val id = (floor.places.maxOfOrNull { it.id } ?: 0) + 1
            editPlace = pin ?: Place(id, "Waypoint " + id, point)
        } else if (pin?.kind == PlaceKind.Landmark) {
            val first = firstLink
            if (first == null) firstLink = pin.id
            else {
                if (first != pin.id) {
                    val corridor = Corridor.between(first, pin.id)
                    if (model.suggestions.isNotEmpty()) {
                        if (corridor in model.suggestions) model.omit(corridor)
                    } else {
                        val updated = if (corridor in floor.corridors) floor.corridors - corridor else floor.corridors + corridor
                        model.edit(floor.copy(corridors = updated))
                    }
                }
                firstLink = null
            }
        }
    }
    if (editing) {
        MapEditor(floor, model, linking, firstLink, { link -> linking = link; firstLink = null }, { aligning = true })
    } else {
        val safetyPins = floor.places.filter { it.kind != PlaceKind.Landmark }
        if (safetyPins.isNotEmpty()) {
            Choice("Safety markers", safetyPins.find { it.id == selected }?.name ?: "Choose a marker",
                safetyPins.map { it.name + " · " + it.kind.label }, { selected = safetyPins[it].id })
        }
        floor.places.find { it.id == selected }?.let { pin ->
            Text(pin.name + " · " + pin.kind.label, style = MaterialTheme.typography.titleSmall)
            pin.assetId?.let { asset -> TextButton(onClick = { openAsset(asset) }) { Text("Open equipment record") } }
            if (pin.kind == PlaceKind.Landmark) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton({ fromId = pin.id }) { Text("Start here") }
                TextButton({ toId = pin.id }) { Text("Go here") }
            } else if (pin.kind in SAFETY_DESTINATIONS) TextButton({ toId = pin.id }) { Text("Go here") }
        }
        Text("Walking route", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        if (landmarks.size < 2) Text(if (official) "Walking paths have not been marked on this published floor."
            else "Open Edit paths to place landmarks and connect the corridors on this floor.")
        else {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Choice("From", from!!.name, landmarks.map { it.name }, { fromId = landmarks[it].id }, Modifier.weight(1f))
                Choice("To", to!!.name, destinations.map { if (it.kind == PlaceKind.Landmark) it.name else it.name + " · " + it.kind.label },
                    { toId = destinations[it].id }, Modifier.weight(1f))
            }
            // The route to the chosen destination: from the live position when there is one.
            val described = if (emergency) route else shownRoute
            val detail = when {
                from == to && liveRoute.isEmpty() -> "Choose another destination."
                described.isEmpty() -> "These places have no connected path. Add a corridor in Edit paths."
                else -> {
                    val length = floor.alignment?.let { (routeLength(described) / it.pixelsPerMetre).roundToInt().toString() + " m · " }.orEmpty()
                    length + described.joinToString(" → ") { it.name }
                }
            }
            Text(detail, color = forest, modifier = Modifier.testTag("route-summary"))
            if (described.size >= 2 && described.last().kind != PlaceKind.Landmark) Text(
                "The last stretch, from " + described[described.size - 2].name + " to " + described.last().name +
                    ", is a straight line on the drawing. Follow the exit signs there.",
                style = MaterialTheme.typography.bodySmall)
        }
        HorizontalDivider()
        Text("My location", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = {
                if (gps) { gps = false; fix = null }
                else {
                    walking = false; anchored = null; stepCount = 0; walkStatus = ""
                    if (context.canLocate()) gps = true
                    else gpsPermission.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
                }
            }, modifier = Modifier.testTag("device-location")) { Text(if (gps) "Stop location" else "Use phone location") }
        }
        if (gps) {
            if (fresh != null) {
                val coords = String.format(Locale.US, "%.5f, %.5f", fresh.coordinates.latitude, fresh.coordinates.longitude)
                Text(coords + "  ±" + fresh.accuracy.roundToInt() + " m", modifier = Modifier.testTag("live-coordinates"))
                Text(when {
                    floor.alignment?.gpsOrigin == null -> "Align this floor to geographic coordinates to plot the phone fix."
                    !preciseEnough -> "This location fix is too broad to place you on this floor. Confirm a landmark indoors."
                    projected == null || !floor.contains(projected) -> "Phone fix is outside the selected floor plan."
                    else -> "Phone estimate on the floor you selected. The shaded circle shows horizontal accuracy."
                })
                TextButton(onClick = {
                    val uri = ("geo:" + fresh.coordinates.latitude + "," + fresh.coordinates.longitude + "?z=18").toUri()
                    try { context.startActivity(Intent(Intent.ACTION_VIEW, uri)) }
                    catch (_: android.content.ActivityNotFoundException) { model.message = "No map app is available on this device." }
                }) { Text("Open outdoor map") }
            } else Text(if (fix != null) "Location fix expired. Waiting for a fresh update." else gpsStatus)
        }
        if (from != null) {
            OutlinedButton(onClick = {
                gps = false; fix = null; walking = false
                anchored = from.point; anchorName = from.name; anchorTime = timeNow(); stepCount = 0; needsAnchor = false
                walkStatus = ""
            }, modifier = Modifier.testTag("confirm-landmark")) { Text("I’m at " + from.name) }
        }
        if (!gps && anchored != null) {
            Text(if (stepCount == 0) "Last confirmed at " + anchorName + " · " + anchorTime
                 else "Estimated from " + anchorName + " · " + stepCount + " steps · " + anchorTime)
            if (floor.alignment == null) Text("Align the scale and north in Edit paths to enable walking estimates.")
            else {
                Text("Hold your phone flat with the top pointing forward. Step estimates drift. Confirm a landmark after changing floors.")
                OutlinedTextField(stepLength, { stepLength = it.take(6) }, label = { Text("Metres per step") }, singleLine = true,
                    enabled = !walking, modifier = Modifier.widthIn(max = 220.dp))
                val validStride = stepLength.toDoubleOrNull()?.let { it in 0.2..1.8 } == true
                Button(onClick = {
                    if (walking) { walking = false; needsAnchor = true; walkStatus = "Walking paused. Confirm a landmark to start again." }
                    else if (context.canCountSteps()) walking = true
                    else motionPermission.launch(Manifest.permission.ACTIVITY_RECOGNITION)
                }, enabled = walking || (validStride && !needsAnchor), modifier = Modifier.testTag("estimate-steps")) {
                    Text(if (walking) "Pause walking estimate" else "Estimate as I walk")
                }
            }
        }
        if (walkStatus.isNotBlank()) Text(walkStatus, color = MaterialTheme.colorScheme.secondary)
    }
    editPlace?.let { pin ->
        val existing = floor.places.any { it.id == pin.id }
        PlaceDialog(pin, existing, { editPlace = null }, { edited ->
            val places = if (existing) floor.places.map { if (it.id == edited.id) edited else it } else floor.places + edited
            val links = if (edited.kind == PlaceKind.Landmark) floor.corridors else floor.corridors.filter { it.a != edited.id && it.b != edited.id }
            model.edit(floor.copy(places = places, corridors = links)); editPlace = null
        }, { model.edit(floor.withoutPlace(pin.id)); editPlace = null })
    }
    if (aligning && landmarks.size >= 2) AlignmentDialog(floor, fresh, { aligning = false }, {
        walking = false; anchored = null; walkStatus = ""; aligning = false
        model.edit(floor.copy(alignment = it))
    })
}

private fun timeNow(): String = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date())

// How far a step that heads along a corridor may land from it and still be placed on it.
private const val CORRIDOR_MATCH_METRES = 3.0

@Composable
private fun MapEditor(floor: FloorPlan, model: NavigatorModel, linking: Boolean, first: Int?, changeTool: (Boolean) -> Unit, align: () -> Unit) {
    val review = model.suggestions.isNotEmpty()
    Text("Path editor", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
    if (review) {
        Text(model.suggestions.size.toString() + " proposed connections are dashed in amber. Check every line follows a walkable corridor. Tap its two endpoints to discard it.")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { model.edit(floor.copy(corridors = (floor.corridors + model.suggestions).distinct())); changeTool(true) },
                enabled = !model.busy) { Text("Accept shown links") }
            OutlinedButton(onClick = { model.dismissSuggestions(); changeTool(true) }) { Text("Discard all") }
        }
    } else {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(!linking, { changeTool(false) }, { Text("Place landmarks") })
            FilterChip(linking, { changeTool(true) }, { Text("Link places") })
        }
        Text(if (!linking) "Tap the drawing to add a destination or corridor turn. Tap a pin to edit it. Pinch to zoom."
             else if (first == null) "Tap two landmarks on one straight walkable segment to add or remove their connection."
             else "Now tap the other end of this corridor.")
        Button(onClick = { changeTool(true); model.suggest() }, enabled = floor.landmarks.size >= 2 && !model.busy,
            modifier = Modifier.testTag("suggest-links")) { Text("Suggest links from drawing") }
        Text("Suggestions look for clear lines between your landmarks. Safety symbols are entered from the campus plan and are excluded from walking routes.",
            style = MaterialTheme.typography.bodySmall)
        OutlinedButton(onClick = align, enabled = floor.landmarks.size >= 2 && !model.busy) {
            Text(if (floor.alignment == null) "Align scale and north" else "Edit map alignment")
        }
    }
}

/** Google-style direction card: a big arrow (pointing the way when the phone has a compass) and the next step. */
@Composable
private fun GuidanceCard(guidance: Guidance?, pointer: Double?, note: String?) {
    val arrived = guidance?.arrived == true
    Card(colors = CardDefaults.cardColors(containerColor = if (arrived) forest else navy),
        modifier = Modifier.fillMaxWidth().testTag("guidance")) {
        Row(Modifier.padding(14.dp), verticalAlignment = UiAlignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            if (guidance != null) Text(if (arrived) "✓" else "↑", color = Color.White, fontSize = 40.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.rotate(if (arrived) 0f else (pointer?.toFloat() ?: guidance.turn.degrees)).testTag("guidance-arrow"))
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                if (guidance != null) {
                    Text(guidance.instruction, color = Color.White, style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold, modifier = Modifier.testTag("guidance-text"))
                    if (!arrived) Text("About " + guidance.remainingMetres.roundToInt() + " m to go" +
                        (if (pointer != null) " · the arrow points the way to walk" else ""),
                        color = Color.White.copy(alpha = .85f), style = MaterialTheme.typography.bodySmall)
                }
                note?.let { Text(it, color = Color.White, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.testTag("guidance-note")) }
            }
        }
    }
}
