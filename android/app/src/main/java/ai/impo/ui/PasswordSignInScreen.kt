package ai.impo.ui

import ai.impo.data.*
import androidx.compose.ui.res.stringResource
import ai.impo.R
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
        PasswordStep.Credentials -> stringResource(R.string.password_sign_in_sign_in_with_email)
        PasswordStep.ResetEmail -> stringResource(R.string.password_sign_in_reset_your_password)
        PasswordStep.Code -> stringResource(R.string.password_sign_in_verify_your_account)
        PasswordStep.NewPassword -> stringResource(R.string.password_sign_in_choose_a_new_password)
        PasswordStep.Complete -> stringResource(R.string.password_sign_in_youre_signed_in)
    }
    Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding().verticalScroll(rememberScrollState()).padding(horizontal = 22.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        TextButton(onClick = { password = ""; code = ""; close() }, enabled = !state.busy, modifier = Modifier.padding(top = 8.dp).heightIn(min = 48.dp),
            colors = ButtonDefaults.textButtonColors(contentColor = Ink)) { Text(stringResource(R.string.common_cancel)) }
        // iOS: the h1 title opens the page (no mark tile); text actions are forest, as the sheet's tint.
        PageHeading(title)
        when (state.step) {
            PasswordStep.Credentials, PasswordStep.ResetEmail -> {
                Text(if (state.step == PasswordStep.Credentials) stringResource(R.string.password_sign_in_use_the_email_and_password)
                    else stringResource(R.string.password_sign_in_well_send_a_code_to), color = Muted, style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 24.sp))
                StudyField(email, { email = it }, stringResource(R.string.password_sign_in_email_address), Modifier.testTag("auth.email"), enabled = !state.busy,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email))
                if (state.step == PasswordStep.Credentials) {
                    StudyField(password, { password = it }, stringResource(R.string.common_password), Modifier.testTag("auth.password"), enabled = !state.busy,
                        visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
                }
                PrimaryCapsule(if (state.busy) stringResource(R.string.password_sign_in_please_wait) else if (state.step == PasswordStep.Credentials) stringResource(R.string.common_sign_in) else stringResource(R.string.password_sign_in_send_reset_code), {
                    val secret = password; password = ""
                    scope.launch { if (state.step == PasswordStep.Credentials) flow.signIn(email, secret) else flow.sendReset(email) }
                }, Modifier.testTag("auth.submit"), enabled = !state.busy && email.isNotBlank() && (state.step == PasswordStep.ResetEmail || password.isNotEmpty()))
                if (state.step == PasswordStep.Credentials) QuietCapsule(stringResource(R.string.password_sign_in_forgot_password_question), { password = ""; flow.startOver(reset = true) },
                    Modifier.testTag("auth.forgot"), enabled = !state.busy, color = Forest)
            }
            PasswordStep.Code -> {
                Text(state.codeHelp, color = Muted, style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 24.sp))
                StudyField(code, { code = it }, stringResource(R.string.password_sign_in_verification_code), Modifier.testTag("auth.code"), enabled = !state.busy,
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false))
                PrimaryCapsule(if (state.busy) stringResource(R.string.password_sign_in_verifying) else stringResource(R.string.password_sign_in_verify), { val entered = code; code = ""; scope.launch { flow.verify(entered) } },
                    Modifier.testTag("auth.submit"), enabled = !state.busy && code.isNotBlank() && state.codeSent)
                if (state.canResend) QuietCapsule(if (state.codeSent) stringResource(R.string.password_sign_in_resend_code) else stringResource(R.string.password_sign_in_send_code), { scope.launch { flow.resend() } },
                    Modifier.testTag("auth.resend"), enabled = !state.busy, color = Forest)
                if (state.factors.size > 1) Box {
                    var methods by remember { mutableStateOf(false) }
                    QuietCapsule(stringResource(R.string.password_sign_in_use_another_method), { methods = true }, Modifier.testTag("auth.otherMethod"), enabled = !state.busy, color = Forest)
                    DropdownMenu(methods, { methods = false }) {
                        state.factors.forEach { factor ->
                            DropdownMenuItem(text = { Text(factor.passwordFlowLabel) }, onClick = { methods = false; code = ""; scope.launch { flow.selectFactor(factor) } })
                        }
                    }
                }
            }
            PasswordStep.NewPassword -> {
                Text(stringResource(R.string.password_sign_in_choose_a_password_you_havent), color = Muted, style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 24.sp))
                StudyField(password, { password = it }, stringResource(R.string.password_sign_in_new_password), Modifier.testTag("auth.newPassword"), enabled = !state.busy,
                    visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
                PrimaryCapsule(if (state.busy) stringResource(R.string.common_saving) else stringResource(R.string.password_sign_in_save_password_and_sign_in), { val secret = password; password = ""; scope.launch { flow.reset(secret) } },
                    Modifier.testTag("auth.submit"), enabled = !state.busy && password.isNotEmpty())
            }
            PasswordStep.Complete -> ImpoLoadingIndicator()
        }
        ErrorNotice(state.error)
        if (state.step !in setOf(PasswordStep.Credentials, PasswordStep.Complete)) {
            QuietCapsule(stringResource(R.string.password_sign_in_back_to_sign_in), { password = ""; code = ""; if (flow.fromOAuth) close() else flow.startOver() }, enabled = !state.busy, color = Forest)
        }
    }
}
