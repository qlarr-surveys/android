package com.qlarr.app.ui.survey

import android.net.Uri
import android.os.Parcelable
import kotlinx.parcelize.Parcelize

@Parcelize
data class PendingOperation(
    val key: String,
    val maxSizeKb: Int? = null,
    val acceptedTypes: String? = null,
    val captureUri: Uri? = null,
    val restored: Boolean = false,
) : Parcelable
