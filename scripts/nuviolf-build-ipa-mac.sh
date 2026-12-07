#!/usr/bin/env bash
# Nuvio LF: build the unsigned iPad/iPhone IPA (full distribution, P2P included) on your own Mac in one command.
#
#   mkdir -p ~/NuvioLF && cd ~/NuvioLF
#   git clone --branch nuvio-lf https://github.com/spyro-krish/NuvioMobile-Enhanced.git
#   cp /path/to/local.properties NuvioMobile-Enhanced/      # from your PC: D:\NuvioFork\NuvioMobile-Enhanced\local.properties
#   cd NuvioMobile-Enhanced && ./scripts/nuviolf-build-ipa-mac.sh
#
# Options (environment): IOS_CONFIGURATION=Debug for a faster, unoptimized build (default Release).
# The Nuvio engine is downloaded next to this repo (../nuvio-engine), which is where the Gradle build looks for it.
set -euo pipefail

cd "$(dirname "$0")/.."
root="$(pwd -P)"
say() { printf '\n==> %s\n' "$*"; }
fail() { printf '\nERROR: %s\n' "$*" >&2; exit 1; }

# 1. Tools ---------------------------------------------------------------------------------------------------------
command -v xcodebuild >/dev/null 2>&1 ||
    fail "Xcode is missing. Install it from the App Store, open it once, then run: sudo xcode-select -s /Applications/Xcode.app"
xcode_version="$(xcodebuild -version | awk 'NR==1 {print $2}')"
xcode_major="${xcode_version%%.*}"
xcode_minor="$(printf '%s' "${xcode_version}" | awk -F. '{print ($2 == "" ? 0 : $2)}')"
say "Using Xcode ${xcode_version} ($(xcode-select -p))"

if ! java_home="$(/usr/libexec/java_home -v 17+ 2>/dev/null)"; then
    fail "Java 17 or newer is needed. Install it with: brew install --cask temurin   (or download Temurin from adoptium.net)"
fi
export JAVA_HOME="${java_home}"
say "Using Java at ${JAVA_HOME}"

# 2. Account config (same file as on your PC; never commit it) -------------------------------------------------------
[[ -f local.properties ]] ||
    fail "local.properties is missing. Copy it from your PC (D:\\NuvioFork\\NuvioMobile-Enhanced\\local.properties) into ${root}"
for key in NUVIO_SUPABASE_URL NUVIO_SUPABASE_ANON_KEY; do
    grep -Eq "^${key}=.+" local.properties || fail "local.properties has no ${key}= value"
done

# 3. Xcode older than 27.1: compile out the iPadOS 27.1-only hinge / vertical-bar code ---------------------------------
if (( xcode_major < 27 || (xcode_major == 27 && xcode_minor < 1) )); then
    export NUVIO_PRE_IOS27_SDK=1
    say "Xcode is older than 27.1: building without the iPadOS 27.1-only code (no effect on iPads below 27.1)"
fi

# 4. Memory: size the Kotlin/Native compiler to this Mac ------------------------------------------------------------
mem_gb=$(( $(sysctl -n hw.memsize) / 1073741824 ))
if   (( mem_gb >= 32 )); then kn_heap=12g; gradle_heap=4g
elif (( mem_gb >= 16 )); then kn_heap=8g;  gradle_heap=3g
else                          kn_heap=5g;  gradle_heap=2g
fi
export NUVIO_KOTLIN_NATIVE_JVMARGS="-Xmx${kn_heap} -XX:+UseG1GC"
export GRADLE_OPTS="-Dfile.encoding=UTF-8 -Dorg.gradle.jvmargs=-Xmx${gradle_heap}"
export IOS_CONFIGURATION="${IOS_CONFIGURATION:-Release}"
say "Mac has ${mem_gb} GB RAM: Kotlin/Native heap ${kn_heap}, Gradle heap ${gradle_heap}, ${IOS_CONFIGURATION} build"
say "The first build downloads the Kotlin/Native toolchain (~1 GB) and takes a while (Release: 30-60+ min)"

# 5. Dependencies: NuvioEngine.xcframework (P2P) and the MPVKit submodule ------------------------------------------
say "Preparing iOS dependencies"
./scripts/prepare-ios-dependencies.sh

# 6. Build ----------------------------------------------------------------------------------------------------------
say "Building the unsigned IPA"
env \
    "ORG_GRADLE_PROJECT_kotlin.native.disableCompilerDaemon=true" \
    "ORG_GRADLE_PROJECT_nuvio.ios.releaseDisablePhases=DevirtualizationAnalysis,Devirtualization,RemoveRedundantCallsToStaticInitializersPhase" \
    ./scripts/build-ios-ipa.sh

ipa="$(find build/ios-ipa -maxdepth 1 -type f -name '*.ipa' -print | sort | tail -n 1)"
[[ -n "${ipa}" ]] || fail "The build finished but no IPA was found in build/ios-ipa"
say "Done: ${root}/${ipa}"
echo "    size:    $(du -h "${ipa}" | cut -f1)"
echo "    sha-256: $(shasum -a 256 "${ipa}" | awk '{print $1}')"
echo
echo "Install it like Nuvio Enhanced: Sideloadly / SideStore / AltStore with your Apple ID (it is unsigned)."
open -R "${ipa}" 2>/dev/null || true
