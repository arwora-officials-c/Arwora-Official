package com.arwora.feature.system.htmltoapk

import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import com.arwora.utils.MediaDownloadUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

enum class ApkBuildStage(val title: String, val progress: Float) {
    INJECTING_HTML("Injecting HTML", 0.22f),
    PATCHING_MANIFEST("Patching Manifest", 0.48f),
    UPDATING_ICON("Updating Icon", 0.68f),
    SIGNING_APK("Signing APK (V1+V2)", 0.88f),
    READY_TO_INSTALL("Ready to Install", 1.0f)
}

data class HtmlToApkConfig(
    val appName: String,
    val packageName: String,
    val versionCode: Int = 1,
    val versionName: String = "1.0.0",
    val enableJs: Boolean = true,
    val enableDomStorage: Boolean = true,
    val fullScreenMode: Boolean = false
)

sealed class HtmlSourceInput {
    data class SingleHtml(val fileName: String, val htmlBytes: ByteArray) : HtmlSourceInput()
    data class ZipBundle(val fileName: String, val zipFile: File) : HtmlSourceInput()
}

data class HtmlToApkResult(
    val success: Boolean,
    val installableApkFile: File?,
    val downloadPathDisplay: String?,
    val sanitizedPackageName: String,
    val sizeBytes: Long,
    val errorMessage: String? = null,
    val stepsLog: List<String> = emptyList()
)

object HtmlToApkBuilder {

    const val TEMPLATE_APK_ASSET = "template/html_wrapper_base.apk"
    const val OUTPUT_DOWNLOAD_SUBDIR = "Arwora_Apps"

    private val ICON_DENSITY_SIZES = listOf(
        "res/mipmap-mdpi-v4/ic_launcher.png" to 48,
        "res/mipmap-mdpi-v4/ic_launcher_round.png" to 48,
        "res/mipmap-hdpi-v4/ic_launcher.png" to 72,
        "res/mipmap-hdpi-v4/ic_launcher_round.png" to 72,
        "res/mipmap-xhdpi-v4/ic_launcher.png" to 96,
        "res/mipmap-xhdpi-v4/ic_launcher_round.png" to 96,
        "res/mipmap-xxhdpi-v4/ic_launcher.png" to 144,
        "res/mipmap-xxhdpi-v4/ic_launcher_round.png" to 144,
        "res/mipmap-xxxhdpi-v4/ic_launcher.png" to 192,
        "res/mipmap-xxxhdpi-v4/ic_launcher_round.png" to 192
    )

