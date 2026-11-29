/**
 * @file        OpenApiBuilder.java
 * @brief       Implements OpenApiBuilder class.
 */
package com.fbcti.sanbot.bridge.transport;

import android.support.annotation.NonNull;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

/**
 * Builds a Swagger/OpenAPI 2.0 document for REST client import.
 *
 * @version     1.0.007
 * @date        18 Nov 2026
 * @author      Ferry Blaazer
 * @copyright   2026 FBCTI
 * @since       1.0.007
 * @changelog
 */
final class OpenApiBuilder
{
    private static final String[][] INFO_ENDPOINTS = {
        {"bridge", "status"},
        {"bridge", "config"},
        {"sensor", "orientation"},
        {"sensor", "infrared"},
        {"camera", "features"},
        {"audio", "volume"},
        {"speech", "features"},
        {"speech", "status"},
        {"battery", "status"},
        {"external", "modules"}
    };

    private static final String[][] QUERY_ENDPOINTS = {
        {"led", "whitelight"}
    };

    private static final String[][] COMMAND_ENDPOINTS = {
        {"robot", "move"},
        {"robot", "walk"},
        {"robot", "turn"},
        {"robot", "modular"},
        {"robot", "stop"},
        {"robot", "reset"},
        {"robot", "test"},
        {"head", "move"},
        {"head", "turn"},
        {"head", "nod"},
        {"head", "location"},
        {"head", "stop"},
        {"head", "reset"},
        {"head", "center"},
        {"head", "whitelight"},
        {"head", "led"},
        {"arms", "move"},
        {"arms", "stop"},
        {"arms", "reset"},
        {"arms", "led"},
        {"led", "set"},
        {"face", "emotion"},
        {"sensor", "config"},
        {"camera", "config"},
        {"camera", "reset"},
        {"camera", "snapshot"},
        {"camera", "picture"},
        {"camera", "face"},
        {"audio", "volume"},
        {"audio", "play"},
        {"audio", "record"},
        {"audio", "stop"},
        {"audio", "list"},
        {"audio", "remove"},
        {"video", "record"},
        {"video", "stop"},
        {"video", "list"},
        {"video", "remove"},
        {"screen", "image"},
        {"speech", "config"},
        {"speech", "say"},
        {"speech", "stop"},
        {"speech", "listen"},
        {"battery", "config"},
        {"battery", "charge"},
        {"external", "start"},
        {"external", "stop"}
    };

    private static final String[][] MEDIA_ENDPOINTS = {
        {"camera", "snapshot"},
        {"camera", "picture"},
        {"camera", "face"},
        {"audio", "get"},
        {"video", "get"}
    };

    /***********************************************************************************************
     * CONSTRUCTORS
     **********************************************************************************************/

    /**
     * Private constructor preventing utility class instantiation.
     */
    private OpenApiBuilder() {}

    /***********************************************************************************************
     * PACKAGE PRIVATE METHODS
     **********************************************************************************************/

    /**
     * Builds the complete Swagger/OpenAPI 2.0 document.
     *
     * @param   host        REST interface host
     * @param   version     bridge application version
     *
     * @return  @c JsonObject instance containing complete Swagger/OpenAPI 2.0 document
     */
    @NonNull
    static JsonObject build(String host, String version)
    {
        JsonObject document = new JsonObject();
        document.addProperty("swagger", "2.0");

        JsonObject info = new JsonObject();
        info.addProperty("title", "Sanbot Bridge REST API");
        info.addProperty("description", "REST interface for querying and controlling a Sanbot robot.");
        info.addProperty("version", version);
        document.add("info", info);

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
        JsonObject importOperation = operation("bridge", "openapi", "info", true, ResponseKind.OPENAPI);
        importOperation.addProperty("operationId", "get_openapi_document");
        importOperation.addProperty("summary", "Download the OpenAPI document");
        paths.add("/openapi", pathItem("get", importOperation));
        addEndpoints(paths, "info", "get", INFO_ENDPOINTS, ResponseKind.JSON);
        addEndpoints(paths, "query", "post", QUERY_ENDPOINTS, ResponseKind.JSON);
        addEndpoints(paths, "command", "post", COMMAND_ENDPOINTS, ResponseKind.JSON);
        addEndpoints(paths, "media", "get", MEDIA_ENDPOINTS, ResponseKind.BINARY);
        paths.add("/v1/stream/camera/video", pathItem("get", operation("camera", "video", "stream", false, ResponseKind.STREAM)));
        document.add("paths", paths);
        document.add("securityDefinitions", securityDefinitions());
        JsonObject definitions = new JsonObject();
        definitions.add("BridgeResponse", bridgeResponseSchema());
        document.add("definitions", definitions);
        return document;
    }

