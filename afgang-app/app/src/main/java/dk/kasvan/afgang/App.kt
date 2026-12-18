package dk.kasvan.afgang

import android.app.Application
import android.content.Intent

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Besked.kanaler(this)
        Updater.cleanup(this)
        Motor.vedFølge = { aktiv ->
            val i = Intent(this, TurTjeneste::class.java)
            if (aktiv) {
                if (Placering.harLov(this)) {
                    try { startForegroundService(i) } catch (e: Exception) { /* fx startet fra baggrunden */ }
                }
            } else {
                try { stopService(i) } catch (e: Exception) {}
                // Turen er slut: et godt tidspunkt at tjekke og installere en ny version
                Updater.check(this, force = true)
                Updater.installérHvisMuligt(this, vent = 5000L)
            }
        }
        Motor.start()
    }
}
