package com.qqmusictv.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.qqmusictv.data.fonts.FontDownloadState

/**
 * Lyrics render immediately.  If the custom CJK bundle hasn't finished downloading yet,
 * lyrics still show using the system-font fallback provided upstream by ProvideTvFontWeights.
 * No progress indicator — the user doesn't need to know.
 */
@Composable
internal fun FontGatedLyrics(state: FontDownloadState, modifier: Modifier = Modifier, fontScale: Float = 1f, content: @Composable () -> Unit) {
    Box(modifier.fillMaxSize()) {
        content()
    }
}
