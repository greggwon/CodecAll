package org.wonderly.omnivox.android

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.snapshotFlow
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import org.wonderly.omnivox.HardwarePtt
import org.wonderly.omnivox.MicPermission
import org.wonderly.omnivox.Store
import org.wonderly.omnivox.SystemBack
import org.wonderly.omnivox.ui.App

class MainActivity : ComponentActivity() {
    private val askMic = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        // The listening service gains the microphone, for PTT with the screen off.
        if (granted && Model.state?.session?.isActive == true) ListenService.start(this)
    }
    private val askNotify = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Store.init(this)
        MicPermission.granted = {
            checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        }
        MicPermission.request = { askMic.launch(Manifest.permission.RECORD_AUDIO) }
        HardwarePtt.supported = true
        // UNIWA's network radios (the F400) have a PTT button.
        HardwarePtt.knownRadio = android.os.Build.MANUFACTURER.equals("UNIWA", ignoreCase = true)
        val state = Model.get()
        // Back inside the app (a channel back to the list) before leaving it.
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                SystemBack.action?.let { it(); return }
                isEnabled = false
                onBackPressedDispatcher.onBackPressed()
                isEnabled = true
            }
        })
        // While a channel is connected, the listening service keeps it going
        // with the screen closed; started (or refreshed) whenever the screen shows.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                snapshotFlow { state.session?.isActive == true }.distinctUntilChanged().collect { active ->
                    if (active) {
                        askNotifications()
                        ListenService.start(this@MainActivity)
                    }
                }
            }
        }
        enableEdgeToEdge()
        setContent { App(state) }
    }

    /** Android 13 and later hide the listening notification unless allowed; ask once. */
    private fun askNotifications() {
        if (Build.VERSION.SDK_INT < 33) return
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return
        if (Store.get(ASKED_NOTIFY) != null) return
        Store.put(ASKED_NOTIFY, "1")
        askNotify.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    /**
     * The radio's PTT broadcasts while the screen is in front, so the button
     * works (and Settings can show it) before connecting; once connected, the
     * listening service receives them too, with the screen off.
     */
    private val pttReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val action = intent.action ?: return
            when (action) {
                in ListenService.PTT_DOWN -> HardwarePtt.broadcast(action, true)
                in ListenService.PTT_UP -> HardwarePtt.broadcast(action, false)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        val filter = IntentFilter().apply { (ListenService.PTT_DOWN + ListenService.PTT_UP).forEach(::addAction) }
        ContextCompat.registerReceiver(this, pttReceiver, filter, ContextCompat.RECEIVER_EXPORTED)
    }

    override fun onStop() {
        unregisterReceiver(pttReceiver)
        super.onStop()
    }

    override fun onPause() {
        // A held PTT key's release won't reach a screen that's gone.
        HardwarePtt.releaseKey()
        super.onPause()
    }

    /** Before Compose sees it: the radio's PTT key (or the one being learned). */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val code = event.keyCode
        val learnable = code != KeyEvent.KEYCODE_BACK && code != KeyEvent.KEYCODE_HOME
        if (learnable && event.repeatCount == 0 &&
            (event.action == KeyEvent.ACTION_DOWN || event.action == KeyEvent.ACTION_UP) &&
            HardwarePtt.key(code, KeyEvent.keyCodeToString(code), event.action == KeyEvent.ACTION_DOWN)
        ) return true
        // Held PTT keys repeat: keep them from the rest of the app too.
        if (event.repeatCount > 0 && code == HardwarePtt.keyCode) return true
        return super.dispatchKeyEvent(event)
    }

    private companion object {
        const val ASKED_NOTIFY = "askedNotifications"
    }
}
