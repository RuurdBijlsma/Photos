package dev.ruurd.photos.features.people

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import dev.ruurd.photos.core.image.PersonAvatarSize
import dev.ruurd.photos.core.image.PersonImageRequests
import dev.ruurd.photos.domain.model.Person
import java.text.NumberFormat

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
) {
    val context = LocalContext.current
    val avatarSize = PersonAvatarSize.forAvatarDp(size.value)
    val imageUrl = PersonImageRequests.avatarUrl(baseUrl, person.id, person.mainClusterId)
    var hasLoadError by remember(imageUrl) { mutableStateOf(false) }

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
                    model = remember(context, imageUrl, avatarSize) {
                        PersonImageRequests.avatarRequest(
                            context = context,
                            baseUrl = baseUrl,
                            personId = person.id,
                            clusterId = person.mainClusterId,
                            size = avatarSize,
                            crossfade = false,
                        )
                    },
                    contentDescription = contentDescription.takeIf { halo },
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

fun photoCountText(count: Int): String {
    val formatted = NumberFormat.getIntegerInstance().format(count)
    return "$formatted ${if (count == 1) "photo" else "photos"}"
}
