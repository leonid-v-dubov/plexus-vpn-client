package ing.plexus.vpn.vkturn

import org.json.JSONObject
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.Proxy

/** Reflection bridge to the combined gocore runtime (libXray + amneziawg-go +
 * vkturn shim bound by one `gomobile bind`). Official-runtime builds ship only
 * libXray.aar, so every gocore class is resolved by name and [present] gates
 * the whole feature; method signatures follow gomobile conventions (Go `int`
 * binds as Java `long`, `*Shim`/`*Tunnel` handles carry their Go methods
 * lowercased). */
object GocoreRuntime {
    val present: Boolean by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        runCatching {
            Class.forName("awgmobile.Awgmobile")
            Class.forName("turnvkmobile.Turnvkmobile")
        }.isSuccess
    }

    /** `awgmobile.GenerateKey()` — a fresh x25519 pair as base64
     *  (private, public). The private half never leaves the device. */
    fun generateKeyPair(): Pair<String, String>? {
        if (!present) return null
        val raw = invokeStatic("awgmobile.Awgmobile", "generateKey") as? String ?: return null
        val json = runCatching { JSONObject(raw) }.getOrNull() ?: return null
        val privateKey = json.optString("private").takeIf { it.isNotBlank() } ?: return null
        val publicKey = json.optString("public").takeIf { it.isNotBlank() } ?: return null
        return privateKey to publicKey
    }

    fun startShim(
        configJson: String,
        protect: (Int) -> Boolean,
        credentials: () -> String,
        onEvent: (kind: String, slot: Int, generation: Int, established: Int, total: Int) -> Unit,
    ): ShimHandle {
        val protector = proxy("turnvkmobile.SocketProtector") { name, args ->
            if (name == "protect") protect((args!!.first() as Number).toInt()) else false
        }
        val source = proxy("turnvkmobile.CredentialSource") { name, _ ->
            if (name == "credentials") credentials() else throw UnsupportedOperationException(name)
        }
        val events = proxy("turnvkmobile.EventListener") { name, args ->
            if (name == "onEvent") {
                val values = args!!
                onEvent(
                    values[0] as String,
                    (values[1] as Number).toInt(),
                    (values[2] as Number).toInt(),
                    (values[3] as Number).toInt(),
                    (values[4] as Number).toInt(),
                )
            }
            null
        }
        val shim = invokeStatic("turnvkmobile.Turnvkmobile", "start", configJson, protector, source, events)
            ?: throw IllegalStateException("turnvkmobile.start returned null")
        return ShimHandle(shim)
    }

    /** `awgmobile.StartSocks` — the AWG device on an in-memory gvisor netstack
     *  serving auth-less socks5 on a loopback port; the egress xray's socks5
     *  outbound uses in vkturn mode. Never touches the VpnService TUN fd. */
    fun startSocks(configJson: String, protect: (Int) -> Boolean): AwgSocksHandle {
        val protector = proxy("awgmobile.SocketProtector") { name, args ->
            if (name == "protect") protect((args!!.first() as Number).toInt()) else false
        }
        val handle = invokeStatic("awgmobile.Awgmobile", "startSocks", configJson, protector)
            ?: throw IllegalStateException("awgmobile.startSocks returned null")
        return AwgSocksHandle(handle)
    }

    fun startAwgTunnel(tunFd: Int, configJson: String, protect: (Int) -> Boolean): AwgTunnelHandle {
        val protector = proxy("awgmobile.SocketProtector") { name, args ->
            if (name == "protect") protect((args!!.first() as Number).toInt()) else false
        }
        val tunnel = invokeStatic("awgmobile.Awgmobile", "startTunnel", tunFd, configJson, protector)
            ?: throw IllegalStateException("awgmobile.startTunnel returned null")
        return AwgTunnelHandle(tunnel)
    }

    class ShimHandle internal constructor(private val delegate: Any) {
        fun localPort(): Int = invoke(delegate, "localPort").toInt()
        fun established(): Int = invoke(delegate, "established").toInt()
        fun total(): Int = invoke(delegate, "total").toInt()
        fun waitEstablished(timeoutMs: Long): Boolean = invoke(delegate, "waitEstablished", timeoutMs) as Boolean
        fun stop() {
            runCatching { invoke(delegate, "stop") }
        }

        private fun Any?.toInt(): Int = (this as Number).toInt()
    }

    /** gomobile binds Go `int` as Java `long`, so the socks port arrives as a
     *  Number. */
    class AwgSocksHandle internal constructor(private val delegate: Any) {
        fun port(): Int = (invoke(delegate, "port") as Number).toInt()
        fun rebind() {
            invoke(delegate, "rebind")
        }

        fun stats(): String? = invoke(delegate, "stats") as? String
        fun stop() {
            runCatching { invoke(delegate, "stop") }
        }
    }

    class AwgTunnelHandle internal constructor(private val delegate: Any) {
        fun rebind() {
            invoke(delegate, "rebind")
        }

        fun stats(): String? = invoke(delegate, "stats") as? String
        fun stop() {
            runCatching { invoke(delegate, "stop") }
        }
    }

    private fun proxy(interfaceName: String, handler: (name: String, args: Array<out Any?>?) -> Any?): Any {
        val interfaceClass = Class.forName(interfaceName)
        return Proxy.newProxyInstance(interfaceClass.classLoader, arrayOf(interfaceClass)) { instance, method, args ->
            when (method.name) {
                "toString" -> interfaceName
                "hashCode" -> System.identityHashCode(instance)
                "equals" -> args?.first() === instance
                else -> handler(method.name, args)
            }
        }
    }

    private fun invokeStatic(className: String, methodName: String, vararg args: Any?): Any? {
        val type = Class.forName(className)
        return invoke(type.methods.matching(methodName, args.size), null, *args)
    }

    private fun invoke(instance: Any, methodName: String, vararg args: Any?): Any? =
        invoke(instance.javaClass.methods.matching(methodName, args.size), instance, *args)

    private fun invoke(method: Method, instance: Any?, vararg args: Any?): Any? {
        val adapted = Array(args.size) { index -> coerce(method.parameterTypes[index], args[index]) }
        return try {
            method.invoke(instance, *adapted)
        } catch (failure: InvocationTargetException) {
            throw failure.cause ?: failure
        }
    }

    private fun Array<Method>.matching(name: String, arity: Int): Method =
        firstOrNull { it.name == name && it.parameterCount == arity }
            ?: throw NoSuchMethodException("$name/$arity")

    private fun coerce(type: Class<*>, arg: Any?): Any? = when {
        arg == null -> null
        type == java.lang.Long.TYPE && arg is Number -> arg.toLong()
        type == java.lang.Integer.TYPE && arg is Number -> arg.toInt()
        else -> arg
    }
}
