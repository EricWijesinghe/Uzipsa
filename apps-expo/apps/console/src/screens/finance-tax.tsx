// 세무 tab of 재무 (M5.2b, port of the Flutter tax section): quarterly VAT CSV, withholding (지급명세서) and 홈택스
// tax-invoice CSVs, a confirmed re-export of a lost file, and the tax-invoice queue where an issued request gets its
// approval number. Exports go through the password step-up; the server marks exported rows and writes the audit row.

import { useState } from 'react';
import { StyleSheet, View } from 'react-native';

import {
  financeExport,
  markTaxInvoiceIssued,
  reExportTaxInvoices,
  taxInvoices,
  useApi,
  type Json,
  type Query,
} from '@uzipsa/api';
import { isYmd, seoulDate } from '@uzipsa/domain';
import { useT, type T } from '@uzipsa/i18n';
import { PrimaryButton, SecondaryButton, Txt, space } from '@uzipsa/ui';
import { GlassDialog, useHeld } from '@uzipsa/ui/src/glass';

import { saveBlob } from '../files';
import { Card, LabeledField, Loaded, Muted, s as kit, str, useAdmin, useRun } from '../kit';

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

export function TaxSection({ query }: { query: Query }) {
  const { t } = useT();
  const api = useApi();
  const { save, busy } = useExport();
  const [year, setYear] = useState(seoulDate().slice(0, 4));
  const [confirming, setConfirming] = useState(false);
  const y = vatYear(year);
  const reExport = () => {
    setConfirming(false);
    void save(() => reExportTaxInvoices(api, query), 'tax-invoices-again.csv');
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
            disabled={busy}
            onPress={() => void save(() => financeExport(api, 'withholding', query), 'withholding.csv')}
          />
          <SecondaryButton
            label={t('tExportTaxInvoices')}
            disabled={busy}
            onPress={() => void save(() => financeExport(api, 'tax-invoices', query), 'tax-invoices.csv')}
          />
          <SecondaryButton label={t('tReExport')} disabled={busy} onPress={() => setConfirming(true)} />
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

function Queue({ query }: { query: Query }) {
  const { t } = useT();
  const list = useAdmin(['finance', 'tax-invoices', query], (api) => taxInvoices(api, query));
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
                  {r.state === 'requested' ? (
                    <View style={st.itemButton}>
                      <PrimaryButton compact label={t('tMarkIssued')} onPress={() => setIssuing(r)} />
                    </View>
                  ) : null}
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
  const [approval, setApproval] = useState('');
  const [day, setDay] = useState(seoulDate());
  const ok = approvalOk(approval) && issuedOnOk(day);
  const save = async () => {
    if (!ok) return;
    const out = await run(() => markTaxInvoiceIssued(api, str(row.id), approval.trim(), day));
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
      />
      <LabeledField label={t('tIssuedOn')} value={day} onChangeText={setDay} placeholder="2026-01-31" maxLength={10} />
    </GlassDialog>
  );
}

const st = StyleSheet.create({
  year: { width: 110 },
  item: { gap: space.xs, paddingVertical: space.xs },
  itemButton: { alignItems: 'flex-start' },
});
