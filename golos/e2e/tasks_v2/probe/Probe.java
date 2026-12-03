/*
 * GOLOS K33 (emulator only): a UiAutomation client like uiautomator / Maestro / Appium, with or without
 * UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES, held for a while, to see what it does to the GOLOS
 * accessibility service. Run: am instrument -w -e keep 0|1 -e hold <s> org.golos.k33.probe/.Probe
 */
package org.golos.k33.probe;

import android.app.Instrumentation;
import android.app.UiAutomation;
import android.os.Bundle;
import android.view.accessibility.AccessibilityNodeInfo;

public class Probe extends Instrumentation {
    private Bundle args;

    @Override
    public void onCreate(Bundle arguments) {
        args = arguments;
        start();
    }

    @Override
    public void onStart() {
        boolean keep = "1".equals(args.getString("keep"));
        int hold = Integer.parseInt(args.getString("hold", "12"));
        int flags = keep ? UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES : 0;
        Bundle out = new Bundle();
        try {
            UiAutomation ua = getUiAutomation(flags);
            AccessibilityNodeInfo root = ua.getRootInActiveWindow();
            out.putString("root", root == null ? "null" : String.valueOf(root.getPackageName()));
            Thread.sleep(hold * 1000L);
            out.putString("result", "held " + hold + " s, flags=" + flags);
        } catch (Throwable t) {
            out.putString("result", "error " + t);
        }
        finish(0, out);
    }
}
