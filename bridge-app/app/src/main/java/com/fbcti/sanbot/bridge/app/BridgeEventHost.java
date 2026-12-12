/**
 * @file        BridgeEventHost.java
 * @brief       Declares BridgeEventHost interface.
 */
package com.fbcti.sanbot.bridge.app;

import com.fbcti.sanbot.bridge.transport.BridgeEvent;

/**
 * Defines event host callback contract.
 *
 * The BridgeService class provides an implementations of this interface when creating unit or
 * manager class to allow that class to requests to the bridge service to publish a bridge events to
 * its clients.
 *
 * @version     1.1.001
 * @date        11 Dec 2026
 * @author      Ferry Blaazer
 * @copyright   2026 FBCTI
 * @since       1.0.001
 * @changelog
 * - code refactor (1.1.001)
 */
public interface BridgeEventHost
{
    /**
     * Called to publish a bridge unit event to all WebSocket clients.
     *
     * @param   event           bridge unit event
     */
    void publishEvent(BridgeEvent event);
}