package io.github.akrishna87.lumen.ui

import android.view.LayoutInflater
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.statusBarsPadding
import io.github.akrishna87.lumen.TextReader
import io.github.akrishna87.lumen.TextLine
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.foundation.layout.offset
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.exifinterface.media.ExifInterface
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import coil.compose.AsyncImage
import coil.request.ImageRequest
import io.github.akrishna87.lumen.Format
import io.github.akrishna87.lumen.LibraryState
import io.github.akrishna87.lumen.MediaItem
import io.github.akrishna87.lumen.R
import io.github.akrishna87.lumen.Thumbnails
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The full-screen viewer, like Photos: swipe between items, tap to hide the bars (the background
 * goes black), pinch or double-tap to zoom, swipe down to close. Videos play in place.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Viewer(
    target: ViewerTarget,
    state: LibraryState,
    favorites: Set<Long>,
    actions: GalleryActions,
    /** The photo on screen changed; the grid underneath scrolls to it. */
    onCurrentChange: (Long) -> Unit,
    /** The viewer has finished closing (after shrinking back into its thumbnail). */
    onClose: () -> Unit,
    /** An edited copy was saved (its id), or saving failed (null). */
    onEdited: (Long?) -> Unit,
) {
    val apple = LocalApple.current
    val context = LocalContext.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()

    // The list as it was when the viewer opened (so un-hearting in Favorites doesn't yank the photo
    // away), minus anything deleted (or, in Recently Deleted, recovered) since.
    val snapshot = remember(target) { target.album.items(state, favorites) }
    val present = remember(state, target) {
        when {
            target.album.isTrash -> state.trash
            target.album.isHidden -> state.hidden
            else -> state.items
        }.mapTo(HashSet()) { it.id }
    }
    // Deleted items leave like in Photos: the photo shrinks and fades, then the next one slides in.
    var hidden by remember { mutableStateOf(emptySet<Long>()) }
    var vanish by remember { mutableFloatStateOf(1f) }
    var arrive by remember { mutableFloatStateOf(1f) }
    val items = remember(snapshot, present, hidden) { snapshot.filter { it.id in present && it.id !in hidden } }
    if (items.isEmpty()) {
        LaunchedEffect(Unit) { onClose() }
        return
    }

    val pager = rememberPagerState(initialPage = snapshot.indexOfFirst { it.id == target.startId }.coerceAtLeast(0)) { items.size }
    val current = items[pager.currentPage.coerceIn(0, items.lastIndex)]

    var chrome by remember { mutableStateOf(true) }
    var zoomed by remember { mutableStateOf(false) }
    var dismissY by remember { mutableFloatStateOf(0f) }
    // How the photo on screen is zoomed and panned, so closing can shrink it from there.
    var zoomScale by remember { mutableFloatStateOf(1f) }
    var zoomOffset by remember { mutableStateOf(Offset.Zero) }
    var showInfo by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<MediaItem?>(null) }
    // Live Text: the lines found in the photo on screen (and its size when read), while showing them.
    var liveText by remember { mutableStateOf<Pair<List<TextLine>, android.util.Size>?>(null) }
    var readingText by remember { mutableStateOf(false) }
    var copied by remember { mutableStateOf(false) }
    // The Live Text lines picked for copying (indexes into the lines), in the order they're on the photo.
    var picked by remember { mutableStateOf(emptySet<Int>()) }

    // One player for the whole viewer; it follows whichever video is on screen.
    val player = remember { ExoPlayer.Builder(context).build() }
    var playing by remember { mutableStateOf(false) }
    var firstFrame by remember { mutableStateOf(false) }
    var muted by remember { mutableStateOf(false) }
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) { playing = isPlaying }
            override fun onRenderedFirstFrame() { firstFrame = true }
        }
        player.addListener(listener)
        onDispose {
            player.removeListener(listener)
            player.release()
        }
    }
    LaunchedEffect(current.id) {
        liveText = null
        picked = emptySet()
        onCurrentChange(current.id)
        firstFrame = false
        if (current.isVideo) {
            player.setMediaItem(androidx.media3.common.MediaItem.fromUri(current.uri))
            player.prepare()
            player.playWhenReady = true
        } else {
            player.stop()
            player.clearMediaItems()
        }
        zoomed = false
    }
    LaunchedEffect(muted) { player.volume = if (muted) 0f else 1f }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { player.pause() }

    // Opening grows the photo out of its thumbnail and closing shrinks it back, like Photos. While
    // that runs, a copy of the thumbnail ("hero") moves between the two rectangles and the pager
    // waits invisibly underneath (so the full photo is already loading).
    var rootSize by remember { mutableStateOf(IntSize.Zero) }
    var phase by remember { mutableStateOf(Phase.OPENING) }
    val hero = remember { Animatable(0f) }
    var heroItem by remember { mutableStateOf<MediaItem?>(null) }
    var heroFrom by remember { mutableStateOf<Rect?>(null) }
    var heroTo by remember { mutableStateOf(Rect.Zero) }
    val heroSpec = tween<Float>(320, easing = FastOutSlowInEasing)

    LaunchedEffect(rootSize.width > 0) {
        if (rootSize.width == 0 || phase != Phase.OPENING) return@LaunchedEffect
        val item = items[pager.currentPage.coerceIn(0, items.lastIndex)]
        heroItem = item
        heroFrom = ThumbBounds.visible(item.id, rootSize.height.toFloat())
        heroTo = fittedRect(item, rootSize)
        hero.animateTo(1f, heroSpec)
        if (phase == Phase.OPENING) phase = Phase.OPEN // not if Back was pressed mid-way
    }

    fun close() {
        if (phase == Phase.CLOSING) return
        val item = items[pager.currentPage.coerceIn(0, items.lastIndex)]
        // Start from where the photo is now, including any swipe-down in progress.
        val rest = fittedRect(item, rootSize)
        val shrink = (1f - min(0.3f, dismissY / 3000f)) * zoomScale
        val cx = rest.center.x + zoomOffset.x
        val cy = rest.center.y + zoomOffset.y + dismissY
        val start = Rect(cx - rest.width * shrink / 2, cy - rest.height * shrink / 2, cx + rest.width * shrink / 2, cy + rest.height * shrink / 2)
        showInfo = false
        phase = Phase.CLOSING
        heroItem = item
        heroTo = start
        heroFrom = null
        scope.launch {
            player.pause()
            hero.snapTo(1f)
            // Give the grid underneath a couple of frames to scroll this photo into view.
            withFrameNanos { }
            withFrameNanos { }
            heroFrom = ThumbBounds.visible(item.id, rootSize.height.toFloat())
            hero.animateTo(0f, heroSpec)
            onClose()
        }
    }

    BackHandler { close() }

    LaunchedEffect(actions.removed) {
        hidden = hidden intersect actions.removed // Undo brings a photo back
        val gone = actions.removed - hidden
        if (gone.isEmpty()) return@LaunchedEffect
        val showingGone = current.id in gone
        if (showingGone) {
            player.pause()
            animate(1f, 0f, animationSpec = tween(220)) { v, _ -> vanish = v }
        }
        hidden = hidden + gone
        vanish = 1f
        if (showingGone) {
            arrive = 0f
            animate(0f, 1f, animationSpec = tween(280)) { v, _ -> arrive = v }
        }
    }

    val dismissProgress = min(1f, abs(dismissY) / with(density) { 400.dp.toPx() })
    val black = !chrome || apple.dark
    // With the bars hidden the background is black, so the status bar icons turn white.
    LightBarIcons(enabled = !chrome)
    val background by animateColorAsState(if (black) Color.Black else apple.background, label = "viewerBg")
    val closeDistance = with(density) { 110.dp.toPx() }

    val backdrop = when (phase) {
        Phase.OPENING -> hero.value
        Phase.OPEN -> 1f - dismissProgress
        Phase.CLOSING -> hero.value * (1f - dismissProgress)
    }
    val settled = phase == Phase.OPEN

    Box(Modifier.fillMaxSize().onSizeChanged { rootSize = it }.background(background.copy(alpha = backdrop))) {
        HorizontalPager(
            state = pager,
            modifier = Modifier.fillMaxSize().graphicsLayer { alpha = if (settled) 1f else 0f },
            pageSpacing = 14.dp,
            beyondViewportPageCount = 1,
            userScrollEnabled = !zoomed && dismissY == 0f && liveText == null,
            key = { items[it].id },
        ) { page ->
            val item = items[page]
            val active = page == pager.currentPage
            ZoomablePage(
                item = item,
                active = active,
                zoomEnabled = !item.isVideo,
                dismissY = if (active) dismissY else 0f,
                onTap = { chrome = !chrome },
                onZoomedChange = { if (active) zoomed = it },
                onTransform = { s, o ->
                    if (active) {
                        zoomScale = s
                        zoomOffset = o
                    }
                },
                onDismissDrag = { dismissY = it },
                onDismissEnd = { distance ->
                    if (distance > closeDistance) close()
                    else scope.launch { animate(dismissY, 0f) { v, _ -> dismissY = v } }
                },
            ) {
                Box(
                    Modifier.fillMaxSize().graphicsLayer {
                        if (active) {
                            alpha = vanish * arrive
                            scaleX = 0.8f + 0.2f * vanish
                            scaleY = 0.8f + 0.2f * vanish
                            translationX = (1f - arrive) * size.width * 0.3f
                        }
                    },
                    contentAlignment = Alignment.Center,
                ) {
                    if (item.isVideo) {
                        VideoPage(item, player, active, firstFrame)
                    } else {
                        PhotoPage(item)
                    }
                }
            }
        }

        val heroShot = heroItem
        if (!settled && heroShot != null && rootSize.width > 0) {
            val from = heroFrom
            val rect = if (from != null) lerp(from, heroTo, hero.value) else heroTo
            Box(
                Modifier.offset { IntOffset(rect.left.roundToInt(), rect.top.roundToInt()) }
                    .size(with(density) { rect.width.toDp() }, with(density) { rect.height.toDp() })
                    // With no thumbnail on screen to grow from, the photo just fades.
                    .graphicsLayer { alpha = if (from != null) 1f else hero.value },
            ) {
                ThumbImage(heroShot, Modifier.fillMaxSize())
            }
        }

        // Live Text: the text Lumen found in this photo, outlined. Tap lines to pick them, then
        // Copy copies just those; with none picked, Copy All copies everything.
        liveText?.let { (lines, size) ->
            val photo = fittedRect(current, rootSize)
            val scale = photo.width / size.width
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.3f)).tap { liveText = null; picked = emptySet() }) {
                // The outlines follow the photo if it was zoomed when Live Text was turned on.
                Box(
                    Modifier.fillMaxSize().graphicsLayer {
                        scaleX = zoomScale
                        scaleY = zoomScale
                        translationX = zoomOffset.x
                        translationY = zoomOffset.y
                    },
                ) {
                    lines.forEachIndexed { i, line ->
                        val box = line.box
                        val on = i in picked
                        Box(
                            Modifier.offset { IntOffset((photo.left + box.left * scale).roundToInt() - 4, (photo.top + box.top * scale).roundToInt() - 4) }
                                .size(with(density) { (box.width() * scale + 8).toDp() }, with(density) { (box.height() * scale + 8).toDp() })
                                .graphicsLayer { rotationZ = line.tilt } // along slanted text
                                .clip(RoundedCornerShape(5.dp)).background(if (on) apple.tint.copy(alpha = 0.45f) else Color.White.copy(alpha = 0.28f))
                                .border(if (on) 2.dp else 1.dp, if (on) apple.tint else Color.White, RoundedCornerShape(5.dp))
                                .tap { picked = if (on) picked - i else picked + i }
                                .semantics { contentDescription = line.text; selected = on },
                        )
                    }
                }
            }
            val chosen = lines.filterIndexed { i, _ -> i in picked }
            Column(
                Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(start = 24.dp, end = 24.dp, bottom = 140.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                if (chosen.isEmpty()) {
                    // Picking isn't obvious from the outlines alone.
                    Text(
                        "Tap text to pick the lines to copy",
                        style = AppleType.footnote.copy(fontWeight = FontWeight.SemiBold),
                        color = Color.White,
                        modifier = Modifier.padding(bottom = 10.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.6f))
                            .padding(horizontal = 14.dp, vertical = 7.dp),
                    )
                } else {
                    // What will be copied, so a line read wrongly can be seen before pasting it.
                    Text(
                        chosen.joinToString("\n") { it.text },
                        style = AppleType.subheadline,
                        color = Color.White,
                        maxLines = 5,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(bottom = 10.dp).clip(RoundedCornerShape(12.dp)).background(Color.Black.copy(alpha = 0.7f))
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (chosen.isNotEmpty()) {
                        CapsuleButton("Clear", overMedia = true) { picked = emptySet() }
                        Spacer(Modifier.width(10.dp))
                    }
                    CapsuleButton(if (chosen.isEmpty()) "Copy All" else "Copy " + Format.plural(chosen.size, "Line"), overMedia = true) {
                        copyText(context, (chosen.ifEmpty { lines }).joinToString("\n") { it.text })
                        picked = emptySet()
                        copied = true
                    }
                }
            }
        }
        if (copied) {
            LaunchedEffect(Unit) {
                delay(2500) // as long as the app's other notes
                copied = false
            }
            Text(
                "Copied",
                style = AppleType.subheadline.copy(fontWeight = FontWeight.SemiBold),
                color = Color.White,
                modifier = Modifier.align(Alignment.Center).clip(CircleShape).background(Color.Black.copy(alpha = 0.7f)).padding(horizontal = 18.dp, vertical = 9.dp),
            )
        }

        // The Live Text button, on photos where the background reading found text.
        val hasText = !current.isVideo && !state.text[current.id].isNullOrBlank()
        if (hasText && chrome && dismissY == 0f && settled) {
            Box(
                Modifier.align(Alignment.TopEnd).statusBarsPadding().padding(top = 56.dp, end = 12.dp).size(40.dp).clip(CircleShape)
                    .background(if (liveText != null) apple.tint else Color.Black.copy(alpha = 0.45f))
                    .tap {
                        if (liveText != null) { liveText = null; picked = emptySet() }
                        else if (!readingText) {
                            readingText = true
                            val item = current
                            scope.launch {
                                val found = TextReader.lines(context, item)
                                readingText = false
                                // Only if the same photo is still on screen.
                                if (items.getOrNull(pager.currentPage)?.id == item.id && found != null) liveText = found
                            }
                        }
                    }
                    .semantics { contentDescription = "Live Text" },
                contentAlignment = Alignment.Center,
            ) {
                Icon(AppIcons.LiveText, null, tint = Color.White, modifier = Modifier.size(22.dp).graphicsLayer { alpha = if (readingText) 0.4f else 1f })
            }
        }

        // Video play button in the middle while paused (as Photos shows), only when the bars are up.
        if (current.isVideo && !playing && chrome && dismissY == 0f && settled) {
            Box(
                Modifier.align(Alignment.Center).size(72.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.4f))
                    .tap { player.playOrReplay() }.semantics { contentDescription = "Play" },
                contentAlignment = Alignment.Center,
            ) {
                Icon(AppIcons.Play, null, tint = Color.White, modifier = Modifier.padding(start = 4.dp).size(36.dp))
            }
        }

        AnimatedVisibility(chrome && dismissY == 0f && settled, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.align(Alignment.TopCenter)) {
            NavBar(
                title = Format.dayTitle(current.date),
                subtitle = Format.time(current.dateTime),
                onBack = { close() },
                trailing = {
                    // Not for videos, GIFs (saving would flatten them), the trash, or Hidden (the copy
                    // would land in the Library for anyone to see).
                    val album = target.album
                    if (!current.isVideo && !current.isAnimated && !album.isTrash && !album.isHidden) {
                        BarText("Edit") { editing = current }
                    }
                    if (current.isVideo) BarIcon(if (muted) AppIcons.Muted else AppIcons.Speaker, if (muted) "Unmute" else "Mute") { muted = !muted }
                    if (!target.album.isTrash) BarIcon(AppIcons.Ellipsis, "More") { actions.more(listOf(current), target.album) }
                },
            )
        }

        AnimatedVisibility(chrome && dismissY == 0f && settled, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.align(Alignment.BottomCenter)) {
            Column(Modifier.fillMaxWidth().background(apple.bar)) {
                if (current.isVideo) VideoControls(player, playing, current)
                Filmstrip(items, pager.currentPage) { scope.launch { pager.scrollToPage(it) } }
                Hairline()
                Row(
                    Modifier.fillMaxWidth().navigationBarsPadding().height(49.dp).padding(horizontal = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    if (target.album.isTrash) {
                        BarText("Delete", color = apple.red) { actions.deleteForever(listOf(current)) }
                        Text(daysLeft(current), style = AppleType.footnote, color = apple.secondaryLabel)
                        BarText("Recover") { actions.recover(listOf(current)) }
                    } else {
                        val favorite = current.id in favorites
                        BarIcon(AppIcons.Share, "Share") { actions.share(listOf(current)) }
                        BarIcon(if (favorite) AppIcons.HeartFill else AppIcons.Heart, if (favorite) "Unfavorite" else "Favorite") { actions.toggleFavorite(current) }
                        BarIcon(AppIcons.Info, "Info") { showInfo = true }
                        BarIcon(AppIcons.Trash, "Delete") { actions.delete(listOf(current)) }
                    }
                }
            }
        }

        if (showInfo) {
            ModalBottomSheet(
                onDismissRequest = { showInfo = false },
                sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
                containerColor = apple.groupedBackground,
                shape = RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp),
                dragHandle = { Box(Modifier.padding(top = 6.dp, bottom = 4.dp).size(36.dp, 5.dp).clip(CircleShape).background(apple.tertiaryLabel)) },
            ) {
                InfoPanel(current, onDone = { showInfo = false })
            }
        }

        editing?.let { item ->
            Editor(
                item = item,
                onCancel = { editing = null },
                onSaved = { id ->
                    editing = null
                    onEdited(id)
                },
            )
        }
    }
}

