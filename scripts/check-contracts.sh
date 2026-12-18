#!/usr/bin/env bash
# Cross-file consistency check. Catches the class of mistake that leaves strays: a link to an ADR that was
# renamed, an import of a symbol that was deleted, a probe the docs do not mention, a slot nothing describes.
#
#   ./scripts/check-contracts.sh
#
# Runs in CI beside detekt. Exits non-zero on any finding.
set -euo pipefail
cd "$(dirname "$0")/.."

findings=0
fail() { printf '  %s\n' "$1"; findings=$((findings + 1)); }

echo 'ADR links'
while IFS= read -r ref; do
  [ -f "docs/adr/$ref" ] || fail "docs reference docs/adr/$ref, which does not exist"
done < <(grep -rhoE "\((\.\./)*adr/[0-9]{4}-[a-z0-9-]+\.md\)" . --include='*.md' 2>/dev/null \
           | sed 's|[()]||g; s|^\(\.\./\)*adr/||' | sort -u)

echo 'ADR numbering'
prev=0
for f in docs/adr/[0-9][0-9][0-9][0-9]-*.md; do
  n=$(basename "$f" | cut -c1-4 | sed 's/^0*//'); n=${n:-0}
  [ "$n" -eq $((prev + 1)) ] || fail "ADR numbering jumps: expected $(printf '%04d' $((prev + 1))), found $(basename "$f")"
  prev=$n
done

echo 'Kotlin imports'
# A Kotlin extension imports the identifier after the receiver, e.g. List<Uri>.validatedAudioFiles.
decls="$(grep -rhE '^[[:space:]]*(data |sealed |value |abstract |open |enum |annotation |internal |private |public |suspend |inline |const |fun )*(class|interface|object|fun|val|typealias) [A-Za-z_][A-Za-z0-9_]*' \
          --include='*.kt' --exclude-dir=llama.cpp core/src pipeline/src ml/src app/src 2>/dev/null \
          | sed -E 's/^[[:space:]]+//; s/^((internal |private |public |suspend |inline )*(fun|val) )([A-Za-z_][A-Za-z0-9_]*(<[^>]*>)?[?]?[.])+/\1/' \
          | grep -oE '((fun )?interface|class|object|fun|val|typealias) [A-Za-z_][A-Za-z0-9_]*' \
          | awk '{print $NF}' | sort -u)"
while IFS= read -r imp; do
  case "$imp" in com.kiku.app.R|com.kiku.app.BuildConfig) continue ;; esac
  sym="${imp##*.}"
  # Do not use grep -q: an early match can SIGPIPE printf under pipefail and falsely report a missing symbol.
  printf '%s\n' "$decls" | grep -x "$sym" >/dev/null || fail "import $imp: no declaration named $sym in the tree"
done < <(grep -rhE '^import com\.kiku\.' --include='*.kt' --exclude-dir=llama.cpp core/src pipeline/src ml/src app/src 2>/dev/null | sed 's/^import //' | sort -u)

echo 'Probes documented'
while IFS= read -r probe; do
  grep -q "\`$probe\`" docs/design/android-api-contracts.md || fail "probe '$probe' is not named in docs/design/android-api-contracts.md"
done < <(grep -rhoE 'record\("[a-z0-9-]+"' app/src/androidTest 2>/dev/null | sed 's/record("//; s/"//' | sort -u)

echo 'Slots documented'
for slot in $(grep -oE '^enum class SlotName \{' -A 12 core/src/main/java/com/kiku/core/Deliverable.kt >/dev/null 2>&1; \
              sed -n '/^enum class SlotName/,/^}/p' core/src/main/java/com/kiku/core/Deliverable.kt \
              | grep -oE '\b[A-Z][A-Z_]+\b' | grep -v 'SlotName' | sort -u); do
  grep -rq "$slot" docs --include='*.md' || fail "slot $slot appears in no document"
done

echo 'Standards'
./scripts/check-code-standards.sh || fail "code standards check failed"

echo 'Stray artefacts'
for pattern in '*.part' '*.tmp' '*.bak' '*.orig'; do
  while IFS= read -r stray; do
    case "$stray" in ./docs/*|./scripts/*) continue ;; esac
    fail "stray file in the tree: $stray"
  done < <(find . -name "$pattern" -not -path './.git/*' 2>/dev/null)
done

echo
if [ "$findings" -eq 0 ]; then
  echo 'contracts OK'
else
  printf '%s finding(s)\n' "$findings" >&2
  exit 1
fi
