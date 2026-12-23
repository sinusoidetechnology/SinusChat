package pl.sinusoide.sinuschat.messenger

import android.util.LruCache
import org.json.JSONObject
import pl.sinusoide.sinuschat.data.MessageEntity
import pl.sinusoide.sinuschat.link.SitePreview
import pl.sinusoide.sinuschat.util.LinkPreviewHelper
import pl.sinusoide.sinuschat.util.LinkPreviewHelper.PreviewData
import pl.sinusoide.sinuschat.util.SitePictures

object SitePreviews {

    private const val WIRE = "lp"

    private class Ready(val source: String, val data: PreviewData)

    private val ready = LruCache<String, Ready>(60)

    fun loaded(data: PreviewData?): PreviewData? = data?.takeIf { it.title != null || it.description != null || it.image != null }

    fun pack(data: PreviewData?, text: String): String? {
        val d = loaded(data) ?: return null
        if (LinkPreviewHelper.previewDisabled(text) || LinkPreviewHelper.findUrl(text) != d.url) return null
        return SitePreview.of(d.url, d.title, d.description, SitePictures.photo(d.image), SitePictures.icon(d.icon))?.toJson()
    }

    fun putInto(o: JSONObject, m: MessageEntity) {
        if (m.type != MessageEntity.TYPE_TEXT) return
        val text = m.preview ?: return
        runCatching { JSONObject(text) }.getOrNull()?.let { o.put(WIRE, it) }
    }

    fun receive(m: MessageEntity, from: JSONObject?): MessageEntity {
        if (m.type != MessageEntity.TYPE_TEXT) return m
        val p = SitePreview.parse(from?.optJSONObject(WIRE)?.toString()) ?: return m
        if (LinkPreviewHelper.previewDisabled(m.text) || LinkPreviewHelper.findUrl(m.text) != p.url || !LinkPreviewHelper.isPreviewable(p.url)) return m
        return m.copy(preview = p.toJson())
    }

    fun of(m: MessageEntity, url: String, mine: Boolean): PreviewData? {
        val source = m.preview ?: return null
        if (!mine && LinkPreviewHelper.isTrusted(url)) return null
        ready.get(m.id)?.takeIf { it.source == source }?.let { return it.data.takeIf { d -> d.url == url } }
        val p = SitePreview.parse(source) ?: return null
        val data = PreviewData(p.url, p.title.ifEmpty { null }, p.description.ifEmpty { null }, p.imageBytes(), p.iconBytes())
        ready.put(m.id, Ready(source, data))
        return data.takeIf { it.url == url }
    }
}
