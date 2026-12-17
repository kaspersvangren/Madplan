package dk.kasvan.afgang

import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/* ═══════════════════════════════════════════════════════════════════════
   Stoppesteder, ruter og grundbegreber.
   Alt her er den viden, vi fandt frem til med afgangstavlen:
   fulde HAFAS-nøgler (ikke polstrede numre), letbanen i Herlev er sit eget
   stoppested 250 m fra stationen, og H over Ballerup bygges af to strækninger.
   ═══════════════════════════════════════════════════════════════════════ */

val ZONE: ZoneId = ZoneId.of("Europe/Copenhagen")

data class Stop(val id: String, val navn: String, val kort: String, val lat: Double, val lon: Double)

object Stops {
    val ØLSTYKKE = Stop("A=1@O=Ølstykke St.@X=12159708@Y=55795640@U=86@L=8600712@", "Ølstykke St.", "Ølstykke", 55.795640, 12.159708)
    val HERLEV_ST = Stop("A=1@O=Herlev St.@X=12443678@Y=55718917@U=86@L=8600706@", "Herlev St.", "Herlev", 55.718917, 12.443678)
    val HERLEV_L = Stop("A=1@O=Herlev St. (Letbane)@X=12440432@Y=55720131@U=86@L=8603414@", "Herlev St. (Letbane)", "Herlev", 55.720131, 12.440432)
    val GLADSAXE_L = Stop("A=1@O=Gladsaxe Rådhus (Letbane)@X=12493487@Y=55743026@U=86@L=8603420@", "Gladsaxe Rådhus (Letbane)", "Gladsaxe Rådhus", 55.743026, 12.493487)
    val GLADSAXE_BUS = Stop("A=1@O=Buddinge, Gladsaxe Rådhus (Buddinge Torv)@X=12495527@Y=55742289@U=86@L=1724@", "Gladsaxe Rådhus (Buddinge Torv)", "Gladsaxe Rådhus", 55.742289, 12.495527)
    val HUSUM = Stop("A=1@O=Husum St.@X=12464029@Y=55709407@U=86@L=8600705@", "Husum St.", "Husum", 55.709407, 12.464029)
    val BALLERUP = Stop("A=1@O=Ballerup St.@X=12358343@Y=55729875@U=86@L=8600708@", "Ballerup St.", "Ballerup", 55.729875, 12.358343)

    val alle = listOf(ØLSTYKKE, HERLEV_ST, HERLEV_L, GLADSAXE_L, GLADSAXE_BUS, HUSUM, BALLERUP)
    fun find(id: String): Stop? = alle.firstOrNull { it.id == id }
}

object Produkt {
    const val S_TOG = 16
    const val BUS = 32
    const val LETBANE = 2048
}

/** UD = på arbejde (Ølstykke → Gladsaxe). HJEM = Gladsaxe → Ølstykke. */
enum class Retning { UD, HJEM }

/** Din tid ved skiftet på Ballerup: én perron, H kører ud og C kører ind. */
const val SKIFT_BALLERUP = 0

/**
 * En rute er to ben med ét skift: start → skiftAf (første køretøj), gå til skiftPå,
 * skiftPå → mål (andet køretøj). gangtid er DIN tid ved skiftet.
 */
data class Rute(
    val navn: String,
    val start: Stop,
    val skiftAf: Stop,
    val skiftPå: Stop,
    val mål: Stop,
    val førsteProdukter: Int,
    val andenProdukter: Int,
    val førsteLinjer: List<String>?,
    val andenLinjer: List<String>?,
    val gangtid: Int,
    /** Standardtid hjem/fra kontoret til start-stoppestedet, når positionen ikke kendes */
    val standardGang: Int,
    /** H fra Herlev til Ballerup og videre med C — kun hjemad over Herlev */
    val omvej: Boolean,
    /** Vises kun bag knappen "Vis 166" */
    val valgfri: Boolean,
)