    suspend fun buildFromUris(
        context: Context,
        htmlUri: Uri,
        logoUri: Uri?,
        config: HtmlToApkConfig,
        onProgress: suspend (ApkBuildStage, String) -> Unit = { _, _ -> }
    ): HtmlToApkResult = withContext(Dispatchers.IO) {
        val tempInputCopy = File.createTempFile("arwora_src_", ".tmp", context.cacheDir)
        try {
            val fileName = getFileNameFromUri(context, htmlUri) ?: "index.html"
            val mimeType = context.contentResolver.getType(htmlUri).orEmpty().lowercase()
            val rawBytes = context.contentResolver.openInputStream(htmlUri)?.use { it.readBytes() }
                ?: return@withContext HtmlToApkResult(
                    success = false,
                    installableApkFile = null,
                    downloadPathDisplay = null,
                    sanitizedPackageName = AxmlEditor.sanitizePackageName(config.packageName, config.appName),
                    sizeBytes = 0L,
                    errorMessage = "Unable to read the selected HTML or ZIP source file."
                )

            if (rawBytes.isEmpty()) {
                return@withContext HtmlToApkResult(
                    success = false,
                    installableApkFile = null,
                    downloadPathDisplay = null,
                    sanitizedPackageName = AxmlEditor.sanitizePackageName(config.packageName, config.appName),
                    sizeBytes = 0L,
                    errorMessage = "The selected source file is empty."
                )
            }

            val isZip = fileName.lowercase().endsWith(".zip") ||
                mimeType.contains("zip") ||
                isZipMagicHeader(rawBytes)

            val sourceInput = if (isZip) {
                tempInputCopy.writeBytes(rawBytes)
                HtmlSourceInput.ZipBundle(fileName, tempInputCopy)
            } else {
                HtmlSourceInput.SingleHtml(fileName, rawBytes)
            }

            val rawLogoBytes = if (logoUri != null) {
                runCatching {
                    context.contentResolver.openInputStream(logoUri)?.use { it.readBytes() }
                }.getOrNull()
            } else {
                null
            }

            val templateBytes = context.assets.open(TEMPLATE_APK_ASSET).use { it.readBytes() }
            val safeFileBase = sanitizeOutputFileBase(config.appName)
            val stagedSignedApk = File(
                File(context.cacheDir, "arwora_apps_stage").apply { mkdirs() },
                "$safeFileBase.apk"
            )

            val buildResult = buildApkArchive(
                templateApkBytes = templateBytes,
                source = sourceInput,
                iconRawBytes = rawLogoBytes,
                config = config,
                outputSignedApk = stagedSignedApk,
                workDir = context.cacheDir,
                context = context,
                onProgress = onProgress
            )

            if (!buildResult.success || buildResult.installableApkFile == null) {
                return@withContext buildResult
            }

            // Export copy to /storage/emulated/0/Download/Arwora_Apps/<AppName>.apk
            val (exportedFile, downloadDisplayPath) = saveToPublicDownloadsFolder(
                context = context,
                signedApk = stagedSignedApk,
                fileName = "$safeFileBase.apk"
            )

            val installTarget = if (exportedFile != null && exportedFile.exists() && exportedFile.canRead()) {
                MediaDownloadUtils.scanMediaFile(context, exportedFile, "application/vnd.android.package-archive")
                exportedFile
            } else {
                stagedSignedApk
            }

            buildResult.copy(
                installableApkFile = installTarget,
                downloadPathDisplay = downloadDisplayPath
            )
        } catch (e: Exception) {
            HtmlToApkResult(
                success = false,
                installableApkFile = null,
                downloadPathDisplay = null,
                sanitizedPackageName = AxmlEditor.sanitizePackageName(config.packageName, config.appName),
                sizeBytes = 0L,
                errorMessage = e.localizedMessage ?: "Unexpected error while building APK"
            )
        } finally {
            tempInputCopy.delete()
        }
    }

