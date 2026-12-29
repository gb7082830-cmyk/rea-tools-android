package com.rea.tools;

import android.app.Activity;
import android.app.ActivityManager;
import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Point;
import android.os.Build;
import android.util.DisplayMetrics;
import android.view.Display;
import android.view.WindowManager;

import java.util.Arrays;
import java.util.Locale;

/**
 * Automatically detects the Android device model, hardware/OS capabilities, RAM,
 * CPU ABI, and live screen dimensions/density to drive adaptive native layouts.
 */
public final class DeviceProfile {
    public final String manufacturer;
    public final String brand;
    public final String model;
    public final String device;
    public final String hardware;
    public final String androidRelease;
    public final int sdkInt;
    public final String primaryAbi;
    public final String allAbis;
    public final boolean isArm64;
    public final long totalRamMb;
    public final long availRamMb;
    public final int widthPx;
    public final int heightPx;
    public final int widthDp;
    public final int heightDp;
    public final int smallestWidthDp;
    public final int densityDpi;
    public final boolean isLandscape;
    public final String screenClass;
    public final int gridColumns;
    public final int contentPadDp;
    public final int cardPadDp;
    public final float fontScale;
    public final int maxContentWidthDp;

    private DeviceProfile(Activity activity) {
        this.manufacturer = safe(Build.MANUFACTURER);
        this.brand = safe(Build.BRAND);
        this.model = safe(Build.MODEL);
        this.device = safe(Build.DEVICE);
        this.hardware = safe(Build.HARDWARE);
        this.androidRelease = safe(Build.VERSION.RELEASE);
        this.sdkInt = Build.VERSION.SDK_INT;

        String[] abis = Build.SUPPORTED_ABIS != null ? Build.SUPPORTED_ABIS : new String[]{};
        this.primaryAbi = abis.length > 0 ? abis[0] : "unknown";
        this.allAbis = abis.length > 0 ? String.join(", ", abis) : "unknown";
        boolean arm64 = false;
        for (String a : abis) {
            if ("arm64-v8a".equalsIgnoreCase(a)) { arm64 = true; break; }
        }
        this.isArm64 = arm64;

        long totalMb = 0, availMb = 0;
        try {
            ActivityManager am = (ActivityManager) activity.getSystemService(Context.ACTIVITY_SERVICE);
            if (am != null) {
                ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
                am.getMemoryInfo(mi);
                totalMb = mi.totalMem / (1024L * 1024L);
                availMb = mi.availMem / (1024L * 1024L);
            }
        } catch (Exception ignored) {}
        this.totalRamMb = totalMb;
        this.availRamMb = availMb;

        DisplayMetrics dm = new DisplayMetrics();
        int wPx = 0, hPx = 0;
        try {
            WindowManager wm = activity.getWindowManager();
            Display d = wm != null ? wm.getDefaultDisplay() : null;
            if (d != null) {
                d.getMetrics(dm);
                Point pt = new Point();
                d.getRealSize(pt);
                wPx = pt.x > 0 ? pt.x : dm.widthPixels;
                hPx = pt.y > 0 ? pt.y : dm.heightPixels;
            }
        } catch (Exception ignored) {}
        if (dm.density <= 0) dm = activity.getResources().getDisplayMetrics();
        if (wPx <= 0) wPx = dm.widthPixels;
        if (hPx <= 0) hPx = dm.heightPixels;

        float density = dm.density > 0 ? dm.density : 2f;
        this.widthPx = wPx;
        this.heightPx = hPx;
        this.widthDp = Math.round(dm.widthPixels / density);
        this.heightDp = Math.round(dm.heightPixels / density);
        this.densityDpi = dm.densityDpi;

        Configuration cfg = activity.getResources().getConfiguration();
        this.smallestWidthDp = cfg.smallestScreenWidthDp > 0
                ? cfg.smallestScreenWidthDp
                : Math.min(this.widthDp, this.heightDp);
        this.isLandscape = cfg.orientation == Configuration.ORIENTATION_LANDSCAPE || this.widthDp > this.heightDp;

        // Classify screen & tune adaptive layout tokens automatically
        if (this.smallestWidthDp >= 600) {
            this.screenClass = "Tablet";
            this.gridColumns = this.isLandscape ? 4 : 3;
            this.contentPadDp = 18;
            this.cardPadDp = 16;
            this.fontScale = 1.06f;
            this.maxContentWidthDp = 960;
        } else if (this.widthDp >= 640 && this.isLandscape) {
            this.screenClass = "Phone (Wide Landscape)";
            this.gridColumns = 4;
            this.contentPadDp = 16;
            this.cardPadDp = 14;
            this.fontScale = 1.0f;
            this.maxContentWidthDp = 900;
        } else if (this.smallestWidthDp < 360) {
            this.screenClass = "Compact Phone";
            this.gridColumns = 1;
            this.contentPadDp = 8;
            this.cardPadDp = 10;
            this.fontScale = 0.92f;
            this.maxContentWidthDp = 0;
        } else if (this.smallestWidthDp >= 412) {
            this.screenClass = "Large Phone";
            this.gridColumns = 2;
            this.contentPadDp = 14;
            this.cardPadDp = 15;
            this.fontScale = 1.02f;
            this.maxContentWidthDp = 0;
        } else {
            this.screenClass = "Standard Phone";
            this.gridColumns = 2;
            this.contentPadDp = 12;
            this.cardPadDp = 14;
            this.fontScale = 1.0f;
            this.maxContentWidthDp = 0;
        }
    }

    public static DeviceProfile detect(Activity activity) {
        return new DeviceProfile(activity);
    }

    public String displayModel() {
        if (model.toLowerCase(Locale.ROOT).startsWith(manufacturer.toLowerCase(Locale.ROOT))) {
            return model;
        }
        return (manufacturer + " " + model).trim();
    }

    public String orientationLabel() {
        return isLandscape ? "Landscape" : "Portrait";
    }

    public String summaryLine() {
        return displayModel() + " · " + screenClass + " · " + widthDp + "×" + heightDp + "dp";
    }

    public String detailedReport() {
        return "Model:       " + displayModel() + " (brand: " + brand + ", device: " + device + ")\n"
                + "Hardware:    " + hardware + "\n"
                + "Android:     " + androidRelease + " (API " + sdkInt + ")\n"
                + "CPU ABI:     " + allAbis + (isArm64 ? " [ARM64 OK]" : " [ARM64 MISSING]") + "\n"
                + "RAM:         " + availRamMb + " MiB free / " + totalRamMb + " MiB total\n"
                + "Screen:      " + widthPx + "×" + heightPx + " px (" + widthDp + "×" + heightDp + " dp)\n"
                + "Density:     " + densityDpi + " dpi · sw" + smallestWidthDp + "dp · " + orientationLabel() + "\n"
                + "Auto Layout: " + screenClass + " · " + gridColumns + " cols · pad " + contentPadDp + "dp · scale " + String.format(Locale.US, "%.2fx", fontScale);
    }

    private static String safe(String s) {
        return s == null ? "unknown" : s.trim();
    }
}
