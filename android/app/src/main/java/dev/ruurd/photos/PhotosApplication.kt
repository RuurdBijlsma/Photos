package dev.ruurd.photos

import android.app.Application
import android.content.pm.ApplicationInfo
import androidx.work.Configuration
import coil3.ImageLoader
import coil3.SingletonImageLoader
import dev.ruurd.photos.di.AppContainer
import dev.ruurd.photos.di.DefaultAppContainer
import timber.log.Timber

class PhotosApplication :
    Application(),
    SingletonImageLoader.Factory,
    Configuration.Provider {

    lateinit var container: AppContainer
        private set

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setWorkerFactory(container.workerFactory)
            .build()

    override fun onCreate() {
        super.onCreate()
        if (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) {
            Timber.plant(Timber.DebugTree())
        }
        container = DefaultAppContainer(this)
        container.warmUp()
    }

    override fun newImageLoader(context: android.content.Context): ImageLoader = container.imageLoader
}
