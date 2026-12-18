package dk.kasvan.afgang

/* ═══════════════════════════════════════════════════════════════════════
   Lager og planlægning.

   LAGERET er tavlens hukommelse: kendte afgange bliver liggende, nye data
   flettes ind og opdaterer kun det der er ændret, og en fejlet hentning
   rører ingenting. Hylderne er nøglet på stoppestederne (fra|til|produkt),
   så hjem- og udturens ben aldrig blander sig — det var fejlen i beta 2.
   ═══════════════════════════════════════════════════════════════════════ */

class Lager {
    private val hylder = HashMap<String, LinkedHashMap<String, Ben>>()
    private val hentet = HashMap<String, Long>()

    @Synchronized
    fun flet(s: Søgning, ben: List<Ben>, nu: Long) {
        val h = hylder.getOrPut(s.nøgle) { LinkedHashMap() }
        ben.forEach { h[it.nøgle] = it }
        hentet[s.nøgle] = nu
    }

    @Synchronized
    fun ben(s: Søgning): List<Ben> = hylder[s.nøgle]?.values?.sortedBy { it.planlagt } ?: emptyList()

    @Synchronized
    fun hentetTid(s: Søgning): Long? = hentet[s.nøgle]

    /** Ben der er ankommet for mere end en time siden, ryddes ud */
    @Synchronized
    fun ryd(nu: Long) {
        hylder.values.forEach { h -> h.values.removeAll { nu - it.ankomst > 60 * 60000L } }
    }

    @Synchronized
    fun tøm() { hylder.clear(); hentet.clear() }
}

/** Det samlede billede for én rute: første ben og vejene videre fra skiftet */
class RuteData(
    val rute: Rute,
    val første: List<Ben>,
    /** Hver vej er 1 ben (direkte) eller 2 ben (H til Ballerup + C videre) */
    val veje: List<List<Ben>>,
    /** C fra Ballerup til Ølstykke — bruges, hvis et C på H-vejen skal skiftes ud */
    val fraBallerup: List<Ben>,
)

class Plan(val retning: Retning, val ruter: List<RuteData>) {
    val alle: Map<String, Ben> by lazy {
        val m = HashMap<String, Ben>()
        ruter.forEach { rd ->
            rd.første.forEach { m[it.nøgle] = it }
            rd.veje.forEach { v -> v.forEach { m[it.nøgle] = it } }
            rd.fraBallerup.forEach { m[it.nøgle] = it }
        }
        m
    }
    fun rute(navn: String): RuteData? = ruter.firstOrNull { it.rute.navn == navn }
}

/** En vej videre fra skiftet, med ventetiden ved skiftet */
class VejInfo(val ben: List<Ben>, val vent: Int, val rummelig: Boolean)

/**
 * Én afgang med første køretøj og de veje videre, der lander tidligst.
 * fraTrin = 1: rækken starter på skiftet (du står på Herlev St.); veje er så resten af en
 * H-vej, eller tom når toget kører direkte.
 */
class Række(val rute: Rute, val første: Ben, val veje: List<VejInfo>, val ankomst: Long, val fraTrin: Int = 0) {
    val aflyst: Boolean get() = første.aflyst
    fun rejse(vej: VejInfo? = veje.firstOrNull()): Rejse {
        val ben = listOf(første) + (vej?.ben ?: emptyList())
        val krav = if (fraTrin == 0) listOf(rute.gangtid) + (if (ben.size == 3) listOf(SKIFT_BALLERUP) else emptyList())
                   else (if (ben.size == 2) listOf(SKIFT_BALLERUP) else emptyList())
        return Rejse(rute, ben, krav, fraTrin)
    }
    val samlet: Int get() = minutter(første.afgang, ankomst)
}

class Blok(val ankomst: Long, val rækker: List<Række>)

object Planlæg {

    /** Søgningerne for en rute. fraTid gives pr. søgning, når et køretøj du sidder i skal med */
    fun søgninger(rute: Rute, flere: Boolean, fraTid: (Søgning) -> Long? = { null }): List<Søgning> {
        val ud = ArrayList<Søgning>()
        ud += Søgning(rute.start, rute.skiftAf, rute.førsteProdukter, if (flere) 2 else 1)
        ud += Søgning(rute.skiftPå, rute.mål, rute.andenProdukter, if (flere) 3 else 1)
        if (rute.omvej) {
            ud += Søgning(Stops.HERLEV_ST, Stops.BALLERUP, Produkt.S_TOG, if (flere) 3 else 1)
            ud += Søgning(Stops.BALLERUP, Stops.ØLSTYKKE, Produkt.S_TOG, if (flere) 3 else 1)
        }
        return ud.map { it.copy(fraTid = fraTid(it)) }
    }

    private fun linjeOk(b: Ben, linjer: List<String>?) =
        linjer == null || linjer.any { it.equals(b.linje, ignoreCase = true) }

