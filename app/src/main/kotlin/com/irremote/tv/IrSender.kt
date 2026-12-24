package com.irremote.tv

import android.content.Context
import android.hardware.ConsumerIrManager
import android.util.Log

/** Sends codes with the phone's infrared LED. */
class IrSender(context: Context, private val onError: () -> Unit) : Sender("ir") {
    private val ir = context.applicationContext.getSystemService(Context.CONSUMER_IR_SERVICE) as? ConsumerIrManager
    private var toggle = false

    val available: Boolean = ir?.hasIrEmitter() == true

    /** The toggle bit changes per press but not while holding, as on a real remote. */
    override fun prepare(code: String): (() -> Long?)? {
        if (!available) return null
        toggle = !toggle
        val signal = try {
            IrEncoder.encode(code, toggle)
        } catch (e: IllegalArgumentException) {
            fail(e)
            return null
        }
        // Not every driver blocks for the whole signal, so repeats are paced by its real length.
        val period = maxOf(REPEAT_MS, signal.pattern.sum() / 1000L + 20)
        return { if (transmit(signal)) period else null }
    }

    private fun transmit(signal: IrSignal): Boolean = try {
        ir!!.transmit(signal.carrierHz, signal.pattern)
        true
    } catch (e: RuntimeException) { // Unsupported carrier, or the IR service refused.
        fail(e)
        false
    }

    private fun fail(e: Exception) {
        Log.w("IrSender", "IR transmit failed", e)
        ui.post(onError)
    }
}