/**
 * A page that can be pinched or double-tapped to zoom (and panned while zoomed), or dragged down
 * to close the viewer. Sideways drags are left to the pager.
 */
@Composable
private fun ZoomablePage(
    item: MediaItem,
    active: Boolean,
    zoomEnabled: Boolean,
    dismissY: Float,
    onTap: () -> Unit,
    onZoomedChange: (Boolean) -> Unit,
    onTransform: (Float, Offset) -> Unit,
    onDismissDrag: (Float) -> Unit,
    onDismissEnd: (Float) -> Unit,
    content: @Composable () -> Unit,
) {
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    var box by remember { mutableStateOf(IntSize.Zero) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(active) {
        if (!active) { scale = 1f; offset = Offset.Zero }
    }
    LaunchedEffect(scale > 1.01f) { onZoomedChange(scale > 1.01f) }
    LaunchedEffect(active) {
        if (active) snapshotFlow { scale to offset }.collect { (s, o) -> onTransform(s, o) }
    }

    /** The photo's size on screen at 1×, fitted into the page. */
    fun fitted(): Size {
        if (item.width <= 0 || item.height <= 0 || box.width == 0) return Size(box.width.toFloat(), box.height.toFloat())
        val ratio = min(box.width.toFloat() / item.width, box.height.toFloat() / item.height)
        return Size(item.width * ratio, item.height * ratio)
    }

    fun clamp(o: Offset, s: Float): Offset {
        val f = fitted()
        val maxX = max(0f, (f.width * s - box.width) / 2)
        val maxY = max(0f, (f.height * s - box.height) / 2)
        return Offset(o.x.coerceIn(-maxX, maxX), o.y.coerceIn(-maxY, maxY))
    }

    fun animateTo(targetScale: Float, targetOffset: Offset) {
        val fromScale = scale
        val fromOffset = offset
        scope.launch {
            animate(0f, 1f) { t, _ ->
                scale = fromScale + (targetScale - fromScale) * t
                offset = fromOffset + (targetOffset - fromOffset) * t
            }
        }
    }

    Box(
        Modifier.fillMaxSize()
            .onSizeChanged { box = it }
            .pointerInput(item.id, zoomEnabled) {
                detectTapGestures(
                    onTap = { onTap() },
                    onDoubleTap = { tap ->
                        if (!zoomEnabled) return@detectTapGestures
                        if (scale > 1.01f) {
                            animateTo(1f, Offset.Zero)
                        } else {
                            val s = 2.5f
                            val center = Offset(box.width / 2f, box.height / 2f)
                            animateTo(s, clamp((center - tap) * (s - 1f), s))
                        }
                    },
                )
            }
            .pointerInput(item.id, zoomEnabled) {
                val slop = viewConfiguration.touchSlop
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    var mode = Mode.UNDECIDED
                    var travel = Offset.Zero
                    var drag = 0f
                    do {
                        val event = awaitPointerEvent()
                        val fingers = event.changes.count { it.pressed }
                        if (mode == Mode.UNDECIDED) {
                            travel += event.calculatePan()
                            mode = when {
                                fingers >= 2 && zoomEnabled -> Mode.TRANSFORM
                                travel.getDistance() < slop -> Mode.UNDECIDED
                                scale > 1.01f -> Mode.TRANSFORM
                                travel.y > 0 && abs(travel.y) > abs(travel.x) * 1.4f -> Mode.DISMISS
                                else -> Mode.PAGER
                            }
                        }
                        when (mode) {
                            Mode.TRANSFORM -> {
                                val zoom = if (fingers >= 2) event.calculateZoom() else 1f
                                val pan = event.calculatePan()
                                val centroid = event.calculateCentroid(useCurrent = true).takeIf { it != Offset.Unspecified } ?: Offset.Zero
                                val center = Offset(box.width / 2f, box.height / 2f)
                                val newScale = (scale * zoom).coerceIn(0.8f, 6f)
                                val anchored = centroid + pan - center - (centroid - center - offset) * (newScale / scale)
                                scale = newScale
                                offset = if (newScale >= 1f) clamp(anchored, newScale) else anchored
                                event.changes.forEach { if (it.positionChanged()) it.consume() }
                            }
                            Mode.DISMISS -> {
                                drag = max(0f, drag + event.calculatePan().y)
                                onDismissDrag(drag)
                                event.changes.forEach { if (it.positionChanged()) it.consume() }
                            }
                            else -> Unit
                        }
                    } while (event.changes.any { it.pressed })
                    when (mode) {
                        Mode.TRANSFORM -> if (scale < 1f) animateTo(1f, Offset.Zero)
                        Mode.DISMISS -> onDismissEnd(drag)
                        else -> Unit
                    }
                }
            }
            .graphicsLayer {
                val shrink = 1f - min(0.3f, dismissY / 3000f)
                scaleX = scale * shrink
                scaleY = scale * shrink
                translationX = offset.x
                translationY = offset.y + dismissY
            },
        contentAlignment = Alignment.Center,
    ) {
        content()
    }
}

