import { useState, type SubmitEvent } from 'react';
import { useNavigate } from 'react-router-dom';
import { useAppDispatch, useAppSelector } from '../store/hooks';
import { login } from '../store/slices/authSlice';

function CopyIcon() {
  return (
    <svg width="12" height="12" viewBox="0 0 24 24" fill="none" stroke="currentColor"
         strokeWidth="2" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
      <rect x="9" y="9" width="13" height="13" rx="2" />
      <path d="M5 15H4a2 2 0 0 1-2-2V4a2 2 0 0 1 2-2h9a2 2 0 0 1 2 2v1" />
    </svg>
  );
}

function CheckIcon() {
  return (
    <svg width="12" height="12" viewBox="0 0 24 24" fill="none" stroke="currentColor"
         strokeWidth="2.5" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
      <polyline points="20 6 9 17 4 12" />
    </svg>
  );
}

function CopyableCode({ value }: { value: string }) {
  const [copied, setCopied] = useState(false);

  const handleCopy = () => {
    navigator.clipboard.writeText(value);
    setCopied(true);
    setTimeout(() => setCopied(false), 1200);
  };

  return (
    <code onClick={handleCopy} className={copied ? 'copied' : ''} title="Click to copy">
      {value}
      <span className="copy-icon">{copied ? <CheckIcon /> : <CopyIcon />}</span>
    </code>
  );
}

function DemoCredentialsHint() {
  const viewOnlyPassword = import.meta.env.VITE_VIEWONLY_PASSWORD;

  return (
    <div className="demo-credentials-hint">
      <p className="demo-credentials-title">Try it without signing up:</p>

      <div className="demo-credentials-row">
        <span className="demo-credentials-label">Read-only</span>
        <CopyableCode value="viewonly@financialadvisor.com" />
        {viewOnlyPassword ? (
          <CopyableCode value={viewOnlyPassword} />
        ) : (
          <span className="demo-credentials-unavailable">password unavailable</span>
        )}
      </div>

      <div className="demo-credentials-row">
        <span className="demo-credentials-label">Interactive</span>
        <CopyableCode value="demouser@financialadvisor.com" />
        <span className="demo-credentials-note">Password upon request</span>
      </div>
    </div>
  );
}

export function LoginPage() {
  const [email, setEmail] = useState('');
  const [password, setPassword] = useState('');
  const dispatch = useAppDispatch();
  const navigate = useNavigate();
  const { status, error } = useAppSelector((state) => state.auth);

  const handleSubmit = async (e: SubmitEvent) => {
    e.preventDefault();
    const result = await dispatch(login({ email, password }));
    if (login.fulfilled.match(result)) {
      navigate('/');
    }
  };

  return (
    <div className="login-page">
      <DemoCredentialsHint />
      <form onSubmit={handleSubmit}>
        <h1>AI-Powered Financial Advisor</h1>
        <input
          type="email"
          value={email}
          onChange={(e) => setEmail(e.target.value)}
          placeholder="Email"
        />
        <input
          type="password"
          value={password}
          onChange={(e) => setPassword(e.target.value)}
          placeholder="Password"
        />
        <button type="submit" disabled={status === 'loading'}>
          {status === 'loading' ? 'Logging in...' : 'Log in'}
        </button>
        {error && <p className="error">{error}</p>}
      </form>
    </div>
  );
}