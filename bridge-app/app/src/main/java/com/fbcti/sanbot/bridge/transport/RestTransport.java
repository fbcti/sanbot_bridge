/**
 * @file        RestTransport.java
 * @brief       Implements RestTransport class.
 */
package com.fbcti.sanbot.bridge.transport;

import android.support.annotation.NonNull;

import com.fbcti.sanbot.bridge.BuildConfig;
import com.fbcti.sanbot.bridge.util.JsonUtils;
import com.fbcti.sanbot.bridge.util.StringUtils;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Handles REST traffic .
 *
 * The handleMessage() method handle an incoming REST request. The request can be a a request to
 * return OpenAPI data for the interface, a regular bridge request (@e info, @e query or @e command)
 * that returns a JsonResponse instance, a short-lived media requests that returns a MediaResponse
 * instance, or a stream media request that does not return any data but opens a video or audio
 * stream. The handleMessage() method converts the request into a protocol-neutral @c BridgeRequest,
 * and delegates routing to the implementation of the BridgeTransport.AudioManagerHost interface.
 *
 * @version     1.1.001
 * @date        10 Dec 2026
 * @author      Ferry Blaazer
 * @copyright   2026 FBCTI
 * @since       1.0.001
 * - code refactor (1.1.001)
 * - direct @e /openapi endpoint for returning OpenAPI document added (1.0.007)
 */
public final class RestTransport extends BridgeTransport
{
    //region *** CONSTRUCTORS ***

    /**
     * Creates a new RestTransport instance.
     *
     * The base class constructor is called to copy the callback host to a member variable.
     *
     * @param   host            callback host to which to publish bridge transport events
     */
    public RestTransport(BridgeTransport.Host host)
    {
        super(host);
    }

    //endregion

    //region *** PUBLIC METHODS ***

    /**
     * Handles a HTTP request on the REST interface.
     *
     * The transport handles a few HTTP-specific cases before dispatching a normal bridge request:
     * empty requests return a bad-request response, CORS preflight requests return HTTP 204,
     * unauthorized protected requests return HTTP 401. All other valid endpoints are dispatched
     * to the bridge service.
     *
     * All requests except public @e info @e GET requests require an API authorization key to be
     * specified as either an @e api_key query parameter or as an @e x-api-key request header. The
     * @e info:bridge:config request is protected because its response contains sensitive settings.
     *
     * @param   http            HTTP request to handle
     * @param   socket          network socket on which request is received
     * @param   output          output stream assigned to write response data to
     */
    public void handleRequest(HttpRequest http, Socket socket, OutputStream output)
    {
        RestPath restPath;
        String logPrefix = clientIp(socket) + " ";
        BridgeRequest bridgeRequest = null;

        try
        {
            // Handle an unreadable or empty request.
            if (http == null)
            {
                handleEmptyRequest(output, logPrefix);
                return;
            }

            // Handle CORS preflight requests without entering bridge routing.
            if ("OPTIONS".equals(http.method))
            {
                handlePreflightRequest(output, http, logPrefix);
                return;
            }

            // Handle request for OpenAPI data.
            if (("GET".equals(http.method)) && ("/openapi".equals(normalizePath(http.path))))
            {
                handleOpenApiRequest(output, http, logPrefix);
                return;
            }

            // Parse the request path into version, type, module, and action fields.
            restPath = parsePath(http);

            // Handle unsupported API version.
            if ("v1".equals(restPath.version) == false)
            {
                handleInvalidRequest(output, http, restPath, logPrefix);
                return;
            }

            // Handle invalid path request.
            if ((restPath.type == null) || (restPath.module == null) || (restPath.action == null))
            {
                handleInvalidRequest(output, http, restPath, logPrefix);
                return;
            }

            // Validate the API key unless this is a public information request.
            String apiKey = http.queryParams.get("api_key");
            if (apiKey == null) apiKey = http.httpHeaders.get("x-api-key");
            boolean publicInfoRequest = ("GET".equals(http.method))
                && (BridgeProtocol.TYPE_INFO.equals(restPath.type))
                && ((BridgeProtocol.MODULE_BRIDGE.equals(restPath.module) == false)
                    || (BridgeProtocol.ACTION_CONFIG.equals(restPath.action) == false));
            if (publicInfoRequest == false)
            {
                if (host.isApiKeyValid(apiKey) == false)
                {
                    handleUnauthorizedRequest(output, http, restPath, logPrefix);
                    return;
                }
            }

            // Create bridge request and dispatch to bridge service.
            if (BridgeProtocol.TYPE_STREAM.equals(restPath.type))
            {
                bridgeRequest = BridgeRequest.create(BridgeRequest.Protocol.REST, http.id, restPath.type, restPath.module, restPath.action, parseMediaPayload(http));
                handleStreamRequest(output, socket, http, bridgeRequest, logPrefix);
            }
            else
            {
                bridgeRequest = BridgeRequest.create(BridgeRequest.Protocol.REST, http.id, restPath.type, restPath.module, restPath.action, parseJsonPayload(http));
                if (BridgeProtocol.TYPE_MEDIA.equals(restPath.type)) handleMediaRequest(output, http, bridgeRequest, logPrefix);
                else handleBridgeRequest(output, http, bridgeRequest, logPrefix);
            }
        }
        catch (IOException e)
        {
            handleInternalError(output, bridgeRequest, e, logPrefix);
        }
    }