private enum class Mode { UNDECIDED, TRANSFORM, DISMISS, PAGER }

private enum class Phase { OPENING, OPEN, CLOSING }

/** Plays, from the start if the video had finished. */
private fun Player.playOrReplay() {
    if (playbackState == Player.STATE_ENDED) seekTo(0)
    play()
}

/** Puts text on the clipboard. */
private fun copyText(context: android.content.Context, text: String) {
    context.getSystemService(android.content.ClipboardManager::class.java)
        ?.setPrimaryClip(android.content.ClipData.newPlainText("Text from a photo", text))
}

/** Where a photo sits on screen at 1×: as large as fits, centred. */
private fun fittedRect(item: MediaItem, box: IntSize): Rect {
    val bw = box.width.toFloat()
    val bh = box.height.toFloat()
    val (w, h) = when {
        item.width > 0 && item.height > 0 -> item.width.toFloat() to item.height.toFloat()
        else -> Thumbnails.cached(item)?.let { it.width.toFloat() to it.height.toFloat() } ?: (1f to 1f)
    }
    val ratio = min(bw / w, bh / h)
    val fw = w * ratio
    val fh = h * ratio
    return Rect((bw - fw) / 2, (bh - fh) / 2, (bw + fw) / 2, (bh + fh) / 2)
}

