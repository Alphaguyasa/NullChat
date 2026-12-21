#!/usr/bin/env bash
# Secret scan: looks for real-looking keys (Supabase, Telegram, payment, cloud, private keys), not for words.
#   bash secret-scan.sh --staged          added lines of the staged diff (the pre-commit hook)
#   bash secret-scan.sh --range A..B      added lines between two commits (CI on a push or pull request)
#   bash secret-scan.sh --tree            every tracked file (a first look at an existing repo)
# A line that really must hold a match (a test fixture, a public demo key) ends with the marker  secret-scan: allow
# Exit 1 and one line per finding (file:line: kind) when something is found; the value itself is never printed.
set -uo pipefail
MODE=${1:---staged}
PATTERNS=(
  'jwt|eyJhbGciOi[A-Za-z0-9_-]{10,}\.eyJ[A-Za-z0-9_-]{10,}\.[A-Za-z0-9_-]{10,}'
  'supabase secret key|sb_secret_[A-Za-z0-9_-]{20,}'
  'stripe live key|sk_live_[0-9A-Za-z]{20,}'
  'chapa secret key|CHASECK(_TEST)?-[A-Za-z0-9]{16,}'
  'telegram bot token|[0-9]{8,10}:AA[A-Za-z0-9_-]{33}'
  'age secret key|AGE-SECRET-KEY-1[0-9A-Z]{58}'
  'private key block|-----BEGIN ([A-Z]+ )?PRIVATE KEY-----'
  'aws access key|AKIA[0-9A-Z]{16}'
  'github token|(ghp|gho|ghs|ghu)_[A-Za-z0-9]{36}|github_pat_[A-Za-z0-9_]{60,}'
  'google api key|AIza[0-9A-Za-z_-]{35}'
  'llm api key|(^|[^A-Za-z0-9_-])sk-(proj-|ant-)?[A-Za-z0-9_-]{32,}'
  'postgres url with password|postgres(ql)?://[^:/ ]+:[^@/ ]{6,}@'
)
ALL=$(printf '%s\n' "${PATTERNS[@]}" | cut -d'|' -f2- | paste -sd'|')

# lines to scan as "file<TAB>line<TAB>text"
added_lines() {  # reads a unified diff with -U0 on stdin
  awk '/^\+\+\+ /{f=substr($0,7); next} /^@@/{split($3,a,","); n=substr(a[1],2)+0; next}
       /^\+/{print f "\t" n "\t" substr($0,2); n++}'
}
case "$MODE" in
  --staged) LINES=$(git diff --cached -U0 --no-color --diff-filter=ACMR | added_lines) ;;
  --range)  LINES=$(git diff -U0 --no-color --diff-filter=ACMR "${2:?range}" | added_lines) ;;
  --tree)   LINES=$(git grep -nIE "$ALL" -- . ':!package-lock.json' ':!*.lock' 2>/dev/null | sed -E 's/^([^:]*):([0-9]+):/\1\t\2\t/') ;;
  *) echo "usage: secret-scan.sh --staged | --range A..B | --tree"; exit 2 ;;
esac

# One grep over all lines first: only lines that could match go through the per-pattern checks below.
LINES=$(printf '%s\n' "$LINES" | grep -E -- "$ALL" || true)

found=0
while IFS=$'\t' read -r file line text; do
  [ -z "${file:-}" ] && continue
  case "$text" in *"secret-scan: allow"*) continue ;; esac
  for p in "${PATTERNS[@]}"; do
    kind=${p%%|*}; re=${p#*|}
    if m=$(printf '%s' "$text" | grep -oE -- "$re"); then
      # word-like matches ("mask-then-fill-...") are not keys: keys mix upper case, lower case and digits
      case "$kind" in *key|*token) printf '%s' "$m" | grep -q '[A-Z]' && printf '%s' "$m" | grep -q '[a-z]' \
        && printf '%s' "$m" | grep -q '[0-9]' || [ "$kind" = "private key block" ] || [ "$kind" = "aws access key" ] \
        || [ "$kind" = "age secret key" ] || continue ;; esac
      echo "secret-scan: $file:$line: $kind"; found=1; break
    fi
  done
done <<< "$LINES"
if [ $found = 1 ]; then
  echo "secret-scan: remove the value (keys live in Supabase/Vercel/GitHub secrets), or mark a harmless fixture line with 'secret-scan: allow'."
  exit 1
fi
exit 0
