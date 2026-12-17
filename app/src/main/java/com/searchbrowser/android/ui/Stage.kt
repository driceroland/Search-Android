package com.searchbrowser.android.ui

import androidx.compose.material.icons.rounded.Lock
import com.searchbrowser.android.design.tr

import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.WifiOff
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.searchbrowser.android.browser.Browser
import com.searchbrowser.android.browser.Tab
import com.searchbrowser.android.browser.TabFailure
import com.searchbrowser.android.data.Address
import com.searchbrowser.android.design.Feel
import com.searchbrowser.android.design.Palette
import com.searchbrowser.android.engine.SearchWebView
import com.searchbrowser.android.engine.SwipeProgress

/**
 * The single stage hosting the active tab's WebView without ever destroying or reloading it
 * on tab switches (matching Stage.swift).
 */
@Composable
fun WebStage(
    webView: SearchWebView?,
    modifier: Modifier = Modifier,
    covered: Boolean = false,
) {
    val colors = Palette.current
    AndroidView(
        factory = { ctx ->
            FrameLayout(ctx).apply {
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                )
            }
        },
        update = { container ->
            // Under the tabs the page is out of sight, so TalkBack shouldn't wander into it either.
            container.importantForAccessibility =
                if (covered) View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS else View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
            if (webView == null) {
                if (container.childCount > 0) container.removeAllViews()
                return@AndroidView
            }
            if (container.childCount == 1 && container.getChildAt(0) === webView) return@AndroidView
            container.removeAllViews()
            (webView.parent as? ViewGroup)?.removeView(webView)
            container.addView(
                webView,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                ),
            )
        },
        modifier = modifier.background(colors.ground),
    )
}

/**
 * Full page view: WebStage + status bar color band + pull-to-refresh indicator +
 * waking snapshot fade + error page + Swipe Anywhere bubble.
 */
@Composable
fun PageView(
    browser: Browser,
    tab: Tab,
    topInset: Dp,
    bottomFoot: Dp = 0.dp,
    modifier: Modifier = Modifier,
) {
    val colors = Palette.current
    val targetBottomBand = if (!tab.isBlank && tab.failure == null && tab.bottomEdgeColor != null) {
        Color(tab.bottomEdgeColor!!)
    } else {
        colors.ground
    }
    val bottomBandColor by animateColorAsState(
        targetValue = targetBottomBand,
        animationSpec = tween(200),
        label = "bottomBandColor",
    )
    val targetTopBand = if (!tab.isBlank && tab.failure == null && tab.edgeColor != null) {
        Color(tab.edgeColor!!)
    } else {
        colors.ground
    }
    val bandColor by animateColorAsState(
        targetValue = targetTopBand,
        animationSpec = tween(200),
        label = "topBandColor",
    )
    Box(modifier = modifier.fillMaxSize().background(colors.ground)) {
        if (!tab.isBlank) {
            WebStage(
                webView = tab.webView,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(top = topInset, bottom = bottomFoot),
                covered = browser.showingTabs,
            )
        }

        // Band behind the bottom Pill matching the bottom edge of the page
        if (!tab.isBlank && bottomFoot > 0.dp) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(bottomFoot)
                    .background(bottomBandColor)
                    .align(Alignment.BottomCenter),
            )
        }

        // Band behind the status bar matching the top edge of the page
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(topInset)
                .background(bandColor)
                .align(Alignment.TopCenter),
        )

        // Waking snapshot overlay to eliminate white flash on restored tabs
        AnimatedVisibility(
            visible = tab.waking,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.fillMaxSize(),
        ) {
            TabSnapshotCard(tab = tab)
        }

        // Error screen
        tab.failure?.let { failure ->
            FailedPage(
                failure = failure,
                onRetry = {
                    Feel.tick()
                    tab.failure = null
                    browser.navigateTab(tab, failure.url)
                },
            )
        }

        // Pull-to-refresh indicator arrow
        if (tab.pull > 0.02f) {
            val ready = tab.pull >= 1f
            val pullScale by animateFloatAsState(
                targetValue = if (ready) 1.12f else 0.8f + 0.2f * tab.pull,
                animationSpec = tween(140),
                label = "pullScale",
            )
            GlassSurface(
                shape = CircleShape,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = topInset + 12.dp)
                    .size(38.dp)
                    .graphicsLayer {
                        alpha = (tab.pull * 1.5f).coerceAtMost(1f)
                        scaleX = pullScale
                        scaleY = pullScale
                        rotationZ = tab.pull * 270f
                    },
            ) {
                Icon(
                    imageVector = Icons.Rounded.Refresh,
                    contentDescription = tr("Pull to refresh"),
                    tint = colors.ink,
                    modifier = Modifier.size(18.dp).align(Alignment.Center),
                )
            }
        }

        // Swipe Anywhere bubble
        SwipeBubbleOverlay(progress = browser.swipeProgress)
    }
}

