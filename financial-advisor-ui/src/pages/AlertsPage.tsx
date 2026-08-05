import { useEffect, useState } from 'react';
import { useAppDispatch, useAppSelector } from '../store/hooks';
import { clearActionError,clearSaveStatus, fetchAlerts, fetchPreferences, updatePreferences } from '../store/slices/alertSlice';
import { AlertTypeIndicator } from '../components/AlertTypeIndicator';
import { Toast } from '../components/Toast';

function currentMonth(): string {
  return new Date().toISOString().slice(0, 7);
}

export function AlertsPage() {
  const dispatch = useAppDispatch();
  const { items, preferences, status, actionError, preferencesSaveStatus } = useAppSelector(
    (state) => state.alerts
  );
  const [monthFilter, setMonthFilter] = useState(currentMonth());

  useEffect(() => {
    dispatch(fetchAlerts(monthFilter || undefined));
    dispatch(fetchPreferences());
  }, [dispatch, monthFilter]);

  useEffect(() => {
    return () => {
      dispatch(clearActionError());
    };
  }, [dispatch]);

  useEffect(() => {
    if (preferencesSaveStatus === 'saved') {
      const timer = setTimeout(() => dispatch(clearSaveStatus()), 2000);
      return () => clearTimeout(timer);
    }
  }, [preferencesSaveStatus, dispatch]);

  const toggleNotificationType = (type: 'EMAIL' | 'SMS') => {
    if (!preferences) return;
    const has = preferences.notificationTypes.includes(type);
    const notificationTypes = has
      ? preferences.notificationTypes.filter((t) => t !== type)
      : [...preferences.notificationTypes, type];
    dispatch(
      updatePreferences({
        notificationTypes,
        warningAlerts: preferences.warningAlerts,
        exceededAlerts: preferences.exceededAlerts,
      })
    );
  };

  const toggleFlag = (key: 'warningAlerts' | 'exceededAlerts') => {
    if (!preferences) return;
    dispatch(
      updatePreferences({
        notificationTypes: preferences.notificationTypes,
        warningAlerts: key === 'warningAlerts' ? !preferences.warningAlerts : preferences.warningAlerts,
        exceededAlerts: key === 'exceededAlerts' ? !preferences.exceededAlerts : preferences.exceededAlerts,
      })
    );
  };

  // Active alerts first, superseded ones after — within a fixed
  // sentAt-descending order otherwise, so a superseded entry never
  // jumps ahead of a currently-active one just because it fired later.
  const sortedItems = [...items].sort((a, b) => {
    if (a.superseded !== b.superseded) return a.superseded ? 1 : -1;
    return new Date(b.sentAt).getTime() - new Date(a.sentAt).getTime();
  });

  return (
    <div className="alerts-page">
      <div className="alerts-header">
        <h1>Alerts</h1>
        <Toast message={actionError} onDismiss={() => dispatch(clearActionError())} />

        <input
          type="month"
          value={monthFilter}
          onChange={(e) => setMonthFilter(e.target.value)}
          placeholder="Filter by month"
        />
      </div>

      {status === 'loading' && <p>Loading...</p>}

      <section className="alerts-list">
        {items.length === 0 && status === 'idle' && <p>No alerts.</p>}
        {sortedItems.map((alert) => (
          <div key={alert.id} className={`alert-row${alert.superseded ? ' alert-row-superseded' : ''}`}>
            <span>{alert.category.replace(/_/g, " ")}</span>
            <AlertTypeIndicator alertType={alert.alertType} />
            <span>{alert.percentage.toFixed(1)}%</span>
            <span>
              ${alert.spentAmount.toFixed(2)} / ${alert.limitAmount.toFixed(2)} ({alert.month})
            </span>
            <span>{alert.notificationTypes.join(', ')}</span>
            <span>{new Date(alert.sentAt).toLocaleDateString()}</span>
            {alert.superseded && (
              <div className="alert-superseded-note">
                <span className="alert-superseded-badge">Superseded</span>
                <span className="alert-superseded-text">
                  Replaced by a newer alert after this category's budget limit changed this month
                </span>
              </div>
            )}
          </div>
        ))}
      </section>

      {preferences && (
        <section className="alert-preferences">
          <div className="preferences-header">
            <h2>Notification Preferences</h2>
            {preferencesSaveStatus === 'saving' && (
              <span className="save-indicator saving">Saving...</span>
            )}
            {preferencesSaveStatus === 'saved' && (
              <span className="save-indicator saved">Saved</span>
            )}
          </div>

          <label>
            <input
              type="checkbox"
              checked={preferences.notificationTypes.includes('EMAIL')}
              onChange={() => toggleNotificationType('EMAIL')}
            />
            Email
          </label>
          <label>
            <input
              type="checkbox"
              checked={preferences.notificationTypes.includes('SMS')}
              onChange={() => toggleNotificationType('SMS')}
            />
            SMS
          </label>
          <label>
            <input
              type="checkbox"
              checked={preferences.warningAlerts}
              onChange={() => toggleFlag('warningAlerts')}
            />
            Warning alerts
          </label>
          <label>
            <input
              type="checkbox"
              checked={preferences.exceededAlerts}
              onChange={() => toggleFlag('exceededAlerts')}
            />
            Exceeded alerts
          </label>
        </section>
      )}
    </div>
  );
}