#!/usr/bin/env bash
set -euo pipefail

# Cross-compiles QEMU's required runtime dependencies for Android arm64-v8a
# using Android NDK r27c (API 28+, 16KB ELF alignment for Android 15+).

NDK_HOME="${ANDROID_NDK_HOME:-${ANDROID_NDK_ROOT:-}}"
if [[ -z "$NDK_HOME" || ! -d "$NDK_HOME" ]]; then
  echo "ERROR: Set ANDROID_NDK_HOME to Android NDK r27c path." >&2
  exit 1
fi

API="${ANDROID_API:-28}"
ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
SRC_DIR="$ROOT_DIR/src"
BUILD_DIR="$ROOT_DIR/build"
PREFIX="$ROOT_DIR/out/arm64-v8a"
TOOLCHAIN="$NDK_HOME/toolchains/llvm/prebuilt/linux-x86_64"
TARGET="aarch64-linux-android"

export PATH="$TOOLCHAIN/bin:$PATH"
export CC="$TOOLCHAIN/bin/${TARGET}${API}-clang"
export CXX="$TOOLCHAIN/bin/${TARGET}${API}-clang++"
export AR="$TOOLCHAIN/bin/llvm-ar"
export RANLIB="$TOOLCHAIN/bin/llvm-ranlib"
export STRIP="$TOOLCHAIN/bin/llvm-strip"
export NM="$TOOLCHAIN/bin/llvm-nm"
export PKG_CONFIG_LIBDIR="$PREFIX/lib/pkgconfig"
export PKG_CONFIG_PATH="$PREFIX/lib/pkgconfig"
export CFLAGS="-O2 -fPIC -D__ANDROID_API__=${API}"
export CXXFLAGS="$CFLAGS"
export LDFLAGS="-Wl,-z,max-page-size=16384 -L$PREFIX/lib"

mkdir -p "$SRC_DIR" "$BUILD_DIR" "$PREFIX/lib/pkgconfig"

cat > "$BUILD_DIR/android-arm64-cross.ini" <<EOF
[binaries]
c = '$CC'
cpp = '$CXX'
ar = '$AR'
strip = '$STRIP'
pkg-config = 'pkg-config'

[properties]
pkg_config_libdir = '$PREFIX/lib/pkgconfig'
sys_root = '$TOOLCHAIN/sysroot'

[host_machine]
system = 'android'
cpu_family = 'aarch64'
cpu = 'aarch64'
endian = 'little'

[built-in options]
c_args = ['-O2', '-fPIC', '-I$PREFIX/include']
c_link_args = ['-Wl,-z,max-page-size=16384', '-L$PREFIX/lib']
cpp_args = ['-O2', '-fPIC', '-I$PREFIX/include']
cpp_link_args = ['-Wl,-z,max-page-size=16384', '-L$PREFIX/lib']
EOF

fetch_tar() {
  local name="$1"; shift
  if [[ -d "$SRC_DIR/$name" ]]; then
    return 0
  fi
  local archive="$BUILD_DIR/${name}.archive"
  local ok=0
  for url in "$@"; do
    echo ">>> Fetching $name from $url ..."
    if curl -fSL --retry 3 --retry-delay 2 "$url" -o "$archive"; then
      ok=1
      break
    else
      echo "WARN: Failed downloading $name from $url" >&2
    fi
  done
  if [[ "$ok" -ne 1 ]]; then
    echo "ERROR: Could not download $name from any configured mirror." >&2
    exit 1
  fi
  mkdir -p "$SRC_DIR/$name"
  tar -xf "$archive" -C "$SRC_DIR/$name" --strip-components=1
}

# 1. zlib (permanent GitHub release + fossils mirror)
ZLIB_VER="1.3.1"
fetch_tar "zlib" \
  "https://github.com/madler/zlib/releases/download/v${ZLIB_VER}/zlib-${ZLIB_VER}.tar.gz" \
  "https://zlib.net/fossils/zlib-${ZLIB_VER}.tar.gz"
