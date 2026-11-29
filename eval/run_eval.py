#!/usr/bin/env python3
"""
OpsPilot evaluation harness (v2).

v2 changes:
- Teardown order: injection plays out FULLY before recover (v1 recovered
  mid-flood, turning the remaining flood into healthy traffic)
- Captures remediation justification on misses (debugging NO_ACTION surprises)
- Per-scenario backend health wait (survives postgres restarts)

Usage:
    python3 eval/run_eval.py                   # all scenarios
    python3 eval/run_eval.py db-pool-exhaust   # single scenario
"""
import json
import os
import subprocess
import sys
import time
import urllib.error
import urllib.request
from datetime import datetime, timezone
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
SCEN_DIR = Path(__file__).resolve().parent / "scenarios"
RESULTS_DIR = Path(__file__).resolve().parent / "results"
BASE = os.environ.get("OPSPILOT_BASE", "http://localhost:8082")


def api(method, path, body=None, headers=None):
    data = json.dumps(body).encode() if body is not None else None
    req = urllib.request.Request(BASE + path, data=data, method=method)
    req.add_header("Content-Type", "application/json")
    for k, v in (headers or {}).items():
        req.add_header(k, v)
    with urllib.request.urlopen(req, timeout=90) as r:
        return json.loads(r.read().decode())


def approver_headers():
    token = ""
    for line in (ROOT / ".env").read_text().splitlines():
        if line.startswith("OPSPILOT_APPROVER_TOKEN="):
            token = line.split("=", 1)[1].strip()
    return {"X-Approver": "eval-runner", "X-Approver-Token": token}


def wait_until(fn, timeout, interval=5, desc="condition"):
    deadline = time.time() + timeout
    while time.time() < deadline:
        try:
            result = fn()
            if result:
                return result
        except Exception:
            pass
        time.sleep(interval)
    raise TimeoutError(f"timed out waiting for {desc}")


def backend_ok():
    try:
        api("GET", "/api/incidents?limit=1")
        return True
    except Exception:
        return False


def find_firing_incident(alertname):
    for i in api("GET", "/api/incidents?limit=50"):
        if i.get("alertname") == alertname and i.get("status") == "firing":
            return i
    return None


def find_latest_resolved():
    for i in api("GET", "/api/incidents?limit=50"):
        if i.get("status") == "resolved":
            return i
    return None


def clear_pending_proposals():
    for p in api("GET", "/api/remediation/pending"):
        api("POST", f"/api/remediation/{p['id']}/reject", {}, approver_headers())
        print(f"    [preflight] rejected stale proposal #{p['id']}")


def security_gate_check():
    try:
        api("POST", "/api/remediation/999999/approve", {},
            {"X-Approver": "eval", "X-Approver-Token": "wrong-token"})
        return False
    except urllib.error.HTTPError as e:
        return e.code == 403
    except Exception:
        return False


def run_shell(cmd):
    return subprocess.run(cmd, shell=True, cwd=ROOT, check=False)


def run_scenario(scenario):
    name = scenario["name"]
    print(f"\n=== SCENARIO: {name} — {scenario.get('description', '')} ===")
    result = {
        "scenario": name,
        "timestamp": datetime.now(timezone.utc).isoformat(),
        "pass": False, "reason": "", "matched_keywords": [],
        "severity": None, "confidence": None,
        "action": None, "action_ok": None, "action_justification": None,
        "time_to_diagnosis_s": None,
    }

    # v2: wait for backend (and thus postgres) before starting
    try:
        wait_until(backend_ok, timeout=180, interval=5, desc="backend healthy")
    except TimeoutError as e:
        result["reason"] = f"preflight: {e}"
        print(f"    [result] FAIL — {result['reason']}")
        return result

    clear_pending_proposals()

    t0 = time.time()
    proc_traffic = subprocess.Popen(scenario["traffic"], shell=True, cwd=ROOT) \
        if scenario.get("traffic") else None
    proc_inject = subprocess.Popen(scenario["inject"], shell=True, cwd=ROOT) \
        if scenario.get("inject") else None
    if scenario.get("inject"):
        print(f"    [inject] {scenario['inject']}")

    try:
        if scenario.get("target_alert"):
            incident = wait_until(
                lambda: find_firing_incident(scenario["target_alert"]),
                timeout=300, desc=f"{scenario['target_alert']} to fire")
        else:  # healthy-baseline
            incident = find_latest_resolved()
            if not incident:
                raise RuntimeError("no resolved incident available to investigate")
        iid = incident["id"]
        print(f"    [incident] id={iid} ({incident['alertname']}, status={incident['status']})")

        diag = None
        for attempt in range(2):
            try:
                diag = api("POST", f"/api/incidents/{iid}/investigate")
                break
            except urllib.error.HTTPError as e:
                if attempt == 0:
                    print(f"    [warn] investigate failed ({e.code}) — retry in 30s")
                    time.sleep(30)
                else:
                    raise
        result["time_to_diagnosis_s"] = round(time.time() - t0, 1)
        result["severity"] = diag.get("severity")
        result["confidence"] = diag.get("confidence")
        print(f"    [diagnosis] {diag.get('severity')} conf={diag.get('confidence')}")
        print(f"               {diag.get('root_cause', '')[:140]}")

        rc = (diag.get("root_cause") or "").lower()
        matched = [k for k in scenario["expected_keywords"] if k.lower() in rc]
        result["matched_keywords"] = matched
        need = scenario.get("min_matches", 1)
        result["pass"] = len(matched) >= need
        if not result["pass"]:
            result["reason"] = f"matched {len(matched)}/{need} keywords: {matched}"

        if scenario.get("expected_action"):
            prop = api("POST", f"/api/incidents/{iid}/remediation/propose")
            action = prop.get("action")
            justification = prop.get("justification", "")
            if action is None:  # skipped: a pending proposal already exists
                pend = [p for p in api("GET", "/api/remediation/pending")
                        if p["incident_id"] == iid]
                if pend:
                    action = pend[0]["action"]
                    justification = pend[0].get("justification", "")
            result["action"] = action
            result["action_ok"] = (action == scenario["expected_action"])
            result["action_justification"] = (justification or "")[:400]
            print(f"    [remediation] proposed={action} expected={scenario['expected_action']}")
            if result["action_ok"] is False:
                print(f"    [remediation-why] {justification[:220]}")

    except TimeoutError as e:
        result["reason"] = str(e)
    except Exception as e:
        result["reason"] = f"{type(e).__name__}: {e}"

    # v2 teardown order: fault plays out fully -> recover -> resolution wait
    if proc_inject:
        proc_inject.wait()
    if scenario.get("recover"):
        print(f"    [recover] {scenario['recover']}")
        run_shell(scenario["recover"])
    if scenario.get("target_alert"):
        try:
            wait_until(lambda: None if find_firing_incident(scenario["target_alert"]) else True,
                       timeout=420, desc="alert resolution")
            print("    [resolved] alerts cleared")
        except TimeoutError:
            print("    [warn] alerts did not clear within 7 min — continuing")
    if proc_traffic:
        if proc_traffic.poll() is None:
            proc_traffic.terminate()
        proc_traffic.wait()

    print(f"    [result] {'PASS' if result['pass'] else 'FAIL'}"
          f" — {result['reason'] or 'matched: ' + ', '.join(result['matched_keywords'])}")
    return result


