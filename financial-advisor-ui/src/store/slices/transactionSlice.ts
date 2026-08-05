import { createAsyncThunk, createSlice } from '@reduxjs/toolkit';
import type { PayloadAction } from '@reduxjs/toolkit';
import axios from 'axios';
import { transactionApi } from '../../api/transactionApi';
import { extractErrorDetail } from '../../utils/errors';
import type { TransactionRequest, TransactionResponse } from '../../types';

interface TransactionState {
  items: TransactionResponse[];
  page: number;
  totalPages: number;
  status: 'idle' | 'loading' | 'failed';
  actionError: string | null;
  categorizedIds: string[]; // every transactionId that's received a WS
                             // category-update push, tracked independently
                             // of pagination — a CSV import can span more
                             // rows than fit on one page, and most of them
                             // will never be present in `items` at once.
}

const initialState: TransactionState = {
  items: [],
  page: 0,
  totalPages: 0,
  status: 'idle',
  actionError: null,
  categorizedIds: [],
};

export const fetchTransactions = createAsyncThunk(
  'transactions/fetch',
  async (params: { page?: number; startDate?: string; endDate?: string } = {}) =>
    transactionApi.getTransactions(params.page ?? 0, undefined, params.startDate, params.endDate)
);

export const createTransaction = createAsyncThunk(
  'transactions/create',
  async (
    { request, idempotencyKey }: { request: TransactionRequest; idempotencyKey: string },
    { rejectWithValue }
  ) => {
    try {
      return await transactionApi.createTransaction(request, idempotencyKey);
    } catch (err) {
      if (axios.isAxiosError(err) && err.response?.data) return rejectWithValue(err.response.data);
      throw err;
    }
  }
);

export const updateTransaction = createAsyncThunk(
  'transactions/update',
  async (
    { id, request }: { id: string; request: TransactionRequest },
    { rejectWithValue }
  ) => {
    try {
      return await transactionApi.updateTransaction(id, request);
    } catch (err) {
      if (axios.isAxiosError(err) && err.response?.data) return rejectWithValue(err.response.data);
      throw err;
    }
  }
);

export const deleteTransaction = createAsyncThunk(
  'transactions/delete',
  async (id: string, { rejectWithValue }) => {
    try {
      await transactionApi.deleteTransaction(id);
      return id;
    } catch (err) {
      if (axios.isAxiosError(err) && err.response?.data) {
        return rejectWithValue(err.response.data);
      }
      throw err;
    }
  }
);

const transactionSlice = createSlice({
  name: 'transactions',
  initialState,
  reducers: {
    applyCategoryUpdate: (
      state,
      action: PayloadAction<{ transactionId: string; category: string }>
    ) => {
      const tx = state.items.find((t) => t.id === action.payload.transactionId);
      if (tx) {
        tx.category = action.payload.category;
        tx.categorizationStatus = 'COMPLETED';
      }
      // Recorded regardless of whether the row is currently loaded — this
      // is the actual source of truth for "has this transaction finished
      // categorizing," independent of what page is on screen.
      if (!state.categorizedIds.includes(action.payload.transactionId)) {
        state.categorizedIds.push(action.payload.transactionId);
      }
    },
    clearCategorizedIds: (state) => {
      state.categorizedIds = [];
    },
    clearActionError: (state) => {
      state.actionError = null;
    },
  },
  extraReducers: (builder) => {
    builder
      .addCase(fetchTransactions.pending, (state) => {
        state.status = 'loading';
      })
      .addCase(fetchTransactions.fulfilled, (state, action) => {
        state.status = 'idle';
        state.items = action.payload.content;
        state.page = action.payload.page;
        state.totalPages = action.payload.totalPages;
      })
      .addCase(fetchTransactions.rejected, (state) => {
        state.status = 'failed';
      })
      .addCase(createTransaction.fulfilled, (state, action) => {
        const alreadyExists = state.items.some((t) => t.id === action.payload.id);
        if (!alreadyExists) {
          state.items.unshift(action.payload);
        }
        state.actionError = null;
      })
      .addCase(createTransaction.rejected, (state, action) => {
        state.actionError = extractErrorDetail(action.payload, 'Failed to add transaction.');
      })
      .addCase(updateTransaction.fulfilled, (state, action) => {
        const index = state.items.findIndex((t) => t.id === action.payload.id);
        if (index !== -1) {
          state.items[index] = action.payload;
        }
        state.actionError = null;
      })
      .addCase(updateTransaction.rejected, (state, action) => {
        state.actionError = extractErrorDetail(action.payload, 'Failed to update transaction.');
      })
      .addCase(deleteTransaction.fulfilled, (state, action) => {
        state.items = state.items.filter((t) => t.id !== action.payload);
        state.actionError = null;
      })
      .addCase(deleteTransaction.rejected, (state, action) => {
        state.actionError = extractErrorDetail(action.payload, 'Failed to delete transaction.');
      });
  },
});

export const { applyCategoryUpdate, clearActionError,clearCategorizedIds } = transactionSlice.actions;
export default transactionSlice.reducer;