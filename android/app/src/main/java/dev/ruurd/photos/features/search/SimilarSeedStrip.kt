package dev.ruurd.photos.features.search

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import dev.ruurd.photos.core.image.MediaImageRequests
import dev.ruurd.photos.ui.theme.PhotosRadii
import kotlinx.collections.immutable.ImmutableList

val SimilarSeedStripHeight = 75.dp

/**
 * Compact horizontal strip of similarity seed thumbnails (up to 8 tiles, then a `+N` badge) with a
 * clear button, shown below [SearchBarHeader] in similar-search mode. Mirrors the web SearchView's
 * similar-previews section; [onClear] pops the `SimilarSearchRoute` that owns the seeds.
 */
@Composable
fun SimilarSeedStrip(
    seedIds: ImmutableList<String>,
    baseUrl: String,
    onClear: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.background)
            .height(SimilarSeedStripHeight)
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        seedIds.take(8).forEach { seedId ->
            SeedTile(seedId = seedId, baseUrl = baseUrl)
        }
        if (seedIds.size > 8) {
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                modifier = Modifier.size(65.dp),
            ) {
                Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                    Text(
                        text = "+${seedIds.size - 8}",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        }
        IconButton(onClick = onClear) {
            Icon(
                imageVector = Icons.Default.Close,
                contentDescription = "Clear similarity search",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun SeedTile(
    seedId: String,
    baseUrl: String,
) {
    val context = LocalContext.current
    // Seeds are owned analyzed cloud items (the find-similar gate guarantees thumbnails); the cloud
    // thumbnail endpoint keys on cloudId only, so video seeds render through the same path.
    val request = remember(seedId, baseUrl) {
        MediaImageRequests.previewRequest(
            context = context,
            localContentUri = null,
            cloudId = seedId,
            isVideo = false,
            hasThumbnails = true,
            baseUrl = baseUrl,
            heightPx = 240,
        )
    }
    AsyncImage(
        model = request,
        contentDescription = null,
        contentScale = ContentScale.Crop,
        modifier = Modifier
            .size(65.dp)
            .clip(RoundedCornerShape(PhotosRadii.Card))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh),
    )
}
