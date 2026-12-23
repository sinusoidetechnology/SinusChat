package pl.sinusoide.sinuschat.link

import kotlin.io.encoding.Base64

object PictureCheck {

    private val PNG = intArrayOf(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)

    class Size(val width: Int, val height: Int)

    fun decode(data: String, maxBytes: Int, maxSide: Int): ByteArray? {
        if (data.isEmpty() || data.length > maxBytes / 3 * 4 + 8) return null
        val bytes = runCatching { Base64.decode(data) }.getOrNull() ?: return null
        if (bytes.size > maxBytes) return null
        val size = size(bytes) ?: return null
        return bytes.takeIf { size.width in 1..maxSide && size.height in 1..maxSide }
    }

    fun isPhoto(b: ByteArray?): Boolean = b != null && jpeg(b) != null

    fun size(b: ByteArray): Size? = png(b) ?: jpeg(b)

    private fun at(b: ByteArray, i: Int) = b[i].toInt() and 0xFF

    private fun two(b: ByteArray, i: Int) = (at(b, i) shl 8) or at(b, i + 1)

    private fun four(b: ByteArray, i: Int) = (two(b, i) shl 16) or two(b, i + 2)

    private fun png(b: ByteArray): Size? {
        if (b.size < 24 || PNG.indices.any { at(b, it) != PNG[it] }) return null
        if (b.decodeToString(12, 16) != "IHDR") return null
        return Size(four(b, 16), four(b, 20))
    }

    private fun jpeg(b: ByteArray): Size? {
        if (b.size < 4 || two(b, 0) != 0xFFD8) return null
        var i = 2
        while (i + 9 <= b.size) {
            if (at(b, i) != 0xFF) return null
            val marker = at(b, i + 1)
            if (marker == 0xFF) { i++; continue }
            if (marker in 0xC0..0xCF && marker != 0xC4 && marker != 0xC8 && marker != 0xCC)
                return Size(two(b, i + 7), two(b, i + 5))
            val length = two(b, i + 2)
            if (length < 2 || marker == 0xDA || marker == 0xD9) return null
            i += 2 + length
        }
        return null
    }
}
