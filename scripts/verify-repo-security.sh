#!/usr/bin/env bash
set -euo pipefail

# Fails CI or pre-commit checks if signing keystores, private service accounts,
# genuine google-services.json, or raw secret tokens are tracked in Git.

FORBIDDEN_REGEX='(\.(jks|keystore|p12|pfx|pem|key)$|(^|/)google-services\.json$|service[-_]?account.*\.json$|firebase-adminsdk.*\.json$|keystore\.properties$|signing\.properties$)'

if git rev-parse --is-inside-work-tree >/dev/null 2>&1; then
  TRACKED_HITS="$(git ls-files | grep -iE "${FORBIDDEN_REGEX}" || true)"
  if [[ -n "${TRACKED_HITS}" ]]; then
    echo "ERROR: Forbidden sensitive files are tracked in Git:" >&2
    echo "${TRACKED_HITS}" >&2
    exit 1
  fi
  echo "Security check passed: no forbidden keystores or credential files tracked in Git."
else
  echo "NOTE: Not inside a git work tree; scanning workspace excluding node_modules/.git/backups."
  FS_HITS="$(find . -maxdepth 5 -not -path './node_modules/*' -not -path './.git/*' -not -path './backups/*' -not -path './dist/*' -type f | grep -iE "${FORBIDDEN_REGEX}" || true)"
  if [[ -n "${FS_HITS}" ]]; then
    echo "ERROR: Forbidden sensitive files found in workspace:" >&2
    echo "${FS_HITS}" >&2
    exit 1
  fi
  echo "Security check passed: no forbidden keystores or credential files found."
fi
