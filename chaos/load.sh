#!/bin/bash
# Gentle background traffic: ~2 req/s for DURATION seconds (default 300).
# Used by eval scenarios that need request flow for rate-based alerts.
DURATION=${1:-300}
echo "[LOAD] ${DURATION}s of background traffic (~2 req/s)"
END=$((SECONDS + DURATION))
while [ $SECONDS -lt $END ]; do
  curl -s -o /dev/null -X POST http://localhost:8080/orders \
       -H 'Content-Type: application/json' \
       -d '{"item":"eval","amount":1.00}'
  sleep 0.5
done
echo "[LOAD] done"
