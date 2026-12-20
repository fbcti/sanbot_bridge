/**
 * @file        BridgeDiagnosticsActivity.java
 * @brief       Implements BridgeDiagnosticsActivity class.
 */
package com.fbcti.sanbot.bridge.app;

import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.support.annotation.NonNull;
import android.support.v7.app.ActionBar;
import android.support.v7.app.AppCompatActivity;
import android.text.TextUtils;
import android.view.MenuItem;
import android.widget.ScrollView;
import android.widget.TextView;

import com.fbcti.sanbot.bridge.R;

/**
 * Provides diagnostic window.
 *
 * This class extends the Android @c AppCompatActivity class to provide a user interface that shows
 * the a single text control containing messages written to the bridge traffic log.
 *
 * @version     1.1.002
 * @date        17 Dec 2026
 * @author      Ferry Blaazer
 * @copyright   2026 FBCTI
 * @since       1.1.002
 * @changelog
 */
public class BridgeDiagnosticsActivity extends AppCompatActivity
{
    /** Number of milliseconds between scheduled updates of user interface controls. */
    private static final long LOG_REFRESH_INTERVAL_MS = 1000L;

    /** Instance of user interface handler class. */
    private final Handler handler = new Handler(Looper.getMainLooper());

    /** Scroll view containing text view. */
    private ScrollView logScrollView;

    /** Text view containing traffic log. */
    private TextView logTextView;

    /** Runnable managing periodic updates of UI controls. */
    private final Runnable uiUpdateRunnable = new UiUpdateRunnable();

    //region *** PUBLIC METHODS ***

    /**
     * Callback invoked when menu is created.
     *
     * If the menu item linked to the @e Back button in the tool bar is selected the activity is
     * closed, and the method returns @c true to stop further handling of the event. For other
     * menu options the method calls the handler implemented by the @c AppCompatActivity base class.
     *
     * @param   item            selected menu item
     *
     * @return  @c true for handled events, return value of default handler for other events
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
     * Callback invoked when activity is created.
     *
     * The user interface is initialized, the member variables representing the UI controls are set,
     * and event handlers are added to relevant controls. The updateUIControls() method is called to
     * display the actual values of the configuration settings.
     *
     * @param   savedState      last saved state of activity
     */
    @Override
    protected void onCreate(Bundle savedState)
    {
        super.onCreate(savedState);
        setContentView(R.layout.diagnostics_activity);
        setTitle(R.string.title_diagnostics);

        ActionBar actionBar = getSupportActionBar();
        if (actionBar != null) actionBar.setDisplayHomeAsUpEnabled(true);

        logScrollView = findViewById(R.id.log_scroll_view);
        logTextView = findViewById(R.id.log_text);
    }

    /**
     * Callback invoked when activity is started.
     *
     * The traffic log is refreshed.
     */
    @Override
    protected void onStart()
    {
        super.onStart();
        uiUpdateRunnable.run();
    }

    /**
     * Callback invoked when activity is stopped.
     *
     * The callback for the traffic log is removed to stop removing updated.
     */
    protected void onStop()
    {
        handler.removeCallbacks(uiUpdateRunnable);
        super.onStop();
    }

    //endregion

    //region *** CLASS UiUpdateRunnable ***

    /**
     * Helper class responsible for running periodic updates of the traffic log.
     */
    private final class UiUpdateRunnable implements Runnable
    {
        /* *****************************************************************************************
         * PUBLIC METHODS
         ******************************************************************************************/

        /**
         * Callback invoked to refresh traffic log.
         *
         * The text control is populated with the traffic log retrieved from the bridge service,
         * and the next refresh is scheduled. This loop continues until the runnable is explicitly
         * removed from the user interface handler.
         */
        @Override
        public void run()
        {
            BridgeService service = BridgeService.getInstance();
            String log = (service != null) ? service.getTrafficLog() : "";
            if (log.isEmpty()) log = getString(R.string.log_waiting);
            if (TextUtils.equals(logTextView.getText(), log) == false)
            {
                logTextView.setText(log);
                logScrollView.post(() ->
                {
                    int viewportHeight = logScrollView.getHeight() - logScrollView.getPaddingTop() - logScrollView.getPaddingBottom();
                    logScrollView.scrollTo(0, Math.max(0, logTextView.getHeight() - viewportHeight));
                });
            }
            handler.postDelayed(this, LOG_REFRESH_INTERVAL_MS);
        }
    }

    //endregion
}