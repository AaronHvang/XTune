package com.qqmusictv.ui.screens

import com.qqmusictv.i18n.tr
import com.qqmusictv.R

import com.qqmusictv.ui.components.focusedArtworkBorder
import com.qqmusictv.data.cache.AppDiskCache
import android.content.Context
import com.qqmusictv.ui.components.pageHorizontalInset
import com.qqmusictv.ui.components.FadeThrough
import com.qqmusictv.ui.components.TouchSurface as Surface

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import com.qqmusictv.ui.navigation.ReturnLazyColumn as LazyColumn
import com.qqmusictv.ui.navigation.ReturnLazyRow as LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import com.qqmusictv.ui.components.returnToTabOnUp
import com.qqmusictv.ui.components.rememberTabAwareListState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import coil.compose.AsyncImage
import com.qqmusictv.data.repository.CategoryGroup
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.tv.material3.*
import com.qqmusictv.ui.components.AlbumCard
import com.qqmusictv.ui.viewmodel.HomeSection
import com.qqmusictv.data.AccountPreferences
import androidx.compose.foundation.shape.RoundedCornerShape
import com.qqmusictv.ui.viewmodel.PlayerViewModel
import com.qqmusictv.data.repository.MusicRepository
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.android.lifecycle.HiltViewModel
import androidx.core.content.edit
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.security.MessageDigest
import javax.inject.Inject

/** A Browse shelf — albums/playlists OR a music-video row (mirrors the Browse page). */
data class BrowseShelf(
    val title: String,
    val albums: List<com.qqmusictv.data.model.Album> = emptyList(),
    val videos: List<com.qqmusictv.data.model.Song> = emptyList(),
    /** Editorial room behind this shelf — when set the row ends with a "更多" see-all card. */
    val roomId: String? = null,
    /** Presentation hint: "spotlight" (big landscape editorial cards) | null (normal square shelf). */
    val style: String? = null,
)

data class BrowseUiState(
    val isLoading: Boolean           = true,
    val error:     String?           = null,
    val shelves:   List<BrowseShelf> = emptyList(),
    /** Suppress the empty-feed skeleton until the saved shelves have been checked. */
    val isRestoringCache: Boolean    = false,
)

/**
 * Shelf row 边界导航参数。给每个 LazyRow 的首尾 item 显式声明方向，
 * 绕开某些定制 Android TV（如创维 MTK 固件）默认方向查找失效的问题。
 * 标准 Android TV 上 LazyRow→LazyColumn 下一行的 fallback 自然工作，
 * 但部分 MTK 平台会忽略非 focusable 中间容器（Text title 等），
 * 导致 Down 键卡死在当前 row 内或完全不响应。
 */
internal data class ShelfBoundary(
    val firstReq: FocusRequester,
    val lastReq: FocusRequester,
    val prevLastReq: FocusRequester?,
    val nextFirstReq: FocusRequester?,
)

internal object BrowseFeedPolicy {
    fun sanitize(shelf: BrowseShelf) = shelf.copy(
        albums = shelf.albums.filter { com.qqmusictv.data.VideoPlaybackPolicy.allows(it.id, it.type) },
        videos = shelf.videos.filter { com.qqmusictv.data.VideoPlaybackPolicy.allows(it.id, it.type) }
    )
    fun hasContent(shelf: BrowseShelf): Boolean =
        shelf.albums.isNotEmpty() || shelf.videos.isNotEmpty()

    fun shouldShowSkeleton(state: BrowseUiState): Boolean =
        !state.isRestoringCache && state.isLoading && state.shelves.isEmpty()

    /** Never replace a usable saved feed with an empty or malformed refresh response. */
    fun select(fresh: List<BrowseShelf>, cached: List<BrowseShelf>): List<BrowseShelf> {
        val usableFresh = fresh.map(::sanitize).filter(::hasContent)
        return usableFresh.ifEmpty { cached.map(::sanitize).filter(::hasContent) }
    }
}