@Composable
private fun PhotoPage(item: MediaItem) {
    val context = LocalContext.current
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        // The small thumbnail shows at once; the full photo replaces it a moment later.
        ThumbImage(item, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
        AsyncImage(
            model = remember(item.id) { ImageRequest.Builder(context).data(item.uri).size(2048).build() },
            contentDescription = item.description,
            contentScale = ContentScale.Fit,
            modifier = Modifier.fillMaxSize(),
        )
    }
}

@Composable
private fun VideoPage(item: MediaItem, player: ExoPlayer, active: Boolean, firstFrame: Boolean) {
    Box(Modifier.fillMaxSize().semantics { contentDescription = item.description }, contentAlignment = Alignment.Center) {
        if (active) {
            AndroidView(
                factory = { ctx -> (LayoutInflater.from(ctx).inflate(R.layout.player_view, null) as PlayerView).also { it.player = player } },
                onRelease = { it.player = null },
                modifier = Modifier.fillMaxSize(),
            )
        }
        if (!active || !firstFrame) ThumbImage(item, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
    }
}

/** Play/pause, a thin scrubber and the time, above the toolbar while a video is showing. */
@Composable
private fun VideoControls(player: ExoPlayer, playing: Boolean, item: MediaItem) {
    val apple = LocalApple.current
    var position by remember { mutableLongStateOf(0L) }
    var duration by remember(item.id) { mutableLongStateOf(item.durationMs) }
    var scrubbing by remember { mutableStateOf<Float?>(null) }
    LaunchedEffect(item.id) {
        while (true) {
            if (scrubbing == null) position = player.currentPosition
            player.duration.takeIf { it > 0 }?.let { duration = it }
            delay(200)
        }
    }
    val fraction = scrubbing ?: if (duration > 0) (position.toFloat() / duration).coerceIn(0f, 1f) else 0f
    Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 16.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        BarIcon(if (playing) AppIcons.Pause else AppIcons.Play, if (playing) "Pause" else "Play", tint = apple.label, size = 22.dp) {
            if (playing) player.pause() else player.playOrReplay()
        }
        Text(Format.duration((fraction * duration).toLong()), style = AppleType.caption1.copy(fontWeight = FontWeight.Medium), color = apple.secondaryLabel, modifier = Modifier.width(44.dp), textAlign = TextAlign.End)
        Spacer(Modifier.width(10.dp))
        BoxWithConstraints(
            Modifier.weight(1f).height(28.dp)
                .pointerInput(item.id) {
                    detectTapGestures { p -> player.seekTo((p.x / size.width * duration).toLong()) }
                }
                .pointerInput(item.id) {
                    detectHorizontalDragGestures(
                        onDragStart = { p -> scrubbing = (p.x / size.width).coerceIn(0f, 1f) },
                        onDragEnd = {
                            scrubbing?.let { player.seekTo((it * duration).toLong()) }
                            scrubbing = null
                        },
                        onDragCancel = { scrubbing = null },
                    ) { change, _ ->
                        scrubbing = (change.position.x / size.width).coerceIn(0f, 1f)
                        change.consume()
                    }
                }
                .semantics { contentDescription = "Playback position" },
            contentAlignment = Alignment.CenterStart,
        ) {
            val thick = if (scrubbing != null) 7.dp else 4.dp
            Box(Modifier.fillMaxWidth().height(thick).clip(CircleShape).background(apple.fill))
            Box(Modifier.width(maxWidth * fraction).height(thick).clip(CircleShape).background(apple.label.copy(alpha = 0.75f)))
        }
        Spacer(Modifier.width(10.dp))
        Text("-" + Format.duration(((1 - fraction) * duration).toLong()), style = AppleType.caption1.copy(fontWeight = FontWeight.Medium), color = apple.secondaryLabel, modifier = Modifier.width(48.dp))
    }
}

