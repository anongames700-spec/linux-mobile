#!/usr/bin/env bash
set -euo pipefail

# Cross-compiles real qemu-system-aarch64 and qemu-img for Android arm64-v8a
# and packages them inside app/src/main/jniLibs/arm64-v8a/ so Android 10–15
# permits execve() without root (W^X compliant).

QEMU_VER="${QEMU_VER:-9.1.2}"
API="${ANDROID_API:-28}"
NDK_HOME="${ANDROID_NDK_HOME:-${ANDROID_NDK_ROOT:-}}"
if [[ -z "$NDK_HOME" || ! -d "$NDK_HOME" ]]; then
  echo "ERROR: Set ANDROID_NDK_HOME to Android NDK r27c path." >&2
  exit 1
fi

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_DIR="$(cd "$ROOT_DIR/.." && pwd)"
SRC_DIR="$ROOT_DIR/src/qemu"
BUILD_DIR="$ROOT_DIR/build/qemu"
PREFIX="$ROOT_DIR/out/arm64-v8a"
JNILIBS_DIR="$REPO_DIR/app/src/main/jniLibs/arm64-v8a"
FW_DIR="$REPO_DIR/app/src/main/assets/firmware"

TOOLCHAIN="$NDK_HOME/toolchains/llvm/prebuilt/linux-x86_64"
TARGET="aarch64-linux-android"
export PATH="$TOOLCHAIN/bin:$PATH"
export PKG_CONFIG_LIBDIR="$PREFIX/lib/pkgconfig"
export PKG_CONFIG_PATH="$PREFIX/lib/pkgconfig"
export AR="$TOOLCHAIN/bin/llvm-ar"
export RANLIB="$TOOLCHAIN/bin/llvm-ranlib"
export NM="$TOOLCHAIN/bin/llvm-nm"
export STRIP="$TOOLCHAIN/bin/llvm-strip"
export OBJCOPY="$TOOLCHAIN/bin/llvm-objcopy"

if [[ ! -f "$PREFIX/lib/libslirp.a" ]]; then
  echo ">>> Dependencies missing; running build-deps-android.sh first..."
  bash "$ROOT_DIR/build-deps-android.sh"
fi

if [[ ! -d "$SRC_DIR" ]]; then
  mkdir -p "$ROOT_DIR/src" "$ROOT_DIR/build"
  echo ">>> Fetching QEMU ${QEMU_VER}..."
  curl -fsSL --retry 3 --retry-delay 2 "https://download.qemu.org/qemu-${QEMU_VER}.tar.xz" -o "$ROOT_DIR/build/qemu.tar.xz"
  mkdir -p "$SRC_DIR"
  tar -xf "$ROOT_DIR/build/qemu.tar.xz" -C "$SRC_DIR" --strip-components=1
fi

# Android Bionic libc omits POSIX shm_open()/shm_unlink(); stub memory-backend-shm cleanly
# so the remaining QEMU system emulator compiles without pulling glibc/librt.
python3 - "$SRC_DIR/backends/hostmem-shm.c" <<'PY'
import pathlib, sys
p = pathlib.Path(sys.argv[1])
if p.exists():
    txt = p.read_text()
    if "LINUX_MOBILE_ANDROID_SHM_PATCH" not in txt:
        patch = """/* LINUX_MOBILE_ANDROID_SHM_PATCH */
#ifdef __ANDROID__
#include <errno.h>
#ifndef shm_open
static inline int lm_shm_open(const char *name, int oflag, mode_t mode) { (void)name; (void)oflag; (void)mode; errno = ENOSYS; return -1; }
#define shm_open lm_shm_open
#endif
#ifndef shm_unlink
static inline int lm_shm_unlink(const char *name) { (void)name; errno = ENOSYS; return -1; }
#define shm_unlink lm_shm_unlink
#endif
#endif
"""
        txt = txt.replace('#include "qemu/osdep.h"', '#include "qemu/osdep.h"\n' + patch, 1)
        p.write_text(txt)
        print(">>> Patched backends/hostmem-shm.c for Android Bionic")
PY

mkdir -p "$BUILD_DIR" "$JNILIBS_DIR" "$FW_DIR"

# Create cross-compile wrapper pkg-config with static support
cat > "$BUILD_DIR/pkg-config-android" <<EOF
#!/usr/bin/env bash
export PKG_CONFIG_LIBDIR="$PREFIX/lib/pkgconfig"
export PKG_CONFIG_PATH="$PREFIX/lib/pkgconfig"
exec pkg-config --static "\$@"
EOF
chmod +x "$BUILD_DIR/pkg-config-android"
export PKG_CONFIG="$BUILD_DIR/pkg-config-android"

