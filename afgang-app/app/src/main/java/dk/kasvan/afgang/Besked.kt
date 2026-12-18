package dk.kasvan.afgang

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent

/**
 * Beskederne: én løbende for turen (stille, opdaterer sig selv) og korte varsler, der vibrerer,
 * når et køretøj bliver aflyst, eller du ikke når et skift.
 *
 * Den løbende besked beder om at blive vist som Android 16's live-besked. Telefoner, der ikke
 * kan det, viser den som en almindelig fast besked.
 */
object Besked {
    const val TUR_ID = 1
    private const val VARSEL_ID = 2
    private const val KANAL_TUR = "tur"
    private const val KANAL_VARSEL = "varsel"
    const val KANAL_APP = "app"

    fun kanaler(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(KANAL_TUR, "Din tur", NotificationManager.IMPORTANCE_LOW).apply {
            description = "Den løbende besked mens du er på vej"
            setShowBadge(false)
            enableVibration(false)
            setSound(null, null)
        })
        nm.createNotificationChannel(NotificationChannel(KANAL_VARSEL, "Aflysning og skift", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "Når dit køretøj bliver aflyst, eller du ikke når skiftet"
            enableVibration(true)
            vibrationPattern = longArrayOf(0, 350, 180, 350)
            setSound(null, null)
        })
        nm.createNotificationChannel(NotificationChannel(KANAL_APP, "Nye versioner", NotificationManager.IMPORTANCE_LOW).apply {
            description = "Når Afgang er opdateret, eller en ny version venter på et tryk"
            setSound(null, null)
        })
    }

    private fun åbn(ctx: Context): PendingIntent =
        PendingIntent.getActivity(ctx, 0, Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    private fun stop(ctx: Context): PendingIntent =
        PendingIntent.getService(ctx, 1, Intent(ctx, TurTjeneste::class.java).setAction(TurTjeneste.STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    private fun navn(id: String): String = Stops.find(id)?.kort ?: ""

    private fun benTekst(b: Ben): String {
        val f = if (b.forsinkelse >= 1) " +${b.forsinkelse}" else ""
        return "${b.linje} ${ur(b.afgang)}$f"
    }

    /** Den løbende besked for turen */
    fun tur(ctx: Context, b: Billede?): Notification {
        val n = Notification.Builder(ctx, KANAL_TUR)
            .setSmallIcon(R.drawable.ic_tog)
            .setContentIntent(åbn(ctx))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_NAVIGATION)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .addAction(Notification.Action.Builder(null, "Stop", stop(ctx)).build())
        val f = b?.følge
        if (f == null) {
            n.setContentTitle("Følger din tur").setContentText("Henter afgange …")
            return n.build()
        }
        val r = f.rejse
        val nu = System.currentTimeMillis()
        val målNavn = navn(r.ben.last().til)
        val fremme = "fremme $målNavn ${ur(r.ankomst)}" + if (f.senere >= 1) " (+${f.senere})" else ""
        var titel: String
        var tekst: String
        var mål: Long
        val i = f.indeks.coerceIn(0, r.ben.size - 1)
        val ben = r.ben[i]
        when (f.fase) {
            Fase.VENTER -> {
                val gå = ben.afgang - b.gåtidFor(r.rute) * 60000L
                val påStop = Geo.påStop(b.pos, ben.fra, nu)
                mål = if (gå > nu && !påStop) gå else ben.afgang
                titel = when {
                    påStop -> "${benTekst(ben)} fra ${navn(ben.fra)} · du er der"
                    gå > nu -> "Gå senest ${ur(gå)} · ${benTekst(ben)} fra ${navn(ben.fra)}"
                    else -> "Gå nu · ${benTekst(ben)} fra ${navn(ben.fra)}"
                }
                tekst = videreTekst(r, 0) + " · " + fremme
            }
            Fase.KØRER -> {
                mål = ben.ankomst
                val ankF = if (ben.ankForsinkelse >= 1) (if (ben.skønnet) " (+${ben.ankForsinkelse})" else " +${ben.ankForsinkelse}") else ""
                titel = "${ben.linje} mod ${navn(ben.til)} · fremme ${ur(ben.ankomst)}$ankF"
                tekst = if (i < r.ben.size - 1) videreTekst(r, i) + " · " + fremme else fremme
                if (f.alternativ != null && i < r.ben.size - 1) {
                    val næste = r.ben[i + 1]
                    val alt = f.alternativ.first()
                    tekst = "Når ikke ${benTekst(næste)} · næste ${benTekst(alt)}, fremme ${ur(f.alternativ.last().ankomst)}"
                }
            }
            else -> {
                mål = ben.afgang
                titel = "Skift i ${navn(ben.fra)} · ${benTekst(ben)}"
                tekst = fremme
            }
        }
        n.setContentTitle(titel)
            .setContentText(tekst)
            .setStyle(Notification.BigTextStyle().bigText(tekst))
            .setSubText(fremme)
            .setShowWhen(true)
            .setWhen(mål)
            .setUsesChronometer(mål > nu)
        if (mål > nu) n.setChronometerCountDown(true)
        // Android 16: bed om at blive vist som live-besked med ankomsten i statuslinjen
        n.extras.putBoolean("android.requestPromotedOngoing", true)
        n.extras.putString("android.shortCriticalText", ur(r.ankomst))
        return n.build()
    }

    private fun videreTekst(r: Rejse, i: Int): String {
        if (i >= r.ben.size - 1) return ""
        val nu = r.ben[i]
        val næste = r.ben[i + 1]
        val vent = minutter(nu.ankomst, næste.afgang)
        return "${navn(nu.til)} ${ur(nu.ankomst)} › ${benTekst(næste)} ($vent min)"
    }

    /** Varslet der vibrerer */
    fun varsel(ctx: Context, h: Hændelse) {
        val (titel, tekst) = when (h) {
            is Hændelse.Aflyst -> {
                val e = h.erstatning
                "${h.ben.linje} ${ur(h.ben.afgang)} fra ${navn(h.ben.fra)} er aflyst" to
                    (if (e != null) "Tag ${benTekst(e)}" + (h.nyAnkomst?.let { " — fremme ${ur(it)}" } ?: "")
                     else "Ingen anden afgang fundet lige nu")
            }
            is Hændelse.MistetSkift -> {
                val a = h.alternativ
                "Du når ikke ${benTekst(h.ben)} (${h.vent} min, du skal bruge ${h.krav})" to
                    (if (a != null) "Næste: ${benTekst(a.first())} — fremme ${ur(a.last().ankomst)}"
                     else "Ingen anden forbindelse fundet lige nu")
            }
        }
        val n = Notification.Builder(ctx, KANAL_VARSEL)
            .setSmallIcon(R.drawable.ic_tog)
            .setContentTitle(titel)
            .setContentText(tekst)
            .setStyle(Notification.BigTextStyle().bigText(tekst))
            .setContentIntent(åbn(ctx))
            .setAutoCancel(true)
            .setCategory(Notification.CATEGORY_NAVIGATION)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setTimeoutAfter(15 * 60000L)
            .build()
        try { ctx.getSystemService(NotificationManager::class.java).notify(VARSEL_ID, n) } catch (e: SecurityException) {}
    }
}
