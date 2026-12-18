package dk.kasvan.afgang

/* ═══════════════════════════════════════════════════════════════════════
   Følgeren — din rejse, live.

   Den følger din REJSE, ikke en bestemt afgang. Bliver et køretøj aflyst,
   eller når du ikke et skift, finder den det næste — og det må aldrig ske
   umærkeligt: hvad der blev skiftet ud, gemmes, så det kan vises overstreget.

   Logikken er ren Kotlin uden Android, så den kan prøves på byggemaskinen.
   ═══════════════════════════════════════════════════════════════════════ */

enum class Fase { VENTER, KØRER, SKIFTER, SLUT }

/** Noget i rejsen der blev skiftet ud — vises som "aflyst" eller "nåede ikke" med erstatningen under */
class Ændring(val gammel: Ben, val ny: Ben?, val grund: String)

/** Det der får telefonen til at vibrere */
sealed class Hændelse {
    class Aflyst(val ben: Ben, val erstatning: Ben?, val nyAnkomst: Long?) : Hændelse()
    class MistetSkift(val ben: Ben, val vent: Int, val krav: Int, val alternativ: List<Ben>?) : Hændelse()
}

class Følge(
    var rejse: Rejse,
    val retning: Retning,
    var låst: Boolean,
    val startPos: Pos?,
    val startTid: Long,
) {
    var indeks = 0
    var fase = Fase.VENTER
    /** Hvornår du skulle have været fremme, da du startede (eller låste) — til "X min senere" */
    var målAnkomst = rejse.ankomst
    /** Den afgang, du så da du åbnede appen. Kører den, uden at du har rørt dig, er du blevet hjemme */
    var førsteValg: Ben = rejse.ben[0]
    val ændringer = ArrayList<Ændring>()
    val meldt = HashSet<String>()
    /** Vejen videre, hvis skiftet ikke holder — du kan stadig vælge at løbe */
    var alternativ: List<Ben>? = null
    var slutGrund: String? = null
    var flyttet = false

    val aktivt: Ben? get() = rejse.ben.getOrNull(indeks)
    val senere: Int get() = minutter(målAnkomst, rejse.ankomst)
}

object Følger {

    private const val SEKUND = 1000L
    private const val MINUT = 60000L

    /** Starter på det stop, hvor dette ben går fra — og stoppet ved siden af, hvis det er Herlev */
    private fun stopsVed(b: Ben): List<Stop> {
        val s = Stops.find(b.fra) ?: return emptyList()
        return when (s) {
            Stops.HERLEV_ST, Stops.HERLEV_L -> listOf(Stops.HERLEV_ST, Stops.HERLEV_L)
            Stops.GLADSAXE_L, Stops.GLADSAXE_BUS -> listOf(Stops.GLADSAXE_L, Stops.GLADSAXE_BUS)
            else -> listOf(s)
        }
    }

    private enum class Hvor { OMBORD, VED_STOP, HJEMME, PÅ_VEJ, UKENDT }

    private fun hvor(f: Følge, b: Ben, pos: Pos?, nu: Long): Hvor {
        if (pos == null) return Hvor.UKENDT
        val stops = stopsVed(b)
        // Snævert: kontoret ligger få hundrede meter fra letbanen
        val vedStop = stops.any { Geo.afstand(pos, it) <= 120.0 + minOf(pos.nøjagtighed.toDouble(), 80.0) }
        val fraStop = stops.minOfOrNull { Geo.afstand(pos, it) } ?: Double.MAX_VALUE
        val fraKøretøj = Geo.fraKøretøj(pos, b, nu) ?: Double.MAX_VALUE
        // Ombord kræver BEVÆGELSE: fart som et tog (over 18 km/t) tæt på hvor køretøjet er —
        // eller at du to minutter efter afgang er langt fra stoppet, der hvor køretøjet er.
        // Kun afstand er ikke nok: bor du 600 m fra stationen, er du "tæt på toget", når det kører.
        val hurtig = (pos.fart ?: 0f) >= 5f && fraKøretøj < 2500.0
        val kørtMed = nu >= b.afgang + 2 * MINUT && fraStop > 1500.0 && fraKøretøj < 1200.0
        return when {
            nu >= b.afgang - MINUT && nu <= b.ankomst + 2 * MINUT && fraStop > 300.0 && (hurtig || kørtMed) -> Hvor.OMBORD
            vedStop -> Hvor.VED_STOP
            !f.flyttet -> Hvor.HJEMME
            else -> Hvor.PÅ_VEJ
        }
    }

