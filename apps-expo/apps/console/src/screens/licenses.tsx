// 오픈소스 라이선스 (design v1.9 x05): opened from the foot of the side menu, every open-source part and its license.
// The rows come from licenses.json, which the console build makes from THIRD_PARTY_NOTICES.md at the repository root
// (scripts/licenses-from-notices.mjs).

import { useT } from '@uzipsa/i18n';

import { Muted, Screen } from '../kit';
import list from '../licenses.json';
import { Table, Td, Tr } from './table';

/** Product names and license identifiers, not copy: the same in both languages. */
export const LICENSES: readonly (readonly string[])[] = list;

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
        {LICENSES.map(([name, license], i) => (
          // Index key: the notices file may list the same row twice.
          <Tr key={`${i}:${name}`}>
            <Td flex={2}>{name}</Td>
            <Td muted>{license}</Td>
          </Tr>
        ))}
      </Table>
      <Muted>{t('licNote')}</Muted>
    </Screen>
  );
}
