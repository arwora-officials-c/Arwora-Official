package com.arwora.feature.system.htmltoapk

import android.content.Context
import android.util.Base64
import android.util.Log
import com.android.apksig.ApkSigner
import com.android.apksig.ApkVerifier
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.security.KeyStore
import java.security.PrivateKey
import java.security.cert.X509Certificate
import java.util.Collections
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * Signs APKs cleanly with V1 + V2 (+ V3) schemes via Google's `apksig` (`ApkSigner`),
 * first stripping any stale `META-INF/` signature artifacts and preserving `ZipEntry.STORED`
 * 4-byte alignment on `resources.arsc` and `.so` libraries for Android 11+ compatibility.
 */
object ApkSignerHelper {

    private const val TAG = "ApkSignerHelper"
    private const val KEYSTORE_PASS = "android"
    private const val KEY_ALIAS = "androiddebugkey"

    private const val EMBEDDED_KEYSTORE_B64 =
        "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" +
        "BBRN1s7o97SCx4a7drK4/IGUIWHIxgICJxA="

    class CountingOutputStream(private val delegate: OutputStream) : OutputStream() {
        var bytesWritten: Long = 0L
            private set

        override fun write(b: Int) {
            delegate.write(b)
            bytesWritten++
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            delegate.write(b, off, len)
            bytesWritten += len
        }

        override fun flush() = delegate.flush()
        override fun close() = delegate.close()
    }

    fun isMetaInfSignatureEntry(entryName: String): Boolean {
        val upper = entryName.uppercase()
        if (!upper.startsWith("META-INF/")) return false
        return upper == "META-INF/MANIFEST.MF" ||
            upper.endsWith(".SF") ||
            upper.endsWith(".RSA") ||
            upper.endsWith(".DSA") ||
            upper.endsWith(".EC")
    }

    fun shouldStoreUncompressedAligned(entryName: String): Boolean {
        val lower = entryName.lowercase()
        return lower == "resources.arsc" || lower.endsWith(".so")
    }

    fun writeZipEntry(
        zipOut: ZipOutputStream,
        counter: CountingOutputStream,
        name: String,
        data: ByteArray,
        storeAligned4: Boolean = shouldStoreUncompressedAligned(name)
    ) {
        val entry = ZipEntry(name)
        if (storeAligned4) {
            val alignment = if (name.lowercase().endsWith(".so")) 4096 else 4
            val crc = CRC32().apply { update(data) }.value
            entry.method = ZipEntry.STORED
            entry.size = data.size.toLong()
            entry.compressedSize = data.size.toLong()
            entry.crc = crc
            val nameLen = name.toByteArray(Charsets.UTF_8).size
            val unpaddedDataOffset = counter.bytesWritten + 30L + nameLen
            val remainder = (unpaddedDataOffset % alignment).toInt()
            val pad = if (remainder == 0) 0 else alignment - remainder
            if (pad > 0) {
                entry.extra = ByteArray(pad)
            }
        } else {
            entry.method = ZipEntry.DEFLATED
        }
        zipOut.putNextEntry(entry)
        zipOut.write(data)
        zipOut.closeEntry()
    }

    fun stripSignaturesIfNeeded(inputApk: File, outputApk: File): Boolean {
        return try {
            var foundSignature = false
            ZipFile(inputApk).use { zip ->
                val entries = zip.entries()
                while (entries.hasMoreElements()) {
                    if (isMetaInfSignatureEntry(entries.nextElement().name)) {
                        foundSignature = true
                        break
                    }
                }
                if (!foundSignature) {
                    inputApk.copyTo(outputApk, overwrite = true)
                    return true
                }
                val fos = FileOutputStream(outputApk)
                val counter = CountingOutputStream(fos)
                ZipOutputStream(counter).use { zipOut ->
                    zipOut.setLevel(9)
                    val all = zip.entries()
                    while (all.hasMoreElements()) {
                        val e = all.nextElement()
                        if (e.isDirectory || isMetaInfSignatureEntry(e.name)) continue
                        val bytes = zip.getInputStream(e).use { it.readBytes() }
                        writeZipEntry(
                            zipOut = zipOut,
                            counter = counter,
                            name = e.name,
                            data = bytes,
                            storeAligned4 = shouldStoreUncompressedAligned(e.name) || e.method == ZipEntry.STORED
                        )
                    }
                }
            }
            outputApk.exists() && outputApk.length() > 0
        } catch (e: Exception) {
            safeLogE(TAG, "Failed stripping existing APK signatures", e)
            false
        }
    }

