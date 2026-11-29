# BGM 大场景实测：复刻 App 音量门控 + 真实 Vosk 大模型识别
# 对比 1.93（门槛 2.2x 底噪）vs 1.94（门槛 1.6x 底噪）
import wave, numpy as np, json, sys, time
from vosk import Model, KaldiRecognizer

SR = 16000

def read_wav(path):
    w = wave.open(path, 'rb')
    sr, n = w.getframerate(), w.getnframes()
    data = np.frombuffer(w.readframes(n), dtype=np.int16).astype(np.float64)
    w.close()
    if sr != SR:  # 线性重采样到 16k
        data = np.interp(np.arange(0, len(data), sr / SR), np.arange(len(data)), data)
    return data

def make_bgm(seconds):
    """合成带鼓点+和弦+贝斯的 BGM（120BPM），能量稳定、有节奏，模拟视频背景音乐"""
    t = np.arange(int(seconds * SR)) / SR
    bgm = np.zeros_like(t)
    chords = [(220.0, 261.63, 329.63), (174.61, 220.0, 261.63),
              (261.63, 329.63, 392.0), (196.0, 246.94, 293.66)]  # Am F C G
    bar = 2.0  # 每 2 秒换和弦
    for start in np.arange(0, seconds, bar):
        ch = chords[int(start / bar) % 4]
        mask = (t >= start) & (t < start + bar)
        tt = t[mask] - start
        env = np.minimum(tt * 8, 1) * np.minimum((bar - tt) * 8, 1)  # 防撞音头
        for f in ch:
            bgm[mask] += (np.sin(2 * np.pi * f * tt) + 0.3 * np.sin(2 * np.pi * 2 * f * tt)) * env * 0.12
        bgm[mask] += np.sin(2 * np.pi * ch[0] / 2 * tt) * env * 0.25  # 贝斯
    for beat in np.arange(0, seconds, 0.5):  # 鼓点
        i = int(beat * SR)
        n = min(int(0.12 * SR), len(t) - i)
        if n <= 0: continue
        tt = np.arange(n) / SR
        bgm[i:i+n] += np.sin(2 * np.pi * 55 * tt) * np.exp(-tt * 30) * 0.9  # kick
        j = int((beat + 0.25) * SR)
        m = min(int(0.03 * SR), len(t) - j)
        if m > 0:
            rng = np.random.default_rng(int(beat * 100))
            bgm[j:j+m] += rng.standard_normal(m) * np.exp(-np.arange(m) / SR * 200) * 0.15  # hat
    return bgm

def run_gate(pcm, K):
    """完全复刻 App 的音量门控（100ms 一帧）：快降慢升底噪 + 激活才喂音频 + 1.6s 待机"""
    noiseFloor, quietMs, active = 120.0, 0, False
    fed, voiced_cnt = [], 0
    CHUNK = 1600
    for off in range(0, len(pcm) - CHUNK + 1, CHUNK):
        chunk = pcm[off:off+CHUNK]
        rms = float(np.sqrt(np.mean(chunk ** 2)))
        if rms < noiseFloor:
            noiseFloor += (rms - noiseFloor) * 0.30
        elif rms < noiseFloor * 1.35:
            noiseFloor += (rms - noiseFloor) * 0.015
        noiseFloor = min(max(noiseFloor, 25), 2200)
        gate = max(80, noiseFloor * K)
        if rms > gate:
            quietMs = 0
            active = True
            voiced_cnt += 1
        else:
            quietMs += 100
        if not active:
            continue
        if quietMs >= 1600:
            active = False
            continue
        fed.append(chunk.astype(np.int16))
    return fed, voiced_cnt

def recognize(model, fed):
    rec = KaldiRecognizer(model, SR)
    rec.SetWords(True)
    texts = []
    for c in fed:
        if rec.AcceptWaveform(c.tobytes()):
            r = json.loads(rec.Result())
            if r.get('text'): texts.append(r['text'])
    r = json.loads(rec.FinalResult())
    if r.get('text'): texts.append(r['text'])
    return ' '.join(texts)

print('准备素材…', flush=True)
voice = read_wav('voice_raw.wav')
voice = voice / max(1.0, np.max(np.abs(voice))) * 12000  # 人声峰值归一
INTRO = 8.0  # 关键：BGM 先单独响 8 秒（视频前奏/BGM 主导段），底噪被充分抬高后人声才进来
voice = np.concatenate([np.zeros(int(INTRO * SR)), voice])
vrms = float(np.sqrt(np.mean(voice ** 2)))

print('加载 128MB 大模型（与 App 1.92 起相同）…', flush=True)
t0 = time.time()
model = Model('../assets/model-en')
print(f'模型加载 {time.time()-t0:.1f}s', flush=True)

for ratio in [1.3, 1.1]:
    bgm = make_bgm(len(voice) / SR)
    gain = vrms / ratio / float(np.sqrt(np.mean(bgm ** 2)))
    mix = np.clip(voice + bgm * gain, -32000, 32000)
    print(f'\n########## 场景：人声 = BGM 的 {ratio} 倍（前奏 8 秒纯 BGM 抬底噪）##########', flush=True)
    for K, label in [(2.2, '1.93 旧门控'), (1.6, '1.94 新门控')]:
        fed, voiced_cnt = run_gate(mix, K)
        fed_sec = len(fed) * 0.1
        print(f'\n=== {label}（门槛 {K}x 底噪）===', flush=True)
        print(f'激活帧 {voiced_cnt}  喂入识别器 {fed_sec:.1f}s / 总 {len(voice)/SR:.1f}s', flush=True)
        if fed:
            text = recognize(model, fed)
            print(f'识别词数 {len(text.split())}', flush=True)
            print('识别文本:', text if text else '(空)', flush=True)
        else:
            print('识别器全程未收到任何音频 → 识别不到', flush=True)
