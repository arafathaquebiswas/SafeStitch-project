package com.safestitch.navigator

import kotlinx.serialization.Serializable
import java.util.PriorityQueue
import kotlin.math.*

@Serializable
data class PlanPoint(val x: Double, val y: Double) {
    fun distance(other: PlanPoint) = hypot(other.x - x, other.y - y)
}

/**
 * Live location between phone fixes. Indoors a phone fix hardly changes over a few metres, so the dot moves with
 * the person's steps instead, and each new fix only pulls the dot back when it has left that fix's accuracy
 * circle (centre [fix], [radius] in drawing pixels): it then moves straight back onto the circle's edge.
 */
fun keepWithin(dot: PlanPoint, fix: PlanPoint, radius: Double): PlanPoint {
    val distance = dot.distance(fix)
    if (distance <= radius) return dot
    if (radius <= 0.0) return fix
    val k = radius / distance
    return PlanPoint(fix.x + (dot.x - fix.x) * k, fix.y + (dot.y - fix.y) * k)
}

@Serializable
data class Coordinates(val latitude: Double, val longitude: Double) {
    init {
        require(latitude in -90.0..90.0 && longitude in -180.0..180.0) { "Enter a valid latitude and longitude." }
    }

    // Local tangent plane for a building or campus, including sites crossing the date line.
    fun metresTo(other: Coordinates): Pair<Double, Double> {
        val longitudeDelta = (other.longitude - longitude + 540.0) % 360.0 - 180.0
        val east = 6371008.8 * Math.toRadians(longitudeDelta) * cos(Math.toRadians(latitude))
        val north = 6371008.8 * Math.toRadians(other.latitude - latitude)
        return east to north
    }
}

@Serializable
data class Alignment(
    val origin: PlanPoint,
    val pixelsPerMetre: Double,
    val northAngle: Double,
    val gpsOrigin: Coordinates? = null,
) {
    fun offset(start: PlanPoint, east: Double, north: Double): PlanPoint = PlanPoint(
        start.x + pixelsPerMetre * (east * cos(northAngle) + north * sin(northAngle)),
        start.y + pixelsPerMetre * (east * sin(northAngle) - north * cos(northAngle)),
    )

    fun project(fix: Coordinates): PlanPoint? {
        val (east, north) = gpsOrigin?.metresTo(fix) ?: return null
        return offset(origin, east, north)
    }

    fun step(start: PlanPoint, bearingDegrees: Double, metres: Double): PlanPoint {
        val radians = Math.toRadians(bearingDegrees)
        return offset(start, metres * sin(radians), metres * cos(radians))
    }

    companion object {
        fun measured(a: PlanPoint, b: PlanPoint, metres: Double, bearing: Double): Alignment {
            require(a.distance(b) >= 5) { "Choose two different landmarks farther apart on the drawing." }
            require(metres.isFinite() && metres in 1.0..10000.0) { "Enter a distance between 1 and 10,000 metres." }
            require(bearing.isFinite() && bearing in 0.0..360.0) { "Enter a compass bearing from 0 to 360 degrees." }
            val mapAngle = atan2(b.x - a.x, a.y - b.y)
            return Alignment(a, a.distance(b) / metres, mapAngle - Math.toRadians(bearing))
        }

        fun geographic(a: PlanPoint, b: PlanPoint, geoA: Coordinates, geoB: Coordinates): Alignment {
            val (east, north) = geoA.metresTo(geoB)
            val metres = hypot(east, north)
            require(metres >= 5) { "Use reference locations at least 5 metres apart." }
            val bearing = (Math.toDegrees(atan2(east, north)) + 360) % 360
            return measured(a, b, metres, bearing).copy(gpsOrigin = geoA)
        }
    }
}

@Serializable
enum class PlaceKind(val label: String, val symbol: String) {
    Landmark("Landmark", ""),
    FireExit("Fire exit", "E"),
    FireAssembly("Fire assembly point", "A"),
    EarthquakeAssembly("Earthquake assembly point", "A"),
    FloodShelter("Flood shelter", "S"),
    Equipment("Safety equipment", "Q")
}

@Serializable
data class Place(val id: Int, val name: String, val point: PlanPoint, val kind: PlaceKind = PlaceKind.Landmark,
                 val assetId: String? = null)

