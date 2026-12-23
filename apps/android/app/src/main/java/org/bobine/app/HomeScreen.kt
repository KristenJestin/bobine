package org.bobine.app

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import org.bobine.core.Account
import org.bobine.core.Library

// The Home.

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun HomeScreen(
    model: HomeModel,
    list: LazyListState,
    account: Account,
    open: (Page) -> Unit,
    onOpenFile: () -> Unit,
    onSignOut: () -> Unit,
) {
    Column(Modifier.fillMaxSize().background(Ink)) {
        Row(
            Modifier.fillMaxWidth().statusBarsPadding().padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Image(painterResource(R.drawable.mark), contentDescription = "Bobine", Modifier.size(28.dp))
            Spacer(Modifier.width(12.dp))
            Text("Home", color = Cream, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            IconButton(onClick = { open(Page.Search) }, modifier = Modifier.testTag("search")) {
                Icon(Icons.Search, contentDescription = "Search", tint = Cream)
            }
            Menu(account, onOpenFile, { open(Page.Settings) }, onSignOut)
        }
        UpdateOnHome(PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 12.dp))
        // Asked again each time the Home shows anew: back from a page, or the app back from
        // another (the observer is told the activity's state at once, then each change).
        val lifecycle = LocalLifecycleOwner.current.lifecycle
        DisposableEffect(lifecycle, model) {
            val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_START) model.refresh() }
            lifecycle.addObserver(observer)
            onDispose { lifecycle.removeObserver(observer) }
        }
        when (val state = model.state) {
            Load.Loading -> LoadingRows()
            is Load.Failed -> Failure(state) { model.load() }
            is Load.Ready -> PullToRefreshBox(
                isRefreshing = model.pulled,
                onRefresh = { model.refresh(pull = true) },
                modifier = Modifier.fillMaxSize(),
            ) {
                // A title marked watched since the Home was asked leaves Continue watching at once.
                val marks = LocalMarks.current
                val rows = homeRows(state.value) { card -> marks?.watched(card) == true }
                // Kept across a refresh: rows already shown do not rise in again.
                val seen = remember(model) { mutableSetOf<Any>() }
                LazyColumn(
                    state = list,
                    modifier = Modifier.fillMaxSize().testTag("home"),
                    contentPadding = PaddingValues(bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(24.dp),
                ) {
                    item(key = "libraries") {
                        Libraries(state.value.libraries, state.value.collections, model.discover, { open(Page.Lists) }, { open(Page.Collections) }, { open(Page.Discover) }) {
                            open(Page.Shelf(it))
                        }
                    }
                    // A library's row by its id: two libraries may share a name.
                    itemsIndexed(rows, key = { _, row -> row.library?.id ?: row.heading }) { at, row ->
                        Appearing(row.library?.id ?: row.heading, at, seen, Modifier.animateItem()) {
                            ShelfRow(row, open) { open(row.seeAll) }
                        }
                    }
                    if (rows.isEmpty()) {
                        item(key = "empty") { Quiet("Nothing here yet: the server's libraries are empty.") }
                    }
                }
            }
        }
    }
}

@Composable
private fun Menu(account: Account, onOpenFile: () -> Unit, onSettings: () -> Unit, onSignOut: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }, modifier = Modifier.testTag("menu")) {
            Icon(Icons.More, contentDescription = "More", tint = Cream)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }, containerColor = Raised) {
            Text(
                "${account.userName} on ${account.serverName}",
                color = Muted,
                fontSize = 12.sp,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
            DropdownMenuItem(text = { Text("Open a file", color = Cream) }, onClick = { open = false; onOpenFile() })
            LocalOpenDownloads.current?.let { go ->
                DropdownMenuItem(text = { Text("Downloads", color = Cream) }, onClick = { open = false; go() }, modifier = Modifier.testTag("downloads-page"))
            }
            DropdownMenuItem(
                text = { Text("Settings", color = Cream) },
                onClick = { open = false; onSettings() },
                modifier = Modifier.testTag("settings-menu"),
            )
            DropdownMenuItem(
                text = { Text("Sign out", color = Cream) },
                onClick = { open = false; onSignOut() },
                modifier = Modifier.testTag("sign-out"),
            )
        }
    }
}

/**
 * My list, then the libraries, as pills: each opens its page; then Collections, when the server has
 * some, and Discover once Seerr is set up (#246).
 */
@Composable
private fun Libraries(
    libraries: List<Library>,
    collections: Boolean,
    discover: Boolean,
    onLists: () -> Unit,
    onCollections: () -> Unit,
    onDiscover: () -> Unit,
    onOpen: (Library) -> Unit,
) {
    LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        item(key = "my-list") { Pill("My list", selected = false, Modifier.testTag("my-list-page"), onClick = onLists) }
        items(libraries, key = { it.id }) { library ->
            Pill(library.name, selected = false, Modifier.testTag("library-${library.name}")) { onOpen(library) }
        }
        if (collections) {
            item(key = "collections") { Pill("Collections", selected = false, Modifier.testTag("collections"), onClick = onCollections) }
        }
        if (discover) {
            item(key = "discover") { Pill("Discover", selected = false, Modifier.testTag("discover"), onClick = onDiscover) }
        }
    }
}

/** A row of the Home: its heading, See all, its posters sideways. */
@Composable
private fun ShelfRow(row: HomeRow, open: (Page) -> Unit, seeAll: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(row.heading, color = Cream, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            Row(
                Modifier.clip(RoundedCornerShape(8.dp)).clickable(onClick = seeAll).padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text("See all", color = Muted, fontSize = 13.sp)
                Icon(Icons.Forward, contentDescription = null, tint = Muted, modifier = Modifier.size(14.dp))
            }
        }
        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            items(row.cards, key = { it.key }) { card ->
                PosterCard(card, Modifier.width(POSTER_WIDTH).animateItem()) { open(card.page()) }
            }
        }
    }
}

private val POSTER_WIDTH = 118.dp

/** Rows of grey posters breathing while the Home comes. */
@Composable
private fun LoadingRows() {
    val breathing = rememberInfiniteTransition(label = "loading")
    val alpha by breathing.animateFloat(0.35f, 0.8f, infiniteRepeatable(tween(800), RepeatMode.Reverse), label = "alpha")
    Column(Modifier.fillMaxSize().padding(16.dp).alpha(alpha), verticalArrangement = Arrangement.spacedBy(24.dp)) {
        repeat(3) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(Modifier.width(140.dp).height(16.dp).clip(RoundedCornerShape(4.dp)).background(Raised))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    repeat(4) { Box(Modifier.width(POSTER_WIDTH).aspectRatio(2f / 3f).clip(RoundedCornerShape(10.dp)).background(Raised)) }
                }
            }
        }
    }
}
