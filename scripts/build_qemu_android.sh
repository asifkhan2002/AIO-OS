#!/usr/bin/env bash
# Cross-compiles QEMU (i386, x86_64, aarch64, qemu-img) and minimal dependencies
# for Android arm64-v8a (API 29+) and installs them into app/src/main/jniLibs/arm64-v8a/.
#
# Usage:
#   ANDROID_NDK_HOME=/path/to/android-ndk-r27c ./scripts/build_qemu_android.sh

set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
WORK_DIR="${ROOT_DIR}/.qemu-build"
SRC_DIR="${WORK_DIR}/src"
PREFIX="${WORK_DIR}/sysroot"
JNILIBS_DIR="${ROOT_DIR}/app/src/main/jniLibs/arm64-v8a"
BIOS_DIR="${ROOT_DIR}/app/src/main/assets/qemu-bios"

ANDROID_API="${ANDROID_API:-29}"
TARGET_TRIPLE="aarch64-linux-android"

if [[ -z "${ANDROID_NDK_HOME:-}" ]]; then
    echo "ERROR: ANDROID_NDK_HOME is not set." >&2
    exit 1
fi

HOST_TAG="linux-x86_64"
TOOLCHAIN="${ANDROID_NDK_HOME}/toolchains/llvm/prebuilt/${HOST_TAG}"
if [[ ! -d "${TOOLCHAIN}" ]]; then
    echo "ERROR: NDK toolchain not found at ${TOOLCHAIN}" >&2
    exit 1
fi

export CC="${TOOLCHAIN}/bin/${TARGET_TRIPLE}${ANDROID_API}-clang"
export CXX="${TOOLCHAIN}/bin/${TARGET_TRIPLE}${ANDROID_API}-clang++"
export AR="${TOOLCHAIN}/bin/llvm-ar"
export RANLIB="${TOOLCHAIN}/bin/llvm-ranlib"
export STRIP="${TOOLCHAIN}/bin/llvm-strip"
export NM="${TOOLCHAIN}/bin/llvm-nm"
export OBJCOPY="${TOOLCHAIN}/bin/llvm-objcopy"
export LD="${TOOLCHAIN}/bin/ld.lld"
export PKG_CONFIG="pkg-config"
export PKG_CONFIG_PATH="${PREFIX}/lib/pkgconfig:${PREFIX}/share/pkgconfig"
export PKG_CONFIG_LIBDIR="${PKG_CONFIG_PATH}"
export CFLAGS="-O2 -fPIC -I${PREFIX}/include -Wno-error=incompatible-pointer-types -Wno-error=int-conversion"
export CXXFLAGS="-O2 -fPIC -I${PREFIX}/include"
export LDFLAGS="-L${PREFIX}/lib -Wl,-z,max-page-size=16384"

NPROC="$(nproc 2>/dev/null || echo 4)"

ZLIB_VER="1.3.1"
LIBFFI_VER="3.4.6"
PCRE2_VER="10.44"
GLIB_VER="2.80.5"
PIXMAN_VER="0.43.4"
SLIRP_VER="4.8.0"
QEMU_VER="9.1.2"

mkdir -p "${SRC_DIR}" "${PREFIX}" "${JNILIBS_DIR}" "${BIOS_DIR}"

download() {
    local url="$1"
    local out="$2"
    if [[ ! -f "${out}" ]]; then
        echo "==> Downloading ${url}"
        curl -fL --retry 3 -o "${out}" "${url}"
    fi
}

CROSS_FILE="${WORK_DIR}/android-arm64.meson"
cat > "${CROSS_FILE}" <<EOF
[binaries]
c = '${CC}'
cpp = '${CXX}'
ar = '${AR}'
strip = '${STRIP}'
pkg-config = 'pkg-config'

[built-in options]
c_args = ['-O2', '-fPIC', '-I${PREFIX}/include', '-Wno-error=incompatible-pointer-types', '-Wno-error=int-conversion']
cpp_args = ['-O2', '-fPIC', '-I${PREFIX}/include']
c_link_args = ['-L${PREFIX}/lib', '-Wl,-z,max-page-size=16384']
cpp_link_args = ['-L${PREFIX}/lib', '-Wl,-z,max-page-size=16384']