    /** Ét skridt: friske data, position og tid ind — fase, rejse og hændelser ud */
    fun skridt(f: Følge, plan: Plan, nu: Long, pos: Pos?, gåtid: (Rute) -> Int): List<Hændelse> {
        if (f.fase == Fase.SLUT) return emptyList()
        val ev = ArrayList<Hændelse>()
        val frisk = pos?.takeIf { nu - it.tid < 3 * MINUT }
        if (f.startPos == null) f.flyttet = true   // ukendt start: vi kan ikke se, om du er blevet
        else if (frisk != null && Geo.afstand(frisk, f.startPos) > maxOf(250.0, frisk.nøjagtighed * 1.5)) f.flyttet = true

        f.rejse = Planlæg.opdater(f.rejse, plan)

        // Skifter fasen, køres der igen med det samme — så et stramt skift meldes i samme sekund du stiger på
        for (gang in 0 until 5) {
            val før = f.fase to f.indeks
            when (f.fase) {
                Fase.VENTER -> venter(f, plan, nu, frisk, gåtid, ev)
                Fase.KØRER -> kører(f, plan, nu, frisk, ev)
                Fase.SKIFTER -> skifter(f, plan, nu, frisk, ev)
                Fase.SLUT -> {}
            }
            if (f.fase == Fase.SLUT || (f.fase to f.indeks) == før) break
        }
        if (f.fase != Fase.SLUT && nu > f.rejse.ankomst + 15 * MINUT) slut(f, "tiden")
        return ev
    }

    private fun slut(f: Følge, grund: String) {
        f.fase = Fase.SLUT
        f.slutGrund = grund
    }

    /* ── før du er kommet af sted ─────────────────────────────────── */

    private fun venter(f: Følge, plan: Plan, nu: Long, pos: Pos?, gåtid: (Rute) -> Int, ev: MutableList<Hændelse>) {
        var a = f.rejse.ben[0]

        if (a.aflyst) {
            val ny = nyFraStart(f, plan, nu, gåtid, setOf(a.nøgle))
            if (f.meldt.add("aflyst|${a.nøgle}")) {
                ev += Hændelse.Aflyst(a, ny?.ben?.first(), ny?.ankomst)
                f.ændringer += Ændring(a, ny?.ben?.first(), "aflyst")
            }
            if (ny != null) { f.rejse = ny; f.førsteValg = ny.ben[0] }
            return
        }

        // Har du ikke selv valgt, følger den det bedste du kan nå, mens du gør dig klar.
        // Står du stille, rykker den ikke videre til næste afgang — så kan den mærke, at du blev.
        if (!f.låst && nu < a.afgang - MINUT) {
            nyFraStart(f, plan, nu, gåtid, emptySet())?.let { ny ->
                val tilladt = f.flyttet || ny.ankomst < f.rejse.ankomst || ny.afgang <= a.afgang
                if (ny.nøgle != f.rejse.nøgle && tilladt) {
                    f.rejse = ny
                    f.målAnkomst = ny.ankomst
                    if (!f.flyttet) f.førsteValg = ny.ben[0]
                }
            }
            a = f.rejse.ben[0]
        }

        if (nu < a.afgang - MINUT) return
        val h = hvor(f, a, pos, nu)
        if (h == Hvor.OMBORD) { f.fase = Fase.KØRER; f.indeks = 0; return }
        if (h == Hvor.UKENDT) {
            if (nu >= a.afgang + MINUT) { f.fase = Fase.KØRER; f.indeks = 0 }
            return
        }
        if (nu < a.afgang + 90 * SEKUND) return
        when (h) {
            Hvor.HJEMME -> {
                // Afgangen er kørt, og du har ikke rørt dig: du kiggede bare
                if (a.nøgle == f.førsteValg.nøgle || f.låst) slut(f, "blev")
                else nyFraStart(f, plan, nu, gåtid, setOf(a.nøgle))?.let { f.rejse = it }
            }
            Hvor.VED_STOP, Hvor.PÅ_VEJ -> {
                // Den kørte fra dig — tag den næste
                val ny = nyFraStart(f, plan, nu, gåtid, setOf(a.nøgle))
                if (ny != null) {
                    if (f.låst) f.ændringer += Ændring(a, ny.ben[0], "nåede ikke")
                    f.rejse = ny
                }
            }
            else -> {}
        }
    }

