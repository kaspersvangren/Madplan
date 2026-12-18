package dk.kasvan.afgang

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Prøver på rejselogikken med opdigtede svar fra Rejseplanen.
 * Scenarierne er dem, vi har mødt i virkeligheden med afgangstavlen.
 */
class RejseTest {

    /* ── opdigtet Rejseplan ───────────────────────────────────────── */

    private val DATO = "2026-12-17"
    private fun t(hhmm: String): Long = tilTid(DATO, "$hhmm:00")!!

    /** Én tur med ét ben, som Rejseplanen sender den */
    private fun tur(linje: String, kat: String, afg: String, ank: String, rtAfg: String? = null, rtAnk: String? = null,
                    aflystNote: Boolean = false, aflystOrigin: Boolean = false): String {
        val noter = if (aflystNote) ""","Notes":{"Note":[{"key":"text.realtime.journey.cancelled","cancelled":true}]}""" else ""
        val o = """{"date":"$DATO","time":"$afg:00"${rtAfg?.let { ""","rtTime":"$it:00","rtDate":"$DATO"""" } ?: ""}${if (aflystOrigin) ""","cancelled":true,"cancelledDeparture":true""" else ""}}"""
        val d = """{"date":"$DATO","time":"$ank:00"${rtAnk?.let { ""","rtTime":"$it:00","rtDate":"$DATO"""" } ?: ""}}"""
        return """{"LegList":{"Leg":[{"type":"JNY","name":"$kat $linje","Product":[{"line":"$linje","catOutL":"$kat"}],"Origin":$o,"Destination":$d$noter}]}}"""
    }

    /** Net der svarer ud fra hvilke stoppesteder der spørges om */
    private class FalskNet(val svar: MutableMap<String, List<String>>) : Net {
        val kald = ArrayList<String>()
        var fejl = false
        override fun hent(url: String): String {
            kald += url
            if (fejl) throw java.io.IOException("netværk væk")
            val u = java.net.URLDecoder.decode(url, "UTF-8")
            val fra = u.substringAfter("originId=").substringBefore("&")
            val til = u.substringAfter("destId=").substringBefore("&")
            val prod = u.substringAfter("products=").substringBefore("&")
            val ture = svar["$fra|$til|$prod"] ?: return """{"errorCode":"H890","errorText":"no result found"}"""
            return """{"Trip":[${ture.joinToString(",")}]}"""
        }
    }

    private fun nøgle(fra: Stop, til: Stop, p: Int) = "${fra.id}|${til.id}|$p"

    /** En almindelig eftermiddag: letbaner hvert 6. min, C hvert 10., H hvert 20. */
    private fun hjemNet(letbaneAflyst: String? = null, letbaneForsinket: Pair<String, String>? = null,
                        cAflyst: String? = null): FalskNet {
        val letbane = listOf("15:30", "15:36", "15:42", "15:48", "15:54", "16:00").map { a ->
            val h = a.substring(0, 2).toInt(); val m = a.substring(3).toInt() + 10
            val ank = "%02d:%02d".format(h + m / 60, m % 60)
            val rt = if (letbaneForsinket?.first == a) letbaneForsinket.second else null
            tur("L", "Letbane", a, ank, rtAfg = rt, aflystNote = a == letbaneAflyst)
        }
        val cDirekte = listOf("15:43" to "16:05", "15:53" to "16:15", "16:03" to "16:25", "16:13" to "16:35", "16:23" to "16:45")
            .map { (a, k) -> tur("C", "S-Tog", a, k, aflystOrigin = a == cAflyst) }
        val tilBallerup = listOf("15:38" to "15:46", "15:43" to "15:51", "15:53" to "16:01", "15:58" to "16:06", "16:03" to "16:11")
            .map { (a, k) -> tur(if (a == "15:38" || a == "15:58") "H" else "C", "S-Tog", a, k) }
        val fraBallerup = listOf("15:52" to "16:05", "16:02" to "16:15", "16:12" to "16:25", "16:22" to "16:35")
            .map { (a, k) -> tur("C", "S-Tog", a, k) }
        return FalskNet(mutableMapOf(
            nøgle(Stops.GLADSAXE_L, Stops.HERLEV_L, Produkt.LETBANE) to letbane,
            nøgle(Stops.HERLEV_ST, Stops.ØLSTYKKE, Produkt.S_TOG) to cDirekte,
            nøgle(Stops.HERLEV_ST, Stops.BALLERUP, Produkt.S_TOG) to tilBallerup,
            nøgle(Stops.BALLERUP, Stops.ØLSTYKKE, Produkt.S_TOG) to fraBallerup,
        ))
    }