/** The strip of small thumbnails above the toolbar; the current one is wider. */
@Composable
private fun Filmstrip(items: List<MediaItem>, current: Int, onPick: (Int) -> Unit) {
    val apple = LocalApple.current
    val list = rememberLazyListState(initialFirstVisibleItemIndex = current)
    LaunchedEffect(current) { list.animateScrollToItem(current) }
    BoxWithConstraints(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        val side = maxWidth / 2 - 22.dp
        LazyRow(
            state = list,
            contentPadding = PaddingValues(start = side, end = side),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            itemsIndexed(items, key = { _, it -> it.id }) { i, item ->
                val selected = i == current
                Box(
                    Modifier.padding(horizontal = if (selected) 4.dp else 0.dp).size(if (selected) 36.dp else 26.dp, 40.dp)
                        .clip(RoundedCornerShape(2.dp)).background(apple.placeholder).tap { onPick(i) },
                ) {
                    ThumbImage(item, Modifier.fillMaxSize())
                }
            }
        }
    }
}

/** What Photos shows under the (i) button: date, camera, file details and exposure. */
@Composable
private fun InfoPanel(item: MediaItem, onDone: () -> Unit) {
    val apple = LocalApple.current
    val context = LocalContext.current
    val exif by produceState<CameraInfo?>(null, item.id) {
        value = withContext(Dispatchers.IO) { CameraInfo.read(context, item) }
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 28.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(Format.infoDate(item.dateTime), style = AppleType.headline, color = apple.label, modifier = Modifier.weight(1f))
            BarText("Done", bold = true, onClick = onDone)
        }
        Spacer(Modifier.height(12.dp))
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(apple.cell)) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(exif?.camera ?: if (item.isVideo) "Video" else "No Camera Information", style = AppleType.headline, color = apple.label, modifier = Modifier.weight(1f))
                Text(
                    item.format,
                    style = AppleType.caption1.copy(fontWeight = FontWeight.SemiBold),
                    color = apple.secondaryLabel,
                    modifier = Modifier.clip(RoundedCornerShape(5.dp)).background(apple.fill).padding(horizontal = 6.dp, vertical = 2.dp),
                )
            }
            Hairline()
            Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                exif?.lens?.let { Text(it, style = AppleType.subheadline, color = apple.label) }
                Text(item.fileName, style = AppleType.subheadline, color = apple.secondaryLabel)
                val details = listOfNotNull(
                    if (item.isVideo) null else Format.megapixels(item.width, item.height),
                    if (item.width > 0) "${item.width} × ${item.height}" else null,
                    if (item.isVideo) Format.duration(item.durationMs) else null,
                    Format.size(item.sizeBytes),
                )
                Text(details.joinToString(" • "), style = AppleType.subheadline, color = apple.secondaryLabel)
            }
            val exposure = exif?.exposure.orEmpty()
            if (exposure.isNotEmpty()) {
                Hairline()
                Row(Modifier.fillMaxWidth().height(36.dp), verticalAlignment = Alignment.CenterVertically) {
                    exposure.forEachIndexed { i, value ->
                        if (i > 0) Box(Modifier.width(0.5.dp).height(18.dp).background(apple.separator))
                        Text(value, style = AppleType.footnote, color = apple.secondaryLabel, textAlign = TextAlign.Center, modifier = Modifier.weight(1f))
                    }
                }
            }
        }
        Spacer(Modifier.height(14.dp))
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(apple.cell)) {
            AppleRow("Album", value = item.albumName, chevron = false, showDivider = false)
        }
    }
}

