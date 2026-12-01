#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
APP_HOME="$(cd -- "${SCRIPT_DIR}/.." && pwd)"

APP_NAME="freeswitch-console"
PID_FILE="${PID_FILE:-${APP_HOME}/${APP_NAME}.pid}"
STOP_TIMEOUT="${STOP_TIMEOUT:-30}"
FORCE=false

usage() {
    echo "Usage: $(basename "$0") [--force|-f]" >&2
}

while [[ $# -gt 0 ]]; do
    case "$1" in
        --force|-f)
            FORCE=true
            shift
            ;;
        --help|-h)
            usage
            exit 0
            ;;
        *)
            echo "[ERROR] Unknown option: $1" >&2
            usage
            exit 1
            ;;
    esac
done

if ! [[ "${STOP_TIMEOUT}" =~ ^[1-9][0-9]*$ ]]; then
    echo "[ERROR] STOP_TIMEOUT must be a positive integer, got '${STOP_TIMEOUT}'." >&2
    exit 1
fi

is_running_app_pid() {
    local pid="$1"
    if ! [[ "${pid}" =~ ^[0-9]+$ ]] || ! kill -0 "${pid}" 2>/dev/null; then
        return 1
    fi

    local cmdline=""
    if [[ -r "/proc/${pid}/cmdline" ]]; then
        cmdline="$(tr '\0' ' ' < "/proc/${pid}/cmdline" 2>/dev/null || true)"
    elif command -v ps >/dev/null 2>&1; then
        cmdline="$(ps -p "${pid}" -o args= 2>/dev/null || true)"
    fi

    if [[ -n "${cmdline}" ]]; then
        [[ "${cmdline}" == *"freeswitch-console-"*".jar"* ]]
        return $?
    fi
    return 0
}

if [[ ! -f "${PID_FILE}" ]]; then
    echo "[INFO] ${APP_NAME} is not running (PID file not found: ${PID_FILE})."
    exit 0
fi

PID="$(tr -d '[:space:]' < "${PID_FILE}" || true)"
if ! is_running_app_pid "${PID}"; then
    echo "[WARN] Process ${PID:-<empty>} is not a running ${APP_NAME} instance. Removing stale PID file."
    rm -f "${PID_FILE}"
    exit 0
fi

echo "[INFO] Stopping ${APP_NAME} (PID: ${PID})..."
kill -TERM "${PID}"

elapsed=0
while kill -0 "${PID}" 2>/dev/null; do
    if [[ "${elapsed}" -ge "${STOP_TIMEOUT}" ]]; then
        break
    fi
    sleep 1
    elapsed=$((elapsed + 1))
done

if ! kill -0 "${PID}" 2>/dev/null; then
    rm -f "${PID_FILE}"
    echo "[INFO] ${APP_NAME} stopped."
    exit 0
fi

if [[ "${FORCE}" == "true" ]]; then
    echo "[WARN] ${APP_NAME} (PID: ${PID}) did not stop within ${STOP_TIMEOUT}s. Sending SIGKILL..."
    kill -KILL "${PID}" 2>/dev/null || true
    for _ in 1 2 3 4 5; do
        if ! kill -0 "${PID}" 2>/dev/null; then
            rm -f "${PID_FILE}"
            echo "[INFO] ${APP_NAME} force stopped."
            exit 0
        fi
        sleep 1
    done
    echo "[ERROR] Failed to force stop ${APP_NAME} (PID: ${PID})." >&2
    exit 1
fi

echo "[ERROR] ${APP_NAME} (PID: ${PID}) did not stop within ${STOP_TIMEOUT}s." >&2
echo "[ERROR] Not sending SIGKILL automatically to protect embedded H2 database integrity." >&2
echo "[ERROR] Inspect logs or re-run with '--force' if you are certain you want to kill it." >&2
exit 1
