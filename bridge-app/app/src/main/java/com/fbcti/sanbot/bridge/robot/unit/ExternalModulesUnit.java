/**
 * @file        ExternalModulesUnit.java
 * @brief       Implements ExternalModulesUnit class.
 */
package com.fbcti.sanbot.bridge.robot.unit;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.SystemClock;
import android.support.annotation.NonNull;
import android.support.annotation.Nullable;

import com.fbcti.sanbot.bridge.app.BridgeEventHost;
import com.fbcti.sanbot.bridge.robot.BridgeResult;
import com.fbcti.sanbot.bridge.robot.DataResult;
import com.fbcti.sanbot.bridge.util.BridgeLog;
import com.fbcti.sanbot.bridge.util.FileUtils;
import com.fbcti.sanbot.bridge.util.JsonUtils;
import com.fbcti.sanbot.bridge.util.MapUtils;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.io.File;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Manages external modules.
 *
 * This class extends the abstract BridgeUnit class to allow configuring, starting, and stopping
 * external modules. Module definitions are read from a module definition file in the application's
 * private storage. Client services are controlled using explicit Android service intents with the
 * following contract:
 *
 * - @c com.fbcti.sanbot.client.ACTION_MODULE_START starts a module.
 * - @c com.fbcti.sanbot.client.ACTION_MODULE_STOP stops a module and releases its resources.
 * - @c com.fbcti.sanbot.client.EXTRA_MODULE_CONFIG contains the complete startup configuration as
 *   a JSON string and is included with @c ACTION_MODULE_START. The bridge adds the provided module
 *   name, its loopback WebSocket URI, and its API key to the configured module options.
 *
 * Both actions use an explicit component containing the configured Android package and service.
 * Repeated @c ACTION_MODULE_START requests must be handled by the client.
 *
 * @version     1.1.001
 * @date        10 Dec 2026
 * @author      Ferry Blaazer
 * @copyright   2026 FBCTI
 * @since       1.0.007
 * @changelog
 * - code refactor (1.1.001)
 * - implemented managed external module initialization and lifecycle control (1.0.007)
 */
public class ExternalModulesUnit extends BridgeUnit
{
    /** Source label used for log messages. */
    private static final String TAG = ExternalModulesUnit.class.getSimpleName();

    /** Name of the external module registry file in private storage. */
    private static final String MODULE_CONFIG_FILE = "modules.json";

    /** Supported external module registry version. */
    private static final int REGISTRY_VERSION = 1;

    /** Namespace for intents created by this class. */
    private static final String REGISTRY_NAMESPACE = "com.fbcti.sanbot.client";

    /** Android intent action requesting module start. */
    public static final String ACTION_MODULE_START = REGISTRY_NAMESPACE + "." + "ACTION_MODULE_START";

    /** Android intent action requesting module stop. */
    public static final String ACTION_MODULE_STOP = REGISTRY_NAMESPACE + "." + "ACTION_MODULE_STOP";

    /** Android intent extra specifying the module configuration as a JSON string. */
    public static final String EXTRA_MODULE_CONFIG = REGISTRY_NAMESPACE + "." + "EXTRA_MODULE_CONFIG";

    /** Android intent extra identifying the supplied configuration revision. */
    public static final String EXTRA_CONFIG_REVISION = REGISTRY_NAMESPACE + ".extra.CONFIG_REVISION";

    /** Android application context used to access private storage and control services. */
    private final Context context;

    /** Callback host providing module settings and module connection status. */
    private final Host host;

    /** List of configured external modules. */
    private final List<Module> modules = new ArrayList<>();

    //region *** CONSTRUCTORS ***

    /**
     * Creates a new ExternalModulesUnit instance.
     *
     * The base class constructor is called to copy the event callback host to a member variables.
     * The Android application context is validated and copied to a member variable, the status
     * callback host is copied to a member variable.
     *
     * @param   context         Android context used to access storage and start services
     * @param   eventHost       callback host to which to forward bridge unit events
     * @param   host            callback host providing module settings and module connection status
     *
     * The @p eventHost parameter represents an implementation of the BridgeEventHost interface that
     * allows this class to forward bridge unit events to be published by the BridgeService
     * instance. The @p host parameter represents an implementation of the Host
     * interface that allows this class to retrieve Bridge-owned connection settings and the
     * connection status of an external module from the BridgeService instance.
     */
    public ExternalModulesUnit(Context context, BridgeEventHost eventHost, Host host)
    {
        super(eventHost);

        // Set Android application context.
        if (context == null) throw new IllegalArgumentException("context may not be null");
        Context applicationContext = context.getApplicationContext();
        this.context = (applicationContext != null) ? applicationContext : context;

        if (host == null) throw new IllegalArgumentException("host may not be null");
        this.host = host;
    }

