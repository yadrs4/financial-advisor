import axiosClient from './axiosClient';
import type { BudgetGoalRequest, BudgetGoalResponse, BudgetProgressResponse } from '../types';

export const budgetApi = {
  getGoals: () => axiosClient.get<BudgetGoalResponse[]>('/api/budgets').then((r) => r.data),

  getProgress: () =>
    axiosClient.get<BudgetProgressResponse[]>('/api/budgets/progress').then((r) => r.data),

  createGoal: (request: BudgetGoalRequest) =>
    axiosClient.post<BudgetGoalResponse>('/api/budgets', request).then((r) => r.data),

  updateGoal: (goalId: string, request: BudgetGoalRequest) =>
    axiosClient.put<BudgetGoalResponse>(`/api/budgets/${goalId}`, request).then((r) => r.data),

  deleteGoal: (goalId: string) =>
    axiosClient.delete<void>(`/api/budgets/${goalId}`).then((r) => r.data),
};