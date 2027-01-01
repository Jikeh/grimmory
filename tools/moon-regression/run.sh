#!/usr/bin/env bash
# Runs the automated layers of the Moon+ sync tests in Docker, several at the same time, also when one fails, and sums up at the end.
# Without arguments all of them, else those named. README.md says what each one is.
set -uo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/../.."

root="$(pwd)"
out="$root/tools/moon-regression/out"
books="$out/books"
local_books="$out/local-books"
random_out="$out/random"
committed=backend/src/test/resources/moonsync
all=(reader unit database scenarios random harness frontend browser driver sandbox)
# Each runs its layers one after another, next to the others. `reader` comes before them, as `unit` takes what it writes.
lanes=("unit random harness" "database" "scenarios" "sandbox" "frontend browser" "driver")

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
  sums="$(sha256sum "$books"/* 2>/dev/null || shasum -a 256 "$books"/*)" # an older macOS only has the second
  for sum in $(grep -ho '"sha256": *"[0-9a-f]*"' "$committed"/device/*.json | grep -o '[0-9a-f]\{64\}'); do
    [[ "$sums" == *"$sum"* ]] || { echo "No book has the checksum $sum of $(grep -l "$sum" "$committed"/device/*.json)" >&2; result=1; }
  done
  return $result
}

# Fails when a Moon+ unit test was skipped, other than those that another layer runs or that need a phone or Google Drive.
no_unit_test_skipped() {
  local found skipped
  found="$(docker compose -f dev.docker-compose.yml run --rm --no-deps -T backend sh -c "grep -h -B1 '<skipped' /backend/build/test-results/test/*.xml" \
    | sed -n 's/.*<testcase name="\(.*\)" classname="\([^"]*\)".*/\2: \1/p')"
  # Those for the phone always are.
  [[ "$found" == *.PhoneMoonFidelityTest:* ]] || { echo "Can't tell which tests were skipped"; return 1; }
  skipped="$(grep -F 'org.booklore.service.moonsync.' <<< "$found" \
    | grep -vE '\.(Phone[A-Za-z]+Test|GoogleDriveSandboxTest|MoonDifferentialHarnessTest)[^A-Za-z]')"
  [[ -z "$skipped" ]] || { printf 'Skipped:\n%s\n' "$skipped"; return 1; }
}

# The recipes of the modules run in folders of their own.
absolute() { (cd "$1" && pwd); }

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
  MOON_LOCAL_BOOKS="$local_books" MOON_READER_CAPTURES="$books" just api test-moon-unit && no_unit_test_skipped
}

database() {
  MOON_LOCAL_BOOKS="$local_books" just api test-moon-database '*'
}

scenarios() {
  MOON_SCENARIO_BOOKS="$local_books" just api test-moon-scenarios || return 1
  # The recipe names the books that the scenarios can't be played with. Without -q, grep refuses a file that it writes into itself, as here.
  ! grep -q '^Not used: ' "$out/scenarios.log"
}

random() {
  local folder
  folder="$(absolute "${MOON_RANDOM_BOOKS:-$local_books}")" || return 1
  export MOON_RANDOM_BOOKS="$folder" MOON_RANDOM_OUT="$random_out"
  rm -rf "$random_out" # or the first run would check the reader's pages of the last time
  just api test-moon-random && just reader-cfi pages "$MOON_RANDOM_BOOKS" "$MOON_RANDOM_OUT" && just api test-moon-random
}

harness() {
  local folder
  folder="$(absolute "${MOON_HARNESS_CORPUS:-$books}")" || return 1
  export MOON_HARNESS_CORPUS="$folder"
  just harness selftest && just harness test-reference && just harness run
}

frontend() { just ui check-docker; }

browser() { just ui e2e-docker playwright/moon-jump-prompt.spec.ts playwright/moon-jump-prompt-pdf.spec.ts playwright/moon-pdf-annotations.spec.ts; }

driver() { just device test-docker; }

sandbox() { just api test-moon-drive-sandbox && just api test-moon-scenarios-drive-sandbox; }

