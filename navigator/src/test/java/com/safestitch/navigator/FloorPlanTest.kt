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

    // 10 drawing pixels to a metre: people join corridors within 30 px, safety markers within 50 px.
    private val tenPerMetre = Alignment(PlanPoint(0.0, 0.0), 10.0, 0.0)

    @Test fun routesReachFireExitsAndFindTheNearestOne() {
        // Corridor 1 - 2 - 3 along y = 100; a west exit next to landmark 1 and an east exit next to landmark 3.
        val plan = FloorPlan("e", "E", 600, 300, listOf(
            place(1, 50.0, 100.0), place(2, 250.0, 100.0), place(3, 450.0, 100.0),
            place(10, 20.0, 100.0, PlaceKind.FireExit), place(11, 500.0, 100.0, PlaceKind.FireExit),
            place(12, 450.0, 140.0, PlaceKind.FireAssembly), place(13, 250.0, 60.0, PlaceKind.Equipment),
        ), listOf(Corridor(1, 2), Corridor(2, 3)), alignment = tenPerMetre)
        assertEquals(listOf(1, 2, 3, 11), plan.routeTo(1, 11).map { it.id })
        assertEquals(listOf(3, 12), plan.routeTo(3, 12).map { it.id })
        assertEquals(listOf(1, 2), plan.routeTo(1, 2).map { it.id })
        assertTrue("Equipment is not a walking destination", plan.routeTo(1, 13).isEmpty())
        assertEquals(10, plan.nearestSafety(1)?.id)   // from the west end
        assertEquals(11, plan.nearestSafety(3)?.id)   // from the east end
        assertEquals(12, plan.nearestSafety(2, PlaceKind.FireAssembly)?.id)
        assertEquals(setOf(10, 11, 12), plan.safetyDestinations.map { it.id }.toSet())
        assertTrue(plan.unattachedSafetyMarkers().isEmpty())
        // A floor without corridors to the exit offers no route.
        assertNull(FloorPlan("x", "X", 100, 100, listOf(place(1, 10.0, 10.0), place(2, 90.0, 90.0),
            place(3, 95.0, 95.0, PlaceKind.FireExit))).nearestSafety(1))
    }

    @Test fun emergencyRouteStartsWhereThePersonIs() {
        val plan = FloorPlan("e", "E", 600, 300, listOf(
            place(1, 50.0, 100.0), place(2, 250.0, 100.0), place(3, 450.0, 100.0),
            place(10, 20.0, 100.0, PlaceKind.FireExit), place(11, 500.0, 100.0, PlaceKind.FireExit),
        ), listOf(Corridor(1, 2), Corridor(2, 3)), alignment = tenPerMetre)
        // Standing between landmarks 2 and 3, the east exit is the closer one.
        val here = PlanPoint(400.0, 100.0)
        val east = plan.nearestSafetyFrom(here).stops
        assertEquals(YOUR_POSITION_ID, east.first().id)
        assertEquals(here, east.first().point)
        assertEquals(listOf(3, 11), east.drop(1).map { it.id })
        // Near the west end, the west exit.
        assertEquals(listOf(1, 10), plan.nearestSafetyFrom(PlanPoint(70.0, 100.0)).stops.drop(1).map { it.id })
        // Distance left is counted from the person's position (100 px at 10 px per metre).
        assertEquals(10.0, walkingProgress(east, here, 10.0)!!.remainingMetres, 1e-9)
        // No fire exit on the floor: no emergency route, and the reason says so.
        assertEquals(RouteResult.Unavailable(NoRoute.NoExits),
            FloorPlan("n", "N", 100, 100, listOf(place(1, 1.0, 1.0))).nearestSafetyFrom(PlanPoint(5.0, 5.0)))
    }

    @Test fun turnByTurnGuidanceArrivalAndRerouting() {
        // A corridor running north (up the drawing): L1 at the bottom, L2 in the middle, L3 at the top.
        // The exit is east of L2, so walking north the way out is a right turn at L2. 10 px = 1 m.
        val plan = FloorPlan("g", "G", 300, 600, listOf(
            place(1, 100.0, 500.0), place(2, 100.0, 300.0), place(3, 100.0, 100.0),
            place(9, 150.0, 300.0, PlaceKind.FireExit),
        ), listOf(Corridor(1, 2), Corridor(2, 3)), alignment = tenPerMetre)
        val start = PlanPoint(100.0, 480.0)
        val route = plan.routeFrom(start, 9).stops
        assertEquals(listOf(YOUR_POSITION_ID, 2, 9), route.map { it.id })
        val first = guidance(route, start, 10.0)!!
        assertEquals(Turn.Right, first.turn)
        assertEquals("In 18 m, turn right towards P9.", first.instruction)
        // Just before the turn, the exit is announced as straight ahead.
        val close = PlanPoint(100.0, 305.0)
        assertEquals("P9 is about 5 m ahead.", guidance(plan.routeFrom(close, 9).stops, close, 10.0)!!.instruction)
        // Within the arrival radius: arrived.
        val atExit = PlanPoint(148.0, 300.0)
        val arrived = guidance(plan.routeFrom(atExit, 9).stops, atExit, 10.0, arriveMetres = 3.0)!!
        assertTrue(arrived.arrived)
        assertEquals("You have reached P9.", arrived.instruction)
        // Right beside the exit (1 m away, nothing in between): straight to it, not back to the corridor.
        assertEquals(listOf(YOUR_POSITION_ID, 9), plan.routeFrom(PlanPoint(140.0, 300.0), 9).stops.map { it.id })
        // Two metres off the corridor: the route first joins the corridor at the nearest point, then follows it.
        val beside = plan.routeFrom(PlanPoint(80.0, 200.0), 9).stops
        assertEquals(listOf(YOUR_POSITION_ID, START_ACCESS_ID, 2, 9), beside.map { it.id })
        assertEquals(PlanPoint(100.0, 200.0), beside[1].point)
        // Six metres into a room off the corridor: no straight line back through the room; the reason is given.
        assertEquals(RouteResult.Unavailable(NoRoute.StartOffCorridor), plan.routeFrom(PlanPoint(40.0, 200.0), 9))
        // Turn words and angle wrap-around.
        assertEquals(Turn.Straight, Turn.of(10.0))
        assertEquals(Turn.SlightRight, Turn.of(40.0))
        assertEquals(Turn.Left, Turn.of(-90.0))
        assertEquals(Turn.Back, Turn.of(178.0))
        assertEquals(20.0, turnAngle(350.0, 10.0), 1e-9)
        assertEquals(-20.0, turnAngle(10.0, 350.0), 1e-9)
        assertEquals(90.0, legAngle(PlanPoint(0.0, 0.0), PlanPoint(5.0, 0.0)), 1e-9)   // east on the drawing
    }

    /** A white drawing [w] x [h] with dark lines drawn by [draw] (x, y pairs to paint). */
    private fun drawing(w: Int, h: Int, draw: (paint: (Int, Int) -> Unit) -> Unit): IntArray {
        val pixels = IntArray(w * h) { -1 }
        draw { x, y -> if (x in 0 until w && y in 0 until h) pixels[y * w + x] = 0xff41554c.toInt() }
        return pixels
    }

    private fun wall(paint: (Int, Int) -> Unit, x1: Int, y1: Int, x2: Int, y2: Int, thickness: Int = 3) {
        for (x in minOf(x1, x2)..maxOf(x1, x2)) for (y in minOf(y1, y2)..maxOf(y1, y2))
            for (t in 0 until thickness) if (x1 == x2) paint(x + t, y) else paint(x, y + t)
    }

    @Test fun aWallBetweenThePersonAndTheCorridorBlocksTheRoute() {
        // Corridor along y = 100 to an exit at the east end. A wall runs along y = 85, 1.5 m north of it.
        val plan = FloorPlan("w", "W", 300, 200, listOf(place(1, 20.0, 100.0), place(2, 260.0, 100.0),
            place(9, 280.0, 100.0, PlaceKind.FireExit)), listOf(Corridor(1, 2)), alignment = tenPerMetre)
        val pixels = drawing(300, 200) { wall(it, 0, 85, 299, 85) }
        val walls = DrawingWalls.of(300, 200, pixels)
        val rules = plan.routeRules(walls)
        val behindWall = PlanPoint(100.0, 75.0)   // 2.5 m from the corridor, on the far side of the wall
        assertEquals(RouteResult.Unavailable(NoRoute.StartOffCorridor), plan.nearestSafetyFrom(behindWall, rules = rules))
        // The same spot with no wall drawn would be joined to the corridor: it is the wall that stops it.
        assertTrue(plan.nearestSafetyFrom(behindWall) is RouteResult.Found)
        // On the corridor side of the wall the route is found, and its first leg crosses no wall.
        val inCorridor = plan.nearestSafetyFrom(PlanPoint(100.0, 94.0), rules = rules).stops
        assertEquals(listOf(YOUR_POSITION_ID, START_ACCESS_ID, 2, 9), inCorridor.map { it.id })
        assertFalse(walls.blocked(inCorridor[0].point, inCorridor[1].point))
        // Right next to the exit, but with a wall in between: no straight line to it.
        val plan2 = plan.copy(places = plan.places.map { if (it.id == 9) it.copy(point = PlanPoint(200.0, 70.0)) else it })
        val besideExit = PlanPoint(200.0, 98.0)  // 2.8 m from the exit, which is behind the wall
        assertEquals(RouteResult.Unavailable(NoRoute.DestinationOffCorridor), plan2.routeFrom(besideExit, 9, plan2.routeRules(walls)))
        assertEquals(listOf(YOUR_POSITION_ID, 9), plan2.routeFrom(besideExit, 9).stops.map { it.id })   // only without the wall
        // A position outside the drawing is never routed.
        assertEquals(RouteResult.Unavailable(NoRoute.OutsideFloor), plan.routeFrom(PlanPoint(-5.0, 100.0), 9, rules))
    }

    @Test fun exitsTooFarFromACorridorOrBehindAWallAreNotRoutedTo() {
        val plan = FloorPlan("x", "X", 400, 300, listOf(
            place(1, 20.0, 100.0), place(2, 380.0, 100.0),
            place(10, 100.0, 140.0, PlaceKind.FireExit),    // 4 m south of the corridor, behind a wall
            place(11, 200.0, 160.0, PlaceKind.FireExit),    // 6 m south of the corridor: too far
            place(12, 300.0, 140.0, PlaceKind.FireExit),    // 4 m south, clear, drawn on its door frame
        ), listOf(Corridor(1, 2)), alignment = tenPerMetre)
        val pixels = drawing(400, 300) { paint ->
            wall(paint, 60, 120, 140, 120)                  // wall between the corridor and exit 10
            wall(paint, 290, 141, 310, 141)                 // door frame drawn under exit 12
        }
        val walls = DrawingWalls.of(400, 300, pixels)
        val rules = plan.routeRules(walls)
        assertEquals(listOf(10, 11), plan.unattachedSafetyMarkers(rules).map { it.id })
        assertTrue(plan.routeTo(1, 10, rules).isEmpty())
        assertTrue(plan.routeTo(1, 11, rules).isEmpty())
        assertEquals(listOf(1, END_ACCESS_ID, 12), plan.routeTo(1, 12, rules).map { it.id })
        assertEquals(12, plan.nearestSafety(1, rules = rules)?.id)
        // Without exit 12 the floor has no reachable exit, and the reason is the exits, not the person.
        val noExit = plan.withoutPlace(12)
        assertNull(noExit.nearestSafety(1, rules = noExit.routeRules(walls)))
        assertEquals(RouteResult.Unavailable(NoRoute.DestinationOffCorridor),
            noExit.nearestSafetyFrom(PlanPoint(200.0, 100.0), rules = noExit.routeRules(walls)))
    }

    @Test fun disconnectedCorridorsGiveNoRoute() {
        // Two separate corridor pieces: 1 - 2 in the west, 3 - 4 in the east, with an exit at the east end.
        val plan = FloorPlan("d", "D", 500, 200, listOf(
            place(1, 20.0, 100.0), place(2, 200.0, 100.0), place(3, 300.0, 100.0), place(4, 480.0, 100.0),
            place(9, 490.0, 100.0, PlaceKind.FireExit),
        ), listOf(Corridor(1, 2), Corridor(3, 4)), alignment = tenPerMetre)
        assertEquals(RouteResult.Unavailable(NoRoute.NotConnected), plan.nearestSafetyFrom(PlanPoint(100.0, 100.0)))
        assertTrue(plan.routeTo(1, 9).isEmpty())
        assertNull(plan.nearestSafety(1))
        // Standing on the eastern piece the exit is reachable.
        assertEquals(listOf(YOUR_POSITION_ID, 4, 9), plan.nearestSafetyFrom(PlanPoint(400.0, 100.0)).stops.map { it.id })
        // Corridors that name a safety marker or a missing place are not walkways.
        val odd = plan.copy(corridors = plan.corridors + Corridor(2, 9) + Corridor(2, 77))
        assertEquals(RouteResult.Unavailable(NoRoute.NotConnected), odd.nearestSafetyFrom(PlanPoint(100.0, 100.0)))
        // A floor with no corridors at all says so.
        assertEquals(RouteResult.Unavailable(NoRoute.NoCorridors),
            plan.copy(corridors = emptyList()).nearestSafetyFrom(PlanPoint(100.0, 100.0)))
    }

    @Test fun aClosedCorridorReroutesOrLeavesNoRoute() {
        // A square of corridors: 1 (NW) - 2 (NE) - 3 (SE) - 4 (SW) - 1, and a short one from 3 to the exit door 5.
        val plan = FloorPlan("b", "B", 400, 400, listOf(
            place(1, 50.0, 50.0), place(2, 350.0, 50.0), place(3, 350.0, 250.0), place(4, 50.0, 350.0),
            place(5, 360.0, 250.0), place(9, 370.0, 250.0, PlaceKind.FireExit),
        ), listOf(Corridor(1, 2), Corridor(2, 3), Corridor(3, 4), Corridor(1, 4), Corridor(3, 5)), alignment = tenPerMetre)
        val here = PlanPoint(60.0, 50.0)
        assertEquals(listOf(2, 3, 5, 9), plan.nearestSafetyFrom(here).stops.drop(1).filterNot { isVirtualStop(it.id) }.map { it.id })
        // Taking the 2 - 3 corridor out of the plan (a blocked path) gives the way round by 4.
        val blocked = plan.copy(corridors = plan.corridors - Corridor(2, 3))
        assertEquals(listOf(1, 4, 3, 5, 9), blocked.nearestSafetyFrom(here).stops.drop(1).filterNot { isVirtualStop(it.id) }.map { it.id })
        // Both ways blocked: no route, and no straight line across the middle.
        val cut = blocked.copy(corridors = blocked.corridors - Corridor(3, 4))
        assertEquals(RouteResult.Unavailable(NoRoute.NotConnected), cut.nearestSafetyFrom(here))
        assertTrue(cut.nearestSafetyFrom(here).stops.isEmpty())
    }

    /** A copy of the built-in example floor and its drawing: rooms off a central corridor, walls 6 px thick. */
    private fun exampleFloor(): Pair<FloorPlan, IntArray> {
        val plan = FloorPlan("sample", "Example", 1000, 640, listOf(
            Place(1, "Entrance", PlanPoint(110.0, 316.0)), Place(2, "West junction", PlanPoint(245.0, 316.0)),
            Place(3, "Design studio", PlanPoint(245.0, 171.0)), Place(4, "East junction", PlanPoint(745.0, 316.0)),
            Place(5, "Seminar room", PlanPoint(745.0, 472.0)), Place(6, "Library", PlanPoint(745.0, 171.0)),
            Place(7, "Example fire exit", PlanPoint(922.0, 316.0), PlaceKind.FireExit),
            Place(8, "East exit door", PlanPoint(905.0, 316.0)),
        ), listOf(Corridor(1, 2), Corridor(2, 3), Corridor(2, 4), Corridor(4, 5), Corridor(4, 6), Corridor(4, 8)),
            alignment = Alignment(PlanPoint(110.0, 316.0), 28.0, 0.0))
        val pixels = drawing(1000, 640) { paint ->
            // Lines 6 px wide centred on the wall, as the app draws them.
            fun w(x1: Int, y1: Int, x2: Int, y2: Int) {
                if (y1 == y2) for (x in x1..x2) for (y in y1 - 3..y1 + 3) paint(x, y)
                else for (x in x1 - 3..x1 + 3) for (y in y1..y2) paint(x, y)
            }
            w(65, 75, 935, 75); w(65, 565, 935, 565)
            for (x in listOf(65, 935)) { w(x, 75, x, 292); w(x, 341, x, 565) }
            for (y in listOf(270, 365)) { w(65, y, 219, y); w(272, y, 719, y); w(771, y, 935, y) }
            w(500, 75, 500, 270); w(500, 365, 500, 565)
        }
        return plan to pixels
    }

    @Test fun everyLegFollowsACorridorOrIsAShortClearStretch() {
        val (plan, pixels) = exampleFloor()
        val walls = DrawingWalls.of(plan.width, plan.height, pixels)
        val rules = plan.routeRules(walls)
        assertTrue("The example exit is joined to the corridor", plan.unattachedSafetyMarkers(rules).isEmpty())
        assertTrue("No marked link crosses a wall", plan.corridorsCrossingDrawing(walls).isEmpty())
        val byId = plan.landmarks.associateBy { it.id }
        val segments = plan.corridors.map { byId.getValue(it.a).point to byId.getValue(it.b).point }
        fun onCorridor(p: PlanPoint, q: PlanPoint, tolerance: Double = 0.5) = segments.any { (a, b) ->
            p.distance(closestOnSegment(p, a, b)) < tolerance && q.distance(closestOnSegment(q, a, b)) < 0.5
        }
        // A position this close to a corridor is treated as on it (no separate joining stop).
        val onLine = plan.metreInPixels * 0.3 + 1e-9
        var found = 0
        var refused = 0
        for (x in 70..930 step 20) for (y in 80..560 step 20) {
            val here = PlanPoint(x.toDouble(), y.toDouble())
            when (val result = plan.nearestSafetyFrom(here, rules = rules)) {
                is RouteResult.Found -> {
                    found++
                    val stops = result.stops
                    assertEquals(7, stops.last().id)
                    stops.zipWithNext().forEachIndexed { i, (p, q) ->
                        val first = i == 0
                        val last = i == stops.size - 2
                        val ok = onCorridor(p.point, q.point, if (first) onLine else 0.5) ||
                            first && p.point.distance(q.point) <= rules.personReach + 1e-9 &&
                                !walls.blocked(p.point, q.point, ignoreNearB = if (q.kind == PlaceKind.FireExit) rules.markerSlack else 0.0) ||
                            last && p.point.distance(q.point) <= rules.markerReach + 1e-9 && !walls.blocked(p.point, q.point, ignoreNearB = rules.markerSlack)
                        assertTrue("Leg ${p.name} -> ${q.name} from $here leaves the corridors", ok)
                    }
                }
                is RouteResult.Unavailable -> refused++
            }
        }
        assertTrue(found > 0 && refused > 0)
        // Deep inside the library, far from its corridor: refused, not a line through the room walls.
        assertEquals(RouteResult.Unavailable(NoRoute.StartOffCorridor), plan.nearestSafetyFrom(PlanPoint(600.0, 150.0), rules = rules))
        // Inside the library, 2 m from the corridor but with the library wall in between: refused.
        assertEquals(RouteResult.Unavailable(NoRoute.StartOffCorridor), plan.nearestSafetyFrom(PlanPoint(400.0, 262.0), rules = rules))
        // In the main corridor: the route runs along it to the exit door and out.
        assertEquals(listOf(4, 8, 7), plan.nearestSafetyFrom(PlanPoint(400.0, 316.0), rules = rules).stops
            .filterNot { isVirtualStop(it.id) }.map { it.id })
    }

    @Test fun routerStopIdsNeverMatchEquipmentPins() {
        // The campus service gives equipment pins negative ids (-1, -2, ...); only the reserved ids are router stops.
        assertFalse(isVirtualStop(-1))
        assertFalse(isVirtualStop(-1000))
        assertTrue(isVirtualStop(YOUR_POSITION_ID))
        assertTrue(isVirtualStop(START_ACCESS_ID))
        assertTrue(isVirtualStop(END_ACCESS_ID))
    }

    @Test fun linksThroughWallsAreFlaggedForReview() {
        val plan = FloorPlan("c", "C", 300, 200, listOf(place(1, 20.0, 50.0), place(2, 280.0, 50.0),
            place(3, 20.0, 150.0), place(4, 280.0, 150.0)), listOf(Corridor(1, 2), Corridor(3, 4)), alignment = tenPerMetre)
        val pixels = drawing(300, 200) { wall(it, 150, 0, 150, 100) }   // a wall across the top link only
        assertEquals(listOf(Corridor(1, 2)), plan.corridorsCrossingDrawing(DrawingWalls.of(300, 200, pixels)))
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

    @Test fun liveDotWalksFreelyInsideTheFixCircleAndIsPulledBackOutsideIt() {
        // 20 px per metre, phone fix at (100, 100) with ±5 m accuracy: a 100 px circle.
        val fix = PlanPoint(100.0, 100.0)
        val radius = 5 * 20.0
        // Walked 4 m forwards while the fix stayed put: the dot keeps its place.
        assertEquals(PlanPoint(100.0, 20.0), keepWithin(PlanPoint(100.0, 20.0), fix, radius))
        // Turned around and walked back past the fix: still inside, still free.
        assertEquals(PlanPoint(100.0, 160.0), keepWithin(PlanPoint(100.0, 160.0), fix, radius))
        // 10 m away: moved straight back onto the edge of the circle, in the same direction.
        val pulled = keepWithin(PlanPoint(100.0, -100.0), fix, radius)
        assertEquals(100.0, pulled.x, 1e-9)
        assertEquals(0.0, pulled.y, 1e-9)
        val diagonal = keepWithin(PlanPoint(400.0, 500.0), fix, radius)
        assertEquals(radius, diagonal.distance(fix), 1e-9)
        assertEquals(160.0, diagonal.x, 1e-9)
        assertEquals(180.0, diagonal.y, 1e-9)
        // A fix with no spread places the dot on the fix.
        assertEquals(fix, keepWithin(PlanPoint(130.0, 100.0), fix, 0.0))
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