@Serializable
data class Corridor(val a: Int, val b: Int) {
    companion object {
        fun between(a: Int, b: Int) = Corridor(min(a, b), max(a, b))
    }
}

@Serializable
data class FloorPlan(
    val id: String,
    val name: String,
    val width: Int,
    val height: Int,
    val places: List<Place> = emptyList(),
    val corridors: List<Corridor> = emptyList(),
    val alignment: Alignment? = null,
    val publicationKey: String? = null,
    val revisionId: String? = null,
    val serviceOrigin: String? = null,
    val building: String? = null,
    val level: String? = null,
) {
    val landmarks get() = places.filter { it.kind == PlaceKind.Landmark }

    /** Fire exits, assembly points and shelters: places people may need to walk to in an emergency. */
    val safetyDestinations get() = places.filter { it.kind in SAFETY_DESTINATIONS }

    /**
     * Drawing pixels that stand for one metre. Without a measured scale the drawing is taken to be about
     * 100 m across, which only sets how far a marker or a position may be from a corridor.
     */
    val metreInPixels: Double get() = alignment?.pixelsPerMetre?.takeIf { it > 0 && it.isFinite() } ?: (max(width, height) / 100.0)

    /** The limits used to join positions and markers to the marked corridors; [walls] is the drawing, if known. */
    fun routeRules(walls: DrawingWalls? = null): RouteRules = RouteRules(
        personReach = PERSON_REACH_METRES * metreInPixels,
        markerReach = MARKER_REACH_METRES * metreInPixels,
        markerSlack = MARKER_SLACK_METRES * metreInPixels,
        walls = walls,
    )

    /**
     * Walking route from landmark [from] to a landmark or to a safety marker, along marked corridors only.
     * A marker is reached by a short straight stretch from the nearest corridor, and only if that stretch is
     * within [RouteRules.markerReach] and crosses no wall on the drawing. Empty when there is no such route.
     */
    fun routeTo(from: Int?, to: Int?, rules: RouteRules = routeRules()): List<Place> {
        val target = places.find { it.id == to } ?: return emptyList()
        if (target.kind == PlaceKind.Landmark) return route(from, to)
        if (target.kind !in SAFETY_DESTINATIONS) return emptyList()
        val start = landmarks.find { it.id == from } ?: return emptyList()
        val end = access(target.point, rules.markerReach, rules.walls, rules.markerSlack) ?: return emptyList()
        val path = corridorPath(Access(start.point, start.id, start.id), end) ?: return emptyList()
        return tidy(path + target, rules)
    }

    /**
     * Route from a live position to [to]. The position must first join a marked corridor: the nearest one
     * within [RouteRules.personReach] that a straight line reaches without crossing a wall on the drawing.
     * From there the route follows marked corridors only. There is no straight-line fallback: when the
     * position or the destination cannot be joined to connected corridors, the result says why.
     * The route starts with a "Your position" stop that is not one of the floor's places.
     */
    fun routeFrom(position: PlanPoint, to: Int?, rules: RouteRules = routeRules()): RouteResult {
        val target = places.find { it.id == to }?.takeIf { it.kind == PlaceKind.Landmark || it.kind in SAFETY_DESTINATIONS }
            ?: return RouteResult.Unavailable(NoRoute.NoDestination)
        if (!contains(position)) return RouteResult.Unavailable(NoRoute.OutsideFloor)
        val here = Place(YOUR_POSITION_ID, "Your position", position)
        val marker = target.kind != PlaceKind.Landmark
        // Standing next to the destination, with nothing drawn in between.
        if (position.distance(target.point) <= rules.personReach &&
            rules.walls?.blocked(position, target.point, ignoreNearB = if (marker) rules.markerSlack else 0.0) != true) {
            return RouteResult.Found(listOf(here, target))
        }
        if (walkableCorridors().isEmpty()) return RouteResult.Unavailable(NoRoute.NoCorridors)
        val start = access(position, rules.personReach, rules.walls, 0.0)
            ?: return RouteResult.Unavailable(NoRoute.StartOffCorridor)
        val end = if (!marker) Access(target.point, target.id, target.id)
            else access(target.point, rules.markerReach, rules.walls, rules.markerSlack)
                ?: return RouteResult.Unavailable(NoRoute.DestinationOffCorridor)
        val path = corridorPath(start, end) ?: return RouteResult.Unavailable(NoRoute.NotConnected)
        return RouteResult.Found(tidy(listOf(here) + path + (if (marker) listOf(target) else emptyList()), rules))
    }

    /** Emergency route from a live position to the closest reachable marker of [kind], or why there is none. */
    fun nearestSafetyFrom(position: PlanPoint, kind: PlaceKind = PlaceKind.FireExit, rules: RouteRules = routeRules()): RouteResult {
        val markers = places.filter { it.kind == kind }
        if (markers.isEmpty()) return RouteResult.Unavailable(NoRoute.NoExits)
        val results = markers.map { routeFrom(position, it.id, rules) }
        return results.filterIsInstance<RouteResult.Found>().minByOrNull { routeLength(it.stops) }
            ?: results.filterIsInstance<RouteResult.Unavailable>().minBy { it.reason.ordinal }
    }

    /** The marker of [kind] with the shortest walking route from [from], or null if none is reachable. */
    fun nearestSafety(from: Int?, kind: PlaceKind = PlaceKind.FireExit, rules: RouteRules = routeRules()): Place? =
        places.filter { it.kind == kind }
            .mapNotNull { marker -> routeTo(from, marker.id, rules).takeIf { it.isNotEmpty() }?.let { marker to routeLength(it) } }
            .minByOrNull { it.second }?.first

    /** Fire exits, assembly points and shelters that no marked corridor reaches, so no route can end there. */
    fun unattachedSafetyMarkers(rules: RouteRules = routeRules()): List<Place> =
        safetyDestinations.filter { access(it.point, rules.markerReach, rules.walls, rules.markerSlack) == null }

    /** Marked corridors whose line crosses a dark line on the drawing away from its two ends. */
    fun corridorsCrossingDrawing(walls: DrawingWalls, rules: RouteRules = routeRules(walls)): List<Corridor> {
        val byId = landmarks.associateBy { it.id }
        return walkableCorridors().filter { (a, b) ->
            walls.blocked(byId.getValue(a).point, byId.getValue(b).point, rules.markerSlack, rules.markerSlack)
        }
    }

    private fun walkableCorridors(): List<Corridor> {
        val ids = landmarks.mapTo(HashSet()) { it.id }
        return corridors.filter { it.a in ids && it.b in ids && it.a != it.b }
    }

    /** A point on the marked corridor between landmarks [a] and [b] (equal when the point is a landmark). */
    private data class Access(val point: PlanPoint, val a: Int, val b: Int)

    /**
     * Where [point] joins the marked corridors: the closest point on a corridor within [reach] whose
     * straight connector crosses no wall on the drawing. Wall pixels within [slack] of [point] are not
     * counted (a marker drawn on a door sits on the door frame). Null when no corridor qualifies.
     */
    private fun access(point: PlanPoint, reach: Double, walls: DrawingWalls?, slack: Double): Access? {
        val byId = landmarks.associateBy { it.id }
        return walkableCorridors().mapNotNull { (a, b) ->
            val on = closestOnSegment(point, byId.getValue(a).point, byId.getValue(b).point)
            val gap = point.distance(on)
            if (gap <= reach) Triple(gap, on, Corridor(a, b)) else null
        }.sortedBy { it.first }.firstOrNull { (gap, on, _) ->
            walls == null || gap < 1.0 || !walls.blocked(on, point, ignoreNearB = slack)
        }?.let { (_, on, c) ->
            // Joining at the end of a corridor is joining at that landmark.
            val a = byId.getValue(c.a).point
            val b = byId.getValue(c.b).point
            when {
                on.distance(a) < 0.5 -> Access(a, c.a, c.a)
                on.distance(b) < 0.5 -> Access(b, c.b, c.b)
                else -> Access(on, c.a, c.b)
            }
        }
    }

    /** Shortest way from [start] to [end] along marked corridors, as stops from start to end; null if none. */
    private fun corridorPath(start: Access, end: Access): List<Place>? {
        val byId = landmarks.associateBy { it.id }
        val points = HashMap<Int, PlanPoint>()
        byId.forEach { (id, place) -> points[id] = place.point }
        points[START_ACCESS_ID] = start.point
        points[END_ACCESS_ID] = end.point
        val neighbours = HashMap<Int, MutableSet<Int>>()
        fun link(x: Int, y: Int) {
            if (x == y) return
            neighbours.getOrPut(x) { mutableSetOf() }.add(y)
            neighbours.getOrPut(y) { mutableSetOf() }.add(x)
        }
        for ((a, b) in walkableCorridors()) link(a, b)
        link(START_ACCESS_ID, start.a); link(START_ACCESS_ID, start.b)
        link(END_ACCESS_ID, end.a); link(END_ACCESS_ID, end.b)
        // Both part-way along the same stretch of corridor: walk along it directly.
        if (start.a != start.b && setOf(start.a, start.b) == setOf(end.a, end.b)) link(START_ACCESS_ID, END_ACCESS_ID)
        data class Visit(val id: Int, val distance: Double)
        val pending = PriorityQueue(compareBy(Visit::distance))
        val previous = HashMap<Int, Int>()
        val distances = hashMapOf(START_ACCESS_ID to 0.0)
        pending.add(Visit(START_ACCESS_ID, 0.0))
        while (pending.isNotEmpty()) {
            val (id, distance) = pending.remove()
            if (distance > distances.getValue(id)) continue
            if (id == END_ACCESS_ID) {
                return generateSequence(END_ACCESS_ID) { previous[it] }.toList().asReversed().map { stop ->
                    byId[stop] ?: Place(stop, "the corridor", points.getValue(stop))
                }
            }
            for (next in neighbours[id].orEmpty()) {
                val cost = distance + points.getValue(id).distance(points.getValue(next))
                if (cost < (distances[next] ?: Double.POSITIVE_INFINITY)) {
                    distances[next] = cost
                    previous[next] = id
                    pending.add(Visit(next, cost))
                }
            }
        }
        return null
    }

    /** Drops corridor joining points that coincide with the stop before or after them. */
    private fun tidy(stops: List<Place>, rules: RouteRules): List<Place> {
        val gap = rules.personReach / PERSON_REACH_METRES * 0.3
        return stops.filterIndexed { i, stop ->
            stop.id != START_ACCESS_ID && stop.id != END_ACCESS_ID ||
                (i == 0 || stops[i - 1].point.distance(stop.point) > gap) && (i == stops.lastIndex || stops[i + 1].point.distance(stop.point) > gap)
        }
    }

    // Floors downloaded before the service sent building and level are named "Institution · Building · Floor".
    val buildingLabel: String get() = building?.takeIf { it.isNotBlank() }
        ?: if (publicationKey != null && " · " in name) name.substringBeforeLast(" · ") else LOCAL_BUILDING
    val floorLabel: String get() = level?.takeIf { it.isNotBlank() }
        ?: if (publicationKey != null && " · " in name) name.substringAfterLast(" · ") else name

    companion object {
        const val LOCAL_BUILDING = "My floor plans"
    }
    fun contains(p: PlanPoint) = p.x in 0.0..width.toDouble() && p.y in 0.0..height.toDouble()

    /**
     * Map matching for the walking estimate. People walk along corridors, so a step that heads along a
     * marked corridor (within [maxTurnDegrees]) and lands within [maxDistance] pixels of it is moved onto
     * that corridor, which stops small heading errors from adding up. A step heading across a corridor,
     * for example into a room, is left where it is.
     */
    fun matchStep(from: PlanPoint, to: PlanPoint, maxDistance: Double, maxTurnDegrees: Double = 30.0): PlanPoint {
        val stepX = to.x - from.x
        val stepY = to.y - from.y
        val stepLength = hypot(stepX, stepY)
        if (stepLength == 0.0) return to
        val byId = landmarks.associateBy { it.id }
        val minCos = cos(Math.toRadians(maxTurnDegrees))
        var best = to
        var bestDistance = maxDistance
        for ((a, b) in corridors) {
            val start = byId[a]?.point ?: continue
            val end = byId[b]?.point ?: continue
            val dx = end.x - start.x
            val dy = end.y - start.y
            val length = hypot(dx, dy)
            if (length == 0.0 || abs(stepX * dx + stepY * dy) / (stepLength * length) < minCos) continue
            val t = (((to.x - start.x) * dx + (to.y - start.y) * dy) / (length * length)).coerceIn(0.0, 1.0)
            val onCorridor = PlanPoint(start.x + t * dx, start.y + t * dy)
            val distance = to.distance(onCorridor)
            if (distance <= bestDistance) {
                best = onCorridor
                bestDistance = distance
            }
        }
        return best
    }

    fun withoutPlace(id: Int) = copy(
        places = places.filter { it.id != id },
        corridors = corridors.filter { it.a != id && it.b != id },
    )

    fun route(from: Int?, to: Int?): List<Place> {
        val byId = landmarks.associateBy { it.id }
        if (from == null || to == null || from !in byId || to !in byId) return emptyList()
        val neighbours = mutableMapOf<Int, MutableList<Int>>()
        for ((a, b) in corridors) {
            if (a !in byId || b !in byId) continue
            neighbours.getOrPut(a) { mutableListOf() }.add(b)
            neighbours.getOrPut(b) { mutableListOf() }.add(a)
        }
        data class Visit(val id: Int, val distance: Double)
        val pending = PriorityQueue(compareBy(Visit::distance))
        val previous = mutableMapOf<Int, Int>()
        val distances = mutableMapOf(from to 0.0)
        pending.add(Visit(from, 0.0))
        while (pending.isNotEmpty()) {
            val (id, distance) = pending.remove()
            if (distance > distances.getValue(id)) continue
            if (id == to) return generateSequence(to) { previous[it] }.map(byId::getValue).toList().asReversed()
            for (next in neighbours[id].orEmpty()) {
                val cost = distance + byId.getValue(id).point.distance(byId.getValue(next).point)
                if (cost < (distances[next] ?: Double.POSITIVE_INFINITY)) {
                    distances[next] = cost
                    previous[next] = id
                    pending.add(Visit(next, cost))
                }
            }
        }
        return emptyList()
    }
}