    private fun nyFraStart(f: Følge, plan: Plan, nu: Long, gåtid: (Rute) -> Int, undtag: Set<String>): Rejse? {
        if (f.rejse.fraTrin == 0) return Planlæg.bedste(plan, nu, undtag, gåtid)
        // Startede på skiftet: find næste vej videre derfra
        val rd = plan.rute(f.rejse.rute.navn) ?: return null
        val v = rd.veje.filter { vv -> vv.none { it.aflyst } && vv.first().afgang >= nu + gåtid(f.rejse.rute) * MINUT - 20 * SEKUND &&
                vv.first().nøgle !in undtag }
            .minWithOrNull(compareBy<List<Ben>> { it.last().ankomst }.thenBy { if (it.size == 2) 0 else 1 }) ?: return null
        return Rejse(f.rejse.rute, v, if (v.size == 2) listOf(SKIFT_BALLERUP) else emptyList(), 1)
    }

    /** Ben fra plads i og frem, erstattet af den bedste vej videre efter tidligst */
    private fun videre(f: Følge, plan: Plan, i: Int, tidligst: Long): List<Ben>? {
        val rd = plan.rute(f.rejse.rute.navn) ?: return null
        return when (f.rejse.fraTrin + i) {
            1 -> Planlæg.bedsteVidere(rd, tidligst)
            2 -> Planlæg.bedsteFraBallerup(rd, tidligst)?.let { listOf(it) }
            else -> null
        }
    }

    private fun erstat(f: Følge, i: Int, ny: List<Ben>) {
        val ben = f.rejse.ben.take(i) + ny
        val krav = ArrayList(f.rejse.krav.take(i))
        while (krav.size < ben.size - 1) {
            // Et skift mellem H og C på Ballerup; ellers din gangtid ved skiftet
            val trin = f.rejse.fraTrin + krav.size
            krav += if (trin == 0) f.rejse.rute.gangtid else SKIFT_BALLERUP
        }
        f.rejse = f.rejse.copy(ben = ben, krav = krav)
    }

    /* ── i et køretøj ─────────────────────────────────────────────── */

    private fun kører(f: Følge, plan: Plan, nu: Long, pos: Pos?, ev: MutableList<Hændelse>) {
        val i = f.indeks
        val l = f.rejse.ben[i]
        val sidste = i == f.rejse.ben.size - 1

        if (!sidste) {
            val n = f.rejse.ben[i + 1]
            val krav = f.rejse.krav[i]
            val tidligst = l.ankomst + krav * MINUT
            if (n.aflyst) {
                val ny = videre(f, plan, i + 1, tidligst)
                if (f.meldt.add("aflyst|${n.nøgle}")) {
                    f.ændringer += Ændring(n, ny?.first(), "aflyst")
                    if (ny != null) erstat(f, i + 1, ny)
                    ev += Hændelse.Aflyst(n, ny?.first(), if (ny != null) f.rejse.ankomst else null)
                } else if (ny != null) erstat(f, i + 1, ny)
                f.alternativ = null
            } else {
                val vent = minutter(l.ankomst, n.afgang)
                if (vent < krav) {
                    f.alternativ = videre(f, plan, i + 1, tidligst)
                    if (f.meldt.add("skift|${n.nøgle}")) ev += Hændelse.MistetSkift(n, vent, krav, f.alternativ)
                } else f.alternativ = null
            }
        }

        val mål = Stops.find(l.til)
        val nær = pos != null && mål != null && Geo.ved(pos, mål, 600.0)
        val fremme = nu >= l.ankomst + 2 * MINUT ||
            (nu >= l.ankomst - MINUT && (pos == null || nær)) ||
            (nu >= l.ankomst - 3 * MINUT && nær && (pos?.fart ?: 0f) < 2f)
        if (fremme) {
            if (sidste) slut(f, "fremme")
            else { f.fase = Fase.SKIFTER; f.indeks = i + 1 }
        }
    }

    /* ── på perronen ved et skift ─────────────────────────────────── */

