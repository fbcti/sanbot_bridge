/**
 * @file        BridgeAudioUnit.java
 * @brief       Implements BridgeAudioUnit class.
 */
package com.fbcti.sanbot.bridge.robot.unit;

import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.media.MediaPlayer;
import android.os.Environment;
import android.support.annotation.NonNull;
import android.support.annotation.Nullable;

import com.fbcti.sanbot.bridge.BuildConfig;
import com.fbcti.sanbot.bridge.app.BridgeEventHost;
import com.fbcti.sanbot.bridge.robot.BridgeResult;
import com.fbcti.sanbot.bridge.robot.DataResult;
import com.fbcti.sanbot.bridge.robot.MediaResult;
import com.fbcti.sanbot.bridge.robot.camera.interfaces.BridgeAudioManager;
import com.fbcti.sanbot.bridge.robot.media.AudioCapture;
import com.fbcti.sanbot.bridge.robot.media.AudioChannel;
import com.fbcti.sanbot.bridge.robot.media.AudioProperties;
import com.fbcti.sanbot.bridge.transport.BridgeProtocol;
import com.fbcti.sanbot.bridge.util.BridgeLog;
import com.fbcti.sanbot.bridge.util.CommonUtils;
import com.fbcti.sanbot.bridge.util.FileUtils;
import com.fbcti.sanbot.bridge.util.MapUtils;
import com.fbcti.sanbot.bridge.util.StringUtils;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Manages Sanbot SDK camera operations.
 *
 * This class extends the abstract BridgeUnit class to provide access to the audio playback feature
 * of the Android audio player through the Android AudioManager API, and the audio recording feature
 * of the Sanbot HD camera through the SanbotCameraManager instance that owns the Sanbot
 * @c HDCameraManager API instance.
 *
 * @version     1.1.001unfinished
 * @date        5 Dec 2026
 * @author      Ferry Blaazer
 * @copyright   2026 FBCTI
 * @since       1.0.001
 * @changelog
 * - NEW: audio streaming added (1.1.001)
 * - NEW: initial version (1.0.001)
 *
 * @parblock @note @note
 * Audio volumes in this class are always specified by a percentage of the maximum volume, not the
 * actual Android volume.
 * @endparblock
 *
 * @parblock @note @note
 * The Sanbot @c HDCameraManagaer API can is not able to capture audio frames without also receiving
 * video frames. Since software video frame decoding is a CPU-intensive process decoding large video
 * frames may result in the system not being able to deliver audio frames in real-time as well. The
 * @c HDCameraManager @c SUB_STREAM channel produces the smallest video frames, so to minimize the
 * impact on the recorded audio quality the @c SUB_STREAM channel is used for audio recording.
 * @endparblock
 *
 * @todo    10/09/2026 - Check if new audio play request cancels current playback.
 */
public final class BridgeAudioUnit extends BridgeUnit
{
    /** Source label used for log messages. */
    private static final String TAG = "BridgeAudioUnit";

    /** List of Android stream types supported by this class. */
    private static final AudioChannel[] AUDIO_CHANNELS =
        { AudioChannel.SYSTEM, AudioChannel.MUSIC, AudioChannel.ALARM, AudioChannel.NOTIFICATION, AudioChannel.TTS };

    /** External storage directory in which to save audio files. */
    private static final String AUDIO_DIRECTORY = FileUtils.BRIDGE_DATA_DIRECTORY + "/audio";

    /** Audio file extension. */
    private static final String AUDIO_FILE_EXTENSION = "wav";

    /** Maximum number of seconds of audio to record. */
    public static final int AUDIO_RECORDING_DEFAULT_DURATION = 300;

    /** Default Android output stream for robot speaker playback. */
    private static final int DEFAULT_AUDIO_CHANNEL = AudioManager.STREAM_MUSIC;

    /** Minimum time buffered by the live audio output, in milliseconds. */
    private static final int LIVE_PLAYBACK_BUFFER_MS = 160;

    /** Native Android audio manager providing play audio capabilities, */
    private AudioManager androidAudioManager = null;

    /** Android media player used for audio playback. */
    private MediaPlayer mediaPlayer;

    /** Incoming PCM chunks waiting to be written to the speaker. */
    private final ArrayDeque<byte[]> liveAudioFrames = new ArrayDeque<>();

    /** Total PCM bytes waiting in the live playback queue. */
    private int liveAudioQueuedBytes;

    /** Worker that owns the live playback audio track. */
    private Thread liveAudioWriter;

    /** Bridge audio manager providing record audio capabilities, */
    private BridgeAudioManager bridgeAudioManager = null;

    /** Map specifying cached volume for each audio stream type. */
    private final Map<Integer, Integer> volume = new HashMap<>();

    /** List of active live audio streams. */
    private final Set<AudioCapture> audioCaptures = new CopyOnWriteArraySet<>();

    /** Number of dropped frames in live audio streams. */
    private final AtomicLong audioStreamDroppedFrames = new AtomicLong();

    /** Flag specifying if live autio stream is muted. */
    private boolean audioStreamMute = false;

    /** Current audio playback state data. */
    private final AudioPlayback audioPlayback = new AudioPlayback();

    /** Active background audio recording thread, or @c null if no recording is running. */
    private Thread recordingThread = null;

    /** Capture for the current or most recent recording. */
    private AudioCapture recordingCapture;

    /** Latest completed recording data, or @c null if no recording has completed yet. */
    private byte[] audioData = null;

