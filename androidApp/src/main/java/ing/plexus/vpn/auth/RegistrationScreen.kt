package ing.plexus.vpn.auth

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ing.plexus.vpn.R

private fun passwordPolicyOk(pw: String): Boolean {
    if (pw.length < 10) return false
    val letters = pw.any { it.isLetter() }
    val digitsOrSymbols = pw.any { it.isDigit() || !it.isLetterOrDigit() }
    return letters && digitsOrSymbols
}

@Composable
fun RegistrationScreen(
    busy: Boolean,
    error: Boolean,
    sent: Boolean,
    onRegister: (String, String, String, String) -> Unit,
    onBackToSignIn: () -> Unit,
) {
    var name by remember { mutableStateOf("") }
    var handle by remember { mutableStateOf("") }
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var repeat by remember { mutableStateOf("") }
    var passwordVisible by remember { mutableStateOf(false) }
    var consent by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val fieldShape = RoundedCornerShape(14.dp)
    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedContainerColor = BgSurface,
        unfocusedContainerColor = BgSurface,
        disabledContainerColor = BgSurface,
        focusedBorderColor = Accent,
        unfocusedBorderColor = BorderSubtle,
        focusedTextColor = TextPrimary,
        unfocusedTextColor = TextPrimary,
        focusedLabelColor = Accent,
        unfocusedLabelColor = TextMuted,
        cursorColor = Accent,
    )

    AuthBackdrop {
        Column(
            modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.height(32.dp))
            Image(
                painter = painterResource(R.drawable.auth_tunnel),
                contentDescription = null,
                modifier = Modifier
                    .size(96.dp)
                    .clip(RoundedCornerShape(24.dp))
                    .border(1.dp, Color(0x59F59E0B), RoundedCornerShape(24.dp)),
                contentScale = ContentScale.Crop,
            )
            Spacer(Modifier.height(16.dp))
            if (sent) {
                Text(
                    stringResource(R.string.register_sent_title),
                    fontSize = 24.sp,
                    fontWeight = FontWeight.Bold,
                    color = TextPrimary,
                    letterSpacing = (-0.5).sp,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(10.dp))
                Text(
                    stringResource(R.string.register_sent_body),
                    fontSize = 14.sp,
                    lineHeight = 21.sp,
                    color = TextSecondary,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(24.dp))
                Button(
                    modifier = Modifier.fillMaxWidth().height(52.dp),
                    onClick = onBackToSignIn,
                    shape = fieldShape,
                    colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = AccentText),
                ) {
                    Text(stringResource(R.string.back_to_sign_in), fontSize = 15.5.sp, fontWeight = FontWeight.SemiBold)
                }
                Spacer(Modifier.height(32.dp))
                return@Column
            }
            Text(
                stringResource(R.string.register_title),
                fontSize = 24.sp,
                fontWeight = FontWeight.Bold,
                color = TextPrimary,
                letterSpacing = (-0.5).sp,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(28.dp))
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.register_name)) },
                singleLine = true,
                enabled = !busy,
                shape = fieldShape,
                colors = fieldColors,
            )
            Spacer(Modifier.height(14.dp))
            OutlinedTextField(
                value = handle,
                onValueChange = { handle = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.register_handle)) },
                singleLine = true,
                enabled = !busy,
                shape = fieldShape,
                colors = fieldColors,
            )
            Spacer(Modifier.height(14.dp))
            OutlinedTextField(
                value = email,
                onValueChange = { email = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.sign_in_email)) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                singleLine = true,
                enabled = !busy,
                shape = fieldShape,
                colors = fieldColors,
            )
            Spacer(Modifier.height(14.dp))
            OutlinedTextField(
                value = password,
                onValueChange = { password = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.sign_in_password)) },
                visualTransformation = if (passwordVisible) VisualTransformation.None else PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                singleLine = true,
                enabled = !busy,
                shape = fieldShape,
                colors = fieldColors,
                trailingIcon = {
                    IconButton(onClick = { passwordVisible = !passwordVisible }) {
                        Icon(
                            painter = painterResource(R.drawable.ic_eye),
                            contentDescription = stringResource(R.string.show_password),
                            modifier = Modifier.size(20.dp),
                            tint = if (passwordVisible) TextPrimary else TextMuted,
                        )
                    }
                },
            )
            Spacer(Modifier.height(14.dp))
            OutlinedTextField(
                value = repeat,
                onValueChange = { repeat = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.register_repeat)) },
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                singleLine = true,
                enabled = !busy,
                shape = fieldShape,
                colors = fieldColors,
                isError = repeat.isNotEmpty() && repeat != password,
            )
            Spacer(Modifier.height(8.dp))
            val pwError = repeat.isNotEmpty() && repeat != password
            Text(
                stringResource(if (pwError) R.string.register_pw_mismatch else R.string.register_pw_policy),
                fontSize = 12.sp,
                color = if (pwError) ErrorRed else TextMuted,
            )
            Spacer(Modifier.height(12.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable(enabled = !busy) { consent = !consent },
            ) {
                Checkbox(
                    checked = consent,
                    onCheckedChange = { consent = it },
                    enabled = !busy,
                    colors = CheckboxDefaults.colors(
                        checkedColor = Accent,
                        uncheckedColor = TextMuted,
                        checkmarkColor = AccentText,
                    ),
                )
                val consentText = buildAnnotatedString {
                    withStyle(SpanStyle(color = TextSecondary)) {
                        append(stringResource(R.string.register_consent_prefix) + " ")
                    }
                    withStyle(SpanStyle(color = Accent, fontWeight = FontWeight.Medium)) {
                        append(stringResource(R.string.register_terms))
                    }
                    withStyle(SpanStyle(color = TextSecondary)) {
                        append(" " + stringResource(R.string.register_and) + " ")
                    }
                    withStyle(SpanStyle(color = Accent, fontWeight = FontWeight.Medium)) {
                        append(stringResource(R.string.register_privacy))
                    }
                }
                Text(consentText, fontSize = 13.sp, lineHeight = 19.sp)
            }
            Row(horizontalArrangement = Arrangement.Center, modifier = Modifier.fillMaxWidth()) {
                Surface(onClick = {
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://vpn.plexus.ing/terms")))
                }, color = Color.Transparent) {
                    Text(
                        stringResource(R.string.register_terms),
                        fontSize = 12.sp,
                        color = TextMuted,
                        modifier = Modifier.padding(6.dp),
                    )
                }
                Surface(onClick = {
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://vpn.plexus.ing/privacy-policy")))
                }, color = Color.Transparent) {
                    Text(
                        stringResource(R.string.register_privacy),
                        fontSize = 12.sp,
                        color = TextMuted,
                        modifier = Modifier.padding(6.dp),
                    )
                }
            }
            if (error) {
                Spacer(Modifier.height(12.dp))
                Text(stringResource(R.string.register_failed), color = ErrorRed, fontSize = 13.5.sp, textAlign = TextAlign.Center)
            }
            if (busy) {
                Spacer(Modifier.height(14.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(modifier = Modifier.size(20.dp), color = Accent, strokeWidth = 2.dp)
                    Text(
                        stringResource(R.string.register_progress),
                        fontSize = 14.sp,
                        color = TextSecondary,
                        modifier = Modifier.padding(start = 12.dp),
                    )
                }
            }
            Spacer(Modifier.height(22.dp))
            Button(
                modifier = Modifier.fillMaxWidth().height(52.dp),
                enabled = !busy && consent && name.isNotBlank() && email.isNotBlank()
                    && passwordPolicyOk(password) && repeat == password,
                onClick = { onRegister(email.trim(), password, name.trim(), handle.trim()) },
                shape = fieldShape,
                colors = ButtonDefaults.buttonColors(
                    containerColor = Accent,
                    contentColor = AccentText,
                    disabledContainerColor = DisabledBg,
                    disabledContentColor = TextMuted,
                ),
            ) {
                Text(stringResource(R.string.register_title), fontSize = 15.5.sp, fontWeight = FontWeight.SemiBold)
            }
            Spacer(Modifier.height(18.dp))
            Surface(onClick = onBackToSignIn, color = Color.Transparent, enabled = !busy) {
                Text(
                    stringResource(R.string.back_to_sign_in),
                    fontSize = 14.sp,
                    color = Accent,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(6.dp),
                )
            }
            Spacer(Modifier.height(32.dp))
        }
    }
}
