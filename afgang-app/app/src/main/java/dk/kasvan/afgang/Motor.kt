package dk.kasvan.afgang

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/* ═══════════════════════════════════════════════════════════════════════
   Motoren — hjertet i appen. Henter, samler, følger og fortæller.

   Den kører på sin egen tråd og lægger et færdigt BILLEDE ud efter hvert
   skridt. Skærmen og beskeden på låseskærmen tegner bare billedet. Hver ting
   har sin egen takt: hurtigt når et skift nærmer sig, langsommere ellers,
   og slet ikke når hverken skærmen eller en tur har brug for det.
   ═══════════════════════════════════════════════════════════════════════ */

/** Et øjebliksbillede af følgeren, som skærmen kan tegne uden at røre den levende */
class FølgeBillede(
    val rejse: Rejse,
    val indeks: Int,
    val fase: Fase,
    val låst: Boolean,
    val ændringer: List<Ændring>,
    val alternativ: List<Ben>?,
    val målAnkomst: Long,
    val senere: Int,
)

class Billede(
    val retning: Retning,
    val sted: Sted,
    val manuelRetning: Boolean,
    val blokke: List<Blok>,
    val fraSkift: Boolean,
    val bedste: Rejse?,
    val følge: FølgeBillede?,
    val sidstSlut: String?,
    val pos: Pos?,
    val gåtid: Map<String, Int>,
    val gåtidKendt: Boolean,
    val hentet: Long,
    val forsøgt: Long,
    val næsteHent: Long,
    val henter: Boolean,
    val fejl: String?,
    val tomme: List<String>,
    val visAlt: Boolean,
    val visFlere: Boolean,
    /** Køretøjer der kører lige nu på dine ruter — til "Jeg sidder i …" */
    val undervejs: List<Rejse>,
    /** Leder stadig efter det køretøj, du måske sidder i */
    val leder: Boolean,
) {
    fun gåtidFor(r: Rute): Int = gåtid[r.navn] ?: r.standardGang
}

/** Rigtig hentning over nettet */
object HttpNet : Net {
    override fun hent(url: String): String {
        val c = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000
            readTimeout = 15_000
            useCaches = false
            setRequestProperty("User-Agent", "Afgang")
        }
        try {
            val kode = c.responseCode
            val strøm = if (kode in 200..299) c.inputStream else (c.errorStream ?: throw IOException("Svar $kode"))
            return strøm.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            c.disconnect()
        }
    }
}

object Motor {
    private const val MINUT = 60000L

    @Volatile var net: Net = HttpNet
    @Volatile var billede: Billede? = null
        private set

