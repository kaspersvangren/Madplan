package dk.kasvan.afgang

import android.Manifest
import android.animation.ValueAnimator
import android.app.Activity
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsetsController
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.time.Instant

/* ═══════════════════════════════════════════════════════════════════════
   Skærmen. Den tegner motorens billede og lader alt der afhænger af
   klokken — nedtællinger, "undervejs", "gå nu" — opdatere sig selv hvert
   sekund. Den tegnes kun om, når indholdet reelt er ændret, så intet blinker.
   ═══════════════════════════════════════════════════════════════════════ */

internal class Farver(mørk: Boolean) {
    val luft = if (mørk) 0xFF0B1118.toInt() else 0xFFE9EDF1.toInt()
    val flade = if (mørk) 0xFF151D26.toInt() else 0xFFFFFFFF.toInt()
    val bånd = if (mørk) 0xFF1B2530.toInt() else 0xFFEAEEF2.toInt()
    val skift = if (mørk) 0xFF18212B.toInt() else 0xFFF2F5F8.toInt()
    val blæk = if (mørk) 0xFFE8EDF2.toInt() else 0xFF0E1620.toInt()
    val top = if (mørk) 0xFF26313D.toInt() else 0xFF0E1620.toInt()
    val dæmpet = if (mørk) 0xFF8D99A6.toInt() else 0xFF5A6673.toInt()
    val hårfin = if (mørk) 0xFF26313D.toInt() else 0xFFD3DAE1.toInt()
    val skel = if (mørk) 0xFF1E2833.toInt() else 0xFFEEF1F4.toInt()
    val forsinket = if (mørk) 0xFFE8963A.toInt() else 0xFFA35400.toInt()
    val aflyst = if (mørk) 0xFFFF5C61.toInt() else 0xFFC1121F.toInt()
    val aflystBund = if (mørk) 0xFF3A1A1D.toInt() else 0xFFFDF3F3.toInt()
    val god = if (mørk) 0xFF4CC27A.toInt() else 0xFF1F7A44.toInt()
    val stram = if (mørk) 0xFFD9B25C.toInt() else 0xFF8A6A1F.toInt()
    val henter = 0xFFFFD400.toInt()
}

class MainActivity : Activity() {

    private lateinit var c: Farver
    private val handler = Handler(Looper.getMainLooper())
    private var b: Billede? = null
    private var signatur = ""
    private val levende = ArrayList<(Long) -> Unit>()
    private var spurgt = false

    private lateinit var titel: TextView
    private lateinit var undertitel: TextView
    private lateinit var ur: TextView
    private lateinit var puls: View
    private lateinit var fremdrift: View
    private lateinit var knapAlt: TextView
    private lateinit var knapFlere: TextView
    private lateinit var indhold: LinearLayout
    private lateinit var fod: TextView
    private lateinit var opdatering: TextView
    private var pulsAnim: ValueAnimator? = null
    private fun diagram(data: Linjediagram.Data): Linjediagram =
        Linjediagram(this, c, mono, monoFed, medium, smal).also { v ->
            v.sæt(data)
            levende += { nu -> v.tik(nu, b?.pos) }
        }
    private var pulsHurtig: Boolean? = null

    private val mono = Typeface.MONOSPACE
    private val monoFed = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
    private val smal = Typeface.create("sans-serif-condensed", Typeface.BOLD)
    private val normal = Typeface.create("sans-serif", Typeface.NORMAL)
    private val medium = Typeface.create("sans-serif-medium", Typeface.NORMAL)

    private val lytter: (Billede) -> Unit = { nyt -> handler.post { vis(nyt) } }
    private val tikker = object : Runnable {
        override fun run() {
            tik()
            handler.postDelayed(this, 1000L - System.currentTimeMillis() % 1000L + 5L)
        }
    }

