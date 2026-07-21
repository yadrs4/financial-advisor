import { createAsyncThunk, createSlice } from '@reduxjs/toolkit';
import axios from 'axios';
import { authApi } from '../../api/authApi';
import type { SessionResponse, UserType } from '../../types';

interface AuthState {
  isAuthenticated: boolean;
  userId: string | null;
  email: string | null;
  fullName: string | null;
  userType: UserType | null;
  csrfToken: string | null;
  status: 'idle' | 'loading' | 'failed';
  sessionChecked: boolean;
  error: string | null;
}

const initialState: AuthState = {
  isAuthenticated: false,
  userId: null,
  email: null,
  fullName: null,
  userType: null,
  csrfToken: null,
  status: 'idle',
  sessionChecked: false,
  error: null,
};

export const login = createAsyncThunk(
  'auth/login',
  async ({ email, password }: { email: string; password: string }, { rejectWithValue }) => {
    try {
      return await authApi.login(email, password);
    } catch (err) {
      if (axios.isAxiosError(err) && err.response?.data) {
        return rejectWithValue(err.response.data);
      }
      throw err;
    }
  }
);

export const checkSession = createAsyncThunk('auth/checkSession', async (_: void, { rejectWithValue }) => {
  try {
    return await authApi.getSession();
  } catch {
    return rejectWithValue(null);
  }
});

export const logout = createAsyncThunk('auth/logout', async () => {
  await authApi.logout();
});

function applySession(state: AuthState, session: SessionResponse) {
  state.isAuthenticated = true;
  state.userId = session.userId;
  state.email = session.email;
  state.fullName = session.fullName;
  state.userType = session.userType;
  state.csrfToken = session.csrfToken;
}

function clearSession(state: AuthState) {
  state.isAuthenticated = false;
  state.userId = null;
  state.email = null;
  state.fullName = null;
  state.userType = null;
  state.csrfToken = null;
}

const authSlice = createSlice({
  name: 'auth',
  initialState,
  reducers: {
    // Local-only state clear — used by axiosClient's 401 response
    // interceptor. Does NOT call the backend. A 401 means the session
    // was already invalid server-side (e.g. a first-time visitor who
    // was never logged in); there's nothing left to log out of.
    clearAuthState: (state) => {
      clearSession(state);
    },
  },
  extraReducers: (builder) => {
    builder
        .addCase(login.pending, (state) => {
        state.status = 'loading';
        state.error = null;
      })
      .addCase(login.fulfilled, (state, action) => {
        state.status = 'idle';
        applySession(state, action.payload);
      })
      .addCase(login.rejected, (state, action) => {
        state.status = 'failed';
        state.error =
          (action.payload as { detail?: string; title?: string } | undefined)?.detail ??
          'Invalid email or password.';
      })
      .addCase(checkSession.fulfilled, (state, action) => {
        applySession(state, action.payload);
        state.sessionChecked = true;
      })
      .addCase(checkSession.rejected, (state) => {
        clearSession(state);
        state.sessionChecked = true;
      })
      .addCase(logout.fulfilled, (state) => {
        clearSession(state);
      });
  },
});

export const { clearAuthState } = authSlice.actions;
export default authSlice.reducer;