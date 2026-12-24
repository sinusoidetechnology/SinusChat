package pl.sinusoide.sinuschat.util

object OwnUri {

    private const val SEALED = ".media"

    fun isOwn(authority: String?, pkg: String): Boolean {
        val host = authority?.substringAfterLast('@') ?: return false
        return host == pkg || host.startsWith("$pkg.")
    }

    fun isGuessable(authority: String?, pkg: String): Boolean =
        isOwn(authority, pkg) && authority!!.substringAfterLast('@') != pkg + SEALED
}
