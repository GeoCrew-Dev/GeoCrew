package org.geocrew.android

import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter

/** [text] as a QR code, one pixel a module, black on white (ADR 0024). */
fun qrBitmap(text: String): Bitmap {
    val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, mapOf(EncodeHintType.MARGIN to 2, EncodeHintType.CHARACTER_SET to "UTF-8"))
    val pixels = IntArray(matrix.width * matrix.height) { i -> if (matrix.get(i % matrix.width, i / matrix.width)) 0xFF000000.toInt() else 0xFFFFFFFF.toInt() }
    return Bitmap.createBitmap(pixels, matrix.width, matrix.height, Bitmap.Config.ARGB_8888)
}

/** A QR code of [text] on a white card, sharp at any size. */
@Composable
fun QrCode(text: String, size: Dp = 220.dp, modifier: Modifier = Modifier) {
    val bitmap = remember(text) { qrBitmap(text).asImageBitmap() }
    Image(
        bitmap, null,
        filterQuality = FilterQuality.None,
        modifier = modifier.size(size).clip(RoundedCornerShape(12.dp)).background(Color.White).padding(4.dp),
    )
}

/** The invite QR code's link (protocol v1 3.4): the server, the invite code and the key members pin. */
fun inviteLink(server: String, code: String, pin: String?): String =
    "geocrew://join?server=${Uri.encode(server)}&code=${Uri.encode(code)}" + (pin?.let { "&pin=${Uri.encode(it)}" } ?: "")
