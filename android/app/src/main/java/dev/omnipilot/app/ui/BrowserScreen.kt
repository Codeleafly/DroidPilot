package dev.omnipilot.app.ui

import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import dev.omnipilot.app.browser.BrowserUiState
import dev.omnipilot.app.browser.WebViewTabManager
import dev.omnipilot.app.network.ConnectionState
import dev.omnipilot.app.network.ConnectionUiStatus

@Composable
fun BrowserScreen(
    browserState: BrowserUiState,
    connectionStatus: ConnectionUiStatus,
    isPaused: Boolean,
    onTogglePause: () -> Unit,
    onDisconnect: () -> Unit,
    onNewTab: () -> Unit,
    onSelectTab: (Int) -> Unit,
    onCloseTab: (Int) -> Unit,
    onNavigateUrl: (String) -> String?,
    onBack: () -> Unit,
    onForward: () -> Unit,
    onReload: () -> Unit,
    onToggleDesktopMode: (Boolean) -> Unit,
    onDismissBlockedUrl: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val activeTab = browserState.tabs.firstOrNull { it.id == browserState.activeTabId }
        ?: browserState.tabs.firstOrNull()

    var urlText by remember(activeTab?.id) {
        mutableStateOf(activeTab?.url?.takeIf { it != "about:blank" }.orEmpty())
    }
    var urlError by remember(activeTab?.id) { mutableStateOf<String?>(null) }

    LaunchedEffect(activeTab?.url) {
        val u = activeTab?.url.orEmpty()
        urlText = if (u == "about:blank") "" else u
    }

    val submitUrl = {
        val err = onNavigateUrl(urlText)
        urlError = err
    }

    val isActiveConnection = connectionStatus.state != ConnectionState.DISCONNECTED

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(PilotBackground),
    ) {
        // Kill-switch / Pause Banner
        if (isPaused || isActiveConnection) {
            Surface(
                color = if (isPaused) PilotAmber.copy(alpha = 0.18f) else PilotSurface,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = if (isPaused) "Remote Control Paused" else "Connected (${connectionStatus.host ?: "server"})",
                        style = MaterialTheme.typography.labelMedium,
                        color = if (isPaused) PilotAmber else PilotGreen,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = onTogglePause) {
                            Text(if (isPaused) "Resume" else "Pause", style = MaterialTheme.typography.labelSmall)
                        }
                        if (isActiveConnection) {
                            Button(
                                onClick = onDisconnect,
                                colors = ButtonDefaults.buttonColors(containerColor = PilotRed),
                            ) {
                                Text("Disconnect", color = Color.White, style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                }
            }
        }

        // Tab Strip
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(PilotSurface)
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                browserState.tabs.forEach { tab ->
                    val selected = tab.id == activeTab?.id
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (selected) PilotAccent.copy(alpha = 0.2f) else PilotSurfaceVariant)
                            .padding(start = 8.dp, end = 2.dp, top = 2.dp, bottom = 2.dp),
                    ) {
                        TextButton(onClick = { onSelectTab(tab.id) }) {
                            Text(
                                text = tab.title.ifBlank { "Tab ${tab.id}" }.take(18),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                color = if (selected) PilotAccent else PilotTextPrimary,
                                style = MaterialTheme.typography.labelMedium,
                            )
                        }
                        IconButton(
                            onClick = { onCloseTab(tab.id) },
                            modifier = Modifier.size(28.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = "Close tab",
                                tint = PilotTextSecondary,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                }
            }
            Spacer(modifier = Modifier.width(6.dp))
            IconButton(
                onClick = onNewTab,
                enabled = browserState.tabs.size < WebViewTabManager.MAX_TABS,
            ) {
                Icon(
                    imageVector = Icons.Default.Add,
                    contentDescription = "New tab",
                    tint = if (browserState.tabs.size < WebViewTabManager.MAX_TABS) PilotAccent else PilotTextSecondary,
                )
            }
            Text(
                text = "${browserState.tabs.size}/${WebViewTabManager.MAX_TABS}",
                style = MaterialTheme.typography.labelSmall,
                color = PilotTextSecondary,
            )
        }

        // URL & Nav Controls
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(PilotSurface)
                .padding(horizontal = 8.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                OutlinedTextField(
                    value = urlText,
                    onValueChange = {
                        urlText = it
                        urlError = null
                    },
                    modifier = Modifier.weight(1f),
                    placeholder = { Text("https://example.com") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                    keyboardActions = KeyboardActions(onGo = { submitUrl() }),
                )
                Button(onClick = submitUrl) {
                    Text("Go")
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = onBack,
                        enabled = activeTab?.canGoBack == true,
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back",
                            tint = if (activeTab?.canGoBack == true) PilotTextPrimary else PilotTextSecondary,
                        )
                    }
                    IconButton(
                        onClick = onForward,
                        enabled = activeTab?.canGoForward == true,
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                            contentDescription = "Forward",
                            tint = if (activeTab?.canGoForward == true) PilotTextPrimary else PilotTextSecondary,
                        )
                    }
                    IconButton(
                        onClick = onReload,
                        enabled = activeTab != null,
                    ) {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = "Reload",
                            tint = if (activeTab != null) PilotTextPrimary else PilotTextSecondary,
                        )
                    }
                }
                FilterChip(
                    selected = browserState.desktopMode,
                    onClick = { onToggleDesktopMode(!browserState.desktopMode) },
                    label = {
                        Text(if (browserState.desktopMode) "Desktop UA: ON" else "Desktop UA: OFF")
                    },
                )
            }

            if (!urlError.isNullOrBlank()) {
                Text(
                    text = urlError!!,
                    style = MaterialTheme.typography.bodySmall,
                    color = PilotRed,
                )
            }

            if (!browserState.lastBlockedUrl.isNullOrBlank()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(PilotRed.copy(alpha = 0.16f))
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Blocked non-HTTP(S) URL: ${browserState.lastBlockedUrl}",
                        style = MaterialTheme.typography.bodySmall,
                        color = PilotRed,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = onDismissBlockedUrl) {
                        Text("Dismiss")
                    }
                }
            }
        }

        if (activeTab?.isLoading == true) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth().height(2.dp))
        }

        // Embedded WebView Viewport
        if (activeTab == null) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .padding(24.dp),
                contentAlignment = Alignment.Center,
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        text = "No WebView tabs open",
                        style = MaterialTheme.typography.titleMedium,
                        color = PilotTextPrimary,
                    )
                    Text(
                        text = "Open a tab to browse or automate web pages without Accessibility or ADB.",
                        style = MaterialTheme.typography.bodySmall,
                        color = PilotTextSecondary,
                    )
                    Button(onClick = onNewTab) {
                        Text("+ New Tab")
                    }
                }
            }
        } else {
            val activeId = activeTab.id
            AndroidView(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .onSizeChanged { size ->
                        WebViewTabManager.updateViewportSize(size.width, size.height)
                    },
                factory = { ctx ->
                    FrameLayout(ctx).apply {
                        layoutParams = ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT,
                        )
                    }
                },
                update = { container ->
                    // Track activeId so Compose re-runs update when switching tabs.
                    @Suppress("UNUSED_VARIABLE")
                    val currentId = activeId
                    val wv = WebViewTabManager.obtainActiveWebViewForDisplay(container)
                    if (wv != null) {
                        if (container.childCount != 1 || container.getChildAt(0) !== wv) {
                            WebViewTabManager.detachContainerWebViews(container)
                            container.addView(
                                wv,
                                FrameLayout.LayoutParams(
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                ),
                            )
                        }
                    } else {
                        WebViewTabManager.detachContainerWebViews(container)
                    }
                },
                onRelease = { container ->
                    // Detach live WebView cleanly without destroying it or leaking Activity context.
                    WebViewTabManager.detachContainerWebViews(container)
                },
            )
        }
    }
}