    /** Saml billedet for en retning ud fra lageret */
    fun saml(lager: Lager, retning: Retning, visAlt: Boolean): Plan {
        val ruter = Ruter.for_(retning, visAlt).map { rute ->
            val s = søgninger(rute, false)
            val første = lager.ben(s[0]).filter { linjeOk(it, rute.førsteLinjer) }
            val direkte = lager.ben(s[1]).filter { linjeOk(it, rute.andenLinjer) }.map { listOf(it) }
            var fraBallerup = emptyList<Ben>()
            val omveje = if (rute.omvej) {
                val tilBallerup = lager.ben(s[2])
                fraBallerup = lager.ben(s[3])
                omveje(tilBallerup, fraBallerup)
            } else emptyList()
            RuteData(rute, første, direkte + omveje, fraBallerup)
        }
        return Plan(retning, ruter)
    }

    /**
     * H over Ballerup: Rejseplanen foreslår den aldrig, fordi den aldrig er HURTIGERE — kun
     * lige så hurtig. Så vi syr den sammen: H fra Herlev til Ballerup + det C, der lander
     * tidligst i Ølstykke blandt dem der kører efter H er fremme (samme perron).
     */
    fun omveje(tilBallerup: List<Ben>, fraBallerup: List<Ben>): List<List<Ben>> =
        tilBallerup.filter { it.linje.equals("H", ignoreCase = true) && !it.aflyst }.mapNotNull { h ->
            val grænse = h.ankomst + SKIFT_BALLERUP * 60000L
            fraBallerup.filter { !it.aflyst && it.afgang >= grænse }.minByOrNull { it.ankomst }?.let { c -> listOf(h, c) }
        }

    /**
     * Koblingen: for hver afgang med første køretøj findes de veje videre, der kan nås med din
     * gangtid, og blandt dem dem der lander TIDLIGST (ikke dem der kører først).
     * Aflyste afgange kobles stadig, så de kan vises overstreget der hvor de hørte hjemme.
     */
    fun rækker(plan: Plan, nu: Long, fraTid: Long = nu): List<Række> {
        val ud = ArrayList<Række>()
        for (rd in plan.ruter) {
            for (a in rd.første) {
                if (a.afgang < fraTid) continue
                val r = koblÉn(rd, a) ?: continue
                ud += r
            }
        }
        return ud
    }

    fun koblÉn(rd: RuteData, a: Ben): Række? {
        val grænse = a.ankomst + rd.rute.gangtid * 60000L
        val mulige = rd.veje.filter { v -> v.none { it.aflyst } && v.first().afgang >= grænse }
        if (mulige.isEmpty()) return null
        val tidligst = mulige.minOf { it.last().ankomst }
        val set = HashSet<String>()
        val veje = mulige.filter { it.last().ankomst == tidligst }
            .filter { set.add(it.joinToString(">") { b -> b.linje }) }
            .map { v ->
                val vent = minutter(a.ankomst, v.first().afgang)
                VejInfo(v, vent, vent >= rd.rute.gangtid + 3)
            }
            .sortedBy { if (it.ben.size == 2) 0 else 1 }   // H over Ballerup øverst — det er dit sædvanlige valg
        return Række(rd.rute, a, veje, tidligst)
    }

    /**
     * Blokke efter ankomst. I hver blok beholdes den SENESTE afgang (tidligere afgange til samme
     * tog er bare ventetid) — og den seneste RUMMELIGE, hvis den seneste er stram. Aflyste
     * beholdes altid og står på deres plads i tiden.
     */
    fun blokke(rækker: List<Række>): List<Blok> =
        rækker.groupBy { it.ankomst }.map { (ank, liste) ->
            val brugbare = liste.filter { !it.aflyst }.sortedBy { it.første.afgang }
            val vis = ArrayList<Række>()
            brugbare.lastOrNull()?.let { senest ->
                vis += senest
                if (senest.veje.none { it.rummelig }) {
                    brugbare.dropLast(1).lastOrNull { r -> r.veje.any { it.rummelig } }?.let { vis += it }
                }
            }
            vis += liste.filter { it.aflyst }
            Blok(ank, vis.sortedBy { it.første.afgang })
        }.filter { it.rækker.isNotEmpty() }.sortedBy { it.ankomst }

    /**
     * Den rejse du sandsynligvis tager: den der lander tidligst blandt dem du kan nå med din gåtid.
     * Ved samme ankomst den der går SENEST — så har du mest tid.
     */
    fun bedste(plan: Plan, nu: Long, undtag: Set<String> = emptySet(), gåtid: (Rute) -> Int): Rejse? {
        val kan = rækker(plan, nu).filter { r ->
            !r.aflyst && r.første.afgang - nu >= gåtid(r.rute) * 60000L - 20000L && r.første.nøgle !in undtag
        }
        // Samme ankomst: først den med god tid til skiftet, så den med H (plads), så den der går senest
        val bedst = kan.minWithOrNull(compareBy<Række> { it.ankomst }
            .thenBy { if (it.veje.any { v -> v.rummelig }) 0 else 1 }
            .thenBy { if (it.veje.first().ben.size == 2) 0 else 1 }
            .thenByDescending { it.første.afgang }) ?: return null
        return bedst.rejse()
    }