    /**
     * @name    External Module Unit Operations
     * @{
     */

    /**
     * Starts the specified external module.
     *
     * @param   id              id of external module to start
     *
     * @return  DataResult instance specifying operation result
     */
    public synchronized DataResult startModule(String id)
    {
        Module module = getModule(id);
        if (module == null) return DataResult.notavailable("external module " + id);

        if (startModule(module) == false) return error;
        return DataResult.success();
    }

    /**
     * Stops the specified external module.
     *
     * @param   id              id of external module to stop
     *
     * @return  DataResult instance specifying operation result
     */
    public synchronized DataResult stopModule(String id)
    {
        Module module = getModule(id);
        if (module == null) return DataResult.notavailable("external module " + id);

        if (stopModule(module) == false) return error;
        return DataResult.success();
    }

    /**
     * Returns details of available external modules.
     *
     * @return  DataResult instance containing external module info
     */
    public synchronized DataResult getModuleInfo()
    {
        return DataResult.success(buildStatusData());
    }

    /** @} */

    /**
     * Performs unit initialization tasks.
     *
     * The list of available external modules is read from file, and modules marked as @c autoStart
     * are started by calling startModule().
     */
    public synchronized void init()
    {
        logStatus();

        // Retrieve available external modules and start if required.
        modules.clear();
        if (readModules())
        {
            for (Module module : modules)
            {
                if ((module.autoStart) && (isConnected(module) == false)) startModule(module);
            }
            unitStatus = UnitStatus.STARTED;
        }
        else
        {
            modules.clear();
            unitStatus = UnitStatus.NOTINITIALIZED;
        }

        logStatus();
    }

    /**
     * Performs unit shutdown tasks.
     *
     * All available external modules are stopped by calling stopModule().
     */
    public synchronized void shutdown()
    {
        for (Module module : modules) stopModule(module);
        unitStatus = UnitStatus.SHUTDOWN;
        logStatus();
    }

    /**
     * Builds a data map containing external module statuses.
     *
     * @return  Java Map instance containing external module status data
     */
    @Override
    @NonNull
    public synchronized Map<String, Object> buildStatusData()
    {
        Map<String, Object> data = super.buildStatusData();
        for (Module module : modules)
        {
            // Update module status with current connection status.
            String status = module.status;
            if ("started".equals(status)) status = (isConnected(module)) ? "connected" : "not connected";

            Map<String, Object> statusData = MapUtils.createMap();
            statusData.put("autoStart", module.autoStart);
            statusData.put(status, status);
            data.put(module.name, statusData);
        }
        return data;
    }

    //endregion

    //region *** PRIVATE METHODS ***

    /**
     * Reads and validates external module definitions from file.
     *
     * The JSON object containing external module definitions is read from the file. If valid, each
     * external module definition is parsed to obtain a Module instance that is added to the list
     * of configured external modules.
     *
     * @return  @c true if external modules were successfully read, or @c false on failure
     */
    private boolean readModules()
    {
        // Read the required external module definition file. Return false if it is invalid or
        // cannot be read.
        JsonObject moduleRegistry;
        try
        {
            File moduleFile = new File(context.getFilesDir(), MODULE_CONFIG_FILE);
            moduleRegistry = JsonUtils.parseJsonObject(FileUtils.readTextFile(moduleFile), null);
            if (moduleRegistry == null) return warning("File " + MODULE_CONFIG_FILE + " is not a valid external module config file");
        }
        catch (Exception e)
        {
            return warning("Failed to read module config file " + MODULE_CONFIG_FILE);
        }

        // Get version number from module definition file. Return false if not supported.
        int version = JsonUtils.getInteger(moduleRegistry, "version", -1);
        if (version != REGISTRY_VERSION) return warning("Module config file version " + version + " is not supported");

        // Get modules from module definition file
        JsonArray jsonModules = JsonUtils.toJsonArray(moduleRegistry.get("modules"), null);
        if (jsonModules == null) return warning("Module config file " + MODULE_CONFIG_FILE + " has no modules array");

        // Convert items in JSON array to Module instances.
        Set<String> moduleIds = new HashSet<>();
        Set<String> moduleNames = new HashSet<>();
        for (JsonElement jsonModule : jsonModules)
        {
            // Parse module and add to list if valid.
            Module module = Module.fromJson(jsonModule);
            if (module == null)
                return warning("Module config file contains an invalid module");
            if (moduleIds.add(module.id.toLowerCase()) == false)
                return warning("Duplicate module " + module.id + " in module config file");
            if (moduleNames.add(module.name.toLowerCase()) == false)
                return warning("Duplicate module " + module.name + " in module config file");
            this.modules.add(module);
        }
        return true;
    }

