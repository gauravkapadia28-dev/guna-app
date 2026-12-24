import React from 'react';
import {
  Activity,
  BookOpen,
  Calendar,
  Compass,
  Menu,
  Plus,
  Search,
  Sparkles,
} from 'lucide-react';
import { useGuna } from '../lib/useGuna';
import { getCurrentSeasonInfo } from '../lib/catalogue';

export function Layout({ children }: { children: React.ReactNode }) {
  const { route, selectTab, open } = useGuna();
  const season = getCurrentSeasonInfo();

  const isTopTab =
    route.name === 'home' ||
    route.name === 'pulse' ||
    route.name === 'patterns' ||
    route.name === 'more';

  const navItems = [
    { id: 'home' as const, label: 'Today', icon: Compass, active: route.name === 'home' },
    { id: 'pulse' as const, label: 'Pulse', icon: Activity, active: route.name === 'pulse' },
    { id: 'patterns' as const, label: 'Patterns', icon: Sparkles, active: route.name === 'patterns' },
    { id: 'more' as const, label: 'More', icon: Menu, active: route.name === 'more' },
  ];

  const desktopSecondary = [
    { label: 'Search diary', icon: Search, active: route.name === 'search', onClick: () => open({ name: 'search' }) },
    { label: 'Calendar', icon: Calendar, active: route.name === 'calendar', onClick: () => open({ name: 'calendar' }) },
    { label: 'Guide', icon: BookOpen, active: route.name === 'guide', onClick: () => open({ name: 'guide' }) },
  ];

  return (
    <div className="min-h-dvh bg-[var(--bg)] text-[var(--fg)] flex">
      {/* Desktop sidebar rail */}
      <aside className="hidden lg:flex lg:w-64 lg:flex-col lg:fixed lg:inset-y-0 border-r border-[var(--outline-variant)] bg-[var(--surface-card)] px-4 py-6">
        <button
          type="button"
          onClick={() => selectTab('home')}
          className="text-left px-3 py-1 mb-6 cursor-pointer"
        >
          <span
            className="block text-[26px] font-semibold tracking-tight text-[var(--fg)]"
            style={{ fontFamily: 'var(--font-display)' }}
          >
            Guna
          </span>
        </button>

        <nav className="flex flex-col gap-1" aria-label="Primary">
          {navItems.map((item) => {
            const Icon = item.icon;
            return (
              <button
                key={item.id}
                type="button"
                onClick={() => selectTab(item.id)}
                className={`flex min-h-[44px] items-center gap-3 rounded-xl px-3 text-sm font-medium transition-colors whitespace-nowrap shrink-0 cursor-pointer ${
                  item.active
                    ? 'bg-[var(--primary-container)] text-[var(--on-primary-container)]'
                    : 'text-[var(--muted)] hover:bg-[var(--surface-variant)] hover:text-[var(--fg)]'
                }`}
              >
                <Icon className="h-[18px] w-[18px]" aria-hidden="true" />
                <span>{item.label}</span>
              </button>
            );
          })}
        </nav>

        <div className="my-5 border-t border-[var(--outline-variant)]" />

        <div className="flex flex-col gap-1">
          {desktopSecondary.map((item) => {
            const Icon = item.icon;
            return (
              <button
                key={item.label}
                type="button"
                onClick={item.onClick}
                className={`flex min-h-[44px] items-center gap-3 rounded-xl px-3 text-sm font-medium transition-colors whitespace-nowrap shrink-0 cursor-pointer ${
                  item.active
                    ? 'bg-[var(--primary-container)] text-[var(--on-primary-container)]'
                    : 'text-[var(--muted)] hover:bg-[var(--surface-variant)] hover:text-[var(--fg)]'
                }`}
              >
                <Icon className="h-[18px] w-[18px]" aria-hidden="true" />
                <span>{item.label}</span>
              </button>
            );
          })}
        </div>

        <div className="mt-auto pt-6 space-y-4">
          <button
            type="button"
            onClick={() => open({ name: 'form', kind: 'food' })}
            className="flex w-full min-h-[44px] items-center justify-center gap-2 rounded-xl bg-[var(--primary)] px-4 py-2 text-sm font-medium text-[var(--on-primary)] hover:opacity-92 transition-opacity cursor-pointer"
          >
            <Plus className="h-4 w-4" aria-hidden="true" />
            <span>Add entry</span>
          </button>
          <div className="px-2 text-xs text-[var(--muted)] leading-relaxed">
            <div>
              {season.iast} · {season.english}
            </div>
            <div className="mt-0.5 opacity-85">All data stays in this browser</div>
          </div>
        </div>
      </aside>

      {/* Main content area */}
      <div className="flex-1 lg:pl-64 flex flex-col min-w-0">
        {/* Compact mobile top bar (single row, 3 zones, minimal height) */}
        <header className="lg:hidden sticky top-0 z-30 flex items-center justify-between gap-4 border-b border-[var(--outline-variant)] bg-[var(--bg)]/95 backdrop-blur-sm px-4 h-14">
          <button
            type="button"
            onClick={() => selectTab('home')}
            className="text-xl font-semibold tracking-tight text-[var(--fg)] whitespace-nowrap shrink-0 cursor-pointer"
            style={{ fontFamily: 'var(--font-display)' }}
          >
            Guna
          </button>
          <div className="flex items-center gap-1">
            <button
              type="button"
              onClick={() => open({ name: 'search' })}
              aria-label="Search diary"
              className="flex h-11 w-11 items-center justify-center rounded-xl text-[var(--muted)] hover:bg-[var(--surface-variant)] hover:text-[var(--fg)] transition-colors cursor-pointer"
            >
              <Search className="h-[19px] w-[19px]" aria-hidden="true" />
            </button>
            <button
              type="button"
              onClick={() => open({ name: 'form', kind: 'food' })}
              aria-label="Add entry"
              className="flex h-11 items-center gap-1.5 rounded-xl bg-[var(--primary)] px-3.5 text-sm font-medium text-[var(--on-primary)] whitespace-nowrap shrink-0 cursor-pointer"
            >
              <Plus className="h-4 w-4" aria-hidden="true" />
              <span>Add</span>
            </button>
          </div>
        </header>

        <main
          className={`flex-1 w-full max-w-5xl mx-auto px-4 sm:px-6 lg:px-10 py-6 sm:py-8 ${
            isTopTab ? 'pb-24 lg:pb-10' : 'pb-12'
          }`}
        >
          {children}
        </main>
      </div>

      {/* Mobile bottom tab bar — only on top-level tabs */}
      {isTopTab && (
        <nav
          aria-label="Bottom navigation"
          className="lg:hidden fixed bottom-0 inset-x-0 z-40 grid grid-cols-4 border-t border-[var(--outline-variant)] bg-[var(--bg)]/95 backdrop-blur-md pb-safe"
        >
          {navItems.map((item) => {
            const Icon = item.icon;
            return (
              <button
                key={item.id}
                type="button"
                onClick={() => selectTab(item.id)}
                className={`flex min-h-[58px] flex-col items-center justify-center gap-1 text-[11px] font-medium transition-colors cursor-pointer ${
                  item.active ? 'text-[var(--primary)]' : 'text-[var(--muted)]'
                }`}
              >
                <Icon className="h-5 w-5" aria-hidden="true" />
                <span>{item.label}</span>
              </button>
            );
          })}
        </nav>
      )}
    </div>
  );
}
