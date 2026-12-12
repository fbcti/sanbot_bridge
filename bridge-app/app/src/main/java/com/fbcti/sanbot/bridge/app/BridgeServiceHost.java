/**
 * @file        BridgeServiceHost.java
 * @brief       Declares BridgeServiceHost interface.
 */
package com.fbcti.sanbot.bridge.app;

import com.fbcti.sanbot.bridge.transport.BridgeEvent;

/**
 * Defines service host callback contract.
 *
 * The BridgeService class provides an implementations of this interface when creating unit or
 * manager class.
 *
 * @version     1.1.001
 * @date        13 Dec 2026
 * @author      Ferry Blaazer
 * @copyright   2026 FBCTI
 * @since       1.0.001
 * @changelog
 * - renamed from BridgeEventClass (1.1.001)
 * - code refactor (1.1.001)
 */
public interface BridgeServiceHost
{
    /**
     * Returns the local bridge host and port.
     *
     * @return  string specifying bridge host and port
     */
    String getAddress();

    /**
     * Returns the API authorization key.
     *
     * @return  string specifying API authorization key
     */
    String getApiKey();

    /**
     * Returns the external module connection status.
     *
     * @param   module      name of module for which to return connection status
     *
     * @return  @c true if external module is connected, or @c false if not connected
     */
    public boolean isModuleConnected(String module);

    /**
     * Publishes a bridge unit event to all WebSocket clients.
     *
     * @param   event           bridge unit event
     */
    void publishEvent(BridgeEvent event);
}
