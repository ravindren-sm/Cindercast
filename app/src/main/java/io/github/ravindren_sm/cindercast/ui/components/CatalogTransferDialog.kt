package io.github.ravindren_sm.cindercast.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.scaleIn
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import io.github.ravindren_sm.cindercast.data.CatalogExportFormat
import io.github.ravindren_sm.cindercast.data.CompanionMode
import io.github.ravindren_sm.cindercast.data.CompanionServer
import io.github.ravindren_sm.cindercast.data.CompanionStatus
import io.github.ravindren_sm.cindercast.ui.focus.FocusMemory
import io.github.ravindren_sm.cindercast.ui.focus.trapFocus
import io.github.ravindren_sm.cindercast.ui.theme.Radii
import io.github.ravindren_sm.cindercast.ui.theme.Spacing
import io.github.ravindren_sm.cindercast.ui.theme.Tokens
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

enum class CatalogTransferMode { IMPORT, EXPORT }

/**
 * TV-focusable D-pad overlay that opens a paired [CompanionServer] session to stream a
 * `.cindercast-catalog.gz` snapshot or XMLTV guide into/out of the TV over local Wi-Fi.
 */
@Composable
fun CatalogTransferDialog(
    mode: CatalogTransferMode,
    memory: FocusMemory,
    cacheDir: File,
    summaryLine: String,
    onImportFile: suspend (fileName: String, file: File, replaceExisting: Boolean, onProgress: (Int) -> Unit) -> Result<String>,
    onExportFile: suspend (format: CatalogExportFormat) -> Result<Pair<String, File>>,
    onClose: () -> Unit,
    companionPort: Int = CompanionServer.DEFAULT_PORT,
    onCompanionServerChange: ((CompanionServer?) -> Unit)? = null,
) {
    var shown by remember { mutableStateOf(false) }
    var replaceExisting by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    var completed by remember { mutableStateOf(false) }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var sessionNonce by remember { mutableIntStateOf(0) }
    var companionServer by remember { mutableStateOf<CompanionServer?>(null) }
    val lifecycleOwner = LocalLifecycleOwner.current
    val uiScope = rememberCoroutineScope()

    DisposableEffect(mode, sessionNonce, lifecycleOwner, companionPort) {
        var sessionDone = false
        val uploadDir = File(cacheDir, "catalog-upload")
        val server = when (mode) {
            CatalogTransferMode.IMPORT -> CompanionServer(
                mode = CompanionMode.CATALOG_IMPORT,
                port = companionPort,
                uploadTempDir = uploadDir,
                defaultCatalogReplaceExisting = { replaceExisting },
                onCatalogUploaded = { fileName, file, replace ->
                    withContext(Dispatchers.Main) {
                        busy = true
                        errorMessage = null
                        statusMessage = "Importing $fileName…"
                    }
                    val res = try {
                        onImportFile(fileName, file, replace) { count ->
                            uiScope.launch(Dispatchers.Main) {
                                if (busy) {
                                    statusMessage = "Importing $fileName… (%,d titles)".format(count)
                                }
                            }
                        }
                    } catch (e: Exception) {
                        Result.failure(e)
                    }
                    withContext(Dispatchers.Main) {
                        busy = false
                        res.fold(
                            onSuccess = { msg ->
                                sessionDone = true
                                completed = true
                                statusMessage = msg
                                errorMessage = null
                            },
                            onFailure = { err ->
                                statusMessage = null
                                errorMessage = err.message ?: "Could not import catalog file."
                            },
                        )
                    }
                    res
                },
            )
            CatalogTransferMode.EXPORT -> CompanionServer(
                mode = CompanionMode.CATALOG_EXPORT,
                port = companionPort,
                catalogExportProvider = { format ->
                    withContext(Dispatchers.Main) {
                        busy = true
                        errorMessage = null
                        statusMessage = if (format == CatalogExportFormat.XMLTV) {
                            "Preparing XMLTV guide…"
                        } else {
                            "Preparing catalog snapshot…"
                        }
                    }
                    val res = try {
                        onExportFile(format)
                    } catch (e: Exception) {
                        Result.failure(e)
                    }
                    withContext(Dispatchers.Main) {
                        busy = false
                        res.fold(
                            onSuccess = { (name, _) ->
                                sessionDone = true
                                completed = true
                                statusMessage = "Sent $name to your device."
                                errorMessage = null
                            },
                            onFailure = { err ->
                                statusMessage = null
                                errorMessage = err.message ?: "Could not export catalog data."
                            },
                        )
                    }
                    res
                },
            )
        }
        companionServer = server
        onCompanionServerChange?.invoke(server)
        if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            server.start()
        }
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> if (!sessionDone) server.start()
                Lifecycle.Event.ON_STOP -> if (busy) server.stopAccepting() else server.stop()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            server.stop()
            if (companionServer === server) companionServer = null
            onCompanionServerChange?.invoke(null)
        }
    }

    LaunchedEffect(mode) {
        shown = true
        withFrameNanos { }
        memory.tryFocus(if (mode == CatalogTransferMode.IMPORT) "catalog-import-mode" else "catalog-transfer-close")
    }

    BackHandler(enabled = true) {
        if (!busy) onClose()
    }

    Box(
        Modifier.fillMaxSize().trapFocus(memory).background(Tokens.BgCanvas.copy(alpha = 0.92f)),
        contentAlignment = Alignment.Center,
    ) {
        AnimatedVisibility(
            visible = shown,
            enter = fadeIn(tween(180)) + scaleIn(
                initialScale = 0.96f,
                animationSpec = tween(180, easing = CubicBezierEasing(0.23f, 1f, 0.32f, 1f)),
            ),
        ) {
            Column(
                Modifier
                    .fillMaxWidth(0.86f)
                    .widthIn(max = 800.dp)
                    .heightIn(max = 860.dp)
                    .clip(RoundedCornerShape(Radii.Lg))
                    .background(Tokens.Surface1)
                    .padding(Spacing.S4)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(Spacing.S3),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        if (mode == CatalogTransferMode.IMPORT) "Import catalog or TV guide" else "Export catalog or TV guide",
                        style = Tokens.TitleLarge,
                        color = Tokens.TextPrimary,
                    )
                    Text(
                        if (mode == CatalogTransferMode.IMPORT) {
                            "Send a .cindercast-catalog.gz snapshot or an XMLTV guide (.xml / .xml.gz) from your computer or phone."
                        } else {
                            "Download your local index snapshot or cached XMLTV guide over Wi-Fi. No portal URL, MAC, or API key is included."
                        },
                        style = Tokens.Body,
                        color = Tokens.TextSecondary,
                    )
                }

                if (summaryLine.isNotBlank()) {
                    Text(summaryLine, style = Tokens.Body, color = Tokens.TextSecondary)
                }

                if (!completed) {
                    when (val status = companionServer?.status) {
                        is CompanionStatus.Running -> Column(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(Radii.Md))
                                .background(Tokens.Surface2)
                                .padding(Spacing.S3),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(Spacing.S3),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    "Open ${status.displayUrl}",
                                    style = Tokens.BodyLarge,
                                    color = Tokens.AccentPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                Text(
                                    "Code: ${status.pairingCode}",
                                    style = Tokens.TitleMedium.copy(fontFeatureSettings = "tnum"),
                                    color = Tokens.TextPrimary,
                                    maxLines = 1,
                                )
                            }
                            Text(
                                if (mode == CatalogTransferMode.IMPORT) {
                                    "Upload via browser on the same Wi-Fi, or run scripts/cindercast_catalog.py push on your computer."
                                } else {
                                    "Download via browser on the same Wi-Fi, or run scripts/cindercast_catalog.py export on your computer."
                                },
                                style = Tokens.Body,
                                color = Tokens.TextSecondary,
                            )
                        }
                        is CompanionStatus.PortBusy -> Text(status.message, style = Tokens.Body, color = Tokens.StatusWarning)
                        is CompanionStatus.Failed -> Text(status.message, style = Tokens.Body, color = Tokens.StatusError)
                        else -> Unit
                    }
                }

                if (mode == CatalogTransferMode.IMPORT) {
                    OsFocusable(
                        id = "catalog-import-mode",
                        memory = memory,
                        variant = FocusVariant.ROW,
                        modifier = Modifier.fillMaxWidth(),
                        onSelect = { if (!busy) replaceExisting = !replaceExisting },
                    ) { _ ->
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = Spacing.S2, vertical = Spacing.S1),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("Import mode", style = Tokens.Body, color = Tokens.TextSecondary, modifier = Modifier.width(180.dp))
                            Text(
                                if (replaceExisting) "Replace local index (recommended)" else "Merge into existing index",
                                style = Tokens.BodyLarge,
                                color = Tokens.TextPrimary,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                    Text(
                        "Browser uploads and the CLI --mode flag can override this default.",
                        style = Tokens.Body,
                        color = Tokens.TextSecondary,
                    )
                }

                Box(Modifier.fillMaxWidth().height(1.dp).background(Tokens.TextSecondary.copy(alpha = 0.14f)))

                Row(
                    horizontalArrangement = Arrangement.spacedBy(Spacing.S3),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (completed) {
                        OsButton(
                            id = "catalog-transfer-again",
                            memory = memory,
                            text = if (mode == CatalogTransferMode.IMPORT) "Import another" else "Export again",
                            primary = true,
                            enabled = !busy,
                            onSelect = {
                                completed = false
                                statusMessage = null
                                errorMessage = null
                                sessionNonce++
                            },
                        )
                    }
                    OsFocusable(
                        id = "catalog-transfer-close",
                        memory = memory,
                        variant = FocusVariant.BUTTON,
                        onSelect = { if (!busy) onClose() },
                    ) { focused ->
                        Text(
                            if (busy) "Please wait…" else "Close",
                            style = MaterialTheme.typography.titleMedium,
                            color = when {
                                busy -> Tokens.TextSecondary.copy(alpha = 0.45f)
                                focused -> Tokens.TextPrimary
                                else -> Tokens.TextSecondary
                            },
                            modifier = Modifier.padding(horizontal = Spacing.S3, vertical = Spacing.S2),
                        )
                    }
                }

                statusMessage?.let { Text(it, style = Tokens.BodyLarge, color = Tokens.StatusSuccess) }
                errorMessage?.let { Text(it, style = Tokens.BodyLarge, color = Tokens.StatusError) }
            }
        }
    }
}
