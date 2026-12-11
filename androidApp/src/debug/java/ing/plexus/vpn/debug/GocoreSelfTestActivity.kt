package ing.plexus.vpn.debug

import android.app.Activity
import android.os.Bundle
import android.util.Log
import android.widget.ScrollView
import android.widget.TextView
import java.io.File
import kotlin.concurrent.thread
import libXray.LibXray

/**
 * Spike self-test for the combined gocore runtime: proves libXray, the vkturn
 * shim and amneziawg-go run inside one Go runtime in the app process.
 *
 * Inputs are pushed with `run-as` into filesDir (`selftest-shim.json`,
 * `selftest-awg.json`); the AWG endpoint placeholder `__SHIM_ENDPOINT__` is
 * replaced with the live shim port. Output carries timings only.
 */
class GocoreSelfTestActivity : Activity() {
    private lateinit var output: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        output = TextView(this).apply { setPadding(32, 32, 32, 32); textSize = 14f }
        setContentView(ScrollView(this).apply { addView(output) })
        val target = intent.getStringExtra("target") ?: "1.1.1.1"
        thread(name = "gocore-selftest") { report(runSelfTest(target)) }
    }

    private fun runSelfTest(target: String): String {
        val lines = mutableListOf<String>()
        return try {
            lines += "libXray: " + LibXray.invoke("""{"apiVersion":3,"method":"xrayVersion","payload":{}}""")
            val shimConfig = File(filesDir, "selftest-shim.json").readText()
            val awgConfig = File(filesDir, "selftest-awg.json").readText()
            // Reflection keeps this debug-only class compiling against the official
            // libXray.aar too, where the gocore packages are absent.
            val shim = Class.forName("turnvkmobile.Turnvkmobile")
                .getMethod("startShim", String::class.java).invoke(null, shimConfig)!!
            fun call(name: String, vararg args: Any): Any? =
                shim.javaClass.methods.first { it.name == name && it.parameterCount == args.size }.invoke(shim, *args)
            try {
                if (call("waitEstablished", 20_000L) != true) {
                    lines += "FAIL shim pool did not establish"
                } else {
                    val port = call("localPort")
                    lines += "shim 127.0.0.1:$port pool ${call("established")}/${call("total")}"
                    val config = awgConfig.replace("__SHIM_ENDPOINT__", "127.0.0.1:$port")
                    lines += Class.forName("awgmobile.Awgmobile")
                        .getMethod("selfTest", String::class.java, String::class.java, Long::class.javaPrimitiveType)
                        .invoke(null, config, target, 30_000L) as String
                }
            } finally {
                call("stop")
            }
            lines.joinToString("\n")
        } catch (e: ClassNotFoundException) {
            (lines + "FAIL gocore runtime not bundled (official libXray.aar build)").joinToString("\n")
        } catch (e: Exception) {
            (lines + "FAIL ${e.javaClass.simpleName}").joinToString("\n")
        }
    }

    private fun report(text: String) {
        text.lines().forEach { Log.i(TAG, it) }
        runOnUiThread { output.text = text }
    }

    private companion object {
        const val TAG = "GocoreSelfTest"
    }
}
