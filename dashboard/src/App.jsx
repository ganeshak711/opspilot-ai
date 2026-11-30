import { useCallback, useEffect, useState } from "react";

const API = "http://localhost:8082";

async function get(path) {
  const r = await fetch(API + path);
  if (!r.ok) throw new Error(`HTTP ${r.status}`);
  return r.json();
}

async function post(path, headers = {}) {
  const r = await fetch(API + path, { method: "POST", headers });
  const body = await r.json().catch(() => ({}));
  if (!r.ok) throw new Error(body.error || `HTTP ${r.status}`);
  return body;
}

const STATUS_CLASS = {
  firing: "bad", NOT_RECOVERED: "bad", FAILED: "bad", SEV1: "bad",
  PENDING: "warn", SEV2: "warn",
  resolved: "good", APPROVED: "good", EXECUTED: "good", RECOVERED: "good",
};

const Chip = ({ label }) => (
  <span className={`chip ${STATUS_CLASS[label] || "neutral"}`}>{label}</span>
);

const parseMaybeJson = (text) => {
  try { return JSON.parse(text); } catch { return null; }
};

export default function App() {
  const [incidents, setIncidents] = useState([]);
  const [pending, setPending] = useState([]);
  const [selectedId, setSelectedId] = useState(null);
  const [detail, setDetail] = useState(null);
  const [approver, setApprover] = useState(localStorage.getItem("opspilot-approver") || "");
  const [token, setToken] = useState(localStorage.getItem("opspilot-token") || "");
  const [msg, setMsg] = useState(null);
  const [busy, setBusy] = useState(false);

  const say = (text, bad = false) => {
    setMsg({ text, bad });
    setTimeout(() => setMsg(null), 6000);
  };

  const refresh = useCallback(async () => {
    try {
      const [inc, pend] = await Promise.all([
        get("/api/incidents?limit=50"),
        get("/api/remediation/pending"),
      ]);
      setIncidents(inc);
      setPending(pend);
      if (selectedId == null && inc.length) setSelectedId(inc[0].id);
      if (selectedId != null) {
        const [triage, proposals, verifications, postmortems] = await Promise.all([
          get(`/api/incidents/${selectedId}/triage`),
          get(`/api/incidents/${selectedId}/proposals`),
          get(`/api/incidents/${selectedId}/verifications`),
          get(`/api/incidents/${selectedId}/postmortem`),
        ]);
        setDetail({ triage, proposals, verifications, postmortems });
      }
    } catch (e) {
      say(`backend unreachable (${e.message}) — is opspilot-backend up?`, true);
    }
  }, [selectedId]);

  useEffect(() => {
    refresh();
    const t = setInterval(refresh, 5000);
    return () => clearInterval(t);
  }, [refresh]);

  useEffect(() => {
    localStorage.setItem("opspilot-approver", approver);
    localStorage.setItem("opspilot-token", token);
  }, [approver, token]);

  const act = async (label, path) => {
    setBusy(true);
    try {
      await post(path);
      say(`${label} done`);
      await refresh();
    } catch (e) {
      say(`${label} failed: ${e.message}`, true);
    } finally {
      setBusy(false);
    }
  };

  const decide = async (id, decision) => {
    if (!approver || !token) { say("Set approver name and token first", true); return; }
    setBusy(true);
    try {
      const r = await post(`/api/remediation/${id}/${decision}`, {
        "X-Approver": approver,
        "X-Approver-Token": token,
      });
      say(decision === "approve"
        ? `Approved #${id} — ${r.status}${r.verification_scheduled ? " · verification scheduled" : ""}`
        : `Rejected #${id}`);
      await refresh();
    } catch (e) {
      say(`${decision} failed: ${e.message}`, true);
    } finally {
      setBusy(false);
    }
  };

  const incident = incidents.find((i) => i.id === selectedId);
  const latestTriage = detail?.triage?.[0];
  const latestVerification = detail?.verifications?.[0];
  const latestPostmortem = detail?.postmortems?.[0];
  const timeline = latestPostmortem ? parseMaybeJson(latestPostmortem.timeline) : null;

  return (
    <div className="app">
      <header>
        <h1>OpsPilot <span className="sub">AI SRE console</span></h1>
        <div className="approver">
          <input placeholder="approver name" value={approver}
                 onChange={(e) => setApprover(e.target.value)} />
          <input placeholder="approver token" type="password" value={token}
                 onChange={(e) => setToken(e.target.value)} />
          {pending.length > 0 && <span className="chip bad">{pending.length} awaiting approval</span>}
        </div>
      </header>
      {msg && <div className={`msg ${msg.bad ? "bad" : ""}`}>{msg.text}</div>}

      <div className="cols">
        <aside>
          <h2>Incidents</h2>
          {incidents.map((i) => (
            <button key={i.id}
                    className={`incident ${i.id === selectedId ? "sel" : ""}`}
                    onClick={() => setSelectedId(i.id)}>
              <div className="row"><strong>#{i.id} {i.alertname}</strong><Chip label={i.status} /></div>
              <div className="row sub">{i.application} · {i.severity} · {new Date(i.created_at).toLocaleTimeString()}</div>
            </button>
          ))}
        </aside>

        <main>
          {!incident && <p className="sub">Select an incident.</p>}
          {incident && (
            <>
              <h2>#{incident.id} {incident.alertname} <Chip label={incident.status} /></h2>
              <p className="sub">{incident.application} · {incident.summary}</p>

              <div className="actions">
                <button disabled={busy} onClick={() => act("Investigate", `/api/incidents/${incident.id}/investigate`)}>Investigate now</button>
                <button disabled={busy} onClick={() => act("Propose", `/api/incidents/${incident.id}/remediation/propose`)}>Propose remediation</button>
                <button disabled={busy} onClick={() => act("Verify", `/api/incidents/${incident.id}/verify`)}>Verify now</button>
                <button disabled={busy} onClick={() => act("Postmortem", `/api/incidents/${incident.id}/postmortem`)}>Write postmortem</button>
              </div>

              <section>
                <h3>AI diagnosis {latestTriage && <Chip label={latestTriage.severity} />}</h3>
                {latestTriage ? (
                  <div className="card">
                    <p><b>Root cause:</b> {latestTriage.root_cause}</p>
                    <p><b>Evidence:</b> {latestTriage.evidence}</p>
                    <p><b>Recommendations:</b> {latestTriage.recommendations}</p>
                    <p className="sub">confidence {latestTriage.confidence} · {latestTriage.model} · {new Date(latestTriage.created_at).toLocaleTimeString()}</p>
                  </div>
                ) : <p className="sub">No diagnosis yet.</p>}
              </section>

              <section>
                <h3>Remediation</h3>
                {detail?.proposals?.length ? detail.proposals.map((p) => (
                  <div key={p.id} className="card">
                    <div className="row"><b>#{p.id} {p.action} {p.target}</b><Chip label={p.status} /></div>
                    <p>{p.justification}</p>
                    {p.status === "PENDING" && (
                      <div className="row">
                        <button className="ok" disabled={busy} onClick={() => decide(p.id, "approve")}>Approve and execute</button>
                        <button disabled={busy} onClick={() => decide(p.id, "reject")}>Reject</button>
                      </div>
                    )}
                    {p.decided_by && (
                      <p className="sub">decided by {p.decided_by}
                        {p.execution_result ? ` · result: ${p.execution_result}` : ""}</p>
                    )}
                  </div>
                )) : <p className="sub">No proposals.</p>}
              </section>

              <section>
                <h3>Verification</h3>
                {latestVerification ? (
                  <div className="card">
                    <div className="row"><b>Outcome</b><Chip label={latestVerification.outcome} /></div>
                    <p>{latestVerification.evidence}</p>
                  </div>
                ) : <p className="sub">Not verified yet.</p>}
              </section>

              <section>
                <h3>Postmortem</h3>
                {latestPostmortem ? (
                  <div className="card">
                    <p><b>{latestPostmortem.title}</b> <Chip label={latestPostmortem.severity} /></p>
                    <p><b>Impact:</b> {latestPostmortem.impact}</p>
                    <p><b>Root cause:</b> {latestPostmortem.root_cause}</p>
                    <p><b>Resolution:</b> {latestPostmortem.resolution}</p>
                    {timeline?.length ? (
                      <ol className="timeline">
                        {timeline.map((t, n) => <li key={n}><span className="sub">{t.time}</span> — {t.event}</li>)}
                      </ol>
                    ) : null}
                  </div>
                ) : <p className="sub">No postmortem yet.</p>}
              </section>
            </>
          )}
        </main>
      </div>
    </div>
  );
}
