package ing.plexus.vpn.auth

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.credentials.CredentialManager
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import ing.plexus.vpn.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
fun SignInScreen(
    googleClientId: String?,
    busy: Boolean,
    provisioning: Boolean,
    error: Boolean,
    sessionExpired: Boolean,
    provisioningError: Boolean,
    onPasswordSignIn: (String, String) -> Unit,
    onGoogleToken: (String) -> Unit,
    onGoogleFailure: () -> Unit,
    onRetryProvisioning: () -> Unit,
    onCreateAccount: () -> Unit,
    onClose: (() -> Unit)? = null,
) {
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var passwordVisible by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val fieldShape = RoundedCornerShape(14.dp)

    AuthBackdrop {
        Box(modifier = Modifier.fillMaxSize()) {
        if (onClose != null) {
            IconButton(
                onClick = onClose,
                modifier = Modifier.align(Alignment.TopStart).padding(top = 12.dp, start = 8.dp),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = stringResource(R.string.back),
                    tint = AuthTextSecondary,
                )
            }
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
            Text(
                stringResource(R.string.sign_in_title),
                fontSize = 24.sp,
                fontWeight = FontWeight.Bold,
                color = AuthTextPrimary,
                letterSpacing = (-0.5).sp,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(12.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(Color(0x1A10B981))
                    .border(1.dp, Color(0x4010B981), RoundedCornerShape(999.dp))
                    .padding(horizontal = 10.dp, vertical = 4.dp),
            ) {
                Box(modifier = Modifier.size(6.dp).clip(RoundedCornerShape(3.dp)).background(AuthPillDot))
                Spacer(Modifier.width(6.dp))
                Text(
                    "VPN Europe · Auto-setup",
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                    color = AuthPillGreen,
                )
            }
            Spacer(Modifier.height(28.dp))
            if (googleClientId != null) {
                Surface(
                    modifier = Modifier.fillMaxWidth().height(50.dp),
                    shape = fieldShape,
                    color = AuthBgSurface,
                    border = androidx.compose.foundation.BorderStroke(1.dp, AuthBorderSubtle),
                    onClick = {
                        val request = GetCredentialRequest.Builder()
                            .addCredentialOption(
                                GetGoogleIdOption.Builder()
                                    .setServerClientId(googleClientId)
                                    .setFilterByAuthorizedAccounts(false)
                                    .build(),
                            )
                            .build()
                        scope.launch {
                            try {
                                val result = CredentialManager.create(context).getCredential(context, request)
                                onGoogleToken(GoogleIdTokenCredential.createFrom(result.credential.data).idToken)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: GetCredentialCancellationException) {
                            } catch (_: Exception) {
                                onGoogleFailure()
                            }
                        }
                    },
                    enabled = !busy,
                ) {
                    Row(
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_google_g),
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                            tint = Color.Unspecified,
                        )
                        Spacer(Modifier.width(10.dp))
                        Text(stringResource(R.string.sign_in_google), fontSize = 14.5.sp, color = AuthTextPrimary)
                    }
                }
                Spacer(Modifier.height(20.dp))
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Box(modifier = Modifier.weight(1f).height(1.dp).background(AuthBorderSubtle))
                    Text(
                        stringResource(R.string.sign_in_or_email),
                        fontSize = 12.sp,
                        color = AuthTextMuted,
                        modifier = Modifier.padding(horizontal = 12.dp),
                    )
                    Box(modifier = Modifier.weight(1f).height(1.dp).background(AuthBorderSubtle))
                }
                Spacer(Modifier.height(20.dp))
            }
            val fieldColors = authFieldColors()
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
                            tint = if (passwordVisible) AuthTextPrimary else AuthTextMuted,
                        )
                    }
                },
            )
            Spacer(Modifier.height(10.dp))
            val termsNotice = buildAnnotatedString {
                withStyle(SpanStyle(color = AuthTextSecondary)) {
                    append(stringResource(R.string.sign_in_terms_notice) + " ")
                }
                withStyle(SpanStyle(color = AuthAccent, fontWeight = FontWeight.Medium)) {
                    append(stringResource(R.string.sign_in_terms_link))
                }
            }
            Text(
                termsNotice,
                fontSize = 13.sp,
                lineHeight = 19.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.clip(RoundedCornerShape(6.dp)).clickable {
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://vpn.plexus.ing/terms")))
                }.padding(horizontal = 8.dp, vertical = 4.dp),
            )
            if (sessionExpired) {
                Spacer(Modifier.height(12.dp))
                Text(
                    stringResource(R.string.sign_in_session_expired),
                    color = AuthErrorRed,
                    fontSize = 13.5.sp,
                    textAlign = TextAlign.Center,
                )
            }
            if (error) {
                Spacer(Modifier.height(12.dp))
                Text(stringResource(R.string.sign_in_failed), color = AuthErrorRed, fontSize = 13.5.sp)
            }
            if (provisioningError) {
                Spacer(Modifier.height(12.dp))
                Text(stringResource(R.string.provisioning_failed), color = AuthErrorRed, fontSize = 13.5.sp)
                Surface(
                    onClick = onRetryProvisioning,
                    enabled = !busy,
                    color = Color.Transparent,
                ) {
                    Text(
                        stringResource(R.string.retry_provisioning),
                        color = AuthAccent,
                        fontWeight = FontWeight.Medium,
                        fontSize = 13.5.sp,
                        modifier = Modifier.padding(8.dp),
                    )
                }
            }
            if (busy) {
                Spacer(Modifier.height(14.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(modifier = Modifier.size(20.dp), color = AuthAccent, strokeWidth = 2.dp)
                    Text(
                        stringResource(if (provisioning) R.string.provisioning_progress else R.string.sign_in_progress),
                        fontSize = 14.sp,
                        color = AuthTextSecondary,
                        modifier = Modifier.padding(start = 12.dp),
                    )
                }
            }
            Spacer(Modifier.height(22.dp))
            Button(
                modifier = Modifier.fillMaxWidth().height(52.dp),
                enabled = !busy && email.isNotBlank() && password.isNotBlank(),
                onClick = { onPasswordSignIn(email.trim(), password) },
                shape = fieldShape,
                colors = ButtonDefaults.buttonColors(
                    containerColor = AuthAccent,
                    contentColor = AuthAccentText,
                    disabledContainerColor = AuthDisabledBg,
                    disabledContentColor = AuthTextMuted,
                ),
            ) {
                Text(stringResource(R.string.sign_in_action), fontSize = 15.5.sp, fontWeight = FontWeight.SemiBold)
            }
            Spacer(Modifier.height(22.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.sign_in_no_account), fontSize = 14.sp, color = AuthTextSecondary)
                Spacer(Modifier.width(4.dp))
                Surface(
                    onClick = onCreateAccount,
                    color = Color.Transparent,
                ) {
                    Text(
                        stringResource(R.string.create_account),
                        fontSize = 14.sp,
                        color = AuthAccent,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(6.dp),
                    )
                }
            }
            Spacer(Modifier.height(32.dp))
        }
        }
    }
}
