package com.reciperepository.app.ui.sync

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import kotlin.math.min

/**
 * A crisp QR code drawn with zxing's pure-Java encoder (core is small,
 * maintained, and Android-safe; it only needs to encode here). Always black
 * modules on white for reliable scanning in both themes.
 */
@Composable
fun KeyQrCode(
    payload: String,
    description: String,
    modifier: Modifier = Modifier,
) {
    val matrix = remember(payload) {
        runCatching {
            QRCodeWriter().encode(
                payload,
                BarcodeFormat.QR_CODE,
                0,
                0,
                mapOf(
                    EncodeHintType.MARGIN to 1,
                    EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M,
                    EncodeHintType.CHARACTER_SET to "UTF-8",
                ),
            )
        }.getOrNull()
    }
    Canvas(
        modifier = modifier
            .background(Color.White)
            .testTag("key-qr")
            .semantics { contentDescription = description },
    ) {
        drawRect(Color.White, size = size)
        if (matrix == null) return@Canvas
        val side = min(size.width, size.height)
        val cell = side / matrix.width
        val left = (size.width - side) / 2f
        val top = (size.height - side) / 2f
        for (y in 0 until matrix.height) {
            for (x in 0 until matrix.width) {
                if (matrix[x, y]) {
                    drawRect(
                        color = Color.Black,
                        topLeft = Offset(left + x * cell, top + y * cell),
                        size = Size(cell + 0.5f, cell + 0.5f),
                    )
                }
            }
        }
    }
}
