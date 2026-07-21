import type { ReactNode } from 'react';
import { Navigate } from 'react-router-dom';
import { useAppSelector } from '../store/hooks';

export function ProtectedRoute({ children }: { children: ReactNode }) {
  const { isAuthenticated, sessionChecked } = useAppSelector((state) => state.auth);

  // Brief window while checkSession() is in flight — don't redirect to
  // login prematurely before we actually know the answer.
  if (!sessionChecked) return null;

  if (!isAuthenticated) return <Navigate to="/login" replace />;
  return <>{children}</>;
}