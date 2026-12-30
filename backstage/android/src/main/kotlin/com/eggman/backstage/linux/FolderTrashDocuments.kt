package com.eggman.backstage.linux

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.webkit.MimeTypeMap
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream

/** Reads and creates the documents of the folders the user picked for Linux, for the Trash. */
object FolderTrashDocuments {
    fun content(context: Context, document: Uri): FolderTrash.Content {
        val file = context.contentResolver.openFileDescriptor(document, "r") ?: throw IOException("The file cannot be read")
        return object : FolderTrash.Content {
            override val size: Long get() = file.statSize
            override fun stream(): InputStream = FileInputStream(file.fileDescriptor)
            override fun close() = file.close()
        }
    }

    /**
     * Creates the file of [entry] from [content] in its folder, under a numbered name when its own is taken, and returns
     * the path Linux sees. Missing folders are created. A copy that fails is removed again.
     */
    fun restore(context: Context, entry: FolderTrash.Entry, content: File): String {
        val resolver = context.contentResolver
        val origin = Uri.parse(entry.origin)
        val parts = entry.path.removePrefix("${FolderPaths.PICKED}/").split('/').filter { it.isNotEmpty() }
        if (parts.size < 2) throw IOException("The place of this file is unknown")
        try {
            var folder = DocumentsContract.getTreeDocumentId(origin)
            for (name in parts.subList(1, parts.size - 1)) {
                val known = children(context, origin, folder)[name]
                folder = when {
                    known == null -> DocumentsContract.getDocumentId(DocumentsContract.createDocument(resolver,
                        DocumentsContract.buildDocumentUriUsingTree(origin, folder), Document.MIME_TYPE_DIR, name) ?: throw IOException("The folder $name cannot be created"))
                    known.second -> known.first
                    else -> throw IOException("$name is a file and not a folder")
                }
            }
            val taken = children(context, origin, folder).keys.map { it.lowercase() }.toSet()
            val name = generateSequence(1) { it + 1 }.map { FolderTrash.numbered(parts.last(), it) }.first { it.lowercase() !in taken }
            val type = MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase()) ?: "application/octet-stream"
            var created = DocumentsContract.createDocument(resolver, DocumentsContract.buildDocumentUriUsingTree(origin, folder), type, name)
                ?: throw IOException("The file cannot be created")
            try {
                val file = resolver.openFileDescriptor(created, "rwt") ?: throw IOException("The file cannot be written")
                ParcelFileDescriptor.AutoCloseOutputStream(file).use { out ->
                    content.inputStream().use { it.copyTo(out, 128 * 1024) }
                    out.fd.sync()
                    if (file.statSize != entry.size) throw IOException("The file could not be written completely")
                }
            } catch (e: Exception) {
                runCatching { DocumentsContract.deleteDocument(resolver, created) }
                throw e
            }
            // A provider may add an extension of its own. The content is safe by now, so the exact name is best effort.
            val shown = displayName(context, created)
            if (shown != null && shown != name) runCatching { DocumentsContract.renameDocument(resolver, created, name) }.getOrNull()?.let { created = it }
            return (listOf(FolderPaths.PICKED) + parts.dropLast(1) + (displayName(context, created) ?: name)).joinToString("/")
        } catch (e: SecurityException) {
            throw IOException("Linux has no access to “${parts.first()}”. Add the folder again, then restore the file.", e)
        }
    }

    /** Name to document id and whether it is a folder. */
    private fun children(context: Context, tree: Uri, id: String): Map<String, Pair<String, Boolean>> =
        context.contentResolver.query(DocumentsContract.buildChildDocumentsUriUsingTree(tree, id),
            arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE), null, null, null)?.use { cursor ->
            buildMap { while (cursor.moveToNext()) put(cursor.getString(1).orEmpty(), cursor.getString(0) to (cursor.getString(2) == Document.MIME_TYPE_DIR)) }
        } ?: throw IOException("The folder cannot be read")

    private fun displayName(context: Context, document: Uri): String? = runCatching {
        context.contentResolver.query(document, arrayOf(Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
    }.getOrNull()
}
