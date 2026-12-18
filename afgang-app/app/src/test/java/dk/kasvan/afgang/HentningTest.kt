package dk.kasvan.afgang

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.URLDecoder

/**
 * Prøver med en opdigtet Rejseplan, der svarer som den RIGTIGE: kun de næste 6 afgange fra det
 * tidspunkt der spørges om, og flere sider via scrF. Den første opdigtede Rejseplan sendte alt
 * uanset tidspunkt — derfor opdagede prøverne ikke, at morgenturen kunne blive tom.
 */
class HentningTest {

    private val DATO = "2026-12-18"
    private fun t(hhmm: String): Long = tilTid(DATO, "$hhmm:00")!!

    private fun tur(linje: String, kat: String, afg: Long, ank: Long): String {
        fun d(ms: Long) = """{"date":"$DATO","time":"${ur(ms)}:00"}"""
        return """{"LegList":{"Leg":[{"type":"JNY","name":"$kat $linje","Product":[{"line":"$linje","catOutL":"$kat"}],"Origin":${d(afg)},"Destination":${d(ank)}}]}}"""
    }

    /** Køreplan: linje hvert `hver` minut fra `fra` til `til`, varighed `min` */
    private fun køreplan(linje: String, kat: String, fra: String, til: String, hver: Int, min: Int): List<Pair<Long, String>> {
        val ud = ArrayList<Pair<Long, String>>()
        var a = t(fra)
        while (a <= t(til)) { ud += a to tur(linje, kat, a, a + min * 60000L); a += hver * 60000L }
        return ud
    }

    private class ÆgteNet(val nu: Long, val data: Map<String, List<Pair<Long, String>>>) : Net {
        val kald = ArrayList<String>()
        override fun hent(url: String): String {
            val u = URLDecoder.decode(url, "UTF-8")
            kald += u
            fun p(k: String) = u.substringAfter("&$k=", "").substringBefore("&").ifEmpty { null }
            val key = "${p("originId")}|${p("destId")}|${p("products")}"
            val liste = data[key]?.sortedBy { it.first } ?: return """{"errorCode":"H890","errorText":"no result found"}"""
            val ctx = p("context")
            val start = if (ctx != null) ctx.removePrefix("side:").toInt() else {
                val tid = p("time")?.let { tilTid(p("date"), it) } ?: nu
                liste.indexOfFirst { it.first >= tid }.let { if (it < 0) liste.size else it }
            }
            val side = liste.drop(start).take(6)
            val næste = if (start + 6 < liste.size) ""","scrF":"side:${start + 6}"""" else ""
            return """{"Trip":[${side.joinToString(",") { it.second }}]$næste}"""
        }
    }

    private fun k(fra: Stop, til: Stop, p: Int) = "${fra.id}|${til.id}|$p"

    /** Morgen: letbane hvert 5. min (10 min), C fra Ølstykke hvert 10. min (21 min) */
    private fun morgen(nu: Long) = ÆgteNet(nu, mapOf(
        k(Stops.ØLSTYKKE, Stops.HERLEV_ST, Produkt.S_TOG) to køreplan("C", "S-Tog", "06:01", "10:00", 10, 21),
        k(Stops.HERLEV_L, Stops.GLADSAXE_L, Produkt.LETBANE) to køreplan("L", "Letbane", "06:00", "10:00", 5, 10),
    ))

    @Test fun morgenturenErIkkeTomNårLetbanenKørerTit() {
        val nu = t("07:20")
        val lager = Lager()
        val r = Hentning.hent(morgen(nu), lager, Ruter.for_(Retning.UD, false), false, nu)
        assertTrue(r.fejl.isEmpty())
        val rækker = Planlæg.rækker(Planlæg.saml(lager, Retning.UD, false), nu)
        // C 07:21 er i Herlev 07:42, klar 07:46 → letbanen 07:50. Mindst de næste fire tog skal kunne kobles.
        val tog = rækker.map { ur(it.første.afgang) }
        assertTrue("fik $tog", tog.containsAll(listOf("07:21", "07:31", "07:41", "07:51")))
        assertEquals("07:50", ur(rækker.first { ur(it.første.afgang) == "07:21" }.veje[0].ben[0].afgang))
    }

    @Test fun denGamleHentningVilleHaveGivetTomListe() {
        // Bevis for fejlen: letbanen hentet fra "nu" (6 afgange) når ikke frem til det første tog i Herlev
        val nu = t("07:20")
        val net = morgen(nu)
        val lager = Lager()
        Planlæg.søgninger(Ruter.UD_HERLEV, false).forEach { s -> lager.flet(s, Rejseplan.hent(net, s), nu) }
        assertTrue(Planlæg.rækker(Planlæg.saml(lager, Retning.UD, false), nu).isEmpty())
    }

    @Test fun hjemturenVirkerStadig() {
        val nu = t("15:30")
        val net = ÆgteNet(nu, mapOf(
            k(Stops.GLADSAXE_L, Stops.HERLEV_L, Produkt.LETBANE) to køreplan("L", "Letbane", "14:00", "18:00", 6, 10),
            k(Stops.HERLEV_ST, Stops.ØLSTYKKE, Produkt.S_TOG) to køreplan("C", "S-Tog", "14:03", "18:00", 10, 22),
            k(Stops.HERLEV_ST, Stops.BALLERUP, Produkt.S_TOG) to (køreplan("C", "S-Tog", "14:03", "18:00", 10, 8) +
                køreplan("H", "S-Tog", "14:18", "18:00", 20, 8)),
            k(Stops.BALLERUP, Stops.ØLSTYKKE, Produkt.S_TOG) to køreplan("C", "S-Tog", "14:12", "18:00", 10, 13),
        ))
        val lager = Lager()
        Hentning.hent(net, lager, Ruter.for_(Retning.HJEM, false), false, nu)
        val rækker = Planlæg.rækker(Planlæg.saml(lager, Retning.HJEM, false), nu)
        assertTrue(rækker.size >= 4)
        assertTrue("H over Ballerup skal være med", rækker.any { r -> r.veje.any { it.ben.size == 2 } })
    }

    @Test fun vejenVidereHentesFraNårDuErFremme() {
        val nu = t("07:20")
        val net = morgen(nu)
        Hentning.hent(net, Lager(), Ruter.for_(Retning.UD, false), false, nu)
        // Letbanen spørges fra 07:41 (C 07:21 er fremme 07:42, minus et minut) — ikke fra 07:20
        val letbane = net.kald.first { it.contains("products=2048") }
        assertTrue(letbane, letbane.contains("time=07:41"))
    }
}
