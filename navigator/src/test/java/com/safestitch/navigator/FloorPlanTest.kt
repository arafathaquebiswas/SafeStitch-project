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

    @Test fun routesReachFireExitsAndFindTheNearestOne() {
        // Corridor 1 - 2 - 3 along y = 100; a west exit next to landmark 1 and an east exit next to landmark 3.
        val plan = FloorPlan("e", "E", 600, 300, listOf(
            place(1, 50.0, 100.0), place(2, 250.0, 100.0), place(3, 450.0, 100.0),
            place(10, 20.0, 100.0, PlaceKind.FireExit), place(11, 500.0, 100.0, PlaceKind.FireExit),
            place(12, 450.0, 250.0, PlaceKind.FireAssembly), place(13, 250.0, 60.0, PlaceKind.Equipment),
        ), listOf(Corridor(1, 2), Corridor(2, 3)))
        assertEquals(listOf(1, 2, 3, 11), plan.routeTo(1, 11).map { it.id })
        assertEquals(listOf(3, 12), plan.routeTo(3, 12).map { it.id })
        assertEquals(listOf(1, 2), plan.routeTo(1, 2).map { it.id })
        assertTrue("Equipment is not a walking destination", plan.routeTo(1, 13).isEmpty())
        assertEquals(10, plan.nearestSafety(1)?.id)   // from the west end
        assertEquals(11, plan.nearestSafety(3)?.id)   // from the east end
        assertEquals(12, plan.nearestSafety(2, PlaceKind.FireAssembly)?.id)
        assertEquals(setOf(10, 11, 12), plan.safetyDestinations.map { it.id }.toSet())
        // A floor without corridors to the exit offers no route.
        assertNull(FloorPlan("x", "X", 100, 100, listOf(place(1, 10.0, 10.0), place(2, 90.0, 90.0),
            place(3, 95.0, 95.0, PlaceKind.FireExit))).nearestSafety(1))
    }

    @Test fun emergencyRouteStartsWhereThePersonIs() {
        val plan = FloorPlan("e", "E", 600, 300, listOf(
            place(1, 50.0, 100.0), place(2, 250.0, 100.0), place(3, 450.0, 100.0),
            place(10, 20.0, 100.0, PlaceKind.FireExit), place(11, 500.0, 100.0, PlaceKind.FireExit),
        ), listOf(Corridor(1, 2), Corridor(2, 3)))
        // Standing between landmarks 2 and 3, the east exit is the closer one.
        val here = PlanPoint(400.0, 100.0)
        val east = plan.nearestSafetyFrom(here)
        assertEquals(YOUR_POSITION_ID, east.first().id)
        assertEquals(here, east.first().point)
        assertEquals(listOf(3, 11), east.drop(1).map { it.id })
        // Near the west end, the west exit.
        assertEquals(listOf(1, 10), plan.nearestSafetyFrom(PlanPoint(70.0, 100.0)).drop(1).map { it.id })
        // Distance left is counted from the person's position (100 px at 10 px per metre).
        assertEquals(10.0, walkingProgress(east, here, 10.0)!!.remainingMetres, 1e-9)
        // No fire exit on the floor: no emergency route.
        assertTrue(FloorPlan("n", "N", 100, 100, listOf(place(1, 1.0, 1.0))).nearestSafetyFrom(PlanPoint(5.0, 5.0)).isEmpty())
    }

    @Test fun turnByTurnGuidanceArrivalAndRerouting() {
        // A corridor running north (up the drawing): L1 at the bottom, L2 in the middle, L3 at the top.
        // The exit is east of L2, so walking north the way out is a right turn at L2. 10 px = 1 m.
        val plan = FloorPlan("g", "G", 300, 600, listOf(
            place(1, 100.0, 500.0), place(2, 100.0, 300.0), place(3, 100.0, 100.0),
            place(9, 150.0, 300.0, PlaceKind.FireExit),
        ), listOf(Corridor(1, 2), Corridor(2, 3)))
        val start = PlanPoint(100.0, 480.0)
        val route = plan.routeFrom(start, 9)
        assertEquals(listOf(YOUR_POSITION_ID, 2, 9), route.map { it.id })
        val first = guidance(route, start, 10.0)!!
        assertEquals(Turn.Right, first.turn)
        assertEquals("In 18 m, turn right towards P9.", first.instruction)
        // Just before the turn, the exit is announced as straight ahead.
        val close = PlanPoint(100.0, 305.0)
        assertEquals("P9 is about 5 m ahead.", guidance(plan.routeFrom(close, 9), close, 10.0)!!.instruction)
        // Within the arrival radius: arrived.
        val atExit = PlanPoint(148.0, 300.0)
        val arrived = guidance(plan.routeFrom(atExit, 9), atExit, 10.0, arriveMetres = 3.0)!!
        assertTrue(arrived.arrived)
        assertEquals("You have reached P9.", arrived.instruction)
        // On the last stretch (past L2, closer to the exit than L2 is): straight to the exit, not back.
        assertEquals(listOf(YOUR_POSITION_ID, 9), plan.routeFrom(PlanPoint(140.0, 300.0), 9).map { it.id })
        // Wandering into a room off the corridor: the new way starts from there and goes back via L2.
        val inRoom = PlanPoint(40.0, 200.0)
        assertEquals(listOf(YOUR_POSITION_ID, 2, 9), plan.routeFrom(inRoom, 9).map { it.id })
        assertEquals(PlanPoint(40.0, 200.0), plan.routeFrom(inRoom, 9).first().point)
        // Turn words and angle wrap-around.
        assertEquals(Turn.Straight, Turn.of(10.0))
        assertEquals(Turn.SlightRight, Turn.of(40.0))
        assertEquals(Turn.Left, Turn.of(-90.0))
        assertEquals(Turn.Back, Turn.of(178.0))
        assertEquals(20.0, turnAngle(350.0, 10.0), 1e-9)
        assertEquals(-20.0, turnAngle(10.0, 350.0), 1e-9)
        assertEquals(90.0, legAngle(PlanPoint(0.0, 0.0), PlanPoint(5.0, 0.0)), 1e-9)   // east on the drawing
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
