package com.riteldevelopment.carriertestoverride.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.riteldevelopment.carriertestoverride.AppLogger
import com.riteldevelopment.carriertestoverride.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

data class GitHubReleaseAsset(
    val name: String,
    val downloadUrl: String,
    val sizeBytes: Long,
)

data class GitHubRelease(
    val tagName: String,
    val title: String,
    val body: String,
    val htmlUrl: String,
    val publishedAt: String,
    val isPrerelease: Boolean,
    val apkAsset: GitHubReleaseAsset?,
)

sealed interface UpdateCheckResult {
    data class UpdateAvailable(
        val release: GitHubRelease,
        val currentVersion: String,
        val repoSlug: String,
    ) : UpdateCheckResult

    data class UpToDate(
        val currentVersion: String,
        val latestTag: String,
        val releaseUrl: String,
        val repoSlug: String,
        val latestRelease: GitHubRelease? = null,
    ) : UpdateCheckResult

    data class NoReleases(
        val releasesUrl: String,
        val repoSlug: String,
    ) : UpdateCheckResult

    data object RepoNotConfigured : UpdateCheckResult

    data class Error(
        val message: String,
        val releasesUrl: String,
        val repoSlug: String,
    ) : UpdateCheckResult
}

/**
 * Checks for updates directly against THIS project's GitHub Releases tab via GitHub REST API,
 * downloads the release `.apk` asset with live progress reporting, and hands it off to Android's
 * package installer via [FileProvider].
 *
 * The repository slug (`owner/repo`) is automatically baked into [BuildConfig.GITHUB_REPOSITORY]
 * during GitHub Actions (`GITHUB_REPOSITORY`) or local Git builds (`git remote origin`), and
 * can also be customized in-app. It NEVER falls back to the upstream `SamsungRegionOverride` repo.
 */
object AppUpdater {
    private const val TAG = "AppUpdater"
    private const val CONNECT_TIMEOUT_MS = 12_000
    private const val READ_TIMEOUT_MS = 20_000
    private const val MAX_REDIRECTS = 5

    fun normalizeRepoSlug(raw: String?): String {
        val trimmed = raw.orEmpty().trim()
        if (trimmed.isEmpty()) return ""
        val urlMatch = Regex(
            pattern = """github\.com[:/]([A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+?)(?:\.git|/|$)""",
            option = RegexOption.IGNORE_CASE,
        ).find(trimmed)
        val candidate = (urlMatch?.groupValues?.getOrNull(1) ?: trimmed)
            .removePrefix("/")
            .removeSuffix("/")
            .removeSuffix(".git")
        val parts = candidate.split('/').filter { it.isNotBlank() }
        if (parts.size < 2) return ""
        val owner = parts[0]
        val repo = parts[1]
        if (!owner.matches(Regex("[A-Za-z0-9_.-]+")) || !repo.matches(Regex("[A-Za-z0-9_.-]+"))) {
            return ""
        }
        return "$owner/$repo"
    }

    fun resolveRepoSlug(customRepo: String? = null): String {
        val custom = normalizeRepoSlug(customRepo)
        if (custom.isNotEmpty()) return custom
        return normalizeRepoSlug(BuildConfig.GITHUB_REPOSITORY)
    }

    fun projectUrl(repoSlug: String): String {
        val clean = normalizeRepoSlug(repoSlug)
        return if (clean.isNotEmpty()) "https://github.com/$clean" else ""
    }

    fun releasesUrl(repoSlug: String): String {
        val clean = normalizeRepoSlug(repoSlug)
        return if (clean.isNotEmpty()) "https://github.com/$clean/releases" else ""
    }

    fun issuesUrl(repoSlug: String): String {
        val clean = normalizeRepoSlug(repoSlug)
        return if (clean.isNotEmpty()) "https://github.com/$clean/issues/new" else ""
    }

