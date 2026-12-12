/**
 * @file        AudioProperties.java
 * @brief       Implements the AudioProperties class.
 */
package com.fbcti.sanbot.bridge.robot.media;

import android.support.annotation.NonNull;

import com.google.gson.JsonObject;

/**
 * Defines constants used for audio streaming.
 *
 * @version     1.1.001
 * @date        9 Dec 2026
 * @author      Ferry Blaazer
 * @copyright   2026 FBCTI
 * @since       1.1.001
 * @changelog
 */
public class AudioProperties
{
    /** Encoding identifier for signed 16-bit little-endian PCM. */
    public static final String PCM_ENCODING = "pcm_s16le";

    /** Microphone sample rate in hertz. */
    public static final int PCM_SAMPLE_RATE_HZ = 8000;

    /** Number of channels in the microphone signal. */
    public static final int PCM_CHANNEL_COUNT = 1;

    /** Number of bits in each channel sample. */
    public static final int PCM_BITS_PER_SAMPLE = 16;

    /** Number of bytes in one PCM sample frame across all channels. */
    public static final int PCM_BYTES_PER_FRAME = PCM_CHANNEL_COUNT * (PCM_BITS_PER_SAMPLE / 8);

    /** Number of PCM bytes captured in one second. */
    public static final int PCM_BYTES_PER_SECOND = PCM_SAMPLE_RATE_HZ * PCM_BYTES_PER_FRAME;

    /** Maximum PCM bytes queued per consumer, equivalent to 500 ms of audio. */
    public static final int PCM_QUEUE_LIMIT_BYTES = PCM_BYTES_PER_SECOND / 2;

    /** Size of audio frame header (4-byte sequence number plus an 8-byte timestamp). */
    public static final int PCM_FRAME_HEADER_SIZE = 12;

    /** Size of the WAV header for captured PCM. */
    public static final int WAV_HEADER_SIZE = 44;

    //region *** CONSTRUCTORS ***

    /** Private constructor preventing utility class instantiation. */
    private AudioProperties() {}

    //endregion

    //region *** PUBLIC METHODS ***

    /**
     * Returns data used to acknowledge authorization request on audio stream.
     *
     * @return  data used to acknowledge authorization request on audio stream
     */
    @NonNull
    public static String audioMetaData()
    {
        JsonObject metadata = new JsonObject();
        metadata.addProperty("type", "audio-start");
        metadata.addProperty("format", PCM_ENCODING);
        metadata.addProperty("sampleRate", PCM_SAMPLE_RATE_HZ);
        metadata.addProperty("channels", PCM_CHANNEL_COUNT);
        metadata.addProperty("bitsPerSample", PCM_BITS_PER_SAMPLE);
        metadata.addProperty("headerBytes", PCM_FRAME_HEADER_SIZE);
        return metadata.toString();
    }

    //endregion
}