    private fun hentAlt(net: Net, lager: Lager, r: Retning, nu: Long) {
        Ruter.for_(r, false).flatMap { Planlæg.søgninger(it, false) }.forEach { s ->
            lager.flet(s, Rejseplan.hent(net, s), nu)
        }
    }

    private fun plan(net: Net = hjemNet(), r: Retning = Retning.HJEM, nu: Long = t("15:25")): Plan {
        val lager = Lager()
        hentAlt(net, lager, r, nu)
        return Planlæg.saml(lager, r, false)
    }

    /* ── tolkning ─────────────────────────────────────────────────── */

    @Test fun jsonLæserRejseplanensForm() {
        val j = Json.læs("""{"a":[1,2.5,"x\"y"],"b":{"c":true,"d":null},"e":"æøå \u00e6"}""").obj()!!
        assertEquals(listOf(1.0, 2.5, "x\"y"), j["a"])
        assertTrue(j["b"].obj()!!.sandt("c"))
        assertEquals("æøå æ", j["e"])
    }

    @Test fun aflysningLæsesAlleTreSteder() {
        val note = Rejseplan.tolkTur(Json.læs(tur("L", "Letbane", "15:30", "15:40", aflystNote = true)).obj()!!, "a", "b")!!
        val origin = Rejseplan.tolkTur(Json.læs(tur("C", "S-Tog", "15:43", "16:05", aflystOrigin = true)).obj()!!, "a", "b")!!
        val ingen = Rejseplan.tolkTur(Json.læs(tur("C", "S-Tog", "15:43", "16:05")).obj()!!, "a", "b")!!
        assertTrue(note.aflyst)
        assertTrue(origin.aflyst)
        assertFalse(ingen.aflyst)
    }

    @Test fun letbanensForsinkelseFøresMedTilAnkomsten() {
        val b = Rejseplan.tolkTur(Json.læs(tur("L", "Letbane", "15:29", "15:39", rtAfg = "15:31")).obj()!!, "a", "b")!!
        assertEquals(2, b.forsinkelse)
        assertEquals(t("15:41"), b.ankomst)
        assertTrue(b.skønnet)
        // S-toget kan godt hente ind — der røres ikke ved ankomsten
        val c = Rejseplan.tolkTur(Json.læs(tur("C", "S-Tog", "15:43", "16:05", rtAfg = "15:47", rtAnk = "16:06")).obj()!!, "a", "b")!!
        assertEquals(t("16:06"), c.ankomst)
        assertFalse(c.skønnet)
    }

    @Test fun ingenForbindelseErIkkeEnFejl() {
        val net = FalskNet(mutableMapOf())
        assertTrue(Rejseplan.hent(net, Søgning(Stops.ØLSTYKKE, Stops.HERLEV_ST, Produkt.S_TOG)).isEmpty())
    }

    /* ── kobling og blokke ────────────────────────────────────────── */

    @Test fun hOverBallerupSysSammenOgStårØverst() {
        val p = plan()
        // Letbane 15:30 → Herlev 15:40, gangtid 4 → klar 15:44. Direkte C 15:53 → 16:15. H 15:58 → Ballerup 16:06 → C 16:12 → 16:25.
        // Letbane 15:36 → Herlev 15:46 → klar 15:50: C 15:53 → 16:15 (6 min skift) og H? H 15:58 → C 16:12 → 16:25 — senere, så kun C.
        val r = Planlæg.rækker(p, t("15:25")).first { ur(it.første.afgang) == "15:42" }
        // 15:42 → Herlev 15:52 → klar 15:56: H 15:58 → C 16:12 → 16:25 og direkte C 16:03 → 16:25. Samme ankomst: begge veje, H øverst.
        assertEquals(t("16:25"), r.ankomst)
        assertEquals(2, r.veje.size)
        assertEquals("H", r.veje[0].ben[0].linje)
        assertEquals("C", r.veje[1].ben[0].linje)
    }

