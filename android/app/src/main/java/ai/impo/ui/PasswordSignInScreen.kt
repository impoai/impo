package ai.impo.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ai.impo.data.*
import kotlinx.coroutines.launch

@Composable internal fun PasswordSignInScreen(flow: PasswordSignInFlow, close: () -> Unit) {
    val state by flow.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    // Credentials stay in memory and are never written to saved instance state.
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    BackHandler { if (!state.busy) close() }
    val title = when (state.step) {
        PasswordStep.Credentials -> "Sign in with email"
        PasswordStep.ResetEmail -> "Reset your password"
        PasswordStep.Code -> "Verify your account"
        PasswordStep.NewPassword -> "Choose a new password"
        PasswordStep.Complete -> "You're signed in"
    }
    Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding().verticalScroll(rememberScrollState()).padding(horizontal = 22.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        TextButton(onClick = { password = ""; code = ""; close() }, enabled = !state.busy, modifier = Modifier.padding(top = 8.dp).heightIn(min = 48.dp),
            colors = ButtonDefaults.textButtonColors(contentColor = Ink)) { Text("Cancel") }
        // iOS: the h1 title opens the page (no mark tile); text actions are forest, as the sheet's tint.
        PageHeading(title)
        when (state.step) {
            PasswordStep.Credentials, PasswordStep.ResetEmail -> {
                Text(if (state.step == PasswordStep.Credentials) "Use the email and password for your Impo account. New here? Go back to continue with your phone, Google or Apple."
                    else "We'll send a code to the email on your account.", color = Muted, style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 24.sp))
                StudyField(email, { email = it }, "Email address", Modifier.testTag("auth.email"), enabled = !state.busy,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email))
                if (state.step == PasswordStep.Credentials) {
                    StudyField(password, { password = it }, "Password", Modifier.testTag("auth.password"), enabled = !state.busy,
                        visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
                }
                PrimaryCapsule(if (state.busy) "Please wait…" else if (state.step == PasswordStep.Credentials) "Sign in" else "Send reset code", {
                    val secret = password; password = ""
                    scope.launch { if (state.step == PasswordStep.Credentials) flow.signIn(email, secret) else flow.sendReset(email) }
                }, Modifier.testTag("auth.submit"), enabled = !state.busy && email.isNotBlank() && (state.step == PasswordStep.ResetEmail || password.isNotEmpty()))
                if (state.step == PasswordStep.Credentials) QuietCapsule("Forgot password?", { password = ""; flow.startOver(reset = true) },
                    Modifier.testTag("auth.forgot"), enabled = !state.busy, color = Forest)
            }
            PasswordStep.Code -> {
                Text(state.codeHelp, color = Muted, style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 24.sp))
                StudyField(code, { code = it }, "Verification code", Modifier.testTag("auth.code"), enabled = !state.busy,
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false))
                PrimaryCapsule(if (state.busy) "Verifying…" else "Verify", { val entered = code; code = ""; scope.launch { flow.verify(entered) } },
                    Modifier.testTag("auth.submit"), enabled = !state.busy && code.isNotBlank() && state.codeSent)
                if (state.canResend) QuietCapsule(if (state.codeSent) "Resend code" else "Send code", { scope.launch { flow.resend() } },
                    Modifier.testTag("auth.resend"), enabled = !state.busy, color = Forest)
                if (state.factors.size > 1) state.factors.filter { it != state.factor }.forEach { factor ->
                    QuietCapsule("Use ${factor.passwordFlowLabel.lowercase()}", { code = ""; scope.launch { flow.selectFactor(factor) } }, enabled = !state.busy, color = Forest)
                }
            }
            PasswordStep.NewPassword -> {
                Text("Choose a password you haven't used elsewhere. Your other sessions will be signed out.", color = Muted, style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 24.sp))
                StudyField(password, { password = it }, "New password", Modifier.testTag("auth.newPassword"), enabled = !state.busy,
                    visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
                PrimaryCapsule(if (state.busy) "Saving…" else "Save password and sign in", { val secret = password; password = ""; scope.launch { flow.reset(secret) } },
                    Modifier.testTag("auth.submit"), enabled = !state.busy && password.isNotEmpty())
            }
            PasswordStep.Complete -> ImpoLoadingIndicator()
        }
        ErrorNotice(state.error)
        if (state.step !in setOf(PasswordStep.Credentials, PasswordStep.Complete)) {
            QuietCapsule("Back to sign in", { password = ""; code = ""; flow.startOver() }, enabled = !state.busy, color = Forest)
        }
    }
}
