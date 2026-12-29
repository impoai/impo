package ai.impo.ui

import ai.impo.R
import ai.impo.appString
import android.content.Context
import android.view.View
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.platform.ComposeView
import com.amap.agenui.render.component.A2UIComponent

/** Fill gaps in the released SDK icon map with the shared native Lucide assets. */
class GeneratedIconComponent(id: String) : A2UIComponent(id, "Icon") {
    companion object { var dark by mutableStateOf(false) }
    private var host: ComposeView? = null
    private var name by mutableStateOf("")
    private var label by mutableStateOf<String?>(null)
    private var tint by mutableStateOf(Color.Unspecified)
    override fun onCreateView(context: Context): View = ComposeView(context).also { view ->
        host = view
        onUpdateProperties(properties)
        view.setContent {
            val vector = when (name) {
                "accountCircle" -> ImpoIcons.CircleUserRound
                "add" -> ImpoIcons.Plus
                "arrowBack" -> ImpoIcons.ArrowLeft
                "arrowForward" -> ImpoIcons.ArrowRight
                "attachFile" -> ImpoIcons.Paperclip
                "calendarToday" -> ImpoIcons.CalendarDays
                "call" -> ImpoIcons.Phone
                "camera" -> ImpoIcons.Camera
                "check" -> ImpoIcons.Check
                "close" -> ImpoIcons.X
                "delete" -> ImpoIcons.Trash2
                "download" -> ImpoIcons.Download
                "edit" -> ImpoIcons.Pencil
                "event" -> ImpoIcons.Calendar
                "error" -> ImpoIcons.CircleAlert
                "fastForward" -> ImpoIcons.FastForward
                "favorite" -> ImpoIcons.Heart
                "favoriteOff" -> ImpoIcons.HeartOff
                "folder" -> ImpoIcons.Folder
                "help" -> ImpoIcons.CircleHelp
                "home" -> ImpoIcons.House
                "info" -> ImpoIcons.Info
                "locationOn" -> ImpoIcons.MapPin
                "lock" -> ImpoIcons.Lock
                "lockOpen" -> ImpoIcons.LockOpen
                "mail" -> ImpoIcons.Mail
                "menu" -> ImpoIcons.Menu
                "moreVert" -> ImpoIcons.EllipsisVertical
                "moreHoriz" -> ImpoIcons.Ellipsis
                "notificationsOff" -> ImpoIcons.BellOff
                "notifications" -> ImpoIcons.Bell
                "pause" -> ImpoIcons.Pause
                "payment" -> ImpoIcons.CreditCard
                "person" -> ImpoIcons.User
                "phone" -> ImpoIcons.Phone
                "photo" -> ImpoIcons.Image
                "play" -> ImpoIcons.Play
                "print" -> ImpoIcons.Printer
                "refresh" -> ImpoIcons.RefreshCw
                "rewind" -> ImpoIcons.Rewind
                "search" -> ImpoIcons.Search
                "send" -> ImpoIcons.Send
                "settings" -> ImpoIcons.Settings
                "share" -> ImpoIcons.Share2
                "shoppingCart" -> ImpoIcons.ShoppingCart
                "skipNext" -> ImpoIcons.SkipForward
                "skipPrevious" -> ImpoIcons.SkipBack
                "star" -> ImpoIcons.Star
                "starHalf" -> ImpoIcons.StarHalf
                "starOff" -> ImpoIcons.StarOff
                "stop" -> ImpoIcons.Square
                "upload" -> ImpoIcons.Upload
                "visibility" -> ImpoIcons.Eye
                "visibilityOff" -> ImpoIcons.EyeOff
                "volumeDown" -> ImpoIcons.Volume1
                "volumeMute" -> ImpoIcons.VolumeX
                "volumeOff" -> ImpoIcons.VolumeX
                "volumeUp" -> ImpoIcons.Volume2
                "warning" -> ImpoIcons.TriangleAlert
                else -> ImpoIcons.CircleHelp
            }
            val color = if (tint != Color.Unspecified) tint else if (dark) Color.White else Color.Black
            Image(vector, contentDescription = label, modifier = Modifier.fillMaxSize(), colorFilter = ColorFilter.tint(color))
        }
    }
    override fun onUpdateProperties(changedProps: MutableMap<String, Any>?) {
        name = properties["name"] as? String ?: ""
        label = (properties["accessibility"] as? Map<*, *>)?.get("label") as? String
        tint = ((properties["styles"] as? Map<*, *>)?.get("color") as? String)?.let {
            runCatching { Color(android.graphics.Color.parseColor(it)) }.getOrNull()
        } ?: Color.Unspecified
    }
    override fun onDestroy() { host?.disposeComposition(); host = null }
}
