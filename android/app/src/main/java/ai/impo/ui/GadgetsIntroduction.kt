package ai.impo.ui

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
@Composable internal fun GadgetsIntroduction(setup: () -> Unit) {
    val context = LocalContext.current
    Column(verticalArrangement = Arrangement.spacedBy(18.dp), modifier = Modifier.testTag("gadgets.introduction")) {
        Text("agent around you", style = MaterialTheme.typography.headlineMedium)
        Text("A gadget is a small device that listens, sees or speaks for your agent. Build one with the Impo Gadget SDK on an ESP32 board, or set up a gadget you already have. Each gadget gets its own conversation here, and you can talk to it live.",
            color = Muted, style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 24.sp))
        PrimaryCapsule("Set up a gadget", setup, Modifier.testTag("gadgets.setup"), icon = ImpoIcons.Plus)
        TextButton(onClick = { openWeb(context, GADGET_SDK_URL) }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("gadgets.sdk")) {
            Icon(ImpoIcons.ArrowUpRight, null, Modifier.size(16.dp), tint = Ink); Spacer(Modifier.width(8.dp))
            Text("Build a gadget with the SDK", color = Ink, style = MaterialTheme.typography.labelLarge)
        }
        GadgetDiscoveryLinks()
    }
}

/** The hardware catalog remains available before pairing and without Bluetooth. */
@Composable internal fun GadgetDiscoveryLinks() {
    val context = LocalContext.current
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Find your hardware.", style = MaterialTheme.typography.titleLarge)
        Text("Start with an ESP32 board, a Raspberry Pi or Linux device, or a ListenAI ARCS board. Explore displays, voice companions, buttons and sensors, then follow the setup guide for your device.",
            color = Muted, style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 24.sp))
        listOf("Browse hardware" to "hardware", "Setup guides & SDK" to "connect", "Explore project ideas" to "ideas").forEach { (label, anchor) ->
            TextButton(onClick = { openWeb(context, "https://impo.ai/hardware/#$anchor") }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Text(label, color = Ink, style = MaterialTheme.typography.labelLarge)
                Spacer(Modifier.width(8.dp)); Icon(ImpoIcons.ArrowUpRight, null, Modifier.size(16.dp), tint = Ink)
            }
        }
        Text("Check each device’s support status. Catalog entries marked “To review” have not been confirmed compatible with Impo. Project ideas are concepts to prototype.",
            color = Muted, style = MaterialTheme.typography.bodySmall)
    }
}
