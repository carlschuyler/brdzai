# shellcheck shell=bash
# Shared by the macos/ and ios/ scripts: source it, then call xcode_build.
# Not meant to be run on its own.

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
apple="$root/apple"

# Use the Xcode app even when xcode-select points at the Command Line Tools.
if ! xcodebuild -version >/dev/null 2>&1; then
  export DEVELOPER_DIR=/Applications/Xcode.app/Contents/Developer
fi
command -v xcodegen >/dev/null || { echo "xcodegen not found (brew install xcodegen)" >&2; exit 1; }

# xcode_build SCHEME DESTINATION DERIVED_DATA_DIR [clean]
# Signs with BRDZAI_TEAM_ID if set. Without it: macOS is signed to run on this Mac
# only; iOS is built unsigned (a compile check; it can't be installed).
xcode_build() {
  local scheme="$1" destination="$2" dd="$3" clean="${4:-}"
  local signing
  if [[ -n "${BRDZAI_TEAM_ID:-}" ]]; then
    signing=(-allowProvisioningUpdates)
  elif [[ "$destination" == platform=macOS* ]]; then
    echo "BRDZAI_TEAM_ID not set: signing for this Mac only" >&2
    signing=(CODE_SIGN_STYLE=Manual CODE_SIGN_IDENTITY=- DEVELOPMENT_TEAM=)
  else
    echo "BRDZAI_TEAM_ID not set: building unsigned (can't be installed)" >&2
    signing=(CODE_SIGNING_ALLOWED=NO)
  fi
  if [[ -n "$clean" ]]; then
    echo "removing $dd"
    rm -rf "$dd"
  fi
  (cd "$apple" && xcodegen generate --quiet)
  echo "building $scheme…"
  xcodebuild -quiet -project "$apple/brdzai.xcodeproj" -scheme "$scheme" -configuration Debug \
    -destination "$destination" -derivedDataPath "$dd" "${signing[@]}" build
  echo "built: $(ls -d "$dd"/Build/Products/Debug*/brdzai.app)"
}