/** Camera details from a photo's EXIF data, formatted the way Photos shows them. */
private data class CameraInfo(val camera: String?, val lens: String?, val exposure: List<String>) {
    companion object {
        fun read(context: android.content.Context, item: MediaItem): CameraInfo? {
            if (item.isVideo) return null
            return try {
                context.contentResolver.openInputStream(item.uri)?.use { stream ->
                    val exif = ExifInterface(stream)
                    val make = exif.getAttribute(ExifInterface.TAG_MAKE)?.trim().orEmpty()
                    val model = exif.getAttribute(ExifInterface.TAG_MODEL)?.trim().orEmpty()
                    val camera = when {
                        model.isEmpty() -> make.ifEmpty { null }
                        make.isEmpty() || model.startsWith(make, ignoreCase = true) -> model
                        else -> "$make $model"
                    }
                    val focal = exif.getAttributeInt(ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM, 0).takeIf { it > 0 }
                        ?: exif.getAttributeDouble(ExifInterface.TAG_FOCAL_LENGTH, 0.0).takeIf { it > 0 }?.roundToInt()
                    val aperture = exif.getAttributeDouble(ExifInterface.TAG_F_NUMBER, 0.0).takeIf { it > 0 }
                    val iso = exif.getAttributeInt(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY, 0).takeIf { it > 0 }
                    val bias = exif.getAttributeDouble(ExifInterface.TAG_EXPOSURE_BIAS_VALUE, Double.NaN).takeIf { !it.isNaN() }
                    val time = exif.getAttributeDouble(ExifInterface.TAG_EXPOSURE_TIME, 0.0).takeIf { it > 0 }
                    val lens = exif.getAttribute(ExifInterface.TAG_LENS_MODEL)?.trim()?.ifEmpty { null }
                        ?: listOfNotNull(focal?.let { "$it mm" }, aperture?.let { String.format(Locale.US, "ƒ%.1f", it) }).joinToString(" ").ifEmpty { null }
                    val exposure = listOfNotNull(
                        iso?.let { "ISO $it" },
                        focal?.let { "$it mm" },
                        bias?.let { String.format(Locale.US, if (it == 0.0) "0 ev" else "%+.1f ev", it) },
                        aperture?.let { String.format(Locale.US, "ƒ%.1f", it) },
                        time?.let { if (it >= 1) String.format(Locale.US, "%.0f s", it) else "1/${(1 / it).roundToInt()} s" },
                    )
                    if (camera == null && lens == null && exposure.isEmpty()) null else CameraInfo(camera, lens, exposure)
                }
            } catch (e: Exception) {
                null
            }
        }
    }
}
