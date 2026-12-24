package pl.sinusoide.sinuschat.util

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.os.ProxyFileDescriptorCallback
import android.os.storage.StorageManager
import android.provider.OpenableColumns
import android.system.ErrnoException
import android.system.OsConstants
import android.util.Base64
import android.util.Log
import android.webkit.MimeTypeMap
import org.json.JSONObject
import pl.sinusoide.sinuschat.crypto.DeviceVault
import pl.sinusoide.sinuschat.crypto.SealedFile
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException

class SealedProvider : ContentProvider() {

    private class Item(val file: File, val name: String, val mime: String)

    private class Feed(private val reader: SealedFile.Reader) : ProxyFileDescriptorCallback() {
        override fun onGetSize(): Long = reader.length

        override fun onRead(offset: Long, size: Int, data: ByteArray): Int {
            var done = 0
            try {
                while (done < size) {
                    val n = reader.read(offset + done, data, done, size - done)
                    if (n <= 0) break
                    done += n
                }
            } catch (e: Exception) {
                Log.w(TAG, "Odczyt: ${e.javaClass.simpleName}")
                throw ErrnoException("onRead", OsConstants.EIO)
            }
            return done
        }

        override fun onRelease() = reader.close()
    }

    private val handler by lazy { Handler(HandlerThread("sealed-files").apply { start() }.looper) }

    override fun onCreate(): Boolean = true

    private fun item(uri: Uri): Item? = try {
        DeviceVault.open(context!!, LABEL, Base64.decode(uri.pathSegments.first(), FLAGS))
            ?.let { JSONObject(it.toString(Charsets.UTF_8)) }
            ?.let { Item(File(it.getString("p")), it.getString("n"), it.getString("m")) }
            ?.takeIf { it.file.isFile }
    } catch (e: Exception) {
        Log.w(TAG, "Adres pliku: ${e.javaClass.simpleName}")
        null
    }

    override fun getType(uri: Uri): String? = item(uri)?.mime

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, order: String?): Cursor? {
        val item = item(uri) ?: return null
        val all = arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        val columns = projection?.filter { it in all }?.toTypedArray() ?: all
        return MatrixCursor(columns, 1).apply {
            addRow(columns.map { if (it == OpenableColumns.SIZE) MediaIo.length(item.file) else item.name })
        }
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw SecurityException("Plik jest tylko do odczytu")
        val item = item(uri) ?: throw FileNotFoundException("Brak pliku")
        try {
            val reader = MediaIo.openReader(item.file)
                ?: return ParcelFileDescriptor.open(item.file, ParcelFileDescriptor.MODE_READ_ONLY)
            try {
                return context!!.getSystemService(StorageManager::class.java)
                    .openProxyFileDescriptor(ParcelFileDescriptor.MODE_READ_ONLY, Feed(reader), handler)
            } catch (e: Exception) {
                Log.w(TAG, "Bez dostępu swobodnego: ${e.javaClass.simpleName}")
                reader.close()
                return stream(uri, item)
            }
        } catch (e: IOException) {
            throw FileNotFoundException(e.message)
        }
    }

    private fun stream(uri: Uri, item: Item): ParcelFileDescriptor =
        openPipeHelper(uri, item.mime, null, item.file) { out, _, _, _, file ->
            try { ParcelFileDescriptor.AutoCloseOutputStream(out).use { MediaIo.copy(file!!, it) } }
            catch (e: IOException) { Log.w(TAG, "Strumień: ${e.javaClass.simpleName}") }
        }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, args: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?): Int = 0

    companion object {
        private const val TAG = "SealedProvider"
        private const val LABEL = "shared file v1"
        private const val FLAGS = Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING

        fun mimeOf(name: String): String =
            MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase())
                ?: "application/octet-stream"

        fun uriFor(ctx: Context, file: File, name: String, mime: String = mimeOf(name)): Uri {
            val shown = FileNames.clean(name)
            val plain = JSONObject().put("p", file.absolutePath).put("n", shown).put("m", mime).toString()
            val token = DeviceVault.seal(ctx, LABEL, plain.toByteArray(Charsets.UTF_8))
            return Uri.Builder().scheme("content").authority(ctx.packageName + ".media")
                .appendPath(Base64.encodeToString(token, FLAGS)).appendPath(shown).build()
        }

        fun viewIntent(ctx: Context, file: File, name: String, mime: String = mimeOf(name)): Intent =
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(uriFor(ctx, file, name, mime), mime)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
}
