/**
 * @file        BridgeUnit.java
 * @brief       Declares abstract BridgeUnit class.
 */
package com.fbcti.sanbot.bridge.robot.unit;

import android.support.annotation.NonNull;
import android.support.annotation.Nullable;

import com.fbcti.sanbot.bridge.app.BridgeServiceHost;
import com.fbcti.sanbot.bridge.robot.BridgeResult;
import com.fbcti.sanbot.bridge.robot.DataResult;
import com.fbcti.sanbot.bridge.transport.BridgeEvent;
import com.fbcti.sanbot.bridge.transport.BridgeProtocol;
import com.fbcti.sanbot.bridge.transport.HttpStatus;
import com.fbcti.sanbot.bridge.util.BridgeLog;
import com.fbcti.sanbot.bridge.util.MapUtils;
import com.fbcti.sanbot.bridge.util.StringUtils;
import com.google.gson.Gson;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * Abstract base class for bridge unit classes that manage robot operations.
 *
 * This class implements behaviour common to all bridge unit classes.
 *
 * @version     1.1.001
 * @date        10 Dec 2026
 * @author      Ferry Blaazer
 * @copyright   2026 FBCTI
 * @since       1.0.001
 * @changelog
 * - code refactor (1.1.001)
 */
public abstract class BridgeUnit
{
    /** Instance of class for serializing/deserializing Json objects. */
    protected static final Gson gson = new Gson();

    /** Overall unit status. */
    protected UnitStatus unitStatus = UnitStatus.INITIALIZING;

    /** Standard error message to be used for 'invalid parameters' error. */
    protected String ERROR_INVALID_PARAMS = "invalid_parameters";

    /** Source label used for log messages. */
    protected final String source;

    /** Callback host to which to publish bridge unit events. */
    protected volatile BridgeServiceHost serviceHost;

    /** Last reported error. */
    protected DataResult error = null;

    //region *** CONSTRUCTORS ***

    /**
     * Creates the base part of a bridge unit.
     *
     * The callback host is copied to a member variable, and the source label for log messages is
     * initialized.
     *
     * @param   serviceHost     callback host used to invoke service operations
     *
     * The @p serviceHost parameter represents an implementation of the BridgeServiceHost interface
     * that allows this class to forward bridge unit events to be published by the BridgeService
     * instance.
     */
    public BridgeUnit(BridgeServiceHost serviceHost)
    {
        this.serviceHost = serviceHost;
        this.source = getClass().getSimpleName();
    }

    //endregion

    //region *** PUBLIC METHODS ***

    /**
     * Performs unit shutdown tasks.
     */
    public abstract void shutdown();

    /**
     * Builds a data map containing current bridge unit status data.
     *
     * This method just returns an empty data map. Bridge unit classes that extend this abstract
     * class may override this method to retrieve unit-specific status data.
     *
     * @return  instance of Java @c Map class
     */
    public Map<String, Object> buildStatusData()
    {
        return MapUtils.createMap("status", unitStatus.toString());
    }

    /**
     * Unregisters the event listener.
     */
    public void unregisterEventListener() { this.serviceHost = null; }

    /**
     * Returns the last reported error.
     *
     * @return  DataResult instance containing last reported error.
     */
    public DataResult getError() { return error; }

    //endregion

    //region *** PROTECTED METHODS ***

    /**
     * Publishes a bridge unit event.
     *
     * @param   event           instance of BridgeEvent class specifying event data
     */
    protected void publishEvent(BridgeEvent event)
    {
        if ((serviceHost != null) && (event != null)) serviceHost.publishEvent(event);
    }

    /**
     * Relays bridge unit event to event subscribers.
     *
     * The module on behalf of which the event is raised and the event name are specified by the
     * method parameters. A new BridgeEvent instance is created and relayed by calling the
     * publishBridgeEvent(BridgeEvent) method.
     *
     * @param   module          robot module that raised the event
     * @param   event           event name
     */
    protected void publishEvent(String module, String event)
    {
        publishEvent(BridgeEvent.create(module, event));
    }

    /**
     * Relays bridge unit event to event subscribers.
     *
     * The module on behalf of which the event is raised, the event name and additional event data
     * are specified by the method parameters. A new BridgeEvent instance is created and relayed by
     * calling the publishBridgeEvent(BridgeEvent) method.
     *
     * @param   module          name of module that raised the event
     * @param   event           event name
     * @param   data            optional event data
     */
    protected void publishEvent(String module, String event, Object data)
    {
        publishEvent(BridgeEvent.create(module, event, data));
    }

    /**
     * Creates a data map to which query response data can be added.
     *
     * This class just creates the data map and adds the query reference id if available. The
     * consumer of this method is responsible for adding the actual result data to the data map.
     *
     * @param   refid           optional query reference id
     *
     * @return  instance of Java @c Map class containing reference, or empty
     */
    protected Map<String, Object> queryResultData(String refid)
    {
        Map<String, Object> data = MapUtils.createMap();
        if (StringUtils.isBlank(refid) == false) data.put("refid", refid);
        return data;
    }

    /**
     * Writes unit status to the bridge log.
     */
    protected void logStatus()
    {
        BridgeLog.info(getClass().getSimpleName(), "Unit status is " + unitStatus.toString().toUpperCase());
    }

