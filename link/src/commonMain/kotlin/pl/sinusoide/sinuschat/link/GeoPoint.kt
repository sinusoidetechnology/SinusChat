package pl.sinusoide.sinuschat.link

import kotlin.math.abs
import kotlin.math.roundToLong

class GeoPoint private constructor(val lat: Double, val lon: Double) {

    val latText: String get() = fixed(lat)
    val lonText: String get() = fixed(lon)
    val fileName: String get() = "$PREFIX${latText}_$lonText$SUFFIX"

    override fun toString(): String = "$latText, $lonText"

    override fun equals(other: Any?): Boolean = other is GeoPoint && other.toString() == toString()

    override fun hashCode(): Int = toString().hashCode()

    companion object {
        private const val PREFIX = "location_"
        private const val SUFFIX = ".png"
        private const val SCALE = 1_000_000L
        private const val MAX_TEXT = 300

        private val osm = Regex("mlat=(-?\\d{1,3}(?:\\.\\d+)?)&mlon=(-?\\d{1,3}(?:\\.\\d+)?)")
        private val inLink = Regex("(-?\\d{1,3}\\.\\d+)(?:,|%2C)\\s*(-?\\d{1,3}\\.\\d+)", RegexOption.IGNORE_CASE)
        private val degrees = Regex(
            "(-?\\d{1,3}(?:[.,]\\d+)?)\\s*°\\s*(?:(\\d{1,2}(?:[.,]\\d+)?)\\s*['′’]\\s*)?(?:(\\d{1,2}(?:[.,]\\d+)?)\\s*(?:[\"″”]|'')\\s*)?([NSEWnsew])?"
        )
        private val dotted = Regex("(-?\\d{1,3}(?:\\.\\d+)?)\\s*([NSEWnsew])?")
        private val comma = Regex("(-?\\d{1,3}(?:,\\d+)?)\\s*([NSEWnsew])?")

        fun of(lat: Double, lon: Double): GeoPoint? =
            if (lat.isFinite() && lon.isFinite() && lat in -90.0..90.0 && lon in -180.0..180.0) GeoPoint(lat, lon) else null

        fun fromFileName(name: String?): GeoPoint? {
            if (name == null || !name.startsWith(PREFIX)) return null
            val parts = name.removePrefix(PREFIX).removeSuffix(SUFFIX).split("_")
            if (parts.size != 2) return null
            return of(parts[0].toDoubleOrNull() ?: return null, parts[1].toDoubleOrNull() ?: return null)
        }

        fun parse(raw: String): GeoPoint? {
            val text = raw.trim().replace('−', '-')
            if (text.isEmpty() || text.length > MAX_TEXT) return null
            if (text.contains("://")) {
                val hit = osm.find(text) ?: inLink.find(text) ?: return null
                return of(hit.groupValues[1].toDouble(), hit.groupValues[2].toDouble())
            }
            val plain = if (text.startsWith("geo:", ignoreCase = true)) text.drop(4).substringBefore('?').substringBefore(';') else text
            if ('°' in plain) return pair(plain, degrees) { g ->
                val sign = if (g[1].startsWith("-")) -1 else 1
                val minutes = number(g[2])
                val seconds = number(g[3])
                if (minutes >= 60 || seconds >= 60) null else sign * (abs(number(g[1])) + minutes / 60 + seconds / 3600) to g[4]
            }
            return pair(plain, if ('.' in plain) dotted else comma) { g -> number(g[1]) to g[2] }
        }

        private fun number(text: String): Double = if (text.isEmpty()) 0.0 else text.replace(',', '.').toDouble()

        private fun pair(text: String, pattern: Regex, read: (List<String>) -> Pair<Double, String>?): GeoPoint? {
            val hits = pattern.findAll(text).toList()
            if (hits.size != 2) return null
            if (text.removeRange(hits[1].range).removeRange(hits[0].range).any { !it.isWhitespace() && it != ',' && it != ';' }) return null
            if (hits[0].range.last + 1 == hits[1].range.first && !hits[0].value.last().isLetter() && !hits[0].value.last().isWhitespace()) return null
            val a = read(hits[0].groupValues) ?: return null
            val b = read(hits[1].groupValues) ?: return null
            val sideA = a.second.uppercase()
            val sideB = b.second.uppercase()
            fun turned(value: Double, side: String) = if (side == "S" || side == "W") -abs(value) else value
            val first = turned(a.first, sideA)
            val second = turned(b.first, sideB)
            val firstEast = sideA == "E" || sideA == "W"
            val secondEast = sideB == "E" || sideB == "W"
            if (sideA.isNotEmpty() && sideB.isNotEmpty() && firstEast == secondEast) return null
            val swap = firstEast || (sideB.isNotEmpty() && !secondEast)
            return if (swap) of(second, first) else of(first, second)
        }

        private fun fixed(value: Double): String {
            val whole = (abs(value) * SCALE).roundToLong()
            val sign = if (value < 0 && whole > 0) "-" else ""
            return sign + (whole / SCALE) + "." + (whole % SCALE).toString().padStart(6, '0')
        }
    }
}
