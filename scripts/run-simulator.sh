#!/usr/bin/env bash
set -euo pipefail

# =============================================================================
# Tomato Live — End-to-End Simulator Runner (M10 Step 41)
# Requires:
#   - Running Tomato Live backend with EVAL_HOOKS_ENABLED=true
#   - PAYMENT_WEBHOOK_SECRET matching the running backend
#   - curl + python3
# =============================================================================

BASE_URL="${BASE_URL:-http://localhost:8080}"
ACTORS_FILE="${ACTORS_FILE:-scripts/.seeded-actors.json}"
RIDERS="${RIDERS:-100}"
RESTAURANTS="${RESTAURANTS:-10}"
CUSTOMERS="${CUSTOMERS:-40}"
RIDER_CAPACITY="${RIDER_CAPACITY:-2}"
ORDERS="${ORDERS:-200}"
IGNORE_OFFERS="${IGNORE_OFFERS:-10}"

if [ -z "${PAYMENT_WEBHOOK_SECRET:-}" ]; then
  echo "ERROR: Export PAYMENT_WEBHOOK_SECRET matching the running backend before running this simulator."
  exit 1
fi

BASE_URL="${BASE_URL}" \
RIDERS="${RIDERS}" \
RESTAURANTS="${RESTAURANTS}" \
CUSTOMERS="${CUSTOMERS}" \
RIDER_CAPACITY="${RIDER_CAPACITY}" \
OUTPUT_FILE="${ACTORS_FILE}" \
bash scripts/seed-data.sh

PYTHON_BIN="${PYTHON_BIN:-python3}"
if ! command -v "${PYTHON_BIN}" >/dev/null 2>&1; then
  PYTHON_BIN="python"
fi

"${PYTHON_BIN}" scripts/simulator.py \
  --base-url "${BASE_URL}" \
  --actors-file "${ACTORS_FILE}" \
  --orders "${ORDERS}" \
  --ignore-offers "${IGNORE_OFFERS}"
