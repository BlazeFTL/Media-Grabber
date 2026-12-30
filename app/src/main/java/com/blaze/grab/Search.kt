package com.blazeftl.grabber

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

class Searcher(val name: String, val home: String, val query: String)

object Search {
    val engines = listOf(
        Searcher("Google", "https://www.google.com", "https://www.google.com/search?q="),
        Searcher("Bing", "https://www.bing.com", "https://www.bing.com/search?q="),
        Searcher("DuckDuckGo", "https://duckduckgo.com", "https://duckduckgo.com/?q="),
        Searcher("Brave", "https://search.brave.com", "https://search.brave.com/search?q="),
        Searcher("Perplexity", "https://www.perplexity.ai", "https://www.perplexity.ai/search?q="),
        Searcher("Wikipedia", "https://en.wikipedia.org", "https://en.wikipedia.org/w/index.php?search="))
    val current get() = engines.getOrElse(Config["search"]) { engines[2] }
}

@Composable
fun SearchPicker() {
    var shown by remember { mutableStateOf(false) }
    BackHandler(shown) { shown = false }
    Box {
        Row(Modifier.height(36.dp).clip(CircleShape).background(Color.White).clickable { shown = true }.padding(start = 4.dp, end = 2.dp),
            verticalAlignment = Alignment.CenterVertically) {
            SiteIcon(Search.current.home, 28.dp, known = true)
            Icon(Icons.Rounded.ArrowDropDown, "Search engine", Modifier.size(20.dp), MaterialTheme.colorScheme.onSurfaceVariant)
        }
        FloatingMenu(shown, { shown = false }, Modifier.width(220.dp), focusable = false) {
            Text("Search with", Modifier.padding(horizontal = 16.dp, vertical = 8.dp), style = MaterialTheme.typography.titleSmall)
            Search.engines.forEachIndexed { i, engine ->
                DropdownMenuItem(text = { Text(engine.name) },
                    onClick = { Config.set("search", i); shown = false },
                    leadingIcon = { SiteIcon(engine.home, 28.dp, known = true) },
                    trailingIcon = { if (engine == Search.current) Icon(Icons.Rounded.Check, "Selected") })
            }
        }
    }
}
