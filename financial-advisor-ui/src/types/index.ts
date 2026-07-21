export type UserType = 'VIEW_ONLY' | 'DEMO_USER' | 'PREMIUM_USER';

export interface SessionResponse {
  userId: string;
  email: string;
  fullName: string;
  userType: UserType;
  csrfToken: string | null;
}

export interface TransactionResponse {
  id: string;
  description: string;
  amount: number;
  type: 'INCOME' | 'EXPENSE';
  category: string;
  categorizationStatus: 'PENDING' | 'COMPLETED';
  date: string;
  notes: string | null;
  createdAt: string;
  updatedAt: string;
}

export interface PagedResponse<T> {
  content: T[];
  page: number;
  size: number;
  totalElements: number;
  totalPages: number;
  last: boolean;
}

export interface TransactionRequest {
  description: string;
  amount: number;
  type: 'INCOME' | 'EXPENSE';
  date: string;
  notes?: string;
}

export interface BudgetGoalResponse {
  id: string;
  category: string;
  limitAmount: number;
  warningThreshold: number;
}

export interface BudgetGoalRequest {
  category: string;
  limitAmount: number;
  warningThreshold: number;
}

export type AlertType = 'BUDGET_WARNING' | 'BUDGET_EXCEEDED' | null;

export interface BudgetProgressResponse {
  goalId: string;
  category: string;
  limitAmount: number;
  spentAmount: number;
  percentage: number;
  status: AlertType;
}

export interface CategoryInsight {
  category: string;
  totalSpent: number;
  percentOfTotal: number;
}

export interface Anomaly {
  merchant: string;
  amount: number;
  reason: string;
}

export interface InsightResult {
  userId: string;
  summary: string;
  topCategories: CategoryInsight[];
  tips: string[];
  anomalies: Anomaly[];
  generatedAt: string;
}

export type Category = string; // matches backend Category enum values, e.g. "DINING", "GROCERIES"


export interface AlertResponse {
  id: string;
  category: Category;
  alertType: AlertType;
  notificationTypes: string[]; // ["EMAIL","SMS"]
  month: string;
  limitAmount: number;
  spentAmount: number;
  percentage: number;
  sentAt: string;
  superseded:boolean;
}

export interface AlertPreferenceRequest {
  notificationTypes: string[];
  warningAlerts: boolean;
  exceededAlerts: boolean;
}


export interface AlertPreferenceResponse {
  userId: string;
  notificationTypes: string[]; // ["EMAIL","SMS"]
  warningAlerts: boolean;
  exceededAlerts: boolean;
}

export interface CategoryUpdateMessage {
  transactionId: string;
  category: string;
  categorizationStatus: 'COMPLETED';
}
export interface SkippedRow {
  rawLine: string;
  reason: string;
}

export interface CsvImportResponse {
  imported: TransactionResponse[];
  skipped: SkippedRow[];
}

export interface PlaidLinkTokenResponse {
  linkToken: string;
}

export interface PlaidStatusResponse {
  linked: boolean;
}

export type PlaidLinkStatus = 'NOT_LINKED' | 'ACTIVE' | 'PAUSED' | 'NEEDS_REPAIR';

export interface PlaidStatusResponse {
  status: PlaidLinkStatus;
}
