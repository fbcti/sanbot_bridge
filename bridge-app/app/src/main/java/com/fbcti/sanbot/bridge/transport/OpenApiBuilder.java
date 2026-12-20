/**
 * @file        OpenApiBuilder.java
 * @brief       Implements OpenApiBuilder class.
 */
package com.fbcti.sanbot.bridge.transport;

import android.support.annotation.NonNull;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * Builds a Swagger/OpenAPI 2.0 document for REST client import.
 *
 * @version     1.1.001
 * @date        10 Dec 2026
 * @author      Ferry Blaazer
 * @copyright   2026 FBCTI
 * @since       1.0.007
 * @changelog
 * - added @e command:audio:mute command to mute/unmute audio channels (1.1.001)
 * - code refactor (1.1.001)
 */
final class OpenApiBuilder
{
    /** Endpoints for @e info requests */
    private static final Endpoint[] INFO_ENDPOINTS = {
        new Endpoint("bridge", "status", "{\"unit\":\"motion\"}"),
        new Endpoint("bridge", "config"),
        new Endpoint("sensor", "orientation"),
        new Endpoint("sensor", "infrared"),
        new Endpoint("camera", "features", "{\"camera\":\"sanbot\"}"),
        new Endpoint("audio", "volume", "{\"channels\":\"music\"}"),
        new Endpoint("speech", "features"),
        new Endpoint("speech", "status"),
        new Endpoint("battery", "status"),
        new Endpoint("external", "modules")
    };

    /** Endpoints for @e query requests */
    private static final Endpoint[] QUERY_ENDPOINTS = {
        new Endpoint("led", "whitelight", "{\"refid\":\"whitelight-1\"}")
    };

    /** Endpoints for @e command requests */
    private static final Endpoint[] COMMAND_ENDPOINTS = {
        new Endpoint("robot", "move", "{\"direction\":\"forward\",\"duration\":5,\"speed\":2}", true),
        new Endpoint("robot", "walk", "{\"distance\":10,\"speed\":2}", true),
        new Endpoint("robot", "turn", "{\"angle\":15,\"speed\":2}", true),
        new Endpoint("robot", "modular", "{\"mode\":\"wander\",\"action\":\"stop\"}", true),
        new Endpoint("robot", "stop", "{}"),
        new Endpoint("robot", "reset", "{}"),
        new Endpoint("robot", "test", "{\"func\":\"queryBatteryStatus\"}", true),
        new Endpoint("head", "move", "{\"direction\":\"horizontal\",\"angle\":15}", true),
        new Endpoint("head", "turn", "{\"mode\":\"absolute\",\"angle\":15}", true),
        new Endpoint("head", "nod", "{\"mode\":\"relative\",\"angle\":5}", true),
        new Endpoint("head", "location", "{\"hangle\":15,\"vangle\":0,\"lock\":\"none\"}", true),
        new Endpoint("head", "stop", "{}"),
        new Endpoint("head", "reset", "{}"),
        new Endpoint("head", "center", "{}"),
        new Endpoint("head", "whitelight", "{\"on\":true,\"brightness\":2}"),
        new Endpoint("head", "led", "{\"side\":\"left\",\"color\":\"blue\"}", true),
        new Endpoint("arms", "move", "{\"side\":\"right\",\"direction\":\"up\",\"angle\":15,\"speed\":2}", true),
        new Endpoint("arms", "stop", "{\"side\":\"both\"}"),
        new Endpoint("arms", "reset", "{\"side\":\"both\",\"speed\":2}"),
        new Endpoint("arms", "led", "{\"side\":\"right\",\"color\":\"green\"}", true),
        new Endpoint("led", "set", "{\"part\":\"left_head\",\"color\":\"blue\"}", true),
        new Endpoint("face", "emotion", "{\"emotion\":\"smile\",\"duration\":5}"),
        new Endpoint("sensor", "config", "{\"touch\":true,\"orientation\":{\"enable\":true}}"),
        new Endpoint("camera", "config", "{\"camera\":\"sanbot\",\"active\":true}"),
        new Endpoint("camera", "reset", "{\"camera\":\"sanbot\"}"),
        new Endpoint("camera", "snapshot", "{\"camera\":\"sanbot\"}"),
        new Endpoint("camera", "picture", "{\"camera\":\"sanbot\"}"),
        new Endpoint("camera", "face", "{\"index\":0}"),
        new Endpoint("audio", "volume", "{\"music\":50,\"tts\":75}", true),
        new Endpoint("audio", "mute", "{\"music\":true,\"tts\":false}", true),
        new Endpoint("audio", "mode", "{\"mode\":\"in\"}", true),
        new Endpoint("audio", "play", "{\"channel\":\"music\",\"filename\":\"example.wav\",\"queue\":true}", true),
        new Endpoint("audio", "record", "{\"duration\":5,\"save\":\"example.wav\"}"),
        new Endpoint("audio", "stop", "{}"),
        new Endpoint("audio", "list", "{}"),
        new Endpoint("audio", "remove", "{\"filename\":\"example.wav\"}", true),
        new Endpoint("video", "record", "{\"duration\":5,\"filename\":\"example.rec\"}"),
        new Endpoint("video", "stop", "{}"),
        new Endpoint("video", "list", "{}"),
        new Endpoint("video", "remove", "{\"filename\":\"example.rec\"}", true),
        new Endpoint("screen", "image", "{\"filename\":\"welcome.png\"}"),
        new Endpoint("speech", "config", "{\"reload\":true}"),
        new Endpoint("speech", "say", "{\"text\":\"Hello from Sanbot!\"}", true),
        new Endpoint("speech", "stop", "{}"),
        new Endpoint("speech", "listen", "{\"language\":\"en\"}"),
        new Endpoint("speech", "sleep", "{}"),
        new Endpoint("battery", "config", "{\"mode\":\"auto\",\"level\":20}", true),
        new Endpoint("battery", "charge", "{\"cancel\":true}"),
        new Endpoint("external", "start", "{\"module\":\"flowrunner\"}", true),
        new Endpoint("external", "stop", "{\"module\":\"flowrunner\"}", true)
    };