/** Id of the "Your position" stop at the start of an emergency route; never used by a real place. */
const val YOUR_POSITION_ID = Int.MIN_VALUE

/** Ids of the points where a route joins and leaves the marked corridors; never used by a real place. */
const val START_ACCESS_ID = Int.MIN_VALUE + 1
const val END_ACCESS_ID = Int.MIN_VALUE + 2

/**
 * True for route stops made up by the router (your position, corridor joining points). Equipment pins from
 * the campus service also have negative ids, so this checks the exact reserved ids, not the sign.
 */
fun isVirtualStop(id: Int) = id == YOUR_POSITION_ID || id == START_ACCESS_ID || id == END_ACCESS_ID

/** Furthest a position may be from a marked corridor and still be routed from it. */
const val PERSON_REACH_METRES = 3.0
/** Furthest a fire exit or other safety marker may be from a marked corridor and still be routed to. */
const val MARKER_REACH_METRES = 5.0
/** Around a safety marker the drawing shows the door itself, so dark pixels this close to it are not walls. */
const val MARKER_SLACK_METRES = 0.75

/** Distances in drawing pixels, worked out from the floor's scale by [FloorPlan.routeRules]. */
data class RouteRules(
    val personReach: Double,
    val markerReach: Double,
    val markerSlack: Double,
    val walls: DrawingWalls? = null,
)