    /** Flag indicating that shutdown is in progress. */
    private boolean shuttingDown = false;

    /***********************************************************************************************
     * CONSTRUCTORS
     **********************************************************************************************/

    /**
     * Creates a new SanbotAudioUnit instance.
     *
     * The base class constructor is called to copy the callback host to a member variable.
     *
     * @param   eventHost       callback host to which to forward bridge unit events
     *
     * The @p eventHost parameter represents an implementation of the BridgeEventHost interface that
     * allows this class to forward bridge unit events to be published by the BridgeService
     * instance.
     */
    public BridgeAudioUnit(BridgeEventHost eventHost)
    {
        super(eventHost);
    }

    /**
     * @name    Audio Unit Operations
     * @{
     */

    /**
     * Sets the volume for the specified audio stream.
     *
     * @param   channels    map specifying audio channels with their requested volumes
     *
     * @return  DataResult instance containing operation result
     *
     * If the volume could not be set, the @c result property in the operation result object
     * contains the actual volumes for each audio stream.
     */
    @NonNull
    public synchronized DataResult setVolume(@NonNull Map<AudioChannel, Integer> channels)
    {
        if (androidAudioManager == null) return DataResult.notavailable("audio_manager");

        List<String> fails = new ArrayList<>();
        for (Map.Entry<AudioChannel, Integer> entry : channels.entrySet())
        {
            AudioChannel channel = entry.getKey();
            Integer volume = entry.getValue();
            if ((channel == null) || (channel == AudioChannel.NONE) || (volume == null)) continue;

            if (setStreamVolume(channel.id(), volume) == null) fails.add(channel.type());
        }
        if (fails.isEmpty() == false)
        {
            String message = "failed to set volume for " + String.join(",", fails);
            return DataResult.failure("set_volume_failed", message);
        }
        return DataResult.success(channels);
    }

    /**
     * Mutes or unmutes the specified audio stream(s).
     *
     * For all specified streams except the microphone stream muteStream() is called to mute or
     * unmute the audio on that stream. For the microphone stream muteMicrophone() is called.
     *
     * @param   channels    map specifying audio channels with their requested mute/unmute state
     *
     * @return  DataResult instance containing operation result
     *
     * If the audio could not be muted or unmuted, the @c result property in the operation result
     * object contains the list of streams that failed.
     */
    @NonNull
    public synchronized DataResult setMute(@NonNull Map<AudioChannel, Boolean> channels)
    {
        if (androidAudioManager == null) return DataResult.notavailable("audio_manager");

        List<String> fails = new ArrayList<>();
        for (Map.Entry<AudioChannel, Boolean> entry : channels.entrySet())
        {
            AudioChannel channel = entry.getKey();
            Boolean mute = entry.getValue();
            if ((channel == null) || (channel == AudioChannel.NONE) || (mute == null)) continue;

            if (channel == AudioChannel.MIC) muteMicrophone(mute);
            else if (muteStream(channel.id(), mute) == false) fails.add(channel.type());
        }
        if (fails.isEmpty() == false)
        {
            String message = "failed to mute/unmute " + String.join(",", fails);
            return DataResult.failure("mute_failed", message);
        }
        return DataResult.success(channels);
    }

    /**
     * Retrieves the volume for a single audio stream or all audio streams.
     *
     * @param   streamType      audio stream for which to retrieve volume
     *
     * If @p streamType equals @c null the volume for all supported audio streams is returned.
     *
     * @return  DataResult instance containing operation result
     *
     * The @c result property in the operation result object contains the audio stream volume(s).
     */
    @NonNull
    public synchronized DataResult getVolume(@NonNull List<AudioChannel> channels)
    {
        if (androidAudioManager == null) return DataResult.notavailable("audio_manager");

        // If channel list is empty add all channels to the list.
        if (channels.isEmpty())
        {
            Collections.addAll(channels, AUDIO_CHANNELS);
        }

        // Create data map containing current volumes.
        Map<String, Object> data = MapUtils.createMap();
        for (AudioChannel channel : channels)
        {
            Integer volume = getStreamVolume(channel.id());
            data.put(channel.type() + "Volume", (volume != null) ? volume : "not available");
        }
        return DataResult.success(data);
    }

