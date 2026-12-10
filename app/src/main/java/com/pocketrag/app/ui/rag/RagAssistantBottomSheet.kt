package com.pocketrag.app.ui.rag

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Flag
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.InputChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pocketrag.app.BuildConfig
import com.pocketrag.app.ai.AiReportReason
import com.pocketrag.app.ai.CitationSource
import com.pocketrag.app.data.local.entity.IndexedItemEntity
import com.pocketrag.app.data.local.entity.MediaType
import com.pocketrag.app.ui.common.IconBadge
import com.pocketrag.app.ui.common.OfflineStatusPill
import com.pocketrag.app.ui.theme.AuroraViolet
import kotlinx.coroutines.delay

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RagAssistantBottomSheet(
    viewModel: RagViewModel,
    onDismiss: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenCitationItem: (IndexedItemEntity) -> Unit,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val context = LocalContext.current
    val keyboardController = LocalSoftwareKeyboardController.current

    var copied by remember { mutableStateOf(false) }
    var showReportDialog by remember { mutableStateOf(false) }

    LaunchedEffect(copied) {
        if (copied) {
            delay(1_800L)
            copied = false
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            viewModel.stopGeneration()
        }
    }

    ModalBottomSheet(
        onDismissRequest = {
            viewModel.stopGeneration()
            onDismiss()
        },
        sheetState = sheetState,
        contentWindowInsets = { WindowInsets(0) },
        containerColor = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime))
                .padding(horizontal = 20.dp, vertical = 6.dp),
        ) {
            // Flagship Branded Header (always anchored at top)
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconBadge(
                    icon = Icons.Rounded.AutoAwesome,
                    containerColor = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.7f),
                    contentColor = MaterialTheme.colorScheme.tertiary,
                    size = 40.dp,
                    iconSize = 21.dp,
                )
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "PocketRAG Assistant",
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        text = "Tap context chips to include or exclude files",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                OfflineStatusPill(
                    label = "Gemma 4",
                    dotColor = AuroraViolet,
                )
            }

            Spacer(Modifier.height(10.dp))

            // Scrollable, shrink-to-fit body so the input bar always remains visible above the IME.
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState()),
            ) {
                if (!uiState.deviceRamInfo.isRecommendedForRag) {
                    Surface(
                        color = MaterialTheme.colorScheme.tertiaryContainer,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Memory,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onTertiaryContainer,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = "Device has ${uiState.deviceRamInfo.formattedTotalRam()} RAM. 8 GB+ RAM is recommended for Gemma 4 E2B.",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onTertiaryContainer,
                            )
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                }

                // Editable attachment chips row (Top-5 items)
                if (uiState.candidateItems.isNotEmpty()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        val assignedById = uiState.selectedSources.associateBy { it.item.id }
                        uiState.candidateItems.forEach { item ->
                            val selected = item.id in uiState.selectedIds
                            val tag = assignedById[item.id]?.tag
                            val label = buildString {
                                if (tag != null) append("$tag ")
                                append(item.title)
                            }
                            InputChip(
                                selected = selected,
                                enabled = !uiState.isGenerating,
                                onClick = { viewModel.toggleContextItem(item.id) },
                                shape = RoundedCornerShape(12.dp),
                                label = {
                                    Text(
                                        text = label,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                },
                                leadingIcon = {
                                    Icon(
                                        imageVector = if (item.mediaType == MediaType.DOCUMENT_CHUNK) {
                                            Icons.Rounded.Description
                                        } else {
                                            Icons.Rounded.Image
                                        },
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp),
                                    )
                                },
                                trailingIcon = if (selected) {
                                    {
                                        Icon(
                                            imageVector = Icons.Rounded.Close,
                                            contentDescription = "Exclude from context",
                                            modifier = Modifier.size(14.dp),
                                        )
                                    }
                                } else {
                                    null
                                },
                            )
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                }

                if (!uiState.isGemma4Ready) {
                    Surface(
                        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.65f),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.secondary.copy(alpha = 0.35f)),
                        shape = RoundedCornerShape(18.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.padding(16.dp)) {
                            Text(
                                text = "Gemma 4 E2B (~2.41 GB) is required for AI Q&A",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = "Download or import the local Gemma 4 E2B .litertlm model in Settings to answer questions over your retrieved photos and documents.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                            )
                            Spacer(Modifier.height(12.dp))
                            Button(
                                onClick = {
                                    onDismiss()
                                    onOpenSettings()
                                },
                                shape = RoundedCornerShape(12.dp),
                            ) {
                                Icon(Icons.Rounded.Settings, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Manage Local Models")
                            }
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                }

                if (uiState.isGenerating) {
                    LinearProgressIndicator(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(4.dp)
                            .clip(RoundedCornerShape(2.dp)),
                    )
                    uiState.statusMessage?.let { status ->
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = status,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                }

                uiState.errorMessage?.let { err ->
                    Surface(
                        color = MaterialTheme.colorScheme.errorContainer,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 10.dp),
                    ) {
                        Text(
                            text = err,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.padding(12.dp),
                        )
                    }
                }

                uiState.reportConfirmationMessage?.let { confirmation ->
                    Surface(
                        color = MaterialTheme.colorScheme.primaryContainer,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 10.dp),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = confirmation,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(onClick = viewModel::dismissReportConfirmation) {
                                Text("OK")
                            }
                        }
                    }
                }

                if (uiState.responseText.isNotEmpty()) {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)),
                        shape = RoundedCornerShape(20.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.padding(16.dp)) {
                            MarkdownCitationText(
                                text = uiState.responseText,
                                sources = uiState.responseSources,
                                onSourceClick = { source -> onOpenCitationItem(source.item) },
                            )

                            if (uiState.responseSources.isNotEmpty()) {
                                Spacer(Modifier.height(12.dp))
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    uiState.responseSources.forEach { source ->
                                        AssistChip(
                                            onClick = { onOpenCitationItem(source.item) },
                                            shape = RoundedCornerShape(12.dp),
                                            label = { Text("${source.tag} ${source.item.title}", maxLines = 1) },
                                        )
                                    }
                                }
                            }

                            if (!uiState.isGenerating) {
                                Spacer(Modifier.height(8.dp))
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
                                Spacer(Modifier.height(4.dp))
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    TextButton(
                                        onClick = {
                                            copyResponseText(context, uiState.responseText)
                                            copied = true
                                        },
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                                    ) {
                                        Icon(
                                            imageVector = if (copied) Icons.Rounded.Check else Icons.Rounded.ContentCopy,
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp),
                                        )
                                        Spacer(Modifier.width(4.dp))
                                        Text(if (copied) "Copied" else "Copy", style = MaterialTheme.typography.labelMedium)
                                    }
                                    TextButton(
                                        onClick = { shareResponseText(context, uiState.responseText) },
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Share,
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp),
                                        )
                                        Spacer(Modifier.width(4.dp))
                                        Text("Share", style = MaterialTheme.typography.labelMedium)
                                    }
                                    Spacer(Modifier.weight(1f))
                                    TextButton(
                                        onClick = { showReportDialog = true },
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Flag,
                                            contentDescription = "Report AI response",
                                            modifier = Modifier.size(16.dp),
                                        )
                                        Spacer(Modifier.width(4.dp))
                                        Text("Report", style = MaterialTheme.typography.labelMedium)
                                    }
                                }
                                Text(
                                    text = "Generated offline by Gemma 4 E2B — verify important details with cited sources.",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                }
            }

            Spacer(Modifier.height(8.dp))

            val canSubmit = uiState.isGemma4Ready &&
                !uiState.isGenerating &&
                uiState.question.isNotBlank() &&
                uiState.selectedIds.isNotEmpty()

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = uiState.question,
                    onValueChange = viewModel::onQuestionChange,
                    placeholder = { Text("Ask about these photos or documents...") },
                    enabled = uiState.isGemma4Ready && !uiState.isGenerating,
                    maxLines = 3,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(
                        onSend = {
                            if (canSubmit) {
                                keyboardController?.hide()
                                viewModel.submitQuestion()
                            }
                        },
                    ),
                    shape = RoundedCornerShape(24.dp),
                    modifier = Modifier.weight(1f),
                )

                if (uiState.isGenerating) {
                    FilledIconButton(
                        onClick = viewModel::stopGeneration,
                        shape = CircleShape,
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(Icons.Rounded.Stop, contentDescription = "Stop generation")
                    }
                } else {
                    FilledIconButton(
                        onClick = {
                            keyboardController?.hide()
                            viewModel.submitQuestion()
                        },
                        shape = CircleShape,
                        modifier = Modifier.size(48.dp),
                        enabled = canSubmit,
                    ) {
                        Icon(Icons.AutoMirrored.Rounded.Send, contentDescription = "Send question")
                    }
                }
            }

            Spacer(Modifier.height(12.dp))
        }
    }

    if (showReportDialog) {
        ReportAiResponseDialog(
            onDismiss = { showReportDialog = false },
            onSubmit = { reason, hideResponse ->
                showReportDialog = false
                viewModel.reportResponse(reason, hideResponse)
            },
            onEmailFeedback = { reason ->
                showReportDialog = false
                viewModel.reportResponse(reason, hideResponse = false)
                sendAnonymizedReportEmail(context, reason)
            },
        )
    }
}

