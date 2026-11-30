import { useCallback, useEffect, useRef, useState } from 'react';
import { api, formatTime } from '../api';

// Amounts stay strings end to end (the backend parses them to BigDecimal), so no float rounding.
const AMOUNT = '^\\d{1,6}(\\.\\d{1,2})?$';
const PAGE_SIZE = 20;

export default function Home() {
  const [wallet, setWallet] = useState(null);
  const [history, setHistory] = useState([]);
  const [page, setPage] = useState(0);
  const [error, setError] = useState('');

  const refresh = useCallback(async () => {
    try {
      const [w, h] = await Promise.all([api('/wallet'), api(`/transfers?page=${page}&size=${PAGE_SIZE}`)]);
      setWallet(w);
      setHistory(h);
    } catch (err) {
      setError(err.message);
    }
  }, [page]);

  useEffect(() => { refresh(); }, [refresh]);

  return (
    <div className="grid">
      <section className="card">
        <h2>Wallet</h2>
        {error && <p className="error">{error}</p>}
        {wallet && (
          <>
            <p className="muted">Your UPI ID</p>
            <p className="upi">{wallet.upiId}</p>
            <p className="balance">₹{wallet.balance}</p>
          </>
        )}
        <TopUp onDone={refresh} />
      </section>

      <PayForm onDone={refresh} />

      <section className="card wide">
        <h2>History</h2>
        {history.length === 0 ? <p className="muted">No payments yet.</p> : (
          <table>
            <thead><tr><th>When</th><th>With</th><th>Note</th><th className="num">Amount</th><th>Status</th></tr></thead>
            <tbody>
              {history.map((t) => (
                <tr key={t.id}>
                  <td>{formatTime(t.createdAt)}</td>
                  <td>{t.counterpartyUpiId}</td>
                  <td className="muted">{t.note}</td>
                  <td className={`num ${t.direction === 'RECEIVED' ? 'in' : 'out'}`}>
                    {t.direction === 'RECEIVED' ? '+' : '−'}₹{t.amount}
                  </td>
                  <td><span className={`pill ${t.status}`}>{t.status}</span></td>
                </tr>
              ))}
            </tbody>
          </table>
        )}
        {(page > 0 || history.length === PAGE_SIZE) && (
          <div className="pager">
            <button className="link" disabled={page === 0} onClick={() => setPage(page - 1)}>← Newer</button>
            <button className="link" disabled={history.length < PAGE_SIZE} onClick={() => setPage(page + 1)}>Older →</button>
          </div>
        )}
      </section>
    </div>
  );
}

function TopUp({ onDone }) {
  const [amount, setAmount] = useState('');
  const [msg, setMsg] = useState(null);

  const submit = async (e) => {
    e.preventDefault();
    try {
      await api('/wallet/topup', { method: 'POST', body: { amount } });
      setAmount('');
      setMsg(null);
      onDone();
    } catch (err) {
      setMsg(err.message);
    }
  };

  return (
    <form className="inline" onSubmit={submit}>
      <input placeholder="Add demo money (max 50,000)" value={amount} onChange={(e) => setAmount(e.target.value)}
             pattern={AMOUNT} required inputMode="decimal" />
      <button>Top up</button>
      {msg && <p className="error">{msg}</p>}
    </form>
  );
}

function PayForm({ onDone }) {
  const [form, setForm] = useState({ toUpiId: '', amount: '', note: '' });
  const [result, setResult] = useState(null); // {kind: 'ok'|'blocked'|'error', text}
  const [busy, setBusy] = useState(false);

  // One Idempotency-Key per payment the user means to make. It survives a retry after a network
  // error or 5xx (so the backend returns the original payment instead of charging twice) and is
  // dropped once the server gives a final answer or the user changes what they are paying.
  const keyRef = useRef(null);

  const set = (k) => (e) => {
    keyRef.current = null;
    setForm({ ...form, [k]: e.target.value });
  };

  const submit = async (e) => {
    e.preventDefault();
    keyRef.current ??= crypto.randomUUID();
    setBusy(true);
    setResult(null);
    try {
      const tx = await api('/transfers', {
        method: 'POST',
        headers: { 'Idempotency-Key': keyRef.current },
        body: { toUpiId: form.toUpiId.trim(), amount: form.amount, note: form.note || null },
      });
      keyRef.current = null;
      setForm({ toUpiId: '', amount: '', note: '' });
      setResult({ kind: 'ok', text: `Sent ₹${tx.amount} to ${tx.counterpartyUpiId}.` });
      onDone();
    } catch (err) {
      const final = err.status >= 400 && err.status < 500;
      if (final) keyRef.current = null;
      if (err.status === 403 && err.body?.status === 'BLOCKED') {
        // Deliberately no reasons: the API does not reveal why, so a fraudster can't learn what to change.
        setResult({ kind: 'blocked', text: 'This payment was blocked for your safety. No money left your wallet.' });
        onDone();
      } else {
        setResult({
          kind: 'error',
          text: final ? err.message : `${err.message || 'Network error'}. Press Pay again to retry safely — you won't be charged twice.`,
        });
      }
    } finally {
      setBusy(false);
    }
  };

  return (
    <form className="card" onSubmit={submit}>
      <h2>Pay</h2>
      <label>To UPI ID<input value={form.toUpiId} onChange={set('toUpiId')} placeholder="name@upiguard" required maxLength={100} /></label>
      <label>Amount (₹)<input value={form.amount} onChange={set('amount')} pattern={AMOUNT} required inputMode="decimal"
                              title="Up to 1,00,000 with at most 2 decimals" /></label>
      <label>Note<input value={form.note} onChange={set('note')} maxLength={140} /></label>
      <button disabled={busy}>{busy ? 'Paying…' : 'Pay'}</button>
      {result && <p className={result.kind === 'ok' ? 'success' : 'error'}>{result.text}</p>}
    </form>
  );
}
