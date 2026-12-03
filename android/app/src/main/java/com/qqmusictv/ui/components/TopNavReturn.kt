package com.qqmusictv.ui.components

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.onPreviewKeyEvent

/** Reports whether the cursor sits on a page's first interactive row. The Activity reads this
 *  through NavigationViewModel and backs an UP that the TV firmware never hands to Compose. */
val LocalFirstRowFocus = androidx.compose.runtime.compositionLocalOf<((Boolean) -> Unit)?> { null }

/** Only attach to the first content row (or fixed header), never the whole list.
 * Bypass spatial search between the scrolling content group and overlay tabs.
 * Descendant controls and lazy rows cannot consume Up before this boundary.
 */
@androidx.compose.runtime.Composable
fun Modifier.returnToTabOnUp(onReturn: (() -> Unit)?): Modifier {
    if (onReturn == null) return this
    val report = LocalFirstRowFocus.current
    // 滚出屏幕 / 页面被卸载时必须回落 false，否则 Activity 会以为光标还在第一行，
    // 把列表中间的 UP 也截走 —— 就是之前「往上直接到顶」的那类问题。
    androidx.compose.runtime.DisposableEffect(report) {
        onDispose { report?.invoke(false) }
    }
    return this
        .onFocusChanged { report?.invoke(it.hasFocus) }
        .onPreviewKeyEvent { event ->
            if (event.key != Key.DirectionUp) false
            else {
                if (event.type == KeyEventType.KeyDown) onReturn()
                true
            }
        }
}

/** Restore the content padding after focus has actually reached the tab bar.
 * Clearing content focus first avoids fighting the list's bring-into-view scroll.
 */
@Composable
fun rememberTabAwareListState(tabBarFocused: Boolean): LazyListState {
    val state = rememberLazyListState()
    val returning = com.qqmusictv.ui.navigation.LocalNavigationReturn.current?.restoring == true
    LaunchedEffect(tabBarFocused, returning) {
        if (tabBarFocused && !returning) state.animateScrollToItem(0)
    }
    return state
}

@Composable
fun rememberTabAwareGridState(tabBarFocused: Boolean): LazyGridState {
    val state = rememberLazyGridState()
    val returning = com.qqmusictv.ui.navigation.LocalNavigationReturn.current?.restoring == true
    LaunchedEffect(tabBarFocused, returning) {
        if (tabBarFocused && !returning) state.animateScrollToItem(0)
    }
    return state
}


/** First interactive shelf, independent of preceding decorative headers or empty sections. */
internal class FirstTabReturnItem(private val onReturn: (() -> Unit)?) {
    private var claimed = false
    fun claim(): (() -> Unit)? = if (claimed) null else onReturn.also { claimed = true }
}

internal fun androidx.compose.foundation.lazy.LazyListScope.tabReturnItem(
    onReturn: (() -> Unit)?, content: @Composable () -> Unit,
) {
    item { androidx.compose.foundation.layout.Box(Modifier.returnToTabOnUp(onReturn)) { content() } }
}
