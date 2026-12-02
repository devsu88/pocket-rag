package com.pocketrag.app.ui.settings

import android.Manifest
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.DriveFileMove
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Cancel
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Email
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderShared
import androidx.compose.material.icons.rounded.Gavel
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Policy
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pocketrag.app.BuildConfig
import com.pocketrag.app.ai.ModelFileState
import com.pocketrag.app.ai.ModelId
import com.pocketrag.app.ai.ModelRegistry
import com.pocketrag.app.ai.ModelSpec
import com.pocketrag.app.ai.ModelStorageLocation
import com.pocketrag.app.ai.SharedModelFolder
import com.pocketrag.app.domain.model.EmbeddingDimension
import com.pocketrag.app.ui.common.FormatUtils
import com.pocketrag.app.ui.common.ModelDownloadPromptDialogs

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    viewModel: SettingsViewModel,
    onNavigateBack: () -> Unit,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    var importTargetModelName by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingDimensionChange by remember { mutableStateOf<EmbeddingDimension?>(null) }
    var pendingSharedDeleteModel by remember { mutableStateOf<ModelSpec?>(null) }
    var showClearIndexDialog by remember { mutableStateOf(false) }
    var showBucketsDialog by remember { mutableStateOf(false) }
    var showGemmaTermsDialog by remember { mutableStateOf(false) }
    var showLicensesDialog by remember { mutableStateOf(false) }

    val hasAuthError = uiState.modelStates.values.any { state ->
        state is ModelFileState.Error &&
            (state.message.contains("401") || state.message.contains("403"))
    }
    var showAdvancedHfToken by rememberSaveable(hasAuthError) {
        mutableStateOf(hasAuthError || uiState.preferences.huggingFaceToken.isNotBlank())
    }
    var hfTokenInput by remember(uiState.preferences.huggingFaceToken) {
        mutableStateOf(uiState.preferences.huggingFaceToken)
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.refreshSharedFolderState()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    val legacyWriteStorageLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) {
        viewModel.refreshSharedFolderState()
    }

    val modelImportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        val target = importTargetModelName?.let { runCatching { ModelId.valueOf(it) }.getOrNull() }
        if (uri != null && target != null) {
            viewModel.importModel(target, uri)
        }
        importTargetModelName = null
    }

    val safFolderLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree(),
    ) { uri ->
        if (uri != null) {
            viewModel.addSafFolder(uri)
        }
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) {
        viewModel.refreshNotificationPermission()
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Settings & Index") },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = "Back",
                        )
                    }
                },
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            // 1. Local Models Management
            SectionHeader("Local AI Models")
            SharedModelsFolderCard(
                sharedFolderPath = uiState.sharedFolderDisplayPath,
                supportsAllFilesAccess = uiState.supportsAllFilesAccess,
                hasDirectAccess = uiState.hasSharedFolderDirectAccess,
                onRequestDirectAccess = {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        val appIntent = Intent(
                            Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                            Uri.parse("package:${context.packageName}"),
                        )
                        val fallbackIntent = Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
                        runCatching { context.startActivity(appIntent) }
                            .onFailure { runCatching { context.startActivity(fallbackIntent) } }
                    } else {
                        legacyWriteStorageLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                    }
                },
                onRescan = viewModel::refreshSharedFolderState,
            )

            if (!uiState.deviceRamInfo.isRecommendedForRag) {
                Surface(
                    color = MaterialTheme.colorScheme.tertiaryContainer,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Memory,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onTertiaryContainer,
                            modifier = Modifier.size(20.dp),
                        )
                        Spacer(Modifier.width(10.dp))
                        Text(
                            text = "Detected ${uiState.deviceRamInfo.formattedTotalRam()} RAM. EmbeddingGemma 2 search runs well; Gemma 4 E2B Q&A works best on 8 GB+ RAM devices.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onTertiaryContainer,
                        )
                    }
                }
            }

            ModelRegistry.all.forEach { spec ->
                val state = uiState.modelStates[spec.id] ?: ModelFileState.NotDownloaded
                ModelManagementCard(
                    spec = spec,
                    state = state,
                    onDownload = { viewModel.requestModelDownload(spec.id) },
                    onCancel = { viewModel.cancelDownload(spec.id) },
                    onImport = {
                        importTargetModelName = spec.id.name
                        modelImportLauncher.launch(arrayOf("*/*"))
                    },
                    onMoveToShared = { viewModel.moveModelToSharedFolder(spec.id) },
                    onDelete = {
                        if (state is ModelFileState.Ready && state.location == ModelStorageLocation.SHARED_DOWNLOADS) {
                            pendingSharedDeleteModel = spec
                        } else {
                            viewModel.deleteModel(spec.id)
                        }
                    },
                )
            }

            // Collapsible Advanced Hugging Face Token card (not needed for default public downloads)
            ElevatedCard(shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { showAdvancedHfToken = !showAdvancedHfToken },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Advanced: Hugging Face Token (Optional)",
                                style = MaterialTheme.typography.titleSmall,
                            )
                            Text(
                                text = "Not required for default models; only needed if downloading gated repos.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Icon(
                            imageVector = if (showAdvancedHfToken) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                            contentDescription = if (showAdvancedHfToken) "Collapse" else "Expand",
                        )
                    }
                    if (showAdvancedHfToken) {
                        Spacer(Modifier.height(10.dp))
                        Text(
                            text = "Encrypted on-device via Android Keystore (AES-GCM) and sent only over HTTPS to huggingface.co.",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(8.dp))
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            OutlinedTextField(
                                value = hfTokenInput,
                                onValueChange = { hfTokenInput = it },
                                placeholder = { Text("hf_...") },
                                singleLine = true,
                                visualTransformation = PasswordVisualTransformation(),
                                modifier = Modifier.weight(1f),
                            )
                            FilledTonalButton(onClick = { viewModel.saveHuggingFaceToken(hfTokenInput) }) {
                                Text("Save")
                            }
                        }
                    }
                }
            }

            // 2. Index & Storage Dashboard
            SectionHeader("Index & Storage Dashboard")
            ElevatedCard(shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        StatMetric("Total Items", "%,d".format(uiState.stats.totalCount))
                        StatMetric("Photos", "%,d".format(uiState.stats.imageCount))
                        StatMetric("OCR", "%,d".format(uiState.stats.screenshotOcrCount))
                        StatMetric("Docs", "%,d".format(uiState.stats.documentChunkCount))
                    }
                    Spacer(Modifier.height(12.dp))
                    Text(
                        text = "Local SQLite Vector DB size: ${FormatUtils.formatBytes(uiState.stats.dbSizeBytes)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(14.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        FilledTonalButton(
                            onClick = viewModel::reindexAll,
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Re-index all")
                        }
                        OutlinedButton(
                            onClick = { showClearIndexDialog = true },
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Rounded.Delete, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Clear index")
                        }
                    }
                }
            }

            // 3. Sources & Folders
            SectionHeader("Sources & Folders")
            ElevatedCard(shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp)) {
                    ToggleRow(
                        title = "Auto-index Photo Gallery",
                        subtitle = if (uiState.preferences.selectedMediaBuckets.isEmpty()) {
                            "Indexing all photo folders"
                        } else {
                            "${uiState.preferences.selectedMediaBuckets.size} selected folders"
                        },
                        checked = uiState.preferences.photoAutoIndexEnabled,
                        onCheckedChange = viewModel::setPhotoAutoIndex,
                    )
                    if (uiState.hasPhotoPermission && uiState.availableBuckets.isNotEmpty()) {
                        Spacer(Modifier.height(6.dp))
                        OutlinedButton(
                            onClick = {
                                viewModel.refreshBuckets()
                                showBucketsDialog = true
                            },
                        ) {
                            Text("Select MediaStore Photo Folders (${uiState.availableBuckets.size})")
                        }
                    }

                    HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Document Folders (SAF)",
                                style = MaterialTheme.typography.titleSmall,
                            )
                            Text(
                                text = "PDF, TXT, and Markdown files indexed locally",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        FilledTonalButton(onClick = { safFolderLauncher.launch(null) }) {
                            Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Add")
                        }
                    }

                    Spacer(Modifier.height(8.dp))
                    if (uiState.preferences.safFolderUris.isEmpty()) {
                        Text(
                            text = "No document folders added yet.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        uiState.preferences.safFolderUris.forEach { uriStr ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Folder,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(20.dp),
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = FormatUtils.resolveSafFolderName(context, uriStr),
                                    style = MaterialTheme.typography.bodyMedium,
                                    modifier = Modifier.weight(1f),
                                )
                                IconButton(onClick = { viewModel.removeSafFolder(uriStr) }) {
                                    Icon(Icons.Rounded.Delete, contentDescription = "Remove folder")
                                }
                            }
                        }
                    }
                }
            }

            // 4. Performance Optimization
            SectionHeader("Performance Optimization")
            ElevatedCard(shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        text = "Matryoshka Vector Dimensions",
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = uiState.preferences.embeddingDimension.description,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(10.dp))

                    val options = EmbeddingDimension.entries
                    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                        options.forEachIndexed { index, dim ->
                            SegmentedButton(
                                selected = uiState.preferences.embeddingDimension == dim,
                                onClick = {
                                    if (dim != uiState.preferences.embeddingDimension) {
                                        pendingDimensionChange = dim
                                    }
                                },
                                shape = SegmentedButtonDefaults.itemShape(
                                    index = index,
                                    count = options.size,
                                ),
                            ) {
                                Text(
                                    text = when (dim) {
                                        EmbeddingDimension.COMPACT -> "128d"
                                        EmbeddingDimension.BALANCED -> "256d"
                                        EmbeddingDimension.HIGH_PRECISION -> "512d"
                                    },
                                )
                            }
                        }
                    }

                    HorizontalDivider(modifier = Modifier.padding(vertical = 14.dp))

                    ToggleRow(
                        title = "Index only while charging",
                        subtitle = "Conserve battery during large photo and PDF batches",
                        checked = uiState.preferences.indexOnlyWhileCharging,
                        onCheckedChange = viewModel::setIndexOnlyWhileCharging,
                    )

                    Spacer(Modifier.height(10.dp))

                    ToggleRow(
                        title = "Auto-OCR on screenshots and receipts",
                        subtitle = "Run on-device ML Kit OCR to index text inside screenshots",
                        checked = uiState.preferences.autoOcrScreenshots,
                        onCheckedChange = viewModel::setAutoOcrScreenshots,
                    )

                    HorizontalDivider(modifier = Modifier.padding(vertical = 14.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Notifications,
                            contentDescription = null,
                            tint = if (uiState.hasNotificationPermission) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            modifier = Modifier.size(20.dp),
                        )
                        Spacer(Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Background Indexing & Download Alerts",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                            )
                            Text(
                                text = if (uiState.hasNotificationPermission) {
                                    "Enabled • Indexing and model downloads continue if you close the app"
                                } else {
                                    "Allow notifications to track progress and get alerted when indexing or downloads finish"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (!uiState.hasNotificationPermission && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            Spacer(Modifier.width(8.dp))
                            FilledTonalButton(
                                onClick = {
                                    notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                },
                            ) {
                                Text("Enable")
                            }
                        }
                    }
                }
            }

            // 5. About, Privacy & Legal (Play Store & Gemma license compliance)
            SectionHeader("About, Privacy & Legal")
            ElevatedCard(shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Rounded.Info,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp),
                        )
                        Spacer(Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "PocketRAG v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
                                style = MaterialTheme.typography.titleSmall,
                            )
                            Text(
                                text = "${BuildConfig.DISTRIBUTION_CHANNEL} • Device RAM: ${uiState.deviceRamInfo.formattedTotalRam()}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }

                    HorizontalDivider(modifier = Modifier.padding(vertical = 10.dp))

                    LegalActionRow(
                        icon = Icons.Rounded.Policy,
                        title = "Privacy Policy",
                        subtitle = "Zero cloud upload of photos, documents, OCR, or prompts",
                        onClick = { openExternalUrl(context, BuildConfig.PRIVACY_POLICY_URL) },
                    )
                    HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                    LegalActionRow(
                        icon = Icons.Rounded.Gavel,
                        title = "Gemma Terms & Prohibited Use Policy",
                        subtitle = "Google Gemma license terms & safety guidelines",
                        onClick = { showGemmaTermsDialog = true },
                    )
                    HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                    LegalActionRow(
                        icon = Icons.Rounded.Info,
                        title = "Open-Source Licenses",
                        subtitle = "LiteRT-LM, Jetpack Compose, Hilt, Room, Coil, PDFBox, ML Kit",
                        onClick = { showLicensesDialog = true },
                    )
                    HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                    LegalActionRow(
                        icon = Icons.Rounded.Email,
                        title = "Contact Support",
                        subtitle = BuildConfig.SUPPORT_EMAIL,
                        onClick = {
                            openExternalUrl(
                                context,
                                "mailto:${BuildConfig.SUPPORT_EMAIL}?subject=${Uri.encode("PocketRAG Support (v${BuildConfig.VERSION_NAME})")}",
                            )
                        },
                    )
                }
            }

            Spacer(Modifier.height(24.dp))
        }
    }

    ModelDownloadPromptDialogs(
        prompt = uiState.pendingDownloadPrompt,
        onDismiss = viewModel::dismissDownloadPrompt,
        onAcceptGemmaTerms = viewModel::acceptGemmaTermsAndDownload,
        onProceedLowRam = viewModel::proceedAfterLowRamAdvisory,
        onDownloadOnMobileData = { id -> viewModel.confirmDownloadNetwork(id, requireUnmetered = false) },
        onWaitForWifi = { id -> viewModel.confirmDownloadNetwork(id, requireUnmetered = true) },
    )

    if (showGemmaTermsDialog) {
        AlertDialog(
            onDismissRequest = { showGemmaTermsDialog = false },
            title = { Text("Gemma Terms & Prohibited Use") },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    Text(
                        text = "PocketRAG uses Google's Gemma open models (EmbeddingGemma 2 and Gemma 4 E2B) executed locally via Google AI Edge LiteRT-LM.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = "Gemma is provided under and subject to the Gemma Terms of Use found at ai.google.dev/gemma/terms and the Gemma Prohibited Use Policy at ai.google.dev/gemma/prohibited_use_policy. You may not use Gemma models to generate illegal, hateful, harassing, sexually explicit, dangerous, or malicious content, or attempt to circumvent safety guardrails.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = { openExternalUrl(context, "https://ai.google.dev/gemma/terms") },
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("Gemma Terms", maxLines = 1)
                        }
                        OutlinedButton(
                            onClick = { openExternalUrl(context, "https://ai.google.dev/gemma/prohibited_use_policy") },
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("Use Policy", maxLines = 1)
                        }
                    }
                }
            },
            confirmButton = {
                Button(onClick = { showGemmaTermsDialog = false }) {
                    Text("Close")
                }
            },
        )
    }

    if (showLicensesDialog) {
        AlertDialog(
            onDismissRequest = { showLicensesDialog = false },
            title = { Text("Open-Source Licenses") },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "PocketRAG is built with the following libraries and models:",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    LicenseEntry("Google AI Edge LiteRT-LM", "Apache License 2.0")
                    LicenseEntry("Google Gemma Models (EmbeddingGemma 2, Gemma 4 E2B)", "Gemma Terms of Use")
                    LicenseEntry("AndroidX / Jetpack Compose / Room / WorkManager / DataStore", "Apache License 2.0")
                    LicenseEntry("Dagger Hilt", "Apache License 2.0")
                    LicenseEntry("Kotlin & Kotlinx Coroutines", "Apache License 2.0")
                    LicenseEntry("Coil Image Loader", "Apache License 2.0")
                    LicenseEntry("PDFBox-Android (TomRoush)", "Apache License 2.0")
                    LicenseEntry("Google ML Kit Text Recognition", "Google APIs Terms of Service")
                }
            },
            confirmButton = {
                Button(onClick = { showLicensesDialog = false }) {
                    Text("Close")
                }
            },
        )
    }

    pendingSharedDeleteModel?.let { targetSpec ->
        AlertDialog(
            onDismissRequest = { pendingSharedDeleteModel = null },
            title = { Text("Delete Shared Model?") },
            text = {
                Text(
                    "${targetSpec.shortName} is stored in ${SharedModelFolder.DISPLAY_PATH} and may also be used by other local AI apps. Delete it from shared storage?",
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.deleteModel(targetSpec.id)
                        pendingSharedDeleteModel = null
                    },
                ) {
                    Text("Delete")
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingSharedDeleteModel = null }) {
                    Text("Cancel")
                }
            },
        )
    }

    pendingDimensionChange?.let { targetDim ->
        AlertDialog(
            onDismissRequest = { pendingDimensionChange = null },
            title = { Text("Change Vector Dimension?") },
            text = {
                Text(
                    "Switching to ${targetDim.shortLabel} requires regenerating your local vector index so all stored embeddings share the same dimensionality. Continue?",
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.confirmDimensionChange(targetDim)
                        pendingDimensionChange = null
                    },
                ) {
                    Text("Change & Re-index")
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDimensionChange = null }) {
                    Text("Cancel")
                }
            },
        )
    }

    if (showClearIndexDialog) {
        AlertDialog(
            onDismissRequest = { showClearIndexDialog = false },
            title = { Text("Clear Local Index?") },
            text = {
                Text("This removes all indexed vectors from PocketRAG's database. Your original photos and documents are never modified.")
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.clearIndex()
                        showClearIndexDialog = false
                    },
                ) {
                    Text("Clear Index")
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearIndexDialog = false }) {
                    Text("Cancel")
                }
            },
        )
    }

    if (showBucketsDialog) {
        AlertDialog(
            onDismissRequest = { showBucketsDialog = false },
            title = { Text("Photo Gallery Folders") },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    val selected = uiState.preferences.selectedMediaBuckets
                    uiState.availableBuckets.forEach { bucket ->
                        val isChecked = selected.isEmpty() || bucket.bucketName in selected
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(
                                checked = isChecked,
                                onCheckedChange = { viewModel.toggleMediaBucket(bucket.bucketName) },
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = "${bucket.bucketName} (${bucket.itemCount})",
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                    }
                }
            },
            confirmButton = {
                Button(onClick = { showBucketsDialog = false }) {
                    Text("Done")
                }
            },
        )
    }
}

