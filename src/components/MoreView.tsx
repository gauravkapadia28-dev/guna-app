import React from 'react';
import {
  BookOpen,
  Calendar,
  ChevronRight,
  ClipboardCheck,
  Clock,
  FlaskConical,
  Lightbulb,
  ListChecks,
  Search,
  Settings,
  Sparkles,
  Sun,
  Utensils,
} from 'lucide-react';
import { useGuna } from '../lib/useGuna';
import { gunaStore } from '../lib/store';
import { PageHeader } from './Ui';
import type { ScreenRoute } from '../types/guna';

interface MoreLink {
  label: string;
  description: string;
  route: ScreenRoute;
  icon: React.FC<{ className?: string }>;
  meta?: string;
}

export function MoreView() {
  const { open, revision } = useGuna();
  const draftsCount = React.useMemo(() => {
    void revision;
    return gunaStore.getDrafts().length;
  }, [revision]);

  const groups: { title: string; items: MoreLink[] }[] = [
    {
      title: 'Daily & review',
      items: [
        {
          label: 'Search diary',
          description: 'Find past entries privately by keyword, day, or type.',
          route: { name: 'search' },
          icon: Search,
        },
        {
          label: 'Day Recap',
          description: 'Backfill meals for today or an earlier logical day.',
          route: { name: 'recap' },
          icon: Utensils,
        },
        {
          label: 'Habits & measures',
          description: 'Record done, not done, or skipped without forcing missing days.',
          route: { name: 'habits' },
          icon: ListChecks,
        },
        {
          label: 'Calendar',
          description: 'Month overview with rollover hour and overnight continuations.',
          route: { name: 'calendar' },
          icon: Calendar,
        },
        {
          label: 'Drafts to confirm',
          description: 'Review imported sleep or passive drafts before they count.',
          route: { name: 'drafts' },
          icon: Clock,
          meta: draftsCount > 0 ? `${draftsCount} waiting` : undefined,
        },
        {
          label: 'Weekly review',
          description: 'Seven-day summary of coverage, mood, sleep, and sparse meals.',
          route: { name: 'weekly_review' },
          icon: ClipboardCheck,
        },
      ],
    },
    {
      title: 'Explore & test',
      items: [
        {
          label: 'Food variations',
          description: 'Compare dish pungency notes and how meals sat afterward.',
          route: { name: 'food_variations' },
          icon: Sparkles,
        },
        {
          label: 'Suggestions',
          description: 'Small, reversible habits and pairing checks from your logs.',
          route: { name: 'suggestions' },
          icon: Sun,
        },
        {
          label: 'Hunches',
          description: 'Write predictions down and check outcomes later.',
          route: { name: 'hunches' },
          icon: Lightbulb,
        },
        {
          label: 'Comparisons & claims',
          description: 'Inspect planned checks and classical rules side by side.',
          route: { name: 'comparisons' },
          icon: FlaskConical,
        },
        {
          label: 'Recording Guide',
          description: 'Offline reference on what gets saved, kept unknown, and repaired.',
          route: { name: 'guide' },
          icon: BookOpen,
        },
      ],
    },
    {
      title: 'Data & setup',
      items: [
        {
          label: 'Settings & backups',
          description: 'Appearance, rollover hour, privacy defaults, and JSON backup/restore.',
          route: { name: 'settings' },
          icon: Settings,
        },
        {
          label: 'Passive intake preview',
          description: 'Optional local preview — disabled by default with zero network use.',
          route: { name: 'intake' },
          icon: Sparkles,
          meta: 'Off by default',
        },
      ],
    },
  ];

  return (
    <div className="space-y-6">
      <PageHeader
        title="More"
        subtitle="Tools for reviewing, searching, repairing, and configuring your local diary."
      />

      {groups.map((group) => (
        <section key={group.title} aria-label={group.title} className="space-y-2.5">
          <h2 className="text-xs font-semibold uppercase tracking-[0.06em] text-[var(--muted)] px-1">
            {group.title}
          </h2>
          <div className="rounded-2xl border border-[var(--outline-variant)] bg-[var(--surface-card)] divide-y divide-[var(--outline-variant)]/70 overflow-hidden">
            {group.items.map((item) => {
              const Icon = item.icon;
              return (
                <button
                  key={item.label}
                  type="button"
                  onClick={() => open(item.route)}
                  className="w-full min-h-[60px] flex items-center gap-3.5 px-4 py-3 text-left hover:bg-[var(--surface-variant)]/60 transition-colors cursor-pointer"
                >
                  <span className="inline-flex h-9 w-9 shrink-0 items-center justify-center rounded-xl bg-[var(--surface-variant)] text-[var(--primary)]">
                    <Icon className="h-4.5 w-4.5" aria-hidden="true" />
                  </span>
                  <span className="min-w-0 flex-1">
                    <span className="flex items-baseline gap-2 flex-wrap">
                      <span className="text-sm font-medium text-[var(--fg)]">{item.label}</span>
                      {item.meta && (
                        <span className="text-xs text-[var(--secondary)] font-medium">
                          · {item.meta}
                        </span>
                      )}
                    </span>
                    <span className="block text-xs text-[var(--muted)] mt-0.5 leading-snug">
                      {item.description}
                    </span>
                  </span>
                  <ChevronRight className="h-4 w-4 shrink-0 text-[var(--muted)]" aria-hidden="true" />
                </button>
              );
            })}
          </div>
        </section>
      ))}
    </div>
  );
}
