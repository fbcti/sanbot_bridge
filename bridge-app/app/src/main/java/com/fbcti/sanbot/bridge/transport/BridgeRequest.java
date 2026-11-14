/**
 * @file        BridgeRequest.java
 * @brief       Implements BridgeRequest class.
 */
package com.fbcti.sanbot.bridge.transport;

import com.google.gson.JsonElement;

import java.nio.charset.StandardCharsets;

/**
 * Represents a protocol-neutral bridge request.
 *
 * Instances are created from messages received by a transport and passed to the service for
 * handling. The request object is immutable - all members are declared @c final.
 *
 * @version     1.0.006
 * @date        21 Oct 2026
 * @author      Ferry Blaazer
 * @copyright   2026 FBCTI
 * @since       1.0.001
 * @changelog
 * - CHANGE: preserve request data exactly as supplied by the transport (1.0.006)
 * - NEW: added size() method to return payload size
 */
public final class BridgeRequest
{
    /** Protocol on which request was received. */
    public final Protocol protocol;

    /** Request id - optional for REST requests, mandatory for WebSocket requests. */
    public final String id;

    /** Request type - one of @c INFO_ strings defined in BridgeProtocol class. */
    public final String type;

    /** Robot module to send request to. */
    public final String module;

    /** Requested action. */
    public final String action;

    /** Request payload. */
    public final JsonElement payload;

    /***********************************************************************************************
     * CONSTRUCTORS
     **********************************************************************************************/

    /**
     * Constructs a new BridgeRequest instance.
     *
     * The request parameters are copied to member variables. The payload represents the request's
     * @c data field and is copied without normalizing or otherwise changing its contents. Protocol
     * envelope fields such as type, module and action are normalized by the transport before the
     * request is created. The constructor is declared @c private; instances of this class must be
     * created using the static factory method.
     *
     * @param   protocol        protocol on which request was received
     * @param   id              request id
     * @param   type            request type
     * @param   module          robot module to send request to
     * @param   action          requested action
     * @param   payload         request payload
     */
    private BridgeRequest(Protocol protocol, String id, String type, String module, String action, JsonElement payload)
    {
        // Copy method parameters to class members.
        this.protocol = protocol;
        this.id = id;
        this.type = type;
        this.module = module;
        this.action = action;
        this.payload = (payload == null) ? null : payload.deepCopy();
    }

    /**
     * @name    Public Static Factory Methods
     * @{ 
     */ 

    /**
     * Creates a bridge request.
     *
     * If all method parameters are valid they are forwarded to the constructor unchanged. If not,
     * the method returns @c null.
     *
     * @param   protocol        protocol on which request was received
     * @param   id              request id
     * @param   type            request type
     * @param   module          robot module to send request to
     * @param   action          requested action
     * @param   payload         request payload
     */
    public static BridgeRequest create(Protocol protocol, String id, String type, String module, String action, JsonElement payload)
    {
        // The transport protocol, request type, module and action are all mandatory. */
        if (protocol == null) return null;

        return new BridgeRequest(protocol, id, type, module, action, payload);
    }

    /** @} */

    /***********************************************************************************************
     * PUBLIC METHODS
     **********************************************************************************************/

    /**
     * Returns the size of the message payload.
     *
     * @return  size of message payload
     */
    public int size()
    {
        return (payload == null) ? 0 : payload.toString().getBytes(StandardCharsets.UTF_8).length;
    }

    /**
     * Returns a string containing the @c type, @c module and @c action properties.
     *
     * @return  formatted request name
     */
    public String toString()
    {
        String s1 = ((type != null) && (type.isEmpty() == false)) ? type: "";
        String s2 = ((module != null) && (module.isEmpty() == false)) ? module: "";
        String s3 = ((action != null) && (action.isEmpty() == false)) ? action: "";
        return String.format("%s:%s:%s", s1, s2, s3);
    }

    /***********************************************************************************************
     * ENUMERATORS
     **********************************************************************************************/

    /**
     * Specifies transport protocol.
     */
    public enum Protocol
    {
        REST,                                   ///< REST protocol.
        WEBSOCKET                               ///< WebSocket protocol.
    }
}
