/*
 * GVoice Air v2.0.1, Copyright 2026 ken-0819 (KeYanken)
 * SPDX-License-Identifier: Apache-2.0
 * https://github.com/ken-0819/GVoice-Air/tree/67223422fb703459f426bd1ab1b770d7ab8a3f8c
 * Modified for Deck. Voice-only extraction from VolumeKeyAccessibilityService.
 * The host supplies consent, the system-package check and the destination.
 * Prefer the event source, then look up just the affected window. No volume
 * gestures, screen search, forced process stops or third-party launches.
 */
package com.gvoice.air.service;

import android.accessibilityservice.AccessibilityService;
import android.app.KeyguardManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Rect;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.SparseBooleanArray;
import android.view.Display;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import com.gvoice.air.core.OemProfileRegistry;
import java.util.List;
import java.util.Locale;

public abstract class VoiceInterceptor extends ContextWrapper {
    private final AccessibilityService service;
    private boolean running;
    private final SparseBooleanArray changed = new SparseBooleanArray();
    private final SparseBooleanArray excluded = new SparseBooleanArray();
    private static final int OPENING = AccessibilityEvent.WINDOWS_CHANGE_ADDED
            | AccessibilityEvent.WINDOWS_CHANGE_ACTIVE | AccessibilityEvent.WINDOWS_CHANGE_FOCUSED;

    protected VoiceInterceptor(AccessibilityService service) {
        super(service);
        this.service = service;
    }

    protected abstract boolean enabled();
    protected abstract boolean allowLocked();
    protected abstract boolean canForward(String pkg, boolean locked);
    protected abstract void forward(String pkg, boolean locked);
    protected abstract void trace(String stage);

