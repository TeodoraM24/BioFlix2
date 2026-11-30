import type { SeatMap } from '../api/types';
import { formatMoney } from '../lib/format';

export const seatKey = (row: string, number: number) => `${row}-${number}`;

interface Props {
  seatMap: SeatMap;
  selected: Set<string>;
  onToggle: (row: string, number: number) => void;
  disabled?: boolean;
}

/** Renders the hall layout from GET /api/v1/bookings/showtimes/{id}/seats. */
export function SeatMapView({ seatMap, selected, onToggle, disabled }: Props) {
  const seatTypes = Object.keys(seatMap.prices);

  return (
    <div className="seatmap">
      <div className="screen">SCREEN</div>

      <div className="seat-rows">
        {seatMap.rows.map((row) => (
          <div className="seat-row" key={row.label}>
            <span className="row-label">{row.label}</span>
            <div className="seats">
              {row.seats.map((seat) => {
                const key = seatKey(row.label, seat.number);
                const isSelected = selected.has(key);
                const price = seat.price ?? seatMap.prices[seat.type];
                return (
                  <button
                    key={key}
                    type="button"
                    className={[
                      'seat',
                      `seat-${seat.type.toLowerCase()}`,
                      seat.taken ? 'seat-taken' : '',
                      isSelected ? 'seat-selected' : '',
                    ].join(' ')}
                    disabled={disabled || seat.taken}
                    onClick={() => onToggle(row.label, seat.number)}
                    aria-pressed={isSelected}
                    title={`Row ${row.label}, seat ${seat.number} · ${seat.type.toLowerCase()}${
                      seat.taken ? ' · taken' : ` · ${formatMoney(price, seatMap.currency)}`
                    }`}
                  >
                    {seat.number}
                  </button>
                );
              })}
            </div>
            <span className="row-label">{row.label}</span>
          </div>
        ))}
      </div>

      <div className="seat-legend">
        <span>
          <i className="seat seat-standard legend" /> Free
        </span>
        <span>
          <i className="seat seat-standard seat-selected legend" /> Selected
        </span>
        <span>
          <i className="seat seat-standard seat-taken legend" /> Taken
        </span>
        {seatTypes.map((type) => (
          <span key={type}>
            <i className={`seat seat-${type.toLowerCase()} legend`} /> {type.toLowerCase()} ·{' '}
            {formatMoney(seatMap.prices[type], seatMap.currency)}
          </span>
        ))}
      </div>
    </div>
  );
}
