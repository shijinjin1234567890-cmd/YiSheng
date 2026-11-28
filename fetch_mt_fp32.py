import os, threading, urllib.request, time

BASE = "https://hf-mirror.com/Xenova/opus-mt-en-zh/resolve/main/"
OUT = r"C:\Users\13704\WorkBuddy\2026-11-08-15-48-15\android-app\deps\mt"
FILES = [
    ("onnx/encoder_model.onnx", "encoder_fp32.onnx"),
    ("onnx/decoder_model.onnx", "decoder_fp32.onnx"),
]
os.makedirs(OUT, exist_ok=True)


def size_of(url):
    req = urllib.request.Request(url, headers={"Range": "bytes=0-0", "User-Agent": "Mozilla/5.0"})
    with urllib.request.urlopen(req, timeout=60) as r:
        cr = r.headers.get("Content-Range", "")
    return int(cr.split("/")[-1]) if "/" in cr else None


def fetch_range(url, a, b, path):
    for attempt in range(5):
        try:
            req = urllib.request.Request(url, headers={"Range": f"bytes={a}-{b}", "User-Agent": "Mozilla/5.0"})
            with urllib.request.urlopen(req, timeout=120) as r, open(path, "wb") as f:
                while True:
                    c = r.read(1 << 16)
                    if not c:
                        break
                    f.write(c)
            if os.path.getsize(path) == b - a + 1:
                return
        except Exception as e:
            print("  重试", attempt + 1, e, flush=True)
            time.sleep(1.5)
    raise SystemExit("下载失败")


def download(remote, local, parts=12):
    url = BASE + remote
    dst = os.path.join(OUT, local)
    total = size_of(url)
    if os.path.exists(dst) and os.path.getsize(dst) == total:
        print(f"  {local} 已存在", flush=True)
        return
    step = total // parts + 1
    tmp = [f"{dst}.p{i}" for i in range(parts)]
    t0 = time.time()
    th = []
    for i in range(parts):
        a, b = i * step, min(total - 1, (i + 1) * step - 1)
        if a > b:
            continue
        t = threading.Thread(target=fetch_range, args=(url, a, b, tmp[i]))
        t.start(); th.append(t)
    for t in th:
        t.join()
    with open(dst, "wb") as out:
        for p in tmp:
            with open(p, "rb") as f:
                out.write(f.read())
            os.remove(p)
    print(f"  {local} {os.path.getsize(dst):,} 字节 {time.time()-t0:.0f}s", flush=True)


for r, l in FILES:
    print("下载", r, flush=True)
    download(r, l)
print("完成")
