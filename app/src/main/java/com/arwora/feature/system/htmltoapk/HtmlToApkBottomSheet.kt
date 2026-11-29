package com.arwora.feature.system.htmltoapk

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Android
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material.icons.filled.Html
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.Tag
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import coil.compose.AsyncImage
import com.arwora.ui.components.ArworaAnimatedSwitch
import com.arwora.ui.components.ArworaDesignTokens
import com.arwora.ui.components.ExpressiveCompactLoadingIndicator
import com.arwora.ui.components.ExpressiveWavyLinearProgressIndicator
import com.arwora.utils.SoundEffectManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.File
import java.util.zip.ZipInputStream

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HtmlToApkBottomSheet(
    visible: Boolean,
    onDismissRequest: () -> Unit
) {
    if (!visible) return

    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()

    // Source & configuration states
    var selectedHtmlUri by remember { mutableStateOf<Uri?>(null) }
    var selectedHtmlFileName by remember { mutableStateOf<String?>(null) }
    var selectedHtmlContent by remember { mutableStateOf<String?>(null) }
    var htmlFileSizeText by remember { mutableStateOf<String?>(null) }
    var isZipBundle by remember { mutableStateOf(false) }

    var selectedLogoUri by remember { mutableStateOf<Uri?>(null) }
    var apkName by remember { mutableStateOf("My Web App") }
    var packageName by remember { mutableStateOf("com.arwora.htmlapp") }
    var versionName by remember { mutableStateOf("1.0.0") }
    var versionCodeText by remember { mutableStateOf("1") }

    // Runtime WebView toggles
    var enableJs by remember { mutableStateOf(true) }
    var enableDomStorage by remember { mutableStateOf(true) }
    var fullScreenMode by remember { mutableStateOf(false) }
    var showCodePreview by remember { mutableStateOf(false) }

    // Build pipeline states
    var isBuilding by remember { mutableStateOf(false) }
    var buildProgress by remember { mutableFloatStateOf(0f) }
    var buildStatusText by remember { mutableStateOf("") }
    var currentStage by remember { mutableStateOf<ApkBuildStage?>(null) }
    val buildLogs = remember { mutableStateListOf<String>() }
    var buildResult by remember { mutableStateOf<HtmlToApkResult?>(null) }
    var buildErrorText by remember { mutableStateOf<String?>(null) }
    var generatedApkFile by remember { mutableStateOf<File?>(null) }
    var showPreviewModal by remember { mutableStateOf(false) }

    val resolvedPackagePreview = remember(packageName, apkName) {
        AxmlEditor.sanitizePackageName(packageName, apkName)
    }

    // HTML / ZIP Source Picker Launcher
    val htmlPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        if (uri != null) {
            selectedHtmlUri = uri
            buildErrorText = null
            val fileName = getFileNameFromUri(context, uri) ?: "index.html"
            selectedHtmlFileName = fileName

            coroutineScope.launch {
                val loaded = withContext(Dispatchers.IO) {
                    runCatching {
                        context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                    }.getOrNull()
                }
                if (loaded != null) {
                    htmlFileSizeText = formatFileSize(loaded.size.toLong())
                    val looksZip = fileName.lowercase().endsWith(".zip") ||
                        (loaded.size >= 4 && loaded[0] == 0x50.toByte() && loaded[1] == 0x4B.toByte())
                    isZipBundle = looksZip
                    selectedHtmlContent = when {
                        looksZip -> extractZipPreviewHtml(loaded)
                        loaded.size < 200 * 1024 -> String(loaded, Charsets.UTF_8)
                        else -> "/* HTML file size: ${formatFileSize(loaded.size.toLong())} */"
                    }
                    if (looksZip) {
                        showCodePreview = false
                    }
                }
            }
            SoundEffectManager.playClick()
        }
    }

    // Logo Image Picker Launcher (Zero-permission Photo Picker)
    val logoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri: Uri? ->
        if (uri != null) {
            selectedLogoUri = uri
            SoundEffectManager.playClick()
        }
    }

    ModalBottomSheet(
        onDismissRequest = {
            if (!isBuilding) onDismissRequest()
        },
        containerColor = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .verticalScroll(rememberScrollState())
        ) {
            // Header Row
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(MaterialTheme.colorScheme.primaryContainer),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.Code,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.size(24.dp)
                        )
                    }

                    Column {
                        Text(
                            text = "Html To Apk",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "Package HTML or ZIP bundles into signed Android APKs",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                IconButton(
                    onClick = { if (!isBuilding) onDismissRequest() },
                    enabled = !isBuilding,
                    modifier = Modifier.testTag("html_to_apk_close_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Close",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            HorizontalDivider(
                modifier = Modifier.padding(vertical = 12.dp),
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
            )

            // Section 1: HTML or ZIP Source Upload
            Text(
                text = "HTML / Web Bundle Source",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(bottom = 8.dp)
            )

            Card(
                onClick = {
                    if (!isBuilding) {
                        htmlPickerLauncher.launch("*/*")
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("html_to_apk_source_card"),
                shape = ArworaDesignTokens.CardShape,
                colors = CardDefaults.cardColors(
                    containerColor = if (selectedHtmlUri != null) {
                        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.22f)
                    } else {
                        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
                    }
                ),
                border = BorderStroke(
                    width = 1.dp,
                    color = if (selectedHtmlUri != null) {
                        MaterialTheme.colorScheme.primary.copy(alpha = 0.65f)
                    } else {
                        MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)
                    }
                )
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp)
                ) {
                    if (selectedHtmlUri == null) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(14.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(46.dp)
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Default.UploadFile,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(24.dp)
                                )
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Upload HTML or ZIP Project",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = "Select .html, .htm, or .zip web project bundle",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Button(
                                onClick = { if (!isBuilding) htmlPickerLauncher.launch("*/*") },
                                shape = RoundedCornerShape(12.dp),
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                                modifier = Modifier.testTag("html_to_apk_browse_button")
                            ) {
                                Text("Browse", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                            }
                        }
                    } else {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(42.dp)
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(MaterialTheme.colorScheme.primary),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = if (isZipBundle) Icons.Default.FolderZip else Icons.Default.Html,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onPrimary,
                                        modifier = Modifier.size(24.dp)
                                    )
                                }
                                Column {
                                    Text(
                                        text = selectedHtmlFileName ?: "index.html",
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = buildString {
                                            append(htmlFileSizeText ?: "Source Loaded")
                                            append(if (isZipBundle) " • ZIP Web Bundle" else " • HTML Document")
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.primary,
                                        fontWeight = FontWeight.Medium
                                    )
                                }
                            }

                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                if (!isZipBundle && !selectedHtmlContent.isNullOrBlank()) {
                                    IconButton(
                                        onClick = { showCodePreview = !showCodePreview },
                                        modifier = Modifier.size(40.dp)
                                    ) {
                                        Icon(
                                            imageVector = if (showCodePreview) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                            contentDescription = "Toggle Code Preview",
                                            tint = MaterialTheme.colorScheme.primary
                                        )
                                    }
                                }

                                IconButton(
                                    onClick = {
                                        if (!isBuilding) {
                                            selectedHtmlUri = null
                                            selectedHtmlFileName = null
                                            selectedHtmlContent = null
                                            htmlFileSizeText = null
                                            isZipBundle = false
                                            showCodePreview = false
                                            buildResult = null
                                            generatedApkFile = null
                                            buildErrorText = null
                                        }
                                    },
                                    enabled = !isBuilding,
                                    modifier = Modifier.size(40.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.DeleteOutline,
                                        contentDescription = "Remove File",
                                        tint = MaterialTheme.colorScheme.error
                                    )
                                }
                            }
                        }

                        if (showCodePreview && !selectedHtmlContent.isNullOrBlank()) {
                            Spacer(modifier = Modifier.height(10.dp))
                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(max = 140.dp),
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.surface,
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.25f))
                            ) {
                                Text(
                                    text = selectedHtmlContent!!.take(800) + if (selectedHtmlContent!!.length > 800) "\n..." else "",
                                    style = MaterialTheme.typography.bodySmall.copy(
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 11.sp
                                    ),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier
                                        .padding(10.dp)
                                        .verticalScroll(rememberScrollState())
                                )
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            // Section 2: APK Logo Upload
            Text(
                text = "APK App Logo / Icon",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(bottom = 8.dp)
            )

            Card(
                onClick = {
                    if (!isBuilding) {
                        logoPickerLauncher.launch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                        )
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("html_to_apk_logo_card"),
                shape = ArworaDesignTokens.CardShape,
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
                ),
                border = BorderStroke(
                    width = 1.dp,
                    color = MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)
                )
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        if (selectedLogoUri != null) {
                            AsyncImage(
                                model = selectedLogoUri,
                                contentDescription = "Custom Logo",
                                modifier = Modifier
                                    .size(52.dp)
                                    .clip(RoundedCornerShape(14.dp))
                                    .border(
                                        width = 1.dp,
                                        color = MaterialTheme.colorScheme.primary,
                                        shape = RoundedCornerShape(14.dp)
                                    )
                            )
                        } else {
                            Box(
                                modifier = Modifier
                                    .size(52.dp)
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(MaterialTheme.colorScheme.primaryContainer),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Android,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier.size(28.dp)
                                )
                            }
                        }

                        Column {
                            Text(
                                text = if (selectedLogoUri != null) "Custom Logo Ready" else "Upload Custom APK Logo",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = if (selectedLogoUri != null) {
                                    "Auto-resized to mdpi..xxxhdpi launcher icons"
                                } else {
                                    "PNG/JPG recommended (512x512)"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    if (selectedLogoUri != null) {
                        IconButton(
                            onClick = { if (!isBuilding) selectedLogoUri = null },
                            enabled = !isBuilding
                        ) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = "Remove logo",
                                tint = MaterialTheme.colorScheme.error
                            )
                        }
                    } else {
                        OutlinedButton(
                            onClick = {
                                if (!isBuilding) {
                                    logoPickerLauncher.launch(
                                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                    )
                                }
                            },
                            shape = RoundedCornerShape(12.dp),
                            enabled = !isBuilding
                        ) {
                            Text("Select Image", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            // Section 3: Package & Version Configuration
            Text(
                text = "Package Configuration",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(bottom = 8.dp)
            )

            OutlinedTextField(
                value = apkName,
                onValueChange = { apkName = it },
                label = { Text("App Name") },
                placeholder = { Text("e.g. My Web App") },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Default.Apps,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                },
                trailingIcon = {
                    if (apkName.isNotEmpty() && !isBuilding) {
                        IconButton(onClick = { apkName = "" }) {
                            Icon(Icons.Default.Clear, contentDescription = "Clear app name")
                        }
                    }
                },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("html_to_apk_name_input"),
                shape = RoundedCornerShape(14.dp),
                enabled = !isBuilding
            )

            Spacer(modifier = Modifier.height(12.dp))

            OutlinedTextField(
                value = packageName,
                onValueChange = { input ->
                    packageName = input.lowercase().replace(" ", "")
                },
                label = { Text("Package Name") },
                placeholder = { Text("e.g. com.arwora.myapp") },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Default.Dns,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                },
                trailingIcon = {
                    if (packageName.isNotEmpty() && !isBuilding) {
                        IconButton(onClick = { packageName = "" }) {
                            Icon(Icons.Default.Clear, contentDescription = "Clear package name")
                        }
                    }
                },
                supportingText = {
                    Text("Manifest Application ID: $resolvedPackagePreview")
                },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("html_to_apk_package_input"),
                shape = RoundedCornerShape(14.dp),
                enabled = !isBuilding
            )

            Spacer(modifier = Modifier.height(12.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedTextField(
                    value = versionName,
                    onValueChange = { versionName = it },
                    label = { Text("Version Name") },
                    placeholder = { Text("1.0.0") },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Default.Tag,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                    },
                    singleLine = true,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("html_to_apk_version_name_input"),
                    shape = RoundedCornerShape(14.dp),
                    enabled = !isBuilding
                )

                OutlinedTextField(
                    value = versionCodeText,
                    onValueChange = { input ->
                        versionCodeText = input.filter { it.isDigit() }.take(6)
                    },
                    label = { Text("Version Code") },
                    placeholder = { Text("1") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("html_to_apk_version_code_input"),
                    shape = RoundedCornerShape(14.dp),
                    enabled = !isBuilding
                )
            }

            Spacer(modifier = Modifier.height(14.dp))

            // Runtime Settings Card (uniform 1dp outline)
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = ArworaDesignTokens.CardShape,
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.25f),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.3f))
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Text(
                        text = "WebView Runtime Settings",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Spacer(modifier = Modifier.height(8.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Enable JavaScript Engine",
                            style = MaterialTheme.typography.bodyMedium
                        )
                        ArworaAnimatedSwitch(
                            checked = enableJs,
                            onCheckedChange = { enableJs = it },
                            enabled = !isBuilding
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Enable DOM Storage & Caching",
                            style = MaterialTheme.typography.bodyMedium
                        )
                        ArworaAnimatedSwitch(
                            checked = enableDomStorage,
                            onCheckedChange = { enableDomStorage = it },
                            enabled = !isBuilding
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Fullscreen Web View Mode",
                            style = MaterialTheme.typography.bodyMedium
                        )
                        ArworaAnimatedSwitch(
                            checked = fullScreenMode,
                            onCheckedChange = { fullScreenMode = it },
                            enabled = !isBuilding
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            // Step-by-step Build Progress & Logs Card
            if (isBuilding || buildLogs.isNotEmpty()) {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("html_to_apk_progress_card"),
                    shape = ArworaDesignTokens.CardShape,
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
                    ),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.45f))
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            if (isBuilding) {
                                ExpressiveCompactLoadingIndicator(size = 18.dp)
                            } else {
                                Icon(
                                    imageVector = if (buildErrorText != null) Icons.Default.ErrorOutline else Icons.Default.CheckCircle,
                                    contentDescription = null,
                                    tint = if (buildErrorText != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                            Text(
                                text = buildStatusText.ifBlank { "APK Build Pipeline" },
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = if (buildErrorText != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                            )
                        }

                        ExpressiveWavyLinearProgressIndicator(
                            progress = buildProgress,
                            modifier = Modifier.fillMaxWidth(),
                            color = MaterialTheme.colorScheme.primary,
                            trackColor = MaterialTheme.colorScheme.surfaceVariant,
                            height = 10.dp
                        )

                        val stageOrder = ApkBuildStage.entries
                        val activeIdx = currentStage?.ordinal ?: -1
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            stageOrder.forEachIndexed { idx, stage ->
                                val completed = !isBuilding && buildErrorText == null && buildResult?.success == true ||
                                    idx < activeIdx ||
                                    (stage == ApkBuildStage.READY_TO_INSTALL && currentStage == stage)
                                val isCurrent = isBuilding && idx == activeIdx
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Icon(
                                        imageVector = if (completed) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked,
                                        contentDescription = null,
                                        tint = when {
                                            completed -> MaterialTheme.colorScheme.primary
                                            isCurrent -> MaterialTheme.colorScheme.secondary
                                            else -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                                        },
                                        modifier = Modifier.size(15.dp)
                                    )
                                    Text(
                                        text = stage.title,
                                        style = MaterialTheme.typography.bodySmall,
                                        fontWeight = if (completed || isCurrent) FontWeight.SemiBold else FontWeight.Normal,
                                        color = if (completed || isCurrent) {
                                            MaterialTheme.colorScheme.onSurface
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        }
                                    )
                                }
                            }
                        }

                        if (buildLogs.isNotEmpty()) {
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.surface,
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.25f))
                            ) {
                                Column(modifier = Modifier.padding(10.dp)) {
                                    buildLogs.takeLast(6).forEach { line ->
                                        Text(
                                            text = "• $line",
                                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                Spacer(modifier = Modifier.height(14.dp))
            }

            // Error Card
            if (buildErrorText != null && !isBuilding) {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("html_to_apk_error_card"),
                    shape = ArworaDesignTokens.CardShape,
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.35f)
                    ),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.7f))
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.ErrorOutline,
                            contentDescription = "Build Error",
                            tint = MaterialTheme.colorScheme.error
                        )
                        Text(
                            text = buildErrorText!!,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer
                        )
                    }
                }
                Spacer(modifier = Modifier.height(14.dp))
            }

            // Success & Install Card
            if (generatedApkFile != null && buildResult?.success == true && !isBuilding) {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("html_to_apk_success_card"),
                    shape = ArworaDesignTokens.CardShape,
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.38f)
                    ),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.CheckCircle,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(28.dp)
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "APK Built & Signed (V1+V2+V3)",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer
                                )
                                Text(
                                    text = "${buildResult!!.sanitizedPackageName} • ${formatFileSize(buildResult!!.sizeBytes)}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = buildResult!!.downloadPathDisplay ?: generatedApkFile!!.absolutePath,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(14.dp))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedButton(
                                onClick = {
                                    showPreviewModal = true
                                    SoundEffectManager.playClick()
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("html_to_apk_preview_button"),
                                shape = RoundedCornerShape(12.dp)
                            ) {
                                Text("Preview", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                            }

                            Button(
                                onClick = {
                                    launchApkInstaller(context, generatedApkFile!!)
                                    SoundEffectManager.playClick()
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("html_to_apk_install_button"),
                                shape = RoundedCornerShape(12.dp)
                            ) {
                                Text("Install APK", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                            }
                        }
                    }
                }
                Spacer(modifier = Modifier.height(16.dp))
            }

            // Primary Action Button (Clean bold label without leading sparkles/emojis per AGENTS.md)
            Button(
                onClick = {
                    val uri = selectedHtmlUri
                    if (uri == null) {
                        Toast.makeText(context, "Please select an HTML or ZIP file first", Toast.LENGTH_SHORT).show()
                        return@Button
                    }
                    if (apkName.isBlank()) {
                        Toast.makeText(context, "Please enter an App name", Toast.LENGTH_SHORT).show()
                        return@Button
                    }
                    val parsedVersionCode = versionCodeText.toIntOrNull()?.coerceAtLeast(1) ?: 1

                    SoundEffectManager.playClick()
                    coroutineScope.launch {
                        isBuilding = true
                        buildErrorText = null
                        buildResult = null
                        generatedApkFile = null
                        currentStage = ApkBuildStage.INJECTING_HTML
                        buildProgress = ApkBuildStage.INJECTING_HTML.progress
                        buildStatusText = "Starting APK build..."
                        buildLogs.clear()

                        val result = HtmlToApkBuilder.buildFromUris(
                            context = context,
                            htmlUri = uri,
                            logoUri = selectedLogoUri,
                            config = HtmlToApkConfig(
                                appName = apkName.trim(),
                                packageName = resolvedPackagePreview,
                                versionCode = parsedVersionCode,
                                versionName = versionName.trim().ifEmpty { "1.0.0" },
                                enableJs = enableJs,
                                enableDomStorage = enableDomStorage,
                                fullScreenMode = fullScreenMode
                            ),
                            onProgress = { stage, message ->
                                withContext(Dispatchers.Main) {
                                    currentStage = stage
                                    buildProgress = stage.progress
                                    buildStatusText = message
                                    if (buildLogs.lastOrNull() != message) {
                                        buildLogs.add(message)
                                    }
                                }
                            }
                        )

                        isBuilding = false
                        if (result.success && result.installableApkFile != null && result.sizeBytes > 0L) {
                            buildResult = result
                            generatedApkFile = result.installableApkFile
                            buildProgress = 1.0f
                            buildStatusText = "APK Ready (${formatFileSize(result.sizeBytes)})"
                            Toast.makeText(
                                context,
                                "APK built: ${result.installableApkFile.name}",
                                Toast.LENGTH_LONG
                            ).show()
                            launchApkInstaller(context, result.installableApkFile)
                        } else {
                            buildErrorText = result.errorMessage ?: "APK generation failed."
                            buildStatusText = "Build Failed"
                            Toast.makeText(context, buildErrorText, Toast.LENGTH_LONG).show()
                        }
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp)
                    .testTag("html_to_apk_build_button"),
                shape = RoundedCornerShape(16.dp),
                enabled = !isBuilding
            ) {
                Text(
                    text = if (isBuilding) "Building APK..." else "Build APK",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
            }

            Spacer(modifier = Modifier.height(28.dp))
        }
    }

    // Embedded Web App Live Preview Modal
    if (showPreviewModal && selectedHtmlUri != null) {
        Dialog(
            onDismissRequest = { showPreviewModal = false },
            properties = DialogProperties(usePlatformDefaultWidth = false)
        ) {
            Surface(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(16.dp),
                shape = RoundedCornerShape(24.dp),
                color = MaterialTheme.colorScheme.surface,
                tonalElevation = 8.dp
            ) {
                Column(modifier = Modifier.fillMaxSize()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(MaterialTheme.colorScheme.surfaceVariant)
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.PhoneAndroid,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary
                            )
                            Column {
                                Text(
                                    text = "$apkName (Live Preview)",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = resolvedPackagePreview,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }

                        IconButton(onClick = { showPreviewModal = false }) {
                            Icon(Icons.Default.Close, contentDescription = "Close preview")
                        }
                    }

                    Box(modifier = Modifier.weight(1f)) {
                        AndroidView(
                            factory = { ctx ->
                                WebView(ctx).apply {
                                    settings.javaScriptEnabled = enableJs
                                    settings.domStorageEnabled = enableDomStorage
                                    settings.allowFileAccess = true
                                    settings.allowContentAccess = true
                                    webViewClient = WebViewClient()

                                    val htmlStr = selectedHtmlContent ?: runCatching {
                                        ctx.contentResolver.openInputStream(selectedHtmlUri!!)?.use {
                                            it.bufferedReader().readText()
                                        }
                                    }.getOrNull()

                                    if (!htmlStr.isNullOrBlank()) {
                                        loadDataWithBaseURL(null, htmlStr, "text/html", "UTF-8", null)
                                    } else {
                                        loadData(
                                            "<html><body style='font-family:sans-serif;padding:24px;'><h3>No HTML index preview available.</h3></body></html>",
                                            "text/html",
                                            "UTF-8"
                                        )
                                    }
                                }
                            },
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }
            }
        }
    }
}