    /**
     * Starts playing audio using the Android media player
     *
     * The Android media player is released if currently in use, and a new media player is created.
     * If the audio source is an URL, it is directly assigned to the media player. If the source is
     * a local audio file, the absolute path of the file is retrieved before assigning the file to
     * the media player. Preparing the media player is done in a separate thread to make sure the
     * main thread is not blocked. When preparing is complete an event is thrown, the handler for
     * this event requests the media player to start playing.
     *
     * @param   source          audio source
     * @param   sourceType      audio source type (local file or URL)
     * @param   streamType      audio stream on which to play audio, or @c null to use default
     *
     * @return  DataResult instance containing operation result
     */
    @NonNull
    public synchronized DataResult startPlayback(String source, int sourceType, AudioChannel channel)
    {
        if (shuttingDown) return DataResult.notavailable("audio unit is shutting down");

        // If audio is being recorded playing audio is not allowed.
        if (recordingThread != null || bridgeAudioManager == null || !bridgeAudioManager.isAudioAvailable())
            return DataResult.notavailable("audio device is busy recording audio");

        // Set default stream type if stream type is not specified.
        if (channel == AudioChannel.NONE) channel = AudioChannel.fromId(DEFAULT_AUDIO_CHANNEL);
        if (channel == null) return DataResult.failure("invalid_audio_channel");

        releaseMediaPlayer(mediaPlayer);
        try
        {
            mediaPlayer = new MediaPlayer();
            mediaPlayer.setAudioStreamType(channel.id());
            if (sourceType == BridgeProtocol.SOURCE_URL) mediaPlayer.setDataSource(source);
            else
            {
                File requestedFile = new File(source);
                if (requestedFile.isAbsolute()) return DataResult.failure("file path must be relative", source);
                File audioDirectory = new File(Environment.getExternalStorageDirectory(), AUDIO_DIRECTORY);
                File audioFile = new File(audioDirectory, source);
                String audioDirectoryPath = audioDirectory.getCanonicalPath();
                String audioFilePath = audioFile.getCanonicalPath();
                if ((audioFilePath.equals(audioDirectoryPath) == false) && (audioFilePath.startsWith(audioDirectoryPath + File.separator) == false))
                    return DataResult.failure("file path must stay inside bridge audio directory", source);
                if (audioFile.isFile() == false) return DataResult.failure("audio file not found", audioFile.getAbsolutePath());

                source = audioFile.getAbsolutePath();
                mediaPlayer.setDataSource(source);
            }

            String playbackId = UUID.randomUUID().toString();
            String playbackType = (sourceType == BridgeProtocol.SOURCE_URL) ? "url" : "file";

            mediaPlayer.setOnPreparedListener(new MediaPlayer.OnPreparedListener()
            {
                @Override
                public void onPrepared(MediaPlayer mediaPlayer)
                {
                    handlePlaybackPrepared(mediaPlayer);
                }
            });

            mediaPlayer.setOnCompletionListener(new MediaPlayer.OnCompletionListener()
            {
                @Override
                public void onCompletion(MediaPlayer mediaPlayer)
                {
                    handlePlaybackFinished(mediaPlayer, AudioPlayback.Status.COMPLETED);
                }
            });

            mediaPlayer.setOnErrorListener(new MediaPlayer.OnErrorListener()
            {
                @Override
                public boolean onError(MediaPlayer mediaPlayer, int type, int data)
                {
                    handlePlaybackFinished(mediaPlayer, AudioPlayback.Status.ERROR);
                    return true;
                }
            });

            audioPlayback.set(playbackId, source, playbackType, channel, AudioPlayback.Status.PREPARING);
            mediaPlayer.prepareAsync();
            return DataResult.success(audioPlayback.buildStatusData());
        }
        catch (Exception e)
        {
            releaseMediaPlayer(mediaPlayer);
            BridgeLog.warning(TAG, "Audio playback failed", e);
            return DataResult.failure("audio playback failed", e.getClass().getSimpleName());
        }
    }

    /**
     * Starts recording audio using the Sanbot audio recorder.
     *
     * If the recording is to be saved, at least 150% of the estimated WAV file size must be
     * available. If this is not the case an error response is returned. Since audio recording is a
     * asynchronous operation, this method starts audio recording in a worker thread and exits
     * immediately. Recording ends if either the maximum audio length has been reached or a request
     * to stop recording is received.
     *
     * @param   filename        name of audio file, or @c null if file should not be saved
     * @param   duration        maximum recording duration in seconds, or 0 for default duration
     * @return  DataResult instance specifying operation result
     */
    @NonNull
    public synchronized DataResult startRecording(String filename, int duration)
    {
        if (shuttingDown) return DataResult.notavailable("audio unit is shutting down");

        // If audio is being recorded playing audio is not allowed.
        if (audioPlayback.isAvailable() == false) return DataResult.notavailable("audio device is busy playing audio");

        // The worker may not have started yet.
        if (recordingThread != null) return DataResult.notavailable("audio device is busy recording audio");

        // Return if in emulator mode.
        if (unitStatus == UnitStatus.EMULATED) return DataResult.emulated();

        // Return error response if camera manager is not available.
        if (bridgeAudioManager == null || !bridgeAudioManager.isAudioAvailable())
            return setError(BridgeResult.Code.NOT_READY, "audio_record_failed", "Sanbot audio recording not available");

        // Set default duration if duration is 0.
        final int seconds = (duration > 0) ? duration : AUDIO_RECORDING_DEFAULT_DURATION;

        // A memory-only recording does not consume filesystem space. If the recording is to be
        // saved, ensure external storage has at least 150% of the estimated WAV file size
        // available.
        if (filename != null)
        {
            long estimatedBytes = AudioProperties.WAV_HEADER_SIZE + (long)AudioProperties.PCM_BYTES_PER_SECOND * seconds;
            Boolean spaceAvailable = FileUtils.checkAvailableSpace( Environment.getExternalStorageDirectory(), estimatedBytes, 150);
            if (spaceAvailable == null) return DataResult.failure("storage_space_compute_error");
            if (spaceAvailable == false) return DataResult.failure("storage_space_insufficient");
        }

        // Open the microphone now so the command can report any error before starting the worker.
        AudioCapture capture = bridgeAudioManager.openAudioStream(true, null, null);
        if (capture == null)
        {
            DataResult error = bridgeAudioManager.getError();
            return error == null
                ? setError(BridgeResult.Code.NOT_READY, "audio_record_failed", "Sanbot audio recording not available")
                : setError(error);
        }

        Thread worker = new Thread(() -> runRecording(capture, seconds, filename), "AudioRecording");
        audioData = null;
        recordingCapture = capture;
        recordingThread = worker;
        try { worker.start(); }
        catch (RuntimeException e)
        {
            recordingThread = null;
            capture.close();
            return setError(BridgeResult.Code.FAILURE, "audio_record_failed", e.getClass().getSimpleName());
        }

        return DataResult.success();
    }

