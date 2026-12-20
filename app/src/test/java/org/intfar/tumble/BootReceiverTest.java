package org.intfar.tumble;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.robolectric.Shadows.shadowOf;

import android.app.Application;
import android.content.Intent;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;

@RunWith(RobolectricTestRunner.class)
public class BootReceiverTest {
    private final Application app = RuntimeEnvironment.getApplication();

    private Intent startedAfter(String action) {
        new BootReceiver().onReceive(app, new Intent(action));
        return shadowOf(app).getNextStartedService();
    }

    @Test
    public void startsAfterARebootOrAnUpdate() {
        for (String action : new String[] {
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED}) {
            Intent started = startedAfter(action);
            assertNotNull(action, started);
            assertEquals(TumbleService.class.getName(), started.getComponent().getClassName());
        }
    }

    @Test
    public void ignoresAnythingElse() {
        assertNull(startedAfter(Intent.ACTION_POWER_CONNECTED));
        assertNull(startedAfter(null));
    }

    @Test
    public void staysOffOnceTheOwnerStoppedIt() {
        TumbleService.stop(app);
        assertNull(startedAfter(Intent.ACTION_BOOT_COMPLETED));
        TumbleService.start(app);
        assertNotNull(shadowOf(app).getNextStartedService());
        assertNotNull(startedAfter(Intent.ACTION_BOOT_COMPLETED));
    }
}
