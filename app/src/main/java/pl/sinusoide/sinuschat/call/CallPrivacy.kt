package pl.sinusoide.sinuschat.call

import android.app.KeyguardManager
import android.app.Notification
import android.content.Context
import android.graphics.Bitmap
import androidx.core.app.NotificationCompat
import pl.sinusoide.sinuschat.R
import pl.sinusoide.sinuschat.util.AvatarHelper
import pl.sinusoide.sinuschat.util.NotificationPrefs

object CallPrivacy {

    private const val COLOR = "#5288C1"

    fun hidden(ctx: Context): Boolean = NotificationPrefs.preview(ctx) == NotificationPrefs.Preview.HIDDEN

    fun hiddenNow(ctx: Context): Boolean =
        hidden(ctx) && ctx.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true

    fun coverFace(ctx: Context, size: Int): Bitmap =
        AvatarHelper.createLetterBitmap(AvatarHelper.initialOf(ctx.getString(R.string.app_name)), COLOR, size)

    fun publicVersion(ctx: Context, channel: String, icon: Int, text: String,
                      actions: List<NotificationCompat.Action> = emptyList()): Notification =
        NotificationCompat.Builder(ctx, channel)
            .setSmallIcon(icon)
            .setContentTitle(ctx.getString(R.string.app_name))
            .setContentText(text)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setColor(0xFF5288C1.toInt())
            .apply { actions.forEach { addAction(it) } }
            .build()
}
