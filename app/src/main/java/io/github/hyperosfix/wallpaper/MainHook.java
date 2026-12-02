package io.github.hyperosfix.wallpaper;

import android.app.WallpaperColors;
import android.app.WallpaperInfo;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Color;
import android.os.Binder;
import android.os.Parcel;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

public final class MainHook implements IXposedHookLoadPackage {
    private static final String TAG = "[HyperOSWallpaperFix] ";
    private static final String PKG_ANDROID = "android";
    private static final String PKG_MIUI_HOME = "com.miui.home";
    private static final String PKG_EARTH = "ooo.oxo.apps.earth";
    private static final String WALLPAPER_DESCRIPTOR = "android.app.IWallpaperManager";

    private static final int PER_USER_RANGE = 100000;
    private static final long CACHE_TTL_MS = 60_000L;

    private static final int LEGACY_TX_GET_WALLPAPER_WITH_FEATURE = 5;
    private static final int LEGACY_TX_GET_WALLPAPER_INFO_WITH_FLAGS = 12;
    private static final int LEGACY_TX_GET_WALLPAPER_COLORS = 26;

    private static final int HINT_SUPPORTS_DARK_TEXT = 1;
    private static final int HINT_SUPPORTS_DARK_THEME = 2;

    private static final Pattern PART_KEY_PATTERN =
            Pattern.compile("partIsDeepValue(\\d+)=\"status_bar_rect\"");

    private static volatile int sHomeAppId = -1;
    private static volatile int sHomeTargetSdk = -1;
    private static volatile long sHomeCacheTimeMs = 0L;