    fun signApk(unsignedApk: File, signedApk: File, context: Context? = null): Boolean {
        val parentDir = signedApk.parentFile ?: unsignedApk.parentFile
        parentDir?.mkdirs()
        val cleanTemp = File.createTempFile("arwora_stripped_", ".apk", parentDir)
        return try {
            if (!stripSignaturesIfNeeded(unsignedApk, cleanTemp)) {
                return false
            }

            val keyStore = loadKeyStore(context)
            val privateKey = keyStore.getKey(KEY_ALIAS, KEYSTORE_PASS.toCharArray()) as PrivateKey
            val cert = keyStore.getCertificate(KEY_ALIAS) as X509Certificate

            val signerConfig = ApkSigner.SignerConfig.Builder(
                "CERT",
                privateKey,
                Collections.singletonList(cert)
            ).build()

            val apkSigner = ApkSigner.Builder(Collections.singletonList(signerConfig))
                .setInputApk(cleanTemp)
                .setOutputApk(signedApk)
                .setV1SigningEnabled(true)
                .setV2SigningEnabled(true)
                .setV3SigningEnabled(true)
                .setMinSdkVersion(21)
                .setCreatedBy("Arwora Hyper Toolkit APK Builder")
                .build()

            apkSigner.sign()
            val verified = verifyApkSignatures(signedApk)
            val success = signedApk.exists() && signedApk.length() > 0L &&
                verified.isVerified && verified.v1Verified && verified.v2Verified
            safeLogD(
                TAG,
                "Signed APK: success=$success v1=${verified.v1Verified} v2=${verified.v2Verified} v3=${verified.v3Verified} size=${signedApk.length()}"
            )
            success
        } catch (e: Exception) {
            safeLogE(TAG, "Failed to sign APK", e)
            false
        } finally {
            cleanTemp.delete()
        }
    }

    data class ApkVerificationSummary(
        val isVerified: Boolean,
        val v1Verified: Boolean,
        val v2Verified: Boolean,
        val v3Verified: Boolean,
        val errors: List<String> = emptyList()
    )

    fun verifyApkSignatures(apkFile: File): ApkVerificationSummary {
        return try {
            val result = ApkVerifier.Builder(apkFile)
                .setMinCheckedPlatformVersion(21)
                .build()
                .verify()
            val errorStrings = result.allErrors.map { it.toString() }
            ApkVerificationSummary(
                isVerified = result.isVerified,
                v1Verified = result.isVerifiedUsingV1Scheme,
                v2Verified = result.isVerifiedUsingV2Scheme,
                v3Verified = result.isVerifiedUsingV3Scheme,
                errors = errorStrings
            )
        } catch (e: Exception) {
            safeLogE(TAG, "APK verification failed", e)
            ApkVerificationSummary(
                isVerified = false,
                v1Verified = false,
                v2Verified = false,
                v3Verified = false,
                errors = listOf(e.message ?: "APK signature verification failed")
            )
        }
    }

    private fun loadKeyStore(context: Context?): KeyStore {
        val ks = KeyStore.getInstance("PKCS12")
        if (context != null) {
            try {
                context.assets.open("signing/debug.keystore").use { stream ->
                    ks.load(stream, KEYSTORE_PASS.toCharArray())
                    return ks
                }
            } catch (_: Exception) {
                // Fall back to embedded debug keystore below
            }
        }
        val bytes = decodeBase64(EMBEDDED_KEYSTORE_B64)
        ByteArrayInputStream(bytes).use { stream ->
            ks.load(stream, KEYSTORE_PASS.toCharArray())
        }
        return ks
    }

    private fun decodeBase64(str: String): ByteArray {
        return try {
            Base64.decode(str, Base64.DEFAULT)
        } catch (_: Throwable) {
            java.util.Base64.getDecoder().decode(str.replace("\n", "").replace("\r", "").trim())
        }
    }

    private fun safeLogD(tag: String, msg: String) {
        try {
            Log.d(tag, msg)
        } catch (_: Throwable) {
            println("[$tag] $msg")
        }
    }

    private fun safeLogE(tag: String, msg: String, tr: Throwable? = null) {
        try {
            Log.e(tag, msg, tr)
        } catch (_: Throwable) {
            System.err.println("[$tag] $msg: $tr")
        }
    }
}
