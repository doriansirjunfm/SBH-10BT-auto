package app.sphbuttons;

/** Clears app-wide state that would otherwise leak from one test into the next. */
final class TestReset {
    private TestReset() {}

    static void all() {
        AppLog.clearWatchers();
        MediaBridge.reset();
        CarBar.reset();
        CarMode.active = false;
        CarActivity.visible = false;
        Hub.session = null;
        Conversations.clear();
        NavWatcher.clear();
        NavWatcher.forgetDescribed();
        AutoReply.reset();
        CallWatcher.clear();
        BtLinks.reset();
        CarMode.lastQuit = -10_000;
        app.sphbuttons.ui.Knob.focusedLabel = null;
        AppLog.clearWatchers();
    }
}
