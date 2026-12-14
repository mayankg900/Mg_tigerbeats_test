package com.example

/** Video resolution validation and format selector matching Git ConversionFormats. */
object ConversionFormats {
    fun validateHeight(height: Int): Int {
        if (height == 0 || height == 360 || height == 480 || height == 720 || height == 1080 || height == 1440 || height == 2160) {
            return height
        }
        throw IllegalArgumentException("Choose a supported video resolution.")
    }
}
