package melox.platform

import com.sun.jna.Callback
import com.sun.jna.CallbackReference
import com.sun.jna.Library
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.NativeLong
import com.sun.jna.Pointer
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import melox.playback.PlaybackCommands
import melox.player.AudioPlayer

private const val path = "/org/mpris/MediaPlayer2"
private const val rootInterface = "org.mpris.MediaPlayer2"
private const val playerInterface = "$rootInterface.Player"
private const val propertiesInterface = "org.freedesktop.DBus.Properties"
private const val busClientFlags = 1 or 8 // AUTHENTICATION_CLIENT | MESSAGE_BUS_CONNECTION

internal object MeloXLinuxMediaSession {
    /** The Compose application owns the session even while its window is minimized or in the tray. */
    suspend fun bind(raise: () -> Unit) {
        val bridge = LinuxMediaBus.open() ?: return
        try {
            coroutineScope {
                val controls = MeloXSystemMediaControls()
                bridge.update(controls.snapshot())
                val state = launch {
                    merge(PlaybackCommands.queue.map { Unit }, AudioPlayer.currentTrack.map { Unit },
                        AudioPlayer.state.map { Unit }, AudioPlayer.positionMs.map { Unit },
                        AudioPlayer.durationMs.map { Unit }, AudioPlayer.volumeLevel.map { Unit }).conflate().collect {
                        bridge.update(controls.snapshot())
                    }
                }
                val seeks = launch {
                    PlaybackCommands.systemMediaSeekEvents.collect {
                        val snapshot = controls.snapshot()
                        if (snapshot.canSeek) bridge.seeked(snapshot.positionUs)
                    }
                }
                try {
                    for (request in bridge.requests) {
                        if (request.command == null) raise()
                        else controls.execute(request.revision, request.command)
                        bridge.update(controls.snapshot())
                    }
                } finally {
                    state.cancel()
                    seeks.cancel()
                }
            }
        } finally {
            bridge.close()
        }
    }
}

/** GIO provides authentication, message framing, validation and Properties/Introspectable. */
private class LinuxMediaBus(address: String, private val libraries: GioMediaLibraries) : AutoCloseable {
    data class Request(val revision: Long, val command: SystemMediaCommand? = null) // null is Raise.
    val requests = Channel<Request>(32)
    private val snapshot = AtomicReference(SystemMediaSnapshot())
    private val volume = AtomicReference(1f)
    private val pendingSeek = AtomicLong(-1L)
    private val closed = AtomicBoolean(false)
    private val wakeLock = Any()
    private var context: Pointer? = null

    companion object {
        fun open(): LinuxMediaBus? {
            if (!System.getProperty("os.name", "").startsWith("Linux", ignoreCase = true)) return null
            val address = System.getenv("DBUS_SESSION_BUS_ADDRESS")?.takeIf {
                (it.startsWith("unix:path=") || it.startsWith("unix:abstract=")) &&
                    it.length <= 4096 && ';' !in it
            } ?: return null // Never spawn a bus, connect over TCP, or attach to the system bus.
            return try { LinuxMediaBus(address, GioMediaLibraries()) }
            catch (_: LinkageError) { null } // Optional host GIO, no effect on in-app playback.
        }
    }

    init {
        thread(isDaemon = true, name = "MeloX-MPRIS") {
            try { serve(address) }
            catch (failure: Exception) {
                if (!closed.get()) logInfo("MeloXMpris", "Session unavailable: ${failure.javaClass.simpleName}")
            } catch (_: LinkageError) {
                // Host provides an incomplete or incompatible GIO installation.
            } finally { requests.close() }
        }
    }

    fun update(state: SystemMediaSnapshot) {
        val newVolume = AudioPlayer.volumeLevel.value.coerceIn(0f, 1f)
        val stateChanged = snapshot.getAndSet(state) != state
        val volumeChanged = volume.getAndSet(newVolume) != newVolume
        if (stateChanged || volumeChanged) wake()
    }
    fun seeked(positionUs: Long) { pendingSeek.set(positionUs); wake() }
    private fun wake() = synchronized(wakeLock) { context?.let(libraries.glib::g_main_context_wakeup); Unit }
    override fun close() { closed.set(true); requests.close(); wake() }