    /** Rækker der starter på skiftet — når du står på Herlev St. */
    fun rækkerFraSkift(plan: Plan, nu: Long): List<Række> {
        val ud = ArrayList<Række>()
        for (rd in plan.ruter) for (v in rd.veje) {
            val a = v.first()
            if (a.afgang < nu) continue
            val rest = if (v.size == 2) listOf(VejInfo(listOf(v[1]), minutter(a.ankomst, v[1].afgang), true)) else emptyList()
            ud += Række(rd.rute, a, rest, v.last().ankomst, fraTrin = 1)
        }
        return ud
    }

    /** Bedste vej videre fra skiftet, når du tidligst kan være klar kl. tidligst */
    fun bedsteVidere(rd: RuteData, tidligst: Long): List<Ben>? =
        rd.veje.filter { v -> v.none { it.aflyst } && v.first().afgang >= tidligst }
            .minWithOrNull(compareBy<List<Ben>> { it.last().ankomst }.thenBy { if (it.size == 2) 0 else 1 })

    /** Bedste C fra Ballerup, når H er fremme kl. tidligst */
    fun bedsteFraBallerup(rd: RuteData, tidligst: Long): Ben? =
        rd.fraBallerup.filter { !it.aflyst && it.afgang >= tidligst }.minByOrNull { it.ankomst }

    /** Friske tal på en rejse: hvert ben slås op på sin nøgle; ukendte beholdes som de var */
    fun opdater(rejse: Rejse, plan: Plan): Rejse =
        rejse.copy(ben = rejse.ben.map { plan.alle[it.nøgle] ?: it })
}

/* ═══════════════════════════════════════════════════════════════════════
   Hentningen — i to trin.

   Rejseplanen giver de næste 6 afgange fra det tidspunkt, der spørges om.
   Spørger man om vejen videre fra "nu", rækker den kun en halv time frem —
   og på vej på arbejde er du først i Herlev 20-25 min efter Ølstykke. Så
   passede ingen letbane, og listen var tom. Derfor: først første ben, og så
   vejen videre fra det tidspunkt, det første køretøj er fremme.
   ═══════════════════════════════════════════════════════════════════════ */

class HentResultat(val lykkedes: Int, val fejl: List<String>, val ingen: List<String>)

object Hentning {
    private const val MINUT = 60000L

    /**
     * @param tidligste søg fra dette tidspunkt for bestemte strækninger ("fra|til") — ben du sidder i
     * @param bagud     du er måske allerede på vej: se 40 min tilbage på alle strækninger
     * @param nødvendig under en tur hentes kun det, der stadig betyder noget
     */
    fun hent(
        net: Net, lager: Lager, ruter: List<Rute>, flere: Boolean, nu: Long,
        tidligste: Map<String, Long> = emptyMap(), bagud: Boolean = false,
        nødvendig: (Søgning) -> Boolean = { true },
    ): HentResultat {
        val fejl = ArrayList<String>()
        val ingen = ArrayList<String>()
        var lykkedes = 0
        val hentet = HashSet<String>()
        val bagudFra = nu - 40 * MINUT

        fun én(s0: Søgning, fraTid: Long?, sider: Int) {
            if (!hentet.add(s0.nøgle) || !nødvendig(s0)) return
            val s = s0.copy(fraTid = fraTid, sider = if (bagud) sider + 1 else sider)
            try {
                lager.flet(s, Rejseplan.hent(net, s), nu)
                lykkedes++
            } catch (e: RejseplanFejl) {
                if (e.ingenForbindelse) { lager.flet(s, emptyList(), nu); lykkedes++; ingen += s.fra.kort }
                else fejl += (e.message ?: e.kode)
            } catch (e: Exception) {
                fejl += (e.message ?: e.javaClass.simpleName)
            }
        }
        fun tid(s: Søgning): Long? = tidligste["${s.fra.id}|${s.til.id}"] ?: if (bagud) bagudFra else null

        for (r in ruter) {
            val ss = Planlæg.søgninger(r, flere)
            // Trin 1: første køretøj
            én(ss[0], tid(ss[0]), ss[0].sider)
            // Hvornår er det første køretøj, du kan nå, fremme ved skiftet?
            val fra = if (bagud) bagudFra else nu
            val førsteAnk = lager.ben(ss[0]).filter { !it.aflyst && it.afgang >= fra }.minOfOrNull { it.ankomst }
            val videreFra = førsteAnk?.let { it - MINUT }?.takeIf { it > nu }
            // Trin 2: vejen videre — fra når du tidligst er der, og en time frem
            val sider = if (flere) 3 else 2
            for (s in ss.drop(1)) {
                val t = tidligste["${s.fra.id}|${s.til.id}"] ?: if (bagud) bagudFra else videreFra
                én(s, t, sider)
            }
        }
        return HentResultat(lykkedes, fejl, ingen.distinct())
    }
}
