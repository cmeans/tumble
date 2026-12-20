package org.intfar.tumble.ui;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.format.DateUtils;
import android.view.Menu;
import android.view.MenuItem;
import android.widget.TextView;
import android.widget.Toast;
import java.net.InetAddress;
import org.intfar.tumble.R;
import org.intfar.tumble.SettingsStore;
import org.intfar.tumble.TumbleService;
import org.intfar.tumble.core.LocalAddress;
import org.intfar.tumble.core.Monitor;
import org.intfar.tumble.core.Setting;
import org.intfar.tumble.core.Settings;

/** Shows what's happening right now. */
public final class MainActivity extends Activity {
    private static final long REFRESH_MS = 1_000;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable refresher = this::refresh;
    private TextView state;
    private TextView since;
    private TextView level;
    private TextView webhook;
    private TextView rest;
    private LevelMeterView meter;

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        setContentView(R.layout.main);
        state = (TextView) findViewById(R.id.state);
        since = (TextView) findViewById(R.id.since);
        level = (TextView) findViewById(R.id.level);
        webhook = (TextView) findViewById(R.id.webhook);
        rest = (TextView) findViewById(R.id.rest);
        meter = (LevelMeterView) findViewById(R.id.meter);
        findViewById(R.id.calibrate).setOnClickListener(view -> calibrate());
        findViewById(R.id.test).setOnClickListener(view -> sendTest());
        findViewById(R.id.reset).setOnClickListener(view -> confirmReset());
        if (TumbleService.isWanted(this)) {
            TumbleService.start(this);
        }
        askToNotify();
    }

    private void askToNotify() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[] {Manifest.permission.POST_NOTIFICATIONS}, 0);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh();
    }

    @Override
    protected void onPause() {
        handler.removeCallbacks(refresher);
        super.onPause();
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        getMenuInflater().inflate(R.menu.main, menu);
        return true;
    }

    @Override
    public boolean onPrepareOptionsMenu(Menu menu) {
        menu.findItem(R.id.power).setTitle(
                TumbleService.running() == null ? R.string.start : R.string.stop);
        return super.onPrepareOptionsMenu(menu);
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        int id = item.getItemId();
        if (id == R.id.settings) {
            startActivity(new Intent(this, SettingsActivity.class));
        } else if (id == R.id.sensors) {
            startActivity(new Intent(this, SensorsActivity.class));
        } else if (id == R.id.power) {
            if (TumbleService.running() == null) {
                TumbleService.start(this);
            } else {
                TumbleService.stop(this);
            }
            invalidateOptionsMenu();
        } else {
            return super.onOptionsItemSelected(item);
        }
        return true;
    }

    private void refresh() {
        handler.removeCallbacks(refresher);
        handler.postDelayed(refresher, REFRESH_MS);
        TumbleService service = TumbleService.running();
        boolean on = service != null;
        findViewById(R.id.calibrate).setEnabled(on);
        findViewById(R.id.test).setEnabled(on);
        findViewById(R.id.reset).setEnabled(on);
        if (!on) {
            state.setText(R.string.state_stopped);
            since.setText("");
            level.setText("");
            webhook.setText("");
            rest.setText("");
            meter.show(0, 1);
            return;
        }
        Settings settings = service.settings();
        Monitor monitor = service.monitor();
        state.setText(TumbleService.stateText(monitor.state()));
        since.setText(getString(R.string.since, duration(
                SystemClock.elapsedRealtime() - monitor.since())));
        meter.show(monitor.levelMg(), settings.thresholdMg());
        level.setText(monitor.sensorOk()
                ? getString(R.string.level, monitor.levelMg(), settings.thresholdMg())
                : getString(service.hasAccelerometer()
                        ? R.string.sensor_stalled : R.string.sensor_missing));
        webhook.setText(describeWebhook(service));
        rest.setText(describeRest(service, settings));
    }

    private static String duration(long millis) {
        return DateUtils.formatElapsedTime(Math.max(0, millis) / 1000);
    }

    private String describeWebhook(TumbleService service) {
        if (!service.webhookConfigured()) {
            return getString(R.string.webhook_not_set);
        }
        if (!service.webhookError().isEmpty()) {
            return getString(R.string.webhook_error, service.webhookError());
        }
        long success = service.webhookLastSuccess();
        return success == 0
                ? getString(R.string.webhook_waiting)
                : getString(R.string.webhook_ok, duration(System.currentTimeMillis() - success));
    }

    private String describeRest(TumbleService service, Settings settings) {
        if (!settings.restEnabled()) {
            return getString(R.string.rest_off);
        }
        if (!service.restError().isEmpty()) {
            return getString(R.string.rest_error, service.restError());
        }
        InetAddress address = LocalAddress.find();
        if (address == null) {
            return getString(R.string.rest_no_wifi);
        }
        String numeric = "http://" + address.getHostAddress() + ":" + settings.restPort();
        String host = service.host();
        return host.isEmpty()
                ? getString(R.string.rest_at, numeric)
                : getString(R.string.rest_at_host,
                        "http://" + host + ":" + settings.restPort(), numeric);
    }

    private void calibrate() {
        TumbleService service = TumbleService.running();
        if (service == null) {
            return;
        }
        int suggestion = service.suggestThreshold();
        AlertDialog.Builder dialog = new AlertDialog.Builder(this);
        if (suggestion == 0) {
            dialog.setMessage(service.hasAccelerometer()
                            ? R.string.calibrate_too_still : R.string.sensor_missing)
                    .setPositiveButton(android.R.string.ok, null);
        } else {
            dialog.setTitle(R.string.calibrate_title)
                    .setMessage(getString(R.string.calibrate_message, suggestion,
                            service.settings().thresholdMg()))
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(getString(R.string.calibrate_use, suggestion),
                            (view, which) -> new SettingsStore(this).save(
                                    Setting.THRESHOLD_MG, String.valueOf(suggestion)));
        }
        dialog.show();
    }

    private void sendTest() {
        TumbleService service = TumbleService.running();
        if (service != null) {
            boolean configured = service.webhookConfigured();
            if (configured) {
                service.sendTest();
            }
            Toast.makeText(this, configured ? R.string.test_sent : R.string.webhook_not_set,
                    Toast.LENGTH_SHORT).show();
        }
    }

    private void confirmReset() {
        new AlertDialog.Builder(this)
                .setMessage(R.string.reset_confirm)
                .setPositiveButton(R.string.reset, (dialog, which) -> reset())
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void reset() {
        TumbleService service = TumbleService.running();
        if (service != null) {
            service.reset();
            refresh();
        }
    }
}
