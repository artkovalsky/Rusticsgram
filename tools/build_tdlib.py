"""Build upstream libtdjson twice on Linux, using the Android NDK and verified sources."""
import argparse
import hashlib
import os
from pathlib import Path
import re
import struct
import subprocess
import tempfile

from engine import SOURCE_HASHES
from verify_apks import validate_elf

NDK = "29.0.14206865"
TD = "d18edaa2992e9caf2968d44b5fb8bec52ebd1e66"
VERSION = "1.8.71"
OPENSSL = "3.5.10"
ARCHES = {"arm64-v8a": "android-arm64", "armeabi-v7a": "android-arm", "x86": "android-x86"}
SOURCES = {
    "td": (f"https://codeload.github.com/tdlib/td/tar.gz/{TD}",
           "8b3e5b7f2c81dd2f9db7d57fa4b0ce33f7d5f91311cb3bdaab72875c1c802781"),
    "openssl": (f"https://github.com/openssl/openssl/releases/download/openssl-{OPENSSL}/"
                f"openssl-{OPENSSL}.tar.gz",
                "809c73022dfbda5dc7c6c6908cb838d59cbbace61c02f4e6b5cbf0b3c456ca03"),
}


def checksum(file):
    with file.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def sources(directory):
    directory.mkdir(parents=True, exist_ok=True)
    archives = {}
    for name, (url, expected) in SOURCES.items():
        dest = directory / (expected + ".tar.gz")
        if not dest.exists():
            with tempfile.TemporaryDirectory(dir=directory) as tmp:
                pending = Path(tmp) / name
                subprocess.run(["curl", "--fail", "--location", "--proto", "=https",
                                "--retry", "3", "--max-time", "300", "--max-filesize", "80000000",
                                url, "--output", pending], check=True)
                if checksum(pending) != expected:
                    raise ValueError(f"{name} source archive checksum mismatch")
                pending.replace(dest)
        if checksum(dest) != expected:
            raise ValueError(f"Cached source checksum mismatch: {dest}")
        archives[name] = dest
    return archives


def verify(so, abi, tools):
    with so.open("rb") as stream:
        if abi == "arm64-v8a":
            validate_elf(stream, so.stat().st_size)
        else:
            header = stream.read(20)
            if header[:7] != b"\x7fELF\x01\x01\x01" or struct.unpack_from("<HH", header, 16) != (3, 3 if abi == "x86" else 40):
                raise ValueError("Expected the selected 32-bit shared library")
    dynamic = subprocess.check_output([tools / "llvm-readelf", "-d", so], text=True)
    dependencies = set(re.findall(r"NEEDED.*?\[(.*?)\]", dynamic))
    allowed = {"libc.so", "libm.so", "libz.so", "liblog.so", "libdl.so", "libandroid.so"}
    if "libc.so" not in dependencies or dependencies - allowed or "TEXTREL" in dynamic:
        raise ValueError(f"Unexpected Android dynamic section: {dynamic}")
    if not re.search(r"SONAME.*?\[libtdjson\.so\]", dynamic):
        raise ValueError("Unexpected SONAME")
    symbols = subprocess.check_output([tools / "llvm-nm", "-D", "--defined-only", so], text=True)
    for symbol in ("td_create_client_id", "td_execute", "td_receive", "td_send"):
        if not re.search(rf" T {symbol}(?:@@?\S+)?$", symbols, re.M):
            raise ValueError(f"Missing TDLib function: {symbol}")
    if TD.encode() not in so.read_bytes():
        raise ValueError("Library lacks the pinned source revision")
    print(f"{abi} {so.stat().st_size} bytes, dependencies: {sorted(dependencies)}", flush=True)
    return checksum(so)


