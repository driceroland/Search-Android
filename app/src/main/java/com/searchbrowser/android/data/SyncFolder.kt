package com.searchbrowser.android.data

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document

/** The folder chosen for sync, or a stand-in for one. Null as a place means the folder itself. */
interface SyncFolder {
    data class Entry(val name: String, val ref: String, val isFolder: Boolean, val modified: Long, val size: Long)

    /** The chosen folder's own name, if it has one. */
    val name: String?

    /** What is in [place]; throws when it can't be read, so nothing is concluded from it. */
    fun list(place: String?): List<Entry>
    fun read(ref: String): ByteArray?
    fun makeFolder(place: String?, name: String): String
    fun write(place: String?, name: String, existing: String?, bytes: ByteArray)
    fun delete(ref: String)
}

/** A folder picked with Android's own picker. Each listing is one query, however many files. */
class PickedFolder(context: Context, private val tree: Uri) : SyncFolder {
    private val resolver = context.applicationContext.contentResolver
    private val top: String = DocumentsContract.getTreeDocumentId(tree)

    private fun uri(ref: String?): Uri = DocumentsContract.buildDocumentUriUsingTree(tree, ref ?: top)

    override val name: String?
        get() = runCatching {
            resolver.query(uri(null), arrayOf(Document.COLUMN_DISPLAY_NAME), null, null, null)
                ?.use { if (it.moveToFirst()) it.getString(0) else null }
        }.getOrNull()

    override fun list(place: String?): List<SyncFolder.Entry> {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, place ?: top)
        val columns = arrayOf(
            Document.COLUMN_DOCUMENT_ID,
            Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_MIME_TYPE,
            Document.COLUMN_LAST_MODIFIED,
            Document.COLUMN_SIZE,
        )
        val cursor = resolver.query(children, columns, null, null, null) ?: error("The folder isn't there")
        return cursor.use {
            buildList {
                while (it.moveToNext()) {
                    add(
                        SyncFolder.Entry(
                            name = it.getString(1) ?: continue,
                            ref = it.getString(0) ?: continue,
                            isFolder = it.getString(2) == Document.MIME_TYPE_DIR,
                            modified = if (it.isNull(3)) 0 else it.getLong(3),
                            size = if (it.isNull(4)) -1 else it.getLong(4),
                        ),
                    )
                }
            }
        }
    }

    /** Null for a file over [MAX_FILE]; not every provider says the size beforehand. */
    override fun read(ref: String): ByteArray? = resolver.openInputStream(uri(ref))?.use { input ->
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(64 * 1024)
        var n = input.read(buffer)
        while (n >= 0 && out.size() <= FolderSync.MAX_FILE) {
            out.write(buffer, 0, n)
            n = input.read(buffer)
        }
        if (n < 0) out.toByteArray() else null
    }

    override fun makeFolder(place: String?, name: String): String {
        val made = DocumentsContract.createDocument(resolver, uri(place), Document.MIME_TYPE_DIR, name)
            ?: error("Couldn't create $name")
        return DocumentsContract.getDocumentId(made)
    }

    override fun write(place: String?, name: String, existing: String?, bytes: ByteArray) {
        val target = existing?.let { uri(it) }
            ?: DocumentsContract.createDocument(resolver, uri(place), "application/json", name)
            ?: error("Couldn't create $name")
        val out = resolver.openOutputStream(target, "wt") ?: error("Couldn't write $name")
        out.use { it.write(bytes) }
    }

    override fun delete(ref: String) {
        DocumentsContract.deleteDocument(resolver, uri(ref))
    }
}
