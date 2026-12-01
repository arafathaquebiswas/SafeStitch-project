package com.safestitch.navigator

import kotlinx.serialization.Serializable
import java.util.PriorityQueue
import kotlin.math.*

@Serializable
data class PlanPoint(val x: Double, val y: Double) {
    fun distance(other: PlanPoint) = hypot(other.x - x, other.y - y)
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

data class RouteProgress(val next: Place, val remainingMetres: Double, val offsetMetres: Double)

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
            val next = if (atTurn && i + 2 <= route.lastIndex) route[i + 2] else route[i + 1]
            closest = RouteProgress(next, (remaining - t * length).coerceAtLeast(0.0) / pixelsPerMetre, offset)
        }
        remaining -= length
    }
    return closest
}

// Only propose short, straight links between user-placed landmarks. Text, shadows and
// furniture can look like walls, and blank paper can look like a corridor. The editor
// shows these separately until the user explicitly accepts them.
fun suggestCorridors(floor: FloorPlan, pixels: IntArray): List<Corridor> {
    require(pixels.size == floor.width * floor.height)
    val landmarks = floor.landmarks
    val result = linkedSetOf<Corridor>()
    fun clear(a: PlanPoint, b: PlanPoint): Boolean {
        val steps = ceil(max(abs(a.x - b.x), abs(a.y - b.y))).toInt().coerceAtLeast(1)
        for (i in 0..steps) {
            val t = i.toDouble() / steps
            val x = (a.x + (b.x - a.x) * t).roundToInt().coerceIn(0, floor.width - 1)
            val y = (a.y + (b.y - a.y) * t).roundToInt().coerceIn(0, floor.height - 1)
            for (dy in -1..1) for (dx in -1..1) {
                val column = (x + dx).coerceIn(0, floor.width - 1)
                val row = (y + dy).coerceIn(0, floor.height - 1)
                val rgb = pixels[row * floor.width + column]
                val luminance = 299 * ((rgb ushr 16) and 255) + 587 * ((rgb ushr 8) and 255) + 114 * (rgb and 255)
                if (luminance < 195000) return false
            }
        }
        return true
    }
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