    /**
     * Stops all audio operations.
     *
     * Both audio playback and audio recording are stopped.
     *
     * @return  DataResult instance specifying operation result
     */
    @NonNull
    public DataResult stopAudio()
    {
        boolean playbackStopped = stopPlayback();
        boolean recordingStopped = stopRecording();
        synchronized (this)
        {
            if ((playbackStopped == false) || (recordingStopped == false)) return error;
            return DataResult.success();
        }
    }

    /**
     * Rettuns the list of available audio recordingd.
     *
     * The list of files with a name containing the audio file extension in the script directory is
     * retrieved.
     *
     * @return  DataResult instance containing list of audio recordings
     */
    @NonNull
    public synchronized DataResult getRecordingList()
    {
        List<String> recordings = FileUtils.listFileNames(AUDIO_DIRECTORY, AUDIO_FILE_EXTENSION);
        return DataResult.success(MapUtils.createMap("recordings", recordings));
    }

    /**
     * Retrieves audio data.
     *
     * If a file name is specified the audio file with the specified name is returned if available.
     * If no file name is specified the cached audio data is returned if available,
     *
     * @param   filename        name of audio file to return, or @c null to return cached data
     *
     * @return  MediaResult instance containing audio data or error details
     */
    public MediaResult getRecording(String filename)
    {
        if (filename == null) return getRecordingFromCache();
        else return getRecordingFromFile(filename);
    }

    /**
     * Remove a single audio recording or all audio recordings.
     *
     * @param   filename        name of audio file to remove, or @c null to remove all audio files
     *
     * @return  DataResult instance specifying operation result
     */
    @NonNull
    public synchronized DataResult removeRecording(String filename)
    {
        File audioDirectory = new File(Environment.getExternalStorageDirectory(), AUDIO_DIRECTORY);
        try
        {
            if (filename == null)
            {
                Set<String> failedFiles = FileUtils.deleteRegularFiles(audioDirectory);
                if (failedFiles.isEmpty() == false)
                    return DataResult.failure("failed to remove one or more audio files", failedFiles);
            }
            else FileUtils.deleteChildFile(audioDirectory, filename, AUDIO_FILE_EXTENSION);

            return DataResult.success();
        }
        catch (IOException e)
        {
            BridgeLog.warning(TAG, "Failed to remove audio file " + filename, e);
            return DataResult.failure("failed to remove audio file", e.getMessage());
        }
    }

    /** @} */

    /***********************************************************************************************
     * PUBLIC METHODS
     **********************************************************************************************/

    /**
     * Performs unit initialization tasks.
     *
     * The AndroidAudioManager and BridgeAudioManager instances are copied to member variables, and
     * the unit status is set.
     *
     * @param   androidAudioManager Android audio manager providing audio playback capabilities
     * @param   bridgeAudioManager  bridge audio manager providing audio recording capabilities
     */
    public synchronized void init(AudioManager androidAudioManager, BridgeAudioManager bridgeAudioManager)
    {
        logStatus();

        shuttingDown = false;

        // Copy audio managers.
        this.androidAudioManager = androidAudioManager;
        this.bridgeAudioManager = bridgeAudioManager;

        if (BuildConfig.EMULATOR_MODE) unitStatus = UnitStatus.EMULATED;
        else if (this.androidAudioManager == null || bridgeAudioManager == null || !bridgeAudioManager.isAudioAvailable())
        {
            // Set audio managers to null.
            this.androidAudioManager = null;
            this.bridgeAudioManager = null;
            unitStatus = UnitStatus.NOTINITIALIZED;
        }
        if (recordingCapture != null) recordingCapture.close();
        recordingCapture = null;
        audioData = null;
        recordingThread = null;
        unitStatus = UnitStatus.STARTED;

        logStatus();
    }

    /**
     * Performs unit shutdown tasks.
     *
     * All audio operations are stopped and the unit status is reset.
     */
    @Override
    public void shutdown()
    {
        // AudioCapture POC. Stop accepting live sessions before releasing existing ones.
        List<AudioCapture> liveStreams;
        synchronized (this)
        {
            shuttingDown = true;
            unitStatus = UnitStatus.SHUTDOWN;
            liveStreams = new ArrayList<>(audioCaptures);
        }
        for (AudioCapture stream : liveStreams) stream.close();
        stopAudio();
        synchronized (this)
        {
            audioData = null;
            recordingThread = null;
            recordingCapture = null;
        }
    }

    /** Opens a microphone capture for a streaming client. */
    @Nullable
    public synchronized AudioCapture startLiveAudio()
    {
        if (shuttingDown || (bridgeAudioManager == null)) return null;

        AudioCapture capture = bridgeAudioManager.openAudioStream(audioStreamMute,
            audioStreamDroppedFrames, audioCaptures::remove);
        if (capture == null) return null;
        audioCaptures.add(capture);
        if (capture.isOpen()) return capture;
        audioCaptures.remove(capture);
        return null;
    }

