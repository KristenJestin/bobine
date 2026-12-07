package org.bobine.app

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import java.io.FileNotFoundException

/** The files the user picks, as content URIs: read where they are, never copied. */
interface Documents {
    /** A descriptor of the document, read only; whoever gets it owns it and closes it. */
    fun open(uri: Uri): Int

    /** The name the user sees for it, when its provider says one. */
    fun name(uri: Uri): String?
}

class ContentDocuments(private val resolver: ContentResolver) : Documents {
    override fun open(uri: Uri): Int =
        resolver.openFileDescriptor(uri, "r")?.detachFd() ?: throw FileNotFoundException("$uri")

    override fun name(uri: Uri): String? =
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }
}