    /**
     * Returns the module with the specified id.
     *
     * @param   id              id of module to return
     *
     * The module id is the unique identifier specified in the module configuration and is not
     * required to be the same as the module name advertised by the module itself.
     *
     * @return  matching Module instance, or @c null if no module matches name
     */
    @Nullable
    private Module getModule(String id)
    {
        if (id == null) return null;
        for (Module module : modules)
        {
            if (module.id.equalsIgnoreCase(id)) return module;
        }
        return null;
    }

    /**
     * Delivers an explicit @e START intent.
     *
     * @param   module          module to start or reconcile
     *
     * @return  @c true on success, @ c false on failure
     */
    private boolean startModule(Module module)
    {
        JsonObject configuration = buildModuleConfig(module);
        if (!configuration.equals(module.lastConfiguration))
        {
            module.lastConfiguration = configuration;
            // Revisions stay ordered for the lifetime of an Android boot, including Bridge restarts.
            module.configurationRevision = Math.max(SystemClock.elapsedRealtimeNanos(),
                module.configurationRevision + 1);
        }

        Intent intent = createIntent(module, ACTION_MODULE_START);
        intent.putExtra(EXTRA_MODULE_CONFIG, gson.toJson(configuration));
        intent.putExtra(EXTRA_CONFIG_REVISION, module.configurationRevision);
        try
        {
            ComponentName component = context.startService(intent);
            if (component == null)
            {
                module.status = "error";
                setError(BridgeResult.Code.FAILURE, BridgeResult.Code.FAILURE.description(),
                    "external module " + module.id + " not found");
                return false;
            }
            module.status = "started";
            BridgeLog.info(TAG, "Start requested for external module " + module.id);
            return true;
        }
        catch (RuntimeException e)
        {
            module.status = "error";
            setError(BridgeResult.Code.FAILURE, BridgeResult.Code.FAILURE.description(),
                "external module start failed - " + e.getClass().getSimpleName());
            return false;
        }
    }

    /**
     * Delivers an explicit @e STOP intent.
     *
     * @param   module          module to start or reconcile
     *
     * @return  @c true on success, @ c false on failure
     */
    private boolean stopModule(Module module)
    {
        try
        {
            ComponentName component = context.startService(createIntent(module, ACTION_MODULE_STOP));
            if (component == null)
            {
                module.status = "error";
                setError(BridgeResult.Code.FAILURE, BridgeResult.Code.FAILURE.description(),
                    "external module " + module.name + " not found");
                return false;
            }
            module.status = "stopped";
            BridgeLog.info(TAG, "Stop requested for external module " + module.name);
            return true;
        }
        catch (RuntimeException e)
        {
            module.status = "error";
            setError(BridgeResult.Code.FAILURE, BridgeResult.Code.FAILURE.description(),
                "external module stop failed - " + e.getClass().getSimpleName());
            return false;
        }
    }

    /**
     * Creates an explicit action intent for the specified module service.
     *
     * @param   module          module for which to create intent
     * @param   action          action to be included in intent
     */
    @NonNull
    private Intent createIntent(@NonNull Module module, String action)
    {
        Intent intent = new Intent(action);
        intent.setComponent(new ComponentName(module.androidPackage, module.androidService));
        return intent;
    }