    private fun propertyEntries(state: SystemMediaSnapshot): Map<String, String> = mapOf(
        "PlaybackStatus" to quote(state.status.name), "Rate" to "1.0", "MinimumRate" to "1.0", "MaximumRate" to "1.0",
        "Metadata" to (state.track?.let { track ->
            dictionary(mapOf(
                "mpris:trackid" to "objectpath ${quote(requireNotNull(state.trackId))}",
                "mpris:length" to "int64 ${track.durationUs}",
                "xesam:title" to quote(track.title),
                "xesam:artist" to track.artists.joinToString(", ", "@as [", "]", transform = ::quote),
                "xesam:album" to quote(track.album))) } ?: "@a{sv} {}"),
        "Volume" to volume.get().toString(),
        "CanGoNext" to state.canGoNext.toString(), "CanGoPrevious" to state.canGoPrevious.toString(),
        "CanPlay" to state.canPlay.toString(), "CanPause" to state.canPause.toString(),
        "CanSeek" to state.canSeek.toString(), "CanControl" to "true",
    )

    private fun serve(address: String) = with(libraries) {
        val currentContext = requireNotNull(glib.g_main_context_new())
        synchronized(wakeLock) { context = currentContext }
        glib.g_main_context_push_thread_default(currentContext)
        var connection: Pointer? = null
        var node: Pointer? = null
        var owner = 0
        val registrations = ArrayList<Int>(2)
        val dispatch = GMediaMethod { _, _, _, iface, method, args, invocation, _ ->
            try {
                val current = snapshot.get()
                val command = if (iface == rootInterface && method == "Raise") null
                else when (method) {
                    "Play" -> SystemMediaCommand.Play
                    "Pause" -> SystemMediaCommand.Pause
                    "PlayPause" -> SystemMediaCommand.PlayPause
                    "Next" -> SystemMediaCommand.Next
                    "Previous" -> SystemMediaCommand.Previous
                    "Stop" -> SystemMediaCommand.Stop
                    "Seek" -> SystemMediaCommand.Seek(longArg(args, 0))
                    "SetPosition" -> SystemMediaCommand.SetPosition(stringArg(args, 0), longArg(args, 1))
                    else -> {
                        gio.g_dbus_method_invocation_return_dbus_error(invocation,
                            "org.freedesktop.DBus.Error.NotSupported", "This operation is not exposed")
                        return@GMediaMethod
                    }
                }
                if (requests.trySend(Request(current.revision, command)).isSuccess) {
                    gio.g_dbus_method_invocation_return_value(invocation, null)
                } else {
                    gio.g_dbus_method_invocation_return_dbus_error(invocation,
                        "org.freedesktop.DBus.Error.LimitsExceeded", "The media control queue is unavailable")
                }
            } catch (_: Exception) {
                gio.g_dbus_method_invocation_return_dbus_error(invocation,
                    "org.freedesktop.DBus.Error.Failed", "The media command could not be read")
            }
        }
        val getter = GMediaProperty { _, _, _, iface, name, _, _ ->
            try {
                val s = snapshot.get()
                val value = if (iface == rootInterface) when (name) {
                    "Identity" -> "'MeloX'"
                    "DesktopEntry" -> "'melox'"
                    "CanRaise" -> "true"
                    "CanQuit", "HasTrackList" -> "false"
                    "SupportedUriSchemes", "SupportedMimeTypes" -> "@as []"
                    else -> null
                } else if (name == "Position") "int64 ${s.positionUs}" else propertyEntries(s)[name]
                value?.let { glib.g_variant_parse(null, it, null, null, null) }
            } catch (_: Exception) { null }
        }
        // GDBusInterfaceVTable: three callbacks followed by eight padding pointers.
        // Keep the JNA callback references alive until GIO unregisters the objects.
        val table = Memory((11 * Native.POINTER_SIZE).toLong()).apply {
            clear()
            setPointer(0L, CallbackReference.getFunctionPointer(dispatch))
            setPointer(Native.POINTER_SIZE.toLong(), CallbackReference.getFunctionPointer(getter))
        }
        try {
            check(!closed.get())
            val bus = checkNotNull(gio.g_dbus_connection_new_for_address_sync(address, busClientFlags, null, null, null))
            connection = bus
            gio.g_dbus_connection_set_exit_on_close(bus, 0)
            val info = checkNotNull(gio.g_dbus_node_info_new_for_xml(mprisXml, null))
            node = info
            for (iface in listOf(rootInterface, playerInterface)) {
                val identifier = gio.g_dbus_connection_register_object(bus, path,
                    checkNotNull(gio.g_dbus_node_info_lookup_interface(info, iface)), table, null, null, null)
                check(identifier != 0)
                registrations += identifier
            }
            owner = gio.g_bus_own_name_on_connection(bus, "$rootInterface.melox.instance${ProcessHandle.current().pid()}",
                0, null, null, null, null)
            check(owner != 0)
            var last = emptyMap<String, String>()
            while (!closed.get() && gio.g_dbus_connection_is_closed(bus) == 0) {
                val now = propertyEntries(snapshot.get())
                val changed = now.filter { (key, value) -> value != last[key] }
                if (changed.isNotEmpty()) {
                    emit(bus, propertiesInterface, "PropertiesChanged",
                        "('$playerInterface', ${dictionary(changed)}, @as [])")
                    last = now
                }
                val position = pendingSeek.getAndSet(-1L)
                if (position >= 0L) emit(bus, playerInterface, "Seeked", "(int64 $position,)")
                glib.g_main_context_iteration(currentContext, 1)
            }
        } finally {
            if (owner != 0) gio.g_bus_unown_name(owner)
            connection?.let { bus ->
                registrations.forEach { gio.g_dbus_connection_unregister_object(bus, it) }
                gio.g_dbus_connection_close_sync(bus, null, null)
                gobject.g_object_unref(bus)
            }
            node?.let(gio::g_dbus_node_info_unref)
            table.close()
            java.lang.ref.Reference.reachabilityFence(dispatch)
            java.lang.ref.Reference.reachabilityFence(getter)
            glib.g_main_context_pop_thread_default(currentContext)
            synchronized(wakeLock) { context = null; glib.g_main_context_unref(currentContext) }
        }
    }

