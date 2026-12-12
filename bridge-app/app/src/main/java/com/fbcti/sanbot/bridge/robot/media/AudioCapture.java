/**
 * @file        AudioCapture.java
 * @brief       Implements the AudioCapture class.
 */
package com.fbcti.sanbot.bridge.robot.media;

import android.support.annotation.NonNull;
import android.support.annotation.Nullable;

import com.fbcti.sanbot.bridge.util.MapUtils;

import java.util.ArrayDeque;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Represents audio stream and its audio frame queue.
 *
 * This class implements a firts-in-first-out queue for audio frames received from the microphone
 * controlled by SanbotCameraManager. An instance of this class is created for each client
 * connection so slower connections do not block de-queueing frames. A WebSocket sender or recorder
 * takes the oldest frame from its own queue. When adding a frame would exceed the queue's byte
 * limit, older frames are discarded so the consumer can catch up.
 */
public final class AudioCapture implements AutoCloseable
{
    /** Frame queue. */
    private final ArrayDeque<Frame> frames = new ArrayDeque<>();

    /** Number of queues bytes. */
    private int queuedBytes;

    /** Flag specifying is audio stream is muted. */
    private volatile boolean muted;

    /** Flag specifying is audio stream is open (accepting frames). */
    private volatile boolean open;

    /** Listener for close events. */
    private final CloseListener closeListener;

    /**
     * Optional shared counter for dropped audio frames.
     *
     * This counter is owned by the transport class so it can be shared by all AudioCapture
     * instances.
     */
    private final AtomicLong droppedFrameCount;

    /** Total number of received audio frames. */
    private long totalFrames;

    /** Total number of received bytes */
    private long totalBytes;

    /** Total number of dropped audio frames. */
    private long totalDrops;

    /** Smallest size of received audio frames. */
    private int minFrameSize;

    /** Largest size of received audio frames. */
    private int maxFrameSize;

    /** Size of last received audio frame. */
    private int lastFrameSize;

    /** Start time of current audio capture session. */
    private final long captureStartTime = System.currentTimeMillis();

    /** Timestamp of last received audio frame. */
    private long lastFrameCaptureTime;

    /** Aggregated time between consecutive received audio frames. */
    private long interFrameTime;

    //endregion

    //region *** CONSTRUCTORS ***

    /**
     * Creates a new AudioCapture instance
     *
     * Constructor arguments are copied the member variables, and the @c open flag is set.
     *
     * @param   droppedFrameCount   shared counter for dropped audio frames
     * @param   closeListener       callback handling close events
     */
    public AudioCapture(@Nullable AtomicLong droppedFrameCount, CloseListener closeListener)
    {
        this.droppedFrameCount = droppedFrameCount;
        this.closeListener = closeListener;
        open = true;
    }

    //endregion

    //region *** PUBLIC METHODS ***

    /**
     * Adds the received audio frame to the queue.
     *
     * If the stream is no longer open or is muted the frame is ignored. Waiting threads are
     * notified a new frame arrived on the queue.
     *
     * @param   frame           frame containing read-only PCM audio data
     */
    public synchronized void enqueue(@NonNull Frame frame)
    {
        int size = frame.pcm.length;
        if ((open == false) || (muted) || (size == 0)) return;

        totalFrames++;
        totalBytes += size;
        lastFrameSize = size;
        if (minFrameSize == 0 || size < minFrameSize) minFrameSize = size;
        if (size > maxFrameSize) maxFrameSize = size;
        if (lastFrameCaptureTime > 0) interFrameTime += Math.max(0, frame.captureTime - lastFrameCaptureTime);
        lastFrameCaptureTime = frame.captureTime;

        if (size > AudioProperties.PCM_QUEUE_LIMIT_BYTES)
        {
            countDrops(1);
            return;
        }
        int drops = 0;
        while (size > AudioProperties.PCM_QUEUE_LIMIT_BYTES - queuedBytes)
        {
            queuedBytes -= frames.removeFirst().pcm.length;
            drops++;
        }
        countDrops(drops);
        frames.addLast(frame);
        queuedBytes += size;
        notifyAll();
    }