@HiltViewModel
class BrowseViewModel @Inject constructor(
    private val repo: MusicRepository,
    @ApplicationContext context: Context,
    moshi: Moshi,
    private val mutPrefs: AccountPreferences,
) : ViewModel() {
    private val _state = MutableStateFlow(BrowseUiState(isRestoringCache = true))
    val state: StateFlow<BrowseUiState> = _state
    private val prefs = AppDiskCache.get(context).content("browse_cache")
    private val shelfAdapter = moshi.adapter<List<BrowseShelf>>(
        Types.newParameterizedType(List::class.java, BrowseShelf::class.java),
    )
    private var loadJob: kotlinx.coroutines.Job? = null
    private var loadedKey = cacheKey(mutPrefs.getMUT())

    init {
        // Restore this account's last successful shelves before refreshing. Read/parse away from
        // the UI thread, but sequence the network call after the cache snapshot to avoid a race.
        loadJob = viewModelScope.launch {
            val key = cacheKey(mutPrefs.getMUT())
            val cached = withContext(Dispatchers.IO) {
                runCatching { prefs.getString(key)?.let(shelfAdapter::fromJson).orEmpty() }
                    .getOrDefault(emptyList())
            }.map(BrowseFeedPolicy::sanitize).filter(BrowseFeedPolicy::hasContent)
            _state.value = BrowseUiState(isLoading = true, shelves = cached, isRestoringCache = false)
            fetch(key, cached)
        }
    }

    fun load(force: Boolean = false) {
        if (!force && _state.value.isLoading) return
        loadJob?.cancel()
        val key = cacheKey(mutPrefs.getMUT())
        val cached = if (loadedKey == key) _state.value.shelves.filter(BrowseFeedPolicy::hasContent) else emptyList()
        loadedKey = key
        _state.value = BrowseUiState(isLoading = true, shelves = cached)
        loadJob = viewModelScope.launch {
            fetch(key, cached)
        }
    }

    private suspend fun fetch(key: String, cached: List<BrowseShelf>) {
        val result = repo.getBrowse()
        kotlinx.coroutines.currentCoroutineContext().ensureActive()
        if (key != cacheKey(mutPrefs.getMUT())) return
        result
            .onSuccess { resp ->
                android.util.Log.d("QQBrowse", "resp.sections titles=${resp.sections.map { "${it.title}(a=${it.albums.size},v=${it.videos.size})" }}")
                // DTO → BrowseShelf mapping allocates heavily; move off Main so the
                // shelf reveal on tab-switch never stalls on object construction.
                val fresh = withContext(kotlinx.coroutines.Dispatchers.Default) {
                    resp.sections.map { s ->
                        BrowseShelf(s.title, s.albums.map(repo::albumFromDto), s.videos.map(repo::songFromDto), s.roomId, s.style)
                    }.map { s ->
                        val sanitized = BrowseFeedPolicy.sanitize(s)
                        android.util.Log.d("QQBrowse", "shelf ${s.title}: albums=${s.albums.size}→${sanitized.albums.size}, videos=${s.videos.size}→${sanitized.videos.size}")
                        sanitized
                    }.filter(BrowseFeedPolicy::hasContent)
                }
                android.util.Log.d("QQBrowse", "fresh titles=${fresh.map { "${it.title}(a=${it.albums.size},v=${it.videos.size})" }}")
                val visible = BrowseFeedPolicy.select(fresh, cached)
                _state.value = BrowseUiState(isLoading = false, shelves = visible)
                if (fresh.isNotEmpty()) {
                    withContext(Dispatchers.IO) {
                        runCatching { prefs.putString(key, shelfAdapter.toJson(fresh)) }
                    }
                }
            }
            .onFailure { failure ->
                _state.value = if (cached.isNotEmpty()) {
                    BrowseUiState(isLoading = false, shelves = cached)
                } else {
                    BrowseUiState(isLoading = false, error = failure.message)
                }
            }
    }

    /** Store a one-way account fingerprint in the key; never persist the Music User Token itself. */
    private fun cacheKey(mut: String): String {
        val account = if (mut.isBlank()) "guest" else MessageDigest.getInstance("SHA-256")
            .digest(mut.toByteArray(Charsets.UTF_8))
            .joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }
        return "shelves_audio_v75_$account"
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun BrowseScreen(
    playerVm: PlayerViewModel,
    /** Recommendations now live at the top of Browse; null keeps the plain browse feed. */
    homeVm: com.qqmusictv.ui.viewmodel.HomeViewModel? = null,
    restoreTopAfterLogin: Boolean = false,
    onPostLoginTopRestored: () -> Unit = {},
    onAlbumClick: (String) -> Unit = {},
    onPlaylistClick: (id: String, name: String, artworkUrl: String) -> Unit = { _, _, _ -> },
    onGenreClick: (id: String, name: String) -> Unit = { _, _ -> },
    /** A curator/radio-show card (id prefixed ac-/c-/mr-) opens its category page. */
    onCuratorClick: (id: String) -> Unit = {},
    /** "Find Your Mood" cards are already prefixed (ac-/c-/mr-) for CategoryScreen. */
    onCategoryClick: (String) -> Unit = {},
    /** Opens a shelf's full editorial room (the trailing "更多" card). */
    onSeeAll: (roomId: String) -> Unit = {},
    modifier: Modifier = Modifier,
    onReturnToTab: (() -> Unit)? = null,
    tabBarFocused: Boolean = false,
    vm: BrowseViewModel = hiltViewModel(),
) {
    val state by vm.state.collectAsState()
    val homeState = homeVm?.state?.collectAsStateWithLifecycle()?.value
    val sections = homeState?.sections.orEmpty()
    val lowPower by remember(playerVm) {
        playerVm.state.map { it.lowPowerMode }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(playerVm.state.value.lowPowerMode)
    val listState = rememberTabAwareListState(tabBarFocused)

    FadeThrough(state, modifier = modifier.fillMaxSize(), contentKey = { when {
        it.isRestoringCache -> "content"
        it.isLoading && it.shelves.isEmpty() && sections.isEmpty() -> "loading"
        it.error != null && it.shelves.isEmpty() && sections.isEmpty() -> "error"
        it.shelves.isEmpty() && sections.isEmpty() -> "empty"
        else -> "content"
    } }) { state ->
        if (state.isRestoringCache) {
            Box(Modifier.fillMaxSize())
            return@FadeThrough
        }

        if (BrowseFeedPolicy.shouldShowSkeleton(state) && sections.isEmpty()) {
            Box(Modifier.fillMaxSize()) { com.qqmusictv.ui.components.ShelfSkeleton(topPadding = 100.dp) }
            return@FadeThrough
        }

        if (state.error != null && state.shelves.isEmpty() && sections.isEmpty()) {
            Box(Modifier.fillMaxSize(), Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(tr(R.string.msg_021), color = Color(0xFFFF453A), fontSize = 16.sp)
                    Text(state.error ?: "", color = com.qqmusictv.ui.theme.AppPalette.adaptive(Color(0xFF8E8E93), Color(0xFFA3A3AA)), fontSize = 12.sp)
                    Spacer(Modifier.height(16.dp))
                    Surface(onClick = { vm.load() }, colors = ClickableSurfaceDefaults.colors(containerColor = Color(0xFF31C27C))) {
                        Text(tr(R.string.msg_138), color = Color.White, modifier = Modifier.padding(horizontal = 24.dp, vertical = 10.dp))
                    }
                }
            }
            return@FadeThrough
        }

        if (state.shelves.isEmpty() && sections.isEmpty()) {
            Box(Modifier.fillMaxSize(), Alignment.Center) {
                Text(tr(R.string.msg_092), color = com.qqmusictv.ui.theme.AppPalette.adaptive(Color(0xFF8E8E93), Color(0xFFA3A3AA)), fontSize = 14.sp)
            }
            return@FadeThrough
        }

        RestorePostLoginHomeTop(listState, restoreTopAfterLogin, onPostLoginTopRestored)
        val filteredSections = sections.filter { !it.title.contains("推荐") }
        val orderedShelves = run {
            val personalizedTitles = setOf("猜你喜欢", "每日30首")
            val (_, rest) = state.shelves.partition { it.title in personalizedTitles }
            val (charts, rest2) = rest.partition { it.title.contains("榜") }
            val (picks, others) = rest2.partition { it.title.contains("推荐") }
            charts + others + picks
        }
        val personalizedShelves = state.shelves.filter { it.title in setOf("猜你喜欢", "每日30首") }
        android.util.Log.d("QQBrowse", "orderedShelves=${orderedShelves.map { "${it.title}(a=${it.albums.size},v=${it.videos.size})" }}")

        // 统一有序列表：personalized → home sections → ordered browse shelves
        // 用 sealed class 统一处理 requester 分配，确保每行都有边界信息
        val allShelfCount = personalizedShelves.size + filteredSections.size + orderedShelves.size
        // 为每个 shelf 预先创建 first/last requester —— 用 2D 数组避免 remember 在 LazyColumn item scope 里的 key 冲突
        val shelfFirstReqs = remember(allShelfCount) { Array(allShelfCount) { FocusRequester() } }
        val shelfLastReqs  = remember(allShelfCount) { Array(allShelfCount) { FocusRequester() } }
        fun boundaryFor(shelfIndex: Int) = ShelfBoundary(
            firstReq = shelfFirstReqs[shelfIndex],
            lastReq  = shelfLastReqs[shelfIndex],
            prevLastReq = shelfIndex.takeIf { it > 0 }?.let { shelfLastReqs[it - 1] },
            nextFirstReq = shelfIndex.takeIf { it + 1 < allShelfCount }?.let { shelfFirstReqs[it + 1] },
        )
        // 当前 shelf 在全局的 index（从 0 开始）
        var globalShelfIdx = 0

        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(top = 100.dp, bottom = 102.dp),
            verticalArrangement = Arrangement.spacedBy(28.dp),
        ) {
            // 1. 个性化推荐（猜你喜欢、每日30首）最前
            itemsIndexed(personalizedShelves, key = { _, item -> "personal:${item.title}" }) { index, shelf ->
                val boundary = boundaryFor(globalShelfIdx++)
                val isTop = boundary.prevLastReq == null
                Box(Modifier.returnToTabOnUp(if (isTop) onReturnToTab else null)) {
                    BrowseVideoRow(com.qqmusictv.i18n.AppLanguage.heading(shelf.title), shelf.videos, playerVm, boundary)
                }
            }
            // 2. Home 推荐（华语流行 / 欧美热歌）
            itemsIndexed(filteredSections, key = { _, section -> "home:${section.title}" }) { _, section ->
                val boundary = boundaryFor(globalShelfIdx++)
                val isTop = boundary.prevLastReq == null
                Box(Modifier.returnToTabOnUp(if (isTop) onReturnToTab else null)) {
                    HomeSectionRow(
                        section = section,
                        playerVm = playerVm,
                        onAlbumClick = onAlbumClick,
                        onPlaylistClick = onPlaylistClick,
                        onCategoryClick = onCategoryClick,
                        motionEnabled = !lowPower,
                        boundary = boundary,
                    )
                }
            }
            // 3. Browse shelves（排行榜、流派、推荐歌单）
            itemsIndexed(orderedShelves, key = { _, item -> "browse:${item.title}" }) { _, shelf ->
                val boundary = boundaryFor(globalShelfIdx++)
                val isTop = boundary.prevLastReq == null
                Box(Modifier.returnToTabOnUp(if (isTop) onReturnToTab else null)) {
                    when {
                        shelf.style == "spotlight" && shelf.albums.isNotEmpty() ->
                            SpotlightRow(com.qqmusictv.i18n.AppLanguage.heading(shelf.title), shelf.albums, onAlbumClick, onPlaylistClick, onCuratorClick, playerVm, boundary)
                        shelf.videos.isNotEmpty() -> BrowseVideoRow(com.qqmusictv.i18n.AppLanguage.heading(shelf.title), shelf.videos, playerVm, boundary)
                        else -> BrowseRow(com.qqmusictv.i18n.AppLanguage.heading(shelf.title), shelf.albums, onAlbumClick, onPlaylistClick, playerVm,
                            shelf.roomId, onSeeAll, onCuratorClick, boundary)
                    }
                }
            }
        }
    }
}

