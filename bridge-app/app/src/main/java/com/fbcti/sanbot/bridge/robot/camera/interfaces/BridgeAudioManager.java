/**
 * @file        BridgeAudioManager.java
 * @brief       Declares BridgeAudioManager interface.
 */
package com.fbcti.sanbot.bridge.robot.camera.interfaces;

import android.content.Context;
import android.support.annotation.Nullable;

import com.fbcti.sanbot.bridge.robot.DataResult;
import com.fbcti.sanbot.bridge.robot.media.AudioCapture;

import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Defines callback contract contract for controlling audio captre.
 *
 * @version     1.1.001
 * @date        11 Dec 2026
 * @author      Ferry Blaazer
 * @copyright   2026 FBCTI
 * @since       1.0.001
 * @changelog
 * - code refactor (1.1.001)
 * - interface now declares single openAudioStream() method that is used for both audio streaming
 *   and audio recording (1.0.001)
 */
public interface BridgeAudioManager
{
    /**
     * Initializes the audio manager.
     *
     * Audio device-specific implementations of this interface must implement this method.
     *
     * @param   context         Android application context
     * @param   args            additional initialization arguments
     */
    void init(Context context, Object... args);

    /**
     * Shuts down the audio manager.
     *
     * Audio device-specific implementations of this interface must implement this method.
     */
    void shutdown();

    /**
     * Opens a microphone capture for recording or streaming.
     *
     * Audio device-specific implementations of this interface must implement this method.
     *
     * @param   muted           specifies whether the capture starts muted
     * @param   droppedFrames   optional shared counter for dropped frames
     * @param   closeListener   optional callback invoked when the capture closes
     *
     * @return  opened capture, or @c null if the microphone is unavailable
     */
    @Nullable
    AudioCapture openAudioStream(boolean muted, @Nullable AtomicLong droppedFrames, @Nullable AudioCapture.CloseListener closeListener);

    /**
     * Builds a data map containing camera manager status data.
     *
     * Audio device-specific implementations of this interface must implement this method.
     *
     * @return  Java @c Map instance containing status data
     */
    Map<String, Object> buildStatusData();

    /**
     * Builds a data map containing live audio stream status data.
     *
     * Audio device-specific implementations of this interface must implement this method.
     *
     * @return  Java @c Map instance containing status data
     */
    Map<String, Object> buildAudioData();

    /**
     * Checks whether audio capture available.
     *
     * Audio device-specific implementations of this interface must implement this method.
     *
     * @return  @c true if audio is available, or @c false if not
     */
    boolean isAudioAvailable();

    /**
     * Returns the last reported error.
     *
     * Audio device-specific implementations of this interface must implement this method.
     *
     * @return  DataResult instance containing last reported error.
     */
    DataResult getError();
}
