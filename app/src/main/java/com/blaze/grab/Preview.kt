package com.blazeftl.grabber

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.widget.MediaController
import android.widget.VideoView
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material3.Icon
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
    if (play) Dialog({ play = false }) {
        AndroidView({ context ->
            VideoView(context).apply {
                setVideoURI(Uri.parse(video.preview.ifEmpty { video.url }), headers(video))
                setMediaController(MediaController(context).also { it.setAnchorView(this) })
                setOnPreparedListener { start() }
            }
        }, Modifier.fillMaxWidth().height(420.dp), onRelease = { it.stopPlayback() })
    }
}
