#!/bin/bash
set -e

DURATION=${1:-120}

echo "[CHAOS] Enabling slow DB mode..."
if ! curl -s --max-time 5 -X POST http://localhost:8080/admin/slow-mode \
     -H 'Content-Type: application/json' -d '{"enabled": true}'; then
  echo ""
  echo "[CHAOS] ERROR: orders-service unreachable at http://localhost:8080"
  echo "[CHAOS] The Docker stack is probably not running. Fix: docker compose up -d"
  exit 1
fi
echo ""

echo "[CHAOS] Sustained load for ${DURATION}s, 40 concurrent..."
echo "[CHAOS] Terminal will be quiet while it runs — that's the flood working."
rm -f /tmp/chaos-codes.txt
END=$((SECONDS + DURATION))
while [ $SECONDS -lt $END ]; do
  seq 1 40 | xargs -P 40 -I{} curl -s -o /dev/null -w "%{http_code}\n" \
       -X POST http://localhost:8080/orders \
       -H 'Content-Type: application/json' \
       -d '{"item":"widget","amount":9.99}' >> /tmp/chaos-codes.txt
done

echo "[CHAOS] Flood complete. Response code summary:"
sort /tmp/chaos-codes.txt | uniq -c

FIVES=$(grep -c '^5' /tmp/chaos-codes.txt || true)
TOTAL=$(wc -l < /tmp/chaos-codes.txt)
echo "[CHAOS] 5xx responses: $FIVES / $TOTAL"
if [ "$FIVES" -gt 0 ]; then
  echo "[CHAOS] Success — errors injected. Check Alertmanager at http://localhost:9093"
else
  echo "[CHAOS] WARNING: no 5xx responses. Chaos did not take effect — do not proceed."
  exit 1
fi
