package com.tanisman.tracker.capture

/**
 * A shared image, kept rather than dropped (ÜR-02).
 *
 * The manifest has accepted image shares since the share target was written,
 * but the activity only ever read `EXTRA_TEXT`. Sharing a screenshot therefore
 * opened the sheet with nothing in it, and the image was gone the moment the
 * sharing app released the grant — the capture said "Kaydedildi" and had saved
 * an empty reason.
 *
 * The file is copied into the app's own storage immediately, because the URI
 * handed over is a temporary grant that dies with the activity. What goes into
 * the note is the path, as one line. Reading the text back out of the picture
 * is a later job (ÜR-19, on-device OCR); this is the part that stops the
 * content from being lost in the meantime.
 */
object SharedImage {

    /** Where the copies live, relative to the app's files directory. */
    const val DIR = "shared"

    /**
     * The extension to save under.
     *
     * Kept deliberately small: the point is that the file opens later, not that
     * every exotic format is named correctly. Anything unrecognised is stored
     * as `.jpg`, which is what a share sheet hands over in practice.
     */
    fun extensionFor(mimeType: String?): String = when (mimeType?.lowercase()?.substringBefore(';')) {
        "image/png" -> "png"
        "image/webp" -> "webp"
        "image/gif" -> "gif"
        "image/heic", "image/heif" -> "heic"
        "image/bmp" -> "bmp"
        else -> "jpg"
    }

    fun isImage(mimeType: String?): Boolean = mimeType?.lowercase()?.startsWith("image/") == true

    /** The line written into the note body, in the user's language. */
    fun noteLine(relativePath: String): String = "[görsel: $relativePath]"
}
