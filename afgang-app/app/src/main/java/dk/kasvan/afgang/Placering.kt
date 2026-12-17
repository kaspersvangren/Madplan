package dk.kasvan.afgang

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.Looper

/**
 * Telefonens position — fra GPS, net og (hvor det findes) Androids samlede kilde.
 * Flere kan bede om positionen på én gang (skærmen og turen); den hurtigste takt vinder,
 * og når ingen beder om den, slukkes det hele.
 */
object Placering {
    private var lm: LocationManager? = null
    private val behov = HashMap<String, Long>()
    private var aktiv = 0L
    private var sidst: Location? = null

    fun harLov(ctx: Context): Boolean =
        ctx.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            ctx.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    private val lytter = object : LocationListener {
        override fun onLocationChanged(l: Location) = ny(l)
        override fun onProviderEnabled(provider: String) {}
        override fun onProviderDisabled(provider: String) {}
        @Deprecated("Krævet af ældre Android")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
    }

    private fun ny(l: Location) {
        val før = sidst
        // En ny, men meget mindre præcis måling lige efter en god, springes over
        if (før != null && l.time - før.time < 20_000 && l.accuracy > før.accuracy * 3 && l.accuracy > 100) return
        sidst = l
        Motor.position(Pos(l.latitude, l.longitude, l.accuracy, if (l.hasSpeed()) l.speed else null, System.currentTimeMillis()))
    }

    @Synchronized
    fun kræv(ctx: Context, hvem: String, intervalMs: Long) {
        behov[hvem] = intervalMs
        opdater(ctx.applicationContext)
    }

    @Synchronized
    fun slip(ctx: Context, hvem: String) {
        behov.remove(hvem)
        opdater(ctx.applicationContext)
    }

    @SuppressLint("MissingPermission")
    private fun opdater(ctx: Context) {
        val m = lm ?: (ctx.getSystemService(Context.LOCATION_SERVICE) as LocationManager).also { lm = it }
        val ønsket = behov.values.minOrNull() ?: 0L
        if (ønsket == aktiv) return
        try { m.removeUpdates(lytter) } catch (e: Exception) {}
        aktiv = 0L
        if (ønsket == 0L || !harLov(ctx)) return
        val kilder = ArrayList<String>()
        if (Build.VERSION.SDK_INT >= 31) kilder += LocationManager.FUSED_PROVIDER
        kilder += LocationManager.GPS_PROVIDER
        kilder += LocationManager.NETWORK_PROVIDER
        for (k in kilder) {
            try {
                if (k !in m.allProviders || !m.isProviderEnabled(k)) continue
                m.getLastKnownLocation(k)?.let { l -> if (System.currentTimeMillis() - l.time < 5 * 60000) ny(l) }
                m.requestLocationUpdates(k, ønsket, 0f, lytter, Looper.getMainLooper())
            } catch (e: Exception) {
                // en kilde der ikke vil, springes over
            }
        }
        aktiv = ønsket
    }
}
