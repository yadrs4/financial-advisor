import { NavLink } from 'react-router-dom';
import { useAppDispatch, useAppSelector } from '../store/hooks';
import { logout } from '../store/slices/authSlice';
import type { UserType } from '../types';

const links = [
  { to: '/', label: 'Dashboard' },
  { to: '/transactions', label: 'Transactions' },
  { to: '/budgets', label: 'Budgets' },
  { to: '/insights', label: 'AI Insights' },
  { to: '/alerts', label: 'Alerts' },
];

const TIER_LABELS: Record<UserType, string> = {
  VIEW_ONLY: 'View Only',
  DEMO_USER: 'Demo',
  PREMIUM_USER: 'Premium',
};

export function Navbar() {
  const dispatch = useAppDispatch();
  const fullName = useAppSelector((state) => state.auth.fullName);
  const userType = useAppSelector((state) => state.auth.userType);

  return (
    <nav className="navbar">
      <div className="navbar-links">
        {links.map((link) => (
          <NavLink
            key={link.to}
            to={link.to}
            end={link.to === '/'}
            className={({ isActive }) => (isActive ? 'active' : '')}
          >
            {link.label}
          </NavLink>
        ))}
      </div>
      <div className="navbar-user">
        <span>{fullName}</span>
        {userType && (
          <span className={`tier-badge tier-badge-${userType.toLowerCase()}`}>
            {TIER_LABELS[userType]}
          </span>
        )}
        <button onClick={() => dispatch(logout())}>Log out</button>
      </div>
    </nav>
  );
}