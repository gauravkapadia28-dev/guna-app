import React, { useMemo, useState } from 'react';
import { ChevronRight, Search } from 'lucide-react';
import { Card, PageHeader } from './Ui';
import { GUIDE_PAGES, searchGuidePages } from '../lib/catalogue';
import { useGuna } from '../lib/useGuna';

/**
 * Bundled offline Guide (completely separate from private Diary Search).
 */
export function GuideView({ initialPageId }: { initialPageId?: string }) {
  const { back } = useGuna();
  const [query, setQuery] = useState('');
  const [activeId, setActiveId] = useState<string | null>(initialPageId ?? null);

  const matches = useMemo(() => searchGuidePages(query), [query]);
  const activePage = activeId ? GUIDE_PAGES.find((p) => p.id === activeId) : null;

  if (activePage) {
    return (
      <div className="space-y-6">
        <PageHeader
          title={activePage.title}
          subtitle={activePage.destination_label}
          onBack={() => setActiveId(null)}
        />

        <Card className="space-y-4 text-sm leading-relaxed">
          <div>
            <h2 className="text-xs font-semibold text-[var(--muted)] mb-1">Tap path</h2>
            <p className="text-[var(--fg)]">{activePage.tap_path.join(' → ')}</p>
          </div>
          <div className="pt-3 border-t border-[var(--outline-variant)]">
            <h2 className="text-xs font-semibold text-[var(--muted)] mb-1">Minimum answers</h2>
            <p className="text-[var(--fg)]">{activePage.minimum_answers}</p>
          </div>
          <div className="pt-3 border-t border-[var(--outline-variant)]">
            <h2 className="text-xs font-semibold text-[var(--muted)] mb-1">What gets saved</h2>
            <p className="text-[var(--fg)]">{activePage.gets_saved}</p>
          </div>
          <div className="pt-3 border-t border-[var(--outline-variant)]">
            <h2 className="text-xs font-semibold text-[var(--muted)] mb-1">What stays unknown</h2>
            <p className="text-[var(--fg)]">{activePage.stays_unknown}</p>
          </div>
          <div className="pt-3 border-t border-[var(--outline-variant)]">
            <h2 className="text-xs font-semibold text-[var(--muted)] mb-1">How to repair</h2>
            <p className="text-[var(--fg)]">{activePage.how_to_repair}</p>
          </div>
          <div className="pt-3 border-t border-[var(--outline-variant)]">
            <h2 className="text-xs font-semibold text-[var(--muted)] mb-1">Privacy & retention</h2>
            <p className="text-[var(--muted)]">
              {activePage.privacy_notes} {activePage.retention}
            </p>
          </div>
        </Card>
      </div>
    );
  }

  return (
    <div className="space-y-6">
      <PageHeader
        title="Guide"
        subtitle="Offline reference for how Guna records, repairs, and protects data. Separate from Diary search."
        onBack={back}
      />

      <div className="relative">
        <Search
          className="absolute left-3.5 top-1/2 -translate-y-1/2 h-4 w-4 text-[var(--muted)] pointer-events-none"
          aria-hidden="true"
        />
        <input
          type="search"
          value={query}
          onChange={(e) => setQuery(e.target.value)}
          placeholder="Search guide topics (e.g. undo, spice, watch, privacy)…"
          className="w-full min-h-[44px] rounded-xl border border-[var(--outline-variant)] bg-[var(--surface-card)] pl-10 pr-4 py-2 text-sm text-[var(--fg)]"
        />
      </div>

      <Card>
        {matches.length === 0 ? (
          <p className="text-sm text-[var(--muted)] py-4">No guide pages match “{query}”.</p>
        ) : (
          <ul className="divide-y divide-[var(--outline-variant)]">
            {matches.map((page) => (
              <li key={page.id}>
                <button
                  type="button"
                  onClick={() => setActiveId(page.id)}
                  className="w-full min-h-[56px] py-3 flex items-center justify-between gap-3 text-left hover:bg-[var(--surface-variant)]/50 px-2 -mx-2 rounded-xl cursor-pointer"
                >
                  <div>
                    <div className="text-sm font-medium text-[var(--fg)]">{page.title}</div>
                    <div className="text-xs text-[var(--muted)] mt-0.5">{page.destination_label}</div>
                  </div>
                  <ChevronRight className="h-4 w-4 text-[var(--muted)] shrink-0" aria-hidden="true" />
                </button>
              </li>
            ))}
          </ul>
        )}
      </Card>
    </div>
  );
}
