package com.shivrajtode.superflasher.engine

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.os.Build
import android.util.Log
import java.io.IOException

enum class DeviceKind(val label: String) {
    NONE("No device connected"),
    ADB("ADB device"),
    SIDELOAD("Recovery sideload"),
    FASTBOOT("Fastboot device"),
    BROM("MediaTek BROM mode"),
    EDL("Qualcomm EDL mode"),
    UNKNOWN_USB("Unknown USB device"),
}

data class UsbDeviceInfo(
    val device: UsbDevice,
    val kind: DeviceKind,
    val label: String,
) {
    val vendorId: Int get() = device.vendorId
    val productId: Int get() = device.productId
    val serial: String? get() = try { device.serialNumber } catch (e: Exception) { null }
    val displayName: String
        get() = listOfNotNull(device.manufacturerName, device.productName)
            .joinToString(" ").ifBlank { kind.label }
}

/**
 * Retry a USB bulk transfer that failed transiently (result <= 0).
 * Returns the first positive result, or the last failure. A partial
 * positive result is returned immediately so callers advance by it —
 * never resend bytes the device may already have.
 */
internal fun retryTransient(
    attempts: Int = 4,
    backoffMs: LongArray = longArrayOf(50, 150, 400),
    sleep: (Long) -> Unit = { Thread.sleep(it) },
    transfer: () -> Int,
): Int {
    var result = transfer()
    var attempt = 1
    while (result <= 0 && attempt < attempts) {
        sleep(backoffMs.getOrElse(attempt - 1) { 400L })
        result = transfer()
        attempt++
    }
    return result
}

/** Byte stream used by ADB/fastboot protocols (USB bulk or TCP). */
interface AdbLink {
    fun bulkWrite(data: ByteArray, timeoutMs: Int = 30_000): Boolean
    fun bulkRead(buffer: ByteArray, timeoutMs: Int = 10_000): Int
    /** Available bytes, empty on timeout, null on closure or an IO error. */
    fun readSome(timeoutMs: Int): ByteArray?
    fun readExact(n: Int, timeoutMs: Int = 30_000): ByteArray
    fun close()
}

/** ADB over TCP (wireless debugging connect port / adb tcpip). */
class TcpLink(host: String, port: Int, connectTimeoutMs: Int = 10_000) : AdbLink {
    private val socket = java.net.Socket()
    private val input: java.io.InputStream
    private val output: java.io.OutputStream
    @Volatile private var closedFlag = false
    init {
        socket.connect(java.net.InetSocketAddress(host, port), connectTimeoutMs)
        socket.tcpNoDelay = true
        input = socket.getInputStream()
        output = socket.getOutputStream()
    }
    override fun bulkWrite(data: ByteArray, timeoutMs: Int): Boolean {
        if (closedFlag) return false
        return try {
            output.write(data)
            output.flush()
            true
        } catch (e: Exception) { false }
    }
    override fun bulkRead(buffer: ByteArray, timeoutMs: Int): Int {
        if (closedFlag) return -1
        if (buffer.isEmpty()) return 0
        return try {
            socket.soTimeout = maxOf(1, timeoutMs)
            val n = input.read(buffer)
            if (n < 0) -1 else n
        } catch (e: java.net.SocketTimeoutException) { 0 }
        catch (e: Exception) { -1 }
    }
    override fun readSome(timeoutMs: Int): ByteArray? {
        val buffer = ByteArray(64 * 1024)
        val n = bulkRead(buffer, timeoutMs)
        return if (n < 0) null else buffer.copyOf(n)
    }
    override fun readExact(n: Int, timeoutMs: Int): ByteArray {
        val out = ByteArray(n)
        var got = 0
        val deadline = System.currentTimeMillis() + timeoutMs
        while (got < n) {
            val left = (deadline - System.currentTimeMillis()).toInt()
            if (left <= 0) throw IOException("TCP read timeout ($got/$n bytes)")
            val buf = ByteArray(n - got)
            val r = bulkRead(buf, left)
            if (r < 0) throw IOException("TCP connection closed ($got/$n bytes)")
            if (r > 0) {
                System.arraycopy(buf, 0, out, got, r)
                got += r
            }
        }
        return out
    }
    override fun close() {
        closedFlag = true
        try { socket.close() } catch (e: Exception) { /* ignore */ }
    }
}