[host_machine]
system = 'android'
cpu_family = 'aarch64'
cpu = 'armv8-a'
endian = 'little'
EOF

echo "==> [1/7] Building zlib ${ZLIB_VER}"
if [[ ! -f "${PREFIX}/lib/libz.a" ]]; then
    download "https://github.com/madler/zlib/releases/download/v${ZLIB_VER}/zlib-${ZLIB_VER}.tar.xz" "${SRC_DIR}/zlib.tar.xz"
    rm -rf "${SRC_DIR}/zlib-${ZLIB_VER}" && tar -xf "${SRC_DIR}/zlib.tar.xz" -C "${SRC_DIR}"
    pushd "${SRC_DIR}/zlib-${ZLIB_VER}" >/dev/null
    CHOST="${TARGET_TRIPLE}" ./configure --prefix="${PREFIX}" --static
    make -j"${NPROC}" && make install
    popd >/dev/null
fi

echo "==> [2/7] Building libffi ${LIBFFI_VER}"
if [[ ! -f "${PREFIX}/lib/libffi.a" ]]; then
    download "https://github.com/libffi/libffi/releases/download/v${LIBFFI_VER}/libffi-${LIBFFI_VER}.tar.gz" "${SRC_DIR}/libffi.tar.gz"
    rm -rf "${SRC_DIR}/libffi-${LIBFFI_VER}" && tar -xf "${SRC_DIR}/libffi.tar.gz" -C "${SRC_DIR}"
    pushd "${SRC_DIR}/libffi-${LIBFFI_VER}" >/dev/null
    ./configure --host="${TARGET_TRIPLE}" --prefix="${PREFIX}" --disable-shared --enable-static
    make -j"${NPROC}" && make install
    popd >/dev/null
fi

echo "==> [3/7] Building pcre2 ${PCRE2_VER}"
if [[ ! -f "${PREFIX}/lib/libpcre2-8.a" ]]; then
    download "https://github.com/PCRE2Project/pcre2/releases/download/pcre2-${PCRE2_VER}/pcre2-${PCRE2_VER}.tar.bz2" "${SRC_DIR}/pcre2.tar.bz2"
    rm -rf "${SRC_DIR}/pcre2-${PCRE2_VER}" && tar -xf "${SRC_DIR}/pcre2.tar.bz2" -C "${SRC_DIR}"
    pushd "${SRC_DIR}/pcre2-${PCRE2_VER}" >/dev/null
    ./configure --host="${TARGET_TRIPLE}" --prefix="${PREFIX}" --disable-shared --enable-static --enable-pcre2-8
    make -j"${NPROC}" && make install
    popd >/dev/null
fi

echo "==> [4/7] Building glib ${GLIB_VER}"
if [[ ! -f "${PREFIX}/lib/libglib-2.0.a" ]]; then
    GLIB_MAJ_MIN="${GLIB_VER%.*}"
    download "https://download.gnome.org/sources/glib/${GLIB_MAJ_MIN}/glib-${GLIB_VER}.tar.xz" "${SRC_DIR}/glib.tar.xz"
    rm -rf "${SRC_DIR}/glib-${GLIB_VER}" && tar -xf "${SRC_DIR}/glib.tar.xz" -C "${SRC_DIR}"
    rm -rf "${WORK_DIR}/build-glib"
    meson setup "${WORK_DIR}/build-glib" "${SRC_DIR}/glib-${GLIB_VER}" \
        --cross-file="${CROSS_FILE}" \
        --prefix="${PREFIX}" \
        --default-library=static \
        -Dtests=false -Dselinux=disabled -Dxattr=false -Dlibmount=disabled \
        -Dnls=disabled -Dintrospection=disabled -Dsysprof=disabled
    ninja -C "${WORK_DIR}/build-glib" install
