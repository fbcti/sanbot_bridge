/**
 * @file        WebSocketTransport.java
 * @brief       Implements WebSocketTransport class.
 */
package com.fbcti.sanbot.bridge.transport;

import android.annotation.SuppressLint;
import android.support.annotation.NonNull;
import android.support.annotation.Nullable;
import android.util.Base64;

import com.fbcti.sanbot.bridge.robot.media.AudioCapture;
import com.fbcti.sanbot.bridge.robot.media.AudioFormat;
import com.fbcti.sanbot.bridge.util.BridgeLog;
import com.fbcti.sanbot.bridge.util.JsonUtils;
import com.fbcti.sanbot.bridge.util.StringUtils;
import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.io.BufferedWriter;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.net.Socket;
import java.net.SocketException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Date;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Handles WebSocket traffic.
 *
 * The HTTP server passes WebSocket upgrade requests to @c handleUpgradeRequest(). The path selects
 * the control endpoint (@c WS_CONTROL_PATH, @c /json) or the live audio endpoint (@c WS_AUDIO_PATH,
 * @c /audio). After sending HTTP 101, this transport creates a @c WebSocketSession and registers it
 * for the selected endpoint. Connections undergoing an upgrade and established sessions can both
 * be closed during shutdown.
 *
 * On the control endpoint, the client establishes its session permissions with @c bridge:authorize
 * before @c startControlSession() reads JSON messages as text frames. The transport converts info,
 * query, command, and media requests into @c BridgeRequest objects and delegates routing to
 * @c BridgeTransport.Host. Regular requests receive JSON replies. Successful media requests receive
 * JSON metadata followed by a binary frame. Authorized control sessions also receive bridge events
 * and can register as providers of external modules.
 * The transport sends periodic Ping frames to authorized control sessions and closes connections
 * that fail to return a matching Pong. A competing full-access request also checks the incumbent.
 *
 * The audio endpoint reserves one of four slots before upgrading the connection. It uses a five
 * second socket read timeout while waiting for @c audio:open as the first frame. The request
 * authenticates the client and negotiates the speaker PCM format. A sender thread streams the
 * fixed microphone format while the session reader forwards validated speaker PCM to
 * @c BridgeAudioUnit. Each PCM chunk begins with a 32-bit sequence number and a 64-bit timestamp
 * in milliseconds, both in network byte order.
 *
 * @version     1.1.002
 * @date        13 Dec 2026
 * @author      Ferry Blaazer
 * @copyright   2026 FBCTI
 * @since       1.0.001
 * @changelog
 * - added PING/PONG keep-alive checks (1.1.002)
 * - added bidirectional audio streaming on @e /audio endpoint (1.1.001)
 * - @e /ws WebSocket path changed to @e /json (1.1.001)
 * - code refactor (1.1.001)
 * - added method to check if external module is connected (1.0.007)
 * - added module-specific authorization (1.0.006)
 */
public final class WebSocketTransport extends BridgeTransport
{
    /** Source label used for log messages. */
    private static final String TAG = "WebSocketTransport";

    /** Websocket GUID. */
    private static final String WEBSOCKET_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11";

    /** WebSocket path for transporting control messages. */
    public static final String WS_CONTROL_PATH = "/json";

    /** WenSocket path for transporting audio data. */
    public static final String WS_AUDIO_PATH = "/audio";

    /** Date-time format for bridge events. */
    @SuppressLint("ConstantLocale")
    private static final SimpleDateFormat EVENT_TIME_FORMAT = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSSZ", Locale.getDefault());

    /** Maximum number of concurrent audio sessions. */
    private static final int AUDIO_SESSIONS_MAX = 4;

    /** Read timeout in milliseconds while waiting for control session authorization. */
    private static final int CONTROL_SESSION_AUTH_TIMEOUT = 60000;

    /** Interval between control session keepalive checks, in milliseconds. */
    private static final long CONTROL_PING_INTERVAL_MS = 20000;

    /** Maximum time to send a Ping and receive its Pong, in milliseconds. */
    private static final long CONTROL_PONG_TIMEOUT_MS = 5000;

    /** Runs keepalive deadlines independently of socket writes. */
    private static final ScheduledThreadPoolExecutor CONTROL_KEEPALIVE = new ScheduledThreadPoolExecutor(1, task ->
    {
        Thread thread = new Thread(task, "bridge-ws-keepalive");
        thread.setDaemon(true);
        return thread;
    });

    /** Sends Ping frames without blocking keepalive deadlines on a stalled socket. */
    private static final ExecutorService CONTROL_PING_WRITERS = Executors.newCachedThreadPool(task ->
    {
        Thread thread = new Thread(task, "bridge-ws-ping");
        thread.setDaemon(true);
        return thread;
    });

    /** Timeout in milliseconds before the audio session open request must be received. */
    private static final int AUDIO_SESSION_OPEN_TIMEOUT = 5000;

    /** Maximum size of audio frame. */
    private static final int AUDIO_FRAME_SIZE_MAX = 4096;

    /** Maximum size of the first request frame on either endpoint. */
    private static final int INITIAL_FRAME_SIZE_MAX = 4096;

    /** Temporary storage of sockets that are being upgraded to WebSocket protocol. */
    private final Set<Socket> upgradingSockets = new CopyOnWriteArraySet<>();

    /** The only WebSocket control session with full access. */
    private WebSocketSession fullAccessSession;

    /** Active sessions on the control endpoint. */
    private final Set<WebSocketSession> controlSessions = new CopyOnWriteArraySet<>();

    /** Active sessions on the audio endpoint. */
    private final Set<WebSocketSession> audioSessions = new CopyOnWriteArraySet<>();

    /** Counts available slots for audio sessions. */
    private final Semaphore audioSlots = new Semaphore(AUDIO_SESSIONS_MAX);

    /** Counts WebSocket sessions. */
    private final AtomicInteger sessionCounter = new AtomicInteger(1);

    /** External modules registered during the lifetime of this transport. */
    private final Set<String> externalModules = new CopyOnWriteArraySet<>();

    /** Pending outbound WebSocket requests waiting for a correlated response. */
    private final Map<String, PendingRequest> pendingRequests = new ConcurrentHashMap<>();

    /** Counts outgoing requests to create request sequence number, */
    private final AtomicLong requestCounter = new AtomicLong(1L);

    /** Counts outgoing events to create event sequence number, */
    private final AtomicLong eventCounter = new AtomicLong(1L);

    /** Object to lock authorization requests. */
    private final Object authorizationLock = new Object();

    /** JSON object parser. */
    private static final Gson GSON = new Gson();

    //region *** CONSTRUCTORS ***

    /**
     * Creates a new WebSocketTransport instance.
     *
     * The base class constructor is called to copy the callback host to a member variable.
     *
     * @param   host            callback host to which to publish bridge transport events
     */
    public WebSocketTransport(Host host)
    {
        super(host);
        CONTROL_KEEPALIVE.setRemoveOnCancelPolicy(true);
    }

    //endregion

    //region *** PUBLIC METHODS ***

    /**
     * Handles a WebSocket upgrade request.
     *
     * This method id called by the HttpServer instance when a request to upgrade the connection
     * to the WebSocket protocol is received. If the request contains a valid WebSocket key the
     * method that upgrades the protocol, accepts the client connection to the requested endpoint,
     * and starts handling messages is called.
     *
     * @param   http            HTTP request to handle
     * @param   socket          network socket on which request is received
     * @param   input           input stream assigned to socket
     * @param   output          output stream assigned to socket
     */
    public void handleUpgradeRequest(@NonNull HttpRequest http, Socket socket, InputStream input, OutputStream output)
    {
        String logPrefix = "WS " + clientIp(socket) + " ";

        // Check if message contains secure WebSocket key. If this is not the case, send an
        // error response sent to the client. informing the client the socket upgrade has
        // failed.
        String key = http.httpHeaders.get("sec-websocket-key");
        if (StringUtils.isBlank(key))
        {
            sendError(output, 400, "WebSocket Invalid", logPrefix);
            host.appendTrafficLog(logPrefix + "OUT WebSocket Invalid 400");
            return;
        }

        if (WS_CONTROL_PATH.equals(http.path)) openControlPath(http, socket, input, output, key, logPrefix);
        else if (WS_AUDIO_PATH.equals(http.path)) openAudioPath(http, socket, input, output, key, logPrefix);
        else host.appendTrafficLog(logPrefix + "OUT WebSocket Not Found 404");
    }

