package dk.kasvan.afgang

import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator

/**
 * Holder turen i live, når telefonen ligger i lommen: positionen hentes, motoren kører,
 * og den løbende besked opdateres. Den stopper selv, når turen er slut.
 */
class TurTjeneste : Service() {
    companion object {
        const val STOP = "dk.kasvan.afgang.STOP"
    }

    private val handler = Handler(Looper.getMainLooper())
    private var startet = false
    private var startTid = 0L
    private var harSetTur = false

    private val lytter: (Billede) -> Unit = { b -> handler.post { vis(b) } }
    private val hLytter: (Hændelse) -> Unit = { h -> handler.post { Besked.varsel(this, h); vibrer() } }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) {
            Motor.stopFølg()
            slut()
            return START_NOT_STICKY
        }
        try {
            val n = Besked.tur(this, Motor.billede)
            if (Build.VERSION.SDK_INT >= 29) startForeground(Besked.TUR_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
            else startForeground(Besked.TUR_ID, n)
        } catch (e: Exception) {
            // Uden lov til position kan turen ikke følges i baggrunden
            stopSelf()
            return START_NOT_STICKY
        }
        if (!startet) {
            startet = true
            startTid = SystemClock.elapsedRealtime()
            Motor.lyt(lytter)
            Motor.lytHændelser(hLytter)
            Placering.kræv(this, "tur", 5000L)
        }
        return START_NOT_STICKY
    }

    private fun vis(b: Billede) {
        if (b.følge != null) {
            harSetTur = true
            try { getSystemService(NotificationManager::class.java).notify(Besked.TUR_ID, Besked.tur(this, b)) } catch (e: Exception) {}
        } else if (harSetTur || SystemClock.elapsedRealtime() - startTid > 20_000) {
            slut()
        }
    }

    private fun slut() {
        if (Build.VERSION.SDK_INT >= 24) stopForeground(STOP_FOREGROUND_REMOVE) else @Suppress("DEPRECATION") stopForeground(true)
        stopSelf()
    }

    private fun vibrer() {
        try {
            val v = getSystemService(Vibrator::class.java) ?: return
            v.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 350, 180, 350), -1))
        } catch (e: Exception) {}
    }

    override fun onDestroy() {
        Motor.glem(lytter)
        Motor.glemHændelser(hLytter)
        Placering.slip(this, "tur")
        super.onDestroy()
    }
}