    /** Endpoints for @e media requests */
    private static final Endpoint[] MEDIA_ENDPOINTS = {
        new Endpoint("camera", "snapshot", "{\"camera\":\"sanbot\"}"),
        new Endpoint("camera", "picture", "{\"camera\":\"sanbot\"}"),
        new Endpoint("camera", "face", "{\"index\":0}"),
        new Endpoint("audio", "get", "{\"filename\":\"example.wav\"}"),
        new Endpoint("video", "get", "{\"filename\":\"example.rec\"}")
    };

    //region *** CONSTRUCTORS ***

    /**
     * Private constructor preventing utility class instantiation.
     */
    private OpenApiBuilder() {}

    //endregion

    //region *** PACKAGE-PRIVATE METHODS ***

    /**
     * Builds the complete Swagger/OpenAPI 2.0 document.
     *
     * @param   host            REST interface host
     * @param   version         bridge application version
     *
     * @return  @c JsonObject instance containing complete Swagger/OpenAPI 2.0 document
     */
    @NonNull
    static JsonObject build(String host, String version)
    {
        OpenApiBuilder builder = new OpenApiBuilder();

        JsonObject document = new JsonObject();
        document.addProperty("swagger", "2.0");

        // Add generic info.
        JsonObject info = new JsonObject();
        info.addProperty("title", "Sanbot Bridge REST API");
        info.addProperty("description", "REST interface for querying and controlling a Sanbot robot.");
        info.addProperty("version", version);
        document.add("info", info);

        // Add connection details.
        document.addProperty("host", host);
        document.addProperty("basePath", "/");
        JsonArray schemes = new JsonArray();
        schemes.add("http");
        document.add("schemes", schemes);
        JsonArray consumes = new JsonArray();
        consumes.add("application/json");
        document.add("consumes", consumes);
        JsonArray produces = new JsonArray();
        produces.add("application/json");
        document.add("produces", produces);

        JsonObject paths = new JsonObject();

        // Add special 'openapi' OpenAPI path.
        JsonObject importOperation = builder.operation(new Endpoint("bridge", "openapi"), "info", true, ResponseType.OPENAPI);
        importOperation.addProperty("operationId", "get_openapi_document");
        importOperation.addProperty("summary", "Download the OpenAPI document");
        paths.add("/openapi", builder.pathItem("get", importOperation));

        // Add regular OpenAPI paths.
        builder.addEndpoints(paths, "info", "get", INFO_ENDPOINTS, ResponseType.JSON);
        builder.addEndpoints(paths, "query", "post", QUERY_ENDPOINTS, ResponseType.JSON);
        builder.addEndpoints(paths, "command", "post", COMMAND_ENDPOINTS, ResponseType.JSON);
        builder.addEndpoints(paths, "media", "get", MEDIA_ENDPOINTS, ResponseType.BINARY);
        paths.add("/v1/stream/camera/video", builder.pathItem("get",
            builder.operation(new Endpoint("camera", "video"), "stream", false, ResponseType.STREAM)));
        document.add("paths", paths);

        // Add OpenAPI definitions.
        document.add("securityDefinitions", builder.securityDefinitions());
        JsonObject definitions = new JsonObject();
        definitions.add("BridgeResponse", builder.bridgeResponseSchema());
        document.add("definitions", definitions);

        return document;
    }

