package dk.kasvan.afgang

import java.net.URLEncoder
import java.time.Instant

/* ═══════════════════════════════════════════════════════════════════════
   Rejseplanen — gennem Supabase-funktionen, der holder nøglen.
   Hvert ben hentes for sig med maxChange=0 og ét produkt ad gangen.
   Vi beder ALDRIG Rejseplanen om et samlet forslag: den fravælger linjer,
   den ikke synes er hurtigst (fx H over Ballerup).
   ═══════════════════════════════════════════════════════════════════════ */

const val FUNKTION = "https://kargzxpaaganyfnpyvmb.supabase.co/functions/v1/rejseplan"
const val PER_SØGNING = 6   // Rejseplanens loft

/** Henter en adresse og giver svaret som tekst. Udskiftes i prøverne. */
fun interface Net {
    fun hent(url: String): String
}

class RejseplanFejl(val kode: String, tekst: String) : Exception(tekst) {
    /** H890 / "no result" betyder ingen forbindelser — et rigtigt svar, ikke en fejl */
    val ingenForbindelse: Boolean get() = kode.startsWith("H890") || (message ?: "").lowercase().contains("no result")
}

/** Én søgning: et ben mellem to stoppesteder med ét produkt */
data class Søgning(
    val fra: Stop,
    val til: Stop,
    val produkter: Int,
    val sider: Int = 1,
    /** Søg fra dette tidspunkt (fx lidt før en afgang du sidder i). null = nu */
    val fraTid: Long? = null,
) {
    val nøgle: String get() = "${fra.id}|${til.id}|$produkter"
}

object Rejseplan {
    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    fun adresse(s: Søgning, sammenhæng: String?): String {
        val b = StringBuilder(FUNKTION)
            .append("?sti=trip&rtMode=REALTIME")
            .append("&originId=").append(enc(s.fra.id))
            .append("&destId=").append(enc(s.til.id))
            .append("&products=").append(s.produkter)
            .append("&maxChange=0&numF=").append(PER_SØGNING)
        s.fraTid?.let {
            val t = Instant.ofEpochMilli(it).atZone(ZONE)
            b.append("&date=").append("%04d-%02d-%02d".format(t.year, t.monthValue, t.dayOfMonth))
            b.append("&time=").append("%02d:%02d".format(t.hour, t.minute))
        }
        if (sammenhæng != null) b.append("&context=").append(enc(sammenhæng))
        return b.toString()
    }

    /** Henter op til s.sider sider og tolker alle ture med præcis ét køretøj */
    fun hent(net: Net, s: Søgning): List<Ben> {
        val ud = ArrayList<Ben>()
        var sammenhæng: String? = null
        for (side in 0 until maxOf(1, s.sider)) {
            if (side > 0 && sammenhæng == null) break
            val svar = try {
                Json.læs(net.hent(adresse(s, sammenhæng))).obj() ?: throw RejseplanFejl("JSON", "Uforståeligt svar")
            } catch (e: RejseplanFejl) {
                throw e
            } catch (e: Exception) {
                if (side == 0) throw e else break   // en side ekstra må gerne svigte
            }
            val kode = svar.tekst("errorCode")
            if (kode != null) {
                val fejl = RejseplanFejl(kode, svar.tekst("errorText") ?: kode)
                if (fejl.ingenForbindelse) break
                if (side == 0) throw fejl else break
            }
            svar["Trip"].liste().forEach { t -> t.obj()?.let { tolkTur(it, s.fra.id, s.til.id) }?.let(ud::add) }
            sammenhæng = svar.tekst("scrF")
        }
        return ud
    }

    /* ── tolkning af én tur ───────────────────────────────────────── */

    private fun produkt(b: Map<String, Any?>): Map<String, Any?> = b["Product"].liste().firstOrNull().obj() ?: emptyMap()

    private fun artAf(p: Map<String, Any?>): Art {
        val k = (p.tekst("catOutL") ?: p.tekst("catOut") ?: "").lowercase()
        return when {
            k.contains("letbane") -> Art.LETBANE
            k.contains("tog") -> Art.STOG
            else -> Art.BUS
        }
    }

    /**
     * Aflysning står IKKE ét sted. Rejseplanen sætter den på selve benet, på Origin
     * (cancelledDeparture), på Destination (cancelledArrival) og som en note med nøglen
     * text.realtime.journey.cancelled. Overser man én af dem, ser et aflyst tog brugbart ud.
     */
    fun erAflyst(o: Map<String, Any?>?): Boolean {
        if (o == null) return false
        if (o.sandt("cancelled") || o.sandt("cancelledDeparture") || o.sandt("cancelledArrival")) return true
        return o["Notes"].obj()?.get("Note").liste().any { n ->
            val m = n.obj() ?: return@any false
            m.sandt("cancelled") || (m.tekst("key") ?: "").contains("cancelled")
        }
    }

    fun tolkTur(tur: Map<String, Any?>, fra: String, til: String): Ben? {
        val ben = tur["LegList"].obj()?.get("Leg").liste().mapNotNull { it.obj() }
            .filter { it.tekst("type") != "WALK" && it["Product"] != null }
        if (ben.size != 1) return null
        val b = ben[0]
        val o = b["Origin"].obj() ?: return null
        val d = b["Destination"].obj() ?: return null
        val p = produkt(b)

        val planlagt = tilTid(o.tekst("date"), o.tekst("time")) ?: return null
        val rtAfg = tilTid(o.tekst("rtDate") ?: o.tekst("date"), o.tekst("rtTime"))
        val afgang = rtAfg ?: planlagt
        val planAnk = tilTid(d.tekst("date"), d.tekst("time")) ?: return null
        val rtAnk = tilTid(d.tekst("rtDate") ?: d.tekst("date"), d.tekst("rtTime"))
        var ankomst = rtAnk ?: planAnk

        val art = artAf(p)
        val forsinkelse = minutter(planlagt, afgang)
        var skønnet = false
        /* Letbanen kører på fast spor uden overhaling og henter ikke minutter ind på ti minutters
           kørsel. Melder Rejseplanen afgangen forsinket uden at melde ankomsten tilsvarende, er
           ankomsten bare køreplanen. Så fører vi forsinkelsen med over og markerer den som skøn. */
        if (art == Art.LETBANE && forsinkelse >= 1 && minutter(planAnk, ankomst) < forsinkelse) {
            ankomst = planAnk + forsinkelse * 60000L
            skønnet = true
        }

        val linje = p.tekst("line")?.takeIf { it.isNotBlank() }
            ?: (b.tekst("name") ?: "").replace(Regex("^(Bus|S-tog|Letbane)\\s+", RegexOption.IGNORE_CASE), "").trim()

        return Ben(
            linje = linje, art = art, fra = fra, til = til,
            planlagt = planlagt, afgang = afgang, planAnk = planAnk, ankomst = ankomst,
            aflyst = erAflyst(tur) || erAflyst(b) || erAflyst(o) || erAflyst(d),
            skønnet = skønnet,
            realtid = rtAfg != null || rtAnk != null,
        )
    }
}
