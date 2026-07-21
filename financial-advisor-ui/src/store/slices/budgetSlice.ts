import { createAsyncThunk, createSlice } from '@reduxjs/toolkit';
import axios from 'axios';
import { budgetApi } from '../../api/budgetApi';
import type { BudgetGoalRequest, BudgetGoalResponse, BudgetProgressResponse } from '../../types';

interface BudgetState {
  goals: BudgetGoalResponse[];
  progress: BudgetProgressResponse[];
  status: 'idle' | 'loading' | 'failed';
  actionError: string | null;
}

const initialState: BudgetState = { goals: [], progress: [], status: 'idle', actionError: null };

export const fetchGoals = createAsyncThunk('budgets/fetchGoals', () => budgetApi.getGoals());
export const fetchProgress = createAsyncThunk('budgets/fetchProgress', () =>
  budgetApi.getProgress()
);

export const createGoal = createAsyncThunk(
  'budgets/create',
  async (request: BudgetGoalRequest, { rejectWithValue }) => {
    try {
      return await budgetApi.createGoal(request);
    } catch (err) {
      if (axios.isAxiosError(err) && err.response?.data) {
        return rejectWithValue(err.response.data);
      }
      throw err;
    }
  }
);

export const updateGoal = createAsyncThunk(
  'budgets/update',
  async (
    { goalId, request }: { goalId: string; request: BudgetGoalRequest },
    { rejectWithValue }
  ) => {
    try {
      return await budgetApi.updateGoal(goalId, request);
    } catch (err) {
      if (axios.isAxiosError(err) && err.response?.data) {
        return rejectWithValue(err.response.data);
      }
      throw err;
    }
  }
);

export const deleteGoal = createAsyncThunk(
  'budgets/delete',
  async (goalId: string, { rejectWithValue }) => {
    try {
      await budgetApi.deleteGoal(goalId);
      return goalId;
    } catch (err) {
      if (axios.isAxiosError(err) && err.response?.data) {
        return rejectWithValue(err.response.data);
      }
      throw err;
    }
  }
);

const budgetSlice = createSlice({
  name: 'budgets',
  initialState,
  reducers: {
    clearActionError: (state) => {
      state.actionError = null;
    },
  },
  extraReducers: (builder) => {
    builder
      .addCase(fetchGoals.pending, (state) => {
        state.status = 'loading';
      })
      .addCase(fetchGoals.fulfilled, (state, action) => {
        state.status = 'idle';
        state.goals = action.payload;
      })
      .addCase(fetchProgress.fulfilled, (state, action) => {
        state.progress = action.payload;
      })
      .addCase(createGoal.fulfilled, (state, action) => {
        state.goals.push(action.payload);
        state.actionError = null;
      })
      .addCase(createGoal.rejected, (state, action) => {
        state.actionError =
          (action.payload as { detail?: string; title?: string } | undefined)?.detail ??
          'Failed to create budget goal.';
      })
      .addCase(updateGoal.fulfilled, (state, action) => {
        const index = state.goals.findIndex((g) => g.id === action.payload.id);
        if (index !== -1) state.goals[index] = action.payload;
        state.actionError = null;
      })
      .addCase(updateGoal.rejected, (state, action) => {
        state.actionError =
          (action.payload as { detail?: string; title?: string; } | undefined)?.detail ??
          'Failed to update budget goal.';
      })
      .addCase(deleteGoal.fulfilled, (state, action) => {
        state.goals = state.goals.filter((g) => g.id !== action.payload);
      })
      .addCase(deleteGoal.rejected, (state, action) => {
        state.actionError =
          (action.payload as { detail?: string; title?: string } | undefined)?.detail ??
          'Failed to delete budget goal.';
      });
  },
});

export const { clearActionError } = budgetSlice.actions;
export default budgetSlice.reducer;