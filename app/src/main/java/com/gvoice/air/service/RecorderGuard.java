package com.gvoice.air.service;

import java.util.Locale;

/** Only inspect package/class/window metadata, never screen contents. */
final class RecorderGuard {
    private RecorderGuard() {}
    static boolean matches(CharSequence pkg, CharSequence window) {
        return marked(pkg) || marked(window);
    }
    private static boolean marked(CharSequence value) {
        if (value == null) return false;
        String s = value.toString().toLowerCase(Locale.ROOT);
        return s.contains("screenrecord") || s.contains("screen_record")
                || s.contains("screen record") || s.contains("screen-record")
                || s.contains("media_projection_permission") || s.contains("mediaprojectionpermission")
                || s.contains("录屏") || s.contains("屏幕录制") || s.contains("螢幕錄製") || s.contains("錄屏");
    }
}
