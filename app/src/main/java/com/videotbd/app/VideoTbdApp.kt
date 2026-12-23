package com.videotbd.app

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import com.videotbd.app.data.ProjectStore
import com.videotbd.app.media.ThumbCache
import com.videotbd.app.media.WaveCache
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

class VideoTbdApp : Application() {
    /** Work that must outlive a screen (final saves). */
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    lateinit var store: ProjectStore
        private set
    lateinit var thumbs: ThumbCache
        private set
    lateinit var waves: WaveCache
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        store = ProjectStore(this)
        thumbs = ThumbCache(this, appScope)
        waves = WaveCache(this, appScope)
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(JOBS_CHANNEL, "Export and AI jobs", NotificationManager.IMPORTANCE_LOW).apply {
            description = "Progress of exports, transcription and downloads"
        })
        nm.createNotificationChannel(NotificationChannel(DONE_CHANNEL, "Finished jobs", NotificationManager.IMPORTANCE_DEFAULT))
    }

    companion object {
        const val JOBS_CHANNEL = "jobs"
        const val DONE_CHANNEL = "jobs_done"
        lateinit var instance: VideoTbdApp
            private set
    }
}
