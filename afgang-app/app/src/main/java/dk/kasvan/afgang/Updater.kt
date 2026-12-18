package dk.kasvan.afgang

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

/**
 * Opdatering af sig selv.
 *
 *  - Tjekker GitHub, når appen åbnes, og når en tur slutter.
 *  - Henter en ny version i baggrunden af sig selv (under 1 MB).
 *  - Installerer den, når du IKKE har appen fremme og IKKE er på tur — en installation
 *    genstarter appen og ville stoppe turen.
 *  - Beder Android om at installere uden at spørge. Det må en app, der opdaterer sig selv,
 *    fra Android 12. Spørger Android alligevel (fx første gang, hvor du skal tillade
 *    installation fra Afgang), kommer der en besked med ét tryk.
 *  - Siger til bagefter og viser én gang, hvad der er nyt.
 *
 * Der sendes ingen data; appen spørger kun "hvad er seneste version?".
 */
object Updater {
    private const val REPO = "https://github.com/kaspersvangren/Madplan/releases"
    private const val VERSION_FILE = "$REPO/latest/download/afgang-version.json"
    private const val APK = "Afgang.apk"
    private const val CHECK_EVERY_MS = 30 * 60 * 1000L
    private const val PREFS = "opdatering"
    const val KLAR_ID = 3
    const val OPDATERET_ID = 4

    class Info(val name: String, val code: Long, val url: String, val notes: String)

    @Volatile var available: Info? = null
        private set
    /** Hentet og klar til at blive installeret */
    @Volatile var klar: Info? = null
        private set
    /** -1 = intet i gang, 0..100 = henter */
    @Volatile var progress: Int = -1
        private set
    @Volatile var listener: (() -> Unit)? = null
    @Volatile private var lastCheck = 0L
    @Volatile private var checking = false
    private val main = Handler(Looper.getMainLooper())

    fun currentCode(ctx: Context): Long {
        val p = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
        return if (Build.VERSION.SDK_INT >= 28) p.longVersionCode else @Suppress("DEPRECATION") p.versionCode.toLong()
    }

    fun currentName(ctx: Context): String =
        try { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "?" } catch (e: Exception) { "?" }

    private fun fil(ctx: Context, code: Long) = File(ctx.cacheDir, "afgang-$code.apk")

    fun check(ctx: Context, force: Boolean = false) {
        val now = SystemClock.elapsedRealtime()
        if (checking) return
        if (!force && lastCheck != 0L && now - lastCheck < CHECK_EVERY_MS) return
        lastCheck = now
        checking = true
        val app = ctx.applicationContext
        thread(isDaemon = true, name = "update-check") {
            try {
                val j = Json.læs(get(VERSION_FILE)).obj() ?: throw IOException("ugyldig versionsfil")
                val tag = j.tekst("tag") ?: throw IOException("intet tag")
                val name = j.tekst("name") ?: tag
                val code = j.tekst("code")?.toLongOrNull() ?: throw IOException("intet nummer")
                if (!Regex("""^rejse-v\d+\.\d+\.\d+$""").matches(tag)) throw IOException("ukendt tag $tag")
                val info = Info(name, code, "$REPO/download/$tag/$APK", (j.tekst("notes") ?: "").take(600))
                available = if (code > currentCode(app)) info else null
                if (available != null) hent(app, info)
            } catch (e: Exception) {
                // Intet net eller ingen udgivelse endnu — prøv igen senere
            } finally {
                checking = false
            }
            listener?.invoke()
        }
    }

