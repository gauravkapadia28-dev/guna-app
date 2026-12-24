import React from 'react';
import { ArrowLeft } from 'lucide-react';

export function PageHeader({
  title,
  subtitle,
  onBack,
  action,
}: {
  title: string;
  subtitle?: string;
  onBack?: () => void;
  action?: React.ReactNode;
}) {
  return (
    <div className="mb-6 flex flex-col gap-3">
      {onBack && (
        <div className="flex items-center justify-between gap-4">
          <button
            type="button"
            onClick={onBack}
            className="inline-flex min-h-[44px] items-center gap-2 -ml-2 px-2 text-sm font-medium text-[var(--muted)] hover:text-[var(--fg)] transition-colors whitespace-nowrap shrink-0 cursor-pointer"
          >
            <ArrowLeft className="h-4 w-4" aria-hidden="true" />
            <span>Back</span>
          </button>
          {action}
        </div>
      )}
      <div className="flex items-end justify-between gap-4">
        <div className="min-w-0">
          <h1 className="text-[28px] sm:text-[32px] font-semibold leading-tight tracking-tight text-[var(--fg)]">
            {title}
          </h1>
          {subtitle && (
            <p className="mt-1.5 text-sm leading-relaxed text-[var(--muted)] max-w-[65ch]">
              {subtitle}
            </p>
          )}
        </div>
        {!onBack && action && <div className="shrink-0">{action}</div>}
      </div>
    </div>
  );
}

export function Card({
  children,
  className = '',
}: {
  children: React.ReactNode;
  className?: string;
}) {
  return (
    <section
      className={`rounded-2xl border border-[var(--outline-variant)] bg-[var(--surface-card)] p-4 sm:p-5 ${className}`}
    >
      {children}
    </section>
  );
}

export function Button({
  children,
  variant = 'primary',
  className = '',
  type = 'button',
  ...rest
}: React.ButtonHTMLAttributes<HTMLButtonElement> & {
  variant?: 'primary' | 'secondary' | 'ghost' | 'danger';
}) {
  const styles = {
    primary:
      'bg-[var(--primary)] text-[var(--on-primary)] hover:opacity-92 disabled:opacity-45',
    secondary:
      'border border-[var(--outline-variant)] bg-[var(--surface-elevated)] text-[var(--fg)] hover:bg-[var(--surface-variant)] disabled:opacity-45',
    ghost:
      'text-[var(--primary)] hover:bg-[var(--surface-variant)] disabled:opacity-45',
    danger:
      'bg-[var(--error-container)] text-[var(--on-error-container)] border border-[var(--error)]/25 hover:opacity-90 disabled:opacity-45',
  }[variant];

  return (
    <button
      type={type}
      className={`inline-flex min-h-[44px] items-center justify-center gap-2 rounded-xl px-4 py-2 text-sm font-medium whitespace-nowrap shrink-0 transition-all active:scale-[0.99] cursor-pointer disabled:cursor-not-allowed ${styles} ${className}`}
      {...rest}
    >
      {children}
    </button>
  );
}

export function FilterButton({
  active,
  children,
  onClick,
  disabled,
}: {
  active: boolean;
  children: React.ReactNode;
  onClick: () => void;
  disabled?: boolean;
}) {
  return (
    <button
      type="button"
      onClick={onClick}
      disabled={disabled}
      aria-pressed={active}
      className={`inline-flex min-h-[40px] items-center justify-center rounded-lg px-3.5 py-1.5 text-sm font-medium whitespace-nowrap shrink-0 transition-colors cursor-pointer disabled:opacity-45 ${
        active
          ? 'bg-[var(--primary-container)] text-[var(--on-primary-container)] border border-[var(--primary)]/35'
          : 'border border-[var(--outline-variant)] bg-[var(--surface)] text-[var(--muted)] hover:text-[var(--fg)] hover:bg-[var(--surface-variant)]'
      }`}
    >
      {children}
    </button>
  );
}

export function NoticeBox({
  tone = 'neutral',
  title,
  children,
  action,
}: {
  tone?: 'neutral' | 'error' | 'warn';
  title?: string;
  children: React.ReactNode;
  action?: React.ReactNode;
}) {
  const cls =
    tone === 'error'
      ? 'border-[var(--error)]/40 bg-[var(--error-container)] text-[var(--on-error-container)]'
      : tone === 'warn'
        ? 'border-[var(--secondary)]/35 bg-[var(--secondary-container)] text-[var(--on-secondary-container)]'
        : 'border-[var(--outline-variant)] bg-[var(--surface-variant)] text-[var(--fg)]';
  return (
    <div className={`rounded-xl border p-4 text-sm ${cls}`}>
      {title && <div className="font-semibold mb-1">{title}</div>}
      <div className="leading-relaxed">{children}</div>
      {action && <div className="mt-3 flex flex-wrap gap-2">{action}</div>}
    </div>
  );
}

export function EmptyState({
  title,
  body,
  action,
}: {
  title: string;
  body: string;
  action?: React.ReactNode;
}) {
  return (
    <div className="rounded-2xl border border-dashed border-[var(--outline-variant)] px-6 py-10 text-center">
      <h3 className="text-base font-semibold text-[var(--fg)]">{title}</h3>
      <p className="mt-1.5 text-sm text-[var(--muted)] max-w-md mx-auto leading-relaxed">{body}</p>
      {action && <div className="mt-4 flex justify-center gap-2 flex-wrap">{action}</div>}
    </div>
  );
}
