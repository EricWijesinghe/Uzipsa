// 배너 (k09), admin only: the content list filtered to banners (content.tsx, shared with 마케팅), then the website's
// before/after photo pairs (showcase.tsx).

import { Screen } from '../kit';
import { ContentList } from './content';
import { ShowcaseSection } from './showcase';

export default function BannersScreen() {
  return (
    <Screen max={1100}>
      <ContentList only="banner">
        <ShowcaseSection />
      </ContentList>
    </Screen>
  );
}
