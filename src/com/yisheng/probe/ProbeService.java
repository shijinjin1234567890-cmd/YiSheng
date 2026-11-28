package com.yisheng.probe;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioPlaybackCaptureConfiguration;
import android.media.AudioRecord;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;

public class ProbeService extends Service {

    public static final String ACTION_START = "com.yisheng.probe.action.START";
    public static final String EXTRA_CODE = "extra_code";
    public static final String EXTRA_DATA = "extra_data";

    public static volatile String LAST_RESULT = "";
    public static volatile boolean RUNNING = false;

    private static final int SAMPLE_RATE = 16000;
    private static final int CHANNEL_ID_NOTIF = 1001;
    private static final String CHANNEL = "probe";

    private MediaProjection mProjection;
    private VirtualDisplay mVirtualDisplay;
    private ImageReader mImageReader;
    private AudioRecord mRecord;
    private Thread mReadThread;
    private volatile boolean mRunning;

    private WindowManager mWindowManager;
    private View mOverlay;
    private TextView mLevelView;
    private TextView mVerdictView;

    private final Handler mHandler = new Handler(Looper.getMainLooper());

    private long mFrames;
    private long mLoudFrames;
    private double mPeak;
    private long mStartedAt;
    private boolean mVerdictShown;

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null || !ACTION_START.equals(intent.getAction())) {
            return START_NOT_STICKY;
        }
        startForegroundCompat();

        int code = intent.getIntExtra(EXTRA_CODE, 0);
        Intent data;
        if (Build.VERSION.SDK_INT >= 33) {
            data = intent.getParcelableExtra(EXTRA_DATA, Intent.class);
        } else {
            data = intent.getParcelableExtra(EXTRA_DATA);
        }
        beginProjection(code, data);
        return START_NOT_STICKY;
    }

    private void startForegroundCompat() {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel ch = new NotificationChannel(
                    CHANNEL, "译声探针", NotificationManager.IMPORTANCE_LOW);
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);
        }
        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            b = new Notification.Builder(this, CHANNEL);
        } else {
            b = new Notification.Builder(this);
        }
        b.setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setContentTitle("译声探针")
                .setContentText("正在抓取系统播放的声音")
                .setOngoing(true);
        Notification n = b.build();
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(CHANNEL_ID_NOTIF, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
        } else {
            startForeground(CHANNEL_ID_NOTIF, n);
        }
    }

    private void beginProjection(int resultCode, Intent data) {
        if (data == null || resultCode == 0) {
            finishWith("授权数据丢失，请回到 App 重新点开始");
            return;
        }
        MediaProjectionManager mpm = (MediaProjectionManager) getSystemService(Context.MEDIA_PROJECTION_SERVICE);
        try {
            mProjection = mpm.getMediaProjection(resultCode, data);
        } catch (Exception e) {
            finishWith("无法建立录屏会话：" + e.getMessage());
            return;
        }
        if (mProjection == null) {
            finishWith("系统拒绝了录屏会话");
            return;
        }
        mProjection.registerCallback(new MediaProjection.Callback() {
            @Override
            public void onStop() {
                stopSelf();
            }
        }, mHandler);

        // 必须有虚拟显示，安卓才会真正打开内部音频通道
        DisplayMetrics dm = getResources().getDisplayMetrics();
        mImageReader = ImageReader.newInstance(2, 2, PixelFormat.RGBA_8888, 2);
        try {
            mVirtualDisplay = mProjection.createVirtualDisplay(
                    "yisheng-probe", 2, 2, dm.densityDpi,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                    mImageReader.getSurface(), null, mHandler);
        } catch (Exception e) {
            finishWith("创建虚拟显示失败：" + e.getMessage());
            return;
        }

        showOverlay();
        if (!startCapture()) {
            return;
        }
        mRunning = true;
        RUNNING = true;
        mStartedAt = System.currentTimeMillis();
        mFrames = 0;
        mLoudFrames = 0;
        mPeak = 0;
        mReadThread = new Thread(new Runnable() {
            @Override
            public void run() {
                readLoop();
            }
        }, "probe-reader");
        mReadThread.start();
    }

    private boolean startCapture() {
        try {
            AudioPlaybackCaptureConfiguration config =
                    new AudioPlaybackCaptureConfiguration.Builder(mProjection)
                            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                            .addMatchingUsage(AudioAttributes.USAGE_GAME)
                            .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                            .build();

            AudioFormat format = new AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                    .build();

            int minBuf = AudioRecord.getMinBufferSize(
                    SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
            int bufSize = Math.max(minBuf * 2, 8192);

            mRecord = new AudioRecord.Builder()
                    .setAudioFormat(format)
                    .setBufferSizeInBytes(bufSize)
                    .setAudioPlaybackCaptureConfig(config)
                    .build();

            if (mRecord.getState() != AudioRecord.STATE_INITIALIZED) {
                finishWith("录音器初始化失败（系统限制）");
                return false;
            }
            mRecord.startRecording();
            if (mRecord.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) {
                finishWith("录音器未能启动（系统限制）");
                return false;
            }
            return true;
        } catch (SecurityException e) {
            finishWith("缺少录音权限，请回 App 允许麦克风权限");
            return false;
        } catch (Throwable t) {
            finishWith("捕获内部音频出错：" + t.getClass().getSimpleName());
            return false;
        }
    }

    private void readLoop() {
        short[] buffer = new short[1600];
        while (mRunning) {
            int n;
            try {
                n = mRecord.read(buffer, 0, buffer.length);
            } catch (Exception e) {
                break;
            }
            if (n <= 0) {
                if (n == AudioRecord.ERROR_DEAD_OBJECT) {
                    break;
                }
                continue;
            }
            double sum = 0;
            for (int i = 0; i < n; i++) {
                double v = buffer[i] / 32768.0;
                sum += v * v;
            }
            double rms = Math.sqrt(sum / n);
            mFrames++;
            if (rms > 0.004) {
                mLoudFrames++;
            }
            if (rms > mPeak) {
                mPeak = rms;
            }
            pushLevel(rms);
        }
    }

    private void pushLevel(final double rms) {
        mHandler.post(new Runnable() {
            @Override
            public void run() {
                if (mLevelView == null) {
                    return;
                }
                int bars = (int) Math.round(Math.min(1.0, rms * 12) * 18);
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < 18; i++) {
                    sb.append(i < bars ? '█' : '·');
                }
                mLevelView.setText(String.format("内录  %s  %.3f", sb.toString(), rms));
                mLevelView.setTextColor(rms > 0.004
                        ? Color.parseColor("#5FE3A1")
                        : Color.parseColor("#6B7C99"));
                updateVerdict();
            }
        });
    }

    private void updateVerdict() {
        if (mVerdictShown || mVerdictView == null) {
            return;
        }
        long elapsed = System.currentTimeMillis() - mStartedAt;
        if (elapsed < 4000) {
            mVerdictView.setText("正在听…请让抖音播放有声音的视频（音量别静音）");
            return;
        }
        double loudRatio = mFrames == 0 ? 0 : (double) mLoudFrames / mFrames;
        if (mPeak > 0.006 && loudRatio > 0.03) {
            mVerdictView.setText("✅ 内录通了，抓到了播放的声音");
            mVerdictView.setTextColor(Color.parseColor("#5FE3A1"));
            LAST_RESULT = "内录正常，能抓到系统播放的声音";
        } else {
            mVerdictView.setText("❌ 内录是静音的 → 这个 App 禁止了被录制");
            mVerdictView.setTextColor(Color.parseColor("#FF8A80"));
            LAST_RESULT = "内录静音，目标 App 禁止了音频捕获，需要改用麦克风";
        }
        mVerdictShown = true;
        mVerdictView.postDelayed(new Runnable() {
            @Override
            public void run() {
                mVerdictShown = false;
            }
        }, 3000);
    }

    private void showOverlay() {
        if (mOverlay != null) {
            return;
        }
        mWindowManager = (WindowManager) getSystemService(Context.WINDOW_SERVICE);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.HORIZONTAL);
        root.setGravity(Gravity.CENTER_VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.parseColor("#EE0B1220"));
        bg.setCornerRadius(dp(14));
        bg.setStroke(dp(1), Color.parseColor("#2A3A55"));
        root.setBackground(bg);
        root.setPadding(dp(14), dp(10), dp(8), dp(10));

        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);

        mVerdictView = new TextView(this);
        mVerdictView.setText("正在听…请让抖音播放有声音的视频");
        mVerdictView.setTextColor(Color.parseColor("#8FA3C8"));
        mVerdictView.setTextSize(11);
        column.addView(mVerdictView);

        mLevelView = new TextView(this);
        mLevelView.setText("内录  ··················  0.000");
        mLevelView.setTextColor(Color.parseColor("#6B7C99"));
        mLevelView.setTextSize(13);
        mLevelView.setPadding(0, dp(4), 0, 0);
        column.addView(mLevelView);

        root.addView(column, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        TextView close = new TextView(this);
        close.setText("✕");
        close.setTextColor(Color.parseColor("#6B7C99"));
        close.setTextSize(16);
        close.setPadding(dp(12), dp(4), dp(8), dp(4));
        close.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                stopSelf();
            }
        });
        root.addView(close);

        int type = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                : WindowManager.LayoutParams.TYPE_PHONE;

        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                type,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.BOTTOM;
        lp.y = dp(140);
        lp.x = 0;
        lp.width = WindowManager.LayoutParams.MATCH_PARENT;
        int margin = dp(14);
        lp.horizontalMargin = 0.02f;

        root.setOnTouchListener(new View.OnTouchListener() {
            private int startY;
            private float touchY;
            private boolean dragging;

            @Override
            public boolean onTouch(View v, MotionEvent event) {
                WindowManager.LayoutParams p = (WindowManager.LayoutParams) v.getLayoutParams();
                switch (event.getAction()) {
                    case MotionEvent.ACTION_DOWN:
                        startY = p.y;
                        touchY = event.getRawY();
                        dragging = false;
                        return false;
                    case MotionEvent.ACTION_MOVE:
                        int dy = (int) (touchY - event.getRawY());
                        if (Math.abs(dy) > dp(6)) {
                            dragging = true;
                            p.y = Math.max(0, startY + dy);
                            try {
                                mWindowManager.updateViewLayout(v, p);
                            } catch (Exception ignored) {
                            }
                        }
                        return dragging;
                    default:
                        return false;
                }
            }
        });

        try {
            mWindowManager.addView(root, lp);
            mOverlay = root;
        } catch (Exception e) {
            mOverlay = null;
        }
    }

    private void finishWith(String message) {
        LAST_RESULT = message;
        if (mVerdictView != null) {
            final String m = message;
            mHandler.post(new Runnable() {
                @Override
                public void run() {
                    if (mVerdictView != null) {
                        mVerdictView.setText(m);
                        mVerdictView.setTextColor(Color.parseColor("#FF8A80"));
                    }
                }
            });
        }
    }

    @Override
    public void onDestroy() {
        mRunning = false;
        RUNNING = false;
        try {
            if (mReadThread != null) {
                mReadThread.join(600);
            }
        } catch (Exception ignored) {
        }
        if (mRecord != null) {
            try {
                mRecord.stop();
            } catch (Exception ignored) {
            }
            try {
                mRecord.release();
            } catch (Exception ignored) {
            }
            mRecord = null;
        }
        if (mVirtualDisplay != null) {
            try {
                mVirtualDisplay.release();
            } catch (Exception ignored) {
            }
            mVirtualDisplay = null;
        }
        if (mImageReader != null) {
            try {
                mImageReader.close();
            } catch (Exception ignored) {
            }
            mImageReader = null;
        }
        if (mProjection != null) {
            try {
                mProjection.stop();
            } catch (Exception ignored) {
            }
            mProjection = null;
        }
        if (mOverlay != null) {
            try {
                mWindowManager.removeView(mOverlay);
            } catch (Exception ignored) {
            }
            mOverlay = null;
        }
        mLevelView = null;
        mVerdictView = null;
        super.onDestroy();
    }

    private int dp(int v) {
        return Math.round(getResources().getDisplayMetrics().density * v);
    }
}
