package com.judgementray.app.ui.converter

import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter

@Composable
fun ConverterScreen(viewModel: ConverterViewModel, modifier: Modifier = Modifier) {
    val output by viewModel.output.collectAsState()
    val error by viewModel.error.collectAsState()
    val count by viewModel.count.collectAsState()
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    var showQr by remember { mutableStateOf(false) }

    val saveLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain")
    ) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.openOutputStream(uri)?.use { it.write(output.toByteArray()) }
            }
        }
    }

    Column(
        modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Config Converter", style = MaterialTheme.typography.headlineSmall)
        Text("Offline: no link or subscription leaves this device.")

        OutlinedTextField(
            value = viewModel.input,
            onValueChange = { viewModel.input = it },
            label = { Text("Input: vless:// / trojan:// / wg:// / hy2:// links, or a base64 subscription") },
            minLines = 4,
            modifier = Modifier.fillMaxWidth(),
        )

        Text("Export format", style = MaterialTheme.typography.labelLarge)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ExportFormat.entries.forEach { fmt ->
                FilterChip(
                    selected = viewModel.format == fmt,
                    onClick = { viewModel.format = fmt },
                    label = { Text(fmt.label) },
                )
            }
        }

        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("Patterniha Mask (TLS Fragment, Xray)", Modifier.weight(1f))
            Switch(checked = viewModel.patterniha, onCheckedChange = { viewModel.patterniha = it })
        }
        Text("Bulk Cloudflare override (clean IP / SNI / Host, blank = keep original)", style = MaterialTheme.typography.labelLarge)
        OutlinedTextField(viewModel.cfAddress, { viewModel.cfAddress = it }, label = { Text("CF address (IP or domain)") }, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(viewModel.cfSni, { viewModel.cfSni = it }, label = { Text("SNI override") }, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(viewModel.cfHost, { viewModel.cfHost = it }, label = { Text("Host header override") }, modifier = Modifier.fillMaxWidth())

        Button(onClick = { viewModel.convert() }, modifier = Modifier.fillMaxWidth()) { Text("Convert") }

        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        if (count > 0 && output.isNotEmpty()) Text("Output for $count profile(s)")

        if (output.isNotEmpty()) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { clipboard.setText(AnnotatedString(output)) }) { Text("Copy") }
                OutlinedButton(onClick = { saveLauncher.launch(viewModel.format.fileName) }) { Text("Save file") }
                OutlinedButton(onClick = { showQr = true }) { Text("QR code") }
            }
            Card(Modifier.fillMaxWidth()) {
                SelectionContainer {
                    Text(
                        output,
                        fontFamily = FontFamily.Monospace,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(12.dp).heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                    )
                }
            }
        }
    }

    if (showQr && output.isNotEmpty()) {
        AlertDialog(
            onDismissRequest = { showQr = false },
            title = { Text("QR code") },
            text = {
                val bmp = remember(output) { qrBitmapOrNull(output) }
                if (bmp != null) Image(bitmap = bmp.asImageBitmap(), contentDescription = "QR code")
                else Text("Output too large for a single QR code — use Copy or Save file instead.")
            },
            confirmButton = { TextButton(onClick = { showQr = false }) { Text("Close") } },
        )
    }
}

private fun qrBitmapOrNull(text: String, size: Int = 512): Bitmap? = runCatching {
    val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size)
    Bitmap.createBitmap(size, size, Bitmap.Config.RGB_565).apply {
        for (x in 0 until size) for (y in 0 until size) {
            setPixel(x, y, if (matrix[x, y]) AndroidColor.BLACK else AndroidColor.WHITE)
        }
    }
}.getOrNull()