@Composable
private fun ReportAiResponseDialog(
    onDismiss: () -> Unit,
    onSubmit: (AiReportReason, Boolean) -> Unit,
    onEmailFeedback: (AiReportReason) -> Unit,
) {
    var selectedReason by remember { mutableStateOf(AiReportReason.INACCURATE) }
    var hideResponse by remember { mutableStateOf(true) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Report AI Response") },
        text = {
            Column {
                Text(
                    text = "Flag an issue with this offline AI answer. Reports stay on-device unless you choose to email anonymized feedback (your photos and files are never included).",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
                AiReportReason.entries.forEach { reason ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { selectedReason = reason }
                            .padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(
                            selected = selectedReason == reason,
                            onClick = { selectedReason = reason },
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(text = reason.label, style = MaterialTheme.typography.bodyMedium)
                    }
                }
                Spacer(Modifier.height(6.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { hideResponse = !hideResponse },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(
                        checked = hideResponse,
                        onCheckedChange = { hideResponse = it },
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = "Hide this response immediately",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Spacer(Modifier.height(8.dp))
                OutlinedButton(
                    onClick = { onEmailFeedback(selectedReason) },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Optional: Email Anonymized Feedback")
                }
            }
        },
        confirmButton = {
            Button(onClick = { onSubmit(selectedReason, hideResponse) }) {
                Text("Submit Report")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        },
    )
}

@Composable
private fun MarkdownCitationText(
    text: String,
    sources: List<CitationSource>,
    onSourceClick: (CitationSource) -> Unit,
) {
    val primaryColor = MaterialTheme.colorScheme.primary
    val containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f)
    val codeBgColor = MaterialTheme.colorScheme.surfaceVariant

    val annotated = remember(text, sources, primaryColor, containerColor, codeBgColor) {
        MarkdownCitationFormatter.format(
            markdown = text,
            sources = sources,
            primaryColor = primaryColor,
            citationBgColor = containerColor,
            codeBgColor = codeBgColor,
            onSourceClick = onSourceClick,
        )
    }

    Text(
        text = annotated,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurface,
    )
}

private fun copyResponseText(context: Context, text: String) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    clipboard.setPrimaryClip(ClipData.newPlainText("PocketRAG AI Answer", text))
}

private fun shareResponseText(context: Context, text: String) {
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_SUBJECT, "PocketRAG Offline AI Answer")
        putExtra(Intent.EXTRA_TEXT, text)
    }
    runCatching { context.startActivity(Intent.createChooser(intent, "Share answer")) }
}

private fun sendAnonymizedReportEmail(context: Context, reason: AiReportReason) {
    val subject = Uri.encode("PocketRAG AI Content Report (${reason.label})")
    val body = Uri.encode(
        "Category: ${reason.label}\n" +
            "App Version: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})\n" +
            "Model: Gemma 4 E2B (On-Device)\n\n" +
            "Optional details (do not attach private files):\n",
    )
    val intent = Intent(Intent.ACTION_SENDTO).apply {
        data = Uri.parse("mailto:${BuildConfig.SUPPORT_EMAIL}?subject=$subject&body=$body")
    }
    runCatching { context.startActivity(intent) }
}
