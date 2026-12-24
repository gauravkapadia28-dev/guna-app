import { Layout } from './components/Layout';
import { TodayView } from './components/TodayView';
import { PulseView } from './components/PulseView';
import { PatternsView } from './components/PatternsView';
import { MoreView } from './components/MoreView';
import { DiarySearchView } from './components/DiarySearchView';
import { RecapView } from './components/RecapView';
import { CalendarView } from './components/CalendarView';
import { DraftsView } from './components/DraftsView';
import { HabitsView } from './components/HabitsView';
import { SettingsView } from './components/SettingsView';
import { GuideView } from './components/GuideView';
import { EntryFormView } from './components/EntryFormView';
import { DetailView } from './components/DetailView';
import {
  ClaimsView,
  ComparisonsView,
  FoodVariationsView,
  HunchesView,
  IntakeView,
  SimilarView,
  SuggestionsView,
  WeeklyReviewView,
} from './components/SecondaryViews';
import { GunaProvider, useGuna } from './lib/useGuna';

function ActiveScreen() {
  const { route } = useGuna();

  switch (route.name) {
    case 'home':
      return <TodayView />;
    case 'pulse':
      return <PulseView />;
    case 'patterns':
      return <PatternsView />;
    case 'more':
      return <MoreView />;
    case 'search':
      return <DiarySearchView />;
    case 'recap':
      return <RecapView initialDate={route.date} />;
    case 'calendar':
      return <CalendarView initialDate={route.initialDate} />;
    case 'drafts':
      return <DraftsView />;
    case 'habits':
      return <HabitsView />;
    case 'settings':
      return <SettingsView />;
    case 'guide':
      return <GuideView initialPageId={route.pageId} />;
    case 'form':
      return (
        <EntryFormView
          kind={route.kind}
          entryId={route.entryId}
          datePreset={route.date}
          mealRef={route.mealRef}
          exposureRef={route.exposureRef}
          presetItems={route.presetItems}
          presetPortion={route.presetPortion}
        />
      );
    case 'detail':
      return <DetailView entryId={route.entryId} />;
    case 'similar':
      return <SimilarView entryId={route.entryId} />;
    case 'food_variations':
      return <FoodVariationsView dish={route.dish} />;
    case 'weekly_review':
      return <WeeklyReviewView />;
    case 'claims':
      return <ClaimsView />;
    case 'comparisons':
      return <ComparisonsView />;
    case 'hunches':
      return <HunchesView />;
    case 'suggestions':
      return <SuggestionsView />;
    case 'intake':
      return <IntakeView />;
    default:
      return <TodayView />;
  }
}

export function App() {
  return (
    <GunaProvider>
      <Layout>
        <ActiveScreen />
      </Layout>
    </GunaProvider>
  );
}

export default App;
