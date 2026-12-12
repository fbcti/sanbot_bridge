/**
 * @file        AudioFormat.java
 * @brief       Implements the AudioFormat class.
 */
package com.fbcti.sanbot.bridge.robot.media;

import android.media.AudioTrack;
import android.support.annotation.NonNull;
import android.support.annotation.Nullable;

import com.fbcti.sanbot.bridge.util.JsonUtils;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/**
 * Defines the microphone PCM format for each audio connection.
 *
 * @version     1.1.001
 * @date        13 Dec 2026
 * @author      Ferry Blaazer
 * @copyright   2026 FBCTI
 * @since       1.1.001
 * @changelog
 */
public final class AudioFormat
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

    /** Constant audio format for microphone. */
    private static final AudioFormat MICROPHONE = new AudioFormat(PCM_SAMPLE_RATE_HZ, PCM_CHANNEL_COUNT);

    /** PCM sample rate in hertz. */
    private final int sampleRate;

    /** Channels in each PCM sample frame (1 for mono, 2 for stereo) */
    private final int channels;

    //region *** CONSTRUCTORS ***

    /**
     * Creates a new AudioFormat instance.
     *
     * The constructor is declared @c private, instances of this class must be created using the
     * static factory methods.
     *
     * @param   sampleRate      PCM sample rate in hertz
     * @param   channels        channels in each PCM sample frame
     */
    private AudioFormat(int sampleRate, int channels)
    {
        this.sampleRate = sampleRate;
        this.channels = channels;
    }

    //endregion

    //region *** PUBLIC METHODS ***

    /**
     * Parse the specified JSON element.
     *
     * @param   json            JSON element containing audio format properties
     *
     * @return  AudioFormat instance if successfully parsed and validated, or @c null if invalid
     */
    @Nullable
    public static AudioFormat parse(@Nullable JsonElement json)
    {
        if ((json != null) && (json.isJsonObject() == false)) return null;

        JsonObject properties = (json != null) ? json.getAsJsonObject() : new JsonObject();
        try
        {
            // Extract properties.
            int sampleRate = JsonUtils.getInteger(properties, "sampleRate", PCM_SAMPLE_RATE_HZ);
            int channels = JsonUtils.getInteger(properties, "channels", PCM_CHANNEL_COUNT);

            // Return format if valid.
            AudioFormat format = new AudioFormat(sampleRate, channels);
            return (format.validate()) ? format : null;
        }
        catch (IllegalArgumentException e)
        {
            return null;
        }
    }

    /**
     * Returns the sample rate.
     *
     * @return  sample rate in Hertz
     */
    public int getSampleRate()
    {
        return sampleRate;
    }

    /**
     * Returns the Android channel mask.
     *
     * @return  Android @c %AudioFormat constant specifying channel mask
     */
    public int channelMask()
    {
        return (channels == 1) ? android.media.AudioFormat.CHANNEL_OUT_MONO : android.media.AudioFormat.CHANNEL_OUT_STEREO;
    }

    /**
     * Returns the number of bytes per frame.
     *
     * @return  number of bytes per frame
     */
    public int bytesPerFrame() { return channels*(PCM_BITS_PER_SAMPLE/8); }

    /**
     * Returns the minimum playback buffer size.
     *
     * The minimum buffer size is the estimated minimum buffer size (in bytes) needed to create an
     * Android @c AudioTrack instance in streaming mode.
     *
     * @return  Android @c %AudioFormat constant specifying minimum buffer size
     */
    public int minPlaybackBufferSize()
    {
        return AudioTrack.getMinBufferSize(sampleRate, channelMask(), android.media.AudioFormat.ENCODING_PCM_16BIT);
    }

    //region *** PUBLIC METHODS ***

    /**
     * Returns the accepted audio formats for the robot microphone and speaker.
     *
     * @return  JSON objet containing accepted audio formats
     */
    @NonNull
    public JsonObject getAsJson()
    {
        JsonObject metadata = new JsonObject();
        metadata.addProperty("headerBytes", PCM_FRAME_HEADER_SIZE);
        metadata.add("microphone", MICROPHONE.toJson());
        metadata.add("speaker", toJson());
        return metadata;
    }

    //endregion

    //region *** PRIVATE METHODS ***

    /**
     * Validates the audio format.
     *
     * Validates sample rate, channel and minimum playback buffer size.
     *
     * @return  @c true if format is valid, or @c false if invalid
     */
    private boolean validate()
    {
        return ((sampleRate >= 8000) && (sampleRate <= 48000) && (channels >= 1) && (channels <= 2) && (minPlaybackBufferSize() > 0));
    }

    /**
     * Returns a JSON representation of the audio format.
     *
     * @return  JSON object containing format properties.
     */
    @NonNull
    private JsonObject toJson()
    {
        JsonObject metadata = new JsonObject();
        metadata.addProperty("format", PCM_ENCODING);
        metadata.addProperty("sampleRate", sampleRate);
        metadata.addProperty("channels", channels);
        metadata.addProperty("bitsPerSample", PCM_BITS_PER_SAMPLE);
        return metadata;
    }

    //endregion
}
