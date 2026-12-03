// 오픈소스 라이선스 (design v1.9 x05): opened from the foot of the side menu, the main open-source parts and their
// licenses. The complete list stays in THIRD_PARTY_NOTICES.md at the repository root.

import { useT } from '@uzipsa/i18n';

import { Muted, Screen } from '../kit';
import { Table, Td, Tr } from './table';

/** Product names, not copy: the same in both languages. */
export const LICENSES: readonly (readonly [string, string])[] = [
  ['React · React Native', 'MIT'],
  ['Expo', 'MIT'],
  ['Spring Boot', 'Apache-2.0'],
  ['Material Icons', 'Apache-2.0'],
  ['Pretendard', 'SIL OFL 1.1'],
];

export default function LicensesScreen() {
  const { t } = useT();
  return (
    <Screen max={820}>
      <Table>
        <Tr head>
          <Td head flex={2}>
            {t('licName')}
          </Td>
          <Td head>{t('licLicense')}</Td>
        </Tr>
        {LICENSES.map(([name, license]) => (
          <Tr key={name}>
            <Td flex={2}>{name}</Td>
            <Td muted>{license}</Td>
          </Tr>
        ))}
      </Table>
      <Muted>{t('licNote')}</Muted>
    </Screen>
  );
}