    /**
     * Adds the specified number to the dropped audio frame counter.
     *
     * The local counter and the shared counter are both updated.
     *
     * @param   drops           number of dropped frames to add to counter
     */
    private void countDrops(int drops)
    {
        if (drops <= 0) return;

        totalDrops += drops;
        if (droppedFrameCount != null) droppedFrameCount.addAndGet(drops);
    }

    /**
     * Returns the first audio frame from the queue.
     *
     * Waits for up to @p timeoutMs milliseconds and returns the oldest available frame.
     *
     * @param   timeout         delay in milliseconds to wait before returning frame
     */
    @Nullable
    public synchronized Frame readFrame(long timeout) throws InterruptedException
    {
        if ((frames.isEmpty()) && (open == false) && (timeout > 0)) wait(timeout);
        Frame frame = frames.pollFirst();
        if (frame != null) queuedBytes -= frame.pcm.length;
        return frame;
    }

    /**
     * Mutes or unmutes the audio stream.
     *
     * If the stream is muted all queued frames are cleared.
     *
     * @param   mute            @c true to mute audio stream, or @c false to unmute it
     */
    public synchronized void setMuted(boolean mute)
    {
        muted = mute;
        if (mute) clearFrames();
    }

    /**
     * Closes the stream.
     *
     * The audio frame queue is cleared, waiting threads are notified the queue is no longer serving
     * frames, and the close event listener is notified.
     */
    @Override
    public void close()
    {
        synchronized (this)
        {
            if (open == false) return;
            open = false;
            clearFrames();
            notifyAll();
        }
        closeListener.onClosed(this);
    }

    /**
     * Builds a data map containing current status data.
     *
     * @return  Java Map instance containing status data
     */
    @NonNull
    public synchronized Map<String, Object> buildStatusData()
    {
        Map<String, Object> data = MapUtils.createMap();
        data.put("totalAudioFrameCount", totalFrames);
        data.put("totalAudioDroppedFrameCount", totalDrops);
        data.put("totalAudioByteCount", totalBytes);
        data.put("totalAudioQueuedFrameCount", frames.size());
        data.put("captureMinFrameSize", minFrameSize);
        data.put("captureMaxFrameSize", maxFrameSize);
        data.put("captureLastFrameSize", lastFrameSize);
        data.put("captureStartedAtMs", captureStartTime);
        data.put("captureLastFrameAtMs", lastFrameCaptureTime);
        data.put("captureAverageFrameSize", (totalFrames > 0) ? totalBytes/totalFrames : 0L);
        data.put("captureAverageInterFrameMs", (totalFrames > 1) ? interFrameTime/(totalFrames - 1) : 0L);
        return data;
    }
    /**
     * Returns flag specifying if audio capture is still open (accepting frames).
     *
     * @return  @c true if open, or @c false if closed
     */
    public boolean isOpen() { return open; }

    /**
     * Returns flag specifying if audio capture is mutes.
     *
     * @return  @c true if mutes, or @c false if not mutes
     */
    public boolean isMuted() { return muted; }

    /**
     * Clears the queue.
     */
    private void clearFrames()
    {
        frames.clear();
        queuedBytes = 0;
    }

    //endregion

    //region *** CLASS Frame ***

    /**
     * Represents a single audio frame. */
    public static final class Frame
    {
        /** Frame sequence number. */
        public final int sequence;

        /** Frame capture timestamp. */
        public final long captureTime;

        /** PCM audio data. */
        public final byte[] pcm;

        /*******************************************************************************************
         * CONSTRUCTORS
         ******************************************************************************************/

        /**
         * Creates a new Frame instance.
         *
         * Constructor arguments are copied to member variables.
         *
         * @param   sequence        frame sequence number
         * @param   captureTime     frame capture timestamp
         * @param   pcm             byte array containing audio data
         */
        public Frame(int sequence, long captureTime, byte[] pcm)
        {
            this.sequence = sequence;
            this.captureTime = captureTime;
            this.pcm = pcm;
        }
    }

    /**
     * Defines close event listener contract.
     */
    public interface CloseListener
    {
        /**
         * Called after the capture is marked closed and its queue is cleared.
         *
         * @param   capture         capture being closed
         */
        void onClosed(AudioCapture capture);
    }
}
