package app.sphbuttons;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.app.Application;
import android.app.Notification;
import android.app.PendingIntent;
import android.content.Intent;
import android.graphics.drawable.Icon;
import android.os.Looper;
import android.os.Process;
import android.service.notification.StatusBarNotification;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowSettings;

/** Calls while driving: the call on the car screen, its buttons, and the display kept sideways. */
@RunWith(RobolectricTestRunner.class)
@Config(qualifiers = "w891dp-h411dp-land")
public class CallTest {
    private static final String DIALER = "com.samsung.android.dialer";
    private Application app;

    @Before
    public void setUp() {
        TestReset.all();
        app = RuntimeEnvironment.getApplication();
        AppLog.init(app);
        AppLog.clear(); // earlier tests in this process log their own names
        ShadowSettings.setCanDrawOverlays(true);
        CarMode.active = true;
    }

    @After
    public void tearDown() {
        CallScreen.quit(app);
        CarMode.active = false;
    }

    private PendingIntent press(String what) {
        return PendingIntent.getBroadcast(app, what.hashCode(), new Intent("test." + what), PendingIntent.FLAG_IMMUTABLE);
    }

    private static void idle() {
        shadowOf(Looper.getMainLooper()).idle();
    }

    /** As phone apps post it on Android 12+: CallStyle, with its buttons in the extras. */
    private StatusBarNotification styled(int type) {
        Notification n = new Notification.Builder(app, "calls").setSmallIcon(android.R.drawable.sym_action_call)
                .setCategory(Notification.CATEGORY_CALL).setContentTitle("Sam").setOngoing(true).build();
        n.extras.putInt("android.callType", type);
        if (type == 1) {
            n.extras.putParcelable("android.answerIntent", press("ANSWER"));
            n.extras.putParcelable("android.declineIntent", press("DECLINE"));
        } else {
            n.extras.putParcelable("android.hangUpIntent", press("HANGUP"));
            n.actions = new Notification.Action[]{
                    new Notification.Action.Builder(Icon.createWithResource(app, android.R.drawable.ic_menu_call), "End now", press("HANGUP")).build(),
                    new Notification.Action.Builder(Icon.createWithResource(app, android.R.drawable.ic_menu_call), "Speaker", press("SPEAKER")).build()};
        }
        return sbn(n);
    }

    private StatusBarNotification sbn(Notification n) {
        return new StatusBarNotification(DIALER, DIALER, 1, null, Process.myUid(), 0, 0, n, Process.myUserHandle(), System.currentTimeMillis());
    }

    private String lastPressed() {
        idle();
        java.util.List<Intent> all = shadowOf(app).getBroadcastIntents();
        for (int i = all.size() - 1; i >= 0; i--) {
            String a = all.get(i).getAction();
            if (a != null && a.startsWith("test.")) return a.substring(5);
        }
        return null;
    }

    @Test
    public void aCallComesUpOnTheCarScreenWithThePhoneAppsButtons() {
        assertTrue(CallWatcher.onPosted(app, styled(1)));
        idle();
        assertTrue(CallWatcher.active() && CallWatcher.ringing);
        assertEquals("Sam", CallWatcher.caller);
        assertEquals("[Answer, Decline]", titles());
        assertEquals(CarActivity.class.getName(), shadowOf(app).getNextStartedActivity().getComponent().getClassName());
        assertFalse("names stay out of the log", AppLog.recent(50).contains("Sam"));

        CallWatcher.onPosted(app, styled(2)); // answered
        idle();
        assertFalse(CallWatcher.ringing);
        assertTrue(CallWatcher.since > 0);
        assertEquals("the same button isn't shown twice", "[Hang up, Speaker]", titles());
        assertNull("the car screen isn't reopened for every update", shadowOf(app).getNextStartedActivity());
    }

    @Test
    public void thePhoneButtonAnswersEndsAndRejects() {
        CallWatcher.onPosted(app, styled(1));
        CallWatcher.phoneButton(app, "PHONE_LONG");
        assertEquals("DECLINE", lastPressed());
        CallWatcher.phoneButton(app, "PHONE");
        assertEquals("ANSWER", lastPressed());
        CallWatcher.onPosted(app, styled(2));
        CallWatcher.phoneButton(app, "PHONE");
        assertEquals("HANGUP", lastPressed());
        assertNull("other buttons do their normal thing in a call", CallWatcher.phoneButton(app, "NAVI"));
    }

    @Test
    public void olderPhoneAppsWithPlainButtonsWorkToo() {
        Notification n = new Notification.Builder(app, "calls").setSmallIcon(android.R.drawable.sym_action_call)
                .setCategory(Notification.CATEGORY_CALL).setContentTitle("Sam").build();
        n.actions = new Notification.Action[]{
                new Notification.Action.Builder(Icon.createWithResource(app, android.R.drawable.ic_menu_call), "Decline", press("DECLINE")).build(),
                new Notification.Action.Builder(Icon.createWithResource(app, android.R.drawable.ic_menu_call), "Answer", press("ANSWER")).build()};
        CallWatcher.onPosted(app, sbn(n));
        assertTrue(CallWatcher.ringing);
        CallWatcher.phoneButton(app, "PHONE");
        assertEquals("ANSWER", lastPressed());
    }

    @Test
    public void theDisplayIsHeldSidewaysOnlyForTheCall() {
        StatusBarNotification call = styled(1);
        CallWatcher.onPosted(app, call);
        idle();
        assertTrue(CallScreen.holding());
        CallWatcher.onRemoved(app, call);
        idle();
        assertFalse(CallScreen.holding());
        assertFalse(CallWatcher.active());
    }

    @Test
    public void theDisplayIsNeverLeftHeldWhenTheCarGoesOffMidCall() {
        CallWatcher.onPosted(app, styled(1));
        idle();
        assertTrue(CallScreen.holding());
        CarMode.quit(app, "test");
        idle();
        assertFalse(CallScreen.holding());
        assertFalse(CallWatcher.active());
    }

    @Test
    @Config(qualifiers = "w411dp-h891dp-port")
    public void anUprightPhoneIsNotTurnedSideways() {
        CallWatcher.onPosted(app, styled(1));
        idle();
        assertFalse(CallScreen.holding());
    }

    @Test
    public void aCallThatEndedUnseenIsForgotten() {
        CallWatcher.onPosted(app, styled(2));
        idle();
        CallWatcher.clearIfGone(app, new StatusBarNotification[0]);
        idle();
        assertFalse(CallWatcher.active() || CallScreen.holding());
    }

    @Test
    public void outsideTheCarNothingPopsUp() {
        CarMode.active = false;
        CallWatcher.onPosted(app, styled(1));
        idle();
        assertNull(shadowOf(app).getNextStartedActivity());
        assertFalse(CallScreen.holding());
    }

    @Test
    public void outsideTheCarTheLoudspeakerIsNotForced() {
        CarMode.active = false;
        Actions.prefs(app).edit().putString("call_audio", "speaker").apply();
        CallWatcher.onPosted(app, styled(2));
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(4));
        assertFalse(app.getSystemService(android.media.AudioManager.class).isSpeakerphoneOn());
        assertFalse(AppLog.recent(50).contains("Call: on the phone"));
    }

    private static String titles() {
        java.util.List<String> t = new java.util.ArrayList<>();
        for (CallWatcher.Action a : CallWatcher.actions()) t.add(a.title);
        return t.toString();
    }
}
