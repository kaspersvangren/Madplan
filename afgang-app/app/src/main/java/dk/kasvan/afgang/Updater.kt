package dk.kasvan.afgang

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.os.SystemClock
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

/**
 * Tjekker GitHub for en nyere version og installerer den, når du beder om det — som i NFClibra.
 * Der sendes ingen data; app'en spørger kun "hvad er seneste version?". Android installerer kun
 * en opdatering med samme segl som den installerede app.
 */
object Updater {
    private const val REPO = "https://github.com/kaspersvangren/Madplan/releases"
    private const val VERSION_FILE = "$REPO/latest/download/afgang-version.json"
    private const val APK = "Afgang.apk"
    private const val CHECK_EVERY_MS = 30 * 60 * 1000L

    class Info(val name: String, val url: String, val notes: String)

    @Volatile var available: Info? = null
        private set
    /** -1 = intet i gang, 0..100 = henter */
    @Volatile var progress: Int = -1
        private set
    @Volatile var listener: (() -> Unit)? = null
    @Volatile private var lastCheck = 0L
    @Volatile private var checking = false

    fun currentCode(ctx: Context): Long {
        val p = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
        return if (Build.VERSION.SDK_INT >= 28) p.longVersionCode else @Suppress("DEPRECATION") p.versionCode.toLong()
    }

    fun currentName(ctx: Context): String =
        try { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "?" } catch (e: Exception) { "?" }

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
                val url = "$REPO/download/$tag/$APK"
                available = if (code > currentCode(app)) Info(name, url, (j.tekst("notes") ?: "").take(600)) else null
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

    /** Hent den nye version og bed Android installere den. Android spørger dig først. */
    fun downloadAndInstall(ctx: Context, info: Info) {
        if (progress >= 0) return
        val app = ctx.applicationContext
        progress = 0
        listener?.invoke()
        thread(isDaemon = true, name = "update-download") {
            val f = File(app.cacheDir, "update.apk")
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
                    f.outputStream().use { out ->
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
                install(app, f)
            } catch (e: Exception) {
                f.delete()
            } finally {
                progress = -1
                listener?.invoke()
            }
        }
    }

    private fun install(ctx: Context, f: File) {
        val pi = ctx.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(ctx.packageName)
        val id = pi.createSession(params)
        pi.openSession(id).use { s ->
            s.openWrite(APK, 0, f.length()).use { out ->
                f.inputStream().use { it.copyTo(out) }
                s.fsync(out)
            }
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            val p = PendingIntent.getBroadcast(ctx, id, Intent(ctx, UpdateReceiver::class.java), flags)
            s.commit(p.intentSender)
        }
    }

    fun cleanup(ctx: Context) {
        File(ctx.cacheDir, "update.apk").delete()
    }
}

/** Android melder tilbage om installationen. Første besked er "spørg brugeren". */
class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, Int.MIN_VALUE) == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            val confirm: Intent? = if (Build.VERSION.SDK_INT >= 33) {
                intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(Intent.EXTRA_INTENT)
            }
            confirm?.let {
                it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                ctx.startActivity(it)
            }
        }
    }
}
