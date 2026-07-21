import { useEffect, useRef, useState } from 'react';
import { useAppDispatch, useAppSelector } from '../store/hooks';
import { clearActionError, fetchInsights, refreshInsights } from '../store/slices/insightSlice';
import { Toast } from '../components/Toast';
import { CurrentMonthLabel } from '../components/CurrentMonthLabel';

function RefreshIcon() {
  return (
    <svg
      className="refresh-icon"
      width="14"
      height="14"
      viewBox="0 0 24 24"
      fill="none"
      stroke="currentColor"
      strokeWidth="2"
      strokeLinecap="round"
      strokeLinejoin="round"
      aria-hidden="true"
    >
      <polyline points="23 4 23 10 17 10" />
      <polyline points="1 20 1 14 7 14" />
      <path d="M3.51 9a9 9 0 0 1 14.85-3.36L23 10M1 14l4.64 4.36A9 9 0 0 0 20.49 15" />
    </svg>
  );
}

function TipIcon() {
  return (
    <svg
      width="16"
      height="16"
      viewBox="0 0 24 24"
      fill="none"
      stroke="currentColor"
      strokeWidth="2"
      strokeLinecap="round"
      strokeLinejoin="round"
      aria-hidden="true"
    >
      <path d="M9 18h6M10 22h4M12 2a7 7 0 0 0-4 12.7V17h8v-2.3A7 7 0 0 0 12 2Z" />
    </svg>
  );
}

export function InsightsPage() {
  const dispatch = useAppDispatch();
  const { data, status, actionError, lastRefreshWasNoOp } = useAppSelector((state) => state.insights);
  const [showRefreshNote, setShowRefreshNote] = useState(false);
  const [slowLoad, setSlowLoad] = useState(false);
  const slowLoadTimer = useRef<ReturnType<typeof setTimeout> | null>(null);

  useEffect(() => {
    dispatch(fetchInsights());
  }, [dispatch]);

  // A real cache hit resolves almost immediately; a cache miss means an
  // actual Claude call is in flight, which realistically takes a few
  // seconds. Rather than guess up front, wait briefly and only escalate
  // the message if we're still waiting — honest either way, since a fast
  // response never shows the "generating" message at all.
  useEffect(() => {
    if (status === 'loading' || status === 'refreshing') {
      slowLoadTimer.current = setTimeout(() => setSlowLoad(true), 900);
    } else {
      if (slowLoadTimer.current) clearTimeout(slowLoadTimer.current);
      setSlowLoad(false);
    }
    return () => {
      if (slowLoadTimer.current) clearTimeout(slowLoadTimer.current);
    };
  }, [status]);

  useEffect(() => {
    return () => {
      dispatch(clearActionError());
    };
  }, [dispatch]);

  const handleRefresh = async () => {
    const result = await dispatch(refreshInsights());
    if (refreshInsights.fulfilled.match(result)) {
      setShowRefreshNote(true);
      setTimeout(() => setShowRefreshNote(false), 3000);
    }
  };

  const loadingMessage = slowLoad
    ? 'Generating fresh AI insights — this can take a few seconds...'
    : 'Loading insights...';

  return (
    <div className="insights-page">
      <Toast message={actionError} onDismiss={() => dispatch(clearActionError())} />

      <div className="page-header">
        <div className="page-header-left">
          <h1>AI Insights</h1>
          <CurrentMonthLabel />
        </div>
        <div className="page-header-right">
          {showRefreshNote && (
            <span className="refresh-note">
              {lastRefreshWasNoOp ? 'Already up to date ' : 'Refreshed'}
            </span>
          )}
          <button
            className="refresh-button"
            onClick={handleRefresh}
            disabled={status === 'refreshing'}
          >
            <RefreshIcon />
            {status === 'refreshing' ? 'Refreshing...' : 'Refresh Insights'}
          </button>
        </div>
      </div>

      {(status === 'loading' || status === 'refreshing') && (
        <p className={slowLoad ? 'loading-slow' : undefined}>{loadingMessage}</p>
      )}

      {data && (
        <>
          <section className="insights-summary">
            <p>{data.summary}</p>
            <small>Generated {new Date(data.generatedAt).toLocaleString()}</small>
          </section>

          <section className="insights-tips">
            <h2>Tips</h2>
            <div className="tips-grid">
              {(data.tips ?? []).map((tip, i) => (
                <div key={i} className="tip-card">
                  <div className="tip-card-header">
                    <TipIcon />
                    <span className="tip-card-number">Tip {String(i + 1).padStart(2, '0')}</span>
                  </div>
                  <p className="tip-card-text">{tip}</p>
                </div>
              ))}
            </div>
          </section>

          <section className="insights-anomalies">
            <h2>Anomalies</h2>
            {(data.anomalies ?? []).length === 0 && <p>No anomalies detected this period.</p>}
            {(data.anomalies ?? []).map((a, i) => (
              <div key={i} className="anomaly-row">
                <strong>{a.merchant}</strong> — ${a.amount.toFixed(2)}
                <p>{a.reason}</p>
              </div>
            ))}
          </section>

           <section className="insights-categories">
            <h2>Top Categories</h2>
            {(data.topCategories ?? []).map((c) => (
              <div key={c.category} className="category-row">
                <span>{c.category}</span>
                <span>${c.totalSpent.toFixed(2)}</span>
                <span>{c.percentOfTotal}%</span>
              </div>
            ))}
          </section>
        </>
      )}
    </div>
  );
}