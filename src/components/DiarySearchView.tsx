import React, { useCallback, useEffect, useRef, useState } from 'react';
import { ChevronRight, ShieldAlert, Search as SearchIcon, X } from 'lucide-react';
import { Button, Card, EmptyState, FilterButton, NoticeBox, PageHeader } from './Ui';
import { COMMON_EXCLUDABLE_KINDS, getKindLabel } from '../lib/catalogue';
import { gunaStore } from '../lib/store';
import { describeOccurred, localTimeZone } from '../lib/time';
import { useGuna } from '../lib/useGuna';
import type { DiarySearchResult, DiarySearchSort } from '../types/guna';

/**
 * Private on-device diary search (C2).
 *
 * Review C Finding #1 fix:
 * - Preserves query, sort, filters, day filter, and scroll position across Detail/History.
 * - Refreshes automatically on return from Detail/History (`searchReturnToken` / `revision`)
 *   without firing duplicate initial queries on first mount.
 * - Guards against stale in-flight responses via monotonic `requestSeq`.
 * - Immediately clears cached previews on `privateMode`, `excludeKinds`, or DB instance rotation.
 * - Never silently rebinds to a restored/new database instance.
 */
export function DiarySearchView() {
  const {
    open,
    back,
    settings,
    revision,
    searchSnapshot,
    setSearchSnapshot,
    searchReturnToken,
  } = useGuna();

  const [draftQuery, setDraftQuery] = useState(searchSnapshot.query);
  const [results, setResults] = useState<DiarySearchResult[]>([]);
  const [total, setTotal] = useState(0);
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [staleInstance, setStaleInstance] = useState(false);
  const [showExcludeKinds, setShowExcludeKinds] = useState(searchSnapshot.excludeKinds.length > 0);

  const requestSeqRef = useRef(0);
  const didInitialMountRef = useRef(false);
  const lastReturnTokenRef = useRef(searchReturnToken);
  const lastRevisionRef = useRef(revision);
  const pendingScrollRestoreRef = useRef<number | null>(
    searchSnapshot.scrollTop > 0 ? searchSnapshot.scrollTop : null,
  );

  // Sync draft input if snapshot changes externally
  useEffect(() => {
    setDraftQuery(searchSnapshot.query);
  }, [searchSnapshot.query]);

  const executeSearch = useCallback(
    (override?: Partial<typeof searchSnapshot>, opts?: { rebind?: boolean; resetScroll?: boolean }) => {
      const seq = ++requestSeqRef.current;
      const snap = { ...searchSnapshot, ...override };
      const rebind = Boolean(opts?.rebind);

      setLoading(true);
      setError(null);
      if (opts?.resetScroll) {
        pendingScrollRestoreRef.current = 0;
        setSearchSnapshot((prev) => ({ ...prev, scrollTop: 0 }));
      }

      const activeBound = rebind ? null : snap.boundInstance;
      const res = gunaStore.diarySearch(
        {
          query: snap.query,
          sort: snap.sort,
          limit: 50,
          dayFilter: snap.dayFilter,
          includeDrafts: snap.includeDrafts,
          includePassive: snap.includePassive,
          includeRetracted: snap.includeRetracted,
          privateMode: snap.privateMode,
          excludeKinds: snap.excludeKinds,
          rolloverHour: settings.rolloverHour,
          tz: localTimeZone(),
        },
        activeBound,
      );

      // Guard against stale response sequence
      if (seq !== requestSeqRef.current) return;

      if (!res.ok) {
        if (res.code === 'stale_instance') {
          setStaleInstance(true);
          setResults([]);
          setTotal(0);
          setError(null);
        } else {
          setError(`Could not search diary: ${res.message}`);
          setResults([]);
          setTotal(0);
        }
        setLoading(false);
        return;
      }

      // Extra privacy defense: strip snippets if private mode is enabled
      const sanitized = snap.privateMode
        ? res.value.results.map((r) => ({ ...r, snippet: null }))
        : res.value.results;

      setStaleInstance(false);
      setResults(sanitized);
      setTotal(res.value.total);
      setLoading(false);

      if (snap.boundInstance !== res.value.boundInstance) {
        setSearchSnapshot((prev) => ({ ...prev, boundInstance: res.value.boundInstance }));
      }

      if (pendingScrollRestoreRef.current !== null) {
        const y = pendingScrollRestoreRef.current;
        pendingScrollRestoreRef.current = null;
        requestAnimationFrame(() => {
          window.scrollTo({ top: y, behavior: 'auto' });
        });
      }
    },
    [searchSnapshot, setSearchSnapshot, settings.rolloverHour],
  );

  // Single initial search on mount (no duplicate mount query!)
  useEffect(() => {
    if (didInitialMountRef.current) return;
    didInitialMountRef.current = true;
    executeSearch();
  }, [executeSearch]);

  // Refresh automatically on return from Detail/History or after diary mutation
  useEffect(() => {
    if (!didInitialMountRef.current) return;
    const returned = searchReturnToken !== lastReturnTokenRef.current;
    const mutated = revision !== lastRevisionRef.current;
    if (!returned && !mutated) return;
    lastReturnTokenRef.current = searchReturnToken;
    lastRevisionRef.current = revision;
    if (returned) {
      pendingScrollRestoreRef.current = searchSnapshot.scrollTop;
    }
    executeSearch();
  }, [searchReturnToken, revision, executeSearch, searchSnapshot.scrollTop]);

  const submitQuery = (e?: React.FormEvent) => {
    if (e) e.preventDefault();
    setSearchSnapshot((prev) => ({ ...prev, query: draftQuery, scrollTop: 0 }));
    executeSearch({ query: draftQuery }, { resetScroll: true });
  };

  const clearQuery = () => {
    setDraftQuery('');
    setSearchSnapshot((prev) => ({ ...prev, query: '', scrollTop: 0 }));
    executeSearch({ query: '' }, { resetScroll: true });
  };

  const updateFilter = (patch: Partial<typeof searchSnapshot>, clearCached = false) => {
    if (clearCached) {
      // Immediately drop cached previews before running the new query (Review C §2)
      setResults([]);
      setTotal(0);
    }
    setSearchSnapshot((prev) => ({ ...prev, ...patch, scrollTop: 0 }));
    executeSearch(patch, { resetScroll: true });
  };

  const toggleExcludeKind = (kind: string) => {
    const exists = searchSnapshot.excludeKinds.includes(kind);
    const next = exists
      ? searchSnapshot.excludeKinds.filter((k) => k !== kind)
      : [...searchSnapshot.excludeKinds, kind].sort();
    updateFilter({ excludeKinds: next }, true);
  };

  const handleOpenEntry = (entryId: string) => {
    setSearchSnapshot((prev) => ({ ...prev, scrollTop: window.scrollY }));
    open({ name: 'detail', entryId });
  };

  const handleReloadAfterStale = () => {
    setStaleInstance(false);
    setResults([]);
    setTotal(0);
    executeSearch({ boundInstance: null }, { rebind: true, resetScroll: true });
  };

  const countLabel =
    total > results.length
      ? `Showing ${results.length} of ${total} entries`
      : total === 1
        ? '1 entry'
        : `${total} entries`;

  return (
    <div className="space-y-5">
      <PageHeader
        title="Search diary"
        subtitle="On-device search of your recorded entries. Separate from Guide help."
        onBack={back}
      />

      <Card className="space-y-4">
        <form onSubmit={submitQuery} className="flex flex-col sm:flex-row gap-2">
          <div className="relative flex-1">
            <SearchIcon
              className="absolute left-3.5 top-1/2 -translate-y-1/2 h-4 w-4 text-[var(--muted)] pointer-events-none"
              aria-hidden="true"
            />
            <input
              type="search"
              value={draftQuery}
              onChange={(e) => setDraftQuery(e.target.value)}
              placeholder="Search meals, notes, types, spice variations, or date"
              aria-label="Search meals, notes, types, or date"
              className="w-full min-h-[44px] rounded-xl border border-[var(--outline-variant)] bg-[var(--surface)] pl-10 pr-10 py-2 text-sm text-[var(--fg)] placeholder:text-[var(--muted)]"
            />
            {draftQuery && (
              <button
                type="button"
                onClick={clearQuery}
                aria-label="Clear search"
                className="absolute right-2 top-1/2 -translate-y-1/2 h-8 w-8 flex items-center justify-center rounded-lg text-[var(--muted)] hover:bg-[var(--surface-variant)] cursor-pointer"
              >
                <X className="h-4 w-4" aria-hidden="true" />
              </button>
            )}
          </div>
          <Button type="submit" disabled={loading || staleInstance}>
            Search
          </Button>
        </form>

        <div className="space-y-3 pt-2 border-t border-[var(--outline-variant)]">
          <div className="flex flex-wrap items-center gap-2">
            <span className="text-xs font-medium text-[var(--muted)] mr-1">Sort</span>
            <FilterButton
              active={searchSnapshot.sort === 'occurred'}
              onClick={() => updateFilter({ sort: 'occurred' as DiarySearchSort })}
            >
              Occurred
            </FilterButton>
            <FilterButton
              active={searchSnapshot.sort === 'logged_at'}
              onClick={() => updateFilter({ sort: 'logged_at' as DiarySearchSort })}
            >
              Recently changed
            </FilterButton>
          </div>

          <div className="flex flex-wrap items-center gap-2">
            <span className="text-xs font-medium text-[var(--muted)] mr-1">Filters</span>
            <FilterButton
              active={searchSnapshot.privateMode}
              onClick={() => updateFilter({ privateMode: !searchSnapshot.privateMode }, true)}
            >
              Private mode
            </FilterButton>
            <FilterButton
              active={searchSnapshot.includeDrafts}
              onClick={() => updateFilter({ includeDrafts: !searchSnapshot.includeDrafts }, true)}
            >
              Drafts
            </FilterButton>
            <FilterButton
              active={searchSnapshot.includePassive}
              onClick={() => updateFilter({ includePassive: !searchSnapshot.includePassive }, true)}
            >
              Passive
            </FilterButton>
            <FilterButton
              active={searchSnapshot.includeRetracted}
              onClick={() => updateFilter({ includeRetracted: !searchSnapshot.includeRetracted }, true)}
            >
              Retracted
            </FilterButton>
            <label className="inline-flex items-center gap-1.5 min-h-[40px] rounded-lg border border-[var(--outline-variant)] bg-[var(--surface)] px-3 text-sm text-[var(--fg)]">
              <span className="text-xs text-[var(--muted)]">Day</span>
              <input
                type="date"
                value={searchSnapshot.dayFilter ?? ''}
                onChange={(e) => updateFilter({ dayFilter: e.target.value || null })}
                className="bg-transparent text-sm text-[var(--fg)] focus:outline-none tabular-nums"
              />
            </label>
            {searchSnapshot.dayFilter && (
              <button
                type="button"
                onClick={() => updateFilter({ dayFilter: null })}
                className="text-xs font-medium text-[var(--primary)] hover:underline px-2 min-h-[40px] cursor-pointer"
              >
                Clear day
              </button>
            )}
            <FilterButton
              active={showExcludeKinds || searchSnapshot.excludeKinds.length > 0}
              onClick={() => setShowExcludeKinds((v) => !v)}
            >
              {searchSnapshot.excludeKinds.length === 0
                ? 'Hide types'
                : `Hiding ${searchSnapshot.excludeKinds.length}`}
            </FilterButton>
          </div>

          {showExcludeKinds && (
            <div className="flex flex-wrap gap-2 pt-1">
              {COMMON_EXCLUDABLE_KINDS.map((kind) => (
                <FilterButton
                  key={kind}
                  active={searchSnapshot.excludeKinds.includes(kind)}
                  onClick={() => toggleExcludeKind(kind)}
                >
                  Hide {getKindLabel(kind)}
                </FilterButton>
              ))}
            </div>
          )}

          {searchSnapshot.privateMode && (
            <p className="text-xs text-[var(--muted)]">
              Private mode is on — entry details and snippets are hidden.
            </p>
          )}
        </div>
      </Card>

      {staleInstance ? (
        <NoticeBox
          tone="warn"
          title="Database changed or restored"
          action={<Button onClick={handleReloadAfterStale}>Reload search</Button>}
        >
          <div className="flex items-start gap-2">
            <ShieldAlert className="h-4 w-4 shrink-0 mt-0.5" aria-hidden="true" />
            <span>Cached results were cleared for privacy. Reload to search your current diary.</span>
          </div>
        </NoticeBox>
      ) : error ? (
        <NoticeBox
          tone="error"
          action={
            <Button variant="secondary" onClick={() => executeSearch()}>
              Try again
            </Button>
          }
        >
          {error}
        </NoticeBox>
      ) : loading ? (
        <p className="text-sm text-[var(--muted)] py-4">Searching diary…</p>
      ) : results.length === 0 ? (
        <EmptyState
          title="No matches"
          body={
            searchSnapshot.privateMode && searchSnapshot.query.trim()
              ? 'No matching entries by type or date. Content search is paused in private mode.'
              : searchSnapshot.query.trim() || searchSnapshot.dayFilter
                ? 'No entries match this search.'
                : 'No diary entries to show with these filters.'
          }
        />
      ) : (
        <div className="space-y-3">
          <div className="text-xs font-medium text-[var(--muted)] tabular-nums">{countLabel}</div>
          <ul className="space-y-2.5">
            {results.map((item) => {
              if (searchSnapshot.privateMode) {
                return (
                  <li key={item.entryId}>
                    <button
                      type="button"
                      onClick={() => handleOpenEntry(item.entryId)}
                      aria-label="Private entry"
                      className="w-full min-h-[60px] rounded-2xl border border-[var(--outline-variant)] bg-[var(--surface-card)] px-4 py-3 text-left flex items-center justify-between gap-3 hover:bg-[var(--surface-variant)] transition-colors cursor-pointer"
                    >
                      <div>
                        <div className="text-sm font-semibold text-[var(--fg)]">Private entry</div>
                        <div className="text-xs text-[var(--muted)] mt-0.5">
                          {describeOccurred(item.occurred)}
                        </div>
                      </div>
                      <ChevronRight className="h-4 w-4 text-[var(--muted)] shrink-0" aria-hidden="true" />
                    </button>
                  </li>
                );
              }

              const metaBits = [describeOccurred(item.occurred, item.kind)];
              if (!item.confirmed) metaBits.push('Draft');
              if (item.retracted) metaBits.push('Retracted');
              if (item.source === 'passive') metaBits.push('Passive');

              return (
                <li key={item.entryId}>
                  <button
                    type="button"
                    onClick={() => handleOpenEntry(item.entryId)}
                    className="w-full min-h-[64px] rounded-2xl border border-[var(--outline-variant)] bg-[var(--surface-card)] px-4 py-3.5 text-left flex items-center justify-between gap-3 hover:bg-[var(--surface-variant)] transition-colors cursor-pointer"
                  >
                    <div className="min-w-0">
                      <div className="text-sm font-semibold text-[var(--fg)]">
                        {getKindLabel(item.kind)}
                        {item.version > 1 && (
                          <span className="ml-1.5 text-xs font-normal text-[var(--muted)] tabular-nums">
                            · v{item.version}
                          </span>
                        )}
                      </div>
                      <div className="text-xs text-[var(--muted)] mt-0.5">{metaBits.join(' · ')}</div>
                      {item.snippet && (
                        <div className="text-sm text-[var(--fg)] mt-1.5 line-clamp-2">
                          {item.snippet}
                        </div>
                      )}
                    </div>
                    <ChevronRight className="h-4 w-4 text-[var(--muted)] shrink-0" aria-hidden="true" />
                  </button>
                </li>
              );
            })}
          </ul>
        </div>
      )}
    </div>
  );
}
