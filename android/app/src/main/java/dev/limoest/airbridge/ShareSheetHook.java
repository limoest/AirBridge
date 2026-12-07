package dev.limoest.airbridge;

import android.content.Intent;
import android.content.pm.ResolveInfo;
import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.callbacks.XC_LoadPackage;
import java.lang.reflect.Method;
import java.util.List;

/**
 * Optional embedded LSPosed enhancement:
 * 1) Confirms active status inside AirBridge app.
 * 2) Promotes AirBridge near the top of the AOSP IntentResolver ShareSheet.
 */
public class ShareSheetHook implements IXposedHookLoadPackage {
    public static boolean isLspActive() {
        return false;
    }

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) throws Throwable {
        if ("dev.limoest.airbridge".equals(lpparam.packageName)) {
            try {
                Class<?> cls = lpparam.classLoader.loadClass("dev.limoest.airbridge.ShareSheetHook");
                Method m = cls.getDeclaredMethod("isLspActive");
                XposedBridge.hookMethod(m, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        param.setResult(Boolean.TRUE);
                    }
                });
            } catch (Throwable t) {
                XposedBridge.log(t);
            }
            return;
        }

        if ("com.android.intentresolver".equals(lpparam.packageName)
                || "android".equals(lpparam.packageName)) {
            hookResolverRanking(lpparam.classLoader);
        }
    }

    private void hookResolverRanking(ClassLoader cl) {
        String[] candidateClasses = new String[] {
            "com.android.intentresolver.ResolverListAdapter",
            "com.android.internal.app.ResolverListAdapter"
        };
        for (String name : candidateClasses) {
            try {
                Class<?> cls = cl.loadClass(name);
                XposedBridge.hookAllMethods(cls, "rebuildList", new XC_MethodHook() {
                    @Override
                    @SuppressWarnings("unchecked")
                    protected void afterHookedMethod(MethodHookParam param) {
                        Object res = param.getResult();
                        if (res instanceof List) {
                            promoteAirBridge((List<Object>) res);
                        }
                    }
                });
                XposedBridge.log("AirBridge: hooked " + name + ".rebuildList");
            } catch (Throwable ignored) {
            }
        }
    }

    private static void promoteAirBridge(List<Object> items) {
        if (items == null || items.size() < 2) return;
        int idx = -1;
        for (int i = 0; i < items.size(); i++) {
            Object obj = items.get(i);
            if (obj == null) continue;
            if (obj instanceof ResolveInfo) {
                ResolveInfo ri = (ResolveInfo) obj;
                if (ri.activityInfo != null && "dev.limoest.airbridge".equals(ri.activityInfo.packageName)) {
                    idx = i;
                    break;
                }
            } else if (obj.toString().contains("dev.limoest.airbridge")) {
                idx = i;
                break;
            }
        }
        if (idx > 0) {
            Object target = items.remove(idx);
            items.add(0, target);
        }
    }
}
