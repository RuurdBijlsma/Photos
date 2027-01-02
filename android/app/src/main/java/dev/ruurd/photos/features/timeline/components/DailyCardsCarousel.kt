package dev.ruurd.photos.features.timeline.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Explore
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import dev.ruurd.photos.core.image.LocalMemoryCacheKeyRegistry
import dev.ruurd.photos.core.image.MediaImageRequests
import dev.ruurd.photos.domain.model.DailyCardSummary
import dev.ruurd.photos.domain.model.DailyCardType
import dev.ruurd.photos.ui.theme.MontserratFontFamily
import dev.ruurd.photos.ui.theme.PhotosRadii
import kotlinx.collections.immutable.ImmutableList

private val DAILY_CARD_WIDTH = 156.dp
private val DAILY_CARD_HEIGHT = 220.dp
private const val DAILY_CARD_THUMBNAIL_HEIGHT_PX = 720
private const val DAILY_CARD_SCRIM_ALPHA = 0.72f

/**
 * Full-bleed horizontal carousel of daily cards shown above the first month header on the timeline.
 * Height is fixed at [DAILY_CARD_HEIGHT] regardless of image load state so `JustifiedMediaGrid`'s
 * `leadingContentHeightPx` never shifts during composition or thumbnail decoding.
 */
@Composable
fun DailyCardsCarousel(
    cards: ImmutableList<DailyCardSummary>,
    baseUrl: String,
    isSelectionMode: Boolean,
    onCardClick: (cardId: Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (cards.isEmpty()) return

    LazyRow(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = 4.dp, bottom = 12.dp),
        contentPadding = PaddingValues(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        items(
            items = cards,
            key = { it.id },
        ) { card ->
            DailyCardItem(
                card = card,
                baseUrl = baseUrl,
                enabled = !isSelectionMode,
                onClick = { onCardClick(card.id) },
            )
        }
    }
}

@Composable
private fun DailyCardItem(
    card: DailyCardSummary,
    baseUrl: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val context = LocalContext.current
    val memoryCacheKeyRegistry = LocalMemoryCacheKeyRegistry.current
    val shape = remember { RoundedCornerShape(PhotosRadii.Card) }
    var imageFailed by remember(card.thumbnailMediaItemId, card.thumbnailLocalContentUri) {
        mutableStateOf(false)
    }

    val request = remember(
        context,
        baseUrl,
        card.thumbnailMediaItemId,
        card.thumbnailLocalContentUri,
        card.thumbnailHasThumbnails,
        card.thumbnailIsVideo,
    ) {
        MediaImageRequests.previewRequest(
            context = context,
            localContentUri = card.thumbnailLocalContentUri,
            cloudId = card.thumbnailMediaItemId,
            isVideo = card.thumbnailIsVideo,
            hasThumbnails = card.thumbnailHasThumbnails,
            baseUrl = baseUrl,
            heightPx = DAILY_CARD_THUMBNAIL_HEIGHT_PX,
            bypassPlatformThumbnail = false,
            onCacheKey = { key ->
                card.thumbnailMediaItemId?.let { cloudId ->
                    memoryCacheKeyRegistry.put("cloud_$cloudId", key)
                }
            },
        )
    }

    Box(
        modifier = Modifier
            .width(DAILY_CARD_WIDTH)
            .height(DAILY_CARD_HEIGHT)
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .clickable(enabled = enabled, onClick = onClick),
    ) {
        if (request == null || imageFailed) {
            Icon(
                imageVector = Icons.Outlined.Image,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                modifier = Modifier
                    .size(32.dp)
                    .align(Alignment.Center),
            )
        } else {
            AsyncImage(
                model = request,
                contentDescription = card.title,
                contentScale = ContentScale.Crop,
                onError = { imageFailed = true },
                modifier = Modifier.fillMaxSize(),
            )
        }

        // Bottom vertical dark gradient scrim for legible white text.
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        0.45f to Color.Transparent,
                        1f to Color.Black.copy(alpha = DAILY_CARD_SCRIM_ALPHA),
                    ),
                ),
        )

        if (card.cardType == DailyCardType.ESTIMATR) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(10.dp)
                    .size(28.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.45f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Outlined.Explore,
                    contentDescription = "Location game",
                    tint = Color.White,
                    modifier = Modifier.size(16.dp),
                )
            }
        }

        Column(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = card.title,
                style = MaterialTheme.typography.titleMedium.copy(
                    fontFamily = MontserratFontFamily,
                    fontWeight = FontWeight.SemiBold,
                ),
                color = Color.White,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (!card.subtitle.isNullOrBlank()) {
                Text(
                    text = card.subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.White.copy(alpha = 0.85f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
