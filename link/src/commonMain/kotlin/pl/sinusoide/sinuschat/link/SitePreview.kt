package pl.sinusoide.sinuschat.link

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.io.encoding.Base64

@Serializable
data class SitePreview(
    @SerialName("u") val url: String = "",
    @SerialName("t") val title: String = "",
    @SerialName("d") val description: String = "",
    @SerialName("i") val image: String = "",
    @SerialName("c") val icon: String = ""
) {

    fun clean(): SitePreview? {
        if (url.isEmpty() || url.length > MAX_URL) return null
        val made = SitePreview(
            url,
            PlainText.words(title, MAX_TITLE),
            PlainText.words(description, MAX_DESCRIPTION),
            if (imageBytes() != null) image else "",
            if (iconBytes() != null) icon else ""
        )
        return made.takeIf { it.title.isNotEmpty() || it.description.isNotEmpty() || it.image.isNotEmpty() }
    }

    fun imageBytes(): ByteArray? = PictureCheck.decode(image, MAX_IMAGE, MAX_IMAGE_SIDE)

    fun iconBytes(): ByteArray? = PictureCheck.decode(icon, AccountCard.MAX_ICON, AccountCard.MAX_ICON_SIDE)

    fun toJson(): String = json.encodeToString(serializer(), this)

    override fun toString(): String = "SitePreview"

    companion object {
        const val MAX_URL = 2048
        const val MAX_TITLE = 100
        const val MAX_DESCRIPTION = 200
        const val MAX_IMAGE = 32 * 1024
        const val MAX_IMAGE_SIDE = 1024

        private val json = Json { ignoreUnknownKeys = true }

        fun of(url: String, title: String?, description: String?, image: ByteArray?, icon: ByteArray?): SitePreview? = SitePreview(
            url, title.orEmpty(), description.orEmpty(), image?.let { Base64.encode(it) }.orEmpty(), icon?.let { Base64.encode(it) }.orEmpty()
        ).clean()

        fun parse(text: String?): SitePreview? =
            if (text.isNullOrEmpty()) null else runCatching { json.decodeFromString(serializer(), text) }.getOrNull()?.clean()
    }
}