    @Test fun blokBeholderSenesteOgDenRummelige() {
        val p = plan()
        val blokke = Planlæg.blokke(Planlæg.rækker(p, t("15:25")))
        val b1625 = blokke.first { it.ankomst == t("16:25") }
        // 15:48 er seneste til 16:25, men med kun 5 min skift (stramt) — så 15:42 (11 min) står med
        assertEquals(listOf("15:42", "15:48"), b1625.rækker.map { ur(it.første.afgang) })
        assertTrue(blokke.zipWithNext().all { (a, b) -> a.ankomst < b.ankomst })
    }

    @Test fun aflystLetbaneStårPåSinPladsITiden() {
        val p = plan(hjemNet(letbaneAflyst = "15:36"))
        val blokke = Planlæg.blokke(Planlæg.rækker(p, t("15:25")))
        val aflyst = blokke.flatMap { it.rækker }.filter { it.aflyst }
        assertEquals(listOf("15:36"), aflyst.map { ur(it.første.afgang) })
        blokke.forEach { b -> assertEquals(b.rækker.sortedBy { it.første.afgang }, b.rækker) }
    }

    @Test fun hjemOgUdBlanderIkkeHylder() {
        val lager = Lager()
        hentAlt(hjemNet(), lager, Retning.HJEM, t("15:25"))
        val ud = Planlæg.saml(lager, Retning.UD, false)
        // Ingen data for udturen er hentet: der må ikke kobles letbane til letbane
        assertTrue(Planlæg.rækker(ud, t("15:25")).isEmpty())
    }

    @Test fun bedsteRegnerMedGåtiden() {
        val p = plan()
        val nu = t("15:25")
        // 4 min gang: 15:30 kan nås (5 min) → C 15:53 → 16:15? nej — se blokkene: 15:30 og 15:36 lander begge 16:15; seneste er 15:36
        val r = Planlæg.bedste(p, nu) { 4 }!!
        assertEquals("15:36", ur(r.afgang))
        assertEquals(t("16:15"), r.ankomst)
        // 15 min gang: først 15:42 kan nås → 16:25, H-vejen
        val r2 = Planlæg.bedste(p, nu) { 15 }!!
        assertEquals("15:42", ur(r2.afgang))
        assertEquals("H", r2.ben[1].linje)
        assertEquals(listOf(4, 0), r2.krav)
    }

    @Test fun enFejletHentningRørerIkkeLageret() {
        val net = hjemNet()
        val lager = Lager()
        hentAlt(net, lager, Retning.HJEM, t("15:25"))
        net.fejl = true
        try { hentAlt(net, lager, Retning.HJEM, t("15:26")) } catch (e: Exception) { }
        assertTrue(Planlæg.rækker(Planlæg.saml(lager, Retning.HJEM, false), t("15:26")).isNotEmpty())
    }

    /* ── følgeren ─────────────────────────────────────────────────── */

    /** Kontoret: et par hundrede meter fra letbanen */
    private val kontor = Pos(55.7452, 12.4985, 20f, 0f, 0)
    private fun pos(stop: Stop, fart: Float = 0f, tid: Long) = Pos(stop.lat, stop.lon, 15f, fart, tid)
    private fun midtvejs(a: Stop, b: Stop, f: Double, tid: Long) =
        Pos(a.lat + (b.lat - a.lat) * f, a.lon + (b.lon - a.lon) * f, 20f, 12f, tid)