def build(root, archives, ndk, abi, jobs):
    tools = ndk / "toolchains/llvm/prebuilt/linux-x86_64/bin"
    env = dict(os.environ, ANDROID_NDK_ROOT=str(ndk), ANDROID_NDK_HOME=str(ndk),
               PATH=str(tools) + os.pathsep + os.environ["PATH"],
               SOURCE_DATE_EPOCH="1796083200", LC_ALL="C", TZ="UTC")
    for key in ("CC", "CXX", "AR", "CFLAGS", "CPPFLAGS", "CXXFLAGS", "LDFLAGS", "MAKEFLAGS"):
        env.pop(key, None)

    def run(*cmd, cwd=root):
        subprocess.run(cmd, check=True, env=env, cwd=cwd)

    for name, archive in archives.items():
        (root / name).mkdir()
        run("tar", "-xzf", archive, "--strip-components=1", "--no-same-owner", "-C", root / name)
    td = root / "td"
    if f"project(TDLib VERSION {VERSION} " not in (td / "CMakeLists.txt").read_text():
        raise ValueError("Unexpected TDLib source version")
    if checksum(td / "td/generate/scheme/td_api.tl") != (
            "8b85d802172c82bcfce5c15630de0cd757aacd03f1b1f2f7aaca28f79589b4bc"):
        raise ValueError("Unexpected TDLib API schema")
    ssl = root / "openssl"
    prefix = root / "install"
    run("./Configure", ARCHES[abi], "-D__ANDROID_API__=23", "-fPIC", "-Oz",
        "-ffunction-sections", "-fdata-sections", "no-shared", "no-tests", "no-apps",
        "no-module", "--libdir=lib", "--prefix=/usr/local", cwd=ssl)
    run("make", "-s", f"-j{jobs}", "build_libs", cwd=ssl)
    run("make", "-s", f"DESTDIR={prefix}", "install_dev", cwd=ssl)
    openssl = prefix / "usr/local"
    common = ["cmake", "-S", td / "example/android", "-G", "Ninja", "-DTD_ANDROID_JSON=ON",
              f"-DTD_GIT_COMMIT_HASH={TD}", "-DCMAKE_BUILD_TYPE=Release"]
    run(*common, "-B", "native", "-DTD_GENERATE_SOURCE_FILES=ON")
    run("cmake", "--build", "native", "-j", str(jobs))
    flags = f"-Oz -DNDEBUG -ffile-prefix-map={root}=/build"
    run(*common, "-B", "target", f"-DCMAKE_TOOLCHAIN_FILE={ndk}/build/cmake/android.toolchain.cmake",
        f"-DANDROID_ABI={abi}", "-DANDROID_PLATFORM=android-23", "-DANDROID_STL=c++_static",
        "-DTD_ENABLE_PCH=ON", f"-DOPENSSL_ROOT_DIR={openssl}",
        f"-DOPENSSL_INCLUDE_DIR={openssl}/include", f"-DOPENSSL_CRYPTO_LIBRARY={openssl}/lib/libcrypto.a",
        f"-DOPENSSL_SSL_LIBRARY={openssl}/lib/libssl.a",
        f"-DCMAKE_CXX_FLAGS_RELEASE={flags}", f"-DCMAKE_C_FLAGS_RELEASE={flags}",
        "-DCMAKE_SHARED_LINKER_FLAGS=-Wl,-z,max-page-size=16384,--gc-sections,--build-id=sha1")
    run("cmake", "--build", "target", "--target", "tdjson", "-j", str(jobs))
    so = root / "libtdjson.so"
    run(tools / "llvm-strip", "--strip-unneeded", "target/td/libtdjson.so", "-o", so)
    return so, verify(so, abi, tools)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--ndk", required=True, type=Path)
    parser.add_argument("--abi", choices=ARCHES, required=True)
    parser.add_argument("--jobs", type=int, default=2)
    parser.add_argument("--out", type=Path, default=Path("build/tdlib"))
    options = parser.parse_args()
    ndk = options.ndk.resolve(strict=True)
    if not re.search(rf"^Pkg.Revision\s*=\s*{re.escape(NDK)}\s*$",
                     (ndk / "source.properties").read_text(), re.M):
        parser.error(f"Install Android NDK {NDK}")
    if not 1 <= options.jobs <= 16:
        parser.error("--jobs must be between 1 and 16")
    out = options.out.resolve()
    archives = sources(out / "sources")
    dest = out / options.abi
    dest.mkdir(parents=True, exist_ok=True)
    first = None
    for attempt in (1, 2):
        with tempfile.TemporaryDirectory(dir=out, prefix=f"pass{attempt}-") as tmp:
            so, actual = build(Path(tmp), archives, ndk, options.abi, options.jobs)
            print(f"TDLib {VERSION} {TD} OpenSSL {OPENSSL} {options.abi} pass {attempt} SHA256 {actual}",
                  flush=True)
            if attempt == 1:
                first = actual
            elif first != actual:
                raise ValueError("Independent builds differ")
            elif actual != SOURCE_HASHES[options.abi]:
                raise ValueError("Builds agree but differ from the independently pinned library")
            else:
                so.replace(dest / so.name)


if __name__ == "__main__":
    main()