    /**
     * Queues a remote PCM chunk for live speaker playback.
     *
     * The speaker worker writes each chunk in full. Older queued chunks are discarded if the
     * queue fills, so a slow output cannot build up an unlimited playback delay.
     *
     * @param   sequence        packet sequence number
     * @param   captureTime     capture timestamp in milliseconds
     * @param   pcm             mono signed 16-bit little-endian PCM samples
     */
    public synchronized void receiveAudio(int sequence, long captureTime, byte[] pcm)
    {
        if (shuttingDown || (androidAudioManager == null) || (pcm == null) || (pcm.length == 0)
            || (pcm.length % AudioProperties.PCM_BYTES_PER_FRAME != 0)
            || (pcm.length > AudioProperties.PCM_QUEUE_LIMIT_BYTES)) return;

        if (liveAudioWriter != null && liveAudioWriter.isInterrupted()) return;

        while (liveAudioQueuedBytes + pcm.length > AudioProperties.PCM_QUEUE_LIMIT_BYTES)
            liveAudioQueuedBytes -= liveAudioFrames.removeFirst().length;
        liveAudioFrames.addLast(pcm);
        liveAudioQueuedBytes += pcm.length;
        if (liveAudioWriter == null)
        {
            liveAudioWriter = new Thread(this::playLiveAudio, "live audio playback");
            liveAudioWriter.start();
        }
        notifyAll();
    }

    /**
     * Builds a data map containing current unit status data.
     *
     * @return  Java Map instance containing status data
     */
    @Override
    @NonNull
    public synchronized Map<String, Object> buildStatusData()
    {
        Map<String, Object> data = super.buildStatusData();
        data.put("audioVolume", buildAudioVolumeData());
        data.put("audioStreamClients", audioCaptures.size());
        data.put("audioStreamDroppedFrames", audioStreamDroppedFrames.get());
        data.put("audioPlayback", audioPlayback.buildStatusData());
        Map<String, Object> recordingData = new LinkedHashMap<>();
        recordingData.put("status", (recordingThread != null) ? "recording" : "idle");
        recordingData.put("storedByteCount", (audioData != null) ? audioData.length : 0);
        if (recordingCapture != null) recordingData.put("frameBuffer", recordingCapture.buildStatusData());
        data.put("audioRecording", recordingData);
        return data;
    }

    /**
     * Builds a data map containing audio volume data.
     *
     * @return  Java Map instance containing audio volume data
     */
    @NonNull
    public synchronized Map<String, Object> buildAudioVolumeData()
    {
        Map<String, Object> data = MapUtils.createMap();
        for (AudioChannel channel : AUDIO_CHANNELS)
        {
            Integer volume = getStreamVolume(channel.id());
            data.put(channel.type() + "Volume", (volume != null) ? volume : "not available");
        }
        return data;
    }

    /***********************************************************************************************
     * PRIVATE METHODS
     **********************************************************************************************/

    /**
     * Retrieves the volume for the specified audio streams.
     *
     * The actual volume and maximum volume for the stream are retrieved, and the actual volume is
     * returned as a percentage of the maximum value. If the Android audio manager does not return a
     * positive value for the maximum volume the value is considered invalid and a @c null value is
     * returned.
     *
     * @param   streamType      audio stream for which to retrieve volume
     *
     * @return  @c Integer specifying audio volume, or @c null on failure
     */
    @Nullable
    private Integer getStreamVolume(int streamType)
    {
        int streamVolume = androidAudioManager.getStreamVolume(streamType);
        int maxVolume = androidAudioManager.getStreamMaxVolume(streamType);
        if (maxVolume <= 0) return null;
        return Math.round((100.0f*streamVolume)/maxVolume);
    }

    /**
     * Sets the volume for the specified audio stream.
     *
     * The specified volume percentage is converted to an Android volume value, and the volume is
     * set. The volume is retrieved by calling getVolume() to check if the new volume is indeed the
     * same as the requested volume.
     *
     * @param   streamType      audio stream for which to set volume
     * @param   volume          volume as percentage of maximum volume
     *
     * @return  @c Integer specifying new volume if volume was updated, or @c null on failure
     */
    @Nullable
    private Integer setStreamVolume(int streamType, int volume)
    {
        // Convert percentage volume to actual volume.
        int maxVolume = androidAudioManager.getStreamMaxVolume(streamType);
        int targetVolume = (maxVolume <= 0) ? 0 : Math.round((volume/100.0f) * maxVolume);
        if ((volume > 0) && (targetVolume == 0)) targetVolume = 1;

        // Set volume
        androidAudioManager.setStreamVolume(streamType, targetVolume, 0);

        // Get volume to check if volume was successfully set.
        Integer newVolume = getStreamVolume(streamType);
        return ((newVolume != null) && (newVolume == targetVolume)) ? newVolume : null;
    }

    private void muteMicrophone(boolean mute)
    {
        audioStreamMute = mute;
        for (AudioCapture stream : audioCaptures) stream.setMuted(mute);
    }

