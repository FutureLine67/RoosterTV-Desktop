package com.nuvio.app.connect

import com.nuvio.app.connect.receiver.ConnectReceiverRuntime
import com.nuvio.app.connect.receiver.DesktopAirPlayReceiver
import com.nuvio.app.core.ui.NuvioToastController
import java.awt.BorderLayout
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.GridLayout
import java.util.concurrent.atomic.AtomicBoolean
import javax.swing.BorderFactory
import javax.swing.DefaultListModel
import javax.swing.JButton
import javax.swing.JFrame
import javax.swing.JLabel
import javax.swing.JList
import javax.swing.JOptionPane
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.JSpinner
import javax.swing.JTextField
import javax.swing.ListSelectionModel
import javax.swing.SpinnerNumberModel
import javax.swing.SwingUtilities
import javax.swing.Timer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Native desktop chooser and remote. No browser, local HTTP server or shell commands. */
object DesktopNativeCast {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val worker: NativeCastProcess by lazy {
        NativeCastProcess { event -> onUi {
            if (worker.isCurrentEvent(event)) {
                if (event.string("event") == "closed") { active = false; connected = false }
                message.text = event.string("message") ?: "Native casting service stopped."
                updateButtons()
            }
        } }
    }
    @Volatile private var active = false
    @Volatile private var connected = false
    private var busy = false
    private var protocol = "cast"
    private var request: ConnectCastRequest? = null
    private var confirmedUrl: String? = null
    private var loadedUrl: String? = null
    private var frame: JFrame? = null
    private val devices = DefaultListModel<Device>()
    private val deviceList = JList(devices)
    private val message = JLabel("Choose a receiver on your local network.")
    private val progress = JLabel(" ")
    private val refresh = JButton("Refresh devices")
    private val host = JTextField(15)
    private val send = JButton("Connect and play")
    private val play = JButton("Play")
    private val pause = JButton("Pause")
    private val stop = JButton("Stop")
    private val disconnectButton = JButton("Disconnect")
    private val seek = JButton("Seek")
    private val seconds = JSpinner(SpinnerNumberModel(0.0, 0.0, null, 10.0))
    private val polling = AtomicBoolean()

    fun isActive(): Boolean = active

    fun open(route: String, media: ConnectCastRequest): Boolean {
        if (!NativeCastProcess.isAvailable()) return false
        if (DesktopAirPlayReceiver.state.value.active || ConnectReceiverRuntime.state.value.activeSession != null || ConnectRuntime.handoffActive()) {
            NuvioToastController.show("End the current receiver or Connect handoff session before starting native casting.")
            return false
        }
        onUi {
            if (busy) {
                frame?.isVisible = true
                frame?.toFront()
                return@onUi
            }
            if ((active || busy) && protocol != route) {
                message.text = "Disconnect the current receiver before switching casting protocols."
                frame?.isVisible = true
                frame?.toFront()
                return@onUi
            }
            protocol = route
            request = media
            ensureWindow()
            frame!!.title = "Rooster TV — ${if (route == "cast") "Chromecast" else "AirPlay"}"
            frame!!.isVisible = true
            frame!!.toFront()
            if (!active) discover()
        }
        return true
    }

    fun disconnect() = onUi {
        operation {
            worker.request("disconnect")
            onUi {
                active = false; connected = false; confirmedUrl = null; loadedUrl = null
                message.text = "Disconnected. Chromecast playback may continue; use Stop before Disconnect to end it."
                updateButtons()
            }
        }
    }

    private fun ensureWindow() {
        if (frame != null) return
        val window = JFrame()
        frame = window
        window.defaultCloseOperation = JFrame.HIDE_ON_CLOSE
        val content = JPanel(BorderLayout(10, 10))
        content.border = BorderFactory.createEmptyBorder(16, 16, 16, 16)
        val header = JPanel(GridLayout(0, 1, 4, 4))
        header.add(JLabel("Send the current stream to a device on the same network."))
        header.add(JLabel("AirPlay pairing is kept until Rooster TV closes."))
        content.add(header, BorderLayout.NORTH)
        deviceList.selectionMode = ListSelectionModel.SINGLE_SELECTION
        content.add(JScrollPane(deviceList).apply { preferredSize = Dimension(580, 175) }, BorderLayout.CENTER)
        val footer = JPanel(GridLayout(0, 1, 4, 4))
        footer.add(JPanel(FlowLayout(FlowLayout.LEFT)).apply { add(JLabel("Cast IP (optional)")); add(host); add(refresh); add(send) })
        footer.add(JPanel(FlowLayout(FlowLayout.LEFT)).apply { add(play); add(pause); add(stop); add(disconnectButton) })
        footer.add(JPanel(FlowLayout(FlowLayout.LEFT)).apply { add(JLabel("Position (seconds)")); add(seconds); add(seek) })
        footer.add(progress)
        footer.add(message)
        content.add(footer, BorderLayout.SOUTH)
        window.contentPane = content
        refresh.addActionListener { discover() }
        send.addActionListener { connectSelected() }
        play.addActionListener { command("play") }
        pause.addActionListener { command("pause") }
        stop.addActionListener { command("stop") }
        seek.addActionListener { command("seek", (seconds.value as Number).toDouble()) }
        disconnectButton.addActionListener { disconnect() }
        deviceList.addListSelectionListener { updateButtons() }
        Timer(2000) { poll() }.start()
        Runtime.getRuntime().addShutdownHook(Thread { worker.close() })
        window.pack()
        window.setLocationRelativeTo(null)
        updateButtons()
    }