/** Why no route can be shown. The words are shown after "Safe route unavailable." */
enum class NoRoute(val words: String) {
    NoDestination("Choose a destination."),
    NoExits("No fire exit is marked on this floor."),
    OutsideFloor("Your position is outside this floor plan."),
    NoCorridors("No walking corridors are marked on this floor."),
    StartOffCorridor("Your position is not within about 3 m of a marked corridor that can be reached without crossing a wall on the drawing."),
    NotConnected("The marked corridors do not connect your position to the destination."),
    DestinationOffCorridor("The destination is not joined to a marked corridor without crossing a wall on the drawing."),
}

sealed interface RouteResult {
    /** A route along marked corridors; the first stop is "Your position". */
    data class Found(val stops: List<Place>) : RouteResult
    data class Unavailable(val reason: NoRoute) : RouteResult
}

/** The stops of a found route, or an empty list. */
val RouteResult?.stops: List<Place> get() = (this as? RouteResult.Found)?.stops.orEmpty()

/** The point on segment [a]–[b] closest to [p]. */
fun closestOnSegment(p: PlanPoint, a: PlanPoint, b: PlanPoint): PlanPoint {
    val dx = b.x - a.x
    val dy = b.y - a.y
    val lengthSquared = dx * dx + dy * dy
    if (lengthSquared == 0.0) return a
    val t = (((p.x - a.x) * dx + (p.y - a.y) * dy) / lengthSquared).coerceIn(0.0, 1.0)
    return PlanPoint(a.x + t * dx, a.y + t * dy)
}

