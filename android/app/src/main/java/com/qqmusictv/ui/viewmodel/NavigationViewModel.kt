package com.qqmusictv.ui.viewmodel

import androidx.lifecycle.ViewModel
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject

@HiltViewModel
class NavigationViewModel @Inject constructor() : ViewModel() {
    private val _goToNowPlaying = MutableStateFlow(false)
    val goToNowPlaying: StateFlow<Boolean> = _goToNowPlaying

    // Toggles queue/lyrics panel in NowPlaying screen
    private val _toggleQueue = MutableStateFlow(0)
    val toggleQueue: StateFlow<Int> = _toggleQueue

    private val _playerChromeVisible = MutableStateFlow(true)
    val playerChromeVisible: StateFlow<Boolean> = _playerChromeVisible
    // True while the capsule owns the cursor; the player chrome must not auto-hide then,
    // or the bar would turn non-focusable and drop the cursor into the content.
    private val _tabsFocused = MutableStateFlow(false)
    val tabsFocused: StateFlow<Boolean> = _tabsFocused
    fun setTabsFocused(focused: Boolean) { _tabsFocused.value = focused }
    private val _playerInteraction = MutableStateFlow(0L)
    val playerInteraction: StateFlow<Long> = _playerInteraction
    var fullScreenLyricsHasSplitOrigin: Boolean = false
    private val wakeKeys = com.qqmusictv.ui.navigation.PlayerWakeKeyGate()
    fun consumePlayerWakeKey(event: android.view.KeyEvent): Boolean =
        wakeKeys.consume(event, isOnNowPlaying, !_playerChromeVisible.value, fullScreenLyricsHasSplitOrigin, ::wakePlayerControls)
    fun wakePlayerControls() { _playerChromeVisible.value = true; notePlayerInteraction() }
    fun closeQueuePanel() { if (_toggleQueue.value % 2 != 0) _toggleQueue.value++ }
    fun setPlayerChromeVisible(visible: Boolean) { _playerChromeVisible.value = visible }
    fun notePlayerInteraction() { _playerInteraction.value = android.os.SystemClock.elapsedRealtimeNanos() }

    // MainActivity sets this so Menu key knows current screen
    var isOnNowPlaying: Boolean = false

    // === Bolt-style UP backstop (MainActivity.dispatchKeyEvent) ===
    // 光标是否停在内容页第一行（由 returnToTabOnUp 上报）。只在 true 时 Activity 才兜底 UP，
    // 其余位置一律放行，逐行上下由 Compose/系统处理。
    @Volatile var firstRowFocused: Boolean = false
    // 当前是否处在内容页签（非播放页）；AppShell 维护。
    @Volatile var onContentTab: Boolean = false
    // AppShell 注册：把焦点送回顶部胶囊。
    @Volatile var requestTopCapsuleFocus: (() -> Unit)? = null

    fun navigateToNowPlaying() { _goToNowPlaying.value = true }
    fun consumeNowPlayingNavigation() { _goToNowPlaying.value = false }
    fun toggleQueuePanel() { _toggleQueue.value++ }
}