    //endregion

    //region  *** PRIVATE METHODS ***

    /**
     * Adds versioned REST endpoints of the specified type to the OpenAPI paths object.
     *
     * Information endpoints are public, except for the bridge configuration endpoint, which
     * requires an API key. Query, command, and media endpoints also require an API key.
     *
     * @param   paths           JSON object to which to add endpoints
     * @param   type            endpoint type (@e info, @e query, @e command or @e media)
     * @param   method          lowercase HTTP method, such as @c get or @c post
     * @param   endpoints       endpoint definitions to add
     * @param   output          response format
     */
    private void addEndpoints(JsonObject paths, String type, String method, @NonNull Endpoint[] endpoints, ResponseType output)
    {
        for (Endpoint endpoint : endpoints)
        {
            boolean publicEndpoint = (("info".equals(type))
                && (("bridge".equals(endpoint.module)) && ("config".equals(endpoint.action))) == false);
            String path = "/v1/" + type + "/" + endpoint.module + "/" + endpoint.action;
            paths.add(path, pathItem(method, operation(endpoint, type, publicEndpoint, output)));
        }
    }

    /**
     * Creates an OpenAPI path item containing one operation.
     *
     * @param   method          lowercase HTTP method used as the operation key
     * @param   operation       operation definition for the path
     *
     * @return  path item as a @c JsonObject
     */
    @NonNull
    private JsonObject pathItem(String method, JsonObject operation)
    {
        JsonObject pathItem = new JsonObject();
        pathItem.add(method, operation);
        return pathItem;
    }

    /**
     * Builds the OpenAPI operation for a REST endpoint.
     *
     * The operation describes the API key requirement, request parameters, response schemas, and
     * endpoint-specific media types.
     *
     * @param   endpoint        endpoint definition
     * @param   type            bridge request type used in the operation ID and summary
     * @param   publicEndpoint  @c true if the endpoint can be called without an API key
     * @param   responseType    format of the successful response
     *
     * @return  operation definition as a @c JsonObject
     */
    @NonNull
    private JsonObject operation(@NonNull Endpoint endpoint, String type, boolean publicEndpoint, ResponseType responseType)
    {
        String module = endpoint.module;
        String action = endpoint.action;
        JsonObject operation = new JsonObject();
        JsonArray tags = new JsonArray();
        tags.add(module);
        operation.add("tags", tags);
        operation.addProperty("operationId", type + "_" + module + "_" + action);
        operation.addProperty("summary", summary(type, module, action));
        boolean audioCommand = (("command".equals(type)) && ("audio".equals(module)));
        boolean setsVolume = ((audioCommand) && ("volume".equals(action)));
        boolean setsMute = ((audioCommand) && ("mute".equals(action)));
        if (setsVolume) operation.addProperty("description", "Set the volume for music, tts, system, alarm, or notification. Use channel names as JSON keys with integers from 0 to 100.");
        if (setsMute) operation.addProperty("description", "Mute or unmute music, tts, system, alarm, or notification. Use channel names as JSON keys with true to mute and false to unmute.");
        if (audioCommand && "mode".equals(action)) operation.addProperty("description", "Set Bridge audio mode to none, in, out, or inout. Input controls live microphone delivery. Output controls speaker playback and text-to-speech.");
        if (audioCommand && "play".equals(action)) operation.addProperty("description", "Play a local audio file or URL. Set queue to true to append it. The default (false) replaces current and pending media.");

        if (publicEndpoint == false)
        {
            JsonArray security = new JsonArray();
            JsonObject apiKey = new JsonObject();
            apiKey.add("ApiKeyAuth", new JsonArray());
            security.add(apiKey);
            operation.add("security", security);
        }
        else operation.add("security", new JsonArray());

        JsonObject payloadExample = (endpoint.payloadExample != null)
            ? new JsonParser().parse(endpoint.payloadExample).getAsJsonObject() : null;
        JsonArray parameters = new JsonArray();
        parameters.add(headerParameter("X-Request-Id", "Optional request correlation identifier"));
        if ((responseType == ResponseType.BINARY) || (responseType == ResponseType.STREAM))
            addMediaParameters(parameters, payloadExample);
        if (("info".equals(type)) && (payloadExample != null)) addInfoParameters(parameters, payloadExample);
        if (("command".equals(type)) || ("query".equals(type))) parameters.add(bodyParameter(endpoint.bodyRequired, payloadExample));
        operation.add("parameters", parameters);

        if (responseType == ResponseType.BINARY)
            operation.add("produces", stringArray("application/octet-stream", "image/jpeg", "audio/wav", "video/mp4"));
        else if (responseType == ResponseType.STREAM)
            operation.add("produces", stringArray("multipart/x-mixed-replace"));

        JsonObject responses = responses(responseType, !publicEndpoint);
        if ((setsVolume) || (setsMute)) responses.add("406", jsonResponse("Request body contains no valid stream entry"));
        operation.add("responses", responses);
        return operation;
    }

