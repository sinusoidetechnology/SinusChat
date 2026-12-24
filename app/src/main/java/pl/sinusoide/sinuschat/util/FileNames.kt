package pl.sinusoide.sinuschat.util

object FileNames {

    private const val MAX = 120
    private val unsafe = Regex("[\\\\/:*?\"<>|\\p{Cntrl}\\u061C\\u200E\\u200F\\u202A-\\u202E\\u2066-\\u2069]")

    fun clean(name: String?, fallback: String = "plik"): String =
        name.orEmpty().replace(unsafe, "_").trim().takeLast(MAX).trimStart('.', ' ').ifBlank { fallback }
}
