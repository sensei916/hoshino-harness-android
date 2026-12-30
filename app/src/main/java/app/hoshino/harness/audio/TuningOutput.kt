package app.hoshino.harness.audio

import android.media.AudioDeviceInfo
import android.media.audiofx.DynamicsProcessing

internal fun tuningOutputType(type: Int): String? = when (type) {
    AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "外放"
    AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET -> "有线耳机"
    AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET -> "USB 音频"
    AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLE_SPEAKER -> "蓝牙音频"
    else -> null
}

internal fun writeTuningBands(dsp: DynamicsProcessing, point: TuningPoint) {
    check(dsp.hasControl())
    for (channel in 0 until dsp.channelCount) {
        val config = dsp.getChannelByChannelIndex(channel)
        val eq = config.preEq.apply { setEnabled(point.eqActive) }
        tuningFrequencies.forEachIndexed { band, hz -> eq.setBand(band, DynamicsProcessing.EqBand(true, hz, point.eq[band])) }
        val compressor = config.mbc.apply { setEnabled(point.compressorActive) }
        listOf(160f, 2500f, 18000f).forEachIndexed { band, hz ->
            val current = compressor.getBand(band)
            current.cutoffFrequency = hz
            current.threshold = point.threshold
            current.ratio = point.ratio
            // The compressor can be on without expanding/gating quiet sound.
            current.expanderRatio = TUNING_EXPANDER_RATIO
            current.attackTime = 12f
            current.releaseTime = 110f
            current.preGain = 0f
            current.postGain = 0f
            compressor.setBand(band, current)
        }
        val limiter = config.limiter.apply {
            setEnabled(point.limiterActive)
            threshold = point.ceiling
            ratio = 20f
            postGain = 0f
        }
        config.inputGain = point.inputGain(channel, dsp.channelCount)
        config.preEq = eq
        config.mbc = compressor
        config.limiter = limiter
        dsp.setChannelTo(channel, config)
    }
}
