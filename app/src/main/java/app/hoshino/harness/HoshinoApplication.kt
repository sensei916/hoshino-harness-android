package app.hoshino.harness

import android.app.Application
import app.hoshino.harness.core.DshHarnessClient
import app.hoshino.harness.core.Hoshino

class HoshinoApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        Hoshino.applicationContext=applicationContext
        app.hoshino.harness.core.M2SafeMode.initialize(this)
        // m2.27：全局崩溃记录（串在 M2SafeMode 的 handler 外层，先落盘再交给它和系统）。
        app.hoshino.harness.core.CrashRecorder.install(this)
        app.hoshino.harness.core.CrashRecorder.addExtra("最近悬浮层事件"){app.hoshino.harness.phone.OverlayLog.snapshot()}
        Hoshino.client=DshHarnessClient(this)
        app.hoshino.harness.core.M2Widget.install(this)
        // m2.22：进程一起来就在后台拉起内核（不等 Activity 首帧和前台服务 onCreate），与界面初始化并行。
        val startup=getSharedPreferences("hoshino-startup",MODE_PRIVATE)
        if(app.hoshino.harness.core.KernelKeepAlive.prewarmOnProcessStart(app.hoshino.harness.core.KernelPrewarm.enabled(this),app.hoshino.harness.core.KernelKeepAlive.userStopped(this),app.hoshino.harness.core.KernelKeepAlive.option(this),startup.getBoolean("safe",false)))
            Thread({runCatching{(Hoshino.client as DshHarnessClient).startKernel()}},"hoshino-kernel-prewarm").start()
        app.hoshino.harness.core.RunMetricsHub.install(this)
        Hoshino.store
        (Hoshino.client as DshHarnessClient).restoreVisibleCache()
        (Hoshino.client as DshHarnessClient).restoreWaitingMessages()
        Thread({
            kotlinx.coroutines.runBlocking {
                app.hoshino.harness.phone.ocr.OcrModels.download(applicationContext, allowNetwork = false)
            }
        }, "hoshino-ocr-install").start()
        app.hoshino.harness.phone.PhoneBoot.start(this)
        runCatching { app.hoshino.harness.workbench.LocalTriggers.install(this) }
        app.hoshino.harness.phone.AutoFreeze.of(this).install()
    }
}
