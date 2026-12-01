package com.safestitch.navigator

import org.junit.Assert.*
import org.junit.Test

class FloorPlanTest {
    private fun place(id: Int, x: Double, y: Double, kind: PlaceKind = PlaceKind.Landmark) =
        Place(id, "P" + id, PlanPoint(x, y), kind)

    @Test fun geographicAlignmentHandlesRotatedDrawingAndDateLine() {
        val first = Coordinates(23.75, 179.99995)
        val second = Coordinates(23.75, -179.99995)
        val a = PlanPoint(100.0, 15.0)
        val b = PlanPoint(100.0, 165.0)
        val alignment = Alignment.geographic(a, b, first, second)
        val mapped = alignment.project(second)!!
        assertEquals(b.x, mapped.x, 0.001)
        assertEquals(b.y, mapped.y, 0.001)
        assertTrue(alignment.project(Coordinates(23.75001, first.longitude))!!.x > a.x)
        assertEquals(a.y, alignment.step(a, 0.0, 1.0).y, 0.001)
        assertThrows(IllegalArgumentException::class.java) { Alignment.geographic(a, b, first, first) }
    }

    @Test fun indoorStepsUseMeasuredScaleAndNorth() {
        val a = PlanPoint(40.0, 80.0)
        val b = PlanPoint(40.0, 180.0)
        val alignment = Alignment.measured(a, b, 10.0, 90.0)
        assertNull(alignment.project(Coordinates(0.0, 0.0)))
        assertEquals(50.0, alignment.step(a, 0.0, 1.0).x, 0.001)
        assertEquals(90.0, alignment.step(a, 90.0, 1.0).y, 0.001)
        assertThrows(IllegalArgumentException::class.java) { Alignment.measured(a, b, 0.0, 90.0) }
    }

    @Test fun routingUsesOnlyAcceptedConnectedLandmarks() {
        val plan = FloorPlan("x", "Example", 101, 101,
            listOf(place(1, 5.0, 5.0), place(2, 10.0, 5.0), place(3, 15.0, 5.0), place(4, 5.0, 80.0),
                place(5, 18.0, 5.0, PlaceKind.FireExit)),
            listOf(Corridor(1, 2), Corridor(2, 3), Corridor(1, 4), Corridor(3, 4), Corridor(3, 5)))
        assertEquals(listOf(1, 2, 3), plan.route(1, 3).map { it.id })
        assertEquals(listOf(3, 2, 1), plan.route(3, 1).map { it.id })
        assertTrue(plan.route(1, 5).isEmpty())
        assertTrue(plan.withoutPlace(2).withoutPlace(4).route(1, 3).isEmpty())
        assertTrue(plan.withoutPlace(2).corridors.none { it.a == 2 || it.b == 2 })
    }

    @Test fun progressFollowsTheBendsOfTheSelectedRoute() {
        val route = listOf(place(1, 0.0, 0.0), place(2, 60.0, 0.0), place(3, 60.0, 80.0))
        val starting = walkingProgress(route, PlanPoint(20.0, 2.0), 2.0)!!
        assertEquals(2, starting.next.id)
        assertEquals(60.0, starting.remainingMetres, .001)
        assertEquals(1.0, starting.offsetMetres, .001)
        val turning = walkingProgress(route, PlanPoint(60.0, 0.0), 2.0)!!
        assertEquals(3, turning.next.id)
        assertEquals(40.0, turning.remainingMetres, .001)
        assertEquals(0.0, walkingProgress(route, route.last().point, 2.0)!!.remainingMetres, .001)
    }

    @Test fun proposalsRespectSinglePixelWallsAndRequireAcceptance() {
        val plan = FloorPlan("x", "X", 101, 101, listOf(place(1, 10.0, 12.0),
            place(2, 35.0, 12.0), place(3, 80.0, 12.0), place(4, 20.0, 12.0, PlaceKind.FloodShelter)))
        val pixels = IntArray(101 * 101) { -1 }
        for (y in 0..100) pixels[y * 101 + 48] = 0xff000000.toInt()
        val proposed = suggestCorridors(plan, pixels)
        assertEquals(listOf(Corridor(1, 2)), proposed)
        assertTrue(plan.route(1, 2).isEmpty())
        val reviewed = plan.copy(corridors = proposed)
        assertEquals(2, reviewed.route(1, 2).size)
        assertTrue(suggestCorridors(reviewed, pixels).isEmpty())
    }

