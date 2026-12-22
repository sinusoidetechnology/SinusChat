package pl.sinusoide.sinuschat.link

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.io.encoding.Base64

@Serializable
data class AccountCard(
    @SerialName("k") val kind: String = NAME,
    @SerialName("n") val login: String = "",
    @SerialName("p") val password: String = "",
    @SerialName("f") val fileName: String = "",
    @SerialName("d") val fileData: String = "",
    @SerialName("s") val fileSize: Int = 0
) {
    val hasFile: Boolean get() = fileName.isNotEmpty() && fileSize > 0

    fun clean(): AccountCard? {
        val bytes = fileBytes()
        val size = bytes?.size ?: 0
        val name = line(login).trim().take(MAX_LOGIN)
        val secret = password.filterNot { it.isISOControl() }.take(MAX_PASSWORD)
        if (name.isEmpty() && secret.isEmpty() && size == 0) return null
        return AccountCard(
            kind = if (kind in KINDS) kind else NAME,
            login = name,
            password = secret,
            fileName = if (size > 0) safeName(fileName) else "",
            fileData = if (bytes != null) fileData else "",
            fileSize = size
        )
    }

    fun fileBytes(): ByteArray? {
        if (fileData.isEmpty() || fileData.length > MAX_FILE / 3 * 4 + 8) return null
        return runCatching { Base64.decode(fileData) }.getOrNull()?.takeIf { it.size in 1..MAX_FILE }
    }

    fun withoutFile(): AccountCard = copy(fileData = "")

    fun toJson(): String = json.encodeToString(serializer(), this)

    override fun toString(): String = "AccountCard($kind)"

    companion object {
        const val NAME = "name"
        const val EMAIL = "email"
        const val PHONE = "phone"
        const val ID = "id"
        val KINDS = listOf(NAME, EMAIL, PHONE, ID)

        const val MAX_LOGIN = 320
        const val MAX_PASSWORD = 1024
        const val MAX_FILE = 64 * 1024
        const val MAX_FILE_NAME = 120
        private const val MAX_EXTENSION = 16
        private const val NO_NAME = "key"
        private const val FORBIDDEN = "<>:\"|?*"

        private val json = Json { ignoreUnknownKeys = true }

        fun withFile(kind: String, login: String, name: String, data: ByteArray): AccountCard? =
            AccountCard(kind, login, fileName = name, fileData = Base64.encode(data), fileSize = data.size).clean()?.takeIf { it.hasFile }

        fun read(text: String?): AccountCard? =
            if (text.isNullOrEmpty()) null else runCatching { json.decodeFromString(serializer(), text) }.getOrNull()

        fun parse(text: String?): AccountCard? = read(text)?.clean()

        private fun hidden(c: Char): Boolean = c.isISOControl() || c == '\u061C' || c == '\uFEFF' ||
            c in '\u200B'..'\u200F' || c in '\u2028'..'\u202E' || c in '\u2060'..'\u206F'

        private fun line(text: String): String = text.filterNot(::hidden)

        fun safeName(raw: String): String {
            val plain = line(raw.replace('\\', '/').substringAfterLast('/')).filter { it !in FORBIDDEN }.trim(' ', '.')
            if (plain.isEmpty()) return NO_NAME
            if (plain.length <= MAX_FILE_NAME) return plain
            val ext = plain.substringAfterLast('.', "").takeIf { it.length in 1..MAX_EXTENSION }
                ?: return plain.take(MAX_FILE_NAME).trim(' ', '.')
            return plain.take(MAX_FILE_NAME - ext.length - 1).trim(' ', '.') + "." + ext
        }
    }
}
