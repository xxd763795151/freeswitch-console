#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
APP_HOME="$(cd -- "${SCRIPT_DIR}/.." && pwd)"

APP_NAME="freeswitch-console"
PID_FILE="${PID_FILE:-${APP_HOME}/${APP_NAME}.pid}"
LOG_DIR="${APP_HOME}/logs"
CONSOLE_LOG="${LOG_DIR}/console.out"
JAVA_OPTS="${JAVA_OPTS:--Xms256m -Xmx512m -Dfile.encoding=UTF-8}"
CONSOLE_LOG_THRESHOLD="${CONSOLE_LOG_THRESHOLD:-ERROR}"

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

if [[ -n "${JAVA_HOME:-}" ]]; then
    JAVA_CMD="${JAVA_HOME}/bin/java"
    if [[ ! -x "${JAVA_CMD}" ]]; then
        echo "[ERROR] JAVA_HOME is set to '${JAVA_HOME}', but '${JAVA_CMD}' is not executable." >&2
        exit 1
    fi
else
    if ! JAVA_CMD="$(command -v java 2>/dev/null)"; then
        echo "[ERROR] Java 21+ is required, but 'java' was not found in PATH and JAVA_HOME is not set." >&2
        exit 1
    fi
fi

JAVA_VERSION_OUTPUT="$("${JAVA_CMD}" -version 2>&1 || true)"
JAVA_VERSION_LINE="$(printf '%s\n' "${JAVA_VERSION_OUTPUT}" | grep -E 'version "' | head -n 1 || true)"
JAVA_MAJOR="$(printf '%s\n' "${JAVA_VERSION_LINE}" | sed -E 's/.*version "([0-9]+).*/\1/')"

if ! [[ "${JAVA_MAJOR}" =~ ^[0-9]+$ ]]; then
    echo "[ERROR] Unable to determine Java version from '${JAVA_CMD}'. Java 21+ is required." >&2
    exit 1
fi

if [[ "${JAVA_MAJOR}" -lt 21 ]]; then
    echo "[ERROR] Java 21+ is required, but found Java ${JAVA_MAJOR} at '${JAVA_CMD}'." >&2
    exit 1
fi

shopt -s nullglob
JARS=("${APP_HOME}"/lib/freeswitch-console-*.jar)
shopt -u nullglob

if [[ ${#JARS[@]} -eq 0 ]]; then
    echo "[ERROR] No JAR matching '${APP_HOME}/lib/freeswitch-console-*.jar' was found." >&2
    exit 1
fi
if [[ ${#JARS[@]} -gt 1 ]]; then
    echo "[ERROR] Multiple JARs matched '${APP_HOME}/lib/freeswitch-console-*.jar'. Keep only one release JAR in lib/." >&2
    exit 1
fi
JAR_FILE="${JARS[0]}"

if [[ -f "${PID_FILE}" ]]; then
    EXISTING_PID="$(tr -d '[:space:]' < "${PID_FILE}" || true)"
    if is_running_app_pid "${EXISTING_PID}"; then
        echo "[INFO] ${APP_NAME} is already running (PID: ${EXISTING_PID})."
        exit 0
    fi
    echo "[WARN] Removing stale PID file: ${PID_FILE}"
    rm -f "${PID_FILE}"
fi

mkdir -p "${LOG_DIR}"
cd "${APP_HOME}"

read -r -a JAVA_OPTS_ARR <<< "${JAVA_OPTS}"

nohup "${JAVA_CMD}" "${JAVA_OPTS_ARR[@]}" \
    -Dlogging.threshold.console="${CONSOLE_LOG_THRESHOLD}" \
    -jar "${JAR_FILE}" "$@" > "${CONSOLE_LOG}" 2>&1 < /dev/null &

PID=$!
echo "${PID}" > "${PID_FILE}"

for _ in 1 2; do
    sleep 1
    if ! kill -0 "${PID}" 2>/dev/null; then
        rm -f "${PID_FILE}"
        echo "[ERROR] ${APP_NAME} exited unexpectedly during startup." >&2
        if [[ -f "${CONSOLE_LOG}" ]]; then
            echo "[ERROR] Last 20 lines of ${CONSOLE_LOG}:" >&2
            tail -n 20 "${CONSOLE_LOG}" >&2 || true
        fi
        exit 1
    fi
done

echo "[INFO] ${APP_NAME} started (PID: ${PID})."
echo "[INFO] Application log: ${LOG_DIR}/fsconsole.log"
echo "[INFO] Console output : ${CONSOLE_LOG}"