    @Test fun helTurHjemMedStramtSkiftOgNæsteTog() {
        val nu0 = t("15:25")
        val p0 = plan()
        val f = Følge(Planlæg.bedste(p0, nu0) { 4 }!!, Retning.HJEM, låst = false, startPos = kontor.copy(tid = nu0), startTid = nu0)
        assertEquals("15:36", ur(f.rejse.afgang))

        // På perronen ved Gladsaxe Rådhus
        var n = t("15:34")
        Følger.skridt(f, p0, n, pos(Stops.GLADSAXE_L, tid = n)) { 1 }
        assertEquals(Fase.VENTER, f.fase)

        // Letbanen kører — 4 min forsinket. Ankomst Herlev 15:50 (skøn), C 15:53 giver 3 min < 4
        val p1 = plan(hjemNet(letbaneForsinket = "15:36" to "15:40"))
        n = t("15:43")
        val ev = Følger.skridt(f, p1, n, midtvejs(Stops.GLADSAXE_L, Stops.HERLEV_L, 0.3, n)) { 1 }
        assertEquals(Fase.KØRER, f.fase)
        val mistet = ev.filterIsInstance<Hændelse.MistetSkift>().single()
        assertEquals(3, mistet.vent)
        assertNotNull(f.alternativ)
        // Kun én vibration for samme skift
        n = t("15:44")
        assertTrue(Følger.skridt(f, p1, n, midtvejs(Stops.GLADSAXE_L, Stops.HERLEV_L, 0.5, n)) { 1 }.isEmpty())

        // Fremme i Herlev
        n = t("15:50")
        Følger.skridt(f, p1, n, pos(Stops.HERLEV_L, tid = n)) { 1 }
        assertEquals(Fase.SKIFTER, f.fase)

        // C 15:53 kører, du står stadig på perronen → næste
        n = t("15:55")
        Følger.skridt(f, p1, n, pos(Stops.HERLEV_ST, tid = n)) { 1 }
        assertEquals(Fase.SKIFTER, f.fase)
        assertTrue(f.rejse.ben[1].afgang > t("15:53"))
        assertEquals("nåede ikke", f.ændringer.last().grund)

        // Du kommer med og er fremme
        val næste = f.rejse.ben[1]
        n = næste.afgang + 3 * 60000
        Følger.skridt(f, p1, n, midtvejs(Stops.HERLEV_ST, Stops.ØLSTYKKE, 0.2, n)) { 1 }
        assertEquals(Fase.KØRER, f.fase)
        n = f.rejse.ankomst
        Følger.skridt(f, p1, n, pos(Stops.ØLSTYKKE, tid = n)) { 1 }
        assertEquals(Fase.SLUT, f.fase)
        assertEquals("fremme", f.slutGrund)
    }

    @Test fun aflystAfgangGiverVibrationOgErstatning() {
        val nu = t("15:25")
        val f = Følge(Planlæg.bedste(plan(), nu) { 4 }!!, Retning.HJEM, låst = true, startPos = kontor.copy(tid = nu), startTid = nu)
        assertEquals("15:36", ur(f.rejse.afgang))
        val ev = Følger.skridt(f, plan(hjemNet(letbaneAflyst = "15:36")), t("15:27"), kontor.copy(tid = t("15:27"))) { 4 }
        val a = ev.filterIsInstance<Hændelse.Aflyst>().single()
        assertEquals("15:36", ur(a.ben.afgang))
        assertNotNull(a.erstatning)
        assertEquals("aflyst", f.ændringer.single().grund)
        assertTrue(f.senere >= 0)
        // Samme aflysning melder ikke igen
        assertTrue(Følger.skridt(f, plan(hjemNet(letbaneAflyst = "15:36")), t("15:28"), kontor.copy(tid = t("15:28"))) { 4 }.isEmpty())
    }

    @Test fun aflystToMensDuSidderILetbanen() {
        val nu = t("15:25")
        val f = Følge(Planlæg.bedste(plan(), nu) { 4 }!!, Retning.HJEM, låst = true, startPos = kontor.copy(tid = nu), startTid = nu)
        val n = t("15:40")
        Følger.skridt(f, plan(), n, midtvejs(Stops.GLADSAXE_L, Stops.HERLEV_L, 0.4, n)) { 1 }
        assertEquals(Fase.KØRER, f.fase)
        val c = f.rejse.ben[1]
        val ev = Følger.skridt(f, plan(hjemNet(cAflyst = ur(c.afgang))), t("15:41"), midtvejs(Stops.GLADSAXE_L, Stops.HERLEV_L, 0.5, t("15:41"))) { 1 }
        assertEquals(1, ev.filterIsInstance<Hændelse.Aflyst>().size)
        assertTrue(f.rejse.ben[1].afgang > c.afgang)
    }