    /**
     * Mutes or unmutes the specified audio stream.
     *
     * If the stream must be muted, the current volume is saved in the list referenced by the
     * @c volume member variable and setVolume() is called to set the volume to zero. If the stream
     * must be unmuted, setVolume() is called to reset the volume to the value specified in the
     * list referenced by the @c volume member variable.
     *
     * @param   streamType      audio stream to mute or unmute
     * @param   mute            @c true to mute stream, @c false to unmute stream
     *
     * @return  @c true if stream was successfully muted or unmuted, or @c false or failure
     */
    private boolean muteStream(int streamType, boolean mute)
    {
        // Cache the current volume if volume will be muted or not value has been cached yet.
        Integer currentVolume = getStreamVolume(streamType);
        if ((currentVolume != null) && ((mute) || (volume.containsKey(streamType) == false)))
            volume.put(streamType, currentVolume);

        int targetVolume = 0;
        if (mute == false)
        {
            Integer v = volume.get(streamType);
            if (v == null) return false;
            else targetVolume = v;
        }

        // Set target volume if not the same as current volume.
        return (((currentVolume != null) && (targetVolume == currentVolume)) || (setStreamVolume(streamType, targetVolume) != null));
    }


    /**
     * Stops audio playback.
     *
     * Releases the Android media player and the live PCM output track.
     *
     * @return  this method always returns @c true
     */
    private synchronized boolean stopPlayback()
    {
        releaseMediaPlayer(mediaPlayer);
        if (liveAudioWriter != null) liveAudioWriter.interrupt();
        liveAudioFrames.clear();
        liveAudioQueuedBytes = 0;
        BridgeLog.debug(TAG, "Audio playback stopped");
        return true;
    }

    /** Writes queued PCM to the speaker and releases the track when playback stops. */
    private void playLiveAudio()
    {
        Thread writer = Thread.currentThread();
        AudioTrack track = null;
        try
        {
            int minBufferSize = AudioTrack.getMinBufferSize(AudioProperties.PCM_SAMPLE_RATE_HZ,
                AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT);
            if (minBufferSize <= 0) throw new IllegalStateException("PCM output format unavailable");

            int bufferSize = AudioProperties.PCM_BYTES_PER_SECOND * LIVE_PLAYBACK_BUFFER_MS / 1000;
            track = new AudioTrack(DEFAULT_AUDIO_CHANNEL, AudioProperties.PCM_SAMPLE_RATE_HZ,
                AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT,
                Math.max(minBufferSize, bufferSize), AudioTrack.MODE_STREAM);
            if (track.getState() != AudioTrack.STATE_INITIALIZED)
                throw new IllegalStateException("PCM output could not be initialized");
            track.play();

            while (!writer.isInterrupted())
            {
                byte[] pcm;
                synchronized (this)
                {
                    while (liveAudioFrames.isEmpty() && !writer.isInterrupted()) wait();
                    if (writer.isInterrupted()) break;
                    pcm = liveAudioFrames.removeFirst();
                    liveAudioQueuedBytes -= pcm.length;
                }

                int offset = 0;
                while (offset < pcm.length && !writer.isInterrupted())
                {
                    int written = track.write(pcm, offset, pcm.length - offset);
                    if (written <= 0) throw new IllegalStateException("PCM output write failed with code " + written);
                    offset += written;
                }
            }
        }
        catch (InterruptedException e)
        {
            writer.interrupt();
        }
        catch (RuntimeException e)
        {
            if (!writer.isInterrupted()) BridgeLog.warning(TAG, "Live audio playback failed", e);
        }
        finally
        {
            try
            {
                if (track != null) track.release();
            }
            catch (RuntimeException e)
            {
                BridgeLog.warning(TAG, "Failed to release live audio output", e);
            }
            finally
            {
                synchronized (this)
                {
                    liveAudioFrames.clear();
                    liveAudioQueuedBytes = 0;
                    liveAudioWriter = null;
                }
            }
        }
    }

    /**
     * Stops audio recording.
     *
     * Closing the active capture wakes the recording worker. The method waits for the worker
     * outside the unit lock so the worker can store the completed recording.
     *
     * @return  @c true if the recording worker stopped successfully
     */
    private boolean stopRecording()
    {
        final Thread workerThread;
        final AudioCapture capture;
        synchronized (this)
        {
            workerThread = recordingThread;
            capture = recordingCapture;
            if (workerThread == null)
            {
                BridgeLog.info(TAG, "Audio recording not active");
                return true;
            }
        }

        capture.close();

        // Never wait while holding this monitor: the worker needs it to publish its final state.
        if (waitForWorkerThreadStopped(workerThread) == false)
        {
            synchronized (this)
            {
                setError(BridgeResult.Code.FAILURE, "stop_recording_failed", null);
            }
            return false;
        }
        return true;
    }

    /**
     * Handles notification that the active media player is prepared.
     *
     * @param   player          media player that raised the callback
     */
    private void handlePlaybackPrepared(MediaPlayer player)
    {
        Map<String, Object> eventData;
        try
        {
            synchronized (this)
            {
                if ((player == null) || (mediaPlayer != player)) return;
                player.start();
                audioPlayback.setStatus(AudioPlayback.Status.PLAYING);
                eventData = audioPlayback.buildStatusData();
            }
        }
        catch (RuntimeException e)
        {
            BridgeLog.warning(TAG, "Could not start prepared audio playback", e);
            handlePlaybackFinished(player, AudioPlayback.Status.ERROR);
            return;
        }
        publishEvent(BridgeProtocol.MODULE_AUDIO, BridgeProtocol.ACTION_PLAY, eventData);
    }