/** One claimed USB interface with bulk in/out endpoints. Blocking IO. */
class UsbLink(
    private val connection: UsbDeviceConnection,
    private val iface: UsbInterface,
    private val epIn: UsbEndpoint,
    private val epOut: UsbEndpoint,
) : AdbLink {
    @Volatile var closed = false
        private set

    // Leftover bytes from coalesced USB packets. A single bulk transfer can
    // contain an ADB header + payload (or several fastboot replies); asking
    // the host controller for only the header size discards the rest of the
    // packet and desyncs the stream, which showed up as endless loading.
    private var pending: ByteArray = ByteArray(0)
    private var pendingPos: Int = 0

    override fun bulkWrite(data: ByteArray, timeoutMs: Int): Boolean {
        // Split into <=16 KiB transfers: usbfs bulk URBs are capped at
        // MAX_USBFS_BUFFER_SIZE (16384) on many kernels (e.g. MTK 4.19);
        // one oversized bulkTransfer returns -1 instantly, which killed
        // every large sync-push DATA frame while small shell writes worked.
        var sent = 0
        while (sent < data.size) {
            if (closed) return false
            val piece = minOf(MAX_USB_TRANSFER, data.size - sent)
            val offset = sent
            // Transient bulk errors (host-controller hiccups under load)
            // killed non-root sideloads mid-transfer; retry the same
            // piece a few times before declaring the link dead.
            val n = retryTransient {
                if (closed) -1 else connection.bulkTransfer(epOut, data, offset, piece, timeoutMs)
            }
            if (n <= 0) {
                Log.w(TAG, "bulkWrite failed at $sent/${data.size} bytes (piece=$piece, result=$n)")
                return false
            }
            sent += n
        }
        return true
    }

    /** Single bulk read; returns bytes read, 0 on timeout, -1 on error. */
    override fun bulkRead(buffer: ByteArray, timeoutMs: Int): Int {
        if (closed) return -1
        if (buffer.isEmpty()) return 0
        if (pendingPos < pending.size) {
            val take = minOf(buffer.size, pending.size - pendingPos)
            System.arraycopy(pending, pendingPos, buffer, 0, take)
            pendingPos += take
            if (pendingPos >= pending.size) { pending = ByteArray(0); pendingPos = 0 }
            return take
        }
        val chunk = readSome(timeoutMs) ?: return -1
        val take = minOf(buffer.size, chunk.size)
        System.arraycopy(chunk, 0, buffer, 0, take)
        if (chunk.size > take) {
            pending = chunk.copyOfRange(take, chunk.size)
            pendingPos = 0
        }
        return take
    }

    override fun readSome(timeoutMs: Int): ByteArray? {
        if (closed) return null
        if (pendingPos < pending.size) {
            val bytes = pending.copyOfRange(pendingPos, pending.size)
            pending = ByteArray(0)
            pendingPos = 0
            return bytes
        }
        val chunk = ByteArray(MAX_USB_TRANSFER)
        val timeout = maxOf(1, timeoutMs)
        // An early -1 can be a transient host-controller error, not a
        // disconnect: retry a few times inside the caller's budget
        // before reporting the link closed (reader death = op death).
        var attempt = 0
        while (true) {
            val started = System.nanoTime()
            val n = try {
                val count = connection.bulkTransfer(epIn, chunk, chunk.size, timeout)
                if (closed || connection.fileDescriptor < 0) return null
                count
            } catch (e: Exception) {
                return null
            }
            if (n >= 0) return chunk.copyOf(n)
            // Android reports both timeouts and errors as -1; a failure
            // after ~the full timeout is a plain timeout (empty).
            val elapsedMs = (System.nanoTime() - started) / 1_000_000
            if (elapsedMs >= maxOf(1, timeout - 5)) return ByteArray(0)
            attempt++
            if (attempt >= 4 || closed) return null
            try { Thread.sleep(50L * attempt) } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                return null
            }
        }
    }

    override fun readExact(n: Int, timeoutMs: Int): ByteArray {
        val out = ByteArray(n)
        var got = 0
        val deadline = System.currentTimeMillis() + timeoutMs
        while (got < n) {
            val buf = ByteArray(n - got)
            val left = (deadline - System.currentTimeMillis()).toInt()
            if (left <= 0) throw IOException("USB read timeout ($got/$n bytes)")
            val r = bulkRead(buf, left)
            if (r < 0) throw IOException("USB connection closed ($got/$n bytes)")
            if (r > 0) {
                System.arraycopy(buf, 0, out, got, r)
                got += r
            }
        }
        return out
    }

    override fun close() {
        closed = true
        try { connection.releaseInterface(iface) } catch (e: Exception) { Log.w(TAG, "release", e) }
        try { connection.close() } catch (e: Exception) { Log.w(TAG, "close", e) }
    }

    companion object {
        private const val TAG = "SuperFlasher"
        const val MAX_USB_TRANSFER = 16 * 1024
    }
}

