package pl.sinusoide.sinuschat.call

import android.content.Context
import android.graphics.Bitmap
import android.util.LruCache
import androidx.core.app.Person
import androidx.core.graphics.drawable.IconCompat
import pl.sinusoide.sinuschat.messenger.GroupRepository
import pl.sinusoide.sinuschat.util.AppExecutor
import pl.sinusoide.sinuschat.util.AvatarHelper
import pl.sinusoide.sinuschat.util.ChatBubbles
import pl.sinusoide.sinuschat.util.ContactCache

object CallFace {

    private const val SIZE = 144
    private val ready = LruCache<String, Bitmap>(12)

    private fun source(ctx: Context, id: String): String? =
        (if (GroupRepository.isGroup(id)) GroupCallRing.groupAvatar(ctx, id).second else ContactCache.getAvatarUrl(ctx, id))
            ?.takeIf { it.isNotEmpty() }

    private fun key(id: String, name: String, source: String) = "$id|$name|$source"

    private fun draw(ctx: Context, id: String, name: String): Bitmap =
        if (GroupRepository.isGroup(id)) ChatBubbles.groupLarge(ctx, id, name) else ChatBubbles.contactLarge(ctx, id, name)

    private fun letter(ctx: Context, id: String, name: String): Bitmap =
        if (GroupRepository.isGroup(id)) AvatarHelper.createLetterBitmap(
            AvatarHelper.initialOf(name).takeIf { it != "?" } ?: "G", GroupCallRing.groupAvatar(ctx, id).first, SIZE)
        else AvatarHelper.createLetterBitmap(AvatarHelper.initialOf(name), AvatarHelper.getContactColor(ctx, id), SIZE)

    fun person(ctx: Context, id: String, name: String): Person {
        val b = Person.Builder().setName(name).setImportant(true)
        if (id.isNotEmpty()) try {
            val src = source(ctx, id)
            val face = when {
                src == null -> letter(ctx, id, name)
                src.startsWith("/") -> draw(ctx, id, name)
                else -> ready.get(key(id, name, src)) ?: letter(ctx, id, name)
            }
            b.setKey(id).setIcon(IconCompat.createWithBitmap(face))
        } catch (_: Exception) {}
        return b.build()
    }

    fun load(ctx: Context, id: String, name: String, onReady: () -> Unit) {
        if (id.isEmpty()) return
        val app = ctx.applicationContext
        AppExecutor.io {
            try {
                val src = source(app, id)
                if (src != null && !src.startsWith("/") && ready.get(key(id, name, src)) == null) {
                    ready.put(key(id, name, src), draw(app, id, name))
                    AppExecutor.main(onReady)
                }
            } catch (_: Exception) {}
        }
    }
}
