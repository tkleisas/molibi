package com.tkleisas.athina.speech.core

/**
 * Approximate device location (Android). [place] is an optional reverse-geocoded
 * label such as "Athens, Greece"; coordinates are only requested when the user
 * invokes the location tool or has already granted the permission.
 */
data class DeviceLocation(
    val latitude: Double,
    val longitude: Double,
    val accuracyMeters: Float? = null,
    val place: String? = null,
    val provider: String? = null,
)
