package ai.impo

import android.content.Context
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions

object ImpoFirebase {
    val configured: Boolean
        get() = listOf(BuildConfig.FIREBASE_APPID, BuildConfig.FIREBASE_APIKEY, BuildConfig.FIREBASE_SENDERID, BuildConfig.FIREBASE_PROJECTID)
            .all { it.isNotBlank() }

    fun initialize(context: Context): Boolean {
        if (FirebaseApp.getApps(context).isNotEmpty()) return true
        if (!configured) return false
        FirebaseApp.initializeApp(context, FirebaseOptions.Builder()
            .setApplicationId(BuildConfig.FIREBASE_APPID).setApiKey(BuildConfig.FIREBASE_APIKEY)
            .setGcmSenderId(BuildConfig.FIREBASE_SENDERID).setProjectId(BuildConfig.FIREBASE_PROJECTID).build())
        return true
    }
}
