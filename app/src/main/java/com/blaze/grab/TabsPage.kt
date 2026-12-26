@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)

package com.blazeftl.grabber

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

@Composable
fun TabsPage(close: () -> Unit) {
    var query by remember { mutableStateOf<String?>(null) }
    var selecting by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var recent by remember { mutableStateOf(false) }
    var anchor by remember { mutableStateOf<Tab?>(null) }
    val picked = remember { mutableStateListOf<Tab>() }
    val state = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val tabs = Engine.tabs.toList()
    val q = query.orEmpty()
    val shown = tabs.filter { q.isBlank() || it.title.contains(q, true) || it.url.contains(q, true) }
    val selected = tabs.filter { it in picked }

    fun stop() { selecting = false; picked.clear(); anchor = null }
    fun toggle(t: Tab) { if (!picked.remove(t)) picked.add(t) }
    fun hold(t: Tab) {
        val from = shown.indexOf(anchor)
        if (selecting && from >= 0) {
            val to = shown.indexOf(t)
            shown.subList(minOf(from, to), maxOf(from, to) + 1).forEach { if (it !in picked) picked.add(it) }
        } else if (t !in picked) picked.add(t)
        selecting = true
        anchor = t
    }
    fun closeOthers() = Engine.tabs.filter { it != Engine.current && !it.pinned }.forEach { Engine.close(it) }
    fun closeDuplicates() = Engine.tabs.filter { it.url.isNotEmpty() }.groupBy { it.url }.values.forEach { same ->
        val keep = same.firstOrNull { it == Engine.current } ?: same.firstOrNull { it.pinned } ?: same.first()
        same.filter { it != keep && !it.pinned }.forEach { Engine.close(it) }
    }

    BackHandler {
        when {
            selecting -> stop()
            query != null -> query = null
            else -> close()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    if (selecting) Text("${selected.size} selected")
                    else if (query != null) OutlinedTextField(q, { query = it }, Modifier.fillMaxWidth(),
                        placeholder = { Text("Search tabs") }, singleLine = true, shape = CircleShape)
                    else Text(if (tabs.size == 1) "1 tab" else "${tabs.size} tabs")
                },
                navigationIcon = {
                    IconButton({ if (selecting) stop() else if (query != null) query = null else close() }) {
                        Icon(if (selecting) Icons.Rounded.Close else Icons.AutoMirrored.Rounded.ArrowBack, "Back")
                    }
                },
                actions = {
                    if (selecting) {
                        IconButton({ shown.forEach { if (it !in picked) picked.add(it) } }) { Icon(Icons.Rounded.SelectAll, "Select all") }
                        IconButton({ selected.forEach { Engine.pin(it) }; stop() }) { Icon(Icons.Rounded.PushPin, "Pin or unpin") }
                        IconButton({ selected.forEach { Engine.close(it) }; stop() }) { Icon(Icons.Rounded.Delete, "Close selected") }
                    }
                })
        },
        bottomBar = {
            Surface(Modifier.navigationBarsPadding().padding(12.dp, 8.dp), shape = RoundedCornerShape(32.dp),
                color = Color.White, shadowElevation = 3.dp) {
                Row(Modifier.fillMaxWidth().padding(6.dp, 8.dp)) {
                    val cell = Modifier.weight(1f)
                    Action(Icons.Rounded.Search, "Search", cell) { stop(); query = if (query == null) "" else null }
                    Action(Icons.Rounded.KeyboardDoubleArrowUp, "Top", cell) { scope.launch { state.animateScrollToItem(0) } }
                    Action(Icons.Rounded.KeyboardDoubleArrowDown, "Bottom", cell) {
                        scope.launch { state.animateScrollToItem((state.layoutInfo.totalItemsCount - 1).coerceAtLeast(0)) }
                    }
                    Action(Icons.Rounded.LibraryAdd, "Add next", cell) { Engine.newTabAfterCurrent(); close() }
                    Action(Icons.Rounded.Add, "New tab", cell, main = true) { Engine.newTab(); close() }
                    Box(cell) {
                        Action(Icons.Rounded.MoreVert, "More", Modifier.fillMaxWidth()) { menu = true }
                        DropdownMenu(menu, { menu = false }, shape = RoundedCornerShape(16.dp)) {
                            MenuItem(Icons.Rounded.Check, "Select tabs") { menu = false; selecting = true }
                            MenuItem(Icons.Rounded.SelectAll, "Select all") {
                                menu = false; selecting = true; shown.forEach { if (it !in picked) picked.add(it) }
                            }
                            MenuItem(Icons.Rounded.Restore, "Recently closed tabs") { menu = false; recent = true }
                            MenuItem(Icons.Rounded.DeleteSweep, "Close duplicate tabs") { menu = false; stop(); closeDuplicates() }
                            MenuItem(Icons.Rounded.TabUnselected, "Close other tabs") { menu = false; stop(); closeOthers() }
                            MenuItem(Icons.Rounded.Delete, "Close all tabs") {
                                menu = false; stop(); Engine.tabs.filter { !it.pinned }.forEach { Engine.close(it) }
                            }
                            if (!Store.hints) MenuItem(Icons.Rounded.Lightbulb, "Show hints") { menu = false; Store.hints = true }
                        }
                    }
                }
            }
        },
    ) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding), state, PaddingValues(12.dp, 4.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (Store.hints) item(key = "hints") {
                Surface(shape = RoundedCornerShape(28.dp), color = Color.White) {
                    Column(Modifier.fillMaxWidth().padding(18.dp, 16.dp, 12.dp, 4.dp), Arrangement.spacedBy(10.dp)) {
                        Hint(Icons.Rounded.SwipeRight, "Swipe right to close a tab")
                        Hint(Icons.Rounded.SwipeLeft, "Swipe left to pin or unpin")
                        Hint(Icons.Rounded.TouchApp, "Long press one tab, then another, to select the range")
                        TextButton({ Store.hints = false }, Modifier.align(Alignment.End)) { Text("Got it") }
                    }
                }
            }
            items(shown, key = { it.id }) { t ->
                val swipe = rememberSwipeToDismissBoxState()
                LaunchedEffect(swipe.currentValue) {
                    when (swipe.currentValue) {
                        SwipeToDismissBoxValue.StartToEnd -> Engine.close(t)
                        SwipeToDismissBoxValue.EndToStart -> { swipe.snapTo(SwipeToDismissBoxValue.Settled); Engine.pin(t) }
                        else -> {}
                    }
                }
                SwipeToDismissBox(swipe, modifier = Modifier.animateItem(), backgroundContent = {
                    val delete = swipe.dismissDirection == SwipeToDismissBoxValue.StartToEnd
                    if (swipe.dismissDirection != SwipeToDismissBoxValue.Settled) Box(
                        Modifier.fillMaxSize().clip(RoundedCornerShape(28.dp))
                            .background(if (delete) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.primaryContainer)
                            .padding(horizontal = 20.dp),
                        if (delete) Alignment.CenterStart else Alignment.CenterEnd) {
                        Icon(if (delete) Icons.Rounded.Delete else Icons.Rounded.PushPin, null)
                    }
                }) {
                    TabCard(t, selecting, t in picked, { if (selecting) toggle(t) else { Engine.select(t); close() } }, { hold(t) })
                }
            }
        }
    }

    if (recent) AlertDialog(
        onDismissRequest = { recent = false },
        title = { Text("Recently closed") },
        text = {
            LazyColumn(Modifier.heightIn(max = 420.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (Engine.closed.isEmpty()) item { Text("Nothing here yet") }
                items(Engine.closed.toList()) { s ->
                    SiteRow(s, { Engine.closed.remove(s); Engine.newTab(); Engine.load(s.url); recent = false; close() }) {
                        Engine.closed.remove(s)
                    }
                }
            }
        },
        confirmButton = { TextButton({ recent = false }) { Text("Close") } })
}

