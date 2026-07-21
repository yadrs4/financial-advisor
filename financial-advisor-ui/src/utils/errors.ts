interface KnownErrorShape {
  detail?: string;
  title?: string;
  message?: string;
  error?: string;
}

export function extractErrorDetail(payload: unknown, fallback: string): string {
  const err = payload as KnownErrorShape | undefined;
  return err?.detail ?? err?.message ?? err?.title ?? err?.error ?? fallback;
}