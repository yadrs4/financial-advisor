import { useEffect, useState, type SubmitEvent } from 'react';
import { useAppDispatch, useAppSelector } from '../store/hooks';
import {
  clearActionError,
  createGoal,
  deleteGoal,
  fetchGoals,
  fetchProgress,
  updateGoal,
} from '../store/slices/budgetSlice';
import { useCategories } from '../hooks/useCategories';
import { ProgressBar } from '../components/ProgressBar';
import type { BudgetGoalResponse } from '../types';
import { Toast } from '../components/Toast';
import { CurrentMonthLabel } from '../components/CurrentMonthLabel';

function EditGoalForm({
  goal,
  onDone,
}: {
  goal: BudgetGoalResponse;
  onDone: () => void;
}) {
  const dispatch = useAppDispatch();
  const [limitAmount, setLimitAmount] = useState(String(goal.limitAmount));
  const [warningThreshold, setWarningThreshold] = useState(String(goal.warningThreshold));

  const handleSave = async (e: SubmitEvent<HTMLFormElement>) => {
    e.preventDefault();
    const result = await dispatch(
      updateGoal({
        goalId: goal.id,
        request: {
          category: goal.category,
          limitAmount: parseFloat(limitAmount),
          warningThreshold: parseFloat(warningThreshold),
        },
      })
    );
    if (updateGoal.fulfilled.match(result)) {
      dispatch(fetchProgress());
      onDone();
    }
  };

  return (
    <form onSubmit={handleSave} className="edit-goal-form">
      <label className="field-label">
        Monthly limit
        <span className="input-with-prefix">
          <span className="input-affix">$</span>
          <input
            type="number"
            step="0.01"
            value={limitAmount}
            onChange={(e) => setLimitAmount(e.target.value)}
            required
          />
        </span>
      </label>

      <label className="field-label">
        Warning threshold
        <span className="input-with-suffix">
          <input
            type="number"
            min="1"
            max="100"
            value={warningThreshold}
            onChange={(e) => setWarningThreshold(e.target.value)}
            required
          />
          <span className="input-affix">%</span>
        </span>
      </label>

      <button type="submit">Save</button>
      <button type="button" onClick={onDone}>
        Cancel
      </button>
    </form>
  );
}

export function BudgetsPage() {
  const dispatch = useAppDispatch();
  const { goals, progress, actionError } = useAppSelector((state) => state.budgets);
  const categories = useCategories();

  const [category, setCategory] = useState('');
  const [limitAmount, setLimitAmount] = useState('');
  const [warningThreshold, setWarningThreshold] = useState('80');
  const [editingGoalId, setEditingGoalId] = useState<string | null>(null);

  useEffect(() => {
    dispatch(fetchGoals());
    dispatch(fetchProgress());
  }, [dispatch]);

  useEffect(() => {
    return () => {
      dispatch(clearActionError());
    };
  }, [dispatch]);

  const handleCreate = async (e: SubmitEvent<HTMLFormElement>) => {
    e.preventDefault();
    if (!category) return;

    const result = await dispatch(
      createGoal({
        category,
        limitAmount: parseFloat(limitAmount),
        warningThreshold: parseFloat(warningThreshold),
      })
    );
    if (createGoal.fulfilled.match(result)) {
      dispatch(fetchProgress());
      setCategory('');
      setLimitAmount('');
    }
  };

  const progressByGoalId = Object.fromEntries(progress.map((p) => [p.goalId, p]));
  const takenCategories = new Set(goals.map((g) => g.category));
  const availableCategories = categories.filter((c) => !takenCategories.has(c));

  const sortedGoals = [...goals].sort((a, b) => {
    const percentA = progressByGoalId[a.id]?.percentage ?? -1;
    const percentB = progressByGoalId[b.id]?.percentage ?? -1;
    return percentB - percentA;// highest percentage first
  });

  return (
    <div className="budgets-page">
      <h1>Budgets</h1>

      <Toast message={actionError} onDismiss={() => dispatch(clearActionError())} />

      <form onSubmit={handleCreate} className="add-goal-form">
        <label className="field-label">
          Category
          <select value={category} onChange={(e) => setCategory(e.target.value)} required>
            <option value="" disabled>
              Select a category
            </option>
            {availableCategories.map((c) => (
              <option key={c} value={c}>
                {c.replace(/_/g, " ")}
              </option>
            ))}
          </select>
        </label>

        <label className="field-label">
          Monthly limit
          <span className="input-with-prefix">
            <span className="input-affix">$</span>
            <input
              type="number"
              step="0.01"
              value={limitAmount}
              onChange={(e) => setLimitAmount(e.target.value)}
              required
            />
          </span>
        </label>

        <label className="field-label">
          Warning threshold
          <span className="input-with-suffix">
            <input
              type="number"
              min="1"
              max="100"
              value={warningThreshold}
              onChange={(e) => setWarningThreshold(e.target.value)}
              required
            />
            <span className="input-affix">%</span>
          </span>
        </label>

        <label className="field-label">
          &nbsp;
          <button type="submit" disabled={availableCategories.length === 0 || !category}>
            Add Budget Goal
          </button>
        </label>
      </form>

      <div className="budget-progress-header">
        <h2>Budget Progress</h2>
        <CurrentMonthLabel />
      </div>

      <div className="goals-list">
        {sortedGoals.map((goal) => {
          const p = progressByGoalId[goal.id];
          const isEditing = editingGoalId === goal.id;
          return (
            <div key={goal.id} className="goal-card">
              <div className="goal-header">
                <span>{goal.category.replace(/_/g, " ")}</span>
                {!isEditing && (
                  <div className="goal-actions">
                    <button onClick={() => setEditingGoalId(goal.id)}>Edit</button>
                    <button onClick={() => dispatch(deleteGoal(goal.id))}>Delete</button>
                  </div>
                )}
              </div>

              {isEditing ? (
                <EditGoalForm goal={goal} onDone={() => setEditingGoalId(null)} />
              ) : (
                p && (
                  <>
                    <ProgressBar percentage={p.percentage} status={p.status} />
                    <span className="mono">
                      ${p.spentAmount.toFixed(2)} / ${p.limitAmount.toFixed(2)} ({p.percentage}%)
                    </span>
                  </>
                )
              )}
            </div>
          );
        })}
      </div>
    </div>
  );
}