    @Test fun blevHjemmeSlutterTuren() {
        val nu = t("15:25")
        val f = Følge(Planlæg.bedste(plan(), nu) { 4 }!!, Retning.HJEM, låst = false, startPos = kontor.copy(tid = nu), startTid = nu)
        val a = f.rejse.afgang
        // Du rører dig ikke — afgangen kører
        var n = nu
        while (n < a + 3 * 60000 && f.fase != Fase.SLUT) {
            Følger.skridt(f, plan(), n, kontor.copy(tid = n)) { 4 }
            n += 30000
        }
        assertEquals(Fase.SLUT, f.fase)
        assertEquals("blev", f.slutGrund)
    }

    @Test fun udenPositionFølgerDenTiden() {
        val nu = t("15:25")
        val f = Følge(Planlæg.bedste(plan(), nu) { 4 }!!, Retning.HJEM, låst = true, startPos = null, startTid = nu)
        Følger.skridt(f, plan(), f.rejse.afgang + 70000, null) { 4 }
        assertEquals(Fase.KØRER, f.fase)
        Følger.skridt(f, plan(), f.rejse.ben[0].ankomst, null) { 4 }
        assertEquals(Fase.SKIFTER, f.fase)
    }

    @Test fun findOmbordINetopDetKøretøj() {
        val p = plan()
        // Midt mellem Gladsaxe og Herlev kl. 15:47 — letbanen 15:42 er der
        val n = t("15:47")
        val f = Følger.findOmbord(p, midtvejs(Stops.GLADSAXE_L, Stops.HERLEV_L, 0.5, n), n)
        assertNotNull(f)
        assertEquals("15:42", ur(f!!.rejse.afgang))
        assertEquals(Fase.KØRER, f.fase)
        // Står du stille hjemme, er du ikke ombord
        assertNull(Følger.findOmbord(p, Pos(55.80, 12.17, 500f, 0f, n), n))
    }

    @Test fun retningFølgerStedetFørKlokken() {
        assertEquals(Retning.UD, retningFor(Sted.ØLSTYKKE, t("17:00")))
        assertEquals(Retning.HJEM, retningFor(Sted.GLADSAXE, t("08:00")))
        assertEquals(Retning.UD, retningFor(Sted.ANDET, t("09:59")))
        assertEquals(Retning.HJEM, retningFor(Sted.ANDET, t("10:00")))
        assertFalse(følgSelv(Retning.UD, t("17:00")))
        assertTrue(følgSelv(Retning.UD, t("07:30")))
    }

    /* ── morgenturen ──────────────────────────────────────────────── */

    private fun udNet(cForsinket: Pair<String, String>? = null): FalskNet {
        val c = listOf("07:31" to "07:52", "07:41" to "08:02", "07:51" to "08:12").map { (a, k) ->
            val rt = cForsinket?.takeIf { it.first == a }
            tur("C", "S-Tog", a, k, rtAfg = rt?.second, rtAnk = rt?.let {
                val d = minutter(t(a), t(it.second)); ur(t(k) + d * 60000L) })
        }
        val l = listOf("07:58", "08:04", "08:10", "08:16", "08:22").map { a ->
            val h = a.substring(0, 2).toInt(); val m = a.substring(3).toInt() + 10
            tur("L", "Letbane", a, "%02d:%02d".format(h + m / 60, m % 60))
        }
        return FalskNet(mutableMapOf(
            nøgle(Stops.ØLSTYKKE, Stops.HERLEV_ST, Produkt.S_TOG) to c,
            nøgle(Stops.HERLEV_L, Stops.GLADSAXE_L, Produkt.LETBANE) to l,
        ))
    }

    @Test fun morgenFraØlstykkeTilGladsaxe() {
        val p = plan(udNet(), Retning.UD, t("07:20"))
        val r = Planlæg.bedste(p, t("07:20")) { 7 }!!
        assertEquals("07:31", ur(r.afgang))
        assertEquals("L", r.ben[1].linje)
        assertEquals(t("08:08"), r.ankomst)
        assertEquals(listOf(4), r.krav)
        // Ingen H over Ballerup om morgenen
        assertTrue(Planlæg.rækker(p, t("07:20")).all { rk -> rk.veje.all { it.ben.size == 1 } })
    }

