#!/usr/bin/env bash
# Builds a real `git` for Android arm64 (bionic, API 30) with HTTPS support and drops it into
# app/src/nativegit/jniLibs/arm64-v8a/ (published as the native-git-v1 release asset by native-git-build.yml, then
# downloaded by fetch-native-git.sh into every APK build).
#   libgit.so              the `git` executable (a PIE binary named lib*.so so Gradle packages it)
#   libgit-remote-https.so git-remote-http / git-remote-https helper (libcurl + OpenSSL, static)
#
# Android only lets an app execute files from its native-library dir, so the app symlinks
# git / git-remote-https into an exec dir at runtime (see NativeGit.kt).
#
# Needs: an Android NDK (ANDROID_NDK_HOME on GitHub's ubuntu runners), curl, make, xz, tar.
# Re-runnable: finished dependency builds are marked in $WORK/prefix and skipped (CI caches it).
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
OUT="${OUT:-$ROOT/app/src/nativegit/jniLibs/arm64-v8a}"
WORK="${WORK:-$ROOT/native-git-build}"
PREFIX="$WORK/prefix"

OPENSSL_VERSION="${OPENSSL_VERSION:-3.0.16}"
CURL_VERSION="${CURL_VERSION:-8.11.1}"
GIT_VERSION="${GIT_VERSION:-2.47.1}"
# Optional integrity pins (sha256 of the tarballs); checked when set.
OPENSSL_SHA256="${OPENSSL_SHA256:-}"
CURL_SHA256="${CURL_SHA256:-}"
GIT_SHA256="${GIT_SHA256:-}"

API=30
TRIPLE=aarch64-linux-android
NDK="${ANDROID_NDK_HOME:-${ANDROID_NDK_ROOT:-${ANDROID_NDK_LATEST_HOME:-}}}"
if [[ -z "$NDK" || ! -d "$NDK" ]]; then
  echo "Android NDK not found (set ANDROID_NDK_HOME)" >&2
  exit 1
fi
TOOLBIN="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin"
export PATH="$TOOLBIN:$PATH"
export CC="$TOOLBIN/${TRIPLE}${API}-clang"
export AR="$TOOLBIN/llvm-ar"
export RANLIB="$TOOLBIN/llvm-ranlib"
export STRIP="$TOOLBIN/llvm-strip"
export ANDROID_NDK_ROOT="$NDK"
JOBS="$(nproc)"

# PIE (required on Android) + 16 KB page alignment (Android 15+ / Play, same as build-native.sh).
CFLAGS_COMMON="-Os -fPIC -fPIE"   # the NDK clang triple already sets __ANDROID_API__
LDFLAGS_COMMON="-pie -Wl,-z,max-page-size=16384"

mkdir -p "$WORK/src" "$PREFIX" "$OUT"

# fetch <file> <sha256 or ""> <url>...   tries each url in turn (mirrors reset connections now and then)
fetch() {
  local file="$1" sha="$2"; shift 2
  if [[ ! -f "$file" ]]; then
    local ok=0 url
    for url in "$@"; do
      echo "fetching $url"
      if curl -fsSL --retry 2 --retry-all-errors --retry-delay 2 --connect-timeout 10 --max-time 300 -o "$file.part" "$url"; then
        mv "$file.part" "$file"; ok=1; break
      fi
    done
    [[ $ok -eq 1 ]] || { echo "could not download $file from any mirror" >&2; exit 1; }
  fi
  if [[ -n "$sha" ]]; then echo "$sha  $file" | sha256sum -c -; fi
}

# ---------------------------------------------------------------- OpenSSL (TLS for curl)
if [[ ! -f "$PREFIX/.openssl-$OPENSSL_VERSION" ]]; then
  echo "::group::OpenSSL $OPENSSL_VERSION"
  fetch "$WORK/src/openssl.tar.gz" "$OPENSSL_SHA256" \
    "https://github.com/openssl/openssl/releases/download/openssl-$OPENSSL_VERSION/openssl-$OPENSSL_VERSION.tar.gz" \
    "https://www.openssl.org/source/openssl-$OPENSSL_VERSION.tar.gz"
  rm -rf "$WORK/openssl" && mkdir "$WORK/openssl"
  tar -xzf "$WORK/src/openssl.tar.gz" -C "$WORK/openssl" --strip-components=1
  ( cd "$WORK/openssl"
    ./Configure android-arm64 -D__ANDROID_API__=$API \
      no-shared no-tests no-engine no-dso no-ui-console no-comp no-ssl3 \
      -fPIC --prefix="$PREFIX" --openssldir=/system/etc/security --libdir=lib
    make -j"$JOBS" build_libs
    make install_dev )
  touch "$PREFIX/.openssl-$OPENSSL_VERSION"
  echo "::endgroup::"