    private static final long INTERCEPT_COOLDOWN_MS = 1400L;
    private static final long WINDOW_SCAN_MIN_INTERVAL_MS = 110L;
    private static final long SCREEN_OFF_SUPPRESS_MS = 1600L;
    private static final long CIRCUIT_WINDOW_MS = 10_000L;
    private static final long CIRCUIT_MUTE_MS = 25_000L;
    private static final int CIRCUIT_MAX_HITS = 3;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private volatile long lastInterceptAtMs = 0L;
    private volatile long lastWindowScanAtMs = 0L;
    private volatile long lastScreenOffAtMs = 0L;
    private volatile long lastScreenOnAtMs = 0L;
    private volatile long lastLockedAtMs = 0L;
    private volatile boolean wasKeyguardLocked = false;
    private volatile int lastInterceptedWinId = -1;
    private boolean screenReceiverRegistered = false;
    private Runnable pendingInterceptLaunchTask = null;
    private boolean pendingTrailingWindowScan = false;
    private final Runnable trailingWindowScanTask = () -> {
        pendingTrailingWindowScan = false;
        if (running) {
            handleInteractiveWindowsScan(null);
        }
    };
    private final BroadcastReceiver screenStateReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null || intent.getAction() == null) return;
            String act = intent.getAction();
            long now = SystemClock.uptimeMillis();
            if (Intent.ACTION_SCREEN_OFF.equals(act)) {
                lastScreenOffAtMs = now;
                lastLockedAtMs = now;
                wasKeyguardLocked = true;
                cancelTrailingWindowScan();
                changed.clear();
                cancelPendingInterceptLaunch();
            } else if (Intent.ACTION_SCREEN_ON.equals(act)) {
                lastScreenOnAtMs = now;
            } else if (Intent.ACTION_USER_PRESENT.equals(act)) {
                wasKeyguardLocked = false;
                lastLockedAtMs = 0L;
            }
        }
    };
    private String circuitPkg = "";
    private long circuitWindowStartMs = 0L;
    private int circuitHitCount = 0;
    private String circuitMutedPkg = "";
    private long circuitMutedUntilMs = 0L;

    public final void observe(AccessibilityEvent event) {
        final int type = event.getEventType();
        if (type != AccessibilityEvent.TYPE_WINDOWS_CHANGED &&
                type != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return;
        if (!enabled()) {
            if (running) close();
            return;
        }
        if (Build.VERSION.SDK_INT >= 33 && event.getDisplayId() > Display.DEFAULT_DISPLAY) return;
        if (!running) {
            running = true;
            registerScreenStateReceiverSafe();
        }
        try {
            handleAccessibilityEventInternal(event);
        } catch (RuntimeException ignored) {
            trace("window-unavailable");
        }
    }

    public final void close() {
        running = false;
        cancelTrailingWindowScan();
        cancelPendingInterceptLaunch();
        unregisterScreenStateReceiverSafe();
        changed.clear();
        excluded.clear();
        lastInterceptedWinId = -1;
    }

    private void registerScreenStateReceiverSafe() {
        if (screenReceiverRegistered) return;
        try {
            IntentFilter f = new IntentFilter();
            f.addAction(Intent.ACTION_SCREEN_OFF);
            f.addAction(Intent.ACTION_SCREEN_ON);
            f.addAction(Intent.ACTION_USER_PRESENT);
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(screenStateReceiver, f, Context.RECEIVER_NOT_EXPORTED);
            } else {
                registerReceiver(screenStateReceiver, f);
            }
            screenReceiverRegistered = true;
            try {
                KeyguardManager km = (KeyguardManager) getSystemService(Context.KEYGUARD_SERVICE);
                wasKeyguardLocked = (km != null && km.isKeyguardLocked());
            } catch (Throwable ignored) {}
        } catch (Throwable ignored) {}
    }

    private void unregisterScreenStateReceiverSafe() {
        if (!screenReceiverRegistered) return;
        screenReceiverRegistered = false;
        try {
            unregisterReceiver(screenStateReceiver);
        } catch (Throwable ignored) {}
    }

    private void cancelPendingInterceptLaunch() {
        Runnable r = pendingInterceptLaunchTask;
        pendingInterceptLaunchTask = null;
        if (r != null) {
            handler.removeCallbacks(r);
        }
    }

    private void scheduleInterceptLaunch(final Runnable task, long delayMs) {
        cancelPendingInterceptLaunch();
        Runnable wrapped = () -> {
            pendingInterceptLaunchTask = null;
            if (!running || !enabled() || isScreenOffOrJustLocked()) {
                return;
            }
            task.run();
        };
        pendingInterceptLaunchTask = wrapped;
        handler.postDelayed(wrapped, Math.max(0L, delayMs));
    }

    /**
     * 熄屏/锁屏瞬间防误唤保护：
     * 短按电源键熄屏时，国产助手残留窗口或锁屏过渡事件会触发 TYPE_WINDOWS_CHANGED，
     * 必须在非亮屏交互态、刚收到 ACTION_SCREEN_OFF 或刚从解锁切入锁屏的过渡窗口内彻底禁止拦截唤起。
     */
    private boolean isScreenOffOrJustLocked() {
        long now = SystemClock.uptimeMillis();
        try {
            PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
            if (pm != null && !pm.isInteractive()) {
                if (lastScreenOffAtMs < lastScreenOnAtMs || lastScreenOffAtMs == 0L) {
                    lastScreenOffAtMs = now;
                }
                return true;
            }
        } catch (Throwable ignored) {}

        try {
            KeyguardManager km = (KeyguardManager) getSystemService(Context.KEYGUARD_SERVICE);
            if (km != null) {
                boolean locked = km.isKeyguardLocked();
                if (locked && !wasKeyguardLocked) {
                    lastLockedAtMs = now;
                } else if (!locked) {
                    lastLockedAtMs = 0L;
                }
                wasKeyguardLocked = locked;
            }
        } catch (Throwable ignored) {}

        long offAt = lastScreenOffAtMs;
        if (offAt > 0L && offAt >= lastScreenOnAtMs && (now - offAt) < SCREEN_OFF_SUPPRESS_MS) {
            return true;
        }
        long lockAt = lastLockedAtMs;
        if (lockAt > 0L && (now - lockAt) < SCREEN_OFF_SUPPRESS_MS) {
            return true;
        }
        return wasKeyguardLocked && !allowLocked();
    }

    private long recorderGraceUntilMs;

    private void protectRecorderStart() {
        changed.clear();
        recorderGraceUntilMs = SystemClock.uptimeMillis() + 1500L;
        cancelPendingInterceptLaunch();
        cancelTrailingWindowScan();
    }

    private boolean skipAssistantIntercept(String pkg, String window) {
        return SystemClock.uptimeMillis() < recorderGraceUntilMs || RecorderGuard.matches(pkg, window)
                || "com.android.systemui".equals(pkg);
    }

    private void handleAccessibilityEventInternal(AccessibilityEvent event) {
        if (event == null) return;
        int evType = event.getEventType();
        if (RecorderGuard.matches(event.getPackageName(), event.getClassName())) {
            if (evType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED || evType == AccessibilityEvent.TYPE_WINDOWS_CHANGED) {
                protectRecorderStart();
            }
            return;
        }

        int id = event.getWindowId();
        if (evType == AccessibilityEvent.TYPE_WINDOWS_CHANGED) {
            int ch = event.getWindowChanges();
            if ((ch & AccessibilityEvent.WINDOWS_CHANGE_REMOVED) != 0) {
                changed.delete(id);
                excluded.delete(id);
                if (lastInterceptedWinId == id) lastInterceptedWinId = -1;
                if ((ch & OPENING) == 0) return;
            }
            // Layout, title, layer and region changes alone cannot open a board.
            if (ch != 0 && (ch & OPENING) == 0) return;
        }
        if (id >= 0 && id == lastInterceptedWinId) return;
        long now = SystemClock.uptimeMillis();
        if (now < recorderGraceUntilMs || now - lastInterceptAtMs < INTERCEPT_COOLDOWN_MS) return;
        String pkg = event.getPackageName() == null ? "" : event.getPackageName().toString();
        String cls = event.getClassName() == null ? "" : event.getClassName().toString().toLowerCase(Locale.ROOT);
        boolean named = !pkg.isEmpty() && !"android".equals(pkg);
        if (named && !matchesAssistant(pkg, cls)) return;
        if (evType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            if (!named) return;
            if (ignoredActivity(cls)) {
                if (id >= 0) excluded.put(id, true);
                changed.delete(id);
                return;
            }
        }

        if (excluded.get(id)) return;
        // Keep the latest id from each window in a burst. The event itself
        // belongs to Android and is never retained after this callback.
        changed.put(id, true);
        handleInteractiveWindowsScan(event);
    }

    private boolean matchesAssistant(String pkg, String window) {
        // Deck only subscribes to voice, never screen search.
        if (isDedicatedCirclePkg(pkg)) return false;
        return OemProfileRegistry.ASSISTANTS.contains(pkg)
                || isLikelyOfficialAssistantWindow(OemProfileRegistry.ROM_FAMILY, pkg, window);
    }

    private static boolean isDedicatedCirclePkg(String pkgLow) {
        return pkgLow.equals("com.vivo.contentcatcher")
                || pkgLow.equals("com.vivo.ai.vision")
                || pkgLow.equals("com.vivo.ai.circle")
                || pkgLow.equals("com.miui.contentextension")
                || pkgLow.equals("com.xiaomi.aiasst.vision")
                || pkgLow.equals("com.coloros.directui")
                || pkgLow.equals("com.oplus.directui")
                || pkgLow.equals("com.heytap.directui")
                || pkgLow.equals("com.huawei.hitouch")
                || pkgLow.equals("com.hihonor.hitouch")
                || pkgLow.equals("com.hihonor.magictext")
                || pkgLow.equals("com.meizu.aicy.vision")
                || pkgLow.equals("com.meizu.contentextension");
    }

    private static boolean ignoredActivity(String cls) {
        int dot = cls.lastIndexOf('.');
        String name = cls.substring(dot + 1);
        return name.contains("setting") || name.contains("permission") || name.contains("privacy")
                || name.contains("onboard") || name.contains("training") || name.contains("login")
                || name.contains("guide") || name.contains("consent") || name.contains("enroll");
    }

    private void cancelTrailingWindowScan() {
        pendingTrailingWindowScan = false;
        handler.removeCallbacks(trailingWindowScanTask);
    }

    private void handleInteractiveWindowsScan(AccessibilityEvent direct) {
        long now = SystemClock.uptimeMillis();
        long elapsed = now - lastWindowScanAtMs;
        if (elapsed < WINDOW_SCAN_MIN_INTERVAL_MS) {
            // Leading + Trailing 防漏扫：冷却期内新到达的浮层事件不直接丢弃，挂一次合并尾随补扫，
            // 彻底消除「边缘流光先触发 -> 50ms 后语音底栏滑出被节流丢弃 -> 干等 500ms 动画播完才拦截」问题。
            if (!pendingTrailingWindowScan) {
                pendingTrailingWindowScan = true;
                long delay = Math.max(16L, WINDOW_SCAN_MIN_INTERVAL_MS - elapsed);
                handler.postDelayed(trailingWindowScanTask, delay);
            }
            return;
        }
        cancelTrailingWindowScan();
        lastWindowScanAtMs = now;

        try {
            if (now - lastInterceptAtMs < INTERCEPT_COOLDOWN_MS || now < recorderGraceUntilMs) return;
            if (changed.size() == 0 || !enabled() || isScreenOffOrJustLocked()) return;
            if (inspectSource(direct)) return;
            inspectChangedWindow();
        } catch (RuntimeException ignored) {
            trace("window-unavailable");
        } finally {
            changed.clear();
        }
    }

    // Resolve a single owner. API 33+ accepts zero prefetch flags, so this
    // never asks Android for ancestors or descendants of the source.
    private boolean inspectSource(AccessibilityEvent event) {
        AccessibilityNodeInfo source = null;
        if (Build.VERSION.SDK_INT >= 33) {
            if (event != null) source = event.getSource(0);
            if (source == null) source = service.getRootInActiveWindow(0);
        } else if (event != null && event.getEventType() == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            source = event.getSource();
        }
        if (source == null) return false;
        try {
            int id = source.getWindowId();
            if (!changed.get(id) && !changed.get(-1)) return false;
            if (excluded.get(id) || lastInterceptedWinId == id) return true;
            if (source.getPackageName() == null) return false;
            String pkg = source.getPackageName().toString();
            if (RecorderGuard.matches(pkg, source.getClassName())) {
                protectRecorderStart();
                return true;
            }
            if (!matchesAssistant(pkg, "")) return changed.size() == 1 && changed.get(id);
            AccessibilityWindowInfo window = source.getWindow();
            if (window == null) return false;
            inspect(window, source);
            return true;
        } finally {
            recycleQuietly(source);
        }
    }

    private void inspectChangedWindow() {
        // Anonymous changes do not include a package. Use window metadata to
        // select one owner, never walk every window's accessibility nodes.
        List<AccessibilityWindowInfo> windows = service.getWindows();
        if (windows == null || windows.isEmpty()) return;
        AccessibilityWindowInfo target = null;
        for (AccessibilityWindowInfo w : windows) {
            if (w == null || (!w.isActive() && !w.isFocused())) continue;
            if (RecorderGuard.matches(null, w.getTitle())) {
                protectRecorderStart();
                return;
            }
            if (w.getId() == lastInterceptedWinId || excluded.get(w.getId())) continue;
            if (!changed.get(w.getId()) && !changed.get(-1)) continue;
            if (target == null || w.isFocused()) target = w;
        }
        if (target != null) inspect(target, null);
    }

    private boolean inspect(AccessibilityWindowInfo win, AccessibilityNodeInfo source) {
        if (!win.isFocused() && !win.isActive()) return false;
        if (Build.VERSION.SDK_INT >= 30 && win.getDisplayId() != Display.DEFAULT_DISPLAY) return false;
        if (win.getId() == lastInterceptedWinId) return false;
        int screenH = Math.max(1, getResources().getDisplayMetrics().heightPixels);
        Rect winBounds = new Rect();
        // 前置跳过输入法、无障碍叠层、分屏条，绝不触发无意义的 win.getRoot() IPC
        int wType = win.getType();
        if (wType == AccessibilityWindowInfo.TYPE_INPUT_METHOD
                || wType == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY
                || wType == AccessibilityWindowInfo.TYPE_SPLIT_SCREEN_DIVIDER) {
            return false;
        }
        // 前置过滤 0x0 隐藏窗、极小像素条与左右侧细长手势返回边缘窗（保留底部刚滑出的语音条，实现首帧抢拦）
        try {
            win.getBoundsInScreen(winBounds);
            if (winBounds.width() <= 0 || winBounds.height() < 16) {
                return false;
            }
            if (winBounds.width() < 48 && winBounds.height() < 48) {
                return false;
            }
            if (winBounds.width() < 48 && winBounds.height() > screenH * 0.2f) {
                return false;
            }
        } catch (RuntimeException ignored) { return false; }

        String winTitle = win.getTitle() != null ? win.getTitle().toString().toLowerCase(Locale.ROOT) : "";
        if (isSystemGestureOrBarTitle(winTitle)) {
            return false;
        }

        AccessibilityNodeInfo root = source;
        try {
            if (root == null) root = Build.VERSION.SDK_INT >= 33 ? win.getRoot(0) : win.getRoot();
            if (root == null || root.getPackageName() == null || root.getWindowId() != win.getId()) return false;
            String winPkg = root.getPackageName().toString();
            if (RecorderGuard.matches(winPkg, winTitle)) {
                protectRecorderStart();
                return false;
            }
            if (!matchesAssistant(winPkg, winTitle) || ignoredActivity(winTitle)) return false;
            if (!tryInterceptDomesticAssistant(winPkg, winTitle)) return false;
            lastInterceptedWinId = win.getId();
            return true;
        } finally {
            if (source == null) recycleQuietly(root);
        }
    }

    private static boolean isSystemGestureOrBarTitle(String titleLow) {
        if (titleLow == null || titleLow.isEmpty()) return false;
        return titleLow.contains("statusbar") || titleLow.contains("navigationbar")
                || titleLow.contains("edgeback") || titleLow.contains("edge_back")
                || titleLow.contains("gesture") || titleLow.contains("inputmethod");
    }

    private static void recycleQuietly(AccessibilityNodeInfo node) {
        if (node == null) return;
        try {
            node.recycle();
        } catch (Throwable ignored) {}
    }

    private boolean isInterceptCircuitMuted(String pkg) {
        if (pkg == null || pkg.isEmpty()) return false;
        return pkg.equals(circuitMutedPkg) && SystemClock.uptimeMillis() < circuitMutedUntilMs;
    }

    private boolean recordAndCheckCircuitBreaker(String pkg) {
        long now = SystemClock.uptimeMillis();
        if (pkg == null) return false;
        if (!pkg.equals(circuitPkg) || (now - circuitWindowStartMs) > CIRCUIT_WINDOW_MS) {
            circuitPkg = pkg;
            circuitWindowStartMs = now;
            circuitHitCount = 1;
            return false;
        }
        circuitHitCount++;
        if (circuitHitCount > CIRCUIT_MAX_HITS) {
            circuitMutedPkg = pkg;
            circuitMutedUntilMs = now + CIRCUIT_MUTE_MS;
            trace("voice-circuit-muted");
            return true;
        }
        return false;
    }

    private boolean tryInterceptDomesticAssistant(String pkg, String clsLow) {
        if (skipAssistantIntercept(pkg, clsLow)) return false;
        // 官方助手拦截替换（绝不拦截自身与系统设置页，熄屏/锁屏瞬间绝不误唤）
        if (!enabled()) return false;
        if (isScreenOffOrJustLocked()) return false;
        if (getPackageName().equals(pkg) || isSystemSettingsPackage(pkg)) return false;

        long now = SystemClock.uptimeMillis();
        if (now - lastInterceptAtMs < INTERCEPT_COOLDOWN_MS) return false;
        if (isInterceptCircuitMuted(pkg)) return false;

        boolean locked = wasKeyguardLocked;
        if (!canForward(pkg, locked)) {
            trace("voice-not-ready");
            return false;
        }
        if (recordAndCheckCircuitBreaker(pkg)) return false;

        lastInterceptAtMs = now;
        cancelTrailingWindowScan();

        // 1. 先退掉国产助手语音窗口
        try {
            if (!service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)) {
                trace("back-refused");
                return false;
            }
        } catch (RuntimeException ignored) { return false; }

        // 2. 极短独占音频焦点脉冲（35ms）：立即抢断国产助手占麦并在转接前主动归还，绝不与目标 AI 抢麦
        releaseDomesticAssistantMic();

        // GVoice's non-privileged third-party handoff delay.
        trace("assistant-intercepted");
        scheduleInterceptLaunch(() -> {
            if (locked == wasKeyguardLocked) forward(pkg, locked);
        }, 110L);
        return true;
    }

    private void releaseDomesticAssistantMic() {
        try {
            AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
            if (am == null) return;
            if (Build.VERSION.SDK_INT >= 26) {
                AudioAttributes attrs = new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build();
                AudioFocusRequest req = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
                        .setAudioAttributes(attrs)
                        .setOnAudioFocusChangeListener(focusChange -> {})
                        .build();
                am.requestAudioFocus(req);
                handler.postDelayed(() -> {
                    try { am.abandonAudioFocusRequest(req); } catch (Throwable ignored) {}
                }, 35L);
            }
        } catch (Throwable ignored) {}
    }

    private boolean isSystemSettingsPackage(String pkg) {
        if (pkg == null) return false;
        String low = pkg.toLowerCase(Locale.ROOT);
        return low.equals("com.android.settings")
                || low.equals("com.vivo.settings")
                || low.equals("com.miui.securitycenter")
                || low.equals("com.coloros.settings");
    }

    private boolean isLikelyOfficialAssistantWindow(String romFamily, String pkg, String clsLow) {
        if ("OriginOS".equals(romFamily) || "FuntouchOS".equals(romFamily)) {
            if ((pkg.startsWith("com.vivo.ai.") || pkg.contains("voicewakeup"))
                    && (clsLow.contains("agent") || clsLow.contains("voice") || clsLow.contains("copilot") || clsLow.contains("assist") || pkg.contains("voicewakeup"))) {
                return true;
            }
        }
        if ("HyperOS".equals(romFamily) && (pkg.contains("voiceassist") || pkg.contains("aiasst") || pkg.contains("voicetrigger"))) {
            return true;
        }
        if ("ColorOS".equals(romFamily) && (pkg.contains("speechassist") || pkg.contains("breeno"))) {
            return true;
        }
        if (("HarmonyOS".equals(romFamily) || "MagicOS".equals(romFamily))
                && (pkg.contains("vassistant") || pkg.contains("magicvoice") || pkg.contains("voiceassistant") || pkg.contains("yoyo") || pkg.contains("voicewakeup"))) {
            return true;
        }
        if ("OneUI".equals(romFamily) && pkg.contains("bixby")) {
            return true;
        }
        if (("Flyme".equals(romFamily) || "MyOS".equals(romFamily) || "ZUI".equals(romFamily) || "HiOS".equals(romFamily))
                && (pkg.contains("voiceassistant") || pkg.contains("aivoiceassistant") || pkg.contains("motoassistant"))) {
            return true;
        }
        return false;
    }
}