    /**
     * Sends an outbound request and waits for its correlated response.
     *
     * The request payload is converted to a JSON string, added to the collection of pending
     * requests and sent to the intended recipient. A countdown latch is set in the pending
     * request object to wait until either a response is received or the maximum wait time
     * expires.
     *
     * @param   type            request type
     * @param   module          request module
     * @param   action          request action
     * @param   data            optional request data
     * @param   timeout         time in milliseconds to wait for response
     *
     * @return  response received from client, or error response if no response is received
     */
    @NonNull
    public JsonResponse sendOutboundRequest(@NonNull String type, @NonNull String module, @NonNull String action, JsonElement data, long timeout)
    {
        // Create a correlation id.
        String id = module + "-" + requestCounter.getAndIncrement();

        // Determine which session to send outbound request to.
        WebSocketSession session = getTargetSession(module);

        // Return error response if target session is not available.
        if (session == null) return JsonResponse.clientUnavailable(id, module, action, "No target client is connected");

        // Add outbound request to list of pending requests.
        PendingRequest pendingRequest = new PendingRequest(session, id, module, action);
        pendingRequests.put(id, pendingRequest);

        // Create JSON string containing request payload.
        JsonObject payload = new JsonObject();
        payload.addProperty(BridgeProtocol.FIELD_ID, id);
        payload.addProperty(BridgeProtocol.FIELD_TYPE, type);
        payload.addProperty(BridgeProtocol.FIELD_MODULE, module);
        payload.addProperty(BridgeProtocol.FIELD_ACTION, action);
        if ((data != null) && (data.isJsonNull() == false)) payload.add(BridgeProtocol.FIELD_DATA, data.deepCopy());
        String json = payload.toString();

        try
        {
            // Send the request and wait for the response.
            sendText(session, json);
            host.appendTrafficLog(logPrefix(session) + "OUT " + type + ":" + module + ":" + action);
            if (pendingRequest.completed.await(Math.max(1L, timeout), TimeUnit.MILLISECONDS))
            {
                if (pendingRequest.response != null) return pendingRequest.response;
                else return buildClientUnavailableResponseJson(pendingRequest, pendingRequest.failureMessage);
            }
            return buildClientUnavailableResponseJson(pendingRequest, "Client response timed out");
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
            return buildClientUnavailableResponseJson(pendingRequest, "Interrupted while waiting for client response");
        }
        catch (IOException e)
        {
            BridgeLog.warning(TAG, "Could not send outbound request", e);
            revokeSessionAuthorization(session);
            try { session.socket.close(); }
            catch (IOException ignored) {}
            return buildClientUnavailableResponseJson(pendingRequest, "Target client is unavailable");
        }
        finally
        {
            pendingRequests.remove(id);
        }
    }

    /**
     * Checks whether the specified external module has been registered.
     *
     * A registered module remains known after its provider disconnects so requests continue down
     * the outbound route and report that the target client is unavailable.
     *
     * @param   module          module name to check
     *
     * @return  @c true if the module has been registered, or @c false if not registered
     */
    public boolean isExternalModule(String module)
    {
        return (module != null) && externalModules.contains(module);
    }

    /**
     * Checks if an authorized client currently provides the specified external module.
     *
     * @param   module          name of module for which to connected connection status
     *
     * @return  @c true if external module is connected, or @c false if not connected
     */
    public boolean isExternalModuleConnected(String module)
    {
        return (module != null) && (getTargetSession(module) != null);
    }

    /**
     * Sends an event to authorized clients.
     *
     * This function just calls sendEvent(String,String,String,WebSocketSession) with the final
     * parameter equal to @c null to specify there is no originating WebSocket session that must
     * be excluded from the list of recipients.
     *
     * @param   module          name of module that raised the event
     * @param   event           event type
     * @param   data            additional event data
     */
    public void broadcastEvent(String module, String event, Object data)
    {
        sendEvent(module, event, data, null);
    }

    /**
     * Returns the number of connected control sessions.
     *
     * @return  number of control sessions.
     */
    public int getConnectedControlSessionCount()
    {
        return controlSessions.size();
    }

    //endregion
    
    //region *** PRIVATE METHODS ***

    /**
     * @name    Control Session Methods
     * @{
     */

    /**
     * Accepts the client connection to the control path.
     *
     * The connection is upgraded to the WebSocket protocol by calling upgradeConnection(). If
     * successful, the bridge waits for authorization within the control session deadline. Other
     * requests received in that time are ignored. After authorization, startControlSession()
     * handles subsequent JSON messages.
     *
     * @param   http            HTTP request to handle
     * @param   socket          network socket
     * @param   input           input stream assigned to socket
     * @param   output          output stream assigned to socket
     * @param   wsKey           secure WebSocket key
     * @param   logPrefix       prefix for log messages
     */
    private void openControlPath(@NonNull HttpRequest http, Socket socket, InputStream input, OutputStream output, String wsKey, String logPrefix)
    {
        WebSocketSession session = null;
        try
        {
            host.appendTrafficLog(logPrefix + "connect " + http.path);

            // Upgrade connection and register WebSocket client session.
            session = upgradeConnection(socket, output, wsKey);
            controlSessions.add(session);

            // Ignore other requests while waiting for authorization within the original deadline.
            long authorizationDeadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(CONTROL_SESSION_AUTH_TIMEOUT);
            BridgeRequest request;
            do
            {
                long remaining = authorizationDeadline - System.nanoTime();
                if (remaining <= 0) return;

                int timeout = (int) Math.max(1L, TimeUnit.NANOSECONDS.toMillis(remaining));
                request = waitForInitialRequest(session, input, timeout);
                if (request == null)
                {
                    JsonResponse response = JsonResponse.badRequest(null, "call bridge:authorize first");
                    closeControlSession(session, response, new byte[] { 0x03, (byte)0xF0 }); // 1008
                    return;
                }
            }
            while (isAuthorizeRequest(request) == false);

            if (System.nanoTime() - authorizationDeadline >= 0) return;
            if ((request.id == null) || (request.id.isEmpty()))
            {
                JsonResponse response = JsonResponse.badRequest(request, "authorization request is missing id field");
                closeControlSession(session, response, new byte[] { 0x03, (byte)0xF0 }); // 1008);
                return;
            }

            // Start session if authorization is successful.
            if (handleAuthorizationRequest(session, request))
            {
                socket.setSoTimeout(0);
                startControlSession(session, input);
            }
        }
        catch (IOException e)
        {
            // If the socket upgrade is not yet accepted it is still possible to send an HTTP error.
            if (session == null) sendError(output, 500, "WebSocket Error", logPrefix);
            host.appendTrafficLog(logPrefix + "OUT WebSocket Error " + e.getClass().getSimpleName());
        }
        finally
        {
            if (session != null)
            {
                controlSessions.remove(session);
                revokeSessionAuthorization(session);
                synchronized (session)
                {
                    if (session.pendingPing != null)
                    {
                        session.pendingPing.finish();
                        session.pendingPing = null;
                    }
                }
                if (session.suppressDisconnectLog == false) host.appendTrafficLog(logPrefix(session) + "disconnect");
            }
        }
    }

    /**
     * Starts receiving control messages.
     *
     * The socket keeps receiving messages until the socket is closed or a CLOSE frame is
     * received. Note that only single-frame messages are accepted. This should be okay since
     * the only short messages are send and received.
     *
     * @param   session         WebSocket session
     * @param   input           input stream from which to read message data
     *
     * @throws IOException      thrown if data could not be written
     */
    private void startControlSession(@NonNull WebSocketSession session, InputStream input) throws IOException
    {
        Socket socket = session.socket;
        ScheduledFuture<?> keepalive = CONTROL_KEEPALIVE.scheduleWithFixedDelay(() -> pingControlSession(session),
            CONTROL_PING_INTERVAL_MS, CONTROL_PING_INTERVAL_MS, TimeUnit.MILLISECONDS);
        try
        {
            while (socket.isClosed() == false)
            {
                WebSocketFrame frame = readFrame(input, Integer.MAX_VALUE, false);
                if (frame == null) break;

                // TEXT frame with FIN bit set - handleRequest the message.
                if ((frame.opcode == 0x1) && (frame.fin == true))
                {
                    synchronized (session) { session.handlingControlMessage = true; }
                    try
                    {
                        if (handleControlMessage(session, new String(frame.payload, StandardCharsets.UTF_8)) == false) break;
                    }
                    finally
                    {
                        synchronized (session) { session.handlingControlMessage = false; }
                    }
                    continue;
                }

                // CLOSE frame (opcode 8) - exit the while-loop to stop receiving frames.
                if (frame.opcode == 0x8)
                {
                    sendControlFrame(session, 0x8, frame.payload);
                    break;
                }
                // PING frame (opcode 9) - respond by sending a PONG frame.
                if (frame.opcode == 0x9)
                {
                    sendControlFrame(session, 0xA, frame.payload);
                    continue;
                }
                if (frame.opcode == 0xA)
                {
                    synchronized (session)
                    {
                        ControlPing ping = session.pendingPing;
                        if (frame.fin && (ping != null) && Arrays.equals(ping.payload, frame.payload))
                        {
                            session.pendingPing = null;
                            ping.finish();
                        }
                    }
                    continue;
                }

                // Invalid frame.
                JsonResponse response = JsonResponse.create(null, JsonResponse.CODE_BAD_REQUEST, "Invalid frame - only single-frame text messages are supported");
                sendText(session, response.toString());
            }
        }
        catch (EOFException | SocketException ignored)
        {
            // Browser tabs can close the TCP socket before the WebSocket close handshake completes.
        }
        finally { keepalive.cancel(false); }
    }

    /**
     * Starts a control Ping or returns the probe already waiting for a Pong.
     *
     * The control reader handles requests inline, so a busy reader cannot check for a Pong.
     *
     * @param   session         control session to check
     *
     * @return  pending Ping or @c null if the session cannot currently be checked
     */
    @Nullable
    private ControlPing pingControlSession(@NonNull WebSocketSession session)
    {
        synchronized (session)
        {
            if (isActive(session) == false) return null;
            if (session.pendingPing != null) return session.pendingPing;
            if (session.handlingControlMessage) return null;

            ControlPing ping = new ControlPing(++session.pingSequence);
            session.pendingPing = ping;
            ping.timeout = CONTROL_KEEPALIVE.schedule(() -> expireControlPing(session, ping, false),
                CONTROL_PONG_TIMEOUT_MS, TimeUnit.MILLISECONDS);
            CONTROL_PING_WRITERS.execute(() ->
            {
                try { sendControlFrame(session, 0x9, ping.payload); }
                catch (IOException e) { expireControlPing(session, ping, true); }
            });
            return ping;
        }
    }

