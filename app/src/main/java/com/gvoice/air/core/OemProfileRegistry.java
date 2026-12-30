/*
 * GVoice Air v2.0.1, Copyright 2026 ken-0819 (KeYanken)
 * SPDX-License-Identifier: Apache-2.0
 * https://github.com/ken-0819/GVoice-Air/tree/67223422fb703459f426bd1ab1b770d7ab8a3f8c
 * Modified for Deck. Extracted voice packages from OemProfileRegistry and
 * manufacturer/brand checks from DeviceDetector. Only public Build fields
 * are used. No private system properties, key bindings or app enumeration.
 */
package com.gvoice.air.core;

import android.os.Build;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

public final class OemProfileRegistry {
    private OemProfileRegistry() {}

    public static final String ROM_FAMILY = family();
    public static final Set<String> ASSISTANTS = packages(ROM_FAMILY);

    private static String family() {
        String mfg = safe(Build.MANUFACTURER);
        String brand = safe(Build.BRAND);
        String lowM = mfg.toLowerCase(Locale.ROOT);
        String lowB = brand.toLowerCase(Locale.ROOT);
        if (lowM.contains("vivo") || lowB.contains("vivo") || lowB.contains("iqoo")) return "OriginOS";
        if (lowM.contains("xiaomi") || lowB.contains("xiaomi") || lowB.contains("redmi") || lowB.contains("poco")) return "HyperOS";
        if (lowM.contains("oppo") || lowB.contains("oppo") || lowB.contains("oneplus") || lowB.contains("realme")) return "ColorOS";
        if (lowB.contains("honor") || lowM.contains("honor")) return "MagicOS";
        if (lowM.contains("huawei") || lowB.contains("huawei")) return "HarmonyOS";
        if (lowM.contains("samsung") || lowB.contains("samsung")) return "OneUI";
        if (lowM.contains("meizu") || lowB.contains("meizu")) return "Flyme";
        if (lowM.contains("nubia") || lowB.contains("nubia")
                || lowB.contains("redmagic") || lowM.contains("zte") || lowB.contains("zte")) return "MyOS";
        if (lowM.contains("motorola") || lowB.contains("motorola")
                || lowM.contains("lenovo") || lowB.contains("lenovo")) return "ZUI";
        if (lowM.contains("nothing") || lowB.contains("nothing") || lowB.contains("cmf")) return "NothingOS";
        if (lowM.contains("asus") || lowB.contains("asus")) return "ZenUI";
        if (lowM.contains("sony") || lowB.contains("sony")) return "XperiaUI";
        if (lowM.contains("transsion") || lowB.contains("tecno")
                || lowB.contains("infinix") || lowB.contains("itel")) return "HiOS";
        return "AOSP";
    }

    private static Set<String> packages(String fam) {
        List<String> assistPkgs;
        if ("OriginOS".equals(fam) || "FuntouchOS".equals(fam)) {
            assistPkgs = Arrays.asList(
                    "com.vivo.agent",
                    "com.vivo.ai.copilot",
                    "com.vivo.assistant",
                    "com.vivo.voicewakeup",
                    "com.vivo.aiengine"
            );
        } else if ("HyperOS".equals(fam)) {
            assistPkgs = Arrays.asList(
                    "com.miui.voiceassist",
                    "com.miui.voicetrigger",
                    "com.xiaomi.aiasst.service",
                    "com.xiaomi.voiceassistant"
            );
        } else if ("ColorOS".equals(fam)) {
            assistPkgs = Arrays.asList(
                    "com.heytap.speechassist",
                    "com.coloros.speechassist",
                    "com.oplus.speechassist",
                    "com.oppo.speechassist",
                    "com.oplus.breeno"
            );
        } else if ("HarmonyOS".equals(fam) || "MagicOS".equals(fam)) {
            boolean isHonor = "MagicOS".equals(fam);
            assistPkgs = isHonor
                    ? Arrays.asList("com.hihonor.magicvoice", "com.hihonor.voiceassistant", "com.hihonor.yoyo", "com.huawei.vassistant")
                    : Arrays.asList("com.huawei.vassistant", "com.huawei.hiassistant", "com.huawei.voicewakeup");
        } else if ("OneUI".equals(fam)) {
            assistPkgs = Arrays.asList("com.samsung.android.bixby.agent", "com.samsung.android.bixby.wakeup");
        } else if ("Flyme".equals(fam)) {
            assistPkgs = Arrays.asList("com.meizu.voiceassistant", "com.meizu.ai.assistant");
        } else if ("MyOS".equals(fam)) {
            assistPkgs = Arrays.asList("cn.nubia.voiceassistant", "com.zte.voiceassistant");
        } else if ("ZUI".equals(fam)) {
            assistPkgs = Arrays.asList("com.zui.voiceassistant", "com.lenovo.voiceassistant", "com.motorola.motoassistant");
        } else if ("NothingOS".equals(fam)) {
            assistPkgs = Arrays.asList("com.nothing.smartcenter");
        } else if ("HiOS".equals(fam)) {
            assistPkgs = Arrays.asList("com.transsion.aivoiceassistant", "com.transsion.ella");
        } else {
            assistPkgs = Collections.emptyList();
        }
        return Collections.unmodifiableSet(new HashSet<>(assistPkgs));
    }

    private static String safe(String s) {
        return s == null ? "" : s.trim();
    }
}
