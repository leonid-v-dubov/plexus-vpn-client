package ing.plexus.vpn.auth

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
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
    error: Boolean,
    provisioningError: Boolean,
    onPasswordSignIn: (String, String) -> Unit,
    onGoogleToken: (String) -> Unit,
    onGoogleFailure: () -> Unit,
    onRetryProvisioning: () -> Unit,
) {
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var termsAccepted by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    Column(
        modifier = Modifier.fillMaxSize().padding(horizontal = 28.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(stringResource(R.string.sign_in_title), style = MaterialTheme.typography.headlineMedium)
        Spacer(Modifier.height(8.dp))
        Text(
            stringResource(R.string.sign_in_explanation),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(28.dp))
        if (googleClientId != null) {
            OutlinedButton(
                modifier = Modifier.fillMaxWidth().height(52.dp),
                enabled = !busy && termsAccepted,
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
            ) {
                Text(stringResource(R.string.sign_in_google))
            }
            Spacer(Modifier.height(18.dp))
        }
        OutlinedTextField(
            value = email,
            onValueChange = { email = it },
            modifier = Modifier.fillMaxWidth(),
            label = { Text(stringResource(R.string.sign_in_email)) },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
            singleLine = true,
            enabled = !busy,
        )
        Spacer(Modifier.height(10.dp))
        OutlinedTextField(
            value = password,
            onValueChange = { password = it },
            modifier = Modifier.fillMaxWidth(),
            label = { Text(stringResource(R.string.sign_in_password)) },
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            singleLine = true,
            enabled = !busy,
        )
        Spacer(Modifier.height(12.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Checkbox(checked = termsAccepted, onCheckedChange = { termsAccepted = it }, enabled = !busy)
            Text(stringResource(R.string.sign_in_terms_prefix), style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = {
                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://vpn.plexus.ing/terms")))
            }) {
                Text(stringResource(R.string.sign_in_terms_link), style = MaterialTheme.typography.bodySmall)
            }
        }
        if (error) {
            Spacer(Modifier.height(12.dp))
            Text(stringResource(R.string.sign_in_failed), color = MaterialTheme.colorScheme.error)
        }
        if (provisioningError) {
            Spacer(Modifier.height(12.dp))
            Text(stringResource(R.string.provisioning_failed), color = MaterialTheme.colorScheme.error)
            TextButton(onClick = onRetryProvisioning, enabled = !busy) {
                Text(stringResource(R.string.retry_provisioning))
            }
        }
        Spacer(Modifier.height(20.dp))
        Button(
            modifier = Modifier.fillMaxWidth().height(52.dp),
            enabled = !busy && termsAccepted && email.isNotBlank() && password.isNotBlank(),
            onClick = { onPasswordSignIn(email.trim(), password) },
        ) {
            if (busy) CircularProgressIndicator(modifier = Modifier.height(22.dp)) else Text(stringResource(R.string.sign_in_action))
        }
        TextButton(onClick = {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://auth.plexus.ing/")))
        }) {
            Text(stringResource(R.string.create_account))
        }
    }
}