    private fun discover() = operation {
        onUi { message.text = "Looking for receivers…" }
        val fields = mutableMapOf<String, JsonElement>("protocol" to JsonPrimitive(protocol))
        val manualHost = host.text.trim()
        if (protocol == "cast" && manualHost.isNotEmpty()) fields["hosts"] = JsonArray(listOf(JsonPrimitive(manualHost)))
        val reply = worker.request("discover", fields)
        onUi {
            devices.clear()
            (reply["devices"] as? JsonArray)?.forEach { item ->
                val value = item.jsonObject
                devices.addElement(Device(value.string("id").orEmpty(), value.string("name") ?: "Receiver"))
            }
            message.text = if (devices.isEmpty) "No receivers found. Check the network and allow local-network discovery." else "Choose a receiver, then Connect and play."
            if (devices.size() == 1) deviceList.selectedIndex = 0
            updateButtons()
        }
    }

    private fun connectSelected() {
        if (DesktopAirPlayReceiver.state.value.active || ConnectReceiverRuntime.state.value.activeSession != null || ConnectRuntime.handoffActive()) {
            message.text = "End the current receiver or Connect handoff session before starting native casting."
            return
        }
        val selected = deviceList.selectedValue ?: return
        operation {
            active = true
            val reply = worker.request("connect", mapOf("protocol" to JsonPrimitive(protocol), "deviceId" to JsonPrimitive(selected.id)))
            if (reply["pairing"]?.jsonPrimitive?.booleanOrNull == true) {
                onUi { busy = false; updateButtons(); promptPin(reply) }
            } else loadMedia()
        }
    }

    private fun promptPin(reply: JsonObject) {
        val display = reply.string("displayPin")
        val pin = if (display != null) {
            val choice = JOptionPane.showConfirmDialog(frame, "Enter $display on the receiver, then choose OK.", "AirPlay pairing", JOptionPane.OK_CANCEL_OPTION)
            if (choice == JOptionPane.OK_OPTION) "" else null
        } else {
            JOptionPane.showInputDialog(frame, "Enter the PIN shown on ${reply.string("name") ?: "the receiver"}:", "AirPlay pairing", JOptionPane.PLAIN_MESSAGE)
        }
        if (pin == null) { disconnect(); return }
        operation {
            worker.request("pair", mapOf("pin" to JsonPrimitive(pin.trim())))
            loadMedia()
        }
    }

    private suspend fun loadMedia() {
        val media = request ?: error("Start a stream before sending it to a receiver.")
        connected = true
        confirmedUrl = null
        worker.request("load", mapOf("media" to JsonObject(mapOf(
            "url" to JsonPrimitive(media.url), "mimeType" to JsonPrimitive(media.mimeType),
            "title" to JsonPrimitive(media.title), "isLive" to JsonPrimitive(media.isLive),
            "startPositionMs" to JsonPrimitive(media.startPositionMs),
        ))))
        loadedUrl = media.url
        onUi { message.text = "Waiting for receiver playback…"; updateButtons() }
    }

    private fun command(action: String, value: Double? = null) = operation {
        worker.request(action, value?.let { mapOf("value" to JsonPrimitive(it)) } ?: emptyMap())
        onUi { message.text = "Command sent." }
    }

    private fun poll() {
        if (!connected || busy || !polling.compareAndSet(false, true)) return
        scope.launch {
            try {
                val result = worker.request("status")
                onUi {
                    val position = result["position"]?.jsonPrimitive?.doubleOrNull?.toLong() ?: 0
                    progress.text = "${result.string("name") ?: "Receiver"}: ${result.string("state") ?: "unknown"} · ${position}s"
                    if (result["connected"]?.jsonPrimitive?.booleanOrNull == false) {
                        connected = false
                        message.text = "Connection lost. Reconnect or disconnect this session."
                        updateButtons()
                    }
                    if (result["playingOurMedia"]?.jsonPrimitive?.booleanOrNull == true) {
                        val url = loadedUrl
                        if (url != null && confirmedUrl != url) {
                            confirmedUrl = url
                            ConnectLocalPlaybackGate.pauseForNativeCast?.invoke(url)
                        }
                        message.text = "Playing on the receiver. Closing this window keeps the session available."
                    } else if (result.string("state") == "playing") {
                        message.text = "The receiver is playing, but its media identity is unconfirmed."
                    }
                }
            } catch (error: Exception) {
                onUi { message.text = error.message ?: "Could not read receiver status." }
            } finally { polling.set(false) }
        }
    }

    private fun operation(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        updateButtons()
        scope.launch {
            try { block() } catch (error: Exception) {
                if (!connected) active = false
                onUi { message.text = error.message ?: "The receiver could not complete this operation." }
            } finally { onUi { busy = false; updateButtons() } }
        }
    }

    private fun updateButtons() {
        refresh.isEnabled = !busy && !active
        send.isEnabled = !busy && deviceList.selectedValue != null
        listOf(play, pause, stop).forEach { it.isEnabled = !busy && connected }
        seek.isEnabled = !busy && connected && request?.isLive != true
        disconnectButton.isEnabled = !busy && active
    }

    private data class Device(val id: String, val name: String) { override fun toString(): String = name }
    private fun JsonObject.string(name: String): String? = this[name]?.jsonPrimitive?.contentOrNull
    private fun onUi(block: () -> Unit) { if (SwingUtilities.isEventDispatchThread()) block() else SwingUtilities.invokeLater(block) }
}