    private fun GioMediaLibraries.emit(connection: Pointer, iface: String, name: String, value: String) {
        val variant = glib.g_variant_parse(null, value, null, null, null) ?: return
        try { gio.g_dbus_connection_emit_signal(connection, null, path, iface, name, variant, null) }
        finally { glib.g_variant_unref(variant) }
    }

    private fun GioMediaLibraries.longArg(args: Pointer, index: Int): Long {
        val v = glib.g_variant_get_child_value(args, NativeLong(index.toLong()))
        return try { glib.g_variant_get_int64(v) } finally { glib.g_variant_unref(v) }
    }

    private fun GioMediaLibraries.stringArg(args: Pointer, index: Int): String {
        val v = glib.g_variant_get_child_value(args, NativeLong(index.toLong()))
        return try { glib.g_variant_get_string(v, null) } finally { glib.g_variant_unref(v) }
    }
}

private fun dictionary(values: Map<String, String>): String =
    values.entries.joinToString(", ", "@a{sv} {", "}") { (key, value) -> "${quote(key)}: <$value>" }

private fun quote(value: String): String =
    "'" + value.replace("\\", "\\\\").replace("'", "\\'") + "'"

private class GioMediaLibraries {
    private val encoding = mapOf(Library.OPTION_STRING_ENCODING to "UTF-8")
    val gio: MediaGio = Native.load("gio-2.0", MediaGio::class.java, encoding)
    val glib: MediaGlib = Native.load("glib-2.0", MediaGlib::class.java, encoding)
    val gobject: MediaGobject = Native.load("gobject-2.0", MediaGobject::class.java, encoding)
}

