import { useCallback, useEffect, useState } from 'react';
import { Link, useSearchParams } from 'react-router-dom';
import { api, formatTime } from '../api';

const STATUSES = ['OPEN', 'CONFIRMED_FRAUD', 'CLEARED'];

export default function AdminQueue() {
  // Status lives in the URL so "back" from a case returns to the same tab.
  const [params, setParams] = useSearchParams();
  const status = STATUSES.includes(params.get('status')) ? params.get('status') : 'OPEN';
  const [cases, setCases] = useState(null);
  const [error, setError] = useState('');
  const [scanMsg, setScanMsg] = useState('');
  const [scanning, setScanning] = useState(false);

  const load = useCallback(async () => {
    setError('');
    try {
      setCases(await api(`/admin/cases?status=${status}&size=100`));
    } catch (err) {
      setError(err.message);
    }
  }, [status]);

  useEffect(() => { load(); }, [load]);

  const scan = async () => {
    setScanning(true);
    try {
      const r = await api('/admin/rings/scan', { method: 'POST' });
      setScanMsg(`Scanned ${r.edges} payments: ${r.ringsFound} ring(s), ${r.casesOpened} new case(s).`);
      load();
    } catch (err) {
      setScanMsg(err.message);
    } finally {
      setScanning(false);
    }
  };

  return (
    <section className="card wide">
      <div className="row">
        <h2>Review queue</h2>
        <button onClick={scan} disabled={scanning}>{scanning ? 'Scanning…' : 'Scan for mule rings'}</button>
      </div>
      {scanMsg && <p className="muted">{scanMsg}</p>}
      <nav className="tabs">
        {STATUSES.map((s) => (
          <button key={s} className={s === status ? 'active' : ''} onClick={() => setParams({ status: s })}>
            {s.replace('_', ' ').toLowerCase()}
          </button>
        ))}
      </nav>
      {error && <p className="error">{error}</p>}
      {cases && cases.length === 0 && <p className="muted">Nothing here.</p>}
      {cases && cases.length > 0 && (
        <table>
          <thead><tr><th>#</th><th>Kind</th><th>Priority</th><th>What happened</th><th>Report</th><th>Opened</th></tr></thead>
          <tbody>
            {cases.map((c) => (
              <tr key={c.id}>
                <td><Link to={`/admin/cases/${c.id}`}>{c.id}</Link></td>
                <td><span className={`pill ${c.kind}`}>{c.kind === 'RING' ? 'ring' : 'payment'}</span></td>
                <td><Priority value={c.priority} /></td>
                <td><Link to={`/admin/cases/${c.id}`}>{c.headline}</Link></td>
                <td>{c.hasReport ? '✓' : ''}</td>
                <td className="muted">{formatTime(c.createdAt)}</td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
    </section>
  );
}

export function Priority({ value }) {
  const level = value >= 0.9 ? 'high' : value >= 0.5 ? 'mid' : 'low';
  return <span className={`prio ${level}`}>{value.toFixed(2)}</span>;
}