    internal suspend fun buildApkArchive(
        templateApkBytes: ByteArray,
        source: HtmlSourceInput,
        iconRawBytes: ByteArray?,
        config: HtmlToApkConfig,
        outputSignedApk: File,
        workDir: File,
        context: Context? = null,
        iconResizer: (ByteArray, Int) -> ByteArray = ::resizePngIcon,
        onProgress: suspend (ApkBuildStage, String) -> Unit = { _, _ -> }
    ): HtmlToApkResult {
        val logs = mutableListOf<String>()
        val cleanPackage = AxmlEditor.sanitizePackageName(config.packageName, config.appName)
        val cleanAppName = config.appName.trim().ifEmpty { "Arwora Web App" }
        val cleanVersionCode = config.versionCode.coerceAtLeast(1)
        val cleanVersionName = config.versionName.trim().ifEmpty { "1.0.0" }

        workDir.mkdirs()
        outputSignedApk.parentFile?.mkdirs()

        val tempTemplateApk = File.createTempFile("arwora_tpl_", ".apk", workDir)
        val tempUnsignedApk = File.createTempFile("arwora_unsigned_", ".apk", workDir)

        return try {
            tempTemplateApk.writeBytes(templateApkBytes)

            // Step 1: Inject HTML / ZIP web bundle
            onProgress(ApkBuildStage.INJECTING_HTML, "Injecting web assets into assets/www/...")
            val webAssets = collectWebAssets(source)
            if (!webAssets.containsKey("assets/www/index.html")) {
                return HtmlToApkResult(
                    success = false,
                    installableApkFile = null,
                    downloadPathDisplay = null,
                    sanitizedPackageName = cleanPackage,
                    sizeBytes = 0L,
                    errorMessage = "No HTML entry file found in source bundle.",
                    stepsLog = logs
                )
            }
            val configJson = JSONObject().apply {
                put("enableJs", config.enableJs)
                put("enableDomStorage", config.enableDomStorage)
                put("fullScreenMode", config.fullScreenMode)
                put("entryPath", "index.html")
            }.toString()
            webAssets["assets/www/app_config.json"] = configJson.toByteArray(Charsets.UTF_8)
            logs.add("Injecting HTML (${webAssets.size} web asset entries)")

            // Step 2: Patch Binary AndroidManifest.xml
            onProgress(ApkBuildStage.PATCHING_MANIFEST, "Patching AndroidManifest.xml ($cleanPackage)...")
            val patchedManifest: ByteArray
            ZipFile(tempTemplateApk).use { tplZip ->
                val manifestEntry = tplZip.getEntry("AndroidManifest.xml")
                    ?: return HtmlToApkResult(
                        success = false,
                        installableApkFile = null,
                        downloadPathDisplay = null,
                        sanitizedPackageName = cleanPackage,
                        sizeBytes = 0L,
                        errorMessage = "Template APK is missing AndroidManifest.xml",
                        stepsLog = logs
                    )
                val baseManifest = tplZip.getInputStream(manifestEntry).use { it.readBytes() }
                patchedManifest = AxmlEditor.patchManifest(
                    axmlBytes = baseManifest,
                    packageName = cleanPackage,
                    appLabel = cleanAppName,
                    versionCode = cleanVersionCode,
                    versionName = cleanVersionName
                )
            }
            logs.add("Patching Manifest ($cleanPackage v$cleanVersionName [$cleanVersionCode])")

            // Step 3: Resize / prepare custom mipmap icons
            onProgress(ApkBuildStage.UPDATING_ICON, "Preparing app launcher icons...")
            val customIcons = mutableMapOf<String, ByteArray>()
            if (iconRawBytes != null && iconRawBytes.isNotEmpty()) {
                for ((mipmapPath, sizePx) in ICON_DENSITY_SIZES) {
                    customIcons[mipmapPath] = iconResizer(iconRawBytes, sizePx)
                }
                logs.add("Updating Icon (resized to mdpi..xxxhdpi PNGs)")
            } else {
                logs.add("Updating Icon (using template launcher icons)")
            }

            // Assemble unsigned APK while keeping resources.arsc / .so STORED + 4-byte aligned
            val counter = ApkSignerHelper.CountingOutputStream(FileOutputStream(tempUnsignedApk))
            ZipOutputStream(counter).use { zipOut ->
                zipOut.setLevel(9)

                val writtenEntries = HashSet<String>()

                // AndroidManifest.xml first
                writtenEntries.add("AndroidManifest.xml")
                ApkSignerHelper.writeZipEntry(
                    zipOut = zipOut,
                    counter = counter,
                    name = "AndroidManifest.xml",
                    data = patchedManifest,
                    storeAligned4 = false
                )

                // Copy untouched entries from base template (classes.dex, resources.arsc, fallback icons)
                ZipFile(tempTemplateApk).use { tplZip ->
                    val entries = tplZip.entries()
                    while (entries.hasMoreElements()) {
                        val entry = entries.nextElement()
                        val name = entry.name
                        if (entry.isDirectory ||
                            name == "AndroidManifest.xml" ||
                            name.startsWith("assets/www/") ||
                            ApkSignerHelper.isMetaInfSignatureEntry(name) ||
                            customIcons.containsKey(name) ||
                            !writtenEntries.add(name)
                        ) {
                            continue
                        }
                        val data = tplZip.getInputStream(entry).use { it.readBytes() }
                        ApkSignerHelper.writeZipEntry(
                            zipOut = zipOut,
                            counter = counter,
                            name = name,
                            data = data,
                            storeAligned4 = ApkSignerHelper.shouldStoreUncompressedAligned(name)
                        )
                    }
                }

                // Write custom resized icons
                customIcons.forEach { (path, pngBytes) ->
                    if (writtenEntries.add(path)) {
                        ApkSignerHelper.writeZipEntry(
                            zipOut = zipOut,
                            counter = counter,
                            name = path,
                            data = pngBytes,
                            storeAligned4 = false
                        )
                    }
                }

                // Write web bundle assets
                webAssets.forEach { (assetPath, bytes) ->
                    if (writtenEntries.add(assetPath)) {
                        ApkSignerHelper.writeZipEntry(
                            zipOut = zipOut,
                            counter = counter,
                            name = assetPath,
                            data = bytes,
                            storeAligned4 = false
                        )
                    }
                }
            }

            // Step 4: Strip stale signatures (if any) & sign with V1+V2+V3 schemes
            onProgress(ApkBuildStage.SIGNING_APK, "Signing APK (V1+V2+V3)...")
            val signed = ApkSignerHelper.signApk(tempUnsignedApk, outputSignedApk, context)
            val sizeBytes = if (signed && outputSignedApk.exists()) outputSignedApk.length() else 0L
            if (!signed || sizeBytes <= 0L) {
                return HtmlToApkResult(
                    success = false,
                    installableApkFile = null,
                    downloadPathDisplay = null,
                    sanitizedPackageName = cleanPackage,
                    sizeBytes = 0L,
                    errorMessage = "APK signature verification failed or output file is empty.",
                    stepsLog = logs
                )
            }
            logs.add("Signing APK (V1+V2+V3 verified, $sizeBytes bytes)")

            // Step 5: Ready to install
            onProgress(ApkBuildStage.READY_TO_INSTALL, "Ready to Install")
            logs.add("Ready to Install")

            HtmlToApkResult(
                success = true,
                installableApkFile = outputSignedApk,
                downloadPathDisplay = outputSignedApk.absolutePath,
                sanitizedPackageName = cleanPackage,
                sizeBytes = sizeBytes,
                stepsLog = logs
            )
        } catch (e: Exception) {
            HtmlToApkResult(
                success = false,
                installableApkFile = null,
                downloadPathDisplay = null,
                sanitizedPackageName = cleanPackage,
                sizeBytes = 0L,
                errorMessage = e.localizedMessage ?: "Failed to build APK package",
                stepsLog = logs
            )
        } finally {
            tempTemplateApk.delete()
            tempUnsignedApk.delete()
        }
    }

