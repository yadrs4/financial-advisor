import { combineReducers, configureStore } from '@reduxjs/toolkit';
import type { Action } from '@reduxjs/toolkit';
import authReducer from './slices/authSlice';
import transactionReducer from './slices/transactionSlice';
import budgetReducer from './slices/budgetSlice';
import insightReducer from './slices/insightSlice';
import alertReducer from './slices/alertSlice';
import plaidReducer from './slices/plaidSlice';

const appReducer = combineReducers({
  auth: authReducer,
  transactions: transactionReducer,
  budgets: budgetReducer,
  insights: insightReducer,
  alerts: alertReducer,
  plaid: plaidReducer,
});

type AppState = ReturnType<typeof appReducer>;

const rootReducer = (state: AppState | undefined, action: Action) => {
  if (action.type === 'auth/logout/fulfilled' || action.type === 'auth/clearAuthState') {
    const wiped = appReducer(undefined, action);
    // The wipe resets sessionChecked back to its initial `false`, which
    // makes ProtectedRoute show a blank loading state indefinitely,
    // since nothing re-runs checkSession() after a mid-session wipe.
    // We already know the answer at this point — session ended, not
    // authenticated — so mark it resolved rather than "not yet checked."
    return { ...wiped, auth: { ...wiped.auth, sessionChecked: true } };
  }
  return appReducer(state, action);
};

export const store = configureStore({
  reducer: rootReducer,
});

export type RootState = ReturnType<typeof store.getState>;
export type AppDispatch = typeof store.dispatch;