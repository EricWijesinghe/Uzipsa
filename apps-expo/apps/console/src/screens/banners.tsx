// 배너 (k09), admin only: the content list filtered to banners (content.tsx, shared with 마케팅).

import { ContentList } from './content';

export default function BannersScreen() {
  return <ContentList only="banner" />;
}