    /**
     * Builds the summary displayed for a REST operation.
     *
     * @param   type            bridge request type
     * @param   module          bridge module name
     * @param   action          action exposed by the module
     *
     * @return  human-readable summary of the operation
     */
    @NonNull
    private String summary(String type, String module, String action)
    {
        if ("info".equals(type)) return "Get " + module + " " + action + " information";
        if ("query".equals(type)) return "Submit asynchronous " + module + " " + action + " query";
        if ("command".equals(type)) return "Execute " + module + " " + action + " command";
        if ("media".equals(type)) return "Retrieve " + module + " " + action + " media";
        if ("stream".equals(type)) return "Open camera video stream";
        return module + " " + action;
    }

    /**
     * Defines the JSON body for command and query operations.
     *
     * The body can contain the operation's data directly or an envelope with @c id and @c data.
     *
     * @param   required        whether a request body is required
     * @param   example         example body, if available
     *
     * @return  OpenAPI body parameter definition
     */
    @NonNull
    private JsonObject bodyParameter(boolean required, JsonObject example)
    {
        JsonObject schema = new JsonObject();
        schema.addProperty("type", "object");
        schema.addProperty("additionalProperties", true);
        if (example != null) schema.add("example", example);

        JsonObject parameter = new JsonObject();
        parameter.addProperty("name", "body");
        parameter.addProperty("in", "body");
        parameter.addProperty("required", required);
        parameter.addProperty("description", "Request data object, or an envelope containing id and data.");
        parameter.add("schema", schema);
        return parameter;
    }

    /**
     * Builds the responses documented for an operation, keyed by HTTP status code.
     *
     * @param   type            response type
     * @param   secured         @c true if operation requires API key
     *
     * @return  OpenAPI responses object
     */
    @NonNull
    private JsonObject responses(ResponseType type, boolean secured)
    {
        JsonObject responses = new JsonObject();
        responses.add("200", response("Successful response", successSchema(type)));
        responses.add("400", jsonResponse("Malformed request"));
        if (secured) responses.add("401", jsonResponse("Missing or invalid API key"));
        responses.add("404", jsonResponse("Unsupported endpoint"));
        responses.add("500", jsonResponse("Bridge or robot operation failed"));
        responses.add("503", jsonResponse("Requested service or media is unavailable"));
        return responses;
    }