    //endregion

    //region *** PRIVATE METHODS ***

    /**
     * Handles a request containing no request data or malformed request data.
     *
     * A JsonResponse instance specifying the error is created and writeResponse() is called to
     * write the response to the output stream.
     *
     * @param   output          output stream to write response data to
     * @param   logPrefix       prefix for transport log messages
     *
     * @throws  IOException     thrown if bridge response data could not be written
     */
    private void handleEmptyRequest(OutputStream output, String logPrefix) throws IOException
    {
        host.appendTrafficLog(logPrefix + "IN  <no data>");
        JsonResponse response = JsonResponse.badRequest(null, "could not read request data");
        writeResponse(output, response.code, response.toString());
        host.appendTrafficLog(logPrefix + "OUT " + response.code);
    }

    /**
     * Handles a CORS preflight request
     *
     * WriteOptionsResponse() is called to write the response to the output stream.
     *
     * @param   output          output stream to write response data to
     * @param   http            HTTP request data
     * @param   logPrefix       prefix for transport log messages
     *
     * @throws  IOException     thrown if bridge response data could not be written
     */
    private void handlePreflightRequest(OutputStream output, @NonNull HttpRequest http, String logPrefix) throws IOException
    {
        host.appendTrafficLog(logPrefix + "IN " + http.method);
        writeOptionsResponse(output);
        host.appendTrafficLog(logPrefix + "OUT " + http.method + " " + http.path + " HTTP/1.1 " + HttpStatus.NO_CONTENT.toString());
    }

    /**
     * Handles a request with an invalid API path.
     *
     * A JsonResponse instance specifying the error is created and writeResponse() is called to
     * write the response to the output stream.
     *
     * @param   output          output stream to write response data to
     * @param   http            HTTP request data
     * @param   path            HTTP request path data
     * @param   logPrefix       prefix for transport log messages
     *
     * @throws  IOException     thrown if bridge response data could not be written
     */
    private void handleInvalidRequest(OutputStream output, HttpRequest http, RestPath path, String logPrefix) throws IOException
    {
        host.appendTrafficLog(logPrefix + "IN  " + summarizeRequest(http));
        JsonResponse response = JsonResponse.create(http.id,
            (path != null) ? path.type : null,
            (path != null) ? path.module : null,
            (path != null) ? path.action : null, JsonResponse.CODE_NOT_FOUND, "unsupported API version");
        writeResponse(output, response.code, response.toString());
        host.appendTrafficLog(logPrefix + "OUT " + response.code);
    }

    /**
     * Handles a request that failed REST authorization.
     *
     * A JsonResponse instance specifying the error is created and writeResponse() is called to
     * write the response to the output stream.
     *
     * @param   output          output stream to write response data to
     * @param   request         HTTP request data
     * @param   path            HTTP request path data
     * @param   logPrefix       prefix for transport log messages
     *
     * @throws  IOException     thrown if bridge response data could not be written
     */
    private void handleUnauthorizedRequest(OutputStream output, HttpRequest request, @NonNull RestPath path, String logPrefix) throws IOException
    {
        host.appendTrafficLog(logPrefix + "IN  " + summarizeRequest(request));
        JsonResponse response = JsonResponse.create(request.id,
            path.type, path.module, path.action, BridgeResponse.CODE_UNAUTHORIZED, "Missing or invalid X-API-Key header", null);
        writeResponse(output, response.code, response.toString());
        host.appendTrafficLog(logPrefix + "OUT " + summarizeResponse(request, response));
    }

