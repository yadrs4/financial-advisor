import { useEffect, useRef, useState } from 'react';
import { Link } from 'react-router-dom';
import { Pie, PieChart, ResponsiveContainer, Sector, Tooltip } from 'recharts';
import { useAppDispatch, useAppSelector } from '../store/hooks';
import { fetchInsights } from '../store/slices/insightSlice';
import { fetchProgress } from '../store/slices/budgetSlice';
import { fetchAlerts } from '../store/slices/alertSlice';
import { ProgressBar } from '../components/ProgressBar';
import { CurrentMonthLabel } from '../components/CurrentMonthLabel';

const PIE_COLORS = ['#1F6F54', '#C48A1C', '#4A5745', '#B23A34', '#7C9895'];

// Color now lives on the data itself (pieData[i].fill below),
// and this shape function just renders recharts' own Sector primitive
// reading that fill from the segment's payload.
function PieSliceShape(props: any) {
  return <Sector {...props} fill={props.payload.fill} />;
}

export function DashboardPage() {
  const dispatch = useAppDispatch();
  const insights = useAppSelector((state) => state.insights.data);
  const insightsStatus = useAppSelector((state) => state.insights.status);
  const progress = useAppSelector((state) => state.budgets.progress);
  const alerts = useAppSelector((state) => state.alerts.items);
  const [slowLoad, setSlowLoad] = useState(false);
  const slowLoadTimer = useRef<ReturnType<typeof setTimeout> | null>(null);

  useEffect(() => {
    dispatch(fetchInsights());
    dispatch(fetchProgress());
    dispatch(fetchAlerts());
  }, [dispatch]);

  // Same reasoning as InsightsPage: a real cache hit resolves almost
  // instantly, a cache miss means a real Claude call is in flight and
  // realistically takes a few seconds — only escalate the message if
  // we're still waiting after a short delay, so a fast response never
  // shows the "generating" text at all.
  useEffect(() => {
    if (insightsStatus === 'loading' || insightsStatus === 'refreshing') {
      slowLoadTimer.current = setTimeout(() => setSlowLoad(true), 900);
    } else {
      if (slowLoadTimer.current) clearTimeout(slowLoadTimer.current);
      setSlowLoad(false);
    }
    return () => {
      if (slowLoadTimer.current) clearTimeout(slowLoadTimer.current);
    };
  }, [insightsStatus]);

  const currentMonth = new Date().toISOString().slice(0, 7);
  const alertsThisMonth = alerts.filter((a) => a.month === currentMonth).length;

  const topSpentCategories = [...progress]
    .sort((a, b) => b.spentAmount - a.spentAmount)
    .slice(0, 4);

  // fill now travels with each data point, read by PieSliceShape above —
  // this is the one array both the chart and the legend below derive
  // their colors from, so the two can never drift out of sync.
  const pieData =
    insights?.topCategories.map((c, index) => ({
      name: c.category,
      value: c.totalSpent,
      fill: PIE_COLORS[index % PIE_COLORS.length],
    })) ?? [];

  return (
    <div className="dashboard-page">
      <div className="page-header">
        <h1>Dashboard</h1>
        <CurrentMonthLabel />
      </div>

      {(insightsStatus === 'loading' || insightsStatus === 'refreshing')?
       (
        <section className="dashboard-summary dashboard-summary-loading">
          <p className={slowLoad ? 'loading-slow' : undefined}>
            {slowLoad
              ? 'Generating fresh AI insights — this can take a few seconds...'
              : 'Loading your spending summary...'}
          </p>
        </section>
      )
      :
      insights && (
        <section className="dashboard-summary">
          <div className="dashboard-summary-header">
            <p>{insights.summary} <Link to="/insights" className="dashboard-link">View more</Link></p>
            <Link to="/insights" className="dashboard-link">
              View more insights →
            </Link>
          </div>
        </section>
      )
    }

      {alertsThisMonth > 0 && (
        <section className="dashboard-alert-banner">
          <span>
            {alertsThisMonth} budget alert{alertsThisMonth > 1 ? 's' : ''} this month
          </span>
          <Link to="/alerts" className="dashboard-link">
            View alerts →
          </Link>
        </section>
      )}

      <section>
        <div className="dashboard-section-header">
          <h2>Top Categories</h2>
        </div>

        {pieData.length > 0 ? (
          <div className="pie-chart-container">
            <ResponsiveContainer width="100%" height={240}>
              <PieChart>
                <Pie
                  data={pieData}
                  dataKey="value"
                  nameKey="name"
                  cx="50%"
                  cy="50%"
                  innerRadius={55}
                  outerRadius={90}
                  paddingAngle={2}
                  shape={PieSliceShape}
                />
                <Tooltip formatter={(value) => [`$${Number(value).toFixed(2)}`, undefined]} />
              </PieChart>
            </ResponsiveContainer>
            <ul className="pie-legend">
              {pieData.map((entry) => (
                <li key={entry.name}>
                  <span
                    className="pie-legend-swatch"
                    style={{ backgroundColor: entry.fill }}
                  />
                  {entry.name}
                  <span className="mono">${entry.value.toFixed(2)}</span>
                </li>
              ))}
            </ul>
          </div>
        ) : (
          <p className="dashboard-empty">No category data yet.</p>
        )}
      </section>

      <section className="dashboard-budgets">
        <div className="dashboard-section-header">
          <h2>Budget Progress</h2>
          <Link to="/budgets" className="dashboard-link">
            See all →
          </Link>
        </div>
        {topSpentCategories.map((p) => (
          <div key={p.goalId} className="budget-row">
            <span>{p.category.replace(/_/g, " ")}</span>
            <ProgressBar percentage={p.percentage} status={p.status} />
            <span className="mono">
              ${p.spentAmount.toFixed(2)} / ${p.limitAmount.toFixed(2)}
            </span>
          </div>
        ))}
      </section>
    </div>
  );
}