package ai.impo.ui

import ai.impo.data.TextSize
import ai.impo.data.TextSizeStore
import android.app.LocaleManager
import android.content.Context
import android.os.Build
import android.os.LocaleList
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.rules.ExternalResource

class EnglishApp : ExternalResource() {
    private val context: Context get() = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
    private var locales: LocaleList? = null
    private var textSize: TextSize? = null

    override fun before() {
        textSize = TextSizeStore.choice(context)
        TextSizeStore.save(context, TextSize.Standard)
        if (Build.VERSION.SDK_INT >= 33) {
            val manager = context.getSystemService(LocaleManager::class.java)
            locales = manager.applicationLocales
            manager.applicationLocales = LocaleList.forLanguageTags(LANGUAGE)
        }
        val deadline = SystemClock.uptimeMillis() + 10_000
        while (current() != LANGUAGE) {
            check(SystemClock.uptimeMillis() < deadline) {
                "The app shows ${current()}, and these tests read en-US text. Below Android 13, set the device language to English (United States)."
            }
            SystemClock.sleep(50)
        }
    }

    override fun after() {
        if (Build.VERSION.SDK_INT >= 33) locales?.let { context.getSystemService(LocaleManager::class.java).applicationLocales = it }
        textSize?.let { TextSizeStore.save(context, it) }
    }

    private fun current(): String = context.resources.configuration.locales[0].toLanguageTag()

    private companion object { const val LANGUAGE = "en-US" }
}
