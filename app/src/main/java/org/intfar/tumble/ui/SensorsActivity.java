package org.intfar.tumble.ui;

import android.app.Activity;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.ViewGroup;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.LinkedHashSet;
import java.util.Set;
import org.intfar.tumble.R;
import org.intfar.tumble.SettingsStore;
import org.intfar.tumble.core.Setting;
import org.intfar.tumble.sensors.ReadingSource;
import org.intfar.tumble.sensors.SensorHub;

/** Lists every sensor this phone has and lets the owner choose which to share. */
public final class SensorsActivity extends Activity {
    private final Set<String> shared = new LinkedHashSet<>();
    private SettingsStore store;

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        store = new SettingsStore(this);
        shared.addAll(store.load().sharedSensors());

        int padding = Math.round(16 * getResources().getDisplayMetrics().density);
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(padding, padding, padding, padding);
        TextView intro = new TextView(this);
        intro.setText(R.string.sensors_intro);
        intro.setPadding(0, 0, 0, padding);
        list.addView(intro);
        for (ReadingSource source : SensorHub.create(this).sources()) {
            list.addView(row(source));
        }
        ScrollView scroll = new ScrollView(this);
        scroll.setFitsSystemWindows(true);
        scroll.addView(list, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        setContentView(scroll);
    }

    private CheckBox row(ReadingSource source) {
        CheckBox box = new CheckBox(this);
        box.setText(getString(R.string.sensor_row, source.label(), source.key()));
        boolean always = SensorHub.isAlwaysShared(source.key());
        box.setChecked(always || shared.contains(source.key()));
        box.setEnabled(!always);
        box.setOnCheckedChangeListener((view, checked) -> {
            if (checked) {
                shared.add(source.key());
            } else {
                shared.remove(source.key());
            }
            store.save(Setting.SHARED_SENSORS, TextUtils.join(",", shared));
        });
        return box;
    }
}
