#!/usr/bin/env bash
# Existing exceptions are capped at their reviewed size; never allow new debt or growth.
set -euo pipefail
cd "$(dirname "$0")/.."
export LC_ALL=C
baseline=config/code-standards-baseline.txt
seen=$(mktemp)
trap 'rm -f -- "$seen"' EXIT
failed=0
while IFS= read -r file; do
  count=$(wc -l < "$file")
  cap=$(awk -v f="$file" '$2 == f {print $1}' "$baseline")
  if (( count > 300 )); then
    printf '%s\n' "$file" >> "$seen"
    if (( count > ${cap:-300} )); then
      printf '%s has %s lines; maximum %s\n' "$file" "$count" "${cap:-300}" >&2
      failed=1
    fi
  fi
  if grep -qE '[]A-Za-z0-9_)>}`]!!' "$file"; then
    printf '%s uses a non-null assertion\n' "$file" >&2
    failed=1
  fi
done < <(find app/src/main core/src/main ml/src/main pipeline/src/main -name '*.kt' | sort)
diff -u <(awk '{print $2}' "$baseline" | sort) "$seen" || failed=1
exit "$failed"
