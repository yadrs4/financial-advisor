import { BUDGET_CATEGORIES } from '../constants/categories';

/**
 * Returns the list of valid budget categories. Currently reads from a
 * static constant mirroring the backend enum. Once category data moves
 * to DynamoDB and is exposed via an internal endpoint, this becomes the
 * only file that needs to change — swap the static return for a fetch
 * (e.g. via a categorySlice + useAppSelector), and every caller of this
 * hook keeps working unmodified.
 */
export function useCategories(): readonly string[] {
  return BUDGET_CATEGORIES;
}