    @Test fun morgenForsinketTogGiverMistetLetbane() {
        val nu = t("07:20")
        val hjem = Pos(55.7935, 12.1660, 15f, 0f, nu)
        val f = Følge(Planlæg.bedste(plan(udNet(), Retning.UD, nu), nu) { 7 }!!, Retning.UD, låst = false, startPos = hjem, startTid = nu)
        // C 07:31 er 4 min forsinket → Herlev 07:56 → letbanen 07:58 giver 2 min < 4
        val p = plan(udNet(cForsinket = "07:31" to "07:35"), Retning.UD, nu)
        val n = t("07:40")
        val ev = Følger.skridt(f, p, n, midtvejs(Stops.ØLSTYKKE, Stops.HERLEV_ST, 0.25, n)) { 1 }
        assertEquals(Fase.KØRER, f.fase)
        val m = ev.filterIsInstance<Hændelse.MistetSkift>().single()
        assertEquals("07:58", ur(m.ben.afgang))
        assertEquals("08:04", ur(f.alternativ!!.first().afgang))
    }

    @Test fun hjemme600MeterFraStationenErIkkeOmbord() {
        val nu = t("07:20")
        val hjem = Pos(55.7905, 12.1610, 15f, 0f, nu)   // ca. 600 m fra Ølstykke St.
        val p = plan(udNet(), Retning.UD, nu)
        val f = Følge(Planlæg.bedste(p, nu) { 8 }!!, Retning.UD, låst = false, startPos = hjem, startTid = nu)
        val a = f.rejse.afgang
        var n = nu
        while (n <= a + 3 * 60000 && f.fase != Fase.SLUT) {
            Følger.skridt(f, p, n, hjem.copy(tid = n)) { 8 }
            assertTrue("må ikke tro du er i toget", f.fase != Fase.KØRER)
            n += 15000
        }
        assertEquals("blev", f.slutGrund)
    }

    @Test fun gårManTilStationenOgKommerForSentTagerDenNæste() {
        val nu = t("07:20")
        val hjem = Pos(55.7905, 12.1610, 15f, 0f, nu)
        val p = plan(udNet(), Retning.UD, nu)
        val f = Følge(Planlæg.bedste(p, nu) { 8 }!!, Retning.UD, låst = false, startPos = hjem, startTid = nu)
        val første = f.rejse.afgang
        // Du går, men når kun halvvejs, før toget kører
        val halvvejs = Pos((hjem.lat + Stops.ØLSTYKKE.lat) / 2, (hjem.lon + Stops.ØLSTYKKE.lon) / 2, 15f, 1.3f, 0)
        Følger.skridt(f, p, første - 4 * 60000, halvvejs.copy(tid = første - 4 * 60000)) { 4 }
        Følger.skridt(f, p, første + 2 * 60000, halvvejs.copy(tid = første + 2 * 60000)) { 4 }
        assertEquals(Fase.VENTER, f.fase)
        assertTrue(f.rejse.afgang > første)
    }

    /* ── 1.1.0: undervejs ─────────────────────────────────────────── */

    @Test fun fartRegnesUdAfToMålinger() {
        val a = Pos(55.72, 12.40, 30f, null, t("16:00"))
        val b = Pos(55.72, 12.40 + 0.0080, 30f, null, t("16:00") + 30000)   // ca. 500 m på 30 s
        val f = Geo.fart(a, b)!!
        assertTrue("ca. 17 m/s, fik $f", f in 14f..20f)
        // Støj inden for usikkerheden er ikke fart
        assertEquals(0f, Geo.fart(a, a.copy(lon = 12.4003, tid = a.tid + 30000))!!, 0.001f)
        // For tæt eller for langt mellem målingerne: ved det ikke
        assertNull(Geo.fart(a, b.copy(tid = a.tid + 5000)))
    }