fi

# ---------------------------------------------------------------- libcurl (HTTPS transport)
if [[ ! -f "$PREFIX/.curl-$CURL_VERSION" ]]; then
  echo "::group::curl $CURL_VERSION"
  fetch "$WORK/src/curl.tar.xz" "$CURL_SHA256" \
    "https://curl.se/download/curl-$CURL_VERSION.tar.xz" \
    "https://github.com/curl/curl/releases/download/curl-${CURL_VERSION//./_}/curl-$CURL_VERSION.tar.xz"
  rm -rf "$WORK/curl" && mkdir "$WORK/curl"
  tar -xJf "$WORK/src/curl.tar.xz" -C "$WORK/curl" --strip-components=1
  ( cd "$WORK/curl"
    CFLAGS="$CFLAGS_COMMON" LDFLAGS="$LDFLAGS_COMMON" ./configure \
      --host="$TRIPLE" --prefix="$PREFIX" --disable-shared --enable-static \
      --with-openssl="$PREFIX" --with-ca-path=/system/etc/security/cacerts \
      --without-libpsl --without-libidn2 --without-nghttp2 --without-brotli --without-zstd \
      --without-librtmp --without-libssh2 --disable-ldap --disable-ldaps --disable-rtsp \
      --disable-dict --disable-telnet --disable-tftp --disable-pop3 --disable-imap \
      --disable-smtp --disable-gopher --disable-mqtt --disable-ftp --disable-manual \
      --disable-docs --disable-ntlm
    make -j"$JOBS"
    make install )
  touch "$PREFIX/.curl-$CURL_VERSION"
  echo "::endgroup::"
fi

# ---------------------------------------------------------------- git
echo "::group::git $GIT_VERSION"
# The GitHub tag archive is a .tar.gz; tar -xf detects the compression either way.
fetch "$WORK/src/git.tar" "$GIT_SHA256" \
  "https://www.kernel.org/pub/software/scm/git/git-$GIT_VERSION.tar.xz" \
  "https://mirrors.edge.kernel.org/pub/software/scm/git/git-$GIT_VERSION.tar.xz" \
  "https://github.com/git/git/archive/refs/tags/v$GIT_VERSION.tar.gz"
rm -rf "$WORK/git" && mkdir "$WORK/git"
tar -xf "$WORK/src/git.tar" -C "$WORK/git" --strip-components=1
cd "$WORK/git"

# bionic has no pthread cancellation. git only uses pthread_setcancelstate() to switch it off for its
# async helper threads, so a no-op keeps the threads (parallel checkout, pack-objects, grep ...) working.
cat > "$WORK/android-compat.h" <<'H'
#ifndef KODEX_ANDROID_COMPAT_H
#define KODEX_ANDROID_COMPAT_H
#include <pthread.h>
#ifndef PTHREAD_CANCEL_ENABLE
#define PTHREAD_CANCEL_ENABLE 0
#define PTHREAD_CANCEL_DISABLE 1
#endif
#ifndef PTHREAD_CANCEL_DEFERRED
#define PTHREAD_CANCEL_DEFERRED 0
#define PTHREAD_CANCEL_ASYNCHRONOUS 1
#endif
static inline int pthread_setcancelstate(int state, int *old) { (void)state; if (old) *old = PTHREAD_CANCEL_ENABLE; return 0; }
static inline int pthread_setcanceltype(int type, int *old) { (void)type; if (old) *old = PTHREAD_CANCEL_DEFERRED; return 0; }
static inline void pthread_testcancel(void) {}
/* bionic only declares sync_file_range() under _GNU_SOURCE (API 26+, we build for 30); git doesn't set it. */
#include <fcntl.h>
#if !defined(__USE_GNU)
int sync_file_range(int fd, off64_t offset, off64_t length, unsigned int flags);
#endif
#endif
H