/** Pure interface picker (unit-tested): ADB proto 01 beats fastboot 03. */
internal fun pickInterfaceIndex(ifaces: List<Triple<Int, Int, Int>>): Int {
    for (protocol in listOf(0x01, 0x03)) {
        val i = ifaces.indexOfFirst { it.first == 0xFF && it.second == 0x42 && it.third == protocol }
        if (i >= 0) return i
    }
    return -1
}

/** Single-flight gate: concurrent permission asks coalesce into one popup. */
internal class PermissionGate {
    private val pending = mutableMapOf<Int, MutableList<(Boolean) -> Unit>>()
    /** Returns true if caller must show the popup, false if queued. */
    @Synchronized fun begin(deviceId: Int, cb: (Boolean) -> Unit): Boolean {
        val list = pending[deviceId]
        return if (list == null) { pending[deviceId] = mutableListOf(cb); true }
        else { list.add(cb); false }
    }
    @Synchronized fun finish(deviceId: Int, granted: Boolean) {
        pending.remove(deviceId)?.forEach { it(granted) }
    }
    @Synchronized fun isPending(deviceId: Int) = pending.containsKey(deviceId)
}

class UsbHelper(private val context: Context) {
    companion object { private const val TAG = "SuperFlasher" }
    private val permissionGate = PermissionGate()
    /** Truthful reason the last openLink failed (for UI/log). */
    @Volatile var lastOpenError: String? = null
        private set
    private val usbManager: UsbManager? =
        context.getSystemService(Context.USB_SERVICE) as? UsbManager

    fun classify(device: UsbDevice): DeviceKind {
        if (device.vendorId == 0x0e8d && device.productId == 0x0003) return DeviceKind.BROM
        if (device.vendorId == 0x05c6 && device.productId == 0x9008) return DeviceKind.EDL
        // Recovery ADB sideload (minadbd): Google 18d1:4ee7. It only
        // serves sideload; shell probes make recovery drop USB.
        if (device.vendorId == 0x18d1 && device.productId == 0x4ee7) return DeviceKind.SIDELOAD
        for (i in 0 until device.interfaceCount) {
            val iface = device.getInterface(i)
            if (iface.interfaceClass == 0xFF && iface.interfaceSubclass == 0x42) {
                when (iface.interfaceProtocol) {
                    0x01 -> return DeviceKind.ADB
                    0x03 -> return DeviceKind.FASTBOOT
                }
            }
        }
        return DeviceKind.UNKNOWN_USB
    }

    fun listDevices(): List<UsbDeviceInfo> {
        val mgr = usbManager ?: return emptyList()
        return mgr.deviceList.values.map { dev ->
            val kind = classify(dev)
            UsbDeviceInfo(dev, kind, kind.label)
        }.sortedBy { it.kind.ordinal }
    }

    /** Best target: ADB/fastboot first, then BROM/EDL, then anything. */
    fun bestDevice(): UsbDeviceInfo? {
        val all = listDevices()
        return all.firstOrNull { it.kind == DeviceKind.ADB || it.kind == DeviceKind.FASTBOOT || it.kind == DeviceKind.SIDELOAD }
            ?: all.firstOrNull { it.kind == DeviceKind.BROM || it.kind == DeviceKind.EDL }
            ?: all.firstOrNull()
    }

    fun hasPermission(device: UsbDevice): Boolean =
        usbManager?.hasPermission(device) == true

