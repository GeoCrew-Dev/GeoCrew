package org.geocrew.core.project.tracks

import java.time.DateTimeException
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.math.abs

/**
 * What a photo's file says of itself (EXIF): where it was taken, WGS 84 as
 * phones and cameras have it, how far off that may be, which way the camera
 * looked ([azimuth], or [magneticAzimuth] when it says it did not mind the
 * declination), and when, in milliseconds since 1970 by the camera's clock.
 */
data class PhotoInfo(
    val longitude: Double? = null,
    val latitude: Double? = null,
    val height: Double? = null,
    val accuracy: Double? = null,
    val azimuth: Double? = null,
    val magneticAzimuth: Double? = null,
    val taken: Long? = null,
) {
    val placed: Boolean get() = longitude != null && latitude != null

    companion object {
        /**
         * The photo whose EXIF tags [tag] gives by their names, as text the way
         * Android's ExifInterface has it: rationals as "34/1". Most cameras write
         * the time on their clock and not in which [zone]: it is taken from the
         * file where it says so, else from the time of its GNSS fix, else it is
         * the phone's.
         */
        fun of(zone: ZoneId, tag: (String) -> String?): PhotoInfo {
            fun text(name: String) = tag(name)?.trim { it <= ' ' }?.ifEmpty { null }
            val latitude = angle(text("GPSLatitude"), text("GPSLatitudeRef"), "N", "S", 90.0)
            val longitude = angle(text("GPSLongitude"), text("GPSLongitudeRef"), "E", "W", 180.0)
            // Cameras without a fix write noughts.
            val placed = latitude != null && longitude != null && (latitude != 0.0 || longitude != 0.0)
            val direction = number(text("GPSImgDirection"))?.takeIf { it in 0.0..360.0 }?.let { it % 360 }
            val magnetic = text("GPSImgDirectionRef")?.startsWith("M", ignoreCase = true) == true
            val clock = time(text("DateTimeOriginal")) ?: time(text("DateTimeDigitized"))
            return PhotoInfo(
                longitude.takeIf { placed }, latitude.takeIf { placed },
                height = number(text("GPSAltitude"))?.takeIf { placed && it < 20_000 }?.let { if (text("GPSAltitudeRef")?.startsWith("1") == true) -it else it },
                accuracy = number(text("GPSHPositioningError"))?.takeIf { placed && it > 0 },
                azimuth = direction.takeIf { !magnetic }, magneticAzimuth = direction.takeIf { magnetic },
                taken = clock?.let { at ->
                    val offset = offset(text("OffsetTimeOriginal") ?: text("OffsetTimeDigitized") ?: text("OffsetTime")) ?: fixOffset(at, text("GPSDateStamp"), text("GPSTimeStamp"))
                    (if (offset != null) at.toInstant(offset) else at.atZone(zone).toInstant()).toEpochMilli()
                },
            )
        }

        // "34/1,12/1,3456/100" with N or S; without the letter nobody knows which side of the equator it is.
        private fun angle(text: String?, side: String?, plus: String, minus: String, most: Double): Double? {
            val parts = text?.split(',')?.map { number(it) ?: return null } ?: return null
            if (parts.isEmpty() || parts.size > 3 || parts.any { it < 0 }) return null
            val degrees = parts[0] + (parts.getOrNull(1) ?: 0.0) / 60 + (parts.getOrNull(2) ?: 0.0) / 3600
            if (degrees > most) return null
            return when {
                side == null -> null
                side.startsWith(plus, ignoreCase = true) -> degrees
                side.startsWith(minus, ignoreCase = true) -> -degrees
                else -> null
            }
        }

        // A rational, or a plain number as some have it; 0/0 is no number.
        private fun number(text: String?): Double? {
            val parts = text?.trim()?.split('/') ?: return null
            val value = when (parts.size) {
                1 -> parts[0].toDoubleOrNull()
                2 -> (parts[0].toDoubleOrNull() ?: return null) / (parts[1].toDoubleOrNull() ?: return null)
                else -> null
            }
            return value?.takeIf { it.isFinite() }
        }

        // "2026:12:24 10:11:12", also with dashes or a T as some software rewrites it.
        private fun time(text: String?): LocalDateTime? {
            val n = text?.let { TIME.find(it) }?.groupValues?.drop(1)?.map { it.toInt() } ?: return null
            // Noughts, or a clock that was never set and begins in 1970 or 1980.
            if (n[0] < 1990) return null
            return try {
                LocalDateTime.of(n[0], n[1], n[2], n[3], n[4], n[5].coerceAtMost(59))
            } catch (_: DateTimeException) {
                null
            }
        }

        private fun offset(text: String?): ZoneOffset? = try {
            text?.let(ZoneOffset::of)
        } catch (_: DateTimeException) {
            null
        }

        /** By how much the clock's time is ahead of the fix's, which is UTC, to a quarter of an hour; null when the two do not belong together. */
        private fun fixOffset(clock: LocalDateTime, date: String?, time: String?): ZoneOffset? {
            val d = date?.let { DATE.find(it) }?.groupValues?.drop(1)?.map { it.toInt() } ?: return null
            val t = time?.split(':', ',')?.map { number(it) ?: return null }?.takeIf { it.size == 3 } ?: return null
            val fix = try {
                LocalDateTime.of(d[0], d[1], d[2], t[0].toInt(), t[1].toInt(), t[2].toInt().coerceAtMost(59))
            } catch (_: DateTimeException) {
                return null
            }
            val ahead = clock.toEpochSecond(ZoneOffset.UTC) - fix.toEpochSecond(ZoneOffset.UTC)
            val whole = Math.round(ahead / 900.0) * 900
            // The fix is some seconds or minutes old; one further off says nothing.
            return if (abs(ahead - whole) <= 300 && whole in -12 * 3600L..14 * 3600L) ZoneOffset.ofTotalSeconds(whole.toInt()) else null
        }

        private val TIME = Regex("""^(\d{4})[:\-/](\d{1,2})[:\-/](\d{1,2})[ T](\d{1,2}):(\d{1,2}):(\d{1,2})""")
        private val DATE = Regex("""^(\d{4})[:\-/](\d{1,2})[:\-/](\d{1,2})""")
    }
}

