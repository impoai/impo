package ai.impo.ui

import ai.impo.label
import androidx.compose.ui.res.stringResource
import ai.impo.R
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

const val GADGET_SDK_URL = "https://impo.ai/developers/"

/** The Gadgets tab until the account has a gadget: what a gadget is, the SDK that makes one, and setup. */
@Composable internal fun GadgetsIntroduction(setup: (() -> Unit)?) {
    val context = LocalContext.current
    Column(verticalArrangement = Arrangement.spacedBy(18.dp), modifier = Modifier.testTag("gadgets.introduction")) {
        Text(stringResource(R.string.common_app_slogan), style = MaterialTheme.typography.headlineMedium)
        Text(stringResource(R.string.gadgets_introduction_a_gadget_is_a_small),
            color = Muted, style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 24.sp))
        if (setup != null) PrimaryCapsule(stringResource(R.string.gadgets_introduction_set_up_a_gadget), setup, Modifier.testTag("gadgets.setup"), icon = ImpoIcons.Plus)
        TextButton(onClick = { openWeb(context, GADGET_SDK_URL) }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("gadgets.sdk")) {
            Icon(ImpoIcons.ArrowUpRight, null, Modifier.size(16.dp), tint = Ink); Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.gadgets_introduction_build_a_gadget_with_the), color = Ink, style = MaterialTheme.typography.labelLarge)
        }
        GadgetDiscoveryLinks()
    }
}

/** The hardware catalog remains available before pairing and without Bluetooth. */
@Composable internal fun GadgetDiscoveryLinks() {
    val context = LocalContext.current
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(stringResource(R.string.gadgets_introduction_find_your_hardware), style = MaterialTheme.typography.titleLarge)
        Text(stringResource(R.string.gadgets_introduction_start_with_an_esp32_board),
            color = Muted, style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 24.sp))
        listOf(stringResource(R.string.gadgets_introduction_browse_hardware) to "hardware", stringResource(R.string.gadgets_introduction_setup_guides_sdk) to "connect", stringResource(R.string.gadgets_introduction_explore_project_ideas) to "ideas").forEach { (label, anchor) ->
            TextButton(onClick = { openWeb(context, "https://impo.ai/hardware/#$anchor") }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Text(label, color = Ink, style = MaterialTheme.typography.labelLarge)
                Spacer(Modifier.width(8.dp)); Icon(ImpoIcons.ArrowUpRight, null, Modifier.size(16.dp), tint = Ink)
            }
        }
        Text(stringResource(R.string.gadgets_introduction_check_each_devices_support_status),
            color = Muted, style = MaterialTheme.typography.bodySmall)
    }
}