    /***********************************************************************************************
     * PRIVATE METHODS
     **********************************************************************************************/

    /**
     * Adds versioned REST endpoints of the specified type to the OpenAPI paths object.
     *
     * Information endpoints are public, except for the bridge configuration endpoint, which
     * requires an API key. Query, command, and media endpoints also require an API key.
     *
     * @param   paths       JSON object to which to add endpoints
     * @param   type        endpoint type (@e info, @e query, @e command or @e media)
     * @param   method      lowercase HTTP method, such as @c get or @c post
     * @param   endpoints   module and action pairs to add
     * @param   output      response format
     */
    private static void addEndpoints(JsonObject paths, String type, String method, @NonNull String[][] endpoints, ResponseKind output)
    {
        for (String[] endpoint : endpoints)
        {
            boolean publicEndpoint = (("info".equals(type))
                && (("bridge".equals(endpoint[0])) && ("config".equals(endpoint[1]))) == false);
            String path = "/v1/" + type + "/" + endpoint[0] + "/" + endpoint[1];
            paths.add(path, pathItem(method, operation(endpoint[0], endpoint[1], type, publicEndpoint, output)));
        }
    }

    /**
     * Creates an OpenAPI path item containing one operation.
     *
     * @param   method      lowercase HTTP method used as the operation key
     * @param   operation   operation definition for the path
     *
     * @return  path item as a @c JsonObject
     */
    @NonNull
    private static JsonObject pathItem(String method, JsonObject operation)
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
     * @param   module           Bridge module name
     * @param   action           action exposed by the module
     * @param   type             Bridge request type used in the operation ID and summary
     * @param   publicEndpoint   @c true if the endpoint can be called without an API key
     * @param   responseKind     format of the successful response
     *
     * @return  operation definition as a @c JsonObject
     */
    @NonNull
    private static JsonObject operation(String module, String action, String type,
                                        boolean publicEndpoint, ResponseKind responseKind)
    {
        JsonObject operation = new JsonObject();
        JsonArray tags = new JsonArray();
        tags.add(module);
        operation.add("tags", tags);
        operation.addProperty("operationId", type + "_" + module + "_" + action);
        operation.addProperty("summary", summary(type, module, action));

        if (!publicEndpoint)
        {
            JsonArray security = new JsonArray();
            JsonObject apiKey = new JsonObject();
            apiKey.add("ApiKeyAuth", new JsonArray());
            security.add(apiKey);
            operation.add("security", security);
        }
        else operation.add("security", new JsonArray());

        JsonArray parameters = new JsonArray();
        parameters.add(headerParameter("X-Request-Id", "Optional request correlation identifier"));
        if (responseKind == ResponseKind.BINARY || responseKind == ResponseKind.STREAM)
            addMediaParameters(parameters);
        if ("command".equals(type) || "query".equals(type)) parameters.add(bodyParameter());
        operation.add("parameters", parameters);

        if (responseKind == ResponseKind.BINARY)
            operation.add("produces", stringArray("application/octet-stream", "image/jpeg",
                "audio/wav", "video/mp4"));
        else if (responseKind == ResponseKind.STREAM)
            operation.add("produces", stringArray("multipart/x-mixed-replace"));

        operation.add("responses", responses(responseKind, !publicEndpoint));
        return operation;
    }

    /**
     * Builds the summary displayed for a REST operation.
     *
     * @param   type        Bridge request type
     * @param   module      Bridge module name
     * @param   action      action exposed by the module
     *
     * @return  human-readable summary of the operation
     */
    @NonNull
    private static String summary(String type, String module, String action)
    {
        if ("info".equals(type)) return "Get " + module + " " + action + " information";
        if ("query".equals(type)) return "Submit asynchronous " + module + " " + action + " query";
        if ("command".equals(type)) return "Execute " + module + " " + action + " command";
        if ("media".equals(type)) return "Retrieve " + module + " " + action + " media";
        if ("stream".equals(type)) return "Open camera video stream";
        return module + " " + action;
    }