    private fun collectWebAssets(source: HtmlSourceInput): MutableMap<String, ByteArray> {
        val result = linkedMapOf<String, ByteArray>()
        when (source) {
            is HtmlSourceInput.SingleHtml -> {
                result["assets/www/index.html"] = source.htmlBytes
            }
            is HtmlSourceInput.ZipBundle -> {
                val rawMap = linkedMapOf<String, ByteArray>()
                ZipFile(source.zipFile).use { zip ->
                    val entries = zip.entries()
                    while (entries.hasMoreElements()) {
                        val entry = entries.nextElement()
                        if (entry.isDirectory) continue
                        val cleanRel = sanitizeZipEntryPath(entry.name) ?: continue
                        rawMap[cleanRel] = zip.getInputStream(entry).use { it.readBytes() }
                    }
                }

                // Unwrap single enclosing root folder (or nested assets/www/) if present
                val strippedPrefixMap = unwrapAssetsWwwPrefixIfNeeded(rawMap)
                val normalized = unwrapSingleRootDirIfNeeded(strippedPrefixMap)
                normalized.forEach { (relPath, bytes) ->
                    val targetRel = if (relPath.equals("index.html", ignoreCase = true)) {
                        "index.html"
                    } else {
                        relPath
                    }
                    result["assets/www/$targetRel"] = bytes
                }

                if (!result.containsKey("assets/www/index.html")) {
                    val namedIndexEntry = result.entries.firstOrNull {
                        it.key.substringAfterLast('/').equals("index.html", ignoreCase = true)
                    }
                    val firstHtmlEntry = namedIndexEntry ?: result.entries.firstOrNull {
                        val lower = it.key.lowercase()
                        lower.endsWith(".html") || lower.endsWith(".htm")
                    }
                    if (firstHtmlEntry != null) {
                        result["assets/www/index.html"] = firstHtmlEntry.value
                    }
                }
            }
        }
        return result
    }

    internal fun sanitizeZipEntryPath(rawName: String): String? {
        val normalized = rawName.replace('\\', '/').trimStart('/')
        if (normalized.isEmpty()) return null
        val segments = normalized.split('/')
        if (segments.any { it.isEmpty() || it == "." || it == ".." }) return null
        return segments.joinToString("/")
    }

    private fun unwrapAssetsWwwPrefixIfNeeded(entries: Map<String, ByteArray>): Map<String, ByteArray> {
        val allInsideAssetsWww = entries.isNotEmpty() && entries.keys.all {
            it.startsWith("assets/www/", ignoreCase = true)
        }
        if (!allInsideAssetsWww) return entries
        return entries.mapKeys { (k, _) -> k.substring("assets/www/".length) }
    }

