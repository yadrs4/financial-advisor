import { createAsyncThunk, createSlice } from '@reduxjs/toolkit';
import axios from 'axios';
import { alertApi } from '../../api/alertApi';
import type { AlertPreferenceRequest, AlertPreferenceResponse, AlertResponse } from '../../types';

interface AlertState {
  items: AlertResponse[];
  preferences: AlertPreferenceResponse | null;
  status: 'idle' | 'loading' | 'failed';
  actionError: string | null;
  preferencesSaveStatus: 'idle' | 'saving' | 'saved';
}

const initialState: AlertState = {
  items: [],
  preferences: null,
  status: 'idle',
  actionError: null,
  preferencesSaveStatus: 'idle',
};

export const fetchAlerts = createAsyncThunk('alerts/fetch', (month?: string) =>
  alertApi.getAlerts(month)
);

export const fetchPreferences = createAsyncThunk('alerts/fetchPreferences', () =>
  alertApi.getPreferences()
);

export const updatePreferences = createAsyncThunk(
  'alerts/updatePreferences',
  async (request: AlertPreferenceRequest, { rejectWithValue }) => {
    try {
      return await alertApi.updatePreferences(request);
    } catch (err) {
      if (axios.isAxiosError(err) && err.response?.data) {
        return rejectWithValue(err.response.data);
      }
      throw err;
    }
  }
);

const alertSlice = createSlice({
  name: 'alerts',
  initialState,
  reducers: {
    clearActionError: (state) => {
      state.actionError = null;
    },
    clearSaveStatus: (state) => {
    state.preferencesSaveStatus = 'idle';
    },
  },
  extraReducers: (builder) => {
    builder
      .addCase(fetchAlerts.pending, (state) => {
        state.status = 'loading';
      })
      .addCase(fetchAlerts.fulfilled, (state, action) => {
        state.status = 'idle';
        state.items = action.payload;
      })
      .addCase(fetchAlerts.rejected, (state) => {
        state.status = 'failed';
      })
      .addCase(fetchPreferences.fulfilled, (state, action) => {
        state.preferences = action.payload;
      })
      .addCase(updatePreferences.pending, (state) => {
        state.preferencesSaveStatus = 'saving';
      })
      .addCase(updatePreferences.fulfilled, (state, action) => {
        state.preferences = action.payload;
        state.actionError = null;
        state.preferencesSaveStatus = 'saved';
      })
      .addCase(updatePreferences.rejected, (state, action) => {
        state.preferencesSaveStatus = 'idle';
        state.actionError =
          (action.payload as { detail?: string; title?: string } | undefined)?.detail ??
          'Failed to update notification preferences.';
      });
  },
});

export const { clearActionError } = alertSlice.actions;
export const { clearSaveStatus } = alertSlice.actions;
export default alertSlice.reducer;