/**
 * The floor drawing read as walls: a pixel darker than light grey counts as a wall line. This is a
 * reading of the drawing, not a survey of the building. Text, furniture and dark room colours also count
 * as walls (a route is then refused, never invented), and walls drawn in a pale colour are missed.
 * [pixel] returns the colour as 0xAARRGGBB for drawing coordinates in 0 until [width] and 0 until [height].
 */
class DrawingWalls(val width: Int, val height: Int, private val pixel: (Int, Int) -> Int) {
    init { require(width > 0 && height > 0) }

    fun dark(x: Int, y: Int): Boolean {
        val rgb = pixel(x.coerceIn(0, width - 1), y.coerceIn(0, height - 1))
        return 299 * ((rgb ushr 16) and 255) + 587 * ((rgb ushr 8) and 255) + 114 * (rgb and 255) < 195000
    }

    /**
     * True when the straight line from [a] to [b] passes over or right next to (one pixel) a dark pixel.
     * Points of the line within [ignoreNearA] of [a] or [ignoreNearB] of [b] are not checked.
     */
    fun blocked(a: PlanPoint, b: PlanPoint, ignoreNearA: Double = 0.0, ignoreNearB: Double = 0.0): Boolean {
        val steps = ceil(max(abs(a.x - b.x), abs(a.y - b.y))).toInt().coerceAtLeast(1)
        for (i in 0..steps) {
            val t = i.toDouble() / steps
            val x = a.x + (b.x - a.x) * t
            val y = a.y + (b.y - a.y) * t
            if (hypot(x - a.x, y - a.y) < ignoreNearA || hypot(x - b.x, y - b.y) < ignoreNearB) continue
            val column = x.roundToInt()
            val row = y.roundToInt()
            for (dy in -1..1) for (dx in -1..1) if (dark(column + dx, row + dy)) return true
        }
        return false
    }

