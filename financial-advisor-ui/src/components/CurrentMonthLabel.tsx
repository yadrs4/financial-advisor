export function CurrentMonthLabel() {
  const label = new Date().toLocaleDateString('en-US', { month: 'long', year: 'numeric' });

  return (
    <span className="current-month-label">
      <span aria-hidden="true">📅</span> Current Month — {label}
    </span>
  );
}