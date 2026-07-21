import { useEffect } from 'react';

interface ToastProps {
  message: string | null;
  onDismiss: () => void;
  autoDismissMs?: number;
}

export function Toast({ message, onDismiss, autoDismissMs = 6000 }: ToastProps) {
  useEffect(() => {
    if (!message) return;
    const timer = setTimeout(onDismiss, autoDismissMs);
    return () => clearTimeout(timer);
  }, [message, autoDismissMs, onDismiss]);

  if (!message) return null;

  return (
    <div className="toast" role="alert">
      <span className="toast-icon" aria-hidden="true">
        ⚠
      </span>
      <span className="toast-message">{message}</span>
      <button className="toast-dismiss" onClick={onDismiss} aria-label="Dismiss">
        ×
      </button>
    </div>
  );
}