private fun launchApkInstaller(context: Context, apkFile: File) {
    try {
        val apkUri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apkFile
        )
        val installIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(apkUri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(installIntent)
    } catch (e: Exception) {
        Toast.makeText(
            context,
            "APK saved: ${apkFile.name}",
            Toast.LENGTH_LONG
        ).show()
    }
}

private fun extractZipPreviewHtml(zipBytes: ByteArray): String? {
    return try {
        var fallbackHtml: String? = null
        ZipInputStream(ByteArrayInputStream(zipBytes)).use { zin ->
            var entry = zin.nextEntry
            while (entry != null) {
                if (!entry.isDirectory) {
                    val lower = entry.name.lowercase()
                    if (lower == "index.html" || lower.endsWith("/index.html")) {
                        return zin.readBytes().toString(Charsets.UTF_8)
                    }
                    if (fallbackHtml == null && (lower.endsWith(".html") || lower.endsWith(".htm"))) {
                        fallbackHtml = zin.readBytes().toString(Charsets.UTF_8)
                    }
                }
                entry = zin.nextEntry
            }
        }
        fallbackHtml
    } catch (_: Exception) {
        null
    }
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

private fun formatFileSize(bytes: Long): String {
    val kb = bytes / 1024.0
    val mb = kb / 1024.0
    return when {
        mb >= 1.0 -> "%.2f MB".format(mb)
        kb >= 1.0 -> "%.1f KB".format(kb)
        else -> "$bytes B"
    }
}
