#!/usr/bin/env bash
# Builds PocketNT (v0.5.2, GPLv3) native binaries and guest Windows DLLs/shell
# for Android arm64-v8a (Fast Win11 .ESD mode in AIO OS).
#
# Prerequisites: ANDROID_NDK_HOME, cmake, ninja, zig, (optional: llvm-mingw in PATH).

set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
WORK_DIR="${ROOT_DIR}/.pocketnt-build"
PNT_DIR="${WORK_DIR}/PocketNT"
JNILIBS_DIR="${ROOT_DIR}/app/src/main/jniLibs/arm64-v8a"
PNT_ASSETS_DIR="${ROOT_DIR}/app/src/main/assets/pocketnt"
PNT_TAG="${POCKETNT_TAG:-v0.5.2}"

if [[ -z "${ANDROID_NDK_HOME:-}" ]]; then
    echo "ERROR: ANDROID_NDK_HOME is not set." >&2
    exit 1
fi

mkdir -p "${WORK_DIR}" "${JNILIBS_DIR}" "${PNT_ASSETS_DIR}"

if [[ ! -d "${PNT_DIR}/.git" ]]; then
    echo "==> Cloning PocketNT ${PNT_TAG}..."
    git clone --depth 1 --branch "${PNT_TAG}" https://github.com/everettjf/PocketNT.git "${PNT_DIR}"
fi

pushd "${PNT_DIR}" >/dev/null

echo "==> Building PocketNT kernel & Android helpers (arm64-v8a)..."
./scripts/build_kernel.sh

if command -v zig >/dev/null 2>&1; then
    echo "==> Building PocketNT Windows shell & drivers..."
    ./scripts/build_shell.sh
    ./scripts/build_driver.sh
else
    echo "WARNING: zig not found; skipping PocketNT shell/driver build." >&2
fi

cp build/android/pocketnt "${JNILIBS_DIR}/libpocketnt.so"
cp build/android/pntgpu   "${JNILIBS_DIR}/libpntgpu.so"
cp build/android/pntvk    "${JNILIBS_DIR}/libpntvk.so"
cp build/android/pntsound "${JNILIBS_DIR}/libpntsound.so"
cp build/android/pntsetup "${JNILIBS_DIR}/libpntsetup.so"

STRIP="$(ls "${ANDROID_NDK_HOME}"/toolchains/llvm/prebuilt/*/bin/llvm-strip 2>/dev/null | head -1 || true)"
if [[ -n "${STRIP}" ]]; then
    "${STRIP}" --strip-debug "${JNILIBS_DIR}"/libpocketnt.so "${JNILIBS_DIR}"/libpnt*.so
fi

for f in pntshell.exe pntd3d.dll pntaudio.dll pntd3d64.dll pntaudio64.dll \
         pntd3d32.dll pntaudio32.dll pntsxs.dll pntsxs64.dll pntsxs32.dll \
         pntui.dll pntui64.dll pntui32.dll pntgl.dll pntgl64.dll pntgl32.dll \
         pntvk.dll pntvk64.dll; do
    if [[ -f "build/guest/${f}" ]]; then
        cp "build/guest/${f}" "${PNT_ASSETS_DIR}/"
    fi
done
if [[ -f "driver/vulkan/pntvk.json" ]]; then
    cp "driver/vulkan/pntvk.json" "${PNT_ASSETS_DIR}/"
fi

popd >/dev/null

echo "Done! PocketNT binaries in ${JNILIBS_DIR} and assets in ${PNT_ASSETS_DIR}:"
ls -lh "${JNILIBS_DIR}"/libpocketnt.so "${JNILIBS_DIR}"/libpnt*.so
