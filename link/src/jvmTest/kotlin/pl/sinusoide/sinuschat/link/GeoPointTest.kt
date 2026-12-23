package pl.sinusoide.sinuschat.link

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class GeoPointTest {

    private val warsaw = "52.229700, 21.012200"

    @Test
    fun readsWhatPeoplePaste() {
        for (text in listOf(
            "52.2297, 21.0122", "52.2297,21.0122", "52.2297 21.0122", "  52.2297 ; 21.0122 ", "52,2297 21,0122", "52,2297, 21,0122",
            "52.2297 N, 21.0122 E", "52.2297N 21.0122E", "21.0122 E 52.2297 N", "geo:52.2297,21.0122", "geo:52.2297,21.0122?q=52.2297,21.0122",
            "https://www.google.com/maps/@52.2297,21.0122,15z", "https://maps.google.com/?q=52.2297,21.0122",
            "https://www.openstreetmap.org/?mlat=52.2297&mlon=21.0122#map=15/52.2/21.0", "52.2297°, 21.0122°"
        )) assertEquals(warsaw, GeoPoint.parse(text)?.toString(), text)
        assertEquals("52.229722, 21.012222", GeoPoint.parse("52°13'47\"N 21°0'44\"E").toString())
        assertEquals("-33.856784, -70.500000", GeoPoint.parse("33.856784 S, 70.5 W").toString())
        assertEquals("-33.856784, 151.215297", GeoPoint.parse("-33.856784, 151.215297").toString())
        assertEquals("52.000000, 21.000000", GeoPoint.parse("52, 21").toString())
        assertEquals("0.000000, 0.000000", GeoPoint.parse("0 0").toString())
    }

    @Test
    fun refusesTheRest() {
        for (text in listOf(
            "", "Warszawa", "52.2297", "91, 21", "52, 181", "52.2297, 21.0122, 5", "52.2297 N, 21.0122 N", "ul. Długa 5 m. 12",
            "1234", "52.22.97, 21", "https://example.com/", "52°70'0\"N 21°0'0\"E", "+48 600 700", "NaN, NaN", "9".repeat(400)
        )) assertNull(GeoPoint.parse(text), text)
        assertNull(GeoPoint.of(Double.NaN, 0.0))
        assertNull(GeoPoint.of(0.0, Double.POSITIVE_INFINITY))
    }

    @Test
    fun fileNameKeepsThePlace() {
        val p = GeoPoint.of(-0.0000004, -179.9999996)!!
        assertEquals("location_0.000000_-180.000000.png", p.fileName)
        assertEquals(GeoPoint.parse(warsaw), GeoPoint.fromFileName("location_52.229700_21.012200.png"))
        for (name in listOf(null, "location_.png", "zdjecie.png", "location_a_b.png", "location_95.0_1.0.png")) assertNull(GeoPoint.fromFileName(name))
    }

    @Test
    fun frameSurvivesTheLink() {
        val frame = LinkFrame.SendLocation("id", "conv", 52.2297, 21.0122)
        assertEquals(frame, LinkFrame.decode(LinkFrame.encode(frame)))
    }
}
