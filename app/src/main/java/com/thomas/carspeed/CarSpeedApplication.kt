package com.thomas.carspeed

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.view.WindowManager
import java.util.concurrent.atomic.AtomicInteger

class CarSpeedApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        AppDiagnosticLog.installUncaughtHandler(this)
        AppDiagnosticLog.log(this, "App", "onCreate v${'$'}{AppUpdateManager.installedVersionName(this)}(${'$'}{AppUpdateManager.installedVersionCode(this)})")
        PrivacyConsent.applyToSdk(this)
        MapProviderSettings.applyAmapKey(this)
        OfflineMapUpdateWorker.enqueue(this)
        TripThumbnailGenerator.enqueueMissing(this)
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
                keepScreenOnIfDriving(activity)
                logLifecycle(activity, "created")
            }

            override fun onActivityResumed(activity: Activity) {
                visibleActivities.incrementAndGet()
                logLifecycle(activity, "resumed")
            }

            override fun onActivityStarted(activity: Activity) {
                logLifecycle(activity, "started")
            }

            override fun onActivityPaused(activity: Activity) {
                visibleActivities.decrementAndGet()
                logLifecycle(activity, "paused")
            }

            override fun onActivityStopped(activity: Activity) {
                logLifecycle(activity, "stopped")
            }

            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit

            override fun onActivityDestroyed(activity: Activity) {
                logLifecycle(activity, "destroyed")
            }
        })
    }

    private fun logLifecycle(activity: Activity, event: String) {
        if (activity is CameraRecordActivity || activity is RadarQueryActivity) {
            AppDiagnosticLog.log(this, "Lifecycle", "${'$'}{activity.javaClass.simpleName}.${'$'}event finishing=${'$'}{activity.isFinishing}")
        }
    }

    private fun keepScreenOnIfDriving(activity: Activity) {
        if (activity::class.java in SCREEN_ON_ACTIVITIES) {
            activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    companion object {
        private val visibleActivities = AtomicInteger(0)

        /** 界面在前台时不跟页面里的离线地图管理器抢回调，让 Worker 下次再来。 */
        fun isUiVisible(): Boolean = visibleActivities.get() > 0

        private val SCREEN_ON_ACTIVITIES: Set<Class<out Activity>> = setOf(
            CameraRecordActivity::class.java,
            CameraFullscreenActivity::class.java,
            SpeedHudActivity::class.java,
            VideoReplayActivity::class.java,
            RadarQueryActivity::class.java
        )
    }
}
