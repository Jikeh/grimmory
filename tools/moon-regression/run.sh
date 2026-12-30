#!/usr/bin/env bash
# Runs the automated layers of the Moon+ sync tests in Docker, one after another, also when one fails, and sums up at the end.
# Without arguments all of them, else those named. README.md says what each one is.
set -uo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/../.."

root="$(pwd)"
out="$root/tools/moon-regression/out"
books="$out/books"
local_books="$out/local-books"
committed=backend/src/test/resources/moonsync
all=(reader unit database scenarios random harness frontend browser driver sandbox)

# The committed books, and the test books, of which some can't be committed. Tests of what the phone captured go by the checksum of
# its book, and are skipped without that one.
collect_books() {
  rm -rf "$books" "$local_books"
  mkdir -p "$books" "$local_books"
  local name
  while IFS= read -r name; do
    cp "${MOON_LOCAL_BOOKS:?set it to the folder with the test books of tools/moon-device/test_books.txt}/$name" "$local_books/" || return 1
  done < <(tr -d '\r' < tools/moon-device/test_books.txt | grep -v '^#' | grep -v '^[[:space:]]*$')
  cp "$committed"/books/* "$local_books"/* "$books/"
  local sums sum result=0
  sums="$(sha256sum "$books"/*)"
  for sum in $(grep -ho '"sha256": *"[0-9a-f]*"' "$committed"/device/*.json | grep -o '[0-9a-f]\{64\}'); do
    [[ "$sums" == *"$sum"* ]] || { echo "No book has the checksum $sum of $(grep -l "$sum" "$committed"/device/*.json)" >&2; result=1; }
  done
  return $result
}

# Fails when a Moon+ unit test was skipped, other than those that another layer runs or that need a phone or Google Drive.
no_unit_test_skipped() {
  local skipped
  skipped="$(docker compose -f dev.docker-compose.yml run --rm --no-deps -T backend sh -c "grep -h -B1 '<skipped' /backend/build/test-results/test/*.xml" \
    | sed -n 's/.*<testcase name="\(.*\)" classname="\([^"]*\)".*/\2: \1/p' | grep -F 'org.booklore.service.moonsync.' \
    | grep -vE '\.(Phone[A-Za-z]+Test|GoogleDriveSandboxTest|MoonDifferentialHarnessTest)[^A-Za-z]')"
  [[ -z "$skipped" ]] || { printf 'Skipped:\n%s\n' "$skipped"; return 1; }
}

capture_reader() { just reader-cfi capture "$books" "$books"; }

reader() {
  capture_reader || return 1
  local capture result=0
  for capture in "$committed"/reader/*.json; do
    diff -q --strip-trailing-cr "$capture" "$books/$(basename "$capture")" || result=1
  done
  return $result
}

unit() {
  [[ -f "$books/ulysses.json" ]] || capture_reader || return 1
  MOON_LOCAL_BOOKS="$local_books" MOON_READER_CAPTURES="$books" just api test-moon-position '*' && no_unit_test_skipped
}

database() {
  MOON_LOCAL_BOOKS="$local_books" just api test-moon-database '*'
}

scenarios() {
  MOON_SCENARIO_BOOKS="$local_books" just api test-moon-scenarios
}

random() {
  export MOON_RANDOM_BOOKS="${MOON_RANDOM_BOOKS:-$local_books}" MOON_RANDOM_OUT="$out/random"
  just api test-moon-random && just reader-cfi pages "$MOON_RANDOM_BOOKS" "$MOON_RANDOM_OUT" && just api test-moon-random
}

harness() {
  export MOON_HARNESS_CORPUS="${MOON_HARNESS_CORPUS:-$books}"
  just harness selftest && just harness test-reference && just harness run
}

frontend() { just ui check-docker; }

browser() { just ui e2e-docker playwright/moon-jump-prompt.spec.ts playwright/moon-jump-prompt-pdf.spec.ts; }

driver() { just device test-docker; }

sandbox() { just api test-moon-drive-sandbox && just api test-moon-scenarios-drive-sandbox; }

layers=("$@")
(($#)) || layers=("${all[@]}")
for layer in "${layers[@]}"; do
  [[ " ${all[*]} " == *" $layer "* ]] || { echo "Unknown layer: $layer (there are: ${all[*]})" >&2; exit 2; }
done
mkdir -p "$out"
collect_books || { echo "Not all test books are in MOON_LOCAL_BOOKS, or not the same files" >&2; exit 1; }

failed=0
summary=()
for layer in "${layers[@]}"; do
  if [[ "$layer" == sandbox && -z "${MOON_SANDBOX_KEY_FILE:-}${MOON_SANDBOX_FOLDER_ID:-}" ]]; then
    summary+=("NOT RUN  sandbox: MOON_SANDBOX_KEY_FILE and MOON_SANDBOX_FOLDER_ID aren't set")
    continue
  fi
  echo "== $layer (log: tools/moon-regression/out/$layer.log)"
  start=$SECONDS
  if ("$layer") > "$out/$layer.log" 2>&1; then
    state=passed
  else
    state=FAILED
    failed=1
    tail -n 30 "$out/$layer.log"
  fi
  summary+=("$(printf '%-8s %s (%d min)' "$state" "$layer" $(((SECONDS - start + 59) / 60)))")
done

{
  echo "$(git rev-parse --short HEAD)$([[ -z "$(git status --porcelain)" ]] || echo ', with changes'), $(date '+%Y-%m-%d %H:%M')"
  printf '%s\n' "${summary[@]}"
} | tee "$out/summary.txt"
exit $failed