    fun requestPermission(device: UsbDevice, onResult: (Boolean) -> Unit) {
        val mgr = usbManager ?: run { onResult(false); return }
        if (mgr.hasPermission(device)) { onResult(true); return }
        // Single-flight: Files/detector retries used to stack requestPermission
        // calls, so the system popup repeated endlessly (vc24 video).
        if (!permissionGate.begin(device.deviceId, onResult)) {
            Log.i(TAG, "USB permission already pending for ${device.deviceName}; coalesced")
            return
        }
        val action = "com.shivrajtode.superflasher.USB_PERMISSION." + device.deviceId
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context, intent: Intent) {
                if (intent.action != action) return
                try { context.unregisterReceiver(this) } catch (e: Exception) { /* already gone */ }
                // Trust hasPermission over the extra: a spoofed/stale extra
                // can never fake a grant, and a lost extra never hides one.
                val granted = mgr.hasPermission(device) ||
                    intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
                permissionGate.finish(device.deviceId, granted)
            }
        }
        val filter = IntentFilter(action)
        if (Build.VERSION.SDK_INT >= 33) {
            context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            context.registerReceiver(receiver, filter)
        }
        var flags = PendingIntent.FLAG_UPDATE_CURRENT
        if (Build.VERSION.SDK_INT >= 31) flags = flags or PendingIntent.FLAG_MUTABLE
        // Android 14+: implicit-intent PendingIntents are blocked unless the
        // creator opts in; ours is package-scoped, but declare it explicitly.
        if (Build.VERSION.SDK_INT >= 34) flags = flags or PendingIntent.FLAG_ALLOW_UNSAFE_IMPLICIT_INTENT
        val pending = PendingIntent.getBroadcast(
            context, device.deviceId, Intent(action).setPackage(context.packageName), flags,
        )
        mgr.requestPermission(device, pending)
    }

    /** Claim the ADB/fastboot interface (FF/42/01 or FF/42/03) with bulk endpoints. */
    fun openLink(device: UsbDevice): UsbLink? {
        val mgr = usbManager ?: run { lastOpenError = "USB host not available"; return null }
        if (!mgr.hasPermission(device)) {
            lastOpenError = "USB permission not granted"
            return null
        }
        val connection = mgr.openDevice(device)
            ?: run { lastOpenError = "openDevice returned null (permission/device gone)"; return null }
        val dump = (0 until device.interfaceCount).joinToString(", ") { i ->
            val f = device.getInterface(i)
            "#${f.id} class=${f.interfaceClass} sub=${f.interfaceSubclass} proto=${f.interfaceProtocol} alt=${f.alternateSetting} eps=${f.endpointCount}"
        }
        Log.i(TAG, "USB interfaces ${device.vendorId.toString(16)}:${device.productId.toString(16)}: $dump")
        // Prefer ADB protocol 01 over fastboot 03 on composite gadgets
        // (05c6:9039 also exposes diag/MTP interfaces — never claim those).
        val triples = (0 until device.interfaceCount).map { i ->
            val f = device.getInterface(i)
            Triple(f.interfaceClass, f.interfaceSubclass, f.interfaceProtocol)
        }
        val order = listOf(pickInterfaceIndex(triples)) +
            triples.indices.filter { it != pickInterfaceIndex(triples) &&
                triples[it].first == 0xFF && triples[it].second == 0x42 }
        for (idx in order) {
            if (idx < 0) continue
            val iface = device.getInterface(idx)
            var epIn: UsbEndpoint? = null
            var epOut: UsbEndpoint? = null
            for (e in 0 until iface.endpointCount) {
                val ep = iface.getEndpoint(e)
                if (ep.type != UsbConstants.USB_ENDPOINT_XFER_BULK) continue
                if (ep.direction == UsbConstants.USB_DIR_IN) epIn = ep else epOut = ep
            }
            if (epIn == null || epOut == null) continue
            var claimed = connection.claimInterface(iface, true)
            if (!claimed) {
                // Composite gadget may sit on a configuration where the ADB
                // interface cannot be claimed; select config 1 and retry once.
                for (c in 0 until device.configurationCount) {
                    val cfg = device.getConfiguration(c)
                    if (connection.setConfiguration(cfg)) {
                        claimed = connection.claimInterface(iface, true)
                        if (claimed) break
                    }
                }
            }
            if (!claimed) {
                lastOpenError = "could not claim interface #${iface.id} " +
                    "(class=${iface.interfaceClass} sub=${iface.interfaceSubclass} proto=${iface.interfaceProtocol}); " +
                    "interfaces: $dump. Another app may hold it — close other USB apps and replug."
                Log.w(TAG, "USB claim failed: $lastOpenError")
                continue
            }
            // Only select alt-setting when non-zero: SET_INTERFACE(0) resets
            // endpoints on some gadgets and drops the session.
            if (iface.alternateSetting != 0) {
                try { connection.setInterface(iface) } catch (e: Exception) { Log.w(TAG, "setInterface", e) }
            }
            lastOpenError = null
            Log.i(TAG, "USB link claimed iface=${iface.id} alt=${iface.alternateSetting} " +
                "proto=${iface.interfaceProtocol} epIn=0x${epIn.address.toString(16)}/${epIn.maxPacketSize} " +
                "epOut=0x${epOut.address.toString(16)}/${epOut.maxPacketSize}")
            return UsbLink(connection, iface, epIn, epOut)
        }
        if (lastOpenError == null) lastOpenError = "no ADB/fastboot interface (FF/42) found; interfaces: $dump"
        try { connection.close() } catch (e: Exception) { /* ignore */ }
        return null
    }

    fun registerAttachDetach(onChange: () -> Unit): BroadcastReceiver =
        registerAttachDetachAction { onChange() }

    fun registerAttachDetachAction(onChange: (String) -> Unit): BroadcastReceiver {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context, intent: Intent) { onChange(intent.action ?: "") }
        }
        val filter = IntentFilter().apply {
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }
        if (Build.VERSION.SDK_INT >= 33) {
            context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            context.registerReceiver(receiver, filter)
        }
        return receiver
    }

    fun unregister(receiver: BroadcastReceiver) {
        try { context.unregisterReceiver(receiver) } catch (e: Exception) { /* ignore */ }
    }
}
