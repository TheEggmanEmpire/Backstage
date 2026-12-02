package com.eggman.backstage.companion;

import android.view.KeyEvent;
import android.view.MotionEvent;

interface IDesktopInputCallback {
    boolean onKey(in KeyEvent event, long deadlineUptimeMs);
    oneway void onMotion(in MotionEvent event);
    oneway void onWindowsChanged(int displayId);
}
