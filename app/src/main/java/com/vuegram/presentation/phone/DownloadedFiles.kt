package com.vuegram.presentation.phone

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.annotation.RequiresApi
import androidx.core.content.FileProvider
import com.vuegram.data.download.VideoDownload
import com.vuegram.domain.model.MediaItem
import java.io.File

/** One video exported for offline viewing. */
data class DownloadedFile(
    val uri: Uri,
    val name: String,
    val sizeBytes: Long,
    val dateAddedMs: Long,
    /** The file itself, only below Android 10, where the export lives outside MediaStore. */
    val file: File? = null,
    /** True while the export is still copying into MediaStore: the file is not playable yet. */
    val pending: Boolean = false
)

/**
 * The videos [VideoDownload] exported to Downloads/VueGram TV, newest first. On Android 10 and
 * newer they live in MediaStore; below that, in the app's own Downloads folder. The exported copy
 * is the viewer's file: VueGram never deletes it by itself.
 */
object DownloadedFiles {
    private const val FOLDER = "VueGram TV"

    fun list(context: Context): List<DownloadedFile> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) listViaMediaStore(context)
        else listViaExternalFiles(context)

    /** Deletes [file] and says whether it went. */
    fun delete(context: Context, file: DownloadedFile): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            context.contentResolver.delete(file.uri, null, null) > 0
        } else {
            file.file?.delete() == true
        }

    /** The exported copy of [displayName], if it is in Downloads/VueGram TV. */
    fun find(context: Context, displayName: String): DownloadedFile? =
        list(context).firstOrNull { it.name == displayName }

    /**
     * The complete exported copy of [item], if it is in Downloads/VueGram TV: the file
     * [VideoDownload] exported for this exact message. A download still running has no exported
     * row yet, so it never matches; a row still copying, an empty file, or a same-named file of
     * a different size never matches either — a tap then streams, as before, instead of
     * opening the wrong file.
     */
    fun findFor(context: Context, item: MediaItem): DownloadedFile? {
        val expectedName = VideoDownload.fileNameFor(item.title, item.messageId)
        return list(context).firstOrNull {
            isCompleteCopy(it.name, it.sizeBytes, it.pending, expectedName, item.fileSizeBytes)
        }
    }

    /**
     * True when a MediaStore row is the finished export of the video named [expectedName]:
     * the name matches, the copy finished, it is not empty, and its size is the size Telegram
     * reported when that size is known. Message ids repeat across chats, so the size tells
     * two same-named videos apart; an unknown size (0) skips that check. Pure, so the rule
     * stays in a unit test — a [Uri] cannot be built in one.
     */
    fun isCompleteCopy(
        name: String,
        sizeBytes: Long,
        pending: Boolean,
        expectedName: String,
        expectedSizeBytes: Long
    ): Boolean =
        name == expectedName && !pending && sizeBytes > 0 &&
            (expectedSizeBytes <= 0 || sizeBytes == expectedSizeBytes)

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun listViaMediaStore(context: Context): List<DownloadedFile> {
        val found = mutableListOf<DownloadedFile>()
        val projection = arrayOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.DATE_ADDED,
            MediaStore.MediaColumns.IS_PENDING
        )
        val selection = "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?"
        val args = arrayOf("Download/$FOLDER%")
        context.contentResolver.query(
            MediaStore.Downloads.EXTERNAL_CONTENT_URI, projection, selection, args,
            "${MediaStore.MediaColumns.DATE_ADDED} DESC"
        )?.use { cursor ->
            val idCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
            val nameCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
            val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
            val dateCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_ADDED)
            val pendingCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.IS_PENDING)
            while (cursor.moveToNext()) {
                val id = cursor.getLong(idCol)
                found += DownloadedFile(
                    uri = ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, id),
                    name = cursor.getString(nameCol).orEmpty(),
                    sizeBytes = cursor.getLong(sizeCol),
                    dateAddedMs = cursor.getLong(dateCol) * 1000L,
                    pending = cursor.getInt(pendingCol) != 0
                )
            }
        }
        return found
    }

    private fun listViaExternalFiles(context: Context): List<DownloadedFile> {
        val dir = File(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), FOLDER)
        val files = dir.listFiles()?.filter { it.isFile }?.sortedByDescending { it.lastModified() }.orEmpty()
        return files.map {
            DownloadedFile(
                uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", it),
                name = it.name,
                sizeBytes = it.length(),
                dateAddedMs = it.lastModified(),
                file = it
            )
        }
    }
}
