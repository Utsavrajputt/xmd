#!/usr/bin/env bash
# Downloads the prebuilt arm64 git binaries (libgit.so, libgit-remote-https.so) from the `native-git-v1`
# release (published by native-git-build.yml) into app/src/nativegit/jniLibs/arm64-v8a, where Gradle
# packages them into every APK. A download is a few MB and takes seconds, unlike building git (~8 min).
#
#   fetch-native-git.sh            missing release -> warning, build continues without native git (JGit only)
#   fetch-native-git.sh --require  missing release -> build fails (release / prerelease builds)
#
# Needs: gh (preinstalled on GitHub runners) with GH_TOKEN set, GITHUB_REPOSITORY.
set -euo pipefail

TAG="${NATIVE_GIT_TAG:-native-git-v1}"
REPO="${GITHUB_REPOSITORY:?GITHUB_REPOSITORY is not set}"
DEST="app/src/nativegit/jniLibs/arm64-v8a"
REQUIRE=0
[[ "${1:-}" == "--require" ]] && REQUIRE=1

TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT

if ! gh release download "$TAG" --repo "$REPO" --dir "$TMP" --pattern 'lib*.so' --pattern SHA256SUMS 2>"$TMP/err.txt"; then
  msg="Native git release '$TAG' could not be downloaded. Run the 'Native git build' workflow once to publish it."
  if [[ $REQUIRE -eq 1 ]]; then
    echo "::error::$msg"; cat "$TMP/err.txt" >&2; exit 1
  fi
  echo "::warning::$msg This build runs on JGit only."; exit 0
fi

(cd "$TMP" && sha256sum -c SHA256SUMS)
mkdir -p "$DEST"
cp "$TMP"/lib*.so "$DEST"/
ls -l "$DEST"