    /**
     * Selects the schema for a successful response.
     *
     * @param   type            response type
     *
     * @return  OpenAPI schema for the response body
     */
    @NonNull
    private JsonObject successSchema(ResponseType type)
    {
        JsonObject schema = new JsonObject();
        if (type == ResponseType.JSON) schema.addProperty("$ref", "#/definitions/BridgeResponse");
        else if (type == ResponseType.OPENAPI) schema.addProperty("type", "object");
        else schema.addProperty("type", "file");
        return schema;
    }

    /**
     * Defines a JSON response that uses the shared @c BridgeResponse schema.
     *
     * @param   description     description of the HTTP response
     *
     * @return  OpenAPI response definition
     */
    @NonNull
    private JsonObject jsonResponse(String description)
    {
        JsonObject schema = new JsonObject();
        schema.addProperty("$ref", "#/definitions/BridgeResponse");
        return response(description, schema);
    }

    /**
     * Creates an OpenAPI response definition with a description and body schema.
     *
     * @param   description     description of the HTTP response
     * @param   schema          schema for the response body
     *
     * @return  OpenAPI response definition
     */
    @NonNull
    private JsonObject response(String description, JsonObject schema)
    {
        JsonObject response = new JsonObject();
        response.addProperty("description", description);
        response.add("schema", schema);
        return response;
    }

    /**
     * Defines an optional string parameter passed in an HTTP header.
     *
     * @param   name            HTTP header name
     * @param   description     description of the header value
     *
     * @return  OpenAPI header parameter definition
     */
    @NonNull
    private JsonObject headerParameter(String name, String description)
    {
        JsonObject parameter = new JsonObject();
        parameter.addProperty("name", name);
        parameter.addProperty("in", "header");
        parameter.addProperty("required", false);
        parameter.addProperty("description", description);
        parameter.addProperty("type", "string");
        return parameter;
    }

    /**
     * Appends the URL query parameters accepted by an information endpoint.
     *
     * @param   parameters      operation parameter array to extend
     * @param   examples        example query values for this endpoint
     */
    private void addInfoParameters(@NonNull JsonArray parameters, @NonNull JsonObject examples)
    {
        if (examples.has("unit"))
            parameters.add(queryParameter("unit", "Bridge unit name or comma-separated unit names", "string", examples));
        if (examples.has("camera"))
            parameters.add(queryParameter("camera", "Camera name", "string", examples));
        if (examples.has("channels"))
            parameters.add(queryParameter("channels", "Audio channel filter", "string", examples));
    }

    /**
     * Appends the optional camera and file query parameters documented for media operations.
     *
     * @param   parameters      operation parameter array to extend
     * @param   examples        example query values, if available
     */
    private void addMediaParameters(@NonNull JsonArray parameters, JsonObject examples)
    {
        parameters.add(queryParameter("camera", "Camera name", "string", examples));
        parameters.add(queryParameter("filename", "Stored media filename", "string", examples));
        parameters.add(queryParameter("index", "Face index", "integer", examples));
        parameters.add(queryParameter("size", "Capture size", "string", examples));
        parameters.add(queryParameter("quality", "JPEG quality", "integer", examples));
        parameters.add(queryParameter("fps", "Frames per second", "integer", examples));
        parameters.add(queryParameter("zoom", "Camera zoom", "integer", examples));
        parameters.add(queryParameter("warmuptime", "Camera warm-up time in milliseconds", "integer", examples));
        parameters.add(queryParameter("exposure", "Camera exposure setting", "string", examples));
    }

    /**
     * Defines an optional parameter passed in the URL query string.
     *
     * @param   name            query parameter name
     * @param   description     description of the parameter value
     * @param   type            OpenAPI type of the parameter value
     * @param   examples        example query values keyed by parameter name, if available
     *
     * @return  OpenAPI query parameter definition
     */
    @NonNull
    private JsonObject queryParameter(String name, String description, String type, JsonObject examples)
    {
        JsonObject parameter = new JsonObject();
        parameter.addProperty("name", name);
        parameter.addProperty("in", "query");
        parameter.addProperty("required", false);
        parameter.addProperty("description", description);
        parameter.addProperty("type", type);
        JsonElement example = (examples != null) ? examples.get(name) : null;
        if (example != null)
        {
            parameter.add("x-example", example);
            parameter.addProperty("description", description + ". For example, `" + name + "="
                + example.getAsString() + "`.");
        }
        return parameter;
    }

