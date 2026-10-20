package com.local.screenstudy.capture

import android.graphics.Bitmap

sealed interface CaptureResult {
    data class Image(
        val bitmap: Bitmap,
        val channel: String,
        val displayCoordinates: Boolean = false,
        val recognized: RecognizedText? = null,
    ) : CaptureResult
    data class Text(val text: String, val channel: String) : CaptureResult
    data object NeedsProjection : CaptureResult
    data class Blocked(val reason: String) : CaptureResult
}

class CaptureFailure(val code: Int) : Exception()