    suspend fun checkForUpdate(
        currentVersionName: String,
        repoSlug: String,
    ): UpdateCheckResult = withContext(Dispatchers.IO) {
        val cleanRepo = normalizeRepoSlug(repoSlug)
        if (cleanRepo.isEmpty()) {
            AppLogger.w(TAG, "GitHub update check skipped: GITHUB_REPOSITORY not configured")
            return@withContext UpdateCheckResult.RepoNotConfigured
        }
        val releasesPage = releasesUrl(cleanRepo)
        try {
            val releaseJson = fetchLatestReleaseJson(cleanRepo)
                ?: return@withContext UpdateCheckResult.NoReleases(
                    releasesUrl = releasesPage,
                    repoSlug = cleanRepo,
                )

            val release = parseRelease(releaseJson, releasesPage)
            if (release.tagName.isBlank()) {
                return@withContext UpdateCheckResult.NoReleases(
                    releasesUrl = releasesPage,
                    repoSlug = cleanRepo,
                )
            }

            val newer = isNewerVersion(remoteTag = release.tagName, localVersion = currentVersionName)
            AppLogger.i(
                TAG,
                "GitHub update check [$cleanRepo]: local=$currentVersionName remote=${release.tagName} newer=$newer apk=${release.apkAsset?.name ?: "none"}"
            )
            if (newer) {
                UpdateCheckResult.UpdateAvailable(
                    release = release,
                    currentVersion = currentVersionName,
                    repoSlug = cleanRepo,
                )
            } else {
                UpdateCheckResult.UpToDate(
                    currentVersion = currentVersionName,
                    latestTag = release.tagName,
                    releaseUrl = release.htmlUrl.ifBlank { releasesPage },
                    repoSlug = cleanRepo,
                    latestRelease = release,
                )
            }
        } catch (t: Throwable) {
            AppLogger.w(TAG, "GitHub update check [$cleanRepo] failed: ${t.javaClass.simpleName}: ${t.message}")
            UpdateCheckResult.Error(
                message = t.message?.takeIf { it.isNotBlank() } ?: t.javaClass.simpleName,
                releasesUrl = releasesPage,
                repoSlug = cleanRepo,
            )
        }
    }

