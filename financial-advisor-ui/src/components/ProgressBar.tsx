import type { AlertType } from '../types';

export function ProgressBar({ percentage, status }: { percentage: number; status: AlertType }) {
  const color =
    status === 'BUDGET_EXCEEDED' ? '#dc2626' : status === 'BUDGET_WARNING' ? '#f59e0b' : '#16a34a';

  return (
    <div className="progress-track">
      <div
        className="progress-fill"
        style={{ width: `${Math.min(percentage, 100)}%`, backgroundColor: color }}
      />
    </div>
  );
}