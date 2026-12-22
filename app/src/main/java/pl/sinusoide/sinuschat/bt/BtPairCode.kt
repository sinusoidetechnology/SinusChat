package pl.sinusoide.sinuschat.bt

object BtPairCode {

    private const val PREFIX = "sinuschat-bt:1:"

    @Volatile var nfcPayload: String? = null

    fun encode(myHash: String, nonce: ByteArray): String =
        PREFIX + myHash + ":" + nonce.joinToString("") { "%02x".format(it) }

    fun decode(raw: String): Pair<String, ByteArray>? {
        if (!raw.startsWith(PREFIX)) return null
        val parts = raw.removePrefix(PREFIX).split(':')
        if (parts.size != 2) return null
        val hash = parts[0].takeIf { it.length in 16..128 && it.all { c -> c.isLetterOrDigit() } } ?: return null
        val hex = parts[1].takeIf { it.length == 32 && it.all { c -> c in '0'..'9' || c in 'a'..'f' } } ?: return null
        return hash to ByteArray(16) { i -> hex.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
    }
}
