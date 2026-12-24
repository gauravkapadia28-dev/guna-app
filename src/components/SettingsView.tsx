import React, { useRef, useState } from 'react';
import { Download, RotateCcw, Trash2, Upload } from 'lucide-react';
import { COMMON_EXCLUDABLE_KINDS, getKindLabel } from '../lib/catalogue';
import { gunaStore, pendingDiaryActionStore } from '../lib/store';
import { useGuna } from '../lib/useGuna';
import type { FoodLevel, ThemeMode } from '../types/guna';
import { Button, Card, FilterButton, NoticeBox, PageHeader } from './Ui';

const THEME_OPTIONS: { value: ThemeMode; label: string }[] = [
  { value: 'system', label: 'System' },
  { value: 'light', label: 'Light' },
  { value: 'dark', label: 'Dark' },
  { value: 'black', label: 'Pure black' },
];

const FOOD_LEVEL_OPTIONS: { value: FoodLevel; label: string; hint: string }[] = [
  { value: 'minimal', label: 'Minimal', hint: 'Items and optional portion' },
  { value: 'standard', label: 'Standard', hint: 'Adds hunger, temperature, and tags' },
  { value: 'full', label: 'Full', hint: 'All classical food fields' },
];

const ROLLOVER_HOURS = [0, 1, 2, 3, 4, 5, 6];

