package com.searchbrowser.android.ui

import com.searchbrowser.android.design.tr

import android.content.Intent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.PriorityHigh
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.searchbrowser.android.data.DownloadShown
import com.searchbrowser.android.data.Downloads
import com.searchbrowser.android.design.Palette

/**
 * Floating download button above the Tabs button matching DownloadButton in Downloads.swift.
 */
@Composable
fun DownloadFloatingButton(
    modifier: Modifier = Modifier,
) {
    val shown = Downloads.shown
    val colors = Palette.current
    val context = LocalContext.current
    var menuOpen by remember { mutableStateOf(false) }

    AnimatedVisibility(
        visible = shown != null,
        enter = scaleIn(initialScale = 0.7f, animationSpec = tween(180)) + fadeIn(tween(150)),
        exit = scaleOut(targetScale = 0.7f, animationSpec = tween(160)) + fadeOut(tween(140)),
        modifier = modifier,
    ) {
        val current = shown ?: return@AnimatedVisibility
        Box {
            GlassSurface(
                shape = CircleShape,
                modifier = Modifier
                    .size(44.dp)
                    .clickable { menuOpen = true },
            ) {
                when (current) {
                    DownloadShown.Going -> {
                        val animProgress by animateFloatAsState(
                            targetValue = Downloads.progress.coerceIn(0.05f, 1f),
                            animationSpec = tween(140),
                            label = "downloadRingProgress",
                        )
                        Box(contentAlignment = Alignment.Center, modifier = Modifier.size(44.dp)) {
                            Canvas(modifier = Modifier.size(26.dp)) {
                                val stroke = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round)
                                drawArc(
                                    color = colors.faint.copy(alpha = 0.4f),
                                    startAngle = 0f,
                                    sweepAngle = 360f,
                                    useCenter = false,
                                    style = stroke,
                                )
                                drawArc(
                                    color = colors.ink,
                                    startAngle = -90f,
                                    sweepAngle = 360f * animProgress,
                                    useCenter = false,
                                    style = stroke,
                                )
                            }
                            Icon(
                                imageVector = Icons.Rounded.ArrowDownward,
                                contentDescription = tr("Downloading…"),
                                tint = colors.ink,
                                modifier = Modifier.size(13.dp),
                            )
                        }
                    }
                    is DownloadShown.Done -> {
                        Icon(
                            imageVector = Icons.Rounded.Check,
                            contentDescription = tr("Downloaded %s", current.fileName),
                            tint = colors.ink,
                            modifier = Modifier.size(18.dp).align(Alignment.Center),
                        )
                    }
                    DownloadShown.Failed -> {
                        Icon(
                            imageVector = Icons.Rounded.PriorityHigh,
                            contentDescription = tr("The download didn't finish"),
                            tint = colors.ink,
                            modifier = Modifier.size(18.dp).align(Alignment.Center),
                        )
                    }
                }
            }

            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                when (current) {
                    is DownloadShown.Done -> {
                        DropdownMenuItem(
                            text = { Text(tr("Open %s", current.fileName)) },
                            onClick = {
                                menuOpen = false
                                Downloads.dismiss()
                                runCatching {
                                    val intent = Intent(Intent.ACTION_VIEW).apply {
                                        setDataAndType(current.uri, current.mimeType)
                                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                    }
                                    context.startActivity(intent)
                                }
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(tr("Share…")) },
                            onClick = {
                                menuOpen = false
                                Downloads.dismiss()
                                runCatching {
                                    val intent = Intent(Intent.ACTION_SEND).apply {
                                        type = current.mimeType
                                        putExtra(Intent.EXTRA_STREAM, current.uri)
                                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                    }
                                    context.startActivity(Intent.createChooser(intent, current.fileName))
                                }
                            },
                        )
                    }
                    DownloadShown.Going -> {
                        DropdownMenuItem(
                            text = { Text(tr("Stop Download")) },
                            onClick = {
                                menuOpen = false
                                Downloads.cancel()
                            },
                        )
                    }
                    DownloadShown.Failed -> {
                        DropdownMenuItem(
                            text = { Text(tr("Dismiss")) },
                            onClick = {
                                menuOpen = false
                                Downloads.dismiss()
                            },
                        )
                    }
                }
            }
        }
    }
}
