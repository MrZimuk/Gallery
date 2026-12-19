package org.fossify.gallery.mjpeg

import android.graphics.Bitmap
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.VideoDecoderOutputBuffer

@OptIn(UnstableApi::class)
class BitmapDecoderOutputBuffer(
    private val releaseOwner: (BitmapDecoderOutputBuffer, Bitmap?) -> Unit
) : VideoDecoderOutputBuffer(Owner { }) {
    var bitmap: Bitmap? = null

    override fun release() {
        val bmp = bitmap
        bitmap = null
        releaseOwner(this, bmp)
    }
}
