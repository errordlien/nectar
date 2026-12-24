package app.nectar.ui.media

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import java.io.File

/**
 * Phone cameras usually save a photo the way the sensor sees it, with a note
 * (EXIF) on how to turn it. BitmapFactory ignores the note, so a portrait
 * photo would come out on its side.
 */
internal object ImageOrientation {

    /** The EXIF orientation of a picture whose [bounds] are known. Only JPEG: Android already turns HEIC itself. */
    fun read(bounds: BitmapFactory.Options, open: () -> ExifInterface): Int =
        if (bounds.outMimeType != "image/jpeg") {
            ExifInterface.ORIENTATION_NORMAL
        } else {
            runCatching { open().getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL) }
                .getOrDefault(ExifInterface.ORIENTATION_NORMAL)
        }

    fun read(bounds: BitmapFactory.Options, file: File): Int = read(bounds) { ExifInterface(file.path) }

    /** Width and height trade places once it's turned upright. */
    fun isSideways(orientation: Int): Boolean =
        orientation in ExifInterface.ORIENTATION_TRANSPOSE..ExifInterface.ORIENTATION_ROTATE_270

    fun upright(bitmap: Bitmap, orientation: Int): Bitmap {
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.setScale(-1f, 1f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.setRotate(180f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.setScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.setRotate(90f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.setRotate(90f)
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.setRotate(-90f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.setRotate(-90f)
            else -> return bitmap
        }
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    }
}
