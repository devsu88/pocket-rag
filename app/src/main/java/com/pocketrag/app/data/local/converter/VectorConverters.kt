package com.pocketrag.app.data.local.converter

import androidx.room.TypeConverter
import com.pocketrag.app.data.local.entity.MediaType
import java.nio.ByteBuffer
import java.nio.ByteOrder

class VectorConverters {

    @TypeConverter
    fun fromMediaType(mediaType: MediaType): String = mediaType.name

    @TypeConverter
    fun toMediaType(value: String): MediaType = MediaType.valueOf(value)

    companion object {
        private const val BYTES_PER_FLOAT = 4

        fun floatArrayToByteArray(floats: FloatArray): ByteArray {
            val buffer = ByteBuffer
                .allocate(floats.size * BYTES_PER_FLOAT)
                .order(ByteOrder.LITTLE_ENDIAN)
            for (value in floats) {
                buffer.putFloat(value)
            }
            return buffer.array()
        }

        fun byteArrayToFloatArray(bytes: ByteArray): FloatArray {
            require(bytes.size % BYTES_PER_FLOAT == 0) {
                "Corrupted embedding blob size: ${bytes.size} bytes is not divisible by $BYTES_PER_FLOAT"
            }
            val count = bytes.size / BYTES_PER_FLOAT
            val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            return FloatArray(count) { buffer.getFloat() }
        }
    }
}