    private val lager = Lager()
    private val tråd = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "motor").apply { isDaemon = true } }
    private val lyttere = CopyOnWriteArrayList<(Billede) -> Unit>()
    private val hændelseLyttere = CopyOnWriteArrayList<(Hændelse) -> Unit>()

    /** Kaldes når en tur starter eller slutter, så Android kan starte/stoppe tjenesten */
    @Volatile var vedFølge: ((Boolean) -> Unit)? = null

    /** Læses af opdateringen: installér aldrig midt i en tur eller mens appen er fremme */
    @Volatile var følgerNu = false
        private set
    @Volatile var skærmFremme = false
        private set

    // Tilstand — kun rørt på motorens tråd
    private var pos: Pos? = null
    private val historik = ArrayDeque<Pos>()
    private var sidstBagud = 0L
    private var manuel: Retning? = null
    private var visAlt = false
    private var visFlere = false
    private var følge: Følge? = null
    private var sidstSlut: String? = null
    private var skærmSynlig = false
    private var autoStart = false
    private var autoStartFra = 0L
    private var stoppetAfDig = false
    private var hentet = 0L
    private var forsøgt = 0L
    private var henter = false
    private var fejl: String? = null
    private var tomme: List<String> = emptyList()
    private var sidstRetning: Retning? = null
    private var tvungen = false
    private var startet = false

    fun start() {
        if (startet) return
        startet = true
        tråd.scheduleWithFixedDelay({ sikkert { skridt() } }, 0, 5, TimeUnit.SECONDS)
    }

    private inline fun sikkert(blok: () -> Unit) {
        try { blok() } catch (e: Throwable) { fejl = e.message ?: e.javaClass.simpleName }
    }

    fun lyt(l: (Billede) -> Unit) { lyttere += l; billede?.let(l) }
    fun glem(l: (Billede) -> Unit) { lyttere -= l }
    fun lytHændelser(l: (Hændelse) -> Unit) { hændelseLyttere += l }
    fun glemHændelser(l: (Hændelse) -> Unit) { hændelseLyttere -= l }

    private fun nu(blok: () -> Unit) = tråd.execute { sikkert(blok) }

    /* ── det skærmen og tjenesten kan bede om ─────────────────────── */

    fun position(ny: Pos) = nu {
        val før = pos
        // Uden fart fra telefonen regnes den ud fra en måling 20 sek. til 2 min. tidligere
        var p = ny
        if (p.fart == null) {
            val ældre = historik.firstOrNull { ny.tid - it.tid in 20_000L..120_000L }
            val f = ældre?.let { Geo.fart(it, ny) }
                ?: før?.fart?.takeIf { ny.tid - før.tid < 30_000L }
            if (f != null) p = p.copy(fart = f)
        }
        historik.addLast(p)
        while (historik.isNotEmpty() && p.tid - historik.first().tid > 180_000L) historik.removeFirst()
        pos = p
        // Første position efter åbning: med det samme, så retning og gåtid passer
        if (før == null) skridt()
    }

    fun skærm(synlig: Boolean) = nu {
        val var_ = skærmSynlig
        skærmSynlig = synlig
        skærmFremme = synlig
        if (synlig && !var_) {
            autoStart = !stoppetAfDig
            autoStartFra = System.currentTimeMillis()
            tvungen = true
            skridt()
        }
        if (!synlig) stoppetAfDig = false
    }

    fun vend() = nu {
        val nuR = sidstRetning ?: Retning.HJEM
        manuel = if (nuR == Retning.HJEM) Retning.UD else Retning.HJEM
        if (følge != null) slutFølge("vendt")
        tvungen = true
        skridt()
    }

    /** Du har lige givet lov til positionen: prøv at starte turen igen */
    fun lovGivet() = nu {
        if (skærmSynlig && følge == null && !stoppetAfDig) { autoStart = true; autoStartFra = System.currentTimeMillis() }
        tvungen = true
    }

    fun skiftAlt() = nu { visAlt = !visAlt; tvungen = true; skridt() }
    fun skiftFlere() = nu { visFlere = !visFlere; tvungen = true; skridt() }
    fun opdater() = nu { tvungen = true; skridt() }

    /** Du trykkede selv på en rejse: den følges, låst */
    fun følg(r: Rejse) = nu {
        val n = System.currentTimeMillis()
        val ny = Følge(r, sidstRetning ?: Retning.HJEM, låst = true, startPos = pos, startTid = n)
        if (r.ben[0].afgang < n) { ny.fase = Fase.KØRER; ny.flyttet = true }
        sætFølge(ny)
        tvungen = true
        skridt()
    }

    /** "Jeg sidder i …": du har valgt køretøjet selv */
    fun følgOmbord(r: Rejse) = nu {
        val n = System.currentTimeMillis()
        sætFølge(Følger.ombord(r, sidstRetning ?: Retning.HJEM, pos, n, låst = true))
        autoStart = false
        tvungen = true
        skridt()
    }

    fun stopFølg() = nu {
        stoppetAfDig = true
        autoStart = false
        slutFølge("stoppet")
        udgiv()
    }

    private fun sætFølge(f: Følge) {
        val før = følge != null
        følge = f
        følgerNu = true
        sidstSlut = null
        if (!før) vedFølge?.invoke(true)
    }

    private fun slutFølge(grund: String) {
        if (følge == null) return
        følge = null
        følgerNu = false
        sidstSlut = grund
        vedFølge?.invoke(false)
    }

    /* ── selve skridtet ───────────────────────────────────────────── */

    private fun gåtider(p: Pos?, sted: Sted): Pair<Map<String, Int>, Boolean> {
        val m = HashMap<String, Int>()
        var kendt = false
        listOf(Ruter.HJEM_HERLEV, Ruter.HJEM_HUSUM, Ruter.UD_HERLEV, Ruter.UD_HUSUM).forEach { r ->
            val mål = if (sted == Sted.HERLEV) r.skiftPå else r.start
            if (p != null && Geo.afstand(p, mål) <= Geo.GÅAFSTAND) {
                m[r.navn + "|" + r.start.id] = Geo.gåtid(p, mål)
                kendt = true
            }
        }
        return m to kendt
    }

    private fun skridt() {
        val nu = System.currentTimeMillis()
        val p = pos?.takeIf { nu - it.tid < 5 * MINUT }
        val sted = stedFor(p)
        val f = følge
        val retning = f?.retning ?: manuel ?: retningFor(sted, nu)
        if (retning != sidstRetning) { sidstRetning = retning; tvungen = true }

        val (gåMap, gåKendt) = gåtider(p, sted)
        val gåtid: (Rute) -> Int = { r -> gåMap[r.navn + "|" + r.start.id] ?: r.standardGang }
        val fraSkift = f == null && sted == Sted.HERLEV

        // Skal der hentes?
        val brugAlt = visAlt || (f?.rejse?.rute?.valgfri == true)
        val behov = f != null || skærmSynlig
        val takt = when {
            f != null && nærBeslutning(f, nu) -> 30_000L
            f != null -> 60_000L
            else -> 60_000L
        }
        if (behov && (tvungen || nu - forsøgt >= takt)) {
            tvungen = false
            hent(retning, brugAlt, f, sted, nu)
        }

        val plan = Planlæg.saml(lager, retning, brugAlt)

        // Følgeren
        if (f != null) {
            val ev = Følger.skridt(f, plan, nu, p) { r -> gåtid(r) }
            ev.forEach { h -> hændelseLyttere.forEach { it(h) } }
            if (f.fase == Fase.SLUT) slutFølge(f.slutGrund ?: "slut")
        } else if (autoStart && skærmSynlig) {
            prøvAutoStart(plan, retning, sted, p, nu, gåtid)
        }

        lager.ryd(nu)
        udgiv(plan, retning, sted, p, gåMap, gåKendt, fraSkift, nu, gåtid)
    }

    private fun nærBeslutning(f: Følge, nu: Long): Boolean {
        val b = f.aktivt ?: return true
        val næste = if (f.fase == Fase.KØRER) b.ankomst else b.afgang
        return næste - nu < 10 * MINUT
    }

    private fun prøvAutoStart(plan: Plan, retning: Retning, sted: Sted, p: Pos?, nu: Long, gåtid: (Rute) -> Int) {
        // Allerede på vej? Så find køretøjet du sidder i — men først når afgangene fra de sidste
        // 40 minutter er hentet; ellers leder den blandt de forkerte og giver op for tidligt
        if (p != null && (sted == Sted.ANDET || sted == Sted.UNDERVEJS)) {
            if (sidstBagud < autoStartFra) { tvungen = true; return }
            Følger.findOmbord(plan, p, nu)?.let { sætFølge(it); autoStart = false; return }
            if (nu - autoStartFra > 3 * MINUT) autoStart = false
            else if (nu - sidstBagud > 30_000L) tvungen = true   // nye afgange og nye positioner, mens den leder
            return
        }
        if (p == null) {
            // Uden position følges der ikke af sig selv — du kan stadig trykke på en afgang
            if (nu - autoStartFra > 20_000L) autoStart = false
            return
        }
        if (!følgSelv(retning, nu) || sted == Sted.ANDET) { autoStart = false; return }
        val bedst = if (sted == Sted.HERLEV) fraSkiftBedste(plan, nu, gåtid) else Planlæg.bedste(plan, nu) { gåtid(it) }
        if (bedst != null) {
            sætFølge(Følge(bedst, retning, låst = false, startPos = p, startTid = nu))
            autoStart = false
        } else if (nu - autoStartFra > 2 * MINUT) autoStart = false
    }

    private fun fraSkiftBedste(plan: Plan, nu: Long, gåtid: (Rute) -> Int): Rejse? {
        val kan = Planlæg.rækkerFraSkift(plan, nu).filter { !it.aflyst && it.første.afgang - nu >= gåtid(it.rute) * MINUT - 20000 }
        return kan.minWithOrNull(compareBy<Række> { it.ankomst }.thenBy { if (it.veje.isNotEmpty()) 0 else 1 })?.rejse()
    }

    /* ── hentning ─────────────────────────────────────────────────── */

    private fun hent(retning: Retning, brugAlt: Boolean, f: Følge?, sted: Sted, nu: Long) {
        henter = true
        udgivHurtigt()
        val ruter = Ruter.for_(retning, brugAlt)
        // Ben du sidder i, eller som er kørt, hentes fra lidt før de kørte — ellers mister vi dem
        val tidligste = HashMap<String, Long>()
        f?.rejse?.ben?.forEach { b ->
            if (b.planlagt < nu + MINUT) {
                val k = "${b.fra}|${b.til}"
                tidligste[k] = minOf(tidligste[k] ?: Long.MAX_VALUE, b.planlagt - 5 * MINUT)
            }
        }
        val søgFraFør = f == null && (sted == Sted.ANDET || sted == Sted.UNDERVEJS)   // måske allerede på vej: se 40 min tilbage
        var søgninger = ruter.flatMap { r ->
            Planlæg.søgninger(r, visFlere) { s ->
                tidligste["${s.fra.id}|${s.til.id}"] ?: if (søgFraFør) nu - 40 * MINUT else null
            }
        }.distinctBy { it.nøgle }.map { if (søgFraFør) it.copy(sider = it.sider + 1) else it }
        if (f != null) søgninger = søgninger.filter { nødvendig(it, f) }

        val fejlListe = ArrayList<String>()
        val ingen = ArrayList<String>()
        var lykkedes = 0
        for (s in søgninger) {
            try {
                lager.flet(s, Rejseplan.hent(net, s), nu)
                lykkedes++
            } catch (e: RejseplanFejl) {
                if (e.ingenForbindelse) { lager.flet(s, emptyList(), nu); lykkedes++; ingen += s.fra.kort }
                else fejlListe += (e.message ?: e.kode)
            } catch (e: Exception) {
                fejlListe += (e.message ?: e.javaClass.simpleName)
            }
        }
        forsøgt = nu
        if (lykkedes > 0) hentet = nu
        if (lykkedes > 0 && søgFraFør) sidstBagud = nu
        fejl = fejlListe.firstOrNull()
        tomme = ingen.distinct()
        henter = false
    }

    /** Under en tur hentes kun det, der stadig betyder noget */
    private fun nødvendig(s: Søgning, f: Følge): Boolean {
        val rest = f.rejse.ben.drop(f.indeks)
        if (f.fase == Fase.VENTER) return true
        val par = "${s.fra.id}|${s.til.id}"
        if (rest.any { "${it.fra}|${it.til}" == par }) return true
        // Er der skift tilbage, skal vejene videre derfra med (til alternativer og erstatninger)
        val skiftTilbage = rest.dropLast(1).map { it.til }.toSet() + (if (f.fase == Fase.SKIFTER) setOf(rest.first().fra) else emptySet())
        val r = f.rejse.rute
        if ((r.skiftAf.id in skiftTilbage || r.skiftPå.id in skiftTilbage) && s.fra.id == r.skiftPå.id) return true
        if (r.omvej && (Stops.BALLERUP.id in skiftTilbage || r.skiftAf.id in skiftTilbage || r.skiftPå.id in skiftTilbage) &&
            (s.fra == Stops.BALLERUP || s.til == Stops.BALLERUP)) return true
        return false
    }

    /* ── billedet ─────────────────────────────────────────────────── */

    private var sidsteArgs: (() -> Billede)? = null

    private fun udgivHurtigt() {
        billede?.let { b ->
            val ny = Billede(b.retning, b.sted, b.manuelRetning, b.blokke, b.fraSkift, b.bedste, b.følge, b.sidstSlut, b.pos,
                b.gåtid, b.gåtidKendt, b.hentet, b.forsøgt, b.næsteHent, true, b.fejl, b.tomme, b.visAlt, b.visFlere,
                b.undervejs, b.leder)
            billede = ny
            lyttere.forEach { it(ny) }
        }
    }

    private fun udgiv() { sidsteArgs?.invoke()?.let { b -> billede = b; lyttere.forEach { it(b) } } }

    private fun udgiv(plan: Plan, retning: Retning, sted: Sted, p: Pos?, gåMap: Map<String, Int>, gåKendt: Boolean,
                      fraSkift: Boolean, nu: Long, gåtid: (Rute) -> Int) {
        sidsteArgs = {
            val f = følge
            val tid = System.currentTimeMillis()
            val rækker = if (fraSkift) Planlæg.rækkerFraSkift(plan, tid) else Planlæg.rækker(plan, tid)
            val blokke = Planlæg.blokke(rækker).take(if (visFlere) 14 else 7)
            val undervejs = sted == Sted.UNDERVEJS || sted == Sted.ANDET
            val bedste = if (f != null || sted == Sted.UNDERVEJS) null
                         else if (fraSkift) fraSkiftBedste(plan, tid, gåtid) else Planlæg.bedste(plan, tid) { gåtid(it) }
            val iGang = if (f == null && undervejs && sidstBagud > 0) Følger.undervejs(plan, p, tid) else emptyList()
            val gåPrRute = HashMap<String, Int>()
            Ruter.for_(retning, true).forEach { r -> gåPrRute[r.navn] = gåtid(r) }
            Billede(
                retning = retning, sted = sted, manuelRetning = manuel != null,
                blokke = blokke, fraSkift = fraSkift, bedste = bedste,
                følge = f?.let { FølgeBillede(it.rejse, it.indeks, it.fase, it.låst, ArrayList(it.ændringer), it.alternativ, it.målAnkomst, it.senere) },
                sidstSlut = sidstSlut, pos = p, gåtid = gåPrRute, gåtidKendt = gåKendt,
                hentet = hentet, forsøgt = forsøgt,
                næsteHent = forsøgt + (if (f != null && nærBeslutning(f, tid)) 30_000L else 60_000L),
                henter = henter, fejl = fejl, tomme = tomme, visAlt = visAlt, visFlere = visFlere,
                undervejs = iGang, leder = autoStart && f == null && undervejs,
            )
        }
        udgiv()
    }
}
