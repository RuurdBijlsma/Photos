package dev.ruurd.photos.features.people

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsIgnoringVisibility
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Face
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import dev.ruurd.photos.core.image.PersonAvatarSize
import dev.ruurd.photos.domain.model.Person
import dev.ruurd.photos.ui.theme.PhotosRadii
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun PeopleOverviewScreen(
    uiState: PeopleUiState,
    editState: PeopleEditState,
    baseUrl: String,
    isOnline: Boolean,
    editActions: PeopleEditActions,
    messages: SharedFlow<String>,
    onBack: () -> Unit,
    onPersonClick: (personId: String) -> Unit,
    onRenameClick: (Person) -> Unit,
    onAccessibilityMerge: (personId: String) -> Unit,
    onRefresh: () -> Unit,
    onEnsureLoaded: () -> Unit,
    canStartDrag: () -> Boolean,
    onDragBlocked: () -> Unit,
    onPersonDropped: (draggedId: String, droppedOnId: String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val snackbarHostState = remember { SnackbarHostState() }
    val gridState = rememberLazyGridState()
    val boundsRegistry = remember { PeopleBoundsRegistry() }
    val boundsScratch = remember { HashMap<String, Rect>() }
    val dragState = remember { PeopleDragState() }
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current

    val refreshScope = rememberCoroutineScope()
    var holdRefreshIndicator by remember { mutableStateOf(false) }
    var refreshHoldJob by remember { mutableStateOf<Job?>(null) }
    val currentOnRefresh = rememberUpdatedState(onRefresh)
    // A fast response can finish in under a frame; hold the indicator so the refresh is visible.
    val onRefreshWithFeedback: () -> Unit = remember(refreshScope) {
        {
            refreshHoldJob?.cancel()
            refreshHoldJob = refreshScope.launch {
                holdRefreshIndicator = true
                currentOnRefresh.value()
                delay(REFRESH_MIN_VISIBLE_MS)
                holdRefreshIndicator = false
            }
        }
    }
    val showRefreshIndicator = uiState.isRefreshing || holdRefreshIndicator

    BackHandler(enabled = dragState.isDragging) {
        dragState.clear()
    }

    var containerOriginInRoot by remember { mutableStateOf(Offset.Zero) }
    var gridBoundsInRoot by remember { mutableStateOf<Rect?>(null) }

    val currentPeople by rememberUpdatedState(uiState.people)
    val currentCanStartDrag by rememberUpdatedState(canStartDrag)
    val currentOnDragBlocked by rememberUpdatedState(onDragBlocked)
    val currentOnPersonDropped by rememberUpdatedState(onPersonDropped)

    val hitExpandPx = with(density) { 8.dp.toPx() }
    val hysteresisPx = with(density) { 6.dp.toPx() }
    val nearestCenterPx = with(density) { 24.dp.toPx() }
    val edgeScrollPx = with(density) { 72.dp.toPx() }
    val maxScrollStepPx = with(density) { 16.dp.toPx() }
    val ghostElevationPx = with(density) { 14.dp.toPx() }

    val statusBarHeight = WindowInsets.statusBarsIgnoringVisibility
        .asPaddingValues()
        .calculateTopPadding()
    val navBarBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

    var showDelayedLoading by remember { mutableStateOf(false) }
    LaunchedEffect(uiState.isLoading, uiState.people.isEmpty()) {
        if (uiState.isLoading && uiState.people.isEmpty()) {
            delay(LOADING_FLICKER_DELAY_MS)
            showDelayedLoading = true
        } else {
            showDelayedLoading = false
        }
    }

    LaunchedEffect(Unit) {
        onEnsureLoaded()
    }

    LaunchedEffect(messages) {
        messages.collect { message ->
            snackbarHostState.showSnackbar(message)
        }
    }

    fun updateHoveredTarget(draggedId: String, pointerInRoot: Offset, viewport: Rect) {
        boundsRegistry.fillBoundsInRoot(boundsScratch)
        val next = resolveHoveredTarget(
            pointerInRoot = pointerInRoot,
            boundsById = boundsScratch,
            draggedId = draggedId,
            previousTargetId = dragState.hoveredTargetId,
            viewport = viewport,
            hitExpandPx = hitExpandPx,
            hysteresisPx = hysteresisPx,
            nearestCenterPx = nearestCenterPx,
        )
        if (next != dragState.hoveredTargetId) {
            dragState.hoveredTargetId = next
            if (next != null) {
                haptic.performHapticFeedback(HapticFeedbackType.SegmentFrequentTick)
            }
        }
    }

    val activeDraggedId = dragState.draggedPerson?.id
    LaunchedEffect(activeDraggedId) {
        if (activeDraggedId == null) return@LaunchedEffect
        snapshotFlow {
            val viewport = gridBoundsInRoot ?: return@snapshotFlow false
            edgeAutoScrollDelta(
                pointerY = dragState.pointerInRoot.y,
                viewportTop = viewport.top,
                viewportBottom = viewport.bottom,
                edgePx = edgeScrollPx,
                maxStepPx = maxScrollStepPx,
            ) != 0f
        }.collectLatest { nearEdge ->
            if (!nearEdge) return@collectLatest
            while (isActive) {
                withFrameNanos { }
                val viewport = gridBoundsInRoot ?: continue
                val delta = edgeAutoScrollDelta(
                    pointerY = dragState.pointerInRoot.y,
                    viewportTop = viewport.top,
                    viewportBottom = viewport.bottom,
                    edgePx = edgeScrollPx,
                    maxStepPx = maxScrollStepPx,
                )
                if (delta != 0f) {
                    gridState.scrollBy(delta)
                    updateHoveredTarget(activeDraggedId, dragState.pointerInRoot, viewport)
                }
            }
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .onGloballyPositioned { containerOriginInRoot = it.positionInRoot() }
            .pointerInput(boundsRegistry, dragState) {
                detectDragGesturesAfterLongPress(
                    onDragStart = { localOffset ->
                        val pointerInRoot = containerOriginInRoot + localOffset
                        if (gridBoundsInRoot?.contains(pointerInRoot) != true) {
                            return@detectDragGesturesAfterLongPress
                        }
                        boundsRegistry.fillBoundsInRoot(boundsScratch)
                        val hitEntry = boundsScratch.entries.firstOrNull { (_, rect) ->
                            rect.contains(pointerInRoot)
                        } ?: return@detectDragGesturesAfterLongPress
                        val person = currentPeople.firstOrNull { it.id == hitEntry.key }
                            ?: return@detectDragGesturesAfterLongPress
                        if (!currentCanStartDrag()) {
                            currentOnDragBlocked()
                            return@detectDragGesturesAfterLongPress
                        }
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        dragState.start(
                            person = person,
                            pointerInRoot = pointerInRoot,
                            bounds = hitEntry.value,
                        )
                    },
                    onDrag = { change, _ ->
                        val dragged = dragState.draggedPerson ?: return@detectDragGesturesAfterLongPress
                        change.consume()
                        val pointerInRoot = containerOriginInRoot + change.position
                        dragState.pointerInRoot = pointerInRoot
                        val viewport = gridBoundsInRoot ?: return@detectDragGesturesAfterLongPress
                        updateHoveredTarget(dragged.id, pointerInRoot, viewport)
                    },
                    onDragEnd = {
                        val draggedId = dragState.draggedPerson?.id
                        val targetId = dragState.hoveredTargetId
                        dragState.clear()
                        if (draggedId != null && targetId != null && draggedId != targetId) {
                            currentOnPersonDropped(draggedId, targetId)
                        }
                    },
                    onDragCancel = {
                        dragState.clear()
                    },
                )
            },
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = statusBarHeight),
        ) {
            PeopleOverviewTopBar(
                totalCount = uiState.totalCount,
                hasPeople = uiState.people.isNotEmpty(),
                onBack = onBack,
            )

            when {
                showDelayedLoading && uiState.people.isEmpty() -> Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        CircularProgressIndicator()
                        Text(
                            text = "Loading people…",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                uiState.errorMessage != null && uiState.people.isEmpty() -> PeopleErrorState(
                    isOnline = isOnline,
                    onRetry = onRefresh,
                )

                !uiState.isLoading && uiState.people.isEmpty() -> PullToRefreshBox(
                    isRefreshing = showRefreshIndicator,
                    onRefresh = onRefreshWithFeedback,
                    modifier = Modifier.fillMaxSize(),
                ) {
                    PeopleEmptyState(
                        modifier = Modifier.verticalScroll(rememberScrollState()),
                    )
                }

                else -> PullToRefreshBox(
                    isRefreshing = showRefreshIndicator,
                    onRefresh = onRefreshWithFeedback,
                    modifier = Modifier.fillMaxSize(),
                ) {
                    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                        val columns = peopleGridColumns(maxWidth.value)
                        val avatarSize = personGridAvatarSizeDp(maxWidth.value, columns).dp
                        LazyVerticalGrid(
                            state = gridState,
                            columns = GridCells.Fixed(columns),
                            userScrollEnabled = !dragState.isDragging,
                            modifier = Modifier
                                .fillMaxSize()
                                .onGloballyPositioned { gridBoundsInRoot = it.boundsInRoot() },
                            contentPadding = PaddingValues(
                                start = 16.dp,
                                end = 16.dp,
                                top = 8.dp,
                                bottom = navBarBottom + 24.dp,
                            ),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            if (uiState.people.size > 1) {
                                item(
                                    key = "drag_hint",
                                    contentType = "drag_hint",
                                    span = { GridItemSpan(maxLineSpan) },
                                ) {
                                    PeopleDragHintBanner()
                                }
                            }
                            items(
                                items = uiState.gridEntries,
                                key = { it.key },
                                contentType = { it.contentType },
                                span = { entry ->
                                    when (entry) {
                                        is PeopleGridEntry.UnnamedHeader -> GridItemSpan(maxLineSpan)
                                        is PeopleGridEntry.PersonCard -> GridItemSpan(1)
                                    }
                                },
                            ) { entry ->
                                when (entry) {
                                    is PeopleGridEntry.UnnamedHeader -> UnnamedSectionHeader(
                                        count = entry.count,
                                    )

                                    is PeopleGridEntry.PersonCard -> PersonGridCard(
                                        person = entry.person,
                                        baseUrl = baseUrl,
                                        isOnline = isOnline,
                                        avatarSize = avatarSize,
                                        boundsRegistry = boundsRegistry,
                                        isDragged = dragState.draggedPerson?.id == entry.person.id,
                                        isDropTarget = dragState.hoveredTargetId == entry.person.id,
                                        onOpenPerson = { onPersonClick(entry.person.id) },
                                        onRenameClick = { onRenameClick(entry.person) },
                                        onAccessibilityMerge = { onAccessibilityMerge(entry.person.id) },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        val draggedPerson = dragState.draggedPerson
        if (draggedPerson != null) {
            val ghostWidthDp = with(density) { dragState.cardSizePx.width.toDp() }
            val ghostHeightDp = with(density) { dragState.cardSizePx.height.toDp() }
            val ghostAvatarSize = (ghostWidthDp - 16.dp).coerceIn(84.dp, 112.dp)
            val showDropHint = dragState.hoveredTargetId != null

            Box(
                modifier = Modifier
                    .size(width = ghostWidthDp, height = ghostHeightDp)
                    .graphicsLayer {
                        val localTopLeft =
                            dragState.pointerInRoot - containerOriginInRoot - dragState.grabOffset
                        translationX = localTopLeft.x
                        translationY = localTopLeft.y
                        scaleX = 1.04f
                        scaleY = 1.04f
                        shadowElevation = ghostElevationPx
                        shape = RoundedCornerShape(PhotosRadii.Card)
                        clip = true
                    },
            ) {
                val ghostCountText = remember(draggedPerson.photoCount) {
                    photoCountText(draggedPerson.photoCount)
                }
                PersonGridCardContent(
                    person = draggedPerson,
                    countText = ghostCountText,
                    baseUrl = baseUrl,
                    isOnline = isOnline,
                    avatarSize = ghostAvatarSize,
                    showDropHint = showDropHint,
                    onOpenPerson = {},
                    onRenameClick = {},
                    accessibilityLabel = null,
                    onAccessibilityMerge = null,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 12.dp),
        )
    }

    PeopleEditDialogHost(
        state = editState,
        actions = editActions,
        baseUrl = baseUrl,
        isOnline = isOnline,
    )
}

@Composable
private fun PeopleOverviewTopBar(
    totalCount: Int,
    hasPeople: Boolean,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp)
            .padding(bottom = 6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Back",
                    tint = MaterialTheme.colorScheme.onBackground,
                )
            }
            Spacer(modifier = Modifier.width(4.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "People",
                    style = MaterialTheme.typography.headlineMedium,
                    color = MaterialTheme.colorScheme.onBackground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (hasPeople) {
                    val formatted = formatInteger(totalCount)
                    Text(
                        text = "$formatted ${if (totalCount == 1) "person" else "people"}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun PeopleDragHintBanner(modifier: Modifier = Modifier) {
    Surface(
        shape = RoundedCornerShape(PhotosRadii.NestedCard),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                imageVector = Icons.Outlined.Info,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = "Press and hold a person, then drop onto another to merge.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun UnnamedSectionHeader(
    count: Int,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = 12.dp, bottom = 4.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "Unnamed",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onBackground,
            )
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.surfaceContainerHighest,
            ) {
                Text(
                    text = formatInteger(count),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 2.dp),
                )
            }
        }
        Text(
            text = "Tap a name to name this person.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun PersonGridCard(
    person: Person,
    baseUrl: String,
    isOnline: Boolean,
    avatarSize: Dp,
    boundsRegistry: PeopleBoundsRegistry,
    isDragged: Boolean,
    isDropTarget: Boolean,
    onOpenPerson: () -> Unit,
    onRenameClick: () -> Unit,
    onAccessibilityMerge: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cardCoords = remember { arrayOfNulls<LayoutCoordinates>(1) }
    val scale by animateFloatAsState(
        targetValue = if (isDropTarget) 1.03f else 1f,
        label = "person_drop_target_scale",
    )
    val cardShape = RoundedCornerShape(PhotosRadii.Card)
    val primaryColor = MaterialTheme.colorScheme.primary
    val countText = remember(person.photoCount) { photoCountText(person.photoCount) }
    val accessibilityLabel = remember(person.displayName, countText) {
        "${person.displayName ?: "Unnamed"}, $countText"
    }

    DisposableEffect(person.id, boundsRegistry) {
        onDispose {
            boundsRegistry.unregister(person.id, cardCoords[0])
            cardCoords[0] = null
        }
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .onGloballyPositioned { coords ->
                cardCoords[0] = coords
                boundsRegistry.register(person.id, coords)
            }
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .then(
                if (isDropTarget) {
                    Modifier.border(2.dp, primaryColor, cardShape)
                } else {
                    Modifier
                },
            ),
    ) {
        PersonGridCardContent(
            person = person,
            countText = countText,
            baseUrl = baseUrl,
            isOnline = isOnline,
            avatarSize = avatarSize,
            showDropHint = isDropTarget,
            onOpenPerson = onOpenPerson,
            onRenameClick = onRenameClick,
            accessibilityLabel = accessibilityLabel,
            onAccessibilityMerge = onAccessibilityMerge,
            modifier = Modifier
                .fillMaxWidth()
                .alpha(if (isDragged) 0.35f else 1f),
        )

        if (isDragged) {
            Canvas(modifier = Modifier.matchParentSize()) {
                val strokePx = 2.dp.toPx()
                val dashPx = 8.dp.toPx()
                val gapPx = 6.dp.toPx()
                drawRoundRect(
                    color = primaryColor,
                    cornerRadius = CornerRadius(PhotosRadii.Card.toPx()),
                    style = Stroke(
                        width = strokePx,
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(dashPx, gapPx), 0f),
                    ),
                )
            }
        }
    }
}

@Composable
private fun PersonGridCardContent(
    person: Person,
    countText: String,
    baseUrl: String,
    isOnline: Boolean,
    avatarSize: Dp,
    showDropHint: Boolean,
    onOpenPerson: () -> Unit,
    onRenameClick: () -> Unit,
    accessibilityLabel: String?,
    onAccessibilityMerge: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val cardShape = RoundedCornerShape(PhotosRadii.Card)

    Surface(
        shape = cardShape,
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = modifier,
    ) {
        Box(modifier = Modifier.fillMaxWidth()) {
            // Separate hit layer behind content so the Unnamed pill handles rename without
            // nested clickable semantics; TalkBack description & merge action attach directly here.
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .then(
                        if (accessibilityLabel != null || onAccessibilityMerge != null) {
                            Modifier.semantics {
                                accessibilityLabel?.let { contentDescription = it }
                                onAccessibilityMerge?.let { merge ->
                                    customActions = listOf(
                                        CustomAccessibilityAction("Merge with another person") {
                                            merge()
                                            true
                                        },
                                    )
                                }
                            }
                        } else {
                            Modifier
                        },
                    )
                    .clickable(onClickLabel = "Open person", onClick = onOpenPerson),
            )

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 6.dp, vertical = 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                PersonAvatar(
                    person = person,
                    baseUrl = baseUrl,
                    size = avatarSize,
                    isOnline = isOnline,
                    imageSize = PersonAvatarSize.Compact,
                )

                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    if (person.isUnnamed) {
                        Box(
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .clip(CircleShape)
                                .clickable(onClick = onRenameClick)
                                .semantics {
                                    contentDescription = "Set name for unnamed person"
                                }
                                .padding(horizontal = 4.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Surface(
                                shape = CircleShape,
                                color = MaterialTheme.colorScheme.surfaceContainerHighest,
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Text(
                                        text = "Unnamed",
                                        style = MaterialTheme.typography.labelMedium.copy(
                                            fontStyle = FontStyle.Italic,
                                        ),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                    )
                                    Icon(
                                        imageVector = Icons.Outlined.Edit,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(13.dp),
                                    )
                                }
                            }
                        }
                    } else {
                        Text(
                            text = person.displayName.orEmpty(),
                            style = MaterialTheme.typography.titleSmall.copy(
                                fontWeight = FontWeight.SemiBold,
                            ),
                            color = MaterialTheme.colorScheme.onSurface,
                            textAlign = TextAlign.Center,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .padding(top = 4.dp, bottom = 2.dp)
                                .clearAndSetSemantics {},
                        )
                    }

                    Text(
                        text = countText,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.clearAndSetSemantics {},
                    )
                }
            }

            if (showDropHint) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 8.dp),
                ) {
                    Text(
                        text = "Drop to merge",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun PeopleEmptyState(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .padding(32.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                imageVector = Icons.Outlined.Face,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f),
                modifier = Modifier.size(56.dp),
            )
            Text(
                text = "No people yet",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onBackground,
                textAlign = TextAlign.Center,
            )
            Text(
                text = "People appear here after faces are detected and clustered on your server.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun PeopleErrorState(
    isOnline: Boolean,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .padding(32.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(
                imageVector = Icons.Outlined.CloudOff,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f),
                modifier = Modifier.size(52.dp),
            )
            Text(
                text = "Couldn't load people",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onBackground,
                textAlign = TextAlign.Center,
            )
            Text(
                text = if (isOnline) {
                    "Check your connection and try again."
                } else {
                    "Connect to load people."
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            FilledTonalButton(onClick = onRetry) {
                Text("Try again")
            }
        }
    }
}

@Stable
private class PeopleDragState {
    var draggedPerson by mutableStateOf<Person?>(null)
    var hoveredTargetId by mutableStateOf<String?>(null)
    var pointerInRoot by mutableStateOf(Offset.Zero)
    var grabOffset by mutableStateOf(Offset.Zero)
    var cardSizePx by mutableStateOf(IntSize.Zero)

    val isDragging: Boolean get() = draggedPerson != null

    fun start(person: Person, pointerInRoot: Offset, bounds: Rect) {
        draggedPerson = person
        hoveredTargetId = null
        this.pointerInRoot = pointerInRoot
        grabOffset = pointerInRoot - bounds.topLeft
        cardSizePx = IntSize(bounds.width.roundToInt(), bounds.height.roundToInt())
    }

    fun clear() {
        draggedPerson = null
        hoveredTargetId = null
        pointerInRoot = Offset.Zero
        grabOffset = Offset.Zero
        cardSizePx = IntSize.Zero
    }
}

private const val LOADING_FLICKER_DELAY_MS = 150L
private const val REFRESH_MIN_VISIBLE_MS = 600L