    /**
     * Returns MIME type matching specified binary data type.
     *
     * @param   dataType        binary data type for which to return MIME type
     *
     * @return  MIME type matching binary data type, or @c null if matching MIME type is not found
     */
    @Nullable
    protected String toMimeType(String dataType)
    {
        String normalized = StringUtils.normalize(dataType);
        if (normalized == null) return null;

        switch (normalized)
        {
            case "jpeg":
            case "jpg":
                return "image/jpeg";
            case "png":
                return "image/png";
            case "webp":
                return "image/webp";
            case "wav":
                return "audio/wav";
            case "raw":
                return "application/octet-stream";
            default:
                return null;
        }
    }

    /**
     * Writes an error message matching specified DataResult to the specified output stream.
     *
     * @param   output          output stream to write error message to
     * @param   error           DataResult instance specifying error
     *
     * @throws  IOException     thrown if data can not be written
     */
    protected void errorHtml(OutputStream output, @NonNull DataResult error) throws IOException
    {
        writeBinaryJsonError(output, error.getStatusCode(), error.getData(), null);
    }

    /**
     * Writes an error message with specified error code and text to the specified output stream.
     *
     * @param   output          output stream to write error message to
     * @param   code            error code
     * @param   text            error text
     *
     * @throws  IOException     thrown if data can not be written
     */
    protected void errorHtml(OutputStream output, @NonNull BridgeResult.Code code, String text) throws IOException
    {
        writeBinaryJsonError(output, code.statusCode(), text, null);
    }

    /**
     * Writes a JSON HTTP error response to the output stream.
     *
     * @param   output          output stream to write MJPEG response headers to
     * @param   code            HTTP status code
     * @param   message         additional error message
     * @param   data            additional error data
     *
     * @throws  IOException     thrown if data can not be written
     */
    protected void writeBinaryJsonError(OutputStream output, int code, String message, Map<String, Object> data) throws IOException
    {
        BridgeLog.error(getClass().getSimpleName(), StringUtils.capitalize(message));

        String statusText = HttpStatus.toText(code);

        Map<String, Object> response = MapUtils.createMap();
        response.put(BridgeProtocol.FIELD_TYPE, BridgeProtocol.TYPE_RESPONSE);
        response.put(BridgeProtocol.FIELD_RESPONSE, BridgeProtocol.RESPONSE_ERROR);
        response.put("description", message);
        Map<String, Object> error = MapUtils.createMap();
        error.put("message", message);
        if (data != null) error.putAll(data);
        response.put("error", error);
        byte[] body = gson.toJson(response).getBytes(StandardCharsets.UTF_8);

        String headers = "HTTP/1.1 " + code + ' ' + statusText + "\r\n" +
            "Content-Type: application/json; charset=utf-8\r\n" +
            "Content-Length: " + body.length + "\r\n" +
            "Access-Control-Allow-Origin: *\r\n" +
            "Access-Control-Allow-Headers: Content-Type, X-API-Key, X-Request-Id\r\nAccess-Control-Allow-Private-Network: true\r\n" +
            "Access-Control-Allow-Methods: GET, POST, OPTIONS\r\n" +
            "Connection: close\r\n\r\n";

        output.write(headers.getBytes(StandardCharsets.UTF_8));
        output.write(body);
        output.flush();
    }

    /**
     * Sets the last reported error.
     *
     * @param   code            error code
     * @param   description     brief error description
     * @param   error           error text
     *
     * @return  DataResult instance specifying last reported error
     */
    @NonNull
    protected DataResult setError(BridgeResult.Code code, String description, String error)
    {
        this.error = DataResult.create(code, description, error);
        BridgeLog.error(getClass().getSimpleName(), StringUtils.capitalize(error));
        return this.error;
    }

     /**
     * Sets the last reported error.
     *
     * @param   error           DataResult instance specifying error
     *
     * @return  DataResult instance specifying last reported error
     */
    protected DataResult setError(DataResult error)
    {
        if (error == null) return null;

        this.error = error;
        String o = error.getData();
        if (o != null) BridgeLog.error(getClass().getSimpleName(), StringUtils.capitalize(o));
        else BridgeLog.error(getClass().getSimpleName(), "Unknown error");
        return error;
    }

    //endregion

    //region *** ENUMERATOR UnitStatus ***

    /**
     * Enumerates unit statuses.
     */
    public enum UnitStatus
    {
        DISABLED("disabled"),                       ///< Unit is disables.
        SHUTDOWN("shutdown"),                       ///< Unit is in stopped state.
        EMULATED("emulated"),                       ///< Emulation is active.
        INITIALIZING("initializing"),               ///< Unit is initializing.
        NOTINITIALIZED("initialization failed"),    ///< Unit initialization failed.
        STARTED("started");                         ///< Unit is fully initialized.

        /** Unit status. */
        private final String status;

        /*******************************************************************************************
         * CONSTRUCTORS
         ******************************************************************************************/

        /**
         * Creates a new UnitStatus instance.
         *
         * The unit status is copied to the @c status member variable.
         *
         * @param   status          unit status to copy
         */
        UnitStatus(String status) { this.status = status; }

        /*******************************************************************************************
         * PUBLIC METHODS
         ******************************************************************************************/

        /**
         * Returns current unit status.
         *
         * @return  string specifying unit status
         */
        @Override
        @NonNull
        public String toString() { return status; }
    }

    //endregion
}