package dev.ruurd.photos.features.viewer.components

import androidx.annotation.OptIn
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import dev.ruurd.photos.domain.model.VideoUnavailableReason
import java.io.FileNotFoundException

@OptIn(UnstableApi::class)
internal object ViewerVideoErrorClassifier {

    private const val MAX_CAUSE_DEPTH = 8

    val CODEC_OR_PARSING_ERROR_CODES = setOf(
        PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
        PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED,
        PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
        PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED,
        PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
        PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED,
        PlaybackException.ERROR_CODE_DECODING_FAILED,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
        PlaybackException.ERROR_CODE_DECODING_RESOURCES_RECLAIMED,
        PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED,
        PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED,
        PlaybackException.ERROR_CODE_AUDIO_TRACK_OFFLOAD_WRITE_FAILED,
        PlaybackException.ERROR_CODE_AUDIO_TRACK_OFFLOAD_INIT_FAILED,
    )

    fun findInvalidResponseCode(error: PlaybackException): Int? = generateSequence(error.cause) { it.cause }
        .take(MAX_CAUSE_DEPTH)
        .filterIsInstance<HttpDataSource.InvalidResponseCodeException>()
        .firstOrNull()
        ?.responseCode

    fun classifyCloudError(
        error: PlaybackException,
        httpStatus: Int?,
        hasThumbnails: Boolean,
        isOnline: Boolean,
    ): VideoUnavailableReason {
        if (httpStatus == 404 ||
            httpStatus == 500 ||
            error.errorCode == PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND
        ) {
            return VideoUnavailableReason.MISSING_SOURCE
        }
        if (!hasThumbnails && (httpStatus == 415 || error.errorCode in CODEC_OR_PARSING_ERROR_CODES)) {
            return VideoUnavailableReason.PROCESSING
        }
        if (httpStatus == 415) {
            return VideoUnavailableReason.MISSING_SOURCE
        }
        if (!isOnline ||
            error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
            error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT
        ) {
            return VideoUnavailableReason.OFFLINE
        }
        return VideoUnavailableReason.PLAYBACK_FAILED
    }

    fun isLocalAccessOrMissingError(error: PlaybackException): Boolean = error.errorCode == PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND ||
        error.errorCode == PlaybackException.ERROR_CODE_IO_NO_PERMISSION ||
        hasLocalAccessOrMissingCause(error)

    private fun hasLocalAccessOrMissingCause(error: PlaybackException): Boolean = generateSequence(error.cause) { it.cause }
        .take(MAX_CAUSE_DEPTH)
        .any { it is SecurityException || it is FileNotFoundException }
}
