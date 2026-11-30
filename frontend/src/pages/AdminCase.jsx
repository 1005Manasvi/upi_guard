import { useEffect, useState } from 'react';
import { Link, useParams } from 'react-router-dom';
import { api, formatTime } from '../api';
import { Priority } from './AdminQueue';

const rupees = (paise) => '₹' + (paise / 100).toLocaleString('en-IN', { minimumFractionDigits: 2 });

export default function AdminCase() {
  const { id } = useParams();
  const [c, setCase] = useState(null);
  const [error, setError] = useState('');

  useEffect(() => {
    setCase(null);
    api(`/admin/cases/${id}`).then(setCase, (err) => setError(err.message));
  }, [id]);

  if (error && !c) return <p className="error card">{error}</p>;
  if (!c) return <p className="muted">Loading…</p>;

  return (
    <div className="grid">
      <section className="card wide">
        <Link to={`/admin?status=${c.status}`} className="muted">← Queue</Link>
        <div className="row">
          <h2>Case #{c.id}: {c.headline}</h2>
          <span className={`pill ${c.status}`}>{c.status.replace('_', ' ')}</span>
        </div>
        <p className="muted">
          Priority <Priority value={c.priority} /> · opened {formatTime(c.createdAt)}
        </p>
      </section>

      {c.kind === 'TRANSACTION' ? <PaymentView tx={c.transaction} /> : <RingView ring={c.ring} upi={c.walletUpiIds} />}

      <Report c={c} onChange={setCase} />
      <Resolve c={c} onChange={setCase} />
    </div>
  );
}

function PaymentView({ tx }) {
  const reasons = Array.isArray(tx.reasons) ? tx.reasons : [];
  const max = Math.max(...reasons.map((r) => r.impact), 0.0001);
  return (
    <section className="card wide">
      <h3>Payment</h3>
      <dl className="facts">
        <dt>From</dt><dd>{tx.fromUpiId}</dd>
        <dt>To</dt><dd>{tx.toUpiId}</dd>
        <dt>Amount</dt><dd>₹{tx.amount}</dd>
        <dt>Status</dt><dd><span className={`pill ${tx.status}`}>{tx.status}</span></dd>
        <dt>Model</dt>
        <dd>
          {tx.fraudDecision ?? 'UNSCORED'}
          {tx.fraudScore != null && <> · score {tx.fraudScore.toFixed(3)}</>}
          {tx.modelVersion && <span className="muted"> · {tx.modelVersion}</span>}
        </dd>
        {tx.note && <><dt>Payer's note</dt><dd className="muted">{tx.note}</dd></>}
      </dl>

      <h3>Why the model flagged it</h3>
      {reasons.length === 0 ? (
        <p className="muted">No reasons recorded (the fraud service was unavailable, so the payment was flagged unscored).</p>
      ) : (
        <>
          <p className="muted small">Bar length = SHAP impact (push towards fraud, in log-odds), scaled to the strongest reason.</p>
          <ul className="shap">
            {reasons.map((r) => (
              <li key={r.feature}>
                <span className="msg">{r.message}</span>
                <span className="bar"><span style={{ width: `${(r.impact / max) * 100}%` }} /></span>
                <span className="num muted">+{r.impact.toFixed(2)}</span>
              </li>
            ))}
          </ul>
        </>
      )}
    </section>
  );
}

// Money flows left to right: paying wallets → mules → collectors.
function RingView({ ring, upi }) {
  const name = (w) => upi?.[w] ?? `wallet ${w}`;
  return (
    <section className="card wide">
      <h3>Ring</h3>
      <p className="muted">
        Ring score {ring.score} · {rupees(ring.paise_to_collectors)} reached collectors ·{' '}
        {ring.tx_ids_total ?? ring.tx_ids?.length ?? 0} payments involved
      </p>
      <div className="flow">
        <div className="col">
          <h4>Paying wallets ({ring.victims.length})</h4>
          {ring.victims.map((w) => <div key={w} className="node victim">{name(w)}</div>)}
        </div>
        <div className="arrow">→</div>
        <div className="col">
          <h4>Mules ({ring.mules.length})</h4>
          {ring.mules.map((m) => (
            <div key={m.wallet} className="node mule">
              <strong>{name(m.wallet)}</strong>
              <span className="small">
                {m.distinct_senders} senders · in {rupees(m.received_paise)} · out {rupees(m.forwarded_paise)}
                {' '}({Math.round((m.forwarded_paise / Math.max(m.received_paise, 1)) * 100)}%) · first forward after{' '}
                {m.hours_to_first_forward} h
              </span>
            </div>
          ))}
        </div>
        <div className="arrow">→</div>
        <div className="col">
          <h4>Collectors ({ring.collectors.length})</h4>
          {ring.collectors.map((w) => <div key={w} className="node collector">{name(w)}</div>)}
        </div>
      </div>
    </section>
  );
}

function Report({ c, onChange }) {
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');

  const generate = async () => {
    setBusy(true);
    setError('');
    try {
      onChange(await api(`/admin/cases/${c.id}/report`, { method: 'POST' }));
    } catch (err) {
      setError(err.message);
    } finally {
      setBusy(false);
    }
  };

  return (
    <section className="card wide">
      <div className="row">
        <h3>Investigation report {c.reportSource && <span className="muted small">({c.reportSource})</span>}</h3>
        <button onClick={generate} disabled={busy}>
          {busy ? 'Writing… (can take a few seconds)' : c.report ? 'Rewrite report' : 'Generate report'}
        </button>
      </div>
      {error && <p className="error">{error}</p>}
      {/* Rendered as plain text, never as HTML: the report is model output. */}
      {c.report ? <div className="report">{c.report}</div> : <p className="muted">No report yet.</p>}
    </section>
  );
}

function Resolve({ c, onChange }) {
  const [note, setNote] = useState('');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');

  if (c.status !== 'OPEN') {
    return (
      <section className="card wide">
        <h3>Resolution</h3>
        <p>
          <span className={`pill ${c.status}`}>{c.status.replace('_', ' ')}</span>{' '}
          {c.resolvedAt && <>on {formatTime(c.resolvedAt)}</>} {c.resolvedBy && <>by admin #{c.resolvedBy}</>}
        </p>
        {c.resolutionNote && <p className="report">{c.resolutionNote}</p>}
        {error && <p className="error">{error}</p>}
      </section>
    );
  }

  const resolve = async (outcome) => {
    setBusy(true);
    setError('');
    try {
      onChange(await api(`/admin/cases/${c.id}/resolve`, { method: 'POST', body: { outcome, note: note || null } }));
    } catch (err) {
      // 409: another admin resolved it first. Reload so this admin sees their decision.
      if (err.status === 409) {
        setError('Someone else already resolved this case. Showing their decision.');
        api(`/admin/cases/${c.id}`).then(onChange, () => {});
      } else {
        setError(err.message);
      }
    } finally {
      setBusy(false);
    }
  };

  return (
    <section className="card wide">
      <h3>Resolve</h3>
      <textarea placeholder="Note (optional)" value={note} onChange={(e) => setNote(e.target.value)} maxLength={500} rows={3} />
      <div className="row start">
        <button className="danger" disabled={busy} onClick={() => resolve('CONFIRMED_FRAUD')}>Confirm fraud</button>
        <button className="secondary" disabled={busy} onClick={() => resolve('CLEARED')}>Clear</button>
      </div>
      {error && <p className="error">{error}</p>}
    </section>
  );
}
