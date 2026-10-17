package ai.impo.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import ai.impo.R
import ai.impo.data.UserSettings
import java.time.Instant
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit

@Composable internal fun GadgetsIntroduction(profile: UserSettings, subscribe: () -> Unit, setup: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(20.dp), modifier = Modifier.testTag("gadgets.introduction")) {
        BoxWithConstraints(Modifier.fillMaxWidth().aspectRatio(1.1f).clip(RoundedCornerShape(24.dp)).background(Color(0xFFF8F7F4))
            .semantics { contentDescription = "Concepts of Impo gadgets: a desk robot, a wearable pendant, a tabletop speaker and a small camera" }) {
            Image(painterResource(R.drawable.gadget_pendant), null, Modifier.width(maxWidth * .30f).align(Alignment.TopStart).offset(x = maxWidth * .05f, y = maxHeight * .05f).rotate(-10f).clip(RoundedCornerShape(14.dp)))
            Image(painterResource(R.drawable.gadget_robot), null, Modifier.width(maxWidth * .40f).align(Alignment.TopEnd).offset(x = -maxWidth * .06f, y = maxHeight * .14f).rotate(6f).clip(RoundedCornerShape(14.dp)))
            Image(painterResource(R.drawable.gadget_speaker), null, Modifier.width(maxWidth * .46f).align(Alignment.CenterStart).offset(x = maxWidth * .01f, y = maxHeight * .10f).rotate(-4f).clip(RoundedCornerShape(14.dp)))
            Image(painterResource(R.drawable.gadget_camera), null, Modifier.width(maxWidth * .30f).align(Alignment.BottomEnd).offset(x = -maxWidth * .05f, y = -maxHeight * .05f).rotate(8f).clip(RoundedCornerShape(14.dp)))
        }
        Text("A proactive agent, always around you.", style = MaterialTheme.typography.headlineLarge)
        Text("Impo gadgets are small companions that listen, see and speak for your agent at home and on the go. They are on their way; the first ones are planned for the end of the year.", color = Muted)
        PaperCard(Modifier.fillMaxWidth()) {
            SectionLabel("The launch offer")
            Text("Keep Impo Pro for six months and one of the first gadgets is yours, free.", style = MaterialTheme.typography.titleLarge)
            Text("Pro also brings the Power model and Rewinds up to 8 hours today. The offer counts your months of Pro from the day you subscribe; we will tell you how to claim your gadget when they launch.", color = Muted, style = MaterialTheme.typography.bodySmall)
            if (profile.planPro) {
                val months = runCatching { ChronoUnit.MONTHS.between(Instant.parse(profile.planSince).atZone(ZoneOffset.UTC), Instant.now().atZone(ZoneOffset.UTC)).coerceIn(0, 6) }.getOrDefault(0)
                Text("You're on Impo Pro · $months of 6 months", modifier = Modifier.testTag("gadgets.offer.progress"))
            } else Button(onClick = subscribe, modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp).testTag("gadgets.offer")) { Text("Get Impo Pro") }
        }
        TextButton(onClick = setup, modifier = Modifier.heightIn(min = 44.dp).testTag("gadgets.setup")) { Text("Already have a gadget? Set it up") }
    }
}