    private static volatile boolean sLoggedTx5 = false;
    private static volatile boolean sLoggedTx12 = false;
    private static volatile boolean sLoggedTx26 = false;
    private static volatile boolean sLoggedEarthHook = false;
    private static volatile boolean sLoggedFallbackColor = false;

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) throws Throwable {
        if (PKG_ANDROID.equals(lpparam.packageName)) {
            hookSystemServer(lpparam.classLoader);
        } else if (PKG_EARTH.equals(lpparam.packageName)) {
            hookEarthWallpaper(lpparam.classLoader);
        }
    }

    private static void hookSystemServer(ClassLoader cl) {
        Class<?> stubClass = XposedHelpers.findClassIfExists("android.app.IWallpaperManager$Stub", cl);
        Class<?> wmsClass = XposedHelpers.findClassIfExists("com.android.server.wallpaper.WallpaperManagerService", cl);
        if (stubClass == null || wmsClass == null) {
            XposedBridge.log(TAG + "WallpaperManagerService or IWallpaperManager$Stub not found");
            return;
        }

        final int txGetWallpaperWithFeature = readStaticInt(stubClass, "TRANSACTION_getWallpaperWithFeature");
        final int txGetWallpaperInfoWithFlags = readStaticInt(stubClass, "TRANSACTION_getWallpaperInfoWithFlags");
        final int txGetWallpaperColors = readStaticInt(stubClass, "TRANSACTION_getWallpaperColors");

        XposedHelpers.findAndHookMethod(
                stubClass,
                "onTransact",
                int.class,
                Parcel.class,
                Parcel.class,
                int.class,
                new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        int code = (Integer) param.args[0];
                        if (code != LEGACY_TX_GET_WALLPAPER_WITH_FEATURE
                                && code != LEGACY_TX_GET_WALLPAPER_INFO_WITH_FLAGS
                                && code != LEGACY_TX_GET_WALLPAPER_COLORS) {
                            return;
                        }
                        if (!isLegacyMiuiHome(param.thisObject, Binder.getCallingUid())) {
                            return;
                        }

                        Parcel data = (Parcel) param.args[1];
                        if (data == null) {
                            return;
                        }

                        int savedPos = data.dataPosition();
                        try {
                            data.enforceInterface(WALLPAPER_DESCRIPTOR);
                            if (code == LEGACY_TX_GET_WALLPAPER_COLORS
                                    && txGetWallpaperColors > 0
                                    && txGetWallpaperColors != LEGACY_TX_GET_WALLPAPER_COLORS) {
                                int which = data.readInt();
                                int userId = data.readInt();
                                int displayId = data.readInt();
                                if ((which == 1 || which == 2 || which == 3)
                                        && userId >= 0
                                        && displayId >= 0
                                        && data.dataAvail() == 0) {
                                    param.args[0] = txGetWallpaperColors;
                                    if (!sLoggedTx26) {
                                        sLoggedTx26 = true;
                                        XposedBridge.log(TAG + "Remapped com.miui.home getWallpaperColors tx 26 -> "
                                                + txGetWallpaperColors);
                                    }
                                }
                            } else if (code == LEGACY_TX_GET_WALLPAPER_INFO_WITH_FLAGS
                                    && txGetWallpaperInfoWithFlags > 0
                                    && txGetWallpaperInfoWithFlags != LEGACY_TX_GET_WALLPAPER_INFO_WITH_FLAGS) {
                                int which = data.readInt();
                                int userId = data.readInt();
                                if ((which == 1 || which == 2)
                                        && userId >= 0
                                        && data.dataAvail() == 0) {
                                    param.args[0] = txGetWallpaperInfoWithFlags;
                                    if (!sLoggedTx12) {
                                        sLoggedTx12 = true;
                                        XposedBridge.log(TAG + "Remapped com.miui.home getWallpaperInfoWithFlags tx 12 -> "
                                                + txGetWallpaperInfoWithFlags);
                                    }
                                }
                            } else if (code == LEGACY_TX_GET_WALLPAPER_WITH_FEATURE
                                    && txGetWallpaperWithFeature > 0
                                    && txGetWallpaperWithFeature != LEGACY_TX_GET_WALLPAPER_WITH_FEATURE) {
                                String callingPkg = data.readString();
                                if (PKG_MIUI_HOME.equals(callingPkg)) {
                                    param.args[0] = txGetWallpaperWithFeature;
                                    if (!sLoggedTx5) {
                                        sLoggedTx5 = true;
                                        XposedBridge.log(TAG + "Remapped com.miui.home getWallpaperWithFeature tx 5 -> "
                                                + txGetWallpaperWithFeature);
                                    }
                                }
                            }
                        } catch (Throwable ignored) {
                            // Leave original transaction code untouched if Parcel does not match.
                        } finally {
                            data.setDataPosition(savedPos);
                        }
                    }
                }
        );

        XposedHelpers.findAndHookMethod(
                wmsClass,
                "getWallpaperColors",
                int.class,
                int.class,
                int.class,
                new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (param.getResult() != null || param.hasThrowable()) {
                            return;
                        }
                        int which = (Integer) param.args[0];
                        int userId = (Integer) param.args[1];
                        if (which != 1 && which != 2) {
                            return;
                        }

                        int callingUid = Binder.getCallingUid();
                        WallpaperInfo info = getActiveWallpaperInfo(param.thisObject, which, userId);
                        if (info == null) {
                            return;
                        }

                        WallpaperColors fallback = resolveFallbackColors(param.thisObject, info, which, userId, callingUid);
                        if (fallback != null) {
                            param.setResult(fallback);
                            if (!sLoggedFallbackColor) {
                                sLoggedFallbackColor = true;
                                XposedBridge.log(TAG + "Supplied fallback WallpaperColors for live wallpaper "
                                        + info.getPackageName() + " (which=" + which + ")");
                            }
                        }
                    }
                }
        );

        XposedBridge.log(TAG + "Hooked system_server: txFeature=" + txGetWallpaperWithFeature
                + ", txInfoFlags=" + txGetWallpaperInfoWithFlags
                + ", txColors=" + txGetWallpaperColors);
    }

    private static void hookEarthWallpaper(ClassLoader cl) {
        Class<?> engineClass = XposedHelpers.findClassIfExists(
                "android.service.wallpaper.WallpaperService$Engine", cl);
        if (engineClass == null) {
            return;
        }
        XposedHelpers.findAndHookMethod(
                engineClass,
                "onComputeColors",
                new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (param.getResult() == null && !param.hasThrowable()) {
                            WallpaperColors dark = createWallpaperColors(0xFF000000, HINT_SUPPORTS_DARK_THEME);
                            if (dark != null) {
                                param.setResult(dark);
                                if (!sLoggedEarthHook) {
                                    sLoggedEarthHook = true;
                                    XposedBridge.log(TAG + "EarthWallpaperService onComputeColors -> dark theme colors");
                                }
                            }
                        }
                    }
                }
        );
    }

    private static int readStaticInt(Class<?> clazz, String fieldName) {
        try {
            return XposedHelpers.getStaticIntField(clazz, fieldName);
        } catch (Throwable ignored) {
            return -1;
        }
    }

    private static Context getSystemContext(Object serviceInstance) {
        if (serviceInstance != null) {
            try {
                Object ctx = XposedHelpers.getObjectField(serviceInstance, "mContext");
                if (ctx instanceof Context) {
                    return (Context) ctx;
                }
            } catch (Throwable ignored) {
            }
        }
        try {
            Class<?> atClass = Class.forName("android.app.ActivityThread");
            Method currentAt = atClass.getDeclaredMethod("currentActivityThread");
            currentAt.setAccessible(true);
            Object at = currentAt.invoke(null);
            if (at != null) {
                Method getSysCtx = atClass.getDeclaredMethod("getSystemContext");
                getSysCtx.setAccessible(true);
                Object ctx = getSysCtx.invoke(at);
                if (ctx instanceof Context) {
                    return (Context) ctx;
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static void refreshHomeInfoIfNeeded(Object serviceInstance) {
        long now = System.currentTimeMillis();
        if (sHomeAppId >= 0 && (now - sHomeCacheTimeMs) < CACHE_TTL_MS) {
            return;
        }
        Context ctx = getSystemContext(serviceInstance);
        if (ctx == null) {
            return;
        }
        try {
            PackageManager pm = ctx.getPackageManager();
            if (pm == null) {
                return;
            }
            ApplicationInfo info = pm.getApplicationInfo(PKG_MIUI_HOME, 0);
            sHomeAppId = info.uid % PER_USER_RANGE;
            sHomeTargetSdk = info.targetSdkVersion;
            sHomeCacheTimeMs = now;
        } catch (Throwable ignored) {
        }
    }

    private static boolean isLegacyMiuiHome(Object serviceInstance, int callingUid) {
        refreshHomeInfoIfNeeded(serviceInstance);
        int appId = sHomeAppId;
        int targetSdk = sHomeTargetSdk;
        return appId >= 0 && (callingUid % PER_USER_RANGE) == appId && targetSdk > 0 && targetSdk <= 36;
    }

    private static boolean isMiuiHomeUid(Object serviceInstance, int callingUid) {
        refreshHomeInfoIfNeeded(serviceInstance);
        int appId = sHomeAppId;
        return appId >= 0 && (callingUid % PER_USER_RANGE) == appId;
    }

    private static WallpaperInfo getActiveWallpaperInfo(Object wmsInstance, int which, int userId) {
        long token = Binder.clearCallingIdentity();
        try {
            Object res = XposedHelpers.callMethod(wmsInstance, "getWallpaperInfoWithFlags", which, userId);
            return (res instanceof WallpaperInfo) ? (WallpaperInfo) res : null;
        } catch (Throwable ignored) {
            return null;
        } finally {
            Binder.restoreCallingIdentity(token);
        }
    }

    private static WallpaperColors resolveFallbackColors(
            Object serviceInstance, WallpaperInfo info, int which, int userId, int callingUid) {
        Boolean statusBarIsDeep = readThemeMagicStatusBarDeep(userId, which);
        if (statusBarIsDeep != null) {
            if (statusBarIsDeep) {
                return createWallpaperColors(0xFF000000, HINT_SUPPORTS_DARK_THEME);
            }
            return createWallpaperColors(0xFFFFFFFF, HINT_SUPPORTS_DARK_TEXT);
        }

        if (PKG_EARTH.equals(info.getPackageName())) {
            return createWallpaperColors(0xFF000000, HINT_SUPPORTS_DARK_THEME);
        }

        if (isMiuiHomeUid(serviceInstance, callingUid)) {
            Context ctx = getSystemContext(serviceInstance);
            if (ctx != null) {
                Configuration cfg = ctx.getResources().getConfiguration();
                if ((cfg.uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES) {
                    return createWallpaperColors(0xFF000000, HINT_SUPPORTS_DARK_THEME);
                }
            }
        }
        return null;
    }

    private static Boolean readThemeMagicStatusBarDeep(int userId, int which) {
        if (userId < 0) {
            return null;
        }
        String fileName = (which == 2) ? "lock.xml" : "home.xml";
        File xmlFile = new File("/data/system/theme_magic/users/" + userId + "/wallpaper/data/" + fileName);
        if (!xmlFile.isFile() || !xmlFile.canRead()) {
            return null;
        }
        try (FileInputStream fis = new FileInputStream(xmlFile)) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            int total = 0;
            while ((n = fis.read(buf)) != -1) {
                bos.write(buf, 0, n);
                total += n;
                if (total > 262144) {
                    break;
                }
            }
            String content = new String(bos.toByteArray(), StandardCharsets.UTF_8);
            Matcher m = PART_KEY_PATTERN.matcher(content);
            if (!m.find()) {
                return null;
            }
            String idx = m.group(1);
            Pattern valPattern = Pattern.compile("isDeep" + idx + "=\"([01])\"");
            Matcher vm = valPattern.matcher(content);
            if (!vm.find()) {
                return null;
            }
            return "1".equals(vm.group(1));
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static WallpaperColors createWallpaperColors(int argb, int hints) {
        Color primary = Color.valueOf(argb);
        try {
            Constructor<WallpaperColors> ctor = WallpaperColors.class.getConstructor(
                    Color.class, Color.class, Color.class, int.class);
            return ctor.newInstance(primary, null, null, hints);
        } catch (Throwable ignored) {
            try {
                return new WallpaperColors(primary, null, null);
            } catch (Throwable ignored2) {
                return null;
            }
        }
    }
}
