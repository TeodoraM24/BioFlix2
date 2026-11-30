import { useState, type FormEvent } from 'react';
import { catalogApi } from '../../api/endpoints';
import type { HallRow, SeatType } from '../../api/types';
import { ErrorMessage } from '../../components/ErrorMessage';
import { Loading } from '../../components/Loading';
import { useAsync } from '../../hooks/useAsync';

const ROW_LABELS = 'ABCDEFGHIJKLMNOPQRSTUVWXYZ';

/** Builds rows A..N with seats 1..M. VIP rows by label, wheelchair seats as e.g. "A1, A2". */
function buildRows(rowCount: number, seatsPerRow: number, vipRows: string, wheelchair: string): HallRow[] {
  const vip = new Set(vipRows.toUpperCase().split(/[\s,]+/).filter(Boolean));
  const wc = new Set(wheelchair.toUpperCase().split(/[\s,]+/).filter(Boolean));
  return Array.from({ length: rowCount }, (_, i) => {
    const label = ROW_LABELS[i];
    return {
      label,
      seats: Array.from({ length: seatsPerRow }, (_, j) => {
        const number = j + 1;
        const type: SeatType = wc.has(`${label}${number}`) ? 'WHEELCHAIR' : vip.has(label) ? 'VIP' : 'STANDARD';
        return { number, type };
      }),
    };
  });
}

/** GET /api/v1/halls, POST /api/v1/halls (ADMIN) */
export function AdminHallsPage() {
  const halls = useAsync((signal) => catalogApi.listHalls(undefined, signal), []);
  const [name, setName] = useState('Sal 1');
  const [cinemaName, setCinemaName] = useState('BioFlix');
  const [city, setCity] = useState('København');
  const [rowCount, setRowCount] = useState(8);
  const [seatsPerRow, setSeatsPerRow] = useState(12);
  const [vipRows, setVipRows] = useState('G, H');
  const [wheelchair, setWheelchair] = useState('A1, A2');
  const [error, setError] = useState<unknown>(null);
  const [busy, setBusy] = useState(false);

  const create = async (e: FormEvent) => {
    e.preventDefault();
    setBusy(true);
    setError(null);
    try {
      await catalogApi.createHall({
        name: name.trim(),
        cinemaName: cinemaName.trim(),
        city: city.trim(),
        rows: buildRows(rowCount, seatsPerRow, vipRows, wheelchair),
      });
      halls.reload();
    } catch (err) {
      setError(err);
    } finally {
      setBusy(false);
    }
  };

  return (
    <div>
      <h2>Halls</h2>

      <form className="card form" onSubmit={create}>
        <h3>New hall</h3>
        <div className="grid-3">
          <label>
            Name
            <input value={name} onChange={(e) => setName(e.target.value)} required />
          </label>
          <label>
            Cinema
            <input value={cinemaName} onChange={(e) => setCinemaName(e.target.value)} required />
          </label>
          <label>
            City
            <input value={city} onChange={(e) => setCity(e.target.value)} required />
          </label>
          <label>
            Rows (A–{ROW_LABELS[Math.max(0, Math.min(rowCount, 26) - 1)]})
            <input type="number" min={1} max={26} value={rowCount} onChange={(e) => setRowCount(Number(e.target.value))} />
          </label>
          <label>
            Seats per row
            <input type="number" min={1} max={60} value={seatsPerRow} onChange={(e) => setSeatsPerRow(Number(e.target.value))} />
          </label>
          <label>
            VIP rows
            <input value={vipRows} onChange={(e) => setVipRows(e.target.value)} placeholder="G, H" />
          </label>
          <label>
            Wheelchair seats
            <input value={wheelchair} onChange={(e) => setWheelchair(e.target.value)} placeholder="A1, A2" />
          </label>
        </div>
        <p className="muted small">Capacity: {rowCount * seatsPerRow} seats</p>
        <ErrorMessage error={error} />
        <button type="submit" className="btn btn-primary" disabled={busy}>
          {busy ? 'Creating…' : 'Create hall'}
        </button>
      </form>

      {halls.loading && !halls.data && <Loading />}
      <ErrorMessage error={halls.error} onRetry={halls.reload} />
      {halls.data && (
        <div className="table-wrap">
          <table className="table">
            <thead>
              <tr>
                <th>Hall</th>
                <th>Cinema</th>
                <th>City</th>
                <th>Rows</th>
                <th>Capacity</th>
              </tr>
            </thead>
            <tbody>
              {halls.data.map((h) => (
                <tr key={h.id}>
                  <td>{h.name}</td>
                  <td>{h.cinemaName}</td>
                  <td>{h.city}</td>
                  <td>{h.rows.map((r) => r.label).join('')}</td>
                  <td>{h.capacity}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
    </div>
  );
}
