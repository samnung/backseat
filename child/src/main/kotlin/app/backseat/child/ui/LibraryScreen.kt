package app.backseat.child.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.backseat.child.R
import app.backseat.protocol.LibraryResponse
import app.backseat.protocol.VideoItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The video grid: `Continue` first, then one section per folder. Unplayable videos are greyed out. */
@Composable
fun LibraryScreen(library: LibraryResponse, thumbnails: Thumbnails, gridState: LazyGridState, onPlay: (String) -> Unit) {
    val modifier = Modifier
        .fillMaxSize()
        .windowInsetsPadding(WindowInsets.displayCutout)
        .padding(horizontal = LocalSideInset.current)
    if (library.sections.all { it.videos.isEmpty() }) {
        Box(modifier.padding(32.dp), contentAlignment = Alignment.Center) {
            Text(
                stringResource(R.string.empty_library),
                style = MaterialTheme.typography.headlineMedium,
                color = Color.White,
                textAlign = TextAlign.Center,
            )
        }
        return
    }
    val continueItem = library.continueVideoId?.let { id ->
        library.sections.firstNotNullOfOrNull { section -> section.videos.firstOrNull { it.id == id } }
    }
    LazyVerticalGrid(
        columns = GridCells.Adaptive(minSize = TILE_MIN_WIDTH),
        state = gridState,
        modifier = modifier,
        contentPadding = PaddingValues(vertical = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        if (continueItem != null) {
            header(R.string.section_continue, "continue")
            item(key = "continue:${continueItem.id}") { Tile(continueItem, library.revision, thumbnails, onPlay) }
        }
        library.sections.forEach { section ->
            if (section.name.isEmpty()) {
                header(R.string.section_root, "section:")
            } else {
                header(section.name, "section:${section.name}")
            }
            items(section.videos, key = { "video:${it.id}" }) { Tile(it, library.revision, thumbnails, onPlay) }
        }
    }
}

private fun LazyGridScope.header(name: Int, key: String) =
    item(key = key, span = { GridItemSpan(maxLineSpan) }) { HeaderText(stringResource(name)) }

private fun LazyGridScope.header(name: String, key: String) =
    item(key = key, span = { GridItemSpan(maxLineSpan) }) { HeaderText(name) }

@Composable
private fun HeaderText(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.headlineSmall,
        color = Color.White,
        modifier = Modifier.padding(top = 8.dp),
    )
}

@Composable
private fun Tile(video: VideoItem, revision: Int, thumbnails: Thumbnails, onPlay: (String) -> Unit) {
    val picture by produceState<ImageBitmap?>(null, video.id, revision) {
        value = thumbnails.jpeg(video.id)?.let { bytes ->
            withContext(Dispatchers.Default) { BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap() }
        }
    }
    val clickable = if (video.playable) Modifier.clickable { onPlay(video.id) } else Modifier
    Column(
        Modifier
            .fillMaxWidth()
            .alpha(if (video.playable) 1f else 0.35f)
            .clip(RoundedCornerShape(12.dp))
            .then(clickable),
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .clip(RoundedCornerShape(12.dp))
                .background(Color(0xFF303030)),
        ) {
            picture?.let {
                Image(it, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            }
        }
        Text(
            video.title,
            color = Color.White,
            fontSize = 18.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 6.dp, start = 4.dp, end = 4.dp),
        )
    }
}

private val TILE_MIN_WIDTH = 180.dp