    /**
     * Builds the complete startup configuration for the specified external module.
     *
     * Module-specific options are copied from the registry. Bridge-owned connection settings are
     * then added, replacing values with the same names so a module definition cannot override the
     * local Bridge connection settings.
     *
     * @param   module          module for which to build startup configuration
     *
     * @return  complete external module startup configuration
     */
    @NonNull
    private JsonObject buildModuleConfig(@NonNull Module module)
    {
        JsonObject config = module.options.deepCopy();
        config.addProperty("module", module.name);
        config.addProperty("bridge", host.getAddress());
        config.addProperty("apiKey", host.getApiKey());
        return config;
    }

    /**
     * Checks if specified module is currently connected to bridge application.
     *
     * @param   module          module for which to create intent
     *
     * @return  @c true if connected, @c false if not connected
     */
    private boolean isConnected(@NonNull Module module)
    {
        return host.isConnected(module.name);
    }

    /**
     * Writes a log message and return @c false.
     *
     * @param   message         message to write
     *
     * @return  always @c false
     */
    private boolean warning(String message)
    {
        BridgeLog.warning(TAG, message);
        return false;
    }

    //endregion

    //region *** CLASS Module ***

    /**
     * Represents an external module
     */
    static class Module
    {
        /** External module id. */
        final String id;

        /** External module name. */
        final String name;

        /** Optional external module startup options. */
        final JsonObject options;

        /** Android package providing external module. */
        final String androidPackage;

        /** Android service for external module. */
        final String androidService;

        /** Flag specifying if external module must be started when initialized. */
        final boolean autoStart;

        /** Module status. */
        String status = "stopped";

        /** JSON object containing configuration details. */
        JsonObject lastConfiguration;

        /** Configuration revision number. */
        long configurationRevision;

        /*******************************************************************************************
         * CONSTRUCTORS
         ******************************************************************************************/

        /**
         * Creates a new Module instance.
         *
         * The method parameters are copies to member variables.
         *
         * @param   id              external module id
         * @param   name            external module name
         * @param   options         optional external module-specific startup options
         * @param   androidPackage  Android package providing external module
         * @param   androidService  Android service for external module
         * @param   autoStart       flag specifying if external module must be started when initialized
         */
        Module(String id, String name, JsonObject options, String androidPackage, String androidService, boolean autoStart)
        {
            this.id = id;
            this.name = name;
            this.options = options;
            this.androidPackage = androidPackage;
            this.androidService = androidService;
            this.autoStart = autoStart;
        }

        /*******************************************************************************************
         * PACKAGE-PRIVATE METHODS
         ******************************************************************************************/

        /**
         * Creates Module instance from JSON module definition.
         *
         * @param   json            JSON module definition
         *
         * @return  parsed Module instance, or @c null if JSON module definition is invalid
         */
        @Nullable
        static Module fromJson(JsonElement json)
        {
            if ((json == null) || (json.isJsonObject() == false)) return null;

            JsonObject object = json.getAsJsonObject();
            String id = JsonUtils.getString(object, "id", "");
            String name = JsonUtils.getString(object, "module", "");
            JsonElement jsonOptions = JsonUtils.getElement(object, "options");
            JsonObject options = (jsonOptions != null) ?
                JsonUtils.toJsonObject(jsonOptions, null) : new JsonObject();
            String androidPackage = JsonUtils.getString(object, "package", "");
            String androidService = JsonUtils.getString(object, "service", "");
            boolean autoStart = JsonUtils.getBoolean(object, "autoStart", false);

            // Return null if one of mandatory properties is missing.
            if (((id == null) || id.isEmpty())
                || (name == null) ||(name.isEmpty())
                || (options == null)
                || (androidPackage == null) || (androidPackage.isEmpty())
                || (androidService == null) || (androidService.isEmpty()))
                return null;

            return new Module(id, name, options.deepCopy(), androidPackage, androidService, autoStart);
        }
    }

    //endregion

    //region *** INTERFACE Host ***

    /**
     * Defines callback contract for bridge-owned settings and module connection status.
     */
    public interface Host
    {
        /*******************************************************************************************
         * PACKAGE-PRIVATE METHODS
         ******************************************************************************************/

        /**
         * Returns the local bridge host and port for external modules.
         *
         * @return  string specifying bridge host and port
         */
        String getAddress();

        /**
         * Returns the API authorization key for external modules.
         *
         * @return  string specifying API authorization key
         */
        String getApiKey();

        /**
         * Returns the external module connection status.
         *
         * @return  @c true if external module is connected, @c false if not connected
         */
        boolean isConnected(String module);

        //endregion
    }
}