    suspend fun downloadApk(
        context: Context,
        asset: GitHubReleaseAsset,
        onProgress: (Int) -> Unit,
    ): File = withContext(Dispatchers.IO) {
        val updatesDir = File(context.cacheDir, "updates").apply { mkdirs() }
        // Clean previous cached APKs so cacheDir never accumulates stale builds.
        updatesDir.listFiles()?.forEach { old ->
            runCatching { old.delete() }
        }

        val safeName = asset.name
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
            .let { if (it.endsWith(".apk", ignoreCase = true)) it else "$it.apk" }
        val targetFile = File(updatesDir, safeName)

        val conn = openFollowingRedirects(asset.downloadUrl, accept = "application/octet-stream")
        try {
            val status = conn.responseCode
            if (status !in 200..299) {
                throw IllegalStateException("HTTP $status при скачивании APK")
            }
            val totalBytes = conn.contentLengthLong.takeIf { it > 0L } ?: asset.sizeBytes
            var downloaded = 0L
            var lastReported = -1
            BufferedInputStream(conn.inputStream).use { input ->
                FileOutputStream(targetFile).use { output ->
                    val buffer = ByteArray(16 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read == -1) break
                        output.write(buffer, 0, read)
                        downloaded += read
                        if (totalBytes > 0L) {
                            val pct = ((downloaded * 100L) / totalBytes).toInt().coerceIn(0, 100)
                            if (pct != lastReported) {
                                lastReported = pct
                                onProgress(pct)
                            }
                        }
                    }
                    output.flush()
                }
            }
            if (!targetFile.exists() || targetFile.length() <= 0L) {
                throw IllegalStateException("Скачанный APK-файл пустой")
            }
            onProgress(100)
            AppLogger.i(TAG, "Downloaded update APK: ${targetFile.name} (${targetFile.length()} bytes)")
            targetFile
        } finally {
            conn.disconnect()
        }
    }

    fun canRequestPackageInstalls(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            runCatching { context.packageManager.canRequestPackageInstalls() }.getOrDefault(false)
        } else {
            true
        }
    }

    fun openInstallUnknownAppsSettings(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return false
        val intent = Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${context.packageName}"),
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching {
            context.startActivity(intent)
            true
        }.getOrDefault(false)
    }

    fun launchApkInstall(context: Context, apkFile: File): Boolean {
        if (!apkFile.exists() || apkFile.length() <= 0L) return false
        return runCatching {
            val authority = "${context.packageName}.fileprovider"
            val contentUri = FileProvider.getUriForFile(context, authority, apkFile)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(contentUri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            true
        }.onFailure { t ->
            AppLogger.e(TAG, "Failed launching APK installer", t)
        }.getOrDefault(false)
    }

    /**
     * Compares dotted numeric version prefixes (e.g. `v4.3.0` > `4.2.2-root-pixel-ims-debug`).
     */
    internal fun isNewerVersion(remoteTag: String, localVersion: String): Boolean {
        val remoteParts = extractVersionParts(remoteTag)
        val localParts = extractVersionParts(localVersion)
        if (remoteParts.isEmpty() || localParts.isEmpty()) {
            return remoteTag.trim().removePrefix("v").removePrefix("V") !=
                localVersion.trim().removePrefix("v").removePrefix("V")
        }
        val maxLen = maxOf(remoteParts.size, localParts.size)
        for (i in 0 until maxLen) {
            val r = remoteParts.getOrElse(i) { 0 }
            val l = localParts.getOrElse(i) { 0 }
            if (r != l) return r > l
        }
        return false
    }

    internal fun extractVersionParts(raw: String): List<Int> {
        val match = Regex("(\\d+(?:\\.\\d+)*)").find(raw.trim()) ?: return emptyList()
        return match.groupValues[1].split('.').mapNotNull { it.toIntOrNull() }
    }

    private fun fetchLatestReleaseJson(repoSlug: String): JSONObject? {
        val latestApiUrl = "https://api.github.com/repos/$repoSlug/releases/latest"
        val allReleasesApiUrl = "https://api.github.com/repos/$repoSlug/releases?per_page=10"
        val latestResp = httpGetJson(latestApiUrl)
        if (latestResp.code in 200..299 && latestResp.body.isNotBlank()) {
            return JSONObject(latestResp.body)
        }
        // If /releases/latest returns 404 (e.g. only pre-releases are published), check /releases list.
        if (latestResp.code == 404) {
            val listResp = httpGetJson(allReleasesApiUrl)
            if (listResp.code in 200..299 && listResp.body.isNotBlank()) {
                val arr = JSONArray(listResp.body)
                var firstNonDraft: JSONObject? = null
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    if (obj.optBoolean("draft", false)) continue
                    if (firstNonDraft == null) firstNonDraft = obj
                    val assets = obj.optJSONArray("assets")
                    if (assets != null && assets.length() > 0) {
                        for (j in 0 until assets.length()) {
                            val name = assets.optJSONObject(j)?.optString("name", "").orEmpty()
                            if (name.endsWith(".apk", ignoreCase = true)) {
                                return obj
                            }
                        }
                    }
                }
                return firstNonDraft
            }
            if (listResp.code == 404) return null
            throw IllegalStateException("GitHub API вернул HTTP ${listResp.code}")
        }
        throw IllegalStateException("GitHub API вернул HTTP ${latestResp.code}")
    }

    private fun parseRelease(obj: JSONObject, defaultReleasesUrl: String): GitHubRelease {
        val tagName = obj.optString("tag_name", "").trim()
        val title = obj.optString("name", "").trim().ifEmpty { tagName }
        val body = obj.optString("body", "").trim()
        val htmlUrl = obj.optString("html_url", defaultReleasesUrl).trim()
        val publishedAt = obj.optString("published_at", "").trim()
        val isPrerelease = obj.optBoolean("prerelease", false)

        val assetsArr = obj.optJSONArray("assets")
        val apkAssets = mutableListOf<GitHubReleaseAsset>()
        if (assetsArr != null) {
            for (i in 0 until assetsArr.length()) {
                val a = assetsArr.optJSONObject(i) ?: continue
                val name = a.optString("name", "").trim()
                val url = a.optString("browser_download_url", "").trim()
                val size = a.optLong("size", 0L)
                if (name.endsWith(".apk", ignoreCase = true) && url.isNotBlank()) {
                    apkAssets.add(GitHubReleaseAsset(name = name, downloadUrl = url, sizeBytes = size))
                }
            }
        }
        // Prefer release/universal/non-debug APK if multiple APK assets are attached to the release.
        val bestApk = apkAssets.firstOrNull { !it.name.contains("debug", ignoreCase = true) }
            ?: apkAssets.firstOrNull()

        return GitHubRelease(
            tagName = tagName,
            title = title,
            body = body,
            htmlUrl = htmlUrl,
            publishedAt = publishedAt,
            isPrerelease = isPrerelease,
            apkAsset = bestApk,
        )
    }

    private data class HttpResponse(val code: Int, val body: String)

    private fun httpGetJson(url: String): HttpResponse {
        val conn = openFollowingRedirects(url, accept = "application/vnd.github+json")
        return try {
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            HttpResponse(code, text)
        } finally {
            conn.disconnect()
        }
    }

    private fun openFollowingRedirects(initialUrl: String, accept: String): HttpURLConnection {
        var currentUrl = initialUrl
        repeat(MAX_REDIRECTS) {
            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                instanceFollowRedirects = false
                setRequestProperty("Accept", accept)
                setRequestProperty("User-Agent", "CountryIMS-Android-Updater")
                setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
            }
            val code = conn.responseCode
            if (code in 300..399) {
                val location = conn.getHeaderField("Location")
                conn.disconnect()
                if (location.isNullOrBlank()) {
                    throw IllegalStateException("Пустой редирект при загрузке ($code)")
                }
                currentUrl = URL(URL(currentUrl), location).toString()
            } else {
                return conn
            }
        }
        throw IllegalStateException("Слишком много редиректов при обращении к GitHub")
    }
}
