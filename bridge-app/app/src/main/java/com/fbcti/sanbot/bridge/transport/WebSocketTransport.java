/**
 * @file        WebSocketTransport.java
 * @brief       Implements WebSocketTransport class.
 */
package com.fbcti.sanbot.bridge.transport;

import android.support.annotation.NonNull;
import android.support.annotation.Nullable;
import android.util.Base64;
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
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Handles REST traffic for the bridge server.
 *
 * The handleMessage() method handle an incoming request to upgrade the connection to a WebSocket
 * connection. If successful, The receiveMessages() method handles incoming WebSocket requests
 * until the client connection is dropped. The  request can be a regular bridge request (@e info,
 * @e query or @e command) that returns a JsonResponse instance, or a short-lived media requests
 * that returns a MediaResponse instance. The method converts the request into a protocol-neutral
 * @c BridgeRequest, and delegates routing to the implementation of the BridgeTransport.AudioManagerHost
 * interface.
 *
 * The sendEvent() method relays events to connected WebSocket clients.
 *
 * @version     1.0.007
 * @date        16 Nov 2026
 * @author      Ferry Blaazer
 * @copyright   2026 FBCTI
 * @since       1.0.001
 * @changelog
 * - NEW: added method to check if external module is connected (1.1.007)
 * - NEW: added module-specific authorization (1.1.006)
 */
public final class WebSocketTransport extends BridgeTransport
{
    /** Source label used for log messages. */
    private static final String TAG = "WebSocketTransport";

    /** Websocket GUID. */
    private static final String WEBSOCKET_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11";

    /** Parses JSON objects. */
    private static final Gson GSON = new Gson();

    /** Date-time format for bridge events. */
    private static final SimpleDateFormat EVENT_TIME_FORMAT = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSSZ", Locale.getDefault());

    /** Object to lock authentication requests. */
    private final Object authorizationLock = new Object();

    /** The one WebSocket session with full access. */
    private WebSocketSession fullAccessSession;

    /** List of active WebSocket sessions. */
    private final Set<WebSocketSession> sessions = new CopyOnWriteArraySet<>();

    /** Specifies number of WebSocket sessions. */
    private final AtomicLong sessionCounter = new AtomicLong(1L);

    /** Event counter. */
    private final AtomicLong eventCounter = new AtomicLong(1L);

    /** Counter for requests sent by Bridge to WebSocket clients. */
    private final AtomicLong outboundRequestCounter = new AtomicLong(1L);

    /** Pending outbound WebSocket requests waiting for a correlated response. */
    private final Map<String, PendingRequest> pendingRequests = new ConcurrentHashMap<>();

    /** External modules registered during the lifetime of this transport. */
    private final Set<String> externalModules = new CopyOnWriteArraySet<>();

    /***********************************************************************************************
     * CONSTRUCTORS
     **********************************************************************************************/

    /**
     * Constructs a new WebSocketTransport instance.
     *
     * The base class constructor is called to copy the event listener to a member variable.
     *
     * @param   host            callback host to which to publish bridge transport events
     */
    public WebSocketTransport(Host host)
    {
        super(host);
    }

    /***********************************************************************************************
     * PUBLIC METHODS
     **********************************************************************************************/

