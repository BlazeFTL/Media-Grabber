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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.outlined.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

private val AddNext = ImageVector.Builder("AddNext", 24.dp, 24.dp, 24f, 24f).addPath(
    PathParser().parsePathString("M12 3.5v9M7.5 8h9M7.5 15.5l4.5 4.5 4.5-4.5").toNodes(),
    stroke = SolidColor(Color.Black), strokeLineWidth = 2f,
    strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round).build()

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
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            LazyColumn(Modifier.fillMaxSize(), state, PaddingValues(start = 16.dp, top = 4.dp, end = 16.dp, bottom = 88.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)) {
                if (Store.hints) item(key = "hints") {
                    Surface(Modifier.padding(bottom = 10.dp), shape = RoundedCornerShape(16.dp), color = Color.White) {
                        Column(Modifier.fillMaxWidth().padding(start = 16.dp, top = 4.dp, end = 8.dp, bottom = 12.dp),
                            Arrangement.spacedBy(8.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("What the buttons do", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                                TextButton({ Store.hints = false }) { Text("Hide") }
                            }
                            Hint(Icons.Rounded.Search, "Search tabs by title or address")
                            Hint(Icons.Rounded.MoreVert, "Select, restore or close tabs")
                            Hint(Icons.Rounded.ArrowUpward, "Jump to the top of the list")
                            Hint(Icons.Rounded.ArrowDownward, "Jump to the bottom of the list")
                            Hint(AddNext, "New tab right after the current one")
                            Hint(Icons.Rounded.Add, "New tab at the end")
                            Hint(Icons.Rounded.SwipeRight, "Swipe a tab right to close it")
                            Hint(Icons.Rounded.SwipeLeft, "Swipe a tab left to pin or unpin")
                            Hint(Icons.Rounded.TouchApp, "Long press one tab, then another, to select the range")
                        }
                    }
                }
                itemsIndexed(shown, key = { _, t -> t.id }) { i, t ->
                    val top = if (i == 0) 16.dp else 0.dp
                    val bottom = if (i == shown.lastIndex) 16.dp else 0.dp
                    val shape = RoundedCornerShape(topStart = top, topEnd = top, bottomEnd = bottom, bottomStart = bottom)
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
                            Modifier.fillMaxSize().clip(shape)
                                .background(if (delete) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.primaryContainer)
                                .padding(horizontal = 20.dp),
                            if (delete) Alignment.CenterStart else Alignment.CenterEnd) {
                            Icon(if (delete) Icons.Rounded.Delete else Icons.Rounded.PushPin, null)
                        }
                    }) {
                        TabCard(t, shape, selecting, t in picked, { if (selecting) toggle(t) else { Engine.select(t); close() } }, { hold(t) })
                    }
                }
            }

            BoxWithConstraints(Modifier.align(Alignment.BottomCenter).fillMaxWidth()) {
                val size = ((maxWidth - 72.dp) / 6).coerceAtMost(56.dp)
                val narrow = maxWidth < 420.dp
                val edge = if (narrow) 12.dp else 16.dp
                val gap = if (narrow) 8.dp else 16.dp
                Row(Modifier.fillMaxWidth().padding(edge), verticalAlignment = Alignment.CenterVertically) {
                    Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHighest, shadowElevation = 4.dp) {
                        Row {
                            PillButton(Icons.Rounded.Search, "Search", size) { stop(); query = if (query == null) "" else null }
                            Box {
                                PillButton(Icons.Rounded.MoreVert, "More", size) { menu = true }
                                FloatingMenu(menu, { menu = false }, offset = DpOffset(16.dp, (-16).dp)) {
                                    Spacer(Modifier.height(8.dp))
                                    MenuItem(Icons.Outlined.Check, "Select tabs") { menu = false; selecting = true }
                                    MenuItem(Icons.Outlined.DoneAll, "Select all") {
                                        menu = false; selecting = true; shown.forEach { if (it !in picked) picked.add(it) }
                                    }
                                    MenuItem(Icons.Outlined.Schedule, "Recently closed tabs") { menu = false; recent = true }
                                    MenuItem(Icons.Outlined.Lightbulb, if (Store.hints) "Hide tutorial" else "Show tutorial") {
                                        menu = false
                                        Store.hints = !Store.hints
                                        if (Store.hints) scope.launch { state.scrollToItem(0) }
                                    }
                                    MenuItem(Icons.Outlined.Delete, "Close duplicate tabs") { menu = false; stop(); closeDuplicates() }
                                    MenuItem(Icons.Outlined.TabUnselected, "Close other tabs") { menu = false; stop(); closeOthers() }
                                    MenuItem(Icons.Outlined.Delete, "Close all tabs", danger = true) {
                                        menu = false; stop(); Engine.tabs.filter { !it.pinned }.forEach { Engine.close(it) }
                                    }
                                    Spacer(Modifier.height(8.dp))
                                }
                            }
                        }
                    }
                    Spacer(Modifier.weight(1f))
                    Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                        SquareButton(Icons.Rounded.ArrowUpward, "Top", size) { scope.launch { state.animateScrollToItem(0) } }
                        SquareButton(Icons.Rounded.ArrowDownward, "Bottom", size) {
                            scope.launch { state.animateScrollToItem((state.layoutInfo.totalItemsCount - 1).coerceAtLeast(0)) }
                        }
                        SquareButton(AddNext, "Add next", size) { Engine.newTabAfterCurrent(); close() }
                        SquareButton(Icons.Rounded.Add, "New tab", size) { Engine.newTab(); close() }
                    }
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
private fun PillButton(icon: ImageVector, label: String, size: Dp, click: () -> Unit) {
    Box(Modifier.size(size).clip(CircleShape).clickable(onClick = click), Alignment.Center) {
        Icon(icon, label, Modifier.size(24.dp), MaterialTheme.colorScheme.onSurface)
    }
}