    /**
     * Finalizes the active playback session and publishes its final status.
     *
     * @param   player          media player that raised the callback
     * @param   status          completed or error status
     */
    private void handlePlaybackFinished(MediaPlayer player, AudioPlayback.Status status)
    {
        Map<String, Object> eventData;
        synchronized (this)
        {
            // Ignore callbacks belonging to a player that has already been replaced or stopped.
            if ((player == null) || (mediaPlayer != player)) return;
            audioPlayback.setStatus(status);
            eventData = audioPlayback.buildStatusData();
            releaseMediaPlayer(player);
        }
        publishEvent(BridgeProtocol.MODULE_AUDIO, BridgeProtocol.ACTION_PLAY, eventData);
    }

    /**
     * Releases the Android media player.
     *
     * @param   mediaPlayer     Android @c MediaPlayer instance to release
     */
    @Nullable
    private synchronized void releaseMediaPlayer(MediaPlayer mediaPlayer)
    {
        if (mediaPlayer == null) return;
        boolean activePlayer = (this.mediaPlayer == mediaPlayer);
        if (activePlayer) this.mediaPlayer = null;
        try
        {
            mediaPlayer.stop();
        }
        catch (RuntimeException ignored) {}
        try
        {
            mediaPlayer.release();
        }
        catch (RuntimeException ignored) {}
        if (activePlayer) audioPlayback.reset();
    }

    /**
     * Reads microphone frames on the recording worker and publishes the completed WAV.
     *
     * @param   capture         microphone capture opened by startRecording()
     * @param   length          number of seconds of audio to record
     * @param   filename        name of audio file, or @c null if file should not be saved
     */
    private void runRecording(AudioCapture capture, int length, String filename)
    {
        byte[] wavData = null;
        try
        {
            try (AudioCapture activeCapture = capture)
            {
                if (!activeCapture.isOpen()) return;
                activeCapture.setMuted(false);
                wavData = readRecording(activeCapture, length);
            }
            Map<String, Object> eventData = MapUtils.createMap("status", "completed", "size", wavData.length);
            if (filename != null)
            {
                String savedFile = saveAudio(wavData, filename);
                eventData.put("file", savedFile != null ? savedFile : "<save_failed>");
            }
            publishEvent(BridgeProtocol.MODULE_AUDIO, BridgeProtocol.ACTION_RECORD, eventData);
        }
        finally
        {
            synchronized (this)
            {
                if (recordingThread == Thread.currentThread())
                {
                    audioData = wavData;
                    recordingThread = null;
                }
            }
        }
    }

