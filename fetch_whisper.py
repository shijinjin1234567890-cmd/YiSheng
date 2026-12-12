from pathlib import Path
import hashlib
import shutil
import tarfile
import tempfile
import urllib.request

ROOT = Path(__file__).resolve().parent
DEST = ROOT / "assets" / "whisper"
URL = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-whisper-base.tar.bz2"
FILES = {
    "base-decoder.int8.onnx": "9759d217388a01b3a4c7c15533201067b48ae819c4daafc8624e64b9409dc02d",
    "base-encoder.int8.onnx": "0b8fb1304b6109976038efff5ace81720e00386f3ff6b54ee8c75291ca0a1e11",
    "base-tokens.txt": "b34b360dbb493e781e479794586d661700670d65564001f23024971d1f2fa126",
}


def matches(path, digest):
    if not path.is_file():
        return False
    h = hashlib.sha256()
    with path.open("rb") as stream:
        for block in iter(lambda: stream.read(1024 * 1024), b""):
            h.update(block)
    return h.hexdigest() == digest


def main():
    DEST.mkdir(parents=True, exist_ok=True)
    if all(matches(DEST / name, digest) for name, digest in FILES.items()):
        return
    with tempfile.TemporaryDirectory(dir=DEST) as tmp:
        tmp = Path(tmp)
        archive = tmp / "model.tar.bz2"
        urllib.request.urlretrieve(URL, archive)
        with tarfile.open(archive, "r|bz2") as tar:
            for member in tar:
                name = Path(member.name).name
                if member.name == "sherpa-onnx-whisper-base/" + name and name in FILES and member.isfile():
                    with tar.extractfile(member) as src, (tmp / name).open("wb") as out:
                        shutil.copyfileobj(src, out)
        for name, digest in FILES.items():
            if not matches(tmp / name, digest):
                raise ValueError("Invalid model file: " + name)
        for name in FILES:
            (tmp / name).replace(DEST / name)


if __name__ == "__main__":
    main()