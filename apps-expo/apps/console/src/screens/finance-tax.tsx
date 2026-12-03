// 세무 tab of 재무 (M5.2b, port of the Flutter tax section): quarterly VAT CSV, withholding (지급명세서) and 홈택스
// tax-invoice CSVs, a confirmed re-export of a lost file, and the tax-invoice queue where an issued request gets its
// approval number. Exports go through the password step-up; the server marks exported rows and writes the audit row.

import { keepPreviousData, useQuery, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { ScrollView, StyleSheet, View } from 'react-native';

import {
  financeExport,
  financeTaxMonths,
  isApiError,
  markTaxInvoiceIssued,
  reExportTaxInvoices,
  taxInvoices,
  useApi,
  type Api,
  type Json,
  type Query,
  type TaxMonth,
} from '@uzipsa/api';
import { isYmd, seoulDate } from '@uzipsa/domain';
import { useT, type MessageKey, type T } from '@uzipsa/i18n';
import { PrimaryButton, SecondaryButton, TextButton, Txt, space } from '@uzipsa/ui';
import { GlassDialog, useHeld } from '@uzipsa/ui/src/glass';

import { saveBlob } from '../files';
import { Card, LabeledField, Loaded, Muted, Reveal, adminKey, s as kit, str, useAdmin, useRun } from '../kit';
import { Table, Td, Tr } from './table';

/** The year typed for the VAT export, or null outside 2000-2100. */
export function vatYear(text: string): number | null {
  const v = text.trim();
  if (!/^\d{4}$/.test(v)) return null;
  const year = Number(v);
  return year >= 2000 && year <= 2100 ? year : null;
}

/** 홈택스 approval number as the server takes it: 1-40 ASCII letters, digits or '-'. */
export const approvalOk = (text: string) => /^[A-Za-z0-9-]{1,40}$/.test(text.trim());

/** Issue day: a real date, not after today in Korea. */
export const issuedOnOk = (day: string, today: string = seoulDate()) => isYmd(day) && day <= today;

/** The line under a queued request: waiting, or the approval number and the day it was issued. */
export const invoiceLine = (t: T, r: Json) =>
  r.approval_number == null
    ? t('tCashPending')
    : `${t('tApprovalNumber')}: ${str(r.approval_number)} · ${str(r.issued_on)}`;

/**
 * A period read: off while the period is not valid (`null`), and a new period keeps the old figures on screen until the
 * new ones arrive instead of collapsing to a spinner.
 */
export function usePeriodQuery<T>(key: unknown[], query: Query | null, load: (api: Api, q: Query) => Promise<T>) {
  const api = useApi();
  return useQuery({
    queryKey: [...key, query],
    queryFn: () => load(api, query ?? {}),
    enabled: query !== null,
    placeholderData: keepPreviousData,
  });
}

/** The tax-invoice queue: under `['admin']`, so marking one issued (and realtime) refreshes it. */
const QUEUE_KEY = adminKey('finance', 'tax-invoices');

/** One CSV through the password step-up, saved under `name`. */
export function useExport() {
  const { t } = useT();
  const { run, busy } = useRun();
  const save = async (load: () => Promise<Blob>, name: string) => {
    const blob = await run(load, { done: 'fDownload', failure: () => t('fDownloadFailed') });
    if (blob) saveBlob(blob, name);
  };
  return { save, busy };
}

/** "2026년 11월" / "11/2026" from the server's YYYY-MM. */
export const monthLabel = (t: T, ym: string) =>
  t('txMonthLabel', { year: Number(ym.slice(0, 4)), month: Number(ym.slice(5, 7)) });

/** x03a's columns past the month: what the table shows of each server month. */
const TAX_COLUMNS: [MessageKey, keyof TaxMonth][] = [
  ['txTaxable', 'taxable'],
  ['txSupply', 'supply'],
  ['txVat', 'vat'],
  ['txCard', 'card'],
  ['txTransfer', 'transfer'],
  ['fRefunds', 'refunds'],
];

/**
 * 세무 (x03a): the last twelve months, newest first: 과세 매출 (부가세 포함), 공급가액, 부가세 추정, the card and transfer
 * split, 환불 and 현금영수증, each month with 엑셀 받기 (the password step-up). Read only.
 */
export function TaxMonths() {
  const { t, won } = useT();
  const api = useApi();
  const { save, busy } = useExport();
  const months = useAdmin(['finance', 'tax-months'], financeTaxMonths);
  return (
    <Loaded query={months}>
      {(d) => (
        <>
          <ScrollView horizontal>
            <Table style={st.monthTable}>
              <Tr head>
                <Td head>{t('txMonth')}</Td>
                {TAX_COLUMNS.map(([label]) => (
                  <Td key={label} head flex={label === 'txTaxable' ? 2 : 1}>
                    {t(label)}
                  </Td>
                ))}
                <Td head>{t('txCashReceipts')}</Td>
                <Td head> </Td>
              </Tr>
              {d.months.map((m) => (
                <Tr key={m.month}>
                  <Td>{monthLabel(t, m.month)}</Td>
                  {TAX_COLUMNS.map(([label, key]) => (
                    <Td key={label} flex={label === 'txTaxable' ? 2 : 1} strong={key === 'taxable'}>
                      {won(Number(m[key]))}
                    </Td>
                  ))}
                  <Td>{t('pJobsCount', { n: m.cash_receipts })}</Td>
                  <Td>
                    <TextButton
                      label={t('txDownload')}
                      disabled={busy}
                      onPress={() =>
                        void save(() => financeExport(api, 'tax-months', { month: m.month }), `tax-${m.month}.csv`)
                      }
                    />
                  </Td>
                </Tr>
              ))}
            </Table>
          </ScrollView>
          <Muted>{t('txNote')}</Muted>
        </>
      )}
    </Loaded>
  );
}

export function TaxSection({ query }: { query: Query | null }) {
  const { t } = useT();
  const api = useApi();
  const { save, busy } = useExport();
  const [year, setYear] = useState(seoulDate().slice(0, 4));
  const [confirming, setConfirming] = useState(false);
  const y = vatYear(year);
  const reExport = () => {
    setConfirming(false);
    if (query) void save(() => reExportTaxInvoices(api, query), 'tax-invoices-again.csv');
  };
  return (
    <>
      <Card title={t('tTaxSection')}>
        <View style={kit.row}>
          <View style={st.year}>
            <LabeledField
              label={t('tVatYear')}
              value={year}
              onChangeText={setYear}
              keyboardType="number-pad"
              maxLength={4}
            />
          </View>
          {[1, 2, 3, 4].map((q) => (
            <SecondaryButton
              key={q}
              label={t('tVatQuarter', { q })}
              disabled={busy || y === null}
              onPress={() => void save(() => financeExport(api, 'vat', { year: y, quarter: q }), `vat-${y}-Q${q}.csv`)}
            />
          ))}
        </View>
        <View style={kit.row}>
          <SecondaryButton
            label={t('tExportWithholding')}
            disabled={busy || !query}
            onPress={() => {
              if (query) void save(() => financeExport(api, 'withholding', query), 'withholding.csv');
            }}
          />
          <SecondaryButton
            label={t('tExportTaxInvoices')}
            disabled={busy || !query}
            onPress={() => {
              if (query) void save(() => financeExport(api, 'tax-invoices', query), 'tax-invoices.csv');
            }}
          />
          <SecondaryButton label={t('tReExport')} disabled={busy || !query} onPress={() => setConfirming(true)} />
        </View>
        <Muted>{t('tTaxLayoutNote')}</Muted>
      </Card>
      <Queue query={query} />
      <GlassDialog
        visible={confirming}
        title={t('tReExportTitle')}
        body={t('tReExportConfirm')}
        confirmLabel={t('tReExport')}
        cancelLabel={t('cancel')}
        onCancel={() => setConfirming(false)}
        onConfirm={reExport}
      />
    </>
  );
}

function Queue({ query }: { query: Query | null }) {
  const { t } = useT();
  const list = usePeriodQuery(QUEUE_KEY, query, taxInvoices);
  const [issuing, setIssuing] = useState<Json | null>(null);
  const held = useHeld(issuing);
  return (
    <Card title={t('tTaxInvoices')}>
      <Loaded query={list}>
        {(rows) =>
          rows.length === 0 ? (
            <Muted>{t('tQueueEmpty')}</Muted>
          ) : (
            <>
              {rows.map((r) => (
                <View key={str(r.id)} style={st.item}>
                  <Txt>{`${str(r.company_name)} · ${str(r.business_number)}`}</Txt>
                  <Muted>{invoiceLine(t, r)}</Muted>
                  <Reveal show={r.state === 'requested'} style={st.itemButton}>
                    <PrimaryButton compact label={t('tMarkIssued')} onPress={() => setIssuing(r)} />
                  </Reveal>
                </View>
              ))}
            </>
          )
        }
      </Loaded>
      {held ? (
        <IssuedDialog key={str(held.id)} row={held} visible={issuing !== null} onClose={() => setIssuing(null)} />
      ) : null}
    </Card>
  );
}

function IssuedDialog({ row, visible, onClose }: { row: Json; visible: boolean; onClose: () => void }) {
  const { t } = useT();
  const api = useApi();
  const { run, busy } = useRun();
  const queryClient = useQueryClient();
  const [approval, setApproval] = useState('');
  const [day, setDay] = useState(seoulDate());
  const ok = approvalOk(approval) && issuedOnOk(day);
  const save = async () => {
    if (!ok) return;
    const out = await run(() => markTaxInvoiceIssued(api, str(row.id), approval.trim(), day), {
      // Someone else issued or withdrew it: close and show the queue as it is now.
      failure: (e) => {
        if (isApiError(e, 'not_requested')) {
          onClose();
          void queryClient.invalidateQueries({ queryKey: QUEUE_KEY });
        }
        return null;
      },
    });
    if (out !== undefined) onClose();
  };
  return (
    <GlassDialog
      visible={visible}
      title={t('tMarkIssued')}
      confirmLabel={t('tMarkIssued')}
      cancelLabel={t('cancel')}
      confirmDisabled={!ok}
      busy={busy}
      onCancel={onClose}
      onConfirm={() => void save()}
    >
      <Muted>{`${str(row.company_name)} · ${str(row.business_number)}`}</Muted>
      <LabeledField
        label={t('tApprovalNumber')}
        value={approval}
        onChangeText={setApproval}
        autoCapitalize="characters"
        maxLength={40}
        hint={t('tApprovalHint')}
      />
      <LabeledField
        label={t('tIssuedOn')}
        value={day}
        onChangeText={setDay}
        placeholder="2026-01-31"
        maxLength={10}
        hint={t('tIssuedOnHint')}
      />
    </GlassDialog>
  );
}

const st = StyleSheet.create({
  monthTable: { minWidth: 1000 },
  year: { width: 110 },
  item: { gap: space.xs, paddingVertical: space.xs },
  itemButton: { alignItems: 'flex-start' },
});
