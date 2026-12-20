/**
 * @file        BridgeModulesActivity.java
 * @brief       Implements BridgeModulesActivity class.
 */
package com.fbcti.sanbot.bridge.app;

import android.os.Bundle;
import android.support.annotation.NonNull;
import android.support.annotation.Nullable;
import android.support.v7.app.AlertDialog;
import android.support.v7.app.AppCompatActivity;
import android.view.MenuItem;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.Spinner;
import android.widget.Switch;
import android.widget.Toast;

import com.fbcti.sanbot.bridge.R;
import com.fbcti.sanbot.bridge.util.FileUtils;
import com.fbcti.sanbot.bridge.util.JsonUtils;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.io.File;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Provides the external module configuration window.
 *
 * This class extends the Android @c AppCompatActivity class to provide a user interface for
 * configuring external modules. It contains controls for setting
 * - Module ID used in start and stop requests.
 * - Module name used to route requests to the client.
 * - Android package and fully qualified service class.
 * - Flag specifying whether Bridge starts the module during initialization.
 * - Optional startup settings supplied as a JSON object.
 *
 * The @e Add and @e Delete buttons edit the list of module definitions. The @e Save button
 * validates the definitions and saves them to @c modules.json in the application's private files
 * directory. Bridge reads the saved registry when it initializes.
 *
 * @version     1.1.002
 * @date        16 Dec 2026
 * @author      Ferry Blaazer
 * @copyright   2026 FBCTI
 * @since       1.0.007
 * @changelog
 * - empty @c modules.json files is treated as empty module list instead of error (1.1.002)
 * - code refactor (1.1.001)
 * - documented module configuration fields (1.0.008)
 */
public class BridgeModulesActivity extends AppCompatActivity
{
    /** External module registry filename. */
    private static final String MODULE_CONFIG_FILE = "modules.json";

    /** Temporary registry filename used for validated atomic saves. */
    private static final String MODULE_CONFIG_TEMP_FILE = "modules.json.tmp";

    /** Supported external module registry version. */
    private static final int REGISTRY_VERSION = 1;

    /** JSON serializer used to write human-readable registry files. */
    private static final Gson JSON = new GsonBuilder().setPrettyPrinting().create();

    /**
     * @name    User Interface Controls
     * @{
     */

    /** Module selector control. */
    private Spinner moduleSelector;

    /** Module ID edit control. */
    private EditText idEditText;

    /** Provided module name edit control. */
    private EditText nameEditText;

    /** Android package edit control. */
    private EditText packageEditText;

    /** Android service edit control. */
    private EditText serviceEditText;

    /** Module-specific options edit control. */
    private EditText optionsEditText;

    /** Automatic-start switch control. */
    private Switch autoStartSwitch;

    /** Delete button. */
    private Button deleteButton;

    /** Container holding module editor controls. */
    private View editorView;

    /** Adapter providing stable module IDs to the selector. */
    private ArrayAdapter<String> selectorAdapter;

    /** @} */

    /** Editable external module definitions. */
    private final List<ModuleDefinition> modules = new ArrayList<>();

    /** Original registry used to preserve unknown top-level fields. */
    private JsonObject registryTemplate = createEmptyRegistry();

    /** Index of the module currently displayed in the editor. */
    private int selectedIndex = -1;

    /** Flag suppressing selector callbacks while its contents are updated. */
    private boolean updatingSelector;

    /**
     * @name    Activity Callbacks
     * These callbacks override methods implemented by the Android @c AppCompatActivity class.
     * @{
     */

    //region *** PUBLIC METHODS ***

