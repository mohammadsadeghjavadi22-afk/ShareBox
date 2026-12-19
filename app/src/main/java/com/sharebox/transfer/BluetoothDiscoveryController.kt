package com.sharebox.transfer

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat

/** Classic Bluetooth discovery helper. Discovery only; file transfer stays on the selected network transport. */
class BluetoothDiscoveryController(
    context: Context,
    private val listener: Listener
) {
    interface Listener {
        fun onDeviceFound(address: String, name: String)
        fun onDiscoveryFinished()
        fun onError(message: String)
    }

    private val app = context.applicationContext
    private val adapter: BluetoothAdapter? = BluetoothAdapter.getDefaultAdapter()
    @Volatile private var registered = false
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                BluetoothDevice.ACTION_FOUND -> {
                    val device = if (Build.VERSION.SDK_INT >= 33)
                        intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
                    else @Suppress("DEPRECATION") intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
                    if (device != null) {
                        try { listener.onDeviceFound(device.address, device.name ?: "دستگاه بلوتوث") }
                        catch (_: SecurityException) { listener.onError("مجوز شناسایی بلوتوث داده نشده است.") }
                    }
                }
                BluetoothAdapter.ACTION_DISCOVERY_FINISHED -> listener.onDiscoveryFinished()
            }
        }
    }

    fun start() {
        val permission = if (Build.VERSION.SDK_INT >= 31) Manifest.permission.BLUETOOTH_SCAN else Manifest.permission.ACCESS_FINE_LOCATION
        if (ContextCompat.checkSelfPermission(app, permission) != PackageManager.PERMISSION_GRANTED) {
            listener.onError("برای جست‌وجوی بلوتوث، مجوز BLUETOOTH_SCAN لازم است."); return
        }
        val bt = adapter ?: run { listener.onError("این دستگاه بلوتوث ندارد."); return }
        try {
            if (!bt.isEnabled) { listener.onError("بلوتوث خاموش است؛ آن را از تنظیمات گوشی روشن کن."); return }
            if (!registered) {
                val filter = IntentFilter().apply { addAction(BluetoothDevice.ACTION_FOUND); addAction(BluetoothAdapter.ACTION_DISCOVERY_FINISHED) }
                if (Build.VERSION.SDK_INT >= 33) app.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED) else @Suppress("DEPRECATION") app.registerReceiver(receiver, filter)
                registered = true
            }
            if (bt.isDiscovering) bt.cancelDiscovery()
            bt.startDiscovery()
        } catch (e: SecurityException) { listener.onError("مجوز بلوتوث کافی نیست.") }
        catch (e: Exception) { listener.onError("جست‌وجوی بلوتوث ناموفق بود: ${e.localizedMessage}") }
    }

    fun stop() {
        try { adapter?.cancelDiscovery() } catch (_: Exception) { }
        if (registered) try { app.unregisterReceiver(receiver) } catch (_: Exception) { } finally { registered = false }
    }
}
