package ing.plexus.vpn.auth

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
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

/** Native registration scene in the sign-in design language. The screen itself is
 * stateless apart from field input: the ALTCHA solve and the account request run in
 * the caller's coroutine, because the proof is single-use and every submit must mint
 * a fresh one. Success is a terminal panel — the account stays unusable until the
 * verification email is confirmed, so there is no automatic sign-in. */
@Composable
fun RegistrationScreen(
    busy: Boolean,
    failed: Boolean,
    passwordPolicyError: Boolean,
    success: Boolean,
    onRegister: (String, String, String, String) -> Unit,
    onBackToSignIn: () -> Unit,
) {
    var name by remember { mutableStateOf("") }
    var handle by remember { mutableStateOf("") }
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var passwordRepeat by remember { mutableStateOf("") }
    var passwordVisible by remember { mutableStateOf(false) }
    var termsAccepted by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val fieldShape = RoundedCornerShape(14.dp)
    val passwordsMatch = passwordRepeat.isEmpty() || password == passwordRepeat
    // Mirrors the server-side policy exactly (min 10 chars, a letter and a
    // non-letter) so the applicant sees the violation while typing instead of
    // after a burned submit.
    val passwordLengthOk = password.length >= 10
    val passwordLetterOk = password.any { it.isLetter() }
    val passwordNonLetterOk = password.any { !it.isLetter() }
    val passwordPolicyOk = passwordLengthOk && passwordLetterOk && passwordNonLetterOk
    val passwordPolicyViolated = password.isNotEmpty() && !passwordPolicyOk
    val formValid = email.isNotBlank() && passwordPolicyOk && passwordsMatch && termsAccepted

    AuthBackdrop {
        Box(modifier = Modifier.fillMaxSize()) {
            IconButton(
                onClick = onBackToSignIn,
                modifier = Modifier.align(Alignment.TopStart).padding(top = 12.dp, start = 8.dp),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = stringResource(R.string.back),
                    tint = AuthTextSecondary,
                )
            }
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
                if (success) {
                    Text(
                        stringResource(R.string.registration_success_title),
                        fontSize = 24.sp,
                        fontWeight = FontWeight.Bold,
                        color = AuthTextPrimary,
                        letterSpacing = (-0.5).sp,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(14.dp))
                    Text(
                        stringResource(R.string.registration_success_body),
                        fontSize = 14.5.sp,
                        lineHeight = 22.sp,
                        color = AuthTextSecondary,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(28.dp))
                    Button(
                        modifier = Modifier.fillMaxWidth().height(52.dp),
                        onClick = onBackToSignIn,
                        shape = fieldShape,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = AuthAccent,
                            contentColor = AuthAccentText,
                        ),
                    ) {
                        Text(
                            stringResource(R.string.registration_back_to_sign_in),
                            fontSize = 15.5.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                    Spacer(Modifier.height(32.dp))
                    return@Column
                }
                Text(
                    stringResource(R.string.registration_title),
                    fontSize = 24.sp,
                    fontWeight = FontWeight.Bold,
                    color = AuthTextPrimary,
                    letterSpacing = (-0.5).sp,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(24.dp))
                val fieldColors = authFieldColors()
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.registration_name)) },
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
                    label = { Text(stringResource(R.string.registration_handle)) },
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
                    isError = passwordPolicyViolated,
                    trailingIcon = {
                        IconButton(onClick = { passwordVisible = !passwordVisible }) {
                            Icon(
                                painter = painterResource(R.drawable.ic_eye),
                                contentDescription = stringResource(R.string.show_password),
                                modifier = Modifier.size(20.dp),
                                tint = if (passwordVisible) AuthTextPrimary else AuthTextMuted,
                            )
                        }
                    },
                )
                Spacer(Modifier.height(6.dp))
                run {
                    // Split the policy hint into per-condition segments so the
                    // applicant sees exactly which requirement fails: a violated
                    // condition turns red once typing starts, satisfied or
                    // untouched ones stay muted.
                    val segLength = stringResource(R.string.registration_password_hint_length)
                    val segLetter = stringResource(R.string.registration_password_hint_letter)
                    val segNonLetter = stringResource(R.string.registration_password_hint_nonletter)
                    val template = stringResource(R.string.registration_password_hint_template)
                    val full = String.format(template, segLength, segLetter, segNonLetter)
                    val started = password.isNotEmpty()
                    val hint = buildAnnotatedString {
                        append(full)
                        for ((segment, ok) in listOf(
                            segLength to passwordLengthOk,
                            segLetter to passwordLetterOk,
                            segNonLetter to passwordNonLetterOk,
                        )) {
                            val start = full.indexOf(segment)
                            if (start >= 0) {
                                addStyle(
                                    SpanStyle(color = if (started && !ok) AuthErrorRed else AuthTextMuted),
                                    start,
                                    start + segment.length,
                                )
                            }
                        }
                    }
                    Text(
                        hint,
                        fontSize = 12.sp,
                        color = AuthTextMuted,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = passwordRepeat,
                    onValueChange = { passwordRepeat = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.registration_password_repeat)) },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    singleLine = true,
                    enabled = !busy,
                    shape = fieldShape,
                    colors = fieldColors,
                    isError = !passwordsMatch,
                )
                if (!passwordsMatch) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        stringResource(R.string.registration_password_mismatch),
                        fontSize = 12.5.sp,
                        color = AuthErrorRed,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                Spacer(Modifier.height(14.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable {
                        if (!busy) termsAccepted = !termsAccepted
                    },
                ) {
                    Checkbox(
                        checked = termsAccepted,
                        onCheckedChange = null,
                        enabled = !busy,
                        colors = CheckboxDefaults.colors(
                            checkedColor = AuthAccent,
                            uncheckedColor = AuthTextMuted,
                            checkmarkColor = AuthAccentText,
                        ),
                    )
                    val termsText = buildAnnotatedString {
                        withStyle(SpanStyle(color = AuthTextSecondary)) {
                            append(stringResource(R.string.sign_in_terms_prefix) + " ")
                        }
                        withStyle(SpanStyle(color = AuthAccent, fontWeight = FontWeight.Medium)) {
                            append(stringResource(R.string.sign_in_terms_link))
                        }
                    }
                    Text(
                        termsText,
                        fontSize = 13.5.sp,
                        modifier = Modifier.clip(RoundedCornerShape(6.dp)).clickable {
                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://vpn.plexus.ing/terms")))
                        }.padding(horizontal = 4.dp, vertical = 4.dp),
                    )
                }
                if (passwordPolicyError) {
                    Spacer(Modifier.height(10.dp))
                    Text(
                        stringResource(R.string.registration_password_policy_error),
                        color = AuthErrorRed,
                        fontSize = 13.5.sp,
                        textAlign = TextAlign.Center,
                    )
                }
                if (failed) {
                    Spacer(Modifier.height(10.dp))
                    Text(
                        stringResource(R.string.registration_failed),
                        color = AuthErrorRed,
                        fontSize = 13.5.sp,
                        textAlign = TextAlign.Center,
                    )
                }
                if (busy) {
                    Spacer(Modifier.height(14.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(modifier = Modifier.size(20.dp), color = AuthAccent, strokeWidth = 2.dp)
                        Text(
                            stringResource(R.string.registration_progress),
                            fontSize = 14.sp,
                            color = AuthTextSecondary,
                            modifier = Modifier.padding(start = 12.dp),
                        )
                    }
                }
                Spacer(Modifier.height(22.dp))
                Button(
                    modifier = Modifier.fillMaxWidth().height(52.dp),
                    enabled = !busy && formValid,
                    onClick = { onRegister(name.trim(), handle.trim(), email.trim(), password) },
                    shape = fieldShape,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = AuthAccent,
                        contentColor = AuthAccentText,
                        disabledContainerColor = AuthDisabledBg,
                        disabledContentColor = AuthTextMuted,
                    ),
                ) {
                    Text(stringResource(R.string.registration_action), fontSize = 15.5.sp, fontWeight = FontWeight.SemiBold)
                }
                Spacer(Modifier.height(32.dp))
            }
        }
    }
}
