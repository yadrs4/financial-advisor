import { createAsyncThunk, createSlice } from '@reduxjs/toolkit';
import axios from 'axios';
import { plaidApi } from '../../api/plaidApi';
import { extractErrorDetail } from '../../utils/errors';
import type { PlaidLinkStatus } from '../../types';

interface PlaidState {
  linkToken: string | null;
  status: PlaidLinkStatus;
  actionStatus: 'idle' | 'creatingLinkToken' | 'exchanging' | 'disconnecting' | 'reactivating' | 'failed';
  actionError: string | null;
  isUpdateMode: boolean;

}

const initialState: PlaidState = {
  linkToken: null,
  status: 'NOT_LINKED',
  actionStatus: 'idle',
  actionError: null,
  isUpdateMode: false
};

export const createLinkToken = createAsyncThunk(
  'plaid/createLinkToken',
  async (_: void, { rejectWithValue }) => {
    try {
      return await plaidApi.createLinkToken();
    } catch (err) {
      if (axios.isAxiosError(err) && err.response?.data) return rejectWithValue(err.response.data);
      throw err;
    }
  }
);

export const exchangePublicToken = createAsyncThunk(
  'plaid/exchangePublicToken',
  async (publicToken: string, { rejectWithValue }) => {
    try {
      return await plaidApi.exchangePublicToken(publicToken); // now returns PlaidStatusResponse
    } catch (err) {
      if (axios.isAxiosError(err) && err.response?.data) return rejectWithValue(err.response.data);
      throw err;
    }
  }
);

export const fetchPlaidStatus = createAsyncThunk('plaid/fetchStatus', () => plaidApi.getStatus());

export const disconnectPlaid = createAsyncThunk(
  'plaid/disconnect',
  async (_: void, { rejectWithValue }) => {
    try {
      return await plaidApi.disconnect(); // now returns PlaidStatusResponse
    } catch (err) {
      if (axios.isAxiosError(err) && err.response?.data) return rejectWithValue(err.response.data);
      throw err;
    }
  }
);

export const createUpdateModeLinkToken = createAsyncThunk(
  'plaid/createUpdateModeLinkToken',
  async (_: void, { rejectWithValue }) => {
    try {
      return await plaidApi.createUpdateModeLinkToken();
    } catch (err) {
      if (axios.isAxiosError(err) && err.response?.data) return rejectWithValue(err.response.data);
      throw err;
    }
  }
);

export const reactivatePlaid = createAsyncThunk(
  'plaid/reactivate',
  async (_: void, { rejectWithValue }) => {
    try {
      return await plaidApi.reactivate();
    } catch (err) {
      if (axios.isAxiosError(err) && err.response?.data) return rejectWithValue(err.response.data);
      throw err;
    }
  }
);

const plaidSlice = createSlice({
  name: 'plaid',
  initialState,
  reducers: {
    clearActionError: (state) => {
      state.actionError = null;
    },
  },
  extraReducers: (builder) => {
    builder
      .addCase(createLinkToken.pending, (state) => {
        state.actionStatus = 'creatingLinkToken';
      })
      .addCase(createLinkToken.fulfilled, (state, action) => {
        state.actionStatus = 'idle';
        state.linkToken = action.payload.linkToken;
        state.isUpdateMode = false;
      })
      .addCase(createLinkToken.rejected, (state, action) => {
        state.actionStatus = 'failed';
        state.actionError = extractErrorDetail(action.payload, 'Failed to start bank connection.');
      })
      .addCase(exchangePublicToken.pending, (state) => {
        state.actionStatus = 'exchanging';
      })
      .addCase(exchangePublicToken.fulfilled, (state,action) => {
        state.actionStatus = 'idle';
        state.status = action.payload.status;
        state.linkToken = null;
      })
      .addCase(exchangePublicToken.rejected, (state, action) => {
        state.actionStatus = 'failed';
        state.actionError = extractErrorDetail(action.payload, 'Failed to connect bank account.');
      })
      .addCase(fetchPlaidStatus.fulfilled, (state, action) => {
        state.status = action.payload.status;
      })
      .addCase(disconnectPlaid.pending, (state) => {
        state.actionStatus = 'disconnecting';
      })
      .addCase(disconnectPlaid.fulfilled, (state, action) => {
        state.actionStatus = 'idle';
        state.status = action.payload.status;
        state.linkToken = null;
      })
      .addCase(disconnectPlaid.rejected, (state, action) => {
        state.actionStatus = 'idle';
        state.actionError = extractErrorDetail(action.payload, 'Failed to disconnect bank account.');
      })
      .addCase(reactivatePlaid.pending, (state) => {
        state.actionStatus = 'reactivating';
      })
      .addCase(reactivatePlaid.fulfilled, (state, action) => {
        state.actionStatus = 'idle';
        state.status = action.payload.status;
        state.linkToken = null;
        state.isUpdateMode = false;

      })
      .addCase(reactivatePlaid.rejected, (state, action) => {
        state.actionStatus = 'idle';
        state.actionError = extractErrorDetail(action.payload, 'Failed to resume bank sync.');
      })
      .addCase(createUpdateModeLinkToken.fulfilled, (state, action) => {
        state.linkToken = action.payload.linkToken;
        state.isUpdateMode = true;
      });
  },
});

export const { clearActionError } = plaidSlice.actions;
export default plaidSlice.reducer;