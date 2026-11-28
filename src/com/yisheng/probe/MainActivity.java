package com.yisheng.probe;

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
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

public class MainActivity extends Activity {

    private static final int REQ_PROJECTION = 1001;
    private static final int REQ_OVERLAY = 1002;
    private static final int REQ_MIC = 1003;

    private MediaProjectionManager mProjectionManager;
    private TextView mStatus;
    private Button mStartBtn;
    private Button mStopBtn;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        mProjectionManager = (MediaProjectionManager) getSystemService(Context.MEDIA_PROJECTION_SERVICE);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.parseColor("#0B1220"));
        root.setPadding(dp(22), dp(36), dp(22), dp(22));
        root.setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        TextView title = new TextView(this);
        title.setText("译声 · 声音探针");
        title.setTextColor(Color.parseColor("#EAF1FF"));
        title.setTextSize(24);
        title.setTypeface(null, android.graphics.Typeface.BOLD);
        root.addView(title);

        TextView sub = new TextView(this);
        sub.setText("先确认一件事：抖音的声音，到底抓不抓得到。");
        sub.setTextColor(Color.parseColor("#8FA3C8"));
        sub.setTextSize(14);
        sub.setPadding(0, dp(8), 0, dp(22));
        root.addView(sub);

        root.addView(buildCard("第一步", "点下面的按钮，系统会弹一个「开始录制或投放」的窗口。\n这是安卓抓内部声音必须走的授权，选「立即开始」。"));
        root.addView(buildCard("第二步", "切到抖音，随便放个有声音的视频。\n屏幕最上层会出现一个电平条。"));
        root.addView(buildCard("第三步", "看电平条动不动：\n· 跟着声音跳 → 内录可用，能做真正的悬浮字幕\n· 一直是 0 → 抖音禁止了内录，得换麦克风路线"));

        mStatus = new TextView(this);
        mStatus.setTextColor(Color.parseColor("#5FE3A1"));
        mStatus.setTextSize(14);
        mStatus.setPadding(0, dp(18), 0, dp(14));
        mStatus.setText("当前状态：未开始");
        root.addView(mStatus);

        mStartBtn = new Button(this);
        mStartBtn.setText("开始检测");
        mStartBtn.setTextSize(17);
        mStartBtn.setTextColor(Color.parseColor("#08101F"));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.parseColor("#6EA8FF"));
        bg.setCornerRadius(dp(14));
        mStartBtn.setBackground(bg);
        mStartBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                beginProbe();
            }
        });
        root.addView(mStartBtn, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(52)));

        mStopBtn = new Button(this);
        mStopBtn.setText("停止");
        mStopBtn.setTextColor(Color.parseColor("#8FA3C8"));
        mStopBtn.setBackgroundColor(Color.TRANSPARENT);
        mStopBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                stopService(new Intent(MainActivity.this, ProbeService.class));
                refreshState();
            }
        });
        root.addView(mStopBtn, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(46)));

        TextView tip = new TextView(this);
        tip.setText("提示：如果系统提示「显示在其他应用上层」权限，请打开，否则看不到电平条。");
        tip.setTextColor(Color.parseColor("#5C6E8F"));
        tip.setTextSize(12);
        tip.setPadding(0, dp(16), 0, 0);
        root.addView(tip);

        setContentView(root);
    }

    private LinearLayout buildCard(String label, String body) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.parseColor("#131C2E"));
        bg.setCornerRadius(dp(12));
        card.setBackground(bg);
        card.setPadding(dp(16), dp(14), dp(16), dp(14));

        TextView l = new TextView(this);
        l.setText(label);
        l.setTextColor(Color.parseColor("#6EA8FF"));
        l.setTextSize(12);
        card.addView(l);

        TextView b = new TextView(this);
        b.setText(body);
        b.setTextColor(Color.parseColor("#C4D2E8"));
        b.setTextSize(14);
        b.setPadding(0, dp(6), 0, 0);
        b.setLineSpacing(dp(4), 1f);
        card.addView(b);

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(10);
        card.setLayoutParams(lp);
        return card;
    }

    private void beginProbe() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_MIC);
            return;
        }
        continueProbe();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_MIC) {
            // 内录本身不依赖麦克风权限，拒绝也先跑一遍，看系统给不给音频
            continueProbe();
        }
    }

    private void continueProbe() {
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "请先允许「显示在其他应用上层」", Toast.LENGTH_LONG).show();
            try {
                Intent i = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:" + getPackageName()));
                startActivityForResult(i, REQ_OVERLAY);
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
                Toast.makeText(this, "权限已开，再点一次开始检测", Toast.LENGTH_SHORT).show();
            }
            return;
        }
        if (requestCode != REQ_PROJECTION) {
            return;
        }
        if (resultCode != RESULT_OK || data == null) {
            setStatus("你取消了录屏授权，没法抓声音。", Color.parseColor("#FFB86B"));
            return;
        }
        Intent svc = new Intent(this, ProbeService.class);
        svc.setAction(ProbeService.ACTION_START);
        svc.putExtra(ProbeService.EXTRA_CODE, resultCode);
        svc.putExtra(ProbeService.EXTRA_DATA, data);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(svc);
        } else {
            startService(svc);
        }
        setStatus("已开始，正在抓系统声音。切到抖音试试。", Color.parseColor("#5FE3A1"));
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshState();
    }

    private void refreshState() {
        String s = ProbeService.LAST_RESULT;
        if (!TextUtils.isEmpty(s)) {
            setStatus(s, Color.parseColor("#5FE3A1"));
        }
    }

    private void setStatus(String text, int color) {
        if (mStatus != null) {
            mStatus.setText("当前状态：" + text);
            mStatus.setTextColor(color);
        }
    }

    private int dp(int v) {
        return Math.round(getResources().getDisplayMetrics().density * v);
    }
}