    /**
     * Ends an unanswered Ping and closes the socket if the session failed the check.
     *
     * @param   session         control session being checked
     * @param   ping            Ping whose deadline was reached or whose send failed
     * @param   writeFailed     whether the socket write failed
     */
    private void expireControlPing(@NonNull WebSocketSession session, @NonNull ControlPing ping, boolean writeFailed)
    {
        synchronized (session)
        {
            if (session.pendingPing != ping) return;
            session.pendingPing = null;
            if (writeFailed || (session.handlingControlMessage == false))
            {
                closeSocket(session.socket);
                revokeSessionAuthorization(session);
            }
            ping.finish();
        }
    }

    /**
     * Handles a message received on the control endpoint.
     *
     * If the message originates from an external module handleExternalModuleMessage() is called to
     * handle it. In all other cases, a BridgeRequest instance is created from the message and
     * handled by the appropriate request handler.
     *
     * @param   session         WebSocket session
     * @param   message         WebSocket message to handle
     *
     * @return  @c true to continue receiving messages, or @c false after rejecting authorization
     */
    private boolean handleControlMessage(WebSocketSession session, String message)
    {
        host.appendTrafficLog(logPrefix(session) + "IN " + message);

        // Parse the message.
        JsonObject jsonMessage = JsonUtils.parseJsonObject(message, null);

        // Any response or event type message received on the WebSocket message is assumed to have
        // been sent by the external client.
        String type = StringUtils.normalize(JsonUtils.getString(jsonMessage, BridgeProtocol.FIELD_TYPE));
        if ((BridgeProtocol.TYPE_RESPONSE.equals(type)) || (BridgeProtocol.TYPE_EVENT.equals(type)))
        {
            handleExternalModuleMessage(session, type, jsonMessage);
            return true;
        }

        // Create bridge request.
        BridgeRequest request = parseBridgeRequest(jsonMessage);

        // Validate request.
        JsonResponse validationError = validateRequest(request);
        if (validationError != null)
        {
            sendBridgeResponse(session, validationError);
            return true;
        }

        // Handle authorization request.
        if (isAuthorizeRequest(request)) return handleAuthorizationRequest(session, request);

        // Handle media request.
        if (BridgeProtocol.TYPE_MEDIA.equals(request.type))
        {
            handleMediaRequest(session, request);
            return true;
        }

        // Handle bridge request.
        handleBridgeRequest(session, request);
        return true;
    }

    /**
     * Handles an authorization request for the control endpoint.
     *
     * The API authorization key, client identity, and requested authorization level specified in
     * the request are validated. If valid, an authorization response is sent to the client. If not
     * valid, an error response is sent. A provided external module may not have the name of a
     * module implemented by the bridge service itself. A module used as an authorization scope may
     * be either internal or external.
     *
     * @param   session         WebSocket session
     * @param   request         authorization request
     *
     * @return  @c true if session was authorized, or @c if not authorized
     */
    private boolean handleAuthorizationRequest(WebSocketSession session, @NonNull BridgeRequest request)
    {
        // Parse and validate the client identity, authorization level, optional module provider,
        // and optional module access scope.
        JsonObject payload = JsonUtils.toJsonObject(request.payload, null);
         String client = StringUtils.normalize(JsonUtils.getString(payload, BridgeProtocol.FIELD_CLIENT));
        String levelValue = StringUtils.normalize(JsonUtils.getString(payload, BridgeProtocol.FIELD_AUTHORIZATION_LEVEL));
        AuthorizationLevel level = AuthorizationLevel.fromValue(levelValue);
        String provides = StringUtils.normalize(JsonUtils.getString(payload, BridgeProtocol.FIELD_PROVIDES));
        String uses = StringUtils.normalize(JsonUtils.getString(payload, BridgeProtocol.FIELD_USES));

        // Validate request data.
        String validationError = null;
        if (payload == null) validationError = "invalid payload";
        else if (validateApiKey(session, request, payload) == false)
            validationError = "invalid API key";
        else if (StringUtils.isBlank(client))
            validationError = "missing client field";
        else if (level == AuthorizationLevel.NONE)
            validationError = "level must be full, module, or read";
        else if (payload.has(BridgeProtocol.FIELD_MODULE))
            validationError = "module field is not supported; use provides or uses";
        else if ((level == AuthorizationLevel.MODULE) && (uses == null))
            validationError = "uses field is required for module access";
        else if (BridgeProtocol.isInternalModule(provides))
            validationError = "provided module name conflicts with an internal module";
        else if (authorizeSession(session, level, provides, uses) == false)
            validationError = "module is already provided by another active client";

        // Send error response if validation failed.
        if (validationError != null)
        {
            try
            {
                closeControlSession(session, JsonResponse.badRequest(request, validationError),
                    new byte[] { 0x03, (byte)0xF0 }); // 1008
            }
            catch (IOException e)
            {
                host.appendTrafficLog(logPrefix(session) + "OUT WebSocket Error " + e.getClass().getSimpleName());
            }
            return false;
        }

        // Send authorization response.
        JsonObject responseData = new JsonObject();
        responseData.addProperty(BridgeProtocol.FIELD_CLIENT, client);
        responseData.addProperty(BridgeProtocol.FIELD_AUTHORIZATION_LEVEL, session.authorizationValue());
        if (session.provides != null)
            responseData.addProperty(BridgeProtocol.FIELD_PROVIDES, session.provides);
        if (session.uses != null)
            responseData.addProperty(BridgeProtocol.FIELD_USES, session.uses);
        sendBridgeResponse(session, JsonResponse.create(request, JsonResponse.CODE_OK, session.authorizationValue(), responseData));
        return true;
    }

    /**
     * Handles a bridge request.
     *
     * Bridge request handling is delegated to the host. The sendBridgeResponse() method is called
     * to send the returned JsonResponse instance to the WebSocket client.
     *
     * @param   session         WebSocket session
     * @param   request         bridge request data
     */
    private void handleBridgeRequest(WebSocketSession session, BridgeRequest request)
    {
        // Check if authorized for media request.
        JsonResponse response = validateBridgeRequestAuthorization(session, request);
        if (response != null)
        {
            sendBridgeResponse(session, response);
            return;
        }

        // Route bridge request. Send error response if no media response is received.
        response = host.bridgeRequest(request);
        if (response == null) response = JsonResponse.internalError(request, "empty bridge response");
        sendBridgeResponse(session, response);
    }

    /**
     * Handles a media request.
     *
     * Media request handling is delegated to the host. If successful, the sendMediaResponse()
     * method is called to send the returned MediaResponse instance to the WebSocket client. If
     * not authorized for media request, or no media response was returned, or the request failed,
     * sendMediaErrorResponse() is called to send an error response.
     *
     * @param   session         WebSocket session
     * @param   request         media request data
     */
    private void handleMediaRequest(WebSocketSession session, BridgeRequest request)
    {
        // Check if authorized for media request.
        MediaResponse response = validateMediaRequestAuthorization(session, request);
        if (response != null)
        {
            sendMediaErrorResponse(session, request, response);
            return;
        }

        // Route media request. Send error response if no media response is received.
        response = host.mediaRequest(request);
        if (response == null)
        {
            sendMediaErrorResponse(session, request, MediaResponse.internalError(request, "empty media response"));
            return;
        }

        // If response is not ok send media response with error message.
        if (response.ok() == false)
        {
            sendMediaErrorResponse(session, request, response);
            return;
        }

        // Send media response.
        sendMediaResponse(session, request, response);
    }

    /**
     * Handles a message originating from an external module.
     *
     * The message can be either an event or a response to bridge-originated request.
     *
     * @param   session         WebSocket session that received the message
     * @param   type            message type (event or response)
     * @param   message         message received from external module as JSON object
     */
    private void handleExternalModuleMessage(WebSocketSession session, String type, JsonObject message)
    {
        if (BridgeProtocol.TYPE_EVENT.equals(type))
        {
            handleExternalModuleEvent(session, message);
            return;
        }

        if (BridgeProtocol.TYPE_RESPONSE.equals(type))
        {
            handleExternalModuleResponse(session, message);
            return;
        }

        BridgeLog.debug(TAG, "Unsupported message type " + type + " received from external module");
    }

    /**
     * Handles an event received from an external module.
     *
     * The message data and the WebSocket session are validated before sending the event.
     *
     * @param   session         WebSocket session that received the event
     * @param   message         event message received from external module
     */
    private void handleExternalModuleEvent(WebSocketSession session, JsonObject message)
    {
        String module = JsonUtils.getString(message, BridgeProtocol.FIELD_MODULE);
        String event = JsonUtils.getString(message, BridgeProtocol.FIELD_EVENT);
        if ((module == null) || StringUtils.isBlank(event))
        {
            BridgeLog.debug(TAG, "Ignoring malformed external module event");
            return;
        }

        if (getTargetSession(module) != session)
        {
            BridgeLog.debug(TAG, "Ignoring event from external module " + module);
            return;
        }

        JsonElement data = JsonUtils.getElement(message, BridgeProtocol.FIELD_DATA);
        sendEvent(module, event, data, session);
    }

