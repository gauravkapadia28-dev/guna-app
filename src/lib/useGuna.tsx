import React, { createContext, useCallback, useContext, useEffect, useMemo, useState } from 'react';
import { gunaStore } from './store';
import type { ScreenRoute, UserSettings } from '../types/guna';

export interface DiarySearchSnapshot {
  query: string;
  sort: 'occurred' | 'logged_at';
  dayFilter: string | null;
  includeDrafts: boolean;
  includePassive: boolean;
  includeRetracted: boolean;
  privateMode: boolean;
  excludeKinds: string[];
  scrollTop: number;
  boundInstance: string | null;
}

interface GunaContextValue {
  route: ScreenRoute;
  stack: ScreenRoute[];
  open: (next: ScreenRoute) => void;
  replace: (next: ScreenRoute) => void;
  selectTab: (tab: 'home' | 'pulse' | 'patterns' | 'more') => void;
  back: () => void;
  /** Incremented whenever diary data or settings mutate so retained screens refresh cleanly. */
  revision: number;
  bumpRevision: () => void;
  settings: UserSettings;
  updateSettings: (patch: Partial<UserSettings>) => void;
  /** Preserved Diary Search UI state across Detail/History navigation (Review C Finding #1). */
  searchSnapshot: DiarySearchSnapshot;
  setSearchSnapshot: React.Dispatch<React.SetStateAction<DiarySearchSnapshot>>;
  /** Monotonic counter incremented when returning to DiarySearch from a pushed route. */
  searchReturnToken: number;
}

const GunaContext = createContext<GunaContextValue | null>(null);

export function GunaProvider({ children }: { children: React.ReactNode }) {
  const [stack, setStack] = useState<ScreenRoute[]>([{ name: 'home' }]);
  const [revision, setRevision] = useState(0);
  const [settings, setSettings] = useState<UserSettings>(() => gunaStore.getSettings());
  const [searchReturnToken, setSearchReturnToken] = useState(0);
  const [searchSnapshot, setSearchSnapshot] = useState<DiarySearchSnapshot>(() => {
    const s = gunaStore.getSettings();
    return {
      query: '',
      sort: 'occurred',
      dayFilter: null,
      includeDrafts: false,
      includePassive: false,
      includeRetracted: false,
      privateMode: s.privateModeDefault,
      excludeKinds: [...s.excludedKindsDefault],
      scrollTop: 0,
      boundInstance: null,
    };
  });

  // Apply light/dark/pure-black theme classes to <html>
  useEffect(() => {
    const root = document.documentElement;
    const apply = () => {
      root.classList.remove('dark', 'black');
      if (settings.themeMode === 'dark') {
        root.classList.add('dark');
      } else if (settings.themeMode === 'black') {
        root.classList.add('black');
      } else if (settings.themeMode === 'system') {
        if (window.matchMedia && window.matchMedia('(prefers-color-scheme: dark)').matches) {
          root.classList.add('dark');
        }
      }
    };
    apply();
    if (settings.themeMode !== 'system' || !window.matchMedia) return;
    const mq = window.matchMedia('(prefers-color-scheme: dark)');
    const listener = () => apply();
    mq.addEventListener('change', listener);
    return () => mq.removeEventListener('change', listener);
  }, [settings.themeMode]);

  const bumpRevision = useCallback(() => setRevision((r) => r + 1), []);

  const updateSettings = useCallback((patch: Partial<UserSettings>) => {
    const next = gunaStore.updateSettings(patch);
    setSettings(next);
    setRevision((r) => r + 1);
  }, []);

  const open = useCallback((next: ScreenRoute) => {
    setStack((prev) => [...prev, next]);
  }, []);

  const replace = useCallback((next: ScreenRoute) => {
    setStack((prev) => (prev.length > 0 ? [...prev.slice(0, -1), next] : [next]));
  }, []);

  const selectTab = useCallback((tab: 'home' | 'pulse' | 'patterns' | 'more') => {
    setStack((prev) => {
      if (prev.length === 1 && prev[0].name === tab) return prev;
      return [{ name: tab }];
    });
  }, []);

  const back = useCallback(() => {
    setStack((prev) => {
      if (prev.length <= 1) return prev;
      const nextStack = prev.slice(0, -1);
      const newTop = nextStack[nextStack.length - 1];
      if (newTop.name === 'search') {
        setSearchReturnToken((t) => t + 1);
      }
      return nextStack;
    });
  }, []);

  const route = stack[stack.length - 1];

  const value = useMemo<GunaContextValue>(
    () => ({
      route,
      stack,
      open,
      replace,
      selectTab,
      back,
      revision,
      bumpRevision,
      settings,
      updateSettings,
      searchSnapshot,
      setSearchSnapshot,
      searchReturnToken,
    }),
    [
      route,
      stack,
      open,
      replace,
      selectTab,
      back,
      revision,
      bumpRevision,
      settings,
      updateSettings,
      searchSnapshot,
      searchReturnToken,
    ],
  );

  return <GunaContext.Provider value={value}>{children}</GunaContext.Provider>;
}

export function useGuna(): GunaContextValue {
  const ctx = useContext(GunaContext);
  if (!ctx) throw new Error('useGuna must be used inside GunaProvider');
  return ctx;
}