/** The "新内容" spotlight row: big landscape editorial cards with tagline + title over the wide art. */
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun SpotlightRow(
    title: String,
    albums: List<com.qqmusictv.data.model.Album>,
    onAlbumClick: (String) -> Unit,
    onPlaylistClick: (id: String, name: String, artworkUrl: String) -> Unit,
    onCuratorClick: (id: String) -> Unit,
    playerVm: PlayerViewModel?,
    boundary: ShelfBoundary,
) {
    Column(Modifier.fillMaxWidth()) {
        Text(title, fontSize = 22.sp, fontWeight = FontWeight.Bold, color = com.qqmusictv.ui.theme.AppPalette.primary,
            modifier = Modifier.padding(start = pageHorizontalInset, end = pageHorizontalInset, bottom = 14.dp))
        LazyRow(contentPadding = PaddingValues(horizontal = pageHorizontalInset, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            itemsIndexed(albums, key = { _, album -> album.id }, contentType = { _, _ -> "spotlight" }) { idx, album ->
                val isFirst = idx == 0
                val isLast = idx == albums.lastIndex
                val isPlaylist = album.id.startsWith("pl.") || album.id.startsWith("p.")
                val isStation = album.id.startsWith("ra.")
                val isCurator = album.id.startsWith("ac-") || album.id.startsWith("c-") || album.id.startsWith("mr-")
                val isSong = album.type == "songs"
                val borderModifier = if (isFirst || isLast) Modifier
                    .then(if (isFirst) Modifier.focusRequester(boundary.firstReq) else Modifier)
                    .then(if (isLast) Modifier.focusRequester(boundary.lastReq) else Modifier)
                    .focusProperties {
                        if (isFirst) boundary.prevLastReq?.let { up = it }
                        if (isLast) boundary.nextFirstReq?.let { down = it }
                    } else Modifier
                com.qqmusictv.ui.components.SpotlightHeroCard(
                    album = album, width = 360, modifier = borderModifier,
                    onClick = {
                        when {
                            isCurator -> onCuratorClick(album.id)
                            isStation -> playerVm?.playStation(album.id, album.artworkUrl(600), album.title)
                            isPlaylist -> onPlaylistClick(album.id, album.title, album.artworkUrl(500) ?: "")
                            isSong -> playerVm?.playSong(album)
                            else -> onAlbumClick(album.id)
                        }
                    }
                )
            }
        }
    }
}

/** Music-video shelf: wide 16:9 thumbnails; tapping plays the shelf into the fullscreen player. */
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun BrowseVideoRow(title: String, videos: List<com.qqmusictv.data.model.Song>, playerVm: PlayerViewModel, boundary: ShelfBoundary) {
    Column(Modifier.fillMaxWidth()) {
        Text(title, fontSize = 22.sp, fontWeight = FontWeight.Bold, color = com.qqmusictv.ui.theme.AppPalette.primary,
            modifier = Modifier.padding(start = pageHorizontalInset, end = pageHorizontalInset, bottom = 14.dp))
        LazyRow(contentPadding = PaddingValues(horizontal = pageHorizontalInset, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            val returnKeys = com.qqmusictv.ui.navigation.occurrenceKeys(videos.map { it.id })
            items(count = videos.size, key = { idx: Int -> returnKeys[idx] }) { idx: Int ->
                val v = videos[idx]
                val isFirst = idx == 0
                val isLast = idx == videos.lastIndex
                val edgeModifier = if (isFirst || isLast) Modifier
                    .then(if (isFirst) Modifier.focusRequester(boundary.firstReq) else Modifier)
                    .then(if (isLast) Modifier.focusRequester(boundary.lastReq) else Modifier)
                    .focusProperties {
                        if (isFirst) boundary.prevLastReq?.let { up = it }
                        if (isLast) boundary.nextFirstReq?.let { down = it }
                    } else Modifier
                Surface(
                    onClick = { playerVm.playAlbum(videos, idx) },
                    modifier = edgeModifier,
                    shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(10.dp)),
                    scale = ClickableSurfaceDefaults.scale(focusedScale = 1.06f),
                    colors = ClickableSurfaceDefaults.colors(containerColor = Color.Transparent, focusedContainerColor = Color.Transparent),
                ) {
                    Column(Modifier.width(230.dp)) {
                        Box(Modifier.width(230.dp).height(129.dp).focusedArtworkBorder(RoundedCornerShape(10.dp)).clip(RoundedCornerShape(10.dp)).background(com.qqmusictv.ui.theme.AppPalette.adaptive(Color(0xFFF5F5F7), Color(0xFF222225)))) {
                            if (v.artworkUrl != null)
                                AsyncImage(model = v.artworkUrl(480), contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                            if (v.isMusicVideo) {
                                Box(Modifier.align(Alignment.TopStart).padding(6.dp).clip(RoundedCornerShape(4.dp)).background(Color(0xFF31C27C)).padding(horizontal = 5.dp, vertical = 1.dp)) {
                                    Text("MV", fontSize = 9.sp, color = Color.White, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                        Spacer(Modifier.height(6.dp))
                        Text(v.title, fontSize = 12.5.sp, color = com.qqmusictv.ui.theme.AppPalette.adaptive(Color(0xFF1D1D1F), Color(0xFFF5F5F7)), maxLines = 1, fontWeight = FontWeight.Bold)
                        Text(v.artistName, fontSize = 10.5.sp, color = com.qqmusictv.ui.theme.AppPalette.adaptive(Color(0xFF6E6E73), Color(0xFFB1B1B8)), maxLines = 1)
                    }
                }
            }
        }
    }
}

@Composable
private fun BrowseRow(
    title: String,
    albums: List<com.qqmusictv.data.model.Album>,
    onAlbumClick: (String) -> Unit,
    onPlaylistClick: (id: String, name: String, artworkUrl: String) -> Unit,
    playerVm: PlayerViewModel? = null,
    roomId: String? = null,
    onSeeAll: (String) -> Unit = {},
    onCuratorClick: (id: String) -> Unit = {},
    boundary: ShelfBoundary,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text       = title,
            fontSize   = 22.sp,
            fontWeight = FontWeight.Bold,             color      = com.qqmusictv.ui.theme.AppPalette.primary,
            modifier   = Modifier.padding(start = pageHorizontalInset, end = pageHorizontalInset, bottom = 14.dp),
        )
        LazyRow(
            contentPadding        = PaddingValues(horizontal = pageHorizontalInset, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            val total = albums.size + if (roomId != null) 1 else 0
            itemsIndexed(albums, key = { _, album -> album.id }) { idx, album ->
                val isFirst = idx == 0
                val isLast = idx + 1 == total && roomId == null  // last AlbumCard when no SeeAll
                val isPlaylist = album.id.startsWith("pl.") || album.id.startsWith("p.")
                val isStation = album.id.startsWith("ra.")
                val isCurator = album.id.startsWith("ac-") || album.id.startsWith("c-") || album.id.startsWith("mr-")
                val isSong = album.type == "songs"
                val edgeModifier = if (isFirst || isLast) Modifier
                    .then(if (isFirst) Modifier.focusRequester(boundary.firstReq) else Modifier)
                    .then(if (isLast) Modifier.focusRequester(boundary.lastReq) else Modifier)
                    .focusProperties {
                        if (isFirst) boundary.prevLastReq?.let { up = it }
                        if (isLast) boundary.nextFirstReq?.let { down = it }
                    } else Modifier
                AlbumCard(album = album, size = 130, modifier = edgeModifier, onClick = {
                    when {
                        isCurator -> onCuratorClick(album.id)
                        isStation -> playerVm?.playStation(album.id, album.artworkUrl(600), album.title)
                        isPlaylist -> onPlaylistClick(album.id, album.title, album.artworkUrl(500) ?: "")
                        isSong -> playerVm?.playSong(album)
                        else -> onAlbumClick(album.id)
                    }
                })
            }
            // "更多" — opens the shelf's full editorial room (e.g. Daily Top 100 → all 100 country
            // lists). Only shown when the service actually gave this shelf a room.
            if (roomId != null) {
                item(key = "more-$roomId") {
                    SeeAllCard(
                        size = 130,
                        modifier = Modifier.focusRequester(boundary.lastReq).focusProperties {
                            boundary.nextFirstReq?.let { down = it }
                        }
                    ) { onSeeAll(roomId) }
                }
            }
        }
    }
}

/** The trailing "更多 →" card at the end of a shelf: a chevron over a subtle tile. */
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun SeeAllCard(size: Int, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Column(modifier = Modifier.width(size.dp)) {
        com.qqmusictv.ui.components.TouchCard(
            onClick = onClick,
            modifier = Modifier.fillMaxWidth().aspectRatio(1f),
            scale = androidx.tv.material3.CardDefaults.scale(focusedScale = 1.088f),
            glow = androidx.tv.material3.CardDefaults.glow(
                glow = androidx.tv.material3.Glow.None, focusedGlow = androidx.tv.material3.Glow.None,
                pressedGlow = androidx.tv.material3.Glow.None),
            border = androidx.tv.material3.CardDefaults.border(
                border = androidx.tv.material3.Border.None, focusedBorder = androidx.tv.material3.Border.None,
                pressedBorder = androidx.tv.material3.Border.None),
            colors = androidx.tv.material3.CardDefaults.colors(
                containerColor = com.qqmusictv.ui.theme.AppPalette.adaptive(Color(0xFFF5F5F7), Color(0xFF222225)), focusedContainerColor = com.qqmusictv.ui.theme.AppPalette.adaptive(Color(0xFFE8E8ED), Color(0xFF38383D))),
            shape = androidx.tv.material3.CardDefaults.shape(
                androidx.compose.foundation.shape.RoundedCornerShape(12.dp)),
        ) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                com.qqmusictv.ui.components.Icon(
                    com.qqmusictv.ui.components.Glyph.NEXT, size = 26.dp, color = com.qqmusictv.ui.theme.AppPalette.primary)
            }
        }
        Text(tr(R.string.msg_139), fontSize = 12.5.sp, fontWeight = FontWeight.Bold, color = com.qqmusictv.ui.theme.AppPalette.adaptive(Color(0xFF1D1D1F), Color(0xFFF5F5F7)),
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp))
    }
}
