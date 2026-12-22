#!/usr/bin/env bash
# Gradle al CI, repetint-ho si Maven Central respon 429 (massa peticions).
#
# Passa sovint a les màquines de GitHub quan canvien les dependències i encara no
# són a la memòria cau: Gradle s'atura abans d'executar cap test. Només es
# repeteix en aquest cas. Un test que falla, falla a la primera.
set -uo pipefail

max_attempts=5
log_file="$(mktemp)"

for attempt in $(seq 1 "$max_attempts"); do
    ./gradlew "$@" --no-daemon 2>&1 | tee "$log_file"
    status="${PIPESTATUS[0]}"
    [ "$status" -eq 0 ] && exit 0
    grep -q "status code 429" "$log_file" || exit "$status"
    [ "$attempt" -lt "$max_attempts" ] || break
    wait_seconds=$((attempt * 30))
    echo "::warning::Maven Central ha respost 429 (intent $attempt de $max_attempts); es repeteix d'aquí a $wait_seconds s."
    sleep "$wait_seconds"
done
exit "$status"
