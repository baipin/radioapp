package com.baipon.radio

import android.widget.ImageView
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed as gridItemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.bumptech.glide.Glide
import kotlinx.coroutines.launch
import org.json.JSONArray

private const val AD_AFTER_STATIONS = 4
private const val AD_LIST_KEY = "native-ad"

private fun stationIndex(index: Int, hasAd: Boolean): Int =
    if (hasAd && index > AD_AFTER_STATIONS) index - 1 else index

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RadioScreen(
    library: RadioLibrary, playback: RadioPlayback, dark: Boolean, showGrid: Boolean, expanded: Boolean,
    onPlay: (Station) -> Unit, onToggle: () -> Unit, onFullScreenChange: (Boolean) -> Unit,
    onSettings: () -> Unit, onCheckUpdate: () -> Unit, radioAds: RadioAds
) {
    val scope = rememberCoroutineScope()
    val stations by remember(library) { derivedStateOf { library.stations } }
    val favorites by remember(library) { derivedStateOf { library.favorites } }
    val drawer = rememberDrawerState(DrawerValue.Closed)
    val listState = rememberLazyListState()
    val gridState = rememberLazyGridState()
    val snackbar = remember { SnackbarHostState() }
    val focusRequester = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val refreshedMessage = stringResource(R.string.radio_list_updated)
    var query by rememberSaveable { mutableStateOf("") }
    var searchVisible by rememberSaveable { mutableStateOf(false) }
    var focusSearch by remember { mutableStateOf(false) }
    var filter by rememberSaveable { mutableStateOf<String?>(null) }
    var favoriteOnly by rememberSaveable { mutableStateOf(false) }
    var editMode by rememberSaveable { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var editor by rememberSaveable { mutableStateOf<String?>(null) }
    var importing by rememberSaveable { mutableStateOf(false) }

    val categories = remember(stations) { stations.map(Station::category).distinct() }
    val matching = remember(stations, favorites, filter, favoriteOnly, query) {
        val text = query.trim()
        stations.filter { station ->
            (!favoriteOnly || station.url in favorites) && (filter == null || station.category == filter) &&
                (text.isEmpty() || station.name.contains(text, true) || station.category.contains(text, true))
        }
    }
    val ad = radioAds.nativeAd?.takeIf {
        matching.size > AD_AFTER_STATIONS && !editMode && !favoriteOnly && filter == null && query.isBlank()
    }
    val entries = remember(matching, ad != null) {
        if (ad == null) matching else buildList<Station?> {
            addAll(matching.take(AD_AFTER_STATIONS))
            add(null)
            addAll(matching.drop(AD_AFTER_STATIONS))
        }
    }
    LaunchedEffect(categories) {
        if (filter != null && filter !in categories && stations.isNotEmpty()) filter = null
    }
    val active = remember(stations, playback.url, playback.name) {
        stations.firstOrNull { it.url == playback.url && it.name == playback.name }
            ?: stations.firstOrNull { it.url == playback.url }
    }
    val preset = library.officialStation(playback.url.orEmpty())
    val info = liveDetails(active ?: preset, preset != null, playback.state == RadioPlaybackState.PLAYING)
    val toggleFavorite: () -> Unit = { playback.url?.let(library::toggleFavorite) }

    fun closeSearch() {
        focusManager.clearFocus()
        searchVisible = false
        focusSearch = false
        query = ""
    }

    BackHandler(enabled = searchVisible && !expanded && drawer.isClosed) { closeSearch() }
    BackHandler(enabled = expanded) { onFullScreenChange(false) }

    fun chooseCategory(category: String? = null, onlyFavorites: Boolean = false) {
        filter = category
        favoriteOnly = onlyFavorites
        scope.launch {
            drawer.close()
            listState.scrollToItem(0)
            gridState.scrollToItem(0)
        }
    }

    val stationTitle = when {
        favoriteOnly -> stringResource(R.string.tab_favorites)
        filter != null -> categoryLabel(filter.orEmpty())
        else -> stringResource(R.string.app_name)
    }

    Box(Modifier.fillMaxSize()) {
        AnimatedVisibility(visible = !expanded, enter = fadeIn(tween(180)), exit = fadeOut(tween(180))) {
            ModalNavigationDrawer(drawerState = drawer, drawerContent = {
                ModalDrawerSheet(drawerState = drawer, modifier = Modifier.width(304.dp)) {
                    Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 12.dp)) {
                        Text(stringResource(R.string.radio_categories), Modifier.padding(16.dp),
                            style = MaterialTheme.typography.titleMedium)
                        CategoryItem(stringResource(R.string.tab_all), filter == null && !favoriteOnly,
                            R.drawable.ic_radio_list) { chooseCategory() }
                        CategoryItem(stringResource(R.string.tab_favorites), favoriteOnly,
                            R.drawable.ic_radio_favorite_border) { chooseCategory(onlyFavorites = true) }
                        if (categories.isNotEmpty()) HorizontalDivider(Modifier.padding(vertical = 8.dp))
                        categories.forEach { category ->
                            CategoryItem(categoryLabel(category), filter == category,
                                R.drawable.ic_radio_category) { chooseCategory(category) }
                        }
                    }
                }
            }) {
                Scaffold(
                    snackbarHost = { SnackbarHost(snackbar) },
                    contentWindowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom)
                ) { insets ->
                    Box(Modifier.padding(insets).consumeWindowInsets(insets).imePadding().fillMaxSize()) {
                        Column(Modifier.fillMaxSize()) {
                            PlayerCard(playback, library.background, info, playback.url in favorites,
                                onToggle, toggleFavorite, onExpand = { onFullScreenChange(true) }) {
                                TopAppBar(
                                    title = { Text(stationTitle, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                        style = MaterialTheme.typography.headlineSmall) },
                                    windowInsets = WindowInsets(0, 0, 0, 0),
                                    colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent,
                                        titleContentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                        navigationIconContentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                        actionIconContentColor = MaterialTheme.colorScheme.onPrimaryContainer),
                                    navigationIcon = {
                                        IconButton(onClick = {
                                            focusManager.clearFocus()
                                            scope.launch { drawer.open() }
                                        }) {
                                            RadioIcon(R.drawable.ic_radio_menu, R.string.radio_categories)
                                        }
                                    },
                                    actions = {
                                        IconButton(onClick = {
                                            if (searchVisible) closeSearch() else {
                                                searchVisible = true
                                                focusSearch = true
                                            }
                                        }) {
                                            RadioIcon(if (searchVisible) R.drawable.ic_outline_close_24 else R.drawable.ic_radio_search,
                                                if (searchVisible) R.string.radio_close_search else R.string.radio_search)
                                        }
                                        Box {
                                            IconButton(onClick = { menu = true }) {
                                                RadioIcon(R.drawable.ic_outline_settings_24, R.string.settings)
                                            }
                                            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                                                RadioMenuItem(R.string.add_station, R.drawable.ic_add_24) { menu = false; editor = "" }
                                                RadioMenuItem(R.string.btn_batch_import, R.drawable.ic_upload_24) { menu = false; importing = true }
                                                RadioMenuItem(if (editMode) R.string.exit_edit else R.string.edit_mode,
                                                    R.drawable.ic_outline_edit_note_24) { menu = false; editMode = !editMode }
                                                RadioMenuItem(if (dark) R.string.light_mode else R.string.dark_mode,
                                                    if (dark) R.drawable.ic_radio_light else R.drawable.ic_outline_dark_mode_24) {
                                                    menu = false
                                                    library.setTheme(!dark)
                                                }
                                                RadioMenuItem(R.string.refresh_station, R.drawable.ic_outline_refresh_24,
                                                    enabled = !library.refreshing) {
                                                    menu = false
                                                    scope.launch {
                                                        if (library.refresh()) snackbar.showSnackbar(refreshedMessage)
                                                    }
                                                }
                                                RadioMenuItem(R.string.check_update, R.drawable.ic_upload_24) {
                                                    menu = false
                                                    onCheckUpdate()
                                                }
                                                if (radioAds.privacyOptionsRequired) {
                                                    RadioMenuItem(R.string.radio_ad_privacy, R.drawable.ic_policy_24) {
                                                        menu = false
                                                        radioAds.showPrivacyOptions()
                                                    }
                                                }
                                                RadioMenuItem(R.string.settings, R.drawable.ic_outline_settings_24) {
                                                    menu = false
                                                    onSettings()
                                                }
                                            }
                                        }
                                    }
                                )
                                AnimatedVisibility(visible = searchVisible) {
                                    LaunchedEffect(focusSearch) {
                                        if (focusSearch) {
                                            focusRequester.requestFocus()
                                            focusSearch = false
                                        }
                                    }
                                    OutlinedTextField(value = query, onValueChange = { query = it }, singleLine = true,
                                        label = { Text(stringResource(R.string.radio_search)) },
                                        leadingIcon = { RadioIcon(R.drawable.ic_radio_search, null) },
                                        trailingIcon = if (query.isEmpty()) null else {
                                            { IconButton(onClick = { query = "" }) {
                                                RadioIcon(R.drawable.ic_outline_close_24, R.string.clear_search)
                                            } }
                                        },
                                        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp)
                                            .focusRequester(focusRequester),
                                        shape = MaterialTheme.shapes.large)
                                }
                            }
                            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
                                Column(Modifier.widthIn(max = 900.dp).fillMaxSize().padding(horizontal = 16.dp)) {
                                    if (library.refreshing) {
                                        LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp))
                                    }
                                    if (library.synchronizationFailed) {
                                        Text(stringResource(R.string.radio_cached_catalog),
                                            Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall)
                                    }
                                    Spacer(Modifier.height(14.dp))
                                    if (editMode) {
                                        Text(stringResource(R.string.radio_edit_hint), Modifier.padding(bottom = 8.dp),
                                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                    val stationContent: @Composable (Int, Station) -> Unit = { index, station ->
                                        val selected = station.url == playback.url && station.name == playback.name
                                        StationItem(station, selected, station.url in favorites, editMode, showGrid,
                                            onClick = {
                                                if (editMode) editor = station.url
                                                else if (selected) onToggle()
                                                else onPlay(station)
                                            },
                                            onFavorite = { library.toggleFavorite(station.url) },
                                            onUp = matching.getOrNull(index - 1)?.let { previous ->
                                                { library.move(station.url, previous.url) }
                                            },
                                            onDown = matching.getOrNull(index + 1)?.let { next ->
                                                { library.move(station.url, next.url) }
                                            })
                                    }
                                    if (matching.isEmpty() && !library.refreshing) {
                                        Text(stringResource(if (favoriteOnly && query.isBlank()) R.string.radio_empty_favorites else R.string.radio_empty),
                                            modifier = Modifier.padding(vertical = 16.dp),
                                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    } else if (showGrid) {
                                        LazyVerticalGrid(columns = GridCells.Adaptive(144.dp), state = gridState,
                                            modifier = Modifier.weight(1f), contentPadding = PaddingValues(bottom = 12.dp),
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                            gridItemsIndexed(entries, key = { _, station -> station?.id ?: AD_LIST_KEY },
                                                span = { _, station -> GridItemSpan(if (station == null) maxLineSpan else 1) }) { index, station ->
                                                if (station == null) {
                                                    ad?.let { NativeAdCard(it) }
                                                } else {
                                                    stationContent(stationIndex(index, ad != null), station)
                                                }
                                            }
                                        }
                                    } else {
                                        LazyColumn(state = listState, modifier = Modifier.weight(1f),
                                            contentPadding = PaddingValues(bottom = 12.dp),
                                            verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                            itemsIndexed(entries, key = { _, station -> station?.id ?: AD_LIST_KEY }) { index, station ->
                                                if (station == null) {
                                                    ad?.let { NativeAdCard(it) }
                                                } else {
                                                    stationContent(stationIndex(index, ad != null), station)
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        AnimatedVisibility(visible = expanded,
            enter = fadeIn(tween(280)) + scaleIn(initialScale = 0.92f, animationSpec = tween(300)),
            exit = fadeOut(tween(200)) + scaleOut(targetScale = 0.96f, animationSpec = tween(220))) {
            FullScreenPlayer(playback, library.background, info, playback.url in favorites,
                onToggle, toggleFavorite, onClose = { onFullScreenChange(false) })
        }
    }

    editor?.let { url ->
        StationDialog(stations.firstOrNull { it.url == url }, library.officialStation(url) != null,
            onDismiss = { editor = null },
            onSave = { station -> library.save(station, url.ifEmpty { null }); editor = null },
            onDelete = { library.delete(url); editor = null },
            onImport = { editor = null; importing = true })
    }
    if (importing) {
        ImportDialog(onDismiss = { importing = false }, onImport = {
            library.importStations(it)
            importing = false
        })
    }
}

@Composable
private fun CategoryItem(label: String, selected: Boolean, icon: Int, onClick: () -> Unit) {
    NavigationDrawerItem(label = { Text(label) }, selected = selected, onClick = onClick,
        icon = { RadioIcon(icon, null) }, modifier = Modifier.padding(vertical = 2.dp))
}

@Composable
private fun RadioMenuItem(label: Int, icon: Int, enabled: Boolean = true, onClick: () -> Unit) {
    DropdownMenuItem(text = { Text(stringResource(label)) }, onClick = onClick, enabled = enabled,
        leadingIcon = { RadioIcon(icon, null) })
}

@Composable
private fun StationItem(station: Station, selected: Boolean, favorite: Boolean, editMode: Boolean,
                        grid: Boolean, onClick: () -> Unit, onFavorite: () -> Unit,
                        onUp: (() -> Unit)?, onDown: (() -> Unit)?) {
    val actions: @Composable () -> Unit = {
        if (editMode) {
            IconButton(onClick = onUp ?: {}, enabled = onUp != null) {
                RadioIcon(R.drawable.ic_radio_up, R.string.radio_move_up)
            }
            IconButton(onClick = onDown ?: {}, enabled = onDown != null) {
                RadioIcon(R.drawable.ic_radio_down, R.string.radio_move_down)
            }
            IconButton(onClick = onClick) { RadioIcon(R.drawable.ic_outline_edit_note_24, R.string.dialog_title_edit) }
        } else {
            FavoriteButton(favorite, onFavorite)
        }
    }
    Surface(shape = MaterialTheme.shapes.large, color = if (selected) MaterialTheme.colorScheme.secondaryContainer
        else MaterialTheme.colorScheme.surfaceContainerLow) {
        if (grid) {
            Column(Modifier.fillMaxWidth().clickable(onClick = onClick),
                horizontalAlignment = Alignment.CenterHorizontally) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) { actions() }
                StationArtwork(station.logo, Modifier.size(68.dp))
                Column(Modifier.fillMaxWidth().padding(10.dp)) {
                    Text(station.name, minLines = 2, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.titleSmall)
                    Text(categoryLabel(station.category), maxLines = 1, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Row(Modifier.weight(1f).clickable(onClick = onClick).padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    StationArtwork(station.logo, Modifier.size(40.dp))
                    Column(Modifier.weight(1f)) {
                        Text(station.name, maxLines = 2, overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.titleSmall)
                        Text(categoryLabel(station.category), style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                actions()
            }
        }
    }
}

@Composable
internal fun StationArtwork(url: String, modifier: Modifier) {
    val color = MaterialTheme.colorScheme
    RadioImage(url.takeIf(::isRadioUrl), ImageView.ScaleType.FIT_CENTER,
        modifier.clip(MaterialTheme.shapes.medium).background(color.surfaceContainerHigh).padding(5.dp),
        fallback = R.drawable.ic_radio_wave, fallbackTint = color.onSurfaceVariant)
}

@Composable
internal fun RadioImage(url: String?, scale: ImageView.ScaleType, modifier: Modifier,
                        fallback: Int = 0, fallbackTint: Color? = null) {
    val context = LocalContext.current
    val placeholder = remember(context, fallback, fallbackTint) {
        if (fallback == 0) null else ContextCompat.getDrawable(context, fallback)?.mutate()?.apply {
            fallbackTint?.let { setTint(it.toArgb()) }
        }
    }
    AndroidView(factory = { ImageView(it).apply { scaleType = scale; importantForAccessibility = ImageView.IMPORTANT_FOR_ACCESSIBILITY_NO } },
        modifier = modifier, onRelease = { Glide.with(it).clear(it) },
        update = { view ->
            Glide.with(view).load(url).placeholder(placeholder).error(placeholder).fallback(placeholder).into(view)
        })
}

@Composable
internal fun FavoriteButton(selected: Boolean, onClick: () -> Unit) {
    IconToggleButton(checked = selected, onCheckedChange = { onClick() }) {
        RadioIcon(if (selected) R.drawable.ic_radio_favorite else R.drawable.ic_radio_favorite_border,
            if (selected) R.string.radio_unfavorite else R.string.btn_favorite)
    }
}

@Composable
internal fun RadioIcon(drawable: Int, description: Int?) {
    Icon(painterResource(drawable), description?.let { stringResource(it) }, Modifier.size(24.dp))
}

@Composable
private fun StationDialog(station: Station?, preset: Boolean, onDismiss: () -> Unit,
                          onSave: (Station) -> Unit, onDelete: () -> Unit, onImport: () -> Unit) {
    var name by rememberSaveable(station?.url) { mutableStateOf(station?.name.orEmpty()) }
    var url by rememberSaveable(station?.url) { mutableStateOf(station?.url.orEmpty()) }
    var category by rememberSaveable(station?.url) { mutableStateOf(station?.category.orEmpty()) }
    var logo by rememberSaveable(station?.url) { mutableStateOf(station?.logo.orEmpty()) }
    var invalid by rememberSaveable { mutableStateOf(false) }
    var confirming by rememberSaveable { mutableStateOf(false) }
    AlertDialog(onDismissRequest = onDismiss,
        title = { Text(stringResource(if (station == null) R.string.dialog_title_add else R.string.dialog_title_edit)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (station == null) {
                    Text(stringResource(R.string.dialog_desc), style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                OutlinedTextField(name, { name = it; invalid = false }, label = { Text(stringResource(R.string.field_name)) },
                    singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(if (preset) stringResource(R.string.radio_preset_station) else url,
                    { url = it; invalid = false }, label = { Text(stringResource(R.string.field_url)) },
                    enabled = !preset, singleLine = true, modifier = Modifier.fillMaxWidth(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
                OutlinedTextField(category, { category = it }, label = { Text(stringResource(R.string.field_category)) },
                    singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(logo, { logo = it }, label = { Text(stringResource(R.string.field_logo)) },
                    singleLine = true, modifier = Modifier.fillMaxWidth(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
                if (invalid) Text(stringResource(R.string.radio_invalid_station), color = MaterialTheme.colorScheme.error)
                TextButton(onClick = if (station == null) onImport else { { confirming = true } }) {
                    Text(stringResource(if (station == null) R.string.btn_batch_import else R.string.btn_delete))
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                if (name.isBlank() || !isRadioUrl(url.trim())) invalid = true
                else onSave(Station(name.trim(), url.trim(), category.trim(), logo.trim()))
            }) { Text(stringResource(R.string.btn_save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.btn_cancel)) } })
    if (confirming) {
        AlertDialog(onDismissRequest = { confirming = false },
            text = { Text(stringResource(R.string.msg_delete_confirm)) },
            confirmButton = { TextButton(onClick = onDelete) { Text(stringResource(R.string.btn_delete)) } },
            dismissButton = { TextButton(onClick = { confirming = false }) { Text(stringResource(R.string.btn_cancel)) } })
    }
}

@Composable
private fun ImportDialog(onDismiss: () -> Unit, onImport: (List<Station>) -> Unit) {
    var json by rememberSaveable { mutableStateOf("") }
    var invalid by rememberSaveable { mutableStateOf(false) }
    AlertDialog(onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.btn_batch_import)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.radio_json_example), style = MaterialTheme.typography.labelLarge)
                Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                    SelectionContainer {
                        Text(
                            """
                            [{
                              "name": "Radio",
                              "url": "https://example.com/live.mp3",
                              "category": "Music",
                              "logo": ""
                            }]
                            """.trimIndent(),
                            modifier = Modifier.fillMaxWidth().padding(10.dp),
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)
                        )
                    }
                }
                OutlinedTextField(json, { json = it; invalid = false }, minLines = 5, maxLines = 9,
                    label = { Text(stringResource(R.string.field_paste_json)) },
                    isError = invalid, modifier = Modifier.fillMaxWidth())
                if (invalid) Text(stringResource(R.string.msg_json_format_error), color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val entries = runCatching {
                    val array = JSONArray(json)
                    stationArray(array).takeIf { it.isNotEmpty() && it.size == array.length() }
                }.getOrNull()
                if (entries == null) invalid = true else onImport(entries)
            }) { Text(stringResource(R.string.btn_start_import)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.btn_cancel)) } })
}

@Composable
private fun categoryLabel(category: String): String {
    val locale = LocalConfiguration.current.locales[0]
    val source = listOf("香港", "澳门", "内地", "台湾", "新加坡", "日韩", "国际", "网络音乐", "欧洲", "美国")
    val index = source.indexOf(category)
    if (category.isBlank()) return stringResource(R.string.radio_uncategorized)
    if (index < 0) return category
    return when {
        locale.language == "en" -> listOf("Hong Kong", "Macau", "Mainland China", "Taiwan", "Singapore",
            "Japan & South Korea", "International", "Online Music", "Europe", "USA")[index]
        locale.country in listOf("TW", "HK") -> listOf("香港", "澳門", "內地", "台灣", "新加坡", "日韓",
            "國際", "網路音樂", "歐洲", "美國")[index]
        else -> category
    }
}
