import { useEffect } from 'react';
import { usePlaidLink } from 'react-plaid-link';
import { useAppDispatch, useAppSelector } from '../store/hooks';
import {
  createLinkToken,
  exchangePublicToken,
  fetchPlaidStatus,
  disconnectPlaid,
  reactivatePlaid,
  createUpdateModeLinkToken
} from '../store/slices/plaidSlice';
import { fetchTransactions } from '../store/slices/transactionSlice';

function BankIcon() {
  return (
    <svg
      className="plaid-icon"
      width="16"
      height="16"
      viewBox="0 0 24 24"
      fill="none"
      stroke="currentColor"
      strokeWidth="2"
      strokeLinecap="round"
      strokeLinejoin="round"
      aria-hidden="true"
    >
      <line x1="3" y1="22" x2="21" y2="22" />
      <line x1="6" y1="18" x2="6" y2="11" />
      <line x1="10" y1="18" x2="10" y2="11" />
      <line x1="14" y1="18" x2="14" y2="11" />
      <line x1="18" y1="18" x2="18" y2="11" />
      <polygon points="12 2 21 8 3 8" />
    </svg>
  );
}

export function ConnectBankButton() {
  const dispatch = useAppDispatch();
  const { linkToken, status, actionStatus, isUpdateMode } = useAppSelector((state) => state.plaid);

  useEffect(() => {
    dispatch(fetchPlaidStatus());
  }, [dispatch]);

  const { open, ready } = usePlaidLink({
    token: linkToken ?? '',
    onSuccess: async (publicToken) => {
      if (isUpdateMode) {
        // Update Mode never issues a new public_token to exchange — the
        // access_token didn't change, only the Item's health did. Instead,
        // re-attempt a real sync now that Plaid says the login is fixed,
        // and trust whatever true status comes back.
        const result = await dispatch(reactivatePlaid());
        if (reactivatePlaid.fulfilled.match(result)) {
          dispatch(fetchTransactions({ page: 0 }));
        }
      } else {
        const result = await dispatch(exchangePublicToken(publicToken));
        if (exchangePublicToken.fulfilled.match(result)) {
          dispatch(fetchTransactions({ page: 0 }));
        }
      }
    },
  });

  useEffect(() => {
    if (linkToken && ready) {
      open();
    }
  }, [linkToken, ready, open]);

  const isBusy =
    actionStatus === 'creatingLinkToken' ||
    actionStatus === 'exchanging' ||
    actionStatus === 'disconnecting' ||
    actionStatus === 'reactivating';

  // ACTIVE — connected and actively syncing
  if (status === 'ACTIVE') {
    return (
      <div className="plaid-connected-row">
        <span className="badge badge-category">
          <BankIcon /> Connected to Plaid
        </span>
        <button
          className="plaid-disconnect-link"
          onClick={() => dispatch(disconnectPlaid())}
          disabled={isBusy}
        >
          {actionStatus === 'disconnecting' ? 'Disconnecting...' : 'Disconnect'}
        </button>
      </div>
    );
  }

  // PAUSED, no new Plaid Link needed to resume
  if (status === 'PAUSED') {
    return (
      <div className="plaid-connected-row">
        <span className="badge badge-paused">
          <BankIcon /> Sync paused
        </span>
        <button
          className="plaid-connect-button"
          onClick={() => dispatch(reactivatePlaid())}
          disabled={isBusy}
        >
          <BankIcon />
          {actionStatus === 'reactivating' ? 'Reconnecting and syncing...' : 'Reconnect to Plaid (Sandbox)'}
        </button>
      </div>
    );
  }

  // NEEDS_REPAIR,
  if (status === 'NEEDS_REPAIR') {
    return (
      <div className="plaid-connected-row">
        <span className="badge badge-error">
          <BankIcon /> Connection needs repair
        </span>
        <button
          className="plaid-connect-button"
          onClick={() => dispatch(createUpdateModeLinkToken())}
          disabled={isBusy}
        >
          <BankIcon />
          {actionStatus === 'creatingLinkToken'
            ? 'Preparing...'
            : actionStatus === 'reactivating'
              ? 'Repairing and syncing...'
              : 'Repair Plaid Connection'}
        </button>
      </div>
    );
  }

  // NOT_LINKED — never connected, needs the real Plaid Link flow
  return (
    <button
      className="plaid-connect-button"
      onClick={() => dispatch(createLinkToken())}
      disabled={isBusy}
    >
      <BankIcon />
      {actionStatus === 'creatingLinkToken'
        ? 'Preparing...'
        : actionStatus === 'exchanging'
          ? 'Connecting and importing...'
          : 'Connect to Plaid (Sandbox)'}
    </button>
  );
}