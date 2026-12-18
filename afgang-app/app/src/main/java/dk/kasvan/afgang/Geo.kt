package dk.kasvan.afgang

import kotlin.math.asin
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** En position. nøjagtighed i meter, fart i m/s (null hvis ukendt), tid i ms */
data class Pos(val lat: Double, val lon: Double, val nøjagtighed: Float, val fart: Float?, val tid: Long)

object Geo {
    /** Afstand i meter (storcirkel) */
    fun afstand(aLat: Double, aLon: Double, bLat: Double, bLon: Double): Double {
        val r = 6371000.0
        val dLat = Math.toRadians(bLat - aLat)
        val dLon = Math.toRadians(bLon - aLon)
        val h = sin(dLat / 2).pow(2) + cos(Math.toRadians(aLat)) * cos(Math.toRadians(bLat)) * sin(dLon / 2).pow(2)
        return 2 * r * asin(sqrt(h))
    }

    fun afstand(p: Pos, s: Stop) = afstand(p.lat, p.lon, s.lat, s.lon)
    fun afstand(p: Pos, q: Pos) = afstand(p.lat, p.lon, q.lat, q.lon)

    /**
     * Gåtid i hele minutter til et stoppested. Luftlinjen ganges med 1,35 for veje og hjørner,
     * og der gås 78 m i minuttet (knap 5 km/t). Mindst ét minut.
     */
    fun gåtid(p: Pos, s: Stop): Int = maxOf(1, ceil(afstand(p, s) * 1.35 / 78.0).toInt())

    /** Inden for gåafstand af et stoppested — her regnes gåtiden ud fra positionen */
    const val GÅAFSTAND = 2500.0

    /** Ved et stoppested (stået af, venter på perronen) */
    fun ved(p: Pos, s: Stop, radius: Double = 400.0) = afstand(p, s) <= radius + minOf(p.nøjagtighed.toDouble(), 300.0)

    /**
     * Står du ved stoppestedet (på perronen)? Herlev og Gladsaxe Rådhus har hver to stop tæt på
     * hinanden — letbanen og stationen/bussen — så begge tæller.
     */
    fun påStop(p: Pos?, stopId: String, nu: Long): Boolean {
        if (p == null || nu - p.tid > 3 * 60000L) return false
        val s = Stops.find(stopId) ?: return false
        val stops = when (s) {
            Stops.HERLEV_ST, Stops.HERLEV_L -> listOf(Stops.HERLEV_ST, Stops.HERLEV_L)
            Stops.GLADSAXE_L, Stops.GLADSAXE_BUS -> listOf(Stops.GLADSAXE_L, Stops.GLADSAXE_BUS)
            else -> listOf(s)
        }
        return stops.any { afstand(p, it) <= 150.0 + minOf(p.nøjagtighed.toDouble(), 80.0) }
    }

    /** Hvor et køretøj cirka er nu, på en lige linje mellem stoppestederne */
    fun forventet(b: Ben, nu: Long): Pair<Double, Double>? {
        val fra = Stops.find(b.fra) ?: return null
        val til = Stops.find(b.til) ?: return null
        val varighed = (b.ankomst - b.afgang).coerceAtLeast(60000L)
        val f = ((nu - b.afgang).toDouble() / varighed).coerceIn(0.0, 1.0)
        return Pair(fra.lat + (til.lat - fra.lat) * f, fra.lon + (til.lon - fra.lon) * f)
    }

    /**
     * Fart i m/s ud fra to målinger, når telefonen ikke selv giver den (det gør den sjældent,
     * når positionen kommer fra mobilnettet inde i et tog). Små spring inden for målingernes
     * usikkerhed tæller ikke som bevægelse.
     */
    fun fart(a: Pos, b: Pos): Float? {
        val dt = (b.tid - a.tid) / 1000.0
        if (dt < 15.0 || dt > 180.0) return null
        val d = afstand(a, b)
        if (d < (a.nøjagtighed + b.nøjagtighed).toDouble()) return 0f
        return (d / dt).toFloat()
    }

    /** Hvor langt ad strækningen fra → til positionen er, 0..1 (vinkelret ind på linjen) */
    fun andel(p: Pos, fra: Stop, til: Stop): Double {
        val kx = cos(Math.toRadians((fra.lat + til.lat) / 2))
        val bx = (til.lon - fra.lon) * kx
        val by = til.lat - fra.lat
        val px = (p.lon - fra.lon) * kx
        val py = p.lat - fra.lat
        val l2 = bx * bx + by * by
        if (l2 == 0.0) return 0.0
        return ((px * bx + py * by) / l2).coerceIn(0.0, 1.0)
    }

    /** Hvor langt køretøjet burde være ifølge tiderne (med realtid), 0..1 */
    fun tidsandel(b: Ben, nu: Long): Double {
        val varighed = (b.ankomst - b.afgang).coerceAtLeast(60000L)
        return ((nu - b.afgang).toDouble() / varighed).coerceIn(0.0, 1.0)
    }

    /** Afstand fra positionen til hvor køretøjet burde være nu */
    fun fraKøretøj(p: Pos, b: Ben, nu: Long): Double? =
        forventet(b, nu)?.let { (lat, lon) -> afstand(p.lat, p.lon, lat, lon) }
}

/** Hvor du er i forhold til ruten — bestemmer retningen, når positionen er tydelig */
enum class Sted { ØLSTYKKE, GLADSAXE, HERLEV, UNDERVEJS, ANDET, UKENDT }

/** Fart som et køretøj (over 18 km/t) */
fun iBevægelse(p: Pos?): Boolean = (p?.fart ?: 0f) >= 5f

/**
 * Kører du, er du UNDERVEJS — også de sidste kilometer før Ølstykke eller lige efter Gladsaxe.
 * Bevægelse vinder over sted; ellers ville toget hjem blive til "på arbejde" ved Stenløse.
 */
fun stedFor(p: Pos?): Sted {
    if (p == null) return Sted.UKENDT
    if (iBevægelse(p)) return Sted.UNDERVEJS
    return when {
        Geo.afstand(p, Stops.ØLSTYKKE) <= Geo.GÅAFSTAND -> Sted.ØLSTYKKE
        Geo.afstand(p, Stops.GLADSAXE_L) <= 2000.0 -> Sted.GLADSAXE
        Geo.ved(p, Stops.HERLEV_ST, 350.0) || Geo.ved(p, Stops.HERLEV_L, 350.0) -> Sted.HERLEV
        else -> Sted.ANDET
    }
}

/**
 * Retningen: er du ved Ølstykke, skal du på arbejde; er du ved Gladsaxe, skal du hjem.
 * Ellers bestemmer klokken: før kl. 10 på arbejde, derefter hjem.
 */
fun retningFor(sted: Sted, nu: Long): Retning = when (sted) {
    Sted.ØLSTYKKE -> Retning.UD
    Sted.GLADSAXE -> Retning.HJEM
    else -> if (timeAf(nu) < 10) Retning.UD else Retning.HJEM
}

/**
 * Om turen skal følges af sig selv, når appen åbnes. Positionen bestemmer retningen, men
 * står du derhjemme om aftenen, er du ikke på vej på arbejde — så følges den kun i tidsrummet
 * hvor du plejer at rejse den vej. Trykker du selv på en afgang, følges den altid.
 */
fun følgSelv(retning: Retning, nu: Long): Boolean {
    val t = timeAf(nu)
    return if (retning == Retning.UD) t in 5..9 else t in 10..22
}
