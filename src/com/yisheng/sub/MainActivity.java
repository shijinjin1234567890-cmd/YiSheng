package com.yisheng.sub;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

public class MainActivity extends Activity {

    private static final int REQ_PROJECTION = 3001;
    private static final int REQ_OVERLAY = 3002;
    private static final int REQ_MIC = 3003;

    private MediaProjectionManager mProjectionManager;
    private TextView mStatus;
    private Button mStartBtn;
    private EditText mAppId;
    private EditText mSecret;
    private android.widget.CheckBox mAdvanced;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        CrashGuard.install(getApplicationContext());
        mProjectionManager = (MediaProjectionManager) getSystemService(Context.MEDIA_PROJECTION_SERVICE);

        try {
            packs = new Packs(this);
            buildUi();
            refreshPlan();
        } catch (Throwable t) {
            CrashGuard.save(this, "MainActivity.onCreate", t);
            showFatal(t);
        }
        showLastCrash();
    }

    /** 界面都搭不起来时，至少把原因铺在屏幕上，而不是白屏闪退 */
    private void showFatal(Throwable t) {
        TextView tv = new TextView(this);
        tv.setText("界面初始化失败：\n\n" + android.util.Log.getStackTraceString(t));
        tv.setTextColor(Color.parseColor("#FFCF99"));
        tv.setTextSize(11);
        tv.setTypeface(android.graphics.Typeface.MONOSPACE);
        tv.setTextIsSelectable(true);
        tv.setPadding(dp(16), dp(40), dp(16), dp(16));
        tv.setBackgroundColor(Color.parseColor("#140A02"));
        setContentView(tv);
    }

    private void buildUi() {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(Color.parseColor("#080D16"));

        // 卡片放进可滚动区域，按钮固定在底部。
        // 之前整页不可滚动，屏幕一矮按钮就被顶出屏幕外面。
        ScrollView scroll = new ScrollView(this);
        scroll.setClipToPadding(false);
        page.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(22), dp(22), dp(22), dp(10));
        scroll.addView(root, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView title = new TextView(this);
        title.setText("译声");
        title.setTextColor(Color.parseColor("#EAF1FF"));
        title.setTextSize(27);
        title.setTypeface(null, android.graphics.Typeface.BOLD);
        root.addView(title);

        TextView sub = new TextView(this);
        sub.setText("屏幕里说什么，字幕就贴在下面。");
        sub.setTextColor(Color.parseColor("#7C8FB0"));
        sub.setTextSize(14);
        sub.setPadding(0, dp(6), 0, dp(8));
        root.addView(sub);

        // 把版本号摆在首页，装上后一眼就能确认拿到的是不是新包
        TextView ver = new TextView(this);
        ver.setText(versionText());
        ver.setTextColor(Color.parseColor("#4E6284"));
        ver.setTextSize(11);
        ver.setPadding(0, 0, 0, dp(18));
        root.addView(ver);

        root.addView(buildCard("字幕语言", "选择视频的语音，再点开始。日语和韩语先在手机上识别为原文，再直接译成中文字幕。小字显示原文。"));
        android.content.SharedPreferences prefs = getSharedPreferences("mt", MODE_PRIVATE);
        android.widget.RadioGroup group = new android.widget.RadioGroup(this);
        group.setOrientation(LinearLayout.HORIZONTAL);
        String[] codes = {"en", "ja", "ko"};
        String[] labels = {"英语", "日语", "韩语"};
        for (int i = 0; i < codes.length; i++) {
            android.widget.RadioButton choice = new android.widget.RadioButton(this);
            choice.setId(View.generateViewId());
            choice.setTag(codes[i]);
            choice.setText(labels[i]);
            choice.setTextColor(Color.WHITE);
            group.addView(choice);
            if (codes[i].equals(prefs.getString("source", "en"))) group.check(choice.getId());
        }
        group.setOnCheckedChangeListener((g, id) -> {
                prefs.edit().putString("source", (String) g.findViewById(id).getTag()).apply(); selectionChanged(); });
        root.addView(group);
        android.widget.CheckBox offline = new android.widget.CheckBox(this);
        offline.setText("仅离线翻译（关闭后优先使用已配置的在线翻译）");
        offline.setTextColor(Color.WHITE);
        offline.setChecked(prefs.getBoolean("offline_only", false));
        offline.setOnCheckedChangeListener((button, checked) -> {
                prefs.edit().putBoolean("offline_only", checked).apply(); selectionChanged(); });
        root.addView(offline);
        packInfo = new TextView(this);
        packInfo.setTextColor(Color.parseColor("#B9C8DF"));
        packInfo.setPadding(0, dp(8), 0, dp(8));
        root.addView(packInfo);
        root.addView(buildMtCard());
        root.addView(buildCard("想关掉它", "长按字幕条，或者回到这里点停止。"));

        // 底部固定区：状态 + 两个按钮，永远在屏幕内
        LinearLayout bottom = new LinearLayout(this);
        bottom.setOrientation(LinearLayout.VERTICAL);
        bottom.setPadding(dp(22), dp(4), dp(22), dp(16));

        mStatus = new TextView(this);
        mStatus.setTextColor(Color.parseColor("#6B7C99"));
        mStatus.setTextSize(13);
        mStatus.setPadding(0, dp(6), 0, dp(10));
        mStatus.setText("当前状态：未开始");
        bottom.addView(mStatus);

        mStartBtn = new Button(this);
        mStartBtn.setText("开始看字幕");
        mStartBtn.setTextSize(17);
        mStartBtn.setTextColor(Color.parseColor("#08101F"));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.parseColor("#6EA8FF"));
        bg.setCornerRadius(dp(14));
        mStartBtn.setBackground(bg);
        mStartBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                prepareSelection();
            }
        });
        bottom.addView(mStartBtn, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(54)));

        Button stop = new Button(this);
        stop.setText("停止字幕");
        stop.setTextColor(Color.parseColor("#7C8FB0"));
        stop.setBackgroundColor(Color.TRANSPARENT);
        stop.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Intent i = new Intent(MainActivity.this, SubtitleService.class);
                i.setAction(SubtitleService.ACTION_STOP);
                startService(i);
                stopService(new Intent(MainActivity.this, SubtitleService.class));
                mStatus.setText("当前状态：已停止");
                mStatus.setTextColor(Color.parseColor("#6B7C99"));
            }
        });
        bottom.addView(stop, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(46)));

        page.addView(bottom);
        setContentView(page);
    }

    /** 上次如果崩了，把原因直接摊在屏幕上，省得来回猜 */
    private void showLastCrash() {
        String trace;
        try {
            trace = CrashGuard.take(this);
        } catch (Throwable t) {
            return;
        }
        if (TextUtils.isEmpty(trace)) {
            return;
        }
        String shown = trace.length() > 1400 ? trace.substring(0, 1400) + "\n…" : trace;

        TextView tv = new TextView(this);
        tv.setText("上次崩溃原因：\n" + shown);
        tv.setTextColor(Color.parseColor("#FFCF99"));
        tv.setTextSize(11);
        tv.setTypeface(android.graphics.Typeface.MONOSPACE);
        tv.setTextIsSelectable(true);
        tv.setPadding(dp(12), dp(10), dp(12), dp(10));
        tv.setBackgroundColor(Color.parseColor("#2A1C0E"));

        android.app.AlertDialog dlg = new android.app.AlertDialog.Builder(this)
                .setTitle("出错了 · 上次崩溃记录")
                .setView(tv)
                .setPositiveButton("知道了", null)
                .create();
        try {
            dlg.show();
        } catch (Throwable ignored) {
        }
    }

    /** 翻译设置卡片：可选的百度翻译 key，填了走在线、不填纯离线 */
    private LinearLayout buildMtCard() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.parseColor("#111A2B"));
        bg.setCornerRadius(dp(13));
        card.setBackground(bg);
        card.setPadding(dp(16), dp(14), dp(16), dp(15));

        TextView l = new TextView(this);
        l.setText("在线翻译（可选，翻译更准）");
        l.setTextColor(Color.parseColor("#6EA8FF"));
        l.setTextSize(12);
        card.addView(l);

        TextView b = new TextView(this);
        b.setText("不填也行：走本地离线翻译，能懂但俚语会翻歪。\n填了百度翻译的 key，有网时翻译更准，已下载离线包时，断网会退回本地。\n到 fanyi-api.baidu.com 免费开通「通用翻译」，就能拿到 APP ID 和密钥。");
        b.setTextColor(Color.parseColor("#B9C8DF"));
        b.setTextSize(13.5f);
        b.setPadding(0, dp(7), 0, dp(8));
        b.setLineSpacing(dp(4), 1f);
        card.addView(b);

        mAppId = new EditText(this);
        mAppId.setHint("百度 APP ID");
        mAppId.setTextColor(Color.parseColor("#EAF1FF"));
        mAppId.setHintTextColor(Color.parseColor("#4E6284"));
        mAppId.setTextSize(14);
        mAppId.setSingleLine(true);
        mAppId.setBackgroundColor(Color.parseColor("#0A1322"));
        card.addView(mAppId, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(46)));

        mSecret = new EditText(this);
        mSecret.setHint("密钥");
        mSecret.setTextColor(Color.parseColor("#EAF1FF"));
        mSecret.setHintTextColor(Color.parseColor("#4E6284"));
        mSecret.setTextSize(14);
        mSecret.setSingleLine(true);
        mSecret.setBackgroundColor(Color.parseColor("#0A1322"));
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(46));
        slp.topMargin = dp(8);
        card.addView(mSecret, slp);

        mAdvanced = new android.widget.CheckBox(this);
        mAdvanced.setText("我开通的是高级版（已实名认证，QPS=10）\n勾选后在线翻译更跟得上快语速；不确定就别勾");
        mAdvanced.setTextColor(Color.parseColor("#B9C8DF"));
        mAdvanced.setTextSize(12.5f);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.topMargin = dp(6);
        card.addView(mAdvanced, clp);

        Button save = new Button(this);
        save.setText("保存翻译设置");
        save.setTextSize(15);
        save.setTextColor(Color.parseColor("#08101F"));
        GradientDrawable sbg = new GradientDrawable();
        sbg.setColor(Color.parseColor("#6EA8FF"));
        sbg.setCornerRadius(dp(10));
        save.setBackground(sbg);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(44));
        blp.topMargin = dp(10);
        card.addView(save, blp);
        save.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                String id = mAppId.getText().toString().trim();
                String sec = mSecret.getText().toString().trim();
                getSharedPreferences("mt", MODE_PRIVATE).edit()
                        .putString("baidu_appid", id)
                        .putString("baidu_secret", sec)
                        .putBoolean("baidu_advanced", mAdvanced.isChecked())
                        .apply();
                selectionChanged();
                Toast.makeText(MainActivity.this,
                        TextUtils.isEmpty(id) || TextUtils.isEmpty(sec)
                                ? "已保存，将使用本地离线翻译"
                                : "已保存，重新开始后生效（在线翻译）",
                        Toast.LENGTH_LONG).show();
            }
        });

        // 预填上次保存的 key
        android.content.SharedPreferences sp = getSharedPreferences("mt", MODE_PRIVATE);
        mAppId.setText(sp.getString("baidu_appid", ""));
        mSecret.setText(sp.getString("baidu_secret", ""));
        mAdvanced.setChecked(sp.getBoolean("baidu_advanced", false));

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(10);
        card.setLayoutParams(lp);
        return card;
    }

    private LinearLayout buildCard(String label, String body) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.parseColor("#111A2B"));
        bg.setCornerRadius(dp(13));
        card.setBackground(bg);
        card.setPadding(dp(16), dp(14), dp(16), dp(15));

        TextView l = new TextView(this);
        l.setText(label);
        l.setTextColor(Color.parseColor("#6EA8FF"));
        l.setTextSize(12);
        card.addView(l);

        TextView b = new TextView(this);
        b.setText(body);
        b.setTextColor(Color.parseColor("#B9C8DF"));
        b.setTextSize(13.5f);
        b.setPadding(0, dp(7), 0, 0);
        b.setLineSpacing(dp(4), 1f);
        card.addView(b);

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(10);
        card.setLayoutParams(lp);
        return card;
    }

    private Packs packs;
    private TextView packInfo;
    private Thread download;
    private int selectionVersion;

    private android.content.SharedPreferences prefs() {
        return getSharedPreferences("mt", MODE_PRIVATE);
    }

    private void selectionChanged() {
        selectionVersion++;
        if (download != null) download.interrupt();
        refreshPlan();
    }

    private void refreshPlan() {
        if (packInfo == null || mStartBtn == null || download != null) return;
        String language = prefs().getString("source", "en");
        String label = language.equals("ja") ? "日语" : language.equals("ko") ? "韩语" : "英语";
        boolean offline = Packs.needsOffline(prefs());
        long size = packs.missing(language, offline);
        String components = label + "专用识别包";
        if (offline) components += language.equals("en") ? " + 英译中离线包" : " + 日韩共用中文直译模型";
        packInfo.setText(components + "\n" + (size > 0 ? "还需下载约 " + ((size + 999999)/1000000) + " MB" : "文件已就绪"));
        mStartBtn.setText(size > 0 ? "下载所选语言文件" : "开始看字幕");
    }

    private void prepareSelection() {
        if (download != null) {
            download.interrupt();
            return;
        }
        String language = prefs().getString("source", "en");
        boolean offline = Packs.needsOffline(prefs());
        int version = selectionVersion;
        boolean needsDownload = packs.missing(language, offline) > 0;
        mStartBtn.setText("暂停准备");
        download = new Thread(() -> {
            String error = null;
            try {
                packs.prepare(language, offline, message -> runOnUiThread(() -> {
                    if (version == selectionVersion && !isDestroyed()) mStatus.setText(message);
                }));
            } catch (Exception e) {
                error = Thread.currentThread().isInterrupted() ? "已暂停，可继续下载" : "准备失败：" + e.getMessage();
            }
            final String result = error;
            runOnUiThread(() -> {
                download = null;
                if (isDestroyed() || isFinishing()) return;
                refreshPlan();
                if (version != selectionVersion) return;
                if (result != null) {
                    mStatus.setText(result);
                    return;
                }
                mStatus.setText("所选文件已就绪");
                if (!needsDownload) begin();
            });
        }, "model-download");
        download.start();
    }

    @Override protected void onDestroy() {
        selectionVersion++;
        if (download != null) download.interrupt();
        super.onDestroy();
    }

    private void begin() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_MIC);
            return;
        }
        proceed();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_MIC) {
            proceed();
        }
    }

    private void proceed() {
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "请先允许「显示在其他应用上层」", Toast.LENGTH_LONG).show();
            try {
                startActivityForResult(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:" + getPackageName())), REQ_OVERLAY);
            } catch (Exception e) {
                Toast.makeText(this, "请在系统设置里手动开启悬浮窗权限", Toast.LENGTH_LONG).show();
            }
            return;
        }
        if (mProjectionManager == null) {
            Toast.makeText(this, "当前系统不支持录屏授权", Toast.LENGTH_LONG).show();
            return;
        }
        try {
            startActivityForResult(mProjectionManager.createScreenCaptureIntent(), REQ_PROJECTION);
        } catch (Exception e) {
            Toast.makeText(this, "无法发起录屏授权：" + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_OVERLAY) {
            if (Settings.canDrawOverlays(this)) {
                Toast.makeText(this, "权限已开，再点一次开始", Toast.LENGTH_SHORT).show();
            }
            return;
        }
        if (requestCode != REQ_PROJECTION) {
            return;
        }
        if (resultCode != RESULT_OK || data == null) {
            mStatus.setText("当前状态：你取消了录屏授权");
            mStatus.setTextColor(Color.parseColor("#FFB86B"));
            return;
        }
        Intent svc = new Intent(this, SubtitleService.class);
        svc.setAction(SubtitleService.ACTION_START);
        svc.putExtra(SubtitleService.EXTRA_CODE, resultCode);
        svc.putExtra(SubtitleService.EXTRA_DATA, data);
        try {
            startForegroundService(svc);
            mStatus.setText("当前状态：已启动，切到抖音试一下");
            mStatus.setTextColor(Color.parseColor("#5FE3A1"));
        } catch (Throwable t) {
            CrashGuard.save(this, "startForegroundService", t);
            mStatus.setText("启动字幕服务失败：" + t.getClass().getSimpleName());
            mStatus.setTextColor(Color.parseColor("#FFB86B"));
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        try {
            String s = SubtitleService.STATUS;
            if (!TextUtils.isEmpty(s) && SubtitleService.RUNNING) {
                mStatus.setText("当前状态：" + s);
                mStatus.setTextColor(Color.parseColor("#5FE3A1"));
            }
        } catch (Throwable t) {
            // 服务类加载失败也不能让主界面跟着崩
            mStatus.setText("当前状态：字幕服务加载异常");
            mStatus.setTextColor(Color.parseColor("#FFB86B"));
        }
    }

    private static final String BUILD_STAMP = "11-21 14:20";

    private String versionText() {
        String name = "?";
        long code = 0;
        try {
            android.content.pm.PackageInfo pi =
                    getPackageManager().getPackageInfo(getPackageName(), 0);
            name = pi.versionName;
            code = (long) pi.getLongVersionCode();
        } catch (Exception ignored) {
        }
        return "版本 " + name + "（构建 " + code + " · " + BUILD_STAMP + "）";
    }

    private int dp(int v) {
        return Math.round(getResources().getDisplayMetrics().density * v);
    }

    private float dp(float v) {
        return getResources().getDisplayMetrics().density * v;
    }
}



