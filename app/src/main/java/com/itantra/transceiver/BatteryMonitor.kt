package com.itantra.transceiver

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.SystemClock

data class BatterySnapshot(
    val levelPercent: Int? = null,
    val chargeCounterUah: Long? = null,
    val currentNowUa: Long? = null,
    val voltageMv: Int? = null,
    val temperatureTenthsC: Int? = null,
    val isCharging: Boolean? = null,
    val sampledAtNanos: Long = 0L
) {
    val temperatureC: Double?
        get() = temperatureTenthsC?.let { it / 10.0 }
}

/**
 * Samples Android BatteryManager properties without fabricating unavailable metrics.
 * Unsupported hardware counters are represented as null.
 */
class BatteryMonitor(context: Context) {

    private val appContext = context.applicationContext
    private val batteryManager: BatteryManager? by lazy {
        appContext.getSystemService(BatteryManager::class.java)
    }

    fun sample(): BatterySnapshot {
        val bm = batteryManager
        val intent = try {
            appContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        } catch (_: Exception) {
            null
        }

        val capacityProp = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        val levelFromIntent = intent?.let {
            val level = it.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = it.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
            if (level >= 0 && scale > 0) (level * 100) / scale else null
        }
        val levelPercent = when {
            capacityProp != null && capacityProp in 0..100 -> capacityProp
            else -> levelFromIntent
        }

        val chargeProp = bm?.getLongProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER)
        val chargeCounterUah = if (chargeProp != null && chargeProp > 0L && chargeProp != Long.MIN_VALUE) {
            chargeProp
        } else {
            null
        }

        val currentProp = bm?.getLongProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)
        val currentNowUa = if (currentProp != null &&
            currentProp != Long.MIN_VALUE &&
            currentProp != Int.MIN_VALUE.toLong()
        ) {
            currentProp
        } else {
            null
        }

        val voltageRaw = intent?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, -1) ?: -1
        val voltageMv = if (voltageRaw > 0) voltageRaw else null

        val tempRaw = intent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE) ?: Int.MIN_VALUE
        val temperatureTenthsC = if (tempRaw != Int.MIN_VALUE && tempRaw > -500 && tempRaw < 1500) {
            tempRaw
        } else {
            null
        }

        val status = intent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val isCharging = if (status != -1) {
            status == BatteryManager.BATTERY_STATUS_CHARGING ||
                status == BatteryManager.BATTERY_STATUS_FULL
        } else {
            null
        }

        return BatterySnapshot(
            levelPercent = levelPercent,
            chargeCounterUah = chargeCounterUah,
            currentNowUa = currentNowUa,
            voltageMv = voltageMv,
            temperatureTenthsC = temperatureTenthsC,
            isCharging = isCharging,
            sampledAtNanos = SystemClock.elapsedRealtimeNanos()
        )
    }
}
