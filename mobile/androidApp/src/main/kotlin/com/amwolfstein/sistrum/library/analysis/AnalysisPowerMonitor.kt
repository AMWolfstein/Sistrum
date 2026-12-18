package com.amwolfstein.sistrum.library.analysis

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.PowerManager

/**
 * D-16 Android form: reports whether analysis should wait because battery
 * saver is on or the device is at or above severe thermal status. Both
 * callbacks arrive on the main thread.
 */
internal class AnalysisPowerMonitor(
    context: Context,
    private val onChanged: (Boolean) -> Unit,
) : AutoCloseable {
    private val appContext = context.applicationContext
    private val power = appContext.getSystemService(PowerManager::class.java)
    private var thermalStatus = power?.currentThermalStatus ?: PowerManager.THERMAL_STATUS_NONE
    private var last: Boolean? = null

    private val receiver =
        object : BroadcastReceiver() {
            override fun onReceive(
                context: Context,
                intent: Intent,
            ) = publish()
        }
    private val thermal =
        PowerManager.OnThermalStatusChangedListener { status ->
            thermalStatus = status
            publish()
        }

    val throttled: Boolean
        get() = power != null && (power.isPowerSaveMode || thermalStatus >= PowerManager.THERMAL_STATUS_SEVERE)

    fun start() {
        appContext.registerReceiver(receiver, IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED))
        power?.addThermalStatusListener(thermal)
        publish()
    }

    @Synchronized
    private fun publish() {
        val value = throttled
        if (value == last) return
        last = value
        onChanged(value)
    }

    override fun close() {
        runCatching { appContext.unregisterReceiver(receiver) }
        power?.removeThermalStatusListener(thermal)
    }
}
