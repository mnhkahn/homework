package com.homeworkbuddy

import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter

@Composable
internal fun ParentTotpSettings(onChanged: () -> Unit) {
    val context = LocalContext.current
    val store = remember { ParentTotpStore(context) }
    var configured by remember { mutableStateOf(store.configured) }
    var enrolling by remember { mutableStateOf(false) }
    var recovery by remember { mutableStateOf<String?>(null) }
    Card {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.totp_title), style = MaterialTheme.typography.titleLarge)
            Text(stringResource(if (configured) R.string.totp_enabled_desc else R.string.totp_disabled_desc))
            OutlinedButton(onClick = { enrolling = true }) { Text(stringResource(if (configured) R.string.totp_rebind else R.string.totp_bind)) }
        }
    }
    if (enrolling) {
        val secret = remember { ParentTotp.newSecret() }
        val issuer = stringResource(R.string.app_name)
        val accountLabel = stringResource(R.string.totp_account_parent)
        val uri = remember(secret, issuer, accountLabel) { Uri.Builder().scheme("otpauth").authority("totp").appendPath("$issuer:$accountLabel")
            .appendQueryParameter("secret", secret).appendQueryParameter("issuer", issuer)
            .appendQueryParameter("algorithm", "SHA1").appendQueryParameter("digits", "6").appendQueryParameter("period", "30").build().toString() }
        val qr = remember(uri) {
            val matrix = QRCodeWriter().encode(uri, BarcodeFormat.QR_CODE, 300, 300)
            Bitmap.createBitmap(300, 300, Bitmap.Config.ARGB_8888).apply {
                for (y in 0 until 300) for (x in 0 until 300) setPixel(x, y, if (matrix[x, y]) android.graphics.Color.BLACK else android.graphics.Color.WHITE)
            }.asImageBitmap()
        }
        var code by remember { mutableStateOf("") }
        var error by remember { mutableStateOf<String?>(null) }
        AlertDialog(onDismissRequest = { enrolling = false }, title = { Text(stringResource(R.string.totp_bind_dialog_title)) }, text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.totp_bind_dialog_instructions))
                Image(qr, stringResource(R.string.totp_qr_desc), Modifier.size(220.dp))
                OutlinedTextField(code, { code = it.filter(Char::isDigit).take(6) }, label = { Text(stringResource(R.string.totp_6digit_code)) }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), singleLine = true)
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        }, confirmButton = { Button(onClick = {
            runCatching { store.activate(secret, code) }.onSuccess { result ->
                if (result == null) error = context.getString(R.string.totp_code_incorrect)
                else { recovery = result; configured = true; enrolling = false; onChanged() }
            }.onFailure { error = context.getString(R.string.save_failed_retry) }
        }, enabled = code.length == 6) { Text(stringResource(R.string.totp_verify_enable)) } }, dismissButton = { TextButton(onClick = { enrolling = false }) { Text(stringResource(R.string.cancel)) } })
    }
    recovery?.let { value ->
        AlertDialog(onDismissRequest = {}, title = { Text(stringResource(R.string.totp_recovery_title)) }, text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(stringResource(R.string.totp_recovery_desc))
                SelectionContainer { Text(value, fontWeight = FontWeight.Bold) }
            }
        }, confirmButton = { Button(onClick = { recovery = null }) { Text(stringResource(R.string.totp_recovery_saved)) } })
    }
}

@Composable
internal fun ParentCodeDialog(onDismiss: () -> Unit, onVerified: () -> Unit) {
    val context = LocalContext.current
    val store = remember { ParentTotpStore(context) }
    var value by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(onDismissRequest = onDismiss, title = { Text(stringResource(R.string.totp_temp_open_title)) }, text = {
        Column {
            Text(stringResource(R.string.totp_temp_open_desc))
            OutlinedTextField(value, { value = it.filter(Char::isDigit).take(6) }, label = { Text(stringResource(R.string.totp_dynamic_code)) }, visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword), singleLine = true)
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        }
    }, confirmButton = { Button(onClick = {
        if (store.verify(value)) onVerified()
        else error = context.getString(if (System.currentTimeMillis() < store.lockedUntil) R.string.totp_too_many_attempts else R.string.totp_invalid_or_used)
    }) { Text(stringResource(R.string.verify)) } }, dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } })
}