    companion object {
        /** Walls from a row-major pixel array, as Bitmap.getPixels fills it. */
        fun of(width: Int, height: Int, pixels: IntArray): DrawingWalls {
            require(pixels.size == width * height)
            return DrawingWalls(width, height) { x, y -> pixels[y * width + x] }
        }
    }
}

val SAFETY_DESTINATIONS = setOf(PlaceKind.FireExit, PlaceKind.FireAssembly, PlaceKind.EarthquakeAssembly, PlaceKind.FloodShelter)

/** Length of a route in drawing pixels. */
fun routeLength(route: List<Place>): Double = route.zipWithNext().sumOf { (a, b) -> a.point.distance(b.point) }

data class RouteProgress(val next: Place, val remainingMetres: Double, val offsetMetres: Double, val nextIndex: Int = -1)

fun walkingProgress(route: List<Place>, point: PlanPoint, pixelsPerMetre: Double): RouteProgress? {
    if (route.size < 2 || pixelsPerMetre <= 0) return null
    var remaining = route.zipWithNext().sumOf { (a, b) -> a.point.distance(b.point) }
    var closest: RouteProgress? = null
    for (i in 0 until route.lastIndex) {
        val a = route[i].point
        val b = route[i + 1].point
        val dx = b.x - a.x
        val dy = b.y - a.y
        val length = a.distance(b)
        if (length == 0.0) continue
        val t = (((point.x - a.x) * dx + (point.y - a.y) * dy) / (length * length)).coerceIn(0.0, 1.0)
        val offset = point.distance(PlanPoint(a.x + t * dx, a.y + t * dy)) / pixelsPerMetre
        if (closest == null || offset < closest.offsetMetres) {
            val atTurn = (1 - t) * length < pixelsPerMetre
            val nextIndex = if (atTurn && i + 2 <= route.lastIndex) i + 2 else i + 1
            closest = RouteProgress(route[nextIndex], (remaining - t * length).coerceAtLeast(0.0) / pixelsPerMetre, offset, nextIndex)
        }
        remaining -= length
    }
    return closest
}