    private fun get(url: String): String {
        val c = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000
            readTimeout = 10_000
            useCaches = false
            setRequestProperty("User-Agent", "Afgang")
        }
        if (c.responseCode != 200) throw IOException("GitHub svarede ${c.responseCode}")
        return c.inputStream.bufferedReader().use { it.readText() }
    }

    /** Henter i baggrunden. Kaldes på en baggrundstråd. */
    private fun hent(app: Context, info: Info) {
        val f = fil(app, info.code)
        if (f.exists() && f.length() > 100_000) { blevKlar(app, info); return }
        progress = 0
        listener?.invoke()
        val tmp = File(app.cacheDir, "afgang-${info.code}.part")
        try {
            val c = (URL(info.url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000
                readTimeout = 30_000
                setRequestProperty("User-Agent", "Afgang")
            }
            if (c.responseCode != 200) throw IOException("GitHub svarede ${c.responseCode}")
            val total = c.contentLengthLong
            var done = 0L
            c.inputStream.use { inp ->
                tmp.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = inp.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        if (total > 0) {
                            val p = (done * 100 / total).toInt().coerceIn(0, 99)
                            if (p != progress) { progress = p; listener?.invoke() }
                        }
                    }
                }
            }
            if (!tmp.renameTo(f)) throw IOException("kunne ikke gemme")
            blevKlar(app, info)
        } catch (e: Exception) {
            tmp.delete()
        } finally {
            progress = -1
            listener?.invoke()
        }
    }

    private fun blevKlar(app: Context, info: Info) {
        klar = info
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("navn_${info.code}", info.name)
            .putString("nyt_${info.code}", info.notes)
            .apply()
        // Er appen allerede lukket (fx tjek efter en tur), installeres med det samme
        main.post { installérHvisMuligt(app) }
    }

    /**
     * Installér den hentede version, hvis det er et godt tidspunkt: ikke på tur og ikke med appen
     * fremme. Kaldes når appen lukkes, når en tur slutter, og når en version er hentet.
     * Ventes et par sekunder, så motoren har nået at registrere at skærmen er lukket.
     */
    fun installérHvisMuligt(ctx: Context, vent: Long = 0L) {
        val app = ctx.applicationContext
        main.postDelayed({
            val info = klar ?: return@postDelayed
            if (Motor.følgerNu || Motor.skærmFremme) return@postDelayed
            thread(isDaemon = true, name = "update-install") {
                try { installér(app, info, stille = true) } catch (e: Exception) {}
            }
        }, vent)
    }

    /** Du trykkede selv på "opdater": installér nu (Android spørger måske først) */
    fun installérNu(ctx: Context) {
        val app = ctx.applicationContext
        val info = klar ?: available ?: return
        thread(isDaemon = true, name = "update-install") {
            try {
                if (!fil(app, info.code).exists()) hent(app, info)
                installér(app, info, stille = false)
            } catch (e: Exception) {}
        }
    }

    private fun installér(ctx: Context, info: Info, stille: Boolean) {
        val f = fil(ctx, info.code)
        if (!f.exists()) return
        val pi = ctx.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(ctx.packageName)
        if (Build.VERSION.SDK_INT >= 31) {
            params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = pi.createSession(params)
        pi.openSession(id).use { s ->
            s.openWrite(APK, 0, f.length()).use { out ->
                f.inputStream().use { it.copyTo(out) }
                s.fsync(out)
            }
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            val i = Intent(ctx, UpdateReceiver::class.java).putExtra("stille", stille).putExtra("navn", info.name)
            val p = PendingIntent.getBroadcast(ctx, id, i, flags)
            s.commit(p.intentSender)
        }
    }

    /** Ryd gamle filer og find en allerede hentet version */
    fun cleanup(ctx: Context) {
        val nu = try { currentCode(ctx) } catch (e: Exception) { 0L }
        ctx.cacheDir.listFiles()?.forEach { f ->
            val code = Regex("""afgang-(\d+)\.(apk|part)""").matchEntire(f.name)?.groupValues?.get(1)?.toLongOrNull()
            if (f.name == "update.apk" || (code != null && code <= nu) || f.name.endsWith(".part")) f.delete()
        }
    }

    /** "Nyt i denne version" — vises én gang efter en opdatering */
    fun nytAtVise(ctx: Context): Pair<String, String>? {
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val code = try { currentCode(ctx) } catch (e: Exception) { return null }
        if (!p.getBoolean("vis_$code", false)) return null
        val navn = p.getString("navn_$code", null) ?: currentName(ctx)
        val nyt = p.getString("nyt_$code", "") ?: ""
        return navn to nyt.replace(Regex("""\n*Byggenummer \d+\s*$"""), "").trim()
    }

    fun nytSet(ctx: Context) {
        val code = try { currentCode(ctx) } catch (e: Exception) { return }
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove("vis_$code").apply()
    }

    internal fun markérOpdateret(ctx: Context) {
        val code = try { currentCode(ctx) } catch (e: Exception) { return }
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("vis_$code", true).apply()
    }
}

/** Android melder tilbage om installationen */
class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, Int.MIN_VALUE)
        if (status != PackageInstaller.STATUS_PENDING_USER_ACTION) return
        val confirm: Intent = (if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(Intent.EXTRA_INTENT)
        }) ?: return
        confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Motor.skærmFremme && !intent.getBooleanExtra("stille", true)) {
            // Du trykkede selv på opdater: spørg med det samme
            try { ctx.startActivity(confirm); return } catch (e: Exception) {}
        }
        // Ellers en stille besked med ét tryk — ingen skærm der springer op af sig selv
        val navn = intent.getStringExtra("navn") ?: ""
        val pi = PendingIntent.getActivity(ctx, 7, confirm, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = Notification.Builder(ctx, Besked.KANAL_APP)
            .setSmallIcon(R.drawable.ic_tog)
            .setContentTitle("Afgang $navn er klar")
            .setContentText("Tryk for at installere")
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()
        try { ctx.getSystemService(NotificationManager::class.java).notify(Updater.KLAR_ID, n) } catch (e: SecurityException) {}
    }
}

/** Android har lige skiftet appen ud med en ny version */
class OpdateretReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        Updater.markérOpdateret(ctx)
        val nm = ctx.getSystemService(NotificationManager::class.java)
        try { nm.cancel(Updater.KLAR_ID) } catch (e: Exception) {}
        val navn = Updater.currentName(ctx)
        val åbn = PendingIntent.getActivity(ctx, 8, Intent(ctx, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val nyt = Updater.nytAtVise(ctx)?.second ?: ""
        val n = Notification.Builder(ctx, Besked.KANAL_APP)
            .setSmallIcon(R.drawable.ic_tog)
            .setContentTitle("Afgang er opdateret til $navn")
            .setContentText(nyt.lineSequence().firstOrNull() ?: "")
            .setStyle(Notification.BigTextStyle().bigText(nyt))
            .setContentIntent(åbn)
            .setAutoCancel(true)
            .build()
        try { nm.notify(Updater.OPDATERET_ID, n) } catch (e: SecurityException) {}
    }
}