    /**
     * Handles a response received from an external module.
     *
     * The message data is validated and copied to the originating pending request, and the
     * countdown latch set by sendOutboundRequest() is released so that method can return the
     * received response.
     *
     * @param   session         WebSocket session that received the response
     * @param   message         response message received from external module
     */
    private void handleExternalModuleResponse(WebSocketSession session, JsonObject message)
    {
        String id = getResponseString(message, BridgeProtocol.FIELD_ID);
        if (StringUtils.isBlank(id))
        {
            BridgeLog.debug(TAG, "Ignoring outbound response without request id");
            return;
        }

        // Retrieve pending request with matching id.
        PendingRequest pending = pendingRequests.get(id);
        if (pending == null)
        {
            BridgeLog.debug(TAG, "Ignoring uncorrelated outbound response " + id);
            return;
        }

        if (pending.session != session)
        {
            BridgeLog.debug(TAG, "Ignoring outbound response from unexpected client " + id);
            return;
        }

        String module = getResponseString(message, BridgeProtocol.FIELD_MODULE);
        if (pending.module.equals(module) == false)
        {
            BridgeLog.debug(TAG, "Ignoring outbound response with missing or mismatched module " + id);
            return;
        }

        String action = getResponseString(message, BridgeProtocol.FIELD_ACTION);
        String responseMessage = getResponseString(message, BridgeProtocol.FIELD_MESSAGE);
        JsonElement codeValue = message.get("code");
        Integer code = ((codeValue != null) && codeValue.isJsonPrimitive() && codeValue.getAsJsonPrimitive().isNumber())
            ? JsonUtils.toInteger(codeValue, null) : null;
        if (StringUtils.isBlank(action) || (responseMessage == null) || (code == null))
        {
            BridgeLog.debug(TAG, "Ignoring incomplete outbound response " + id);
            return;
        }

        JsonElement data = JsonUtils.getElement(message, BridgeProtocol.FIELD_DATA);
        pending.response = JsonResponse.create(id, BridgeProtocol.TYPE_RESPONSE, module, action, code, responseMessage, data);
        pending.completed.countDown();
    }

    /**
     * Sends an event to authorized clients.
     *
     * A new JSON object is created containing the specified module and event type, as well as
     * an auto-incremented event id and the current time stamp. If additional event data is
     * available it is parsed and added to the JSON object. The resulting JSON object is sent to
     * all authorized WebSocket client sessions, except the specified session if not @c null.
     *
     * @param   module          name of module that raised the event
     * @param   event           event type
     * @param   data            additional event data
     * @param   session         WebSocket session that should not be a recipient of the event
     */
    private void sendEvent(String module, String event, Object data, WebSocketSession session)
    {
        // Create JSON string containing event payload.
        JsonObject payload = new JsonObject();
        payload.addProperty(BridgeProtocol.FIELD_ID, "evt-" + eventCounter.getAndIncrement());
        synchronized (EVENT_TIME_FORMAT)
        {
            payload.addProperty(BridgeProtocol.FIELD_TIMESTAMP, EVENT_TIME_FORMAT.format(new Date()));
        }
        payload.addProperty(BridgeProtocol.FIELD_TYPE, BridgeProtocol.TYPE_EVENT);
        payload.addProperty(BridgeProtocol.FIELD_MODULE, module);
        payload.addProperty(BridgeProtocol.FIELD_EVENT, event);
        if (data != null) payload.add(BridgeProtocol.FIELD_DATA, GSON.toJsonTree(data));
        String json = payload.toString();

        StringBuilder recipients = new StringBuilder();
        for (WebSocketSession controlSession : controlSessions)
        {
            // Skip unauthorized client sessions, and optionally the specified session.
            if ((controlSession.authorizationLevel == AuthorizationLevel.NONE) || ((session != null) && (controlSession == session)))
                continue;

            // Send event.
            try
            {
                sendText(controlSession, json);
                appendRecipient(recipients, controlSession);
            }
            catch (IOException e)
            {
                BridgeLog.warning(TAG, "Could not push WebSocket event", e);
            }
        }
        host.appendTrafficLog("WS EVT " + BridgeProtocol.TYPE_EVENT + ":" + module + ":" + event + " recipients=" + (recipients.length() > 0 ? recipients.toString() : "none"));
    }

    /**
     * Sends a MediaResponse instance for a successful media request to the WebSocket client.
     *
     * Since the request succeeded, the response is sent as one JSON metadata frame followed by
     * one binary frame containing the actual media payload.
     *
     * @param   session         WebSocket session
     * @param   request         media request data
     * @param   response        media response data to send
     */
    private void sendMediaResponse(WebSocketSession session, @NonNull BridgeRequest request, @NonNull MediaResponse response)
    {
        try
        {
            JsonObject metadata = new JsonObject();
            metadata.addProperty("contentType", response.mimetype);
            metadata.addProperty("length", response.bytes.length);
            metadata.addProperty("binaryFrame", "next");
            sendTextAndBinary(session, buildMediaResponseJson(response, metadata).toString(), response.bytes);
            host.appendTrafficLog(logPrefix(session) + "OUT media " + request.module + ":" + request.action + " " + response.code + " " + response.bytes.length + " bytes");
        }
        catch (IOException e)
        {
            BridgeLog.error(TAG, "Could not send WebSocket media response", e);
        }
    }

    /**
     * Sends a MediaResponse instance for a failed media request to the WebSocket client.
     *
     * Since the request failed, only the JSON response envelope is sent. No binary frame follows.
     *
     * @param   session         WebSocket session
     * @param   request         request data
     * @param   response        response data to send
     */
    private void sendMediaErrorResponse(WebSocketSession session, @NonNull BridgeRequest request, MediaResponse response)
    {
        try
        {
            sendText(session, buildMediaResponseJson(response, null).toString());
            host.appendTrafficLog(logPrefix(session) + "OUT media " + request.module + ":" + request.action + " " + response.code + " " + response.message);
        }
        catch (IOException e)
        {
            BridgeLog.error(TAG, "Could not send WebSocket media response", e);
        }
    }

    /**
     * Returns media response as JSON object.
     *
     * The optional metadata describes binary payload data sent outside this JSON object, for
     * example in the next WebSocket binary frame.
     *
     * @param   response        media response to serialize
     * @param   metadata        optional metadata for out-of-band media data
     *
     * @return  JsonResponse instance containing response data
     */
    @NonNull
    private JsonObject buildMediaResponseJson(@NonNull MediaResponse response, JsonElement metadata)
    {
        JsonObject jsonObject = new JsonObject();
        if (response.id != null) jsonObject.addProperty(BridgeProtocol.FIELD_ID, response.id);
        jsonObject.addProperty(BridgeProtocol.FIELD_TYPE, BridgeProtocol.TYPE_RESPONSE);
        if (response.module != null) jsonObject.addProperty(BridgeProtocol.FIELD_MODULE, response.module);
        if (response.action != null) jsonObject.addProperty(BridgeProtocol.FIELD_ACTION, response.action);
        jsonObject.addProperty("code", response.code);
        if (response.message != null) jsonObject.addProperty(BridgeProtocol.FIELD_MESSAGE, response.message);
        if ((metadata != null) && (metadata.isJsonNull() == false))
        {
            jsonObject.add(BridgeProtocol.FIELD_DATA, metadata);
        }
        return jsonObject;
    }

    /**
     * Returns client unavailable response as JSON object.
     *
     * @param   request         request to which to respond
     * @param   message         message text
     *
     * @return  JsonResponse instance containing response data
     */
    @NonNull
    private JsonResponse buildClientUnavailableResponseJson(@NonNull PendingRequest request, String message)
    {
        return JsonResponse.clientUnavailable(request.id, request.module, request.action, message);
    }

    /**
     * Closes the control session.
     *
     * @param   session         WebSocket session
     * @param   reason          reason for closing the session
     * @param   bytes           payload to be added to WebSocket frame
     *
     * @throws  IOException     thrown if control frame can not be sent
     */
    private void closeControlSession(@NonNull WebSocketSession session, JsonResponse reason, byte[] bytes) throws IOException
    {
        if (session.socket.isClosed()) return;

        sendBridgeResponse(session, reason);
        sendControlFrame(session, 0x8, bytes);
    }

    /** @} */

    /**
     * @name    Audio Session Methods
     * @{
     */