internal fun interface GMediaMethod : Callback {
    fun invoke(connection: Pointer, sender: String?, path: String, iface: String, method: String,
        args: Pointer, invocation: Pointer, userData: Pointer?)
}
internal fun interface GMediaProperty : Callback {
    fun invoke(connection: Pointer, sender: String?, path: String, iface: String, name: String,
        error: Pointer?, userData: Pointer?): Pointer?
}
internal interface MediaGlib : Library {
    fun g_main_context_new(): Pointer?
    fun g_main_context_push_thread_default(ctx: Pointer)
    fun g_main_context_pop_thread_default(ctx: Pointer)
    fun g_main_context_iteration(ctx: Pointer, mayBlock: Int): Int
    fun g_main_context_wakeup(ctx: Pointer)
    fun g_main_context_unref(ctx: Pointer)
    fun g_variant_parse(type: Pointer?, value: String, limit: Pointer?, end: Pointer?, error: Pointer?): Pointer?
    fun g_variant_get_child_value(variant: Pointer, index: NativeLong): Pointer
    fun g_variant_get_int64(variant: Pointer): Long
    fun g_variant_get_string(variant: Pointer, length: Pointer?): String
    fun g_variant_unref(variant: Pointer)
}
internal interface MediaGobject : Library { fun g_object_unref(obj: Pointer) }
internal interface MediaGio : Library {
    fun g_dbus_connection_new_for_address_sync(address: String, flags: Int, observer: Pointer?, cancellable: Pointer?, error: Pointer?): Pointer?
    fun g_dbus_connection_set_exit_on_close(connection: Pointer, exitOnClose: Int)
    fun g_dbus_connection_is_closed(connection: Pointer): Int
    fun g_dbus_connection_close_sync(connection: Pointer, cancellable: Pointer?, error: Pointer?): Int
    fun g_dbus_node_info_new_for_xml(xml: String, error: Pointer?): Pointer?
    fun g_dbus_node_info_lookup_interface(node: Pointer, name: String): Pointer?
    fun g_dbus_node_info_unref(node: Pointer)
    fun g_dbus_connection_register_object(connection: Pointer, path: String, iface: Pointer, table: Pointer,
        userData: Pointer?, destroy: Pointer?, error: Pointer?): Int
    fun g_dbus_connection_unregister_object(connection: Pointer, id: Int): Int
    fun g_bus_own_name_on_connection(connection: Pointer, name: String, flags: Int,
        acquired: Pointer?, lost: Pointer?, userData: Pointer?, destroy: Pointer?): Int
    fun g_bus_unown_name(id: Int)
    fun g_dbus_connection_emit_signal(connection: Pointer, destination: String?, path: String,
        iface: String, name: String, parameters: Pointer, error: Pointer?): Int
    fun g_dbus_method_invocation_return_value(invocation: Pointer, value: Pointer?)
    fun g_dbus_method_invocation_return_dbus_error(invocation: Pointer, name: String, description: String)
}

private val mprisXml = """
    <node>
      <interface name="$rootInterface">
        <method name="Raise"/><method name="Quit"/>
        <property name="CanQuit" type="b" access="read"/>
        <property name="CanRaise" type="b" access="read"/>
        <property name="HasTrackList" type="b" access="read"/>
        <property name="Identity" type="s" access="read"/>
        <property name="DesktopEntry" type="s" access="read"/>
        <property name="SupportedUriSchemes" type="as" access="read"/>
        <property name="SupportedMimeTypes" type="as" access="read"/>
      </interface>
      <interface name="$playerInterface">
        <method name="Next"/><method name="Previous"/><method name="Pause"/>
        <method name="PlayPause"/><method name="Stop"/><method name="Play"/>
        <method name="Seek"><arg name="Offset" type="x" direction="in"/></method>
        <method name="SetPosition"><arg name="TrackId" type="o" direction="in"/><arg name="Position" type="x" direction="in"/></method>
        <method name="OpenUri"><arg name="Uri" type="s" direction="in"/></method>
        <signal name="Seeked"><arg name="Position" type="x"/></signal>
        <property name="PlaybackStatus" type="s" access="read"/>
        <property name="Rate" type="d" access="read"/>
        <property name="Metadata" type="a{sv}" access="read"/>
        <property name="Volume" type="d" access="read"/>
        <property name="Position" type="x" access="read"><annotation name="org.freedesktop.DBus.Property.EmitsChangedSignal" value="false"/></property>
        <property name="MinimumRate" type="d" access="read"/>
        <property name="MaximumRate" type="d" access="read"/>
        <property name="CanGoNext" type="b" access="read"/>
        <property name="CanGoPrevious" type="b" access="read"/>
        <property name="CanPlay" type="b" access="read"/>
        <property name="CanPause" type="b" access="read"/>
        <property name="CanSeek" type="b" access="read"/>
        <property name="CanControl" type="b" access="read"/>
      </interface>
    </node>
""".trimIndent()
