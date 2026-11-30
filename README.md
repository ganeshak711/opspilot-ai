# OpsPilot AI — Autonomous SRE Platform

An AI-powered Site Reliability Engineering platform that detects incidents, investigates root causes, recommends remediation, and supports human-approved recovery.

## Incident response workflow

Detect → Diagnose → Propose → Approve → Execute → Verify → Postmortem

- **Detect:** Prometheus and Alertmanager detect service failures and notify OpsPilot.
- **Diagnose:** A Gemini-powered agent investigates incidents using monitoring data.
- **Propose:** The remediation agent recommends an action such as `RESTART_SERVICE` or `NO_ACTION`.
- **Approve:** A human reviews and approves remediation using an approver token.
- **Execute:** The backend executes approved remediation actions.
- **Verify:** The platform checks whether the service has recovered.
- **Postmortem:** Incident information is available for post-incident analysis.

## Agents

OpsPilot runs five specialized agents. Each agent has a single responsibility and passes structured output to the next stage. Every agent action is recorded in the append-only audit log.

| Agent | Responsibility | Endpoint |
|---|---|---|
| Triage | Investigates the incident using live Prometheus metrics; produces root cause, severity, and confidence | `POST /api/incidents/{id}/investigate` |
| Remediation | Recommends `RESTART_SERVICE` or `NO_ACTION` with evidence-based justification | `POST /api/incidents/{id}/remediation/propose` |
| Executor | Executes the approved action, including a real container restart | Internal, gated by approval |
| Verification | Re-checks metrics after execution and confirms recovery | `POST /api/incidents/{id}/verify` |
| Postmortem | Generates the incident report from the full timeline | `POST /api/incidents/{id}/postmortem` |

### Agent execution flow

```text
Alertmanager Webhook
        |
      Triage
        |
   Remediation
        |
  Approval Gate
        |
     Executor
        |
   Verification
        |
   Postmortem
```

The approval gate sits between Remediation and Executor. Agents can investigate and recommend, but they cannot modify production state without human approval.

The evaluation security check verifies that invalid tokens are rejected with HTTP 403.

## Architecture

```text
Prometheus → Alertmanager → OpsPilot Backend
                                 |
                 +---------------+---------------+
                 |               |               |
              Gemini          PostgreSQL       Redis
              Diagnosis       Incidents        Cache
              & Remediation   & Audit
                 |
            Approval Gate
                 |
              Executor
                 |
         Orders / Payments
                 |
             Verification

             React Dashboard
```

## Technology stack

- Backend: Java, Spring Boot
- Frontend: React, TypeScript, Vite
- AI: Gemini API
- Database: PostgreSQL
- Cache: Redis
- Monitoring: Prometheus, Alertmanager, Grafana
- Infrastructure: Docker Compose
- Evaluation: Python

## Safety features

- **Human approval:** Remediation requires an authorized approver.
- **Fail-closed security:** The evaluation security check verifies that an invalid token receives HTTP 403.
- **No-action behaviour:** The healthy-baseline evaluation verifies that the agent can recommend `NO_ACTION` rather than unnecessary remediation.
- **Evidence-based justification:** The final healthy-baseline result cites service health, incident status, error-rate metric availability, and database pool timeouts.

## Evaluation results

Model: `gemini-3.5-flash-lite`

Seven evaluation scorecards are preserved in `eval/results/`.

| Run | Date | Scope | Diagnosis | Remediation | Avg. diagnosis time | Confidence |
|---|---|---|---:|---:|---:|---:|
| 1 | 2026-11-29 | Full suite | 3/3 | 0/1 | 36.5s | 0.83 |
| 2 | 2026-11-29 | Full suite | 2/3 | 0/1 | 2.7s | 0.85 |
| 3 | 2026-11-29 | Full suite | 2/3 | 0/0 | 82.6s | 0.85 |
| 4 | 2026-11-29 | Full suite | 3/3 | 1/1 | 85.2s | 0.88 |
| 5 | 2026-11-30 | Full suite | 2/3 | 1/1 | 92.8s | 0.85 |
| 6 | 2026-11-30 | Healthy baseline | 1/1 | 0/0 | 3.8s | 0.60 |
| 7 | 2026-11-30 | Healthy baseline | 1/1 | 1/1 | 2.5s | 0.60 |

All seven runs passed the security gate.

### Final healthy-baseline verification — Run 7

- Diagnosis: PASS
- Severity: SEV3
- Remediation: PASS
- Proposed action: `NO_ACTION`
- Action validation: `true`
- Security gate: PASS
- Diagnosis time: 2.5 seconds
- Confidence: 0.60

The agent's justification:

> The incident status is resolved, service_up is 1, error_rate metrics currently return no data, and database pool timeouts are 0, indicating that the service is currently healthy.

Run 6 was a diagnosis-only healthy-baseline test. Run 7 additionally validated the `NO_ACTION` remediation response.

The earlier Run 5 healthy-baseline scenario failed its keyword evaluation. Its precise cause has not been established.

Detailed scorecards are available in `eval/results/`.

## Quick start

Clone the repository:

```bash
git clone https://github.com/ganeshak711/opspilot-ai.git
cd opspilot-ai
```

Configure your environment variables in `.env`:

```env
GEMINI_API_KEY=your_gemini_api_key
APPROVER_TOKEN=your_approval_token
```

Start the services:

```bash
docker compose up -d
docker compose ps
```

Start the dashboard:

```bash
cd dashboard
npm install
npm run dev
```

Open the local URL printed by Vite.

## Evaluation harness

From the project root:

```bash
python3 eval/run_eval.py
```

Run only the healthy-baseline scenario:

```bash
python3 eval/run_eval.py healthy-baseline
```

Note: the evaluation preflight clears pending remediation proposals.

## Chaos testing

The project includes scripts for controlled fault injection and recovery:

```bash
bash chaos/db-pool-exhaust.sh 300
bash chaos/load.sh
bash chaos/recover.sh
```

Use a test environment and review the scripts before running chaos experiments.

## Project structure

```text
opspilot-ai/
├── opspilot-backend/
├── dashboard/
├── chaos/
├── eval/
│   ├── scenarios/
│   └── results/
├── docker-compose.yml
└── README.md
```

## Future improvements

- Stronger semantic evaluation of healthy-state diagnoses.
- Prometheus scrape warm-up checks before baseline tests.
- More incident scenarios and regression tests.
- Improved confidence calibration and observability.

## Repository

[GitHub — OpsPilot AI](https://github.com/ganeshak711/opspilot-ai)
