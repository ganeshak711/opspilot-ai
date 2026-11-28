#!/bin/bash
echo "[RECOVER] Disabling slow DB mode..."
curl -s -X POST http://localhost:8080/admin/slow-mode \
     -H 'Content-Type: application/json' -d '{"enabled": false}'
echo "[RECOVER] Done. Alerts should resolve in ~2 minutes."