layers=("$@")
(($#)) || layers=("${all[@]}")
for layer in "${layers[@]}"; do
  [[ " ${all[*]} " == *" $layer "* ]] || { echo "Unknown layer: $layer (there are: ${all[*]})" >&2; exit 2; }
done
sandbox_is_set() { [[ -n "${MOON_SANDBOX_KEY_FILE:-}" && -n "${MOON_SANDBOX_FOLDER_ID:-}" ]]; }
if (($#)) && [[ " $* " == *" sandbox "* ]] && ! sandbox_is_set; then
  echo "Set MOON_SANDBOX_KEY_FILE and MOON_SANDBOX_FOLDER_ID for the layer sandbox" >&2
  exit 1
fi

mkdir -p "$out"
# Two runs would take each other's books and results away.
mkdir "$out/running" 2>/dev/null || { echo "It is running already. If not, delete tools/moon-regression/out/running." >&2; exit 1; }
trap 'rm -rf "$out/running"' EXIT
collect_books || { echo "Not all test books are in MOON_LOCAL_BOOKS, or not the same files" >&2; exit 1; }

revision="$(git rev-parse --short HEAD)$([[ -z "$(git status --porcelain)" ]] || echo ', with changes'), $(date '+%Y-%m-%d %H:%M')"
rm -f "$out"/*.result "$out/summary.txt"

# Writes how it went into a file, as the lanes are processes of their own.
run_layer() {
  local layer=$1 start=$SECONDS state=passed
  [[ ! -e "$out/running/stop" ]] || return
  if [[ "$layer" == sandbox ]] && ! sandbox_is_set; then
    echo "NOT RUN  sandbox: MOON_SANDBOX_KEY_FILE and MOON_SANDBOX_FOLDER_ID aren't both set" > "$out/sandbox.result"
    return
  fi
  ("$layer") > "$out/$layer.log" 2>&1 || state=FAILED
  printf '%-8s %s (%d min)\n' "$state" "$layer" $(((SECONDS - start + 59) / 60)) | tee "$out/$layer.result"
}

is_wanted() { [[ " ${layers[*]} " == *" $1 "* ]]; }

project_of() { echo "moon-regression-${1%% *}"; }

# With Ctrl-C, the lanes have to end, too, and those of their containers that would go on writing into the Gradle volumes. Others end by themselves.
stop_all() {
  trap '' INT TERM
  touch "$out/running/stop" # or a lane whose container was stopped would start its next layer
  local lane containers=""
  for lane in "${lanes[@]}"; do
    containers+=" $(docker ps -q --filter "label=com.docker.compose.project=$(project_of "$lane")" | tr '\n' ' ')"
  done
  # shellcheck disable=SC2086 # one word each
  [[ -z "${containers// }" ]] || docker stop $containers > /dev/null
  kill -TERM 0
  wait
  exit 130
}
trap stop_all INT TERM
echo "Logs: tools/moon-regression/out/<layer>.log"
if is_wanted reader; then run_layer reader; fi
for lane in "${lanes[@]}"; do
  (
    # Gradle can't share its folders between containers, so each lane has volumes of its own.
    export COMPOSE_PROJECT_NAME; COMPOSE_PROJECT_NAME="$(project_of "$lane")"
    for layer in $lane; do
      if is_wanted "$layer"; then run_layer "$layer"; fi
    done
  ) &
done
wait

failed=0
{
  echo; echo "$revision"
  for layer in "${layers[@]}"; do cat "$out/$layer.result" 2>/dev/null || echo "FAILED   $layer: it ended without a result" | tee "$out/$layer.result"; done
  if ! sandbox_is_set && [[ -f "$out/sandbox.result" ]]; then echo "Not complete: without the sandbox"; fi
} | tee "$out/summary.txt"
for layer in "${layers[@]}"; do
  if [[ "$(cat "$out/$layer.result")" != passed* && "$(cat "$out/$layer.result")" != "NOT RUN"* ]]; then
    failed=1
    printf '\n== The end of %s.log\n' "$layer"
    tail -n 30 "$out/$layer.log" 2>/dev/null
  fi
done
exit $failed
