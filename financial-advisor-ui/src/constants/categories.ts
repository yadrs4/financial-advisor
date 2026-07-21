/**
 * Mirrors categorization-service's Category enum exactly — Claude is
 * constrained to return only these values, so this list must stay in
 * sync with the backend enum by hand for now.
 *
 * TODO: once categories move to DynamoDB as the shared source of truth
 * (per project plan), replace this static array with a fetch — see
 * useCategories() below, which is the one place that needs to change.
 */
export const BUDGET_CATEGORIES = [
  'DINING',
  'GROCERIES',
  'TRANSPORT',
  'ENTERTAINMENT',
  'UTILITIES',
  'HEALTHCARE',
  'SHOPPING',
  'TRAVEL',
  'EDUCATION',
  'SUBSCRIPTIONS',
  'PERSONAL_CARE',
  'OTHER'
] as const;

export type BudgetCategory = (typeof BUDGET_CATEGORIES)[number];