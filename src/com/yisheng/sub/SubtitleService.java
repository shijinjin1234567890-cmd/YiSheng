package com.yisheng.sub;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Point;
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
import android.text.TextUtils;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.WindowManager;
import android.view.animation.DecelerateInterpolator;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.k2fsa.sherpa.onnx.EndpointConfig;
import com.k2fsa.sherpa.onnx.EndpointRule;
import com.k2fsa.sherpa.onnx.FeatureConfig;
import com.k2fsa.sherpa.onnx.OnlineModelConfig;
import com.k2fsa.sherpa.onnx.OnlineRecognizer;
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig;
import com.k2fsa.sherpa.onnx.OnlineRecognizerResult;
import com.k2fsa.sherpa.onnx.OnlineStream;
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig;

import java.io.File;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

public class SubtitleService extends Service {

    private static final String TAG = "SubtitleService";

    /** 内置识别模型（assets 打包，随 APK 分发）——sherpa Zipformer-en int8 散文件 */
    private static final String BUNDLED_ASSET = "sherpa";
    private static final String BUNDLED_DIR = "sherpa-model";

    public static final String ACTION_START = "com.yisheng.sub.START";
    public static final String ACTION_STOP = "com.yisheng.sub.STOP";
    public static final String EXTRA_CODE = "code";
    public static final String EXTRA_DATA = "data";

    public static volatile String STATUS = "";
    public static volatile boolean RUNNING = false;

    private static final int SAMPLE_RATE = 16000;
    private static final int CHUNK = 1600;           // 100ms
    private static final int IDLE_MS = 1600;         // 连续静音多久进入待机（不喂音频）
    private static final int PAUSE_FLUSH_MS = 500; // 完整短答可先交，半句仍由分句器等待
    private static final long PARTIAL_TRANSLATION_MS = 1200;
    private static final int PARTIAL_MIN_WORDS = 3;
    private static final int PARTIAL_MAX_WORDS = 24;
    // sherpa 端点检测起测参数（非官方默认，需真机扫描调优）。
    // rule1：纯 1.5s 静音收尾；rule2：已解码文本后 0.6s 静音收尾；
    // rule3：语音累计超 20s 后，0.4s 静音即可切出（防止长句被 0.6s 拖太久）。
    // 让 Zipformer 自己切到更自然的句界，减少碎片；SentenceSplitter 再按句法重拼。
    private static final float EP_RULE1_SIL = 1.5f;
    private static final float EP_RULE2_SIL = PAUSE_FLUSH_MS / 1000f;
    private static final float EP_RULE3_SIL = 0.4f;
    private static final float EP_RULE3_LEN = 20.0f;

    private static final int NOTIF_ID = 2001;
    private static final String CHANNEL = "subtitle";

    /** 拟声/语气词：BGM 被模型「听」成词时，基本都是这几个，单独出现就直接丢掉 */
    private static final HashSet<String> FILLER = new HashSet<String>(Arrays.asList(
            "oh", "ah", "uh", "um", "hmm", "mm", "mmm", "yeah", "yea", "ya", "na",
            "la", "da", "doo", "ha", "haha", "woo", "ooh", "aah", "eh", "huh", "sh",
            "ss", "mmm", "ahh", "ohh", "hm", "mah", "bah", "dah", "lah", "nah"));

    private MediaProjection mProjection;
    private VirtualDisplay mVirtualDisplay;
    private ImageReader mImageReader;
    private AudioRecord mRecord;
    private OnlineRecognizer mAsr;
    private OnlineStream mStream;
    private Thread mWorker;
    private volatile boolean mRunning;

    private Thread mMtWorker;
    private volatile com.yisheng.mt.Translator mMt;
    private volatile com.yisheng.mt.OnlineTranslator mOnline;
    private volatile long mOnlineRetryAt;      // 熔断：此时间点前不再尝试在线
    private int mOnlineFailCount;
    private volatile String mTranslationMode = "";
    private final LinkedBlockingQueue<Job> mMtQueue = new LinkedBlockingQueue<Job>(3);

    // 预览只保留最新请求，正式字幕始终优先。
    private final AtomicReference<Job> mPendingPartial = new AtomicReference<Job>();
    private volatile long mPartialGeneration;
    private String mPreviousPartial = "";
    private String mLastPartialRequest = "";
    private long mLastPartialRequestAt;

    private final SentenceSplitter mSplitter = new SentenceSplitter();

    private final ModelInstaller.Progress mInstallProgress = new ModelInstaller.Progress() {
        @Override
        public void onStep(String message) {
            setBadge(message);
        }
    };

    private WindowManager mWindowManager;
    private LinearLayout mOverlay;
    private LinearLayout mScroll;
    private ScrollView mLandscapeScroll;
    private GradientDrawable mOverlayBackground;
    private TextView mPartial;
    private TextView mPartialZh;
    private TextView mBadge;
    private TextView mHint;

    // 横竖屏：横屏时字号小一点、字幕条贴更低，别把画面压掉一大块
    private boolean mLandscape;
    private int mUserDy;                 // 用户在默认高度基础上拖出来的偏移
    private DisplayManager.DisplayListener mDisplayListener;

    // 每条字幕一个自增 id，翻译回来时按 id 精确填回那一行，绝不串行
    private long mSeq;
    private final HashMap<Long, TextView> mZhById = new HashMap<Long, TextView>();
    private final HashMap<Long, TextView> mEnById = new HashMap<Long, TextView>();
    private final HashMap<Long, View> mItemById = new HashMap<Long, View>();
    private final ConcurrentHashMap<Long, Long> mTextVersion = new ConcurrentHashMap<Long, Long>();
    private final ArrayDeque<Long> mOrder = new ArrayDeque<Long>();

    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private long mLastUiAt;

    private static final class Job {
        final long id;
        final String text;
        final long version;
        final long queuedAt;

        Job(long id, String text, long version) {
            this.id = id;
            this.text = text;
            this.version = version;
            this.queuedAt = System.currentTimeMillis();
        }
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        CrashGuard.install(getApplicationContext());
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        try {
            return handleStart(intent);
        } catch (Throwable t) {
            Log.e(TAG, "服务启动崩溃", t);
            CrashGuard.save(this, "SubtitleService.onStartCommand", t);
            setBadge("启动失败：" + t.getClass().getSimpleName());
            return START_NOT_STICKY;
        }
    }

