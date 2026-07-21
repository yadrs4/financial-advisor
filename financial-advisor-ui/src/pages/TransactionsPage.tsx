import React, { useEffect, useState, type SubmitEvent } from 'react';
import { useAppDispatch, useAppSelector } from '../store/hooks';
import {
  createTransaction,
  deleteTransaction,
  fetchTransactions,
  clearActionError,
  clearCategorizedIds
} from '../store/slices/transactionSlice';
import { useCategoryUpdatesSocket } from '../hooks/useCategoryUpdatesSocket';
import { CategoryBadge } from '../components/CategoryBadge';
import { transactionApi } from '../api/transactionApi';
import { Toast } from '../components/Toast';
import axios from 'axios';
import { extractErrorDetail } from '../utils/errors';
import { ConnectBankButton } from '../components/ConnectBankButton';
import { clearActionError as clearPlaidActionError } from '../store/slices/plaidSlice';

export function TransactionsPage() {
  useCategoryUpdatesSocket();

  const dispatch = useAppDispatch();
  const { items, status, page, totalPages, actionError ,categorizedIds } = useAppSelector((state) => state.transactions);

  const [description, setDescription] = useState('');
  const [amount, setAmount] = useState('');
  const [type, setType] = useState<'INCOME' | 'EXPENSE'>('EXPENSE');
  const [date, setDate] = useState(new Date().toISOString().slice(0, 10));
  const [isAdding, setIsAdding] = useState(false);
  const [importStatus, setImportStatus] = useState<string | null>(null);
  const [importedIds, setImportedIds] = useState<string[]>([]);
  const [importError, setImportError] = useState<string | null>(null);
  const plaidActionError = useAppSelector((state) => state.plaid.actionError);

  useEffect(() => {
    dispatch(fetchTransactions(0));
  }, [dispatch]);

  useEffect(() => {
  return () => {
    dispatch(clearActionError());
    dispatch(clearPlaidActionError());   // plaid slice
  };
}, [dispatch]);

  // Watches the imported rows specifically (not the whole table) and
  // updates the status message once every one of them has actually
  // been categorized — driven by the same WebSocket-fed store updates
  // that flip each badge from PENDING to its resolved category.
  useEffect(() => {
    if (importedIds.length === 0) return;

    const importedRows = items.filter((tx) => importedIds.includes(tx.id));
    const stillPending = importedRows.filter((tx) => tx.categorizationStatus === 'PENDING');

    if (importedRows.length === importedIds.length && stillPending.length === 0) {
      setImportStatus(`${importedIds.length} transactions imported and categorized.`);
      setImportedIds([]);
      const timer = setTimeout(() => setImportStatus(null), 4000);
      return () => clearTimeout(timer);
    }
  }, [items, importedIds]);

  useEffect(() => {
    if (importedIds.length === 0) return;

    const allCategorized = importedIds.every((id) => categorizedIds.includes(id));

    if (allCategorized) {
      setImportStatus(`${importedIds.length} transactions imported and categorized.`);
      setImportedIds([]);
      dispatch(clearCategorizedIds());
      const timer = setTimeout(() => setImportStatus(null), 4000);
      return () => clearTimeout(timer);
    }
  }, [categorizedIds, importedIds, dispatch]);

  const handleAdd = async (e: SubmitEvent) => {
    e.preventDefault();
    setIsAdding(true);
    const idempotencyKey = crypto.randomUUID(); // one key per submit attempt
    const result = await dispatch(
      createTransaction({
        request: { description, amount: parseFloat(amount), type, date },
        idempotencyKey,
      })
    );
    setIsAdding(false);

    if (createTransaction.fulfilled.match(result)) {
      setDescription('');
      setAmount('');
      if (page !== 0) dispatch(fetchTransactions(0));
    }
  };

  const handleImport = async (e: React.ChangeEvent<HTMLInputElement>) => {
    const file = e.target.files?.[0];
    if (!file) return;
    const idempotencyKey = crypto.randomUUID();
    setImportStatus('Importing and categorizing...');
    try {
      const result = await transactionApi.importCsv(file, idempotencyKey);
      setImportedIds(result.imported.map((tx) => tx.id));

      if (result.skipped.length > 0) {
        setImportStatus(
          `${result.imported.length} imported, ${result.skipped.length} skipped — categorizing...`
        );
        setImportError(
          `${result.skipped.length} row(s) skipped: ${result.skipped
            .map((s) => s.reason)
            .join('; ')}`
        );
      } else {
        setImportStatus(`${result.imported.length} transactions imported — categorizing...`);
      }

      dispatch(fetchTransactions(0));
    } catch (err) {
      setImportStatus(null);
      const message = axios.isAxiosError(err) && err.response?.data
        ? extractErrorDetail(err.response.data, 'Import failed.')
        : 'Import failed.';
      setImportError(message);
      setImportedIds([]);
    }
  };

  const goToPage = (targetPage: number) => {
    if (targetPage < 0 || targetPage >= totalPages) return;
    dispatch(fetchTransactions(targetPage));
  };

  return (
    <div className="transactions-page">
      <div className="page-header">
        <h1>Transactions</h1>
        <ConnectBankButton />
      </div>
      <Toast message={actionError} onDismiss={() => dispatch(clearActionError())} />
        <Toast message={importError} onDismiss={() => setImportError(null)} />

      <form onSubmit={handleAdd} className="add-transaction-form">
        <input
          placeholder="Description"
          value={description}
          onChange={(e) => setDescription(e.target.value)}
          required
        />
        <input
          type="number"
          step="0.01"
          placeholder="Amount"
          value={amount}
          onChange={(e) => setAmount(e.target.value)}
          required
        />
        <select value={type} onChange={(e) => setType(e.target.value as 'INCOME' | 'EXPENSE')}>
          <option value="EXPENSE">Expense</option>
          <option value="INCOME">Income</option>
        </select>
        <input type="date" value={date} onChange={(e) => setDate(e.target.value)} />
        <button type="submit" disabled={isAdding}>
          {isAdding ? 'Adding transaction...' : 'Add Transaction'}
        </button>
      </form>

      <div className="import-actions">
        <label htmlFor="csv-upload" className="csv-upload-row">
          <span className="csv-upload-icon" aria-hidden="true">
            ⇪
          </span>
          <span className="csv-upload-text">
            <strong>Import CSV</strong>
            <span className="csv-upload-hint">description, amount, type, date, notes</span>
          </span>
          {importStatus && <span className="csv-upload-status">{importStatus}</span>}
          <input id="csv-upload" type="file" accept=".csv" onChange={handleImport} />
        </label>
      </div>

      <Toast message={plaidActionError} onDismiss={() => dispatch(clearPlaidActionError())} />

      {status === 'loading' && <p>Loading...</p>}

      <table className="transactions-table">
        <thead>
          <tr>
            <th>Date</th>
            <th>Description</th>
            <th>Amount</th>
            <th>Category</th>
            <th />
          </tr>
        </thead>
        <tbody>
          {items.map((tx) => (
            <tr key={tx.id}>
              <td>{tx.date}</td>
              <td>{tx.description}</td>
              <td className={tx.type === 'EXPENSE' ? 'amount-expense' : 'amount-income'}>
                {tx.type === 'EXPENSE' ? '-' : '+'}${tx.amount.toFixed(2)}
              </td>
              <td>
                <CategoryBadge category={tx.category.replace(/_/g, " ")} status={tx.categorizationStatus} />
              </td>
              <td>
                <button onClick={() => dispatch(deleteTransaction(tx.id))}>Delete</button>
              </td>
            </tr>
          ))}
        </tbody>
      </table>

      {totalPages > 1 && (
        <div className="pagination">
          <button onClick={() => goToPage(page - 1)} disabled={page === 0}>
            ← Previous
          </button>
          <span className="mono">
            Page {page + 1} of {totalPages}
          </span>
          <button onClick={() => goToPage(page + 1)} disabled={page >= totalPages - 1}>
            Next →
          </button>
        </div>
      )}
    </div>
  );
}