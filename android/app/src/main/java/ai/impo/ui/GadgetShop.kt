package ai.impo.ui

import ai.impo.R
import ai.impo.client.GadgetShopProduct
import ai.impo.data.GadgetShopStore
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

@Composable internal fun rememberGadgetShopProducts(): List<GadgetShopProduct> {
    val catalog by GadgetShopStore.kept.collectAsState()
    return GadgetShopStore.products(catalog)
}

@Composable internal fun GadgetShopRefresh(key: Any?, olderThanSeconds: Long, enabled: Boolean = true) {
    val context = LocalContext.current
    LaunchedEffect(key, enabled) { if (enabled) GadgetShopStore.refresh(context, olderThanSeconds) }
}

internal fun openShopLink(context: Context, url: String) {
    val uri = Uri.parse(url)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        val app = Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REQUIRE_NON_BROWSER)
        try { context.startActivity(app); return } catch (_: ActivityNotFoundException) { }
    }
    runCatching { openWeb(context, url) }
}

private fun openInWeChat(context: Context, link: String): Boolean = try {
    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(link)).setPackage("com.tencent.mm").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    true
} catch (_: ActivityNotFoundException) { false } catch (_: SecurityException) { false }

@Composable internal fun GadgetShopOffer(products: List<GadgetShopProduct>, modifier: Modifier = Modifier) {
    if (products.isEmpty()) return
    val only = products.singleOrNull()
    GadgetShopSection(products, modifier, if (only == null) stringResource(R.string.gadget_shop_offer) else stringResource(R.string.gadget_shop_offer_1, only.name))
}

@Composable internal fun GadgetShopSection(products: List<GadgetShopProduct>, modifier: Modifier = Modifier, title: String = stringResource(R.string.gadget_shop_official)) {
    val context = LocalContext.current
    val haptics = rememberHaptics()
    val scope = rememberCoroutineScope()
    var opening by remember { mutableStateOf<String?>(null) }
    fun buy(product: GadgetShopProduct) {
        haptics.tap()
        val address = product.openlink ?: return openShopLink(context, product.url)
        opening = product.id
        scope.launch {
            try {
                val link = GadgetShopStore.openlink(address)
                if (link == null || !openInWeChat(context, link)) openShopLink(context, product.url)
            } finally { opening = null }
        }
    }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Eyebrow(title)
        Column(Modifier.fillMaxWidth().impoReadingCard().padding(4.dp)) {
            products.forEachIndexed { index, product ->
                if (index > 0) HorizontalDivider(color = Border, thickness = 0.5.dp, modifier = Modifier.padding(horizontal = 12.dp))
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp))
                    .clickable(enabled = opening == null, role = Role.Button) { buy(product) }
                    .semantics(mergeDescendants = true) { }.padding(12.dp).testTag("gadgets.shop.${product.id}"),
                    horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    GadgetShopPicture(product.image, Modifier.size(88.dp).clip(RoundedCornerShape(14.dp)))
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(product.name, style = MaterialTheme.typography.titleMedium, color = Ink)
                        if (product.summary.isNotEmpty()) Text(product.summary, style = MaterialTheme.typography.bodySmall, color = Muted,
                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                        if (product.price.isNotEmpty()) Text(product.price, style = MaterialTheme.typography.titleMedium, color = LocalImpoColors.current.forest)
                        if (product.seller.isNotEmpty()) Text(product.seller, style = MaterialTheme.typography.labelMedium, color = Muted,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    if (opening == product.id) ImpoLoadingIndicator(Modifier.size(18.dp), "")
                    else Icon(ImpoIcons.ArrowUpRight, null, Modifier.size(14.dp), tint = QuietIcon)
                }
            }
        }
    }
}

@Composable private fun GadgetShopPicture(url: String, modifier: Modifier) {
    val context = LocalContext.current
    val revision by GadgetShopStore.revision.collectAsState()
    LaunchedEffect(url) { GadgetShopStore.loadPicture(context, url) }
    val picture = remember(url, revision) { GadgetShopStore.picture(url) }
    Box(modifier.background(LocalImpoColors.current.accentMuted)) {
        picture?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
    }
}