    /**
     * Callback invoked when a menu item is selected.
     *
     * Selecting the @e Back button in the action bar closes the activity. Other menu items are
     * passed to the handler implemented by the @c AppCompatActivity base class.
     *
     * @param   item            selected menu item
     *
     * @return  @c true for the Back button, return value of the base class handler for other items
     */
    @Override
    public boolean onOptionsItemSelected(@NonNull MenuItem item)
    {
        if (item.getItemId() == android.R.id.home)
        {
            finish();
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    //endregion

    //region *** PROTECTED METHODS ***

    /**
     * Callback invoked when the activity is created.
     *
     * The user interface controls and event handlers are initialized. The loadModules() method
     * loads the registry and displays the first module when one is available.
     *
     * @param   savedState      last saved state of the activity
     */
    @Override
    protected void onCreate(Bundle savedState)
    {
        super.onCreate(savedState);
        setContentView(R.layout.modules_activity);
        setTitle(R.string.title_modules);
        if (getSupportActionBar() != null) getSupportActionBar().setDisplayHomeAsUpEnabled(true);

        moduleSelector = findViewById(R.id.modules_selector);
        idEditText = findViewById(R.id.modules_id_edit_text);
        nameEditText = findViewById(R.id.modules_name_edit_text);
        packageEditText = findViewById(R.id.modules_package_edit_text);
        serviceEditText = findViewById(R.id.modules_service_edit_text);
        optionsEditText = findViewById(R.id.modules_options_edit_text);
        autoStartSwitch = findViewById(R.id.modules_auto_start_switch);
        deleteButton = findViewById(R.id.modules_delete_button);
        editorView = findViewById(R.id.modules_editor);
        configureInfoButtons();

        selectorAdapter = new ArrayAdapter<>(this, R.layout.modules_spinner_item, new ArrayList<>());
        selectorAdapter.setDropDownViewResource(R.layout.modules_spinner_dropdown_item);
        moduleSelector.setAdapter(selectorAdapter);
        moduleSelector.setOnItemSelectedListener(new ModuleSelectionListener());

        Button addButton = findViewById(R.id.modules_add_button);
        Button saveButton = findViewById(R.id.modules_save_button);
        addButton.setOnClickListener(v -> addModule());
        deleteButton.setOnClickListener(v -> deleteModule());
        saveButton.setOnClickListener(v -> saveModules());

        loadModules();
    }

    /**
     * Callback invoked when the activity is paused.
     *
     * If the BridgeService instance exists, it is notified that the activity is no longer visible.
     * The @c %onPause() method of the base class then performs further handling of the event.
     */
    @Override
    protected void onPause()
    {
        BridgeService service = BridgeService.getInstance();
        if (service != null) service.setActivityVisible(false);
        super.onPause();
    }

    /**
     * Callback invoked when the activity is resumed.
     *
     * The @c %onResume() method of the base class handles the event first. If the BridgeService
     * instance exists, it is notified that the activity is visible.
     */
    @Override
    protected void onResume()
    {
        super.onResume();
        BridgeService service = BridgeService.getInstance();
        if (service != null) service.setActivityVisible(true);
    }

    /** @} */

    //endregion

    //region *** PRIVATE METHODS ***

    /**
     * Sets the event handlers for the module editor's information buttons.
     *
     * Each button is associated with the title and explanation of the corresponding field.
     */
    private void configureInfoButtons()
    {
        configureInfoButton(R.id.modules_id_info_button,
            R.string.modules_id_label, R.string.modules_id_tooltip);
        configureInfoButton(R.id.modules_name_info_button,
            R.string.modules_name_label, R.string.modules_name_tooltip);
        configureInfoButton(R.id.modules_package_info_button,
            R.string.modules_package_label, R.string.modules_package_tooltip);
        configureInfoButton(R.id.modules_service_info_button,
            R.string.modules_service_label, R.string.modules_service_tooltip);
        configureInfoButton(R.id.modules_auto_start_info_button,
            R.string.modules_auto_start, R.string.modules_auto_start_tooltip);
        configureInfoButton(R.id.modules_options_info_button,
            R.string.modules_options_label, R.string.modules_options_tooltip);
    }

    /**
     * Sets the handler that displays an information dialog when the specified button is clicked.
     *
     * @param   buttonId        resource ID of the information button
     * @param   titleId         string resource ID of the dialog title
     * @param   messageId       string resource ID of the field explanation
     */
    private void configureInfoButton(int buttonId, final int titleId, final int messageId)
    {
        findViewById(buttonId).setOnClickListener(v -> new AlertDialog.Builder(this)
            .setTitle(titleId)
            .setMessage(messageId)
            .setPositiveButton(android.R.string.ok, null)
            .show());
    }

    /**
     * Loads the module definitions from the registry.
     *
     * If @c modules.json does not exist, an empty registry is created. A blank file is loaded as
     * an empty registry. Other files are checked for the supported version, valid definitions, and
     * unique module IDs and names. If loading fails, the module list is cleared and an error
     * message is displayed.
     */
    private void loadModules()
    {
        File file = getModuleConfigFile();
        if (file.exists() == false)
        {
            registryTemplate = createEmptyRegistry();
            if (writeRegistry(registryTemplate) == false)
                Toast.makeText(this, R.string.modules_create_error, Toast.LENGTH_LONG).show();
            refreshSelector(-1);
            return;
        }

        try
        {
            String contents = FileUtils.readTextFile(file);
            JsonObject registry = contents.trim().isEmpty() ? createEmptyRegistry() : JsonUtils.parseJsonObject(contents, null);
            if ((registry == null)
                || (JsonUtils.getInteger(registry, "version", -1) != REGISTRY_VERSION))
                throw new IllegalArgumentException("Unsupported module registry");

            JsonArray array = JsonUtils.toJsonArray(registry.get("modules"), null);
            if (array == null) throw new IllegalArgumentException("Missing modules array");

            List<ModuleDefinition> loaded = new ArrayList<>();
            Set<String> ids = new HashSet<>();
            Set<String> names = new HashSet<>();
            for (JsonElement element : array)
            {
                ModuleDefinition module = ModuleDefinition.fromJson(element);
                if (module == null) throw new IllegalArgumentException("Invalid module definition");
                if (ids.add(normalize(module.id)) == false)
                    throw new IllegalArgumentException("Duplicate module ID");
                if (names.add(normalize(module.name)) == false)
                    throw new IllegalArgumentException("Duplicate module name");
                loaded.add(module);
            }

            registryTemplate = registry.deepCopy();
            modules.clear();
            modules.addAll(loaded);
            refreshSelector(modules.isEmpty() ? -1 : 0);
        }
        catch (Exception e)
        {
            modules.clear();
            refreshSelector(-1);
            Toast.makeText(this, R.string.modules_load_error, Toast.LENGTH_LONG).show();
        }
    }

    /**
     * Adds a new module definition.
     *
     * This method is called when the @e Add button is clicked. It captures the current editor
     * contents, then selects the new definition and focuses the module ID field.
     */
    private void addModule()
    {
        captureEditor();
        modules.add(new ModuleDefinition());
        refreshSelector(modules.size() - 1);
        idEditText.requestFocus();
    }

    /**
     * Deletes the selected module definition.
     *
     * This method is called when the @e Delete button is clicked. It displays the next available
     * module or clears the selection when the list is empty.
     */
    private void deleteModule()
    {
        if ((selectedIndex < 0) || (selectedIndex >= modules.size())) return;
        modules.remove(selectedIndex);
        int nextIndex = modules.isEmpty() ? -1 : Math.min(selectedIndex, modules.size() - 1);
        refreshSelector(nextIndex);
    }

    /**
     * Saves the external module definitions.
     *
     * This method is called when the @e Save button is clicked. The current editor contents are
     * captured before the full list is validated. After a successful write, the registry template
     * and selector are updated. A failed write displays an error message.
     */
    private void saveModules()
    {
        captureEditor();
        JsonObject registry = buildValidatedRegistry();
        if (registry == null) return;

        if (writeRegistry(registry))
        {
            registryTemplate = registry.deepCopy();
            Toast.makeText(this, getString(R.string.modules_save_success,
                modules.size(), getModuleConfigFile().getAbsolutePath()), Toast.LENGTH_LONG).show();
            refreshSelector(selectedIndex);
        }
        else Toast.makeText(this, R.string.modules_save_error, Toast.LENGTH_LONG).show();
    }

    /**
     * Copies the editor values into the selected module definition.
     *
     * The values are captured when the selection changes and before saving. Validation is
     * performed by buildValidatedRegistry() when saving.
     */
    private void captureEditor()
    {
        if ((selectedIndex < 0) || (selectedIndex >= modules.size())) return;
        ModuleDefinition module = modules.get(selectedIndex);
        module.id = text(idEditText);
        module.name = text(nameEditText);
        module.androidPackage = text(packageEditText);
        module.androidService = text(serviceEditText);
        module.autoStart = autoStartSwitch.isChecked();
        module.optionsText = text(optionsEditText);
    }

    /**
     * Updates the editor controls with the specified module definition.
     *
     * Existing validation errors are cleared. If the index does not identify a module, the
     * editor is hidden and the @e Delete button is disabled.
     *
     * @param   index           index of the module to display, or @c -1 to clear the selection
     */
    private void displayModule(int index)
    {
        selectedIndex = index;
        clearErrors();
        boolean available = (index >= 0) && (index < modules.size());
        editorView.setVisibility(available ? View.VISIBLE : View.INVISIBLE);
        deleteButton.setEnabled(available);
        if (available == false) return;

        ModuleDefinition module = modules.get(index);
        idEditText.setText(module.id);
        nameEditText.setText(module.name);
        packageEditText.setText(module.androidPackage);
        serviceEditText.setText(module.androidService);
        autoStartSwitch.setChecked(module.autoStart);
        optionsEditText.setText(module.optionsText);
    }

    /**
     * Rebuilds the module selector and displays the specified definition.
     *
     * The module ID is used as the selector label when available. Selection callbacks are
     * suppressed while the selector is updated.
     *
     * @param   index           index of the module to select, or @c -1 for an empty list
     */
    private void refreshSelector(int index)
    {
        updatingSelector = true;
        selectorAdapter.clear();
        if (modules.isEmpty()) selectorAdapter.add(getString(R.string.modules_empty));
        else
        {
            for (ModuleDefinition module : modules)
            {
                String label = module.id.trim();
                if (label.isEmpty()) label = module.name.trim();
                if (label.isEmpty()) label = getString(R.string.modules_new);
                selectorAdapter.add(label);
            }
        }
        selectorAdapter.notifyDataSetChanged();
        if (index >= 0) moduleSelector.setSelection(index, false);
        updatingSelector = false;
        displayModule(index);
    }

    /**
     * Validates the module definitions and builds the registry to save.
     *
     * Required fields, case-insensitive uniqueness of IDs and names, and the JSON options are
     * checked. The first invalid field is selected and marked with an error. The registry
     * template preserves properties outside the edited module list.
     *
     * @return  validated registry as a @c JsonObject, or @c null if validation fails
     */
    @Nullable
    private JsonObject buildValidatedRegistry()
    {
        JsonArray array = new JsonArray();
        Set<String> ids = new HashSet<>();
        Set<String> names = new HashSet<>();

        for (int index = 0; index < modules.size(); index++)
        {
            ModuleDefinition module = modules.get(index);
            module.trim();
            if (module.id.isEmpty()) return showError(index, idEditText, R.string.modules_required);
            if (module.name.isEmpty()) return showError(index, nameEditText, R.string.modules_required);
            if (module.androidPackage.isEmpty())
                return showError(index, packageEditText, R.string.modules_required);
            if (module.androidService.isEmpty())
                return showError(index, serviceEditText, R.string.modules_required);
            if (ids.add(normalize(module.id)) == false)
                return showError(index, idEditText, R.string.modules_duplicate_id);
            if (names.add(normalize(module.name)) == false)
                return showError(index, nameEditText, R.string.modules_duplicate_name);

            JsonObject options = module.parseOptions();
            if (options == null)
                return showError(index, optionsEditText, R.string.modules_options_invalid);
            array.add(module.toJson(options));
        }

        JsonObject registry = registryTemplate.deepCopy();
        registry.addProperty("version", REGISTRY_VERSION);
        registry.add("modules", array);
        return registry;
    }

    /**
     * Displays a validation error for the specified module.
     *
     * The module is selected in the editor and the invalid control receives focus.
     *
     * @param   index           index of the module containing the invalid value
     * @param   control         edit control to mark with the error
     * @param   messageId       string resource ID of the error message
     *
     * @return  @c null to indicate that registry validation failed
     */
    @Nullable
    private JsonObject showError(int index, @NonNull EditText control, int messageId)
    {
        refreshSelector(index);
        control.setError(getString(messageId));
        control.requestFocus();
        return null;
    }

    /**
     * Writes a complete module registry to the application's private files directory.
     *
     * The registry is written to a temporary file and read back to check its version and modules
     * array before it replaces @c modules.json. The temporary file is cleaned up after the attempt.
     *
     * @param   registry        module registry to write
     *
     * @return  @c true if the registry file was replaced successfully, @c false otherwise
     */
    private boolean writeRegistry(@NonNull JsonObject registry)
    {
        File directory = getFilesDir();
        File temporary = new File(directory, MODULE_CONFIG_TEMP_FILE);
        try
        {
            FileUtils.writeTextFile(temporary, JSON.toJson(registry));
            JsonObject validation = JsonUtils.parseJsonObject(
                FileUtils.readTextFile(temporary), null);
            if ((validation == null)
                || (JsonUtils.getInteger(validation, "version", -1) != REGISTRY_VERSION)
                || (JsonUtils.toJsonArray(validation.get("modules"), null) == null)) return false;
            return FileUtils.moveFile(temporary, directory, MODULE_CONFIG_FILE) != null;
        }
        catch (Exception e)
        {
            return false;
        }
        finally
        {
            if (temporary.exists()) temporary.delete();
        }
    }

    /**
     * Returns the location of the module registry in the application's private files directory.
     *
     * @return  @c File representing the @c modules.json path
     */
    @NonNull
    private File getModuleConfigFile()
    {
        return new File(getFilesDir(), MODULE_CONFIG_FILE);
    }

    /**
     * Creates a registry with the supported version and an empty module list.
     *
     * @return  empty module registry as a @c JsonObject
     */
    @NonNull
    private static JsonObject createEmptyRegistry()
    {
        JsonObject registry = new JsonObject();
        registry.addProperty("version", REGISTRY_VERSION);
        registry.add("modules", new JsonArray());
        return registry;
    }

    /**
     * Normalizes a module ID or name for case-insensitive uniqueness checks.
     *
     * @param   value           text to normalize
     *
     * @return  trimmed lowercase text, or an empty string if @p value is @c null
     */
    @NonNull
    private static String normalize(String value)
    {
        return (value != null) ? value.trim().toLowerCase(Locale.US) : "";
    }

    /**
     * Retrieves the trimmed contents of a text edit control.
     *
     * @param   control         edit control to read
     *
     * @return  trimmed control text, or an empty string if @p control is @c null
     */
    @NonNull
    private static String text(EditText control)
    {
        return (control != null) ? control.getText().toString().trim() : "";
    }

    /**
     * Clears validation errors from the module editor's text edit controls.
     */
    private void clearErrors()
    {
        idEditText.setError(null);
        nameEditText.setError(null);
        packageEditText.setError(null);
        serviceEditText.setError(null);
        optionsEditText.setError(null);
    }

    //endregion

    //region  *** CLASS ModuleSelectionListener ***

    /**
     * Handles selection changes in the module selector.
     */
    private final class ModuleSelectionListener implements AdapterView.OnItemSelectedListener
    {
        /* *****************************************************************************************
         * PUBLIC METHODS
         ******************************************************************************************/

        /**
         * Callback invoked when a module is selected.
         *
         * The current editor values are captured before displaying the selected module. The
         * callback does nothing while the selector is being rebuilt or the module list is empty.
         *
         * @param   parent      selector that received the selection
         * @param   view        view displaying the selected item
         * @param   position    position of the selected module in the adapter
         * @param   id          row ID of the selected item
         */
        @Override
        public void onItemSelected(AdapterView<?> parent, View view, int position, long id)
        {
            if (updatingSelector || modules.isEmpty()) return;
            captureEditor();
            displayModule(position);
        }

        /**
         * Callback invoked when the selector has no selected item.
         *
         * The empty state is handled by refreshSelector().
         *
         * @param   parent      selector whose selection was cleared
         */
        @Override
        public void onNothingSelected(AdapterView<?> parent)
        {
        }
    }

    //endregion

    //region  *** CLASS ModuleDefinition ***

    /**
     * Stores the editable values for one external module definition.
     *
     * A copy of the original registry entry preserves properties outside the editor when the
     * definition is saved.
     */
    static final class ModuleDefinition
    {
        /** Registry ID used in start and stop requests. */
        String id = "";

        /** Module name advertised by the client. */
        String name = "";

        /** Application ID of the installed Android package. */
        String androidPackage = "";

        /** Fully qualified class name of the exported Android service. */
        String androidService = "";

        /** Flag specifying whether Bridge starts the module during initialization. */
        boolean autoStart;

        /** JSON options as shown in the editor. */
        String optionsText = "";

        /** Original registry entry used to preserve additional properties. */
        JsonObject original = new JsonObject();

        /* *****************************************************************************************
         * PACKAGE-PRIVATE METHODS
         ******************************************************************************************/

        /**
         * Parses a module definition from the registry.
         *
         * The required fields must contain values and any supplied options must be a JSON object.
         *
         * @param   element     JSON element containing a module definition
         *
         * @return  editable module definition, or @c null if the entry is invalid
         */
        @Nullable
        static ModuleDefinition fromJson(JsonElement element)
        {
            if ((element == null) || (element.isJsonObject() == false)) return null;
            JsonObject object = element.getAsJsonObject();
            JsonElement optionsElement = JsonUtils.getElement(object, "options");
            JsonObject options = (optionsElement == null) ? new JsonObject()
                : JsonUtils.toJsonObject(optionsElement, null);
            if (options == null) return null;

            ModuleDefinition module = new ModuleDefinition();
            module.id = JsonUtils.getString(object, "id", "");
            module.name = JsonUtils.getString(object, "module", "");
            module.androidPackage = JsonUtils.getString(object, "package", "");
            module.androidService = JsonUtils.getString(object, "service", "");
            module.autoStart = JsonUtils.getBoolean(object, "autoStart", false);
            module.optionsText = options.size() > 0 ? JSON.toJson(options) : "";
            module.original = object.deepCopy();
            module.trim();
            if (module.id.isEmpty() || module.name.isEmpty() || module.androidPackage.isEmpty()
                || module.androidService.isEmpty()) return null;
            return module;
        }

        /**
         * Removes leading and trailing whitespace from the editable text fields.
         */
        void trim()
        {
            id = id.trim();
            name = name.trim();
            androidPackage = androidPackage.trim();
            androidService = androidService.trim();
            optionsText = optionsText.trim();
        }

        /**
         * Parses the startup options entered in the editor.
         *
         * @return  parsed options, an empty @c JsonObject for blank text, or @c null for invalid JSON
         */
        @Nullable
        JsonObject parseOptions()
        {
            if (optionsText.trim().isEmpty()) return new JsonObject();
            return JsonUtils.parseJsonObject(optionsText, null);
        }

        /**
         * Builds a registry entry from the edited values.
         *
         * The original entry is copied to preserve additional properties. Empty options are
         * omitted from the entry.
         *
         * @param   options     validated startup options
         *
         * @return  module definition as a @c JsonObject
         */
        @NonNull
        JsonObject toJson(@NonNull JsonObject options)
        {
            JsonObject object = original.deepCopy();
            object.addProperty("id", id);
            object.addProperty("module", name);
            object.addProperty("package", androidPackage);
            object.addProperty("service", androidService);
            object.addProperty("autoStart", autoStart);
            if (options.size() > 0) object.add("options", options.deepCopy());
            else object.remove("options");
            original = object.deepCopy();
            optionsText = options.size() > 0 ? JSON.toJson(options) : "";
            return object;
        }
    }

    //endregion
}
