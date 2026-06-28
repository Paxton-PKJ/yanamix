package me.paxton.yanamix.ui.foundation.image

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import coil3.compose.SubcomposeAsyncImage
import me.paxton.yanamix.ui.foundation.theme.cornerRadiusS

@Composable
fun AsyncMediaImage(
    url: String,
    contentDescription: String,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
) {
    SubcomposeAsyncImage(
        model = url,
        contentDescription = contentDescription,
        modifier = modifier,
        contentScale = contentScale,
        loading = {
            ImagePlaceholder(contentDescription)
        },
        error = {
            ImagePlaceholder(contentDescription)
        },
    )
}

/**
 * Logo image that renders nothing while loading, on error, or when [url] is null. Unlike
 * [AsyncMediaImage] there is no placeholder box, so a missing or still-loading logo leaves the layout
 * empty rather than showing a labelled rectangle — suited to the player overlay's optional title logo.
 */
@Composable
fun AsyncLogoImage(
    url: String?,
    contentDescription: String,
    modifier: Modifier = Modifier,
    alignment: Alignment = Alignment.CenterStart,
) {
    if (url == null) return
    SubcomposeAsyncImage(
        model = url,
        contentDescription = contentDescription,
        modifier = modifier,
        contentScale = ContentScale.Fit,
        alignment = alignment,
        loading = {},
        error = {},
    )
}

@Composable
private fun ImagePlaceholder(label: String) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .clip(RoundedCornerShape(cornerRadiusS))
            .background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}
