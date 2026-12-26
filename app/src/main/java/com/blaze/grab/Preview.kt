package com.blazeftl.grabber

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.media.MediaPlayer
import android.text.format.DateUtils
import android.widget.VideoView
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.delay
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal fun headers(v: Video) = JSONObject(v.headers).let { json -> json.keys().asSequence().associateWith { json.getString(it) } }

private fun image(url: String, v: Video): Bitmap? =
    runCatching { Http.open(url, v.headers).inputStream.use { BitmapFactory.decodeStream(it) } }.getOrNull()

private fun frame(v: Video): Bitmap? = runCatching {
    MediaMetadataRetriever().use {
        it.setDataSource(v.preview.ifEmpty { v.url }, headers(v))
        it.getScaledFrameAtTime(1_000_000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 320, 320)
    }
}.getOrNull()

private fun poster(v: Video): Bitmap? = runCatching {
    val url = Regex("og:image\" content=\"([^\"]+)").find(Http.text(v.page, v.headers))!!.groupValues[1]
    image(url.replace("&amp;", "&"), v)
}.getOrNull()

@Composable
fun Thumb(video: Video) {
    var play by remember { mutableStateOf(false) }
    val picture by produceState<ImageBitmap?>(null, video.url) {
        value = withContext(Dispatchers.IO) { (image(video.thumb, video) ?: frame(video) ?: poster(video))?.asImageBitmap() }
    }
    Box(Modifier.size(72.dp, 56.dp).clip(RoundedCornerShape(12.dp)).background(Color.DarkGray).clickable { play = true }, Alignment.Center) {
        picture?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
        Icon(Icons.Rounded.PlayCircle, "Play", tint = Color.White)
    }
    if (play) Dialog({ play = false }, DialogProperties(usePlatformDefaultWidth = false)) { Player(video) }
}

@Composable
private fun Player(video: Video) {
    var view by remember { mutableStateOf<VideoView?>(null) }
    var media by remember { mutableStateOf<MediaPlayer?>(null) }
    var position by remember { mutableIntStateOf(0) }
    var duration by remember { mutableIntStateOf(0) }
    var playing by remember { mutableStateOf(false) }
    var muted by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var drag by remember { mutableStateOf<Float?>(null) }
    LaunchedEffect(view) {
        while (true) {
            view?.let { playing = it.isPlaying; if (media != null && it.isPlaying) position = it.currentPosition }
            delay(250)
        }
    }
    fun toggle() { view?.let { if (it.isPlaying) it.pause() else it.start(); playing = it.isPlaying } }
    fun seek(to: Int) { view?.let { position = to.coerceIn(0, duration); it.seekTo(position) } }
    fun time(ms: Int) = DateUtils.formatElapsedTime(ms / 1000L)
    @Composable
    fun Control(icon: ImageVector, label: String, click: () -> Unit) {
        IconButton(click) { Icon(icon, label, tint = Color.White) }
    }
    Column(Modifier.padding(16.dp).clip(RoundedCornerShape(24.dp)).background(Color.Black)) {
        Box(Modifier.fillMaxWidth().height(420.dp), Alignment.Center) {
            AndroidView({ context ->
                VideoView(context).apply {
                    setVideoURI(Uri.parse(video.preview.ifEmpty { video.url }), headers(video))
                    setOnPreparedListener { media = it; duration = it.duration.coerceAtLeast(0); start() }
                    setOnCompletionListener { position = duration }
                    setOnErrorListener { _, _, _ -> failed = true; true }
                    view = this
                }
            }, Modifier.align(Alignment.Center), onRelease = { it.stopPlayback() })
            Box(Modifier.matchParentSize().clickable { toggle() })
            if (failed) Text("Preview unavailable", color = Color.White)
            else if (media == null) CircularProgressIndicator()
        }
        Slider(drag ?: position.toFloat(), { drag = it }, Modifier.padding(horizontal = 16.dp),
            valueRange = 0f..duration.coerceAtLeast(1).toFloat(),
            onValueChangeFinished = { drag?.let { seek(it.toInt()) }; drag = null })
        Row(Modifier.fillMaxWidth().padding(8.dp, 0.dp, 8.dp, 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Control(Icons.Rounded.Replay10, "Back 10 seconds") { seek(position - 10000) }
            Control(if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, if (playing) "Pause" else "Play") { toggle() }
            Control(Icons.Rounded.Forward10, "Forward 10 seconds") { seek(position + 10000) }
            Text("${time(drag?.toInt() ?: position)} / ${time(duration)}", Modifier.weight(1f).padding(start = 8.dp),
                color = Color.White, style = MaterialTheme.typography.labelLarge)
            Control(if (muted) Icons.AutoMirrored.Rounded.VolumeOff else Icons.AutoMirrored.Rounded.VolumeUp, "Mute") {
                muted = !muted
                val volume = if (muted) 0f else 1f
                runCatching { media?.setVolume(volume, volume) }
            }
        }
    }
}
