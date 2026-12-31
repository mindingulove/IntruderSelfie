package com.tharunbirla.intruderselfie

import android.net.Uri

/**
 * Data class representing a captured photo with its URI and timestamp.
 *
 * @param uri The content URI of the photo in MediaStore.
 * @param stamp MediaStore modification stamp used for recognition cache validation.
 * @param timestamp The Unix timestamp (in milliseconds) when the photo was captured or added.
 */
data class CapturedPhoto(
    val uri: Uri,
    val timestamp: Long,
    val stamp: String = ""
)

internal val CapturedPhoto.markKey get() = "$uri@$timestamp"