pushd "$SRC_DIR/zlib" >/dev/null
CHOST="$TARGET" ./configure --prefix="$PREFIX" --static
make -j"$(nproc)"
make install
popd >/dev/null

# 2. libffi
FFI_VER="3.4.6"
fetch_tar "libffi" \
  "https://github.com/libffi/libffi/releases/download/v${FFI_VER}/libffi-${FFI_VER}.tar.gz"
mkdir -p "$BUILD_DIR/libffi"
pushd "$BUILD_DIR/libffi" >/dev/null
"$SRC_DIR/libffi/configure" --host="$TARGET" --prefix="$PREFIX" --disable-shared --enable-static --disable-docs
make -j"$(nproc)"
make install
popd >/dev/null

# 3. pcre2
PCRE2_VER="10.44"
fetch_tar "pcre2" \
  "https://github.com/PCRE2Project/pcre2/releases/download/pcre2-${PCRE2_VER}/pcre2-${PCRE2_VER}.tar.gz"
mkdir -p "$BUILD_DIR/pcre2"
pushd "$BUILD_DIR/pcre2" >/dev/null
"$SRC_DIR/pcre2/configure" --host="$TARGET" --prefix="$PREFIX" --disable-shared --enable-static --enable-pcre2-8
make -j"$(nproc)"
make install
popd >/dev/null

# Clear autotools env flags so Meson exclusively uses android-arm64-cross.ini
unset CFLAGS CXXFLAGS LDFLAGS

# 4. GLib 2.80 (static + proxy-libintl fallback + Bionic iconv on API 28+)
GLIB_VER="2.80.5"
fetch_tar "glib" \
  "https://download.gnome.org/sources/glib/2.80/glib-${GLIB_VER}.tar.xz" \
  "https://github.com/GNOME/glib/archive/refs/tags/${GLIB_VER}.tar.gz"
rm -rf "$BUILD_DIR/glib"
meson setup "$BUILD_DIR/glib" "$SRC_DIR/glib" \
  --cross-file "$BUILD_DIR/android-arm64-cross.ini" \
  --prefix="$PREFIX" \
  --default-library=static \
  --wrap-mode=default \
  -Dtests=false -Dselinux=disabled -Dlibmount=disabled -Dxattr=false \
  -Dman-pages=disabled -Dnls=disabled -Dintrospection=disabled \
  -Dlibelf=disabled -Dsysprof=disabled -Dglib_debug=disabled
ninja -C "$BUILD_DIR/glib" install

# 5. Pixman
PIXMAN_VER="0.43.4"
fetch_tar "pixman" \
  "https://www.cairographics.org/releases/pixman-${PIXMAN_VER}.tar.gz" \
  "https://gitlab.freedesktop.org/pixman/pixman/-/archive/pixman-${PIXMAN_VER}/pixman-pixman-${PIXMAN_VER}.tar.gz"
rm -rf "$BUILD_DIR/pixman"
meson setup "$BUILD_DIR/pixman" "$SRC_DIR/pixman" \
  --cross-file "$BUILD_DIR/android-arm64-cross.ini" \
  --prefix="$PREFIX" \
  --default-library=static \
  -Dtests=disabled -Dlibpng=disabled -Dgtk=disabled
ninja -C "$BUILD_DIR/pixman" install

# 6. libslirp (user-mode NAT networking without root)
SLIRP_VER="4.8.0"
fetch_tar "libslirp" \
  "https://gitlab.freedesktop.org/slirp/libslirp/-/archive/v${SLIRP_VER}/libslirp-v${SLIRP_VER}.tar.gz"
rm -rf "$BUILD_DIR/libslirp"
meson setup "$BUILD_DIR/libslirp" "$SRC_DIR/libslirp" \
  --cross-file "$BUILD_DIR/android-arm64-cross.ini" \
  --prefix="$PREFIX" \
  --default-library=static
ninja -C "$BUILD_DIR/libslirp" install

echo ">>> All Android arm64-v8a QEMU dependencies built into: $PREFIX"
