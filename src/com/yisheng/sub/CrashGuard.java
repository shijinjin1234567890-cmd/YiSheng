package com.yisheng.sub;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import java.io.PrintWriter;
import java.io.StringWriter;

/**
 * 崩溃守门人：把崩溃栈写进 SharedPreferences，下次打开应用时能读出来显示在屏幕上。
 * 只用来定位问题，不做任何上报、不联网。
 */
public final class CrashGuard {

    private static final String TAG = "CrashGuard";
    private static final String PREFS = "crash";
    private static final String KEY = "last";

    private static volatile boolean installed;

    private CrashGuard() {
    }

    public static void install(final Context app) {
        if (installed) {
            return;
        }
        installed = true;
        final Thread.UncaughtExceptionHandler prev = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler(new Thread.UncaughtExceptionHandler() {
            @Override
            public void uncaughtException(Thread t, Throwable e) {
                save(app, "线程 " + t.getName() + " 崩溃", e);
                if (prev != null) {
                    prev.uncaughtException(t, e);
                }
            }
        });
    }

    public static void save(Context ctx, String where, Throwable e) {
        try {
            StringWriter sw = new StringWriter();
            PrintWriter pw = new PrintWriter(sw);
            pw.println("[" + where + "]");
            e.printStackTrace(pw);
            pw.flush();
            String text = sw.toString();
            Log.e(TAG, text);
            SharedPreferences p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            p.edit().putString(KEY, text).commit();
        } catch (Throwable ignored) {
            // 连记日志都失败就只能放弃，不能在这里再抛
        }
    }

    /** 取走上次的崩溃记录（取走后清空，避免每次都弹） */
    public static String take(Context ctx) {
        try {
            SharedPreferences p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            String s = p.getString(KEY, null);
            if (s != null) {
                p.edit().remove(KEY).commit();
            }
            return s;
        } catch (Throwable t) {
            return null;
        }
    }
}
