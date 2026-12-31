package mt.marvin.dashcam

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.MediaStore

/**
 * Where saved clips go: Movies/Dashcam, or a folder he picked once with Android's own folder picker, such as "Dashcam"
 * right under Internal storage. Android only lets an app write there through that picker. The gallery finds both.
 * If the picked folder is gone, clips go to Movies/Dashcam again, so a save never fails because of it.
 */
object Folder {
    private const val FILES = "com.android.externalstorage.documents"
    private fun p(c: Context) = c.getSharedPreferences("savefolder", Context.MODE_PRIVATE)

    fun picked(c: Context): Uri? = p(c).getString("tree", null)?.let(Uri::parse)
        ?.takeIf { u -> c.contentResolver.persistedUriPermissions.any { it.uri == u && it.isWritePermission } }

    fun label(c: Context) = picked(c)?.let {
        val (root, path) = DocumentsContract.getTreeDocumentId(it).split(':', limit = 2)
        (listOf(if (root == "primary") "Internal storage" else "SD card") + path.split('/')).filter { x -> x.isNotEmpty() }.joinToString(" › ")
    } ?: "Internal storage › Movies › Dashcam"

    /** A folder called Dashcam right under Internal storage, made by hand. */
    fun found() = try { java.io.File(android.os.Environment.getExternalStorageDirectory(), "Dashcam").isDirectory } catch (_: Exception) { false }

    /** Opens the picker on that folder, or at the top of the internal storage. */
    fun ask() = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
        .putExtra(DocumentsContract.EXTRA_INITIAL_URI, DocumentsContract.buildDocumentUri(FILES, if (found()) "primary:Dashcam" else "primary:"))

    /** Null when it's set, otherwise why not. */
    fun pick(c: Context, tree: Uri): String? {
        if (tree.authority != FILES) return "Pick a folder on the phone itself"
        val both = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        return try {
            c.contentResolver.takePersistableUriPermission(tree, both)
            // The permission for an earlier folder stays: clips there may still be waiting for Drive.
            p(c).edit().putString("tree", tree.toString()).apply()
            null
        } catch (e: Exception) { "Android didn't allow it: ${e.message}" }
    }
    fun reset(c: Context) = p(c).edit().remove("tree").apply()

    /** A file being written. Until [finish] the gallery doesn't show it. */
    class Out(private val c: Context, val uri: Uri, private val name: String, private val document: Boolean) {
        fun finish(): Uri {
            if (document) return DocumentsContract.renameDocument(c.contentResolver, uri, name) ?: uri
            c.contentResolver.update(uri, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null)
            return uri
        }
        fun discard() { try { delete(c, uri) } catch (_: Exception) {} }
    }

    fun create(c: Context, name: String, taken: Long): Out {
        picked(c)?.let { tree ->
            try {
                val id = DocumentsContract.getTreeDocumentId(tree)
                // Left behind when the app was stopped halfway.
                try { delete(c, DocumentsContract.buildDocumentUriUsingTree(tree, "$id/$name.part")) } catch (_: Exception) {}
                val uri = DocumentsContract.createDocument(c.contentResolver, DocumentsContract.buildDocumentUriUsingTree(tree, id), "application/octet-stream", "$name.part")
                if (uri != null) return Out(c, uri, name, true)
            } catch (e: Exception) { Log.add("Saving: ${label(c)} can't be used, using Movies/Dashcam: $e") }
        }
        val uri = c.contentResolver.insert(MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, name)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/Dashcam")
            put(MediaStore.Video.Media.DATE_TAKEN, taken)
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }) ?: throw IllegalStateException("Gallery refused the file")
        return Out(c, uri, name, false)
    }

    /** Files in a picked folder have to be deleted another way than the gallery's. */
    fun delete(c: Context, uri: Uri) {
        if (uri.authority == FILES) DocumentsContract.deleteDocument(c.contentResolver, uri) else c.contentResolver.delete(uri, null, null)
    }
}