@Composable
private fun LegalActionRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp),
        )
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Icon(
            imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(16.dp),
        )
    }
}

@Composable
private fun LicenseEntry(name: String, license: String) {
    Column {
        Text(text = name, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
        Text(
            text = license,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

private fun openExternalUrl(context: Context, url: String) {
    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
    runCatching { context.startActivity(intent) }
}

@Composable
private fun SectionHeader(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleMedium,
        color = MaterialTheme.colorScheme.primary,
    )
}

@Composable
private fun StatMetric(label: String, value: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = value,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun ToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun SharedModelsFolderCard(
    sharedFolderPath: String,
    supportsAllFilesAccess: Boolean,
    hasDirectAccess: Boolean,
    onRequestDirectAccess: () -> Unit,
    onRescan: () -> Unit,
) {
    ElevatedCard(shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Rounded.FolderShared,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(22.dp),
                )
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Shared Folder: $sharedFolderPath",
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Text(
                        text = if (hasDirectAccess) {
                            "Direct zero-copy access active"
                        } else {
                            "Downloads shared via Android Downloads"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = if (hasDirectAccess) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                }
            }
            Spacer(Modifier.height(6.dp))
            Text(
                text = when {
                    hasDirectAccess ->
                        "Models saved in $sharedFolderPath are shared across PocketRAG and other local AI apps without duplicating files."
                    supportsAllFilesAccess ->
                        "Downloads are saved to $sharedFolderPath so other local AI apps can import them. Allow direct access to auto-load models placed there by other apps without copying."
                    else ->
                        "Downloads are saved to $sharedFolderPath using Android Downloads (no broad storage permission required) so other local AI apps can reuse them. You can also import existing .litertlm files below."
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (supportsAllFilesAccess && !hasDirectAccess) {
                    FilledTonalButton(onClick = onRequestDirectAccess) {
                        Text("Allow Direct Access")
                    }
                }
                OutlinedButton(onClick = onRescan) {
                    Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Rescan")
                }
            }
        }
    }
}

@Composable
private fun ModelManagementCard(
    spec: ModelSpec,
    state: ModelFileState,
    onDownload: () -> Unit,
    onCancel: () -> Unit,
    onImport: () -> Unit,
    onMoveToShared: () -> Unit,
    onDelete: () -> Unit,
) {
    ElevatedCard(shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(text = spec.displayName, style = MaterialTheme.typography.titleSmall)
                    Text(
                        text = "${spec.approxSizeLabel()} • ${if (spec.requiredForSearch) "Required" else "Optional"}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (state is ModelFileState.Ready) {
                    Icon(
                        imageVector = Icons.Rounded.CheckCircle,
                        contentDescription = "Ready",
                        tint = MaterialTheme.colorScheme.primary,
                    )
                }
            }

            Spacer(Modifier.height(6.dp))
            Text(
                text = spec.description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Spacer(Modifier.height(12.dp))

            when (state) {
                is ModelFileState.Queued -> {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    Spacer(Modifier.height(6.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = if (state.waitingForWifi) "Waiting for Wi-Fi..." else "Queued for download...",
                            style = MaterialTheme.typography.labelSmall,
                        )
                        TextButton(onClick = onCancel) {
                            Icon(Icons.Rounded.Cancel, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Cancel")
                        }
                    }
                }

                is ModelFileState.Downloading -> {
                    LinearProgressIndicator(
                        progress = { state.progress },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(6.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "${FormatUtils.formatBytes(state.bytesDownloaded)} / ${FormatUtils.formatBytes(state.totalBytes)}",
                            style = MaterialTheme.typography.labelSmall,
                        )
                        TextButton(onClick = onCancel) {
                            Icon(Icons.Rounded.Cancel, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Cancel")
                        }
                    }
                }

                is ModelFileState.Importing -> {
                    LinearProgressIndicator(
                        progress = { state.progress },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "Copying .litertlm (${(state.progress * 100).toInt()}%)...",
                        style = MaterialTheme.typography.labelSmall,
                    )
                }

                is ModelFileState.Ready -> {
                    val locationLabel = when (state.location) {
                        ModelStorageLocation.SHARED_DOWNLOADS -> SharedModelFolder.DISPLAY_PATH
                        ModelStorageLocation.APP_PRIVATE -> "App Storage"
                    }
                    Text(
                        text = "Ready in $locationLabel • ${FormatUtils.formatBytes(state.fileSizeBytes)}",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (state.location == ModelStorageLocation.APP_PRIVATE) {
                            FilledTonalButton(onClick = onMoveToShared) {
                                Icon(Icons.AutoMirrored.Rounded.DriveFileMove, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Move to Shared")
                            }
                        }
                        OutlinedButton(onClick = onDelete) {
                            Icon(Icons.Rounded.Delete, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Delete")
                        }
                    }
                }

                is ModelFileState.Error -> {
                    Text(
                        text = state.message,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = onDownload) {
                            Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Retry Download")
                        }
                        OutlinedButton(onClick = onImport) {
                            Icon(Icons.Rounded.UploadFile, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Import")
                        }
                    }
                }

                ModelFileState.NotDownloaded -> {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = onDownload) {
                            Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Download")
                        }
                        OutlinedButton(onClick = onImport) {
                            Icon(Icons.Rounded.UploadFile, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Import .litertlm")
                        }
                    }
                }
            }
        }
    }
}
