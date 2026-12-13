#!/usr/bin/env bash
# Read-only capture. Never reload, stop, reinstall, unlock, or navigate the app here.
set -euo pipefail
umask 077
if [[ $# -lt 1 || $# -gt 2 ]]; then
  echo "Usage: $0 ADB_SERIAL [NEW_OUTPUT_DIRECTORY]" >&2
  exit 2
fi
serial=$1
package=${BEAST_PACKAGE:-com.example.beast_academy_apk}
case "$package" in
  com.example.beast_academy_apk|com.example.beast_academy_apk.inputlab) ;;
  *) echo "Unexpected Beast Academy package: $package" >&2; exit 2 ;;
esac
if [[ $# == 2 ]]; then
  output=$2
  mkdir -p -- "$(dirname -- "$output")"
  mkdir -m 700 -- "$output" || { echo "Use a fresh capture directory." >&2; exit 2; }
else
  output=$(mktemp -d "${TMPDIR:-/tmp}/beast-input-XXXXXXXX")
fi

adb_device=(adb -s "$serial")
script_dir=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)
artifacts=(adb-state.txt private-trace.zip private-trace.tar app-logcat.txt input.txt window.txt
  webview-provider.txt power.txt package.txt screenshot.png package-paths.txt installed-base.apk
  cdp-targets.json cdp-version.json)
pid=''
pid_after=''
identity=unverified
forward_port=''
incomplete=0

get_pid() {
  local result
  result=$("${adb_device[@]}" shell pidof "$package" 2>> "$output/capture-errors.txt") || return
  printf '%s' "${result//$'\r'/}"
}

finalize() {
  local status=$? artifact availability checksum=() pages
  trap - EXIT
  trap '' INT TERM
  if [[ -n "$pid" ]]; then
    if pid_after=$(get_pid) && [[ -n "$pid_after" ]]; then
      if [[ "$pid_after" == "$pid" ]]; then identity=unchanged; else identity=changed; fi
    else
      identity=missing_or_unreachable
    fi
    if [[ "$identity" != unchanged ]]; then incomplete=1; fi
  fi
  if [[ -n "$forward_port" ]]; then
    "${adb_device[@]}" forward --remove "tcp:$forward_port" >> "$output/cdp-capture.txt" 2>&1 || incomplete=1
  fi
  if command -v sha256sum >/dev/null 2>&1; then checksum=(sha256sum)
  elif command -v shasum >/dev/null 2>&1; then checksum=(shasum -a 256)
  fi
  pages=("$output"/cdp-state-*.json)
  if (( incomplete && status == 0 )); then status=1; fi
  {
    printf 'pid_after=%s\nidentity=%s\nexit_status=%s\n' "$pid_after" "$identity" "$status"
    for artifact in "${artifacts[@]}"; do
      availability=unavailable
      if [[ -f "$output/$artifact" ]]; then availability=available
      elif [[ -f "$output/$artifact.partial" ]]; then availability=failed
      fi
      printf '%s=%s\n' "$artifact" "$availability"
    done
    if [[ -f "${pages[0]}" ]]; then printf 'cdp_page_state=available\n'
    else printf 'cdp_page_state=unavailable\n'; fi
    if (( ${#checksum[@]} == 0 )); then printf 'checksums=unavailable\n'; fi
  } >> "$output/capture-state.txt"
  # Any unfinished write is kept as partial evidence and included in the manifest.
  if (( ${#checksum[@]} )); then
    if ! (cd -- "$output" && for artifact in *; do
      [[ "$artifact" == SHA256SUMS || ! -f "$artifact" ]] || "${checksum[@]}" -- "$artifact" || exit
    done) > "$output/SHA256SUMS"; then
      mv -- "$output/SHA256SUMS" "$output/SHA256SUMS.partial"
      printf 'checksums=failed\n' >> "$output/capture-state.txt"
      status=1
    fi
  fi
  if (( status == 0 )); then echo "Saved diagnostics to $output (PID $pid)."
  else echo "Saved incomplete diagnostics to $output. See capture-state.txt." >&2; fi
  exit "$status"
}
trap finalize EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
printf 'package=%s\nhost_time=%s\n' "$package" "$(date -u +%FT%TZ)" > "$output/capture-state.txt"

# Publish an artifact only after its command succeeds. Keep any partial bytes separately.
capture() {
  local name=$1
  shift
  printf '%s\n' "$name" >> "$output/capture-errors.txt"
  "$@" > "$output/$name.partial" 2>> "$output/capture-errors.txt" &&
    [[ -s "$output/$name.partial" || "$name" == app-logcat.txt ]] &&
    mv -- "$output/$name.partial" "$output/$name"
}

capture adb-state.txt "${adb_device[@]}" get-state || incomplete=1
if ! pid=$(get_pid) || [[ ! "$pid" =~ ^[0-9]+$ ]]; then
  printf 'pid_before=%s\n' "$pid" >> "$output/capture-state.txt"
  echo "Could not identify a running app process." >&2
  exit 1
fi
printf 'pid_before=%s\n' "$pid" >> "$output/capture-state.txt"

# Export the persistent ring first. Older debug builds support the run-as fallback.
if "${adb_device[@]}" exec-out content read --uri "content://$package.input-diagnostics/snapshot" > "$output/private-trace.zip.partial" 2> "$output/diagnostic-export-error.txt" &&
    unzip -t "$output/private-trace.zip.partial" > "$output/diagnostic-export-validation.txt" 2>&1; then
  mv -- "$output/private-trace.zip.partial" "$output/private-trace.zip"
else
  if "${adb_device[@]}" exec-out run-as "$package" tar -cf - files/input-trace > "$output/private-trace.tar.partial" 2> "$output/run-as-error.txt" &&
      tar -tf "$output/private-trace.tar.partial" > "$output/run-as-validation.txt" 2>&1; then
    mv -- "$output/private-trace.tar.partial" "$output/private-trace.tar"
  else
    incomplete=1
  fi
fi

capture app-logcat.txt "${adb_device[@]}" logcat -d -v threadtime --pid="$pid" || incomplete=1
capture input.txt "${adb_device[@]}" shell dumpsys input || incomplete=1
capture window.txt "${adb_device[@]}" shell dumpsys window || incomplete=1
capture webview-provider.txt "${adb_device[@]}" shell dumpsys webviewupdate || incomplete=1
capture power.txt "${adb_device[@]}" shell dumpsys power || incomplete=1
capture package.txt "${adb_device[@]}" shell dumpsys package "$package" || incomplete=1
capture screenshot.png "${adb_device[@]}" exec-out screencap -p || incomplete=1
# Version labels do not identify the installed build.
if capture package-paths.txt "${adb_device[@]}" shell pm path "$package"; then
  while IFS= read -r package_path; do
    package_path=${package_path%$'\r'}
    if [[ "$package_path" == package:*/base.apk ]]; then
      if "${adb_device[@]}" pull "${package_path#package:}" "$output/installed-base.apk.partial" > "$output/apk-pull.txt" 2>&1 &&
          chmod 600 -- "$output/installed-base.apk.partial" &&
          unzip -tq "$output/installed-base.apk.partial" >> "$output/apk-pull.txt" 2>&1; then
        mv -- "$output/installed-base.apk.partial" "$output/installed-base.apk"
      fi
      break
    fi
  done < "$output/package-paths.txt"
fi
if [[ ! -f "$output/installed-base.apk" ]]; then incomplete=1; fi

# Read the CDP endpoint only when the installed build already exposes it.
node_ready=false
if command -v node >/dev/null 2>&1 && node -e 'process.exit(typeof WebSocket === "function" && typeof fetch === "function" ? 0 : 1)' >/dev/null 2>&1; then node_ready=true; fi
if [[ "$node_ready" == true ]] || command -v curl >/dev/null 2>&1; then
  if port=$("${adb_device[@]}" forward tcp:0 "localabstract:webview_devtools_remote_$pid" 2> "$output/cdp-forward-error.txt") &&
      [[ "${port%$'\r'}" =~ ^[0-9]+$ ]]; then
    forward_port=${port%$'\r'}
    base="http://127.0.0.1:$forward_port"
    if [[ "$node_ready" == true ]]; then
      if ! node "$script_dir/capture-webview-state.mjs" "$base" "$output" > "$output/cdp-capture.txt" 2>&1; then
        printf 'cdp_capture=failed\n' >> "$output/capture-state.txt"
      fi
    else
      capture cdp-targets.json curl -fsS --max-time 3 "$base/json/list" || true
      capture cdp-version.json curl -fsS --max-time 3 "$base/json/version" || true
    fi
  fi
fi