    private fun skifter(f: Følge, plan: Plan, nu: Long, pos: Pos?, ev: MutableList<Hændelse>) {
        val i = f.indeks
        var l = f.rejse.ben[i]

        if (l.aflyst) {
            val ny = videre(f, plan, i, nu)
            if (f.meldt.add("aflyst|${l.nøgle}")) {
                f.ændringer += Ændring(l, ny?.first(), "aflyst")
                if (ny != null) erstat(f, i, ny)
                ev += Hændelse.Aflyst(l, ny?.first(), if (ny != null) f.rejse.ankomst else null)
            } else if (ny != null) erstat(f, i, ny)
            f.alternativ = null
            return
        }
        // Står alternativet tilbage fra et stramt skift, og er det oprindelige kørt, tager vi det
        if (nu < l.afgang - MINUT) return
        val h = hvor(f, l, pos, nu)
        if (h == Hvor.OMBORD) { f.fase = Fase.KØRER; f.alternativ = null; return }
        if (h == Hvor.UKENDT) {
            if (nu >= l.afgang + MINUT) { f.fase = Fase.KØRER; f.alternativ = null }
            return
        }
        if (nu < l.afgang + 90 * SEKUND) return
        if (h == Hvor.VED_STOP) {
            // Du nåede det ikke — tag det næste
            val ny = f.alternativ?.takeIf { it.first().afgang >= nu - 30 * SEKUND } ?: videre(f, plan, i, nu)
            f.ændringer += Ændring(l, ny?.first(), "nåede ikke")
            if (ny != null) erstat(f, i, ny)
            f.alternativ = null
            l = f.rejse.ben[i]
        } else {
            // Ikke på perronen og ikke tydeligt i toget — vi går ud fra, at du kom med
            f.fase = Fase.KØRER
            f.alternativ = null
        }
    }

    /* ── når appen åbnes undervejs ────────────────────────────────── */

    private class Kandidat(val rejse: Rejse, val afstand: Double)

    /** Alle køretøjer på dine ruter, der kører lige nu — hver som en rejse fra det ben og videre */
    private fun kandidater(plan: Plan, pos: Pos?, nu: Long): List<Kandidat> {
        val k = ArrayList<Kandidat>()
        val set = HashSet<String>()
        for (rd in plan.ruter) {
            for (a in rd.første) {
                if (a.aflyst || nu < a.afgang || nu > a.ankomst || !set.add(a.nøgle)) continue
                val r = Planlæg.koblÉn(rd, a) ?: continue
                k += Kandidat(r.rejse(), pos?.let { Geo.fraKøretøj(it, a, nu) } ?: Double.MAX_VALUE)
            }
            for (v in rd.veje) {
                for ((j, b) in v.withIndex()) {
                    if (b.aflyst || nu < b.afgang || nu > b.ankomst || !set.add(b.nøgle)) continue
                    val rest = v.drop(j)
                    val krav = if (rest.size == 2) listOf(SKIFT_BALLERUP) else emptyList()
                    k += Kandidat(Rejse(rd.rute, rest, krav, 1 + j), pos?.let { Geo.fraKøretøj(it, b, nu) } ?: Double.MAX_VALUE)
                }
            }
        }
        return k.sortedBy { it.afstand }
    }

    /**
     * Køretøjer du kan sidde i lige nu — til "Jeg sidder i …", når appen ikke selv kan afgøre det.
     * Nærmest først, hvis positionen kendes; ellers dem der kørte senest.
     */
    fun undervejs(plan: Plan, pos: Pos?, nu: Long): List<Rejse> {
        val k = kandidater(plan, pos, nu)
        val sorteret = if (pos == null) k.sortedByDescending { it.rejse.ben[0].afgang } else k
        return sorteret.filter { pos == null || it.afstand < 6000.0 }.take(4).map { it.rejse }
    }

    /**
     * Sidder du allerede i et tog eller en letbane, når du åbner appen, findes køretøjet ud fra
     * hvor det burde være nu. Kun når du tydeligt kører, og kun hvis ét køretøj passer tydeligt.
     */
    fun findOmbord(plan: Plan, pos: Pos, nu: Long): Følge? {
        if (!iBevægelse(pos) || pos.nøjagtighed > 500f) return null
        val gode = kandidater(plan, pos, nu).filter { it.afstand < 2000.0 }
        if (gode.isEmpty()) return null
        // To forskellige linjer lige tæt på (fx C og H på samme strækning): ikke tydeligt nok
        if (gode.size > 1 && gode[1].afstand - gode[0].afstand < 400.0 &&
            gode[0].rejse.ben[0].linje != gode[1].rejse.ben[0].linje) return null
        return ombord(gode[0].rejse, plan.retning, pos, nu, låst = false)
    }

    /** En følge, der starter i køretøjet — fra findOmbord eller fordi du selv valgte det */
    fun ombord(r: Rejse, retning: Retning, pos: Pos?, nu: Long, låst: Boolean): Følge =
        Følge(r, retning, låst = låst, startPos = pos, startTid = nu).apply {
            fase = Fase.KØRER
            indeks = 0
            flyttet = true
        }
}
