package com.aalysy.pocketcat

import java.util.Calendar
import java.util.TimeZone
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.cos
import kotlin.math.sin

/**
 * La lumière du moment, d'après l'heure, la date et le fuseau horaire du téléphone.
 * Aucune localisation demandée : la ville du fuseau suffit pour un décor (à quelques dizaines de minutes près).
 */
class Daylight(
    /** 0 = pas de jour, 1 = plein jour. */
    val day: Float,
    /** 0 = pas de nuit, 1 = nuit noire. Ni jour ni nuit : crépuscule. */
    val night: Float,
    /** Course du soleil : -1 au lever, 0 à midi solaire, 1 au coucher. */
    val sun: Float,
    /** Visibilité du disque du soleil. */
    val disc: Float,
) {
    companion object {
        // latitude, longitude des fuseaux les plus courants ; sinon, une estimation
        private val PLACES = mapOf(
            "Europe/Paris" to (48.9 to 2.3), "Europe/Brussels" to (50.8 to 4.4), "Europe/London" to (51.5 to -0.1),
            "Europe/Madrid" to (40.4 to -3.7), "Europe/Zurich" to (47.4 to 8.5), "Europe/Luxembourg" to (49.6 to 6.1),
            "Africa/Dakar" to (14.7 to -17.5), "Africa/Abidjan" to (5.3 to -4.0), "Africa/Bamako" to (12.6 to -8.0),
            "Africa/Casablanca" to (33.6 to -7.6), "Africa/Algiers" to (36.8 to 3.1), "Africa/Tunis" to (36.8 to 10.2),
            "America/Toronto" to (43.7 to -79.4), "America/Montreal" to (45.5 to -73.6), "America/New_York" to (40.7 to -74.0),
        )

        fun at(time: Long, zone: TimeZone = TimeZone.getDefault()): Daylight {
            val c = Calendar.getInstance(zone).apply { timeInMillis = time }
            val (lat, lon) = PLACES[zone.id]
                ?: ((if (zone.id.startsWith("Europe/")) 48.0 else if (zone.id.startsWith("Africa/")) 10.0 else 33.0)
                    to zone.rawOffset / 240_000.0)
            val n = c.get(Calendar.DAY_OF_YEAR)
            val minute = c.get(Calendar.HOUR_OF_DAY) * 60 + c.get(Calendar.MINUTE) + c.get(Calendar.SECOND) / 60.0

            val tilt = Math.toRadians(-23.44 * cos(2 * PI / 365 * (n + 10)))
            val b = 2 * PI * (n - 81) / 364
            val equation = 9.87 * sin(2 * b) - 7.53 * cos(b) - 1.5 * sin(b)
            val phi = Math.toRadians(lat)
            val h = ((sin(Math.toRadians(-0.833)) - sin(phi) * sin(tilt)) / (cos(phi) * cos(tilt))).coerceIn(-0.98, 0.98)
            val half = Math.toDegrees(acos(h)) * 4                      // demi-journée, en minutes
            val noon = 720 - 4 * lon + zone.getOffset(time) / 60_000.0 - equation

            var d = (minute - noon) % 1440
            if (d > 720) d -= 1440 else if (d < -720) d += 1440
            val m = half - abs(d)                                       // minutes de soleil devant ou derrière soi
            fun ramp(v: Double) = v.coerceIn(0.0, 1.0).toFloat()
            return Daylight(
                day = ramp((m - 5) / 45), night = ramp((-m - 5) / 40),
                sun = (d / half).coerceIn(-1.2, 1.2).toFloat(), disc = ramp((m + 5) / 20),
            )
        }
    }
}