fi

echo "==> [5/7] Building pixman ${PIXMAN_VER}"
if [[ ! -f "${PREFIX}/lib/libpixman-1.a" ]]; then
    download "https://www.cairographics.org/releases/pixman-${PIXMAN_VER}.tar.gz" "${SRC_DIR}/pixman.tar.gz"
    rm -rf "${SRC_DIR}/pixman-${PIXMAN_VER}" && tar -xf "${SRC_DIR}/pixman.tar.gz" -C "${SRC_DIR}"
    rm -rf "${WORK_DIR}/build-pixman"
    meson setup "${WORK_DIR}/build-pixman" "${SRC_DIR}/pixman-${PIXMAN_VER}" \
        --cross-file="${CROSS_FILE}" \
        --prefix="${PREFIX}" \
        --default-library=static \
        -Dtests=disabled -Dgtk=disabled -Darm-simd=disabled -Da64-neon=disabled
    ninja -C "${WORK_DIR}/build-pixman" install
fi

echo "==> [6/7] Building libslirp ${SLIRP_VER}"
if [[ ! -f "${PREFIX}/lib/libslirp.a" ]]; then
    download "https://gitlab.freedesktop.org/slirp/libslirp/-/archive/v${SLIRP_VER}/libslirp-v${SLIRP_VER}.tar.gz" "${SRC_DIR}/libslirp.tar.gz"
    rm -rf "${SRC_DIR}/libslirp-v${SLIRP_VER}" && tar -xf "${SRC_DIR}/libslirp.tar.gz" -C "${SRC_DIR}"
    rm -rf "${WORK_DIR}/build-slirp"
    meson setup "${WORK_DIR}/build-slirp" "${SRC_DIR}/libslirp-v${SLIRP_VER}" \
        --cross-file="${CROSS_FILE}" \
        --prefix="${PREFIX}" \
        --default-library=static
    ninja -C "${WORK_DIR}/build-slirp" install
fi

echo "==> [7/7] Building QEMU ${QEMU_VER}"
download "https://download.qemu.org/qemu-${QEMU_VER}.tar.xz" "${SRC_DIR}/qemu.tar.xz"
if [[ ! -d "${SRC_DIR}/qemu-${QEMU_VER}" ]]; then
    tar -xf "${SRC_DIR}/qemu.tar.xz" -C "${SRC_DIR}"
fi

# Android Bionic lacks POSIX shm_open/shm_unlink; stub them in hostmem-shm.c
if ! grep -q "AIO_OS_ANDROID_SHM_STUB" "${SRC_DIR}/qemu-${QEMU_VER}/backends/hostmem-shm.c"; then
    python3 - "${SRC_DIR}/qemu-${QEMU_VER}/backends/hostmem-shm.c" <<'PY'
import sys
p = sys.argv[1]
with open(p, "r") as f:
    s = f.read()
stub = """/* AIO_OS_ANDROID_SHM_STUB */
#ifdef __ANDROID__
#include <errno.h>
#include <sys/types.h>
static inline int shm_open(const char *name, int oflag, mode_t mode) {
    (void)name; (void)oflag; (void)mode; errno = ENOSYS; return -1;
}
static inline int shm_unlink(const char *name) {
    (void)name; errno = ENOSYS; return -1;
}
#endif
"""
with open(p, "w") as f:
    f.write(stub + s)
PY
fi

mkdir -p "${WORK_DIR}/bin"
ln -sf "${CC}"     "${WORK_DIR}/bin/${TARGET_TRIPLE}-gcc"
ln -sf "${CXX}"    "${WORK_DIR}/bin/${TARGET_TRIPLE}-g++"
ln -sf "${AR}"     "${WORK_DIR}/bin/${TARGET_TRIPLE}-ar"
ln -sf "${RANLIB}" "${WORK_DIR}/bin/${TARGET_TRIPLE}-ranlib"
ln -sf "${STRIP}"  "${WORK_DIR}/bin/${TARGET_TRIPLE}-strip"
ln -sf "${NM}"     "${WORK_DIR}/bin/${TARGET_TRIPLE}-nm"
ln -sf "${OBJCOPY}" "${WORK_DIR}/bin/${TARGET_TRIPLE}-objcopy"
ln -sf "$(command -v pkg-config)" "${WORK_DIR}/bin/${TARGET_TRIPLE}-pkg-config"
export PATH="${WORK_DIR}/bin:${PATH}"