    /**
     * Accepts the client connection to the audio path.
     *
     * After upgrading, the first message must be @c command:audio:open. The request supplies the
     * API key and optional speaker format. On success, the session reports both formats and streams
     * audio.
     *
     * @param   http            HTTP request to handle
     * @param   socket          network socket
     * @param   input           input stream assigned to socket
     * @param   output          output stream assigned to socket
     * @param   wsKey           secure WebSocket key
     * @param   logPrefix       prefix for log messages
     */
    private void openAudioPath(@NonNull HttpRequest http, Socket socket, InputStream input, OutputStream output, String wsKey, String logPrefix)
    {
        // Check if audio slots are still available.
        if (audioSlots.tryAcquire() == false)
        {
            sendError(output, 503, "Audio listener limit reached", logPrefix);
            host.appendTrafficLog(logPrefix + "OUT WebSocket Error " + getClass().getSimpleName());
            return;
        }

        WebSocketSession session = null;
        try
        {
            host.appendTrafficLog(logPrefix + "connect " + http.path);

            // Upgrade connection and register WebSocket client session.
            session = upgradeConnection(socket, output, wsKey);
            audioSessions.add(session);

            BridgeRequest request = waitForInitialRequest(session, input, AUDIO_SESSION_OPEN_TIMEOUT);
            if ((request == null)
                || (BridgeProtocol.TYPE_COMMAND.equals(request.type) == false)
                || (BridgeProtocol.MODULE_AUDIO.equals(request.module) == false)
                || (BridgeProtocol.ACTION_OPEN.equals(request.action) == false))
            {
                closeAudioSession(session, "audio_open_required", new byte[] { 0x03, (byte)0xF0 });
                return;
            }

            JsonObject payload = JsonUtils.toJsonObject(request.payload, new JsonObject());
            String apiKey = JsonUtils.getString(payload, BridgeProtocol.FIELD_KEY);
            if (StringUtils.isBlank(apiKey) || !host.isApiKeyValid(apiKey))
            {
                closeAudioSession(session, "unauthorized", new byte[] { 0x03, (byte)0xF0 });
                return;
            }
            AudioFormat format = (payload != null) ? AudioFormat.parse(payload.get("format")) : null;
            if (format == null)
            {
                closeAudioSession(session, "invalid_audio_format", new byte[] { 0x03, (byte)0xF0 });
                return;
            }

            socket.setSoTimeout(0);
            startAudioSession(session, input, format);

        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
        }
        catch (IOException e)
        {
            if (session == null) host.appendTrafficLog(logPrefix + "OUT WebSocket Error " + e.getClass().getSimpleName());
        }
        finally
        {
            if (session != null) audioSessions.remove(session);
            audioSlots.release();
            if (session != null && !session.suppressDisconnectLog) host.appendTrafficLog(logPrefix(session) + "disconnect");
        }
    }

    /**
     * Starts sending and receiving audio data.
     *
     * The AudioCapture instance that captures audio from the microphone and sends it to clients
     * connected to the audio endpoint. The socket keeps receiving audio from the socket until it
     * is closed or a CLOSE frame is received. The received audio data is forwarded to the audio
     * unit. Note that only single-frame messages are accepted. This should be okay since the only
     * short messages are send and received.
     *
     * @param   session         WebSocket session
     * @param   input           input stream from which to read message data
     * @param   format          accepted PCM format
     *
     * @throws  IOException             thrown if data could not be written
     * @throws  InterruptedException    thrown if this thread is interrupted
     */
    private void startAudioSession(@NonNull WebSocketSession session, InputStream input, AudioFormat format) throws IOException, InterruptedException
    {
        Socket socket = session.socket;

        // Start capturing audio from microphone.
        try (AudioCapture capture = host.sendAudio())
        {
            if (capture == null)
            {
                closeAudioSession(session, "audio_unavailable", new byte[] { 0x03, (byte)0xF3 }); // 1011
                return;
            }

            // Send response containing accepted audio properties.
            JsonObject message = new JsonObject();
            message.addProperty("type", "audio-start");
            for (Map.Entry<String, JsonElement> json : format.getAsJson().entrySet())
                message.add(json.getKey(), json.getValue());
            sendText(session, message.toString());

            // Start audio sender thread.
            ReentrantLock writeLock = new ReentrantLock();
            Thread sender = new Thread(() -> sendAudioData(session, capture, writeLock), "audio_sender");
            sender.start();

            // Receive audio data and forward to clients for further handling.
            try
            {
                WebSocketFrame frame;
                while ((frame = readFrame(input, AUDIO_FRAME_SIZE_MAX, true)) != null)
                {
                    if (frame.opcode == 0xA) continue;
                    if ((frame.opcode == 0x2) && (handleAudioData(socket, format, frame.payload))) continue;
                    if (writeLock.tryLock(250L, TimeUnit.MILLISECONDS) == false) break;
                    try
                    {
                        if (frame.opcode == 0x9) sendControlFrame(session, 0xA, frame.payload);
                        else
                        {
                            int closeCode = frame.opcode == 0x2 ? 1007 : 1003;
                            byte[] closePayload = (frame.opcode == 0x8)
                                ? frame.payload : new byte[] { (byte)(closeCode >> 8), (byte)closeCode };
                            sendControlFrame(session, 0x8, closePayload);
                            closeSocket(socket);
                            break;
                        }
                    }
                    finally { writeLock.unlock(); }
                }
            }
            finally
            {
                closeSocket(socket);
                sender.interrupt();
            }
        }
    }

    /**
     * Forwards audio data read the from the capture sink to the client.
     *
     * Reads audio data from the sing owned by the AudioCapture instance and sends that data to the
     * audio client.
     *
     * @param   session         WebSocket session
     * @param   capture         audio capture object
     * @param   writeLock       re-entrant lock for the audio send thread
     */
    private void sendAudioData(@NonNull WebSocketSession session, AudioCapture capture, ReentrantLock writeLock)
    {
        try
        {
            while ((session.socket.isClosed() == false) && (capture.isOpen()))
            {
                AudioCapture.Frame frame = capture.readFrame(250L);
                if (frame == null) continue;
                byte[] packet = ByteBuffer.allocate(AudioFormat.PCM_FRAME_HEADER_SIZE + frame.pcm.length)
                    .putInt(frame.sequence).putLong(frame.captureTime).put(frame.pcm).array();

                writeLock.lockInterruptibly();
                try
                {
                    if ((session.socket.isClosed() == false) && (capture.isOpen()) && (capture.isMuted() == false))
                        writeFrame(session.output, 0x2, packet);
                }
                finally { writeLock.unlock(); }
            }
            if (session.socket.isClosed() == false)
            {
                writeLock.lockInterruptibly();
                try
                {
                    closeAudioSession(session, "audio_stopped", new byte[] { 0x03, (byte)0xE8 });
                    closeSocket(session.socket);
                }
                finally { writeLock.unlock(); }
            }
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
        }
        catch (IOException ignored)
        {
            /* The reader handles connection cleanup. */
        }
        finally
        {
            closeSocket(session.socket);
        }
    }

    /**
     * Sends a audio stop message to the client.
     *
     * @param   session         WebSocket session
     * @param   reason          reason for stopping session
     *
     * @throws  IOException     thrown if stop message can not be sent
     */
    private void sendAudioStop(WebSocketSession session, String reason) throws IOException
    {
        JsonObject message = new JsonObject();
        message.addProperty("type", "audio-stop");
        message.addProperty("reason", reason);
        sendText(session, message.toString());
    }

    /**
     * Handles a single audio frame received on the WebSocket.
     *
     * The audio frame is forwarded to the bridge service, the bridge service is responsible for
     * forwarding it to the audio unit.
     *
     * @param   socket          socket on which audio data is received
     * @param   properties      accepted PCM format
     * @param   data            PCM audio data received on WebSocket
     */
    private boolean handleAudioData(Socket socket, AudioFormat properties, @NonNull byte[] data)
    {
        int pcmBytes = data.length - AudioFormat.PCM_FRAME_HEADER_SIZE;
        if ((pcmBytes <= 0) || (pcmBytes % properties.bytesPerFrame() != 0)) return false;

        ByteBuffer packet = ByteBuffer.wrap(data);
        int sequence = packet.getInt();
        long captureTime = packet.getLong();
        byte[] pcm = new byte[pcmBytes];
        packet.get(pcm);
        host.receiveAudio(socket, sequence, captureTime, properties, pcm);
        return true;
    }

    /**
     * Closes the audio session.
     *
     * @param   session         WebSocket session
     * @param   reason          reason for closing the session
     * @param   bytes           payload to be added to WebSocket frame
     *
     * @throws  IOException     thrown if control frame can not be sent
     */
    private void closeAudioSession(@NonNull WebSocketSession session, String reason, byte[] bytes) throws IOException
    {
        if (session.socket.isClosed()) return;

        sendAudioStop(session, reason);
        sendControlFrame(session, 0x8, bytes);
    }

    /** @} */

    /**
     * Upgrades the connection and creates a WebSocket session.
     *
     * The socket is temporarily stored while it is waiting to be upgraded. If the upgrade request
     * is accepted, a new WebSocketSession instance is returned to the caller for registration and
     * the session is removed from temporarily storage.
     *
     * @param   socket          network socket for which to upgrade protocol
     * @param   output          output stream assigned to socket
     * @param   wsKey           secure WebSocket key
     *
     * @return  WebSocketSession instance on success
     *
     * @throws  IOException     thrown if connection could not be upgraded
     */
    @NonNull
    private WebSocketSession upgradeConnection(Socket socket, OutputStream output, String wsKey) throws IOException
    {
        upgradingSockets.add(socket);
        try
        {
            sendUpgradeAccepted(output, wsKey);
            return new WebSocketSession(socket, clientIp(socket), sessionCounter.getAndIncrement(), output);
        }
        finally
        {
            upgradingSockets.remove(socket);
        }
    }

    /**
     * Reads one request while the socket is waiting for its handshake command.
     *
     * If a text message is received, its payload is parsed as a BridgeRequest. The caller decides
     * which request is expected for its endpoint.
     *
     * @param   session         WebSocket session waiting for its initial request
     * @param   input           input stream assigned to socket
     * @param   timeout         timeout in milliseconds to wait for the initial request
     *
     * @return  BridgeRequest instance, or @c null when no valid request was received
     *
     * @throws  IOException     thrown if no frame is received within specified timeout
     */
    @Nullable
    private BridgeRequest waitForInitialRequest(@NonNull WebSocketSession session, InputStream input, int timeout) throws IOException
    {
        session.socket.setSoTimeout(timeout);
        WebSocketFrame frame = readFrame(input, INITIAL_FRAME_SIZE_MAX, true);
        if (frame == null) return null;
        if (frame.opcode == 0x8)
        {
            try { sendControlFrame(session, 0x8, frame.payload); }
            finally { closeSocket(session.socket); }
            return null;
        }
        if (frame.opcode != 0x1) return null;

        JsonObject jsonMessage = JsonUtils.parseJsonObject(new String(frame.payload, StandardCharsets.UTF_8), null);
        return parseBridgeRequest(jsonMessage);
    }

