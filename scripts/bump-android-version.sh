#!/usr/bin/env bash
set -euo pipefail

# Increments android-app/version.properties VERSION_CODE monotonically (never reused)
# and optionally sets VERSION_NAME using strict SemVer validation (MAJOR.MINOR.PATCH,
# no leading zeros on numeric components).

VERSION_FILE="${VERSION_FILE:-android-app/version.properties}"
SEMVER_REGEX='^(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)$'
POSITIVE_INT_REGEX='^[1-9][0-9]*$'
MAX_VERSION_CODE=2147483647

# Overflow-safe comparison for canonical non-negative integer strings (no leading zeros).
# Prints -1 if a < b, 0 if a == b, 1 if a > b.
compare_uint() {
  local LC_ALL=C
  local a="$1"
  local b="$2"
  if [[ "${a}" == "${b}" ]]; then
    echo "0"
  elif (( ${#a} < ${#b} )); then
    echo "-1"
  elif (( ${#a} > ${#b} )); then
    echo "1"
  elif [[ "${a}" < "${b}" ]]; then
    echo "-1"
  else
    echo "1"
  fi
}

if (( $# > 1 )); then
  echo "ERROR: Expected at most 1 argument (optional VERSION_NAME), got $#." >&2
  exit 1
fi

REQUESTED_VERSION_NAME="${1:-}"

if [[ ! -f "${VERSION_FILE}" || ! -r "${VERSION_FILE}" ]]; then
  echo "ERROR: ${VERSION_FILE} not found or not readable." >&2
  exit 1
fi

CODE_COUNT="$(grep -c '^VERSION_CODE=' "${VERSION_FILE}" || true)"
if [[ "${CODE_COUNT}" != "1" ]]; then
  echo "ERROR: Expected VERSION_CODE to exist exactly once in ${VERSION_FILE}, found ${CODE_COUNT}." >&2
  exit 1
fi

NAME_COUNT="$(grep -c '^VERSION_NAME=' "${VERSION_FILE}" || true)"
if [[ "${NAME_COUNT}" != "1" ]]; then
  echo "ERROR: Expected VERSION_NAME to exist exactly once in ${VERSION_FILE}, found ${NAME_COUNT}." >&2
  exit 1
fi

CURRENT_CODE="$(grep '^VERSION_CODE=' "${VERSION_FILE}" | cut -d'=' -f2- | tr -d '\r')"
CURRENT_NAME="$(grep '^VERSION_NAME=' "${VERSION_FILE}" | cut -d'=' -f2- | tr -d '\r')"

if ! [[ "${CURRENT_CODE}" =~ ${POSITIVE_INT_REGEX} ]]; then
  echo "ERROR: Invalid current VERSION_CODE '${CURRENT_CODE}'. Must be a positive integer without leading zeros." >&2
  exit 1
fi

if (( ${#CURRENT_CODE} > 10 || CURRENT_CODE >= MAX_VERSION_CODE )); then
  echo "ERROR: Current VERSION_CODE '${CURRENT_CODE}' cannot be incremented safely (must be < ${MAX_VERSION_CODE})." >&2
  exit 1
fi

if ! [[ "${CURRENT_NAME}" =~ ${SEMVER_REGEX} ]]; then
  echo "ERROR: Invalid current VERSION_NAME '${CURRENT_NAME}'. Must follow strict MAJOR.MINOR.PATCH without leading zeros." >&2
  exit 1
fi

if [[ -n "${REQUESTED_VERSION_NAME}" ]]; then
  if ! [[ "${REQUESTED_VERSION_NAME}" =~ ${SEMVER_REGEX} ]]; then
    echo "ERROR: Requested VERSION_NAME '${REQUESTED_VERSION_NAME}' must follow strict MAJOR.MINOR.PATCH without leading zeros (e.g. 1.0.1, 1.1.0, 2.0.0)." >&2
    exit 1
  fi

  IFS='.' read -r cur_major cur_minor cur_patch <<< "${CURRENT_NAME}"
  IFS='.' read -r req_major req_minor req_patch <<< "${REQUESTED_VERSION_NAME}"

  cmp_result=0
  for pair in "${req_major}:${cur_major}" "${req_minor}:${cur_minor}" "${req_patch}:${cur_patch}"; do
    req_part="${pair%%:*}"
    cur_part="${pair#*:}"
    cmp_result="$(compare_uint "${req_part}" "${cur_part}")"
    if [[ "${cmp_result}" != "0" ]]; then
      break
    fi
  done

  if [[ "${cmp_result}" == "-1" ]]; then
    echo "ERROR: Requested VERSION_NAME '${REQUESTED_VERSION_NAME}' is lower than current VERSION_NAME '${CURRENT_NAME}'. Rollback is not allowed." >&2
    exit 1
  fi

  NEXT_NAME="${REQUESTED_VERSION_NAME}"
else
  NEXT_NAME="${CURRENT_NAME}"
fi

NEXT_CODE=$(( CURRENT_CODE + 1 ))
if (( NEXT_CODE != CURRENT_CODE + 1 )); then
  echo "ERROR: VERSION_CODE increment check failed (${CURRENT_CODE} -> ${NEXT_CODE})." >&2
  exit 1
fi

TMP_FILE="$(mktemp "$(dirname "${VERSION_FILE}")/.version.properties.tmp.XXXXXX")"
trap 'rm -f "${TMP_FILE}"' EXIT

cat > "${TMP_FILE}" <<EOF
# Single source of truth for GIGAPOWERBMS Android versioning.
# Increment VERSION_CODE monotonically on every published release; never reuse a published value.
# Update VERSION_NAME manually using semantic versioning (e.g. 1.0.0, 1.0.1, 1.1.0, 2.0.0).
VERSION_CODE=${NEXT_CODE}
VERSION_NAME=${NEXT_NAME}
EOF

mv -f "${TMP_FILE}" "${VERSION_FILE}"
trap - EXIT

echo "Updated ${VERSION_FILE}: VERSION_CODE ${CURRENT_CODE} -> ${NEXT_CODE}, VERSION_NAME ${CURRENT_NAME} -> ${NEXT_NAME}"