    /**
     * Defines the @c ApiKeyAuth scheme using the @c X-API-Key request header.
     *
     * @return  OpenAPI security definitions object
     */
    @NonNull
    private JsonObject securityDefinitions()
    {
        JsonObject securityDefinitions = new JsonObject();
        JsonObject apiKey = new JsonObject();
        apiKey.addProperty("type", "apiKey");
        apiKey.addProperty("in", "header");
        apiKey.addProperty("name", "X-API-Key");
        securityDefinitions.add("ApiKeyAuth", apiKey);
        return securityDefinitions;
    }

    /**
     * Copies strings into a JSON array in the order supplied.
     *
     * @param   values          strings to add
     *
     * @return  JSON array containing the supplied strings
     */
    @NonNull
    private JsonArray stringArray(@NonNull String... values)
    {
        JsonArray array = new JsonArray();
        for (String value : values) array.add(value);
        return array;
    }

    /**
     * Builds the shared schema for Bridge's JSON response envelope.
     *
     * The schema requires @c type and @c code. Additional fields describe the request and carry
     * a response message or endpoint-specific data.
     *
     * @return  OpenAPI schema for a Bridge response
     */
    @NonNull
    private JsonObject bridgeResponseSchema()
    {
        JsonObject schema = new JsonObject();
        schema.addProperty("type", "object");
        JsonArray required = new JsonArray();
        required.add("type");
        required.add("code");
        schema.add("required", required);

        JsonObject properties = new JsonObject();
        properties.add("id", property("string", null));
        properties.add("type", property("string", "response"));
        properties.add("module", property("string", null));
        properties.add("action", property("string", null));
        properties.add("code", property("integer", null));
        properties.add("message", property("string", null));
        JsonObject data = new JsonObject();
        data.addProperty("description", "Endpoint-specific structured response data");
        properties.add("data", data);
        schema.add("properties", properties);
        return schema;
    }

    /**
     * Defines one typed property in an OpenAPI schema.
     *
     * @param   type            OpenAPI type of the property
     * @param   example         optional example value, or @c null to omit it
     *
     * @return  OpenAPI property definition
     */
    @NonNull
    private JsonObject property(String type, String example)
    {
        JsonObject property = new JsonObject();
        property.addProperty("type", type);
        if (example != null) property.addProperty("example", example);
        return property;
    }

    //endregion

    //region *** CLASS Endpoint ***

    /**
     * Represents a single immutable endpoint in the OpenAPI document.
     */
    private static final class Endpoint
    {
        /** Request module. */
        final String module;

        /** Request action. */
        final String action;

        /** Example of request payload. */
        final String payloadExample;

        /** Flag specifying if a payload body is required. */
        final boolean bodyRequired;

        /* *****************************************************************************************
         * CONSTRUCTORS
         ******************************************************************************************/

        /**
         * Creates a new Endpoint instance.
         *
         * Method parameters are copied to member variables.
         *
         * @param   module          request module
         * @param   action          request action
         * @param   payloadExample  example of request payload
         * @param   bodyRequired    flag specifying if a payload body is required
         */
        Endpoint(String module, String action, String payloadExample, boolean bodyRequired)
        {
            this.module = module;
            this.action = action;
            this.payloadExample = payloadExample;
            this.bodyRequired = bodyRequired;
        }

        /**
         * Creates a new Endpoint instance.
         *
         * This constructor just calls the generic constructor with the fourth parameter equal to
         * @c false to indicate the request does not require a payload body.
         *
         * @param   module          request module
         * @param   action          request action
         * @param   payloadExample  example of request payload
         */
        Endpoint(String module, String action, String payloadExample)
        {
            this(module, action, payloadExample, false);
        }

        /**
         * Creates a new Endpoint instance.
         *
         * This constructor just calls the generic constructor with the third and fourth parameters
         * equal to @c null and @c false to indicate the request does not include a payload example
         * and does not require a payload body.
         *
         * @param   module      request module
         * @param   action      request action
         */
        Endpoint(String module, String action)
        {
            this(module, action, null, false);
        }
    }

    //endregion

    //region *** ENUMERATOR ResponseType ***

    /**
     * Enumerates response types.
     */
    private enum ResponseType
    { JSON, OPENAPI, BINARY, STREAM }

    //endregion
}
