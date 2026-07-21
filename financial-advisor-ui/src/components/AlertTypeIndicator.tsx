import type { AlertType } from '../types';

const ALERT_ICONS: Record<NonNullable<AlertType>, string> = {
  BUDGET_EXCEEDED: '🚨',
  BUDGET_WARNING: '⚠️',
};

const ALERT_LABELS: Record<NonNullable<AlertType>, string> = {
  BUDGET_EXCEEDED: 'Exceeded',
  BUDGET_WARNING: 'Warning',
};

const CLASS_SUFFIX: Record<NonNullable<AlertType>, string> = {
  BUDGET_EXCEEDED: 'exceeded',
  BUDGET_WARNING: 'warning',
};

export function AlertTypeIndicator({ alertType }: { alertType: AlertType }) {
  if (!alertType) return null;

  return (
    <span className={`alert-type-indicator alert-type-${CLASS_SUFFIX[alertType]}`}>
      <span aria-hidden="true">{ALERT_ICONS[alertType]}</span>
      {ALERT_LABELS[alertType]}
    </span>
  );
}