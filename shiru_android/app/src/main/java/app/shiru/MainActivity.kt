package app.shiru

import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.browser.customtabs.CustomTabColorSchemeParams
import androidx.browser.customtabs.CustomTabsIntent
import androidx.core.net.toUri
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import app.shiru.ui.Actions
import app.shiru.ui.AppViewModel
import app.shiru.ui.ShiruRoot

class MainActivity : ComponentActivity() {
    private val vm: AppViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        // On screen: fetch again (and every few minutes); leaving records the time
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) = vm.store.onStart()
            override fun onStop(owner: LifecycleOwner) = vm.store.onStop()
        })

        val actions = Actions(openLink = ::openLink, share = ::share, download = ::inBrowser)
        setContent { ShiruRoot(vm, actions) }
    }

    /** In the browser's tab inside the app (Custom Tabs), in the app's colours */
    private fun openLink(url: String) {
        val uri = url.toUri()
        if (uri.scheme == "http" || uri.scheme == "https") {
            val dark = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
            val tab = CustomTabsIntent.Builder()
                .setShowTitle(true)
                .setColorScheme(if (dark) CustomTabsIntent.COLOR_SCHEME_DARK else CustomTabsIntent.COLOR_SCHEME_LIGHT)
                .setDefaultColorSchemeParams(
                    CustomTabColorSchemeParams.Builder().setToolbarColor(if (dark) 0xFF000000.toInt() else 0xFFEDEFEE.toInt()).build(),
                )
                .build()
            try {
                tab.launchUrl(this, uri)
                return
            } catch (_: ActivityNotFoundException) {
                // No browser with Custom Tabs: any app that opens links
            }
        }
        try {
            startActivity(Intent(Intent.ACTION_VIEW, uri))
        } catch (_: ActivityNotFoundException) {
            // Nothing opens it
        }
    }

    /** In the browser itself: a download there goes through Android's installer */
    private fun inBrowser(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, url.toUri()).addCategory(Intent.CATEGORY_BROWSABLE))
        } catch (_: ActivityNotFoundException) {
            // No browser
        }
    }

    /** Android's share sheet */
    private fun share(title: String, url: String) {
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, title)
            putExtra(Intent.EXTRA_TITLE, title)
            putExtra(Intent.EXTRA_TEXT, url)
        }
        startActivity(Intent.createChooser(send, null))
    }
}