    /**
     * Handles a stream media request.
     *
     * A stream event is published to the listener implemented by the bridge service to handle the
     * event.
     *
     * @param   output          output stream to write response data to
     * @param   socket          network socket
     * @param   http            HTTP request data
     * @param   request         bridge request to route
     * @param   logPrefix       prefix for transport log messages
     */
    private void handleStreamRequest(OutputStream output, Socket socket, HttpRequest http, BridgeRequest request, String logPrefix) throws IOException
    {
        host.appendTrafficLog(logPrefix + "IN  " + summarizeRequestNoPayload(http));
        host.streamRequest(output, socket, request);
        host.appendTrafficLog(logPrefix + "OUT " + http.method + " " + http.path + " stream");
    }

    /**
     * Handles a short-lived media request.
     *
     * Media request handling is delegated to the host. If sucessfull, the MediaResponse is sent.
     * Errors are converted to the bridge JSON error envelope before being sent with the HTTP status
     * code provided by the media response.
     *
     * @param   output          output stream assigned to write response data to
     * @param   http            HTTP request data
     * @param   request         bridge request data
     * @param   logPrefix       prefix for transport log messages
     *
     * @throws  IOException     thrown if media response data could not be written
     */
    private void handleMediaRequest(OutputStream output, HttpRequest http, BridgeRequest request, String logPrefix) throws IOException
    {
        try
        {
            host.appendTrafficLog(logPrefix + "IN  " + summarizeRequest(http));
            MediaResponse mediaResponse = host.mediaRequest(request);

            // If no media response was received create an error response.
            if (mediaResponse == null)
                mediaResponse = MediaResponse.create(request, HttpStatus.INTERNAL_SERVER_ERROR.code, "empty media response");

            // If media response is ok write data.
            if ((mediaResponse.ok()))
            {
                String contentType = (mediaResponse.mimetype != null) ? mediaResponse.mimetype : "application/octet-stream";
                writeBinaryResponse(output, mediaResponse.code, contentType, mediaResponse.bytes, mediaResponse.metadata);
                return;
            }

            // Write error response
            JsonResponse jsonResponse = JsonResponse.create(request, mediaResponse.code, mediaResponse.message);
            writeBinaryResponse(output, mediaResponse.code, "application/json; charset=utf-8", jsonResponse.toString().getBytes(StandardCharsets.UTF_8), null);
            host.appendTrafficLog(logPrefix + "OUT " + summarizeMediaResponse(http, mediaResponse));
        }
        catch (IOException ignored) {}
    }

    /**
     * Handles a request for OpenAPI data.
     *
     * The OpenAPI data is created by the OpenApiBuilder class, and the data is written as a JSON
     * document without the bridge response envelope.
     *
     * @param   output          output stream assigned to write response data to
     * @param   http            HTTP request data
     * @param   logPrefix       prefix for transport log messages
     */
    private void handleOpenApiRequest(OutputStream output, HttpRequest http, String logPrefix) throws IOException
    {
        host.appendTrafficLog(logPrefix + "IN  " + summarizeRequest(http));
        String requestHost = http.httpHeaders.get("host");
        if (StringUtils.isBlank(requestHost)) requestHost = "localhost";
        JsonObject document = OpenApiBuilder.build(requestHost, BuildConfig.VERSION_NAME);
        writeResponse(output, HttpStatus.OK.code, document.toString());
        host.appendTrafficLog(logPrefix + "OUT " + http.method + " " + http.path + " " + HttpStatus.OK.toString());
    }

    /**
     * Handles a routed REST bridge request.
     *
     * Bridge request handling is delegated to the host, and the response is written to the output
     * stream.
     *
     * @param   output          output stream assigned to write response data to
     * @param   http            HTTP request data
     * @param   request         bridge request data
     * @param   logPrefix       prefix for transport log messages
     */
    private void handleBridgeRequest(OutputStream output, HttpRequest http, BridgeRequest request, String logPrefix) throws IOException
    {
        host.appendTrafficLog(logPrefix + "IN  " + summarizeRequest(http));
        JsonResponse response = host.bridgeRequest(request);
        writeResponse(output, response.code, response.toString());
        host.appendTrafficLog(logPrefix + "OUT " + summarizeResponse(http, response));
    }