@Composable
private fun Action(icon: ImageVector, label: String, modifier: Modifier, main: Boolean = false, click: () -> Unit) {
    Column(modifier.clip(RoundedCornerShape(20.dp)).clickable(onClick = click).padding(vertical = 4.dp),
        Arrangement.spacedBy(2.dp), Alignment.CenterHorizontally) {
        Box(Modifier.size(52.dp, 40.dp).clip(CircleShape)
            .background(if (main) Themes.brush() else SolidColor(Color.Transparent)), Alignment.Center) {
            Icon(icon, null, Modifier.size(30.dp), if (main) Color.White else MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text(label, maxLines = 1, style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
private fun Hint(icon: ImageVector, text: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, Modifier.size(24.dp), MaterialTheme.colorScheme.primary)
        Text(text, Modifier.padding(start = 12.dp), style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun TabCard(t: Tab, selecting: Boolean, picked: Boolean, click: () -> Unit, hold: () -> Unit) {
    val current = t === Engine.current && !selecting
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(28.dp),
        color = if (picked || current) MaterialTheme.colorScheme.primaryContainer else Color.White,
        border = if (picked) BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else null) {
        Row(Modifier.combinedClickable(onClick = click, onLongClick = hold).padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(80.dp, 96.dp).clip(RoundedCornerShape(20.dp))
                .background(if (current) Color.White else MaterialTheme.colorScheme.surfaceContainerHighest), Alignment.Center) {
                val shot = t.shot
                if (shot != null && t.url.isNotEmpty()) Image(shot.asImageBitmap(), null, Modifier.fillMaxSize(),
                    alignment = Alignment.TopCenter, contentScale = ContentScale.Crop)
                else SiteIcon(t.url, 48.dp)
            }
            Column(Modifier.weight(1f).padding(horizontal = 14.dp), Arrangement.spacedBy(6.dp)) {
                Text(if (t.url.isEmpty()) "Home" else t.title, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.titleMedium)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (t.pinned) Icon(Icons.Rounded.PushPin, "Pinned", Modifier.size(18.dp), MaterialTheme.colorScheme.primary)
                    Text(Uri.parse(t.url).host ?: "New tab", maxLines = 1, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (selecting) Checkbox(picked, null, Modifier.padding(end = 10.dp))
            else IconButton({ Engine.close(t) }) { Icon(Icons.Rounded.Close, "Close tab", Modifier.size(28.dp)) }
        }
    }
}
