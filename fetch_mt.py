import os, sys, threading, urllib.request, time

BASE = "https://hf-mirror.com/Xenova/opus-mt-en-zh/resolve/main/"
OUT = r"C:\Users\13704\WorkBuddy\2026-11-08-15-48-15\android-app\deps\mt"
FILES = [
    ("onnx/encoder_model_quantized.onnx", "encoder.onnx"),
    ("onnx/decoder_model_quantized.onnx", "decoder.onnx"),
    ("source.spm", "source.spm"),
    ("target.spm", "target.spm"),
    ("config.json", "config.json"),
    ("tokenizer_config.json", "tokenizer_config.json"),
    ("generation_config.json", "generation_config.json"),
    ("vocab.json", "vocab.json"),
]

os.makedirs(OUT, exist_ok=True)


def size_of(url):
    req = urllib.request.Request(url, headers={"Range": "bytes=0-0", "User-Agent": "Mozilla/5.0"})
    with urllib.request.urlopen(req, timeout=60) as r:
        cr = r.headers.get("Content-Range", "")
    if "/" in cr:
        return int(cr.split("/")[-1])
    return None


def fetch_range(url, a, b, path):
    for attempt in range(4):
        try:
            req = urllib.request.Request(
                url, headers={"Range": f"bytes={a}-{b}", "User-Agent": "Mozilla/5.0"})
            with urllib.request.urlopen(req, timeout=120) as r, open(path, "wb") as f:
                while True:
                    chunk = r.read(1 << 16)
                    if not chunk:
                        break
                    f.write(chunk)
            if os.path.getsize(path) == b - a + 1:
                return
        except Exception as e:
            print("   重试", attempt + 1, e, flush=True)
            time.sleep(1.5)
    raise SystemExit(f"下载失败: {url} {a}-{b}")


def download(remote, local, parts=8):
    url = BASE + remote
    dst = os.path.join(OUT, local)
    total = size_of(url) if local.endswith(".onnx") else None
    if total is None:
        # 小文件直接整体下
        for attempt in range(4):
            try:
                req = urllib.request.Request(url, headers={"User-Agent": "Mozilla/5.0"})
                with urllib.request.urlopen(req, timeout=120) as r, open(dst, "wb") as f:
                    f.write(r.read())
                print(f"  {local}  {os.path.getsize(dst):,} 字节", flush=True)
                return
            except Exception as e:
                print("   重试", attempt + 1, e, flush=True)
                time.sleep(1.5)
        raise SystemExit("下载失败: " + remote)

    if os.path.exists(dst) and os.path.getsize(dst) == total:
        print(f"  {local} 已存在，跳过", flush=True)
        return

    step = total // parts + 1
    tmp = [dst + f".p{i}" for i in range(parts)]
    t0 = time.time()
    threads = []
    for i in range(parts):
        a = i * step
        b = min(total - 1, a + step - 1)
        if a > b:
            continue
        t = threading.Thread(target=fetch_range, args=(url, a, b, tmp[i]))
        t.start()
        threads.append(t)
    for t in threads:
        t.join()
    with open(dst, "wb") as out:
        for p in tmp:
            if os.path.exists(p):
                with open(p, "rb") as f:
                    out.write(f.read())
                os.remove(p)
    got = os.path.getsize(dst)
    dt = time.time() - t0
    print(f"  {local}  {got:,} 字节  {dt:.1f}s  {got/1024/max(dt,0.1):.0f} KB/s", flush=True)
    if got != total:
        raise SystemExit(f"{local} 大小不符 {got} != {total}")


for remote, local in FILES:
    print("下载", remote, flush=True)
    download(remote, local)

print("全部完成")
for remote, local in FILES:
    p = os.path.join(OUT, local)
    print(f"  {local:28s} {os.path.getsize(p):>12,}")