HELP_OUT="$("$SRC_DIR/configure" --help)"
OPTIONAL_FLAGS=()
for flag in \
  --disable-kvm \
  --disable-virtfs \
  --disable-attr \
  --disable-cap-ng \
  --disable-gtk \
  --disable-sdl \
  --disable-spice \
  --disable-curses \
  --disable-vnc-sasl \
  --disable-vnc-jpeg \
  --disable-gnutls \
  --disable-gcrypt \
  --disable-nettle \
  --disable-curl \
  --disable-libssh \
  --disable-libusb \
  --disable-seccomp \
  --disable-selinux \
  --disable-zstd \
  --disable-lzo \
  --disable-snappy \
  --disable-bzip2 \
  --disable-linux-io-uring \
  --disable-libaio \
  --disable-opengl \
  --disable-virglrenderer \
  --disable-docs \
  --disable-werror \
  --disable-qom-cast-debug \
  --disable-vhost-user \
  --disable-vhost-kernel \
  --disable-vhost-net \
  --disable-vhost-crypto \
  --disable-vhost-vdpa \
  --disable-vhost-user-blk-server \
  --disable-libvduse \
  --disable-vduse-blk-export \
  --disable-user \
  --disable-linux-user \
  --disable-bsd-user; do
  opt="${flag#--disable-}"
  if grep -qE -- "^[[:space:]]*(--disable-${opt}|${opt})([[:space:]=]|$)" <<< "$HELP_OUT"; then
    OPTIONAL_FLAGS+=("$flag")
  fi
done
echo ">>> Enabled optional disable flags: ${OPTIONAL_FLAGS[*]}"

# Symlink LLVM/NDK tools under aarch64-linux-android-* so QEMU's configure
# switches Meson into cross-build mode (avoids native sanity test Exec format error).
CROSS_BIN="$BUILD_DIR/cross-bin"
mkdir -p "$CROSS_BIN"
ln -sf "${TOOLCHAIN}/bin/${TARGET}${API}-clang"   "$CROSS_BIN/${TARGET}-gcc"
ln -sf "${TOOLCHAIN}/bin/${TARGET}${API}-clang"   "$CROSS_BIN/${TARGET}-cc"
ln -sf "${TOOLCHAIN}/bin/${TARGET}${API}-clang++" "$CROSS_BIN/${TARGET}-g++"
ln -sf "${TOOLCHAIN}/bin/${TARGET}${API}-clang++" "$CROSS_BIN/${TARGET}-c++"
ln -sf "${TOOLCHAIN}/bin/llvm-ar"                 "$CROSS_BIN/${TARGET}-ar"
ln -sf "${TOOLCHAIN}/bin/llvm-ranlib"             "$CROSS_BIN/${TARGET}-ranlib"
ln -sf "${TOOLCHAIN}/bin/llvm-nm"                 "$CROSS_BIN/${TARGET}-nm"
ln -sf "${TOOLCHAIN}/bin/llvm-strip"              "$CROSS_BIN/${TARGET}-strip"
ln -sf "${TOOLCHAIN}/bin/llvm-objcopy"            "$CROSS_BIN/${TARGET}-objcopy"
ln -sf "${TOOLCHAIN}/bin/llvm-objdump"            "$CROSS_BIN/${TARGET}-objdump"
ln -sf "$BUILD_DIR/pkg-config-android"            "$CROSS_BIN/${TARGET}-pkg-config"
export PATH="$CROSS_BIN:$PATH"

echo ">>> Configuring QEMU ${QEMU_VER} for aarch64-linux-android${API} (cross build)..."
pushd "$BUILD_DIR" >/dev/null
"$SRC_DIR/configure" \
  --cross-prefix="${TARGET}-" \
  --cc="${TOOLCHAIN}/bin/${TARGET}${API}-clang" \
  --cxx="${TOOLCHAIN}/bin/${TARGET}${API}-clang++" \
  --host-cc="$(command -v gcc)" \
  --cpu=aarch64 \
  --target-list=aarch64-softmmu \
  --prefix="$PREFIX" \
  --enable-tcg \
  --enable-slirp \
  --enable-vnc \
  --enable-tools \
  --audio-drv-list= \
  "${OPTIONAL_FLAGS[@]}" \
  --extra-cflags="-O2 -fPIE -I${PREFIX}/include" \
  --extra-ldflags="-pie -Wl,-z,max-page-size=16384 -L${PREFIX}/lib -llog -landroid"

echo ">>> Building qemu-system-aarch64 and qemu-img..."
ninja -j"$(nproc)" qemu-system-aarch64 qemu-img
popd >/dev/null

# Package binaries as lib*.so so Android extracts them into nativeLibraryDir with +x context
cp -f "$BUILD_DIR/qemu-system-aarch64" "$JNILIBS_DIR/libqemu_system_aarch64.so"
cp -f "$BUILD_DIR/qemu-img" "$JNILIBS_DIR/libqemu_img.so"
"${TOOLCHAIN}/bin/llvm-strip" "$JNILIBS_DIR/libqemu_system_aarch64.so" "$JNILIBS_DIR/libqemu_img.so" || true

# Copy UEFI ARM64 firmware (EDK2 AAVMF) from QEMU pc-bios if present
if [[ -f "$SRC_DIR/pc-bios/edk2-aarch64-code.fd.bz2" ]]; then
  bunzip2 -c "$SRC_DIR/pc-bios/edk2-aarch64-code.fd.bz2" > "$FW_DIR/QEMU_EFI.fd"
fi

echo ">>> Built and staged:"
ls -lh "$JNILIBS_DIR/libqemu_system_aarch64.so" "$JNILIBS_DIR/libqemu_img.so" "$FW_DIR/QEMU_EFI.fd" 2>/dev/null || true
