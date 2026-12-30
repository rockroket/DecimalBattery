package com.example.decimalbattery;

import android.content.Context;
import android.os.BatteryManager;
import android.os.Handler;
import android.os.Looper;
import android.widget.TextView;

import java.util.Locale;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

public class MainHook implements IXposedHookLoadPackage {

    private long calibratedFullCapacity = 5_087_000L; // реальная ёмкость по данным контроллера
    private int lastCalibratedLevel = -1;
    private boolean tickerStarted = false;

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

                            // Запускаем периодическое обновление каждые 10 секунд
                            if (!tickerStarted) {
                                tickerStarted = true;
                                Handler handler = new Handler(Looper.getMainLooper());
                                handler.postDelayed(new Runnable() {
                                    @Override
                                    public void run() {
                                        try {
                                            XposedHelpers.callMethod(view, "updatePercentText");
                                        } catch (Throwable ignored) {}
                                        handler.postDelayed(this, 10_000L);
                                    }
                                }, 10_000L);
                            }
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
                if (chargeCounter > 0 && intLevel > 0) {
                    // Автокалибровка полной ёмкости при смене целого процента
                    if (lastCalibratedLevel != intLevel) {
                        lastCalibratedLevel = intLevel;
                        long estimatedFull = (long) (chargeCounter / (intLevel / 100.0));
                        if (estimatedFull > 3_500_000L && estimatedFull < 6_500_000L) {
                            calibratedFullCapacity = estimatedFull;
                        }
                    }

                    double pct = (chargeCounter * 100.0) / calibratedFullCapacity;
                    // Привязываем дробь к текущему целому уровню (например, для 78% диапазон 78.0 - 78.9)
                    double minBound = intLevel;
                    double maxBound = Math.min(100.0, intLevel + 0.9);
                    if (pct < minBound) pct = minBound;
                    if (pct > maxBound) pct = maxBound;
                    return pct;
                }
            }
        } catch (Throwable ignored) {}

        return intLevel;
    }
}
