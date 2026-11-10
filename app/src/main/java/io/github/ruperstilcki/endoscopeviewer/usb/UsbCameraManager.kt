package io.github.ruperstilcki.endoscopeviewer.usb

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbManager
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Tracks attached USB video devices and handles the USB permission dialog. */
class UsbCameraManager(context: Context) {
    private val appContext = context.applicationContext
    private val usbManager = appContext.getSystemService(Context.USB_SERVICE) as UsbManager

    private val _devices = MutableStateFlow(scan())
    val devices: StateFlow<List<UsbDevice>> = _devices.asStateFlow()

    /** Emits (device, granted) after the permission dialog closes. */
    var onPermissionResult: ((UsbDevice, Boolean) -> Unit)? = null
    var onDetached: ((UsbDevice) -> Unit)? = null

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            val device = IntentCompat.getParcelableExtra(intent, UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
            when (intent.action) {
                ACTION_USB_PERMISSION -> {
                    val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
                    if (device != null) onPermissionResult?.invoke(device, granted || hasPermission(device))
                }
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> refresh()
                UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                    refresh()
                    if (device != null) onDetached?.invoke(device)
                }
            }
        }
    }

    init {
        val filter = IntentFilter().apply {
            addAction(ACTION_USB_PERMISSION)
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }
        ContextCompat.registerReceiver(appContext, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    fun refresh() {
        _devices.value = scan()
    }

    fun hasPermission(device: UsbDevice) = usbManager.hasPermission(device)

    fun requestPermission(device: UsbDevice) {
        val intent = Intent(ACTION_USB_PERMISSION).setPackage(appContext.packageName)
        // The USB service fills in extras, so the PendingIntent must be mutable on Android 12+.
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
        val pi = PendingIntent.getBroadcast(appContext, 0, intent, flags or PendingIntent.FLAG_UPDATE_CURRENT)
        usbManager.requestPermission(device, pi)
    }

    fun open(device: UsbDevice): UsbDeviceConnection? = usbManager.openDevice(device)

    fun release() {
        runCatching { appContext.unregisterReceiver(receiver) }
    }

    private fun scan(): List<UsbDevice> = usbManager.deviceList.values.filter(::isVideoDevice)

    companion object {
        private const val ACTION_USB_PERMISSION = "io.github.ruperstilcki.endoscopeviewer.USB_PERMISSION"

        fun isVideoDevice(device: UsbDevice): Boolean =
            device.deviceClass == UsbConstants.USB_CLASS_VIDEO ||
                (0 until device.interfaceCount).any { device.getInterface(it).interfaceClass == UsbConstants.USB_CLASS_VIDEO }

        fun displayName(device: UsbDevice): String {
            val name = runCatching {
                listOfNotNull(device.manufacturerName, device.productName).joinToString(" ").trim()
            }.getOrDefault("")
            return name.ifEmpty { "USB camera" }
        }

        fun idString(device: UsbDevice) = "%04X:%04X".format(device.vendorId, device.productId)
    }
}
