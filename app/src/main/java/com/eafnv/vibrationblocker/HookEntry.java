package com.eafnv.vibrationblocker;

import android.os.Build;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XC_MethodHook.MethodHookParam;
import de.robv.android.xposed.XC_MethodReplacement;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

public class HookEntry implements IXposedHookLoadPackage {

    private static final String TAG = "VibBlocker";
    private static final String MODULE_PKG = "com.eafnv.vibrationblocker";

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        // 自hook激活检测
        if (MODULE_PKG.equals(lpparam.packageName)) {
            hookModuleActiveCheck(lpparam.classLoader);
            return;
        }

        // 系统框架进程，安装拦截 hook
        if (!"android".equals(lpparam.packageName)) return;

        XposedBridge.log(TAG + ": loaded, SDK=" + Build.VERSION.SDK_INT);
        hookVibratorManagerService(lpparam.classLoader);
        hookVibratorService(lpparam.classLoader);
    }

    private void hookModuleActiveCheck(ClassLoader cl) {
        try {
            XposedHelpers.findAndHookMethod(
                    "com.eafnv.vibrationblocker.ModuleActive",
                    cl,
                    "isActive",
                    XC_MethodReplacement.returnConstant(true)
            );
        } catch (Throwable ignored) {}
    }

    private void hookVibratorManagerService(ClassLoader cl) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return;
        try {
            Class<?> clazz = XposedHelpers.findClass(
                    "com.android.server.vibrator.VibratorManagerService", cl);
            XposedBridge.hookAllMethods(clazz, "vibrateInternal", new Blocker());
            XposedBridge.hookAllMethods(clazz, "vibrate", new Blocker());
            XposedBridge.log(TAG + ": VMS hooked");
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": VMS hook failed: " + t);
        }
    }

    private void hookVibratorService(ClassLoader cl) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) return;
        try {
            Class<?> clazz = XposedHelpers.findClass(
                    "com.android.server.VibratorService", cl);
            XposedBridge.hookAllMethods(clazz, "vibrate", new Blocker());
            XposedBridge.log(TAG + ": VS hooked");
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": VS hook failed: " + t);
        }
    }

    public static class Blocker extends XC_MethodHook {
        @Override
        protected void beforeHookedMethod(MethodHookParam param) {
            try {
                String opPkg = extractSourcePkg(param);
                if (opPkg != null) {
                    // 提取 usage
                    int usage = 0; // 默认未知
                    for (Object arg : param.args) {
                        if (arg != null && arg.getClass().getName().contains("VibrationAttributes")) {
                            try {
                                usage = (int) XposedHelpers.callMethod(arg, "getUsage");
                            } catch (Throwable ignored) {}
                            break;
                        }
                    }

                    // 记录
                    VibRecorder.onVibration(opPkg, usage);

                    if (ConfigReader.shouldBlock(opPkg)) {
                        param.setResult(null);
                    }
                }
            } catch (Throwable t) {
                XposedBridge.log(TAG + ": block error " + t);
            }
        }
    }

    /**
     * 通知振动由 system_server 的 VibratorHelper 发起时，uid=1000、opPkg="android"，
     * 真实来源应用只出现在 reason 里：Notification (com.tencent.mm 10234) 。
     * 只认 opPkg 会把这类振动当成 "android" 丢弃（既不记录也不屏蔽）。
     */
    private static final java.util.regex.Pattern NOTIFICATION_REASON =
            java.util.regex.Pattern.compile("Notification\\s*\\(([A-Za-z0-9_.]+)");

    private static String extractSourcePkg(MethodHookParam param) {
        String opPkg = null;
        if (param.args.length > 2 && param.args[2] instanceof String) {
            opPkg = (String) param.args[2];
        }

        // 1) reason 中的通知来源优先于 "android"
        for (Object arg : param.args) {
            if (arg instanceof String) {
                java.util.regex.Matcher m = NOTIFICATION_REASON.matcher((String) arg);
                if (m.find()) {
                    String fromReason = m.group(1);
                    if (isPkgLike(fromReason)) return fromReason;
                }
            }
        }

        // 2) 普通 opPkg
        if (isPkgLike(opPkg)) return opPkg;

        // 3) 兜底：任意包名样式的字符串参数
        for (Object arg : param.args) {
            if (arg instanceof String) {
                String s = (String) arg;
                if (isPkgLike(s)) return s;
            }
        }
        return null;
    }

    private static boolean isPkgLike(String s) {
        if (s == null || s.length() <= 3 || s.length() >= 200) return false;
        if ("android".equals(s)) return false;
        if (s.indexOf('.') <= 0) return false;
        if (s.indexOf(' ') >= 0) return false;
        return true;
    }
}