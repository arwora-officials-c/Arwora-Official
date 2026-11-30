package com.arwora

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import com.arwora.feature.system.htmltoapk.ApkBuildStage
import com.arwora.feature.system.htmltoapk.ApkSignerHelper
import com.arwora.feature.system.htmltoapk.AxmlEditor
import com.arwora.feature.system.htmltoapk.HtmlSourceInput
import com.arwora.feature.system.htmltoapk.HtmlToApkBuilder
import com.arwora.feature.system.htmltoapk.HtmlToApkConfig
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class HtmlToApkBuilderTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun loadTemplateApkBytes(): ByteArray {
        val candidates = listOf(
            File("src/main/assets/template/html_wrapper_base.apk"),
            File("app/src/main/assets/template/html_wrapper_base.apk")
        )
        val file = candidates.firstOrNull { it.exists() }
            ?: error("Unable to locate template APK in ${candidates.map { it.absolutePath }}")
        return file.readBytes()
    }

    private fun createSquarePngBytes(sizePx: Int = 512): ByteArray {
        val bitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.parseColor("#8B5CF6"))
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        bitmap.recycle()
        return out.toByteArray()
    }

    private fun findSdkBuildTool(toolName: String): File? {
        val sdkRoot = System.getenv("ANDROID_SDK_ROOT")
            ?: System.getenv("ANDROID_HOME")
            ?: "/opt/android/sdk"
        val buildToolsDir = File(sdkRoot, "build-tools")
        if (!buildToolsDir.isDirectory) return null
        return buildToolsDir.listFiles()
            ?.sortedByDescending { it.name }
            ?.map { File(it, toolName) }
            ?.firstOrNull { it.exists() && it.canExecute() }
    }

    private fun runToolCommand(vararg args: String): Pair<Int, String> {
        val process = ProcessBuilder(*args)
            .redirectErrorStream(true)
            .start()
        val output = process.inputStream.bufferedReader().readText()
        val exit = process.waitFor()
        return exit to output
    }

    @Test
    fun sanitizePackageNameNormalizesInvalidInputs() {
        assertEquals("com.arwora.my_cool_app", AxmlEditor.sanitizePackageName("My Cool App!!", "My Cool App"))
        assertEquals("com.app_123.class_app", AxmlEditor.sanitizePackageName("com.123.class"))
        assertEquals("com.arwora.test_portal", AxmlEditor.sanitizePackageName("", "Test Portal"))
        assertTrue(AxmlEditor.isValidPackageName("com.test.my_webapp"))
        assertFalse(AxmlEditor.isValidPackageName("com.123.bad"))
    }

    @Test
    fun buildsValidAlignedSignedApkFromSingleHtmlAndResizesCustomIcon() = runTest {
        val templateBytes = loadTemplateApkBytes()
        val iconPng512 = createSquarePngBytes(512)
        val outputApk = tempFolder.newFile("MyTestWebApp.apk")
        val observedStages = mutableListOf<ApkBuildStage>()

        val result = HtmlToApkBuilder.buildApkArchive(
            templateApkBytes = templateBytes,
            source = HtmlSourceInput.SingleHtml(
                fileName = "portfolio.html",
                htmlBytes = "<!DOCTYPE html><html><head><title>Portal</title></head><body><h1>Hello Arwora</h1></body></html>".toByteArray()
            ),
            iconRawBytes = iconPng512,
            config = HtmlToApkConfig(
                appName = "My Test WebApp",
                packageName = "com.test.my_webapp",
                versionCode = 7,
                versionName = "2.5.1",
                enableJs = true,
                enableDomStorage = true,
                fullScreenMode = true
            ),
            outputSignedApk = outputApk,
            workDir = tempFolder.newFolder("work_single"),
            onProgress = { stage, _ -> observedStages.add(stage) }
        )

        assertTrue("Build should succeed: ${result.errorMessage}", result.success)
        assertTrue(result.sizeBytes > 0L)
        assertEquals("com.test.my_webapp", result.sanitizedPackageName)
        assertEquals(ApkBuildStage.entries, observedStages)

        val sigSummary = ApkSignerHelper.verifyApkSignatures(outputApk)
        assertTrue("Expected ApkVerifier V1+V2 verification to pass: ${sigSummary.errors}", sigSummary.isVerified)
        assertTrue("Expected V1 JAR signature", sigSummary.v1Verified)
        assertTrue("Expected V2 APK Signature Scheme", sigSummary.v2Verified)

        ZipFile(outputApk).use { zip ->
            assertNotNull(zip.getEntry("AndroidManifest.xml"))
            assertNotNull(zip.getEntry("classes.dex"))

            val arsc = zip.getEntry("resources.arsc")
            assertNotNull(arsc)
            assertEquals("resources.arsc must use ZipEntry.STORED", ZipEntry.STORED, arsc.method)

            val htmlBytes = zip.getInputStream(zip.getEntry("assets/www/index.html")).readBytes().decodeToString()
            assertTrue(htmlBytes.contains("Hello Arwora"))

            val appConfig = zip.getInputStream(zip.getEntry("assets/www/app_config.json")).readBytes().decodeToString()
            assertTrue(appConfig.contains("\"fullScreenMode\":true"))

            assertNotNull(zip.getEntry("META-INF/MANIFEST.MF"))
            val entriesList = zip.entries().toList().map { it.name }
            assertTrue(entriesList.any { it.startsWith("META-INF/") && it.endsWith(".SF") })
            assertTrue(entriesList.any { it.startsWith("META-INF/") && (it.endsWith(".RSA") || it.endsWith(".EC") || it.endsWith(".DSA")) })

            val expectedSizes = mapOf(
                "res/mipmap-mdpi-v4/ic_launcher.png" to 48,
                "res/mipmap-hdpi-v4/ic_launcher.png" to 72,
                "res/mipmap-xhdpi-v4/ic_launcher.png" to 96,
                "res/mipmap-xxhdpi-v4/ic_launcher.png" to 144,
                "res/mipmap-xxxhdpi-v4/ic_launcher.png" to 192
            )
            expectedSizes.forEach { (path, px) ->
                val iconEntry = zip.getEntry(path)
                assertNotNull("Missing $path", iconEntry)
                val iconBytes = zip.getInputStream(iconEntry).readBytes()
                val decoded = BitmapFactory.decodeByteArray(iconBytes, 0, iconBytes.size)
                assertNotNull("Icon $path must decode as valid PNG bitmap", decoded)
                assertEquals(px, decoded.width)
                assertEquals(px, decoded.height)
                decoded.recycle()
            }
        }

        // Verify with official Android SDK tools when available in container
        findSdkBuildTool("aapt2")?.let { aapt2 ->
            val (exit, badging) = runToolCommand(aapt2.absolutePath, "dump", "badging", outputApk.absolutePath)
            assertEquals("aapt2 dump badging failed:\n$badging", 0, exit)
            assertTrue(badging.contains("name='com.test.my_webapp'"))
            assertTrue(badging.contains("versionCode='7'"))
            assertTrue(badging.contains("versionName='2.5.1'"))
            assertTrue(badging.contains("application-label:'My Test WebApp'"))
        }

        findSdkBuildTool("apksigner")?.let { apksigner ->
            val (exit, verifyOut) = runToolCommand(apksigner.absolutePath, "verify", "--verbose", outputApk.absolutePath)
            assertEquals("apksigner verify failed:\n$verifyOut", 0, exit)
            assertTrue(verifyOut.contains("Verifies"))
        }

        findSdkBuildTool("zipalign")?.let { zipalign ->
            val (exit, alignOut) = runToolCommand(zipalign.absolutePath, "-c", "-v", "4", outputApk.absolutePath)
            assertEquals("zipalign -c -v 4 failed:\n$alignOut", 0, exit)
        }
    }

    @Test
    fun buildsValidApkFromNestedZipBundleAndBlocksZipSlipEntries() = runTest {
        assertNull(HtmlToApkBuilder.sanitizeZipEntryPath("../evil.txt"))
        assertNull(HtmlToApkBuilder.sanitizeZipEntryPath("dist/../../etc/passwd"))
        assertEquals("dist/index.html", HtmlToApkBuilder.sanitizeZipEntryPath("/dist/index.html"))

        val bundleZip = tempFolder.newFile("site_bundle.zip")
        ZipOutputStream(FileOutputStream(bundleZip)).use { zos ->
            zos.putNextEntry(ZipEntry("dist/index.html"))
            zos.write("<html><link rel='stylesheet' href='style.css'><body><h1>Bundle App</h1></body></html>".toByteArray())
            zos.closeEntry()

            zos.putNextEntry(ZipEntry("dist/style.css"))
            zos.write("body { background: #121212; }".toByteArray())
            zos.closeEntry()

            zos.putNextEntry(ZipEntry("../traversal_attack.txt"))
            zos.write("malicious".toByteArray())
            zos.closeEntry()
        }

        val outputApk = tempFolder.newFile("BundleWebApp.apk")
        val result = HtmlToApkBuilder.buildApkArchive(
            templateApkBytes = loadTemplateApkBytes(),
            source = HtmlSourceInput.ZipBundle("site_bundle.zip", bundleZip),
            iconRawBytes = null,
            config = HtmlToApkConfig(
                appName = "Bundle WebApp",
                packageName = "com.arwora.bundle_site",
                versionCode = 2,
                versionName = "1.2.0"
            ),
            outputSignedApk = outputApk,
            workDir = tempFolder.newFolder("work_zip")
        )

        assertTrue("ZIP bundle build failed: ${result.errorMessage}", result.success)
        ZipFile(outputApk).use { zip ->
            // Unwrapped dist/ folder cleanly into assets/www/
            assertNotNull(zip.getEntry("assets/www/index.html"))
            assertNotNull(zip.getEntry("assets/www/style.css"))
            // Malicious Zip Slip path must be rejected
            val allNames = zip.entries().toList().map { it.name }
            assertFalse(allNames.any { it.contains("traversal_attack") })
        }

        findSdkBuildTool("apksigner")?.let { apksigner ->
            val (exit, verifyOut) = runToolCommand(apksigner.absolutePath, "verify", "--verbose", outputApk.absolutePath)
            assertEquals("apksigner verify failed:\n$verifyOut", 0, exit)
        }
    }

    @Test
    fun buildsValidApkFromNestedAssetsWwwAndUppercaseIndexHtml() = runTest {
        val bundleZip = tempFolder.newFile("exported_assets.zip")
        ZipOutputStream(FileOutputStream(bundleZip)).use { zos ->
            zos.putNextEntry(ZipEntry("assets/www/Index.html"))
            zos.write("<html><body><h1>Normalized Entry</h1></body></html>".toByteArray())
            zos.closeEntry()
        }

        val outputApk = tempFolder.newFile("NormalizedEntry.apk")
        val result = HtmlToApkBuilder.buildApkArchive(
            templateApkBytes = loadTemplateApkBytes(),
            source = HtmlSourceInput.ZipBundle("exported_assets.zip", bundleZip),
            iconRawBytes = null,
            config = HtmlToApkConfig(
                appName = "Normalized App",
                packageName = "com.arwora.normalized"
            ),
            outputSignedApk = outputApk,
            workDir = tempFolder.newFolder("work_norm")
        )

        assertTrue("Build should succeed: ${result.errorMessage}", result.success)
        val sigSummary = ApkSignerHelper.verifyApkSignatures(outputApk)
        assertTrue(sigSummary.isVerified && sigSummary.v1Verified && sigSummary.v2Verified)
        ZipFile(outputApk).use { zip ->
            val entry = zip.getEntry("assets/www/index.html")
            assertNotNull("Expected assets/www/index.html entry", entry)
            assertTrue(zip.getInputStream(entry).readBytes().decodeToString().contains("Normalized Entry"))
        }
    }
}
