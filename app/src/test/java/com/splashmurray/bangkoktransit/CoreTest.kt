package com.splashmurray.bangkoktransit

import com.splashmurray.bangkoktransit.core.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import kotlin.random.Random

class CoreTest {
    companion object {
        private val net by lazy { Network.read(File("src/main/assets/network.bin").inputStream()) }
        private val raw by lazy { Places.read(File("src/main/assets/places.bin").inputStream()) }
        private val places by lazy { raw.withStops(net) }
        private val router by lazy { Router(net, raw.river, streets, transfers) }
        private val streets by lazy { WalkGraph.read(File("src/main/assets/walk.bin").inputStream()) }
        private val transfers by lazy { Transfers.read(File("src/main/assets/transfers.bin").inputStream()) }
        private val centre = LatLon(13.7466, 100.5347)
    }

    private fun q(a: LatLon, b: LatLon, h: Int) = Query(a, b, 20261230, 2, 20261229, h * 3600)
    private fun find(s: String) = places.search(s, centre).first().pos

    @Test fun plusCodes() {
        assertEquals("8FVC9G8F+6X", PlusCode.encode(LatLon(47.365590, 8.524997)))
        assertEquals("8FVC9G8F+6X", PlusCode.recover("9G8F+6X", LatLon(47.4, 8.6)))
        assertEquals("PGXR+4Q", PlusCode.find("PGXR+4Q Bangkok")!!.code)
        assertEquals("Bangkok", PlusCode.find("PGXR+4Q Bangkok")!!.rest)
        assertNull(PlusCode.find("Terminal 21 + Asok"))
        val r = Random(1)
        repeat(20_000) {
            val p = LatLon(r.nextDouble(13.4, 14.2), r.nextDouble(100.2, 100.95))
            assertTrue(Geo.metres(PlusCode.decode(PlusCode.encode(p)), p) < 10)
            assertEquals(PlusCode.encode(p), PlusCode.recover(PlusCode.short(p), centre))
        }
    }

    @Test fun knownTrips() {
        val chatuchak = router.plan(q(find("Siam"), find("Chatuchak Market"), 8))
        assertTrue(chatuchak.any { j -> j.rides.size == 1 && j.rides[0].route.shortName == "Sukhumvit" && j.duration < 45 * 60 })
        // the only way across the river here is a boat (or a long way round)
        val palace = router.plan(q(find("Wat Arun"), find("Grand Palace"), 10))
        assertTrue(palace.first().rides.any { it.route.mode == Mode.BOAT })
        assertTrue(palace.none { it.rides.isEmpty() })
    }

    @Test fun randomTripsJoinUp() {
        val r = Random(7)
        val c = raw.all.filter { it.lat in 13.6..13.9 && it.lon in 100.4..100.7 }
        var found = 0
        repeat(200) {
            val a = c[r.nextInt(c.size)].pos; val b = c[r.nextInt(c.size)].pos
            val js = router.plan(q(a, b, r.nextInt(6, 21)))
            if (js.isNotEmpty()) found++
            for (j in js) {
                var t = j.depart; var at = a
                for (l in j.legs) {
                    val (s, e) = when (l) {
                        is WalkLeg -> l.from to l.to
                        is RideLeg -> net.stops[l.pattern.stops[l.fromIx]].pos to net.stops[l.pattern.stops[l.toIx]].pos
                    }
                    assertTrue(l.start >= t && l.end >= l.start && Geo.metres(at, s) < 1)
                    t = l.end; at = e
                }
                assertTrue(Geo.metres(at, b) < 1)
            }
        }
        println("random trips with a route: $found of 200")
        assertTrue(found > 185)
    }

    @Test fun walksFollowStreets() {
        // Soi Ari to the BTS: down the soi, then along Phahon Yothin
        val ari = router.plan(q(LatLon(13.7815, 100.5410), find("Chatuchak Market"), 9)).first { j -> j.rides.any { it.route.mode == Mode.METRO } }
        val walk = router.directions(ari.legs.first() as WalkLeg)
        assertTrue(walk.exact)
        assertTrue(walk.steps.any { it.text.contains("Phahon Yothin") || it.text.contains("Ari") })
        assertTrue(walk.points.zipWithNext { a, b -> Geo.metres(a, b) }.sum() > Geo.metres(walk.points.first(), walk.points.last()))
        assertEquals("the transfer table was built for this feed", net.feedVersion, transfers.feedVersion)
        assertEquals(net.stops.size, transfers.to.size)

        val r = Random(3); val c = raw.all.filter { it.lat in 13.6..13.9 && it.lon in 100.4..100.7 }
        var n = 0; var exact = 0
        repeat(150) {
            for (j in router.plan(q(c[r.nextInt(c.size)].pos, c[r.nextInt(c.size)].pos, 10)).take(2)) for (l in j.legs) if (l is WalkLeg && l.metres > 15) {
                val w = router.directions(l); n++
                if (w.exact) { exact++; assertTrue("${l.metres} against ${w.metres}", kotlin.math.abs(l.metres - w.metres) < l.metres * 0.05 + 10) }
            }
        }
        println("walks on real streets: $exact of $n")
        assertTrue(exact >= n * 0.99)
    }

    @Test fun addedSongthaewIsUsed() {
        val stops = listOf(CustomStop("Pier", 13.6990, 100.5640), CustomStop("Middle", 13.6890, 100.5610), CustomStop("Temple", 13.6780, 100.5580))
        val n = net.plus(listOf(CustomRoute("x", "Bang Krachao", stops)))
        val js = Router(n, raw.river, streets, transfers).plan(q(LatLon(13.6988, 100.5641), LatLon(13.6782, 100.5581), 9))
        assertTrue(js.any { j -> j.rides.any { it.route.mode == Mode.CUSTOM } })
    }
}
