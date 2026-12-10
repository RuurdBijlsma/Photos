package dev.ruurd.photos.di

import android.content.Context
import android.content.pm.ApplicationInfo
import dev.ruurd.photos.core.common.AppDispatchers
import dev.ruurd.photos.core.network.NetworkMonitor
import dev.ruurd.photos.core.network.SessionManager
import dev.ruurd.photos.core.network.api.PhotosApiService
import dev.ruurd.photos.core.network.auth.AuthAuthenticator
import dev.ruurd.photos.core.network.cookie.PersistentCookieJar
import dev.ruurd.photos.core.network.discovery.LanServerScanner
import dev.ruurd.photos.core.network.interceptor.DynamicBaseUrlInterceptor
import kotlinx.coroutines.CoroutineScope
import kotlinx.serialization.json.Json
import okhttp3.Dispatcher
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.Converter
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import retrofit2.converter.protobuf.ProtoConverterFactory
import retrofit2.converter.scalars.ScalarsConverterFactory
import java.util.concurrent.TimeUnit

internal class NetworkModule(
    context: Context,
    applicationScope: CoroutineScope,
    dispatchers: AppDispatchers,
    onClearSessionData: suspend () -> Unit,
) {
    private val appContext = context.applicationContext

    val cookieJar: PersistentCookieJar by lazy {
        PersistentCookieJar(appContext)
    }

    val networkMonitor: NetworkMonitor by lazy {
        NetworkMonitor(appContext)
    }

    val sessionManager: SessionManager by lazy {
        SessionManager(
            context = appContext,
            cookieJar = cookieJar,
            scope = applicationScope,
            onClearSessionData = onClearSessionData,
        )
    }

    val directClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .build()
    }

    val okHttpClient: OkHttpClient by lazy {
        val dispatcher = Dispatcher().apply {
            maxRequests = 32
            maxRequestsPerHost = 16
        }

        val dynamicBaseUrlInterceptor = DynamicBaseUrlInterceptor(sessionManager)
        val authenticator = AuthAuthenticator(cookieJar, sessionManager, applicationScope)
        val isDebuggable =
            (appContext.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0

        OkHttpClient.Builder()
            .dispatcher(dispatcher)
            .cookieJar(cookieJar)
            .authenticator(authenticator)
            .addInterceptor(dynamicBaseUrlInterceptor)
            .apply {
                // This client also serves Coil, so request logging in a release build would add two
                // log lines per thumbnail.
                if (isDebuggable) {
                    addInterceptor(
                        HttpLoggingInterceptor().apply {
                            level = HttpLoggingInterceptor.Level.BASIC
                        },
                    )
                }
            }
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    val uploadOkHttpClient: OkHttpClient by lazy {
        okHttpClient.newBuilder()
            // fileloft assembles the final `_part_*` chunk server-side, which nginx allows 600s.
            .readTimeout(10, TimeUnit.MINUTES)
            .writeTimeout(120, TimeUnit.SECONDS)
            // A whole-file call timeout would abort a long resumable upload.
            .callTimeout(0, TimeUnit.MILLISECONDS)
            .build()
    }

    val photosApiService: PhotosApiService by lazy {
        val builder = Retrofit.Builder()
            .baseUrl("http://localhost:5272/") // DynamicBaseUrlInterceptor rewrites this
            .client(okHttpClient)
        photosApiConverterFactories().forEach { builder.addConverterFactory(it) }
        builder.build().create(PhotosApiService::class.java)
    }

    val lanServerScanner: LanServerScanner by lazy {
        LanServerScanner(
            networkMonitor = networkMonitor,
            directClient = directClient,
            dispatchers = dispatchers,
        )
    }
}

/**
 * kotlinx-serialization claims every type and throws for the protobuf responses, so it must stay
 * last; [retrofit2.Retrofit] only asks the factories in order.
 */
internal fun photosApiConverterFactories(): List<Converter.Factory> = listOf(
    ScalarsConverterFactory.create(),
    ProtoConverterFactory.create(),
    Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
        explicitNulls = true
    }.asConverterFactory("application/json".toMediaType()),
)
