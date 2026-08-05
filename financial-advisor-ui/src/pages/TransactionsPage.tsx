import React, { useEffect, useState, type SubmitEvent } from 'react';
import { useAppDispatch, useAppSelector } from '../store/hooks';
import {
  createTransaction,
  updateTransaction,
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
import type { TransactionResponse } from '../types';

function monthToDateRange(month: string): { startDate: string; endDate: string } {
  const [year, monthNum] = month.split('-').map(Number);
  const startDate = `${month}-01`;
  const lastDay = new Date(year, monthNum, 0).getDate();
  const endDate = `${month}-${String(lastDay).padStart(2, '0')}`;
  return { startDate, endDate };
}

function currentMonth(): string {
  return new Date().toISOString().slice(0, 7);
}

function dateRangeParams(month: string): { startDate?: string; endDate?: string } {
  if (!month) return {};
  return monthToDateRange(month);
}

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

  const [selectedMonth, setSelectedMonth] = useState(currentMonth());

  const [editingId, setEditingId] = useState<string | null>(null);
  const [editDescription, setEditDescription] = useState('');
  const [editAmount, setEditAmount] = useState('');
  const [editType, setEditType] = useState<'INCOME' | 'EXPENSE'>('EXPENSE');
  const [editDate, setEditDate] = useState('');
  const [isSaving, setIsSaving] = useState(false);

  useEffect(() => {
    dispatch(fetchTransactions({ page: 0, ...dateRangeParams(selectedMonth) }));
  }, [dispatch, selectedMonth]);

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

  useEffect(() => {
    if (!editingId) return;
    const tx = items.find((t) => t.id === editingId);
    if (tx && tx.categorizationStatus === 'PENDING') {
      setEditingId(null);
    }
  }, [items, editingId]);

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
      if (page !== 0) dispatch(fetchTransactions({ page: 0, ...dateRangeParams(selectedMonth) }));
    }
  };

  const startEdit = (tx: TransactionResponse) => {
    setEditingId(tx.id);
    setEditDescription(tx.description);
    setEditAmount(String(tx.amount));
    setEditType(tx.type as 'INCOME' | 'EXPENSE');
    setEditDate(tx.date);
  };

  const cancelEdit = () => {
    setEditingId(null);
  };

  const saveEdit = async (id: string) => {
    setIsSaving(true);
    const result = await dispatch(
        updateTransaction({
          id,
          request: {
            description: editDescription,
            amount: parseFloat(editAmount),
            type: editType,
            date: editDate,
          },
        })
    );
    setIsSaving(false);

    if (updateTransaction.fulfilled.match(result)) {
      setEditingId(null);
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

      dispatch(fetchTransactions({ page: 0, ...dateRangeParams(selectedMonth) }));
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
    dispatch(fetchTransactions({ page: targetPage, ...dateRangeParams(selectedMonth) }));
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

        <div className="month-filter">
          <label htmlFor="transactions-month">Filter by Month</label>
          <input
              id="transactions-month"
              type="month"
              value={selectedMonth}
              max={currentMonth()}
              onChange={(e) => setSelectedMonth(e.target.value)}
          />
        </div>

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
          {items.map((tx) => {
            const isPending = tx.categorizationStatus === 'PENDING';
            const isEditing = editingId === tx.id;

            if (isEditing) {
              return (
                  <tr key={tx.id} className="transaction-row-editing">
                    <td>
                      <input type="date" value={editDate} onChange={(e) => setEditDate(e.target.value)} />
                    </td>
                    <td>
                      <input value={editDescription} onChange={(e) => setEditDescription(e.target.value)} />
                    </td>
                    <td>
                      <select
                          value={editType}
                          disabled
                          title="Changing income/expense changes what this transaction fundamentally represents — delete and re-add instead"
                      >
                        <option value="EXPENSE">Expense</option>
                        <option value="INCOME">Income</option>
                      </select>
                      <input
                          type="number"
                          step="0.01"
                          value={editAmount}
                          onChange={(e) => setEditAmount(e.target.value)}
                      />

                    </td>
                    <td>
                      <CategoryBadge category={tx.category.replace(/_/g, " ")} status={tx.categorizationStatus} />
                    </td>
                    &nbsp;
                    <td className="goal-actions">
                      <button onClick={() => saveEdit(tx.id)} disabled={isSaving}>
                        {isSaving ? 'Saving...' : 'Save'}
                      </button>
                      <button  onClick={cancelEdit} disabled={isSaving}>
                        Cancel
                      </button>
                    </td>
                  </tr>
              );
            }

            return (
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
                    <div className="goal-actions">
                      <button
                          onClick={() => startEdit(tx)}
                          disabled={isPending}
                          title={isPending ? 'Wait for categorization to finish before editing' : undefined}
                      >
                        Edit
                      </button>

                      <button
                          onClick={() => dispatch(deleteTransaction(tx.id))}
                          disabled={isPending}
                          title={isPending ? 'Wait for categorization to finish before deleting' : undefined}
                      >
                        Delete
                      </button>
                    </div>
                  </td>
                </tr>
            );
          })}
          </tbody>
        </table>

        {status === 'loading' && <p>Loading...</p>}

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