object Ruter {
    val HJEM_HERLEV = Rute("Herlev", Stops.GLADSAXE_L, Stops.HERLEV_L, Stops.HERLEV_ST, Stops.ØLSTYKKE,
        Produkt.LETBANE, Produkt.S_TOG, null, null, gangtid = 4, standardGang = 4, omvej = true, valgfri = false)
    val HJEM_HUSUM = Rute("Husum", Stops.GLADSAXE_BUS, Stops.HUSUM, Stops.HUSUM, Stops.ØLSTYKKE,
        Produkt.BUS, Produkt.S_TOG, listOf("166"), null, gangtid = 2, standardGang = 4, omvej = false, valgfri = true)
    val UD_HERLEV = Rute("Herlev", Stops.ØLSTYKKE, Stops.HERLEV_ST, Stops.HERLEV_L, Stops.GLADSAXE_L,
        Produkt.S_TOG, Produkt.LETBANE, null, null, gangtid = 4, standardGang = 7, omvej = false, valgfri = false)
    val UD_HUSUM = Rute("Husum", Stops.ØLSTYKKE, Stops.HUSUM, Stops.HUSUM, Stops.GLADSAXE_BUS,
        Produkt.S_TOG, Produkt.BUS, null, listOf("166"), gangtid = 2, standardGang = 7, omvej = false, valgfri = true)

    fun for_(r: Retning, visAlt: Boolean): List<Rute> =
        (if (r == Retning.HJEM) listOf(HJEM_HERLEV, HJEM_HUSUM) else listOf(UD_HERLEV, UD_HUSUM))
            .filter { visAlt || !it.valgfri }
}

enum class Art { LETBANE, STOG, BUS }

/**
 * Ét køretøj fra ét stoppested til et andet. Tider i millisekunder.
 * afgang/ankomst er realtid når den findes, ellers køreplanen.
 */
data class Ben(
    val linje: String,
    val art: Art,
    val fra: String,
    val til: String,
    val planlagt: Long,
    val afgang: Long,
    val planAnk: Long,
    val ankomst: Long,
    val aflyst: Boolean,
    /** Ankomsten er vores skøn (letbanens forsinkelse ført med over), ikke en melding */
    val skønnet: Boolean = false,
    /** Rejseplanen har meldt tider fra køretøjet */
    val realtid: Boolean = false,
) {
    val forsinkelse: Int get() = minutter(planlagt, afgang)
    val ankForsinkelse: Int get() = minutter(planAnk, ankomst)
    /** Samme køretøj genkendes på linje, planlagt afgang og stoppested — realtid flytter de andre tal */
    val nøgle: String get() = "$linje|$planlagt|$fra|$til"
}

/** Hele minutter fra a til b (afrundet) */
fun minutter(a: Long, b: Long): Int = Math.round((b - a) / 60000.0).toInt()

/**
 * En konkret rejse: en række ben med et krav til skiftetid mellem hvert par.
 * fraTrin fortæller, hvor i ruten første ben hører til: 0 = fra start, 1 = fra skiftet
 * (fx hvis du åbner appen på Herlev St. eller allerede sidder i toget).
 */
data class Rejse(val rute: Rute, val ben: List<Ben>, val krav: List<Int>, val fraTrin: Int = 0) {
    init { require(krav.size == ben.size - 1) { "krav skal have ét tal pr. skift" } }
    val afgang: Long get() = ben.first().afgang
    val ankomst: Long get() = ben.last().ankomst
    val omvej: Boolean get() = ben.size == 3
    val nøgle: String get() = ben.joinToString("¦") { it.nøgle }
    fun vent(i: Int): Int = minutter(ben[i].ankomst, ben[i + 1].afgang)
}

/** Tidspunkter fra Rejseplanen: "2026-12-17" og "15:31:00", altid dansk tid */
fun tilTid(dato: String?, tid: String?): Long? {
    if (dato.isNullOrBlank() || tid.isNullOrBlank()) return null
    return try {
        val d = LocalDate.parse(dato)
        val t = LocalTime.parse(if (tid.length == 5) "$tid:00" else tid)
        d.atTime(t).atZone(ZONE).toInstant().toEpochMilli()
    } catch (e: Exception) {
        null
    }
}

fun ur(ms: Long): String {
    val t = Instant.ofEpochMilli(ms).atZone(ZONE)
    return "%02d:%02d".format(t.hour, t.minute)
}

fun timeAf(ms: Long): Int = Instant.ofEpochMilli(ms).atZone(ZONE).hour
