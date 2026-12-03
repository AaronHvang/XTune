package com.qqmusictv.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.qqmusictv.i18n.tr
import com.qqmusictv.ui.theme.AppPalette
import com.qqmusictv.util.QrCode

/** 简单 QR 弹窗：显示下载 zip 的二维码 + URL。 */
@Composable
internal fun DebugLogsQrDialog(url: String, onDismiss: () -> Unit) {
    val english = com.qqmusictv.i18n.AppLanguage.code == "en"
    fun tx(zh: String, en: String) = if (english) en else zh
    val qrMatrix = remember(url) { QrCode.encode(url) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(dismissOnBackPress = true, dismissOnClickOutside = false)
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 40.dp)
                .background(
                    AppPalette.adaptive(Color(0xFFFFFFFF), Color(0xFF1C1C1E)),
                    RoundedCornerShape(24.dp)
                )
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(vertical = 36.dp, horizontal = 32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(20.dp)
            ) {
                Text(
                    tx("诊断日志", "Diagnostic logs"),
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Bold,
                    color = AppPalette.adaptive(Color(0xFF1D1D1F), Color(0xFFF5F5F7))
                )

                if (qrMatrix != null) {
                    QrCanvas(qrMatrix, Modifier.size(240.dp))
                } else {
                    Box(
                        Modifier
                            .size(240.dp)
                            .background(Color(0xFFEEEEEE), RoundedCornerShape(8.dp)),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            tx("URL 太长，无法生成二维码", "URL too long for QR"),
                            fontSize = 13.sp,
                            color = Color(0xFF888888)
                        )
                    }
                }

                Text(
                    tx("手机扫码下载 zip 日志文件", "Scan with phone to download zip logs"),
                    fontSize = 14.sp,
                    color = AppPalette.adaptive(Color(0xFF6E6E73), Color(0xFFB1B1B8))
                )

                Text(
                    url,
                    fontSize = 13.sp,
                    fontFamily = FontFamily.Monospace,
                    textAlign = TextAlign.Center,
                    color = AppPalette.adaptive(Color(0xFF1D1D1F), Color(0xFFF5F5F7)),
                    modifier = Modifier.fillMaxWidth()
                )

                Text(
                    tx("请确保手机和电视在同一局域网",
                        "Make sure phone and TV are on the same Wi-Fi"),
                    fontSize = 12.sp,
                    color = AppPalette.adaptive(Color(0xFF8E8E93), Color(0xFFA3A3AA))
                )

                androidx.compose.material3.TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.padding(top = 8.dp)
                ) {
                    Text(tx("关闭", "Close"), fontSize = 16.sp)
                }
            }
        }
    }
}

/** 在 Canvas 上画 QR 码。module 是深色，背景白色，带 1 module 的 quiet zone。 */
@Composable
private fun QrCanvas(matrix: Array<BooleanArray>, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier.background(Color.White, RoundedCornerShape(8.dp))) {
        val n = matrix.size
        val totalCells = n + 2 // 加 quiet zone
        val cellPx = this.size.width / totalCells
        val offset = cellPx

        for (r in 0 until n) {
            for (c in 0 until n) {
                if (matrix[r][c]) {
                    drawRect(
                        color = Color.Black,
                        topLeft = Offset(offset + c * cellPx, offset + r * cellPx),
                        size = Size(cellPx, cellPx)
                    )
                }
            }
        }
    }
}