    @Test fun walkingEstimateFollowsCorridorsButCanLeaveThem() {
        // A corridor along y = 100 from x = 0 to x = 400.
        val plan = FloorPlan("m", "M", 500, 500, listOf(place(1, 0.0, 100.0), place(2, 400.0, 100.0)),
            listOf(Corridor(1, 2)))
        // Walking along the corridor with a little heading error stays on it.
        val along = plan.matchStep(PlanPoint(100.0, 100.0), PlanPoint(120.0, 104.0), maxDistance = 30.0)
        assertEquals(120.0, along.x, 1e-9)
        assertEquals(100.0, along.y, 1e-9)
        // Turning into a room (across the corridor) is not pulled back.
        val across = plan.matchStep(PlanPoint(100.0, 100.0), PlanPoint(101.0, 120.0), maxDistance = 30.0)
        assertEquals(PlanPoint(101.0, 120.0), across)
        // Too far from the corridor to belong to it.
        val far = plan.matchStep(PlanPoint(100.0, 150.0), PlanPoint(120.0, 150.0), maxDistance = 30.0)
        assertEquals(PlanPoint(120.0, 150.0), far)
        // A floor without corridors leaves the estimate unchanged.
        val bare = FloorPlan("b", "B", 500, 500)
        assertEquals(PlanPoint(5.0, 5.0), bare.matchStep(PlanPoint(0.0, 0.0), PlanPoint(5.0, 5.0), 30.0))
    }

    @Test fun accelerometerCountsOneStepPerStride() {
        val detector = AccelerometerStepDetector()
        var steps = 0
        var time = 0L
        // Ten strides at about 2 steps a second: a peak near 13 m/s² and a trough near 7 m/s², sampled at 50 Hz.
        repeat(10) {
            for (i in 0 until 25) {
                val wave = 9.81 + 3.2 * kotlin.math.sin(2 * Math.PI * i / 25)
                if (detector.onSample(time, 0f, 0f, wave.toFloat())) steps++
                time += 20_000_000L
            }
        }
        assertEquals(10, steps)
        // Standing still (gravity only, with sensor noise) counts nothing.
        val still = AccelerometerStepDetector()
        var noise = 0
        for (i in 0 until 500) if (still.onSample(i * 20_000_000L, 0.05f, -0.04f, (9.81 + 0.15 * kotlin.math.sin(i * 1.7)).toFloat())) noise++
        assertEquals(0, noise)
    }

    @Test fun libraryGroupsFloorsByBuilding() {
        val ground = FloorPlan("a", "North Campus · Library · Ground", 10, 10, publicationKey = "k1",
            building = "North Campus · Library", level = "Ground")
        val sixth = ground.copy(id = "b", name = "North Campus · Library · Level 6", publicationKey = "k2", level = "Level 6")
        // Downloaded before the service sent building and level.
        val legacy = FloorPlan("c", "North Campus · Science block · Basement", 10, 10, publicationKey = "k3")
        val imported = FloorPlan("d", "Dorm sketch · p. 2", 10, 10)
        val labelled = FloorPlan("e", "First floor", 10, 10, building = "Dormitory")
        assertEquals("North Campus · Science block", legacy.buildingLabel)
        assertEquals("Basement", legacy.floorLabel)
        assertEquals(FloorPlan.LOCAL_BUILDING, imported.buildingLabel)
        assertEquals("Dorm sketch · p. 2", imported.floorLabel)
        val atlas = Atlas("a", listOf(sixth, imported, ground, legacy, labelled))
        assertEquals(listOf("Dormitory", FloorPlan.LOCAL_BUILDING, "North Campus · Library", "North Campus · Science block"),
            atlas.buildings)
        assertEquals(listOf("Level 6", "Ground"), atlas.floorsIn("North Campus · Library").map { it.floorLabel })
    }
}
