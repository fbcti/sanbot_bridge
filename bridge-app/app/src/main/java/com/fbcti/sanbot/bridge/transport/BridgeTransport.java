/**
 * @file        BridgeTransport.java
 * @brief       Implements BridgeTransport class.
 */
package com.fbcti.sanbot.bridge.transport;

import com.fbcti.sanbot.bridge.robot.media.AudioCapture;
import com.fbcti.sanbot.bridge.robot.media.AudioFormat;

import java.io.IOException;
import java.io.OutputStream;
import java.net.Socket;

/**
 * Abstract class implementing common bridge transport behaviour.
 *
 * This class implement some helper functions and declares an interface that defines callbacks
 * contract for handling bridge transport events.
 *
 * @version     1.1.001
 * @date        10 Dec 2026
 * @author      Ferry Blaazer
 * @copyright   2026 FBCTI
 * @since       1.0.001
 * @changelog
 * - added captureAudio() method (1.1.001)
 * - code refactor (1.1.001)
 */
public abstract class BridgeTransport
{
    /** Callback host to which to publish bridge transport events. */
    protected final Host host;

    //region *** CONSTRUCTORS ***

    /**
     * Creates the base portion of a bridge transport.
     *
     * The base class constructor is called to copy the callback host to a member variable.
     *
     * @param   host            callback host to which to publish bridge transport events
     */
    BridgeTransport(Host host)
    {
        this.host = host;
    }

    //endregion

    //region *** PUBLIC METHODS ***

    /**
     * Returns the IP address of the client connected on the socket.
     *
     * @param   socket          network socket to retrieve client IP address from
     *
     * @return  client IP address, or 'unknown' if IP address could not be retrieved
     */
    public static String clientIp(Socket socket)
    {
        if ((socket == null) || (socket.getInetAddress() == null)) return "unknown";
        return socket.getInetAddress().getHostAddress();
    }

    //endregion

    //region *** INTERFACES ***

    /**
     * Defines callback contract for bridge message forwwarding.
     *
     * The BridgeService class provides an implementations of this interface when creating an
     * instance of the RestTransport or WebSocketTransport class to allow that class to forward
     * requests received on the control socket and audio data received on the audio socket to the
     * service, and to send captured audio data on the audio socket.
     *
     * Requests received on the control socket are either
     * - bridge request - request to perform a single action
     * - media request - request to return binary data (image, audio)
     * - stream request - request to stream media (currently video only)
     */
    public interface Host
    {
        /**
         * Called if a bridge request is received.
         *
         * Implementations of this interface must implement this method to handle the request
         * recevied on the control socket.
         *
         * @param   request         bridge request to handle
         *
         * @return  JsonResponse instance containing response data
         */
        JsonResponse bridgeRequest(BridgeRequest request);

        /**
         * Called if a media request is received.
         *
         * Implementations of this interface must implement this method to handle the request
         * recevied on the control socket.
         *
         * @param   request         BridgeRequest instance containing request data
         *
         * @return  MediaResponse instance containing response data
         */
        MediaResponse mediaRequest(BridgeRequest request);

        /**
         * Called if a stream request is received.
         *
         * Implementations of this interface must implement this method to handle the request
         * recevied on the control socket.
         *
         * @param   output          stream to write media data to
         * @param   socket          I/O socket for output stream
         * @param   request         BridgeRequest instance containing request data
         *
         * @throws  IOException     thrown if audio or media data could not be written to stream
         */
        void streamRequest(OutputStream output, Socket socket, BridgeRequest request) throws IOException;

        /**
         * Called to receive binary audio data from a client.
         *
         * Implementations of this interface must implement this method to handle a single audio
         * frame received on the audio socket.
         *
         * @param   socket          socket on which audio data is received
         * @param   sequence        audio frame sequence number
         * @param   timestamp       audio frame timestamp
         * @param   speaker         PCM format accepted for this audio session
         * @param   pcm             raw PCM data
         */
        void receiveAudio(Socket socket, int sequence, long timestamp, AudioFormat speaker, byte[] pcm);

        /**
         * Called to send captured binary audio data.
         *
         * Implementations of this interface must implement this method to create a new AudioCapture
         * instance that owns the sink in which captured audio frames are queued. The transport
         * class can pull frames from the sink and send them to connected audio clients.
         *
         * @return  AudioCapture instance, or @c null of audio can not be captured
         */
        AudioCapture sendAudio();

        /**
         * Checks if the specified API authorization key is valid.
         *
         * Implementations of this interface must implement this method to check if the specified
         * API authorization key is valid.
         *
         * @param   apiKey          authorization key to validate
         */
        boolean isApiKeyValid(String apiKey);

        /**
         * Writes a raw message to the traffic log.
         *
         * Implementations of this interface must implement this method to write a message to the
         * traffic log.
         *
         * @param   message         message to be written.
         */
        void appendTrafficLog(String message);
    }

    //endregion
}
