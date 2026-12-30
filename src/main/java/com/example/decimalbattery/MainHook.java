package com.example.decimalbattery;

import android.content.Context;
import android.os.BatteryManager;
import android.os.SystemClock;
import android.widget.TextView;

import java.io.BufferedReader;
import java.io.FileReader;
import java.util.Locale;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

public class MainHook implements IXposedHookLoadPackage {

    private int lastIntLevel = -1;
    private long lastLevelChangeTime = 0L;
    private long avgStepDurationMs = 420_000L;

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        if (!lpparam.packageName.equals("com.android.systemui")) return;

        Class<?> batteryMeterViewClass = XposedHelpers.findClassIfExists(
                "com.android.systemui.battery.BatteryMeterView",
                lpparam.classLoader
        );

        if (batteryMeterViewClass == null) {
            XposedBridge.log("DecimalBattery: BatteryMeterView not found");
            return;
        }

        XposedHelpers.findAndHookMethod(
                batteryMeterViewClass,
                "updatePercentText",
                new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            Object view = param.thisObject;
                            TextView percentView = (TextView) XposedHelpers.getObjectField(view, "mBatteryPercentView");
                            if (percentView == null) return;

                            int intLevel = XposedHelpers.getIntField(view, "mLevel");
                            Context context = (Context) XposedHelpers.getObjectField(view, "mContext");

                            double exactPercent = getExactBatteryPercent(context, intLevel);
                            String formatted = String.format(Locale.US, "%.1f%%", exactPercent);

                            percentView.setText(formatted);
                        } catch (Throwable t) {
                            XposedBridge.log("DecimalBattery error: " + t.getMessage());
                        }
                    }
                }
        );
    }

    private double getExactBatteryPercent(Context context, int intLevel) {
        try {
            BatteryManager bm = (BatteryManager) context.getSystemService(Context.BATTERY_SERVICE);
            if (bm != null) {
                long chargeCounter = bm.getLongProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER);
                long fullCapacity = readSysFsLong("/sys/class/power_supply/battery/charge_full");
                if (fullCapacity <= 0) {
                    fullCapacity = 5_000_000L;
                }
                if (chargeCounter > 0) {
                    double pct = (chargeCounter * 100.0) / fullCapacity;
                    if (pct > 0 && pct <= 100.0) {
                        return pct;
                    }
                }
            }
        } catch (Throwable ignored) {}

        long now = readSysFsLong("/sys/class/power_supply/battery/charge_now");
        long full = readSysFsLong("/sys/class/power_supply/battery/charge_full");
        if (now > 0 && full > 0) {
            double pct = (now * 100.0) / full;
            if (pct > 0 && pct <= 100.0) {
                return pct;
            }
        }

        long currentTime = SystemClock.elapsedRealtime();
        if (lastIntLevel != intLevel) {
            if (lastIntLevel != -1 && lastLevelChangeTime > 0 && Math.abs(lastIntLevel - intLevel) == 1) {
                long diff = currentTime - lastLevelChangeTime;
                if (diff > 30_000L && diff < 3_600_000L) {
                    avgStepDurationMs = diff;
                }
            }
            lastIntLevel = intLevel;
            lastLevelChangeTime = currentTime;
            return intLevel + 0.9;
        }

        long elapsed = currentTime - lastLevelChangeTime;
        double fraction = 0.9 - (elapsed / (double) avgStepDurationMs);
        if (fraction < 0.0) fraction = 0.0;
        if (fraction > 0.9) fraction = 0.9;

        return intLevel + fraction;
    }

    private long readSysFsLong(String path) {
        try (BufferedReader br = new BufferedReader(new FileReader(path))) {
            String line = br.readLine();
            return line != null ? Long.parseLong(line.trim()) : -1;
        } catch (Throwable e) {
            return -1;
        }
    }
}