@Composable
private fun SquareButton(icon: ImageVector, label: String, size: Dp, click: () -> Unit) {
    Surface(click, Modifier.size(size), shape = RoundedCornerShape(16.dp),
        color = lerp(MaterialTheme.colorScheme.primary, Color.White, 0.7f),
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer, shadowElevation = 4.dp) {
        Box(contentAlignment = Alignment.Center) { Icon(icon, label, Modifier.size(24.dp)) }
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
private fun TabCard(t: Tab, shape: RoundedCornerShape, selecting: Boolean, picked: Boolean, click: () -> Unit, hold: () -> Unit) {
    val current = t === Engine.current && !selecting
    Surface(Modifier.fillMaxWidth(), shape = shape,
        color = if (picked) MaterialTheme.colorScheme.primaryContainer else Color.White,
        border = if (picked || current) BorderStroke(4.dp, MaterialTheme.colorScheme.primary) else null) {
        Row(Modifier.combinedClickable(onClick = click, onLongClick = hold).padding(start = 16.dp, top = 8.dp, end = 4.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Surface(Modifier.size(76.dp, 66.dp), shape = RoundedCornerShape(8.dp), color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
                Box(contentAlignment = Alignment.Center) {
                    val shot = t.shot
                    if (shot != null && t.url.isNotEmpty()) Image(shot.asImageBitmap(), null, Modifier.fillMaxSize(),
                        alignment = Alignment.TopCenter, contentScale = ContentScale.Crop)
                    else SiteIcon(t.url, 36.dp)
                }
            }
            Column(Modifier.weight(1f).padding(horizontal = 16.dp), Arrangement.spacedBy(2.dp)) {
                Text(if (t.url.isEmpty()) "Home" else t.title, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodyLarge)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (t.pinned) Icon(Icons.Rounded.PushPin, "Pinned", Modifier.size(16.dp), MaterialTheme.colorScheme.primary)
                    Text(Uri.parse(t.url).host ?: "New tab", maxLines = 1, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (selecting) Checkbox(picked, null, Modifier.padding(end = 12.dp))
            else IconButton({ Engine.close(t) }) { Icon(Icons.Rounded.Close, "Close tab", Modifier.size(24.dp)) }
        }
    }
}
