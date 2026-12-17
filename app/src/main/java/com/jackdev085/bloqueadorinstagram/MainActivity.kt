package com.jackdev085.bloqueadorinstagram

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import android.widget.Button
import android.widget.Switch
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * Tela principal: onboarding e configuração.
 * Mostra se o serviço de acessibilidade e a permissão de sobreposição estão
 * ativos, leva para as telas do sistema para ativar cada um, tem a chave
 * para ligar/desligar o bloqueio e mostra o tempo da sessão atual.
 * Tem também o botão "Buscar atualizações", que consulta a última release
 * no GitHub e, se houver versão nova com APK, baixa e abre o instalador.
 * A internet só é usada nesse botão.
 */
class MainActivity : AppCompatActivity() {

    companion object {
        private const val RELEASES_LATEST_URL =
            "https://api.github.com/repos/JackDev085/bloqueador-instagram/releases/latest"
        private const val CONNECT_TIMEOUT_MILLIS = 10_000
        private const val READ_TIMEOUT_MILLIS = 15_000
        private const val DOWNLOAD_TIMEOUT_MILLIS = 30_000
    }

    private lateinit var prefs: SharedPreferences
    private lateinit var statusServiceText: TextView
    private lateinit var statusOverlayText: TextView
    private lateinit var sessionTimeText: TextView
    private lateinit var blockingSwitch: Switch
    private lateinit var updateStatusText: TextView
    private lateinit var checkUpdateButton: Button