// Only propose short, straight links between user-placed landmarks. Text, shadows and
// furniture can look like walls, and blank paper can look like a corridor. The editor
// shows these separately until the user explicitly accepts them.
fun suggestCorridors(floor: FloorPlan, pixels: IntArray): List<Corridor> {
    val walls = DrawingWalls.of(floor.width, floor.height, pixels)
    val landmarks = floor.landmarks
    val result = linkedSetOf<Corridor>()
    fun clear(a: PlanPoint, b: PlanPoint) = !walls.blocked(a, b)
    for (place in landmarks) {
        val nearest = landmarks.filter { it.id != place.id }.sortedBy { it.point.distance(place.point) }
        var visible = 0
        for (other in nearest) {
            if (clear(place.point, other.point)) {
                result.add(Corridor.between(place.id, other.id))
                if (++visible == 3) break
            }
        }
    }
    return result.filterNot { it in floor.corridors }
}

/** Direction of a walking leg on the drawing, in degrees clockwise from the top of the drawing. */
fun legAngle(from: PlanPoint, to: PlanPoint): Double = Math.toDegrees(atan2(to.x - from.x, from.y - to.y))

/** Signed difference between two directions, in -180..180 degrees; positive means to the right. */
fun turnAngle(fromDegrees: Double, toDegrees: Double): Double = ((toDegrees - fromDegrees) % 360 + 540) % 360 - 180

enum class Turn(val words: String, val degrees: Float) {
    Straight("Go straight", 0f), SlightLeft("Bear left", -45f), Left("Turn left", -90f), SharpLeft("Turn sharply left", -135f),
    SlightRight("Bear right", 45f), Right("Turn right", 90f), SharpRight("Turn sharply right", 135f),
    Back("Turn around", 180f), Arrive("Arrive", 0f);

    companion object {
        fun of(angle: Double): Turn {
            val size = abs(angle)
            return when {
                size < 25 -> Straight
                size >= 165 -> Back
                angle < 0 -> if (size < 60) SlightLeft else if (size < 135) Left else SharpLeft
                else -> if (size < 60) SlightRight else if (size < 135) Right else SharpRight
            }
        }
    }
}

data class Guidance(val turn: Turn, val instruction: String, val remainingMetres: Double, val arrived: Boolean)

/**
 * Google-style guidance for walking [route] from [position]: the next manoeuvre and its distance, or
 * arrival once the destination is within [arriveMetres]. Null when the route is too short to follow.
 */
fun guidance(route: List<Place>, position: PlanPoint, pixelsPerMetre: Double, arriveMetres: Double = 3.0): Guidance? {
    if (route.size < 2 || pixelsPerMetre <= 0) return null
    val destination = route.last()
    val progress = walkingProgress(route, position, pixelsPerMetre) ?: return null
    if (position.distance(destination.point) / pixelsPerMetre <= arriveMetres || progress.remainingMetres <= arriveMetres) {
        return Guidance(Turn.Arrive, "You have reached " + destination.name + ".", 0.0, true)
    }
    val index = progress.nextIndex.coerceIn(1, route.lastIndex)
    val metres = maxOf(1, (position.distance(route[index].point) / pixelsPerMetre).roundToInt())
    if (index == route.lastIndex) {
        return Guidance(Turn.Straight, destination.name + " is about " + metres + " m ahead.", progress.remainingMetres, false)
    }
    val turn = Turn.of(turnAngle(legAngle(route[index - 1].point, route[index].point), legAngle(route[index].point, route[index + 1].point)))
    val toward = route[index + 1].name
    val text = if (turn == Turn.Straight) "Go straight for about $metres m, past " + route[index].name + "."
        else "In $metres m, " + turn.words.lowercase() + " towards " + toward + "."
    return Guidance(turn, text, progress.remainingMetres, false)
}