    private fun unwrapSingleRootDirIfNeeded(entries: Map<String, ByteArray>): Map<String, ByteArray> {
        if (entries.keys.any { it.equals("index.html", ignoreCase = true) }) return entries
        val firstSegments = entries.keys.mapNotNull { key ->
            val slash = key.indexOf('/')
            if (slash > 0) key.substring(0, slash) else null
        }.toSet()
        val hasTopLevelFiles = entries.keys.any { !it.contains('/') }
        if (!hasTopLevelFiles && firstSegments.size == 1) {
            val rootPrefix = firstSegments.first() + "/"
            if (entries.keys.any { it.equals("${rootPrefix}index.html", ignoreCase = true) } ||
                entries.keys.any { it.lowercase().endsWith(".html") || it.lowercase().endsWith(".htm") }
            ) {
                return entries.mapKeys { (k, _) -> k.removePrefix(rootPrefix) }
            }
        }
        return entries
    }

    private fun resizePngIcon(rawBytes: ByteArray, sizePx: Int): ByteArray {
        return try {
            val decoded = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size)
            if (decoded == null) {
                rawBytes
            } else {
                val scaled = if (decoded.width == sizePx && decoded.height == sizePx) {
                    decoded
                } else {
                    Bitmap.createScaledBitmap(decoded, sizePx, sizePx, true)
                }
                val out = ByteArrayOutputStream()
                scaled.compress(Bitmap.CompressFormat.PNG, 100, out)
                if (scaled !== decoded) scaled.recycle()
                decoded.recycle()
                out.toByteArray()
            }
        } catch (_: Throwable) {
            rawBytes
        }
    }

    private fun saveToPublicDownloadsFolder(
        context: Context,
        signedApk: File,
        fileName: String
    ): Pair<File?, String> {
        val displayRel = "/storage/emulated/0/Download/$OUTPUT_DOWNLOAD_SUBDIR/$fileName"
        val signedBytes = signedApk.readBytes()

        // Try direct File write first (works on API <= 28 or when MANAGE_EXTERNAL_STORAGE is granted)
        try {
            val downloadsDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            if (downloadsDir != null) {
                val targetDir = File(downloadsDir, OUTPUT_DOWNLOAD_SUBDIR)
                if (targetDir.exists() || targetDir.mkdirs()) {
                    val destFile = File(targetDir, fileName)
                    destFile.writeBytes(signedBytes)
                    if (destFile.exists() && destFile.length() == signedBytes.size.toLong()) {
                        return destFile to destFile.absolutePath
                    }
                }
            }
        } catch (_: Throwable) {
            // Fall through to MediaStore.Downloads on Android 10+ scoped storage
        }

        // Scoped storage fallback via MediaStore.Downloads (Android 10+)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                    put(MediaStore.Downloads.MIME_TYPE, "application/vnd.android.package-archive")
                    put(
                        MediaStore.Downloads.RELATIVE_PATH,
                        "${Environment.DIRECTORY_DOWNLOADS}/$OUTPUT_DOWNLOAD_SUBDIR"
                    )
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                val resolver = context.contentResolver
                val itemUri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                if (itemUri != null) {
                    resolver.openOutputStream(itemUri)?.use { out ->
                        out.write(signedBytes)
                        out.flush()
                    }
                    val doneValues = ContentValues().apply {
                        put(MediaStore.Downloads.IS_PENDING, 0)
                    }
                    resolver.update(itemUri, doneValues, null, null)
                    return null to displayRel
                }
            } catch (_: Throwable) {
            }
        }

        return signedApk to signedApk.absolutePath
    }

    internal fun sanitizeOutputFileBase(appName: String): String {
        return appName.trim()
            .replace(Regex("[^a-zA-Z0-9._-]+"), "_")
            .trim('_')
            .ifEmpty { "ArworaWebApp" }
    }

    private fun isZipMagicHeader(bytes: ByteArray): Boolean {
        return bytes.size >= 4 &&
            bytes[0] == 0x50.toByte() &&
            bytes[1] == 0x4B.toByte() &&
            bytes[2] == 0x03.toByte() &&
            bytes[3] == 0x04.toByte()
    }

    private fun getFileNameFromUri(context: Context, uri: Uri): String? {
        var result: String? = null
        if (uri.scheme == ContentResolver.SCHEME_CONTENT) {
            runCatching {
                context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (index != -1) {
                            result = cursor.getString(index)
                        }
                    }
                }
            }
        }
        if (result == null) {
            result = uri.path
            val cut = result?.lastIndexOf('/') ?: -1
            if (cut != -1) {
                result = result?.substring(cut + 1)
            }
        }
        return result
    }
}
