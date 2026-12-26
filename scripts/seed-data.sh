#!/usr/bin/env bash
set -euo pipefail

# =============================================================================
# Tomato Live — Actor Seeding Script (M10 Step 41)
# Creates actors through POST /api/eval/actors (requires EVAL_HOOKS_ENABLED=true)
# =============================================================================

BASE_URL="${BASE_URL:-http://localhost:8080}"
RIDERS="${RIDERS:-100}"
RESTAURANTS="${RESTAURANTS:-10}"
CUSTOMERS="${CUSTOMERS:-40}"
RIDER_CAPACITY="${RIDER_CAPACITY:-2}"
NEAR_LAT="${NEAR_LAT:-28.6139}"
NEAR_LNG="${NEAR_LNG:-77.2090}"
OUTPUT_FILE="${OUTPUT_FILE:-scripts/.seeded-actors.json}"

echo "[seed-data] Seeding riders=${RIDERS}, restaurants=${RESTAURANTS}, customers=${CUSTOMERS} (capacity=${RIDER_CAPACITY}) at ${BASE_URL}/api/eval/actors"

PAYLOAD=$(cat <<EOF
{
  "riders": ${RIDERS},
  "restaurants": ${RESTAURANTS},
  "customers": ${CUSTOMERS},
  "near": {"lat": ${NEAR_LAT}, "lng": ${NEAR_LNG}},
  "rider_capacity": ${RIDER_CAPACITY}
}
EOF
)

HTTP_CODE=$(curl -sS -o "${OUTPUT_FILE}" -w "%{http_code}" \
  -X POST "${BASE_URL}/api/eval/actors" \
  -H "Content-Type: application/json" \
  -d "${PAYLOAD}")

if [ "${HTTP_CODE}" != "200" ]; then
  echo "[seed-data] ERROR: /api/eval/actors returned HTTP ${HTTP_CODE}"
  cat "${OUTPUT_FILE}" || true
  rm -f "${OUTPUT_FILE}"
  exit 1
fi

echo "[seed-data] Seeded actors saved to ${OUTPUT_FILE}"