    @Test fun placeringPåStrækningen() {
        val midt = Pos((Stops.HERLEV_ST.lat + Stops.ØLSTYKKE.lat) / 2, (Stops.HERLEV_ST.lon + Stops.ØLSTYKKE.lon) / 2, 20f, 15f, 0)
        assertEquals(0.5, Geo.andel(midt, Stops.HERLEV_ST, Stops.ØLSTYKKE), 0.02)
        assertEquals(0.0, Geo.andel(pos(Stops.HERLEV_ST, tid = 0), Stops.HERLEV_ST, Stops.ØLSTYKKE), 0.01)
        // Før start og efter mål låses til enderne
        assertEquals(1.0, Geo.andel(Pos(55.82, 12.10, 20f, 0f, 0), Stops.HERLEV_ST, Stops.ØLSTYKKE), 0.0)
    }

    @Test fun bevægelseVinderOverSted() {
        // I toget 1 km før Ølstykke kl. 16:20 — det er hjemturen, ikke "på arbejde"
        val iToget = Pos(55.7880, 12.1750, 20f, 17f, t("16:20"))
        assertEquals(Sted.UNDERVEJS, stedFor(iToget))
        assertEquals(Retning.HJEM, retningFor(stedFor(iToget), t("16:20")))
        // Står du stille samme sted, er du ved Ølstykke
        assertEquals(Sted.ØLSTYKKE, stedFor(iToget.copy(fart = 0f)))
    }

    @Test fun jegSidderIListerKøretøjerDerKører() {
        val p = plan()
        val n = t("15:47")
        val liste = Følger.undervejs(p, null, n)
        // Letbanerne 15:42 (→15:52) og 15:36 (→15:46 er fremme) — kun 15:42 kører; H 15:38→15:46 er fremme
        assertTrue(liste.any { it.ben[0].linje == "L" && ur(it.ben[0].afgang) == "15:42" })
        assertTrue(liste.none { ur(it.ben[0].afgang) == "15:36" })
        // Med position: den nærmeste først
        val iLetbanen = midtvejs(Stops.GLADSAXE_L, Stops.HERLEV_L, 0.5, n)
        assertEquals("15:42", ur(Følger.undervejs(p, iLetbanen, n).first().ben[0].afgang))
        // "Jeg sidder i" giver en låst tur i køretøjet
        val f = Følger.ombord(liste.first(), Retning.HJEM, null, n, låst = true)
        assertEquals(Fase.KØRER, f.fase)
        assertTrue(f.låst)
    }

    @Test fun findOmbordITogetPåVejHjem() {
        val p = plan()
        // I C 15:53 fra Herlev mod Ølstykke kl. 16:04 — omtrent halvvejs, i fart
        val n = t("16:04")
        val c = p.rute("Herlev")!!.veje.first { it.size == 1 && ur(it[0].afgang) == "15:53" }
        val her = Pos((Stops.HERLEV_ST.lat + Stops.ØLSTYKKE.lat) / 2, (Stops.HERLEV_ST.lon + Stops.ØLSTYKKE.lon) / 2, 60f, 16f, n)
        val f = Følger.findOmbord(p, her, n)
        assertNotNull(f)
        assertEquals(c[0].nøgle, f!!.rejse.ben[0].nøgle)
        assertEquals(1, f.rejse.fraTrin)
    }

    @Test fun påPerronenErIkkeGåNu() {
        val n = t("15:35")
        assertTrue(Geo.påStop(pos(Stops.GLADSAXE_L, tid = n), Stops.GLADSAXE_L.id, n))
        // Bussens stop ved Gladsaxe Rådhus tæller også
        assertTrue(Geo.påStop(pos(Stops.GLADSAXE_BUS, tid = n), Stops.GLADSAXE_L.id, n))
        // Herlev: letbanen og stationen er samme skift
        assertTrue(Geo.påStop(pos(Stops.HERLEV_L, tid = n), Stops.HERLEV_ST.id, n))
        // Kontoret et par hundrede meter væk er ikke perronen
        assertFalse(Geo.påStop(kontor.copy(tid = n), Stops.GLADSAXE_L.id, n))
        // En gammel position tæller ikke
        assertFalse(Geo.påStop(pos(Stops.GLADSAXE_L, tid = n - 10 * 60000), Stops.GLADSAXE_L.id, n))
    }
}
