package com.pocketrag.app.ui.common

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.pocketrag.app.ai.DeviceRamInfo
import com.pocketrag.app.ai.ModelId
import com.pocketrag.app.ai.ModelRegistry

sealed interface ModelDownloadPrompt {
    data class GemmaTermsRequired(val modelId: ModelId) : ModelDownloadPrompt
    data class LowRamAdvisory(
        val modelId: ModelId,
        val ramInfo: DeviceRamInfo,
    ) : ModelDownloadPrompt

    data class MeteredNetworkConfirm(val modelId: ModelId) : ModelDownloadPrompt
    data class InsufficientStorage(
        val modelId: ModelId,
        val requiredBytes: Long,
        val availableBytes: Long,
    ) : ModelDownloadPrompt
}

@Composable
fun ModelDownloadPromptDialogs(
    prompt: ModelDownloadPrompt?,
    onDismiss: () -> Unit,
    onAcceptGemmaTerms: (ModelId) -> Unit,
    onProceedLowRam: (ModelId) -> Unit,
    onDownloadOnMobileData: (ModelId) -> Unit,
    onWaitForWifi: (ModelId) -> Unit,
) {
    val context = LocalContext.current

    when (prompt) {
        null -> Unit

        is ModelDownloadPrompt.GemmaTermsRequired -> {
            val spec = ModelRegistry.specFor(prompt.modelId)
            AlertDialog(
                onDismissRequest = onDismiss,
                title = { Text("Gemma Terms & Local Download") },
                text = {
                    Column {
                        Text(
                            text = "PocketRAG downloads ${spec.shortName} (~${spec.approxSizeLabel()}) directly to your device over HTTPS so all AI search and answers run 100% offline.",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Spacer(Modifier.height(10.dp))
                        Text(
                            text = "Gemma models are provided by Google under the Gemma Terms of Use and Prohibited Use Policy. By downloading, you agree not to use the models for illegal, harmful, abusive, or unsafe content.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(10.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            OutlinedButton(
                                onClick = {
                                    runCatching {
                                        context.startActivity(
                                            Intent(Intent.ACTION_VIEW, Uri.parse("https://ai.google.dev/gemma/terms")),
                                        )
                                    }
                                },
                                modifier = Modifier.weight(1f),
                            ) {
                                Text("Gemma Terms", maxLines = 1)
                            }
                            OutlinedButton(
                                onClick = {
                                    runCatching {
                                        context.startActivity(
                                            Intent(
                                                Intent.ACTION_VIEW,
                                                Uri.parse("https://ai.google.dev/gemma/prohibited_use_policy"),
                                            ),
                                        )
                                    }
                                },
                                modifier = Modifier.weight(1f),
                            ) {
                                Text("Use Policy", maxLines = 1)
                            }
                        }
                    }
                },
                confirmButton = {
                    Button(onClick = { onAcceptGemmaTerms(prompt.modelId) }) {
                        Text("Accept & Continue")
                    }
                },
                dismissButton = {
                    TextButton(onClick = onDismiss) {
                        Text("Cancel")
                    }
                },
            )
        }

        is ModelDownloadPrompt.LowRamAdvisory -> {
            val spec = ModelRegistry.specFor(prompt.modelId)
            AlertDialog(
                onDismissRequest = onDismiss,
                title = { Text("8 GB+ RAM Recommended") },
                text = {
                    Text(
                        text = "Your device reports ${prompt.ramInfo.formattedTotalRam()} RAM. Offline semantic search with EmbeddingGemma 2 runs smoothly, while ${spec.shortName} (~${spec.approxSizeLabel()}) works best on devices with 8 GB+ RAM and may run slowly or unload under memory pressure. Continue anyway?",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                },
                confirmButton = {
                    Button(onClick = { onProceedLowRam(prompt.modelId) }) {
                        Text("Download Anyway")
                    }
                },
                dismissButton = {
                    TextButton(onClick = onDismiss) {
                        Text("Cancel")
                    }
                },
            )
        }

        is ModelDownloadPrompt.MeteredNetworkConfirm -> {
            val spec = ModelRegistry.specFor(prompt.modelId)
            AlertDialog(
                onDismissRequest = onDismiss,
                title = { Text("Download on Mobile Data?") },
                text = {
                    Text(
                        text = "${spec.shortName} is about ${spec.approxSizeLabel()}. Wi-Fi is recommended to avoid cellular data charges. Downloads run in the background and resume automatically if interrupted.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                },
                confirmButton = {
                    Button(onClick = { onWaitForWifi(prompt.modelId) }) {
                        Text("Wait for Wi-Fi")
                    }
                },
                dismissButton = {
                    OutlinedButton(onClick = { onDownloadOnMobileData(prompt.modelId) }) {
                        Text("Use Mobile Data")
                    }
                },
            )
        }

        is ModelDownloadPrompt.InsufficientStorage -> {
            val spec = ModelRegistry.specFor(prompt.modelId)
            AlertDialog(
                onDismissRequest = onDismiss,
                title = { Text("Not Enough Free Storage") },
                text = {
                    Text(
                        text = "${spec.shortName} requires at least ${FormatUtils.formatBytes(prompt.requiredBytes)} of free space (including safety headroom), but only ${FormatUtils.formatBytes(prompt.availableBytes)} is available. Free up space and try again.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                },
                confirmButton = {
                    Button(onClick = onDismiss) {
                        Text("OK")
                    }
                },
            )
        }
    }
}
