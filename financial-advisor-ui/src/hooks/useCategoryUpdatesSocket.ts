import { useEffect } from 'react';
import { useAppDispatch, useAppSelector } from '../store/hooks';
import { applyCategoryUpdate } from '../store/slices/transactionSlice';
import type { CategoryUpdateMessage } from '../types';

const WS_BASE_URL = import.meta.env.VITE_WS_BASE_URL || 'ws://localhost:8080';

export function useCategoryUpdatesSocket() {
  const isAuthenticated = useAppSelector((state) => state.auth.isAuthenticated);
  const dispatch = useAppDispatch();

  useEffect(() => {
    if (!isAuthenticated) return;

    // No ?token= needed — the httpOnly cookie attaches automatically to
    // the WebSocket handshake, same as any other request to this domain.
    const ws = new WebSocket(`${WS_BASE_URL}/ws/category-updates`);

    ws.onmessage = (event) => {
      const message: CategoryUpdateMessage = JSON.parse(event.data);
      dispatch(
        applyCategoryUpdate({ transactionId: message.transactionId, category: message.category })
      );
    };

    ws.onerror = (err) => console.error('WebSocket error:', err);

    return () => ws.close();
  }, [isAuthenticated, dispatch]);
}