import { createAsyncThunk, createSlice } from '@reduxjs/toolkit';
import axios from 'axios';
import { insightApi } from '../../api/insightApi';
import { extractErrorDetail } from '../../utils/errors';
import type { InsightResult } from '../../types';

interface InsightState {
  data: InsightResult | null;
  status: 'idle' | 'loading' | 'refreshing' | 'failed';
  actionError: string | null;
  lastRefreshWasNoOp: boolean; // true if the most recent refresh found the cache already fresh and skipped regeneration
}

const initialState: InsightState = { data: null, status: 'idle', actionError: null ,lastRefreshWasNoOp: false, };

export const fetchInsights = createAsyncThunk('insights/fetch', () => insightApi.getInsights());

export const refreshInsights = createAsyncThunk(
  'insights/refresh',
  async (_: void, { getState, rejectWithValue }) => {
    try {
      const state = getState() as { insights: InsightState };
      const previousGeneratedAt = state.insights.data?.generatedAt ?? null;
      const result = await insightApi.refresh();
      return { result, previousGeneratedAt };
    } catch (err) {
      if (axios.isAxiosError(err) && err.response?.data) {
        return rejectWithValue(err.response.data);
      }
      throw err;
    }
  }
);

const insightSlice = createSlice({
  name: 'insights',
  initialState,
  reducers: {
    clearActionError: (state) => {
      state.actionError = null;
    },
  },
  extraReducers: (builder) => {
    builder
      .addCase(fetchInsights.pending, (state) => {
        state.status = 'loading';
      })
      .addCase(fetchInsights.fulfilled, (state, action) => {
        state.status = 'idle';
        state.data = action.payload;
      })
      .addCase(fetchInsights.rejected, (state) => {
        state.status = 'failed';
      })
      .addCase(refreshInsights.pending, (state) => {
        state.status = 'refreshing';
      })
      .addCase(refreshInsights.fulfilled, (state, action) => {
        state.status = 'idle';
        state.data = action.payload.result;
        state.actionError = null;
        state.lastRefreshWasNoOp =
          action.payload.previousGeneratedAt === action.payload.result.generatedAt;
      })
      .addCase(refreshInsights.rejected, (state, action) => {
        state.status = 'idle';
        state.lastRefreshWasNoOp = false;
        state.actionError = extractErrorDetail(action.payload, 'Failed to refresh insights.');
      });
  },
});

export const { clearActionError } = insightSlice.actions;
export default insightSlice.reducer;