package app.sphbuttons;

import android.bluetooth.BluetoothDevice;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * Starts listening for the stereo after the phone restarts or updates this app,
 * and when the phone's Bluetooth connects to the stereo.
 */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context c, Intent intent) {
        String a = intent.getAction();
        if (a == null) return;
        boolean auto = Actions.prefs(c).getBoolean("start_on_boot", true);
        try {
            switch (a) {
                case Intent.ACTION_BOOT_COMPLETED:
                case Intent.ACTION_MY_PACKAGE_REPLACED:
                    // on demand (the default), nothing runs until the phone connects to the stereo
                    if (auto && !CrpService.onDemand(c)) CrpService.start(c);
                    break;
                case android.bluetooth.BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED:
                case android.bluetooth.BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED:
                    // connected for music only or calls only: start just the same (the ACL event may have been missed)
                    if (intent.getIntExtra(android.bluetooth.BluetoothProfile.EXTRA_STATE, -1) != android.bluetooth.BluetoothProfile.STATE_CONNECTED) return;
                    // fall through
                case BluetoothDevice.ACTION_ACL_CONNECTED: {
                    BluetoothDevice d = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
                    if (!auto || CrpService.running || !CrpService.looksLikeStereo(c, d)) return;
                    Intent i = new Intent(c, CrpService.class);
                    i.setAction(CrpService.ACTION_STEREO_SEEN);
                    i.putExtra(CrpService.EXTRA_ADDRESS, d.getAddress());
                    c.startForegroundService(i);
                    break;
                }
            }
        } catch (RuntimeException e) {
            // Android may refuse to start a background service (battery limits still on): ask with a tap instead.
            AppLog.init(c);
            AppLog.add("Could not start automatically (" + a + "): " + e.getMessage());
            if (!Intent.ACTION_BOOT_COMPLETED.equals(a) && !Intent.ACTION_MY_PACKAGE_REPLACED.equals(a)) askToConnect(c);
        }
    }

    /** A notification the user taps to connect, when Android didn't let the app start by itself. */
    static void askToConnect(Context c) {
        try {
            android.app.NotificationManager nm = c.getSystemService(android.app.NotificationManager.class);
            nm.createNotificationChannel(new android.app.NotificationChannel("connect", "Connect to the stereo",
                    android.app.NotificationManager.IMPORTANCE_DEFAULT));
            android.app.PendingIntent open = android.app.PendingIntent.getActivity(c, 2,
                    new Intent(c, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), android.app.PendingIntent.FLAG_IMMUTABLE);
            nm.notify(2, new android.app.Notification.Builder(c, "connect")
                    .setSmallIcon(R.drawable.ic_stat_car)
                    .setContentTitle("Tap to connect to the stereo")
                    .setContentText("Android didn't let SPH Buttons start by itself. Turn off its battery limits to stop this.")
                    .setContentIntent(open)
                    .setAutoCancel(true)
                    .build());
        } catch (RuntimeException ignored) {
        }
    }
}