/** Where a photo goes: at [spot], found [by] what; or nowhere, and [why] ([away]: how long after the nearest track's end, or before its beginning when negative, in milliseconds). */
data class PhotoPlace(val spot: TrackSpot? = null, val by: By? = null, val why: Why? = null, val away: Long = 0) {
    /** The position in the photo itself, or where one was when it was taken, by a track. */
    enum class By { PHOTO, TRACK }

    enum class Why {
        /** It has no position, and no track was given to look it up in. */
        NO_POSITION,

        /** Nor does it say when it was taken. */
        NO_TIME,

        /** Taken before or after all the tracks. */
        OUTSIDE,

        /** Taken while a track was paused, or had no position for some time. */
        GAP,
    }
}

/** Finds where photos were taken from [tracks], those with times; [lookup] many times is quick, whatever their length. */
class PhotoTracks(tracks: List<RecordedTrack>) {
    private val parts = tracks.flatMap { it.parts }.filter { p -> p.isNotEmpty() && p.all { it.time != null } }

    val any: Boolean get() = parts.isNotEmpty()

    /** When the tracks begin and end; null with none. */
    val span: LongRange? get() = if (parts.isEmpty()) null else parts.minOf { it.first().time!! }..parts.maxOf { it.last().time!! }

    /** Where the photo [info] goes, when the camera's clock is [shift] milliseconds behind the right time. Its own position goes first, and the time beside it is left as it is: a phone's. */
    fun place(info: PhotoInfo, shift: Long = 0): PhotoPlace {
        if (info.longitude != null && info.latitude != null) {
            return PhotoPlace(TrackSpot(info.longitude, info.latitude, info.height, info.accuracy, info.taken), PhotoPlace.By.PHOTO)
        }
        val at = (info.taken ?: return PhotoPlace(why = PhotoPlace.Why.NO_TIME)) + shift
        if (parts.isEmpty()) return PhotoPlace(why = PhotoPlace.Why.NO_POSITION)
        for (part in parts) TrackStats.within(part, at)?.let { return PhotoPlace(it, PhotoPlace.By.TRACK) }
        // How far it is from the nearest part, to say whether the clock may be wrong by hours.
        val nearest = parts.map { p -> if (at < p.first().time!!) at - p.first().time!! else if (at > p.last().time!!) at - p.last().time!! else 0 }.minBy { abs(it) }
        return PhotoPlace(why = if (nearest == 0L || at in span!!) PhotoPlace.Why.GAP else PhotoPlace.Why.OUTSIDE, away = nearest)
    }

    /**
     * By how much the camera's clock may be behind, in half hours as a wrong zone
     * is, when more of [photos] go on the tracks with it than with [now]; null
     * when none does better. The smallest one of the best.
     */
    fun suggest(photos: List<PhotoInfo>, now: Long = 0): Long? {
        val lost = photos.filter { !it.placed && it.taken != null }
        if (lost.isEmpty() || parts.isEmpty()) return null
        fun found(shift: Long) = lost.count { place(it, shift).spot != null }
        val most = found(now)
        if (most == lost.size) return null
        val best = (-28..28).map { it * HALF_HOUR }.sortedBy { abs(it) }.maxBy(::found)
        return best.takeIf { found(it) > most }
    }

    private companion object {
        const val HALF_HOUR = 1_800_000L
    }
}
