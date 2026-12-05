package com.safestitch.navigator

import android.Manifest
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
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
import androidx.core.graphics.get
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
            OutlinedButton(onClick = { openDesk() }, enabled = !model.busy) { Text("Campus safety, maps and staff sign-in") }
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
    // The drawing read as walls, so that no route stretch off the marked corridors crosses one.
    val walls = remember(image, floor.width, floor.height) {
        DrawingWalls(floor.width, floor.height) { x, y ->
            image[(x.toLong() * image.width / floor.width).toInt().coerceIn(0, image.width - 1),
                (y.toLong() * image.height / floor.height).toInt().coerceIn(0, image.height - 1)]
        }
    }
    val rules = remember(floor, walls) { floor.routeRules(walls) }
    val route = remember(floor, from, to, rules) { floor.routeTo(from?.id, to?.id, rules) }
    val unattached = remember(floor, rules) { floor.unattachedSafetyMarkers(rules) }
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
    // Physical activity access lets live location use the phone's step sensor; without it steps are counted
    // from the accelerometer.
    val location = arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
    val locationAndSteps = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) location + Manifest.permission.ACTIVITY_RECOGNITION else location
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
    val projected = fresh?.let { floor.alignment?.project(it.coordinates) }
    val mapScale = floor.alignment?.pixelsPerMetre
    val preciseEnough = mapScale != null && fresh != null &&
        fresh.accuracy <= minOf(25.0, minOf(floor.width, floor.height) / (2 * mapScale))
    // Live location: the dot starts at a precise phone fix, then moves with the person's steps, and each new fix
    // keeps it inside that fix's accuracy circle (keepWithin). Without the steps the dot stands still indoors,
    // where a phone fix hardly changes over a few metres.
    var liveDot by remember(floor.alignment) { mutableStateOf<PlanPoint?>(null) }
    var liveSteps by remember(floor.alignment) { mutableIntStateOf(0) }
    LaunchedEffect(gps, fresh?.elapsedMillis) {
        if (!gps) { liveDot = null; liveSteps = 0; return@LaunchedEffect }
        val fixOnPlan = projected?.takeIf { floor.contains(it) } ?: return@LaunchedEffect
        val dot = liveDot
        liveDot = when {
            dot != null && mapScale != null && fresh != null -> keepWithin(dot, fixOnPlan, fresh.accuracy * mapScale)
            preciseEnough -> fixOnPlan
            else -> null
        }
    }
    WalkingSensors(walking || (gps && liveDot != null), floor.alignment, { bearing ->
        val calibration = floor.alignment ?: return@WalkingSensors
        val stride = stepLength.toDoubleOrNull()?.takeIf { it in 0.2..1.8 } ?: 0.72
        val live = liveDot
        if (gps && live != null) {
            val next = floor.matchStep(live, calibration.step(live, bearing, stride), CORRIDOR_MATCH_METRES * calibration.pixelsPerMetre)
            if (floor.contains(next)) { liveDot = next; liveSteps++ }
            return@WalkingSensors
        }
        val p = anchored
        if (walking && p != null) {
            val stepped = calibration.step(p, bearing, stride)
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
        // A gap in the walking sensors: the live dot starts again from the next precise fix.
        if (gps) { liveDot = null; liveSteps = 0 }
        if (walking) {
            walking = false
            needsAnchor = true
            walkStatus = reason
        }
    })
    val position = if (gps) liveDot?.takeIf { fresh != null } ?: projected?.takeIf { preciseEnough } else anchored
    val uncertainty = if (gps && fresh != null) floor.alignment?.let { fresh.accuracy * it.pixelsPerMetre } else null
    // Routes start only from a confirmed landmark, a walking estimate from one, or a phone fix this precise.
    val routable = !gps || (fresh != null && fresh.accuracy <= ROUTE_ACCURACY_METRES)
    // Emergency mode: the way from where the person is now to the nearest fire exit.
    var emergency by rememberSaveable { mutableStateOf(false) }
    // With a live position the route always starts where the person is, so a missed turn simply gives a
    // new way from there, the way a car navigator reroutes. It must join a marked corridor first.
    val liveRoute: RouteResult? = remember(floor, position, routable, emergency, to, rules) {
        when {
            position == null || !routable -> null
            emergency -> floor.nearestSafetyFrom(position, rules = rules)
            else -> floor.routeFrom(position, to?.id, rules)
        }
    }
    val shownRoute = when {
        liveRoute is RouteResult.Found -> liveRoute.stops
        // Never draw a line that does not start where the person is, or one that leaves the corridors.
        emergency || liveRoute != null -> emptyList()
        else -> route
    }
    var compass by remember { mutableStateOf<Double?>(null) }
    DeviceHeading(gps || anchored != null, floor.alignment) { compass = it }
    val headingOnMap = compass?.let { c -> floor.alignment?.let { Math.toDegrees(it.northAngle) + c } }
    var lastWay by remember(floor) { mutableStateOf<List<Int>>(emptyList()) }
    var reroutedAt by remember { mutableLongStateOf(0L) }
    val way = shownRoute.map { it.id }.filter { !isVirtualStop(it) }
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
                else gpsPermission.launch(locationAndSteps)
            }
        }, colors = ButtonDefaults.buttonColors(containerColor = emergencyRed),
            modifier = Modifier.fillMaxWidth().testTag("emergency-exit")) {
            Text(when {
                !emergency -> "Emergency: show my nearest fire exit"
                shownRoute.isNotEmpty() -> "Showing the way to the nearest fire exit"
                else -> "Emergency route: safe route unavailable"
            }, fontWeight = FontWeight.Bold)
        }
        if (emergency) {
            val exit = shownRoute.lastOrNull()
            val metres = floor.alignment?.let { a -> (routeLength(shownRoute) / a.pixelsPerMetre).roundToInt() }
            val unavailable = "Safe route unavailable. "
            val setItYourself = " Choose where you are in From below and tap “I’m at …”."
            Text(when {
                exit != null -> "Nearest fire exit: " + exit.name + (metres?.let { " · about $it m" }.orEmpty()) +
                    ". Follow the red line from your position."
                liveRoute is RouteResult.Unavailable -> unavailable + liveRoute.reason.words + " Follow the exit signs."
                gps && fresh != null -> unavailable + "Phone location (±" + fresh.accuracy.roundToInt() +
                    " m) is not precise enough to plan a route on this floor." + setItYourself
                gps -> unavailable + "Finding your position…" + setItYourself
                else -> unavailable + "Your position is not known." + setItYourself + " Or use phone location."
            }, color = emergencyRed, fontWeight = FontWeight.SemiBold, modifier = Modifier.testTag("emergency-status"))
            Text(EMERGENCY_CAUTION, style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("emergency-caution"))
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
        !gps && stepCount > 0, if (emergency) emergencyRed else forest, headingOnMap, radiusCentre = projected.takeIf { gps }) { point, pin ->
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
        MapEditor(floor, model, linking, firstLink, { link -> linking = link; firstLink = null }, { aligning = true }, walls, unattached)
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
                !emergency && liveRoute is RouteResult.Unavailable -> "Safe route unavailable from your position. " + liveRoute.reason.words
                from == to && liveRoute == null -> "Choose another destination."
                described.isEmpty() && to in unattached -> "Safe route unavailable. " + to!!.name +
                    " is not joined to a marked corridor without crossing a wall on the drawing."
                described.isEmpty() -> "These places have no connected path. Add a corridor in Edit paths."
                else -> {
                    val length = floor.alignment?.let { (routeLength(described) / it.pixelsPerMetre).roundToInt().toString() + " m · " }.orEmpty()
                    length + described.filter { it.id != START_ACCESS_ID && it.id != END_ACCESS_ID }.joinToString(" → ") { it.name }
                }
            }
            Text(detail, color = if (detail.startsWith("Safe route unavailable")) emergencyRed else forest,
                modifier = Modifier.testTag("route-summary"))
            if (described.size >= 2 && described.last().kind != PlaceKind.Landmark) {
                val stretch = floor.alignment?.let {
                    " (about " + (described[described.size - 2].point.distance(described.last().point) / it.pixelsPerMetre).roundToInt() + " m)"
                }.orEmpty()
                Text("The last stretch to " + described.last().name + stretch + " leaves the marked corridor. Follow the exit signs there.",
                    style = MaterialTheme.typography.bodySmall)
            }
            if (unattached.isNotEmpty()) Text(
                "No route can end at " + unattached.joinToString { it.name } + ": not joined to a marked corridor.",
                color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.testTag("unattached-markers"))
        }
        HorizontalDivider()
        Text("My location", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = {
                if (gps) { gps = false; fix = null }
                else {
                    walking = false; anchored = null; stepCount = 0; walkStatus = ""
                    if (context.canLocate()) gps = true
                    else gpsPermission.launch(locationAndSteps)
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
                if (liveDot != null) Text("Your dot moves with your steps between location updates and stays inside the shaded circle" +
                    (if (liveSteps > 0) " · $liveSteps steps" else "") + ". Hold the phone with its top pointing where you walk: " +
                    "to go back, turn around and walk; stepping backwards counts as walking forwards.",
                    style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("live-steps"))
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

// A phone fix must be at least this precise before a route is planned from it.
private const val ROUTE_ACCURACY_METRES = 10.0

private const val EMERGENCY_CAUTION = "This route follows only the corridors marked on this plan and avoids walls only as they " +
    "appear on the drawing. It has not been checked on site and does not know about fire, smoke, crowds, locked doors " +
    "or closed areas. Always follow exit signs and instructions from staff."

@Composable
private fun MapEditor(floor: FloorPlan, model: NavigatorModel, linking: Boolean, first: Int?, changeTool: (Boolean) -> Unit, align: () -> Unit,
                      walls: DrawingWalls, unattached: List<Place>) {
    val review = model.suggestions.isNotEmpty()
    // Reading every link against the drawing can take a moment on a large plan, so it runs off the main thread.
    val crossing by produceState(emptyList<Corridor>(), floor, walls) {
        value = withContext(Dispatchers.Default) { floor.corridorsCrossingDrawing(walls) }
    }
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
        if (unattached.isNotEmpty()) Text(
            "Not joined to a marked corridor (within 5 m and with no wall on the drawing in between), so no route can end there: " +
                unattached.joinToString { it.name } + ". Place a landmark at each door and link it to the corridor.",
            color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.testTag("editor-unattached-markers"))
        if (crossing.isNotEmpty()) {
            val names = floor.landmarks.associate { it.id to it.name }
            Text(crossing.size.toString() + " marked link" + (if (crossing.size == 1) " crosses" else "s cross") +
                " a dark line on the drawing away from its ends: " +
                crossing.take(5).joinToString { names[it.a] + " – " + names[it.b] } + (if (crossing.size > 5) ", …" else "") +
                ". Routes follow every marked link, so check that each one is a real walkway and not through a wall.",
                color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.testTag("editor-crossing-links"))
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