@Composable
fun TabSnapshotCard(
    tab: Tab?,
    modifier: Modifier = Modifier,
    hidden: Boolean = false,
) {
    val colors = Palette.current
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(colors.ground),
        contentAlignment = Alignment.Center,
    ) {
        val snap = tab?.snapshot
        if (hidden) {
            Icon(Icons.Rounded.Lock, contentDescription = null, tint = colors.muted, modifier = Modifier.size(28.dp))
        } else if (snap != null) {
            Image(
                bitmap = remember(snap) { snap.asImageBitmap() },
                contentDescription = null,
                contentScale = ContentScale.FillWidth,
                alignment = Alignment.TopCenter,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Text(
                text = tab?.label ?: tr("New tab"),
                fontSize = 15.sp,
                color = colors.muted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 36.dp),
            )
        }
    }
}

@Composable
fun FailedPage(
    failure: TabFailure,
    onRetry: () -> Unit,
) {
    val colors = Palette.current
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.ground),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.padding(horizontal = 36.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.WifiOff,
                contentDescription = null,
                tint = colors.muted,
                modifier = Modifier.size(30.dp),
            )
            Text(
                text = tr("Can't open this page"),
                fontSize = 19.sp,
                fontWeight = FontWeight.SemiBold,
                color = colors.ink,
            )
            Text(
                text = tr(failure.reason),
                fontSize = 15.sp,
                color = colors.muted,
                textAlign = TextAlign.Center,
            )
            Text(
                text = middleTruncate(Address.pretty(failure.url), maxChars = 42),
                fontSize = 13.sp,
                color = colors.faint,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(6.dp))
            GlassSurface(
                shape = CircleShape,
                modifier = Modifier.clickable(onClick = onRetry),
            ) {
                Text(
                    text = tr("Try Again"),
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                    color = colors.ink,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp),
                )
            }
        }
    }
}

/**
 * Floating chevron bubble for "Swipe anywhere to go back/forward" matching Swipe.swift:
 * slides in from off-screen (-22dp -> +26dp), fills & scales smoothly at threshold,
 * and animates cleanly forward (on navigate) or back off-screen (on cancel).
 */
