package com.example.imageorganizer.model

import android.net.Uri

data class ImageItem(
    val id: Long,
    val uri: Uri,
    val displayName: String,
    val size: Long,
    val width: Int,
    val height: Int,
    val dateAdded: Long,
    val bucket: String
) {
    val dimensions: String get() = "${width}×${height}"
}