    /**
     * Handles WebSocket upgrade request.
     *
     * If an upgrade message is received an 'accepted' message is sent to the client and the
     * server starts receiving and handling WebSocket frames.
     *
     * @param   httpRequest     HTTP request to handle
     * @param   socket          network socket
     * @param   inputStream     input stream assigned to socket
     * @param   outputStream    output stream assigned to socket
     */
    public void handleRequest(HttpRequest httpRequest, Socket socket, InputStream inputStream, OutputStream outputStream)
    {
        boolean upgradeAccepted = false;
        String logPrefix = "WS " + clientIp(socket) + " ";

        try
        {
            // Check if message contains secure WebSocket key. If this is not the case, send an
            // error response sent to the client. informing the client the socket upgrade has
            // failed.
            String websocketKey = httpRequest.httpHeaders.get("sec-websocket-key");
            if (StringUtils.isBlank(websocketKey))
            {
                sendError(outputStream, 400, "WebSocket Invalid", "Missing sec-websocket-key header", logPrefix);
                host.appendTrafficLog(logPrefix + "OUT WebSocket Invalid 400");
                return;
            }

            // Respond to the client to inform the socket upgrade is accepted.
            sendUpgradeAccepted(outputStream, websocketKey, logPrefix);
            upgradeAccepted = true;

            // Register the new WebSocket session.
            WebSocketSession session = new WebSocketSession(socket, clientIp(socket), sessionCounter.getAndIncrement(), outputStream);
            sessions.add(session);
            host.appendTrafficLog("connect " + httpRequest.path + " Unauthorized");

            // Start receiving WebSocket frames.
            receiveMessages(socket, session, inputStream);
        }
        catch (Exception e)
        {
            // If the socket upgrade is not yet accepted it is still possible to send an HTTP error.
            if (upgradeAccepted == false) sendError(outputStream, 500, "WebSocket Error", e.getClass().getSimpleName(), logPrefix);
            host.appendTrafficLog(logPrefix + "OUT WebSocket Error " + e.getClass().getSimpleName());
        }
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
        String id = module + "-" + outboundRequestCounter.getAndIncrement();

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
     * @param   module      name of module for which to connected connection status
     *
     * @return  @c true if external module is connceted, or @c false if not connected
     */
    public boolean isExternalModuleConnected(String module)
    {
        return (module != null) && (getTargetSession(module) != null);
    }

    /**
     * Sends an event to authorized clients.
     *
     * This function just calls sendEvent(String,String,String,WebSocketSession) with the final
     * parameter equal to @c null to specify there is no originating WebSocker session that must
     * be excluded from the list of recipients.
     *
     * @param   module          robot module that raised the event
     * @param   event           event type
     * @param   data            additional event data
     */
    public void broadcastEvent(String module, String event, Object data)
    {
        sendEvent(module, event, data, null);
    }

    /**
     * Returns the number of connected WebSocket sessions.
     *
     * @return  number of WebSocket sessions.
     */
    public int getConnectedSessionCount()
    {
        return sessions.size();
    }

    /***********************************************************************************************
     * PRIVATE METHODS
     **********************************************************************************************/

    /**
     * Sends a HTML response specifying the WebSocket upgrade request is accepted.
     *
     * @param   outputStream    output stream to write upgrade response to
     * @param   webSocketKey    unique WebSocket key
     * @param   logPrefix       prefix for transport log messages
     */
    private void sendUpgradeAccepted(OutputStream outputStream, String webSocketKey, String logPrefix)
    {
        try
        {
            BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(outputStream, StandardCharsets.UTF_8));
            writer.write("HTTP/1.1 101 Switching Protocols\r\n");
            writer.write("Upgrade: websocket\r\n");
            writer.write("Connection: Upgrade\r\n");
            writer.write("Sec-WebSocket-Accept: " + createAcceptKey(webSocketKey) + "\r\n");
            writer.write("\r\n");
            writer.flush();
        }
        catch (IOException e)
        {
            host.appendTrafficLog(logPrefix + "OUT WebSocket Error " + e.getClass().getSimpleName());
        }
    }

