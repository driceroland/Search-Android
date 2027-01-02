package com.searchbrowser.android.ui

import com.searchbrowser.android.design.tr

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Cancel
import androidx.compose.material.icons.rounded.FilterNone
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.NorthWest
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SpaceBar
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.searchbrowser.android.browser.Browser
import com.searchbrowser.android.data.Address
import com.searchbrowser.android.data.Bookmark
import com.searchbrowser.android.data.Bookmarks
import com.searchbrowser.android.data.Prefs
import com.searchbrowser.android.data.SearchSite
import com.searchbrowser.android.data.Suggestion
import com.searchbrowser.android.data.Wallpaper
import com.searchbrowser.android.design.DarkSearchColors
import com.searchbrowser.android.design.Feel
import com.searchbrowser.android.design.LocalPapered
import com.searchbrowser.android.design.LocalSearchColors
import com.searchbrowser.android.design.Motion
import com.searchbrowser.android.design.Palette
import kotlinx.coroutines.launch
import kotlin.math.sin

/**
 * The lifted address & search Field riding above the keyboard, with Start page tiles
 * (Bookmarks + Often visited + optional all-bookmarks second page + custom Wallpaper),
 * Site Search chips, inline greyed completion, and live suggestions (matching Field.swift).
 */
@Composable
fun FieldOverlay(
    browser: Browser,
    modifier: Modifier = Modifier,
) {
    val colors = Palette.current
    val isPrivate = browser.active?.isPrivate == true
    val blank = browser.active?.isBlank ?: true
    val wallpaperBmp = Wallpaper.image
    val papered = wallpaperBmp != null && browser.editing && blank && browser.typed.isEmpty() && !browser.showingTabs

    val focusRequester = remember { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current
    var textValue by remember { mutableStateOf(TextFieldValue("")) }

    // Synchronize TextFieldValue when opening Field (select all!) or entering/leaving site search
    LaunchedEffect(browser.editing) {
        if (browser.editing) {
            val initial = browser.typed
            textValue = TextFieldValue(
                text = initial,
                selection = TextRange(0, initial.length),
            )
            focusRequester.requestFocus()
            keyboardController?.show()
        } else {
            keyboardController?.hide()
        }
    }
    DisposableEffect(Unit) {
        onDispose { keyboardController?.hide() }
    }
    LaunchedEffect(browser.typed) {
        if (textValue.text != browser.typed) {
            textValue = TextFieldValue(browser.typed, TextRange(browser.typed.length))
        }
    }

    // Refusal shake animation (only fires on NEW refusals while Field is open; fades smoothly!)
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val shakeAnim = remember { Animatable(0f) }
    var lastHandledRefusals by remember { mutableIntStateOf(browser.refusals) }
    var refused by remember { mutableStateOf(false) }
    val refusedAlpha by animateFloatAsState(
        targetValue = if (refused) 0.48f else 0f,
        animationSpec = tween(if (refused) 80 else 360),
        label = "refusedOutlineAlpha",
    )
    LaunchedEffect(browser.refusals) {
        if (browser.refusals > lastHandledRefusals) {
            lastHandledRefusals = browser.refusals
            Feel.refuse()
            refused = true
            shakeAnim.snapTo(0f)
            shakeAnim.animateTo(1f, tween(480))
            refused = false
        }
    }
    LaunchedEffect(browser.editing) {
        if (!browser.editing) refused = false
    }

    val dropAnim = remember { Animatable(0f) }
    val dropReachPx = with(density) { 90.dp.toPx() }
    val shakeAmplitudePx = with(density) { 7.dp.toPx() }
    var lastDropDy by remember { mutableFloatStateOf(0f) }

    Box(modifier = modifier.fillMaxSize()) {
        // Dimmed backdrop (tap outside to dismiss)
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(colors.ground.copy(alpha = 0.78f))
                .clickable(
                    interactionSource = null,
                    indication = null,
                    onClick = { browser.dismissField() },
                ),
        )

        // Custom wallpaper behind New tab before anything is typed
        AnimatedVisibility(
            visible = papered,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.fillMaxSize(),
        ) {
            if (wallpaperBmp != null) {
                Box(modifier = Modifier.fillMaxSize()) {
                    Image(
                        bitmap = remember(wallpaperBmp) { wallpaperBmp.asImageBitmap() },
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(
                                Brush.verticalGradient(
                                    listOf(
                                        Color.Black.copy(alpha = 0.22f),
                                        Color.Black.copy(alpha = 0.32f),
                                        Color.Black.copy(alpha = 0.54f),
                                    ),
                                ),
                            ),
                    )
                }
            }
        }

        CompositionLocalProvider(
            LocalPapered provides papered,
            LocalSearchColors provides (if (papered) DarkSearchColors else colors),
        ) {
            val fieldColors = Palette.current
            Column(
                verticalArrangement = Arrangement.Bottom,
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .imePadding()
                    .padding(horizontal = 14.dp, vertical = 10.dp)
                    .graphicsLayer {
                        translationY = dropAnim.value
                    }
                    .pointerInput(Unit) {
                        detectDragGestures(
                            onDragEnd = {
                                val projected = dropAnim.value + lastDropDy * 4f
                                if (projected > dropReachPx) {
                                    browser.dismissField()
                                }
                                lastDropDy = 0f
                                scope.launch { dropAnim.animateTo(0f, Motion.settle) }
                            },
                            onDragCancel = {
                                lastDropDy = 0f
                                scope.launch { dropAnim.animateTo(0f, Motion.settle) }
                            },
                            onDrag = { _, dragAmount ->
                                lastDropDy = dragAmount.y
                                val next = (dropAnim.value + dragAmount.y).coerceAtLeast(0f)
                                if (next > 0f || dropAnim.value > 0f) {
                                    scope.launch { dropAnim.snapTo(next) }
                                }
                            },
                        )
                    },
            ) {
                val hasSuggestions = browser.offers.isNotEmpty() || browser.searches.isNotEmpty() || browser.siteOffer != null
                if (hasSuggestions) {
                    SuggestionsCard(
                        browser = browser,
                        onFill = { fillText ->
                            browser.updateTyped(fillText)
                            textValue = TextFieldValue(fillText, TextRange(fillText.length))
                        },
                    )
                    Spacer(Modifier.height(8.dp))
                } else if (blank && browser.typed.isEmpty() && browser.site == null) {
                    Box(modifier = Modifier.weight(1f, fill = false)) {
                        StartSection(browser = browser)
                    }
                    Spacer(Modifier.height(8.dp))
                }

                // The Field pill itself
                val shakePx = sin(shakeAnim.value * Math.PI * 6).toFloat() * shakeAmplitudePx * (1f - shakeAnim.value)
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp)
                        .graphicsLayer { translationX = shakePx },
                ) {
                    if (blank) {
                        FieldBreath(modifier = Modifier.fillMaxSize())
                    }
                    GlassSurface(
                        shape = RoundedCornerShape(24.dp),
                        alpha = 0.94f,
                        modifier = Modifier
                            .fillMaxSize()
                            .then(
                                if (refusedAlpha > 0.01f) Modifier.border(
                                    1.2.dp,
                                    Color.Red.copy(alpha = refusedAlpha),
                                    RoundedCornerShape(24.dp),
                                ) else Modifier,
                            ),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(start = 16.dp, end = 10.dp),
                        ) {
                            // Inline Site Search chip
                            browser.site?.let { named ->
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                                    modifier = Modifier
                                        .clip(CircleShape)
                                        .background(fieldColors.wash)
                                        .clickable {
                                            Feel.tick()
                                            browser.leaveSite()
                                        }
                                        .padding(horizontal = 9.dp, vertical = 5.dp),
                                ) {
                                    SiteIcon(url = named.home, size = 16.dp)
                                    Text(
                                        text = named.name,
                                        fontSize = 13.5.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = fieldColors.ink,
                                        maxLines = 1,
                                    )
                                }
                            }

                            Box(
                                contentAlignment = Alignment.CenterStart,
                                modifier = Modifier.weight(1f),
                            ) {
                                if (textValue.text.isEmpty()) {
                                    val placeholder = when {
                                        browser.site != null -> tr("Search %s", browser.site!!.name)
                                        isPrivate -> tr("Private: search or enter an address")
                                        else -> tr("Search or enter an address")
                                    }
                                    Text(
                                        text = placeholder,
                                        fontSize = 16.sp,
                                        color = fieldColors.ink.copy(alpha = 0.34f),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                // Greyed inline completion after typed prefix
                                val ending = browser.ending
                                if (ending != null && textValue.text.isNotEmpty()) {
                                    Text(
                                        text = buildAnnotatedString {
                                            withStyle(SpanStyle(color = Color.Transparent)) { append(textValue.text) }
                                            withStyle(SpanStyle(color = fieldColors.ink.copy(alpha = 0.38f))) { append(ending) }
                                        },
                                        fontSize = 16.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Clip,
                                    )
                                }
                                PrivateImeField(isPrivate = isPrivate) {
                                    BasicTextField(
                                        value = textValue,
                                        onValueChange = { next ->
                                            val cleaned = if (next.text.contains('\n') || next.text.contains('\r')) {
                                                next.copy(text = next.text.replace("\n", "").replace("\r", ""))
                                            } else {
                                                next
                                            }
                                            textValue = cleaned
                                            refused = false
                                            browser.updateTyped(cleaned.text)
                                        },
                                        singleLine = true,
                                        textStyle = TextStyle(fontSize = 16.sp, color = fieldColors.ink),
                                        cursorBrush = SolidColor(fieldColors.ink),
                                        keyboardOptions = KeyboardOptions(
                                            keyboardType = KeyboardType.Uri,
                                            imeAction = ImeAction.Go,
                                            autoCorrectEnabled = false,
                                        ),
                                        keyboardActions = KeyboardActions(
                                            onGo = { browser.submit() },
                                            onDone = { browser.submit() },
                                        ),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .focusRequester(focusRequester)
                                            .onPreviewKeyEvent { ev ->
                                                if (ev.type == KeyEventType.KeyDown &&
                                                    (ev.key == Key.Enter || ev.key == Key.NumPadEnter)
                                                ) {
                                                    browser.submit()
                                                    true
                                                } else if (ev.type == KeyEventType.KeyDown &&
                                                    ev.key == Key.Backspace &&
                                                    textValue.text.isEmpty() &&
                                                    browser.site != null
                                                ) {
                                                    Feel.tick()
                                                    browser.leaveSite()
                                                    true
                                                } else {
                                                    false
                                                }
                                            },
                                    )
                                }
                            }

                            if (textValue.text.isNotEmpty() || browser.site != null) {
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .size(30.dp)
                                        .clip(CircleShape)
                                        .clickable {
                                            if (textValue.text.isEmpty()) {
                                                browser.leaveSite()
                                            } else {
                                                textValue = TextFieldValue("")
                                                browser.updateTyped("")
                                            }
                                        },
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Cancel,
                                        contentDescription = tr("Clear"),
                                        tint = colors.faint,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SuggestionsCard(
    browser: Browser,
    onFill: (String) -> Unit,
) {
    val colors = Palette.current
    val combined = browser.offers + browser.searches
    GlassSurface(
        shape = RoundedCornerShape(24.dp),
        alpha = 0.94f,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(2.dp),
            modifier = Modifier.padding(6.dp),
        ) {
            browser.siteOffer?.let { named ->
                SiteOfferRow(site = named, onClick = { browser.enterSite(named) })
            }
            combined.forEachIndexed { index, offer ->
                val isTop = index == 0 && browser.siteOffer == null
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(44.dp)
                        .clip(RoundedCornerShape(18.dp))
                        .background(if (isTop) colors.wash else Color.Transparent)
                        .clickable {
                            Feel.tick()
                            browser.takeSuggestion(offer)
                        }
                        .padding(start = 14.dp, end = if (offer.tabId != null) 14.dp else 4.dp),
                ) {
                    if (offer.isSearch) {
                        Icon(
                            imageVector = Icons.Rounded.Search,
                            contentDescription = null,
                            tint = colors.muted,
                            modifier = Modifier.size(15.dp),
                        )
                    }
                    Text(
                        text = offer.key,
                        fontSize = 15.sp,
                        fontWeight = if (isTop) FontWeight.Medium else FontWeight.Normal,
                        color = colors.ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = if (offer.title.isEmpty()) Modifier.weight(1f) else Modifier,
                    )
                    if (offer.title.isNotEmpty()) {
                        Text(
                            text = offer.title,
                            fontSize = 13.5.sp,
                            color = colors.muted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    if (offer.tabId != null) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.FilterNone,
                                contentDescription = null,
                                tint = colors.muted,
                                modifier = Modifier.size(13.dp),
                            )
                            Text(tr("Switch to tab"), fontSize = 12.sp, color = colors.muted)
                        }
                    } else {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(38.dp)
                                .clip(CircleShape)
                                .clickable {
                                    Feel.tick()
                                    onFill(offer.fillText)
                                },
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.NorthWest,
                                contentDescription = tr("Fill In"),
                                tint = colors.muted,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SiteOfferRow(
    site: SearchSite,
    onClick: () -> Unit,
) {
    val colors = Palette.current
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier
            .fillMaxWidth()
            .height(52.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(colors.wash)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp),
    ) {
        SiteIcon(url = site.home, size = 20.dp)
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = tr("Search %s", site.name),
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
                color = colors.ink,
                maxLines = 1,
            )
            Text(
                text = tr("Tap space twice to search this site"),
                fontSize = 12.sp,
                color = colors.muted,
                maxLines = 1,
            )
        }
        // Dual space-keycap hint badges matching Field.swift
        Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            repeat(2) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(width = 22.dp, height = 18.dp)
                        .clip(RoundedCornerShape(5.dp))
                        .border(0.75.dp, colors.muted.copy(alpha = 0.4f), RoundedCornerShape(5.dp)),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.SpaceBar,
                        contentDescription = null,
                        tint = colors.muted,
                        modifier = Modifier.size(12.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun StartSection(browser: Browser) {
    if (!Prefs.startPages) {
        StartGrid(browser = browser, allBookmarks = false)
        return
    }
    val pagerState = rememberPagerState(pageCount = { 2 })
    val scope = rememberCoroutineScope()
    val papered = LocalPapered.current
    val colors = Palette.current

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        HorizontalPager(state = pagerState, modifier = Modifier.fillMaxWidth()) { page ->
            StartGrid(browser = browser, allBookmarks = page == 1)
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(7.dp),
            modifier = Modifier
                .clickable {
                    Feel.tick()
                    scope.launch { pagerState.animateScrollToPage(1 - pagerState.currentPage) }
                }
                .padding(vertical = 4.dp),
        ) {
            repeat(2) { idx ->
                val active = pagerState.currentPage == idx
                val dotColor = if (papered) {
                    Color.White.copy(alpha = if (active) 1f else 0.45f)
                } else {
                    if (active) colors.ink else colors.muted.copy(alpha = 0.45f)
                }
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(dotColor),
                )
            }
        }
    }
}

@Composable
private fun StartGrid(
    browser: Browser,
    allBookmarks: Boolean,
) {
    val _histRev = browser.history.revision
    val marks = remember(Bookmarks.roots, allBookmarks) {
        val seen = HashSet<String>()
        Bookmarks.roots.filter { m ->
            if (m.isFolder) true else (m.url != null && seen.add(m.url))
        }.take(if (allBookmarks) 24 else 8)
    }
    val favouriteHosts = remember(marks) {
        marks.mapNotNull { it.url?.let(Address::host) }.toSet()
    }
    val often = remember(_histRev, favouriteHosts) {
        browser.history.top(12)
            .filter { !favouriteHosts.contains(Address.host(it.url)) }
            .take(8)
    }

    Column(
        verticalArrangement = Arrangement.spacedBy(16.dp),
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 4.dp),
    ) {
        if (allBookmarks) {
            if (marks.isEmpty()) {
                Text(
                    text = tr("Bookmarks you add show up here."),
                    fontSize = 14.sp,
                    color = overPaperColor(muted = true),
                    modifier = Modifier
                        .align(Alignment.CenterHorizontally)
                        .padding(vertical = 24.dp),
                )
            } else {
                BookmarksTileGroup(browser = browser, marks = marks, showEdit = true)
            }
        } else {
            if (Prefs.startBookmarks && marks.isNotEmpty()) {
                BookmarksTileGroup(browser = browser, marks = marks, showEdit = false)
            }
            if (Prefs.startOften && often.isNotEmpty()) {
                OftenTileGroup(browser = browser, sites = often)
            }
        }
    }
}

@Composable
private fun BookmarksTileGroup(
    browser: Browser,
    marks: List<Bookmark>,
    showEdit: Boolean,
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 6.dp),
        ) {
            Text(
                text = tr("Bookmarks"),
                style = TextStyle(
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    color = overPaperColor(muted = true),
                    shadow = overPaperShadow(),
                ),
            )
            Spacer(Modifier.weight(1f))
            if (showEdit) {
                Text(
                    text = tr("Edit"),
                    style = TextStyle(
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        color = overPaperColor(muted = false),
                        shadow = overPaperShadow(),
                    ),
                    modifier = Modifier.clickable {
                        Feel.tick()
                        browser.bookmarkFolderId = null
                        browser.showingBookmarks = true
                    },
                )
            }
        }
        marks.chunked(4).forEach { row ->
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                row.forEach { mark ->
                    StartBookmarkTile(browser = browser, mark = mark, modifier = Modifier.weight(1f))
                }
                repeat(4 - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun StartBookmarkTile(
    browser: Browser,
    mark: Bookmark,
    modifier: Modifier = Modifier,
) {
    val colors = Palette.current
    var menuOpen by remember { mutableStateOf(false) }

    Box(modifier = modifier, contentAlignment = Alignment.TopCenter) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier
                .fillMaxWidth()
                .combinedClickable(
                    onClick = {
                        Feel.tick()
                        if (mark.isFolder) {
                            browser.bookmarkFolderId = mark.id
                            browser.showingBookmarks = true
                        } else if (mark.url != null) {
                            browser.takeSuggestion(Suggestion(mark.url, mark.title, mark.url))
                        }
                    },
                    onLongClick = {
                        if (!mark.isFolder) {
                            Feel.nudge()
                            menuOpen = true
                        }
                    },
                ),
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(56.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(colors.wash.copy(alpha = 0.88f)),
            ) {
                if (mark.isFolder) {
                    Icon(
                        imageVector = Icons.Rounded.Folder,
                        contentDescription = null,
                        tint = colors.ink,
                        modifier = Modifier.size(24.dp),
                    )
                } else {
                    SiteIcon(url = mark.url, size = 30.dp)
                }
            }
            Text(
                text = mark.title.ifBlank { mark.url?.let(Address::host) ?: "" },
                style = TextStyle(
                    fontSize = 11.5.sp,
                    color = overPaperColor(),
                    shadow = overPaperShadow(),
                ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (!mark.isFolder) {
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                DropdownMenuItem(
                    text = { Text(tr("Remove from Bookmarks")) },
                    onClick = {
                        menuOpen = false
                        Bookmarks.remove(mark.id)
                    },
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun OftenTileGroup(
    browser: Browser,
    sites: List<Suggestion>,
) {
    val colors = Palette.current
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            text = tr("Often visited"),
            style = TextStyle(
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                color = overPaperColor(muted = true),
                shadow = overPaperShadow(),
            ),
            modifier = Modifier.padding(horizontal = 6.dp),
        )
        sites.chunked(4).forEach { row ->
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                row.forEach { site ->
                    var menuOpen by remember { mutableStateOf(false) }
                    Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.TopCenter) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .combinedClickable(
                                    onClick = {
                                        Feel.tick()
                                        browser.takeSuggestion(site)
                                    },
                                    onLongClick = {
                                        Feel.nudge()
                                        menuOpen = true
                                    },
                                ),
                        ) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .size(56.dp)
                                    .clip(RoundedCornerShape(16.dp))
                                    .background(colors.wash.copy(alpha = 0.88f)),
                            ) {
                                SiteIcon(url = site.url, size = 30.dp)
                            }
                            Text(
                                text = Address.host(site.url),
                                fontSize = 11.5.sp,
                                color = overPaperColor(),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                            if (!Bookmarks.contains(site.url)) {
                                DropdownMenuItem(
                                    text = { Text(tr("Add to Bookmarks")) },
                                    onClick = {
                                        menuOpen = false
                                        Bookmarks.add(site.url, "")
                                        browser.say("Added to Bookmarks")
                                    },
                                )
                            }
                            DropdownMenuItem(
                                text = { Text(tr("Remove from Often Visited")) },
                                onClick = {
                                    menuOpen = false
                                    browser.history.removeSite(site.key)
                                },
                            )
                        }
                    }
                }
                repeat(4 - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}