rm -rf "${WORK_DIR}/build-qemu"
mkdir -p "${WORK_DIR}/build-qemu"
pushd "${WORK_DIR}/build-qemu" >/dev/null
"${SRC_DIR}/qemu-${QEMU_VER}/configure" \
    --cross-prefix="${TARGET_TRIPLE}-" \
    --cc="${CC}" \
    --cxx="${CXX}" \
    --target-list="i386-softmmu,x86_64-softmmu,aarch64-softmmu" \
    --prefix="${PREFIX}" \
    --enable-tcg \
    --enable-vnc \
    --enable-slirp \
    --enable-tools \
    --disable-kvm \
    --disable-hvf \
    --disable-whpx \
    --disable-gtk \
    --disable-sdl \
    --disable-curses \
    --disable-spice \
    --disable-docs \
    --disable-guest-agent \
    --disable-capstone \
    --disable-vhost-user \
    --disable-vhost-kernel \
    --disable-vhost-net \
    --disable-vhost-vdpa \
    --disable-libvduse \
    --disable-dbus-display \
    --disable-virtfs \
    --extra-cflags="${CFLAGS}" \
    --extra-ldflags="${LDFLAGS} -static-libstdc++"

ninja -j"${NPROC}" qemu-system-i386 qemu-system-x86_64 qemu-system-aarch64 qemu-img
popd >/dev/null

cp "${WORK_DIR}/build-qemu/qemu-system-i386"    "${JNILIBS_DIR}/libqemu-system-i386.so"
cp "${WORK_DIR}/build-qemu/qemu-system-x86_64"  "${JNILIBS_DIR}/libqemu-system-x86_64.so"
cp "${WORK_DIR}/build-qemu/qemu-system-aarch64" "${JNILIBS_DIR}/libqemu-system-aarch64.so"
cp "${WORK_DIR}/build-qemu/qemu-img"            "${JNILIBS_DIR}/libqemu-img.so"

"${STRIP}" --strip-unneeded "${JNILIBS_DIR}"/libqemu-*.so

for fw in bios-256k.bin bios.bin vgabios-stdvga.bin vgabios-cirrus.bin efi-e1000.rom pxe-e1000.rom kvmvapic.bin linuxboot_dma.bin; do
    if [[ -f "${SRC_DIR}/qemu-${QEMU_VER}/pc-bios/${fw}" ]]; then
        cp "${SRC_DIR}/qemu-${QEMU_VER}/pc-bios/${fw}" "${BIOS_DIR}/"
    fi
done

for edk in edk2-x86_64-code.fd edk2-i386-vars.fd edk2-aarch64-code.fd; do
    if [[ -f "${SRC_DIR}/qemu-${QEMU_VER}/pc-bios/${edk}" ]]; then
        cp "${SRC_DIR}/qemu-${QEMU_VER}/pc-bios/${edk}" "${BIOS_DIR}/"
    elif [[ -f "${SRC_DIR}/qemu-${QEMU_VER}/pc-bios/${edk}.bz2" ]]; then
        bzip2 -dkc "${SRC_DIR}/qemu-${QEMU_VER}/pc-bios/${edk}.bz2" > "${BIOS_DIR}/${edk}"
    fi
done

mkdir -p "${BIOS_DIR}/keymaps"
cp -r "${SRC_DIR}/qemu-${QEMU_VER}/pc-bios/keymaps/." "${BIOS_DIR}/keymaps/"

echo "Done! QEMU binaries placed in ${JNILIBS_DIR}:"
ls -lh "${JNILIBS_DIR}"