# No ./configure: cross-compiling it needs a pile of ac_cv_* overrides. These are the bionic answers.
cat > config.mak <<MAK
prefix = /nonexistent
NO_GETTEXT = YesPlease
NO_TCLTK = YesPlease
NO_PERL = YesPlease
NO_PYTHON = YesPlease
NO_EXPAT = YesPlease
NO_ICONV = YesPlease
NO_OPENSSL = YesPlease
NO_INSTALL_HARDLINKS = YesPlease
# fopen() on a directory succeeds on Android; git has a compat shim for that.
FREAD_READS_DIRECTORIES = UnfortunatelyYes
# Android has no /bin/sh; hooks, aliases and the editor are run through this one.
SHELL_PATH = /system/bin/sh
PTHREAD_LIBS =
# bionic has no librt (clock_gettime etc. live in libc); git's Linux defaults add -lrt.
NEEDS_LIBRT =
# CURLDIR makes git's Makefile use $PREFIX/include and -L$PREFIX/lib -lcurl (our static libcurl.a);
# without it the Makefile blanks CURL_CFLAGS. CC_LD_DYNPATH=-L avoids baking a build-host rpath.
CURLDIR = $PREFIX
CC_LD_DYNPATH = -L
# Normally `curl-config --libs` supplies this (including -lcurl itself); setting it by hand also stops git
# calling curl-config. A static libcurl needs its TLS/zlib deps after it, in this order.
CURL_LDFLAGS = -lcurl -lssl -lcrypto -lz -ldl
# bionic: no pw_gecos in struct passwd on every ABI.
NO_GECOS_IN_PWENT = YesPlease
MAK

# git bakes SHELL_PATH into the binary (the phone's /system/bin/sh) *and* its Makefile runs its own
# build scripts through that same path, so the build host needs it too. Point it at the host's sh.
if [[ ! -e /system/bin/sh ]]; then
  SUDO=""; [[ "$(id -u)" -ne 0 ]] && SUDO="sudo"
  $SUDO mkdir -p /system/bin
  $SUDO ln -s "$(command -v sh)" /system/bin/sh
fi

# -O2, not -Os: this is the binary whose speed is the whole point. OpenSSL/curl stay -Os (network-bound).
# -k keeps compiling after an error so one CI run lists every failure, not just the first.
set +e
make -k -j"$JOBS" git git-remote-http \
  CC="$CC" AR="$AR" CFLAGS="-O2 -fPIC -fPIE -include $WORK/android-compat.h" LDFLAGS="$LDFLAGS_COMMON" \
  GIT_VERSION="$GIT_VERSION" V=1 2>&1 | tee "$WORK/make.log"
make_status=${PIPESTATUS[0]}
set -e
echo "::endgroup::"
if [[ $make_status -ne 0 ]]; then
  # The full log is huge (every compile command is echoed); show just the failures here.
  echo "::error::git build failed. Every compiler / linker error:"
  grep -nE "error:|undefined reference|undefined symbol|Error [0-9]+$" -A4 "$WORK/make.log" | head -300 || true
  exit "$make_status"
fi

"$STRIP" -o "$OUT/libgit.so" git
"$STRIP" -o "$OUT/libgit-remote-https.so" git-remote-http
chmod 755 "$OUT"/libgit*.so

# ---------------------------------------------------------------- report
{
  echo "git $GIT_VERSION  openssl $OPENSSL_VERSION  curl $CURL_VERSION  ndk $(basename "$NDK")  api $API"
  ls -l "$OUT"
} | tee "$WORK/versions.txt"
for f in "$OUT"/libgit.so "$OUT"/libgit-remote-https.so; do
  echo "--- $(basename "$f")"
  file "$f" || true
  "$TOOLBIN/llvm-readelf" -d "$f" | grep -E 'NEEDED' || true
  "$TOOLBIN/llvm-readelf" -lW "$f" | grep -E 'LOAD' | head -3 || true
done