    private val handler = Handler(Looper.getMainLooper())
    private val refreshTick = object : Runnable {
        override fun run() {
            updateSessionTime()
            handler.postDelayed(this, 1000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        prefs = getSharedPreferences(
            ReelsBlockerService.PREFS_NAME,
            Context.MODE_PRIVATE
        )

        statusServiceText = findViewById(R.id.status_service)
        statusOverlayText = findViewById(R.id.status_overlay)
        sessionTimeText = findViewById(R.id.session_time)
        blockingSwitch = findViewById(R.id.blocking_switch)
        updateStatusText = findViewById(R.id.update_status)
        checkUpdateButton = findViewById(R.id.btn_check_update)

        // Versão instalada, para saber pela tela qual build está no aparelho.
        findViewById<TextView>(R.id.app_version).text =
            getString(R.string.app_version, installedVersionName())

        blockingSwitch.isChecked = prefs.getBoolean(ReelsBlockerService.KEY_ENABLED, true)
        blockingSwitch.setOnCheckedChangeListener { _, isChecked ->
            prefs.edit().putBoolean(ReelsBlockerService.KEY_ENABLED, isChecked).apply()
        }

        findViewById<Button>(R.id.btn_accessibility).setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        findViewById<Button>(R.id.btn_overlay).setOnClickListener {
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            startActivity(intent)
        }

        checkUpdateButton.setOnClickListener {
            checkForUpdates()
        }
    }

    override fun onResume() {
        super.onResume()
        updateStatus()
        handler.removeCallbacks(refreshTick)
        handler.post(refreshTick)
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(refreshTick)
    }

    private fun updateStatus() {
        statusServiceText.text = if (isAccessibilityServiceEnabled()) {
            getString(R.string.status_service_on)
        } else {
            getString(R.string.status_service_off)
        }
        statusOverlayText.text = if (Settings.canDrawOverlays(this)) {
            getString(R.string.status_overlay_on)
        } else {
            getString(R.string.status_overlay_off)
        }
    }

    private fun updateSessionTime() {
        val start = ReelsBlockerService.sessionStartMillis
        sessionTimeText.text = if (ReelsBlockerService.isInstagramForeground && start > 0) {
            ReelsBlockerService.formatElapsed(System.currentTimeMillis() - start)
        } else {
            getString(R.string.session_time_empty)
        }
    }

    private fun isAccessibilityServiceEnabled(): Boolean {
        val manager = getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager
        val enabled = manager.getEnabledAccessibilityServiceList(
            AccessibilityServiceInfo.FEEDBACK_GENERIC
        )
        return enabled.any {
            it.resolveInfo.serviceInfo.packageName == packageName &&
                it.resolveInfo.serviceInfo.name == ReelsBlockerService::class.java.name
        }
    }

    // ---------- buscar atualizações (GitHub Releases) ----------

    private sealed class UpdateCheckResult {
        /** O repositório ainda não tem nenhuma release publicada (HTTP 404). */
        data object NoRelease : UpdateCheckResult()
        /** A versão instalada já é a mais recente (ou mais nova). */
        data class UpToDate(val latest: String) : UpdateCheckResult()
        /** Há versão nova com APK para baixar. */
        data class Available(val latest: String, val apkUrl: String) : UpdateCheckResult()
        /** Há versão nova, mas a release não traz APK. */
        data class NoApk(val latest: String) : UpdateCheckResult()
        /** Erro de rede ou resposta inesperada. */
        data object Error : UpdateCheckResult()
    }

    private fun checkForUpdates() {
        checkUpdateButton.isEnabled = false
        updateStatusText.text = getString(R.string.update_checking)
        Thread {
            val result = try {
                fetchLatestRelease()
            } catch (_: Exception) {
                UpdateCheckResult.Error
            }
            runOnUiThread { handleReleaseResult(result) }
        }.start()
    }

    /**
     * Consulta a última release no GitHub e compara a versão da tag
     * (ex.: "v0.1.2") com a versão instalada. A API de releases não
     * expõe o versionCode, por isso a comparação é pelo versionName.
     */
    private fun fetchLatestRelease(): UpdateCheckResult {
        val connection = (URL(RELEASES_LATEST_URL).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = CONNECT_TIMEOUT_MILLIS
            readTimeout = READ_TIMEOUT_MILLIS
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", "Bloqueador-Instagram")
        }
        try {
            when (connection.responseCode) {
                HttpURLConnection.HTTP_NOT_FOUND -> return UpdateCheckResult.NoRelease
                HttpURLConnection.HTTP_OK -> { /* segue para o corpo */ }
                else -> return UpdateCheckResult.Error
            }
            val body = connection.inputStream.bufferedReader().use { it.readText() }
            val json = JSONObject(body)
            val tag = json.optString("tag_name", "").trim().removePrefix("v")
            if (tag.isEmpty()) return UpdateCheckResult.NoRelease
            val installed = installedVersionName()
            if (!isNewerVersion(tag, installed)) {
                return UpdateCheckResult.UpToDate(tag)
            }
            val apkUrl = findApkAssetUrl(json) ?: return UpdateCheckResult.NoApk(tag)
            return UpdateCheckResult.Available(tag, apkUrl)
        } finally {
            connection.disconnect()
        }
    }

    /** URL do asset "app-debug.apk" da release (ou de qualquer .apk). */
    private fun findApkAssetUrl(release: JSONObject): String? {
        val assets = release.optJSONArray("assets") ?: return null
        var fallback: String? = null
        for (i in 0 until assets.length()) {
            val asset = assets.optJSONObject(i) ?: continue
            val name = asset.optString("name", "")
            val url = asset.optString("browser_download_url", "")
            if (name.isEmpty() || url.isEmpty()) continue
            if (name == "app-debug.apk") return url
            if (name.endsWith(".apk", ignoreCase = true) && fallback == null) {
                fallback = url
            }
        }
        return fallback
    }

    private fun handleReleaseResult(result: UpdateCheckResult) {
        when (result) {
            UpdateCheckResult.NoRelease -> {
                updateStatusText.text = getString(R.string.update_no_release)
                checkUpdateButton.isEnabled = true
            }
            is UpdateCheckResult.UpToDate -> {
                updateStatusText.text = getString(R.string.update_up_to_date, result.latest)
                checkUpdateButton.isEnabled = true
            }
            is UpdateCheckResult.NoApk -> {
                updateStatusText.text = getString(R.string.update_no_apk, result.latest)
                checkUpdateButton.isEnabled = true
            }
            UpdateCheckResult.Error -> {
                updateStatusText.text = getString(R.string.update_error)
                checkUpdateButton.isEnabled = true
            }
            is UpdateCheckResult.Available -> {
                updateStatusText.text = getString(R.string.update_available, result.latest)
                downloadAndInstall(result.apkUrl)
            }
        }
    }

    private fun downloadAndInstall(apkUrl: String) {
        Thread {
            try {
                val dir = File(cacheDir, "updates").apply { mkdirs() }
                val file = File(dir, "app-update.apk")
                val connection = (URL(apkUrl).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = CONNECT_TIMEOUT_MILLIS
                    readTimeout = DOWNLOAD_TIMEOUT_MILLIS
                    setRequestProperty("User-Agent", "Bloqueador-Instagram")
                    instanceFollowRedirects = true
                }
                try {
                    if (connection.responseCode != HttpURLConnection.HTTP_OK) {
                        throw IOException("http-${connection.responseCode}")
                    }
                    connection.inputStream.use { input ->
                        FileOutputStream(file).use { output -> input.copyTo(output) }
                    }
                } finally {
                    connection.disconnect()
                }
                runOnUiThread {
                    updateStatusText.text = getString(R.string.update_installing)
                    installApk(file)
                    checkUpdateButton.isEnabled = true
                }
            } catch (_: Exception) {
                runOnUiThread {
                    updateStatusText.text = getString(R.string.update_error)
                    checkUpdateButton.isEnabled = true
                }
            }
        }.start()
    }

    /**
     * Abre o instalador do Android com o APK baixado. Na primeira vez o
     * sistema pede para permitir "Instalar apps desconhecidos" para este
     * app — não existe instalação silenciosa fora da Play Store.
     */
    private fun installApk(file: File) {
        try {
            val uri: Uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(intent)
        } catch (_: Exception) {
            updateStatusText.text = getString(R.string.update_error)
        }
    }

    private fun installedVersionName(): String {
        val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            packageManager.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            packageManager.getPackageInfo(packageName, 0)
        }
        return info.versionName ?: "0.0.0"
    }

    /** Compara versões "X.Y.Z" numericamente, parte por parte. */
    private fun isNewerVersion(remote: String, current: String): Boolean {
        val r = remote.split(".").map { it.toIntOrNull() ?: 0 }
        val c = current.split(".").map { it.toIntOrNull() ?: 0 }
        val n = maxOf(r.size, c.size)
        for (i in 0 until n) {
            val rv = r.getOrElse(i) { 0 }
            val cv = c.getOrElse(i) { 0 }
            if (rv != cv) return rv > cv
        }
        return false
    }
}