    /**
     * Checks whether the request is an authorization request.
     *
     * @param   request         bridge request to check
     *
     * @return  @c true if request is a authorization request
     */
    private boolean isAuthorizeRequest(@NonNull BridgeRequest request)
    {
        if (BridgeProtocol.TYPE_COMMAND.equals(request.type) == false) return false;
        return ((BridgeProtocol.MODULE_BRIDGE.equals(request.module)) &&
            (BridgeProtocol.ACTION_AUTHORIZE.equals(request.action)));
    }

    /**
     * Check if the request payload contains a valid API authorization key.
     *
     * @param   session         WebSocket session
     * @param   request         bridge request data
     * @param   payload         request payload
     *
     * @return  @c true if API authorization key is valid, or @c false if missing or invalid
     */
    private boolean validateApiKey(WebSocketSession session, @NonNull BridgeRequest request, JsonObject payload)
    {
        String apiKey = JsonUtils.getString(payload, BridgeProtocol.FIELD_KEY);
        if (StringUtils.isBlank(apiKey))
        {
            revokeSessionAuthorization(session);
            sendBridgeResponse(session, JsonResponse.unauthorized(request, "missing API key"));
            return false;
        }
        if (host.isApiKeyValid(apiKey) == false)
        {
            revokeSessionAuthorization(session);
            sendBridgeResponse(session, JsonResponse.unauthorized(request, "invalid API key"));
            return false;
        }
        return true;
    }

    /**
     * Sets the authorization value for the specified WebSocket session.
     *
     * Full access is granted when its exclusive slot is available. Otherwise it falls back to
     * module access using the requested @p uses value, or @p provides when no explicit use scope
     * was supplied. It falls back to read access when neither is present. Explicit read and module
     * requests are granted directly and are not exclusive.
     *
     * @param   session         WebSocket session for which to determine authorization value
     * @param   level           requested authorization level provided by the client
     * @param   provides        optional external module provided by the client
     * @param   uses            optional module to which the client requests command access
     */
    private boolean authorizeSession(@NonNull WebSocketSession session, @NonNull AuthorizationLevel level, String provides, String uses)
    {
        // Wait for the incumbent outside the authorization lock so disconnects can release it.
        if (level == AuthorizationLevel.FULL)
        {
            WebSocketSession incumbent;
            synchronized (authorizationLock) { incumbent = fullAccessSession; }
            if ((incumbent != null) && (incumbent != session))
            {
                ControlPing ping = pingControlSession(incumbent);
                if (ping != null)
                {
                    try
                    {
                        if (ping.completed.await(CONTROL_PONG_TIMEOUT_MS, TimeUnit.MILLISECONDS) == false)
                            expireControlPing(incumbent, ping, false);
                    }
                    catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                }
            }
        }

        synchronized (authorizationLock)
        {
            if (isActive(session) == false) return false;

            // Check if module is not already provided by an active session.
            WebSocketSession targetSession = (provides == null) ? null : getTargetSession(provides);
            if ((targetSession != null) && (targetSession != session)) return false;

            AuthorizationLevel granted = level;

            // Clear a stale full access owner before evaluating the exclusive slot.
            if ((fullAccessSession != null) && (isActive(fullAccessSession) == false))
                releaseFullAccess(fullAccessSession);

            // Only one active session may be granted full access. If another session owns the slot,
            // downgrade to module authorization when this client uses or provides a module, or
            // read authorization when it does neither. A provided module supplies the fallback
            // access scope when no explicit uses value was requested.
            if ((level == AuthorizationLevel.FULL) && (fullAccessSession != null) && (fullAccessSession != session))
            {
                if (uses == null) uses = provides;
                granted = (uses == null) ? AuthorizationLevel.READ : AuthorizationLevel.MODULE;
            }

            // Reauthorization to a lower level releases the full access slot.
            if (granted != AuthorizationLevel.FULL) releaseFullAccess(session);

            session.authorizationLevel = granted;
            session.provides = provides;
            session.uses = uses;
            if (provides != null) externalModules.add(provides);
            if (granted == AuthorizationLevel.FULL) fullAccessSession = session;
            return true;
        }
    }

    /**
     * Releases the exclusive full-access slot held by a session.
     *
     * @param   session         WebSocket session for to release slot
     */
    private void releaseFullAccess(@NonNull WebSocketSession session)
    {
        if (fullAccessSession == session)
        {
            fullAccessSession = null;
        }
    }

    /**
     * Revokes the authorization value for a connected or closing WebSocket session.
     *
     * This is used when a still-connected client loses authorization, or a WebSocket session
     * closes. Exclusive slots are released.
     *
     * @param   session         WebSocket session for which to clear authorization value
     */
    private void revokeSessionAuthorization(@NonNull WebSocketSession session)
    {
        synchronized (authorizationLock)
        {
            releaseFullAccess(session);
            failPendingOutboundRequests(session);
            session.authorizationLevel = AuthorizationLevel.NONE;
            session.provides = null;
            session.uses = null;
        }
    }

    /**
     * Creates a BridgeRequest instance from the specified JSON object.
     *
     * @param   jsonRequest     JSON object containing bridge request data
     *
     * @return  BridgeRequest instance created from JSON object, or @c null on error
     */
    @Nullable
    private BridgeRequest parseBridgeRequest(JsonObject jsonRequest)
    {
        try
        {
            if (jsonRequest == null) return null;

            // Create BridgeRequest instance.
            return BridgeRequest.create(
                BridgeRequest.Protocol.WEBSOCKET,
                JsonUtils.getString(jsonRequest, BridgeProtocol.FIELD_ID),
                StringUtils.normalize(JsonUtils.getString(jsonRequest, BridgeProtocol.FIELD_TYPE)),
                StringUtils.normalize(JsonUtils.getString(jsonRequest, BridgeProtocol.FIELD_MODULE)),
                StringUtils.normalize(JsonUtils.getString(jsonRequest, BridgeProtocol.FIELD_ACTION)),
                JsonUtils.getElement(jsonRequest, BridgeProtocol.FIELD_DATA));
        }
        catch (Exception e)
        {
            return null;
        }
    }

    /**
     * Validates the request.
     *
     * A valid request has at least a request id, the request type must be one of the @c TYPE_*
     * (but not @c TYPE_STREAM) constants defined by the BridgeProtocol class, and both the module
     * and action may not be empty.
     *
     * @param   request         bridge request to validate
     *
     * @return  @c null if request is valid, JsonResponse instance if invalid
     */
    @Nullable
    private JsonResponse validateRequest(BridgeRequest request)
    {
        // If request is null return error response.
        if (request == null)
            return JsonResponse.error(null, JsonResponse.CODE_BAD_REQUEST,"expected JSON payload");

        // If request id is not set return error response.
        if ((request.id == null) || (request.id.isEmpty()))
            return JsonResponse.error(request, JsonResponse.CODE_BAD_REQUEST, "missing id field");

        // Check if request type is supported. If not, return error response.
        if ((BridgeProtocol.TYPE_COMMAND.equals(request.type) == false)
            && (BridgeProtocol.TYPE_INFO.equals(request.type) == false)
            && (BridgeProtocol.TYPE_QUERY.equals(request.type) == false)
            && (BridgeProtocol.TYPE_MEDIA.equals(request.type) == false))
            return JsonResponse.error(request, JsonResponse.CODE_BAD_REQUEST, "expected type=command, type=info, type=query or type=media");

        // If request module is not set return error response.
        if ((request.module == null) || (request.module.isEmpty()))
            return JsonResponse.error(request, JsonResponse.CODE_BAD_REQUEST, "missing module field");

        // If request action is not set return error response.
        if (request.action == null || request.action.isEmpty())
            return JsonResponse.error(request, JsonResponse.CODE_BAD_REQUEST, "missing action field");

        return null;
    }

    /**
     * Checks if authorized for bridge request.
     *
     * Commands require full access or authorization for the command's module.
     *
     * @param   session         WebSocket session
     * @param   request         request for which to check authorization
     *
     * @return  @c null if authorized, JsonResponse instance if not authorized
     */
    @Nullable
    private JsonResponse validateBridgeRequestAuthorization(@NonNull WebSocketSession session, @NonNull BridgeRequest request)
    {
        // All requests require at least read access.
        if (session.authorizationLevel == AuthorizationLevel.NONE)
            return JsonResponse.unauthorized(request, "not authorized");

        // Read access cannot issue commands. Module access is limited to that same module.
        if (BridgeProtocol.TYPE_COMMAND.equals(request.type))
        {
            if (session.authorizationLevel == AuthorizationLevel.READ)
                return JsonResponse.forbidden(request, "full or module access required for command requests");
            if ((session.authorizationLevel == AuthorizationLevel.MODULE) && (request.module.equals(session.uses) == false))
                return JsonResponse.forbidden(request, session.uses + " access does not allow " + request.module + " commands");
        }
        return null;
    }

