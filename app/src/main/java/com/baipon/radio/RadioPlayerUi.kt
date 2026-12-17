
package com.baipon.radio

import android.content.ClipData
import android.content.ClipboardManager
import android.os.Build
import android.widget.ImageView
import android.widget.Toast
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject

internal data class LiveDetails(val programme: String, val track: String, val awaitingTrack: Boolean)

@Composable
internal fun PlayerCard(playback: RadioPlayback, background: String?, info: LiveDetails, favorite: Boolean,
                        onToggle: () -> Unit, onFavorite: () -> Unit, onExpand: () -> Unit,
                        header: @Composable ColumnScope.() -> Unit) {
    val selected = playback.url != null
    val color = MaterialTheme.colorScheme
    val expandLabel = stringResource(R.string.radio_open_player)
    Card(colors = CardDefaults.cardColors(containerColor = color.primaryContainer),
        shape = RoundedCornerShape(bottomStart = 28.dp, bottomEnd = 28.dp),
        elevation = CardDefaults.cardElevation(defaultElevation = 10.dp),
        modifier = Modifier.fillMaxWidth().zIndex(1f)) {
        Box {
            RadioImage(background, ImageView.ScaleType.CENTER_CROP, Modifier.matchParentSize(),
                fallback = R.drawable.radio_background)
            Box(Modifier.matchParentSize().background(Brush.horizontalGradient(
                listOf(color.primaryContainer.copy(alpha = 0.96f), color.primaryContainer.copy(alpha = 0.79f))
            )))
            Column(Modifier.align(Alignment.TopCenter).widthIn(max = 900.dp).fillMaxWidth()
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top))
                .padding(horizontal = 10.dp)) {
                header()
                Column(Modifier.fillMaxWidth().clickable(onClickLabel = expandLabel, onClick = onExpand)
                    .padding(start = 14.dp, end = 14.dp, top = 4.dp, bottom = 12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        StationArtwork(playback.logo, Modifier.size(48.dp))
                        Column(Modifier.weight(1f)) {
                            Text(if (selected) playback.name else stringResource(R.string.status_please_select),
                                style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            if (selected) {
                                Text(stringResource(playback.state.label), style = MaterialTheme.typography.labelMedium)
                            }
                        }
                        if (selected) FavoriteButton(favorite, onFavorite)
                        PlaybackButton(playback, onToggle, Modifier.size(48.dp))
                        RadioIcon(R.drawable.ic_radio_expand, R.string.radio_open_player)
                    }
                    LiveTicker(info, Modifier.fillMaxWidth())
                }
            }
        }
    }
}

