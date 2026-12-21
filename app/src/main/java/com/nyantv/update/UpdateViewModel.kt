package com.nyantv.update

import android.app.Application
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.FileProvider
import androidx.core.content.edit
import androidx.core.content.pm.PackageInfoCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.nyantv.BuildConfig
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import okhttp3.OkHttpClient
import okhttp3.Request

internal enum class Stage { IDLE, CHECKING, AVAILABLE, DOWNLOADING, VERIFYING, READY, INSTALLING }

internal data class UpdateState(
    val automatic: Boolean,
    val stage: Stage = Stage.IDLE,
    val release: Release? = null,
    val progress: Int = 0,
    val message: String? = null,
    val notice: String? = null,
)

internal class UpdateViewModel(private val app: Application) : AndroidViewModel(app) {
    private val prefs = app.getSharedPreferences("updates", 0)
    private val file = File(app.cacheDir, "nyantv-update.apk")
    private val client = OkHttpClient.Builder()
        .followSslRedirects(false)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .callTimeout(15, TimeUnit.MINUTES)
        .build()
    private val stateFlow = MutableStateFlow(UpdateState(prefs.getBoolean("automatic", true)))
    val state = stateFlow.asStateFlow()
    private var download: Job? = null
    private var activeCall: okhttp3.Call? = null
    private var lastAttempt = prefs.getLong("lastAttempt", 0)

    init {
        // Also runs after Android replaces the app and terminates the old process.
        file.delete()
        val previous = prefs.getString("release", null)
        if (previous != null) runCatching { parseRelease(previous) }.getOrNull()?.let { release ->
            if (isNewer(release.version, BuildConfig.VERSION_NAME)) {
                stateFlow.update { it.copy(stage = Stage.AVAILABLE, release = release) }
            }
        }
    }

    fun automatic(enabled: Boolean) {
        prefs.edit { putBoolean("automatic", enabled) }
        stateFlow.update { it.copy(automatic = enabled, notice = null) }
    }

    fun dismissNotice() = stateFlow.update { it.copy(notice = null) }

    fun check(manual: Boolean) {
        val old = state.value
        if (old.stage !in listOf(Stage.IDLE, Stage.AVAILABLE)) return
        val now = System.currentTimeMillis()
        if (!manual && (!old.automatic || !checkDue(now, lastAttempt))) return
        lastAttempt = now
        prefs.edit { putLong("lastAttempt", now) }
        stateFlow.update { it.copy(stage = Stage.CHECKING, message = null, notice = null) }
        viewModelScope.launch {
            try {
                val (body, latest) = withContext(Dispatchers.IO) {
                    val request = Request.Builder().url(FEED).header("Accept", "application/vnd.github+json").build()
                    client.newCall(request).execute().use { response ->
                        if (!response.isSuccessful) throw IOException()
                        val body = response.body.string()
                        body to parseRelease(body)
                    }
                }
                val available = isNewer(latest.version, BuildConfig.VERSION_NAME)
                prefs.edit { putString("release", if (available) body else null) }
                stateFlow.update {
                    it.copy(
                        stage = if (available) Stage.AVAILABLE else Stage.IDLE,
                        release = latest.takeIf { available },
                        message = if (available) null else "You're up to date.",
                        notice = if (!manual && available && it.automatic) "NyanTV ${latest.version} available" else null,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                stateFlow.update { it.copy(stage = old.stage, message = if (manual) "Couldn't check GitHub. Try again later." else null) }
            }
        }
    }

    fun download() {
        val release = state.value.release ?: return
        if (state.value.stage != Stage.AVAILABLE || download?.isActive == true) return
        stateFlow.update { it.copy(stage = Stage.DOWNLOADING, progress = 0, message = null, notice = null) }
        val call = client.newCall(Request.Builder().url(release.url).build())
        activeCall = call
        download = viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    call.execute().use { response ->
                        if (!response.isSuccessful) throw IOException()
                        val digest = MessageDigest.getInstance("SHA-256")
                        val input = response.body.byteStream()
                        var total = 0L
                        var percent = 0
                        file.outputStream().buffered().use { output ->
                            val buffer = ByteArray(64 * 1024)
                            while (true) {
                                ensureActive()
                                val count = input.read(buffer)
                                if (count < 0) break
                                total += count
                                require(total <= release.bytes)
                                output.write(buffer, 0, count)
                                digest.update(buffer, 0, count)
                                val progress = (100 * total / release.bytes).toInt()
                                if (progress != percent) {
                                    percent = progress
                                    stateFlow.update { it.copy(progress = progress) }
                                }
                            }
                        }
                        stateFlow.update { it.copy(stage = Stage.VERIFYING) }
                        require(total == release.bytes) { "Incomplete download" }
                        require(digest.digest().toHexString() == release.sha256) { "Checksum mismatch" }
                        verifyPackage(release)
                    }
                }
                stateFlow.update { it.copy(stage = Stage.READY, notice = "Update ready to install") }
            } catch (e: CancellationException) {
                discard()
                throw e
            } catch (e: Exception) {
                if (!isActive) {
                    discard()
                    return@launch
                }
                discard(if (e is IOException) "Download failed. Check your connection and free space."
                    else "Update failed verification. Nothing was installed.")
            } finally {
                activeCall = null
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun verifyPackage(release: Release) {
        val pm = app.packageManager
        // Android 10 only collects archive certificates when GET_SIGNATURES is set.
        val flags = PackageManager.GET_SIGNATURES or
            (if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else 0)
        fun PackageInfo.signers() = if (Build.VERSION.SDK_INT >= 28) signingInfo?.apkContentsSigners else signatures
        val installed = pm.getPackageInfo(app.packageName, flags)
        val candidate = requireNotNull(pm.getPackageArchiveInfo(file.absolutePath, flags)) { "Unreadable APK" }
        require(candidate.packageName == installed.packageName && candidate.versionName == release.version) { "Wrong package or version" }
        require(PackageInfoCompat.getLongVersionCode(candidate) > PackageInfoCompat.getLongVersionCode(installed)) { "Old version" }
        val trusted = requireNotNull(installed.signers()).toSet()
        require(trusted.isNotEmpty() && candidate.signers()?.toSet() == trusted) { "Signer mismatch" }
    }

    fun cancel() {
        download?.cancel()
        activeCall?.cancel()
    }

    override fun onCleared() {
        cancel()
    }

    fun discard(message: String? = null) {
        file.delete()
        stateFlow.update { it.copy(stage = Stage.AVAILABLE, message = message, progress = 0, notice = null) }
    }

    @Suppress("DEPRECATION")
    fun installer(): Intent {
        check(state.value.stage == Stage.READY && file.isFile)
        val uri = FileProvider.getUriForFile(app, app.packageName + ".fileprovider", file)
        stateFlow.update { it.copy(stage = Stage.INSTALLING, notice = null) }
        return Intent(Intent.ACTION_INSTALL_PACKAGE, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            .putExtra(Intent.EXTRA_RETURN_RESULT, true)
    }
}