    /**
     * Defines the optional JSON body for command and query operations.
     *
     * The body can contain the operation's data directly or an envelope with @c id and @c data.
     *
     * @return  OpenAPI body parameter definition
     */
    @NonNull
    private static JsonObject bodyParameter()
    {
        JsonObject schema = new JsonObject();
        schema.addProperty("type", "object");
        schema.addProperty("additionalProperties", true);

        JsonObject parameter = new JsonObject();
        parameter.addProperty("name", "body");
        parameter.addProperty("in", "body");
        parameter.addProperty("required", false);
        parameter.addProperty("description", "Command data object, or an envelope containing id and data.");
        parameter.add("schema", schema);
        return parameter;
    }

    /**
     * Builds the responses documented for an operation, keyed by HTTP status code.
     *
     * @param   kind                format of the successful response
     * @param   protectedEndpoint   @c true to include the missing or invalid API key response
     *
     * @return  OpenAPI responses object
     */
    @NonNull
    private static JsonObject responses(ResponseKind kind, boolean protectedEndpoint)
    {
        JsonObject responses = new JsonObject();
        responses.add("200", response("Successful response", successSchema(kind)));
        responses.add("400", jsonResponse("Malformed request"));
        if (protectedEndpoint) responses.add("401", jsonResponse("Missing or invalid API key"));
        responses.add("404", jsonResponse("Unsupported endpoint"));
        responses.add("500", jsonResponse("Bridge or robot operation failed"));
        responses.add("503", jsonResponse("Requested service or media is unavailable"));
        return responses;
    }

    /**
     * Selects the schema for a successful response.
     *
     * @param   kind        response kind specifying a Bridge response, OpenAPI document, or media
     *
     * @return  OpenAPI schema for the response body
     */
    @NonNull
    private static JsonObject successSchema(ResponseKind kind)
    {
        JsonObject schema = new JsonObject();
        if (kind == ResponseKind.JSON)
            schema.addProperty("$ref", "#/definitions/BridgeResponse");
        else if (kind == ResponseKind.OPENAPI)
            schema.addProperty("type", "object");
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
    private static JsonObject jsonResponse(String description)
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
    private static JsonObject response(String description, JsonObject schema)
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
    private static JsonObject headerParameter(String name, String description)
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
     * Appends the optional camera and file query parameters documented for media operations.
     *
     * @param   parameters      operation parameter array to extend
     */
    private static void addMediaParameters(@NonNull JsonArray parameters)
    {
        parameters.add(queryParameter("camera", "Camera name", "string"));
        parameters.add(queryParameter("filename", "Stored media filename", "string"));
        parameters.add(queryParameter("index", "Face index", "integer"));
        parameters.add(queryParameter("size", "Capture size", "string"));
        parameters.add(queryParameter("quality", "JPEG quality", "integer"));
        parameters.add(queryParameter("fps", "Frames per second", "integer"));
        parameters.add(queryParameter("zoom", "Camera zoom", "integer"));
        parameters.add(queryParameter("warmuptime", "Camera warm-up time in milliseconds", "integer"));
        parameters.add(queryParameter("exposure", "Camera exposure setting", "string"));
    }

    /**
     * Defines an optional parameter passed in the URL query string.
     *
     * @param   name            query parameter name
     * @param   description     description of the parameter value
     * @param   type            OpenAPI type of the parameter value
     *
     * @return  OpenAPI query parameter definition
     */
    @NonNull
    private static JsonObject queryParameter(String name, String description, String type)
    {
        JsonObject parameter = new JsonObject();
        parameter.addProperty("name", name);
        parameter.addProperty("in", "query");
        parameter.addProperty("required", false);
        parameter.addProperty("description", description);
        parameter.addProperty("type", type);
        return parameter;
    }

    /**
     * Defines the @c ApiKeyAuth scheme using the @c X-API-Key request header.
     *
     * @return  OpenAPI security definitions object
     */
    @NonNull
    private static JsonObject securityDefinitions()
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
     * @param   values      strings to add
     *
     * @return  JSON array containing the supplied strings
     */
    @NonNull
    private static JsonArray stringArray(@NonNull String... values)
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
    private static JsonObject bridgeResponseSchema()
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
     * @param   type        OpenAPI type of the property
     * @param   example     optional example value, or @c null to omit it
     *
     * @return  OpenAPI property definition
     */
    @NonNull
    private static JsonObject property(String type, String example)
    {
        JsonObject property = new JsonObject();
        property.addProperty("type", type);
        if (example != null) property.addProperty("example", example);
        return property;
    }

    private enum ResponseKind { JSON, OPENAPI, BINARY, STREAM }
}