@Composable
fun SwipeBubbleOverlay(
    progress: SwipeProgress,
) {
    val colors = Palette.current
    val density = LocalDensity.current
    var lastBack by remember { mutableStateOf(progress.isBack) }
    var lastCommitted by remember { mutableStateOf(false) }
    if (progress.active) {
        lastBack = progress.isBack
        lastCommitted = false
    } else if (progress.fraction > 1f) {
        lastBack = progress.isBack
        lastCommitted = true
    }

    val visible = progress.active && progress.fraction > 0.02f
    val ready = progress.active && progress.fraction >= 1f
    val eased = if (progress.fraction <= 1f) progress.fraction else 1f + (progress.fraction - 1f) * 0.15f

    val targetAlpha = when {
        visible -> (progress.fraction * 2.5f).coerceIn(0f, 1f)
        else -> 0f
    }
    val bubbleAlpha by animateFloatAsState(
        targetValue = targetAlpha,
        animationSpec = tween(if (visible) 40 else if (lastCommitted) 260 else 220),
        label = "swipeAlpha",
    )
    val targetOffsetDp = when {
        visible -> -22f + 48f * eased.coerceAtMost(1.25f)
        lastCommitted -> 78f
        else -> -26f
    }
    val offsetDp by animateFloatAsState(
        targetValue = targetOffsetDp,
        animationSpec = tween(if (visible) 30 else if (lastCommitted) 260 else 220),
        label = "swipeOffset",
    )
    val targetScale = when {
        visible && ready -> 1.08f
        visible -> 0.86f + 0.14f * progress.fraction.coerceAtMost(1f)
        lastCommitted -> 1.12f
        else -> 0.8f
    }
    val scale by animateFloatAsState(
        targetValue = targetScale,
        animationSpec = tween(160),
        label = "swipeScale",
    )
    val fillColor by animateColorAsState(
        targetValue = if (ready || lastCommitted) colors.ink else colors.ground.copy(alpha = 0.94f),
        animationSpec = tween(160),
        label = "swipeFill",
    )
    val iconTint by animateColorAsState(
        targetValue = if (ready || lastCommitted) colors.ground else colors.ink,
        animationSpec = tween(160),
        label = "swipeTint",
    )

    if (bubbleAlpha <= 0.01f && !visible) return

    Box(modifier = Modifier.fillMaxSize()) {
        val dirSign = if (lastBack) 1f else -1f
        val txPx = with(density) { offsetDp.dp.toPx() } * dirSign
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .align(if (lastBack) Alignment.CenterStart else Alignment.CenterEnd)
                .size(44.dp)
                .graphicsLayer {
                    translationX = txPx
                    alpha = bubbleAlpha
                    scaleX = scale
                    scaleY = scale
                }
                .shadow(10.dp, CircleShape, ambientColor = Color.Black.copy(alpha = 0.14f))
                .clip(CircleShape)
                .background(fillColor),
        ) {
            Icon(
                imageVector = if (lastBack) Icons.Rounded.KeyboardArrowUp else Icons.Rounded.KeyboardArrowDown,
                contentDescription = null,
                tint = iconTint,
                modifier = Modifier
                    .size(22.dp)
                    .graphicsLayer { rotationZ = -90f },
            )
        }
    }
}

/**
 * Native Find on Page bar riding cleanly above the keyboard (matching Find in Browser.swift).
 */
@Composable
fun FindBar(
    browser: Browser,
    modifier: Modifier = Modifier,
) {
    val colors = Palette.current
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) { focusRequester.requestFocus() }

    GlassSurface(
        shape = RoundedCornerShape(24.dp),
        modifier = modifier
            .fillMaxWidth()
            .imePadding()
            .padding(horizontal = 14.dp, vertical = 10.dp)
            .height(50.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxSize()
                .padding(start = 18.dp, end = 6.dp),
        ) {
            Box(
                contentAlignment = Alignment.CenterStart,
                modifier = Modifier.weight(1f),
            ) {
                if (browser.findQuery.isEmpty()) {
                    Text(
                        text = tr("Find on page"),
                        fontSize = 15.sp,
                        color = colors.muted,
                    )
                }
                BasicTextField(
                    value = browser.findQuery,
                    onValueChange = { browser.updateFind(it) },
                    singleLine = true,
                    textStyle = TextStyle(fontSize = 15.sp, color = colors.ink),
                    cursorBrush = SolidColor(colors.ink),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(
                        onSearch = { Feel.tick(); browser.findNext(true) },
                        onDone = { Feel.tick(); browser.findNext(true) },
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(focusRequester),
                )
            }
            if (browser.findQuery.isNotEmpty()) {
                val countLabel = if (browser.findTotalMatches > 0) {
                    tr("%d of %d", browser.findCurrentMatch, browser.findTotalMatches)
                } else {
                    "0"
                }
                Text(
                    text = countLabel,
                    fontSize = 13.sp,
                    color = colors.muted,
                    modifier = Modifier.padding(horizontal = 8.dp),
                )
            }
            IconButton(
                onClick = { Feel.tick(); browser.findNext(false) },
                enabled = browser.findTotalMatches > 0,
                modifier = Modifier.size(36.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.KeyboardArrowUp,
                    contentDescription = tr("Previous"),
                    tint = if (browser.findTotalMatches > 0) colors.ink else colors.off,
                )
            }
            IconButton(
                onClick = { Feel.tick(); browser.findNext(true) },
                enabled = browser.findTotalMatches > 0,
                modifier = Modifier.size(36.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.KeyboardArrowDown,
                    contentDescription = tr("Next"),
                    tint = if (browser.findTotalMatches > 0) colors.ink else colors.off,
                )
            }
            Spacer(Modifier.width(2.dp))
            IconButton(
                onClick = { Feel.tick(); browser.stopFind() },
                modifier = Modifier.size(36.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = tr("Close Find"),
                    tint = colors.ink,
                )
            }
        }
    }
}