    /* ── livscyklus ───────────────────────────────────────────────── */

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val mørk = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        c = Farver(mørk)
        setContentView(skelet())
        @Suppress("DEPRECATION")
        window.statusBarColor = c.luft
        @Suppress("DEPRECATION")
        window.navigationBarColor = c.luft
        if (!mørk) {
            if (Build.VERSION.SDK_INT >= 30) {
                window.insetsController?.setSystemBarsAppearance(
                    WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS,
                    WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS)
            } else {
                @Suppress("DEPRECATION")
                window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
            }
        }
    }

    override fun onResume() {
        super.onResume()
        Motor.lyt(lytter)
        Motor.skærm(true)
        if (Placering.harLov(this)) Placering.kræv(this, "skærm", 10_000L) else spørgOmLov()
        Updater.listener = { handler.post { visOpdatering() } }
        Updater.check(this)
        visOpdatering()
        handler.post(tikker)
    }

    override fun onStop() {
        super.onStop()
        // Appen er lukket: ligger der en ny version klar, og er du ikke på tur, installeres den nu
        Updater.installérHvisMuligt(this, vent = 4000L)
    }

    override fun onPause() {
        Motor.glem(lytter)
        Motor.skærm(false)
        Placering.slip(this, "skærm")
        Updater.listener = null
        handler.removeCallbacks(tikker)
        super.onPause()
    }

    private fun spørgOmLov() {
        if (spurgt) return
        spurgt = true
        val lov = arrayListOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            lov += Manifest.permission.POST_NOTIFICATIONS
        }
        requestPermissions(lov.toTypedArray(), 1)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (Placering.harLov(this)) {
            Placering.kræv(this, "skærm", 10_000L)
            Motor.lovGivet()
        }
        signatur = ""
        b?.let { vis(it) }
    }

    /* ── små byggeklodser ─────────────────────────────────────────── */

    private fun dp(v: Float): Int = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics).toInt()
    private fun dp(v: Int) = dp(v.toFloat())

    private fun tekst(t: CharSequence = "", sp: Float = 15f, farve: Int = c.blæk, skrift: Typeface = normal): TextView =
        TextView(this).apply {
            text = t
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
            setTextColor(farve)
            typeface = skrift
            includeFontPadding = false
        }

    private fun etiket(t: String, farve: Int = c.dæmpet, sp: Float = 11f) = tekst(t.uppercase(), sp, farve, smal).apply {
        letterSpacing = 0.12f
    }

    private fun lodret(): LinearLayout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    private fun vandret(): LinearLayout = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }

    private fun ramme(bund: Int, kant: Int? = null, radius: Float = 4f): GradientDrawable = GradientDrawable().apply {
        setColor(bund)
        cornerRadius = dp(radius).toFloat()
        if (kant != null) setStroke(dp(1), kant)
    }

    private fun lp(b: Int = ViewGroup.LayoutParams.MATCH_PARENT, h: Int = ViewGroup.LayoutParams.WRAP_CONTENT, top: Int = 0, vægt: Float = 0f) =
        LinearLayout.LayoutParams(b, h, vægt).apply { topMargin = dp(top) }

    private fun linjeFarve(b: Ben): Pair<Int, Int> = when {
        b.art == Art.LETBANE -> 0xFF32AC5C.toInt() to Color.WHITE
        b.art == Art.BUS -> 0xFFFFC917.toInt() to 0xFF1A1A00.toInt()
        b.linje.equals("C", true) -> 0xFFEF8B1D.toInt() to Color.WHITE
        b.linje.equals("H", true) -> 0xFFD2232A.toInt() to Color.WHITE
        else -> 0xFFB7202E.toInt() to Color.WHITE
    }

    private fun mærke(b: Ben, dæmp: Boolean = false): TextView = tekst(b.linje, 13f, Color.WHITE, smal).apply {
        val (bund, skrift) = linjeFarve(b)
        setTextColor(skrift)
        background = ramme(bund, radius = 3f)
        gravity = Gravity.CENTER
        minWidth = dp(40)
        setPadding(dp(6), dp(3), dp(6), dp(3))
        if (dæmp) alpha = 0.45f
    }

    private fun knap(t: String, fyldt: Boolean = false, påTryk: () -> Unit): TextView = tekst(t, 13f, if (fyldt) c.luft else c.blæk, medium).apply {
        background = if (fyldt) ramme(c.blæk, radius = 3f) else ramme(c.flade, c.hårfin, 3f)
        setPadding(dp(13), dp(8), dp(13), dp(8))
        setOnClickListener { påTryk() }
    }

    private fun stedNavn(id: String): String = Stops.find(id)?.kort ?: ""

    /* ── nedtællinger ─────────────────────────────────────────────── */

    private fun nedtæl(mål: Long, nu: Long): String {
        val s = Math.round((mål - nu) / 1000.0)
        if (s <= 0) return "nu"
        if (s < 600) return "om %d:%02d".format(s / 60, s % 60)
        if (s < 3600) return "om ${(s + 30) / 60} min"
        return "om ${s / 3600} t ${(s % 3600) / 60} min"
    }

    private fun kort(mål: Long, nu: Long): String {
        val s = Math.round((mål - nu) / 1000.0)
        if (s <= 0) return "0:00"
        if (s < 600) return "%d:%02d".format(s / 60, s % 60)
        return "${(s + 30) / 60} min"
    }

    /* ── skelettet: det der altid står ────────────────────────────── */

    private fun skelet(): View {
        val rod = lodret().apply { setPadding(dp(16), dp(18), dp(16), dp(36)) }

        val hoved = vandret()
        val venstre = lodret()
        titel = tekst("", 30f, c.blæk, smal).apply { letterSpacing = 0.03f }
        undertitel = tekst("", 13f, c.dæmpet).apply { setPadding(0, dp(3), 0, 0) }
        venstre.addView(titel)
        venstre.addView(undertitel)
        hoved.addView(venstre, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        puls = View(this).apply { background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(c.god) } }
        hoved.addView(puls, LinearLayout.LayoutParams(dp(8), dp(8)).apply { rightMargin = dp(7) })
        ur = tekst("--:--", 24f, c.blæk, monoFed)
        hoved.addView(ur)
        rod.addView(hoved)

        val spor = FrameLayout(this).apply { setBackgroundColor(c.blæk) }
        fremdrift = View(this).apply { setBackgroundColor(0xFF32AC5C.toInt()); pivotX = 0f; scaleX = 0f }
        spor.addView(fremdrift, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        rod.addView(spor, lp(h = dp(2), top = 12))

        val knapper = vandret()
        knapper.addView(knap("Vend rejsen") { Motor.vend() })
        knapAlt = knap("Vis 166") { Motor.skiftAlt() }
        knapFlere = knap("Flere") { Motor.skiftFlere() }
        knapper.addView(knapAlt, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = dp(8) })
        knapper.addView(knapFlere, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = dp(8) })
        rod.addView(knapper, lp(top = 14))

        opdatering = tekst("", 13.5f, c.blæk, medium).apply {
            background = ramme(c.flade, c.god)
            setPadding(dp(14), dp(11), dp(14), dp(11))
            visibility = View.GONE
        }
        rod.addView(opdatering, lp(top = 14))

        indhold = lodret()
        rod.addView(indhold, lp(top = 14))

        fod = tekst("", 12f, c.dæmpet)
        rod.addView(fod, lp(top = 20))

        return ScrollView(this).apply {
            setBackgroundColor(c.luft)
            isFillViewport = true
            addView(rod)
        }
    }

    /* ── billedet ─────────────────────────────────────────────────── */

    private fun signaturAf(x: Billede): String {
        val d = StringBuilder()
        d.append(x.retning).append(x.visAlt).append(x.visFlere).append(x.fejl).append(x.tomme).append(x.sidstSlut)
            .append(x.fraSkift).append(x.hentet > 0).append(x.gåtid).append(Placering.harLov(this))
        x.blokke.forEach { bl -> bl.rækker.forEach { r ->
            d.append('¦').append(r.første.nøgle).append(r.første.afgang).append(r.ankomst).append(r.aflyst)
            r.veje.forEach { v -> v.ben.forEach { d.append(it.nøgle).append(it.afgang) } }
        } }
        x.bedste?.let { d.append("B").append(it.nøgle).append(it.ben.map { b -> "${b.afgang}/${b.ankomst}" }) }
        d.append("U").append(x.undervejs.map { it.nøgle }).append(x.leder)
        x.følge?.let { f ->
            d.append("F").append(f.rejse.nøgle).append(f.fase).append(f.indeks).append(f.ændringer.size)
                .append(f.alternativ?.map { it.nøgle }).append(f.senere)
                .append(f.rejse.ben.map { "${it.afgang}/${it.ankomst}/${it.aflyst}" })
        }
        return d.toString()
    }

    private fun vis(nyt: Billede) {
        b = nyt
        val s = signaturAf(nyt)
        if (s != signatur) {
            signatur = s
            byg(nyt)
        }
        tik()
    }

    private fun byg(x: Billede) {
        levende.clear()
        indhold.removeAllViews()

        titel.text = if (x.retning == Retning.UD) "På arbejde" else "Hjem"
        knapAlt.background = if (x.visAlt) ramme(c.blæk, radius = 3f) else ramme(c.flade, c.hårfin, 3f)
        knapAlt.setTextColor(if (x.visAlt) c.luft else c.blæk)
        knapFlere.background = if (x.visFlere) ramme(c.blæk, radius = 3f) else ramme(c.flade, c.hårfin, 3f)
        knapFlere.setTextColor(if (x.visFlere) c.luft else c.blæk)

        // Beskeder
        if (!Placering.harLov(this)) {
            indhold.addView(note("Uden adgang til din position kan appen ikke regne din gåtid ud eller følge turen, mens telefonen er i lommen.",
                c.stram, "Giv adgang") { spurgt = false; spørgOmLov() })
        }
        if (x.fejl != null) {
            indhold.addView(note(if (x.hentet > 0) "Kunne ikke hente nyt — viser det sidst kendte. (${x.fejl})"
                                 else "Kunne ikke hente afgange: ${x.fejl}", if (x.hentet > 0) c.stram else c.aflyst))
        }
        if (x.tomme.isNotEmpty() && x.blokke.isEmpty()) {
            indhold.addView(note("Ingen afgange fra ${x.tomme.joinToString(" eller ")} lige nu.", c.hårfin))
        }
        if (x.sidstSlut == "blev" && x.følge == null) {
            indhold.addView(note("Turen sluttede: afgangen kørte, uden at du var gået. Tryk på en afgang for at følge den.", c.hårfin))
        }

        // Kortet øverst
        val f = x.følge
        if (f == null && (x.undervejs.isNotEmpty() || x.leder)) indhold.addView(sidderIKort(x), lp().apply { bottomMargin = dp(14) })
        if (f != null) indhold.addView(følgeKort(x, f), lp(top = 0).apply { bottomMargin = dp(14) })
        else x.bedste?.let { indhold.addView(bedsteKort(x, it), lp().apply { bottomMargin = dp(14) }) }

        // Listen
        indhold.addView(liste(x))
    }

    private fun note(t: String, kant: Int, knapTekst: String? = null, påTryk: (() -> Unit)? = null): View {
        val boks = lodret().apply {
            background = ramme(c.flade, c.hårfin)
            setPadding(dp(14), dp(10), dp(14), dp(10))
        }
        val linje = vandret()
        val streg = View(this).apply { setBackgroundColor(kant) }
        linje.addView(streg, LinearLayout.LayoutParams(dp(3), ViewGroup.LayoutParams.MATCH_PARENT).apply { rightMargin = dp(10) })
        linje.addView(tekst(t, 13f, c.dæmpet), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        boks.addView(linje)
        if (knapTekst != null && påTryk != null) {
            boks.addView(knap(knapTekst, fyldt = true, påTryk = påTryk), LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8); leftMargin = dp(13) })
        }
        return FrameLayout(this).apply {
            addView(boks)
            setPadding(0, 0, 0, dp(12))
        }
    }

    /* ── kortet med din tur ───────────────────────────────────────── */

    private fun følgeKort(x: Billede, f: FølgeBillede): View {
        val r = f.rejse
        val forstyrret = f.ændringer.any { it.grund == "aflyst" } || f.alternativ != null
        // Samme grå som toppen — den lyse tekstfarve gav hvide sider i mørkt tema
        val kant = if (forstyrret) c.aflyst else c.top
        val kort = lodret().apply { background = ramme(c.flade, kant) ; clipToOutline = true }

        val top = vandret().apply {
            setBackgroundColor(if (forstyrret) c.aflyst else c.top)
            setPadding(dp(16), dp(8), dp(10), dp(8))
        }
        top.addView(etiket(if (x.retning == Retning.UD) "Du følger — på arbejde" else "Du følger — hjem", Color.WHITE),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        top.addView(tekst("Stop", 12.5f, Color.WHITE, medium).apply {
            background = GradientDrawable().apply { setStroke(dp(1), 0x73FFFFFF); cornerRadius = dp(3).toFloat() }
            setPadding(dp(12), dp(4), dp(12), dp(4))
            setOnClickListener { Motor.stopFølg() }
        })
        kort.addView(top)

        // Den store linje: hvad du skal nu
        val stor = tekst("", 24f, c.blæk, smal).apply { setPadding(dp(16), dp(14), dp(16), dp(2)) }
        val lille = tekst("", 13f, c.dæmpet).apply { setPadding(dp(16), dp(2), dp(16), dp(12)) }
        kort.addView(stor)
        kort.addView(lille)
        levende += { nu -> storLinje(x, f.rejse, f.fase, f.indeks, nu, stor, lille) }

        // Det der er skiftet ud — så du kan se, at noget har ændret sig
        f.ændringer.takeLast(3).forEach { æ -> kort.addView(ændringLinje(æ)) }

        kort.addView(diagram(Linjediagram.Data(r, f.fase, f.indeks, x.gåtidFor(r.rute), x.gåtidKendt, følger = true)))

        f.alternativ?.let { alt ->
            val l = vandret().apply {
                setBackgroundColor(c.aflystBund)
                setPadding(dp(16), dp(9), dp(16), dp(9))
            }
            l.addView(tekst("Når du det ikke: ", 13f, c.aflyst, medium))
            l.addView(mærke(alt.first()))
            l.addView(tekst("  ${ur(alt.first().afgang)} · fremme ${ur(alt.last().ankomst)}", 13f, c.blæk, mono))
            kort.addView(l)
        }

        kort.addView(fodLinje(r, f.senere))
        return kort
    }

    /** "Jeg sidder i …": køretøjer på din rute, der kører lige nu. Ét tryk, så følges turen derfra. */
    private fun sidderIKort(x: Billede): View {
        val kort = lodret().apply { background = ramme(c.flade, c.top); clipToOutline = true }
        val top = vandret().apply { setBackgroundColor(c.top); setPadding(dp(16), dp(9), dp(16), dp(9)) }
        top.addView(etiket(if (x.undervejs.isEmpty()) "Leder efter dit tog …" else "Sidder du allerede i …?", Color.WHITE))
        kort.addView(top)
        if (x.undervejs.isEmpty()) {
            kort.addView(tekst("Henter afgangene fra den sidste time.", 13f, c.dæmpet).apply { setPadding(dp(16), dp(12), dp(16), dp(12)) })
            return kort
        }
        x.undervejs.forEachIndexed { k, r ->
            if (k > 0) kort.addView(View(this).apply { setBackgroundColor(c.skel) }, lp(h = dp(1)))
            val b0 = r.ben[0]
            val l = vandret().apply { setPadding(dp(16), dp(11), dp(12), dp(11)) }
            l.addView(mærke(b0))
            val midt = lodret().apply { setPadding(dp(12), 0, dp(8), 0) }
            midt.addView(tekst("${ur(b0.afgang)} fra ${stedNavn(b0.fra)} › ${stedNavn(b0.til)}", 14f, c.blæk))
            val under = tekst("", 12.5f, c.dæmpet, mono).apply { setPadding(0, dp(3), 0, 0) }
            levende += { nu -> under.text = "fremme ${stedNavn(r.ben.last().til)} ${ur(r.ankomst)} · ${nedtæl(b0.ankomst, nu).removePrefix("om ")} til ${stedNavn(b0.til)}" }
            midt.addView(under)
            l.addView(midt, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            l.addView(knap("Den her", fyldt = true) { Motor.følgOmbord(r) }.apply { setPadding(dp(11), dp(6), dp(11), dp(6)) })
            kort.addView(l)
        }
        return kort
    }

    private fun bedsteKort(x: Billede, r: Rejse): View {
        val kort = lodret().apply { background = ramme(c.flade, c.hårfin); clipToOutline = true }
        val top = vandret().apply { setBackgroundColor(c.bånd); setPadding(dp(16), dp(8), dp(10), dp(8)) }
        top.addView(etiket("Næste du kan nå"), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        top.addView(knap("Følg", fyldt = true) { Motor.følg(r) }.apply { setPadding(dp(12), dp(5), dp(12), dp(5)) })
        kort.addView(top)
        val stor = tekst("", 24f, c.blæk, smal).apply { setPadding(dp(16), dp(14), dp(16), dp(2)) }
        val lille = tekst("", 13f, c.dæmpet).apply { setPadding(dp(16), dp(2), dp(16), dp(12)) }
        kort.addView(stor)
        kort.addView(lille)
        levende += { nu -> storLinje(x, r, Fase.VENTER, 0, nu, stor, lille) }
        kort.addView(diagram(Linjediagram.Data(r, Fase.VENTER, 0, x.gåtidFor(r.rute), x.gåtidKendt, følger = false)))
        kort.addView(fodLinje(r, 0))
        return kort
    }

    private fun storLinje(x: Billede, r: Rejse, fase: Fase, indeks: Int, nu: Long, stor: TextView, lille: TextView) {
        val i = indeks.coerceIn(0, r.ben.size - 1)
        val ben = r.ben[i]
        when (fase) {
            Fase.VENTER -> {
                val gå = ben.afgang - x.gåtidFor(r.rute) * 60000L
                val fra = stedNavn(ben.fra)
                val påStop = Geo.påStop(b?.pos, ben.fra, nu)
                if (påStop && nu < ben.afgang) {
                    // Du står der allerede: intet "gå nu", bare hvornår den kører
                    stor.text = "${ben.linje} afgår ${nedtæl(ben.afgang, nu)}"
                    stor.setTextColor(if (ben.afgang - nu < 60_000L) c.stram else c.blæk)
                    lille.text = "Du er ved $fra · kl. ${ur(ben.afgang)}"
                } else if (nu < gå) {
                    stor.text = "Gå ${nedtæl(gå, nu)}"
                    stor.setTextColor(c.blæk)
                    lille.text = "${ben.linje} ${ur(ben.afgang)} fra $fra · ${x.gåtidFor(r.rute)} min at gå" + if (!x.gåtidKendt) " (anslået)" else ""
                } else if (nu < ben.afgang) {
                    stor.text = "Gå nu"
                    stor.setTextColor(c.stram)
                    lille.text = "${ben.linje} afgår fra $fra ${nedtæl(ben.afgang, nu)}"
                } else {
                    stor.text = "${ben.linje} afgår nu"
                    stor.setTextColor(c.stram)
                    lille.text = "fra $fra"
                }
            }
            Fase.KØRER -> {
                stor.text = "Fremme i ${stedNavn(ben.til)} ${nedtæl(ben.ankomst, nu)}"
                stor.setTextColor(c.blæk)
                lille.text = if (i < r.ben.size - 1) {
                    val n = r.ben[i + 1]
                    "Derefter ${n.linje} ${ur(n.afgang)} · ${r.vent(i)} min til skiftet"
                } else "Med ${ben.linje} mod ${stedNavn(ben.til)}"
            }
            else -> {
                stor.text = "${ben.linje} ${nedtæl(ben.afgang, nu)}"
                stor.setTextColor(c.blæk)
                lille.text = "Fra ${stedNavn(ben.fra)} kl. ${ur(ben.afgang)}"
            }
        }
    }

    private fun ændringLinje(æ: Ændring): View {
        val l = vandret().apply { setBackgroundColor(c.aflystBund); setPadding(dp(16), dp(7), dp(16), dp(7)) }
        l.addView(mærke(æ.gammel, dæmp = true))
        l.addView(tekst("  ${ur(æ.gammel.planlagt)} ", 13f, c.dæmpet, mono).apply { paintFlags = paintFlags or Paint.STRIKE_THRU_TEXT_FLAG })
        l.addView(tekst(æ.grund, 13f, c.aflyst, medium))
        æ.ny?.let {
            l.addView(tekst("  →  ", 13f, c.dæmpet))
            l.addView(mærke(it))
            l.addView(tekst("  ${ur(it.afgang)}", 13f, c.blæk, mono))
        }
        return l
    }

    private fun fodLinje(r: Rejse, senere: Int): View {
        val l = vandret().apply {
            setPadding(dp(16), dp(12), dp(16), dp(12))
            background = GradientDrawable().apply { setColor(c.flade) }
        }
        l.addView(etiket("Fremme i ${stedNavn(r.ben.last().til)}"))
        l.addView(tekst("  ${ur(r.ankomst)}", 22f, c.blæk, monoFed))
        val rest = tekst("", 12.5f, c.dæmpet, mono).apply { gravity = Gravity.END }
        l.addView(rest, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (senere >= 1) {
            rest.text = "$senere min senere end planlagt"
            rest.setTextColor(c.aflyst)
        } else levende += { nu -> rest.text = if (nu < r.ankomst) nedtæl(r.ankomst, nu) else "" }
        return l
    }

    /* ── listen ───────────────────────────────────────────────────── */

    private fun liste(x: Billede): View {
        val kort = lodret().apply { background = ramme(c.flade, c.hårfin); clipToOutline = true }
        if (x.blokke.isEmpty()) {
            kort.addView(tekst(if (x.hentet == 0L) "Henter afgange …" else "Ingen afgange lige nu.", 13.5f, c.dæmpet).apply {
                setPadding(dp(16), dp(20), dp(16), dp(20))
            })
            return kort
        }
        val fulgt = x.følge?.rejse?.ben?.firstOrNull()?.nøgle
        x.blokke.forEachIndexed { n, blok ->
            if (n > 0) kort.addView(View(this).apply { setBackgroundColor(c.luft) }, lp(h = dp(9)))
            kort.addView(bånd(blok))
            blok.rækker.forEachIndexed { k, r ->
                if (k > 0) kort.addView(View(this).apply { setBackgroundColor(c.skel) }, lp(h = dp(1)))
                kort.addView(række(x, r, r.første.nøgle == fulgt))
            }
        }
        return kort
    }

    private fun bånd(blok: Blok): View {
        val l = vandret().apply { setBackgroundColor(c.bånd); setPadding(dp(16), dp(8), dp(16), dp(8)) }
        l.addView(etiket("Fremme"))
        l.addView(tekst("  ${ur(blok.ankomst)}", 17f, c.blæk, monoFed))
        val tider = blok.rækker.filter { !it.aflyst }.map { it.samlet }
        if (tider.isNotEmpty()) {
            val a = tider.minOrNull()!!; val z = tider.maxOrNull()!!
            l.addView(tekst(if (a == z) "  $a min" else "  $a–$z min", 12f, c.dæmpet))
        }
        val om = tekst("", 12f, c.dæmpet, mono).apply { gravity = Gravity.END }
        l.addView(om, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        levende += { nu -> om.text = if (nu < blok.ankomst) nedtæl(blok.ankomst, nu) else "fremme" }
        return l
    }

    private fun række(x: Billede, r: Række, fulgt: Boolean): View {
        val ydre = vandret()
        val accent = View(this).apply { setBackgroundColor(if (fulgt) c.blæk else c.flade) }
        ydre.addView(accent, LinearLayout.LayoutParams(dp(3), ViewGroup.LayoutParams.MATCH_PARENT))
        val l = lodret().apply { setPadding(dp(13), dp(10), dp(16), dp(10)) }
        ydre.addView(l, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        val linje1 = vandret()
        val tid = tekst(ur(r.første.afgang), 18f, c.blæk, monoFed)
        linje1.addView(tid)
        val nedt = tekst("", 12.5f, c.dæmpet, mono).apply { setPadding(dp(10), 0, 0, 0) }
        linje1.addView(nedt)
        if (r.aflyst) {
            tid.paintFlags = tid.paintFlags or Paint.STRIKE_THRU_TEXT_FLAG
            tid.alpha = 0.5f
            nedt.text = "aflyst"
            nedt.setTextColor(c.aflyst)
            nedt.typeface = monoFed
        } else {
            if (r.første.forsinkelse >= 1) linje1.addView(tekst(" +${r.første.forsinkelse}", 12.5f, c.forsinket, monoFed))
            if (fulgt) linje1.addView(tekst("   følges", 12f, c.blæk, medium))
            val gå = x.gåtidFor(r.rute) * 60000L
            levende += { nu ->
                nedt.text = nedtæl(r.første.afgang, nu)
                val kanNå = r.første.afgang - nu >= gå - 20000L
                ydre.alpha = if (kanNå || fulgt) 1f else 0.5f
                val sek = (r.første.afgang - gå - nu) / 1000
                nedt.setTextColor(if (sek in 0L..120L) c.stram else c.dæmpet)
            }
        }
        l.addView(linje1)

        val linje2 = vandret().apply { setPadding(0, dp(7), 0, 0); gravity = Gravity.TOP }
        linje2.addView(mærke(r.første, dæmp = r.aflyst))
        val veje = lodret().apply { setPadding(dp(10), 0, 0, 0) }
        if (r.fraTrin == 1) {
            if (r.veje.isNotEmpty()) {
                val v = r.veje.first()
                val vl = vandret()
                vl.addView(tekst("› Ballerup, ", 13f, c.dæmpet))
                vl.addView(tekst("${v.vent} min", 13f, c.god, monoFed))
                vl.addView(tekst("  › ", 13f, c.hårfin))
                vl.addView(mærke(v.ben.first()))
                veje.addView(vl)
            } else veje.addView(tekst("direkte til ${stedNavn(r.første.til)}", 13f, c.dæmpet))
        } else {
            r.veje.forEachIndexed { k, v ->
                val vl = vandret().apply { if (k > 0) setPadding(0, dp(5), 0, 0) }
                vl.addView(tekst("${r.rute.navn}, ", 13f, c.dæmpet))
                vl.addView(tekst("${v.vent} min", 13f, if (v.rummelig) c.god else c.stram, monoFed))
                vl.addView(tekst("  › ", 13f, c.hårfin))
                vl.addView(mærke(v.ben[0], dæmp = r.aflyst))
                if (v.ben.size == 2) {
                    vl.addView(tekst(" › ", 13f, c.hårfin))
                    vl.addView(mærke(v.ben[1], dæmp = r.aflyst))
                    vl.addView(tekst("  via Ballerup", 11.5f, c.dæmpet).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
                }
                if (r.aflyst) vl.alpha = 0.6f
                else vl.setOnClickListener { Motor.følg(r.rejse(v)) }
                veje.addView(vl)
            }
        }
        linje2.addView(veje, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        l.addView(linje2)

        if (!r.aflyst) ydre.setOnClickListener { Motor.følg(r.rejse()) }
        return ydre
    }

    /* ── hvert sekund ─────────────────────────────────────────────── */

    private fun tik() {
        val nu = System.currentTimeMillis()
        val t = Instant.ofEpochMilli(nu).atZone(ZONE)
        ur.text = "%02d:%02d".format(t.hour, t.minute)
        val x = b
        val uge = arrayOf("mandag", "tirsdag", "onsdag", "torsdag", "fredag", "lørdag", "søndag")
        val mdr = arrayOf("jan.", "feb.", "mar.", "apr.", "maj", "jun.", "jul.", "aug.", "sep.", "okt.", "nov.", "dec.")
        var under = "${uge[t.dayOfWeek.value - 1]} ${t.dayOfMonth}. ${mdr[t.monthValue - 1]}"
        if (x != null) {
            under += " · " + when {
                x.følge != null -> "følger din tur"
                x.sted == Sted.HERLEV -> "ved Herlev St."
                x.sted == Sted.UNDERVEJS -> "undervejs"
                x.gåtidKendt -> {
                    val start = Ruter.for_(x.retning, false).first()
                    "${x.gåtidFor(start)} min til ${start.start.kort}"
                }
                x.sted == Sted.UKENDT -> "position ukendt"
                else -> "ikke ved ruten"
            }
        }
        undertitel.text = under

        if (x != null) {
            val hver = (x.næsteHent - x.forsøgt).coerceAtLeast(1000L)
            val gået = if (x.forsøgt > 0) ((nu - x.forsøgt).toFloat() / hver).coerceIn(0f, 1f) else 0f
            fremdrift.scaleX = if (x.henter) 1f else gået
            fremdrift.setBackgroundColor(if (x.henter) c.henter else 0xFF32AC5C.toInt())
            val alder = if (x.hentet > 0) (nu - x.hentet) / 1000 else -1
            fod.text = "v${Updater.currentName(this)} · " +
                (if (alder < 0) "henter …" else if (alder < 60) "hentet for $alder sek. siden" else "hentet ${ur(x.hentet)}") +
                " · Data fra Rejseplanen"
            val gammel = x.hentet > 0 && nu - x.hentet > 4 * 60000L
            sætPuls(x.henter, when {
                x.fejl != null && x.hentet == 0L -> c.aflyst
                gammel -> c.stram
                else -> c.god
            })
        }
        levende.forEach { f -> try { f(nu) } catch (e: Exception) {} }
    }

    private fun sætPuls(hurtig: Boolean, farve: Int) {
        (puls.background as? GradientDrawable)?.setColor(farve)
        if (pulsHurtig == hurtig) return
        pulsHurtig = hurtig
        pulsAnim?.cancel()
        pulsAnim = ValueAnimator.ofFloat(1f, 0.3f).apply {
            duration = if (hurtig) 450L else 1600L
            repeatMode = ValueAnimator.REVERSE
            repeatCount = ValueAnimator.INFINITE
            addUpdateListener { a ->
                val v = a.animatedValue as Float
                puls.alpha = v
                puls.scaleX = 0.75f + 0.25f * v
                puls.scaleY = 0.75f + 0.25f * v
            }
            start()
        }
    }

    /* ── ny version ───────────────────────────────────────────────── */

    private fun visOpdatering() {
        // Nyt i den version du lige har fået — vises én gang
        Updater.nytAtVise(this)?.let { (navn, nyt) ->
            opdatering.visibility = View.VISIBLE
            opdatering.text = "Opdateret til $navn" + (if (nyt.isNotBlank()) "\n\n$nyt" else "") + "\n\nTryk for at lukke"
            opdatering.setOnClickListener { Updater.nytSet(this); visOpdatering() }
            return
        }
        val info = Updater.klar ?: Updater.available
        if (info == null) { opdatering.visibility = View.GONE; return }
        opdatering.visibility = View.VISIBLE
        opdatering.text = when {
            Updater.progress >= 0 -> "Henter version ${info.name} … ${Updater.progress} %"
            Updater.klar != null -> "Version ${info.name} er hentet og installeres, når du lukker appen. Tryk for at installere nu."
            else -> "Ny version ${info.name} — tryk for at hente og installere"
        }
        opdatering.setOnClickListener { Updater.installérNu(this) }
    }
}