    /** Consumes queued PCM until the capture closes or the recording duration expires. */
    private byte[] readRecording(AudioCapture capture, int length)
    {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        output.write(new byte[AudioProperties.WAV_HEADER_SIZE], 0, AudioProperties.WAV_HEADER_SIZE);
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(length);
        try
        {
            while (capture.isOpen())
            {
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) break;
                AudioCapture.Frame frame = capture.readFrame(Math.max(1L, TimeUnit.NANOSECONDS.toMillis(remaining)));
                if (frame != null) output.write(frame.pcm, 0, frame.pcm.length);
            }
        }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        return writeWavHeader(output.toByteArray());
    }

    /**
     * Waits for the audio recording worker thread to stop.
     *
     * @param   workerThread    current audio recording thread
     *
     * @return  @c true if thread is stopped, @c false on error
     */
    private boolean waitForWorkerThreadStopped(Thread workerThread)
    {
        if (workerThread != null)
        {
            try
            {
                workerThread.join();
            }
            catch (InterruptedException e)
            {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return true;
    }

    /**
     * Retrieves audio data from cache.
     *
     * If a recording is currently in progress it is stopped before the in-memory @e WAV file is
     * returned.
     *
     * @return  MediaResult instance containing audio data
     */
    private MediaResult getRecordingFromCache()
    {
        // Stop an active recording before returning its in-memory WAV data.
        stopRecording();

        synchronized (this)
        {
            if ((audioData == null) || (audioData.length <= AudioProperties.WAV_HEADER_SIZE))
                return MediaResult.failure(BridgeResult.Code.NOT_AVAILABLE, "no recorded audio available");
             return MediaResult.success(audioData.clone(), toMimeType("WAV"));
        }
    }

    /**
     * Retrieves audio data retrieved from specified file.
     *
     * The file is retrieved from the directory specified by the @c AUDIO_DIRECTORY constant.
     *
     * @param   filename        name of audio file to retrieve
     *
     * @return  MediaResult instance containing audio data or error details
     */
    @NonNull
    private MediaResult getRecordingFromFile(String filename)
    {
        // Return error response if filename is not valid.
        if (StringUtils.isBlank(filename))
            return MediaResult.failure(BridgeResult.Code.INVALID_PARAMS, "audio file name is required");

        try
        {
            // Add extension if not already present.
            if (filename.lastIndexOf('.') <= filename.lastIndexOf(File.separatorChar)) filename += "." + AUDIO_FILE_EXTENSION;

            File audioDirectory = new File(Environment.getExternalStorageDirectory(), AUDIO_DIRECTORY);
            File audioFile = FileUtils.resolveChildFile(audioDirectory, filename);
            if (audioFile.isFile() == false) throw new IOException(audioFile.getName() +  " is not a file");

            // Read file contents.
            byte[] wavData = FileUtils.readFile(audioFile);
            if (wavData.length <= AudioProperties.WAV_HEADER_SIZE) throw new IOException(audioFile.getName() +  " does not contain audio data");

            return MediaResult.success(wavData, toMimeType("WAV"));
        }
        catch (Exception e)
        {
            BridgeLog.warning(TAG, "Failed to read audio file " + filename, e);
            return MediaResult.failure(BridgeResult.Code.FAILURE, "failed to read audio file");
        }
    }

    /**
     * Save the audio data to a file.
     *
     * The file is saved in the directory specified by the @c AUDIO_DIRECTORY directory constant. If
     * that directory does not yet exist it is created.
     *
     * @param   wavData         byte array containing WAV data
     * @param   filename        name of audio file, or @c null if file should not be saved
     *
     * @return  @c absolute path name if file was successfully saved, @c null on failure
     */
    private String saveAudio(byte[] wavData, String filename)
    {
        // Return null if WAV data is not available or file name is not specified.
        if ((wavData == null) || (StringUtils.isBlank(filename))) return null;

        try
        {
            // Add extension if not already present.
            if (filename.lastIndexOf('.') <= filename.lastIndexOf(File.separatorChar)) filename += "." + AUDIO_FILE_EXTENSION;

            // Create the bridge audio directory if necessary.
            File audioDirectory = new File(Environment.getExternalStorageDirectory(), AUDIO_DIRECTORY);
            FileUtils.ensureDirectory(audioDirectory);

            // Resolve and validate the requested path before writing the WAV data.
            File audioFile = FileUtils.resolveChildFile(audioDirectory, filename);

            // Write file contents.
            FileUtils.writeFile(audioFile, wavData);
            BridgeLog.debug(TAG, "Audio saved to " + audioFile.getPath());
            return audioFile.getAbsolutePath();
        }
        catch (Exception e)
        {
            BridgeLog.warning(TAG, "Failed to save audio", e);
            return null;
        }
    }

    /**
     * Inserts a WAV header into a byte array containing audio data.
     *
     * @param  recording        byte array containing audio data
     *
     * The byte array represented by @p recording contains
     */
    @NonNull
    public static byte[] writeWavHeader(byte[] recording)
    {
        CommonUtils.copyStringToByteArray(recording, 0, "RIFF");
        CommonUtils.copyIntToByteArray(recording, 4, recording.length - 8);
        CommonUtils.copyStringToByteArray(recording, 8, "WAVE");
        CommonUtils.copyStringToByteArray(recording, 12, "fmt ");
        CommonUtils.copyIntToByteArray(recording, 16, 16);
        CommonUtils.copyShortToByteArray(recording, 20, 1);
        CommonUtils.copyShortToByteArray(recording, 22, AudioProperties.PCM_CHANNEL_COUNT);
        CommonUtils.copyIntToByteArray(recording, 24, AudioProperties.PCM_SAMPLE_RATE_HZ);
        CommonUtils.copyIntToByteArray(recording, 28, AudioProperties.PCM_BYTES_PER_SECOND);
        CommonUtils.copyShortToByteArray(recording, 32, AudioProperties.PCM_BYTES_PER_FRAME);
        CommonUtils.copyShortToByteArray(recording, 34, AudioProperties.PCM_BITS_PER_SAMPLE);
        CommonUtils.copyStringToByteArray(recording, 36, "data");
        CommonUtils.copyIntToByteArray(recording, 40, recording.length - AudioProperties.WAV_HEADER_SIZE);
        return recording;
    }

    /**
     * Helper class for managing audio playback details.
     */
    private static final class AudioPlayback
    {
        /** Unique id for current playback operation. */
        private String id = "";

        /** Audio source. */
        private String source = "";

        /** Audio source type (URL or local file). */
        private String type = "";

        /** Audio stream used for playing audio. */
        private AudioChannel channel = AudioChannel.fromId(DEFAULT_AUDIO_CHANNEL);

        /** Playback status. */
        private Status status = Status.IDLE;

        /**
         * Copies the specified values to member variable.
         *
         * @param   id          unique id for current playback operation
         * @param   source      audio source
         * @param   type        audio source type (URL or local file)
         * @param   channel     audio channel used for playing audio
         * @param   status      audio playback status
         */
        void set(String id, String source, String type, AudioChannel channel, Status status)
        {
            this.id = (id != null) ? id : "";
            this.source = (source != null) ? source : "";
            this.type = (type != null) ? type : "";
            this.channel = channel;
            this.status = status;
        }

        /**
         * Resets member variables to their initial values.
         */
        void reset()
        {
            id = "";
            source = "";
            type = "";
            channel = AudioChannel.fromId(DEFAULT_AUDIO_CHANNEL);
            status = Status.IDLE;
        }

        /**
         * Sets the current playback status.
         *
         * @param   status     new playback status
         */
        void setStatus(Status status)
        {
            this.status = status;
        }

        /**
         * Returns @c true if media player is available for playing audio.
         *
         * @return  @c true if media player is available for playing audio, @c false if unavailable
         */
        boolean isAvailable()
        {
            return (status != Status.PREPARING) && (status != Status.PLAYING);
        }

        /**
         * Build a data map containing playback status data.
         *
         * @return  Java @c Map instance containing playback status data
         */
        @NonNull
        Map<String, Object> buildStatusData()
        {
            if (status != Status.IDLE) return MapUtils.createMap(
                "id", id,
                "source", source,
                "type", type,
                "stream", channel.name(),
                "status", status.name().toLowerCase());
            else return MapUtils.createMap("status", status.name().toLowerCase());
        }

        /**
         * Enumerator specifying audio playback status.
         */
        enum Status
        {
            IDLE,
            PREPARING,
            PLAYING,
            COMPLETED,
            ERROR
        }
    }
}