    private int handleStart(Intent intent) {
        if (intent == null) {
            return START_NOT_STICKY;
        }
        if (ACTION_STOP.equals(intent.getAction())) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (!ACTION_START.equals(intent.getAction())) {
            return START_NOT_STICKY;
        }

        startForegroundCompat();
        showOverlay();
        setBadge("正在启动…");

        int code = intent.getIntExtra(EXTRA_CODE, 0);
        Intent data = projectionData(intent);
        if (!beginProjection(code, data)) {
            return START_NOT_STICKY;
        }

        mRunning = true;
        RUNNING = true;
        mWorker = new Thread(new Runnable() {
            @Override
            public void run() {
                prepareAndRun();
            }
        }, "subtitle-worker");
        mWorker.start();
        return START_NOT_STICKY;
    }

    private void startForegroundCompat() {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel ch = new NotificationChannel(
                    CHANNEL, "实时字幕", NotificationManager.IMPORTANCE_LOW);
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);
        }
        Notification n = buildNotification();
        if (Build.VERSION.SDK_INT >= 29) {
            try {
                startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
            } catch (Throwable t) {
                // 有些 ROM 在还没拿到投屏授权前拒绝带 mediaProjection 类型，先退成普通前台服务
                Log.w(TAG, "带类型的前台服务被拒，改用普通前台服务", t);
                startForeground(NOTIF_ID, n);
            }
        } else {
            startForeground(NOTIF_ID, n);
        }
    }

    @SuppressWarnings("deprecation") // API 29–32 only support the untyped overload.
    private Intent projectionData(Intent intent) {
        return Build.VERSION.SDK_INT >= 33 ? intent.getParcelableExtra(EXTRA_DATA, Intent.class)
                : intent.getParcelableExtra(EXTRA_DATA);
    }

    private Notification buildNotification() {
        Notification.Builder b = new Notification.Builder(this, CHANNEL);
        b.setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setContentTitle("译声 · 实时字幕")
                .setContentText("正在为屏幕上的声音生成字幕")
                .setOngoing(true);
        return b.build();
    }

    /** 拿到投屏会话之后，再把前台服务类型补成 mediaProjection（Android 14 需要） */
    private void upgradeForegroundType() {
        if (Build.VERSION.SDK_INT < 29) {
            return;
        }
        try {
            startForeground(NOTIF_ID, buildNotification(),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
        } catch (Throwable t) {
            Log.w(TAG, "补前台服务类型失败（不致命）", t);
        }
    }

    private boolean beginProjection(int resultCode, Intent data) {
        if (data == null || resultCode == 0) {
            fail("录屏授权数据丢失，请回应用重新开始");
            return false;
        }
        MediaProjectionManager mpm =
                (MediaProjectionManager) getSystemService(Context.MEDIA_PROJECTION_SERVICE);
        try {
            mProjection = mpm.getMediaProjection(resultCode, data);
        } catch (Exception e) {
            fail("建立录屏会话失败：" + e.getMessage());
            return false;
        }
        if (mProjection == null) {
            fail("系统拒绝了录屏会话");
            return false;
        }
        mProjection.registerCallback(new MediaProjection.Callback() {
            @Override
            public void onStop() {
                stopSelf();
            }
        }, mHandler);

        DisplayMetrics dm = getResources().getDisplayMetrics();
        mImageReader = ImageReader.newInstance(2, 2, PixelFormat.RGBA_8888, 2);
        try {
            mVirtualDisplay = mProjection.createVirtualDisplay(
                    "yisheng-sub", 2, 2, dm.densityDpi,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                    mImageReader.getSurface(), null, mHandler);
        } catch (Exception e) {
            fail("创建虚拟显示失败：" + e.getMessage());
            return false;
        }
        upgradeForegroundType();
        return true;
    }

    /**
     * sherpa Zipformer-en int8 模型已内置进 APK（assets/sherpa），随包分发、纯离线。
     * 5 个散文件（encoder/decoder/joiner/tokens/bpe）复制到 filesDir 后用绝对路径加载。
     */
    private File obtainAsrModel() throws IOException {
        return ModelInstaller.ensure(this, BUNDLED_ASSET, BUNDLED_DIR, mInstallProgress);
    }

    /** 组装 sherpa Zipformer 流式识别配置（显式起测参数，非官方默认） */
    private OnlineRecognizerConfig buildAsrConfig(File modelDir) {
        String dir = modelDir.getAbsolutePath();
        String enc = dir + "/encoder-epoch-99-avg-1-chunk-16-left-64.int8.onnx";
        String dec = dir + "/decoder-epoch-99-avg-1-chunk-16-left-64.int8.onnx";
        String joi = dir + "/joiner-epoch-99-avg-1-chunk-16-left-64.int8.onnx";
        String tok = dir + "/tokens.txt";

        FeatureConfig feat = new FeatureConfig(SAMPLE_RATE, 80, 0.0f);

        OnlineTransducerModelConfig transducer = new OnlineTransducerModelConfig();
        transducer.setEncoder(enc);
        transducer.setDecoder(dec);
        transducer.setJoiner(joi);

        OnlineModelConfig model = new OnlineModelConfig();
        model.setTransducer(transducer);
        model.setTokens(tok);
        model.setNumThreads(Math.min(4, Runtime.getRuntime().availableProcessors()));
        model.setDebug(false);

        EndpointRule rule1 = new EndpointRule(false, EP_RULE1_SIL, 0.0f);
        EndpointRule rule2 = new EndpointRule(true, EP_RULE2_SIL, 0.0f);
        EndpointRule rule3 = new EndpointRule(false, EP_RULE3_SIL, EP_RULE3_LEN);
        EndpointConfig endpoint = new EndpointConfig(rule1, rule2, rule3);

        OnlineRecognizerConfig cfg = new OnlineRecognizerConfig();
        cfg.setFeatConfig(feat);
        cfg.setModelConfig(model);
        cfg.setEndpointConfig(endpoint);
        cfg.setEnableEndpoint(true);
        cfg.setDecodingMethod("modified_beam_search");
        cfg.setMaxActivePaths(4);
        cfg.setBlankPenalty(0.0f);
        return cfg;
    }

    private void prepareAndRun() {
        // 声明在 try 外面：catch 里清安装标记时要用（try 块内声明的变量 catch 看不到）
        File modelDir = null;
        try {
            String[] abis = Build.SUPPORTED_ABIS;
            boolean arm64 = false;
            for (String a : abis) {
                if ("arm64-v8a".equals(a)) {
                    arm64 = true;
                }
            }
            if (!arm64) {
                fail("这台手机是 32 位架构，跑不了识别库（" + TextUtils.join("/", abis) + "）");
                return;
            }
            try {
                System.loadLibrary("sherpa-onnx-jni");
            } catch (Throwable ignored) {
                // sherpa 类的 companion 也会加载，这里只是多一层保险
            }
            modelDir = obtainAsrModel();
            setBadge("加载模型…");
            mAsr = new OnlineRecognizer(null, buildAsrConfig(modelDir));
            mStream = mAsr.createStream("");
            // 新模型加载成功后删掉旧 Vosk 模型目录（assets/model-en 已被替换，filesDir 里的旧目录删掉省空间）
            ModelInstaller.deleteRecursive(new File(getFilesDir(), "model-en"));
            ModelInstaller.deleteRecursive(new File(getFilesDir(), "model-en-lgraph"));
        } catch (Throwable t) {
            Log.e(TAG, "模型准备失败", t);
            CrashGuard.save(this, "prepareAndRun", t);
            // 复制/解压可能损坏：清掉安装标记，下次启动重来；旧模型此时还没删，不卡死
            if (modelDir != null) {
                new File(modelDir, ".installed").delete();
            }
            fail("模型准备失败：" + t.getClass().getSimpleName());
            return;
        }
        if (!mRunning) {
            return;
        }
        if (!startAudio()) {
            return;
        }
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_DEFAULT);
        setBadge("正在听…");
        startTranslation();

        short[] buffer = new short[CHUNK];
        float[] fbuf = new float[CHUNK];   // sherpa 要 float 采样（-1.0~1.0）
        // 底噪估计：旧代码只在「比底噪更安静」时才更新，等于只降不升，
        // 于是小音量语音被判成静音、嘈杂环境又永远不待机。改成快降慢升。
        float noiseFloor = 120f;
        int quietSamples = 0;
        boolean active = false;
        boolean speechSinceEndpoint = false;
        float[] preRoll = new float[CHUNK];
        int preRollLength = 0;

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

            long sum = 0;
            for (int i = 0; i < n; i++) {
                int v = buffer[i];
                sum += (long) v * v;
            }
            int rms = (int) Math.sqrt((double) sum / Math.max(1, n));

            if (rms < noiseFloor) {
                // 更安静 → 立刻跟下去，环境一变就适应
                noiseFloor += (rms - noiseFloor) * 0.30f;
            } else if (rms < noiseFloor * 1.35f) {
                // 只吸收「贴着底噪」的平稳声音（BGM 就是这种）：
                // 慢慢把它当背景，于是音乐不再触发识别。
                // 起伏的人声远高于 1.35 倍底噪，不会把底噪顶上去。
                noiseFloor += (rms - noiseFloor) * 0.015f;
            }
            if (noiseFloor < 25f) {
                noiseFloor = 25f;
            }
            if (noiseFloor > 2200f) {
                noiseFloor = 2200f;
            }
            // 1.6 倍底噪 = 约 4dB。原 2.2 倍（7dB）太苛刻：BGM 大的视频里人声
            // 常常只有 BGM 的 1.2~1.8 倍，永远激活不了识别器，表现为「识别不到」。
            // BGM 本身平稳贴着底噪，不会超过 1.6 倍，不会误触发；绝对下限 80 保留。
            int gate = Math.max(80, (int) (noiseFloor * 1.6f));
            boolean voiced = rms > gate;
            long now = System.currentTimeMillis();

            if (voiced) {
                speechSinceEndpoint = true;
                quietSamples = 0;
                if (!active) {
                    active = true;
                    setBadge("正在听…");
                    if (preRollLength > 0) {
                        mStream.acceptWaveform(preRollLength == CHUNK ? preRoll
                                : java.util.Arrays.copyOf(preRoll, preRollLength), SAMPLE_RATE);
                        preRollLength = 0;
                    }
                }
            } else {
                quietSamples = Math.min(quietSamples + n, SAMPLE_RATE * 2);
            }

            int quietMs = quietSamples * 1000 / SAMPLE_RATE;
            if (!active) {
                for (int i = 0; i < n; i++) preRoll[i] = buffer[i] / 32768f;
                preRollLength = n;
                continue;
            }

            // 达到停顿阈值即结束当前字幕，避免下一位说话人的短句并回上一行。
            if (quietMs >= PAUSE_FLUSH_MS && !mSplitter.isEmpty()) {
                flushRest(quietMs);
            }
            if (quietMs >= IDLE_MS) {
                finishFragment(quietMs, speechSinceEndpoint);
                speechSinceEndpoint = false;
                flushRest(quietMs);
                active = false;
                setBadge("待机中（安静）");
                continue;
            }

            long t0 = System.nanoTime();
            try {
                // short→float（-1.0~1.0），sherpa 的 acceptWaveform 第二参数是采样率 16000
                for (int i = 0; i < n; i++) {
                    fbuf[i] = buffer[i] / 32768f;
                }
                mStream.acceptWaveform(n == fbuf.length ? fbuf
                        : java.util.Arrays.copyOf(fbuf, n), SAMPLE_RATE);
                // Codex 复核：ready 时持续 decode 到不 ready 为止，不能只 if 一次
                while (mAsr.isReady(mStream)) {
                    mAsr.decode(mStream);
                }
            } catch (Exception e) {
                continue;
            }
            long cost = (System.nanoTime() - t0) / 1000000L;
            mAsrMs = mAsrMs == 0 ? cost : (mAsrMs * 4 + cost) / 5;
            if (++mPerfTick % 10 == 0) {
                publishPerf();
            }

            if (mAsr.isEndpoint(mStream)) {
                finishFragment(quietMs, speechSinceEndpoint);
                speechSinceEndpoint = false;
            } else if (speechSinceEndpoint && ++mPartialTick % 3 == 0) {
                // 非端点时 getResult 返回当前 partial 文本（官方确认）
                pushPartial(mAsr.getResult(mStream).getText(), now);
            }
        }
        setBadge("已停止");
    }

    private void finishFragment(int quietMs, boolean hadSpeech) {
        String frag = hadSpeech ? mAsr.getResult(mStream).getText() : "";
        // 端点后必须 reset，否则上下文串扰到下一句
        mAsr.reset(mStream);
        clearPartial();
        if (frag != null && !frag.trim().isEmpty()) {
            // 置信度过滤首轮关闭（Codex 复核：ysProbs 不是词级置信度，阈值不可沿用），
            // 只靠 FILLER 拟声词过滤 + 底噪门控挡 BGM。归一成全小写喂断句器。
            String norm = frag.trim().toLowerCase(Locale.ROOT);
            if (isFillerOnly(norm)) {
                mRejectRun++;
                if (mRejectRun >= 4) {
                    mRejectRun = 0;
                    mSplitter.clear();
                }
            } else {
                mRejectRun = 0;
                mSplitter.push(norm);
                drainSentences();
                if (quietMs >= PAUSE_FLUSH_MS) flushRest(quietMs);
            }
        }
    }

    /** 把分句器里已经断好的句子全部取出来 */
    private void drainSentences() {
        String s;
        while ((s = mSplitter.pollReady()) != null) {
            // 结构断点：这是「一句话说完了」的地方，不要跟上一行合并
            commitSentence(s);
        }
    }

    /** 停顿到了：剩下多少都交出去（但要先确认它是一句完整的话，见 SentenceSplitter） */
    private void flushRest(int quietMs) {
        String s = mSplitter.takeRest(quietMs);
        if (s != null && !s.trim().isEmpty()) {
            // 明显停顿形成独立字幕边界
            commitSentence(s);
        }
    }

    private int mPartialTick;

    // 性能读数（滑动平均），显示在字幕条最下面那行小字
    private long mAsrMs, mMtMs, mMtLatencyMs;
    private int mPeakQueue;
    private int mRejectRun;
    private int mPerfTick;

    /**
     * 纯拟声词过滤（保留，Codex 复核：置信度过滤首轮关闭，但 FILLER 过滤 + 底噪门控兜 BGM）。
     * 背景音乐被「听成」词时，单独出现的几乎都是拟声/语气词，直接丢掉。
     */
    private static boolean isFillerOnly(String text) {
        String[] ws = text.trim().split(" ");
        if (ws.length == 0) {
            return true;
        }
        for (int i = 0; i < ws.length; i++) {
            String w = ws[i].replaceAll("[^a-z'-]", "");
            if (w.isEmpty() || !FILLER.contains(w)) {
                return false;
            }
        }
        return true;
    }

    static int wordCount(String s) {
        return Text.wordCount(s);
    }

    private void publishPerf() {
        StringBuilder sb = new StringBuilder("识别 ").append(mAsrMs).append("ms");
        if (mMtMs > 0) {
            sb.append(" · 推理 ").append(mMtMs).append("ms / 总延迟 ").append(mMtLatencyMs).append("ms");
        }
        sb.append(" · 队列峰值 ").append(mPeakQueue);
        setPerf(sb.toString());
    }

    private boolean startAudio() {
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
            mRecord = new AudioRecord.Builder()
                    .setAudioFormat(format)
                    // 大模型单帧处理更耗时，缓冲区给到约 2 秒吸收抖动，防溢出丢音频
                    .setBufferSizeInBytes(Math.max(minBuf * 4, 65536))
                    .setAudioPlaybackCaptureConfig(config)
                    .build();
            if (mRecord.getState() != AudioRecord.STATE_INITIALIZED) {
                fail("录音器初始化失败");
                return false;
            }
            mRecord.startRecording();
            return true;
        } catch (Throwable t) {
            Log.e(TAG, "启动音频失败", t);
            fail("抓声音失败：" + t.getClass().getSimpleName());
            return false;
        }
    }

    /** 交出一句完整的话：立刻上屏英文，中文等翻译回来按 id 填进同一行 */
    private void commitSentence(String raw) {
        final String text = forMt(raw);
        if (text.isEmpty()) {
            return;
        }
        mHandler.post(new Runnable() {
            @Override
            public void run() {
                if (mScroll == null) {
                    return;
                }
                long id = newEntry(text, mMt != null ? "···" : "");
                enqueueMt(id, text);
            }
        });
    }

    private void enqueueMt(long id, String text) {
        Long previous = mTextVersion.get(id);
        long version = previous == null ? 1 : previous + 1;
        mTextVersion.put(id, version);
        Job job = new Job(id, text, version);
        if (!mMtQueue.offer(job)) {
            Job dropped = mMtQueue.poll();
            mMtQueue.offer(job);
            // 被挤掉的句子不会再翻，把它的「···」占位清掉，别挂 15 秒像卡死
            if (dropped != null) {
                clearPlaceholder(dropped.id);
            }
        }
        mPeakQueue = Math.max(mPeakQueue, mMtQueue.size());
    }

    /** 清掉某句还没等到翻译的中文占位 */
    private void clearPlaceholder(long id) {
        TextView v = mZhById.get(id);
        if (v != null && "···".contentEquals(v.getText())) {
            v.setText("");
        }
    }

    /** 补大写、补句号：翻译模型是按「正常句子」训练的，这样比裸词串准 */
    static String forMt(String s) {
        // 真正的实现在 Text / NounFix，这样 PC 模拟器跑的是同一份代码
        return Text.forMt(s);
    }

    /** 翻译线程：模型准备得慢，先让英文照常出，准备好后再补中文 */
    private void startTranslation() {
        if (mMtWorker != null) {
            return;
        }
        mMtWorker = new Thread(new Runnable() {
            @Override
            public void run() {
                com.yisheng.mt.Translator t;
                initOnline();
                try {
                    android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_DEFAULT);
                    setBadge("准备翻译模型（首次约 10 秒）…");
                    File dir = ModelInstaller.ensure(SubtitleService.this, "mt", "mt",
                            new ModelInstaller.Progress() {
                                @Override
                                public void onStep(String message) {
                                    setBadge(message);
                                }
                            });
                    setBadge("加载翻译模型…");
                    int th = Math.min(4, Runtime.getRuntime().availableProcessors());
                    t = new com.yisheng.mt.Translator(dir, th, 2);
                    mMt = t;
                    mTranslationMode = mOnline == null ? "离线翻译" : "在线翻译待验证";
                    setBadge("正在听…");
                } catch (Throwable e) {
                    Log.e(TAG, "翻译模型加载失败", e);
                    CrashGuard.save(SubtitleService.this, "loadTranslator", e);
                    setBadge("翻译不可用，只显示英文（" + e.getClass().getSimpleName() + "）");
                    mHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            // 把占位的「···」清掉，只留英文，别让人以为卡住了
                            for (TextView v : mZhById.values()) {
                                v.setText("");
                            }
                        }
                    });
                    return;
                }
                while (mRunning) {
                    Job job;
                    try {
                        job = mMtQueue.poll();
                        if (job == null) {
                            job = mPendingPartial.getAndSet(null);
                        }
                        if (job == null) {
                            job = mMtQueue.poll(150, TimeUnit.MILLISECONDS);
                        }
                    } catch (InterruptedException e) {
                        break;
                    }
                    if (job == null) {
                        continue;
                    }
                    boolean partial = job.id == 0;
                    Long currentVersion = partial ? Long.valueOf(mPartialGeneration) : mTextVersion.get(job.id);
                    if (currentVersion == null || currentVersion.longValue() != job.version) {
                        continue;
                    }
                    String zh;
                    long tMt = System.nanoTime();
                    try {
                        // 临时字幕走本地模型，避免挤占正式字幕的在线额度。
                        zh = partial ? t.translate(job.text) : translateHybrid(t, job.text);
                    } catch (Throwable e) {
                        zh = null;
                    }
                    long mtCost = (System.nanoTime() - tMt) / 1000000L;
                    mMtMs = mMtMs == 0 ? mtCost : (mMtMs * 4 + mtCost) / 5;
                    mMtLatencyMs = System.currentTimeMillis() - job.queuedAt;
                    publishPerf();
                    if (zh != null && !zh.isEmpty()) {
                        if (partial) {
                            applyPartialZh(job.version, Text.cleanChinesePreview(zh));
                        } else {
                            applyZh(job.id, job.version, zh);
                        }
                    }
                }
            }
        }, "mt-worker");
        mMtWorker.start();
    }

    /** 从首页设置里读百度翻译 key，配了就构造在线翻译器，没配保持 null 走纯离线 */
    private void initOnline() {
        try {
            android.content.SharedPreferences sp =
                    getSharedPreferences("mt", Context.MODE_PRIVATE);
            String[] pair = TranslationSettings.read(sp);
            String appId = pair[0];
            String secret = pair[1];
            if (appId != null && !appId.trim().isEmpty()
                    && secret != null && !secret.trim().isEmpty()) {
                // 高级版（实名认证）QPS=10，本地限速 110ms；标准版 QPS=1 保持 1100ms
                boolean advanced = sp.getBoolean("baidu_advanced", false);
                mOnline = new com.yisheng.mt.OnlineTranslator(appId.trim(), secret.trim(),
                        1500, advanced ? 110L : 1100L);
            }
        } catch (Throwable ignored) {
            mOnline = null;
        }
    }

    /** 在线优先、离线兜底：在线失败（断网/限流/未配 key）退回本地模型；连续失败熔断 30 秒别傻等 */
    private String translateHybrid(com.yisheng.mt.Translator local, String text) {
        com.yisheng.mt.OnlineTranslator on = mOnline;
        long now = System.currentTimeMillis();
        if (on != null && now >= mOnlineRetryAt) {
            String zh = on.translate(text);
            if (zh != null && !zh.isEmpty()) {
                mOnlineFailCount = 0;
                setTranslationMode("在线翻译");
                return zh;
            }
            if (on.wasLocallyRateLimited()) {
                setTranslationMode("在线限速，使用离线翻译");
                return local != null ? local.translate(text) : null;
            }
            mOnlineFailCount++;
            if (mOnlineFailCount >= 3) {
                mOnlineRetryAt = now + 30000;
                mOnlineFailCount = 0;
            }
        }
        setTranslationMode(on == null ? "离线翻译" : "在线不可用，使用离线翻译");
        return local != null ? local.translate(text) : null;
    }

    private void setTranslationMode(String mode) {
        if (!mode.equals(mTranslationMode)) {
            mTranslationMode = mode;
            renderBadge();
        }
    }

    private void applyZh(final long id, final long version, final String zh) {
        mHandler.post(new Runnable() {
            @Override
            public void run() {
                Long current = mTextVersion.get(id);
                if (current == null || current.longValue() != version) return;
                TextView v = mZhById.get(id);
                if (v != null) {
                    v.setText(zh);
                }
            }
        });
    }

    /** 实时英文和预览翻译都取自当前识别片段。 */
    private void pushPartial(String raw, long now) {
        String normalized = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
        if (normalized.isEmpty()) {
            return;
        }
        queuePartialTranslation(normalized, now);

        if (now - mLastUiAt < 150) {
            return;
        }
        mLastUiAt = now;
        final String visible = tail(formatPartial(normalized));
        mHandler.post(new Runnable() {
            @Override
            public void run() {
                if (mPartial != null) {
                    mPartial.setText("▸ " + visible);
                    mPartial.setVisibility(View.VISIBLE);
                }
            }
        });
    }

    private static String formatPartial(String normalized) {
        String formatted = forMt(normalized.replaceAll("\\bi\\b", "I"));
        if (formatted.endsWith(".") && !normalized.endsWith(".")) {
            return formatted.substring(0, formatted.length() - 1);
        }
        return formatted;
    }

    private void queuePartialTranslation(String text, long now) {
        String previous = mPreviousPartial;
        mPreviousPartial = text;
        if (!mLastPartialRequest.isEmpty()
                && !(" " + text + " ").contains(" " + mLastPartialRequest + " ")) {
            // 识别器改写了已送翻的词，正在推理的旧结果也必须失效。
            mPendingPartial.set(null);
            mLastPartialRequest = "";
            mLastPartialRequestAt = 0;
            applyPartialZh(++mPartialGeneration, "");
            return;
        }
        if (now - mLastPartialRequestAt < PARTIAL_TRANSLATION_MS) {
            return;
        }
        String stable = stablePartial(previous, text);
        if (wordCount(stable) < PARTIAL_MIN_WORDS || isFillerOnly(stable)
                || stable.equals(mLastPartialRequest)) {
            return;
        }
        mLastPartialRequest = stable;
        mLastPartialRequestAt = now;
        mPendingPartial.set(new Job(0, forMt(stable), ++mPartialGeneration));
    }

    /** 取两次识别一致的完整单词，末尾仍可能变化的单词先跳过。 */
    private static String stablePartial(String previous, String current) {
        int limit = Math.min(previous.length(), current.length());
        int shared = 0;
        while (shared < limit && previous.charAt(shared) == current.charAt(shared)) {
            shared++;
        }
        int end = shared < current.length() && current.charAt(shared) == ' '
                ? shared : current.lastIndexOf(' ', shared - 1);
        if (end <= 0) {
            return "";
        }
        int start = end;
        for (int i = 0; i < PARTIAL_MAX_WORDS && start >= 0; i++) {
            start = current.lastIndexOf(' ', start - 1);
        }
        return current.substring(start + 1, end);
    }

    private void applyPartialZh(final long generation, final String zh) {
        mHandler.post(new Runnable() {
            @Override
            public void run() {
                if (mRunning && generation == mPartialGeneration && mPartialZh != null) {
                    if (!zh.contentEquals(mPartialZh.getText())) {
                        mPartialZh.setText(zh);
                    }
                    mPartialZh.setVisibility(zh.isEmpty() ? View.GONE : View.VISIBLE);
                }
            }
        });
    }

    private void clearPartial() {
        mPartialGeneration++;
        mPendingPartial.set(null);
        mPreviousPartial = "";
        mLastPartialRequest = "";
        mLastPartialRequestAt = 0;
        mHandler.post(new Runnable() {
            @Override
            public void run() {
                if (mPartial != null) {
                    mPartial.setText("");
                    mPartial.setVisibility(View.GONE);
                }
                if (mPartialZh != null) {
                    mPartialZh.setText("");
                    mPartialZh.setVisibility(View.GONE);
                }
            }
        });
    }

    private static String tail(String s) {
        if (s.length() <= 70) {
            return s;
        }
        int cut = s.lastIndexOf(' ', s.length() - 65);
        return "… " + s.substring(cut > 0 ? cut + 1 : s.length() - 60);
    }

    // ===== 滚动字幕 =====

    private long newEntry(String en, String zh) {
        long id = ++mSeq;

        LinearLayout item = new LinearLayout(this);
        item.setOrientation(LinearLayout.VERTICAL);
        item.setPadding(0, dp(2), 0, dp(7));

        TextView zhView = new TextView(this);
        zhView.setText(zh);
        zhView.setTextColor(Color.parseColor("#F5F9FF"));
        zhView.setLineSpacing(dp(1), 1f);
        // 底板透光了，字得自己带一圈投影，压在亮画面上也不会糊
        zhView.setShadowLayer(dp(3), 0, dp(1), 0xE6000000);
        item.addView(zhView);

        TextView enView = new TextView(this);
        enView.setText(en);
        enView.setTextColor(Color.parseColor("#8AA2C8"));
        enView.setPadding(0, dp(2), 0, 0);
        enView.setShadowLayer(dp(2), 0, dp(1), 0xCC000000);
        item.addView(enView);

        mZhById.put(id, zhView);
        mTextVersion.put(id, 0L);
        mEnById.put(id, enView);
        mItemById.put(id, item);
        mOrder.addLast(id);
        applyEntryStyle(id, true);

        scrollIn(item);
        watchPlaceholder(id);
        return id;
    }

    /** 翻译排队被挤掉时，占位的「···」不能永远挂着，否则看着像卡死 */
    private void watchPlaceholder(final long id) {
        mScroll.postDelayed(new Runnable() {
            @Override
            public void run() {
                TextView v = mZhById.get(id);
                if (v != null && "···".contentEquals(v.getText())) {
                    v.setText("");
                }
            }
        }, 15000);
    }

    /** 新的一行从底部推上来，上边的整体上移——就是视频字幕的滚动感 */
    private void scrollIn(final LinearLayout item) {
        // 第一条真字幕进来：撤掉「等待画面出声」的占位，并把视口撑到两条高。
        // 高度变化和 addView 落在同一帧，只会布局一次，不会闪。
        if (mHint != null) {
            mScroll.removeView(mHint);
            mHint = null;
        }
        if (!mLandscape) {
            setViewportHeight(dp(124));
        }
        mScroll.addView(item);
        pruneLater();
        if (mLandscape) {
            return;
        }
        mScroll.getViewTreeObserver().addOnPreDrawListener(new ViewTreeObserver.OnPreDrawListener() {
            @Override
            public boolean onPreDraw() {
                ViewTreeObserver vto = mScroll.getViewTreeObserver();
                if (vto.isAlive()) {
                    vto.removeOnPreDrawListener(this);
                }
                if (mLandscape) {
                    return true;
                }
                int h = item.getHeight();
                if (h <= 0) {
                    h = dp(54);
                }
                int count = mScroll.getChildCount();
                for (int i = 0; i < count - 1; i++) {
                    View c = mScroll.getChildAt(i);
                    compact(c);
                    c.animate().cancel();
                    c.setTranslationY(c.getTranslationY() + h);
                    // 越旧越淡：只有最新一句是「当前台词」，上一条留作对照，再往上就该退场了
                    float a = (i == count - 2) ? 0.95f : 0.85f;
                    c.animate().translationY(0f).alpha(a)
                            .setDuration(210)
                            .setInterpolator(new DecelerateInterpolator())
                            .start();
                }
                item.setAlpha(0.15f);
                item.setTranslationY(h);
                item.animate().translationY(0f).alpha(1f)
                        .setDuration(210)
                        .setInterpolator(new DecelerateInterpolator())
                        .start();
                return true;
            }
        });
    }

    /** 保留最近四条，避免字幕 View 越堆越多 */
    private void pruneLater() {
        mScroll.postDelayed(new Runnable() {
            @Override
            public void run() {
                while (mOrder.size() > 4) {
                    long old = mOrder.removeFirst();
                    View v = mItemById.remove(old);
                    mZhById.remove(old);
                    mTextVersion.remove(old);
                    mEnById.remove(old);
                    if (v != null) {
                        if (mLandscapeScroll != null && mLandscapeScroll.canScrollVertically(1)) {
                            // 用户在回看历史时，抵消移除顶部旧字幕造成的位置跳动。
                            mLandscapeScroll.scrollBy(0, -v.getHeight());
                        }
                        mScroll.removeView(v);
                    }
                }
            }
        }, 340);
    }

    /**
     * 上一条退成「一行小注」：只留中文一行、英文收起。
     * 字幕框就不会被历史台词越撑越高，画面被压住的面积小一半。
     */
    private void compact(View item) {
        if (!(item instanceof LinearLayout)) {
            return;
        }
        LinearLayout ll = (LinearLayout) item;
        if (ll.getChildCount() < 2) {
            return;
        }
        View en = ll.getChildAt(1);
        if (en.getVisibility() == View.GONE) {
            return;
        }
        en.setVisibility(View.GONE);
        View zh = ll.getChildAt(0);
        if (zh instanceof TextView) {
            ((TextView) zh).setMaxLines(1);
        }
    }

    private void applyEntryStyle(long id, boolean latest) {
        boolean compact = !mLandscape && !latest;
        TextView zh = mZhById.get(id);
        TextView en = mEnById.get(id);
        zh.setTextSize(mLandscape ? 13 : 16);
        en.setTextSize(mLandscape ? 9 : 11);
        zh.setMaxLines(mLandscape ? Integer.MAX_VALUE : (compact ? 1 : 3));
        en.setMaxLines(mLandscape ? Integer.MAX_VALUE : 1);
        zh.setEllipsize(mLandscape ? null : TextUtils.TruncateAt.END);
        en.setEllipsize(mLandscape ? null : TextUtils.TruncateAt.END);
        en.setVisibility(compact ? View.GONE : View.VISIBLE);
    }

    private volatile String mStatusBase = "";
    private volatile String mPerfNote = "";

    private void setBadge(final String text) {
        mStatusBase = text;
        STATUS = text;
        renderBadge();
    }

    /** 性能读数：只在数字变了才重绘，避免刷屏 */
    private void setPerf(String note) {
        if (note == null || note.equals(mPerfNote)) {
            return;
        }
        mPerfNote = note;
        renderBadge();
    }

    private void renderBadge() {
        mHandler.post(new Runnable() {
            @Override
            public void run() {
                if (mBadge != null) {
                    String visible = mStatusBase;
                    if (!mTranslationMode.isEmpty()) {
                        visible += " · " + mTranslationMode;
                    }
                    if (!mLandscape && !mPerfNote.isEmpty()) {
                        visible += " · " + mPerfNote;
                    }
                    mBadge.setText(visible);
                }
            }
        });
    }

    private void fail(String message) {
        setBadge(message);
        mRunning = false;
    }

    private void showOverlay() {
        if (mOverlay != null) {
            return;
        }
        mWindowManager = (WindowManager) getSystemService(Context.WINDOW_SERVICE);

        LinearLayout root = new LinearLayout(this) {
            @Override protected void onMeasure(int widthSpec, int heightSpec) {
                if (mLandscape) {
                    int limit = Math.max(1, displaySize().y / 3);
                    if (MeasureSpec.getMode(heightSpec) != MeasureSpec.UNSPECIFIED) {
                        limit = Math.min(limit, MeasureSpec.getSize(heightSpec));
                    }
                    heightSpec = MeasureSpec.makeMeasureSpec(limit, MeasureSpec.AT_MOST);
                }
                super.onMeasure(widthSpec, heightSpec);
            }
        };
        root.setOrientation(LinearLayout.VERTICAL);
        // 底板不能再是整块实心黑：从底边（最新一句所在处）的半透明，往上渐变到全透明，
        // 旧句子自然淡出，画面只被压住一小条，不会被一整块黑框糊住。
        mOverlayBackground = new GradientDrawable(
                GradientDrawable.Orientation.BOTTOM_TOP,
                new int[]{0x590B1220, 0x3D0B1220, 0x1F0B1220, 0x000B1220});
        mOverlayBackground.setCornerRadius(dp(14));
        root.setBackground(mOverlayBackground);
        root.setPadding(dp(12), dp(9), dp(12), dp(7));

        // 滚动区：底边对齐，新的往上顶、旧的滑出上边缘。
        // 还没出字幕时只有一个字的提示，所以先给一条的高度，别一开始就占一大块。
        mScroll = new LinearLayout(this);
        mScroll.setOrientation(LinearLayout.VERTICAL);
        mScroll.setGravity(Gravity.BOTTOM);
        mScroll.setClipChildren(true);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(46));
        root.addView(mScroll, slp);

        mHint = new TextView(this);
        mHint.setText("等待画面出声…");
        mHint.setTextColor(Color.parseColor("#7C8FB0"));
        mHint.setTextSize(14);
        mScroll.addView(mHint);

        mPartialZh = new TextView(this);
        mPartialZh.setVisibility(View.GONE);
        mPartialZh.setTextColor(Color.parseColor("#B9C9E0"));
        mPartialZh.setTextSize(14);
        mPartialZh.setMaxLines(2);
        mPartialZh.setEllipsize(TextUtils.TruncateAt.END);
        mPartialZh.setShadowLayer(dp(2), 0, dp(1), 0xCC000000);
        root.addView(mPartialZh);

        mPartial = new TextView(this);
        mPartial.setText("");
        mPartial.setVisibility(View.GONE);
        mPartial.setTextColor(Color.parseColor("#5A719A"));
        mPartial.setTextSize(12);
        mPartial.setMaxLines(1);
        mPartial.setEllipsize(TextUtils.TruncateAt.START);
        mPartial.setPadding(0, dp(2), 0, 0);
        mPartial.setShadowLayer(dp(2), 0, dp(1), 0xCC000000);
        root.addView(mPartial);

        mBadge = new TextView(this);
        mBadge.setText("正在启动…");
        mBadge.setTextColor(Color.parseColor("#4E6284"));
        mBadge.setTextSize(9);
        mBadge.setPadding(0, dp(5), 0, 0);
        mBadge.setShadowLayer(dp(2), 0, dp(1), 0xCC000000);
        root.addView(mBadge);

        int type = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY;

        final WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                type,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.BOTTOM;
        lp.y = defaultY();
        lp.horizontalMargin = mLandscape ? 0.08f : 0.03f;

        root.setOnTouchListener(new View.OnTouchListener() {
            private int startY;
            private float downY;
            private boolean dragging;
            private Runnable longPress;

            @Override
            public boolean onTouch(final View v, MotionEvent event) {
                final WindowManager.LayoutParams p = (WindowManager.LayoutParams) v.getLayoutParams();
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        startY = p.y;
                        downY = event.getRawY();
                        dragging = false;
                        // 按住不动 0.5 秒 = 长按关闭；手指一移动就取消，别让拖动被误判成关闭
                        longPress = new Runnable() {
                            @Override
                            public void run() {
                                stopSelf();
                            }
                        };
                        v.postDelayed(longPress, 500);
                        return true;
                    case MotionEvent.ACTION_MOVE: {
                        int dy = (int) (downY - event.getRawY());
                        if (Math.abs(dy) > dp(8)) {
                            if (!dragging) {
                                dragging = true;
                                if (longPress != null) {
                                    v.removeCallbacks(longPress);
                                    longPress = null;
                                }
                            }
                            p.y = clampY(startY + dy);
                            try {
                                mWindowManager.updateViewLayout(v, p);
                            } catch (Exception ignored) {
                            }
                        }
                        return true;
                    }
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        if (longPress != null) {
                            v.removeCallbacks(longPress);
                            longPress = null;
                        }
                        if (dragging) {
                            // 记住用户拖出来的偏移，转屏时按同样的偏移还原
                            mUserDy = p.y - defaultY();
                        }
                        return true;
                    default:
                        return false;
                }
            }
        });

        try {
            mWindowManager.addView(root, lp);
            mOverlay = root;
        } catch (Exception e) {
            Log.e(TAG, "悬浮窗创建失败", e);
            mOverlay = null;
            return;
        }
        watchRotation();
        // 启动时可能就是横屏（用户横着打开抖音），先对齐一次
        refreshOrientation(true);
    }

    // ===== 横竖屏适配 =====

    /** 字幕条离屏幕底边的高度 */
    private int defaultY() {
        return dp(mLandscape ? 20 : 150);
    }

    private int clampY(int y) {
        // 横屏预留一半屏幕给字幕窗及系统栏，避免继承竖屏拖动偏移后被裁切。
        return Math.max(0, mLandscape ? Math.min(y, displaySize().y / 2) : y);
    }

    @SuppressWarnings("deprecation") // Service window metrics can retain the pre-rotation bounds.
    private Point displaySize() {
        Point size = new Point();
        getSystemService(DisplayManager.class).getDisplay(android.view.Display.DEFAULT_DISPLAY).getSize(size);
        return size;
    }

    private void watchRotation() {
        if (mDisplayListener != null) {
            return;
        }
        mDisplayListener = new DisplayManager.DisplayListener() {
            @Override
            public void onDisplayAdded(int displayId) {
            }

            @Override
            public void onDisplayRemoved(int displayId) {
            }

            @Override
            public void onDisplayChanged(int displayId) {
                refreshOrientation(false);
            }
        };
        try {
            DisplayManager dm = (DisplayManager) getSystemService(Context.DISPLAY_SERVICE);
            dm.registerDisplayListener(mDisplayListener, mHandler);
        } catch (Throwable t) {
            Log.w(TAG, "监听屏幕旋转失败（不致命）", t);
        }
    }

    private void refreshOrientation(boolean force) {
        if (mOverlay == null) {
            return;
        }
        boolean land = isLandscapeNow();
        if (!force && land == mLandscape) {
            return;
        }
        mLandscape = land;
        updateSubtitleViewport();
        applySizes();
        applyLayoutParams();
    }

    /**
     * 这里必须看屏幕本身的尺寸，不能只看 getResources().getConfiguration()——
     * 后台服务没有 Activity，进程的 Configuration 在转屏时不一定跟着更新，会一直返回竖屏。
     */
    private boolean isLandscapeNow() {
        try {
            Point size = displaySize();
            return size.x > size.y;
        } catch (Throwable t) {
            return getResources().getConfiguration().orientation
                    == Configuration.ORIENTATION_LANDSCAPE;
        }
    }

    private void updateSubtitleViewport() {
        if (mLandscape && mLandscapeScroll == null) {
            mOverlay.removeView(mScroll);
            mLandscapeScroll = new ScrollView(this) {
                private int previousViewportHeight;

                @Override
                protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
                    int limit = Math.min(dp(100), Math.max(1, displaySize().y / 4));
                    if (MeasureSpec.getMode(heightMeasureSpec) != MeasureSpec.UNSPECIFIED) {
                        limit = Math.min(limit, MeasureSpec.getSize(heightMeasureSpec));
                    }
                    super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(limit, MeasureSpec.AT_MOST));
                }

                @Override
                protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
                    boolean followLatest = previousViewportHeight == 0
                            || getScrollY() + previousViewportHeight >= mScroll.getBottom();
                    super.onLayout(changed, left, top, right, bottom);
                    previousViewportHeight = getHeight();
                    if (followLatest) {
                        scrollTo(0, mScroll.getBottom() - getHeight());
                    }
                }
            };
            mLandscapeScroll.addView(mScroll, new ScrollView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            mOverlay.addView(mLandscapeScroll, 0, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        } else if (!mLandscape && mLandscapeScroll != null) {
            mLandscapeScroll.removeView(mScroll);
            mOverlay.removeView(mLandscapeScroll);
            mLandscapeScroll = null;
            mOverlay.addView(mScroll, 0, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, mHint == null ? dp(124) : dp(46)));
        }
        mOverlayBackground.setColors(mLandscape
                ? new int[]{0xDC0B1220, 0xB80B1220}
                : new int[]{0xD00B1220, 0xB80B1220});
    }

    private void applySizes() {
        mOverlay.setPadding(dp(12), dp(mLandscape ? 4 : 9), dp(12), dp(mLandscape ? 3 : 7));
        renderBadge();
        Long latest = mOrder.peekLast();
        for (Long id : mOrder) {
            applyEntryStyle(id, id.equals(latest));
            View item = mItemById.get(id);
            item.animate().cancel();
            item.setTranslationY(0f);
            item.setAlpha(1f);
        }
        if (mPartial != null) {
            mPartial.setTextSize(mLandscape ? 10 : 12);
        }
        if (mPartialZh != null) {
            mPartialZh.setTextSize(mLandscape ? 11 : 14);
            mPartialZh.setMaxLines(mLandscape ? 1 : 2);
        }
        if (mBadge != null) {
            mBadge.setTextSize(mLandscape ? 8 : 9);
            mBadge.setPadding(0, dp(mLandscape ? 2 : 5), 0, 0);
            mBadge.setMaxLines(mLandscape ? 1 : Integer.MAX_VALUE);
            mBadge.setEllipsize(mLandscape ? TextUtils.TruncateAt.END : null);
        }
        if (mHint != null) {
            mHint.setTextSize(mLandscape ? 11 : 14);
        }
    }

    private void setViewportHeight(int h) {
        if (mScroll == null) {
            return;
        }
        ViewGroup.LayoutParams lp = mScroll.getLayoutParams();
        if (lp == null || lp.height == h) {
            return;
        }
        lp.height = h;
        mScroll.setLayoutParams(lp);
    }

    private void applyLayoutParams() {
        if (mOverlay == null) {
            return;
        }
        WindowManager.LayoutParams p;
        try {
            p = (WindowManager.LayoutParams) mOverlay.getLayoutParams();
        } catch (Exception e) {
            return;
        }
        if (p == null) {
            return;
        }
        p.y = clampY(defaultY() + mUserDy);
        p.horizontalMargin = mLandscape ? 0.08f : 0.03f;
        try {
            mWindowManager.updateViewLayout(mOverlay, p);
        } catch (Exception ignored) {
        }
    }

    @Override
    public void onDestroy() {
        mRunning = false;
        RUNNING = false;
        if (mDisplayListener != null) {
            try {
                DisplayManager dm = (DisplayManager) getSystemService(Context.DISPLAY_SERVICE);
                dm.unregisterDisplayListener(mDisplayListener);
            } catch (Throwable ignored) {
            }
            mDisplayListener = null;
        }
        if (mMtWorker != null) {
            mMtWorker.interrupt();
            mMtWorker = null;
        }
        if (mMt != null) {
            try {
                mMt.close();
            } catch (Throwable ignored) {
            }
            mMt = null;
        }
        try {
            if (mWorker != null) {
                mWorker.join(800);
            }
        } catch (Exception ignored) {
        }
        if (mStream != null) {
            try {
                mStream.release();
            } catch (Exception ignored) {
            }
            mStream = null;
        }
        if (mAsr != null) {
            try {
                mAsr.release();
            } catch (Exception ignored) {
            }
            mAsr = null;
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
        super.onDestroy();
    }

    private int dp(int v) {
        return Math.round(getResources().getDisplayMetrics().density * v);
    }
}