@Composable
internal fun FullScreenPlayer(
    playback: RadioPlayback, background: String?, info: LiveDetails, favorite: Boolean,
    onToggle: () -> Unit, onFavorite: () -> Unit, onClose: () -> Unit
) {
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        RadioImage(background, ImageView.ScaleType.CENTER_CROP, Modifier.matchParentSize(),
            fallback = R.drawable.radio_background)
        Box(Modifier.matchParentSize().background(Brush.verticalGradient(listOf(
            Color.Black.copy(alpha = 0.61f), Color.Black.copy(alpha = 0.28f), Color.Black.copy(alpha = 0.88f)
        ))))
        CompositionLocalProvider(LocalContentColor provides Color.White) {
            Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(horizontal = 20.dp)) {
                IconButton(onClick = onClose) {
                    RadioIcon(R.drawable.ic_arrow_back_24, R.string.radio_close_player)
                }
                BoxWithConstraints(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    val panelHeight = maxHeight
                    Column(
                        Modifier.widthIn(max = 500.dp).fillMaxWidth().heightIn(max = panelHeight)
                            .verticalScroll(rememberScrollState()).padding(vertical = 20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(18.dp)
                    ) {
                        StationArtwork(playback.logo, Modifier.size(134.dp))
                        Text(playback.name.ifEmpty { stringResource(R.string.status_please_select) },
                            style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center)
                        if (playback.url != null) {
                            Text(stringResource(playback.state.label), style = MaterialTheme.typography.labelLarge)
                        }
                        LiveTicker(info, Modifier.fillMaxWidth())
                        Box(Modifier.width(200.dp), contentAlignment = Alignment.Center) {
                            PlaybackButton(playback, onToggle, Modifier.size(76.dp))
                            if (playback.url != null) {
                                Box(Modifier.align(Alignment.CenterEnd)) {
                                    FavoriteButton(favorite, onFavorite)
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(20.dp))
            }
        }
    }
}

@Composable
private fun PlaybackButton(playback: RadioPlayback, onToggle: () -> Unit, modifier: Modifier) {
    FilledIconButton(onClick = onToggle, enabled = playback.url != null, modifier = modifier) {
        RadioIcon(if (playback.state.canPause) R.drawable.ic_radio_pause else R.drawable.ic_radio_play,
            if (playback.state.canPause) R.string.pause else R.string.play)
    }
}

private data class TickerLine(val text: String, val fullText: String, val copyTrack: Boolean)

@Composable
private fun LiveTicker(details: LiveDetails, modifier: Modifier = Modifier) {
    val pending = if (details.awaitingTrack) stringResource(R.string.radio_track_pending) else ""
    if (details.programme.isBlank() && details.track.isBlank() && pending.isBlank()) return
    val programme = if (details.programme.isNotBlank()) stringResource(R.string.radio_on_air, details.programme) else ""
    val context = LocalContext.current
    val measurer = rememberTextMeasurer()
    val style = MaterialTheme.typography.bodyMedium
    val copyAction = stringResource(R.string.radio_copy_track)
    val copied = stringResource(R.string.radio_track_copied)
    BoxWithConstraints(modifier.padding(top = 6.dp).clipToBounds()) {
        val width = with(LocalDensity.current) { (maxWidth - 28.dp).roundToPx().coerceAtLeast(1) }
        val lines = remember(programme, details.track, pending, width, style, measurer) {
            buildList {
                listOf(programme to false, details.track to true, pending to false).forEach { (text, copyTrack) ->
                    if (text.isNotBlank()) {
                        val layout = measurer.measure(text, style = style, constraints = Constraints(maxWidth = width))
                        for (line in 0 until layout.lineCount) {
                            val visible = text.substring(layout.getLineStart(line), layout.getLineEnd(line, visibleEnd = true)).trim()
                            if (visible.isNotEmpty()) add(TickerLine(visible, text, copyTrack))
                        }
                    }
                }
            }
        }
        if (lines.isEmpty()) return@BoxWithConstraints
        var index by remember(lines) { mutableIntStateOf(0) }
        LaunchedEffect(lines) {
            if (lines.size > 1) {
                delay(2700)
                while (true) {
                    index = (index + 1) % lines.size
                    delay(3060)
                }
            }
        }
        AnimatedContent(targetState = lines[index], modifier = Modifier.fillMaxWidth(),
            transitionSpec = {
                slideInVertically(tween(360)) { height -> height } togetherWith
                    slideOutVertically(tween(360)) { height -> -height }
            }, label = "liveTicker") { row ->
            val interaction = if (row.copyTrack) {
                Modifier.clickable(onClickLabel = copyAction, role = Role.Button) {
                    context.getSystemService(ClipboardManager::class.java)
                        ?.setPrimaryClip(ClipData.newPlainText(copyAction, row.fullText))
                    if (Build.VERSION.SDK_INT < 33) Toast.makeText(context, copied, Toast.LENGTH_SHORT).show()
                }
            } else Modifier
            Row(Modifier.fillMaxWidth().then(interaction).heightIn(min = 28.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(row.text, style = style, maxLines = 1, softWrap = false, overflow = TextOverflow.Clip,
                    modifier = Modifier.weight(1f).semantics { contentDescription = row.fullText })
                if (row.copyTrack) {
                    Icon(androidx.compose.ui.res.painterResource(R.drawable.ic_radio_copy), null, Modifier.size(16.dp))
                }
            }
        }
    }
}

@Composable
internal fun liveDetails(station: Station?, official: Boolean, playing: Boolean): LiveDetails {
    var programme by remember(station?.url, playing) { mutableStateOf("") }
    var track by remember(station?.url, playing) { mutableStateOf("") }
    var recognized by remember(station?.url, playing) { mutableStateOf("") }
    LaunchedEffect(station, official, playing) {
        if (!playing || station == null) return@LaunchedEffect
        if (station.programme.isNotEmpty()) launch {
            pollRadio(30_000) {
                programme = metadataField("programme", "station", station.programme, "programme")
            }
        }
        if (station.nowPlaying.isNotEmpty()) launch {
            pollRadio(20_000) {
                track = metadataField("now-playing", "station", station.nowPlaying, "track")
            }
        }
        if (official) launch {
            if (station.nowPlaying.isNotEmpty()) delay(2_000)
            pollRadio(60_000) {
                if (track.isEmpty()) recognized = metadataField("recognize", "url", station.url, "track", 48_000)
                else recognized = ""
            }
        }
    }
    val currentTrack = track.ifEmpty { recognized }
    val awaitingTrack = playing && station != null && (official || station.nowPlaying.isNotBlank()) &&
        currentTrack.isBlank()
    return LiveDetails(programme, currentTrack, awaitingTrack)
}

private suspend fun pollRadio(interval: Long, request: suspend () -> Unit) {
    while (true) {
        request()
        delay(interval)
    }
}

private suspend fun metadataField(path: String, key: String, value: String, field: String,
                                  timeout: Int = 8_000): String {
    val response = ioOrNull { readRadioText(radioEndpoint(path, key, value), timeout) } ?: return ""
    return runCatching { metadataText(JSONObject(response).opt(field)) }.getOrDefault("")
}

internal fun metadataText(value: Any?): String =
    (value as? String)?.trim()?.takeUnless { it.equals("null", ignoreCase = true) }.orEmpty()