     /**
     * Sends a HTML error response.
     *
     * @param   outputStream    output stream to write error response to
     * @param   statusCode      error code
     * @param   description     error description
     * @param   message         exception message text
     * @param   logPrefix       prefix for transport log messages
     */
    private void sendError(OutputStream outputStream, int statusCode, String description, String message, String logPrefix)
    {
        try
        {
            String status = HttpStatus.toText(statusCode);
            JsonResponse response = JsonResponse.create(null, statusCode, description);
            BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(outputStream, StandardCharsets.UTF_8));
            String jsonObject = response.toString();
            writer.write("HTTP/1.1 " + statusCode + " " + status + "\r\n");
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
     * Main loop that receives and handles WebSocket messages.
     *
     * The socket keeps receiving messages until the socket is closed or a CLOSE frame is
     * received. Note that only single-frame messages are accepted. This should be okay since
     * the only short messages are send and received.
     *
     * @param   socket          network socket
     * @param   wsSession       WebSocket session
     * @param   inputStream     input stream from which to read message data
     *
     * @throws IOException      thrown if bridge response data could not be written
     */
    private void receiveMessages(@NonNull Socket socket, WebSocketSession wsSession, InputStream inputStream) throws IOException
    {
        try
        {
            while (socket.isClosed() == false)
            {
                WebSocketFrame frame = readFrame(inputStream);
                if (frame == null) break;

                // TEXT frame with FIN bit set - handleRequest the message.
                if ((frame.opcode == 0x1) && (frame.fin == true))
                {
                    handleMessage(wsSession, new String(frame.payload, StandardCharsets.UTF_8));
                    continue;
                }

                // CLOSE frame (opcode 8) - exit the while-loop to stop receiving frames.
                if (frame.opcode == 0x8)
                {
                    sendControlFrame(wsSession, 0x8, frame.payload);
                    break;
                }
                // PING frame (opcode 9) - respond by sending a PONG frame.
                if (frame.opcode == 0x9)
                {
                    sendControlFrame(wsSession, 0xA, frame.payload);
                    continue;
                }
                // PONG frame (opcode 10) - no action required,
                if (frame.opcode == 0xA) continue;

                // Invalid frame.
                JsonResponse response = JsonResponse.create(null, JsonResponse.CODE_BAD_REQUEST, "Invalid frame - only single-frame text messages are supported");
                sendText(wsSession, response.toString());
            }
        }
        catch (EOFException | SocketException ignored)
        {
            // Browser tabs can close the TCP socket before the WebSocket close handshake completes.
        }
        finally
        {
            boolean logDisconnect = (wsSession.suppressDisconnectLog == false);
            sessions.remove(wsSession);
            revokeSessionAuthorization(wsSession);
            if (logDisconnect) host.appendTrafficLog(logPrefix(wsSession) + "disconnect");
        }
    }

    /**
     * Handles a WebSocket message.
     *
     * If the message originates from an external module handleExternalModuleMessage() is called to
     * handle it. In all other cases, a BridgeRequest instance is created from the message and
     * handled by the appropriate request handler.
     *
     * @param   wsSession       WebSocket session
     * @param   message         WebSocket message to handle
     */
    private void handleMessage(WebSocketSession wsSession, String message)
    {
        host.appendTrafficLog(logPrefix(wsSession) + "IN " + message);

        // Parse the message.
        JsonObject jsonMessage = JsonUtils.parseJsonObject(message, null);

        // Any response or event type message received on the WebSocket message is assumed to have
        // been sent by the external client.
        String type = StringUtils.normalize(JsonUtils.getString(jsonMessage, BridgeProtocol.FIELD_TYPE));
        if ((BridgeProtocol.TYPE_RESPONSE.equals(type)) || (BridgeProtocol.TYPE_EVENT.equals(type)))
        {
            handleExternalModuleMessage(wsSession, type, jsonMessage);
            return;
        }

        // Create bridge request.
        BridgeRequest request = parseBridgeRequest(jsonMessage);

        // Validate request.
        JsonResponse validationError = validateRequest(request);
        if (validationError != null)
        {
            sendBridgeResponse(wsSession, validationError);
            return;
        }

        // Handle authorization request.
        if (isAuthorizeRequest(request))
        {
            handleAuthorizationRequest(wsSession, request);
            return;
        }

        // Handle media request.
        if (BridgeProtocol.TYPE_MEDIA.equals(request.type))
        {
            handleMediaRequest(wsSession, request);
            return;
        }

        // Handle bridge request.
        handleBridgeRequest(wsSession, request);
    }

    /**
     * Validates the request.
     *
     * A valid request has at least a request id, the request type must be one of the @c TYPE_*
     * (but not @c TYPE_STREAM) constants defined by the BridgeProtocol class, and both the module
     * and action may not be empty.
     *
     * @param   request         request to validate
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
     * Handles an authorization request.
     *
     * The API authorization key, client identity, and requested authorization level specified in
     * the request are validated. A provided external module may not have the name of a module
     * implemented by the bridge service itself. A module used as an authorization scope may be
     * either internal or external.
     *
     * @param   wsSession       WebSocket session
     * @param   request         bridge request data
     */
    private void handleAuthorizationRequest(WebSocketSession wsSession, @NonNull BridgeRequest request)
    {
        JsonObject payload = JsonUtils.toJsonObject(request.payload, null);

        // Validate API authorization key.
        if (validateApiKey(wsSession, request, payload) == false) return;

        // Parse and validate the client identity, authorization level, optional module provider,
        // and optional module access scope.
        String client = StringUtils.normalize(JsonUtils.getString(payload, BridgeProtocol.FIELD_CLIENT));
        String levelValue = StringUtils.normalize(JsonUtils.getString(payload, BridgeProtocol.FIELD_AUTHORIZATION_LEVEL));
        AuthorizationLevel level = AuthorizationLevel.fromValue(levelValue);
        String provides = StringUtils.normalize(JsonUtils.getString(payload, BridgeProtocol.FIELD_PROVIDES));
        String uses = StringUtils.normalize(JsonUtils.getString(payload, BridgeProtocol.FIELD_USES));

        // Validate request data.
        String validationError = null;
        if (StringUtils.isBlank(client)) validationError = "missing client field";
        else if (level == AuthorizationLevel.NONE)
            validationError = "level must be full, module, or read";
        else if (payload.has(BridgeProtocol.FIELD_MODULE))
            validationError = "module field is not supported; use provides or uses";
        else if ((level == AuthorizationLevel.MODULE) && (uses == null))
            validationError = "uses field is required for module access";
        else if (BridgeProtocol.isInternalModule(provides))
            validationError = "provided module name conflicts with an internal module";
        else if (authorizeSession(wsSession, client, level, provides, uses) == false)
            validationError = "module is already provided by another active client";

        // Send error response if validation failed.
        if (validationError != null)
        {
            sendBridgeResponse(wsSession, JsonResponse.badRequest(request, validationError));
            return;
        }

        // Send authorization response.
        JsonObject responseData = new JsonObject();
        responseData.addProperty(BridgeProtocol.FIELD_CLIENT, client);
        responseData.addProperty(BridgeProtocol.FIELD_AUTHORIZATION_LEVEL, wsSession.authorizationValue());
        if (wsSession.provides != null)
            responseData.addProperty(BridgeProtocol.FIELD_PROVIDES, wsSession.provides);
        if (wsSession.uses != null)
            responseData.addProperty(BridgeProtocol.FIELD_USES, wsSession.uses);
        sendBridgeResponse(wsSession, JsonResponse.create(request, JsonResponse.CODE_OK, wsSession.authorizationValue(), responseData));
    }

    /**
     * Handles a bridge request.
     *
     * Bridge request handling is delegated to the host. The sendBridgeResponse() method is called
     * to send the returned JsonResponse instance to the WebSocket client.
     *
     * @param   wsSession       WebSocket session
     * @param   request         bridge request data
     */
    private void handleBridgeRequest(WebSocketSession wsSession, BridgeRequest request)
    {
        // Check if authorized for media request.
        JsonResponse response = validateBridgeRequestAuthorization(wsSession, request);
        if (response != null)
        {
            sendBridgeResponse(wsSession, response);
            return;
        }

        // Route bridge request. Send error response if no media response is received.
        response = host.routeBridgeRequest(request);
        if (response == null) response = JsonResponse.internalError(request, "empty bridge response");
        sendBridgeResponse(wsSession, response);
    }

    /**
     * Handles a media request.
     *
     * Media request handling is delegated to the host. If successful, the sendMediaResponse()
     * method is called to send the returned MediaResponse instance to the WebSocket client. If
     * not authorized for media request, or no media response was returned, or the request failed,
     * sendMediaErrorResponse() is called to send an error response.
     *
     * @param   wsSession       WebSocket session
     * @param   request         bridge request data
     */
    private void handleMediaRequest(WebSocketSession wsSession, BridgeRequest request)
    {
        // Check if authorized for media request.
        MediaResponse response = validateMediaRequestAuthorization(wsSession, request);
        if (response != null)
        {
            sendMediaErrorResponse(wsSession, request, response);
            return;
        }

        // Route media request. Send error response if no media response is received.
        response = host.routeMediaRequest(request);
        if (response == null)
        {
            sendMediaErrorResponse(wsSession, request, MediaResponse.internalError(request, "empty media response"));
            return;
        }

        // If response is not ok send media response with error message.
        if (response.ok() == false)
        {
            sendMediaErrorResponse(wsSession, request, response);
            return;
        }

        // Send media response.
        sendMediaResponse(wsSession, request, response);
    }

    /**
     * Handles a message originating from an external module.
     *
     * The message can be either an event or a response to bridge-originated request.
     *
     * @param   wsSession   WebSocket session that received the message
     * @param   type        message type (event or response)
     * @param   message     message received from external module as JSON object
     */
    private void handleExternalModuleMessage(WebSocketSession wsSession, String type, JsonObject message)
    {
        if (BridgeProtocol.TYPE_EVENT.equals(type))
        {
            handleExternalModuleEvent(wsSession, message);
            return;
        }

        if (BridgeProtocol.TYPE_RESPONSE.equals(type))
        {
            handleExternalModuleResponse(wsSession, message);
            return;
        }

        BridgeLog.debug(TAG, "Unsupported message type " + type + " received from external module");
    }

    /**
     * Handles an event received from an external module.
     *
     * The message data and the WebSocket session are validated before sending the event.
     *
     * @param   wsSession   WebSocket session that received the event
     * @param   message     event message received from external module
     */
    private void handleExternalModuleEvent(WebSocketSession wsSession, JsonObject message)
    {
        String module = JsonUtils.getString(message, BridgeProtocol.FIELD_MODULE);
        String event = JsonUtils.getString(message, BridgeProtocol.FIELD_EVENT);
        if ((module == null) || StringUtils.isBlank(event))
        {
            BridgeLog.debug(TAG, "Ignoring malformed external module event");
            return;
        }

        if (getTargetSession(module) != wsSession)
        {
            BridgeLog.debug(TAG, "Ignoring event from external module " + module);
            return;
        }

        JsonElement data = JsonUtils.getElement(message, BridgeProtocol.FIELD_DATA);
        sendEvent(module, event, data, wsSession);
    }

    /**
     * Handles a response received from an external module.
     *
     * The message data is validated and copied to the originating pending request, and the
     * countdown latch set by sendOutboundRequest() is released so that method can return the
     * received response.
     *
     * @param   wsSession   WebSocket session that received the response
     * @param   message     response message received from external module
     */
    private void handleExternalModuleResponse(WebSocketSession wsSession, JsonObject message)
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

        if (pending.session != wsSession)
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

    /** Reads a response field only when it contains a JSON string. */
    @Nullable
    private static String getResponseString(JsonObject response, String field)
    {
        JsonElement value = response.get(field);
        return ((value != null) && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString())
            ? value.getAsString() : null;
    }

    /**
     * Sends a JsonResponse instance to the WebSocket client.
     *
     * @param   wsSession       WebSocket session
     * @param   response        JSON response data
     */
    private void sendBridgeResponse(WebSocketSession wsSession, @NonNull JsonResponse response)
    {
        try
        {
            sendText(wsSession, response.toString());
            host.appendTrafficLog(logPrefix(wsSession) + "OUT " + response.toSummary());
        }
        catch (IOException e)
        {
            BridgeLog.error(TAG, "Could not send WebSocket response", e);
        }
    }

    /**
     * Sends an event to authorized clients.
     *
     * A new JSON object is created containing the specified module and event type, as well as
     * an auto-incremented event id and the current time stamp. If additional event data is
     * available it is parsed and added to the JSON object. The resulting JSON object is sent to
     * all authorized WebSocket client sessions, except the specified session if not @c null.
     *
     * @param   module          robot module that raised the event
     * @param   event           event type
     * @param   data            additional event data
     * @param   wsSession       WebSocket session that should not be a recipient of the event
     */
    private void sendEvent(String module, String event, Object data, WebSocketSession wsSession)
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
        for (WebSocketSession session : sessions)
        {
            // Skip unauthorized client sessions, and optionally the specified session.
            if ((session.authorizationLevel == AuthorizationLevel.NONE) || ((wsSession != null) && (session == wsSession)))
                continue;

            // Send event.
            try
            {
                sendText(session, json);
                appendRecipient(recipients, session);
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
     * @param   wsSession       WebSocket session
     * @param   request         request data
     * @param   response        response data to send
     */
    private void sendMediaResponse(WebSocketSession wsSession, @NonNull BridgeRequest request, @NonNull MediaResponse response)
    {
        try
        {
            JsonObject metadata = new JsonObject();
            metadata.addProperty("contentType", response.mimetype);
            metadata.addProperty("length", response.bytes.length);
            metadata.addProperty("binaryFrame", "next");
            sendTextAndBinary(wsSession, buildMediaResponseJson(response, metadata), response.bytes);
            host.appendTrafficLog(logPrefix(wsSession) + "OUT media " + request.module + ":" + request.action + " " + response.code + " " + response.bytes.length + " bytes");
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
     * @param   wsSession       WebSocket session
     * @param   request         request data
     * @param   response        response data to send
     */
    private void sendMediaErrorResponse(WebSocketSession wsSession, @NonNull BridgeRequest request, MediaResponse response)
    {
        try
        {
            sendText(wsSession, buildMediaResponseJson(response, null));
            host.appendTrafficLog(logPrefix(wsSession) + "OUT media " + request.module + ":" + request.action + " " + response.code + " " + response.message);
        }
        catch (IOException e)
        {
            BridgeLog.error(TAG, "Could not send WebSocket media response", e);
        }
    }
    
    /**
     * Sends a text-only media response to the WebSocket client, 
     * 
     * @param   wsSession       WebSocket session
     * @param   message         message to write
     * 
     * @throws  IOException     thrown if WebSocket frame could not be written
     */
    private void sendText(@NonNull WebSocketSession wsSession, @NonNull String message) throws IOException
    {
        byte[] buffer = message.getBytes(StandardCharsets.UTF_8);
        synchronized (wsSession.sendLock)
        {
            writeFrame(wsSession.outputStream, 0x1, buffer);
        }
    }

    /**
     * Sends a media response containing binary payload data to the WebSocket client, 
     *
     * @param   wsSession       WebSocket session
     * @param   message         message to write
     * @param   bytes           binary frame data
     *
     * @throws  IOException     thrown if WebSocket frame could not be written
     */
    private void sendTextAndBinary(@NonNull WebSocketSession wsSession, @NonNull String message, byte[] bytes) throws IOException
    {
        byte[] messageBytes = message.getBytes(StandardCharsets.UTF_8);
        byte[] binaryBytes = (bytes != null) ? bytes : new byte[0];
        synchronized (wsSession.sendLock)
        {
            writeFrame(wsSession.outputStream, 0x1, messageBytes);
            writeFrame(wsSession.outputStream, 0x2, binaryBytes);
        }
    }

    /**
     * Writes a WebSocket control frame. 
     *
     * @param   wsSession       WebSocket session
     * @param   opcode          WebSocket opcode
     * @param   bytes           frame data
     *
     * @throws  IOException     thrown if WebSocket frame could not be written
     */
    private void sendControlFrame(@NonNull WebSocketSession wsSession, int opcode, byte[] bytes) throws IOException
    {
        synchronized (wsSession.sendLock)
        {
            writeFrame(wsSession.outputStream, opcode, (bytes != null) ? bytes : new byte[0]);
        }
    }

    /**
     * Writes a single WebSocket frame to the output stream.
     *
     * @param   outputStream    stream to write WebSocket frame to
     * @param   opcode          WebSocket opcode
     * @param   bytes           WebSocket payload
     *
     * @throws  IOException     thrown if WebSocket frame could not be written
     */
    private void writeFrame(@NonNull OutputStream outputStream, int opcode, @NonNull byte[] bytes) throws IOException
    {
        outputStream.write(0x80 | (opcode & 0x0F));
        if (bytes.length <= 125) outputStream.write(bytes.length);
        else if (bytes.length <= 0xFFFF)
        {
            outputStream.write(126);
            outputStream.write((bytes.length >> 8) & 0xFF);
            outputStream.write(bytes.length & 0xFF);
        }
        else
        {
            outputStream.write(127);
            long length = bytes.length;
            for (int shift=56; shift>=0; shift-=8)
            {
                outputStream.write((int) ((length >> shift) & 0xFF));
            }
        }
        outputStream.write(bytes);
        outputStream.flush();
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
     * Reads a single WebSocket frame from the input stream.
     * 
     * @param   inputStream     input stream to which
     *
     * @return  WenSocketFrame instance
     * 
     * @throws  IOException     thrown if WebSocket frame could not be read
     */
    @Nullable
    private WebSocketFrame readFrame(@NonNull InputStream inputStream) throws IOException
    {
        int first = inputStream.read();
        if (first < 0) return null;
        
        int second = inputStream.read();
        if (second < 0) throw new EOFException("Unexpected EOF while reading WebSocket frame");

        boolean fin = (first & 0x80) != 0;
        int opcode = first & 0x0F;
        boolean masked = (second & 0x80) != 0;
        long length = second & 0x7F;
        if (length == 126) length = ((long) readRequiredByte(inputStream) << 8) | readRequiredByte(inputStream);
        else if (length == 127)
        {
            length = 0L;
            for (int i=0; i<8; i++)
            {
                length = (length << 8) | readRequiredByte(inputStream);
            }
        }
        if (length > Integer.MAX_VALUE) throw new IOException("WebSocket frame too large");
        
        byte[] mask = null;
        if (masked)
        {
            mask = new byte[4];
            readBytes(inputStream, mask);
        }

        byte[] payload = new byte[(int) length];
        readBytes(inputStream, payload);
        if (masked)
        {
            for (int i=0; i<payload.length; i++)
            {
                payload[i] = (byte) (payload[i] ^ mask[i % 4]);
            }
        }

        return new WebSocketFrame(fin, opcode, payload);
    }

    /**
     * Reads a single byte from the input stream.
     *
     * @param   inputStream     input stream from which to read bytes
     *
     * @throws  IOException     thrown if byte could not be read
     */
    private int readRequiredByte(@NonNull InputStream inputStream) throws IOException
    {
        int value = inputStream.read();
        if (value < 0)
        {
            throw new EOFException("Unexpected EOF while reading WebSocket data");
        }
        return value;
    }

    /**
     * Read all bytes from the input stream.
     * 
     * @param   inputStream     input stream from which to read bytes
     * @param   buffer          buffer in which to return bytes
     * 
     * The byte array represented by the @p buffer parameter has the exact length matching the
     * size of the frame data.
     *
     * @throws  IOException     thrown if bytes could not be read
     */
    private void readBytes(InputStream inputStream, @NonNull byte[] buffer) throws IOException
    {
        int offset = 0;
        while (offset < buffer.length)
        {
            int count = inputStream.read(buffer, offset, buffer.length - offset);
            if (count < 0)
            {
                throw new EOFException("Unexpected EOF while reading WebSocket data");
            }
            offset += count;
        }
    }

    /**
     * Check if the request payload contains a valid API authorization key.
     *
     * @param   wsSession       WebSocket session
     * @param   request         bridge request data
     * @param   payload         request payload
     *
     * @return  @c true if API authorization key is valid, or @c false if missing or invalid
     */
    private boolean validateApiKey(WebSocketSession wsSession, @NonNull BridgeRequest request, JsonObject payload)
    {
        String key = JsonUtils.getString(payload, BridgeProtocol.FIELD_KEY);
        if (StringUtils.isBlank(key))
        {
            revokeSessionAuthorization(wsSession);
            sendBridgeResponse(wsSession, JsonResponse.unauthorized(request, "missing API key"));
            return false;
        }
        if (host.isApiKeyValid(key) == false)
        {
            revokeSessionAuthorization(wsSession);
            sendBridgeResponse(wsSession, JsonResponse.unauthorized(request, "invalid API key"));
            return false;
        }
        return true;
    }

    /**
     * Checks if authorized for bridge request.
     *
     * Commands require full access or authorization for the command's module.
     *
     * @param   wsSession       WebSocket session
     * @param   request         request for which to check authorization
     *
     * @return  @c null if authorized, JsonResponse instance if not authorized
     */
    @Nullable
    private JsonResponse validateBridgeRequestAuthorization(@NonNull WebSocketSession wsSession, @NonNull BridgeRequest request)
    {
        // All requests require at least read access.
        if (wsSession.authorizationLevel == AuthorizationLevel.NONE)
            return JsonResponse.unauthorized(request, "not authorized");

        // Read access cannot issue commands. Module access is limited to that same module.
        if (BridgeProtocol.TYPE_COMMAND.equals(request.type))
        {
            if (wsSession.authorizationLevel == AuthorizationLevel.READ)
                return JsonResponse.forbidden(request, "full or module access required for command requests");
            if ((wsSession.authorizationLevel == AuthorizationLevel.MODULE) && (request.module.equals(wsSession.uses) == false))
                return JsonResponse.forbidden(request, wsSession.uses + " access does not allow " + request.module + " commands");
        }
        return null;
    }

    /**
     * Checks if authorized for bridge request.
     *
     * @param   wsSession       WebSocket session
     * @param   request         request for which to check authorization
     *
     * @return  @c null if authorized, JsonResponse instance if not authorized
     */
    @Nullable
    private MediaResponse validateMediaRequestAuthorization(@NonNull WebSocketSession wsSession, BridgeRequest request)
    {
        // For all requests at least read requests is required.
        if (wsSession.authorizationLevel == AuthorizationLevel.NONE)
        {
            return MediaResponse.create(request, MediaResponse.CODE_UNAUTHORIZED, "call bridge:authorize first");
        }
        return null;
    }

    /**
     * Sets the authorization value for the specified WebSocket session.
     *
     * Full access is granted when its exclusive slot is available. Otherwise it falls back to
     * module access using the requested @p uses value, or @p provides when no explicit use scope
     * was supplied. It falls back to read access when neither is present. Explicit read and module
     * requests are granted directly and are not exclusive.
     *
     * @param   wsSession   WebSocket session for which to determine authorization value
     * @param   client      client identity
     * @param   level       requested authorization level provided by the client
     * @param   provides    optional external module provided by the client
     * @param   uses        optional module to which the client requests command access
     */
    private boolean authorizeSession(@NonNull WebSocketSession wsSession, @NonNull String client,
        @NonNull AuthorizationLevel level, String provides, String uses)
    {
        synchronized (authorizationLock)
        {
            // Check if module is not already provided by an active session.
            WebSocketSession session = (provides == null) ? null : getTargetSession(provides);
            if ((session != null) && (session != wsSession)) return false;

            AuthorizationLevel granted = level;

            // Clear a stale full access owner before evaluating the exclusive slot.
            if ((fullAccessSession != null) && (isActive(fullAccessSession) == false))
                releaseFullAccess(fullAccessSession);

            // Only one active session may be granted full access. If another session owns the slot,
            // downgrade to module authorization when this client uses or provides a module, or
            // read authorization when it does neither. A provided module supplies the fallback
            // access scope when no explicit uses value was requested.
            if ((level == AuthorizationLevel.FULL) && (fullAccessSession != null) && (fullAccessSession != wsSession))
            {
                if (uses == null) uses = provides;
                granted = (uses == null) ? AuthorizationLevel.READ : AuthorizationLevel.MODULE;
            }

            // Reauthorization to a lower level releases the full access slot.
            if (granted != AuthorizationLevel.FULL) releaseFullAccess(wsSession);

            wsSession.authorizationLevel = granted;
            wsSession.provides = provides;
            wsSession.uses = uses;
            wsSession.client = client;
            if (provides != null) externalModules.add(provides);
            if (granted == AuthorizationLevel.FULL) fullAccessSession = wsSession;
            return true;
        }
    }

    /**
     * Releases the exclusive full-access slot held by a session.
     *
     * @param   wsSession       WebSocket session for to release slot
     */
    private void releaseFullAccess(@NonNull WebSocketSession wsSession)
    {
        if (fullAccessSession == wsSession)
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
     * @param   wsSession       WebSocket session for which to clear authorization value
     */
    private void revokeSessionAuthorization(@NonNull WebSocketSession wsSession)
    {
        synchronized (authorizationLock)
        {
            releaseFullAccess(wsSession);
            failPendingOutboundRequests(wsSession);
            wsSession.authorizationLevel = AuthorizationLevel.NONE;
            wsSession.provides = null;
            wsSession.uses = null;
            wsSession.client = null;
        }
    }

    /**
     * Fails pending requests when WebSocket client is no longer available.
     *
     * @param   wsSession       WebSocket client that is no longer available
     */
    private void failPendingOutboundRequests(@Nullable WebSocketSession wsSession)
    {
        for (PendingRequest pending : pendingRequests.values())
        {
            if (wsSession != null && pending.session != wsSession) continue;
            pending.failureMessage = "WebSocket client is unavailable";
            pending.completed.countDown();
        }
    }

    /**
     * Close all websocket sessions.
     * 
     * @param   logDisconnects  log disconnects
     */
    public void closeAllSessions(boolean logDisconnects)
    {
        for (WebSocketSession session : sessions)
        {
            session.suppressDisconnectLog = (logDisconnects == false);
            try
            {
                session.socket.close();
            }
            catch (IOException ignored) {}
        }
        sessions.clear();
        synchronized (authorizationLock)
        {
            fullAccessSession = null;
            failPendingOutboundRequests(null);
        }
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
     * Builds the JSON text frame for a WebSocket client unavaialble response.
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
     * Builds the JSON text frame for a WebSocket media response.
     *
     * The optional metadata describes binary payload data sent outside this JSON object, for
     * example in the next WebSocket binary frame.
     *
     * @param   response        media response to serialize
     * @param   metadata        optional metadata for out-of-band media data
     *
     * @return  JSON text frame for the media response
     */
    @NonNull
    private String buildMediaResponseJson(@NonNull MediaResponse response, JsonElement metadata)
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
        return jsonObject.toString();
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
        for (WebSocketSession session : sessions)
        {
            if (module.equals(session.provides) && isActive(session)) return session;
        }
        return null;
    }

    /**
     * Adds the specified WebSocket sessions details to the recipient list.
     *
     * @param   recipients      list of WebSocket recipients
     * @param   wsSession       WebSocket session
     */
    private void appendRecipient(@NonNull StringBuilder recipients, WebSocketSession wsSession)
    {
        if (recipients.length() > 0) recipients.append(",");
        recipients.append("ws.").append(wsSession.sequence).append("@").append(wsSession.clientIp);
    }

    /**
     * Checks if the specified WebSocket session is active.
     *
     * @param   wsSession       WebSocket session to check
     *
     * @return  @c true if WebSocket session is active, @c false if it is not
     */
    private boolean isActive(WebSocketSession wsSession)
    {
        return wsSession != null && sessions.contains(wsSession) && !wsSession.socket.isClosed();
    }

    /**
     * Returns the common log prefix for a WebSocket session.
     *
     * @param   wsSession       WebSocket session for which to create log prefix
     *
     * @return  string specifying log prefix
     */
    @NonNull
    private String logPrefix(@NonNull WebSocketSession wsSession)
    {
        return wsSession.clientIp + " ws." + wsSession.sequence + " ";
    }

    /***********************************************************************************************
     * CLASSES / ENUMERATORS / INTERFACES
     **********************************************************************************************/

    /**
     * Specifies supported WebSocket client authorization levels.
     */
    public enum AuthorizationLevel
    {
        NONE("none"),                               ///< Unauthorized.
        READ("read"),                               ///< Read access.
        MODULE("module"),                          ///< Access to one named module.
        FULL("full");                              ///< Exclusive full command access.

        // String representation of authorization value.
        private final String value;

        /**
         * Creates enumerator value matching the specified string representation.
         *
         * The specified authorization value is copied to a member variable.
         *
         * @param   value           string representation of authorization value
         */
        AuthorizationLevel(String value) { this.value = value; }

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

        /**
         * Creates a new PendingRequest instance.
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

    /**
     * Stores a single WebSocket frame.
     */
    private static final class WebSocketFrame
    {
        final boolean fin;                      ///< If @c true, this is final frame in message.
        final int opcode;                       ///< Capture type.
        final byte[] payload;                   ///< Capture payload - text if opcode equals 1.

        /**
         * Constructs a new WebSocketFrame instance.
         *
         * Method parameters are copied to member variables.
         *
         * @param   fin             if @c true, this is final frame in message
         * @param   opcode          frame type
         * @param   payload         frame payload - text if opcode equals 1
         */
        WebSocketFrame(boolean fin, int opcode, byte[] payload)
        {
            this.fin = fin;
            this.opcode = opcode;
            this.payload = payload;
        }
    }

    /**
     * Specifies WebSocket session details.
     */
    private static final class WebSocketSession
    {
        final Socket socket;                    ///< Network socket.
        final String clientIp;                  ///< Client IP address.
        final long sequence;                    ///< Message counter.
        final OutputStream outputStream;        ///< Output stream assigned to socket.

        /** Lock object used to synchronize sending of messages. */
        final Object sendLock = new Object();

        /** Session authorization value. */
        volatile AuthorizationLevel authorizationLevel = AuthorizationLevel.NONE;

        /** Optional external module provided by this client. */
        volatile String provides;

        /** Optional module to which this client has command access. */
        volatile String uses;

        /** Client identity declared during the most recent successful authorization. */
        volatile String client;

        /** Suppresses the final disconnect log when a reset intentionally closes the socket. */
        volatile boolean suppressDisconnectLog;

        /**
         * Constructs a new WebSocketFrame instance.
         *
         * Method parameters are copied to member variables.
         *
         * @param   socket          network socket
         * @param   clientIp        client IP address
         * @param   sequence        message counter
         * @param   outputStream    output stream assigned to socket
         */
        WebSocketSession(Socket socket, String clientIp, long sequence, OutputStream outputStream)
        {
            this.socket = socket;
            this.clientIp = clientIp;
            this.sequence = sequence;
            this.outputStream = outputStream;
        }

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
}
