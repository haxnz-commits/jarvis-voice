package app.jarvis.voice

import android.app.Activity
import android.app.AlertDialog
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.Toast
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

private const val LATEST = "https://api.github.com/repos/haxnz-commits/jarvis-voice/releases/latest"

/** Build number from a release tag like "v1.0.7" (CI tags releases with the run number). */
fun buildNumberOf(tag: String): Int? = Regex("""^v?\d+\.\d+\.(\d+)$""").find(tag.trim())?.groupValues?.get(1)?.toIntOrNull()

/** Checks GitHub releases on launch and installs a newer signed APK through Android's package installer. */
class Updater(private val activity: Activity) {
    private val main = Handler(Looper.getMainLooper())
    private var pendingApk: String? = null

    fun check() = thread {
        try {
            val c = URL(LATEST).openConnection() as HttpURLConnection
            c.setRequestProperty("Accept", "application/vnd.github+json")
            c.connectTimeout = 10_000
            c.readTimeout = 10_000
            val release = JSONObject(c.inputStream.bufferedReader().readText())
            val latest = buildNumberOf(release.getString("tag_name")) ?: return@thread
            val assets = release.getJSONArray("assets")
            val apk = (0 until assets.length()).map { assets.getJSONObject(it) }
                .firstOrNull { it.getString("name").endsWith(".apk") }
                ?.getString("browser_download_url") ?: return@thread
            if (latest > installedBuild()) main.post { offer(latest, apk) }
        } catch (e: Exception) {
            // No network or GitHub hiccup: try again next launch
        }
    }

    /** Call from onResume: finishes an update that was waiting for the "install unknown apps" permission. */
    fun resume() {
        val apk = pendingApk ?: return
        if (activity.packageManager.canRequestPackageInstalls()) {
            pendingApk = null
            install(apk)
        }
    }

    private fun installedBuild(): Long {
        val info = activity.packageManager.getPackageInfo(activity.packageName, 0)
        return if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else @Suppress("DEPRECATION") info.versionCode.toLong()
    }

    private fun offer(build: Int, apk: String) {
        if (activity.isFinishing) return
        AlertDialog.Builder(activity)
            .setTitle("Update available")
            .setMessage("Jarvis 1.0.$build is available. Update now?")
            .setPositiveButton("Update") { _, _ -> install(apk) }
            .setNegativeButton("Later", null)
            .show()
    }

    private fun install(apk: String) {
        if (!activity.packageManager.canRequestPackageInstalls()) {
            pendingApk = apk
            AlertDialog.Builder(activity)
                .setTitle("One-time permission")
                .setMessage("Android needs you to allow Jarvis to install updates. Turn on \"Allow from this source\", then come back.")
                .setPositiveButton("Open settings") { _, _ ->
                    activity.startActivity(
                        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${activity.packageName}")),
                    )
                }
                .setNegativeButton("Cancel") { _, _ -> pendingApk = null }
                .show()
            return
        }
        Toast.makeText(activity, "Downloading update…", Toast.LENGTH_SHORT).show()
        thread {
            try {
                val installer = activity.packageManager.packageInstaller
                val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
                val id = installer.createSession(params)
                installer.openSession(id).use { session ->
                    session.openWrite("jarvis.apk", 0, -1).use { out ->
                        URL(apk).openStream().use { it.copyTo(out) }
                        session.fsync(out)
                    }
                    val done = PendingIntent.getBroadcast(
                        activity, id, Intent(activity, UpdateReceiver::class.java),
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
                    )
                    session.commit(done.intentSender)
                }
            } catch (e: Exception) {
                main.post { Toast.makeText(activity, "Update failed: ${e.message}", Toast.LENGTH_LONG).show() }
            }
        }
    }
}

/** Receives the package installer's result and shows Android's "install update?" screen. */
class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
                context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            PackageInstaller.STATUS_SUCCESS -> {}
            else -> Toast.makeText(
                context,
                "Update failed: ${intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)}",
                Toast.LENGTH_LONG,
            ).show()
        }
    }
}