    /**
     * Sends a structured internal error response for a failed REST request when possible.
     *
     * @param   output          output stream assigned to write response data to
     * @param   request         bridge request data, or @c null if request data is not available
     * @param   exception       exception that caused the failure
     * @param   logPrefix       prefix for transport log messages
     */
    private void handleInternalError(OutputStream output, BridgeRequest request, Exception exception, String logPrefix)
    {
        try
        {
            if (output == null) host.appendTrafficLog(logPrefix + "OUT Internal server error " + exception.getClass().getSimpleName());
            else
            {
                JsonResponse response = JsonResponse.create(request, JsonResponse.CODE_INTERNAL_SERVER_ERROR, exception.getClass().getSimpleName());
                writeResponse(output, response.code, response.toString());
            }
        }
        catch (IOException ignored)
        {
        }
        host.appendTrafficLog(logPrefix + "OUT IO error " + exception.getClass().getSimpleName());
    }

    /**
     * Writes a response to the output stream.
     *
     * @param   output          output stream assigned to write response data to
     * @param   code            HTTP status code
     * @param   response        JSON string representing response to write
     */
    private void writeResponse(OutputStream output, int code, @NonNull String response) throws IOException
    {
        BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(output, StandardCharsets.UTF_8));
        writer.write("HTTP/1.1 " + code + " " + HttpStatus.toText(code) + "\r\n");
        for (String s : getCorsHeaders()) writer.write(s + "\r\n");
        writer.write("Content-Type: application/json; charset=utf-8\r\n");
        writer.write("Content-Length: " + response.getBytes(StandardCharsets.UTF_8).length + "\r\n");
        writer.write("Connection: close\r\n");
        writer.write("\r\n");
        writer.write(response);
        writer.flush();
    }

    /**
     * Writes the response to a CORS preflight request to the output stream.
     *
     * The response is an empty HTTP 204 message with the CORS headers used by the browser-based
     * clients.
     *
     * @param   output          output stream assigned to write response data to
     *
     * @throws  IOException     thrown if data could not be written
     */
    private void writeOptionsResponse(OutputStream output) throws IOException
    {
        BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(output, StandardCharsets.UTF_8));
        writer.write("HTTP/1.1 " + HttpStatus.NO_CONTENT.toString() + "\r\n");
        for (String s : getCorsHeaders()) writer.write(s + "\r\n");
        writer.write("Content-Length: 0\r\n");
        writer.write("Connection: close\r\n");
        writer.write("\r\n");
        writer.flush();
    }

    /**
     * Writes a raw HTTP response body to the output stream.
     *
     * @param   output          output stream assigned to socket
     * @param   code            HTTP status code
     * @param   mime            response MIME type
     * @param   body            response body
     * @param   xHeaders        optional X-headers to add to response
     *
     * @throws  IOException     thrown if data could not be written
     */
    private void writeBinaryResponse(OutputStream output, int code, String mime, byte[] body, Map<String, Object> xHeaders) throws IOException
    {
        byte[] responseBody = (body != null) ? body : new byte[0];
        StringBuilder headers = new StringBuilder();
        headers.append("HTTP/1.1 ").append(code).append(' ').append(HttpStatus.toText(code)).append("\r\n");
        headers.append("Content-Type: ").append(mime).append("\r\n");
        headers.append("Content-Length: ").append(responseBody.length).append("\r\n");
        for (String corsHeader : getCorsHeaders()) headers.append(corsHeader).append("\r\n");
        if (xHeaders != null)
        {
            for (Map.Entry<String, Object> xHeader : xHeaders.entrySet())
            {
                Object key = xHeader.getKey();
                if (key != null) headers.append(String.format("X-%s: ", key)).append(xHeader.getValue().toString()).append("\r\n");
            }
        }
        headers.append("Connection: close\r\n\r\n");
        output.write(headers.toString().getBytes(StandardCharsets.UTF_8));
        output.write(responseBody);
        output.flush();
    }

    /**
     * Creates an instance of the RestPath class from the path in the HTTTP request.
     *
     * Regular REST endpoints use @c /{version}/{type}/{module}/{action}. The public helper path
     * @c /status is accepted as an alias for its bridge info request before the generic path parser
     * runs. The standalone @c /openapi endpoint is handled before this parser is called.
     *
     * @param   http            HTTP request from which to create path object
     *
     * @return  instance of RestPath containing REST path data
     */
    @NonNull
    private RestPath parsePath(@NonNull HttpRequest http)
    {
        String path = normalizePath(http.path);

        // Treat /status as an alias for info:bridge:status.
        if (("GET".equals(http.method)) && ("/status".equals(path)))
            return new RestPath(path, "v1", BridgeProtocol.TYPE_INFO, BridgeProtocol.MODULE_BRIDGE, BridgeProtocol.ACTION_STATUS);

        String[] parts = path.split("/");
        if (parts.length == 4)
            return new RestPath(path, null, parts[1], parts[2], parts[3]);
        if (parts.length == 5)
            return new RestPath(path, parts[1], parts[2], parts[3], parts[4]);

        return new RestPath(path, null, null, null, null);
    }

    /**
     * Parses the REST request payload.
     *
     * GET requests use query parameters as payload because REST GET requests should not depend on a
     * request body. Other REST callers normally send only the payload object in the HTTP body. For
     * compatibility with older clients, a wrapper object with a @c data field is still unwrapped.
     * Request identifiers are intentionally not read from the REST body.
     *
     * @param   http            HTTP request
     *
     * @return  payload data as JSON element
     */
    private JsonElement parseJsonPayload(HttpRequest http)
    {
        if ((http != null) && ("GET".equals(http.method)))
        {
            JsonObject payload = new JsonObject();
            if (http.queryParams == null) return payload;

            for (Map.Entry<String, String> entry : http.queryParams.entrySet())
            {
                payload.add(entry.getKey(), parseQueryParamValue(entry.getValue()));
            }
            return payload;
        }

        if ((http == null) || StringUtils.isBlank(http.body)) return new JsonObject();

        try
        {
            JsonElement json = JsonUtils.parseJsonElement(http.body, new JsonObject());
            if ((json != null) && (json.isJsonObject()))
            {
                JsonObject raw = json.getAsJsonObject();
                JsonElement data = JsonUtils.getElement(raw, BridgeProtocol.FIELD_DATA);
                if (data != null)
                {
                    return data;
                }
            }
            return json;
        }
        catch (IllegalStateException ignored)
        {
        }
        return new JsonObject();
    }

    /**
     * Parses the media request payload from REST query parameters.
     *
     * REST media endpoints use query parameters, while WebSocket media requests use a JSON payload.
     * Copying the query parameters into a JSON object lets the host share the same media request
     * logic for both transports.
     *
     * @param   http            HTTP media request
     *
     * @return  JSON payload containing query parameters
     */
    @NonNull
    private JsonObject parseMediaPayload(HttpRequest http)
    {
        JsonObject payload = new JsonObject();
        if ((http == null) || (http.queryParams == null)) return payload;

        for (Map.Entry<String, String> entry : http.queryParams.entrySet())
        {
            payload.add(entry.getKey(), parseQueryParamValue(entry.getValue()));
        }
        return payload;
    }
    /**
     * Converts one REST query-parameter value to a JSON value.
     *
     * Comma-separated values are normalized to JSON arrays. Individual scalar items are parsed as
     * JSON literals when possible so `true` becomes a boolean and `5` becomes a number.
     *
     * @param   value           query-parameter value
     *
     * @return  JSON value representing the query-parameter value
     */
    @NonNull
    private JsonElement parseQueryParamValue(String value)
    {
        String text = StringUtils.trim(value);
        if (text == null) return new JsonPrimitive("");

        if (text.contains(","))
        {
            JsonArray array = new JsonArray();
            for (String part : text.split(","))
            {
                String item = part.trim();
                if (item.isEmpty()) continue;
                JsonElement parsedItem = JsonUtils.parseJsonElement(item, null);
                array.add((parsedItem != null) ? parsedItem : new JsonPrimitive(item));
            }
            return array;
        }

        JsonElement parsed = JsonUtils.parseJsonElement(text, null);
        return (parsed != null) ? parsed : new JsonPrimitive(text);
    }

    /**
     * Returns the CORS headers used by the REST and browser explorer clients.
     *
     * @return  Java @c List instance containing CORS headers
     */
    @NonNull
    private List<String> getCorsHeaders()
    {
        List<String> headers = new ArrayList<>();
        headers.add("Access-Control-Allow-Origin: *");
        headers.add("Access-Control-Allow-Headers: Content-Type, X-API-Key, X-Request-Id");
        headers.add("Access-Control-Allow-Private-Network: true");
        headers.add("Access-Control-Allow-Methods: GET, POST, OPTIONS");
        return headers;
    }

    /**
     * Summarizes a HTTP request with a payload for logging purposes.
     *
     * The HTTP request is summarized as:
     * @verbatim
     *      {method} {path} {payload}
     * @endverbatim
     * The @c normalizePayload() method is called to clean up the payload string and limit its
     * length.
     *
     * @param   http        HTTP request object
     *
     * @return  string containing summarized HTTP request
     */
    @NonNull
    private String summarizeRequest(@NonNull HttpRequest http)
    {
        StringBuilder summary = new StringBuilder();
        summary.append(http.method).append(" ").append(http.path);

        if (StringUtils.isBlank(http.body) == false)
            summary.append(" ").append(http.body);

        return summary.toString();
    }

    /**
     * Summarizes a HTTP request without a payload for logging purposes.
     *
     * The HTTP request is summarized as:
     * @verbatim
     *      {method} {path}
     * @endverbatim
     *
     * @param   http        HTTP request object
     *
     * @return  string containing summarized HTTP request
     */
    @NonNull
    private String summarizeRequestNoPayload(@NonNull HttpRequest http)
    {
        StringBuilder summary = new StringBuilder();
        summary.append(http.method).append(" ").append(http.path);

        return summary.toString();
    }

    /**
     * Summarizes a bridge response for logging purposes.
     *
     * The bridge response is summarized as:
     * @verbatim
     *      {method} {path} {statuscode} {payload}
     * @endverbatim
     * The @c normalizePayload() method is called to clean up the payload string and limit its
     * length.
     *
     * @param   http            HTTP request object
     * @param   response        bridge response object
     *
     * @return  string containing summarized bridge response
     */
    @NonNull
    private String summarizeResponse(@NonNull HttpRequest http, @NonNull JsonResponse response)
    {
        StringBuilder summary = new StringBuilder();
        summary.append(http.method).append(" ").append(http.path).append(" ");
        summary.append(response.code).append(" ").append(HttpStatus.toText(response.code));
        summary.append(" ").append(response.toSummary());
        return summary.toString();
    }

    /**
     * Summarizes a media response for logging purposes.
     *
     * @param   http            HTTP request object
     * @param   response        media response object
     *
     * @return  string containing summarized media response
     */
    @NonNull
    private String summarizeMediaResponse(@NonNull HttpRequest http, MediaResponse response)
    {
        StringBuilder summary = new StringBuilder();
        summary.append(http.method).append(" ").append(http.path).append(" media ");
        if (response == null) summary.append("500 empty media response");
        else if (response.ok()) summary.append(response.code).append(" ").append(response.bytes.length).append(" bytes");
        else summary.append(response.code).append(" ").append(response.message);
        return summary.toString();
    }

    /**
     * Normalizes the REST request path.
     *
     * Leading and trailing whitespace is removed, query parameters are stripped, a leading slash is
     * inserted when missing, and a trailing slash is removed for non-root paths.
     *
     * @param   path            path to normalize
     *
     * @return  normalized path
     */
    @NonNull
    private String normalizePath(String path)
    {
        if (path == null) return "";

        // Remove leading and trailing white space.
        String normalized = path.trim();

        // Remove query parameters.
        int queryIndex = normalized.indexOf('?');
        if (queryIndex >= 0) normalized = normalized.substring(0, queryIndex);

        // Insert slash if path does not start with one.
        if (normalized.startsWith("/") == false) normalized = "/" + normalized;

        // Remove the trailing slash from non-root paths.
        if ((normalized.endsWith("/")) && (normalized.length() > 1)) normalized = normalized.substring(0, normalized.length() - 1);

        return normalized.toLowerCase(Locale.US);
    }

    //endregion

    //region *** CLASS RestPath ***

    /**
     * Represents an inmutable REST endpoint path
     */
    private static final class RestPath
    {
        /* Normalized REST API path. */
        final String path;

        /** REST API version. */
        final String version;

        /** Request type extracted from path. */
        final String type;

        /** Request module extracted from path. */
        final String module;

        /** Request action extracted from path. */
        final String action;

        /*******************************************************************************************
         * CONSTRUCTORS
         ******************************************************************************************/

        /**
         * Creates a new RestPath instance.
         *
         * Constructor arguments are copied to member variables.
         *
         * @param   path        normalized REST API path
         * @param   version     REST API version
         * @param   type        request type extracted from path
         * @param   module      request module extracted from path
         * @param   action      request action extracted from path
         */
        RestPath(String path, String version, String type, String module, String action)
        {
            this.path = path;
            this.version = version;
            this.type = type;
            this.module = module;
            this.action = action;
        }
    }
}
