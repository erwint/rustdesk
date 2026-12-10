// ffi.kt

package ffi

import android.content.Context
import java.nio.ByteBuffer

import com.carriez.flutter_hbb.RdClipboardManager

object FFI {
    init {
        System.loadLibrary("rustdesk")
    }

    external fun init(ctx: Context)
    external fun onAppStart(ctx: Context)
    external fun setClipboardManager(clipboardManager: RdClipboardManager)
    external fun startServer(app_dir: String, home_dir: String, custom_client_config: String)
    external fun startService()
    external fun stopService()
    external fun onVideoFrameUpdate(buf: ByteBuffer)
    external fun onAudioFrameUpdate(buf: ByteBuffer)
    external fun translateLocale(localeName: String, input: String): String
    external fun refreshScreen()
    external fun closeAllSessions()
    external fun setFrameRawEnable(name: String, value: Boolean)
    external fun setCodecInfo(info: String)
    external fun getLocalOption(key: String): String
    external fun getBuildinOption(key: String): String
    external fun onClipboardUpdate(clips: ByteBuffer)
    external fun isServiceClipboardEnabled(): Boolean
    external fun setDocumentLogsEnabled(enabled: Boolean)
    /** Varelo: server, relay, key and password, written to the config in [appDir] (running service or not); returns what changed. */
    external fun applyVareloSetup(appDir: String, live: Boolean, host: String, relay: String, key: String, password: String, force: Boolean): String
    /** Varelo: this device's ID. */
    external fun getMyId(): String
    /** Varelo: "key set|none, password set|none". */
    external fun vareloSetupState(): String
    external fun setInputServiceOpen(open: Boolean)
}
