package dev.ruurd.photos.features.people

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import dev.ruurd.photos.core.image.PersonAvatarSize
import dev.ruurd.photos.core.image.PersonImageRequests
import dev.ruurd.photos.domain.model.Person
import dev.ruurd.photos.ui.theme.PhotosRadii
import java.text.NumberFormat
import java.util.Locale

val PersonCarouselCardWidth = 106.dp
val PersonCarouselCardHeight = 146.dp
private val PersonCarouselAvatarSize = 84.dp

@Composable
fun PersonAvatar(
    person: Person,
    baseUrl: String,
    size: Dp,
    modifier: Modifier = Modifier,
    contentDescription: String? = null,
    halo: Boolean = false,
    haloColor: Color = MaterialTheme.colorScheme.surface,
    borderColor: Color? = null,
    isOnline: Boolean = true,
    imageSize: PersonAvatarSize = PersonAvatarSize.forAvatarDp(size.value),
) {
    val context = LocalContext.current
    val imageUrl = PersonImageRequests.avatarUrl(baseUrl, person.id, person.mainClusterId)
    var hasLoadError by remember(imageUrl) { mutableStateOf(false) }

    LaunchedEffect(isOnline, imageUrl) {
        if (isOnline && hasLoadError) {
            hasLoadError = false
        }
    }

    val avatarModifier = Modifier
        .size(size)
        .clip(CircleShape)
        .background(MaterialTheme.colorScheme.surfaceContainerHighest)
        .then(
            if (borderColor != null) {
                Modifier.border(2.dp, borderColor, CircleShape)
            } else {
                Modifier
            },
        )

    val avatar: @Composable () -> Unit = {
        Box(
            modifier = avatarModifier,
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Outlined.Person,
                contentDescription = contentDescription.takeUnless { halo },
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(size * 0.48f),
            )
            if (!hasLoadError) {
                AsyncImage(
                    model = remember(context, imageUrl, imageSize) {
                        PersonImageRequests.avatarRequestFromUrl(
                            context = context,
                            imageUrl = imageUrl,
                            size = imageSize,
                            crossfade = false,
                        )
                    },
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    onError = { hasLoadError = true },
                    modifier = Modifier
                        .size(size)
                        .clip(CircleShape),
                )
            }
        }
    }

    if (halo) {
        Box(
            modifier = modifier
                .size(size + 12.dp)
                .clip(CircleShape)
                .background(haloColor)
                .semantics { contentDescription?.let { this.contentDescription = it } },
            contentAlignment = Alignment.Center,
        ) {
            avatar()
        }
    } else {
        Box(modifier = modifier) {
            avatar()
        }
    }
}

@Composable
fun PersonCollectionCard(
    person: Person,
    baseUrl: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    isOnline: Boolean = true,
) {
    val shape = RoundedCornerShape(PhotosRadii.NestedCard)
    val label = person.displayName ?: "Unnamed"

    Surface(
        shape = shape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = modifier
            .width(PersonCarouselCardWidth)
            .height(PersonCarouselCardHeight)
            .clip(shape)
            .clickable(onClick = onClick),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 8.dp, vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            PersonAvatar(
                person = person,
                baseUrl = baseUrl,
                size = PersonCarouselAvatarSize,
                isOnline = isOnline,
                imageSize = PersonAvatarSize.Compact,
            )
            Spacer(modifier = Modifier.height(10.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge.copy(
                    fontWeight = if (person.isUnnamed) FontWeight.Normal else FontWeight.Medium,
                    fontStyle = if (person.isUnnamed) FontStyle.Italic else FontStyle.Normal,
                    fontSize = 13.sp,
                    lineHeight = 16.sp,
                ),
                color = if (person.isUnnamed) {
                    MaterialTheme.colorScheme.onSurfaceVariant
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
fun PersonCollectionSkeletonCard(modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(PhotosRadii.NestedCard)
    val placeholderColor = MaterialTheme.colorScheme.surfaceContainerHighest

    Surface(
        shape = shape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = modifier
            .width(PersonCarouselCardWidth)
            .height(PersonCarouselCardHeight),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 8.dp, vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Box(
                modifier = Modifier
                    .size(PersonCarouselAvatarSize)
                    .clip(CircleShape)
                    .background(placeholderColor),
            )
            Spacer(modifier = Modifier.height(12.dp))
            Box(
                modifier = Modifier
                    .width(64.dp)
                    .height(12.dp)
                    .clip(CircleShape)
                    .background(placeholderColor),
            )
        }
    }
}

private class CachedIntegerFormatter(
    val locale: Locale,
    val format: NumberFormat,
)

private val integerFormatterCache = ThreadLocal<CachedIntegerFormatter>()

internal fun formatInteger(value: Int): String {
    val locale = Locale.getDefault()
    val cached = integerFormatterCache.get()
    val formatter = if (cached != null && cached.locale == locale) {
        cached.format
    } else {
        NumberFormat.getIntegerInstance(locale).also { created ->
            integerFormatterCache.set(CachedIntegerFormatter(locale, created))
        }
    }
    return formatter.format(value)
}

fun photoCountText(count: Int): String {
    val formatted = formatInteger(count)
    return "$formatted ${if (count == 1) "photo" else "photos"}"
}