    /**
     * Checks if authorized for bridge request.
     *
     * @param   session         WebSocket session
     * @param   request         request for which to check authorization
     *
     * @return  @c null if authorized, JsonResponse instance if not authorized
     */
    @Nullable
    private MediaResponse validateMediaRequestAuthorization(@NonNull WebSocketSession session, BridgeRequest request)
    {
        // For all requests at least read requests is required.
        if (session.authorizationLevel == AuthorizationLevel.NONE)
        {
            return MediaResponse.create(request, MediaResponse.CODE_UNAUTHORIZED, "call bridge:authorize first");
        }
        return null;
    }

    /**
     * Sends a HTML response specifying the WebSocket upgrade request is accepted.
     *
     * @param   output          output stream to write upgrade response to
     * @param   wsKey           secure WebSocket key
     *
     * @throws  IOException     thrown if the upgrade response cannot be written
     */
    private void sendUpgradeAccepted(OutputStream output, String wsKey) throws IOException
    {
        BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(output, StandardCharsets.UTF_8));
        writer.write("HTTP/1.1 101 Switching Protocols\r\n");
        writer.write("Upgrade: websocket\r\n");
        writer.write("Connection: Upgrade\r\n");
        writer.write("Sec-WebSocket-Accept: " + createAcceptKey(wsKey) + "\r\n");
        writer.write("\r\n");
        writer.flush();
    }

    /**
     * Sends a HTML error response.
     *
     * @param   output          output stream to write error response to
     * @param   code            HTTP status code
     * @param   description     error description
     * @param   logPrefix       prefix for transport log messages
     */
    private void sendError(OutputStream output, int code, String description, String logPrefix)
    {
        try
        {
            String status = HttpStatus.toText(code);
            JsonResponse response = JsonResponse.create(null, code, description);
            BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(output, StandardCharsets.UTF_8));
            String jsonObject = response.toString();
            writer.write("HTTP/1.1 " + code + " " + status + "\r\n");
            writer.write("Content-Type: application/json; charset=utf-8\r\n");
            writer.write("Content-Length: " + jsonObject.getBytes(StandardCharsets.UTF_8).length + "\r\n");
            writer.write("Connection: close\r\n");
            writer.write("\r\n");
            writer.write(jsonObject);
            writer.flush();
        }
        catch (IOException e)
        {
            host.appendTrafficLog(logPrefix + "OUT WebSocket Error " + e.getClass().getSimpleName());
        }
    }

    /**
     * Sends a JsonResponse instance to the WebSocket client.
     *
     * @param   session         WebSocket session
     * @param   jsonResponse    JSON response data
     */
    private void sendBridgeResponse(WebSocketSession session, @NonNull JsonResponse jsonResponse)
    {
        try
        {
            sendText(session, jsonResponse.toString());
            host.appendTrafficLog(logPrefix(session) + "OUT " + jsonResponse.toSummary());
        }
        catch (IOException e)
        {
            BridgeLog.error(TAG, "Could not send WebSocket response", e);
        }
    }

    /**
     * Sends a text-only media response to the WebSocket client, 
     * 
     * @param   session         WebSocket session
     * @param   message         message to write
     * 
     * @throws  IOException     thrown if WebSocket frame could not be written
     */
    private void sendText(@NonNull WebSocketSession session, @NonNull String message) throws IOException
    {
        byte[] buffer = message.getBytes(StandardCharsets.UTF_8);
        synchronized (session.sendLock)
        {
            writeFrame(session.output, 0x1, buffer);
        }
    }

    /**
     * Sends a media response containing binary payload data to the WebSocket client, 
     *
     * @param   session         WebSocket session
     * @param   message         message to write
     * @param   bytes           binary frame data
     *
     * @throws  IOException     thrown if WebSocket frame could not be written
     */
    private void sendTextAndBinary(@NonNull WebSocketSession session, @NonNull String message, byte[] bytes) throws IOException
    {
        byte[] messageBytes = message.getBytes(StandardCharsets.UTF_8);
        byte[] binaryBytes = (bytes != null) ? bytes : new byte[0];
        synchronized (session.sendLock)
        {
            writeFrame(session.output, 0x1, messageBytes);
            writeFrame(session.output, 0x2, binaryBytes);
        }
    }

    /**
     * Writes a WebSocket control frame. 
     *
     * @param   session         WebSocket session
     * @param   opcode          WebSocket opcode
     * @param   bytes           frame data
     *
     * @throws  IOException     thrown if WebSocket frame could not be written
     */
    private void sendControlFrame(@NonNull WebSocketSession session, int opcode, byte[] bytes) throws IOException
    {
        synchronized (session.sendLock)
        {
            writeFrame(session.output, opcode, (bytes != null) ? bytes : new byte[0]);
        }
    }

    /**
     * Writes a single WebSocket frame to the output stream.
     *
     * @param   output          stream to write WebSocket frame to
     * @param   opcode          WebSocket opcode
     * @param   bytes           WebSocket payload
     *
     * @throws  IOException     thrown if WebSocket frame could not be written
     */
    private void writeFrame(@NonNull OutputStream output, int opcode, @NonNull byte[] bytes) throws IOException
    {
        output.write(0x80 | (opcode & 0x0F));
        if (bytes.length <= 125) output.write(bytes.length);
        else if (bytes.length <= 0xFFFF)
        {
            output.write(126);
            output.write((bytes.length >> 8) & 0xFF);
            output.write(bytes.length & 0xFF);
        }
        else
        {
            output.write(127);
            long length = bytes.length;
            for (int shift=56; shift>=0; shift-=8)
            {
                output.write((int) ((length >> shift) & 0xFF));
            }
        }
        output.write(bytes);
        output.flush();
    }

    /**
     * Reads a single WebSocket frame from the input stream.
     *
     * @param   input           input stream from which to read frame
     * @param   maxLength       maximum payload size in bytes
     * @param   strict          enables or disables extra checks
     *
     * If the @p strict parameter has value @c true, the client frame must be masked and final,
     * the reserved bits must be clear, and invalid control-frame length is rejected.
     *
     * @return  WebSocketFrame instance
     *
     * @throws  IOException     thrown if WebSocket frame could not be read
     */
    @Nullable
    private WebSocketFrame readFrame(@NonNull InputStream input, int maxLength, boolean strict) throws IOException
    {
        int first = input.read();
        if (first < 0) return null;

        int second = input.read();
        if (second < 0) throw new EOFException("Unexpected EOF while reading WebSocket frame");

        boolean fin = ((first & 0x80) != 0);
        int opcode = first & 0x0F;
        boolean masked = ((second & 0x80) != 0);

        // Validate frame length
        long length = second & 0x7F;
        if (length == 126) length = ((long)readRequiredByte(input) << 8) | readRequiredByte(input);
        else if (length == 127)
        {
            length = 0L;
            for (int i=0; i<8; i++) length = (length << 8) | readRequiredByte(input);
        }
        if ((length < 0) || (length > maxLength)) throw new IOException("Invalid WebSocket frame length");

        // Apply extra checks
        if ((strict) && ((masked == false) || (fin == false) || ((first & 0x70) != 0)
            || ((opcode >= 0x8) && (length > 125)) || ((opcode == 0x8) && (length == 1))))
            throw new IOException("Invalid WebSocket frame");

        // Read mask.
        byte[] mask = null;
        if (masked)
        {
            mask = new byte[4];
            readBytes(input, mask);
        }

        // Read payload and unmask if masked.
        byte[] payload = new byte[(int) length];
        readBytes(input, payload);
        if (masked)
        {
            for (int i=0; i<payload.length; i++) payload[i] = (byte)(payload[i] ^ mask[i%4]);
        }

        return new WebSocketFrame(fin, opcode, payload);
    }

    /**
     * Reads a single mandatory byte from the input stream.
     *
     * @param   input           input stream from which to read bytes
     *
     * @return  @c integer value of next byte read from stream
     *
     * @throws  IOException     thrown if byte could not be read
     */
    private int readRequiredByte(@NonNull InputStream input) throws IOException
    {
        int value = input.read();
        if (value < 0) throw new EOFException("Unexpected EOF while reading WebSocket data");

        return value;
    }

    /**
     * Read all bytes from the input stream.
     * 
     * @param   input           input stream from which to read bytes
     * @param   buffer          buffer in which to return bytes
     * 
     * The byte array represented by the @p buffer parameter has the exact length matching the
     * size of the frame data.
     *
     * @throws  IOException     thrown if bytes could not be read
     */
    private void readBytes(InputStream input, @NonNull byte[] buffer) throws IOException
    {
        int offset = 0;
        while (offset < buffer.length)
        {
            int count = input.read(buffer, offset, buffer.length - offset);
            if (count < 0) throw new EOFException("Unexpected EOF while reading WebSocket data");

            offset += count;
        }
    }

    /**
     * Close all WebSocket sessions.
     * 
     * @param   log             if @c false disable logging for disconnects
     */
    public void closeAllSessions(boolean log)
    {
        // Check pending upgrades first.
        for (Socket socket : upgradingSockets) closeSocket(socket);

        // Close sockets assigned to audio sessions.
        for (WebSocketSession session : audioSessions)
        {
            session.suppressDisconnectLog = (log == false);
            closeSocket(session.socket);
        }

        // Close sockets assigned to control sessions.
        for (WebSocketSession session : controlSessions)
        {
            session.suppressDisconnectLog = (log == false);
            closeSocket(session.socket);
        }

        controlSessions.clear();
        synchronized (authorizationLock)
        {
            fullAccessSession = null;
            failPendingOutboundRequests(null);
        }
    }

    /**
     * Closes a socket.
     *
     * Exceptions are ignored.
     *
     * @param   socket          socket to be closed
     */
    private void closeSocket(@NonNull Socket socket)
    {
        try { socket.close(); }
        catch (IOException ignored) {}
    }

    /**
     * Fails pending requests when WebSocket client is no longer available.
     *
     * @param   session         WebSocket client that is no longer available
     */
    private void failPendingOutboundRequests(@Nullable WebSocketSession session)
    {
        for (PendingRequest pending : pendingRequests.values())
        {
            if (session != null && pending.session != session) continue;
            pending.failureMessage = "WebSocket client is unavailable";
            pending.completed.countDown();
        }
    }

    /**
     * Returns field from JSON object only if it contains a JSON string.
     *
     * @param   json            json object from which to return field
     * @param   name            name of JSON field to return
     */
    @Nullable
    private String getResponseString(@NonNull JsonObject json, String name)
    {
        JsonElement value = json.get(name);
        return ((value != null) && (value.isJsonPrimitive()) && (value.getAsJsonPrimitive().isString()))
            ? value.getAsString() : null;
    }

    /**
     * Creates a WebSocket accept key.
     *
     * The client accepts the key to be present in the response to a WebSocket upgrade request to
     * acknowledge the server is indeed a WebSocket server.
     *
     * @param   clientKey       client key from which to create accept key
     *
     * @return  accept key on success, @c null on failure
     */
    private String createAcceptKey(String clientKey) throws IOException
    {
        try
        {
            MessageDigest digest = MessageDigest.getInstance("SHA-1");
            byte[] hash = digest.digest((clientKey.trim() + WEBSOCKET_GUID).getBytes(StandardCharsets.UTF_8));
            return Base64.encodeToString(hash, Base64.NO_WRAP);
        }
        catch (Exception e)
        {
            throw new IOException("Could not build WebSocket accept key", e);
        }
    }

    /**
     * Selects the WebSocket client session that handles requests for the specified module.
     *
     * @param   module          module for which to find target session
     *
     * @return  target Websocket client session, or @c null if session is not available
     */
    @Nullable
    private WebSocketSession getTargetSession(@NonNull String module)
    {
        for (WebSocketSession session : controlSessions)
        {
            if (module.equals(session.provides) && isActive(session)) return session;
        }
        return null;
    }

    /**
     * Adds the specified WebSocket sessions details to the recipient list.
     *
     * @param   recipients      list of WebSocket recipients
     * @param   session         WebSocket session
     */
    private void appendRecipient(@NonNull StringBuilder recipients, WebSocketSession session)
    {
        if (recipients.length() > 0) recipients.append(",");
        recipients.append("ws.").append(session.sequence).append("@").append(session.clientIp);
    }

    /**
     * Checks if the specified WebSocket session is active.
     *
     * @param   session         WebSocket session to check
     *
     * @return  @c true if WebSocket session is active, @c false if it is not
     */
    private boolean isActive(WebSocketSession session)
    {
        return ((session != null) && (controlSessions.contains(session)) && (session.socket.isClosed() == false));
    }

    /**
     * Returns the common log prefix for a WebSocket session.
     *
     * @param   session         WebSocket session for which to create log prefix
     *
     * @return  string specifying log prefix
     */
    @NonNull
    private String logPrefix(@NonNull WebSocketSession session)
    {
        return session.clientIp + " ws." + session.sequence + " ";
    }

    //endregion
    
    //region *** ENUMERATOR PendingRequest ***

    /**
     * Mutable wait state for one correlated outbound WebSocket request.
     */
    private static final class PendingRequest
    {
        /** WebSocket session on which request was received. */
        final WebSocketSession session;

        /** Request id.*/
        final String id;

        /** Request module. */
        final String module;

        /** Request action. */
        final String action;

        /** Countdown latch used to wait for response to this request. */
        final CountDownLatch completed = new CountDownLatch(1);

        /** Response to request. */
        volatile JsonResponse response;

        /** Failure message. */
        volatile String failureMessage;

        /* *****************************************************************************************
         * CONSTRUCTORS
         ******************************************************************************************/

        /**
         * Creates a new PendingRequest instance.
         *
         * Constructor arguments are copied to member variables.
         *
         * @param   session         WebSocket session on which request was received
         * @param   id              unique request id
         * @param   module          request module
         * @param   action          request action
         */
        PendingRequest(WebSocketSession session, String id, String module, String action)
        {
            this.session = session;
            this.id = id;
            this.module = module;
            this.action = action;
        }
    }

    //endregion

    //region *** ENUMERATOR WebSocketFrame ***

    /**
     * Represents a single immutable WebSocket frame.
     */
    private static final class WebSocketFrame
    {
        /** Flag specifying if this is final frame in message. */
        final boolean fin;

        /** Frame type. */
        final int opcode;

        /** Frame payload (text if frame type equals 1). */
        final byte[] payload;

        /* *****************************************************************************************
         * CONSTRUCTORS
         ******************************************************************************************/

        /**
         * Creates a new WebSocketFrame instance.
         *
         * Constructor arguments are copied to member variables.
         *
         * @param   fin             flag specifying if this is final frame in message
         * @param   opcode          frame type
         * @param   payload         frame payload
         */
        WebSocketFrame(boolean fin, int opcode, byte[] payload)
        {
            this.fin = fin;
            this.opcode = opcode;
            this.payload = payload;
        }
    }

    //endregion

    //region *** ENUMERATOR WebSocketSession ***

    /**
     * Represents a WebSocket session.
     */
    private static final class WebSocketSession
    {
        /** Network socket. */
        final Socket socket;

        /** Client IP address. */
        final String clientIp;

        /** Session sequence number. */
        final long sequence;

        /** Output stream assigned to socket. */
        final OutputStream output;

        /** Lock object used to synchronize sending of messages. */
        final Object sendLock = new Object();

        /** Session authorization value. */
        volatile AuthorizationLevel authorizationLevel = AuthorizationLevel.NONE;

        /** Optional external module provided by this client. */
        volatile String provides;

        /** Optional module to which this client has command access. */
        volatile String uses;

        /** Suppresses the final disconnect log when a reset intentionally closes the socket. */
        volatile boolean suppressDisconnectLog;

        /** Sequence number used to match each control Ping to its Pong. Guarded by this session. */
        long pingSequence;

        /** Outstanding control probe. Guarded by this session. */
        ControlPing pendingPing;

        /** Indicates that the reader is handling a request. Guarded by this session. */
        boolean handlingControlMessage;

        /* *****************************************************************************************
         * CONSTRUCTORS
         ******************************************************************************************/

        /**
         * Creates a new WebSocketFrame instance.
         *
         * Constructor arguments are copied to member variables.
         *
         * @param   socket          network socket
         * @param   clientIp        client IP address
         * @param   sequence        session sequence number
         * @param   output          output stream assigned to socket
         */
        WebSocketSession(Socket socket, String clientIp, long sequence, OutputStream output)
        {
            this.socket = socket;
            this.clientIp = clientIp;
            this.sequence = sequence;
            this.output = output;
        }

        /* *****************************************************************************************
         * PACKAGE-PRIVATE METHODS
         ******************************************************************************************/

        /**
         * Returns the authorization level assigned to the session.
         *
         * @return  string representation of authorization level
         */
        String authorizationValue()
        {
            return authorizationLevel.value();
        }
    }

    /**
     * A control Ping and the signal used to wake any waiting authorization requests.
     */
    private static final class ControlPing
    {
        final byte[] payload;
        final CountDownLatch completed = new CountDownLatch(1);
        ScheduledFuture<?> timeout;

        ControlPing(long sequence)
        {
            payload = ByteBuffer.allocate(8).putLong(sequence).array();
        }

        void finish()
        {
            timeout.cancel(false);
            completed.countDown();
        }
    }
    
    //endregion
    
    //region *** ENUMERATOR AuthorizationLevel ***
    
    /**
     * Specifies supported WebSocket client authorization levels.
     */
    public enum AuthorizationLevel
    {
        NONE("none"),                           ///< Unauthorized.
        READ("read"),                           ///< Read access.
        MODULE("module"),                       ///< Access to one named module.
        FULL("full");                           ///< Exclusive full command access.

        // String representation of authorization value.
        private final String value;

        /* *****************************************************************************************
         * CONSTRUCTORS
         ******************************************************************************************/

        /**
         * Creates enumerator value matching the specified string representation.
         *
         * The specified authorization value is copied to a member variable.
         *
         * @param   value           string representation of authorization value
         */
        AuthorizationLevel(String value) { this.value = value; }

        /* *****************************************************************************************
         * PACKAGE-PRIVATE METHODS
         ******************************************************************************************/

        /**
         * Returns the string representation of the authorization value.
         *
         * @return  string representation of authorization value
         */
        String value() { return value; }

        /**
         * Returns the authorization level matching the specified protocol value.
         *
         * @param   value       normalized protocol value
         *
         * @return  matching authorization level, or NONE if missing or invalid
         */
        @NonNull
        static AuthorizationLevel fromValue(@Nullable String value)
        {
            if (value != null)
            {
                for (AuthorizationLevel level : values())
                {
                    if ((level != NONE) && level.value.equals(value)) return level;
                }
            }
            return NONE;
        }
    }

    //endregion
}
