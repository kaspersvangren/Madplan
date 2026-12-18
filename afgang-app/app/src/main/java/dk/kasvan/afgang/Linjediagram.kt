package dk.kasvan.afgang

import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.util.TypedValue
import android.view.View

/**
 * Linjediagrammet: din rejse som en lodret streg med stoppene, som i toget.
 *
 * Stregen har linjens farve; det du har kørt er optrukket, det foran dig er lyst.
 * Din prik sidder hvor du er (ud fra positionen) og glider jævnt mellem målingerne.
 * Køreplanens ring viser hvor køretøjet burde være — halter prikken efter, er I forsinket.
 */
internal class Linjediagram(
    ctx: Context,
    private val c: Farver,
    private val mono: Typeface,
    private val monoFed: Typeface,
    private val medium: Typeface,
    private val smal: Typeface,
) : View(ctx) {

    class Data(
        val rejse: Rejse,
        val fase: Fase,
        val indeks: Int,
        val gåtid: Int,
        val gåtidKendt: Boolean,
        /** Følges turen (prik og fremdrift), eller er det bare et forslag */
        val følger: Boolean,
    )

    private var d: Data? = null
    private var nu = System.currentTimeMillis()
    private var pos: Pos? = null
    private var vistAndel = -1.0
    /** Står du ved startstoppet, forsvinder gå-stykket, og prikken står på stoppet */
    private var vedStart = false

    private fun dp(v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)
    private fun sp(v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v, resources.displayMetrics)

    private val streg = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val fyld = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val tekst = Paint(Paint.ANTI_ALIAS_FLAG)

    fun sæt(ny: Data) {
        val skiftet = d?.let { it.fase != ny.fase || it.indeks != ny.indeks || it.rejse.nøgle != ny.rejse.nøgle } ?: true
        d = ny
        if (skiftet) vistAndel = -1.0
        requestLayout()
        invalidate()
    }

    fun tik(tid: Long, p: Pos?) {
        nu = tid
        pos = p
        val x = d
        val ved = x != null && x.fase == Fase.VENTER && Geo.påStop(p, x.rejse.ben[0].fra, tid)
        if (ved != vedStart) { vedStart = ved; requestLayout() }
        invalidate()
    }

    /* ── opbygning: knuder og stykker ─────────────────────────────── */

    private val hGå get() = dp(42f)
    private val hKnude get() = dp(40f)
    private val hSkift get() = dp(60f)
    private val hStykke get() = dp(62f)

    private fun visGå(x: Data) = x.fase == Fase.VENTER && !vedStart

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val x = d
        val w = View.MeasureSpec.getSize(widthMeasureSpec)
        if (x == null) { setMeasuredDimension(w, 0); return }
        val n = x.rejse.ben.size
        var h = dp(10f) + hKnude * 2 + hStykke * n + hSkift * (n - 1) + dp(10f)
        if (visGå(x)) h += hGå
        setMeasuredDimension(w, h.toInt())
    }

    private fun linjeFarve(b: Ben): Int = when {
        b.art == Art.LETBANE -> 0xFF32AC5C.toInt()
        b.art == Art.BUS -> 0xFFE0B000.toInt()
        b.linje.equals("C", true) -> 0xFFEF8B1D.toInt()
        b.linje.equals("H", true) -> 0xFFD2232A.toInt()
        else -> 0xFFB7202E.toInt()
    }

    private fun lys(farve: Int) = (farve and 0x00FFFFFF) or (0x55 shl 24)

    private fun navn(id: String) = Stops.find(id)?.kort ?: ""

    override fun onDraw(cv: Canvas) {
        val x = d ?: return
        val r = x.rejse
        val n = r.ben.size
        val lx = dp(28f)
        val tx = dp(50f)
        val højre = width - dp(16f)

        // Lodrette positioner: knudernes midte og stykkerne imellem
        var y = dp(10f)
        val gåTop = y
        if (visGå(x)) y += hGå
        val knudeY = ArrayList<Float>()
        knudeY += y + hKnude / 2
        y += hKnude
        val stykke = ArrayList<Pair<Float, Float>>()
        for (j in 0 until n) {
            val s0 = knudeY.last()
            y += hStykke
            val erSidste = j == n - 1
            val midt = if (erSidste) y + hKnude / 2 else y + hSkift / 2
            stykke += Pair(s0, midt)
            knudeY += midt
            y += if (erSidste) hKnude else hSkift
        }

        // Hvor langt er du? (stykke, andel)
        val i = x.indeks.coerceIn(0, n - 1)
        var målAndel = 0.0
        var ringAndel: Double? = null
        if (x.følger && x.fase == Fase.KØRER) {
            val b = r.ben[i]
            val fra = Stops.find(b.fra)
            val til = Stops.find(b.til)
            val p = pos?.takeIf { nu - it.tid < 3 * 60000L }
            målAndel = if (p != null && fra != null && til != null && (Geo.fraKøretøj(p, b, nu) ?: 1e9) < 4000.0)
                Geo.andel(p, fra, til) else Geo.tidsandel(b, nu)
            ringAndel = Geo.tidsandel(b, nu)
        }
        // Glid hen mod målet i stedet for at hoppe ved hver ny position
        vistAndel = if (vistAndel < 0) målAndel else vistAndel + (målAndel - vistAndel) * 0.35

        // ── gå-stykket øverst ──
        if (visGå(x)) {
            streg.color = c.dæmpet
            streg.strokeWidth = dp(3f)
            streg.pathEffect = DashPathEffect(floatArrayOf(dp(2f), dp(6f)), 0f)
            cv.drawLine(lx, gåTop + dp(12f), lx, knudeY[0] - dp(8f), streg)
            streg.pathEffect = null
            if (x.følger) prik(cv, lx, gåTop + dp(12f))
            tekst.typeface = medium; tekst.textSize = sp(14f); tekst.color = c.blæk
            cv.drawText(if (x.følger) "Du" else "Herfra", tx, gåTop + dp(17f), tekst)
            tekst.typeface = mono; tekst.textSize = sp(12.5f); tekst.color = c.dæmpet
            val g = "${x.gåtid} min at gå" + if (!x.gåtidKendt) " (anslået)" else ""
            cv.drawText(g, højre - tekst.measureText(g), gåTop + dp(17f), tekst)
        }

        // ── stykkerne ──
        for (j in 0 until n) {
            val b = r.ben[j]
            val (y0, y1) = stykke[j]
            val farve = linjeFarve(b)
            val kørt = when {
                !x.følger -> 0.0
                j < i -> 1.0
                j == i && x.fase == Fase.KØRER -> vistAndel
                j == i && x.fase == Fase.SLUT -> 1.0
                else -> 0.0
            }
            streg.strokeWidth = dp(6f)
            streg.color = lys(farve)
            cv.drawLine(lx, y0, lx, y1, streg)
            if (kørt > 0) {
                streg.color = farve
                cv.drawLine(lx, y0, lx, y0 + ((y1 - y0) * kørt).toFloat(), streg)
            }
            if (b.aflyst) {
                streg.color = c.aflyst
                streg.strokeWidth = dp(2f)
                cv.drawLine(lx - dp(7f), (y0 + y1) / 2 - dp(7f), lx + dp(7f), (y0 + y1) / 2 + dp(7f), streg)
            }

            // mærke og tekst ud for stykket
            val my = (y0 + y1) / 2
            val mærkeB = mærke(cv, b, tx, my)
            tekst.typeface = normal(); tekst.textSize = sp(12.5f); tekst.color = if (b.aflyst) c.aflyst else c.dæmpet
            val varighed = minutter(b.afgang, b.ankomst)
            val t = if (b.aflyst) "aflyst" else "mod ${navn(b.til)} · $varighed min"
            cv.drawText(t, tx + mærkeB + dp(10f), my + sp(4.5f), tekst)

            // køreplanens ring
            if (j == i && ringAndel != null) {
                val ry = (y0 + (y1 - y0) * ringAndel).toFloat()
                streg.color = c.dæmpet
                streg.strokeWidth = dp(2f)
                cv.drawCircle(lx, ry, dp(9f), streg)
            }
        }

        // ── knuderne ──
        for (k in 0..n) {
            val ky = knudeY[k]
            val førBen = if (k > 0) r.ben[k - 1] else null
            val efterBen = if (k < n) r.ben[k] else null
            val farve = linjeFarve(efterBen ?: førBen!!)
            val passeret = x.følger && (k < i || (k == i && x.fase != Fase.VENTER) || x.fase == Fase.SLUT)
            fyld.color = if (passeret) farve else c.flade
            cv.drawCircle(lx, ky, dp(7f), fyld)
            streg.color = farve; streg.strokeWidth = dp(3f)
            cv.drawCircle(lx, ky, dp(7f), streg)

            val stednavn = navn(efterBen?.fra ?: førBen!!.til)
            tekst.typeface = medium; tekst.textSize = sp(15f); tekst.color = c.blæk
            if (k == 0 || k == n) {
                cv.drawText(stednavn, tx, ky + sp(5f), tekst)
                tidHøjre(cv, if (k == 0) efterBen!! else førBen!!, afgang = k == 0, højre, ky + sp(5f))
            } else {
                // Skift: navn, tider og dommen under
                cv.drawText(stednavn, tx, ky - dp(4f), tekst)
                tekstHøjreSkift(cv, førBen!!, efterBen!!, højre, ky - dp(4f))
                val vent = r.vent(k - 1)
                val krav = r.krav[k - 1]
                val overstået = x.følger && (i > k || (i == k && x.fase == Fase.KØRER))
                val (dom, df) = when {
                    overstået -> "overstået" to c.dæmpet
                    vent < krav -> "for kort" to c.aflyst
                    vent < krav + (if (krav == 0) 1 else 3) -> "lige akkurat" to c.stram
                    else -> "holder" to c.god
                }
                val gå = if (førBen.til != efterBen.fra) "gå til stationen · " else if (krav == 0) "samme perron · " else ""
                tekst.typeface = normal(); tekst.textSize = sp(12.5f); tekst.color = c.dæmpet
                val før = "${gå}skift $vent min · "
                val wFør = tekst.measureText(før)
                cv.drawText(før, tx, ky + dp(16f), tekst)
                tekst.typeface = medium; tekst.color = df
                cv.drawText(dom, tx + wFør, ky + dp(16f), tekst)
            }
        }

        // ── din prik ──
        if (x.følger) when (x.fase) {
            Fase.KØRER -> { val (y0, y1) = stykke[i]; prik(cv, lx, (y0 + (y1 - y0) * vistAndel).toFloat()) }
            Fase.SKIFTER -> prik(cv, lx, knudeY[i])
            Fase.SLUT -> prik(cv, lx, knudeY[n])
            Fase.VENTER -> if (vedStart) prik(cv, lx, knudeY[0])
        }
    }

    private val normalSkrift: Typeface = Typeface.create("sans-serif", Typeface.NORMAL)
    private fun normal(): Typeface = normalSkrift

    /** Din prik — med en rolig puls, så den ses som levende */
    private fun prik(cv: Canvas, x: Float, y: Float) {
        val f = ((nu % 2000L) / 2000f)
        fyld.color = (c.blæk and 0x00FFFFFF) or (((1f - f) * 70).toInt() shl 24)
        cv.drawCircle(x, y, dp(9f) + dp(9f) * f, fyld)
        fyld.color = c.flade
        cv.drawCircle(x, y, dp(10f), fyld)
        fyld.color = c.blæk
        cv.drawCircle(x, y, dp(7f), fyld)
    }

    private fun mærke(cv: Canvas, b: Ben, x: Float, cy: Float): Float {
        tekst.typeface = smal; tekst.textSize = sp(12.5f)
        val w = maxOf(dp(34f), tekst.measureText(b.linje) + dp(12f))
        val h = dp(20f)
        fyld.color = linjeFarve(b)
        if (b.aflyst) fyld.alpha = 110
        cv.drawRoundRect(RectF(x, cy - h / 2, x + w, cy + h / 2), dp(3f), dp(3f), fyld)
        fyld.alpha = 255
        tekst.color = if (b.art == Art.BUS) 0xFF1A1A00.toInt() else 0xFFFFFFFF.toInt()
        cv.drawText(b.linje, x + (w - tekst.measureText(b.linje)) / 2, cy + sp(4.5f), tekst)
        return w
    }

    /** Tid ude til højre med forsinkelse i farve. Skøn står i parentes. */
    private fun tidHøjre(cv: Canvas, b: Ben, afgang: Boolean, højre: Float, y: Float) {
        val tid = ur(if (afgang) b.afgang else b.ankomst)
        val fs = if (afgang) b.forsinkelse else b.ankForsinkelse
        val ekstra = if (fs >= 1) (if (!afgang && b.skønnet) " (+$fs)" else " +$fs") else ""
        tekst.typeface = mono; tekst.textSize = sp(13.5f)
        val wE = if (ekstra.isNotEmpty()) run { tekst.typeface = monoFed; tekst.measureText(ekstra) } else 0f
        tekst.typeface = mono
        val wT = tekst.measureText(tid)
        tekst.color = c.blæk
        cv.drawText(tid, højre - wE - wT, y, tekst)
        if (ekstra.isNotEmpty()) {
            tekst.typeface = monoFed; tekst.color = c.forsinket
            cv.drawText(ekstra, højre - wE, y, tekst)
        }
    }

    private fun tekstHøjreSkift(cv: Canvas, før: Ben, efter: Ben, højre: Float, y: Float) {
        tekst.typeface = mono; tekst.textSize = sp(13f); tekst.color = c.dæmpet
        val t = "${ur(før.ankomst)} → ${ur(efter.afgang)}"
        val ekstra = if (efter.forsinkelse >= 1) " +${efter.forsinkelse}" else ""
        tekst.typeface = monoFed
        val wE = if (ekstra.isNotEmpty()) tekst.measureText(ekstra) else 0f
        tekst.typeface = mono
        cv.drawText(t, højre - wE - tekst.measureText(t), y, tekst)
        if (ekstra.isNotEmpty()) {
            tekst.typeface = monoFed; tekst.color = c.forsinket
            cv.drawText(ekstra, højre - wE, y, tekst)
        }
    }
}