export function SettingsView() {
  const { back, settings, updateSettings, bumpRevision } = useGuna();
  const fileInputRef = useRef<HTMLInputElement | null>(null);
  const [notice, setNotice] = useState<{ tone: 'neutral' | 'error' | 'warn'; text: string } | null>(null);
  const [confirmClear, setConfirmClear] = useState(false);

  const toggleExcludedKind = (kindId: string) => {
    const exists = settings.excludedKindsDefault.includes(kindId);
    const next = exists
      ? settings.excludedKindsDefault.filter((k) => k !== kindId)
      : [...settings.excludedKindsDefault, kindId];
    updateSettings({ excludedKindsDefault: next });
  };

  const handleExport = () => {
    const json = gunaStore.exportBackupJson();
    const blob = new Blob([json], { type: 'application/json' });
    const url = URL.createObjectURL(blob);
    const a = document.createElement('a');
    const stamp = new Date().toISOString().slice(0, 10);
    a.href = url;
    a.download = `guna-backup-v14-${stamp}.json`;
    document.body.appendChild(a);
    a.click();
    a.remove();
    URL.revokeObjectURL(url);
    setNotice({
      tone: 'neutral',
      text: 'Exported JSON backup. Pending diary actions and local receipts are intentionally excluded.',
    });
  };

  const handleImportFile = async (e: React.ChangeEvent<HTMLInputElement>) => {
    const file = e.target.files?.[0];
    e.target.value = '';
    if (!file) return;
    try {
      const text = await file.text();
      const result = gunaStore.importBackupJson(text);
      if (!result.ok) {
        setNotice({ tone: 'error', text: result.message });
        return;
      }
      bumpRevision();
      setNotice({
        tone: 'warn',
        text: `Restored ${result.value.entryCount} entry version(s). Open Diary Search screens will ask you to reload before showing results from the restored database.`,
      });
    } catch {
      setNotice({ tone: 'error', text: 'Could not read the selected file.' });
    }
  };

  const handleLoadSample = () => {
    gunaStore.loadSampleData();
    bumpRevision();
    setNotice({
      tone: 'neutral',
      text: 'Loaded a synthetic sample week locally. No personal data was added.',
    });
  };

  const handleClear = () => {
    gunaStore.clearAllData();
    setConfirmClear(false);
    bumpRevision();
    setNotice({
      tone: 'neutral',
      text: 'Local diary entries, habits, and pending recovery actions were cleared.',
    });
  };

  const pendingCount = pendingDiaryActionStore.loadAll().length;

  return (
    <div className="space-y-6">
      <PageHeader
        title="Settings & backups"
        subtitle="Everything stays on this device in browser local storage (schema v14). No network calls or accounts."
        onBack={back}
      />

      {notice && (
        <NoticeBox tone={notice.tone}>
          {notice.text}
        </NoticeBox>
      )}

      <Card className="space-y-4">
        <div>
          <h2 className="text-base font-semibold text-[var(--fg)]">Appearance</h2>
          <p className="text-xs text-[var(--muted)] mt-0.5">
            Warm parchment in light mode, warm charcoal in dark mode, or true black for OLED screens.
          </p>
        </div>
        <div className="flex flex-wrap gap-2">
          {THEME_OPTIONS.map((opt) => (
            <FilterButton
              key={opt.value}
              active={settings.themeMode === opt.value}
              onClick={() => updateSettings({ themeMode: opt.value })}
            >
              {opt.label}
            </FilterButton>
          ))}
        </div>
      </Card>

      <Card className="space-y-4">
        <div>
          <h2 className="text-base font-semibold text-[var(--fg)]">Logical day rollover</h2>
          <p className="text-xs text-[var(--muted)] mt-0.5">
            Events logged before this hour count toward the previous day across Calendar, Pulse, Recap, and Diary Search.
          </p>
        </div>
        <div className="flex flex-wrap gap-2">
          {ROLLOVER_HOURS.map((hr) => (
            <FilterButton
              key={hr}
              active={settings.rolloverHour === hr}
              onClick={() => updateSettings({ rolloverHour: hr })}
            >
              <span className="tabular-nums">{String(hr).padStart(2, '0')}:00</span>
            </FilterButton>
          ))}
        </div>
      </Card>

      <Card className="space-y-4">
        <div>
          <h2 className="text-base font-semibold text-[var(--fg)]">Meal form default detail</h2>
          <p className="text-xs text-[var(--muted)] mt-0.5">
            Quick saves never invent missing portion or context fields.
          </p>
        </div>
        <div className="grid gap-2 sm:grid-cols-3">
          {FOOD_LEVEL_OPTIONS.map((opt) => {
            const active = settings.foodLevel === opt.value;
            return (
              <button
                key={opt.value}
                type="button"
                aria-pressed={active}
                onClick={() => updateSettings({ foodLevel: opt.value })}
                className={`min-h-[60px] rounded-xl border p-3 text-left transition-colors cursor-pointer ${
                  active
                    ? 'border-[var(--primary)] bg-[var(--primary-container)] text-[var(--on-primary-container)]'
                    : 'border-[var(--outline-variant)] bg-[var(--surface)] text-[var(--fg)] hover:bg-[var(--surface-variant)]'
                }`}
              >
                <div className="text-sm font-medium">{opt.label}</div>
                <div className="text-xs opacity-80 mt-0.5">{opt.hint}</div>
              </button>
            );
          })}
        </div>
      </Card>

      <Card className="space-y-4">
        <div>
          <h2 className="text-base font-semibold text-[var(--fg)]">Home land (deśa)</h2>
          <p className="text-xs text-[var(--muted)] mt-0.5">
            Optional baseline used alongside seasonal context notes.
          </p>
        </div>
        <div className="flex flex-wrap gap-2">
          {([
            { value: null, label: 'Not set' },
            { value: 'dry', label: 'Dry (jāṅgala)' },
            { value: 'marshy', label: 'Marshy (ānūpa)' },
            { value: 'mixed', label: 'Mixed (sādhāraṇa)' },
          ] as const).map((opt) => (
            <FilterButton
              key={opt.label}
              active={settings.homeLand === opt.value}
              onClick={() => updateSettings({ homeLand: opt.value })}
            >
              {opt.label}
            </FilterButton>
          ))}
        </div>
      </Card>

      <Card className="space-y-4">
        <div>
          <h2 className="text-base font-semibold text-[var(--fg)]">Search privacy defaults</h2>
          <p className="text-xs text-[var(--muted)] mt-0.5">
            Excluded kinds and private mode are applied before matching, counting, or showing snippets.
          </p>
        </div>
        <label className="flex items-start gap-3 min-h-[44px] cursor-pointer">
          <input
            type="checkbox"
            checked={settings.privateModeDefault}
            onChange={(e) => updateSettings({ privateModeDefault: e.target.checked })}
            className="mt-1 h-4 w-4 accent-[var(--primary)]"
          />
          <span>
            <span className="block text-sm font-medium text-[var(--fg)]">
              Open Diary Search in private mode
            </span>
            <span className="block text-xs text-[var(--muted)]">
              Hides snippets and pauses content text matching until turned off.
            </span>
          </span>
        </label>
        <div className="space-y-2">
          <div className="text-xs font-medium text-[var(--muted)]">
            Hide these entry types by default in Diary Search:
          </div>
          <div className="flex flex-wrap gap-2">
            {COMMON_EXCLUDABLE_KINDS.map((kindId) => (
              <FilterButton
                key={kindId}
                active={settings.excludedKindsDefault.includes(kindId)}
                onClick={() => toggleExcludedKind(kindId)}
              >
                {getKindLabel(kindId)}
              </FilterButton>
            ))}
          </div>
        </div>
      </Card>

      <Card className="space-y-4">
        <div>
          <h2 className="text-base font-semibold text-[var(--fg)]">Backup & restore</h2>
          <p className="text-xs text-[var(--muted)] mt-0.5">
            Export an unencrypted JSON snapshot of diary entries, habits, and settings. Restoring replaces the current local store and requires open search views to reload.
          </p>
        </div>
        {pendingCount > 0 && (
          <p className="text-xs text-[var(--secondary)]">
            {pendingCount} unfinished diary action{pendingCount === 1 ? '' : 's'} stored separately — not included in exports.
          </p>
        )}
        <div className="flex flex-wrap gap-2">
          <Button variant="secondary" onClick={handleExport}>
            <Download className="h-4 w-4" aria-hidden="true" />
            Export JSON backup
          </Button>
          <Button variant="secondary" onClick={() => fileInputRef.current?.click()}>
            <Upload className="h-4 w-4" aria-hidden="true" />
            Import backup
          </Button>
          <input
            ref={fileInputRef}
            type="file"
            accept="application/json,.json"
            onChange={handleImportFile}
            className="hidden"
          />
        </div>
      </Card>

      <Card className="space-y-4">
        <div>
          <h2 className="text-base font-semibold text-[var(--fg)]">Local workspace data</h2>
          <p className="text-xs text-[var(--muted)] mt-0.5">
            Reset to the built-in synthetic sample week or clear all entries stored in this browser.
          </p>
        </div>
        <div className="flex flex-wrap gap-2">
          <Button variant="secondary" onClick={handleLoadSample}>
            <RotateCcw className="h-4 w-4" aria-hidden="true" />
            Load synthetic sample week
          </Button>
          {!confirmClear ? (
            <Button variant="danger" onClick={() => setConfirmClear(true)}>
              <Trash2 className="h-4 w-4" aria-hidden="true" />
              Clear local diary
            </Button>
          ) : (
            <div className="flex flex-wrap items-center gap-2">
              <span className="text-xs text-[var(--error)] font-medium">
                Delete all local entries and habits?
              </span>
              <Button variant="danger" onClick={handleClear}>
                Confirm clear
              </Button>
              <Button variant="ghost" onClick={() => setConfirmClear(false)}>
                Cancel
              </Button>
            </div>
          )}
        </div>
      </Card>
    </div>
  );
}