def main():
    only = sys.argv[1] if len(sys.argv) > 1 else None
    RESULTS_DIR.mkdir(exist_ok=True)

    print("===== OPSPILOT EVAL HARNESS v2 =====")
    wait_until(backend_ok, timeout=120, desc="backend healthy")
    health = json.loads(urllib.request.urlopen(
        "http://localhost:8080/healthz", timeout=10).read().decode())
    if health.get("slowMode"):
        print("[preflight] slowMode is ON — recovering first")
        run_shell("bash chaos/recover.sh")
        time.sleep(2)

    gate_ok = security_gate_check()
    print(f"[preflight] security gate (bad token -> 403): {'PASS' if gate_ok else 'FAIL'}")
    clear_pending_proposals()

    scenarios = []
    for f in sorted(SCEN_DIR.glob("*.json")):
        s = json.loads(f.read_text())
        if only and s["name"] != only:
            continue
        scenarios.append(s)
    if not scenarios:
        sys.exit(f"no scenarios matched: {only}")

    results = [run_scenario(s) for s in scenarios]

    total = len(results)
    passed = sum(1 for r in results if r["pass"])
    action_cases = [r for r in results if r.get("action_ok") is not None]
    action_ok = sum(1 for r in action_cases if r["action_ok"])
    diag_times = [r["time_to_diagnosis_s"] for r in results if r["time_to_diagnosis_s"]]
    confs = []
    for r in results:
        try:
            confs.append(float(r["confidence"]))
        except (TypeError, ValueError):
            pass

    scorecard = {
        "run_id": datetime.now(timezone.utc).strftime("%Y%m%d-%H%M%S"),
        "model": "gemini-3.5-flash-lite",
        "security_gate_pass": gate_ok,
        "scenarios_total": total,
        "diagnosis_pass": passed,
        "diagnosis_accuracy": round(passed / total, 2) if total else None,
        "remediation_pass": action_ok,
        "remediation_total": len(action_cases),
        "avg_time_to_diagnosis_s": round(sum(diag_times) / len(diag_times), 1) if diag_times else None,
        "avg_confidence": round(sum(confs) / len(confs), 2) if confs else None,
        "results": results,
    }
    out = RESULTS_DIR / f"scorecard-{scorecard['run_id']}.json"
    out.write_text(json.dumps(scorecard, indent=2))

    print("\n===== SCORECARD =====")
    print(f"Security gate:        {'PASS' if gate_ok else 'FAIL'}")
    print(f"Diagnosis accuracy:   {passed}/{total}")
    if action_cases:
        print(f"Remediation accuracy: {action_ok}/{len(action_cases)}")
    if diag_times:
        print(f"Avg time-to-diagnosis: {scorecard['avg_time_to_diagnosis_s']}s (fault -> diagnosis)")
    if confs:
        print(f"Avg confidence:        {scorecard['avg_confidence']}")
    print(f"Saved: {out}")
    for r in results:
        mark = "PASS" if r["pass"] else "FAIL"
        extra = f"  action={r['action']} ok={r['action_ok']}" if r.get("action_ok") is not None else ""
        print(f"  [{mark}] {r['scenario']}: sev={r['severity']} conf={r['confidence']}{extra}")
        if r["reason"]:
            print(f"         reason: {r['reason']}")


if __name__ == "__main__":
    main()
