package com.librestatic.lightforge.core.ml

import android.content.ContentResolver
import android.content.ContentUris
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.provider.MediaStore
import com.librestatic.lightforge.core.database.MediaItemEntity

// Midpoints of 1–6 equal intervals. The hundreds digit of faceOrdinal stores the interval.
internal fun sampleTimes(durationMs: Long): List<Long> {
    val duration = durationMs.coerceIn(1, 86_400_000)
    val count = ((duration + 14_999) / 15_000).coerceIn(1, 6).toInt()
    return List(count) { duration * 500L * (2 * it + 1) / count }
}

internal fun ContentResolver.videoSample(media: MediaItemEntity, us: Long): Bitmap? {
    return sampleAt(media.volumeName,media.mediaStoreId,us)
}

fun ContentResolver.portraitFrame(volume:String,id:Long,duration:Long,ordinal:Int):Bitmap? =
    sampleTimes(duration).getOrNull(ordinal/100)?.let { sampleAt(volume,id,it) }

private fun ContentResolver.sampleAt(volume:String,id:Long,us:Long):Bitmap? {
    val uri = ContentUris.withAppendedId(MediaStore.Video.Media.getContentUri(volume),id)
    return try {
        openFileDescriptor(uri, "r")?.use { fd ->
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(fd.fileDescriptor)
                retriever.getScaledFrameAtTime(us, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 960, 960)
            } finally { retriever.release() }
        }
    } catch (_: java.io.IOException) { null }
      catch (_: RuntimeException) { null }
}
