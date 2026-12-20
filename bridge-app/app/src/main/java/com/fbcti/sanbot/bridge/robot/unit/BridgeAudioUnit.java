/**
 * @file        BridgeAudioUnit.java
 * @brief       Implements BridgeAudioUnit class.
 */
package com.fbcti.sanbot.bridge.robot.unit;

import android.media.AudioManager;
import android.media.AudioTrack;
import android.media.MediaPlayer;
import android.os.Environment;
import android.support.annotation.NonNull;
import android.support.annotation.Nullable;

import com.fbcti.sanbot.bridge.BuildConfig;
import com.fbcti.sanbot.bridge.app.BridgeService.AudioMode;
import com.fbcti.sanbot.bridge.app.BridgeServiceHost;
import com.fbcti.sanbot.bridge.robot.BridgeResult;
import com.fbcti.sanbot.bridge.robot.DataResult;
import com.fbcti.sanbot.bridge.robot.MediaResult;
import com.fbcti.sanbot.bridge.robot.camera.interfaces.BridgeAudioManager;
import com.fbcti.sanbot.bridge.robot.media.AudioCapture;
import com.fbcti.sanbot.bridge.robot.media.AudioChannel;
import com.fbcti.sanbot.bridge.robot.media.AudioFormat;
import com.fbcti.sanbot.bridge.transport.BridgeProtocol;
import com.fbcti.sanbot.bridge.util.BridgeLog;
import com.fbcti.sanbot.bridge.util.CommonUtils;
import com.fbcti.sanbot.bridge.util.FileUtils;
import com.fbcti.sanbot.bridge.util.MapUtils;
import com.fbcti.sanbot.bridge.util.StringUtils;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.net.Socket;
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
 * This class extends the abstract BridgeUnit class to provide access to the Android speaker through
 * the Android AudioManager API, and the Sanbot microphone through the SanbotCameraManager instance
 * that owns the Sanbot @c HDCameraManager API instance. Local audio files can be played and live
 * audio can be streamed to the speaker, captured audio can be streamed to audio clients or can be
 * recorded locally.
 *
 * Only the PCM audio format is suported. The microphone always audio as a single channel (mono), at
 * a rate of 8000 samples per second, using 16 bits per sample. The audio player supports playing
 * both mono and stereo audio, and sample rates up to 48000 samples per second.
 *
 * For each audio client an AudioCapure instance is created that queues captured audio. A thread
 * created by the WebSocketTransport class retrieves audio frames from the queue and send it to the
 * client. A dedicated AudioCapture instance is created for recording audio. Since each AudioCapture
 * instance manages its own queue audio a slow consumer can not block other consumers from taking
 * frames from the queue.
 *
 * @version     1.1.002
 * @date        19 Dec 2026
 * @author      Ferry Blaazer
 * @copyright   2026 FBCTI
 * @since       1.0.001
 * @changelog
 * - media playbacks are queued if requested (1.1.002)
 * - audio streaming added (1.1.001)
 * - initial version (1.0.001)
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

    /** Bridge audio manager providing record audio capabilities, */
    private BridgeAudioManager bridgeAudioManager = null;

    /** Map specifying cached volume for each audio stream type. */
    private final Map<Integer, Integer> volume = new HashMap<>();

    /** Audio mode supplied by the bridge service. */
    private AudioMode audioMode = AudioMode.NONE;

    /** Dedicated audio capture for audio recording. */
    private AudioCapture recordingCapture;

    /** Audio captures for live audio streaming. */
    private final Set<AudioCapture> streamingCaptures = new CopyOnWriteArraySet<>();

    /** Active thread responsible for recording audio from the microphone. */
    private Thread recordAudioThread = null;

    /** Active thread responsible for playing audio through the speaker. */
    private Thread playAudioThread;

    /** Latest completed recording data, or @c null if no recording has completed yet. */
    private byte[] audioRecording = null;

    /** Media item being prepared or played. */
    private AudioPlayback mediaPlayback;

    /** Media items waiting to be played. */
    private final ArrayDeque<AudioPlayback> mediaPlaybackQueue = new ArrayDeque<>();

    /** Incoming audio data waiting to be played. */
    private final ArrayDeque<byte[]> audioPlaybackQueue = new ArrayDeque<>();

    /** Total bytes waiting in the playback queue. */
    private int audioPlaybackQueueBytes;

    /** Socket supplying on which audio data is received. */
    private Socket audioSocket;

    /** Active output track, used to pause a pending write when playback is stopped. */
    private AudioTrack audioTrack;

    /** Number of dropped frames in live audio streams. */
    private final AtomicLong audioStreamDroppedFrames = new AtomicLong();

    /** Flag indicating that shutdown is in progress. */
    private boolean shuttingDown = false;

    //region *** CONSTRUCTORS ***

    /**
     * Creates a new SanbotAudioUnit instance.
     *
     * The base class constructor is called to copy the callback host to a member variable.
     *
     * @param   serviceHost     callback host used to invoke service operations
     *
     * The @p serviceHost parameter represents an implementation of the BridgeServiceHost interface
     * that allows this class to forward bridge unit events to be published by the BridgeService
     * instance.
     */
    public BridgeAudioUnit(BridgeServiceHost serviceHost)
    {
        super(serviceHost);
    }

    //endregion

    //region *** PUBLIC METHODS ***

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
     * Mutes or unmutes the specified audio output streams.
     *
     * The Bridge service handles microphone muting through its audio mode.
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
            if ((channel == null) || (channel == AudioChannel.NONE) || (channel == AudioChannel.MIC) || (mute == null)) continue;
            if (muteStream(channel.id(), mute) == false) fails.add(channel.type());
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
     * @param   channels        list of audio channels for which to retrieve volume
     *
     * If @p channels equals @c null the volume for all supported audio streams is returned.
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
     * Queues or starts playback of a local audio file or remote audio stream.
     *
     * An idle player starts preparing the requested item immediately. If queueing is enabled,
     * an active player finishes its current item before starting the next one in arrival order.
     * Otherwise the current player is released and pending items are discarded.
     *
     * @param   source          audio source
     * @param   sourceType      audio source type (local file or URL)
     * @param   channel         audio channel on which to play audio, or @c NONE to use default
     * @param   queue           @c true to queue playback, @c false to interrupt current playback
     *
     * @return  DataResult instance containing operation result
     */
    @NonNull
    public synchronized DataResult startMediaPlayback(String source, int sourceType, AudioChannel channel, boolean queue)
    {
        if (shuttingDown) return DataResult.notavailable("audio unit is shutting down");
        if (!audioMode.allowsOutput())
            return DataResult.failure(BridgeResult.Code.NOT_READY, "audio mode does not allow media playback");

        // If audio is being recorded playing audio is not allowed.
        if ((recordAudioThread != null) || (bridgeAudioManager == null) || (bridgeAudioManager.isAudioAvailable() == false))
            return DataResult.notavailable("audio device is busy recording audio");

        // Set default stream type if stream type is not specified.
        if (channel == AudioChannel.NONE) channel = AudioChannel.fromId(DEFAULT_AUDIO_CHANNEL);
        if (channel == null) return DataResult.failure("invalid_audio_channel");

        try
        {
            if (sourceType != BridgeProtocol.SOURCE_URL)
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

                source = audioFilePath;
            }
        }
        catch (Exception e)
        {
            BridgeLog.warning(TAG, "Audio playback failed", e);
            return DataResult.failure("audio playback failed", e.getClass().getSimpleName());
        }

        AudioPlayback playback = new AudioPlayback(source, sourceType, channel);
        if (queue && mediaPlayer != null)
        {
            mediaPlaybackQueue.addLast(playback);
            Map<String, Object> data = playback.buildData();
            data.put("position", mediaPlaybackQueue.size());
            return DataResult.success(data);
        }
        if (queue == false)
        {
            mediaPlaybackQueue.clear();
            releaseMediaPlayer();
        }
        return prepareMediaPlayback(playback);
    }

    /**
     * Starts recording audio to a local audio file.
     *
     * If the recording is to be saved, at least 150% of the estimated WAV file size must be
     * available. If this is not the case an error response is returned. A dedicated AudioCapture
     * instance is created and the worker thread that retrieves data from this capture and write it
     * to file is started. Recording ends if either the maximum audio length has been reached or a
     * request to stop recording is received.
     *
     * @param   filename        name of audio file, or @c null if file should not be saved
     * @param   duration        maximum recording duration in seconds, or 0 for default duration
     *
     * @return  DataResult instance specifying operation result
     */
    @NonNull
    public synchronized DataResult startRecording(String filename, int duration)
    {
        if (shuttingDown) return DataResult.notavailable("audio unit is shutting down");

        // If audio is being recorded playing audio is not allowed.
        if (mediaPlayer != null) return DataResult.notavailable("audio device is busy playing audio");

        // The worker may not have started yet.
        if (recordAudioThread != null) return DataResult.notavailable("audio device is busy recording audio");

        // Return if in emulator mode.
        if (unitStatus == UnitStatus.EMULATED) return DataResult.emulated();

        // Return error response if camera manager is not available.
        if ((bridgeAudioManager == null) || (bridgeAudioManager.isAudioAvailable() == false))
            return setError(BridgeResult.Code.NOT_READY, "audio_record_failed", "Sanbot audio recording not available");

        // Set default duration if duration is 0.
        final int seconds = (duration > 0) ? duration : AUDIO_RECORDING_DEFAULT_DURATION;

        // A memory-only recording does not consume filesystem space. If the recording is to be
        // saved, ensure external storage has at least 150% of the estimated WAV file size
        // available.
        if (filename != null)
        {
            long estimatedBytes = AudioFormat.WAV_HEADER_SIZE + (long)AudioFormat.PCM_BYTES_PER_SECOND * seconds;
            Boolean spaceAvailable = FileUtils.checkAvailableSpace( Environment.getExternalStorageDirectory(), estimatedBytes, 150);
            if (spaceAvailable == null) return DataResult.failure("storage_space_compute_error");
            if (spaceAvailable == false) return DataResult.failure("storage_space_insufficient");
        }

        // Creates a dedciate AudioCapture instance.
        AudioCapture capture = bridgeAudioManager.openAudioStream(true, null, null);
        if (capture == null)
        {
            DataResult error = bridgeAudioManager.getError();
            return error == null
                ? setError(BridgeResult.Code.NOT_READY, "audio_record_failed", "Sanbot audio recording not available")
                : setError(error);
        }

        // Create and start worker thread.
        Thread worker = new Thread(() -> recordAudio(capture, seconds, filename), "AudioRecording");
        audioRecording = null;
        recordingCapture = capture;
        recordAudioThread = worker;
        try
        {
            worker.start();
        }
        catch (RuntimeException e)
        {
            recordAudioThread = null;
            capture.close();
            return setError(BridgeResult.Code.FAILURE, "audio_record_failed", e.getClass().getSimpleName());
        }

        return DataResult.success();
    }

    /**
     * Stops audio playback and recording.
     *
     * Both audio playback and audio recording are stopped. Audio streaming is not stopped.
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
     * Rettuns the list of available audio recordings.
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
     * Retrieves an audio recording.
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
     * Removes a single audio recording or all audio recordings.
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

    /**
     * Starts live audio capture.
     *
     * The SanbotCameraManager instance is requested to open the stream and return an AudioCapture
     * instance for the stream. The AudioCapture instance is added to the list of active audio
     * captures before checking it is still open. If closed, it is removed from the list again.
     *
     * The WebSocket transport class is responsible for retrieving audio data from the AudioCapture
     * instance and send it so the client(s).
     *
     * @return  AudioCapture instance, or @c null audio capture is unavailable
     */
    @Nullable
    public synchronized AudioCapture startLiveCapture()
    {
        if (shuttingDown || (bridgeAudioManager == null)) return null;

        boolean muted = (audioMode.allowsInput() == false);
        AudioCapture capture = bridgeAudioManager.openAudioStream(muted, audioStreamDroppedFrames, new AudioCapture.CloseListener()
        {
            @Override
            public void onClosed(AudioCapture capture)
            {
                streamingCaptures.remove(capture);
            }
        });

        // Add capture to active captures. By adding it first and removing it again if not open the
        // the integrity of the registry is guaranteed if another thread closes the capture.
        if (capture == null) return null;
        streamingCaptures.add(capture);
        if (capture.isOpen()) return capture;
        streamingCaptures.remove(capture);
        return null;
    }

    /**
     * Plays audio data received on the specified socket through the speaker.
     *
     * The received audio data is added to the playback queue. A new playback thread is started if
     * not already active, and the thread is notified new audio data has arrived on the queue.
     *
     * @param   socket          WebSocket client supplying the audio
     * @param   format          audio format negotiated by client
     * @param   pcm             signed 16-bit little-endian audio samples
     */
    public synchronized void playLiveAudio(Socket socket, AudioFormat format, byte[] pcm)
    {
        // Exit if not ready to playd audio.
        if ((shuttingDown) || (audioMode.allowsOutput() == false) || (androidAudioManager == null) || (socket.isClosed())) return;

        // Exit if audio data can not be played.
        int queueLimit = format.getSampleRate()*format.bytesPerFrame()/2;
        if ((pcm.length == 0) || (pcm.length % format.bytesPerFrame() != 0) || (pcm.length > queueLimit)) return;

        // Check if an audio writer worker thread is already active. If data received from another
        // client is being played stop that playback.
        if (playAudioThread != null)
        {
            if ((audioSocket != null) && (audioSocket != socket) && (audioSocket.isClosed())) stopLivePlayback();
            if ((audioSocket != socket) || (playAudioThread.isInterrupted())) return;
        }

        // Remove oldest data in queue if there is not enough room for newly recevied data.
        while (audioPlaybackQueueBytes + pcm.length > queueLimit)
            audioPlaybackQueueBytes -= audioPlaybackQueue.removeFirst().length;
        audioPlaybackQueue.addLast(pcm);
        audioPlaybackQueueBytes += pcm.length;

        // Start new playback thread if thread is not already active.
        if (playAudioThread == null)
        {
            audioSocket = socket;
            playAudioThread = new Thread(() -> playLiveAudio(format), "live audio playback");
            playAudioThread.start();
        }

        // Notify threads new audio has arrived in the queue.
        notifyAll();
    }

    /** @} */

    /* *********************************************************************************************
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
        audioRecording = null;
        recordAudioThread = null;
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
            liveStreams = new ArrayList<>(streamingCaptures);
        }
        for (AudioCapture stream : liveStreams) stream.close();
        stopAudio();
        synchronized (this)
        {
            audioRecording = null;
            recordAudioThread = null;
            recordingCapture = null;
        }
    }

    /**
     * Sets the audio status.
     *
     * If the requested audio mode no longer allows playing audio stopPlayback() is called to stop
     * playing. Each AudioCapture instance is muted if the requesdted mode does not allow audio
     * input.
     *
     * @param   mode            requested audio mode
     */
    public synchronized void setAudioMode(@NonNull AudioMode mode)
    {
        boolean stopOutput = ((audioMode.allowsOutput()) && (mode.allowsOutput() == false));
        audioMode = mode;
        if (stopOutput) stopPlayback();
        for (AudioCapture capture : streamingCaptures) capture.setMuted(!mode.allowsInput());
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
        data.put("audioStreamClients", streamingCaptures.size());
        data.put("audioStreamDroppedFrames", audioStreamDroppedFrames.get());
        data.put("audioPlayback", (mediaPlayback == null) ? MapUtils.createMap("status", "idle") : mediaPlayback.buildStatusData());
        Map<String, Object> recordingData = new LinkedHashMap<>();
        recordingData.put("status", (recordAudioThread != null) ? "recording" : "idle");
        recordingData.put("storedByteCount", (audioRecording != null) ? audioRecording.length : 0);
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

    //endregion

    //region *** PRIVATE METHODS ***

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
     * Prepares a media item to be played.
     *
     * A new Android @c MediaPlayer instance is created for the item, the stream type and data
     * source are set and the event handlers are added.
     *
     * @param   playback        media item to prepare
     *
     * @return  DataResult containing the playback data with position 0 or the setup error
     */
    private DataResult prepareMediaPlayback(AudioPlayback playback)
    {
        try
        {
            mediaPlayback = playback;
            playback.status = AudioPlayback.Status.PREPARING;
            mediaPlayer = new MediaPlayer();
            mediaPlayer.setAudioStreamType(playback.channel.id());
            mediaPlayer.setDataSource(playback.source);
            mediaPlayer.setOnPreparedListener(player -> mediaPlayerReady(player));
            mediaPlayer.setOnCompletionListener(player -> mediaPlaybackFinished(player, AudioPlayback.Status.COMPLETED));
            mediaPlayer.setOnErrorListener((player, type, data) ->
            {
                mediaPlaybackFinished(player, AudioPlayback.Status.ERROR);
                return true;
            });
            mediaPlayer.prepareAsync();
            Map<String, Object> data = playback.buildData();
            data.put("position", 0);
            return DataResult.success(data);
        }
        catch (Exception e)
        {
            releaseMediaPlayer();
            playback.status = AudioPlayback.Status.ERROR;
            BridgeLog.warning(TAG, "Audio playback failed", e);
            return DataResult.failure("audio playback failed", e.getClass().getSimpleName());
        }
    }

    /**
     * Handles notification that the Android media player is ready.
     *
     * If playing audio is allowed the media player is started, if not it is released.
     *
     * @param   player          Android @c MediaPlayer instance that raised the callback
     */
    private void mediaPlayerReady(MediaPlayer player)
    {
        Map<String, Object> eventData;
        try
        {
            synchronized (this)
            {
                if ((player == null) || (mediaPlayer != player)) return;
                if (shuttingDown || (audioMode.allowsOutput() == false))
                {
                    releaseMediaPlayer();
                    return;
                }
                player.start();
                mediaPlayback.status = AudioPlayback.Status.PLAYING;
                eventData = mediaPlayback.buildStatusData();
            }
        }
        catch (RuntimeException e)
        {
            BridgeLog.warning(TAG, "Could not start prepared audio playback", e);
            mediaPlaybackFinished(player, AudioPlayback.Status.ERROR);
            return;
        }
        publishEvent(BridgeProtocol.MODULE_AUDIO, BridgeProtocol.ACTION_PLAY, eventData);
    }

    /**
     * Finalizes the current item, advances the queue, and publishes completed or failed items.
     *
     * @param   player          Android @c MediaPlayer instance that raised the callback
     * @param   status          completed or error status
     */
    private void mediaPlaybackFinished(MediaPlayer player, AudioPlayback.Status status)
    {
        List<Map<String, Object>> events = new ArrayList<>();
        synchronized (this)
        {
            // Ignore callbacks belonging to a player that has already been replaced or stopped.
            if ((player == null) || (mediaPlayer != player)) return;
            mediaPlayback.status = status;
            Map<String, Object> finished = mediaPlayback.buildStatusData();
            events.add(finished);
            releaseMediaPlayer();
            while ((shuttingDown == false) && (audioMode.allowsOutput()) && (mediaPlaybackQueue.isEmpty() == false))
            {
                AudioPlayback next = mediaPlaybackQueue.removeFirst();
                prepareMediaPlayback(next);
                if (mediaPlayer != null)
                {
                    finished.put("next", MapUtils.createMap("id", next.id, "source", next.source));
                    break;
                }
                events.add(next.buildStatusData());
            }
        }
        for (Map<String, Object> event : events)
            publishEvent(BridgeProtocol.MODULE_AUDIO, BridgeProtocol.ACTION_PLAY, event);
    }

    /**
     * Releases the current Android @c MediaPlayer instance.
     */
    private void releaseMediaPlayer()
    {
        MediaPlayer player = mediaPlayer;
        mediaPlayer = null;
        mediaPlayback = null;
        if (player == null) return;
        try
        {
            player.stop();
        }
        catch (RuntimeException ignored) {}
        try
        {
            player.release();
        }
        catch (RuntimeException ignored) {}
    }

    /**
     * Writes captured audio frames to a WAV file.
     *
     * @param   capture         dedicated AudioCapture instance for audio recording
     * @param   length          number of seconds of audio to record
     * @param   filename        name of WAV file, or @c null if file should not be saved
     */
    private void recordAudio(AudioCapture capture, int length, String filename)
    {
        byte[] wavData = null;
        try
        {
            try (AudioCapture activeCapture = capture)
            {
                if (!activeCapture.isOpen()) return;
                activeCapture.setMuted(false);
                wavData = startRecording(activeCapture, length);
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
                if (recordAudioThread == Thread.currentThread())
                {
                    audioRecording = wavData;
                    recordAudioThread = null;
                }
            }
        }
    }

    /**
     * Writes audio frames retrieved from the queue to a byte array.
     *
     * A output stream is created with empty bytes at the start to contain a WAV-header. While the
     * dedicated AudioCapture instance for audio recording is open and still the maximum duration of
     * the recording is not yet exceeded audio frames are retrieved from the queue and added to the
     * byte array. Once recording has stopped, the WAV-header is inserted.
     *
     * @param   capture         dedicated AudioCapture instance for audio recording
     * @param   length          maximum length of recording ins seconds
     *
     * @return  byte array containing WAV audio data
     */
    @NonNull
    private byte[] startRecording(@NonNull AudioCapture capture, int length)
    {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        output.write(new byte[AudioFormat.WAV_HEADER_SIZE], 0, AudioFormat.WAV_HEADER_SIZE);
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

        // Create byte array from output stream and insert WAV header.
        byte[] recording = output.toByteArray();
        writeWavHeader(recording);
        return recording;
    }

    /**
     * Stops recording audio.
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
            workerThread = recordAudioThread;
            capture = recordingCapture;
            if (workerThread == null)
            {
                BridgeLog.info(TAG, "Audio recording not active");
                return true;
            }
        }

        capture.close();

        // Never wait while holding this monitor: the worker needs it to publish its final state.
        if (waitForRecordingThreadStopped(workerThread) == false)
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
     * Inserts a WAV header into a byte array containing audio data.
     *
     * @param  recording        byte array containing audio data
     */
    @NonNull
    public void writeWavHeader(byte[] recording)
    {
        CommonUtils.copyStringToByteArray(recording, 0, "RIFF");
        CommonUtils.copyIntToByteArray(recording, 4, recording.length - 8);
        CommonUtils.copyStringToByteArray(recording, 8, "WAVE");
        CommonUtils.copyStringToByteArray(recording, 12, "fmt ");
        CommonUtils.copyIntToByteArray(recording, 16, 16);
        CommonUtils.copyShortToByteArray(recording, 20, 1);
        CommonUtils.copyShortToByteArray(recording, 22, AudioFormat.PCM_CHANNEL_COUNT);
        CommonUtils.copyIntToByteArray(recording, 24, AudioFormat.PCM_SAMPLE_RATE_HZ);
        CommonUtils.copyIntToByteArray(recording, 28, AudioFormat.PCM_BYTES_PER_SECOND);
        CommonUtils.copyShortToByteArray(recording, 32, AudioFormat.PCM_BYTES_PER_FRAME);
        CommonUtils.copyShortToByteArray(recording, 34, AudioFormat.PCM_BITS_PER_SAMPLE);
        CommonUtils.copyStringToByteArray(recording, 36, "data");
        CommonUtils.copyIntToByteArray(recording, 40, recording.length - AudioFormat.WAV_HEADER_SIZE);
    }


    /**
     * Waits for the audio recording worker thread to stop.
     *
     * @param   workerThread    current audio recording thread
     *
     * @return  @c true if thread is stopped, @c false on error
     */
    private boolean waitForRecordingThreadStopped(Thread workerThread)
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
            if ((audioRecording == null) || (audioRecording.length <= AudioFormat.WAV_HEADER_SIZE))
                return MediaResult.failure(BridgeResult.Code.NOT_AVAILABLE, "no recorded audio available");
             return MediaResult.success(audioRecording.clone(), toMimeType("WAV"));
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
            if (wavData.length <= AudioFormat.WAV_HEADER_SIZE) throw new IOException(audioFile.getName() +  " does not contain audio data");

            return MediaResult.success(wavData, toMimeType("WAV"));
        }
        catch (Exception e)
        {
            BridgeLog.warning(TAG, "Failed to read audio file " + filename, e);
            return MediaResult.failure(BridgeResult.Code.FAILURE, "failed to read audio file");
        }
    }

    /**
     * Saves audio data to a file.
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
     * Plays audio frames retrieved from live playback queue.
     *
     * An Android @c AudioTrack instance is created to manage and play a single audio resource.
     * While the worker thread running this method is not interrupted, audio frames are retrieved
     * from the live playback queue and played.
     *
     * @param   format         audio format negotiated by client
     */
    private void playLiveAudio(AudioFormat format)
    {
        Thread writer = Thread.currentThread();
        AudioTrack track = null;
        try
        {
            int minBufferSize = format.minPlaybackBufferSize();
            if (minBufferSize <= 0) throw new IllegalStateException("audio format unavailable");

            int sampleRate = format.getSampleRate();
            int bufferSize = sampleRate*LIVE_PLAYBACK_BUFFER_MS/1000*format.bytesPerFrame();

            // Create Android AudioTrack.
            track = new AudioTrack(DEFAULT_AUDIO_CHANNEL, sampleRate, format.channelMask(),
                android.media.AudioFormat.ENCODING_PCM_16BIT, Math.max(minBufferSize, bufferSize), AudioTrack.MODE_STREAM);
            if (track.getState() != AudioTrack.STATE_INITIALIZED) throw new IllegalStateException("PCM output could not be initialized");

            // Starts the Android AudioTrack.
            synchronized (this)
            {
                if (writer.isInterrupted()) return;
                track.play();
                audioTrack = track;
            }

            // While the worker thread is not interrupted retrieve the next audio frame from queue
            // and write it to the AudioTrack.
            while (writer.isInterrupted() == false)
            {
                byte[] pcm;
                synchronized (this)
                {
                    // Wait until data is received on queue.
                    while ((audioPlaybackQueue.isEmpty()) && (writer.isInterrupted() == false)) wait();
                    if (writer.isInterrupted()) break;

                    // Get first frame from and remove it from queue.
                    pcm = audioPlaybackQueue.removeFirst();
                    audioPlaybackQueueBytes -= pcm.length;
                }

                // Wtite frame to AudioTrack.
                int offset = 0;
                while ((offset < pcm.length) && (writer.isInterrupted() == false))
                {
                    int written = track.write(pcm, offset, pcm.length - offset);
                    if (written <= 0) throw new IllegalStateException("audio output write failed with code " + written);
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
            synchronized (this) { audioTrack = null; }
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
                    audioPlaybackQueue.clear();
                    audioPlaybackQueueBytes = 0;
                    playAudioThread = null;
                    audioSocket = null;
                }
            }
        }
    }

    /**
     * Stops playing live audio.
     *
     * The worker thread responsible for playing live audio is interrupted, and the Android
     * @c AudioTrack is paused.
     */
    private void stopLivePlayback()
    {
        audioSocket = null;
        if (playAudioThread != null) playAudioThread.interrupt();
        audioPlaybackQueue.clear();
        audioPlaybackQueueBytes = 0;
        if (audioTrack != null)
        {
            try
            {
                audioTrack.pause();
                audioTrack.flush();
            }
            catch (RuntimeException e)
            {
                BridgeLog.warning(TAG, "Failed to flush live audio output", e);
            }
        }
    }

    /**
     * Stops all audio playback.
     *
     * Clears queued media, releases the Android media player, and stops playing live audio.
     *
     * @return  this method always returns @c true
     */
    private synchronized boolean stopPlayback()
    {
        mediaPlaybackQueue.clear();
        releaseMediaPlayer();
        stopLivePlayback();
        BridgeLog.debug(TAG, "Audio playback stopped");
        return true;
    }

    //endregion

    //region *** CLASS AudioPlayback ***

    /**
     * A local file or URL and its playback status.
     */
    private static final class AudioPlayback
    {
        /** Unique id for this playback operation. */
        private final String id = UUID.randomUUID().toString();

        /** Audio source. */
        private final String source;

        /** Audio source type (URL or local file). */
        private final String type;

        /** Audio stream used for playing audio. */
        private final AudioChannel channel;

        /** Playback status once preparation begins. */
        private Status status;

        /* *****************************************************************************************
         * CONSTRUCTORS
         ******************************************************************************************/

        /**
         * Creates an item for the specified source and output channel.
         *
         * @param   source          audio source
         * @param   sourceType      audio source type (URL or local file)
         * @param   channel         audio stream used for playing audio
         */
        AudioPlayback(String source, int sourceType, AudioChannel channel)
        {
            this.source = source;
            this.type = (sourceType == BridgeProtocol.SOURCE_URL) ? "url" : "file";
            this.channel = channel;
        }

        /*******************************************************************************************
         * PACKAGE-PRIVATE METHODS
         ******************************************************************************************/

        /**
         * Builds a data map identifying the playback item.
         *
         * @return  Java @c Map instance containing playback item data
         */
        @NonNull
        Map<String, Object> buildData()
        {
            return MapUtils.createMap("id", id, "source", source, "type", type, "stream", channel.name());
        }

        /**
         * Builds a data map containing playback item data and current status.
         *
         * @return  Java @c Map instance containing playback status data
         */
        @NonNull
        Map<String, Object> buildStatusData()
        {
            Map<String, Object> data = buildData();
            data.put("status", status.name().toLowerCase(java.util.Locale.ROOT));
            return data;
        }

        /* *****************************************************************************************
         * ENUMERATORS
         ******************************************************************************************/

        /** Playback status reported in unit status data and events. */
        enum Status
        {
            PREPARING,
            PLAYING,
            COMPLETED,
            ERROR
        }
    }

    //endregion
}
