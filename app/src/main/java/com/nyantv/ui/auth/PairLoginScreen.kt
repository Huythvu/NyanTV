package com.nyantv.ui.auth

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import com.nyantv.data.PairSession
import com.nyantv.data.PairingClient
import com.nyantv.data.PollResult
import com.nyantv.ui.utils.focusBorder
import com.nyantv.viewmodel.AppViewModel
import kotlinx.coroutines.delay

private fun qrBitmap(text: String, size: Int = 512): ImageBitmap {
    val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size)
    val w = matrix.width
    val h = matrix.height
    val pixels = IntArray(w * h)
    for (y in 0 until h) {
        val off = y * w
        for (x in 0 until w) {
            pixels[off + x] = if (matrix[x, y]) android.graphics.Color.BLACK else android.graphics.Color.WHITE
        }
    }
    return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        .apply { setPixels(pixels, 0, w, 0, 0, w, h) }
        .asImageBitmap()
}

/**
 * Device-pairing login: shows a QR/code, the user signs in on their phone/PC (a real browser,
 * on the provider’s website), and the TV polls the relay until the token arrives.
 */
@Composable
fun PairLoginScreen(
    vm: AppViewModel,
    onBack: () -> Unit,
    onSuccess: () -> Unit,
    provider: String = "anilist",
) {
    val serviceName = if (provider == "mal") "MyAnimeList" else "AniList"
    val client  = remember { PairingClient() }
    var session by remember { mutableStateOf<PairSession?>(null) }
    var status  by remember { mutableStateOf("Requesting a code…") }
    var error   by remember { mutableStateOf<String?>(null) }
    var attempt by remember { mutableIntStateOf(0) }

    BackHandler { onBack() }

    LaunchedEffect(attempt, provider) {
        error = null
        session = null
        status = "Requesting a code…"
        if (client.origin == null) {
            error = "Phone sign-in is unavailable in this build. Existing accounts stay connected."
            return@LaunchedEffect
        }
        try {
            val current = client.newSession(provider) ?: kotlin.error("Invalid session")
            session = current
            try {
                status = "Waiting for your phone…"
                val deadline = android.os.SystemClock.elapsedRealtime() + 600_000L
                var failures = 0
                while (android.os.SystemClock.elapsedRealtime() < deadline) {
                    delay(3000)
                    val result = try {
                        client.poll(current).also { failures = 0 }
                    } catch (e: java.io.IOException) {
                        if (++failures >= 3) throw e
                        continue
                    }
                    when (result) {
                        PollResult.Pending -> continue
                        PollResult.Expired -> break
                        PollResult.Failed -> {
                            error = "Authorization was cancelled or failed. Request a new code."
                            return@LaunchedEffect
                        }
                        is PollResult.Done -> {
                            status = "Connecting your account…"
                            if (vm.finishPairing(provider, result.tokens)) onSuccess()
                            else error = "Couldn’t confirm your $serviceName account. Try again."
                            return@LaunchedEffect
                        }
                    }
                }
                error = "This code expired. Request a new code."
            } finally {
                client.cancel(current)
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            error = "Can’t connect to phone pairing right now. Try again later."
        }
    }

    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
            modifier = Modifier
                // Scrollable + top-aligned so the QR, captions and the Cancel button are never
                // clipped on shorter resolutions (vertical-centering used to cut off the bottom,
                // making the Cancel label invisible while the button still worked).
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(18.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(9.dp),
        ) {
            Text(
                "Sign in with $serviceName",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onBackground,
            )
            Text(
                if (error == null) "Scan with your phone, then enter the six digits below."
                else "Phone pairing",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f),
                textAlign = TextAlign.Center,
                modifier = Modifier.widthIn(max = 480.dp),
            )

            val s = session
            when {
                error != null -> {
                    Text(error!!, color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center)
                    if (client.origin != null) Button(onClick = { attempt++ }, modifier = Modifier.focusBorder(RoundedCornerShape(50))) {
                        Text("Retry")
                    }
                }
                s == null -> {
                    CircularProgressIndicator()
                    Text(status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f))
                }
                else -> {
                    val qr = remember(s.verifyUrl) { qrBitmap(s.verifyUrl) }
                    Image(
                        bitmap = qr,
                        contentDescription = "Pairing QR code",
                        modifier = Modifier
                            .size(194.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color.White)
                            .padding(12.dp),
                    )
                    Text(client.origin.orEmpty(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary, textAlign = TextAlign.Center)
                    Text(
                        s.pin,
                        style = MaterialTheme.typography.headlineMedium.copy(letterSpacing = 5.sp),
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onBackground,
                    )
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        Text(status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f))
                    }
                }
            }

            OutlinedButton(
                onClick  = onBack,
                modifier = Modifier.focusBorder(RoundedCornerShape(50)),
                colors   = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.onBackground),
            ) {
                Text("Cancel", color = MaterialTheme.colorScheme.onBackground)
            }
        }
    }
}
